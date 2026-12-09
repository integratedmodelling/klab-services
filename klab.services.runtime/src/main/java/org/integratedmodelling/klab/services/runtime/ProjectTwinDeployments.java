package org.integratedmodelling.klab.services.runtime;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.GridAlignment;
import org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.geometry.impl.GeometryImpl;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationBuilderImpl;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.knowledge.organization.impl.ProjectImpl;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.lang.kim.KimModel;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;
import org.integratedmodelling.klab.api.lang.kim.KlabStatement;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment;
import org.integratedmodelling.klab.api.settings.DigitalTwinInitialization;
import org.integratedmodelling.klab.runtime.DefaultObserverPreparation;
import org.integratedmodelling.klab.runtime.scale.space.GridAlignmentSupport;
import org.integratedmodelling.klab.services.application.ui.UiApplicationLauncher;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.services.scopes.ServiceSessionScope;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;

/** The explicit deployment lifecycle. Neither catalog reads nor reconnects enter this service. */
public final class ProjectTwinDeployments {
  static final String DEPLOYMENT_ID = "im:deployment";
  static final String STEP_ID = "im:deployment-step";
  private static final Duration PLAN_LIFETIME = Duration.ofMinutes(15);
  private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
      JacksonConfiguration.newObjectMapper();

  private final RuntimeService runtime;
  private final Path directory;
  private final Map<String, Prepared> plans = new HashMap<>();
  private final Map<String, Journal> active = new HashMap<>();

  private record Prepared(String owner, TwinDeployment.Prepare request, String supplier, Instant expires,
                          TwinDeployment.LocalSource source, List<KlabStatement> declarations,
                          Geometry geometry, GridAlignment grid, TwinDeployment.Preview preview) {}

  record Journal(String owner, String plan, String twin, TwinDeployment.Status status) {}

  ProjectTwinDeployments(RuntimeService runtime, Path directory) {
    this.runtime = runtime;
    this.directory = directory;
  }

  static void requireRetainedRevision(TwinDeployment.Source source, UserScope user) {
    var supplier = user.getServices(ResourcesService.class).stream()
        .filter(service -> service.serviceId().equals(source.supplier())).findFirst()
        .orElseThrow(() -> new IllegalStateException("The deployment's original Resources supplier is unavailable."));
    var current = supplier.twinSource(new TwinDeployment.SourceRequest(source.project(), true,
        TwinDeployment.SourceKind.PROJECT, null), user);
    if (current == null || !source.revision().equals(current.revision()) || current.retained() == null
        || !source.retained().archive().equals(current.retained().archive())) {
      throw new IllegalStateException("The installed project differs from the twin's retained revision.");
    }
  }

  public synchronized TwinDeployment.Preview prepare(TwinDeployment.Prepare request, ServiceUserScope user) {
    if (request.folder() == null || request.folder().isBlank())
      throw new IllegalArgumentException("Select a project folder, project URN, or Git URL.");
    var suppliers = user.getServices(ResourcesService.class).stream()
        .filter(service -> request.kind() != TwinDeployment.SourceKind.FOLDER || service.isLocal()).toList();
    if (suppliers.size() > 1 && request.kind() == TwinDeployment.SourceKind.PROJECT) {
      var name = request.folder().replaceFirst("^project:", "");
      suppliers = suppliers.stream().filter(service -> service.retrieveProjectManifest(name, user) != null).toList();
    } else if (suppliers.size() > 1 && request.kind() == TwinDeployment.SourceKind.GIT) {
      var local = suppliers.stream().filter(ResourcesService::isLocal).toList();
      if (!local.isEmpty()) suppliers = local;
    }
    if (suppliers.size() != 1)
      throw new IllegalArgumentException("The deployment needs one unambiguous Resources supplier.");
    var supplier = suppliers.getFirst();
    var source = request.kind() == TwinDeployment.SourceKind.FOLDER
        ? supplier.localTwinSource(request.folder(), false, user)
        : supplier.twinSource(new TwinDeployment.SourceRequest(request.folder(), false, request.kind(),
            request.credentialId()), user);
    if (source == null) throw new IllegalArgumentException("Resources could not acquire the project.");
    if (source.definition().template() != null)
      throw new IllegalArgumentException("This project is configured as a twin template.");
    var project = new ProjectImpl();
    project.setUrn(source.project());
    if (source.root() != null) project.setNamespaces(List.of(source.root()));
    var plan = DigitalTwinInitialization.plan(project);
    var diagnostics = new ArrayList<>(plan.diagnostics());
    Geometry geometry = Geometry.EMPTY;
    GridAlignment grid = null;
    for (var step : plan.steps()) {
      try {
        switch (step.kind()) {
          case GRID -> grid = GridAlignmentSupport.decode(
              (KimSymbolDefinition) source.root().getStatements().get(step.declaration() - 1), supplier.serviceId());
          case OBSERVER -> geometry = ObservationBuilderImpl.declaredGeometry(
              (KimSymbolDefinition) source.root().getStatements().get(step.declaration() - 1));
          case TABLE -> new org.integratedmodelling.common.services.client.engine.TableModel(
              (KimSymbolDefinition) source.root().getStatements().get(step.declaration() - 1)).model();
          case RESOURCE -> resourceObservation(
              (KimSymbolDefinition) source.root().getStatements().get(step.declaration() - 1));
          default -> { }
        }
      } catch (IllegalArgumentException |
          org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException failure) {
        diagnostics.add(new DigitalTwinInitialization.Diagnostic(
            failure.getMessage(), step.offset(), step.length()));
      }
    }
    if (!diagnostics.isEmpty()) {
      plan = new DigitalTwinInitialization.Plan(plan.rootNamespace(), plan.rootPresent(), List.of(),
          List.copyOf(diagnostics));
    }
    var id = UUID.randomUUID().toString();
    var preview = new TwinDeployment.Preview(
        id, source.project(), source.revision(),
        source.definition().name() == null ? source.project() : source.definition().name(),
        geometry.isEmpty() ? null : geometry.encode(), !hasExtent(geometry), plan,
        source.definition().persistence(), source.definition().idleTimeoutMinutes(), source.definition().behaviorUrn());
    var now = Instant.now();
    plans.values().removeIf(candidate -> now.isAfter(candidate.expires()));
    plans.put(id, new Prepared(owner(user), request, supplier.serviceId(),
        now.plus(PLAN_LIFETIME), source,
        source.root() == null ? List.of() : List.copyOf(source.root().getStatements()), geometry, grid, preview));
    return preview;
  }

  public synchronized TwinDeployment.Status confirm(TwinDeployment.Confirm request, ServiceUserScope user) {
    if (request.key() == null || request.key().isBlank() || request.key().length() > 200)
      throw new IllegalArgumentException("A deployment retry key is required.");
    var owner = owner(user);
    var id = UUID.nameUUIDFromBytes((owner + "\n" + request.key()).getBytes(StandardCharsets.UTF_8)).toString();
    var planIdentity = request.plan() + ":" + Arrays.toString(request.bounds());
    var prior = find(id);
    if (prior != null) {
      if (!prior.owner().equals(owner) || !prior.plan().equals(planIdentity))
        throw new IllegalArgumentException("The retry key belongs to a different confirmation.");
      return reconcile(prior).status();
    }
    var prepared = plans.get(request.plan());
    if (prepared == null || Instant.now().isAfter(prepared.expires()) || !owner.equals(prepared.owner()))
      throw new IllegalArgumentException("The deployment preview expired. Prepare the project again.");
    if (!prepared.preview().initialization().diagnostics().isEmpty())
      throw new IllegalArgumentException("Fix the initialization diagnostics before deploying.");
    var geometry = prepared.geometry();
    if (prepared.preview().needsExtent()) {
      var space = TwinDeployment.Source.extent(request.bounds());
      var time = geometry.dimension(Geometry.Dimension.Type.TIME);
      geometry = time == null ? space : Geometry.create(time.encode() + space.encode());
    } else if (request.bounds() != null) {
      throw new IllegalArgumentException("The observer already defines its spatial extent.");
    }
    var supplier = user.getServices(ResourcesService.class).stream()
        .filter(service -> service.serviceId().equals(prepared.supplier()))
        .findFirst().orElseThrow(() -> new IllegalArgumentException("The Resources supplier is unavailable."));
    var current = prepared.request().kind() == TwinDeployment.SourceKind.FOLDER
        ? supplier.localTwinSource(prepared.request().folder(), true, user)
        : supplier.twinSource(new TwinDeployment.SourceRequest(prepared.source().project(), true,
            TwinDeployment.SourceKind.PROJECT, null), user);
    if (current == null || !prepared.source().project().equals(current.project())
        || !prepared.source().revision().equals(current.revision())
        || (prepared.source().retained() != null && (current.retained() == null
            || !prepared.source().retained().archive().equals(current.retained().archive()))))
      throw new IllegalArgumentException("The project changed. Prepare it again.");
    var session = deploymentSession(user);
    if (runtime.getScopeManager().getScope(session.getId(), ServiceSessionScope.class) == null)
      runtime.declareSessionScope(session, user, null);
    var twin = session.getId() + "." + UUID.randomUUID();
    var journal = new Journal(owner, planIdentity, twin,
        new TwinDeployment.Status(id, TwinDeployment.State.INITIALIZING, List.of(), null, null,
            prepared.source().retained()));
    write(journal);
    active.put(id, journal);
    var extent = geometry;
    Thread.ofVirtual().name("twin-deploy-" + id)
        .start(() -> initialize(journal, prepared, extent, session, user));
    return journal.status();
  }

  private ServiceSessionScope deploymentSession(ServiceUserScope user) {
    if (!user.getUser().isAnonymous()) {
      var session = (ServiceSessionScope) user.getUserSession(runtime);
      if (!java.util.Objects.equals(user.getId(), session.getId())) return session;
    }
    // The default local session can share the ID of the registered USER scope.
    String id = "deploy-" + UUID.nameUUIDFromBytes(owner(user).getBytes(StandardCharsets.UTF_8));
    var existing = runtime.getScopeManager().getScope(id, ServiceSessionScope.class);
    if (existing != null) return existing.forRequest(user);
    var session = new ServiceSessionScope(user);
    session.setId(id);
    session.setName("Local deployments");
    session.setHostServiceId(runtime.serviceId());
    session.setStatus(org.integratedmodelling.klab.api.scope.Scope.Status.WAITING);
    return session;
  }

  public synchronized TwinDeployment.Status status(String id, ServiceUserScope user) {
    var journal = find(id);
    if (journal == null || !owner(user).equals(journal.owner())) return null;
    return reconcile(journal).status();
  }

  private void initialize(Journal journal, Prepared prepared, Geometry geometry, ServiceSessionScope session,
                          ServiceUserScope user) {
    var definition = prepared.source().definition();
    var plan = prepared.preview().initialization();
    var source = new TwinDeployment.Source(prepared.source().project(), prepared.source().revision(),
        prepared.supplier(), plan.rootPresent() ? plan.rootNamespace() : null, geometry.encode(), null, true,
        prepared.source().retained());
    var builder = DigitalTwin.Configuration.builder().id(journal.twin()).name(prepared.preview().name())
        .owner(user.getUser().getUsername()).description(definition.description())
        .serviceId(runtime.serviceId()).persistence(definition.persistence())
        .accessRights(ResourcePrivileges.create(user));
    if (definition.idleTimeoutMinutes() != null)
      builder.timeout(definition.idleTimeoutMinutes(), TimeUnit.MINUTES);
    var configuration = (ConfigurationImpl) builder.build();
    configuration.deploymentSource(source);
    ServiceContextScope context = null;
    var completed = new ArrayList<String>();
    String step = "context creation";
    try {
      context = new ServiceContextScope(session, configuration, user.getUser());
      context.setHostServiceId(runtime.serviceId());
      runtime.declareContextScope(context, session, user);
      var execution = context.forRequest(user).withResolutionConstraints(ResolutionConstraint.of(
          ResolutionConstraint.Type.DoNotCreateDefaultObserver, true));
      Observation observer = null;
      boolean hasAuthoredObserver = plan.steps().stream()
          .anyMatch(candidate -> candidate.kind() == DigitalTwinInitialization.Kind.OBSERVER);
      boolean observerPrepared = hasAuthoredObserver;
      for (var initialization : plan.steps()) {
        if (!observerPrepared && initialization.kind() != DigitalTwinInitialization.Kind.GRID) {
          step = "default observer";
          observer = defaultObserver(execution, geometry, prepared.supplier());
          observerPrepared = true;
        }
        step = initialization.urn();
        var declaration = prepared.declarations().get(initialization.declaration() - 1);
        switch (initialization.kind()) {
          case GRID -> runtime.configureDeploymentGrid(prepared.grid(), execution);
          case OBSERVER -> observer = observe(declaration, execution, geometry, true, journal.status().id());
          case OBSERVATION, MODEL, TABLE, RESOURCE -> observe(declaration, execution.withObserver(observer), geometry, false,
              journal.status().id());
          default -> throw new IllegalStateException("Unsupported initialization " + step);
        }
        completed.add(step);
        progress(journal, completed);
      }
      if (!observerPrepared) {
        step = "default observer";
        observer = defaultObserver(execution, geometry, prepared.supplier());
      }
      step = "context behavior";
      var application = webApplication(definition.behaviorUrn(), prepared.source().project(),
          prepared.supplier(), user);
      if (application == null)
        ((DigitalTwinImpl) context.getDigitalTwin()).activateDeploymentBehavior(
            execution.withObserver(observer), definition.behaviorUrn());
      step = "publication";
      var ready = source.ready(observer == null ? null : observer.getId(), application);
      runtime.getMainKnowledgeGraph().publishDeployment(journal.twin(), ready);
      configuration.deploymentSource(ready);
      ((ConfigurationImpl) context.getDigitalTwin().getOptions()).deploymentSource(ready);
      runtime.getScopeManager().registerScope(context);
      ((DigitalTwinImpl) context.getDigitalTwin()).connectObservationBehaviors(execution, false);
      finish(journal, TwinDeployment.State.READY, completed, null);
    } catch (RuntimeException failure) {
      try {
        if (runtime.getMainKnowledgeGraph().isPublishedDeployment(journal.twin())) {
          finish(journal, TwinDeployment.State.READY, completed, null);
        } else {
          if (context != null && context.getDigitalTwin() != null) context.close();
          else discard(journal);
          finish(journal, TwinDeployment.State.FAILED, completed, step + ": " + failure.getMessage());
        }
      } finally {
        synchronized (this) { active.remove(journal.status().id()); }
      }
    }
  }

  private static TwinDeployment.WebApplication webApplication(
      String urn, String projectId, String supplierId, UserScope user) {
    if (urn == null) return null;
    var suppliers = user.getServices(ResourcesService.class);
    var supplier = suppliers.stream().filter(service -> supplierId.equals(service.serviceId()))
        .findFirst().orElseThrow(() -> new IllegalStateException("The deployment's Resources supplier is unavailable."));
    var internal = supplier.retrieveProjectApplication(projectId, urn, user);
    if (internal != null) return application(internal, supplier);

    // Prefer the deployment supplier for external references. The stored coordinates prevent
    // a later visit from switching to a different project or supplier with the same URN.
    var preferred = supplier.retrieve(urn, KActorsBehavior.class, user);
    if (preferred != null) return application(preferred, supplier);
    TwinDeployment.WebApplication result = null;
    for (var other : suppliers) {
      if (supplierId.equals(other.serviceId())) continue;
      var behavior = other.retrieve(urn, KActorsBehavior.class, user);
      if (behavior == null) continue;
      var candidate = application(behavior, other);
      if (candidate == null) continue;
      if (result != null) throw new IllegalArgumentException("Multiple Resources suppliers publish the web app " + urn);
      result = candidate;
    }
    return result;
  }

  private static TwinDeployment.WebApplication application(KActorsBehavior behavior, ResourcesService supplier) {
    if (behavior.getBehaviorType() != KActorsBehavior.Type.APP) return null;
    if (!UiApplicationLauncher.isWebApplication(behavior))
      throw new IllegalArgumentException("Choose a web-compatible application for the twin interface.");
    if (behavior.getProjectName() == null || behavior.getProjectName().isBlank())
      throw new IllegalArgumentException("The twin application must belong to a Resources project.");
    return new TwinDeployment.WebApplication(behavior.getUrn(), behavior.getProjectName(), supplier.serviceId());
  }

  private Observation observe(KlabStatement declaration, ServiceContextScope scope, Geometry geometry,
                              boolean observer, String deployment) {
    KimModel table = null;
    if (declaration instanceof KimSymbolDefinition definition && "table".equals(definition.getDefineClass()))
      table = new org.integratedmodelling.common.services.client.engine.TableModel(definition).model();
    else if (declaration instanceof KimModel model
        && org.integratedmodelling.common.services.client.engine.TableObservation.isTable(model)) table = model;
    Observation.NaiveBuilder request;
    if (table != null) {
      request = org.integratedmodelling.common.services.client.engine.TableObservation.builder(table, scope);
    } else if (declaration instanceof KimSymbolDefinition definition && "resource".equals(definition.getDefineClass())) {
      request = new Observation.NaiveBuilder(resourceObservation(definition), scope);
    } else {
      request = new Observation.NaiveBuilder(declaration, scope);
    }
    if (table != null)
      scope = scope.withResolutionConstraints(
          org.integratedmodelling.common.services.client.engine.TableObservation.constraint(table));
    request.metadata(DEPLOYMENT_ID, deployment);
    request.metadata(STEP_ID, declaration.getUrn());
    var observation = (ObservationImpl) request.make();
    if (observation.isEmpty())
      throw new IllegalArgumentException("Invalid definition: " + observation.getNotifications());
    if (observer) {
      var semantics = observation.getObservable().getSemantics();
      if (!semantics.is(SemanticType.AGENT) || semantics.is(SemanticType.ABSTRACT) || semantics.isCollective())
        throw new IllegalArgumentException("The initial observer must be a concrete singular agent.");
      observation.setGeometry(geometry);
      observation.setPerceivedGeometry(geometry);
      scope = scope.withResolutionConstraints(ResolutionConstraint.of(ResolutionConstraint.Type.UseAsObserver));
    } else if (!hasExtent(observation.getGeometry())) {
      var authored = observation.getGeometry();
      var time = authored == null ? null : authored.dimension(Geometry.Dimension.Type.TIME);
      observation.setGeometry(time == null ? geometry
          : Geometry.create(time.encode() + geometry.without(Geometry.Dimension.Type.TIME).encode()));
    }
    if (table == null && declaration instanceof KimModel model)
      scope = scope.withResolutionConstraints(ResolutionConstraint.of(ResolutionConstraint.Type.UsingModel, model.getUrn()));
    var resolved = runtime.submit(observation, scope).join();
    if (resolved == null || resolved.isEmpty() || resolved.getId() <= 0)
      throw new IllegalStateException("Initialization did not resolve: "
          + (resolved == null ? declaration.getUrn() : resolved.getNotifications()));
    return resolved;
  }

  private static Map<String, Object> resourceObservation(KimSymbolDefinition definition) {
    if (!(definition.getValue() instanceof Map<?, ?> values)
        || !values.containsKey("semantics")
        || !(values.get("contextualization") instanceof Map<?, ?> contextualization)
        || !(contextualization.get("adapter") instanceof String adapter) || adapter.isBlank()) {
      throw new IllegalArgumentException("A resource initializer needs semantics and a contextualization adapter.");
    }
    var observation = new java.util.LinkedHashMap<String, Object>();
    values.forEach((key, value) -> observation.put(key.toString(), value));
    observation.put("urn", definition.getNamespace() + ":" + definition.getName());
    return observation;
  }

  private static Observation defaultObserver(ServiceContextScope scope, Geometry geometry, String supplier) {
    var resources = scope.getServices(ResourcesService.class).stream()
        .filter(service -> supplier.equals(service.serviceId())).findFirst().orElseThrow();
    var worldviews = resources.list(org.integratedmodelling.klab.api.knowledge.Worldview.class, scope);
    var observer = DefaultObserverPreparation.prepare(
        worldviews == null || worldviews.isEmpty() ? null : worldviews.getFirst(), scope, geometry, true).join();
    if (observer != null && (observer.isEmpty() || observer.getId() <= 0))
      throw new IllegalStateException("Could not resolve the default observer.");
    return observer;
  }

  private static boolean hasExtent(Geometry geometry) {
    var space = geometry == null ? null : geometry.dimension(Geometry.Dimension.Type.SPACE);
    if (space == null) return false;
    var parameters = space.getParameters();
    return parameters.containsKey(GeometryImpl.PARAMETER_SPACE_BOUNDINGBOX)
        || parameters.containsKey(GeometryImpl.PARAMETER_SPACE_SHAPE)
        || parameters.containsKey(GeometryImpl.PARAMETER_SPACE_RESOURCE_URN);
  }

  synchronized void recover() {
    if (!Files.isDirectory(directory)) return;
    try (var journals = Files.list(directory)) {
      for (var path : journals.filter(file -> file.getFileName().toString().endsWith(".json")).toList()) {
        var name = path.getFileName().toString();
        try {
          var journal = find(name.substring(0, name.length() - 5));
          if (journal != null) reconcile(journal);
        } catch (RuntimeException failure) {
          org.integratedmodelling.common.logging.Logging.INSTANCE.error(
              "Could not reconcile digital twin deployment " + name, failure);
        }
      }
    } catch (IOException failure) {
      throw new UncheckedIOException("Cannot recover deployment journals.", failure);
    }
  }

  private static String owner(ServiceUserScope user) {
    return user.authenticatedIssuer() + "/" + user.getUser().getUsername();
  }

  private synchronized void progress(Journal journal, List<String> completed) {
    var updated = updated(journal, TwinDeployment.State.INITIALIZING, completed, null);
    write(updated);
    active.put(journal.status().id(), updated);
  }

  private synchronized void finish(Journal journal, TwinDeployment.State state, List<String> completed, String error) {
    write(updated(journal, state, completed, error));
    active.remove(journal.status().id());
  }

  private Journal updated(Journal journal, TwinDeployment.State state, List<String> completed, String error) {
    return new Journal(journal.owner(), journal.plan(), journal.twin(), new TwinDeployment.Status(
        journal.status().id(), state, List.copyOf(completed),
        state == TwinDeployment.State.READY ? runtime.getUrl() + "/dt/" + journal.twin() : null, error,
        journal.status().retained()));
  }

  private Journal reconcile(Journal journal) {
    if (journal.status().state() != TwinDeployment.State.INITIALIZING
        || active.containsKey(journal.status().id())) return journal;
    boolean ready = runtime.getMainKnowledgeGraph().isPublishedDeployment(journal.twin());
    if (!ready) discard(journal);
    var recovered = updated(journal, ready ? TwinDeployment.State.READY : TwinDeployment.State.FAILED,
        journal.status().completed(), ready ? null : "Runtime stopped during initialization. Prepare a fresh deployment.");
    write(recovered);
    return recovered;
  }

  private void discard(Journal journal) {
    if (!runtime.getMainKnowledgeGraph().isProvisionalDeployment(journal.twin())) return;
    runtime.deleteInactiveTwin(DigitalTwin.Configuration.builder().id(journal.twin())
        .persistence(org.integratedmodelling.klab.api.scope.Persistence.EXPLICIT_ACTION).build());
  }

  private Journal find(String id) {
    if (id == null || !id.matches("[0-9a-f-]{36}")) return null;
    var running = active.get(id);
    if (running != null) return running;
    var path = directory.resolve(id + ".json");
    try {
      return Files.exists(path) ? JSON.readValue(path.toFile(), Journal.class) : null;
    } catch (IOException failure) {
      throw new UncheckedIOException("Cannot read the deployment journal.", failure);
    }
  }

  private void write(Journal journal) {
    try {
      Files.createDirectories(directory);
      var path = directory.resolve(journal.status().id() + ".json");
      var temporary = Files.createTempFile(directory, "deployment-", ".tmp");
      try {
        JSON.writeValue(temporary.toFile(), journal);
        try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
          channel.force(true);
        }
        Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } finally {
        Files.deleteIfExists(temporary);
      }
    } catch (IOException failure) {
      throw new UncheckedIOException("Cannot write the deployment journal.", failure);
    }
  }
}
