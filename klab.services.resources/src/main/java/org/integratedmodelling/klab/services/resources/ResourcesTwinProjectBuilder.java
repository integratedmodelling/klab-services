package org.integratedmodelling.klab.services.resources;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationBuilderImpl;
import org.integratedmodelling.klab.api.knowledge.organization.impl.ProjectImpl;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment;
import org.integratedmodelling.klab.api.settings.DigitalTwinInitialization;
import org.integratedmodelling.klab.resources.ProjectArchiveIO;
import org.integratedmodelling.klab.runtime.scale.space.GridAlignmentSupport;

/** Plans generated files without writing to a workspace or publishing a catalog entry. */
final class ResourcesTwinProjectBuilder {
  private static final com.fasterxml.jackson.databind.ObjectMapper JSON = JacksonConfiguration.newObjectMapper();
  private final ResourcesProvider resources;

  ResourcesTwinProjectBuilder(ResourcesProvider resources) { this.resources = resources; }

  TwinProjectBuilder.Preview preview(TwinProjectBuilder.Request request, UserScope user) {
    if (request == null || request.definition() == null)
      throw new IllegalArgumentException("Enter digital twin settings.");
    if (request.workspace() == null || !request.workspace().matches("[A-Za-z][A-Za-z0-9._-]*"))
      throw new IllegalArgumentException("Enter a workspace name using letters, digits, dots, dashes or underscores.");
    if (request.project() == null || !request.project().matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+"))
      throw new IllegalArgumentException("Enter a dotted project name such as example.water.basin.");

    var errors = new ArrayList<String>();
    var warnings = new ArrayList<String>();
    var name = request.project();
    var root = name.substring(name.indexOf('.') + 1);
    var code = new StringBuilder("namespace ").append(root).append(";\n");
    if (request.grid() != null) appendGrid(code, request.grid());
    if (request.observer() != null) appendObserver(code, request.observer());
    else warnings.add("Supply an extent at deployment time. The Runtime can use its worldview's default observer.");
    for (int i = 0; i < request.observations().size(); i++) {
      code.append("\n@init(order=").append(i + 1).append(")\ndefine observation initial_")
          .append(i + 1).append(" as { semantics: ").append(literal(request.observations().get(i))).append(" };\n");
    }

    if (request.observer() != null || !request.observations().isEmpty()) {
      var reasoner = java.util.stream.Stream.concat(
              user.getServices(Reasoner.class).stream(), resources.serviceScope().getServices(Reasoner.class).stream())
          .distinct().filter(service -> service.status().isOperational()).findFirst().orElse(null);
      if (reasoner == null) errors.add("Connect an operational Reasoner to validate observer and observation semantics.");
      else {
        if (request.observer() != null) validateObservable(reasoner, request.observer().semantics(), true, errors);
        for (String expression : request.observations()) validateObservable(reasoner, expression, false, errors);
      }
    }
    String behaviorUrn = request.definition().behaviorUrn();
    if (behaviorUrn != null) {
      var behavior = resources.retrieveBehavior(behaviorUrn, user);
      if (behavior == null) errors.add("Behavior unavailable: " + behaviorUrn);
      else if (behavior.getBehaviorType() != KActorsBehavior.Type.BEHAVIOR
          && behavior.getBehaviorType() != KActorsBehavior.Type.TASK
          && !org.integratedmodelling.klab.services.application.ui.UiApplicationLauncher.isWebApplication(behavior)) {
        errors.add("Choose a context behavior, task or web application.");
      }
    }

    var statementDocument = resources.getWorkspaceManager().validateTwinProjectNamespace(name, root, code.toString());
    for (var notification : statementDocument.getNotifications()) {
      if (notification.getLevel().severity >= Notification.Level.Error.severity)
        errors.add(notification.getMessage());
      else if (notification.getLevel() == Notification.Level.Warning) warnings.add(notification.getMessage());
    }
    if (errors.isEmpty()) {
      var project = new ProjectImpl();
      project.setUrn(name);
      project.setNamespaces(List.of(statementDocument));
      var plan = DigitalTwinInitialization.plan(project);
      plan.diagnostics().forEach(diagnostic -> errors.add(diagnostic.message()));
      for (var statement : statementDocument.getStatements()) {
        if (statement instanceof org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition definition) {
          if ("grid".equals(definition.getDefineClass())) {
            GridAlignmentSupport.decode(definition, resources.serviceId());
          } else if ("observer".equals(definition.getDefineClass())) {
            ObservationBuilderImpl.declaredGeometry(definition);
          }
        }
      }
    }
    var manifest = new ProjectImpl.ManifestImpl();
    manifest.setVersion(Version.EMPTY_VERSION);
    manifest.setWorldview(resources.getWorkspaceManager().getAdoptedWorldview());
    manifest.setPrivileges(ResourcePrivileges.create(user));
    manifest.setDigitalTwin(request.definition());
    var json = (ObjectNode) JSON.valueToTree(manifest);
    json.remove("creationTimestamp");
    var files = new LinkedHashMap<String, String>();
    files.put("META-INF/manifest.json", json.toPrettyString() + "\n");
    files.put("src/" + root + ".kim", code.toString());
    files.put("docs/documentation.json", "{}\n");
    files.put("docs/references.json", "{}\n");
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      var revision = HexFormat.of().formatHex(digest.digest(JSON.writeValueAsBytes(List.of(request.workspace(), name, files))));
      return new TwinProjectBuilder.Preview(revision, root, Collections.unmodifiableMap(files),
          List.copyOf(errors), List.copyOf(warnings));
    } catch (IOException | java.security.NoSuchAlgorithmException failure) {
      throw new IllegalStateException("Cannot prepare the project files.", failure);
    }
  }

  void install(TwinProjectBuilder.Request request, TwinProjectBuilder.Preview preview, Path stagingRoot, UserScope user) {
    try {
      var staging = Files.createTempDirectory(stagingRoot, "twin-builder-");
      try {
        var files = staging.resolve(request.project());
        for (var file : preview.files().entrySet()) {
          var target = files.resolve(file.getKey());
          Files.createDirectories(target.getParent());
          Files.writeString(target, file.getValue());
        }
        var archive = staging.resolve(request.project() + ".zip");
        ProjectArchiveIO.writeProject(files, request.project(), Files.newOutputStream(archive));
        resources.importProject(request.workspace(), archive.toUri().toString(), false, user);
      } finally {
        try (var files = Files.walk(staging)) {
          for (var file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
        }
      }
    } catch (IOException failure) {
      throw new IllegalStateException("Cannot install the project files.", failure);
    }
  }

  private static void appendGrid(StringBuilder code, TwinProjectBuilder.Grid grid) {
    if (!Double.isFinite(grid.longitude()) || !Double.isFinite(grid.latitude())
        || !Double.isFinite(grid.spanMetres()) || grid.spanMetres() <= 0
        || Math.abs(grid.longitude()) > 180 || Math.abs(grid.latitude()) > 90)
      throw new IllegalArgumentException("Enter a valid WGS84 grid anchor and a positive span in metres.");
    code.append("\n@init\ndefine grid lattice as { anchor: ")
        .append(literal("POINT (" + grid.longitude() + " " + grid.latitude() + ")"))
        .append(", span: ").append(literal(java.math.BigDecimal.valueOf(grid.spanMetres()).toPlainString() + " m"))
        .append(" };\n");
  }

  private static void appendObserver(StringBuilder code, TwinProjectBuilder.Observer observer) {
    var bounds = observer.bounds().stream().mapToDouble(Double::doubleValue).toArray();
    TwinDeployment.Source.extent(bounds);
    double w = bounds[0], s = bounds[1], e = bounds[2], n = bounds[3];
    String polygon = "POLYGON ((" + w + " " + s + ", " + e + " " + s + ", " + e + " " + n
        + ", " + w + " " + n + ", " + w + " " + s + "))";
    code.append("\n@init\ndefine observer initial_observer as { semantics: ").append(literal(observer.semantics()))
        .append(", space: {shape: ").append(literal(polygon)).append(", projection: \"EPSG:4326\"}");
    if (observer.startYear() != null || observer.endYear() != null || observer.step() != null) {
      if (observer.startYear() == null || observer.endYear() == null
          || observer.startYear() < 1 || observer.endYear() > 2999 || observer.startYear() >= observer.endYear())
        throw new IllegalArgumentException("Supply an increasing start and end year between 1 and 2999.");
      code.append(", time: {start: ").append(observer.startYear()).append(", end: ").append(observer.endYear());
      if (observer.step() != null) code.append(", step: ").append(literal(observer.step()));
      code.append("}");
    }
    code.append(" };\n");
  }

  private static void validateObservable(Reasoner reasoner, String expression, boolean observer, List<String> errors) {
    var observable = reasoner.resolveObservable(expression);
    if (observable == null || observable.getSemantics() == null) errors.add("Unknown observable: " + expression);
    else if (observer && (!observable.getSemantics().is(SemanticType.AGENT)
        || observable.getSemantics().is(SemanticType.ABSTRACT) || observable.getSemantics().isCollective()))
      errors.add("The observer must be a concrete singular agent.");
  }

  private static String literal(String text) {
    if (text == null || text.isBlank()) throw new IllegalArgumentException("Enter an observable or clear the optional field.");
    return com.fasterxml.jackson.databind.node.TextNode.valueOf(text).toString();
  }
}
