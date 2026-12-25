package org.integratedmodelling.klab.services.resources;

import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.google.common.collect.Sets;
import java.io.File;
import java.io.FileFilter;
import java.io.Serializable;
import java.net.URL;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import org.integratedmodelling.common.data.SerializingDataBuilder;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.runtime.storage.NumericResourceBuffer;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.services.ResourcesCapabilitiesImpl;
import org.integratedmodelling.common.services.ServiceStartupOptions;
import org.integratedmodelling.common.services.client.engine.SettingsImpl;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.collections.DomainObject;
import org.integratedmodelling.klab.api.documentation.FixtureDocumentation;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.data.RepositoryState;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException;
import org.integratedmodelling.klab.api.exceptions.KlabUnimplementedException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.services.federation.DependencyAccess;
import org.integratedmodelling.klab.services.federation.DependencyProvider;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.TimeInstant;
import org.integratedmodelling.klab.api.knowledge.organization.Project;
import org.integratedmodelling.klab.api.knowledge.organization.Project.Manifest;
import org.integratedmodelling.klab.api.knowledge.organization.ProjectStorage;
import org.integratedmodelling.klab.api.knowledge.organization.Workspace;
import org.integratedmodelling.klab.api.knowledge.organization.impl.ProjectImpl;
import org.integratedmodelling.klab.api.lang.LanguageDescriptor;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.lang.kim.*;
import org.integratedmodelling.klab.api.lang.kim.impl.KimAssetImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KlabDocumentImpl;
import org.integratedmodelling.klab.api.scope.*;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.services.application.ui.UiApplicationLauncher;
import org.integratedmodelling.klab.api.services.resolver.Coverage;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.resources.ModelDiscoveryMode;
import org.integratedmodelling.klab.api.services.resources.PublicationCoordinates;
import org.integratedmodelling.klab.api.services.resources.ResourceInfo;
import org.integratedmodelling.klab.api.services.resources.GitHubShare;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.TableDraft;
import org.integratedmodelling.klab.api.services.resources.FeatureProjection;
import org.integratedmodelling.klab.api.services.resources.ResourceTransport;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.resources.adapters.ResourceAdapter;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.api.services.resources.workflow.Flow;
import org.integratedmodelling.klab.api.services.resources.workflow.Workflow;
import org.integratedmodelling.klab.api.services.resources.workflow.WorkflowBehavior;
import org.integratedmodelling.klab.api.services.resources.workflow.WorkflowParticipant;
import org.integratedmodelling.klab.api.services.resources.workflow.WorkflowRole;
import org.integratedmodelling.klab.api.services.resources.workflow.impl.FlowImpl;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.extension.AdapterDescriptor;
import org.integratedmodelling.klab.api.services.runtime.extension.Extensions;
import org.integratedmodelling.klab.api.services.runtime.extension.Instance;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.indexing.ResourceIndexer;
import org.integratedmodelling.klab.resources.FileProjectStorage;
import org.integratedmodelling.klab.resources.ResourcesKBox;
import org.integratedmodelling.klab.runtime.language.ModelValidationGate;
import org.integratedmodelling.klab.runtime.language.LanguageAdapter;
import org.integratedmodelling.klab.runtime.libraries.DataflowAdapter;
import org.integratedmodelling.klab.services.base.BaseService;
import org.integratedmodelling.klab.services.resources.lang.ConceptCodelistBuilder;
import org.integratedmodelling.klab.services.resources.library.ResourceLicensePresets;
import org.integratedmodelling.klab.services.resources.persistence.ModelCatalog;
import org.integratedmodelling.klab.services.resources.persistence.ModelCatalogs;
import org.integratedmodelling.klab.services.resources.persistence.ResourcesDatabaseManager;
import org.integratedmodelling.klab.services.resources.persistence.ModelReference;
import org.integratedmodelling.klab.services.resources.storage.ResourceManager;
import org.integratedmodelling.klab.services.resources.storage.WorkspaceManager;
import org.integratedmodelling.klab.services.resources.workflow.WorkflowManager;
import org.integratedmodelling.klab.services.resources.workflow.WorkflowChanges;
import org.integratedmodelling.klab.utilities.Utils;
import org.integratedmodelling.languages.validation.LanguageValidationScope;
import org.jgrapht.Graph;
import org.jgrapht.graph.DefaultDirectedGraph;
import org.jgrapht.graph.DefaultEdge;
import org.jgrapht.traverse.TopologicalOrderIterator;
import org.springframework.stereotype.Service;

@Service
public class ResourcesProvider extends BaseService implements ResourcesService, DependencyProvider {

  @Override public TwinDelegation.Kind dependencyKind() { return TwinDelegation.Kind.MODEL; }

  /** Return only the named statement. Other private statements contribute to the namespace hash locally. */
  @Override public DependencyProvider.Read readDependency(TwinDelegation.DependencyRead read, UserScope subject) {
    var asset = read.dependency();
    if (asset.kind()!=dependencyKind() || !serviceId().equals(asset.provider())) throw DependencyAccess.denied();
    var source = authorizedDependencyModel(asset.name(),subject);
    var saved = workspaceManager.getNamespace(source.getNamespace());
    if (saved==null || !source.getProjectName().equals(saved.getProjectName())) throw DependencyAccess.denied();
    String serialized = Utils.Json.asString(saved);
    if (!asset.revision().equals(ModelValidationGate.serializedSourceRevision(serialized)))
      throw new TwinComposition.Conflict("The saved model namespace has a different revision");
    var snapshot = read.use()==TwinDelegation.Use.CHECK ? saved : Utils.Json.parseObject(serialized,KimNamespace.class);
    var models = snapshot.getStatements().stream().filter(KimModel.class::isInstance).map(KimModel.class::cast)
        .filter(m -> asset.name().equals(m.getUrn()) && source.getProjectName().equals(m.getProjectName())
            && source.getNamespace().equals(m.getNamespace())).limit(2).toList();
    if (models.size()!=1) throw DependencyAccess.denied();
    var output = read.use()==TwinDelegation.Use.CHECK ? null : models.getFirst();
    var stamp = read.use()==TwinDelegation.Use.PREPARE ? publishedModel(namespaceModelIndex,snapshot,asset.name()) : null;
    return new DependencyProvider.Read(new TwinDelegation.DependencyReply(asset,output,null,null,stamp),current -> {
      var authorized = authorizedDependencyModel(asset.name(),current);
      if (!source.getProjectName().equals(authorized.getProjectName()) || !source.getNamespace().equals(authorized.getNamespace()))
        throw DependencyAccess.denied();
    });
  }

  /** forTransport strips authored admission metadata and attaches only the matching Resources catalog publication. */
  static TwinDelegation.ModelPublication publishedModel(NamespaceModelIndex index,KimNamespace namespace,String model) {
    var installed = index.forTransport(namespace);
    String encoded = installed.getMetadata().get(ResourcesService.NAMESPACE_ADMISSION_METADATA,String.class);
    if (encoded==null || installed.getSourceCode()==null || installed.getSourceCode().isBlank())
      throw new TwinComposition.Conflict("The named model has no matching published admission");
    var admission = Utils.Json.parseObject(encoded,ModelValidationGate.NamespaceAdmission.class);
    var validation = Utils.Json.parseObject(admission.response(),
        org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse.class);
    var request = org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest.of(installed,
        Long.toString(installed.getLastUpdateTimestamp()));
    String hash = admission.modelHashes().get(model);
    if (!ModelValidationGate.SOURCE_ADMISSION_CONTRACT.equals(admission.sourceContract()) || !validation.valid()
        || !validation.matches(request,validation.getKnowledgeRevision()) || !validation.isSourceSemanticsComplete() || hash==null
        || !Objects.equals(admission.semanticFingerprint(),validation.getSemanticContentFingerprint()))
      throw new TwinComposition.Conflict("The named model requires a current, concrete catalog publication");
    return new TwinDelegation.ModelPublication(validation.getDocumentVersion(),validation.getSourceHash(),admission.reasonerId(),
        admission.semanticFingerprint(),hash,installed.isScenario(),installed.getResolutionCriteria());
  }

  private KimModel authorizedDependencyModel(String name, UserScope subject) {
    if (!(workspaceManager.modelSource(name) instanceof KimModel model) || !name.equals(model.getUrn())
        || model.getNamespace()==null || model.getProjectName()==null) throw DependencyAccess.denied();
    String workspace = workspaceManager.getWorkspaceForProject(model.getProjectName());
    if (workspace == null || !canReadWorkspaceProject(workspace,model.getProjectName(),subject)) throw DependencyAccess.denied();
    var modelInfo = resourcesKbox.getStatus(name,null);
    if (modelInfo!=null && modelInfo.getRights()!=null && !modelInfo.getRights().checkAuthorization(subject))
      throw DependencyAccess.denied();
    return model;
  }

  /** Retain project synchronization problems in the notifications exposed by service status. */
  public void reportProjectSynchronization(Notification notification) {
    serviceNotifications().add(notification);
    if (notification.getLevel() == Notification.Level.Error) serviceScope().error(notification.getMessage());
    else serviceScope().warn(notification.getMessage());
  }

  // this is for URNs that represent inline resources from namespace defines
  private static final String TEMPORARY_NODE_NAME = "temporary";
  // this for URNs that identify resources. Leaving space for other URN catalogs in the future.
  private static final String TEMPORARY_CATALOG_NAME = "resources";

  private final String hardwareSignature = Utils.Names.getHardwareId();
  private final WorkspaceManager workspaceManager;
  private final ResourcesKBox resourcesKbox;
  private final ResourcesDatabaseManager resourcesDatabase;
  private final ResourceManager resourceManager;
  private final ResourceLicensePresets resourceLicensePresets;
  private final WorkflowManager workflowManager;
  private AtomicBoolean semanticSearchAvailable = new AtomicBoolean(false);
  private NamespaceModelIndex namespaceModelIndex = new NamespaceModelIndex();

  /** Caches for concepts and observables. */
  private LoadingCache<String, KimConcept> concepts =
      CacheBuilder.newBuilder()
          .maximumSize(500)
          // .expireAfterAccess(10, TimeUnit.MINUTES)
          .build(
              new CacheLoader<String, KimConcept>() {
                public KimConcept load(String key) {
                  return resolveConceptInternal(key);
                }
              });

  /** Caches for concepts and observables. */
  private LoadingCache<String, KimObservable> observables =
      CacheBuilder.newBuilder()
          .maximumSize(500)
          // .expireAfterAccess(10, TimeUnit.MINUTES)
          .build(
              new CacheLoader<String, KimObservable>() {
                public KimObservable load(String key) {
                  return resolveObservableInternal(key);
                }
              });

  /** Switchable semantic model catalog; resource/workflow storage remains in ResourcesKBox. */
  private ModelCatalog kbox;
  private volatile org.integratedmodelling.klab.services.resources.workflow.ReviewNotificationWorker reviewNotificationWorker;
  private volatile org.integratedmodelling.klab.services.resources.workflow.ReviewArchiveWorker reviewArchiveWorker;

  // set to true when the connected reasoner becomes operational
  //  private boolean semanticSearchAvailable = false;
  /*
   * "fair" read/write lock to ensure no reading during updates
   */
  private final ReadWriteLock updateLock = new ReentrantReadWriteLock(true);
  private Thread lspThread;

  @SuppressWarnings("unchecked")
  public ResourcesProvider(ServiceScope scope, ServiceStartupOptions options) {

    super(scope, Type.RESOURCES, options);
    long phaseStart = Boolean.getBoolean("klab.resources.traceStartup") ? System.nanoTime() : 0L;
    try {
      var directory = getConfigurationDirectory(options).toPath();
      this.resourceLicensePresets =
          new ResourceLicensePresets(directory.resolve("resource-license-catalog.json"));
      this.resourcesDatabase = new ResourcesDatabaseManager(directory,
          isLocal(), () -> org.integratedmodelling.klab.indexing.ResourceIndexer.create(
              directory.resolve("index/resources").toFile()));
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException("Cannot initialize Resources persistence", e);
    }
    this.resourcesKbox = resourcesDatabase.kbox();
    phaseStart = startupPhase(phaseStart, "persistence");
    this.workspaceManager =
        new WorkspaceManager(
            scope, getStartupOptions(), this, this.resourcesKbox, this::resolveRemoteProject);
    phaseStart = startupPhase(phaseStart, "workspace");
    this.resourcesDatabase.setWorkspaceMonitor(workspaceManager);
    this.resourceManager = new ResourceManager(this.resourcesKbox, this);
    this.workflowManager = new WorkflowManager(this.resourcesKbox, resourceReviewEnabled());
    workspaceManager.setDocumentDeletionListener((project, changes) ->
        workflowManager.removeDeletedDocumentFlows(project, workspaceManager.getWorkspaceForProject(project),
            changes, null, workspaceManager.missingWorkspaceTargets()));
    ((SettingsImpl) settings())
        .setExecutionHandler(
            Setting.RESET_ALL_GIT_PROJECTS,
            request -> workspaceManager.resetAllGitProjects());

    setComponentRegistry();
    workflowManager.setBehaviorBridge(
        new org.integratedmodelling.klab.services.resources.workflow.WorkflowBehaviorBridge(
            () ->
                org.integratedmodelling.klab.runtime.kactors.compiler.AgentCompiler
                    .componentResolver(getComponentRegistry()),
            owner -> getScopeManager().getScope(owner, UserScope.class),
            () -> org.integratedmodelling.klab.services.resources.workflow.WorkflowBehaviorBridge
                .bundledOntologyReview(source -> workspaceManager.parseAsset(source,
                    org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior.class))));

    ServiceConfiguration.INSTANCE.setMainService(this);
    phaseStart = startupPhase(phaseStart, "workflowAndRegistry");

    var index = getConfigurationDirectory(options).toPath().resolve("cache/instance-packages.json");
    registerInstances(index, phaseStart != 0L);
    phaseStart = startupPhase(phaseStart, "instanceDiscovery");

    this.kbox = ModelCatalogs.create(this, options);
    phaseStart = startupPhase(phaseStart, "modelCatalog");

    /*
    initialize the plugin system to handle components
     */
    getComponentRegistry()
        .initializeComponents(
            this.workspaceManager.getConfiguration(),
            getConfigurationSubdirectory(options, "components"));
    phaseStart = startupPhase(phaseStart, "components");

    // load predefined runtime libraries
    getComponentRegistry()
        .loadExtensions(
            "org.integratedmodelling.klab.runtime.libraries",
            "org.integratedmodelling.klab.services.resources.library");
    startupPhase(phaseStart, "extensions");
  }

  private void registerInstances(java.nio.file.Path index, boolean trace) {
    String[] packages;
    try {
      var result = InstanceDiscovery.discover(index, new io.github.classgraph.ClassGraph());
      if (trace) {
        Logging.INSTANCE.info("RESOURCES_INSTANCES artifacts=" + result.artifacts()
            + " reused=" + result.reused() + " classFilesRead=" + result.classFilesRead()
            + " bytesHashed=" + result.bytesHashed() + " packages=" + result.packages().size());
      }
      if (result.packages().isEmpty()) return;
      packages = result.packages().toArray(String[]::new);
    } catch (java.io.IOException | RuntimeException failure) {
      // No handler has run yet. Recover the original all-package discovery on any scan failure.
      Logging.INSTANCE.warn("Cannot index instance annotations, scanning the full classpath", failure);
      packages = new String[0];
    }
    scanPackages(
        (annotation, annotated) -> {
          if (!LanguageAdapter.INSTANCE.registerInstanceClass(annotation, annotated)) {
            Logging.INSTANCE.error(
                "Configuration error: multiple definitions, cannot redefine instance"
                    + " "
                    + "implementation "
                    + annotation.value());
            serviceNotifications()
                .add(
                    Notification.create(
                        "Configuration error: multiple definitions, "
                            + "cannot redefine instance"
                            + " "
                            + "implementation "
                            + annotation.value(),
                        Notification.Level.Error));
          }
        },
        Instance.class, packages);
  }

  private static long startupPhase(long start, String phase) {
    if (start == 0L) return 0L;
    long elapsed = System.nanoTime() - start;
    Logging.INSTANCE.info("RESOURCES_STARTUP phase=" + phase + " elapsedNanos=" + elapsed);
    return System.nanoTime();
  }

  public Project resolveRemoteProject(String projectId) {
    // TODO
    System.out.println("TODO resolve external project " + projectId);
    return null;
  }

  @Override
  public Workflow getWorkflow(String workflowId, UserScope scope) {
    return workflowManager.getWorkflow(workflowId, scope);
  }

  @Override
  public Flow createFlow(String workflowId, Flow.State initialState, UserScope scope) {
    return withFlowTarget(initialState, scope, () -> workflowManager.createFlow(workflowId, initialState, scope));
  }

  @Override
  public Flow initializeFlow(
      String workflowId, Flow.InitializationRequest request, UserScope scope) {
    if (request == null)
      throw new KlabIllegalArgumentException("An initialization request is required");
    return withFlowTarget(request.getInitialState(), scope, () -> workflowManager.initializeFlow(workflowId, request, scope));
  }

  private synchronized Flow withFlowTarget(Flow.State initial, UserScope scope, Supplier<Flow> create) {
    // Deletion must not run between checking the target and storing the flow.
    validateFlowTarget(initial, scope);
    return create.get();
  }

  /** Resolve the target before creating persistent workflow/catalog records for it. */
  @SuppressWarnings({"rawtypes", "unchecked"})
  private void validateFlowTarget(Flow.State initialState, UserScope scope) {
    if (initialState == null
        || initialState.getAssetUrn() == null
        || initialState.getAssetUrn().isBlank()
        || initialState.getAssetType() == null) {
      throw new KlabIllegalArgumentException(
          "A flow must identify an existing target asset URN and knowledge class");
    }
    Class targetClass = initialState.getAssetType().getAssetClass();
    KlabAsset target = null;
    boolean targetExists;
    switch (initialState.getAssetType()) {
      case COMPONENT -> {
        var coordinates = Version.splitVersion(initialState.getAssetUrn());
        targetExists =
            getComponentRegistry().getComponent(coordinates.getFirst(), coordinates.getSecond())
                != null;
      }
      case PROJECT -> {
        target = workspaceManager.getProject(initialState.getAssetUrn());
        targetExists = target != null;
      }
      case WORKSPACE -> {
        target = workspaceManager.getWorkspace(initialState.getAssetUrn());
        targetExists = target != null;
      }
      case RESOURCE -> {
        if (!resourceReviewEnabled())
          throw new KlabResourceAccessException("Resource review requires a remote Resources service with a service certificate");
        target = resourcesKbox.getResource(initialState.getAssetUrn(), Version.ANY_VERSION);
        targetExists = target != null;
      }
      default -> {
        target =
            targetClass == null
                ? null
                : (KlabAsset) retrieve(initialState.getAssetUrn(), targetClass, scope);
        targetExists = target != null;
      }
    }
    if (!targetExists) {
      throw new KlabIllegalArgumentException(
          "Unknown workflow target "
              + initialState.getAssetUrn()
              + " as "
              + initialState.getAssetType());
    }
    String permissionsOwnerUrn =
        switch (initialState.getAssetType()) {
          case COMPONENT, PROJECT, WORKSPACE, RESOURCE -> initialState.getAssetUrn();
          default ->
              target instanceof KlabDocument<?> document
                  ? document.getProjectName()
                  : target instanceof KlabStatement statement ? statement.getProjectName() : null;
        };
    if (permissionsOwnerUrn == null || permissionsOwnerUrn.isBlank()) {
      throw new KlabIllegalArgumentException(
          "Cannot determine the first-class permissions owner for " + initialState.getAssetUrn());
    }
    var ownerInfo = resourcesKbox.getStatus(permissionsOwnerUrn, Version.ANY_VERSION);
    if (ownerInfo == null) {
      throw new KlabIllegalStateException(
          "Missing ResourceInfo for workflow target permissions owner " + permissionsOwnerUrn);
    }
    boolean canAccess = initialState.getAssetType() == KnowledgeClass.RESOURCE
        ? catalogPermissions(ownerInfo, scope).contains(CRUDOperation.READ)
        : ownerInfo.getRights() == null || ownerInfo.getRights().checkAuthorization(scope);
    if (!canAccess) {
      throw new KlabResourceAccessException(
          "Workflow access denied by " + permissionsOwnerUrn + " permissions");
    }
    initialState.setPermissionsOwnerUrn(permissionsOwnerUrn);
  }

  @Override
  public Flow getFlow(String flowId, UserScope scope) {
    return workflowManager.getFlow(flowId, scope);
  }

  @Override
  public org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.View getReviewCycles(
      String flowId, UserScope scope) {
    return workflowManager.getReviewCycles(flowId, scope);
  }

  @Override
  public org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.View reviewCycle(
      String flowId, org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.Command command,
      UserScope scope) {
    var result = workflowManager.reviewCycle(flowId, command, scope);
    if (command.operation() == org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.Operation.CLOSE_CYCLE) {
      // Closure is already committed. Never turn a Git/queue failure into a failed closure response.
      try { archiveReviewCycle(flowId, command.cycleId(), scope); }
      catch (RuntimeException deferred) { Logging.INSTANCE.warn("Review digest deferred; closure remains committed"); }
    } else if (command.operation() == org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.Operation.ENTER_COALESCING) {
      for (var cycle : result.cycles()) if (Objects.equals(cycle.closedFlowRevision(), result.revision())) {
        try { archiveReviewCycle(flowId, cycle.id(), scope); }
        catch (RuntimeException deferred) { Logging.INSTANCE.warn("Review digest deferred; closure remains committed"); }
      }
    }
    return result;
  }

  /** Fresh request authority, one frozen cycle and its actual server-owned ontology project.
   * No paths, public base URLs, commit identities or contribution text are accepted from callers. */
  public org.integratedmodelling.klab.services.resources.workflow.ReviewArchiveWorker.Status archiveReviewCycle(
      String flowId, String cycleId, UserScope scope) {
    var intent = workflowManager.requireReviewArchiveIntent(flowId, cycleId, scope);
    if (reviewArchiveWorker == null) return new org.integratedmodelling.klab.services.resources.workflow.ReviewArchiveWorker.Status(
        "PENDING", false, null, null, null);
    return reviewArchiveWorker.attempt(intent, (job, operation) -> {
      workflowManager.requireReviewArchiveIntent(job.flowId(), job.cycleId(), scope);
      workspaceManager.withReviewArchiveProject(job, scope, operation);
    });
  }

  public org.integratedmodelling.klab.services.resources.workflow.ReviewArchiveWorker.Status reviewArchiveStatus(
      String flowId, String cycleId, UserScope scope) {
    var intent = workflowManager.requireReviewArchiveIntent(flowId, cycleId, scope);
    return reviewArchiveWorker == null ? new org.integratedmodelling.klab.services.resources.workflow.ReviewArchiveWorker.Status(
        "PENDING", false, null, null, null) : reviewArchiveWorker.status(intent);
  }

  @Override
  public byte[] getReviewArtifact(String flowId, String cycleId, String attachmentId, UserScope scope) {
    return workflowManager.getReviewArtifact(flowId, cycleId, attachmentId, scope);
  }

  @Override
  public boolean deleteFlow(String flowId, UserScope scope) {
    return workflowManager.deleteFlow(flowId, scope);
  }

  @Override
  public synchronized Flow reopenFlow(String flowId, UserScope scope) {
    var missing = workspaceManager.missingWorkspaceTargets();
    return workflowManager.reopenFlow(flowId, scope, flow -> {
      if (flow.getAssetType() != KnowledgeClass.RESOURCE) return !missing.test(flow);
      var status = resourcesKbox.getStatus(flow.getAssetUrn(), null);
      return status != null && status.getKnowledgeClass() == KnowledgeClass.RESOURCE;
    });
  }

  @Override
  public List<Flow> getFlows(boolean includeClosed, UserScope scope) {
    return workflowManager.listFlows(includeClosed, scope);
  }

  public List<WorkflowManager.CatalogEntry> workflowCatalog(UserScope scope) {
    var entries = workflowManager.catalog(scope);
    boolean administrator = isAllowed(CRUDOperation.ADMINISTER, scope);
    if (!administrator && !isAllowed(CRUDOperation.READ, scope)) return entries;
    var urns = entries.stream().filter(entry -> entry.assetType() == KnowledgeClass.RESOURCE)
        .map(WorkflowManager.CatalogEntry::assetUrn).collect(Collectors.toSet());
    if (urns.isEmpty()) return entries;
    var labels = new HashMap<String, String>();
    for (var header : resourcesKbox.getResourceHeaders(urns)) {
      if (header.getKnowledgeClass() == KnowledgeClass.RESOURCE
          && canReadCatalogResource(header, scope, administrator)) {
        var label = ResourceCatalog.displayLabel(header.getMetadata());
        if (label != null) labels.put(header.getUrn(), label);
      }
    }
    return entries.stream().map(entry -> entry.assetType() == KnowledgeClass.RESOURCE
            && labels.containsKey(entry.assetUrn()) ? entry.withAssetLabel(labels.get(entry.assetUrn())) : entry)
        .toList();
  }

  public WorkflowManager.Workbench workflowWorkbench(String id, UserScope scope) {
    return workflowManager.workbench(id, scope);
  }

  public org.integratedmodelling.klab.api.services.resources.workflow.ProposalReview.Candidate workflowSubmissionCandidate(
      String flow, String stage, String proposal, String ontology, long revision, UserScope scope) {
    return workflowManager.submissionCandidate(flow, stage, proposal, ontology, revision, scope);
  }

  public List<WorkflowManager.StartOption> workflowStartOptions(
      String assetUrn, KlabAsset.KnowledgeClass type, UserScope scope) {
    return workflowManager.startOptions(assetUrn, type, scope);
  }

  public WorkflowChanges.Subscription subscribeWorkflowChanges(String urn, KnowledgeClass type) {
    return workflowManager.subscribe(urn, type);
  }

  public boolean canStartResourceWorkflow(String urn, UserScope scope) {
    if (!resourceReviewEnabled()) return false;
    var permissions = catalogPermissions(resourcesKbox.getStatus(urn, null), scope);
    return permissions.contains(CRUDOperation.UPDATE) || permissions.contains(CRUDOperation.ADMINISTER);
  }

  public boolean projectCommunityReview(String project) {
    var info = resourcesKbox.getStatus(project, null);
    return info != null && info.isCommunityReview();
  }

  public record DiscussionAccess(boolean canComment, boolean canModerate, boolean canStartWorkflow,
                                 boolean workflowActive, List<String> workflows) {}

  public DiscussionAccess discussionAccess(String project, KlabDocument<?> document, UserScope scope) {
    var actor = WorkflowParticipant.from(scope);
    if (!actor.isAuthenticated() || !canProjectOperation(project, CRUDOperation.READ, scope))
      return new DiscussionAccess(false, false, false, false, List.of());
    var projectInfo = resourcesKbox.getStatus(project, null);
    var documentInfo = document == null ? null : resourcesKbox.getStatus(document.getUrn(), null);
    var type = document == null ? null : KlabAsset.classify(document);
    var workflow = workflowManager.discussionAccess(project, document == null ? null : document.getUrn(), type, scope);
    boolean administrator = canAdministerProjectSettings(scope);
    boolean canEdit = canEditProject(project, scope);
    boolean editor = canEdit || workflow.editor();
    boolean open = projectInfo != null && projectInfo.underCommunityReview()
        || documentInfo != null && documentInfo.getKnowledgeClass() == type && documentInfo.underCommunityReview();
    boolean canStartWorkflow = canEdit || administrator;
    return new DiscussionAccess(open || administrator || workflow.contributor(), editor || administrator,
        canStartWorkflow, canStartWorkflow && workflow.workflowActive(), workflow.workflows());
  }

  public List<org.integratedmodelling.klab.api.services.resources.CommentThread> commentThreads(String project) {
    return resourcesKbox.commentThreads(project);
  }

  public boolean putCommentThread(org.integratedmodelling.klab.api.services.resources.CommentThread thread, long expectedVersion) {
    return resourcesKbox.putCommentThread(thread, expectedVersion);
  }

  public List<WorkflowManager.FlowReference> getFlowReferences(UserScope scope) {
    return workflowManager.listFlowReferences(scope);
  }

  @Override
  public Flow.State createFlowState(String flowId, Flow.State state, UserScope scope) {
    return workflowManager.createState(flowId, state, scope);
  }

  @Override
  public Flow.State updateFlowState(
      String flowId, String stateId, Flow.State state, UserScope scope) {
    return workflowManager.updateState(flowId, stateId, state, scope);
  }

  @Override
  public Flow updateFlowStateDetails(String flowId, String stateId, Flow.StateDetailsUpdate update, UserScope scope) {
    return workflowManager.updateStateDetails(flowId, stateId, update, scope);
  }

  @Override
  public boolean deleteFlowState(String flowId, String stateId, UserScope scope) {
    return workflowManager.deleteState(flowId, stateId, scope);
  }

  @Override
  public List<WorkflowBehavior.AvailableAction> getFlowActions(
      String flowId, String stateId, UserScope scope) {
    return workflowManager.getActions(flowId, stateId, scope);
  }

  @Override
  public Flow executeFlowAction(
      String flowId,
      String stateId,
      String actionId,
      WorkflowBehavior.ActionRequest request,
      UserScope scope) {
    return workflowManager.executeAction(flowId, stateId, actionId, request, scope);
  }

  @Override
  public Flow transitionFlow(String flowId, Flow.TransitionRequest request, UserScope scope) {
    return workflowManager.transition(flowId, request, scope);
  }

  @Override
  public Flow.Attachment addFlowAttachment(
      String flowId, String stateId, Flow.AttachmentUpload upload, UserScope scope) {
    return workflowManager.addAttachment(flowId, stateId, upload, scope);
  }

  @Override
  public byte[] getFlowAttachment(String flowId, String attachmentId, UserScope scope) {
    return workflowManager.getAttachment(flowId, attachmentId, scope);
  }

  @Override
  public synchronized boolean initializeService() {
    Logging.INSTANCE.setSystemIdentifier("Resources service: ");
    resourcesDatabase.start();
    if (reviewNotificationWorker == null) {
      try {
        int removed = workflowManager.removeOrphanedFlows(workspaceManager.missingReviewTargets());
        if (removed > 0) Logging.INSTANCE.info("Removed " + removed + " orphaned asset reviews");
      } catch (RuntimeException failure) {
        Logging.INSTANCE.warn("Could not check for orphaned asset reviews at startup", failure);
      }
      reviewNotificationWorker = new org.integratedmodelling.klab.services.resources.workflow.ReviewNotificationWorker(
          resourcesKbox, getConfigurationDirectory(getStartupOptions()).toPath().resolve("private/review-notifications"));
      reviewNotificationWorker.start();
    }
    if (reviewArchiveWorker == null) {
      reviewArchiveWorker = new org.integratedmodelling.klab.services.resources.workflow.ReviewArchiveWorker(
          resourcesKbox, getConfigurationDirectory(getStartupOptions()).toPath().resolve("private/review-archives"));
      reviewArchiveWorker.start();
    }
    return true;
  }

  /** Operational recipient hashes/status only; never a mailbox or message body. */
  public org.integratedmodelling.klab.services.resources.workflow.ReviewNotificationWorker.Health reviewNotificationHealth(
      int limit, UserScope scope) {
    if (scope == null || scope.getUser() == null || !scope.getUser().isAuthenticated()
        || scope.getUser().isAnonymous() || !isAllowed(CRUDOperation.ADMINISTER, scope))
      throw new org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException("Service administration required");
    if (reviewNotificationWorker == null)
      return new org.integratedmodelling.klab.services.resources.workflow.ReviewNotificationWorker.Health(
          "STOPPED", false, null, null, "NOT_INITIALIZED", 0, Map.of(), List.of());
    return reviewNotificationWorker.health(limit);
  }

  public ResourcesDatabaseManager databaseAdministration(UserScope scope) {
    if (scope == null || scope.getUser() == null || !scope.getUser().isAuthenticated()
        || scope.getUser().isAnonymous() || !isAllowed(CRUDOperation.ADMINISTER, scope)) {
      throw new org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException(
          "Service administration required");
    }
    return resourcesDatabase;
  }

  @Override
  public boolean operationalizeService() {
    // do a first check for an appropriate reasoner. Does not prevent operationalization.
    checkSemanticServices(serviceScope());
    return true;
  }

  @Override
  public void runAdditionalTimedTasks() {
    // Resources may become operational before the Reasoner; prepare its catalog once that changes.
    var scope = serviceScope();
    if (scope.getServices(Reasoner.class).stream()
        .anyMatch(reasoner -> reasoner.status().isOperational())) checkSemanticServices(scope);
  }

  public boolean checkSemanticServices(Scope scope) {
    if (scope instanceof ContextScope context && context.getResolutionCycleBinding() != null) {
      captureModelQueryView(context);
      return true;
    }
    var iAmLocal = this.serviceScope().getIdentity() instanceof UserIdentity;

    /** Only local reasoners can index semantic content of a local resources service. */
    var reasoner =
        scope.getServices(Reasoner.class).stream()
            .filter(
                r ->
                    !iAmLocal
                        || org.integratedmodelling.klab.api.utils.Utils.URLs.isLocalHost(
                            r.getUrl()))
            .findAny()
            .orElse(null);

    if (reasoner != null && reasoner.status().isOperational()) {
      try {
        if (foregroundSemanticWork(reasoner)) return this.semanticSearchAvailable.get();
        var capabilities = reasoner.capabilities(scope);
        long revision = capabilities == null ? -1 : capabilities.getKnowledgeRevision();
        this.semanticSearchAvailable.set(revision >= 0 && indexKnowledge(scope, revision, reasoner));
      } catch (RuntimeException unavailable) {
        this.semanticSearchAvailable.set(false);
        Logging.INSTANCE.warn(
            "Reasoner knowledge revision is unavailable: " + unavailable.getMessage());
      }
      return this.semanticSearchAvailable.get();
    } else {
      Logging.INSTANCE.warn("reasoner is inoperative: cannot index semantic content");
      this.semanticSearchAvailable.set(false);
    }
    return this.semanticSearchAvailable.get();
  }

  /** Bound requests never rebuild a shared catalog using an old semantic actor. */
  public Object captureModelQueryView(ContextScope scope) {
    var cycle = scope.getResolutionCycleBinding();
    if (cycle == null || cycle.semanticBinding() == null || namespaceModelIndex == null)
      throw new org.integratedmodelling.klab.api.exceptions.KlabStorageException(
          "MODEL_CATALOG_VIEW_UNAVAILABLE: the cycle has no frozen semantic catalog view");
    var selected =
        org.integratedmodelling.klab.runtime.language.ModelValidationGate.currentSemanticSnapshot(
            scope);
    var pin = cycle.semanticBinding();
    if (selected == null
        || !Objects.equals(pin.reasonerServiceId(), selected.serviceId())
        || pin.knowledgeRevision() != selected.revision()
        || !Objects.equals(pin.semanticFingerprint(), selected.semanticFingerprint())
        || !Objects.equals(pin.reasonerSessionId(), selected.semanticSessionId()))
      throw new org.integratedmodelling.klab.api.exceptions.KlabStorageException(
          "MODEL_CATALOG_VIEW_UNAVAILABLE: selected semantic actor does not match the cycle");
    namespaceModelIndex.awaitInitialPublication(java.time.Duration.ofSeconds(60));
    return namespaceModelIndex.queryView(List.copyOf(workspaceManager.getNamespaces()), selected);
  }

  public void requireModelQueryView(Object captured, ContextScope scope) {
    if (namespaceModelIndex == null)
      throw new org.integratedmodelling.klab.api.exceptions.KlabStorageException(
          "MODEL_CATALOG_VIEW_UNAVAILABLE");
    if (captured != captureModelQueryView(scope))
      throw new org.integratedmodelling.klab.api.exceptions.KlabStorageException(
          "MODEL_CATALOG_VIEW_UNAVAILABLE: catalog changed during discovery");
  }

  /** Semantic-owned model diagnostics; source documents remain available for authoring. */
  public synchronized Map<String, List<Notification>> getNamespaceModelDiagnostics() {
    return namespaceModelIndex == null ? Map.of() : namespaceModelIndex.diagnostics();
  }

  /**
   * Return whatever worldview is defined in this service, using any other services necessary, or an
   * empty set if none is available.
   *
   * <p>TODO we may support >1 worldviews at this level and pass the worldview name.
   *
   * @return
   */
  public Worldview retrieveWorldview() {
    return retrieveWorldview(serviceScope());
  }

  private Worldview retrieveWorldview(Scope scope) {
    if (scope == null) scope = serviceScope();
    final var authorizationScope = scope;
    var source = this.workspaceManager.getWorldview();
    var snapshot = new org.integratedmodelling.klab.api.knowledge.impl.WorldviewImpl();
    snapshot.setUrn(source.getUrn());
    snapshot.setWorldviewId(source.getWorldviewId());
    snapshot.setServiceId(serviceId());
    snapshot.setEmpty(source.isEmpty());
    snapshot.getMetadata().putAll(source.getMetadata());
    snapshot.getOntologies().addAll(source.getOntologies());
    snapshot.getObservationStrategies().addAll(source.getObservationStrategies());
    snapshot.getNotifications().addAll(source.getNotifications());
    snapshot.getAnnotations().addAll(source.getAnnotations());
    var installed =
        getComponentRegistry().getComponents(scope).stream()
            .filter(
                component ->
                    component.usageRights() == null
                        || component.usageRights().checkAuthorization(authorizationScope))
            .toList();
    var authorityMetadata =
        org.integratedmodelling.klab.components.AuthorityComponentResolver.forWorldview(
            snapshot, installed, scope, serviceScope());
    snapshot
        .getMetadata()
        .put(
            org.integratedmodelling.klab.components.AuthorityComponentResolver.REVISION_METADATA,
            authorityMetadata.revision());
    snapshot.getNotifications().addAll(authorityMetadata.diagnostics());
    org.integratedmodelling.klab.services.resources.lang.WorldviewAuthorityValidator.validate(
        snapshot, authorityMetadata.components());
    return snapshot;
  }

  /**
   * Called after startup and by the update timer at regular intervals. TODO must check if changes
   * were made and reload the affected workspaces if so.
   *
   * <p>Projects with update frequency == 0 do not get updated.
   */
  private void loadResources(File resourceDir, ProjectImpl project, int level, boolean legacy) {

    /*
     * load new and legacy resources. This thing returns null if the dir does not
     * exist.
     */
    File[] files =
        resourceDir.listFiles(
            new FileFilter() {
              @Override
              public boolean accept(File pathname) {
                return pathname.isDirectory() && pathname.canRead();
              }
            });
    if (files != null) {
      for (File subdir : files) {
        Resource resource = null;
        if ("unreviewed".equals(Utils.Files.getFileBaseName(subdir))) {
          loadResources(subdir, project, 0, false);
        } else if ("staging".equals(Utils.Files.getFileBaseName(subdir))) {
          loadResources(subdir, project, 1, false);
        } else {
          // CHUPA CHUPA
          //                    resource = KimAdapter.adaptResource(Utils.Json
          //                            .load(new File(subdir + File.separator + "resource
          //                            .json"),
          //                                    ResourceReference.class));
        }
        if (resource != null) {
          ResourceInfo status = resourcesKbox.getStatus(resource.getUrn(), null);
          if (status == null) {
            status = new ResourceInfo();
            status.setReviewStatus(level);
            status.setFileLocation(subdir);
            status.setUrn(resource.getUrn());
            status.setType(
                Utils.Notifications.hasErrors(resource.getNotifications())
                    ? ResourceInfo.Type.OFFLINE
                    : ResourceInfo.Type.AVAILABLE);
            status.setLegacy(legacy);
            status.setKnowledgeClass(KnowledgeClass.RESOURCE);
            // TODO fill in the rest
            resourcesKbox.putStatus(status);
          }
        }
      }
    }
  }

  private static boolean foregroundSemanticWork(Reasoner reasoner) {
    var active = reasoner.status().getMetadata().get(Reasoner.ACTIVE_SEMANTIC_CYCLES_METADATA);
    return active instanceof Number count && count.longValue() > 0;
  }

  private boolean indexKnowledge(Scope scope, long revision, Reasoner reasoner) {

    // TODO index ontologies
    try {
      NamespaceModelIndex index;
      synchronized (this) {
        if (namespaceModelIndex == null) namespaceModelIndex = new NamespaceModelIndex();
        index = namespaceModelIndex;
      }
      // Catalog publication serializes on its own index, never the provider's HTTP-facing monitor.
      index.reconcile(workspaceManager::getNamespaces, kbox, scope, revision, System.nanoTime(),
          () -> foregroundSemanticWork(reasoner));
    } catch (Throwable t) {
      Logging.INSTANCE.error("Error indexing semantic content", t);
      return false;
    }
    return true;
  }

  public KimNamespace retrieveNamespace(String urn, Scope scope) {
    return this.workspaceManager.getNamespace(urn);
    // TODO check scope for authorization
  }

  public KimOntology retrieveOntology(String urn, Scope scope) {
    return this.workspaceManager.getOntology(urn);
    // TODO check scope for authorization
  }

  public KActorsBehavior retrieveBehavior(String urn, Scope scope) {
    var behavior = workspaceManager.getBehavior(urn);
    if (behavior != null) {
      if (!(scope instanceof UserScope user))
        throw new org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException("Behavior access requires a user scope");
      requireProjectOperation(behavior.getProjectName(), CRUDOperation.READ, user);
    }
    return behavior;
  }

  public KimObservationStrategyDocument retrieveObservationStrategyDocument(
      String urn, Scope scope) {
    return this.workspaceManager.getStrategyDocument(urn);
    // TODO check scope for authorization
  }

  @Override
  public org.integratedmodelling.klab.api.services.resources.MappingProjection readMapping(
      org.integratedmodelling.klab.api.services.resources.MappingProjection.Request request, Scope scope) {
    var urn = Urn.of(request.invocation());
    var catalogUrn = Version.splitVersion(urn.getUrn()).getFirst();
    if (!(scope instanceof UserScope user) || urn.isUniversal()
        || !catalogPermissions(resourcesKbox.getStatus(catalogUrn, null), user).contains(CRUDOperation.READ))
      throw new KlabResourceAccessException("Cannot read mapping " + urn.getUrn());
    var stored = resourcesKbox.getResource(urn.getUrn(), urn.getVersion());
    if (!(stored instanceof ResourceImpl resource)) throw new IllegalArgumentException("Missing mapping resource");
    var coordinates = Version.splitVersion(resource.getAdapterType());
    var adapter = getComponentRegistry().getAdapter(coordinates.getFirst(), coordinates.getSecond(), scope);
    if (adapter == null || adapter.mappingReader() == null)
      throw new IllegalArgumentException("Adapter does not support mapping reads");
    var selected = resource.forInvocation(request.invocation());
    if (adapter.hasProfiles()) adapter.bind(selected, scope).applyTo(selected);
    else if (!urn.getParameters().isEmpty()) throw new IllegalArgumentException("Unsupported mapping parameters");
    if (selected.getType() != Artifact.Type.MAP)
      throw new IllegalArgumentException("Resource profile does not supply a mapping");
    try {
      var result = request.check(adapter.mappingReader().readMapping(selected, request, scope));
      if (org.integratedmodelling.common.utils.Utils.Json.asString(result)
          .getBytes(java.nio.charset.StandardCharsets.UTF_8).length > org.integratedmodelling.klab.api.services.resources.MappingProjection.MAX_BYTES)
        throw new IllegalArgumentException("Oversized mapping projection");
      return result;
    } catch (RuntimeException failure) {
      throw failure;
    } catch (Exception failure) {
      if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
      throw new IllegalStateException("Cannot read mapping " + urn.getUrn(), failure);
    }
  }

  private volatile FeatureReads featureReads;

  @Override
  public FeatureProjection readFeatures(FeatureProjection.Request request, Scope scope) {
    var urn = Urn.of(request.invocation());
    if (!(scope instanceof UserScope user) || urn.isUniversal()
        || !catalogPermissions(resourcesKbox.getStatus(urn.getUrn(), null), user).contains(CRUDOperation.READ))
      throw new KlabResourceAccessException("Cannot read linked resource " + urn.getUrn());
    var stored = resourcesKbox.getResource(urn.getUrn(), urn.getVersion());
    if (!(stored instanceof ResourceImpl resource)) throw new IllegalArgumentException("Missing object resource");
    var coordinates = Version.splitVersion(resource.getAdapterType());
    var adapter = getComponentRegistry().getAdapter(coordinates.getFirst(), coordinates.getSecond(), scope);
    if (adapter == null || adapter.featureReader() == null)
      throw new IllegalArgumentException("Adapter does not support feature reads");
    var selected = resource.forInvocation(request.invocation());
    if (adapter.hasProfiles()) adapter.bind(selected, scope).applyTo(selected);
    else if (!urn.getParameters().isEmpty())
      throw new IllegalArgumentException("Feature reader does not support invocation parameters");
    if (selected.getType() != Artifact.Type.OBJECT)
      throw new IllegalArgumentException("Linked resource must supply objects");
    if (featureReads == null) synchronized (this) {
      if (featureReads == null) featureReads = new FeatureReads();
    }
    return featureReads.read(selected, adapter.featureReader(), request, scope);
  }

  public Resource retrieveResource(List<String> urns, Scope scope) {
    if (urns.size() > 1) {
      // TODO find or cache a merged resource for these URNs with validation and shit
      throw new KlabUnimplementedException("Multiple URNs in retrieveResource");
    }
    return retrieveResource(urns.getFirst(), scope);
  }

  private Resource retrieveResource(String urnId, Scope scope) {

    var urn = Urn.of(urnId);

    if (urn.isUniversal()) {
      return createUniversalResource(urn, scope);
    } else if (urn.getNodeName().equals(TEMPORARY_NODE_NAME)
        && urn.getCatalog().equals(TEMPORARY_CATALOG_NAME)) {
      return createResourceFromDefinition(urn.getNamespace(), urn.getResourceId());
    }

    var record = resourcesKbox.getResource(Urn.removeParameters(urnId), urn.getVersion());
    // Keep invocation state separate even when a repository reuses its default record.
    if (record instanceof ResourceImpl result && (!urn.getParameters().isEmpty()
        || result.getMetadata().containsKey(Adapter.Binding.PROFILE))) {
      var coordinates = Version.splitVersion(result.getAdapterType());
      var adapter = getComponentRegistry().getAdapter(
          coordinates.getFirst(), coordinates.getSecond(), scope);
      var selected = result.forInvocation(urnId);
      bindInvocation(selected, adapter, scope);
      return selected;
    }
    return record;
  }

  /** One authorization per profiled catalog lookup. No service or file access during binding. */
  private Adapter.Binding bindInvocation(ResourceImpl resource, Adapter adapter, Scope scope) {
    if (adapter != null && adapter.hasProfiles()) {
      var base = Urn.removeParameters(resource.getUrn());
      if (!(scope instanceof UserScope user)
          || !catalogPermissions(resourcesKbox.getStatus(base, null), user).contains(CRUDOperation.READ))
        throw new KlabResourceAccessException("Cannot read resource " + base);
      var binding = adapter.bind(resource, scope);
      binding.applyTo(resource);
      // Publication transfers the attachment. Route execution to this catalog, never its origin.
      resource.setServiceId(serviceId());
      return binding;
    }
    if (resource.getMetadata().containsKey(Adapter.Binding.PROFILE))
      throw new KlabResourceAccessException("Resource profile adapter unavailable");
    if (adapter != null && adapter.hasInvocationType())
      resource.setType(adapter.resourceType(resource, scope));
    return null;
  }

  private Resource createResourceFromDefinition(String namespace, String resourceId) {
    throw new KlabUnimplementedException("createResourceFromDefinition");
  }

  private Resource createUniversalResource(Urn urn, Scope scope) {
    var adapter = getComponentRegistry().getAdapter(urn.getCatalog(), urn.getVersion(), scope);
    if (adapter == null) {
      return null;
    }
    // TODO see if we need a resource builder within the adapter.
    var ret = new ResourceImpl();
    ret.setUrn(urn.toString());
    ret.setAdapterType(urn.getCatalog());
    ret.setVersion(adapter.getVersion());
    ret.setServiceId(serviceId());
    ret.getParameters().putAll(urn.getParameters());
    ret.setType(adapter.resourceType(ret, scope));
    // TODO adapter must report the overall geometry, generally or on a URN basis
    ret.setGeometry(Geometry.create("S2"));
    return ret;
  }

  public Workspace retrieveWorkspace(String urn, Scope scope) {
    if (!(scope instanceof ServiceScope)
        && (!(scope instanceof UserScope user)
            || !allowsWorkspaceRead(
                resourcesKbox.getStatus(urn, null),
                user,
                isAllowed(CRUDOperation.ADMINISTER, user)))) return null;
    var workspace = this.workspaceManager.getWorkspace(urn);
    return scope instanceof UserScope user ? projectWorkspaceForUser(workspace, user) : workspace;
  }

  private Workspace projectWorkspaceForUser(Workspace workspace, UserScope user) {
    if (workspace == null) return null;
    var projected =
        (org.integratedmodelling.klab.api.knowledge.organization.impl.WorkspaceImpl)
            Utils.Json.parseObject(Utils.Json.asString(workspace), Workspace.class);
    projected.setProjects(
        projected.getProjects().stream()
            .filter(project -> canProjectOperation(project.getUrn(), CRUDOperation.READ, user))
            .toList());
    return projected;
  }

  /** Authorize a project lock query without serializing documents or scanning Git. */
  public boolean canReadWorkspaceProject(String workspace, String project, UserScope user) {
    return Objects.equals(workspace, workspaceManager.getWorkspaceForProject(project))
        && allowsWorkspaceRead(resourcesKbox.getStatus(workspace, null), user,
            isAllowed(CRUDOperation.ADMINISTER, user))
        && canProjectOperation(project, CRUDOperation.READ, user);
  }

  public ResourceSet resolveResourceAdapter(String urn, Scope scope) {
    var version = Version.splitVersion(urn);
    var adapter = getComponentRegistry().getAdapter(version.getFirst(), version.getSecond(), scope);
    if (adapter == null) {
      return ResourceSet.empty(Notification.error("No adapter available for " + urn));
    }
    var component =
        getComponentRegistry()
            .getComponent(adapter.getComponentUrn(), adapter.getComponentVersion());
    ResourceSet ret = new ResourceSet();
    ret.getResults()
        .add(
            componentResource(
                adapter.getComponentUrn(),
                adapter.getComponentVersion(),
                component == null ? adapter.getAdapterInfo().getTimestamp() : component.timestamp(),
                component));
    ret.getServices().put(serviceId(), getUrl());
    return ret;
  }

  /** Resolve the component providing an embeddable authority for on-demand installation. */
  public ResourceSet resolveAuthority(String urn, Scope scope) {
    var version = Version.splitVersion(urn);
    var component =
        getComponentRegistry().resolveAuthorityComponent(version.getFirst(), version.getSecond());
    if (component == null) {
      return ResourceSet.empty(Notification.error("No embeddable authority available for " + urn));
    }
    var ret =
        ResourceSet.of(
            componentResource(
                component.id(), component.version(), component.timestamp(), component));
    ret.getServices().put(serviceId(), getUrl());
    return ret;
  }

  private ResourceSet resolveComponentExtension(String urn, Scope scope) {
    var version = Version.splitVersion(urn);
    if (getComponentRegistry().getAdapter(version.getFirst(), version.getSecond(), scope) != null) {
      return resolveResourceAdapter(urn, scope);
    }
    return resolveAuthority(urn, scope);
  }

  public ResourceSet resolveImportSchema(String mediaType, Geometry geometry, Scope scope) {
    // TODO
    return null;
  }

  public ResourceSet resolveExportSchema(String mediaType, Geometry geometry, Scope scope) {
    ResourceSet ret = new ResourceSet();
    boolean empty = true;
    for (var component : getComponentRegistry().resolveExportSchemata(mediaType, geometry)) {
      if (
      /*component.permissions().checkAuthorization(scope)*/ true /* TODO check permissions */) {
        empty = false;
        ret.getResults()
            .add(
                componentResource(
                    component.id(), component.version(), component.timestamp(), component));
      }
    }

    if (!empty) {
      ret.getServices().put(this.serviceId(), this.getUrl());
    }

    ret.setEmpty(empty);

    return ret;
  }

  public ResourceSet resolveServiceCall(String name, Version version, Scope scope) {

    ResourceSet ret = new ResourceSet();
    boolean empty = true;
    for (var component : getComponentRegistry().resolveServiceCall(name, version)) {
      if (
      /*component.permissions().checkAuthorization(scope)*/ true /* TODO check permissions */) {
        empty = false;
        ret.getResults()
            .add(
                componentResource(
                    component.id(), component.version(), component.timestamp(), component));
      }
    }

    if (!empty) {
      ret.getServices().put(this.serviceId(), this.getUrl());
    }

    ret.setEmpty(empty);

    return ret;
  }

  private ResourceSet.Resource componentResource(
      String componentId,
      Version componentVersion,
      long timestamp,
      Extensions.ComponentDescriptor component) {
    var ret =
        new ResourceSet.Resource(
            serviceId(),
            componentId,
            null,
            componentVersion,
            KnowledgeClass.COMPONENT,
            timestamp,
            false);
    ret.setLocal(isLocal());
    if (component != null && component.mavenCoordinates() != null) {
      ret.getMetadata()
          .put(Extensions.COMPONENT_MAVEN_COORDINATES_METADATA_KEY, component.mavenCoordinates());
    }
    return ret;
  }

  public ResourceSet resolveResource(String urn, Scope scope) {
    return resolveResourceUrn(urn, scope);
  }

  @Override
  public Resource contextualizeResource(Resource resource, Geometry geometry, Scope scope) {
    var coordinates = Version.splitVersion(resource.getAdapterType());
    var adapter = getComponentRegistry().getAdapter(coordinates.getFirst(), coordinates.getSecond(), scope);
    if (adapter == null) {
      throw new KlabIllegalStateException(
          "Cannot contextualize resource "
              + resource.getUrn()
              + ": unknown adapter "
              + resource.getAdapterType());
    }
    return adapter.hasContextualizer()
        ? adapter.contextualize(resource, geometry, scope)
        : resource;
  }

  private ResourceSet resolveResourceUrn(String urnId, Scope scope) {

    var urn = Urn.of(urnId);
    ResourceSet ret = new ResourceSet();
    Resource resource = null;
    var adapterId = urn.getCatalog();
    var adapterVersion = urn.getVersion();
    if (!urn.isUniversal()) {
      resource = resourcesKbox.getResource(Urn.removeParameters(urnId), urn.getVersion());
      if (resource == null) {
        return ResourceSet.empty(Notification.error("No resource found for URN " + urnId));
      }
      var split = Version.splitVersion(resource.getAdapterType());
      adapterId = split.getFirst();
      adapterVersion = split.getSecond();
    }

    var adapter = getComponentRegistry().getAdapter(adapterId, adapterVersion, scope);
    if (adapter == null) {
      return ResourceSet.empty(
          Notification.error(
              "Adapter " + adapterId + "  is unavailable to this scope for resource " + urnId));
    }

    Adapter.Binding binding = null;
    if (resource instanceof ResourceImpl saved && (adapter.hasProfiles()
        || saved.getMetadata().containsKey(Adapter.Binding.PROFILE)
        || !urn.getParameters().isEmpty() && adapter.hasInvocationType())) {
      var detached = saved.forInvocation(urnId);
      resource = detached;
      try {
        binding = bindInvocation(detached, adapter, scope);
      } catch (RuntimeException invalid) {
        return ResourceSet.empty(Notification.error(invalid.getMessage()));
      }
    }
    var info = adapter.getAdapterInfo();
    if (info.getValidatedPhases().contains(ResourceAdapter.Validator.LifecyclePhase.UrnSyntax)) {
      // TODO validate the URN before returning
    }

    if (adapter.isEmbeddable()) {
      // runtime will decide what to do, but we can embed the adapter so we can add an optional
      // dependency on the component that provides it.
      var component =
          getComponentRegistry()
              .getComponent(adapter.getComponentUrn(), adapter.getComponentVersion());
      ret.getResults()
          .add(
              new ResourceSet.Resource(
                  this.serviceId(),
                  adapter.getComponentUrn(),
                  null,
                  adapter.getComponentVersion(),
                  KnowledgeClass.COMPONENT,
                  component == null ? info.getTimestamp() : component.timestamp(),
                  true));
    }

    if (urn.isUniversal()) {
      ret.getResults()
          .add(
              new ResourceSet.Resource(
                  this.serviceId(),
                  urn.getUrn(),
                  null,
                  adapter.getVersion(),
                  KnowledgeClass.RESOURCE,
                  adapter.getAdapterInfo().getTimestamp(),
                  false));

      return ret;
    }

    // TODO figure out what kind of dependencies may be needed by a resource - possibly
    //  other resources, e.g. for codelists

    var resolvedUrn = urn.getParameters().isEmpty() ? resource.getUrn() : urnId;
    var descriptor = new ResourceSet.Resource(serviceId(), resolvedUrn, null,
        resource.getVersion(), KnowledgeClass.RESOURCE, info.getTimestamp(), false);
    if (binding != null) binding.describe(descriptor.getMetadata());
    if (binding == null || binding.type() == Artifact.Type.NUMBER
        || binding.type() == Artifact.Type.BOOLEAN || binding.type() == Artifact.Type.CONCEPT)
      org.integratedmodelling.common.knowledge.ResourceTime.describe(
          resource, adapter.hasContextualizer() && info.isTemporalAvailability(), descriptor.getMetadata());
    ret.getResults().add(descriptor);

    return ret;
  }

  @Override
  public CompletableFuture<Data> contextualize(
      Resource resource,
      // FIXME needs to pass a geometry explicitly
      Observation observation,
      Geometry geometry,
      Scheduler.Event event,
      @Nullable Data input,
      Scope scope) {
    return CompletableFuture.supplyAsync(
        () -> contextualizeSynchronous(resource, observation, geometry, event, input, scope));
  }

  public Data contextualizeSynchronous(
      Resource resource,
      Observation observation,
      Geometry geometry,
      Scheduler.Event event,
      @Nullable Data input,
      Scope scope) {
    var observable = observation.getObservable();
    var name = observable.getStatedName() == null ? observable.getUrn() : observable.getStatedName();
    var builder = new SerializingDataBuilder(name, observable, input, geometry, null);
    var coordinates = Version.splitVersion(resource.getAdapterType());
    var adapter = getComponentRegistry().getAdapter(coordinates.getFirst(), coordinates.getSecond(), scope);
    if (adapter == null) {
      builder.notification(Notification.error("Adapter " + resource.getAdapterType() + " not available"));
      return builder.build();
    }
    if (adapter.hasProfiles()) {
      try {
        Adapter.Binding.requireCompatible(resource.getMetadata(), observable);
      } catch (IllegalArgumentException incompatible) {
        builder.notification(Notification.error(incompatible.getMessage()));
        return builder.build();
      }
    }
    if (!adapter.validate(resource, scope, ResourceAdapter.Validator.LifecyclePhase.PreContextualization)) {
      builder.notification(Notification.error("Resource " + resource.getUrn() + " failed pre-contextualization validation"));
      return builder.build();
    }
    var urn = Urn.of(resource.getUrn());
    NumericResourceBuffer buffer = null;
    var type = resource.getType();
    if (type == Artifact.Type.NUMBER || type == Artifact.Type.BOOLEAN || type == Artifact.Type.CONCEPT) {
      var implementation = getComponentRegistry().implementation(adapter.getEncoder());
      if (implementation == null || implementation.method == null) {
        builder.notification(Notification.error("Missing quality encoder for " + resource.getUrn()));
        return builder.build();
      }
      var scannerType = java.util.Arrays.stream(implementation.method.getParameterTypes())
          .filter(Storage.Scanner.class::isAssignableFrom).findFirst().orElse(Storage.Scanner.class);
      if (scannerType == Storage.Scanner.class) {
        scannerType = type == Artifact.Type.BOOLEAN ? Storage.BooleanScanner.class
            : type == Artifact.Type.CONCEPT ? Storage.KeyScanner.class : Storage.DoubleScanner.class;
      }
      if ((type == Artifact.Type.BOOLEAN) != (scannerType == Storage.BooleanScanner.class)
          || (type == Artifact.Type.CONCEPT) != (scannerType == Storage.KeyScanner.class)) {
        builder.notification(Notification.error("Resource type and encoder scanner differ"));
        return builder.build();
      }
      buffer = NumericResourceBuffer.create(geometry, adapter.getAdapterInfo().getFillCurve(), scannerType);
    }
    if (!adapter.encode(resource, geometry, event, builder, buffer, observation, observable, urn,
        Parameters.create(urn.getParameters()), scope)) {
      builder.notification(Notification.error("Encoding failed for " + resource.getUrn()));
      return builder.build();
    }
    return buffer == null ? builder.build() : builder.build(buffer::finish);
  }

  //  public KimObservationStrategyDocument retrieveDataflow(String urn, Scope scope) {
  //    // TODO Auto-generated method stub
  //    return null;
  //  }

  //  public List<String> dependents(String namespaceId) {
  //    return workspaceManager.dependents(namespaceId);
  //  }

  public AdapterDescriptor retrieveAdapterInfo(String adapterType, Scope scope) {
    var adapter = Version.splitVersion(adapterType);
    var ad = getComponentRegistry().getAdapter(adapter.getFirst(), adapter.getSecond(), scope);
    return ad == null ? null : ad.getAdapterInfo();
  }

  //  public List<String> precursors(String namespaceId) {
  //    return null;
  //  }

  /**
   * TODO improve logics: the main function should return the appropriate ProjectStorage for the URL
   * in all cases. Then call importProject (storage) when all the different storages are
   * implemented.
   *
   * <p>TODO add scope so we can record the owner/importer in the project rights
   *
   * @param workspaceName
   * @param projectUrl can be a file (zip, jar, existing folder, or anything supported by
   *     extensions), a git URL (with a potential branch name after a # sign) or a http URL from
   *     another resource manager. Could also be a service URL for mirroring.
   * @param overwriteIfExisting self-explanatory. If the project is remote, reload if true.
   * @return
   */
  public synchronized List<ResourceSet> importProject(
      String workspaceName, String projectUrl, boolean overwriteIfExisting, UserScope scope) {

    return importProject(workspaceName, projectUrl, overwriteIfExisting, scope, null);
  }

  @Override
  public synchronized org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.LocalSource
      localTwinSource(String folder, boolean revisionOnly, UserScope scope) {
    try {
      var path = java.nio.file.Path.of(folder).toRealPath();
      if (!java.nio.file.Files.isDirectory(path) || path.getFileName() == null
          || !java.nio.file.Files.isRegularFile(path.resolve("META-INF/manifest.json"))) {
        throw new IllegalArgumentException("Select a local k.IM project folder.");
      }
      var entry = workspaceManager.getConfiguration().getProjectConfiguration().entrySet().stream()
          .filter(candidate -> {
            var local = candidate.getValue().getLocalPath();
            try {
              return local != null && java.nio.file.Files.isSameFile(local.toPath(), path);
            } catch (java.io.IOException unavailable) {
              return false;
            }
          }).findFirst().orElse(null);
      var name = entry == null ? path.getFileName().toString() : entry.getKey();
      if (entry == null) {
        if (revisionOnly) throw new IllegalArgumentException("The prepared project is no longer installed.");
        if (workspaceManager.getProject(name) != null)
          throw new IllegalArgumentException("A different local project already uses this name.");
        importProject("deployments", path.toUri().toString(), false, scope);
      }
      return admittedTwinSource(name, revisionOnly, scope, true);
    } catch (java.io.IOException e) {
      throw new IllegalArgumentException("Cannot read the local project from Resources.");
    }
  }

  private org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.LocalSource
      admittedTwinSource(String name, boolean revisionOnly, UserScope scope) {
    return admittedTwinSource(name, revisionOnly, scope, false);
  }

  private org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.LocalSource
      admittedTwinSource(String name, boolean revisionOnly, UserScope scope, boolean retainLocalArchive) {
    return admittedTwinSource(name, revisionOnly, scope, retainLocalArchive, true);
  }

  private org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.LocalSource
      admittedTwinSource(String name, boolean revisionOnly, UserScope scope, boolean retainLocalArchive,
                         boolean includeRoot) {
    try {
      var project = retrieve(name, Project.class, scope);
      if (project == null) throw new IllegalArgumentException("Resources could not admit the project.");
      var definition = project.getSettings().getDigitalTwin();
      if (definition == null) throw new IllegalArgumentException("The project has no digital twin settings.");
      if (project.getNotifications().stream().anyMatch(n -> n.getLevel() == Notification.Level.Error)
          || project.allDocuments().stream().flatMap(doc -> doc.getNotifications().stream())
              .anyMatch(n -> n.getLevel() == Notification.Level.Error))
        throw new IllegalArgumentException("The project has source errors. Check the saved project in Resources.");
      var revision = java.security.MessageDigest.getInstance("SHA-256");
      var mapper = org.integratedmodelling.common.data.jackson.JacksonConfiguration.newObjectMapper()
          .enable(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
      var manifest = mapper.valueToTree(project.getManifest());
      if (manifest instanceof com.fasterxml.jackson.databind.node.ObjectNode object)
        // Legacy manifests can synthesize this value on load. The archive still retains the actual file.
        object.remove("creationTimestamp");
      revision.update(mapper.writeValueAsBytes(manifest));
      revision.update(mapper.writeValueAsBytes(definition));
      for (var document : project.allDocuments().stream()
          .sorted(java.util.Comparator.comparing(doc -> doc.getClass().getName() + ":" + doc.getUrn())).toList()) {
        revision.update(mapper.writeValueAsBytes(java.util.Arrays.asList(
            document.getUrn(), document.getSourceCode())));
      }
      revision.update(mapper.writeValueAsBytes(project.getResourceUrns().stream().sorted().toList()));
      var fingerprint = java.util.HexFormat.of().formatHex(revision.digest());
      int separator = name.indexOf('.');
      var root = revisionOnly || !includeRoot || separator < 0 ? null : project.getNamespaces().stream()
          .filter(namespace -> name.substring(separator + 1).equals(namespace.getUrn())
              && name.equals(namespace.getProjectName())).findFirst().orElse(null);
      var source = new org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.LocalSource(
          name, fingerprint, revisionOnly ? null : definition, root);
      if (retainLocalArchive && (definition.template() != null
          || definition.behaviorUrn() != null && project.getApps().stream()
              .anyMatch(app -> definition.behaviorUrn().equals(app.getUrn()) && UiApplicationLauncher.isWebApplication(app)))) {
        return withRetainedSource(source, retainInstalledTwinProject(name, !revisionOnly), null);
      }
      return source;
    } catch (java.io.IOException | java.security.NoSuchAlgorithmException e) {
      throw new IllegalArgumentException("Cannot read the admitted project from Resources.");
    }
  }

  @Override
  public synchronized org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.LocalSource
      twinSource(org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.SourceRequest request,
                 UserScope scope) {
    return switch (request.kind()) {
      case FOLDER -> localTwinSource(request.folder(), request.revisionOnly(), scope);
      case PROJECT -> {
        var name = request.folder();
        if (name.startsWith("project:")) name = name.substring("project:".length());
        var source = admittedTwinSource(name, request.revisionOnly(), scope, false, !request.dependency());
        yield withRetainedSource(source, retainInstalledTwinProject(name, !request.revisionOnly()), null);
      }
      case GIT -> gitTwinSource(request, scope);
    };
  }

  private org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.LocalSource gitTwinSource(
      org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.SourceRequest request,
      UserScope scope) {
    if (request.revisionOnly()) throw new IllegalArgumentException("Recheck a Git preview by its admitted project.");
    if (!isAllowed(CRUDOperation.ADMINISTER, scope))
      throw new KlabResourceAccessException("Git staging requires Resources administration privileges.");
    try {
      var staging = java.nio.file.Files.createTempDirectory(
          getConfigurationSubdirectory(startupOptions(), "deployment-sources").toPath(), "git-");
      try {
        var checkout = Utils.Git.withCredentials(this, scope, request.credentialId(),
            () -> Utils.Git.clonePinned(request.folder(), staging, scope));
        var name = checkout.directory().getFileName().toString();
        if (!java.nio.file.Files.isRegularFile(checkout.directory().resolve("META-INF/manifest.json")))
          throw new IllegalArgumentException("The selected Git revision has no k.IM project manifest.");
        var archive = retainTwinProject(checkout.directory(), name, true);
        if (workspaceManager.getProject(name) == null)
          importProject("deployments", archive.toUri().toString(), false, scope);
        var source = admittedTwinSource(name, false, scope);
        if (!archive.equals(retainInstalledTwinProject(name, false)))
          throw new IllegalArgumentException("A different revision of this project is already installed in Resources.");
        return withRetainedSource(source, archive, checkout.commit());
      } finally {
        try (var files = java.nio.file.Files.walk(staging)) {
          for (var file : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
            try {
              java.nio.file.Files.deleteIfExists(file);
            } catch (java.nio.file.AccessDeniedException denied) {
              var attributes = java.nio.file.Files.getFileAttributeView(file,
                  java.nio.file.attribute.DosFileAttributeView.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
              if (attributes == null || !attributes.readAttributes().isReadOnly()) throw denied;
              attributes.setReadOnly(false);
              java.nio.file.Files.deleteIfExists(file);
            }
          }
        }
      }
    } catch (java.io.IOException failure) {
      throw new IllegalArgumentException("Resources could not stage the Git project.", failure);
    }
  }

  private java.nio.file.Path retainInstalledTwinProject(String project, boolean retain) {
    var configuration = workspaceManager.getConfiguration().getProjectConfiguration().get(project);
    if (configuration == null || configuration.getLocalPath() == null)
      throw new IllegalArgumentException("The Resources supplier cannot retain this project's files.");
    try {
      return retainTwinProject(configuration.getLocalPath().toPath(), project, retain);
    } catch (java.io.IOException failure) {
      throw new IllegalArgumentException("Resources could not retain the admitted project.", failure);
    }
  }

  private java.nio.file.Path retainTwinProject(java.nio.file.Path directory, String project, boolean retain)
      throws java.io.IOException {
    var destination = getConfigurationSubdirectory(startupOptions(), "deployment-sources").toPath();
    var staging = retain ? java.nio.file.Files.createTempFile(destination, "snapshot-", ".tmp") : null;
    try {
      var digest = java.security.MessageDigest.getInstance("SHA-256");
      var output = staging == null ? java.io.OutputStream.nullOutputStream() : java.nio.file.Files.newOutputStream(staging);
      org.integratedmodelling.klab.resources.ProjectArchiveIO.writeProject(
          directory, project, new java.security.DigestOutputStream(output, digest));
      var retained = destination.resolve(java.util.HexFormat.of().formatHex(digest.digest()) + ".zip");
      if (staging != null && !java.nio.file.Files.exists(retained))
        java.nio.file.Files.move(staging, retained, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
      return retained;
    } catch (java.security.NoSuchAlgorithmException failure) {
      throw new IllegalStateException(failure);
    } finally {
      if (staging != null) java.nio.file.Files.deleteIfExists(staging);
    }
  }

  private static org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.LocalSource
      withRetainedSource(org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.LocalSource source,
                         java.nio.file.Path archive, String commit) {
    var checksum = archive.getFileName().toString().replace(".zip", "");
    return new org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.LocalSource(
        source.project(), source.revision(), source.definition(), source.root(),
        new org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.Revision(checksum, commit));
  }

  public synchronized List<ResourceSet> importProject(
      String workspaceName,
      String projectUrl,
      boolean overwriteIfExisting,
      UserScope scope,
      String credentialId) {
    if (scope == null
        || !isAllowed(CRUDOperation.CREATE, scope) && !isAllowed(CRUDOperation.ADMINISTER, scope))
      throw new KlabResourceAccessException("Importing projects requires CREATE");
    // Import is intentionally non-destructive, including requests from older clients.
    if (workspaceManager.getProject(
            Utils.Git.isRemoteGitURL(projectUrl)
                ? Utils.Git.repositoryName(projectUrl)
                : WorkspaceManager.localImportProjectName(projectUrl))
        != null) throw new IllegalStateException("Project is already present locally");
    var storage =
        Utils.Git.withCredentials(
            this,
            scope,
            credentialId,
            () -> workspaceManager.importProject(projectUrl, workspaceName));
    if (storage == null) {
      return List.of(
          Utils.Resources.createEmpty(
              Notification.create("Import failed for " + projectUrl, Notification.Level.Error)));
    }

    var project = workspaceManager.loadProject(storage, workspaceName);

    // initial resource permissions
    var status = new ResourceInfo();
    if (scope.getIdentity() instanceof UserIdentity user) {
      status.getRights().getAllowedUsers().add(user.getUsername());
      status.setOwner(user.getUsername());
    }
    status.setFileLocation(storage instanceof FileProjectStorage fps ? fps.getRootFolder() : null);
    status.setKnowledgeClass(KnowledgeClass.PROJECT);
    status.setReviewStatus(0);
    status.setType(ResourceInfo.Type.AVAILABLE);
    status.setLegacy(false);
    status.setServiceId(serviceId());
    status.setUrn(project.getUrn());
    resourcesKbox.putStatus(status);
    //    db.commit();

    return collectProject(project, CRUDOperation.CREATE, workspaceName, scope);
  }

  public boolean createWorkspace(String workspace, Metadata metadata, UserScope scope) {
    if (scope == null
        || scope.getUser() == null
        || scope.getUser().isAnonymous()
        || scope.getUser().getUsername() == null
        || scope.getUser().getUsername().isBlank()) return false;
    /*
     * We just create the descriptor. Project URNs are unique anyway, so the workspace is a purely
     * logical entity for now.
     */
    var existing = resourcesKbox.getStatus(workspace, null);
    if (existing != null) {
      return false;
    }

    var rights = ResourcePrivileges.create(scope);

    if (rights.invalid()) {
      return false;
    }

    ResourceInfo resourceInfo = new ResourceInfo();
    resourceInfo.setType(ResourceInfo.Type.AVAILABLE);
    resourceInfo.setRights(rights);
    resourceInfo.setKnowledgeClass(KnowledgeClass.WORKSPACE);
    resourceInfo.setUrn(workspace);
    resourceInfo.setOwner(scope.getUser().getUsername());
    resourceInfo.setServiceId(serviceId());
    resourceInfo.getMetadata().putAll(metadata);
    if (!resourcesKbox.putStatus(resourceInfo)) return false;

    workspaceManager.notifyNewWorkspace(resourceInfo);

    return true;
  }

  @Override
  public org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder.Preview previewTwinProject(
      org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder.Request request, UserScope scope) {
    requireTwinProjectAuthor(scope);
    return new ResourcesTwinProjectBuilder(this).preview(request, scope);
  }

  @Override
  public synchronized org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder.Created createTwinProject(
      org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder.Create request, UserScope scope) {
    requireTwinProjectAuthor(scope);
    if (request == null || request.revision() == null || request.project() == null)
      throw new IllegalArgumentException("Preview the project before creating it.");
    var builder = new ResourcesTwinProjectBuilder(this);
    var project = request.project();
    var preview = builder.preview(project, scope);
    if (!preview.errors().isEmpty()) throw new IllegalArgumentException(String.join("\n", preview.errors()));
    if (!preview.revision().equals(request.revision()))
      throw new IllegalArgumentException("The generated files changed. Preview the project again.");
    if (resourcesKbox.getStatus(project.project(), null) != null || workspaceManager.getProject(project.project()) != null)
      throw new IllegalArgumentException("A project or asset already uses this name.");
    var workspace = resourcesKbox.getStatus(project.workspace(), null);
    boolean administrator = isAllowed(CRUDOperation.ADMINISTER, scope);
    if (workspace == null) {
      if (scope.getUser().isAnonymous()) {
        workspace = new ResourceInfo();
        workspace.setUrn(project.workspace());
        workspace.setKnowledgeClass(KnowledgeClass.WORKSPACE);
        workspace.setType(ResourceInfo.Type.AVAILABLE);
        workspace.setServiceId(serviceId());
        workspace.setOwner(scope.getUser().getUsername());
        workspace.setRights(ResourcePrivileges.empty());
        if (!resourcesKbox.putStatus(workspace)) throw new IllegalStateException("Cannot create the selected workspace.");
        workspaceManager.notifyNewWorkspace(workspace);
      } else if (!createWorkspace(project.workspace(), Metadata.create(), scope)) {
        throw new IllegalStateException("Cannot create the selected workspace.");
      }
    } else if (!allowsWorkspaceEdit(workspace, scope, administrator)
        && !(workspace.getKnowledgeClass() == KnowledgeClass.WORKSPACE && administrator
            && scope instanceof org.integratedmodelling.klab.services.scopes.ServiceUserScope local && local.isLocal())) {
      throw new KlabResourceAccessException("Cannot create projects in the selected workspace.");
    }
    builder.install(project, preview, getConfigurationSubdirectory(startupOptions(), "project-builder").toPath(), scope);
    var created = retrieve(project.project(), Project.class, scope);
    if (created == null || created.getNamespaces().stream().noneMatch(
        namespace -> preview.namespace().equals(namespace.getUrn())
            && !Utils.Notifications.hasErrors(namespace.getNotifications())))
      throw new IllegalStateException("Resources did not admit the generated namespace.");
    return new org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder.Created(
        project.workspace(), project.project(), preview.namespace());
  }

  private void requireTwinProjectAuthor(UserScope scope) {
    if (!isLocal() || scope == null || scope.getUser() == null
        || (!isAllowed(CRUDOperation.CREATE, scope) && !isAllowed(CRUDOperation.ADMINISTER, scope))
        || (scope.getUser().isAnonymous()
            && !(scope instanceof org.integratedmodelling.klab.services.scopes.ServiceUserScope local
                && local.isLocal() && isAllowed(CRUDOperation.ADMINISTER, scope))))
      throw new KlabResourceAccessException("Project generation requires an authorized local Resources service.");
  }

  public ResourceSet createProject(String workspaceName, String projectName, UserScope scope) {
    if (scope == null
        || !isAllowed(CRUDOperation.CREATE, scope) && !isAllowed(CRUDOperation.ADMINISTER, scope))
      throw new KlabResourceAccessException("Creating projects requires CREATE");

    var workspaceInfo = resourcesKbox.getStatus(workspaceName, null);

    if (workspaceInfo == null) {
      if (!createWorkspace(workspaceName, Metadata.create(), scope)) {
        return ResourceSet.empty(
            Notification.error(
                "Cannot create workspace "
                    + workspaceName
                    + " when attempting to create project "
                    + projectName
                    + " in it"));
      }
    }

    var projectInfo = resourcesKbox.getStatus(projectName, null);
    if (projectInfo != null) {
      return ResourceSet.empty(
          Notification.error(
              "Cannot create project "
                  + projectName
                  + " as asset of type "
                  + projectInfo.getKnowledgeClass()
                  + " already exists"));
    }

    var rights = ResourcePrivileges.create(scope);
    if (rights.invalid()) {
      return ResourceSet.empty(
          Notification.error(
              "Cannot create project " + projectName + ": requesting scope is not authorized"));
    }

    var ret = workspaceManager.createProject(projectName, workspaceName, scope);

    if (ret != null) {

      ResourceInfo resourceInfo = new ResourceInfo();
      resourceInfo.setType(ResourceInfo.Type.AVAILABLE);
      resourceInfo.setRights(rights);
      resourceInfo.setKnowledgeClass(KnowledgeClass.PROJECT);
      resourceInfo.setUrn(projectName);
      resourceInfo.setServiceId(serviceId());
      resourceInfo.setOwner(scope.getUser().getUsername());
      resourceInfo.setServiceId(serviceId());
      resourceInfo
          .getMetadata()
          .putAll(
              Metadata.create(
                  Metadata.DC_DATE_CREATED,
                  TimeInstant.create().toRFC3339String(),
                  "klab:serviceId",
                  serviceId(),
                  Metadata.DC_CONTRIBUTOR,
                  scope.getUser().getUsername()));

      resourcesKbox.putStatus(resourceInfo);

    } else {
      return ResourceSet.empty(Notification.error("Cannot create project " + projectName));
    }

    return ret;
  }

  public ResourceSet updateProject(
      String projectName, Manifest manifest, Metadata metadata, UserScope scope) {
    return null;
  }

  public List<ResourceSet> createEmptyDocument(
      String projectName,
      String documentUrn,
      ProjectStorage.ResourceType documentType,
      UserScope scope) {
    requireProjectOperation(projectName, CRUDOperation.CREATE, scope);
    return this.workspaceManager.createEmptyDocument(projectName, documentType, documentUrn, scope);
  }

  public List<ResourceSet> createDocument(
      KlabDocument<?> document, Project project, UserScope scope) {
    requireProjectOperation(project.getUrn(), CRUDOperation.CREATE, scope);
    return this.workspaceManager.createDocument(document, project, scope);
  }

  public List<ResourceSet> updateDocument(
      String projectName,
      String documentUrn,
      ProjectStorage.ResourceType documentType,
      String content,
      boolean overwriteExisting,
      UserScope scope) {
    requireProjectOperation(projectName, CRUDOperation.UPDATE, scope);
    var ret =
        this.workspaceManager.updateDocument(
            projectName, documentUrn, documentType, content, overwriteExisting, scope);
    invalidateCaches();
    return ret;
  }

  private void invalidateCaches() {
    concepts.invalidateAll();
    observables.invalidateAll();
  }

  public synchronized List<ResourceSet> deleteProject(String projectName, UserScope scope) {
    requireProjectOperation(projectName, CRUDOperation.DELETE, scope);

    var workspaceName = workspaceManager.getWorkspaceForProject(projectName);
    boolean deleted;
    // Repository changes can notify the workflow manager while holding the workspace lock.
    synchronized (workspaceManager) {
      deleted = workspaceName != null && workflowManager.deleteProject(projectName, scope,
          () -> workspaceManager.removeProject(projectName));
    }
    if (deleted) {
      invalidateCaches();
      // a project deletion can have deep consequences, so the client should rebuild the
      // entire workspace
      ResourceSet resourceSet = new ResourceSet();
      resourceSet
          .getNotifications()
          .add(
              Notification.info(
                  "Project "
                      + projectName
                      + " was deleted, invalidating caches and rebuilding workspace"));

      resourceSet.setWorkspace(workspaceName);

      var change = new ResourceSet.Resource();
      change.setOperation(CRUDOperation.DELETE);
      change.setResourceUrn(projectName);
      change.setKnowledgeClass(KnowledgeClass.PROJECT);
      change.setServiceId(serviceId());

      resourceSet.getProjects().add(change);

      return List.of(resourceSet);
    }
    return List.of(
        ResourceSet.empty(Notification.info("Project " + projectName + " was not deleted")));
  }

  public List<ResourceSet> deleteWorkspace(String workspaceName, UserScope scope) {
    Workspace workspace = workspaceManager.getWorkspace(workspaceName);
    if (workspace == null) {
      return List.of(
          ResourceSet.empty(Notification.info("Workspace " + workspaceName + " was not deleted")));
    }
    List<ResourceSet> changes = new ArrayList<>();
    for (Project project : List.copyOf(workspace.getProjects())) {
      changes.addAll(deleteProject(project.getUrn(), scope));
    }
    invalidateCaches();
    // TODO RESOURCES-CRUD WorkspaceManager needs an atomic removeWorkspace operation that updates
    // its in-memory index, persisted configuration and ResourceInfo catalog. Until then report the
    // partial project deletion explicitly instead of claiming the workspace itself was removed.
    changes.add(
        ResourceSet.empty(
            Notification.error(
                "TO BE IMPLEMENTED: removal of workspace descriptor " + workspaceName)));
    return changes;
  }

  public Collection<Workspace> listWorkspaces() {
    return this.workspaceManager.getWorkspaces();
  }

  @Override
  public boolean shutdown() {
    return shutdown(30);
  }

  public boolean shutdown(int secondsToWait) {

    if (reviewArchiveWorker != null) try { reviewArchiveWorker.close(); }
    catch (RuntimeException incomplete) {
      Logging.INSTANCE.warn("Archive replay has not stopped; resource stores remain open");
      return false;
    }

    if (reviewNotificationWorker != null) try { reviewNotificationWorker.close(); }
    catch (RuntimeException incomplete) {
      Logging.INSTANCE.warn("Notification replay has not stopped; resource stores remain open");
      return false;
    }

    //    serviceScope()
    //        .send(
    //            Message.MessageClass.ServiceLifecycle,
    //            Message.MessageType.ServiceUnavailable,
    //            capabilities(serviceScope()));
    //
    if (this.lspThread != null) {
      this.lspThread.interrupt();
    }

    this.kbox.close();
    try {
      this.resourcesDatabase.close();
    } catch (java.io.IOException failure) {
      Logging.INSTANCE.warn("Resources database could not be closed cleanly");
      return false;
    }

    // try {
    // projectLoader.awaitTermination(secondsToWait, TimeUnit.SECONDS);
    return super.shutdown();
    // } catch (InterruptedException e) {
    // Logging.INSTANCE.error("Error during thread termination", e);
    // }
    // return false;
  }

  @Override
  public Capabilities capabilities(Scope scope) {

    var ret = new ResourcesCapabilitiesImpl();
    ret.setModelCandidateProtocol(2);
    ret.setResourceReviewEnabled(resourceReviewEnabled());
    ret.setResourcePublicationAllowed(scope instanceof UserScope user && publicationAllowed(user));
    ret.setWorldviewProvider(workspaceManager.isWorldviewProvider());
    ret.setAdoptedWorldview(workspaceManager.getAdoptedWorldview());
    ret.setWorkspaceNames(workspaceManager.getWorkspaceURNs());
    ret.setServiceName(serviceName);
    ret.setType(Type.RESOURCES);
    ret.setUrl(getUrl());
    ret.setServerId(hardwareSignature == null ? null : ("RESOURCES_" + hardwareSignature));
    ret.setServiceId(workspaceManager.getConfiguration().getServiceId());
    ret.getServiceNotifications().addAll(serviceNotifications());
    ret.getComponents().addAll(getComponentRegistry().getInstalledComponents(scope));

    // TODO Must reflect the scope
    // permissions and roles! User must be in ADMIN group or be configured to access
    // this service. All permissions are to be given if the service is local.
    ret.setPermissions(permissions(scope));

    ret.setSemanticSearchCapable(semanticSearchAvailable.get());
    ret.getExportSchemata().putAll(ResourceTransport.INSTANCE.getExportSchemata());
    ret.getImportSchemata().putAll(ResourceTransport.INSTANCE.getImportSchemata());

    return ret;
  }

  @Override
  public <T extends KlabAsset> T retrieve(String urn, Class<T> assetClass, UserScope scope) {
    if (org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial.class
        .isAssignableFrom(assetClass)) {
      var material =
          org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial.coordinates(urn);
      if (material.isDirectory())
        requireMaterialWrite(material.getProjectName(), SubmissionMode.ADD, scope);
      else requireMaterialRead(material.getProjectName(), scope);
      return assetClass.cast(workspaceManager.readMaterial(material));
    }
    if (org.integratedmodelling.klab.api.digitaltwin.GridAlignment.class.isAssignableFrom(
        assetClass)) {
      var definition = workspaceManager.retrieve(urn, KimSymbolDefinition.class);
      if (definition == null) return null;
      return assetClass.cast(
          org.integratedmodelling.klab.runtime.scale.space.GridAlignmentSupport.decode(
              definition, serviceId()));
    }

    if (Workspace.class.isAssignableFrom(assetClass))
      return assetClass.cast(retrieveWorkspace(urn, scope));
    // TODO RESOURCES-CRUD enforce the asset's ResourcePrivileges for every branch.
    var workflowClass = workflowKnowledgeClass(assetClass);
    if (workflowClass != null) {
      return assetClass.cast(workflowManager.retrieve(urn, workflowClass, scope));
    } else if (Resource.class.isAssignableFrom(assetClass)) {
      return assetClass.cast(retrieveResource(urn, scope));
    } else if (KimObservable.class.isAssignableFrom(assetClass)) {
      return (T) resolveObservableInternal(urn);
    } else if (KimConcept.class.isAssignableFrom(assetClass)) {
      return (T) resolveConceptInternal(urn);
    } else if (Codelist.class.isAssignableFrom(assetClass)) {
      return assetClass.cast(deriveConceptCodelist(urn));
    } else if (AdapterDescriptor.class.isAssignableFrom(assetClass)) {
      return assetClass.cast(
          super.info(urn, KnowledgeClass.RESOURCE_ADAPTER, AdapterDescriptor.class, scope));
    } else if (Worldview.class.isAssignableFrom(assetClass)) {
      var ret = retrieveWorldview(scope);
      if (ret != null && java.util.Objects.equals(ret.getUrn(), urn)) {
        return assetClass.cast(ret);
      }
    }
    T result;
    if (assetClass == KimModel.class) {
      var source = workspaceManager.modelSource(urn);
      if (source instanceof KimSymbolDefinition definition) {
        requireProjectOperation(definition.getProjectName(), CRUDOperation.READ, scope);
        result = assetClass.cast(new org.integratedmodelling.common.services.client.engine.TableModel(definition).model());
      } else result = assetClass.cast(source);
    } else result = workspaceManager.retrieve(urn, assetClass);
    if (result instanceof Project project)
      requireProjectOperation(project.getUrn(), CRUDOperation.READ, scope);
    if (result instanceof KlabDocument<?> document)
      requireProjectOperation(document.getProjectName(), CRUDOperation.READ, scope);
    if (result instanceof KimSymbolDefinition definition && "table".equals(definition.getDefineClass()))
      requireProjectOperation(definition.getProjectName(), CRUDOperation.READ, scope);
    if (result instanceof KimAssetImpl asset && asset.getServiceId() == null)
      asset.setServiceId(serviceId());
    if (result instanceof KlabDocumentImpl<?> document && document.getServiceId() == null)
      document.setServiceId(serviceId());
    if (result instanceof KimNamespace namespace)
      return assetClass.cast(
          (namespaceModelIndex == null ? new NamespaceModelIndex() : namespaceModelIndex)
              .forTransport(namespace));
    return result;
  }

  /** Build the portable code mapping declared below an ontology concept. */
  private Codelist deriveConceptCodelist(String rootConceptUrn) {
    var path = workspaceManager.conceptDeclarationPath(rootConceptUrn);
    if (path.isEmpty()) return null;
    return ConceptCodelistBuilder.build(
        rootConceptUrn, path.getLast(), serviceId(), this::resolveConceptInternal);
  }

  @Override
  public <T extends KlabAsset> List<T> list(Class<T> assetClass, UserScope scope) {
    if (Workspace.class.isAssignableFrom(assetClass)) {
      return workspaceManager.list(assetClass).stream()
          .filter(
              workspace ->
                  allowsWorkspaceRead(
                      resourcesKbox.getStatus(workspace.getUrn(), null),
                      scope,
                      scope != null && isAllowed(CRUDOperation.ADMINISTER, scope)))
          .map(workspace -> assetClass.cast(projectWorkspaceForUser((Workspace) workspace, scope)))
          .toList();
    }
    // TODO RESOURCES-CRUD filter every result using the requesting scope and ResourcePrivileges.
    var workflowClass = workflowKnowledgeClass(assetClass);
    if (workflowClass != null) {
      return workflowManager.list(workflowClass, scope).stream().map(assetClass::cast).toList();
    } else if (Resource.class.isAssignableFrom(assetClass)) {
      return resourcesKbox.listResourcesUrns().stream()
          .map(urn -> retrieve(urn, assetClass, scope))
          .filter(Objects::nonNull)
          .toList();
    } else if (AdapterDescriptor.class.isAssignableFrom(assetClass)) {
      return super.query(
              Parameters.create(), KnowledgeClass.RESOURCE_ADAPTER, AdapterDescriptor.class, scope)
          .stream()
          .map(assetClass::cast)
          .toList();
    }
    if (Worldview.class.isAssignableFrom(assetClass)) {
      var worldview = retrieveWorldview(scope);
      return worldview == null ? List.of() : List.of(assetClass.cast(worldview));
    }
    return workspaceManager.list(assetClass).stream()
        .filter(
            asset ->
                asset instanceof KlabDocument<?> document
                    ? canProjectOperation(document.getProjectName(), CRUDOperation.READ, scope)
                    : !(asset instanceof Project project)
                        || canProjectOperation(project.getUrn(), CRUDOperation.READ, scope))
        .toList();
  }

  @Override
  public List<ResourceSet> delete(String urn, KnowledgeClass knowledgeClass, UserScope scope) {
    switch (knowledgeClass) {
      case RESOURCE:
        return List.of(deleteCatalogResource(urn, null, scope));
      case ADDITIONAL_MATERIAL:
        var material =
            org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial.coordinates(
                urn);
        if (material.isDirectory())
          requireMaterialWrite(material.getProjectName(), SubmissionMode.ADD, scope);
        requireProjectOperation(material.getProjectName(), CRUDOperation.DELETE, scope);
        return workspaceManager.deleteMaterial(material, scope);
      case PROJECT:
        return deleteProject(urn, scope);
      case WORKSPACE:
        return deleteWorkspace(urn, scope);
      case NAMESPACE,
      BEHAVIOR,
      APPLICATION,
      SCRIPT,
      TESTCASE,
      OBSERVATION_STRATEGY_DOCUMENT,
      ONTOLOGY:
        String[] urns = urn.split("/");
        if (urns.length < 2) {
          throw new KlabIllegalArgumentException(
              "Invalid URN " + urn + " for deletion: must contain at least the project name");
        }
        return deleteDocument(
            urns[urns.length - 2], urns[urns.length - 1], knowledgeClass.getResourceType(), scope);
      case COMPONENT:
        // Qualified component URNs identify project behavior documents, not installed extensions.
        int separator = urn.lastIndexOf('/');
        if (separator >= 0) {
          String project = urn.substring(0, separator);
          project = project.substring(project.lastIndexOf('/') + 1);
          return deleteDocument(
              project, urn.substring(separator + 1), ProjectStorage.ResourceType.BEHAVIOR, scope);
        }
        getComponentRegistry().unloadComponent(urn, Urn.of(urn).getVersion());
        // TODO delete from registry!
        // TODO RESOURCE
        break;
      case FLOW_STATE:
        {
          var coordinates =
              org.integratedmodelling.klab.api.services.resources.workflow.WorkflowUrns.parse(
                  urn, knowledgeClass);
          workflowManager.deleteState(coordinates.ownerId(), coordinates.artifactId(), scope);
          var state = new FlowImpl.StateImpl();
          state.setFlowId(coordinates.ownerId());
          state.setId(coordinates.artifactId());
          return List.of(workflowResource(state, KnowledgeClass.FLOW_STATE, CRUDOperation.DELETE));
        }
      case FLOW_ATTACHMENT:
        {
          var coordinates =
              org.integratedmodelling.klab.api.services.resources.workflow.WorkflowUrns.parse(
                  urn, knowledgeClass);
          workflowManager.deleteAttachment(coordinates.ownerId(), coordinates.artifactId(), scope);
          var attachment = new FlowImpl.AttachmentImpl();
          attachment.setFlowId(coordinates.ownerId());
          attachment.setId(coordinates.artifactId());
          return List.of(
              workflowResource(attachment, KnowledgeClass.FLOW_ATTACHMENT, CRUDOperation.DELETE));
        }
    }

    return List.of(ResourceSet.empty(Notification.error("Cannot delete " + urn)));
  }

  @Override
  public ResourceSet resolve(String urn, KnowledgeClass assetClass, UserScope scope) {

    if (isWorkflowKnowledgeClass(assetClass)) {
      return workflowResource(
          workflowManager.retrieve(urn, assetClass, scope), assetClass, CRUDOperation.UPDATE);
    }

    ResourceSet.Resource desiredResource = null;

    var ret =
        switch (assetClass) {
          case NAMESPACE -> {
            var namespace = workspaceManager.getNamespace(urn);
            if (namespace != null) {
              desiredResource =
                  new ResourceSet.Resource(
                      serviceId(),
                      namespace.getUrn(),
                      namespace.getProjectName(),
                      namespace.getVersion(),
                      KnowledgeClass.NAMESPACE,
                      namespace.getLastUpdateTimestamp(),
                      false);
            }
            yield desiredResource == null ? null : ResourceSet.of(desiredResource);
          }
          case ONTOLOGY -> {
            var ontology = workspaceManager.getOntology(urn);
            if (ontology != null) {
              desiredResource =
                  new ResourceSet.Resource(
                      serviceId(),
                      ontology.getUrn(),
                      ontology.getProjectName(),
                      ontology.getVersion(),
                      KnowledgeClass.ONTOLOGY,
                      ontology.getLastUpdateTimestamp(),
                      false);
            }
            yield desiredResource == null ? null : ResourceSet.of(desiredResource);
          }
          case BEHAVIOR, TESTCASE, APPLICATION, SCRIPT -> {
            var behavior = retrieveBehavior(urn, scope);
            if (behavior != null) {
              desiredResource =
                  new ResourceSet.Resource(
                      serviceId(),
                      behavior.getUrn(),
                      behavior.getProjectName(),
                      behavior.getVersion(),
                      assetClass,
                      behavior.getLastUpdateTimestamp(),
                      false);
            }
            yield desiredResource == null ? null : ResourceSet.of(desiredResource);
          }
          case OBSERVATION_STRATEGY_DOCUMENT -> {
            var strategies = workspaceManager.getStrategyDocument(urn);
            if (strategies != null) {
              desiredResource =
                  new ResourceSet.Resource(
                      serviceId(),
                      strategies.getUrn(),
                      strategies.getProjectName(),
                      strategies.getVersion(),
                      KnowledgeClass.OBSERVATION_STRATEGY_DOCUMENT,
                      strategies.getLastUpdateTimestamp(),
                      false);
            }
            yield desiredResource == null ? null : ResourceSet.of(desiredResource);
          }
          case COMPONENT -> resolveComponentExtension(urn, scope);
          case RESOURCE_ADAPTER -> resolveResourceAdapter(urn, scope);
          case MODEL -> resolveModelAsset(urn, scope);
          case RESOURCE -> resolveResourceUrn(urn, scope);
          case WORKSPACE -> {
            var workspace = retrieveWorkspace(urn, scope);
            if (workspace == null) {
              yield null;
            }
            var resolved = new ResourceSet();
            for (var project : workspace.getProjects()) {
              resolved =
                  Utils.Resources.merge(
                      resolved, resolveProjectAsset(project.getUrn(), workspace.getUrn(), scope));
            }
            yield resolved;
          }
          case PROJECT ->
              resolveProjectAsset(urn, workspaceManager.getWorkspaceForProject(urn), scope);
          case OBSERVATION_STRATEGY -> null;
          case CONCEPT_STATEMENT -> null;
          case WORLDVIEW -> resolveWorldview(urn, scope);
          case SERVICE_IMPLEMENTATION -> {
            var version = Version.splitVersion(urn);
            yield resolveServiceCall(version.getFirst(), version.getSecond(), scope);
          }
          case INFORMATION -> {
            if (urn.startsWith("export-schema:")) {
              yield resolveExportSchema(urn.substring("export-schema:".length()), null, scope);
            }
            if (urn.startsWith("import-schema:")) {
              yield resolveImportSchema(urn.substring("import-schema:".length()), null, scope);
            }
            yield null;
          }
          default -> null;
        };

    if (ret != null) {
      return addDependencies(ret, scope);
    }

    return ResourceSet.empty(
        Notification.error("Cannot resolve " + assetClass.name().toLowerCase() + " " + urn));
  }

  /**
   * Get all the worldview resources for the named worldview available to the scope. These will be
   * all the ontology and observation strategy documents participating to the worldview, managed by
   * this service and allowed for the scope, plus any metadata from the correspondent projects.
   *
   * @param scope
   * @return
   */
  private ResourceSet resolveWorldview(String urn, Scope scope) {
    if (workspaceManager.isWorldviewProvider()) {
      return workspaceManager.resolveWorldview(urn, scope);
    }
    return ResourceSet.empty(Notification.error("Worldview resolution not implemented"));
  }

  @Override
  public <T extends KlabAsset> List<ResourceSet> submit(
      T asset, SubmissionMode submissionMode, UserScope scope) {
    if (asset == null || asset.getUrn() == null || asset.getUrn().isBlank()) {
      throw new KlabIllegalArgumentException("Submitted assets must have a nonblank URN");
    }
    if (submissionMode == SubmissionMode.PUBLISH && !(asset instanceof Resource)) {
      return List.of(
          ResourceSet.empty(
              Notification.error("PUBLISH is only supported for the Resource contract")));
    }
    if (submissionMode == SubmissionMode.VALIDATE) {
      if (!(asset instanceof Workspace))
        throw new KlabIllegalArgumentException("VALIDATE requires a workspace");
      var changes = workspaceManager.validateDeferred(asset.getUrn(), scope);
      invalidateCaches();
      return changes;
    }
    if (submissionMode == SubmissionMode.UPDATE_DEFERRED) {
      if (!(asset instanceof org.integratedmodelling.klab.api.lang.kim.KimOntology
          || asset instanceof org.integratedmodelling.klab.api.lang.kim.KimNamespace))
        throw new KlabIllegalArgumentException(
            "Deferred validation requires an ontology or namespace");
      var document = (KlabDocument<?>) asset;
      requireProjectOperation(document.getProjectName(), CRUDOperation.UPDATE, scope);
      return workspaceManager.saveDeferred(document, scope);
    }
    switch (asset) {
      case org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial material:
        requireMaterialWrite(material.getProjectName(), submissionMode, scope);
        return workspaceManager.writeMaterial(material, submissionMode, scope);
      case Workflow workflow:
        return List.of(
            workflowResource(
                workflowManager.submitWorkflow(workflow, submissionMode, scope),
                KnowledgeClass.WORKFLOW,
                CRUDOperation.UPDATE));
      case Flow flow:
        var initialState =
            flow.getStates().size() == 1 ? flow.getStates().values().iterator().next() : null;
        if (initialState != null) {
          if (initialState.getAssetUrn() == null) initialState.setAssetUrn(flow.getAssetUrn());
          if (initialState.getAssetType() == null) initialState.setAssetType(flow.getAssetType());
        }
        return List.of(
            workflowResource(
                withFlowTarget(initialState, scope, () -> workflowManager.submitFlow(flow, submissionMode, scope)),
                KnowledgeClass.FLOW,
                CRUDOperation.CREATE));
      case Flow.State state:
        return List.of(
            workflowResource(
                workflowManager.submitState(state, submissionMode, scope),
                KnowledgeClass.FLOW_STATE,
                CRUDOperation.UPDATE));
      case Resource resource:
        if (submissionMode == SubmissionMode.PUBLISH && !resource.getLocalFiles().isEmpty())
          return List.of(ResourceSet.empty(Notification.error("Transfer publication files with the resource")));
        if (!isLocal() && submissionMode != SubmissionMode.PUBLISH
            && (submissionMode == SubmissionMode.CREATE_OR_UPDATE || submissionMode == SubmissionMode.ADD))
          return List.of(ResourceSet.empty(Notification.error("Create the first resource version on a local Resources service")));
        return List.of(ingestResource(resource, submissionMode, scope));
      case Workspace workspace:
        if (resourcesKbox.getStatus(workspace.getUrn(), null) != null) {
          if (submissionMode == SubmissionMode.ADD) {
            return List.of();
          }
          if (submissionMode == SubmissionMode.REPLACE) {
            return updateWorkspaceSettings(
                    workspace.getUrn(), workspace.getMetadata(), workspace.getPrivileges(), scope)
                ? List.of(workspaceChange(workspace.getUrn(), CRUDOperation.UPDATE_METADATA))
                : List.of(
                    ResourceSet.empty(
                        Notification.error(
                            "Workspace settings require its owner or a service administrator")));
          }
          return List.of(
              ResourceSet.empty(
                  Notification.error(
                      "TO BE IMPLEMENTED: updating workspace " + workspace.getUrn())));
        }
        return createWorkspace(workspace.getUrn(), workspace.getMetadata(), scope)
            ? List.of(workspaceChange(workspace.getUrn(), CRUDOperation.CREATE))
            : List.of(
                ResourceSet.empty(
                    Notification.error("Cannot create workspace " + workspace.getUrn())));
      case Project project:
        var coordinates = project.getUrn().split("/", 2);
        if (coordinates.length != 2) {
          return List.of(
              ResourceSet.empty(
                  Notification.error(
                      "A submitted project URN must be workspace/project: " + project.getUrn())));
        }
        var existingProject = workspaceManager.getProject(coordinates[1]);
        if (existingProject != null) {
          if (submissionMode == SubmissionMode.ADD) {
            return List.of();
          }
          if (submissionMode == SubmissionMode.REPLACE && project.getManifest() == null) {
            return List.of(
                workspaceManager.replaceProjectSettings(
                    coordinates[0], coordinates[1], project.getSettings(), scope));
          }
          return List.of(
              ResourceSet.empty(
                  Notification.error(
                      "TO BE IMPLEMENTED: project updates through submit require manifest and history support")));
        }
        return List.of(createProject(coordinates[0], coordinates[1], scope));
      case KlabDocument<?> document:
        var project =
            document.getProjectName() == null
                ? null
                : workspaceManager.getProject(document.getProjectName());
        if (project == null) {
          return List.of(
              ResourceSet.empty(
                  Notification.error(
                      "Document "
                          + document.getUrn()
                          + " references an unknown project "
                          + document.getProjectName())));
        }
        var knowledgeClass = KlabAsset.classify(document);
        requireProjectOperation(
            document.getProjectName(),
            submissionMode == SubmissionMode.ADD ? CRUDOperation.CREATE : CRUDOperation.UPDATE,
            scope);
        if (submissionMode == SubmissionMode.MERGE) {
          return List.of(
              ResourceSet.empty(
                  Notification.error(
                      "TO BE IMPLEMENTED: document merge for " + document.getUrn())));
        }
        if (document.getProjectName() == null || document.getSourceCode() == null) {
          throw new KlabIllegalArgumentException(
              "Submitted documents must provide projectName and sourceCode");
        }
        //        if (document instanceof KActorsBehavior) {
        //          return List.of(
        //              ResourceSet.empty(
        //                  Notification.error(
        //                      "TO BE IMPLEMENTED: WorkspaceManager cannot update k.Actors
        // documents yet")));
        //        }
        var existingDocument = retrieve(document.getUrn(), knowledgeClass.getAssetClass(), scope);
        if (org.integratedmodelling.klab.api.services.resources.AuthoringSource.id(document) != null
            && submissionMode == SubmissionMode.ADD)
          return List.of(
              ResourceSet.empty(
                  Notification.error(
                      "New document creation cannot select an existing authoring source")));
        if (existingDocument != null && submissionMode == SubmissionMode.ADD) {
          return List.of(
              ResourceSet.empty(
                  Notification.error(
                      "ADD requested for an existing document " + document.getUrn())));
        }
        if (submissionMode == SubmissionMode.UPDATE
            || ((existingDocument != null
                    || org.integratedmodelling.klab.api.services.resources.AuthoringSource.id(
                            document)
                        != null)
                && submissionMode == SubmissionMode.CREATE_OR_UPDATE)) {

          // UPDATE currently replaces the source in file storage. Version history is pending
          // storage support and is called out explicitly in docs/RESOURCES.md. Do not make UPDATE
          // conditional on semantic retrieval: a document with errors may be absent from semantic
          // indexes while its file remains the project's source of truth.
          return updateDocument(
              document.getProjectName(),
              org.integratedmodelling.klab.api.services.resources.AuthoringSource.selector(
                  document),
              ProjectStorage.ResourceType.classify(document),
              document.getSourceCode(),
              submissionMode == SubmissionMode.CREATE_OR_UPDATE,
              scope);
        } else if (existingDocument == null
            && (submissionMode == SubmissionMode.ADD
                || submissionMode == SubmissionMode.CREATE_OR_UPDATE)) {
          return createDocument(document, project, scope);
        }
        return List.of(
            ResourceSet.empty(
                Notification.error(
                    "Cannot "
                        + submissionMode
                        + " document "
                        + document.getUrn()
                        + " in project "
                        + document.getProjectName())));
      default:
        return List.of(
            ResourceSet.empty(
                Notification.error(
                    "TO BE IMPLEMENTED: submit "
                        + KlabAsset.classify(asset)
                        + " "
                        + asset.getUrn())));
    }
  }

  private ResourceSet resolveModelAsset(String urn, UserScope scope) {
    var model = workspaceManager.modelSource(urn);
    if (model == null) return null;
    if (model instanceof KimSymbolDefinition) requireProjectOperation(model.getProjectName(), CRUDOperation.READ, scope);
    var resolved = resolve(model.getNamespace(), KnowledgeClass.NAMESPACE, scope);
    var namespace = workspaceManager.getNamespace(model.getNamespace());
    resolved
        .getResults()
        .add(
            new ResourceSet.Resource(
                serviceId(),
                model.getUrn(),
                model.getProjectName(),
                namespace == null ? Version.EMPTY_VERSION : namespace.getVersion(),
                KnowledgeClass.MODEL,
                namespace == null ? 0L : namespace.getLastUpdateTimestamp(),
                false));
    return resolved;
  }

  private ResourceSet resolveProjectAsset(String urn, String workspace, Scope scope) {
    var project = workspaceManager.getProject(urn);
    if (project == null) {
      return null;
    }
    return Utils.Resources.merge(
        collectProject(project, CRUDOperation.READ, workspace, scope).toArray(ResourceSet[]::new));
  }

  private ResourceSet workspaceChange(String workspaceUrn, CRUDOperation operation) {
    var result = new ResourceSet();
    result.setWorkspace(workspaceUrn);
    result.setEmpty(false);
    result
        .getResults()
        .add(
            new ResourceSet.Resource(
                operation,
                serviceId(),
                workspaceUrn,
                null,
                Version.EMPTY_VERSION,
                KnowledgeClass.WORKSPACE,
                System.currentTimeMillis(),
                false));
    return result;
  }

  /** Graphs use the same authorized projection as CRUD, never raw workflow-store aggregates. */
  @Override
  protected Object flowChartSource(String urn, KnowledgeClass assetClass, UserScope scope) {
    if (assetClass == KnowledgeClass.FLOW || assetClass == KnowledgeClass.WORKFLOW)
      return workflowManager.retrieve(urn, assetClass, scope);
    return super.flowChartSource(urn, assetClass, scope);
  }

  @Override
  public <T> T info(String urn, KnowledgeClass assetClass, Class<T> infoClass, UserScope scope) {
    if (infoClass == String.class) {
      var kinds = FixtureDocumentation.infoKinds(assetClass, urn);
      if (!kinds.isEmpty()) {
        var catalog = documentation(kinds, Set.of(urn), scope);
        var markdown = catalog.getChildren().stream()
            .flatMap(entry -> java.util.stream.Stream.concat(
                java.util.stream.Stream.of(entry), entry.getChildren().stream()))
            .map(entry -> entry.get(FixtureDocumentation.MARKDOWN, String.class))
            .distinct()
            .collect(Collectors.joining("\n\n---\n\n"));
        return markdown.isEmpty() ? null : infoClass.cast(markdown);
      }
    }
    if (isCommonInformationClass(assetClass, infoClass)) {
      return super.info(urn, assetClass, infoClass, scope);
    }
    if (KlabAsset.class.isAssignableFrom(infoClass)
        && KnowledgeClass.classify((Class<? extends KlabAsset>) infoClass) == assetClass) {
      return (T) retrieve(urn, (Class<? extends KlabAsset>) infoClass, scope);
    } else if (infoClass == String.class) {
      var asset = retrieve(urn, assetClass.getAssetClass(), scope);
      if (asset != null
          && (assetClass == KnowledgeClass.CONCEPT || assetClass == KnowledgeClass.OBSERVABLE)) {
        return infoClass.cast(
            org.integratedmodelling.klab.runtime.language.SyntacticDocumentation.describeWithPaths(
                urn, asset, workspaceManager::conceptDeclarationPath));
      }
      return asset == null ? null : (T) asset.getUrn();
    } else if (infoClass.isAssignableFrom(ResourceInfo.class)) {
      return (T) resourceInfo(urn, scope);
    } else if (assetClass == KnowledgeClass.INFORMATION) {
      if (LanguageDescriptor.class.isAssignableFrom(infoClass)) {
        return (T) workspaceManager.getLanguageDescriptor();
      }
    } else if (assetClass == KnowledgeClass.MODEL && Coverage.class.isAssignableFrom(infoClass)) {
      // TODO RESOURCES-CRUD implement model coverage computation in WorkspaceManager/ModelKbox.
      return null;
    }
    throw new KlabIllegalArgumentException("Cannot retrieve info for " + assetClass + " " + urn);
  }

  @Override
  public <T> List<T> query(
      Parameters<String> query, KnowledgeClass assetClass, Class<T> infoClass, UserScope scope) {
    query = query == null ? Parameters.create() : query;
    if (assetClass == KnowledgeClass.INFORMATION && infoClass == DomainObject.class
        && query.containsKey(FixtureDocumentation.KINDS)) {
      var kinds = EnumSet.noneOf(FixtureDocumentation.Kind.class);
      for (var kind : query.getList(FixtureDocumentation.KINDS, String.class)) {
        try {
          kinds.add(FixtureDocumentation.Kind.valueOf(kind));
        } catch (IllegalArgumentException invalid) {
          throw new KlabIllegalArgumentException("Unknown documentation fixture kind " + kind);
        }
      }
      var targets = Set.copyOf(query.getList(FixtureDocumentation.TARGETS, String.class));
      return List.of(infoClass.cast(documentation(kinds, targets, scope)));
    }
    if (assetClass == KnowledgeClass.MODEL && infoClass == ResourceSet.class
        && scope instanceof ContextScope context && context.getResolutionCycleBinding() != null)
      return (List<T>) List.of(modelCandidates(
          org.integratedmodelling.klab.api.services.resources.ModelCandidateRequest.from(query), scope));
    if (isCommonInformationClass(assetClass, infoClass)
        && (assetClass == KnowledgeClass.COMPONENT
            || assetClass == KnowledgeClass.RESOURCE_ADAPTER
            || assetClass == KnowledgeClass.SERVICE_IMPLEMENTATION)) {
      return super.query(query == null ? Parameters.create() : query, assetClass, infoClass, scope);
    }
    if (query.isEmpty()) {
      if (KlabAsset.class.isAssignableFrom(infoClass)) {
        return (List<T>) list((Class<? extends KlabAsset>) infoClass, scope);
      }
      return list(assetClass.getAssetClass(), scope).stream()
          .map(asset -> info(asset.getUrn(), assetClass, infoClass, scope))
          .filter(Objects::nonNull)
          .toList();
    }

    if (assetClass == KnowledgeClass.MODEL
        && ResourceSet.class.isAssignableFrom(infoClass)
        && query.get("observable", Observable.class) != null
        && query.get("geometry", Geometry.class) != null
        && scope instanceof ContextScope contextScope) {
      return (List<T>)
          List.of(
              resolveModels(
                  query.get("observable", Observable.class),
                  query.get("geometry", Geometry.class),
                  query.get("contextObservable", Concept.class),
                  query.getList("resolutionConstraints", ResolutionConstraint.class),
                  contextScope,
                  ModelDiscoveryMode.fromParameter(query.get(ModelDiscoveryMode.PARAMETER))));
    }

    var unsupported =
        query.keySet().stream()
            .filter(
                key ->
                    !Set.of("urn", "query", "limit", "maxResults", "includePublishedLocal")
                        .contains(key))
            .toList();
    if (!unsupported.isEmpty()) {
      throw new KlabIllegalArgumentException(
          "TO BE IMPLEMENTED: query parameters " + unsupported + " for " + assetClass);
    }

    var pattern = Objects.toString(query.getOrDefault("urn", query.get("query")), "");
    if (ResourceInfo.class.isAssignableFrom(infoClass)) {
      Integer requestedLimit = query.get("limit", Integer.class);
      if (requestedLimit == null) {
        requestedLimit = query.get("maxResults", ResourceIndexer.MAX_RESULT_COUNT);
      }
      int maxResults = Math.max(1, Math.min(100, requestedLimit));
      return (List<T>)
          queryResources(
              pattern,
              scope,
              maxResults,
              Boolean.TRUE.equals(query.get("includePublishedLocal", Boolean.class)),
              assetClass);
    }
    return list(assetClass.getAssetClass(), scope).stream()
        .filter(asset -> asset.getUrn().matches(pattern))
        .map(asset -> info(asset.getUrn(), assetClass, infoClass, scope))
        .filter(Objects::nonNull)
        .toList();
  }

  @Override
  public DomainObject documentation(Set<FixtureDocumentation.Kind> kinds, Set<String> targets,
      UserScope scope) {
    var registry = getComponentRegistry();
    return kinds.isEmpty() || registry == null
        ? FixtureDocumentation.catalog()
        : registry.documentation(kinds, targets, scope);
  }

  @Override
  public String serviceId() {
    return workspaceManager.getConfiguration().getServiceId();
  }

  @Override
  public org.integratedmodelling.klab.api.services.resources.ValueSourceRevision valueSourceRevision(UserScope scope) {
    // Same visibility as list(KimNamespace.class, scope), with one access check per project
    // for this caller and this request. Never retain a project grant across cycles.
    var readable = new java.util.HashMap<String, Boolean>();
    var sources = workspaceManager.getNamespaces().stream()
        .filter(ns -> readable.computeIfAbsent(ns.getProjectName(),
            project -> canProjectOperation(project, CRUDOperation.READ, scope)))
        .toList();
    return org.integratedmodelling.klab.api.services.resources.ValueSourceRevision.capture(
        serviceId(), sources);
  }

  /** Supply authorized syntactic sources without accessing the requesting graph or semantic actor. */
  public ResourceSet modelCandidates(
      org.integratedmodelling.klab.api.services.resources.ModelCandidateRequest request, UserScope scope) {
    return org.integratedmodelling.common.knowledge.ModelCandidateSources.freeze(serviceId(), request,
        () -> org.integratedmodelling.common.knowledge.ModelCandidateSources.capture(
            list(KimNamespace.class, scope), request, serviceId(), getUrl()));
  }

  public KimConcept.Descriptor describeConcept(String conceptUrn) {
    return workspaceManager.describeConcept(conceptUrn);
  }

  @Override
  public KimConcept declareConcept(String definition) {
    try {
      return concepts.get(removeExcessParentheses(definition));
    } catch (ExecutionException e) {
      serviceScope().warn("invalid concept definition: " + definition);
    }
    return null;
  }

  @Override
  public KimObservable declareObservable(String definition) {
    try {
      return observables.get(removeExcessParentheses(definition));
    } catch (ExecutionException e) {
      serviceScope().warn("invalid observable definition: " + definition);
    }
    return null;
  }

  public KimConcept resolveConceptInternal(String definition) {
    var parsed = this.workspaceManager.resolveConcept(definition);
    if (parsed != null) {
      boolean errors = false;
      for (var notification : parsed.getNotifications()) {
        if (notification.message().level() == LanguageValidationScope.Level.ERROR) {
          errors = true;
          serviceScope().error(notification.message().message());
        } else if (notification.message().level() == LanguageValidationScope.Level.WARNING) {
          serviceScope().error(notification.message().message());
        }
      }
      return errors ? null : LanguageAdapter.INSTANCE.adaptSemantics(parsed, null, null, null);
    }
    return null;
  }

  public KimObservable resolveObservableInternal(String definition) {
    var parsed = this.workspaceManager.resolveObservable(removeExcessParentheses(definition));
    if (parsed != null) {
      boolean errors = false;
      for (var notification : parsed.getNotifications()) {
        if (notification.message().level() == LanguageValidationScope.Level.ERROR) {
          errors = true;
          serviceScope().error(notification.message().message());
        } else if (notification.message().level() == LanguageValidationScope.Level.WARNING) {
          serviceScope().error(notification.message().message());
        }
      }
      return errors ? null : LanguageAdapter.INSTANCE.adaptObservable(parsed, null, null, null);
    }
    return null;
  }

  private String removeExcessParentheses(String definition) {
    return org.integratedmodelling.common.utils.SemanticSyntax.stripOuterParentheses(definition);
  }

  public List<ResourceSet> resolveProjects(Collection<String> projects, Scope scope) {

    ResourceSet ret = new ResourceSet();

    // TODO
    //        for (String projectName : this.configuration.getProjectConfiguration().keySet()) {
    //            if (projects.contains(projectName)) {
    ////                if (!localProjects.containsKey(projectName)) {
    ////                    importProject(projectName, this.configuration.getProjectConfiguration()
    // .get
    // (projectName));
    ////                }
    //                ret = Utils.Resources.merge(ret, collectProject(projectName, scope));
    //            }
    //        }

    return List.of(); // sort(ret, scope);
  }

  private ResourceSet sort(ResourceSet ret, Scope scope) {

    Graph<String, DefaultEdge> graph = new DefaultDirectedGraph<>(DefaultEdge.class);

    for (ResourceSet.Resource ns : ret.getNamespaces()) {

      // TODO use a recursive function to capture n-th level deps that aren't resolved
      // directly, although this doesn't apply if we have the whole workspace

      graph.addVertex(ns.getResourceUrn());
      KimNamespace namespace = retrieveNamespace(ns.getResourceUrn(), scope);
      if (namespace == null) {
        ret.setEmpty(true);
        return ret;
      }
      for (String imp : namespace.getImports().keySet()) {
        KimNamespace imported = retrieveNamespace(imp, scope);
        if (imported == null) {
          ret.setEmpty(true);
          return ret;
        }
        graph.addVertex(imported.getUrn());
        if (imported.getUrn().equals(namespace.getUrn())) {
          System.out.println("DIO ZAPPA");
        }
        graph.addEdge(imported.getUrn(), namespace.getUrn());
      }
    }

    TopologicalOrderIterator<String, DefaultEdge> order = new TopologicalOrderIterator<>(graph);
    Map<String, ResourceSet.Resource> toSort = new HashMap<>();
    ret.getNamespaces().forEach((ns) -> toSort.put(ns.getResourceUrn(), ns));
    ret.getNamespaces().clear();
    while (order.hasNext()) {
      ret.getNamespaces().add(toSort.get(order.next()));
    }

    return ret;
  }

  /**
   * Collect all known project data, fulfilling any missing external dependencies but not sorting
   * the results by dependency as this could be one step in a multiple-project setup. If external
   * dependencies are needed and unsatisfied, return an empty resourceset.
   *
   * @param project
   * @param scope
   * @return
   */
  private List<ResourceSet> collectProject(
      Project project, CRUDOperation operation, String workspace, Scope scope) {

    List<ResourceSet> ret = new ArrayList<>();

    List<KimOntology> ontologies =
        this.workspaceManager.getOntologies(false).stream()
            .filter(o -> project.getUrn().equals(o.getProjectName()))
            .toList();
    List<KimNamespace> namespaces =
        this.workspaceManager.getNamespaces().stream()
            .filter(o -> project.getUrn().equals(o.getProjectName()))
            .toList();
    List<KimObservationStrategyDocument> strategies =
        this.workspaceManager.getStrategyDocuments().stream()
            .filter(o -> project.getUrn().equals(o.getProjectName()))
            .toList();
    List<KActorsBehavior> behaviors =
        this.workspaceManager.getBehaviors().stream()
            .filter(o -> project.getUrn().equals(o.getProjectName()))
            .toList();

    // Resources work independently and do not come with the project data.

    // check if the worldview is impacted, too
    var worldviewOntologies =
        retrieveWorldview().getOntologies().stream()
            .map(KlabAsset::getUrn)
            .collect(Collectors.toSet());
    var worldviewStrategies =
        retrieveWorldview().getObservationStrategies().stream()
            .map(KlabAsset::getUrn)
            .collect(Collectors.toSet());

    var conts =
        Sets.intersection(
            worldviewOntologies,
            ontologies.stream().map(KlabAsset::getUrn).collect(Collectors.toSet()));
    var cstra =
        Sets.intersection(
            worldviewStrategies,
            strategies.stream().map(KlabAsset::getUrn).collect(Collectors.toSet()));

    if (!conts.isEmpty() || !cstra.isEmpty()) {
      ret.add(
          Utils.Resources.create(
              this,
              Worldview.WORLDVIEW_WORKSPACE_IDENTIFIER,
              operation,
              Utils.Collections.shallowCollection(
                      ontologies.stream().filter(o -> conts.contains(o.getUrn())).toList(),
                      strategies.stream().filter(o -> conts.contains(o.getUrn())).toList())
                  .toArray(new KlabAsset[0])));
    }

    ret.add(
        Utils.Resources.create(
            this,
            workspace,
            operation,
            Utils.Collections.shallowCollection(ontologies, strategies, namespaces, behaviors)
                .toArray(new KlabAsset[0])));

    var timestamp = project.computeTimestamp();

    /*
    Add project info as result to everything that has changed
     */
    ret.forEach(
        r ->
            r.getResults()
                .add(
                    new ResourceSet.Resource(
                        serviceId(),
                        project.getUrn(),
                        project.getUrn(),
                        project.getManifest().getVersion(),
                        KnowledgeClass.PROJECT,
                        timestamp,
                        isLocal())));

    return ret;
  }

  public java.io.InputStream exportProjectArchive(String project, UserScope scope) {
    requireProjectOperation(project, CRUDOperation.READ, scope);
    try {
      return workspaceManager.exportProjectArchive(project);
    } catch (java.io.IOException error) {
      throw new org.integratedmodelling.klab.api.exceptions.KlabIOException(error);
    }
  }

  public ResourceSet resolveModel(String modelName, Scope scope) {
    // TODO Auto-generated method stub
    return null;
  }

  @Override
  public GitHubShare.Result shareOnGitHub(
      String projectName, GitHubShare.Request request, UserScope scope) {
    if (!(scope instanceof org.integratedmodelling.klab.api.scope.ServiceSideScope local)
        || !local.isAuthorized(CRUDOperation.ADMINISTER))
      throw new SecurityException("Repository administration requires an administrator");
    return workspaceManager.shareOnGitHub(projectName, request, scope);
  }

  @Override
  public List<ResourceSet> manageRepository(
      String projectName, RepositoryState.Operation operation, String... arguments) {
    return workspaceManager.manageRepository(projectName, operation, arguments);
  }

  @Override
  public List<ResourceSet> manageRepository(
      String projectName,
      RepositoryState.Operation operation,
      UserScope scope,
      String credentialId,
      String... arguments) {
    if (!(scope instanceof org.integratedmodelling.klab.api.scope.ServiceSideScope local)
        || !local.isAuthorized(CRUDOperation.ADMINISTER))
      throw new SecurityException("Repository administration requires an administrator");
    return Utils.Git.withCredentials(
        this,
        scope,
        credentialId,
        () -> {
          if (operation == RepositoryState.Operation.SAVE_CHANGES
              || operation == RepositoryState.Operation.PUBLISH_CHANGES
              || operation == RepositoryState.Operation.SYNC_AND_PUBLISH
              || operation == RepositoryState.Operation.COMMIT_AND_SWITCH)
            Utils.Git.requireWriteCredentials(
                workspaceManager.repositoryStorage(projectName).getRootFolder(), scope);
          return workspaceManager.manageRepository(projectName, operation, arguments);
        });
  }

  public ResourceInfo registerResource(
      String urn,
      KnowledgeClass knowledgeClass,
      File fileLocation,
      ResourcePrivileges rights,
      Scope submittingScope) {

    if (urn != null) {
      // initial resource permissions
      var status = new ResourceInfo();
      status.setRights(rights);
      status.setFileLocation(fileLocation);
      status.setKnowledgeClass(knowledgeClass);
      status.setReviewStatus(0);
      status.setType(ResourceInfo.Type.AVAILABLE);
      status.setLegacy(false);
      status.setUrn(urn);
      status.setServiceId(serviceId());
      resourcesKbox.putStatus(status);
      return status;
    }

    return ResourceInfo.offline();
  }

  public synchronized List<ResourceSet> deleteDocument(
      String projectName,
      String assetUrn,
      ProjectStorage.ResourceType resourceType,
      UserScope scope) {
    requireProjectOperation(projectName, CRUDOperation.DELETE, scope);
    var changes = workspaceManager.deleteDocument(projectName, resourceType, assetUrn, scope);
    workflowManager.removeDeletedDocumentFlows(projectName, workspaceManager.getWorkspaceForProject(projectName),
        changes, scope, flow -> true);
    return changes;
  }

  @Override
  public CompletableFuture<Resource> publishObservation(
      Observation observation, ContextScope scope) {
    // TODO
    return null;
  }

  public ResourceSet resolveModels(
      Observable observable,
      Geometry geometry,
      Concept contextObservable,
      List<ResolutionConstraint> resolutionConstraints,
      ContextScope scope) {
    return resolveModels(
        observable,
        geometry,
        contextObservable,
        resolutionConstraints,
        scope,
        ModelDiscoveryMode.EXECUTABLE);
  }

  public ResourceSet resolveModels(
      Observable observable,
      Geometry geometry,
      Concept contextObservable,
      List<ResolutionConstraint> resolutionConstraints,
      ContextScope scope,
      ModelDiscoveryMode mode) {
    Objects.requireNonNull(mode, "model discovery mode");
    var frozen =
        scope != null && scope.getResolutionCycleBinding() != null
            ? captureModelQueryView(scope)
            : null;
    if (frozen == null && !checkSemanticServices(scope)) {
      return ResourceSet.empty(
          Notification.error(
              "Semantic search is not available: model indexing or reasoner availability failed"));
    }

    ResourceSet results = new ResourceSet();
    for (ModelReference model :
        this.kbox.query(
            observable, geometry, contextObservable, resolutionConstraints, scope, mode)) {
      results
          .getResults()
          .add(
              new ResourceSet.Resource(
                  getUrl().toString(),
                  model.getName(),
                  model.getProjectUrn(),
                  model.getVersion(),
                  KnowledgeClass.MODEL,
                  System.currentTimeMillis(),
                  false));
    }

    addDependencies(results, scope);

    if (frozen != null) requireModelQueryView(frozen, scope);
    return results;
  }

  /**
   * The workspace manager calls the kbox directly
   *
   * @return
   */
  public ModelCatalog modelKbox() {
    return this.kbox;
  }

  /**
   * Add a collection of namespaces to a result set, including their dependencies and listing the
   * correspondent resources in dependency order. If any namespace isn't available, return false;
   *
   * <p>TODO/FIXME involve other services from the scope if a namespace is not available locally.
   *
   * @param namespaces
   * @param results
   */
  private boolean addNamespacesToResultSet(
      Set<String> namespaces, ResourceSet results, Scope scope) {

    DefaultDirectedGraph<String, DefaultEdge> nss = new DefaultDirectedGraph<>(DefaultEdge.class);
    Map<String, ResourceSet.Resource> storage = new HashMap<>();
    for (String ns : namespaces) {
      if (!addNamespaceToResultSet(ns, nss, storage, scope)) {
        return false;
      }
    }

    TopologicalOrderIterator<String, DefaultEdge> order = new TopologicalOrderIterator<>(nss);
    while (order.hasNext()) {
      results.getNamespaces().add(storage.get(order.next()));
    }

    return true;
  }

  private boolean addNamespaceToResultSet(
      String ns,
      DefaultDirectedGraph<String, DefaultEdge> nss,
      Map<String, ResourceSet.Resource> storage,
      Scope scope) {

    if (nss.containsVertex(ns)) {
      return true;
    }

    KimNamespace namespace = retrieveNamespace(ns, scope);
    if (namespace == null) {
      // TODO use services in scope
      return false;
    }

    nss.addVertex(ns);

    var dependency = namespace.getImports();
    for (String dependent : dependency.keySet()) {
      if (!nss.containsVertex(dependent)) {
        addNamespaceToResultSet(dependent, nss, storage, scope);
      }
      nss.addEdge(dependent, ns);
    }

    var resource = new ResourceSet.Resource();
    resource.setKnowledgeClass(KnowledgeClass.NAMESPACE);
    resource.setResourceUrn(ns);
    resource.setResourceVersion(namespace.getVersion());
    resource.setServiceId(serviceId());
    resource.setLocal(isLocal());
    storage.put(ns, resource);

    return true;
  }

  public List<ResourceInfo> queryResources(
      String queryPattern, Scope scope, KnowledgeClass... resourceTypes) {
    return queryResources(queryPattern, scope, ResourceIndexer.MAX_RESULT_COUNT, resourceTypes);
  }

  /** Omit registry settings and connection details. Only local writers may create resources. */
  public List<String> tableAdapters(UserScope scope) {
    if (!isLocal() || !isAllowed(CRUDOperation.CREATE, scope)) return List.of();
    return TableDraft.ADAPTERS.stream().filter(name -> {
      var adapter = getComponentRegistry().getAdapter(name, Version.ANY_VERSION, scope);
      return adapter != null && adapter.tableReader() != null;
    }).toList();
  }

  private ResourceImpl tableDescriptor(TableDraft request, UserScope scope) {
    if (request == null || !TableDraft.supports(request.adapter()) || request.parameters() == null
        || !TableDraft.PARAMETERS.containsAll(request.parameters().keySet())
        || request.parameters().values().stream().anyMatch(v -> v == null || v.length() > 262144))
      throw new KlabIllegalArgumentException("Invalid table adapter or parameters");
    var resource = new ResourceImpl();
    if (request.existingUrn() == null) {
      if (!isLocal() || !isAllowed(CRUDOperation.CREATE, scope))
        throw new KlabResourceAccessException("Create tables on a local Resources service with creation access");
      resource.setUrn("local:editor:draft:table");
      resource.setAdapterType(request.adapter());
      resource.setServiceId(serviceId());
      resource.setTimestamp(System.currentTimeMillis());
      resource.setVersion(Version.create("1.0.0"));
      resource.setGeometry(Geometry.create("1"));
      resource.setType(org.integratedmodelling.klab.api.knowledge.Artifact.Type.NUMBER);
    } else {
      var urn = request.existingUrn();
      if (!urn.equals(Urn.removeParameters(urn)) ||
          !catalogPermissions(resourcesKbox.getStatus(urn, null), scope).contains(CRUDOperation.UPDATE))
        throw new KlabResourceAccessException("Editing this table requires update access");
      var saved = requireCatalogRevision(urn, null);
      if (!request.adapter().equals(saved.getAdapterType()))
        throw new KlabIllegalArgumentException("Cannot change a table's adapter");
      resource = saved.forInvocation(urn);
      resource.setLocalFiles(new ArrayList<>(saved.getLocalFiles()));
      resource.setMetadata(Metadata.create(saved.getMetadata()));
    }
    resource.setParameters(Parameters.create(request.parameters()));
    return resource;
  }

  private static List<ResourceCatalog.Upload> tableUpload(File file) {
    return file == null ? List.of() : List.of(new ResourceCatalog.Upload(file.getName(),
        () -> java.nio.file.Files.newInputStream(file.toPath())));
  }

  @Override
  public TableDraft.Preview previewTable(TableDraft request, File file, UserScope scope) {
    return previewTableUpload(request, tableUpload(file), scope);
  }

  public TableDraft.Preview previewTableUpload(
      TableDraft request, List<ResourceCatalog.Upload> uploads, UserScope scope) {
    var resource = tableDescriptor(request, scope);
    var adapter = catalogAdapter(resource, scope);
    var reader = adapter == null ? null : adapter.tableReader();
    if (reader == null) return TableDraft.Preview.error("Install a table component with editor support");
    try (var staged = new ResourceCatalogFiles()) {
      if (!uploads.isEmpty()) staged.apply(resource, List.of(), uploads,
          getConfigurationSubdirectory(startupOptions(), "data/resource-files").toPath());
      checkTableAttachment(resource);
      return reader.previewTable(resource, request.invocation(), scope);
    } catch (Exception failure) {
      var detail = failure.getMessage();
      return TableDraft.Preview.error(detail != null && detail.startsWith("table — ")
          ? detail.substring(8) : "Cannot read this table. Check source settings, access and selected columns.");
    }
  }

  private static void checkTableAttachment(Resource resource) {
    var files = resource.getLocalFiles();
    if (files.size() > 1 || !TableDraft.accepts(resource.getAdapterType(),
        files.isEmpty() ? null : files.getFirst().getName()))
      throw new KlabIllegalArgumentException("Choose one matching CSV or Excel file. Live sources take no files.");
  }

  @Override
  public ResourceSet saveTable(TableDraft.Save edit, File file, UserScope scope) {
    return saveTableUpload(edit, tableUpload(file), scope);
  }

  public synchronized ResourceSet saveTableUpload(
      TableDraft.Save edit, List<ResourceCatalog.Upload> uploads, UserScope scope) {
    var descriptor = tableDescriptor(edit.draft(), scope);
    var fields = ResourceCatalog.tableFields(edit);
    if (edit.draft().existingUrn() != null) {
      if (!edit.draft().existingUrn().equals(edit.urn()) || edit.previousVersion() == null)
        throw new KlabIllegalArgumentException("Specify the original table and revision");
      return saveCatalogResource(edit.urn(), new ResourceCatalog.Edit(
          new ResourceCatalog.Revision(edit.previousVersion(), edit.previousTimestamp()),
          edit.version(), edit.temporary(), fields, uploads.isEmpty() ? null : List.of()), uploads, scope);
    }
    if (edit.temporary() || edit.urn() == null || !edit.urn().equals(Urn.removeParameters(edit.urn())))
      throw new KlabIllegalArgumentException("Use a base resource URN for a new table");
    descriptor.setUrn(edit.urn());
    descriptor.setVersion(Version.create(edit.version()));
    ResourceCatalog.apply(descriptor, fields);
    try (var staged = new ResourceCatalogFiles()) {
      if (!uploads.isEmpty()) staged.apply(descriptor, List.of(), uploads,
          getConfigurationSubdirectory(startupOptions(), "data/resource-files").toPath());
      checkTableAttachment(descriptor);
      requireValidCatalogResource(catalogIssues(descriptor, null, scope));
      var result = ingestResource(descriptor, SubmissionMode.ADD, scope);
      if (!result.getResources().isEmpty() && !Utils.Notifications.hasErrors(result.getNotifications()))
        staged.commit();
      else if (result.getNotifications().isEmpty())
        return ResourceSet.empty(Notification.error("This table URN is already in use"));
      return result;
    } catch (java.io.IOException failure) {
      throw new KlabIllegalArgumentException("Cannot store the table attachment", failure);
    }
  }

  public List<ResourceCatalog.Hit> searchResourceCatalog(String query, int limit, UserScope scope) {
    boolean administrator = isAllowed(CRUDOperation.ADMINISTER, scope);
    if (!administrator && !isAllowed(CRUDOperation.READ, scope)) return List.of();
    return resourcesKbox.searchResourceHeaders(query, limit,
        info -> info.getKnowledgeClass() == KnowledgeClass.RESOURCE
            && canReadCatalogResource(info, scope, administrator))
        .stream().map(ResourceCatalog.Hit::from).toList();
  }

  public ResourceCatalog.Review catalogReview(String urn, UserScope scope) {
    var status = resourcesKbox.getStatus(urn, null);
    if (!catalogPermissions(status, scope).contains(CRUDOperation.READ)) return null;
    return new ResourceCatalog.Review(status.getStage(), status.getReviewStatus());
  }

  public synchronized ResourceCatalog.Detail catalogResource(String urn, UserScope scope) {
    String base = Urn.removeParameters(urn);
    var status = resourcesKbox.getStatus(base, null);
    var permissions = catalogPermissions(status, scope);
    if (!permissions.contains(CRUDOperation.READ)) return null;
    var resource = resourcesKbox.getResource(base, Version.ANY_VERSION);
    if (resource == null) return null;
    var adapterType = resource.getAdapterType();
    var split = adapterType == null ? null : Version.splitVersion(adapterType);
    var adapter = split == null ? null
        : getComponentRegistry().getAdapter(split.getFirst(), split.getSecond(), scope);
    if (!base.equals(urn)) {
      // The editor can inspect a selected interface, but edits always target the saved default.
      if (adapter == null || !adapter.hasProfiles() || !(resource instanceof ResourceImpl saved)) return null;
      var preview = saved.forInvocation(urn);
      adapter.bind(preview, scope).applyTo(preview);
      resource = preview;
      permissions = Set.of(CRUDOperation.READ);
    }
    var rights = permissions.contains(CRUDOperation.ADMINISTER) ? status.getRights() : null;
    return new ResourceCatalog.Detail(
        urn, ResourceCatalog.Revision.of(resource), ResourceCatalog.fields(resource),
        status.getOwner(), serviceId(), status.getType(), status.getStage(), status.getReviewStatus(), permissions,
        permissions.contains(CRUDOperation.UPDATE) && allowsTemporaryUpdate(isLocal(), status),
        isUserCertificateAuthenticated() && scope.getUser().isAuthenticated()
            && permissions.contains(CRUDOperation.ADMINISTER),
        status.isPublished(), status.getAuthoritativeResourceUrn(), status.getPermissionsOwnerUrn(),
        rights == null ? null : rights.toString(),
        resource.getLocalFiles().stream().map(File::getName).toList(),
        resource.getHistory().stream().map(previous -> new ResourceCatalog.VersionEntry(
            Objects.toString(previous.getVersion(), null), previous.getTimestamp(),
            previous.getMetadata().get(Metadata.DC_LABEL, String.class))).toList(),
        adapter == null ? List.of() : adapter.getParameters(), resource.getNotifications(),
        adapter != null && adapter.hasContextualizer() && adapter.getAdapterInfo().isTemporalAvailability());
  }

  public synchronized List<ResourceCatalogValidator.Issue> validateCatalogResource(
      String urn, ResourceCatalog.ValidationEdit edit, UserScope scope) {
    var status = resourcesKbox.getStatus(urn, null);
    var permissions = catalogPermissions(status, scope);
    if (!permissions.contains(CRUDOperation.UPDATE_METADATA))
      throw new KlabResourceAccessException("You do not have permission to edit this resource");
    var resource = requireCatalogRevision(urn, edit.revision());
    if (edit.fields() != null) {
      if (!permissions.contains(CRUDOperation.UPDATE)
          && edit.fields().fieldNames().hasNext()
          && (edit.fields().size() != 1 || !edit.fields().has("metadata")))
        throw new KlabResourceAccessException("You do not have permission to validate these changes");
      if (!edit.fields().isEmpty()) {
        resource = Utils.Json.parseObject(Utils.Json.asString(resource), ResourceImpl.class);
        var invalidFields = ResourceCatalog.applyForValidation(resource, edit.fields());
        if (!invalidFields.isEmpty()) return invalidFields;
      }
    }
    var issues = catalogIssues(resource, edit.retainedFiles(), scope,
        edit.retainedFiles() != null || edit.fields() != null && edit.fields().has("parameters"));
    if (edit.version() != null && permissions.contains(CRUDOperation.UPDATE)) {
      try {
        var version = Version.create(edit.version().strip());
        if (resource.getVersion() != null && !version.greater(resource.getVersion()))
          throw new IllegalArgumentException();
      } catch (RuntimeException invalid) {
        issues.add(new ResourceCatalogValidator.Issue(ResourceCatalogValidator.Section.OVERVIEW,
            "version", "Enter a version newer than " + resource.getVersion()));
      }
    }
    if ((edit.fields() == null || edit.fields().isEmpty()) && edit.version() == null
        && edit.retainedFiles() == null && !Boolean.valueOf(issues.isEmpty()).equals(status.getEditorValid())) {
      resourcesKbox.recordEditorValidity(urn, issues.isEmpty());
    }
    return issues;
  }

  private List<ResourceCatalogValidator.Issue> catalogIssues(
      Resource resource, List<Integer> retainedFiles, UserScope scope) {
    return catalogIssues(resource, retainedFiles, scope, false);
  }

  private List<ResourceCatalogValidator.Issue> catalogIssues(
      Resource resource, List<Integer> retainedFiles, UserScope scope, boolean sourceChanged) {
    var adapter = catalogAdapter(resource, scope);
    // A changed table needs the new column labels from preview or LocalImport.
    // Saved definitions and metadata-only edits still use the stored binding.
    if (resource.getMetadata().containsKey(Adapter.Binding.PROFILE)
        && adapter != null && adapter.hasProfiles() && resource instanceof ResourceImpl draft
        && (!sourceChanged || adapter.tableReader() == null)) {
      try {
        adapter.bind(draft, scope).applyTo(draft);
      } catch (RuntimeException invalid) {
        return new ArrayList<>(List.of(new ResourceCatalogValidator.Issue(
            ResourceCatalogValidator.Section.PARAMETERS, "parameters", invalid.getMessage())));
      }
    }
    return catalogIssues(resource, retainedFiles, adapter);
  }

  private Adapter catalogAdapter(Resource resource, UserScope scope) {
    var adapterType = resource.getAdapterType();
    var coords = adapterType == null || adapterType.isBlank() ? null : Version.splitVersion(adapterType);
    return coords == null ? null
        : getComponentRegistry().getAdapter(coords.getFirst(), coords.getSecond(), scope);
  }

  private List<ResourceCatalogValidator.Issue> catalogIssues(
      Resource resource, List<Integer> retainedFiles, Adapter adapter) {
    var files = resource.getLocalFiles();
    var issues = ResourceCatalogValidator.validate(resource, serviceName(),
        adapter == null ? List.of() : adapter.getParameters(), file ->
            retainedFiles == null || retainedFiles.contains(files.indexOf(file)));
    if (adapter == null && resource.getAdapterType() != null && !resource.getAdapterType().isBlank())
      issues.add(new ResourceCatalogValidator.Issue(ResourceCatalogValidator.Section.OVERVIEW,
          "adapter", "The saved resource's adapter is unavailable"));
    return issues;
  }

  public synchronized Resource prepareCatalogPublication(
      String urn, ResourceCatalog.Revision revision, String destinationUrn, UserScope scope) {
    requirePublicationAccess(urn, scope);
    var resource = requireCatalogRevision(urn, revision);
    var adapter = catalogAdapter(resource, scope);
    requireValidCatalogResource(catalogIssues(resource, null, adapter));
    prepareResourcePublication(resource, destinationUrn, adapter, scope);
    resource.setUrn(destinationUrn);
    return resource;
  }

  static void requirePublishableTime(Resource resource, Adapter adapter) {
    org.integratedmodelling.common.knowledge.ResourceGeometry.validate(resource.getGeometry());
    var timeline = org.integratedmodelling.common.knowledge.ResourceGeometry.timeline(resource.getGeometry());
    if (timeline != null && timeline.start() != null && timeline.end() == null && !timeline.logical()
        && (timeline.type() == org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time.Type.GRID
            || timeline.type() == org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time.Type.PHYSICAL)
        && !resource.getGeometry().dimension(Geometry.Dimension.Type.TIME).getParameters().containsKey("time")
        && (!adapter.hasContextualizer() || !adapter.getAdapterInfo().isTemporalAvailability()))
      throw new KlabIllegalArgumentException(
          "Set a fixed end or choose an adapter that can check available dates");
  }

  private static void requireValidCatalogResource(List<ResourceCatalogValidator.Issue> issues) {
    if (!issues.isEmpty()) throw new KlabIllegalArgumentException(issues.stream()
        .map(ResourceCatalogValidator.Issue::message).distinct()
        .collect(java.util.stream.Collectors.joining(" · ")));
  }

  public synchronized ResourceSet saveCatalogResource(
      String urn, ResourceCatalog.Edit edit, List<ResourceCatalog.Upload> uploads, UserScope scope) {
    var status = resourcesKbox.getStatus(urn, null);
    var permissions = catalogPermissions(status, scope);
    boolean fileChanges = edit.retainedFiles() != null || !uploads.isEmpty();
    if (edit.fields() == null || edit.fields().isEmpty() && !fileChanges)
      throw new KlabIllegalArgumentException("Submit at least one changed resource field");
    boolean descriptorEdit = permissions.contains(CRUDOperation.UPDATE);
    if (!descriptorEdit && (fileChanges || !permissions.contains(CRUDOperation.UPDATE_METADATA)
        || edit.fields().size() != 1 || !edit.fields().has("metadata"))) {
      throw new KlabResourceAccessException("You do not have permission to change these fields");
    }
    var resource = requireCatalogRevision(urn, edit.revision());
    ResourceCatalog.apply(resource, edit.fields());
    if (!descriptorEdit) {
      resource.setTimestamp(Math.max(System.currentTimeMillis(), resource.getTimestamp() + 1));
      status.setMetadata(Metadata.create(resource.getMetadata()));
      status.setEditorValid(catalogIssues(resource, null, scope).isEmpty());
      return resourcesKbox.storeResource(resource, status)
          ? catalogChange(resource, CRUDOperation.UPDATE_METADATA)
          : ResourceSet.empty(Notification.error("Could not save resource metadata"));
    }
    if (resource.getAdapterType() == null || resource.getAdapterType().isBlank()) {
      throw new KlabIllegalArgumentException("An adapter is required");
    }
    if (edit.temporary()) {
      if (!allowsTemporaryUpdate(isLocal(), status)) {
        throw new KlabIllegalArgumentException("Update in place is only available for tier-0 or local resources");
      }
    } else {
      if (edit.version() == null || edit.version().isBlank()) {
        throw new KlabIllegalArgumentException("A new version is required");
      }
      try {
        var version = Version.create(edit.version().strip());
        if (resource.getVersion() != null && !version.greater(resource.getVersion())) {
          throw new KlabIllegalArgumentException("The saved version must be newer than " + resource.getVersion());
        }
        resource.setVersion(version);
      } catch (IllegalArgumentException invalid) {
        throw new KlabIllegalArgumentException("Enter a version such as 1.2.0", invalid);
      }
    }
    try (var staged = new ResourceCatalogFiles()) {
      if (fileChanges) {
        var directory = uploads.isEmpty() ? null
            : getConfigurationSubdirectory(startupOptions(), "data/resource-files").toPath();
        staged.apply(resource, edit.retainedFiles(), uploads, directory);
      }
      if (TableDraft.supports(resource.getAdapterType())) checkTableAttachment(resource);
      if (!edit.temporary()) requireValidCatalogResource(catalogIssues(resource, null, scope,
          fileChanges || edit.fields().has("parameters")));
      var result = ingestResource(resource, edit.temporary() ? SubmissionMode.REPLACE : SubmissionMode.UPDATE, scope);
      if (!result.getResources().isEmpty() && !Utils.Notifications.hasErrors(result.getNotifications())) staged.commit();
      return result;
    } catch (java.io.IOException failure) {
      throw new org.integratedmodelling.klab.api.exceptions.KlabIOException(
          "Could not store the resource attachments", failure);
    }
  }

  public synchronized void updateCatalogAccess(String urn, ResourceCatalog.AccessEdit edit, UserScope scope) {
    var status = resourcesKbox.getStatus(urn, null);
    if (!catalogPermissions(status, scope).contains(CRUDOperation.ADMINISTER))
      throw new KlabResourceAccessException("You do not have permission to manage this resource's access");
    var rights = status.getRights();
    if (!Objects.equals(edit.previous(), rights == null ? null : rights.toString()))
      throw new java.util.ConcurrentModificationException("Access rules changed. Reload the resource and try again.");
    if (edit.rules() == null) throw new KlabIllegalArgumentException("Access rules are required");
    var updated = ResourcePrivileges.create(edit.rules());
    if (rights != null && rights.getAllowedServices() != null)
      updated.setAllowedServices(new HashSet<>(rights.getAllowedServices()));
    if (!setRights(urn, updated, scope)) throw new KlabIllegalStateException("Could not save access rules");
  }

  public synchronized ResourceSet deleteCatalogResource(String urn, ResourceCatalog.Revision revision, UserScope scope) {
    var status = resourcesKbox.getStatus(urn, null);
    if (!catalogPermissions(status, scope).contains(CRUDOperation.DELETE))
      throw new KlabResourceAccessException("You do not have permission to delete this resource");
    var resource = requireCatalogRevision(urn, revision);
    return workflowManager.deleteCatalogResource(urn, scope, () -> resourcesKbox.removeCatalogResource(urn))
        ? catalogChange(resource, CRUDOperation.DELETE)
        : ResourceSet.empty(Notification.error("Could not delete the resource"));
  }

  private ResourceImpl requireCatalogRevision(String urn, ResourceCatalog.Revision revision) {
    var resource = (ResourceImpl) resourcesKbox.getResource(urn, Version.ANY_VERSION);
    if (resource == null || revision != null && !revision.equals(ResourceCatalog.Revision.of(resource))) {
      throw new ConcurrentModificationException("The resource changed. Reload it and try again.");
    }
    return resource;
  }

  private ResourceSet catalogChange(Resource resource, CRUDOperation operation) {
    return ResourceSet.of(new ResourceSet.Resource(operation, serviceId(), resource.getUrn(),
        resource.getLocalProjectName(), resource.getVersion(), KnowledgeClass.RESOURCE,
        resource.getTimestamp(), false));
  }

  private boolean canReadCatalogResource(ResourceInfo status, UserScope scope, boolean administrator) {
    if (administrator || allowsRightsUpdate(status.getUrn(), status, scope.getUser().getUsername(), false))
      return true;
    var rights = effectiveRights(status);
    return rights != null && rights.checkAuthorization(scope.getUser().getUsername(), scope.getUser().getGroups());
  }

  private Set<CRUDOperation> catalogPermissions(ResourceInfo status, UserScope scope) {
    if (status == null || status.getKnowledgeClass() != KnowledgeClass.RESOURCE || scope == null
        || scope.getUser() == null || scope.getUser().isAnonymous()) return Set.of();
    boolean administrator = isAllowed(CRUDOperation.ADMINISTER, scope);
    if (!administrator && (!isAllowed(CRUDOperation.READ, scope)
        || !canReadCatalogResource(status, scope, false))) return Set.of();
    var permissions = EnumSet.of(CRUDOperation.READ);
    boolean owner = Objects.equals(status.getOwner(), scope.getUser().getUsername());
    if (administrator || owner || isAllowed(CRUDOperation.UPDATE, scope)) permissions.add(CRUDOperation.UPDATE);
    if (permissions.contains(CRUDOperation.UPDATE) || isAllowed(CRUDOperation.UPDATE_METADATA, scope))
      permissions.add(CRUDOperation.UPDATE_METADATA);
    if (administrator || owner && isAllowed(CRUDOperation.DELETE, scope)) permissions.add(CRUDOperation.DELETE);
    if (allowsRightsUpdate(status.getUrn(), status, scope.getUser().getUsername(), administrator))
      permissions.add(CRUDOperation.ADMINISTER);
    return permissions;
  }

  private KnowledgeClass workflowKnowledgeClass(Class<? extends KlabAsset> assetClass) {
    if (Workflow.class.isAssignableFrom(assetClass)) return KnowledgeClass.WORKFLOW;
    if (Workflow.StateSchema.class.isAssignableFrom(assetClass))
      return KnowledgeClass.WORKFLOW_STATE;
    if (Workflow.TransitionSchema.class.isAssignableFrom(assetClass))
      return KnowledgeClass.WORKFLOW_TRANSITION;
    if (Flow.class.isAssignableFrom(assetClass)) return KnowledgeClass.FLOW;
    if (Flow.State.class.isAssignableFrom(assetClass)) return KnowledgeClass.FLOW_STATE;
    if (Flow.Transaction.class.isAssignableFrom(assetClass)) return KnowledgeClass.FLOW_TRANSITION;
    if (Flow.Attachment.class.isAssignableFrom(assetClass)) return KnowledgeClass.FLOW_ATTACHMENT;
    return null;
  }

  private boolean isWorkflowKnowledgeClass(KnowledgeClass knowledgeClass) {
    return switch (knowledgeClass) {
      case WORKFLOW,
          WORKFLOW_STATE,
          WORKFLOW_TRANSITION,
          FLOW,
          FLOW_STATE,
          FLOW_TRANSITION,
          FLOW_ATTACHMENT ->
          true;
      default -> false;
    };
  }

  private ResourceSet workflowResource(
      KlabAsset asset, KnowledgeClass knowledgeClass, CRUDOperation operation) {
    Version version =
        asset instanceof Workflow workflow
            ? Version.create(workflow.getVersion())
            : Version.EMPTY_VERSION;
    long timestamp =
        switch (asset) {
          case Flow flow -> flow.getUpdatedAt() == null ? 0 : flow.getUpdatedAt().toEpochMilli();
          case Flow.State state ->
              state.getUpdatedAt() == null ? 0 : state.getUpdatedAt().toEpochMilli();
          case Flow.Transaction transaction ->
              transaction.getTimestamp() == null ? 0 : transaction.getTimestamp().toEpochMilli();
          case Flow.Attachment attachment ->
              attachment.getCreatedAt() == null ? 0 : attachment.getCreatedAt().toEpochMilli();
          default -> 0;
        };
    return ResourceSet.of(
        new ResourceSet.Resource(
            operation,
            serviceId(),
            asset.getUrn(),
            null,
            version,
            knowledgeClass,
            timestamp,
            false));
  }

  public List<ResourceInfo> queryResources(
      String queryPattern, Scope scope, int maxResults, KnowledgeClass... resourceTypes) {
    return queryResources(queryPattern, scope, maxResults, false, resourceTypes);
  }

  private List<ResourceInfo> queryResources(
      String queryPattern,
      Scope scope,
      int maxResults,
      boolean includePublishedLocal,
      KnowledgeClass... resourceTypes) {

    List<ResourceInfo> ret = new ArrayList<>();
    Set<KnowledgeClass> wanted = EnumSet.noneOf(KnowledgeClass.class);
    if (resourceTypes != null && resourceTypes.length > 0) {
      wanted.addAll(Arrays.asList(resourceTypes));
    } else {
      // we want them all
      wanted.addAll(Arrays.asList(KnowledgeClass.values()));
    }

    if (wanted.contains(KnowledgeClass.RESOURCE)) {
      ret.addAll(getResourcesKbox().queryResources(queryPattern, maxResults));
    }

    filterPublishedLocal(ret, isLocal(), includePublishedLocal);

    if (wanted.contains(KnowledgeClass.MODEL)) {}

    if (wanted.contains(KnowledgeClass.SCRIPT)) {}

    if (wanted.contains(KnowledgeClass.APPLICATION)) {}

    if (wanted.contains(KnowledgeClass.BEHAVIOR)) {}

    if (wanted.contains(KnowledgeClass.COMPONENT)) {}

    if (wanted.contains(KnowledgeClass.NAMESPACE)) {}

    if (wanted.contains(KnowledgeClass.PROJECT)) {}

    for (var info : ret) {
      info.setServiceId(serviceId());
      if (info.getType() != null
          && info.getType().isUsable()
          && info.getRights() != null
          && !info.getRights().checkAuthorization(scope)) {
        info.setType(ResourceInfo.Type.UNAUTHORIZED);
      }
    }
    return ret;
  }

  static void filterPublishedLocal(
      List<ResourceInfo> resources, boolean localService, boolean includePublishedLocal) {
    if (localService && !includePublishedLocal) resources.removeIf(ResourceInfo::isPublished);
  }

  public ResourceInfo resourceInfo(String urn, Scope scope) {

    ResourceInfo ret = resourcesKbox.getStatus(urn, null);
    if (ret == null) {
      ret = ResourceInfo.offline(urn);
    }
    ret.setServiceId(serviceId());
    if (ret.getKnowledgeClass() == KnowledgeClass.RESOURCE && scope instanceof UserScope user) {
      var permissions = catalogPermissions(ret, user);
      if (!permissions.contains(CRUDOperation.READ)) {
        var denied = ResourceInfo.offline(urn);
        denied.setKnowledgeClass(KnowledgeClass.RESOURCE);
        denied.setServiceId(serviceId());
        denied.setType(ResourceInfo.Type.UNAUTHORIZED);
        return denied;
      }
      ret.setPermissions(permissions);
      return ret;
    }
    if (ret.getKnowledgeClass() == KnowledgeClass.WORKSPACE) {
      boolean administrator =
          scope instanceof UserScope user && isAllowed(CRUDOperation.ADMINISTER, user);
      boolean edit =
          scope instanceof UserScope user && allowsWorkspaceEdit(ret, user, administrator);
      boolean read =
          scope instanceof ServiceScope
              || scope instanceof UserScope user && allowsWorkspaceRead(ret, user, administrator);
      if (!read) {
        var denied = new ResourceInfo();
        denied.setUrn(urn);
        denied.setServiceId(serviceId());
        denied.setKnowledgeClass(KnowledgeClass.WORKSPACE);
        denied.setType(ResourceInfo.Type.UNAUTHORIZED);
        denied.setPermissions(EnumSet.noneOf(CRUDOperation.class));
        return denied;
      }
      ret.setPermissions(
          edit
              ? EnumSet.of(CRUDOperation.READ, CRUDOperation.UPDATE, CRUDOperation.ADMINISTER)
              : EnumSet.of(CRUDOperation.READ));
      return ret;
    }
    ResourcePrivileges effectiveRights = effectiveRights(ret);
    if (ret.getType().isUsable()) {
      if (effectiveRights == null || !effectiveRights.checkAuthorization(scope)) {
        ret.setType(ResourceInfo.Type.UNAUTHORIZED);
      }
    }
    if (ret.getKnowledgeClass() == KlabAsset.KnowledgeClass.PROJECT) {
      var projectPermissions = EnumSet.noneOf(CRUDOperation.class);
      if (scope instanceof UserScope userScope && canAdministerProjectSettings(userScope)) {
        projectPermissions.add(CRUDOperation.ADMINISTER);
      }
      if (scope instanceof UserScope userScope && canEditProject(urn, userScope)) {
        projectPermissions.add(CRUDOperation.UPDATE);
      }
      if (scope instanceof UserScope userScope)
        for (var operation : CRUDOperation.values()) {
          if (canProjectOperation(urn, operation, userScope)) projectPermissions.add(operation);
        }
      ret.setPermissions(projectPermissions);
    }
    return ret;
  }

  /** Project settings and rights share the authenticated project's edit-access boundary. */
  public boolean canAdministerProjectSettings(UserScope scope) {
    return scope != null
        && scope.getUser() != null
        && !scope.getUser().isAnonymous()
        && isAllowed(CRUDOperation.ADMINISTER, scope);
  }

  public boolean canEditProject(String urn, UserScope scope) {
    return canProjectOperation(urn, CRUDOperation.UPDATE, scope);
  }

  /** Shared project grant for API and actor operations. */
  public boolean canProjectOperation(String project, CRUDOperation operation, UserScope user) {
    var status = resourcesKbox.getStatus(project, null);
    if (status != null
        && status.getKnowledgeClass() == KnowledgeClass.PROJECT
        && isLocalAnonymous(user)) {
      return (operation == CRUDOperation.READ
              || (operation == CRUDOperation.UPDATE || operation == CRUDOperation.UPDATE_METADATA)
                  && Objects.equals(status.getOwner(), user.getUser().getUsername()))
          && isAllowed(CRUDOperation.ADMINISTER, user);
    }
    return allowsProjectEdit(
        status,
        user,
        user != null && isAllowed(operation, user),
        user != null && isAllowed(CRUDOperation.ADMINISTER, user));
  }

  public void requireProjectOperation(String project, CRUDOperation operation, UserScope user) {
    if (!canProjectOperation(project, operation, user))
      throw new org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException(
          "Project " + project + " requires " + operation);
  }

  private void requireMaterialRead(String project, UserScope user) {
    if (!canProjectOperation(project, CRUDOperation.READ, user)
        && !canManageMaterial(project, user))
      throw new org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException(
          "No material access to project " + project);
  }

  private boolean canManageMaterial(String project, UserScope user) {
    return canProjectOperation(project, CRUDOperation.CREATE, user)
        || canProjectOperation(project, CRUDOperation.UPDATE, user)
        || canProjectOperation(project, CRUDOperation.UPDATE_METADATA, user);
  }

  /** Includes metadata contributors supported by the original material CRUD contract. */
  public org.integratedmodelling.klab.services.resources.storage.ReviewSubmission.Receipt submitReviewBundle(
      org.integratedmodelling.klab.services.resources.storage.ReviewSubmission.Request request, UserScope scope) {
    return workspaceManager.submitReviewBundle(request, scope);
  }

  public void requireMaterialWrite(String project, SubmissionMode mode, UserScope user) {
    boolean allowed =
        mode == SubmissionMode.ADD
            ? canManageMaterial(project, user)
            : canProjectOperation(project, CRUDOperation.UPDATE, user)
                || canProjectOperation(project, CRUDOperation.UPDATE_METADATA, user);
    if (!allowed)
      throw new org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException(
          "Project " + project + " requires material write access");
  }

  static boolean allowsProjectEdit(
      ResourceInfo info, UserScope scope, boolean update, boolean administer) {
    if (info == null
        || info.getKnowledgeClass() != KlabAsset.KnowledgeClass.PROJECT
        || scope == null
        || scope.getUser() == null
        || scope.getUser().isAnonymous()
        || scope.getUser().getUsername() == null
        || scope.getUser().getUsername().isBlank()) return false;
    if (administer) return true;
    return update
        && (Objects.equals(info.getOwner(), scope.getUser().getUsername())
            || info.getRights() != null
                && info.getRights()
                    .checkAuthorization(
                        scope.getUser().getUsername(), scope.getUser().getGroups()));
  }

  public synchronized boolean setResourceInfo(String urn, ResourceInfo info, Scope scope) {
    if (info == null || !Objects.equals(urn, info.getUrn())) return false;
    var existing = resourcesKbox.getStatus(urn, null);
    if (info.getKnowledgeClass() == KnowledgeClass.WORKSPACE
        || existing != null && existing.getKnowledgeClass() == KnowledgeClass.WORKSPACE) {
      return scope instanceof UserScope user
          && updateWorkspaceSettings(urn, info.getMetadata(), info.getRights(), user);
    }
    // Resource catalog status carries ownership and lifecycle fields. Its scoped editor
    // updates the descriptor and access rules through their respective contracts.
    if (info.getKnowledgeClass() == KnowledgeClass.RESOURCE
        || existing != null && existing.getKnowledgeClass() == KnowledgeClass.RESOURCE) return false;
    // TODO check access permissions for other kinds of assets
    return resourcesKbox.putStatus(info);
  }

  public Project retrieveProject(String projectName, Scope scope) {
    // TODO check scope
    return workspaceManager.getProject(projectName);
  }

  public Coverage modelGeometry(String modelUrn) throws KlabIllegalArgumentException {
    // TODO Auto-generated method stub
    return null;
  }

  /** Shared by the legacy parsing route and generic adaptation. */
  public KlabAsset parseAsset(String source, KlabAsset.KnowledgeClass assetClass) {
    if (assetClass == KlabAsset.KnowledgeClass.OBSERVABLE) return declareObservable(source);
    if (assetClass == KlabAsset.KnowledgeClass.CONCEPT) return declareConcept(source);
    return workspaceManager.parseAsset(source, assetClass.getAssetClass());
  }

  @Override
  public byte[] adapt(
      String source, String mediaType, KlabAsset.KnowledgeClass assetClass, UserScope scope) {
    if (assetClass != null && "application/json".equalsIgnoreCase(mediaType)) {
      return org.integratedmodelling.common.utils.Utils.Json.asString(
              parseAsset(source, assetClass))
          .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
    return super.adapt(source, mediaType, assetClass, scope);
  }

  @Override
  public <T extends KlabAsset> T parseAsset(URL url, Class<T> assetClass, UserScope scope) {
    var content = Utils.URLs.readUrlContents(url);
    return workspaceManager.parseAsset(content, assetClass);
  }

  public Collection<Project> listProjects(Scope scope) {
    // FIXME filter by scope access
    return workspaceManager.getProjects();
  }

  public Collection<String> listResourceUrns(Scope scope) {
    return resourcesKbox.listResourcesUrns();
  }

  @Override
  public ResourcePrivileges getRights(String resourceUrn, Scope scope) {

    var status = resourcesKbox.getStatus(resourceUrn, null);
    if (status != null) {
      var rights = effectiveRights(status);
      return rights == null ? ResourcePrivileges.empty() : rights.asSeenByScope(scope);
    }
    return ResourcePrivileges.empty();
  }

  @Override
  public synchronized boolean setRights(String resourceUrn, ResourcePrivileges resourcePrivileges, Scope scope) {
    if (!(scope instanceof UserScope userScope) || resourcePrivileges == null) return false;
    var status = resourcesKbox.getStatus(resourceUrn, null);
    if (status != null) {
      if (status.getKnowledgeClass() == KnowledgeClass.WORKSPACE) {
        return updateWorkspaceSettings(resourceUrn, null, resourcePrivileges, userScope);
      }
      if (status.getKnowledgeClass() == KlabAsset.KnowledgeClass.PROJECT) {
        return workspaceManager.updateProjectPermissions(
            resourceUrn, resourcePrivileges.toString(), userScope);
      }
      if (!allowsRightsUpdate(
          resourceUrn,
          status,
          userScope.getUser().getUsername(),
          isAllowed(CRUDOperation.ADMINISTER, userScope))) return false;
      status.setRights(resourcePrivileges);
      return resourcesKbox.putStatus(status);
    }
    return false;
  }

  @Override
  public synchronized boolean markPublished(
      String resourceUrn,
      String authoritativeServiceId,
      String authoritativeResourceUrn,
      UserScope scope) {
    if (!(isLocal() || isUserCertificateAuthenticated())
        || resourceUrn == null
        || resourceUrn.isBlank()
        || authoritativeServiceId == null
        || authoritativeServiceId.isBlank()
        || authoritativeResourceUrn == null
        || authoritativeResourceUrn.isBlank()
        || scope == null) return false;
    var status = resourcesKbox.getStatus(resourceUrn, null);
    if (status == null
        || !allowsRightsUpdate(
            resourceUrn,
            status,
            scope.getUser().getUsername(),
            isAllowed(CRUDOperation.ADMINISTER, scope))) return false;
    status.setPublished(true);
    status.setAuthoritativeServiceId(authoritativeServiceId);
    status.setAuthoritativeResourceUrn(authoritativeResourceUrn);
    status.setPublicationTimestamp(System.currentTimeMillis());
    return resourcesKbox.putStatus(status);
  }

  static boolean allowsRightsUpdate(
      String resourceUrn, ResourceInfo status, String username, boolean administrator) {
    if (status == null
        || status.getPermissionsOwnerUrn() != null
            && !resourceUrn.equals(status.getPermissionsOwnerUrn())) return false;
    return administrator || status.getOwner() != null && status.getOwner().equals(username);
  }

  static boolean allowsWorkspaceEdit(ResourceInfo info, UserScope scope, boolean administrator) {
    return info != null
        && info.getKnowledgeClass() == KnowledgeClass.WORKSPACE
        && scope != null
        && scope.getUser() != null
        && scope.getUser().getUsername() != null
        && !scope.getUser().getUsername().isBlank()
        && (scope.getUser().isAnonymous()
            ? administrator && isLocalAnonymous(scope)
                && Objects.equals(info.getOwner(), scope.getUser().getUsername())
            : administrator || Objects.equals(info.getOwner(), scope.getUser().getUsername()));
  }

  private static boolean isLocalAnonymous(UserScope scope) {
    return scope instanceof org.integratedmodelling.klab.services.scopes.ServiceUserScope serviceUser
        && serviceUser.isLocal() && scope.getUser() != null && scope.getUser().isAnonymous();
  }

  static boolean allowsWorkspaceRead(ResourceInfo info, UserScope scope, boolean administrator) {
    return allowsWorkspaceEdit(info, scope, administrator)
        || info != null
            && info.getKnowledgeClass() == KnowledgeClass.WORKSPACE
            && scope != null
            && scope.getUser() != null
            && info.getRights() != null
            && info.getRights()
                .checkAuthorization(scope.getUser().getUsername(), scope.getUser().getGroups());
  }

  /**
   * Metadata and rights share one catalog write; workspace contents and ownership are never
   * submitted.
   */
  synchronized boolean updateWorkspaceSettings(
      String urn, Metadata metadata, ResourcePrivileges rights, UserScope scope) {
    var existing = resourcesKbox.getStatus(urn, null);
    if (scope == null
        || !allowsWorkspaceEdit(existing, scope, isAllowed(CRUDOperation.ADMINISTER, scope)))
      return false;
    var updated = Utils.Json.parseObject(Utils.Json.asString(existing), ResourceInfo.class);
    if (metadata != null) updated.setMetadata(Metadata.create(metadata));
    if (rights != null) {
      var newRights = ResourcePrivileges.create(rights.toString());
      if (existing.getRights() != null && existing.getRights().getAllowedServices() != null) {
        newRights.setAllowedServices(new HashSet<>(existing.getRights().getAllowedServices()));
      }
      updated.setRights(newRights);
    }
    if (!resourcesKbox.putStatus(updated)) return false;
    workspaceManager.refreshWorkspaceSettings(updated);
    return true;
  }

  private ResourcePrivileges effectiveRights(ResourceInfo info) {
    if (info == null) return null;
    if (info.getPermissionsOwnerUrn() == null
        || info.getPermissionsOwnerUrn().isBlank()
        || info.getUrn().equals(info.getPermissionsOwnerUrn())) return info.getRights();
    var owner = resourcesKbox.getStatus(info.getPermissionsOwnerUrn(), Version.ANY_VERSION);
    return owner == null ? null : owner.getRights();
  }

  @Override
  protected org.integratedmodelling.klab.services.configuration.ServiceConfiguration
      getServiceConfiguration() {
    return this.workspaceManager.getConfiguration();
  }

  @Override
  public boolean lockProject(String urn, UserScope scope) {
    return workspaceManager.lockProject(urn, scope);
  }

  @Override
  public boolean unlockProject(String urn, UserScope scope) {
    return workspaceManager.unlockProject(urn, scope);
  }

  public ResourceSet resolve(String urn, Scope scope) {

    ResourceSet ret = new ResourceSet();

    switch (Urn.classify(urn)) {
      case RESOURCE -> {}
      case KIM_OBJECT -> {

        /** TODO may be a project or even a workspace */
        KimNamespace namespace = retrieveNamespace(urn, scope);
        if (namespace != null) {

          ret.getResults()
              .add(
                  new ResourceSet.Resource(
                      getUrl().toString(),
                      urn,
                      namespace.getProjectName(),
                      namespace.getVersion(),
                      KnowledgeClass.NAMESPACE,
                      namespace.getLastUpdateTimestamp(),
                      false));

        } else {

          /*
           * extract namespace and check for that.
           */
          String ns = Utils.Paths.getLeading(urn, '.');
          String nm = Utils.Paths.getLast(urn, '.');
          namespace = retrieveNamespace(ns, scope);
          /*
           * TODO check permissions!
           */
          if (namespace != null) {
            for (KlabStatement statement : namespace.getStatements()) {
              if (urn.equals(statement.getUrn())) {
                if (statement instanceof KimSymbolDefinition d && "table".equals(d.getDefineClass())) {
                  if (!(scope instanceof UserScope user) || !canProjectOperation(d.getProjectName(), CRUDOperation.READ, user)) return ret;
                }
                ret.getResults()
                    .add(
                        new ResourceSet.Resource(
                            serviceId(),
                            urn,
                            namespace.getProjectName(),
                            namespace.getVersion(),
                            KlabAsset.classify(statement),
                            namespace.getLastUpdateTimestamp(),
                            false));
                break;
              }
            }
          }
        }
      }
      case OBSERVABLE -> {
        var observable = declareObservable(urn);
        if (observable != null) {
          ret.getResults()
              .add(
                  new ResourceSet.Resource(
                      serviceId(),
                      urn,
                      null,
                      null,
                      KnowledgeClass.OBSERVABLE,
                      System.currentTimeMillis(),
                      false));
        }
      }
      case REMOTE_URL -> {
        // TODO
      }
      case UNKNOWN -> {
        ret.setEmpty(true);
        ret.getNotifications()
            .add(Notification.error("Resource service cannot resolve URN " + urn));
      }
    }

    return addDependencies(ret, scope);
  }

  /*
   * TODO add dependencies to resource set containing only local resources,
   * including merging any remote resources in view of the passed scope. SET TO
   * EMPTY if dependencies cannot be resolved in this scope.
   */
  private ResourceSet addDependencies(ResourceSet resourceSet, Scope scope) {

    if (resourceSet.getResults().isEmpty()) {
      resourceSet.setEmpty(true);
      return resourceSet;
    }

    Set<String> namespaces = new HashSet<>();
    for (ResourceSet.Resource result : resourceSet.getResults()) {
      if (Urn.classify(result.getResourceUrn()) == Urn.Type.KIM_OBJECT) {
        if (result.getKnowledgeClass() == KnowledgeClass.NAMESPACE) {
          namespaces.add(result.getResourceUrn());
        } else if (result.getKnowledgeClass() == KnowledgeClass.MODEL
            || result.getKnowledgeClass() == KnowledgeClass.DEFINITION) {
          namespaces.add(Utils.Paths.getLeading(result.getResourceUrn(), '.'));
        }
      }
    }

    addNamespacesToResultSet(namespaces, resourceSet, scope);

    /*
     * add components and action libraries to behaviors
     *
     * add loaded namespaces and the deps (projects, components) of all projects
     * that are required by their projects. Function calls may reference local
     * resources.
     *
     * Resources may be using other resources
     */

    return resourceSet;
  }

  public ResourcesKBox getResourcesKbox() {
    return this.resourcesKbox;
  }

  @Override
  public Future<ResourceSet> importResource(Resource resource, UserScope scope) {
    if (!isLocal()) return CompletableFuture.completedFuture(
        ResourceSet.empty(Notification.error("Create the first resource version on a local Resources service")));
    return CompletableFuture.supplyAsync(() -> ingestResource(resource, scope));
  }

  public boolean isUserCertificateAuthenticated() {
    return serviceScope() != null && serviceScope().getIdentity() instanceof UserIdentity user
        && user.isAuthenticated() && !user.isAnonymous();
  }

  public boolean resourceReviewEnabled() {
    return !isLocal() && serviceScope() != null
        && serviceScope().getIdentity() instanceof org.integratedmodelling.klab.api.identities.PartnerIdentity;
  }

  public boolean publicationAllowed(UserScope scope) {
    if (!resourceReviewEnabled() || scope == null || scope.getUser() == null
        || !scope.getUser().isAuthenticated() || scope.getUser().isAnonymous()) return false;
    var configured = getServiceConfiguration().getPermissions().get(CRUDOperation.CREATE);
    return isAllowed(CRUDOperation.CREATE, scope)
        || configured != null && configured.checkAuthorization(scope);
  }

  @Override
  public Resource prepareResourcePublication(String resourceUrn, String targetServiceName, UserScope scope) {
    requirePublicationAccess(resourceUrn, scope);
    var resource = (ResourceImpl) resourcesKbox.getResource(resourceUrn, Version.ANY_VERSION);
    if (resource == null || resource.getVersion() == null)
      throw new KlabIllegalArgumentException("Save the resource locally before publishing");
    return prepareResourcePublication(resource, ResourcesService.publicationUrn(resourceUrn, targetServiceName),
        catalogAdapter(resource, scope), scope);
  }

  @Override
  public Resource prepareResourcePublication(
      String resourceUrn, String targetServiceName, PublicationCoordinates coordinates, UserScope scope) {
    requirePublicationAccess(resourceUrn, scope);
    var destinationUrn = coordinates.urn(targetServiceName);
    var resource = (ResourceImpl) resourcesKbox.getResource(resourceUrn, Version.ANY_VERSION);
    if (resource == null || resource.getVersion() == null)
      throw new KlabIllegalArgumentException("Save the resource locally before publishing");
    prepareResourcePublication(resource, destinationUrn, catalogAdapter(resource, scope), scope);
    resource.setUrn(destinationUrn);
    return resource;
  }

  private void requirePublicationAccess(String resourceUrn, UserScope scope) {
    if (!(isLocal() || isUserCertificateAuthenticated())
        || !catalogPermissions(resourcesKbox.getStatus(resourceUrn, null), scope)
        .contains(CRUDOperation.ADMINISTER))
      throw new KlabResourceAccessException("Prepare publication on the local service as the resource owner or an administrator");
  }

  private Resource prepareResourcePublication(ResourceImpl resource, String destinationUrn, Adapter adapter, UserScope scope) {
    if (adapter == null) throw new KlabIllegalArgumentException("The saved resource's adapter is unavailable");
    requirePublishableTime(resource, adapter);
    var proposedUrn = Urn.of(destinationUrn);
    var notifications = new ArrayList<>(resource.getNotifications());
    notifications.addAll(resourceManager.publicationValidation(resource, adapter,
        ResourceAdapter.Validator.LifecyclePhase.PrePublication, proposedUrn, scope));
    resource.setNotifications(notifications);
    resource.setHistory(new ArrayList<>());
    return resource;
  }

  public synchronized ResourceSet publishResource(
      ResourceImpl resource, List<ResourceCatalog.Upload> uploads, UserScope scope) {
    if (!publicationAllowed(scope)) throw new KlabResourceAccessException("Publication requires a certified remote Resources service and create access");
    try (var staged = new ResourceCatalogFiles()) {
      resource.setLocalFiles(new ArrayList<>());
      if (!uploads.isEmpty()) {
        var directory = getConfigurationSubdirectory(startupOptions(), "data/resource-files").toPath();
        staged.apply(resource, null, uploads, directory);
      }
      var result = ingestResource(resource, SubmissionMode.PUBLISH, scope);
      if (!result.getResources().isEmpty() && !Utils.Notifications.hasErrors(result.getNotifications())) staged.commit();
      return result;
    } catch (java.io.IOException failure) {
      throw new org.integratedmodelling.klab.api.exceptions.KlabIOException("Could not transfer publication files", failure);
    }
  }

  /**
   * The synchronous job started by {@link #importResource(Resource, UserScope)}. This may be
   * long-running.
   *
   * @param resource
   * @param scope
   * @return
   */
  public ResourceSet ingestResource(Resource resource, UserScope scope) {
    return ingestResource(resource, SubmissionMode.CREATE_OR_UPDATE, scope);
  }

  public ResourceLicensePresets resourceLicensePresets() {
    return resourceLicensePresets;
  }

  public boolean canAddResourceLicense(UserScope scope) {
    return scope != null && scope.getUser() != null && !scope.getUser().isAnonymous()
        && (isAllowed(CRUDOperation.CREATE, scope) || isAllowed(CRUDOperation.ADMINISTER, scope));
  }

  public ResourceLicensePresets.Preset addResourceLicense(
      ResourceLicensePresets.Preset preset, UserScope scope) {
    if (!canAddResourceLicense(scope)) {
      throw new KlabResourceAccessException("Adding a license requires service creation or administration access");
    }
    return resourceLicensePresets().add(preset);
  }

  /**
   * Legacy imports are idempotent by source URN, including resources whose URN was rewritten during
   * their first import. Serialize lookup and ingestion so concurrent imports cannot both create a
   * copy. Ordinary resource edits and submissions retain their existing update behavior.
   */
  public synchronized ResourceSet ingestLegacyResource(Resource resource, UserScope scope) {
    var existing = getResourcesKbox().getResourceByOriginalUrn(resource.getUrn());
    if (existing != null) {
      var result = new ResourceSet();
      var descriptor =
          new ResourceSet.Resource(
              serviceId(),
              existing.getUrn(),
              existing.getLocalProjectName(),
              existing.getVersion(),
              KlabAsset.KnowledgeClass.RESOURCE,
              existing.getTimestamp(),
              false);
      descriptor.setOperation(CRUDOperation.READ);
      descriptor.setLocal(isLocal());
      result.getResources().add(descriptor);
      result
          .getNotifications()
          .add(
              Notification.info(
                  "Skipped legacy import: resource "
                      + resource.getUrn()
                      + " is already present as "
                      + existing.getUrn()));
      return result;
    }
    return ingestResource(resource, scope);
  }

  private synchronized ResourceSet ingestResource(
      Resource resource, SubmissionMode submissionMode, UserScope scope) {

    var operation = CRUDOperation.CREATE;
    boolean publishing = submissionMode == SubmissionMode.PUBLISH;
    boolean editorSubmission = publishing && isWorkflowEditor(scope);

    if (publishing) {
      if (!publicationAllowed(scope)) {
        return ResourceSet.empty(
            Notification.error("Publication requires a certified remote Resources service and create access"));
      }
      if (!editorSubmission
          && (resource.getMetadata().get(INTENDED_EDITOR_METADATA) == null
              || !resource.getMetadata().get(INTENDED_EDITOR_METADATA).toString().strip()
                  .matches("[^\\s,*]+"))) {
        return ResourceSet.empty(
            Notification.error("Publication by a non-editor must identify an intended editor"));
      }
      if (Utils.Notifications.hasErrors(resource.getNotifications())) {
        return ResourceSet.empty(
            Notification.error("A resource with validation errors cannot be published"));
      }
      if (resource.getVersion() == null) {
        return ResourceSet.empty(Notification.error("Save a resource version before publishing"));
      }
      // Private local versions belong to the originating service.
      if (resource instanceof ResourceImpl descriptor) descriptor.setHistory(new ArrayList<>());
    }

    String submittedUrn =
        submissionMode == SubmissionMode.PUBLISH
            ? ResourcesService.publicationUrn(resource.getUrn(), serviceName())
            : resource.getUrn();
    var existingSame = resourcesKbox.getResource(submittedUrn, resource.getVersion());
    var existingPrev = resourcesKbox.getResource(submittedUrn, Version.ANY_VERSION);
    if (submissionMode == SubmissionMode.PUBLISH && existingPrev != null) {
      return ResourceSet.empty(
          Notification.error("Resource " + submittedUrn + " is already present"));
    }
    var resourceInfo = existingPrev == null ? null : resourcesKbox.getStatus(submittedUrn, null);
    if (submissionMode == SubmissionMode.REPLACE) {
      if (!allowsTemporaryUpdate(isLocal(), resourceInfo)) {
        return ResourceSet.empty(
            Notification.error(
                "Temporary updates are only allowed for tier-0 resources or on local services"));
      }
    }
    if (submissionMode == SubmissionMode.ADD && existingPrev != null) {
      return ResourceSet.empty();
    }
    if (submissionMode == SubmissionMode.MERGE) {
      return ResourceSet.empty(
          Notification.error("Resource merging is not supported by the persistence backend"));
    }
    if (submissionMode == SubmissionMode.UPDATE && existingPrev == null) {
      return ResourceSet.empty(
          Notification.error("Cannot update unknown resource " + resource.getUrn()));
    }
    if (existingPrev != null && !Objects.equals(existingPrev.getAdapterType(), resource.getAdapterType()))
      return ResourceSet.empty(Notification.error("The adapter of an existing resource cannot be changed"));
    if (existingSame != null && submissionMode != SubmissionMode.REPLACE) {
      return ResourceSet.empty(
          Notification.error(
              "Resource already exists in version " + resource.getVersion() + " or higher"));
    }
    if (existingPrev != null) {
      operation = CRUDOperation.UPDATE;
    }

    // establish rights
    if (existingPrev == null ? !publishing && !isAllowed(operation, scope)
        : !catalogPermissions(resourceInfo, scope).contains(CRUDOperation.UPDATE)) {
      return ResourceSet.empty(
          Notification.error(
              "User "
                  + scope.getUser().getUsername()
                  + " is not authorized to "
                  + operation.name().toLowerCase()
                  + " resources"));
    }

    String historyError = prepareVersionHistory(resource, existingPrev, submissionMode);
    if (historyError != null) return ResourceSet.empty(Notification.error(historyError));
    // find adapter
    var adapterType = Version.splitVersion(resource.getAdapterType());
    var adapter =
        getComponentRegistry().getAdapter(adapterType.getFirst(), adapterType.getSecond(), scope);
    if (adapter == null) {

      // TODO this must use the remaining services
      var adapterResult = resolveResourceAdapter(resource.getAdapterType(), scope);
      if (adapterResult.isEmpty()) {
        // resolve using the remaining services in the scope
        var otherServices =
            scope.getServices(ResourcesService.class).stream()
                .filter(s -> !serviceId().equals(s.serviceId()))
                .toList();
        if (!otherServices.isEmpty()) {
          // Utils.Resources.queryResources(us)
        }
      }

      if (adapterResult.isEmpty()) {
        return ResourceSet.empty(
            Notification.error(
                "Cannot find or load adapter "
                    + resource.getAdapterType()
                    + " to handle resource "
                    + resource.getUrn()));
      }

      ingestResources(adapterResult, scope, true);
      adapter =
          getComponentRegistry().getAdapter(adapterType.getFirst(), adapterType.getSecond(), scope);

      if (adapter == null) {
        return ResourceSet.empty(
            Notification.error(
                "Cannot find or load adapter "
                    + resource.getAdapterType()
                    + " to handle resource "
                    + resource.getUrn()));
      }
    }

    try {
      if (publishing) requirePublishableTime(resource, adapter);
      else org.integratedmodelling.common.knowledge.ResourceGeometry.validate(resource.getGeometry());
    } catch (RuntimeException invalid) {
      return ResourceSet.empty(Notification.error(invalid.getMessage()));
    }
    ResourceSet result;
    if (!publishing && DataflowAdapter.NAME.equals(adapterType.getFirst())
        && resource instanceof ResourceImpl descriptor
        && descriptor.getParameters().get(DataflowAdapter.SOURCE) instanceof String source) {
      // The IDE sends the program once. Keep the executable descriptor and its downloadable
      // source together in the same catalog write, independently of the editor's temp file.
      var previousFiles = descriptor.getLocalFiles();
      try (var staged = new ResourceCatalogFiles()) {
        staged.dataflow(descriptor, existingPrev, source,
            getConfigurationSubdirectory(startupOptions(), "data/resource-files").toPath());
        result = resourceManager.ingestResource(descriptor, adapter, scope, null, existingPrev);
        if (!result.getResources().isEmpty() && !Utils.Notifications.hasErrors(result.getNotifications()))
          staged.commit();
        else descriptor.setLocalFiles(previousFiles);
      } catch (java.io.IOException failure) {
        descriptor.setLocalFiles(previousFiles);
        throw new org.integratedmodelling.klab.api.exceptions.KlabIOException(
            "Could not attach the dataflow source", failure);
      }
    } else {
      result = resourceManager.ingestResource(resource, adapter, scope, publishing ? submittedUrn : null, existingPrev);
    }
    if (submissionMode == SubmissionMode.PUBLISH
        && !Utils.Notifications.hasErrors(result.getNotifications())) {
      String authoritativeUrn =
          result.getResources().isEmpty()
              ? null
              : result.getResources().getFirst().getResourceUrn();
      if (authoritativeUrn == null) {
        return ResourceSet.empty(
            Notification.error("Published resource was stored without a catalog record"));
      }
      String workflowId = editorSubmission ? workspaceManager.getConfiguration().getPublicationReviewWorkflow() : null;
      if (workflowId != null && !workflowId.isBlank()) {
        try {
          var initial = new FlowImpl.StateImpl();
          initial.setSchemaId("editing");
          initial.setAssetUrn(authoritativeUrn);
          initial.setAssetType(KnowledgeClass.RESOURCE);
          initial.setPermissionsOwnerUrn(authoritativeUrn);
          workflowManager.createFlow(workflowId, initial, scope);
        } catch (RuntimeException workflowFailure) {
          workflowManager.resourcePublished(authoritativeUrn);
          result
              .getNotifications()
              .add(
                  Notification.warning(
                      "Resource is under review, but workflow "
                          + workflowId
                          + " could not be started: "
                          + workflowFailure.getMessage()));
        }
      } else {
        // Publication itself sets REVIEWING even when it does not create a flow.
        workflowManager.resourcePublished(authoritativeUrn);
      }
    }
    return result;
  }

  static boolean isWorkflowEditor(UserScope scope) {
    var roles = WorkflowParticipant.from(scope).getRoles();
    return roles.contains(WorkflowRole.EDITOR) || roles.contains(WorkflowRole.ADMIN);
  }

  static boolean allowsTemporaryUpdate(boolean localService, ResourceInfo resourceInfo) {
    return localService || resourceInfo != null && resourceInfo.getReviewStatus() == 0;
  }

  static String prepareVersionHistory(
      Resource resource, Resource existing, SubmissionMode submissionMode) {
    if (existing == null) return null;
    if (submissionMode == SubmissionMode.REPLACE) {
      if (!Objects.equals(resource.getVersion(), existing.getVersion())) {
        return "Temporary updates cannot change the resource version";
      }
      replaceHistory(resource, existing.getHistory());
    } else if (submissionMode == SubmissionMode.UPDATE
        || submissionMode == SubmissionMode.CREATE_OR_UPDATE) {
      if (resource.getVersion() == null
          || existing.getVersion() == null
          || !resource.getVersion().greater(existing.getVersion())) {
        return "A saved resource version must be newer than " + existing.getVersion();
      }
      var history = new ArrayList<Resource>(existing.getHistory());
      var previous = Utils.Json.parseObject(Utils.Json.asString(existing), ResourceImpl.class);
      previous.setHistory(new ArrayList<>());
      history.add(previous);
      replaceHistory(resource, history);
    }
    return null;
  }

  private static void replaceHistory(Resource resource, Collection<Resource> history) {
    resource.getHistory().clear();
    resource.getHistory().addAll(history == null ? List.of() : history);
  }

  @Override
  public <T extends Serializable> T retrieveAsset(
      String urn, Scheduler.Event locator, Class<T> assetClass, Scope scope) {
    // TODO
    return null;
  }

  /**
   * Used by controllers
   *
   * @return
   */
  public WorkspaceManager getWorkspaceManager() {
    return workspaceManager;
  }
}
