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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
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
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment;
import org.integratedmodelling.klab.api.settings.DigitalTwinInitialization;
import org.integratedmodelling.klab.api.settings.DigitalTwinDefinition.PromotionPolicy;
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
  private static final int MAX_OWNER_INSTANCES = 5;
  private static final int MAX_INITIALIZING_INSTANCES = 32;
  private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
      JacksonConfiguration.newObjectMapper();

  private final RuntimeService runtime;
  private final Path directory;
  private final Map<String, Prepared> plans = new HashMap<>();
  private final Map<String, Journal> active = new HashMap<>();
  // Only callers retrying the same launch wait for a pending Resources authorization.
  private final Map<String, CompletableFuture<Void>> checking = new HashMap<>();
  private long registryRevision;

  private record Prepared(String owner, TwinDeployment.Prepare request, String supplier, Instant expires,
                          TwinDeployment.LocalSource source, List<KlabStatement> declarations,
                          Geometry geometry, GridAlignment grid, TwinDeployment.Preview preview) {}

  // templateId identifies a visitor job. registrationId identifies a publisher building a parent.
  record Journal(String owner, String plan, String twin, TwinDeployment.Status status, String templateId,
                 String registrationId) {
    Journal(String owner, String plan, String twin, TwinDeployment.Status status) {
      this(owner, plan, twin, status, null, null);
    }
  }

  record Parent(String id, String geometry, Long observer, boolean live) {}

  record Template(String id, String owner, String supplier, TwinDeployment.LocalSource source,
                  TwinDeployment.Preview preview, boolean withdrawn, String confirmation,
                  PromotionPolicy promotionPolicy, Parent parent) {}

  ProjectTwinDeployments(RuntimeService runtime, Path directory) {
    this.runtime = runtime;
    this.directory = directory;
  }

  static void requireRetainedRevision(TwinDeployment.Source source, UserScope user) {
    if (source.retained() != null) {
      var current = supplier(source.supplier(), user).twinSource(new TwinDeployment.SourceRequest(source.project(),
          true, TwinDeployment.SourceKind.PROJECT, null), user);
      if (current == null || !source.revision().equals(current.revision()) || current.retained() == null
          || !source.retained().archive().equals(current.retained().archive())) {
        throw new IllegalStateException("The installed project differs from the twin's retained revision.");
      }
    }
    requireDependencies(source.dependencies(), user);
  }

  private static List<TwinDeployment.Dependency> dependencies(
      TwinDeployment.LocalSource source, List<String> override, UserScope user) {
    var projects = override == null ? source.definition().dependencies() : override;
    if (projects.isEmpty()) return List.of();
    var admitted = new LinkedHashMap<String, TwinDeployment.Dependency>();
    var path = new LinkedHashSet<String>();
    path.add(source.project());
    var suppliers = List.copyOf(user.getServices(ResourcesService.class));
    for (var project : projects) admitDependency(project, suppliers, user, path, admitted);
    return List.copyOf(admitted.values());
  }

  private static void admitDependency(String project, List<ResourcesService> suppliers, UserScope user,
      LinkedHashSet<String> path, Map<String, TwinDeployment.Dependency> admitted) {
    if (path.contains(project))
      throw new IllegalArgumentException("Cyclic twin dependencies: " + String.join(" -> ", path) + " -> " + project);
    if (admitted.containsKey(project)) return;
    var candidates = suppliers.size() <= 1 ? suppliers : suppliers.stream()
        .filter(service -> service.retrieveProjectManifest(project, user) != null).toList();
    if (candidates.size() != 1)
      throw new IllegalArgumentException("Dependency " + project + " needs one accessible Resources supplier.");
    var supplier = candidates.getFirst();
    var current = supplier.twinSource(dependencyRequest(project, false), user);
    if (current == null || !project.equals(current.project()) || current.definition() == null
        || current.retained() == null) {
      throw new IllegalArgumentException("Resources could not admit and retain twin dependency " + project + ".");
    }
    admitted.put(project, new TwinDeployment.Dependency(project, supplier.serviceId(), current.revision(),
        current.retained()));
    path.add(project);
    for (var dependency : current.definition().dependencies())
      admitDependency(dependency, suppliers, user, path, admitted);
    path.remove(project);
  }

  private static TwinDeployment.SourceRequest dependencyRequest(String project, boolean revisionOnly) {
    return new TwinDeployment.SourceRequest(project, revisionOnly, TwinDeployment.SourceKind.PROJECT, null, true);
  }

  private static void requireDependencies(List<TwinDeployment.Dependency> dependencies, UserScope user) {
    for (var dependency : dependencies) {
      var current = supplier(dependency.supplier(), user)
          .twinSource(dependencyRequest(dependency.project(), true), user);
      if (current == null || !dependency.project().equals(current.project())
          || !dependency.revision().equals(current.revision()) || current.retained() == null
          || !dependency.retained().archive().equals(current.retained().archive())) {
        throw new IllegalArgumentException(
            "Twin dependency " + dependency.project() + " differs from the admitted revision.");
      }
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
    var dependencies = dependencies(source, request.dependencies(), user);
    var template = source.definition().template();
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
        template == null ? source.definition().persistence() : Persistence.IDLE_TIMEOUT,
        template == null ? source.definition().idleTimeoutMinutes() : template.idleTimeoutMinutes(),
        source.definition().behaviorUrn(), template != null, template != null && template.hierarchical(),
        dependencies);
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
    if (checking.containsKey(id)) throw new IllegalArgumentException("The key belongs to a pending launch.");
    var planIdentity = request.plan() + ":" + Arrays.toString(request.bounds())
        + (request.templateId() == null ? "" : ":" + request.templateId());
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
    var supplier = supplier(prepared.supplier(), user);
    var current = prepared.request().kind() == TwinDeployment.SourceKind.FOLDER
        ? supplier.localTwinSource(prepared.request().folder(), true, user)
        : supplier.twinSource(new TwinDeployment.SourceRequest(prepared.source().project(), true,
            TwinDeployment.SourceKind.PROJECT, null), user);
    requireRevision(prepared.source(), current);
    requireDependencies(prepared.preview().dependencies(), user);
    if (prepared.preview().template()) {
      return reserveTemplate(id, planIdentity, request.templateId(), prepared, request.bounds(), user);
    }
    if (request.templateId() != null) throw new IllegalArgumentException("Choose a template project.");
    return start(id, planIdentity, null, null, prepared, geometry(prepared, request.bounds()), user);
  }

  private static void requireRevision(TwinDeployment.LocalSource expected, TwinDeployment.LocalSource current) {
    if (current == null || !expected.project().equals(current.project())
        || !expected.revision().equals(current.revision())
        || (expected.retained() != null && (current.retained() == null
            || !expected.retained().archive().equals(current.retained().archive())))) {
      throw new IllegalArgumentException("The installed project differs from the admitted revision.");
    }
  }

  private static ResourcesService supplier(String id, UserScope user) {
    return user.getServices(ResourcesService.class).stream().filter(service -> service.serviceId().equals(id))
        .findFirst().orElseThrow(() -> new IllegalArgumentException("The Resources supplier is unavailable."));
  }

  private static Geometry geometry(Prepared prepared, double[] bounds) {
    var geometry = prepared.geometry();
    var previewTime = geometry.dimension(Geometry.Dimension.Type.TIME);
    if (previewTime != null && previewTime.getParameters().containsKey(GeometryImpl.PARAMETER_TIME_REALTIME)) {
      // Bind the initial interval at launch, independently for each reuse of a saved preview.
      for (var step : prepared.preview().initialization().steps()) {
        if (step.kind() == DigitalTwinInitialization.Kind.OBSERVER) {
          var observer = (KimSymbolDefinition) prepared.declarations().get(step.declaration() - 1);
          if (ObservationBuilderImpl.endsAtDeployment(observer))
            geometry = ObservationBuilderImpl.declaredGeometry(observer);
          break;
        }
      }
    }
    if (!prepared.preview().needsExtent()) {
      if (bounds != null) throw new IllegalArgumentException("The observer already defines its spatial extent.");
      return geometry;
    }
    var space = TwinDeployment.Source.extent(bounds);
    var time = geometry.dimension(Geometry.Dimension.Type.TIME);
    return time == null ? space : Geometry.create(time.encode() + space.encode());
  }

  private TwinDeployment.Status reserveTemplate(String confirmation, String planIdentity, String target,
      Prepared prepared, double[] bounds, ServiceUserScope user) {
    if (user.getUser().isAnonymous()) throw new IllegalArgumentException("Sign in to reserve a twin template.");
    String id = target == null ? confirmation : target;
    var previous = readTemplate(id);
    if (target != null && (previous == null || !previous.owner().equals(owner(user)))) {
      throw new IllegalArgumentException("The template is unavailable.");
    }
    requireNoUpdate(id);
    if (prepared.preview().hierarchical()) {
      return start(confirmation, planIdentity, null, id, prepared, geometry(prepared, bounds), user);
    }
    if (bounds != null) throw new IllegalArgumentException("Choose the extent when launching the template.");
    if (previous == null || !confirmation.equals(previous.confirmation())) {
      webApplication(prepared.preview().behaviorUrn(), prepared.source().project(), prepared.supplier(), user);
      writeTemplate(new Template(id, owner(user), prepared.supplier(),
          prepared.source(), prepared.preview(), false, confirmation, null, null));
    }
    var status = new TwinDeployment.Status(confirmation, TwinDeployment.State.READY, List.of(),
        runtime.getUrl() + "/dt-templates/" + id, null, prepared.source().retained());
    write(new Journal(owner(user), planIdentity, id, status));
    return status;
  }

  public TwinDeployment.TemplateView template(String id, boolean management, ServiceUserScope user) {
    var registration = readTemplate(id);
    boolean owner = registration != null && registration.owner().equals(owner(user));
    if (registration == null || registration.withdrawn() && !(management && owner))
      throw new IllegalArgumentException("The template is unavailable.");
    if (supplier(registration.supplier(), user).retrieveProjectManifest(registration.source().project(), user) == null)
      throw new IllegalArgumentException("The template is unavailable.");
    return new TwinDeployment.TemplateView(registration.preview().name(), owner ? registration.source().project() : null,
        registration.parent() == null && registration.preview().needsExtent(),
        registration.source().definition().template().idleTimeoutMinutes(), owner,
        registration.withdrawn(), management && owner ? effectivePromotionPolicy(registration) : null,
        registration.parent() != null, registration.parent() != null && registration.parent().live(),
        management && owner && registration.parent() != null && registration.parent().live()
            ? registration.parent().id() : null);
  }

  private void requireNoUpdate(String id) {
    if (active.values().stream().anyMatch(job -> id.equals(job.registrationId())))
      throw new IllegalStateException("A new version of this template is still initializing.");
  }

  public synchronized void withdraw(String id, ServiceUserScope user) {
    var template = ownedTemplate(id, user);
    requireNoUpdate(id);
    writeTemplate(new Template(template.id(), template.owner(), template.supplier(),
        template.source(), template.preview(), true, template.confirmation(), template.promotionPolicy(), template.parent()));
  }

  public synchronized PromotionPolicy setPromotionPolicy(String id, PromotionPolicy policy, ServiceUserScope user) {
    var template = ownedTemplate(id, user);
    requireNoUpdate(id);
    writeTemplate(new Template(template.id(), template.owner(), template.supplier(),
        template.source(), template.preview(), template.withdrawn(), template.confirmation(), policy, template.parent()));
    return policy;
  }

  private Template ownedTemplate(String id, ServiceUserScope user) {
    var template = readTemplate(id);
    if (template == null || !template.owner().equals(owner(user)))
      throw new IllegalArgumentException("The template is unavailable.");
    return template;
  }

  private static PromotionPolicy effectivePromotionPolicy(Template template) {
    return template.promotionPolicy() == null
        ? template.source().definition().template().promotionPolicy() : template.promotionPolicy();
  }

  /** Group membership comes from the authenticated request, not the deployment journal. */
  static boolean allowsPromotion(PromotionPolicy policy, String username, List<String> groups) {
    return policy.users().contains(username) || groups.stream().anyMatch(policy.groups()::contains);
  }

  public boolean ownsTemplateInstance(String id, ServiceUserScope user) {
    var instance = runtime.getMainKnowledgeGraph().templateInstance(id);
    return instance != null && owner(user).equals(instance.owner());
  }

  public synchronized TwinDeployment.Promotion promotion(
      String id, ServiceUserScope user, List<String> authenticatedGroups, boolean apply) {
    var instance = runtime.getMainKnowledgeGraph().templateInstance(id);
    var owner = owner(user);
    if (instance == null || !owner.equals(instance.owner())) return null;
    if (instance.persistence() == Persistence.EXPLICIT_ACTION) return new TwinDeployment.Promotion(false, true);
    var template = readTemplate(instance.templateId());
    boolean eligible = instance.persistence() == Persistence.IDLE_TIMEOUT && template != null
        && allowsPromotion(effectivePromotionPolicy(template), user.getUser().getUsername(), authenticatedGroups);
    if (!apply || !eligible) return new TwinDeployment.Promotion(eligible, false);
    return runtime.promoteTemplateInstance(id, instance.templateId(), owner)
        ? new TwinDeployment.Promotion(false, true) : null;
  }

  public TwinDeployment.Status launch(String templateId, TwinDeployment.Launch request,
      ServiceUserScope user) {
    if (user.getUser().isAnonymous() || request.key() == null
        || !request.key().matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
      throw new IllegalArgumentException("Sign in and open the template with a valid launch identifier.");
    }
    String owner = owner(user);
    var id = UUID.nameUUIDFromBytes((owner + "\n" + templateId + "\n" + request.key())
        .getBytes(StandardCharsets.UTF_8)).toString();
    var identity = templateId + ":" + Arrays.toString(request.bounds());
    Template template;
    long version;
    while (true) {
      CompletableFuture<Void> pending;
      synchronized (this) {
        var prior = find(id);
        if (prior != null) {
          if (!owner.equals(prior.owner()) || !identity.equals(prior.plan()))
            throw new IllegalArgumentException("The launch identifier belongs to a different request.");
          return launchStatus(reconcile(prior));
        }
        pending = checking.get(id);
        if (pending == null) {
          if (checking.size() >= MAX_INITIALIZING_INSTANCES)
            throw new IllegalArgumentException("The Runtime has reached the twin template launch limit.");
          template = availableTemplate(templateId);
          version = registryRevision;
          checking.put(id, new CompletableFuture<>());
          break;
        }
      }
      pending.join();
    }
    try {
      // A slow remote supplier must not block other launches, job completion or withdrawal.
      var source = template.source();
      var supplier = supplier(template.supplier(), user);
      requireRevision(source, supplier.twinSource(new TwinDeployment.SourceRequest(
          source.project(), true, TwinDeployment.SourceKind.PROJECT, null), user));
      requireDependencies(template.preview().dependencies(), user);
      synchronized (this) {
        if (version != registryRevision
            && !template.confirmation().equals(availableTemplate(templateId).confirmation()))
          throw new IllegalArgumentException("The template changed. Open the template again.");
        return admitLaunch(id, identity, template, request, user);
      }
    } finally {
      synchronized (this) {
        checking.remove(id).complete(null);
      }
    }
  }

  // Called under the deployment lock so the capacity check and job registration stay atomic.
  private TwinDeployment.Status admitLaunch(String id, String identity, Template template,
      TwinDeployment.Launch request, ServiceUserScope user) {
    var owner = owner(user);
    var source = template.source();
    var preview = template.preview();
    long initializing = active.values().stream().filter(job -> job.templateId() != null).count();
    long pendingOwner = active.values().stream().filter(job ->
        job.templateId() != null && owner.equals(job.owner())).count();
    if (initializing >= MAX_INITIALIZING_INSTANCES ||
        pendingOwner + runtime.getMainKnowledgeGraph().countTemplateInstances(user.getUser().getUsername())
            >= MAX_OWNER_INSTANCES) {
      throw new IllegalArgumentException("The Runtime has reached the twin template launch limit.");
    }
    if (preview.hierarchical() != (template.parent() != null))
      throw new IllegalStateException("The template parent registration is incomplete.");
    if (template.parent() != null) {
      if (request.bounds() != null)
        throw new IllegalArgumentException("A hierarchical template inherits its parent's extent.");
      var extent = Geometry.create(template.parent().geometry());
      var prepared = new Prepared(owner, null, template.supplier(), null, source, List.of(), extent, null, preview);
      return start(id, identity, template, null, prepared, extent, user);
    }
    var declarations = source.root() == null ? List.<KlabStatement>of() : List.copyOf(source.root().getStatements());
    GridAlignment grid = null;
    for (var step : preview.initialization().steps()) {
      if (step.kind() == DigitalTwinInitialization.Kind.GRID) {
        grid = GridAlignmentSupport.decode((KimSymbolDefinition) declarations.get(step.declaration() - 1),
            template.supplier());
        break;
      }
    }
    var prepared = new Prepared(owner, null, template.supplier(), null, source, declarations,
        preview.geometry() == null ? Geometry.EMPTY : Geometry.create(preview.geometry()), grid, preview);
    return start(id, identity, template, null, prepared, geometry(prepared, request.bounds()), user);
  }

  private Template availableTemplate(String id) {
    var template = readTemplate(id);
    if (template == null || template.withdrawn()) throw new IllegalArgumentException("The template is unavailable.");
    return template;
  }

  private TwinDeployment.Status start(String id, String planIdentity, Template launch, String registrationId,
      Prepared prepared, Geometry geometry, ServiceUserScope user) {
    var session = deploymentSession(user);
    if (runtime.getScopeManager().getScope(session.getId(), ServiceSessionScope.class) == null)
      runtime.declareSessionScope(session, user, null);
    var twin = session.getId() + (registrationId == null ? "." : ".base-") + UUID.randomUUID();
    var journal = new Journal(owner(user), planIdentity, twin,
        new TwinDeployment.Status(id, TwinDeployment.State.INITIALIZING, List.of(), null, null,
            prepared.source().retained()), launch == null ? null : launch.id(), registrationId);
    write(journal);
    active.put(id, journal);
    var parent = launch == null ? null : launch.parent();
    // Template jobs are bounded by MAX_INITIALIZING_INSTANCES. On JDK 21, several virtual
    // threads waiting for the Runtime monitor can pin every carrier needed by a graph write.
    Thread.Builder worker = launch == null ? Thread.ofVirtual() : Thread.ofPlatform().daemon(true);
    worker.name("twin-deploy-" + id)
        .start(() -> initialize(journal, prepared, geometry, session, user, parent));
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
    return launchStatus(reconcile(journal));
  }

  private TwinDeployment.Status launchStatus(Journal journal) {
    var status = journal.status();
    if (journal.templateId() != null && status.state() == TwinDeployment.State.READY
        && !runtime.getMainKnowledgeGraph().isPublishedDeployment(journal.twin())) {
      return new TwinDeployment.Status(status.id(), TwinDeployment.State.FAILED, status.completed(), null,
          "This twin expired. Open the template again to create a new twin.", status.retained());
    }
    return status;
  }

  private void initialize(Journal journal, Prepared prepared, Geometry geometry, ServiceSessionScope session,
                          ServiceUserScope user, Parent parent) {
    var definition = prepared.source().definition();
    var plan = prepared.preview().initialization();
    var source = new TwinDeployment.Source(prepared.source().project(), prepared.source().revision(),
        prepared.supplier(), plan.rootPresent() ? plan.rootNamespace() : null, geometry.encode(), null, true,
        prepared.source().retained(), null, journal.templateId(), parent == null ? null : parent.id(),
        prepared.preview().dependencies());
    boolean buildingParent = journal.registrationId() != null;
    var builder = DigitalTwin.Configuration.builder().id(journal.twin()).name(prepared.preview().name())
        .owner(user.getUser().getUsername()).description(definition.description())
        .serviceId(runtime.serviceId()).persistence(buildingParent ? Persistence.EXPLICIT_ACTION : prepared.preview().persistence())
        .accessRights(ResourcePrivileges.create(user));
    if (!buildingParent && prepared.preview().idleTimeoutMinutes() != null)
      builder.timeout(prepared.preview().idleTimeoutMinutes(), TimeUnit.MINUTES);
    var configuration = (ConfigurationImpl) builder.build();
    configuration.deploymentSource(source);
    ServiceContextScope context = null;
    var completed = new ArrayList<String>();
    String step = "context creation";
    try {
      context = new ServiceContextScope(session, configuration, user.getUser());
      context.setHostServiceId(runtime.serviceId());
      runtime.declareContextScope(context, session, user);
      context.setDeploymentAccess(UUID.randomUUID().toString());
      runtime.getScopeManager().registerInitializingTwin(context);
      var execution = context.forRequest(user).withResolutionConstraints(ResolutionConstraint.of(
          ResolutionConstraint.Type.DoNotCreateDefaultObserver, true));
      Observation observer = parent == null || parent.observer() == null ? null : execution.getObservation(parent.observer());
      if (parent != null && parent.observer() != null && observer == null)
        throw new IllegalStateException("The template's observer is unavailable.");
      boolean observerPrepared = parent != null || plan.steps().stream()
          .anyMatch(candidate -> candidate.kind() == DigitalTwinInitialization.Kind.OBSERVER);
      var steps = parent == null ? plan.steps() : List.<DigitalTwinInitialization.Step>of();
      for (var initialization : steps) {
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
      if (buildingParent) publishParent(journal, prepared, ready);
      else runtime.getMainKnowledgeGraph().publishDeployment(journal.twin(), ready, definition.publicationDraft(),
          journal.templateId() == null ? null : journal.owner());
      if (journal.templateId() != null) runtime.templateInstancePublished();
      configuration.deploymentSource(ready);
      ((ConfigurationImpl) context.getDigitalTwin().getOptions()).deploymentSource(ready);
      context.setDeploymentAccess(null);
      execution.setDeploymentAccess(null);
      runtime.getScopeManager().registerScope(context);
      ((DigitalTwinImpl) context.getDigitalTwin()).connectObservationBehaviors(execution, false);
      finish(journal, TwinDeployment.State.READY, completed, null);
    } catch (RuntimeException failure) {
      try {
        if (published(journal)) {
          finish(journal, TwinDeployment.State.READY, completed, null);
        } else {
          if (buildingParent && runtime.getMainKnowledgeGraph().isTemplateParent(journal.twin()))
            discardParent(journal.twin());
          else if (context != null && context.getDigitalTwin() != null) context.close();
          else discard(journal);
          finish(journal, TwinDeployment.State.FAILED, completed, step + ": " + failure.getMessage());
        }
      } finally {
        synchronized (this) { active.remove(journal.status().id()); }
      }
    } finally {
      runtime.getScopeManager().releaseInitializingTwin(journal.twin());
    }
  }

  private synchronized void publishParent(Journal journal, Prepared prepared, TwinDeployment.Source source) {
    var id = journal.registrationId();
    var graph = runtime.getMainKnowledgeGraph();
    graph.stageTemplateParent(journal.twin(), id, source, prepared.source().definition().publicationDraft());
    // The atomic registry replacement is the commit point. Startup can finish activation.
    var parent = new Parent(journal.twin(), source.geometry(), source.observer(), true);
    var snapshot = new TwinDeployment.LocalSource(source.project(), source.revision(),
        prepared.source().definition(), null, source.retained());
    writeTemplate(new Template(id, journal.owner(), prepared.supplier(), snapshot,
        prepared.preview(), false, journal.status().id(), null, parent));
    graph.activateTemplateParent(parent.id());
  }

  private boolean published(Journal journal) {
    if (journal.registrationId() == null)
      return runtime.getMainKnowledgeGraph().isPublishedDeployment(journal.twin());
    var current = readTemplate(journal.registrationId());
    if (current == null || !journal.status().id().equals(current.confirmation()) || current.parent() == null
        || !journal.twin().equals(current.parent().id())) return false;
    var graph = runtime.getMainKnowledgeGraph();
    if (current.parent().live()) graph.activateTemplateParent(journal.twin());
    return graph.isTemplateParent(journal.twin());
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
    var graph = runtime.getMainKnowledgeGraph();
    var missingOwners = graph.templateOwnersMissing();
    var owners = new ArrayList<Map<String, String>>();
    try (var journals = Files.list(directory)) {
      for (var path : journals.filter(file -> file.getFileName().toString().endsWith(".json")).toList()) {
        var name = path.getFileName().toString();
        try {
          var journal = find(name.substring(0, name.length() - 5));
          if (journal != null) {
            var recovered = reconcile(journal);
            if (recovered.templateId() != null && recovered.status().state() == TwinDeployment.State.READY
                && missingOwners.contains(recovered.twin())) {
              owners.add(Map.of("id", recovered.twin(), "template", recovered.templateId(), "owner", recovered.owner()));
            }
          }
        } catch (RuntimeException failure) {
          org.integratedmodelling.common.logging.Logging.INSTANCE.error(
              "Could not reconcile digital twin deployment " + name, failure);
        }
      }
    } catch (IOException failure) {
      throw new UncheckedIOException("Cannot recover deployment journals.", failure);
    }
    graph.restoreTemplateOwners(owners);
    // A published living parent is a durable user twin, even after retirement. Never collect it.
    // Only collect provisional or legacy sealed roots before any launch can be linking.
    if (active.isEmpty()) graph.unreferencedTemplateParents().forEach((id, registration) -> {
      var template = readTemplate(registration);
      if (template == null || template.withdrawn() || template.parent() == null
          || !id.equals(template.parent().id())) discardParent(id);
    });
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
    String route = journal.registrationId() == null ? "/dt/" + journal.twin() : "/dt-templates/" + journal.registrationId();
    return new Journal(journal.owner(), journal.plan(), journal.twin(), new TwinDeployment.Status(
        journal.status().id(), state, List.copyOf(completed),
        state == TwinDeployment.State.READY ? runtime.getUrl() + route : null, error,
        journal.status().retained()), journal.templateId(), journal.registrationId());
  }

  private Journal reconcile(Journal journal) {
    if (journal.status().state() != TwinDeployment.State.INITIALIZING
        || active.containsKey(journal.status().id())) return journal;
    boolean ready = published(journal);
    if (!ready) discard(journal);
    var recovered = updated(journal, ready ? TwinDeployment.State.READY : TwinDeployment.State.FAILED,
        journal.status().completed(), ready ? null : "Runtime stopped during initialization. Prepare a fresh deployment.");
    write(recovered);
    return recovered;
  }

  private void discard(Journal journal) {
    if (journal.registrationId() != null && runtime.getMainKnowledgeGraph().isTemplateParent(journal.twin())) {
      discardParent(journal.twin());
      return;
    }
    if (!runtime.getMainKnowledgeGraph().isProvisionalDeployment(journal.twin())) return;
    runtime.deleteInactiveTwin(DigitalTwin.Configuration.builder().id(journal.twin())
        .persistence(org.integratedmodelling.klab.api.scope.Persistence.EXPLICIT_ACTION).build());
  }

  private void discardParent(String id) {
    if (runtime.getMainKnowledgeGraph().releaseTemplateParent(id))
      runtime.deleteInactiveTwin(DigitalTwin.Configuration.builder().id(id)
          .persistence(Persistence.EXPLICIT_ACTION).build());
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
    writeRecord(directory.resolve(journal.status().id() + ".json"), journal);
  }

  private Path templatePath(String id) {
    return directory.resolve("templates").resolve(id + ".json");
  }

  private synchronized void writeTemplate(Template template) {
    var previous = readTemplate(template.id());
    writeRecord(templatePath(template.id()), template);
    registryRevision++;
    if (previous != null && previous.parent() != null && previous.parent().live()
        && (template.withdrawn() || !previous.parent().equals(template.parent()))) {
      runtime.getMainKnowledgeGraph().retireTemplateParent(previous.parent().id());
    }
  }

  private synchronized Template readTemplate(String id) {
    if (id == null || !id.matches("[0-9a-f-]{36}")) return null;
    var path = templatePath(id);
    try {
      return Files.exists(path) ? JSON.readValue(path.toFile(), Template.class) : null;
    } catch (IOException failure) {
      throw new UncheckedIOException("Cannot read the template registration.", failure);
    }
  }

  private void writeRecord(Path path, Object record) {
    try {
      Files.createDirectories(path.getParent());
      var temporary = Files.createTempFile(path.getParent(), "deployment-", ".tmp");
      try {
        JSON.writeValue(temporary.toFile(), record);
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
