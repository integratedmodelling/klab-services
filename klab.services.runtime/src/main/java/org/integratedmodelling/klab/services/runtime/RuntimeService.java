package org.integratedmodelling.klab.services.runtime;

import org.integratedmodelling.common.services.federation.DelegatedSources;
import org.integratedmodelling.klab.api.services.runtime.objects.Coordination;
import org.integratedmodelling.common.services.federation.FederationHttp;
import org.integratedmodelling.klab.services.application.security.Role;

import java.io.File;
import java.io.InputStream;
import java.io.Serializable;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.integratedmodelling.common.knowledge.CohortImpl;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.common.runtime.DataflowImpl;
import org.integratedmodelling.common.runtime.actors.AgentImpl;
import org.integratedmodelling.common.services.RuntimeCapabilitiesImpl;
import org.integratedmodelling.common.services.ServiceStartupOptions;
import org.integratedmodelling.common.services.client.engine.SettingsImpl;
import org.integratedmodelling.common.services.client.runtime.KnowledgeGraphQuery;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.data.*;
import org.integratedmodelling.klab.api.data.mediation.classification.DataKey;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl;
import org.integratedmodelling.klab.api.exceptions.*;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.knowledge.observation.scale.Extent;
import org.integratedmodelling.klab.api.knowledge.observation.scale.Scale;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.TimeInstant;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.lang.ServiceInfo;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument;
import org.integratedmodelling.klab.api.services.runtime.DataflowExtractor;
import org.integratedmodelling.klab.api.services.runtime.DataflowExport;
import org.integratedmodelling.klab.runtime.language.DataflowSource;
import org.integratedmodelling.klab.runtime.libraries.DataflowAdapter;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.provenance.Agent;
import org.integratedmodelling.klab.api.provenance.Provenance;
import org.integratedmodelling.klab.api.scope.*;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.Resolver;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resolver.Coverage;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.ResourceTransport;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.api.services.runtime.*;
import org.integratedmodelling.klab.api.services.runtime.extension.AdapterDescriptor;
import org.integratedmodelling.klab.api.services.runtime.objects.ContextInfo;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityRequest;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.computation.ScalarComputationGroovy;
import org.integratedmodelling.klab.runtime.kactors.RuntimeAgentBase;
import org.integratedmodelling.klab.runtime.kactors.compiler.AgentCompiler;
import org.integratedmodelling.klab.runtime.kactors.compiler.runtime.AgentRegistry;
import org.integratedmodelling.klab.runtime.storage.StorageManagerImpl;
import org.integratedmodelling.klab.runtime.storage.StoragePreview;
import org.integratedmodelling.klab.services.base.BaseService;
import org.integratedmodelling.klab.services.configuration.RuntimeConfiguration;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4JClient;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j;
import org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinLinkPolicy;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceValues;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation;
import org.integratedmodelling.klab.services.runtime.neo4j.FixedHostCompositions;
import org.integratedmodelling.klab.services.runtime.digitaltwin.ProjectedDigitalTwin;
import org.integratedmodelling.klab.services.runtime.neo4j.ProjectionGraph;
import org.integratedmodelling.klab.services.runtime.neo4j.RetainedCalculations;
import org.integratedmodelling.klab.services.scopes.ScopeManager;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.services.scopes.ServiceSessionScope;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.integratedmodelling.klab.utilities.Utils;
import org.ojalgo.concurrent.Parallelism;

public class RuntimeService extends BaseService
    implements org.integratedmodelling.klab.api.services.RuntimeService,
        DataflowAdapter.Replayer,
        org.integratedmodelling.klab.api.services.RuntimeService.Admin,
        org.integratedmodelling.klab.api.services.RuntimeService.Testing {

  @Override
  public CompletableFuture<
          org.integratedmodelling.klab.api.services.RuntimeService.OperationReceipt>
      applyForTesting(
          org.integratedmodelling.klab.api.knowledge.Observable directive,
          Geometry support,
          ContextScope scope,
          org.integratedmodelling.klab.api.actors.RuntimeAgent.Scope caller) {
    return TestingSemanticOperation.apply(this, directive, support, scope, caller);
  }

  private String hardwareSignature = Utils.Strings.hash(Utils.OS.getMACAddress());
  private RuntimeConfiguration configuration;
  private KnowledgeGraphNeo4j knowledgeGraph;
  private ProjectTwinDeployments projectTwinDeployments;
  private long nextTemplateDeadline = Long.MAX_VALUE;

  public synchronized ProjectTwinDeployments projectTwinDeployments() {
    if (projectTwinDeployments == null) {
      projectTwinDeployments = new ProjectTwinDeployments(
          this, BaseService.getConfigurationSubdirectory(startupOptions, "twin-deployments").toPath());
    }
    return projectTwinDeployments;
  }
  //  private SystemLauncher systemLauncher;
  private ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
  private ExecutorService executorService = Executors.newSingleThreadExecutor();
  // A validator closes over the actual caller, including current resource visibility.
  private final ConcurrentMap<UserScope, AgentCompiler.Environment> agentCompilerEnvironments =
      com.google.common.cache.CacheBuilder.newBuilder().weakKeys().weakValues()
          .<UserScope, AgentCompiler.Environment>build().asMap();
  private final ConcurrentMap<SubmissionIdentity, CompletableFuture<Observation>>
      inFlightSubmissions = new ConcurrentHashMap<>();

  private record SubmissionIdentity(
      String contextId,
      String cycleId,
      boolean disableConsequences,
      String cohortUrn,
      String observationUrn,
      long observerId,
      String observerMeaning,
      long observerSemanticRevision,
      String observableUrn) {}

  private org.integratedmodelling.common.services.federation.CdsClient compositionDirectory;
  private java.util.concurrent.ScheduledFuture<?> directoryHeartbeat;
  private DelegatedSources delegatedSources;
  private ScheduledExecutorService federationReplay;
  private int federationReplayBatch;
  private String lastSubscription = "";
  private String federationBoot;

  /**
   * We keep identification strategies for each concept encountered. The base one is implemented for
   * odo:Substantial.
   */
  private Map<Concept, IdentificationStrategy> identificationStrategies = new HashMap<>();

  private IdentificationStrategy defaultIdentificationStrategy =
      new IdentificationStrategy() {

        @Override
        public int compare(Observation o1, Observation o2) {
          return compareDefaultIdentity(o1, o2);
        }

        @Override
        public String getUrn() {
          return "identification.strategy.default";
        }

        @Override
        public Metadata getMetadata() {
          return Metadata.create();
        }

        @Override
        public String getServiceId() {
          return serviceId();
        }

        @Override
        public Collection<Annotation> getAnnotations() {
          return List.of();
        }
      };

  private final ShardExecution shardExecution =
      new ShardExecution(() -> settings().get(Setting.MAX_CONCURRENT_SHARD_TASKS, Integer.class));

  ShardExecution shardExecution() {
    return shardExecution;
  }

  public RuntimeService(ServiceScope scope, ServiceStartupOptions options) {
    super(scope, Type.RUNTIME, options);
    readConfiguration(options);
    setComponentRegistry();
    ServiceConfiguration.INSTANCE.setMainService(this);
    initializeMessaging();
  }

  private void initializeMessaging() {
    if (startupOptions.isStartLocalBroker()) {
      Utils.DebugFile.println("Starting embedded broker for local messaging");
      //      this.embeddedBroker = new EmbeddedBroker();
    } else {
      Utils.DebugFile.println("NOT starting embedded broker for local messaging");
    }
  }

  private void readConfiguration(ServiceStartupOptions options) {
    File config = BaseService.getFileInConfigurationDirectory(options, "runtime.yaml");
    if (config.exists() && config.length() > 0 && !options.isClean()) {
      try {
        this.configuration = Utils.YAML.load(config, RuntimeConfiguration.class);
      } catch (Exception e) {
        Logging.INSTANCE.warn("Configuration file is being reset after corruption was detected");
        Utils.Files.deleteQuietly(config);
        this.configuration = new RuntimeConfiguration();
        this.configuration.setServiceId(UUID.randomUUID().toString());
        Utils.YAML.save(this.configuration, config);
      }
    } else {
      // make an empty config
      this.configuration = new RuntimeConfiguration();
      this.configuration.setServiceId(UUID.randomUUID().toString());
      saveConfiguration();
    }
    // for the local client to know when the service is off
    super.setRuntimeLockfile(this.configuration.getServiceId());
  }

  private boolean createMainKnowledgeGraph() {
    // TODO choose the DB from configuration - client or embedded server
    //    var path = BaseService.getConfigurationSubdirectory(startupOptions, "dt").toPath();
    var graph = new KnowledgeGraphNeo4JClient(this.configuration.getGraphDatabaseUrl());
    this.knowledgeGraph = graph;
    if (graph.isOnline() && System.getenv("KLAB_STATS_URL") != null) {
      try {
        graph.startStatistics(serviceId(), getUrl().toString(),
            BaseService.getConfigurationSubdirectory(startupOptions, "statistics").toPath());
      } catch (RuntimeException failure) {
        graph.shutdown();
        throw failure;
      }
    }
    return this.knowledgeGraph.isOnline();
  }

  public KnowledgeGraphNeo4j getMainKnowledgeGraph() {
    return this.knowledgeGraph;
  }

  private void saveConfiguration() {
    File config = BaseService.getFileInConfigurationDirectory(startupOptions, "runtime.yaml");
    org.integratedmodelling.common.utils.Utils.YAML.save(this.configuration, config);
  }

  @Override
  public boolean initializeService() {

    Logging.INSTANCE.setSystemIdentifier("Runtime service: ");

    if (settings instanceof SettingsImpl settingsImpl) {
      settingsImpl.setExecutionHandler(
          Setting.USE_LOCAL_FEDERATION,
          value -> {
            if (serviceScope().getIdentity() instanceof UserIdentity userIdentity) {
              Klab.INSTANCE.setupLocalFederation(userIdentity, this);
              return Map.of("result", true);
            }
            return Map.of("result", false, "error", "The service identity is not a user identity");
          });
    }

    if (createMainKnowledgeGraph()) {
      // internal libraries
      getComponentRegistry()
          .loadExtensions(
              "org.integratedmodelling.klab.services.runtime",
              "org.integratedmodelling.klab.runtime.libraries");
      getComponentRegistry()
          .initializeComponents(
              BaseService.getConfigurationSubdirectory(startupOptions, "components"));
    } else {
      Logging.INSTANCE.error("Cannot connect to the knowledge graph database");
      this.setOperational(false);
      return false;
    }

    return true;
  }

  @Override
  public boolean operationalizeService() {
    if (compositionDirectory == null) {
      compositionDirectory = org.integratedmodelling.common.services.federation.CdsClient.configured(
          System.getProperty("klab.federation.cds.url"), System.getProperty("klab.federation.cds.hub"),
          System.getProperty("klab.federation.delegations.issuer"), System.getProperty("klab.federation.cds.domain"), null);
    }
    if (compositionDirectory != null && directoryHeartbeat == null) {
      directoryHeartbeat = scheduler.scheduleWithFixedDelay(() -> {
        try {
          compositionDirectory.renew(serviceId(),Set.of(SourceExport.PROFILE),status().isOperational(),60);
        } catch (RuntimeException unavailable) {
          Logging.INSTANCE.warn("Could not renew this Runtime's CDS lease",unavailable);
        }
      },0,20,TimeUnit.SECONDS);
    }
    if (System.getProperty("klab.federation.delegations.hub") != null && delegatedSources == null) {
      delegatedSources = new DelegatedSources(this::delegatedSourceRoute,this::dependencyProviderRoute);
      federationBoot = UUID.randomUUID().toString();
      int delay = replaySetting("delaySeconds", 5, 60);
      federationReplayBatch = replaySetting("batch", 8, 64);
      federationReplay = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("klab-federation-replay").factory());
      federationReplay.scheduleWithFixedDelay(this::followCompositions,delay,delay,TimeUnit.SECONDS);
    }
    projectTwinDeployments().recover();
    nextTemplateDeadline = knowledgeGraph.nextTemplateDeadline();
    scheduler.scheduleWithFixedDelay(this::expireTemplateInstances, 0, 1, TimeUnit.SECONDS);
    // start the timed DT maintenance process
    Logging.INSTANCE.info("Starting scheduled DT maintenance thread");
    scheduler.scheduleAtFixedRate(
        () -> {
          dtScheduledMaintenance();
        },
        0,
        5,
        TimeUnit.MINUTES);

    return true;
  }

  // Share the service monitor with declaration through durable creation and scope registration.
  private synchronized void dtScheduledMaintenance() {
    //    for (var session : getSessionInfo(serviceScope())) {
    for (var context : getContextInfo(serviceScope())) {
      try {
        checkForOrphanContext(context);
      } catch (RuntimeException e) {
        Logging.INSTANCE.error(
            "Context maintenance failed for " + context.getConfiguration().getId(), e);
      }
    }
    //    }
  }

  private void checkForOrphanContext(ContextInfo context) {
    if (templateInstance(context.getConfiguration())) return;
    Logging.INSTANCE.info(
        "Checking for orphan context "
            + context.getConfiguration().getName()
            + "/"
            + context.getConfiguration().getId()
            + " "
            + context.getConfiguration().getPersistence()
            + " created "
            + TimeInstant.create(context.getCreationTime())
            + " idle "
            + Utils.Time.formatDuration(context.getIdleTimeMs()));

    if (!context.getConfiguration().getPersistence().persistent) {
      var orphan = false;
      var timeout = false;
      var reinit = false;
      var maxIdleTime =
          settings().get(Setting.DIGITAL_TWIN_TIMEOUT_MINUTES, Integer.class)
              * TimeUnit.MINUTES.toMillis(1);
      var maxIdleReinitTime =
          settings().get(Setting.DIGITAL_TWIN_REINITIALIZATION_TIMEOUT_MINUTES, Integer.class)
              * TimeUnit.MINUTES.toMillis(1);
      if (context.getConfiguration() instanceof ConfigurationImpl implementation
          && implementation.deploymentSource() != null
          && implementation.getTimeout() > 0 && implementation.getTimeoutUnit() != null) {
        maxIdleTime = maxIdleReinitTime =
            implementation.getTimeoutUnit().toMillis(implementation.getTimeout());
      }
      var existingScope =
          getScopeManager().getScope(context.getConfiguration().getId(), ServiceContextScope.class);
      var persistence = context.getConfiguration().getPersistence();
      if (existingScope == null && !persistence.survivesShutdown) {
        orphan = true;
      } else if (persistence == Persistence.IDLE_TIMEOUT) {
        timeout = context.getIdleTimeMs() > maxIdleTime;
      } else if (existingScope != null && persistence == Persistence.REINITIALIZED_ON_TIMEOUT) {
        reinit = context.getIdleTimeMs() > maxIdleReinitTime;
      }

      final boolean horphan = orphan;
      if (orphan || timeout) {

        Utils.DebugFile.println(
            "Orphan context "
                + context.getConfiguration().getName()
                + "/"
                + context.getConfiguration().getId()
                + " being removed due to "
                + (horphan ? "being orphaned" : "inactivity"));

        Logging.INSTANCE.info(
            "Orphan context "
                + context.getConfiguration().getName()
                + "/"
                + context.getConfiguration().getId()
                + " being removed due to "
                + (horphan ? "being orphaned" : "inactivity"));
        if (existingScope != null) {
          existingScope.close();
        } else {
          // yank it off the knowledge graph
          knowledgeGraph.deleteContext(context, serviceScope());
          StorageManagerImpl.removeStorage(context, this);
        }

      } else if (reinit) {

        Logging.INSTANCE.info(
            "Reinitializing context "
                + context.getConfiguration().getName()
                + "/"
                + context.getConfiguration().getId()
                + " due to inactivity");
        existingScope.reinitialize();
      }
    }
  }

  private static boolean templateInstance(DigitalTwin.Configuration configuration) {
    return isTemplateTwin(configuration) && configuration.getPersistence() == Persistence.IDLE_TIMEOUT;
  }

  public static boolean isTemplateTwin(DigitalTwin.Configuration configuration) {
    return configuration instanceof ConfigurationImpl implementation
        && implementation.deploymentSource() != null
        && implementation.deploymentSource().templateId() != null;
  }

  /** The caller holds the template policy lock. This monitor serializes the graph change with expiry. */
  synchronized boolean promoteTemplateInstance(String id, String template, String owner) {
    if (!knowledgeGraph.promoteTemplateInstance(id, template, owner)) return false;
    var live = getScopeManager().getScope(id, ServiceContextScope.class);
    if (live != null) {
      makePermanent(live.getConfiguration());
      makePermanent(live.getDigitalTwin().getOptions());
    }
    return true;
  }

  private static void makePermanent(DigitalTwin.Configuration configuration) {
    if (configuration instanceof ConfigurationImpl implementation) {
      implementation.setPersistence(Persistence.EXPLICIT_ACTION);
      implementation.setTimeout(0);
      implementation.setTimeoutUnit(null);
    }
  }

  synchronized void templateInstancePublished() {
    nextTemplateDeadline = 0L;
  }

  /** Presence and foreground submissions only. Ordinary twins do not perform a lease lookup. */
  public synchronized boolean renewTemplateLease(String id, UserScope user) {
    return user != null && user.getUser() != null && !user.getUser().isAnonymous()
        && knowledgeGraph.renewTemplateInstance(id, user);
  }

  public boolean renewTemplateLease(ContextScope scope) {
    var configuration = scope.getConfiguration();
    return !templateInstance(configuration) || renewTemplateLease(configuration.getId(), scope);
  }

  private synchronized void expireTemplateInstances() {
    if (System.currentTimeMillis() < nextTemplateDeadline) return;
    try {
      var expired = knowledgeGraph.expiredTemplateInstances();
      for (var id : expired) {
        try {
          var scope = getScopeManager().getScope(id, ServiceContextScope.class);
          if (scope == null) {
            deleteInactiveTwin(DigitalTwin.Configuration.builder().id(id).persistence(Persistence.IDLE_TIMEOUT).build());
          } else {
            scope.close();
          }
        } catch (RuntimeException failure) {
          Logging.INSTANCE.error("Could not expire template twin " + id, failure);
        }
      }
      nextTemplateDeadline = knowledgeGraph.nextTemplateDeadline();
    } catch (RuntimeException failure) {
      Logging.INSTANCE.error("Could not check template expiry", failure);
    }
  }

  @Override
  public boolean shutdown() {
    if (federationReplay != null) {
      federationReplay.shutdownNow();
      delegatedSources.close();
    }
    if (compositionDirectory != null) {
      directoryHeartbeat.cancel(false);
      try { compositionDirectory.withdraw(); }
      catch (RuntimeException unavailable) { Logging.INSTANCE.warn("CDS will expire the Runtime lease",unavailable); }
      finally {
        compositionDirectory.close();
        org.integratedmodelling.common.services.client.ServiceClientCatalog.INSTANCE.releaseCertifiedRoutes(this);
      }
    }
    shardExecution.close();

    /** Close every scope that's scheduled for closing at service shutdown */
    for (var scope : getScopeManager().getScopes(Scope.Type.CONTEXT, ContextScope.class)) {
      if (scope instanceof ServiceContextScope serviceContextScope
          && serviceContextScope.getConfiguration().getPersistence()
              == Persistence.SERVICE_SHUTDOWN) {
        scope.send(
            Message.MessageClass.SessionLifecycle,
            Message.MessageType.ContextClosed,
            scope.getId());
        scope.close();
        Logging.INSTANCE.info("Context " + scope.getId() + " closed upon service shutdown");
      } else if (scope.getDigitalTwin() instanceof DigitalTwinImpl twin) {
        // A service shutdown releases mappings/timers but is not an explicit persistent-twin
        // delete.
        twin.shutdown();
      }
    }

    if (knowledgeGraph != null) {
      knowledgeGraph.shutdown();
    }
    return super.shutdown();
  }

  @Override
  protected org.integratedmodelling.klab.services.configuration.ServiceConfiguration
      getServiceConfiguration() {
    return this.configuration;
  }

  @Override
  public Capabilities capabilities(Scope scope) {

    var ret = new RuntimeCapabilitiesImpl();
    ret.setServiceName(serviceName);
    ret.setType(Type.RUNTIME);
    ret.setUrl(getUrl());
    ret.setServerId(hardwareSignature == null ? null : ("RUNTIME_" + hardwareSignature));
    ret.setServiceId(configuration.getServiceId());

    ret.setPermissions(permissions(scope));

    ret.getExportSchemata().putAll(ResourceTransport.INSTANCE.getExportSchemata());
    ret.getImportSchemata().putAll(ResourceTransport.INSTANCE.getImportSchemata());
    ret.getComponents().addAll(getComponentRegistry().getInstalledComponents(scope));
    ret.setDefaultStorageType(configuration.getNumericStorageType());

    return ret;
  }

  public String serviceId() {
    return configuration.getServiceId();
  }

  @Override
  public Map<String, String> getExceptionTestcases(Scope scope, boolean deleteExisting) {
    Map<String, String> ret = new HashMap<>();
    return ret;
  }

  /**
   * The context declaration in the runtime will create a server-side digital twin IIF the service
   * in the scope is this service.
   *
   * @param contextScope a client scope that should record the ID for future communication. If the
   *     ID is null, the call has failed.
   * @param sessionScope used to set up federated behavior
   * @param userScope used to set up federated behavior
   * @return
   */
  @Override
  public synchronized DigitalTwin.Configuration declareContextScope(
      ContextScope contextScope, SessionScope sessionScope, UserScope userScope) {

    if (!serviceId().equals(contextScope.getHostServiceId())) {
      return super.declareContextScope(contextScope, sessionScope, userScope);
    }

    if (contextScope instanceof ServiceContextScope serviceContextScope) {
      if (TwinComposition.isProjection(contextScope.getConfiguration().getId())) {
        var attached = connectContext(contextScope.getConfiguration(),userScope);
        if (attached == null) return null;
        serviceContextScope.setId(attached.getId());
        serviceContextScope.setDigitalTwin(attached.getDigitalTwin());
        serviceContextScope.setHostServiceId(serviceId());
        serviceContextScope.bindProjectionHost(this);
        return attached.getConfiguration();
      }
      if (sessionScope instanceof ServiceSessionScope
          && getScopeManager().getScope(sessionScope.getId(), ServiceSessionScope.class) == null) {
        throw new KlabIllegalArgumentException("The parent session is no longer available");
      }

      boolean isNew = serviceContextScope.getConfiguration().getId() == null;
      if (!isNew && getScopeManager().getScope(serviceContextScope.getConfiguration().getId(), ServiceContextScope.class) != null) {
        // A retried declaration must reuse the live twin and its actor registry.
        var connected = connectContext(serviceContextScope.getConfiguration(), userScope);
        if (connected == null) return null;
        serviceContextScope.setId(connected.getId());
        serviceContextScope.setDigitalTwin(connected.getDigitalTwin());
        return connected.getConfiguration();
      }
      String scopeId =
          isNew
              ? serviceContextScope.getParentScope().getId() + "." + Utils.Names.shortUUID()
              : serviceContextScope.getConfiguration().getId();

      if (serviceContextScope.getConfiguration() instanceof ConfigurationImpl configurationImpl) {
        if (isNew) {
          configurationImpl.setOwner(userScope.getUser().getUsername());
          var parent = sessionScope instanceof ServiceSessionScope s ? s : null;
          var federation = Klab.INSTANCE.getFederationData(userScope.getUser());
          configurationImpl.setSessionFederationId(
              parent != null
                      && org.integratedmodelling.klab.services.scopes.ScopeManager
                          .isSharedDefaultSession(parent, userScope)
                      && federation != null
                  ? federation.getId()
                  : null);
        }
        configurationImpl.setServiceId(serviceId());
        configurationImpl.setServiceUrl(getUrl());
        configurationImpl.setUrl(Utils.URLs.newURL(getUrl() + "/dt/" + scopeId));
        if (configurationImpl.getOwner() == null) {
          configurationImpl.setOwner(userScope.getUser().getUsername());
        }
        if (configurationImpl.getAccessRights() == null) {
          configurationImpl.setAccessRights(ResourcePrivileges.create(userScope));
        }
      }

      serviceContextScope.setId(scopeId);

      /*
       * this may take a while and it's done within a response. We should either spawn a thread (but then wait for the
       * DT in subsequent calls) or make the context creation call asynchronous.
       */
      serviceContextScope.setDigitalTwin(
          new DigitalTwinImpl(
              this, serviceContextScope, scopeId, userScope, getMainKnowledgeGraph(),
              isNew || (serviceContextScope.getConfiguration().getBehaviorUrn() != null
                  && getConfiguration(scopeId, userScope) == null)));
      if (serviceContextScope.getConfiguration() instanceof ConfigurationImpl implementation
          && implementation.deploymentSource() != null
          && implementation.deploymentSource().pending()) return implementation;
      getScopeManager().registerScope(serviceContextScope);

      if (userScope instanceof ServiceUserScope requester)
        ((DigitalTwinImpl) serviceContextScope.getDigitalTwin()).connectObservationBehaviors(
            serviceContextScope.forRequest(requester), isNew);
      return observerConnection(serviceContextScope, userScope).getConfiguration();
    }
    throw new KlabIllegalArgumentException("unexpected scope class");
  }

  private Agent getAgent(ContextScope scope) {

    var ret = Provenance.getAgent(scope);
    if (ret != null) {
      return ret;
    }
    if (scope instanceof ServiceContextScope serviceContextScope) {
      // assume the user is the agent
      return serviceContextScope.getDigitalTwin().getKnowledgeGraph().user();
    }
    throw new KlabIllegalStateException("Cannot determine the requesting agent from scope");
  }

  /**
   * Return the configured computation builder for the passed observation and scope. This may
   * eventually analyze the scope and the dataflow to assess which kind of computation fits the
   * problem best. Different runtimes may support Spark or other computational engines. The default
   * for now is to use the Groovy builder.
   */
  public ScalarComputation.Builder getComputationBuilder(
      Observation observation,
      ServiceContextScope scope,
      Actuator actuator,
      Map<String, Observation> observations) {
    return ScalarComputationGroovy.builder(observation, scope, actuator, observations);
  }

  @Override
  public KnowledgeGraph.Commit getCommit(long commitId, ContextScope scope) {
    if (scope.getDigitalTwin() instanceof DigitalTwinImpl dt) {
      return dt.getCommit(commitId);
    }
    return null;
  }

  @Override
  public ServiceInfo getServiceInfo(String urn, Scope scope) {
    var ret = getComponentRegistry().getFunctionDescriptor(urn, Version.ANY_VERSION, scope);
    return ret.isEmpty() ? null : ret.stream().map(s -> s.serviceInfo).findFirst().orElse(null);
  }

  /**
   * Submission happens entirely within a transaction, created new at the root submission.
   * Observations are directly used as keys for everything, so the object may be updated but must
   * never be substituted with another. All observations created upon submissions will have no valid
   * URN or ID until the root transaction is committed. Each submission creates a submission
   * activity followed by resolution and, if successful, contextualization of all resolved
   * observations. Instantiators cause other submissions within the same transaction.
   *
   * <p>Cancelling a non-coalesced submission signals only that request and its derived execution
   * scopes. Cancellation is cooperative: pending resolution must settle before cleanup, running
   * components must return, and a commit already in progress cannot be undone. Identity-coalesced
   * submissions instead detach the cancelled subscriber so that shared work can still complete.
   *
   * @param submitted the observation to submit
   * @param scope the context scope in which to submit the observation
   * @return the submission task
   */
  @Override
  public CompletableFuture<Observation> submit(Observation submitted, ContextScope scope) {
    if (submitted != null) org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard.requireExecutable(submitted.getObservable());
    if (scope instanceof ServiceContextScope projected && projected.isProjected()) {
      if (Boolean.getBoolean("klab.federation.science.enabled") && submitted!=null && submitted.getMetadata()!=null
          && submitted.getMetadata().get(SourceValues.CALCULATION) instanceof String specification) {
        try {
          if (specification.length()>65536 || submitted.getId()>0 || submitted.getObservable()==null || !submitted.getParticipants().isEmpty()
              || scope.getCurrentTransaction()!=null || scope.getDeploymentAccess()!=null || scope.getContextObservation()!=null || scope.getObserver()!=null)
            throw new IllegalArgumentException("Submit a new numeric observation on the composed root");
          if (scope.getResolutionConstraints().stream().anyMatch(c -> c.getType()!=ResolutionConstraint.Type.Provenance
              && c.getType()!=ResolutionConstraint.Type.DoNotCreateDefaultObserver))
            throw new UnsupportedOperationException("The selected model requires a root with its named ports and bearer");
          var selected=Utils.Json.parseObject(specification,SourceValues.Output.class);
          var caller=scope.getParentScope(Scope.Type.USER,ServiceUserScope.class);
          var principal=compositionPrincipal(caller);
          var id=coordinator(principal,null,scope.getId()).requestId(scope.getId(),principal);
          var calculated=prepareComposition(id,selected.calculation().inputs(),selected.calculation(),selected,caller,submitted);
          return CompletableFuture.completedFuture(calculated.stored().observation());
        } catch (RuntimeException failure) { return CompletableFuture.failedFuture(failure); }
      }
      return CompletableFuture.failedFuture(ProjectionGraph.readOnly());
    }
    var attempt = scope instanceof ServiceContextScope local && local.getTransactionId() == null
        && local.getDigitalTwin() instanceof DigitalTwinImpl twin
        && twin.getKnowledgeGraph() instanceof KnowledgeGraphNeo4j graph && graph.measuresUsage()
        && local.getConsequenceCause() == null ? graph.sample(scope,UsageProtocol.Kind.ATTEMPT) : null;
    try {
      var result = withinResolutionCycle(
          submitted,
          scope,
          admitted -> submitWithObserver(submitted, observerSubmissionScope(submitted, admitted)));
      if (attempt != null) result.whenComplete((value,error) ->
          attempt.accept(submissionOutcome(value,error),null));
      return result;
    } catch (RuntimeException | Error failure) {
      if (attempt != null) attempt.accept(submissionOutcome(null,failure),null);
      throw failure;
    }
  }

  private static UsageProtocol.Outcome submissionOutcome(Observation value, Throwable error) {
    while (error instanceof java.util.concurrent.CompletionException && error.getCause() != null)
      error = error.getCause();
    if (error instanceof java.util.concurrent.CancellationException || error instanceof InterruptedException)
      return UsageProtocol.Outcome.CANCELLED;
    if (error instanceof IllegalArgumentException || error instanceof SecurityException)
      return UsageProtocol.Outcome.REJECTED;
    if (error != null) return UsageProtocol.Outcome.FAILED;
    return value == null ? UsageProtocol.Outcome.UNKNOWN :
        value.isEmpty() ? UsageProtocol.Outcome.EMPTY : UsageProtocol.Outcome.SUCCESS;
  }

  /** Root admission precedes observer preparation; causal children inherit their existing cycle. */
  CompletableFuture<Observation> withinResolutionCycle(
      Observation submitted,
      ContextScope scope,
      java.util.function.Function<ContextScope, CompletableFuture<Observation>> operation) {
    if (!(scope instanceof ServiceContextScope context)
        || !(scope.getDigitalTwin() instanceof DigitalTwinImpl twin))
      return CompletableFuture.failedFuture(
          new IllegalArgumentException("Runtime submissions require a local digital twin"));
    // Read-only queries can validate semantic selection/reduction receipts and must retain the
    // same accepted actor as resolving submissions. Positive-ID perception needs no semantic pin.
    boolean semanticWork = !submitted.isEmpty() && submitted.getId() <= 0;
    if (semanticWork && context.getTransactionId() == null && context.getResolutionCycle() == null
        && context.getConfiguration() instanceof ConfigurationImpl implementation
        && implementation.deploymentSource() != null
        && !implementation.deploymentSource().pending()
        && (implementation.deploymentSource().retained() != null
            || !implementation.deploymentSource().dependencies().isEmpty())) {
      try {
        ProjectTwinDeployments.requireRetainedRevision(implementation.deploymentSource(), context);
      } catch (RuntimeException unavailable) {
        return CompletableFuture.failedFuture(unavailable);
      }
    }
    context = context.withDeploymentResolutionScope();
    return twin.getResolutionCycles().submit(context, semanticWork, operation::apply);
  }

  /**
   * Only user root submissions can trigger automatic preparation, after their constraints arrive.
   */
  private ContextScope observerSubmissionScope(Observation submitted, ContextScope scope) {
    if (!(scope instanceof ServiceContextScope context)
        || !org.integratedmodelling.klab.runtime.DefaultObserverPreparation.shouldPrepare(
            submitted, context)) return scope;
    return prepareObserverConnection(context, context);
  }

  private CompletableFuture<Observation> submitWithObserver(
      Observation submitted, ContextScope scope) {
    return submitWithObserver(submitted, scope, null);
  }

  private CompletableFuture<Observation> submitWithObserver(
      Observation submitted, ContextScope scope, InstantiationPlanning.Planner planner) {

    if (scope instanceof ServiceContextScope context
        && context.getConsequenceCause() != null
        && context.getTransactionId() == null
        && submitted.getId() <= 0
        && submitted instanceof ObservationImpl mutable
        && submitted.getObservable() != null
        && !submitted.getObservable().isOptional()) {
      mutable.setObservable(
          submitted.getObservable().builder(scope).optional(true).buildObservable());
    }

    // Keep the stable catalog identity while naming a new default observer after its user.
    if (submitted instanceof ObservationImpl mutable
        && submitted.getId() <= 0
        && submitted.getId() != Observation.QUERY_ID
        && Boolean.TRUE.equals(
            submitted
                .getMetadata()
                .get(org.integratedmodelling.klab.api.knowledge.DefaultObserver.AUTOMATIC))
        && org.integratedmodelling.klab.api.knowledge.DefaultObserver.identity(scope.getUser())
            .equals(submitted.getUrn())) {
      mutable.setName(scope.getUser().getUsername());
    }
    var effectiveScope = submissionScope(submitted, scope);
    if (submitted instanceof ObservationImpl mutable && submitted.getGeometry() == null) {
      mutable.setGeometry(ContextScope.getResolutionGeometry(effectiveScope));
    }
    alignObservation(submitted, effectiveScope);
    boolean explicitAgent =
        submitted.getObservable() != null
            && submitted.getObservable().is(SemanticType.AGENT)
            && scope.getCurrentTransaction() == null
            && submitted.getId() != Observation.QUERY_ID
            && (submitted.getId() > 0
                || !Boolean.TRUE.equals(
                    submitted
                        .getMetadata()
                        .get(
                            org.integratedmodelling.klab.api.knowledge.DefaultObserver.AUTOMATIC)));
    if (explicitAgent && submitted.getId() <= 0) {
      submitted
          .getMetadata()
          .put(org.integratedmodelling.klab.api.knowledge.DefaultObserver.EXPLICIT, true);
    }

    if (submitted.getId() > 0 || submitted.isEmpty()) {
      return CompletableFuture.completedFuture(
          submissionOutcome(
              "runtime.preassignedOrEmpty",
              submitted,
              scope,
              submitted.isEmpty()
                  ? submitted
                  : recordExistingPerception(submitted, effectiveScope, explicitAgent),
              null));
    }

    if (submitted.getId() == Observation.QUERY_ID) {
      var result = query(submitted, effectiveScope);
      if (result.isEmpty()) {
        // No match is a completed query, not an unassigned failed resolution. Detach even the
        // shared empty sentinel before changing its ID.
        var empty = (ObservationImpl) Observation.forTransport(result);
        empty.setId(Observation.QUERY_ID);
        return CompletableFuture.completedFuture(
            submissionOutcome("runtime.queryEmpty", submitted, scope, empty, null));
      }
      return CompletableFuture.completedFuture(
          submissionOutcome(
              "runtime.queryReturned",
              submitted,
              scope,
              recordExistingPerception(result, effectiveScope, false, true),
              null));
    }

    var submissionScope = submissionScope(submitted, scope);
    // Source rules and their optional explanations belong to this member's support,
    // authority and transaction. Only ordinary submissions may share an in-flight result.
    var submissionIdentity = planner instanceof InstantiatedPredicates ? null
        : submissionIdentity(submitted, submissionScope);
    if (submissionIdentity != null && submissionScope instanceof ServiceContextScope sharedScope)
      sharedScope.detachCycleSubscriberCancellation();
    if (submissionIdentity == null && submissionScope instanceof ServiceContextScope serviceScope) {
      // CompletableFuture cancellation does not travel upstream through dependent stages.
      // Expose the request's own future as a cooperative signal to all derived execution scopes.
      var result = new CompletableFuture<Observation>();
      var requestScope = serviceScope.withCancellation(result::isCancelled);
      submitInternal(submitted, requestScope, planner)
          .thenApply(
              observation -> {
                checkSubmissionCancellation(requestScope);
                return observation != submitted
                    ? recordExistingPerception(observation, requestScope, explicitAgent)
                    : observation;
              })
          .whenComplete(
              (observation, failure) -> {
                if (failure != null) result.completeExceptionally(failure);
                else result.complete(observation);
              });
      return result;
    }
    // Coalesced work is shared: cancelling one subscriber must only detach that subscriber.
    var future =
        submissionIdentity == null
            ? submitInternal(submitted, submissionScope, planner)
            : coalesce(
                inFlightSubmissions,
                submissionIdentity,
                () -> submitInternal(submitted, submissionScope, planner));
    return future.thenApply(
        result ->
            result != submitted
                ? recordExistingPerception(result, submissionScope, explicitAgent)
                : result);
  }

  @Override
  public Observation updateObserverGeometry(
      org.integratedmodelling.klab.api.services.runtime.objects.ObserverGeometryUpdate update,
      ContextScope scope) {
    Objects.requireNonNull(update).validate();
    if (!(scope instanceof ServiceContextScope context)
        || !(scope.getDigitalTwin() instanceof DigitalTwinImpl twin))
      throw new IllegalArgumentException("Perception edits require a local digital twin");
    return twin.getResolutionCycles()
        .submit(
            context,
            false,
            admitted ->
                CompletableFuture.completedFuture(
                    updateObserverGeometryWithinCycle(update, admitted)))
        .join();
  }

  private Observation updateObserverGeometryWithinCycle(
      org.integratedmodelling.klab.api.services.runtime.objects.ObserverGeometryUpdate update,
      ContextScope scope) {
    if (scope.getCurrentTransaction() != null) {
      throw new IllegalArgumentException("Edit perception outside an observation transaction");
    }
    var graph = scope.getDigitalTwin().getKnowledgeGraph();
    var observer = graph.getAsset(update.getObserverId(), scope, Observation.class);
    var spatial =
        org.integratedmodelling.klab.runtime.scale.space.ShapeImpl.create(
            update.getWest(),
            update.getSouth(),
            update.getEast(),
            update.getNorth(),
            org.integratedmodelling.klab.api.knowledge.observation.scale.space.Projection.of(
                "EPSG:4326"));
    try (var transaction = graph.createTransaction(scope)) {
      transaction.replacePerceivedSpace(
          observer, update.getExpectedGeometry(), Geometry.create(spatial.encode()));
    } catch (RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new KlabIllegalStateException(e);
    }
    var refreshed = graph.getAsset(update.getObserverId(), scope, Observation.class);
    scope.send(
        Message.MessageClass.DigitalTwin,
        Message.MessageType.ObserverGeometryChanged,
        Observation.forTransport(refreshed));
    return refreshed;
  }

  @Override
  public org.integratedmodelling.klab.api.services.runtime.objects.ObserverGeometryView
      getObserverGeometry(long observerId, ContextScope scope) {
    var graph = scope.getDigitalTwin().getKnowledgeGraph();
    boolean member =
        graph
            .getLinks(
                RuntimeAsset.CONTEXT_ASSET,
                GraphModel.Relationship.Direction.OUTGOING,
                scope,
                GraphModel.Relationship.HAS_CHILD)
            .stream()
            .map(link -> link.target())
            .filter(org.integratedmodelling.klab.api.knowledge.Cohort.class::isInstance)
            .anyMatch(
                cohort ->
                    graph
                        .getLinks(
                            cohort,
                            GraphModel.Relationship.Direction.OUTGOING,
                            scope,
                            GraphModel.Relationship.HAS_MEMBER)
                        .stream()
                        .anyMatch(link -> link.target().getId() == observerId));
    if (!member) throw new IllegalArgumentException("Agent is not in this twin");
    var observer = graph.getAsset(observerId, scope, Observation.class);
    if (observer == null || !observer.getObservable().is(SemanticType.AGENT)) {
      throw new IllegalArgumentException("Only agents have perceived geometry");
    }
    var view = new org.integratedmodelling.klab.api.services.runtime.objects.ObserverGeometryView();
    view.setObserver(Observation.forTransport(observer));
    view.setOccupiedGeoJson(observerGeoJson(observer.getGeometry()));
    view.setPerceivedGeoJson(
        observerGeoJson(observer.geometry(Observation.GeometryRelationship.PERCEIVES)));
    return view;
  }

  public static String observerGeoJson(Geometry geometry) {
    if (geometry == null || geometry.isUniversal() || geometry.isEmpty()) return null;
    var space = GeometryRepository.INSTANCE.scale(geometry).getSpace();
    if (space == null || space.getGeometricShape() == null) return null;
    var shape =
        space
            .getGeometricShape()
            .transform(
                org.integratedmodelling.klab.api.knowledge.observation.scale.space.Projection.of(
                    "EPSG:4326"));
    return org.integratedmodelling.klab.runtime.scale.space.ShapeImpl.promote(shape)
        .asGeoJSONString();
  }

  /** Render a selected quality after the web endpoint has checked the twin's read privileges. */
  public StoragePreview.Image getTwinQualityImage(
      String twinId, long observationId, ServiceUserScope requester) {
    return getTwinQualityImage(twinId, observationId, requester, null, null);
  }

  public StoragePreview.Image getTwinQualityImage(
      String twinId, long observationId, ServiceUserScope requester, Long at, String revision) {
    if (TwinComposition.isProjection(twinId)) return null;
    var active = getScopeManager().getScope(twinId, ServiceContextScope.class);
    if (active != null && active.getDigitalTwin() != null) {
      var observation = knowledgeGraph.getTwinQualityObservation(twinId, observationId, active);
      return observation == null ? null : StoragePreview
          .render(observation, active.getDigitalTwin().getStorageManager().getStorage(observation), at, revision);
    }

    // Persistent twins can be browsed before anyone reconnects to their session.
    var reader = requester;
    if (reader == null) {
      var identity = new org.integratedmodelling.common.authentication.UserIdentityImpl();
      identity.setUsername("anonymous");
      reader = new ServiceUserScope(identity, this);
    }
    var scope = new ServiceContextScope(new ServiceSessionScope(reader),
        DigitalTwin.Configuration.builder().id(twinId).build(), reader.getUser());
    scope.setId(twinId);
    scope.addService(this);
    serviceScope().getServices(Reasoner.class).forEach(scope::addService);
    var observation = knowledgeGraph.getTwinQualityObservation(twinId, observationId, scope);
    if (observation == null) return null;
    var shards = knowledgeGraph.getTwinQualityShards(twinId, observationId, scope);
    return shards.isEmpty() ? null : StorageManagerImpl.withCommittedStorage(
        this, scope, observation, shards, storage -> StoragePreview.render(observation, storage, at, revision));
  }

  /**
   * Reused/query observations do not open an observation transaction, but still record perception.
   */
  private Observation recordExistingPerception(
      Observation result, ContextScope scope, boolean explicitAgent) {
    return recordExistingPerception(result, scope, explicitAgent, false);
  }

  private Observation recordExistingPerception(
      Observation result, ContextScope scope, boolean explicitAgent, boolean readOnly) {
    if (result == null || result.isEmpty()) return result;
    var causalAdmission =
        scope instanceof ServiceContextScope execution
            ? execution.getConsequenceSubmissionAdmission()
            : null;
    // A member selection detaches the pending output transaction to obtain
    // committed member IDs. Its virtual view is still an intermediate input.
    // Perceiving that view here would change the semantic revision between
    // issuing and consuming its discovery receipt. The outer result owns
    // perception on the requested support.
    boolean nested = readOnly || scope.getCurrentTransaction() != null
        || scope instanceof ServiceContextScope member && member.isValueMemberRequest()
            && result.getMetadata().containsKey(CollectiveSelectionView.DATA_KEY);
    if (nested && causalAdmission == null) return result;
    // Semantic and source preparation must precede native transaction creation/locking. Default
    // admission is fail-closed; even a read-only existing answer needs its native source fence.
    var existingGuard =
        causalAdmission == null
            ? null
            : Objects.requireNonNull(
                causalAdmission.prepareExisting(result, (ServiceContextScope) scope),
                "Existing-result causal admission returned no guard");
    boolean promote =
        !nested
            && explicitAgent && !result.isInherited()
            && result.getId() > 0
            && !Boolean.TRUE.equals(
                result
                    .getMetadata()
                    .get(org.integratedmodelling.klab.api.knowledge.DefaultObserver.EXPLICIT));
    var activeObserver = nested ? null : scope.getObserver();
    boolean perceive = activeObserver != null && !activeObserver.isInherited() && result.getGeometry() != null;
    if (existingGuard == null && !promote && !perceive) return result;
    var graph = scope.getDigitalTwin().getKnowledgeGraph();
    try (var transaction = graph.createTransaction(scope)) {
      try {
        if (existingGuard != null) existingGuard.validate(transaction);
        if (promote) transaction.markExplicitAgent(result);
        if (perceive) transaction.perceive(activeObserver, result.getGeometry());
      } catch (RuntimeException | Error failure) {
        try {
          transaction.fail(
              failure instanceof Exception exception
                  ? exception
                  : new IllegalStateException("Existing-result native admission failed", failure));
        } catch (RuntimeException | Error cleanupFailure) {
          if (cleanupFailure != failure) failure.addSuppressed(cleanupFailure);
        }
        throw failure;
      }
    } catch (Exception failure) {
      throw new KlabIllegalStateException(failure);
    }
    if (promote) {
      result = graph.getAsset(result.getId(), scope, Observation.class);
      scope.send(
          Message.MessageClass.DigitalTwin,
          Message.MessageType.ObserverResolved,
          Observation.forTransport(result));
    }
    if (perceive) {
      var refreshed = graph.getAsset(activeObserver.getId(), scope, Observation.class);
      scope.send(
          Message.MessageClass.DigitalTwin,
          Message.MessageType.ObserverGeometryChanged,
          Observation.forTransport(refreshed));
    }
    return result;
  }

  static ContextScope submissionScope(Observation submitted, ContextScope scope) {
    // Read-only queries inspect exactly the caller's knowledge/support/observer context;
    // independent-root focus reset belongs only to a new observation submission.
    if (submitted.getId() == Observation.QUERY_ID) return scope;
    // Client focus is not the bearer of an independent root submission. Nested submissions
    // retain their context for collective membership registration and lifecycle ownership.
    if (scope instanceof ServiceContextScope serviceScope
        && serviceScope.getConsequenceCause() == null
        && serviceScope.getActivity() == null
        && scope.getContextObservation() != null
        && SemanticType.isEnumerableSubstantial(
            submitted.getObservable().getSemantics().getType())) {
      // A qualified collective selection binds native discovery and its family updates to this
      // focus. It is a virtual result, not a new independent substantial whose bearer is reset.
      // Eligibility uses the same complete admission as planning; geometry inherited later by
      // submitWithObserver is supplied only to a detached probe here.
      if (submitted.getObservable().getSemantics().isCollective()) {
        var selectionRequest = submitted;
        if (submitted.getGeometry() == null) {
          var inheritedGeometry = ContextScope.getResolutionGeometry(scope);
          if (inheritedGeometry != null) {
            var detached = (ObservationImpl) Observation.forTransport(submitted);
            detached.setGeometry(Geometry.forTransport(inheritedGeometry));
            selectionRequest = detached;
          }
        }
        if (CollectiveSelectionExecution.candidate(selectionRequest, serviceScope)) return scope;
        if (CollectiveSelectionBinding.hasSelectionSemantics(
            submitted.getObservable(), serviceScope, serviceScope.getService(Reasoner.class)))
          throw new IllegalArgumentException(
              "Collective selection requires valid support, focus, observer and semantic admission");
      }
      return serviceScope.within(null);
    }
    return scope;
  }

  private CompletableFuture<Observation> submitInternal(Observation submitted, ContextScope scope) {
    return submitInternal(submitted, scope, null);
  }

  Observation submitRecorded(Observation observation, ServiceContextScope scope, DataflowReplay.Recorded plan) {
    return submitInternal(observation, scope, plan).join();
  }

  @Override
  public String exportDataflow(ContextScope scope) {
    return committedDataflow(scope).source();
  }

  @Override
  public DataflowExport exportDataflowSnapshot(ContextScope scope) {
    return committedDataflow(scope);
  }

  private DataflowExport committedDataflow(ContextScope scope) {
    if (scope instanceof ServiceContextScope local && local.isProjected())
      throw new SecurityException("Cannot export a projected graph");
    if (!(scope.getDigitalTwin().getKnowledgeGraph() instanceof KnowledgeGraphNeo4j graph))
      throw new IllegalStateException("Dataflow export requires a native committed graph");
    var request = new DataflowExtractor.Request("reconstruction", "1.0.0", DataflowDocument.Mode.REPLAY,
        List.of(), null, DataflowExtractor.ExternalReferences.INCLUDE_PRODUCERS);
    var snapshot = graph.reconstructionSnapshot(scope);
    var document = PortableDataflowExtractor.document(snapshot, request);
    return new DataflowExport(new DataflowSource().serialize(document), snapshot.submission(), snapshot.metadata());
  }

  /** Execute trusted .obs source locally under one submission transaction. */
  public Map<String, Observation> replayDataflow(String source, Geometry geometry, ServiceContextScope scope) {
    if (scope.getCurrentTransaction() != null || scope.isProjected())
      throw new IllegalArgumentException("Replay requires a writable destination outside a transaction");
    var document = DataflowSource.parse(source);
    var activity = Activity.of(Activity.Type.SUBMISSION, this, scope, "Replay " + document.name());
    var execution = scope.executing(activity);
    try {
      var outputs = new DataflowReplay(this, execution).run(document, geometry, null, null, null, Map.of());
      if (execution.commit() < 0) throw new IllegalStateException("Dataflow commit failed");
      return outputs;
    } catch (RuntimeException failure) {
      if (execution.getCurrentTransaction() != null) execution.fail(failure);
      throw failure;
    }
  }

  @Override
  public boolean replay(DataflowDocument document, ContextScope context, Geometry geometry,
      Observation target, Scheduler.Event event,
      String output, Map<String, String> aliases) {
    if (!(context instanceof ServiceContextScope scope) || scope.getCurrentTransaction() == null
        || event == null || event.getType() != Scheduler.Event.Type.INITIALIZATION)
      throw new IllegalStateException("Dataflow resources require a local initialization transaction");
    for (var tx = scope.getCurrentTransaction(); tx != null; tx = tx.getParent())
      if (tx.getActivity() != null && tx.getActivity().getMetadata().containsKey("klab.dataflow.replay"))
        throw new IllegalStateException("Nested dataflow resources are not supported");
    var metadata = scope.getCurrentTransaction().getActivity().getMetadata();
    metadata.put("klab.dataflow.replay", document.name());
    try {
      new DataflowReplay(this, scope).run(document, geometry, target, event, output, aliases);
      return true;
    } finally {
      metadata.remove("klab.dataflow.replay");
    }
  }

  CompletableFuture<Observation> submitInstantiated(Observation child, ContextScope scope,
      InstantiationPlanning.Planner planner) {
    return withinResolutionCycle(child, scope, admitted -> {
      var submitted = submitWithObserver(child, admitted, planner);
      return planner instanceof InstantiatedPredicates source
          ? submitted.thenApply(result -> source.checkExisting(child, result, admitted)) : submitted;
    });
  }

  private CompletableFuture<Observation> submitInternal(Observation submitted, ContextScope scope,
      InstantiationPlanning.Planner planner) {
    long preparationStarted = System.nanoTime();

    if (ConnectionSupport.isIndividual(submitted)
        && submitted.getId() <= 0
        && submitted.getId() != Observation.QUERY_ID) {
      var participants = ConnectionSupport.participants(submitted, scope);
      if (scope.getSourceObservation() == null
          || scope.getTargetObservation() == null
          || scope.getSourceObservation().getId() != participants.get(0).getId()
          || scope.getTargetObservation().getId() != participants.get(1).getId()) {
        return submitInternal(submitted, scope.between(participants.get(0), participants.get(1)), planner);
      }
    }

    /*
     * A complete query is the terminal answer. Partial and empty queries must continue to the
     * resolver, which will retain the covered part as a reference and resolve only the remainder.
     * Doing this before register() also prevents its semantic identity checks from hiding partial
     * quality coverage.
     */
    if (submitted.getObservable() != null && scope instanceof ServiceContextScope execution
        && (submitted.getObservable().getValueExpression() != null || execution.isValueMemberRequest()))
      ValueResultCache.prepare(execution);
    var memberBearer = planner == null && submitted.getId() <= 0
        ? DistributedQualityBinding.collectiveBearer(submitted.getObservable(), scope) : null;
    var existing = planner instanceof DataflowReplay.Recorded ? null : queryForSubmission(submitted, scope);
    if (existing != null && !existing.isEmpty()) {
      var requested =
          submitted.getGeometry() == null && scope.getContextObservation() != null
              ? scope.getContextObservation().getGeometry()
              : submitted.getGeometry();
      if (requested != null) {
        var existingCoverage =
            org.integratedmodelling.klab.runtime.ObserverReuseSupport.coverage(existing, requested);
        if (existingCoverage != null && existingCoverage.isComplete()) {
          if (submitted.getObservable().is(SemanticType.QUALITY)
              || submitted.getObservable().is(SemanticType.PROCESS))
            org.integratedmodelling.klab.runtime.storage.StorageReads.validateSpatialReuse(
                existing, requested, scope);
          return CompletableFuture.completedFuture(
              submissionOutcome("runtime.existingCoverage", submitted, scope, existing, null));
        }
      }
    }

    var observation = register(submitted, scope);
    if (scope instanceof ServiceContextScope execution && execution.isValueMemberRequest()
        && observation == submitted && observation.getId() < 0 && !observation.isEmpty()) {
      observation.getMetadata().put(
          org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan.INPUT_REQUEST, true);
    }

    /*
     * register() may return an existing member of the cohort. During collective contextualization
     * that member can still have a negative, transaction-local ID, so ID positivity alone is not a
     * sufficient indication that submission is already complete.
     */
    if (observation != submitted || observation.getId() > 0 || observation.isEmpty()) {
      return CompletableFuture.completedFuture(
          submissionOutcome("runtime.registerTerminal", submitted, scope, observation, null));
    }

    if (scope instanceof ServiceContextScope serviceContextScope) {

      /*
       * Check for pre-existing observations, either from the KG or transaction, or instances from a
       * definition in the same scope. Only checked if we're not submitting the children of
       * an instantiator, which must be submitted no matter what.
       */
      var instantiating =
          scope.getContextObservation() != null
              && scope.getContextObservation().getObservable().getSemantics().isCollective();

      if (instantiating) {
        /**
         * TODO we must check the existing cohorts and build the observation that queries the
         * objects in the requested geometry. Any missing coverage will become the next
         * observation's geometry. For the existing ones, we must resolve any non-identifying
         * predicates as well.
         */
      }

      if (observation.getObservable().is(SemanticType.QUALITY)
          && (memberBearer == null || observation.getGeometry() == null)
          && scope.getContextObservation() == null) {
        return CompletableFuture.completedFuture(
            submissionOutcome(
                "runtime.qualityWithoutContext",
                submitted,
                scope,
                Observation.empty(
                    Notification.error("Cannot observe a quality without a context observation")),
                null));
      }

      /* Dependents are the only situation when we accept an observation w/o geometry */
      if (observation.getGeometry() == null
          && observation instanceof ObservationImpl observation1) {
        if (observation.getObservable().is(SemanticType.QUALITY)
            && scope.getContextObservation() != null) {
          observation1.setGeometry(scope.getContextObservation().getGeometry());
        } else if (observation.getObservable().is(SemanticType.COUNTABLE)
            && (observation.getObservable().getSemantics().isCollective()
                || observation.getObservable().is(SemanticType.RELATIONSHIP))
            && scope.getObserver() != null) {
          // FIXME no - this should run a query over the cohort and if needed, resolve the
          //  unaddressed coverage. If the observation has id == 0, it is a query and it can
          //  use the overall covered geometry of the cohort if the geometry is not there.
          observation1.setGeometry(
              scope.getObserver().geometry(Observation.GeometryRelationship.PERCEIVES));
        }
      }

      alignObservation(observation, scope);

      // sanitize whatever geometry we have before any use is made of it. TODO add a flag or
      // something to
      //  avoid doing this when not necessary.
      if (observation instanceof ObservationImpl observation1) {
        var geometry = observation.getGeometry();
        if (geometry != null) {
          geometry = GeometryRepository.INSTANCE.sanitize(geometry);
          observation1.setGeometry(geometry);
        }
      }

      /* adjourn contextualization data with our service coordinates */
      ObservationImpl.ContextualizationDataImpl contextualizationData =
          observation.getContextualizationData()
                  instanceof ObservationImpl.ContextualizationDataImpl cd
              ? cd
              : new ObservationImpl.ContextualizationDataImpl();

      /*
       * Due diligence to verify that the adapter is there and available.
       */
      Observation.ContextualizationData predefinedContextualization;
      if (observation.getContextualizationData() != null) {

        // first check if we have the adapter locally
        if (getComponentRegistry()
                .getAdapter(
                    observation.getContextualizationData().getAdapterId(),
                    Version.ANY_VERSION, // TODO this should probably be deprecated in favor of
                    // urn@version
                    scope)
            == null) {

          var requirements =
              scope
                  .getService(ResourcesService.class)
                  .resolve(
                      contextualizationData.getAdapterId(),
                      KlabAsset.KnowledgeClass.COMPONENT,
                      scope);
          if (requirements == null || requirements.isEmpty()) {
            return CompletableFuture.completedFuture(
                submissionOutcome(
                    "runtime.adapterInvisible",
                    submitted,
                    scope,
                    Observation.empty(
                        Notification.error(
                            "Adapter '"
                                + contextualizationData.getAdapterId()
                                + "' referenced in submission is not visible to the digital twin runtime")),
                    null));
          }
          if (!ingestResources(
              requirements,
              scope,
              settings.get(Setting.LOAD_REMOTE_RUNTIME_COMPONENTS, Boolean.class))) {
            return CompletableFuture.completedFuture(
                submissionOutcome(
                    "runtime.adapterInaccessible",
                    submitted,
                    scope,
                    Observation.empty(
                        Notification.error(
                            "Adapter '"
                                + contextualizationData.getAdapterId()
                                + "' referenced in submission is not accessible to the digital twin runtime")),
                    null));
          }

          if (settings.get(Setting.LOAD_REMOTE_RUNTIME_COMPONENTS, Boolean.class)) {
            var adapter =
                getComponentRegistry()
                    .getAdapter(contextualizationData.getAdapterId(), Version.ANY_VERSION, scope);
            if (adapter == null || !adapter.isEmbeddable()) {
              return CompletableFuture.completedFuture(
                  submissionOutcome(
                      "runtime.adapterNotEmbeddable",
                      submitted,
                      scope,
                      Observation.empty(
                          Notification.error(
                              "Adapter '"
                                  + contextualizationData.getAdapterId()
                                  + "' referenced in submission is unavailable or not embeddable into to the digital twin runtime")),
                      null));
            }
          }
        }

        // we have the adapter, no need to call the resolver but we must embed the call into
        // the resolution step. Only direct submissions are supported with this method.
        predefinedContextualization = contextualizationData;
      } else {
        predefinedContextualization = null;
      }

      contextualizationData.setServiceId(serviceId());
      contextualizationData.setServiceUrl(getUrl());
      if (observation.getContextualizationData() == null
          && observation instanceof ObservationImpl observationImpl) {
        observationImpl.setContextualizationData(contextualizationData);
      }

      var isRoot = serviceContextScope.getActivity() == null;
      var agent =
          serviceContextScope.getConstraint(ResolutionConstraint.Type.Provenance, Agent.class);
      var storedAgent =
          serviceContextScope.getConsequenceCause() != null
              ? scope.getDigitalTwin().getKnowledgeGraph().klab()
              : agent == null
                  ? null
                  : serviceContextScope
                      .getDigitalTwin()
                      .getKnowledgeGraph()
                      .requireAgent(agent.getName());

      var submission =
          Activity.of(
              serviceContextScope.getConsequenceCause() == null
                  ? Activity.Type.SUBMISSION
                  : Activity.Type.CONSEQUENCE_SUBMISSION,
              this,
              observation,
              scope,
              serviceContextScope.getActivity(),
              observation + " submitted");
      if (isRoot && scope.getConfiguration() instanceof ConfigurationImpl implementation
          && implementation.deploymentSource() != null
          && implementation.deploymentSource().pending()
          && observation.getMetadata().get(ProjectTwinDeployments.DEPLOYMENT_ID) instanceof String id
          && observation.getMetadata().get(ProjectTwinDeployments.STEP_ID) instanceof String step) {
        submission.getMetadata().put(ProjectTwinDeployments.DEPLOYMENT_ID, id);
        submission.getMetadata().put(ProjectTwinDeployments.STEP_ID, step);
      }
      org.integratedmodelling.common.runtime.ObserverProvenance.recordSelection(
          submission, scope.getObserver());

      boolean selectionTarget =
          CollectiveSelectionExecution.candidate(observation, serviceContextScope);
      boolean dependentTarget =
          observation.getObservable().is(SemanticType.QUALITY)
              || observation.getObservable().is(SemanticType.PROCESS)
              || selectionTarget;
      // A dependent may resolve to existing knowledge after specific-model attempts. Do not
      // stage a new target until that distinction is known (children share the atomic graph).
      var submissionScope =
          serviceContextScope.executing(
              submission, isRoot ? storedAgent : null, dependentTarget ? null : observation);
      if (serviceContextScope.getConsequenceSubmissionAdmission() != null) {
        try {
          serviceContextScope
              .getConsequenceSubmissionAdmission()
              .bind(submissionScope.getCurrentTransaction(), submissionScope);
        } catch (RuntimeException invalidSource) {
          submissionScope.fail(invalidSource);
          return CompletableFuture.completedFuture(
              submissionOutcome(
                  "runtime.consequenceAdmissionFailed",
                  submitted,
                  scope,
                  Observation.empty(Notification.error(invalidSource.getMessage(), invalidSource)),
                  invalidSource));
        }
      }
      org.integratedmodelling.klab.runtime.ObserverSemanticUse.start(submissionScope);
      var resolver = planner == null ? scope.getService(Resolver.class) : null;
      var resolution =
          Activity.of(
              "Resolution of " + observation,
              Activity.Type.RESOLUTION,
              this,
              submission,
              "Resolution of " + observation,
              submissionScope);

      var cohortSemantics =
          observation.getObservable().getSemantics().isCollective()
              ? observation.getObservable().getSemantics().singular()
              : observation.getObservable();
      var cohort = getCohortFor(cohortSemantics, submissionScope, true);

      Runnable stageNewObservation =
          () -> {
            var transaction = submissionScope.getCurrentTransaction();
            var collective = observation.getObservable().getSemantics().isCollective();
            if (cohort == null || collective || scope.getContextObservation() != null) {
              transaction.link(
                  submissionParent(scope), observation, GraphModel.Relationship.HAS_CHILD);
            }

            if (cohort != null && collective) {
              transaction.link(observation, cohort, GraphModel.Relationship.CONTRIBUTED_TO);
              /* include the observation's geometry in the cohort's, flagging any changes. We don't do this
              with individually created instances as those are not "observed"  in the proper sense and their
              inclusion will be delegated to the identification strategy.
               */
              transaction.checkCohortGeometry(cohort, observation.getGeometry());
            }

            if (cohort != null
                && !collective
                && observation.getObservable().is(SemanticType.COUNTABLE)) {
              transaction.link(cohort, observation, GraphModel.Relationship.HAS_MEMBER);
            }

            if (ConnectionSupport.isIndividual(observation)) {
              ConnectionSupport.link(observation, submissionScope);
            }

            submissionScope
                .getCurrentTransaction()
                .link(submission, observation, GraphModel.Relationship.CREATED);

            if (dependentTarget
                && isRoot
                && transaction instanceof DigitalTwinImpl.TransactionImpl nativeTransaction)
              nativeTransaction.setTarget(observation);
          };
      if (!dependentTarget) stageNewObservation.run();

      if (scope.getContextObservation() != null) {
        submissionScope
            .getCurrentTransaction()
            .link(submission, scope.getContextObservation(), GraphModel.Relationship.HAS_CONTEXT);
      }

      if (scope.getObserver() != null) {
        submissionScope
            .getCurrentTransaction()
            .link(submission, scope.getObserver(), GraphModel.Relationship.HAS_OBSERVER);
      }

      // keep the k.LAB ownership for the resolution only if we're the root action.
      // FIXME the observer should take care of this but for now the k.LAB actor isn't considered
      var resolutionBase =
          submissionScope.executing(
              resolution,
              isRoot ? scope.getDigitalTwin().getKnowledgeGraph().klab() : null,
              observation);
      // Selection binds discovery and its family operations to the submitted native focus.
      // Its virtual result must not silently turn into an unrestricted root cohort query.
      var resolutionScope =
          selectionTarget ? resolutionBase : resolutionBase.contextualizeFor(observation);

      /*
       * Save the resolution constraints in the metadata for debugging and provenance. This includes
       * scenarios, project and namespace.
       */
      resolution
          .getMetadata()
          .put("constraints", Utils.Json.asString(resolutionScope.getResolutionConstraints()));
      if (planner instanceof DataflowReplay.Recorded) {
        resolution.setDescription("Replay of " + observation);
      } else if (planner != null) {
        resolution.getMetadata().put("instantiationResolution", planner.mode().name());
        resolution.setDescription((planner.mode() == org.integratedmodelling.klab.api.knowledge.InstantiationResolution.Mode.NONE
            ? "Acknowledgment of " : planner instanceof InstantiatedPredicates
            ? "Resolution of source-qualified " : "Binding shared explanation for ") + observation);
      }

      // Remote generation/source checks run outside native transaction commit locks. Local
      // exact member/result read-set guards remain on that commit transaction.
      long preparedAt = System.nanoTime();
      if (preparedAt - preparationStarted >= java.util.concurrent.TimeUnit.SECONDS.toNanos(1))
        org.integratedmodelling.common.logging.Logging.INSTANCE.info(
            "Submission preparation timing for " + observation.getObservable().getUrn()
                + ": total=" + (preparedAt - preparationStarted) / 1_000_000 + "ms");
      var classifierValidationChecks = new java.util.concurrent.CopyOnWriteArrayList<Runnable>();
      var selectionFinalizers = new java.util.concurrent.CopyOnWriteArrayList<Runnable>();
      return (predefinedContextualization != null
              ? createPredefinedDataflow(predefinedContextualization, observation, scope)
              : planner != null ? planner.plan(observation, resolutionScope)
              : resolver
                  /* resolve asynchronously. If there are contextualization data the resolver will compile them in. */
                  .resolve(observation, resolutionScope))
          .exceptionally(
              t -> {
                submissionOutcome("runtime.resolverException", submitted, scope, null, t);
                resolutionScope.fail(t);
                var ret = Dataflow.empty();
                ret.getNotifications().add(Notification.error(t.getMessage(), t));
                return ret;
              })
          .thenCompose(
              dataflow ->
                  SelectedModelClassifierContinuation.resume(
                      this,
                      dataflow,
                      resolutionScope,
                      classifierValidationChecks,
                      selectionFinalizers))
          /* then compile the dataflow */
          .thenApply(
              dataflow -> {
                checkSubmissionCancellation(resolutionScope);
                classifierValidationChecks.forEach(Runnable::run);
                resolution
                    .getMetadata()
                    .put("resolutionOutcome", dataflow.getResolutionOutcome().name());
                observation.getNotifications().addAll(dataflow.getNotifications());
                if (observation instanceof ObservationImpl observationImpl
                    && dataflow instanceof DataflowImpl dataflowImpl) {
                  observationImpl.setResolvedCoverage(dataflowImpl.getResolvedCoverage());
                }
                var rejectionOrigin =
                    dataflow.isEmpty() ? "runtime.emptyDataflow" : "runtime.compileFailed";
                if (!dataflow.isEmpty()) {
                  if (memberBearer != null && dataflow.getMetadata().get(DistributedQualityBinding.DATA_KEY)
                      instanceof String encoded) {
                    if (dataflow.getCollectiveSelection() != null || !dataflow.getComputation().isEmpty())
                      throw new IllegalStateException("Member result cannot also publish a parent");
                    var plan = org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
                        encoded, DistributedQualityPlan.class);
                    var view = executeMemberResult(plan, memberBearer, observation, resolutionScope);
                    selectionFinalizers.forEach(Runnable::run);
                    classifierValidationChecks.forEach(Runnable::run);
                    checkSubmissionCancellation(resolutionScope);
                    if (resolutionScope.commit() < 0)
                      throw new IllegalStateException("Member result transaction failed");
                    return new SubmissionResolution(view, true);
                  }
                  if (dataflow.getCollectiveSelection() != null) {
                    var selected =
                        CollectiveSelectionExecution.execute(
                            this,
                            dataflow,
                            observation,
                            resolutionScope,
                            classifierValidationChecks);
                    selectionFinalizers.forEach(Runnable::run);
                    classifierValidationChecks.forEach(Runnable::run);
                    if (resolutionScope.commit() < 0)
                      throw new IllegalStateException("Selection resolution transaction failed");
                    return new SubmissionResolution(selected, true);
                  }
                  var reused =
                      dependentTarget
                          ? referenceResult(dataflow, observation, resolutionScope)
                          : null;
                  if (reused != null) {
                    rejectionOrigin = "runtime.referenceResolutionCommitFailed";
                    // A receipt, not CREATED: no new target or executor enters the shared graph.
                    resolution.getMetadata().put("reusedObservationId", reused.getId());
                    resolution.getMetadata().put("reusedObservationUrn", reused.getUrn());
                    if (resolutionScope.commit() >= 0)
                      return new SubmissionResolution(reused, true);
                  } else {
                    if (dependentTarget) stageNewObservation.run();
                    if (compile(observation, dataflow, resolutionScope)) {
                      rejectionOrigin = "runtime.resolutionCommitFailed";
                      checkSubmissionCancellation(resolutionScope);
                      attachResolutionDiagnostics(dataflow, resolution);
                      if (resolutionScope.commit() >= 0) {
                        if (predefinedContextualization != null) {
                          publishContextualization(observation, resolutionScope);
                        }
                        return new SubmissionResolution(observation, false);
                      }
                    }
                  }
                }
                submissionOutcome("runtime.resolutionDetails", submitted, scope, observation, null);
                resolutionScope.fail();
                var failed = Observation.empty(Notification.error(
                    "Resolution of " + observation.getObservable().getUrn() + " failed: empty dataflow"));
                // Preserve the nested operator path and the supplier that failed its proof.
                if (observation.getObservable().getValueExpression() != null)
                  failed.getNotifications().addAll(dataflow.getNotifications());
                return new SubmissionResolution(
                    submissionOutcome(
                        rejectionOrigin,
                        submitted,
                        scope,
                        org.integratedmodelling.common.runtime.ResolutionOutcomeReceipt.terminal(
                            failed,
                            dataflow.isEmpty()
                                ? dataflow.getResolutionOutcome()
                                : Dataflow.ResolutionOutcome.FAILED),
                        null),
                    false);
              })
          /* then submit the observation to the scheduler, which will trigger contextualization */
          .thenApply(
              outcome -> {
                var o = outcome.observation();
                if (outcome.reused()) {
                  checkSubmissionCancellation(submissionScope);
                  classifierValidationChecks.forEach(Runnable::run);
                  submission.getMetadata().put("reusedObservationId", o.getId());
                  submission.getMetadata().put("reusedObservationUrn", o.getUrn());
                  if (submissionScope.commit() < 0)
                    return submissionOutcome(
                        "runtime.referenceCommitFailed",
                        submitted,
                        scope,
                        Observation.empty(Notification.error("Reference submission commit failed")),
                        null);
                  var dispatchFailure = temporalDispatchFailure(o, submissionScope);
                  return dispatchFailure == null
                      ? submissionOutcome("runtime.referenceCompleted", submitted, scope, o, null)
                      : submissionOutcome(
                          "runtime.temporalDispatchFailed", submitted, scope, dispatchFailure, null);
                }

                // FIXME this comes from the original submission while the executors and storage
                //  have been registered with the observations in the actuators. These are only
                //  correct if the observations have been created at compilation.

                if (!o.isEmpty()) {
                  checkSubmissionCancellation(submissionScope);
                  submissionScope.getCurrentTransaction().registerExecutors();
                  if (!submissionScope.contextualize(o)) {
                    submission.setName("SUB FAIL");
                    submissionScope.fail();
                    var failed =
                        Observation.empty(
                            Notification.error(
                                "Contextualization of " + o.getObservable().getUrn() + " failed"));
                    failed.getNotifications().addAll(o.getNotifications());
                    return submissionOutcome(
                        "runtime.contextualizationFailed", submitted, scope, failed, null);
                  }

                  // TODO add more info about the contextualization to the action's metadata
                  checkSubmissionCancellation(submissionScope);
                  classifierValidationChecks.forEach(Runnable::run);
                  if (planner instanceof InstantiatedPredicates source) {
                    source.afterContextualization(o, submissionScope, this);
                    checkSubmissionCancellation(submissionScope);
                  }
                  submission.setName("SUB OK");
                  var commitId = submissionScope.commit();
                  if (commitId < 0) {
                    var failed =
                        Observation.empty(
                            Notification.error(
                                "Commit of " + o.getObservable().getUrn() + " failed"));
                    failed.getNotifications().addAll(o.getNotifications());
                    return submissionOutcome(
                        "runtime.commitFailed", submitted, scope, failed, null);
                  }
                  if (commitId > 0) {
                    var dispatchFailure = temporalDispatchFailure(o, submissionScope);
                    if (dispatchFailure != null)
                      return submissionOutcome(
                          "runtime.temporalDispatchFailed", submitted, scope, dispatchFailure, null);

                    o.getMetadata().put(Metadata.IM_COMMIT_ID, commitId);
                    // Consequences use their dedicated commit message. Reporting them as user
                    // submission completions would make existing clients steal focus/reset trees.
                    if (submissionScope.getConsequenceCause() == null) {
                      submissionScope.send(
                          Message.MessageClass.DigitalTwin,
                          Message.MessageType.ObservationSubmissionFinished,
                          o);
                    }
                  }
                } else {
                  submission.setName("SUB FAIL");
                  submissionScope.fail();
                  o.getNotifications().add(Notification.error("Submission failed"));
                }
                return submissionOutcome("runtime.returned", submitted, scope, o, null);
              })
          .exceptionally(
              t -> {
                submissionScope.fail(t);
                return submissionOutcome(
                    "runtime.exception",
                    submitted,
                    scope,
                    Observation.empty(Notification.error(t.getMessage(), t)),
                    t);
              });
    }
    throw new KlabInternalErrorException(
        "RuntimeService::observe() called with unexpected scope implementation");
  }

  private record SubmissionResolution(Observation observation, boolean reused) {}

  private static Observation temporalDispatchFailure(
      Observation result, ServiceContextScope scope) {
    if (!(scope.getCurrentTransaction() instanceof DigitalTwinImpl.TransactionImpl transaction)
        || !transaction.hasTemporalDispatchFailure()) return null;
    var failed =
        Observation.empty(
            Notification.error(
                "Temporal contextualization of "
                    + result.getObservable().getUrn()
                    + " failed after commit. Retry from durable scheduler progress."));
    failed.getNotifications().addAll(result.getNotifications());
    return failed;
  }

  private Observation submissionOutcome(
      String origin,
      Observation request,
      ContextScope scope,
      Observation result,
      Throwable failure) {
    if (result != null
        && result.isEmpty()
        && !origin.equals("runtime.queryEmpty")
        && !origin.equals("runtime.preassignedOrEmpty")
        && org.integratedmodelling.common.runtime.ResolutionOutcomeReceipt.read(result).isEmpty())
      result =
          org.integratedmodelling.common.runtime.ResolutionOutcomeReceipt.terminal(
              result, Dataflow.ResolutionOutcome.FAILED);
    return org.integratedmodelling.common.runtime.SubmissionDiagnostics.result(
        origin, scope, request, result, null, failure);
  }

  /** Terminal reference answers bypass creation/storage/execution and retain the source ID. */
  private Observation referenceResult(
      Dataflow dataflow, Observation requested, ContextScope scope) {
    if (dataflow.getComputation().size() != 1
        || !(dataflow instanceof DataflowImpl resolved)
        || !Coverage.create(
                GeometryRepository.INSTANCE.scale(requested.getGeometry(), scope),
                resolved.getResolvedCoverage())
            .isComplete()) return null;
    var root = dataflow.getComputation().getFirst();
    if (root.getActuatorType() != Actuator.Type.REFERENCE
        || root.getId() <= 0
        || root.getObservation() == null
        || root.getObservation().getId() != root.getId()) return null;
    var existing =
        scope.getDigitalTwin().getKnowledgeGraph().getAsset(root.getId(), scope, Observation.class);
    if (existing == null
        || existing.isEmpty()
        || existing.getId() != root.getId()
        || !scope.getDigitalTwin().getKnowledgeGraph().isObservationCurrent(existing, scope)
        || existing.getParentId() != referenceParent(requested, scope)
        || !Objects.equals(
            existing.getObservable().asConcept().getUrn(),
            requested.getObservable().asConcept().getUrn())
        || org.integratedmodelling.klab.runtime.ObserverResolution.preference(
                existing.getObservable(), requested.getObservable(), scope)
            < 0)
      throw new IllegalStateException("Reference answer is no longer compatible or accessible");
    if (existing.getMetadata().containsKey(
            org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler
                .DistributedQualityDependencies.INPUTS)
        && !(scope instanceof ServiceContextScope local
            && scope.getDigitalTwin() instanceof org.integratedmodelling.klab.runtime.ValueResultReuse owner
            && owner.currentValue(requested, existing, local)))
      throw new IllegalStateException("Reference to a distributed quality requires fresh inputs");
    var actualCoverage =
        org.integratedmodelling.klab.runtime.ObserverReuseSupport.coverage(
            existing, requested.getGeometry());
    if (actualCoverage == null || !actualCoverage.isComplete())
      throw new IllegalStateException("Reference answer does not cover the requested support");
    var reasoner = scope.getService(Reasoner.class);
    var capabilities = reasoner == null ? null : reasoner.capabilities(scope);
    if (capabilities == null
        || reasoner.semanticDistance(
                existing.getObservable(),
                requested.getObservable(),
                null,
                capabilities.getKnowledgeRevision())
            < 0)
      throw new IllegalStateException(
          "Reference answer has no current compatible semantic receipt");
    org.integratedmodelling.klab.runtime.storage.StorageReads.validateSpatialReuse(
        existing, requested.getGeometry(), scope);
    return existing;
  }

  /** The same parent used when staging a new HAS_CHILD observation. */
  private static RuntimeAsset submissionParent(ContextScope scope) {
    var context = scope.getContextObservation();
    return context == null ? RuntimeAsset.CONTEXT_ASSET : context;
  }

  /** A reference is validated before dependent targets have acquired their stored parent ID. */
  private static long referenceParent(Observation requested, ContextScope scope) {
    var parent = submissionParent(scope);
    if (parent instanceof Observation context) {
      var id = context.getId();
      var accessible =
          id == Observation.UNASSIGNED_ID || id == Observation.QUERY_ID
              ? null
              : scope.getObservation(id);
      if (accessible == null
          || accessible.isEmpty()
          || accessible.getId() != id
          || !scope.getDigitalTwin().getKnowledgeGraph().isObservationCurrent(accessible, scope))
        throw new IllegalStateException("Reference answer is no longer compatible or accessible");
    }
    if (requested.getParentId() != Observation.UNASSIGNED_ID
        && requested.getParentId() != parent.getId())
      throw new IllegalStateException("Reference answer is no longer compatible or accessible");
    return parent.getId();
  }

  private SubmissionIdentity submissionIdentity(Observation observation, ContextScope scope) {
    var observable = observation.getObservable();
    if (observable == null
        || observable.getSemantics().isCollective()
        || !SemanticType.isEnumerableSubstantial(observable.getSemantics().getType())
        || observation.getUrn() == null) {
      return null;
    }
    var cohortSemantics =
        scope.getService(Reasoner.class).baseSubstantialType(observable.getSemantics(), scope);
    var selectedObserver = scope.getObserver();
    var observerMeaning =
        selectedObserver == null || selectedObserver.getObservable() == null
            ? null
            : selectedObserver.getObservable().getUrn();
    long observerRevision =
        selectedObserver == null || scope.getDigitalTwin() == null
            ? 0
            : scope.getDigitalTwin().getKnowledgeGraph().getSemanticRevision();
    var cycle = scope.getResolutionCycleBinding();
    return new SubmissionIdentity(
        scope.getId(),
        cycle == null ? null : cycle.cycleId(),
        cycle == null && Boolean.TRUE.equals(
            scope.getConstraint(ResolutionConstraint.Type.DisableConsequences, Boolean.class)),
        cohortSemantics.getUrn(),
        ObservationImpl.logicalUrn(observation.getUrn()),
        selectedObserver == null ? 0L : selectedObserver.getId(),
        observerMeaning,
        observerRevision,
        observable.getUrn());
  }

  private static void checkSubmissionCancellation(ContextScope scope) {
    if (scope.isInterrupted() || Thread.currentThread().isInterrupted()) {
      throw new java.util.concurrent.CancellationException("Observation submission cancelled");
    }
  }

  static <K, T> CompletableFuture<T> coalesce(
      ConcurrentMap<K, CompletableFuture<T>> inFlight,
      K key,
      Supplier<CompletableFuture<T>> operation) {
    var result = new CompletableFuture<T>();
    var existing = inFlight.putIfAbsent(key, result);
    if (existing != null) {
      return existing.copy();
    }
    try {
      operation
          .get()
          .whenComplete(
              (value, failure) -> {
                // Native work has finished. Retire the in-flight identity before synchronous
                // subscriber callbacks can submit another operation (possibly in a new cycle).
                inFlight.remove(key, result);
                if (failure == null) result.complete(value);
                else result.completeExceptionally(failure);
              });
    } catch (Throwable failure) {
      inFlight.remove(key, result);
      result.completeExceptionally(failure);
    }
    return result.copy();
  }

  /**
   * Resolve an ID-0 observation exclusively against knowledge already visible in the scope. Query
   * execution is deliberately kept outside the submission transaction: it creates no activities,
   * dataflows, observations, or scheduler work.
   */
  private Observation query(Observation query, ContextScope scope) {

    if (!(scope instanceof ServiceContextScope serviceScope)) {
      return Observation.empty(
          Notification.error("Observation queries require a service context scope"));
    }
    if (query.getObservable() == null) {
      return Observation.empty(Notification.error("Cannot query an observation without semantics"));
    }

    if (query.getObservable().is(SemanticType.QUALITY)) {
      var source = scope.getObservation(query);
      if (source == null || source.getId() <= 0)
        return Observation.empty(Notification.info("No committed quality matches the query"));
      var geometry = query.getGeometry() == null ? source.getGeometry() : query.getGeometry();
      var result = qualityQueryResult(source, query, geometry);
      var storage = scope.getDigitalTwin().getStorageManager().getStorage(source);
      var layout = storage.getNativeShardingStrategy();
      // Validate coverage and semantics immediately; selecting a later revision belongs to each
      // read.
      storage.plan(
          org.integratedmodelling.klab.runtime.storage.StorageReads.request(
              result, Scheduler.Event.initialization(), layout, List.of(), Storage.Scanner.class));
      return result;
    }
    var semantics = query.getObservable().getSemantics();
    if (SemanticType.isEnumerableSubstantial(semantics.getType()) && semantics.isCollective()) {
      var selectionAdmission =
          query
              .getMetadata()
              .get(org.integratedmodelling.klab.api.knowledge.CollectiveSelectionBinding.DATA_KEY);
      if (selectionAdmission != null) {
        var binding =
            Utils.Json.parseObject(
                selectionAdmission.toString(),
                org.integratedmodelling.klab.api.knowledge.CollectiveSelectionBinding.class);
        var selectedTarget =
            scope.getService(Reasoner.class).resolveObservable(binding.requested());
        binding.require(scope, selectedTarget, Geometry.create(binding.support()));
        if (!Objects.equals(binding.nativeMembers(), query.getObservable().getUrn()))
          throw new IllegalArgumentException("Selection native query differs from its admission");
        return queryCollective(query, serviceScope, null, null, binding);
      }
      if (query
              .getMetadata()
              .get(org.integratedmodelling.klab.api.knowledge.CollectiveSelectionView.DATA_KEY)
          != null) return CollectiveSelectionExecution.query(this, query, serviceScope);
      var encoded =
          query
              .getMetadata()
              .get(org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding.DATA_KEY);
      if (encoded != null) {
        var reduction =
            org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
                encoded.toString(),
                org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding.class);
        var target =
            scope
                .getService(Reasoner.class)
                .resolveObservable(reduction.context().childObservable());
        reduction.require(scope, target, query.getGeometry());
        if (!java.util.Objects.equals(reduction.operand(), query.getObservable().getUrn()))
          throw new IllegalStateException(
              "Collective query operand differs from reduction binding");
        return queryCollective(query, serviceScope, reduction);
      }
      var direct = queryCollective(query, serviceScope);
      if (!direct.isEmpty() && direct.getResolvedCoverage() >= 1.0 - 1.0e-9) return direct;
      var selected = CollectiveSelectionExecution.query(this, query, serviceScope);
      return selected.isEmpty() ? direct : selected;
    }

    return Observation.empty(
        Notification.error(
            "Observation queries are only supported for qualities and collective subjects, agents, events, and relationships"));
  }

  Observation executeMemberResult(DistributedQualityPlan plan, Concept bearer, Observation observation,
      ServiceContextScope scope) {
    if (!plan.binding().members().equals(bearer.getUrn()))
      throw new IllegalStateException("Member continuation differs from requested bearer");
    var generation = DistributedMemberQualityCollection.Generation.capture(scope);
    plan.require(observation, scope, generation.reasonerId(), generation.knowledgeRevision(),
        generation.semanticFingerprint(), generation.semanticSessionId());
    var task = resolveDistributedQualities(plan.binding(), observation.getGeometry(), scope);
    try {
      while (true) {
        checkSubmissionCancellation(scope);
        try {
          var results = task.get(250, java.util.concurrent.TimeUnit.MILLISECONDS);
          MemberQualityResolution.requireForConsumption(results, scope);
          return DistributedQualityView.create(observation, results, scope);
        } catch (java.util.concurrent.TimeoutException waiting) {
          // Check for cancellation while native children execute.
        }
      }
    } catch (Exception failure) {
      task.cancel(true);
      if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
      throw new IllegalStateException("Cannot resolve native member measurements", failure);
    }
  }

  private Observation queryForSubmission(Observation submitted, ContextScope scope) {
    var observable = submitted.getObservable();
    if (observable == null) {
      return null;
    }
    if (observable.is(SemanticType.QUALITY)) {
      var existing = scope.getContextObservation() == null ? null : scope.getObservation(submitted);
      return existing != null
              && existing.getId() > 0
              && !org.integratedmodelling.klab.runtime.ObserverResolution.deferred(
                  existing, observable, scope)
          ? existing
          : null;
    }
    if (!(SemanticType.isEnumerableSubstantial(observable.getSemantics().getType())
        && observable.getSemantics().isCollective())) {
      return null;
    }
    var builder = new Observation.NaiveBuilder(observable, scope);
    builder.geometry(submitted.getGeometry()).query();
    return query(builder.make(), scope);
  }

  /** Enumerate the completed member binding, including transaction-local instantiations. */
  @Override
  public List<Observation> getMembers(Observation collective, ContextScope scope) {
    if (scope instanceof ServiceContextScope projected && projected.isProjected()) {
      if (collective == null || collective.getId() < 1) throw ProjectionGraph.readOnly();
      return scope.getDigitalTwin().getKnowledgeGraph().query(Observation.class,scope)
          .source(collective).along(GraphModel.Relationship.HAS_MEMBER).run(scope);
    }
    if (collective == null || collective.isEmpty() || collective.getObservable() == null
        || collective.getObservable().getSemantics() == null) {
      throw new IllegalArgumentException(
          "Member enumeration requires a non-empty observation with semantics"
              + (collective == null ? "" : ": " + collective.getNotifications()));
    }
    if (!collective.getObservable().getSemantics().isCollective()) return List.of(collective);
    if (!(scope instanceof ServiceContextScope serviceScope))
      throw new IllegalArgumentException("Member enumeration requires a runtime context");
    if (collective
            .getMetadata()
            .get(org.integratedmodelling.klab.api.knowledge.CollectiveSelectionView.DATA_KEY)
        != null) {
      var checked = CollectiveSelectionExecution.query(this, collective, serviceScope);
      if (checked.isEmpty())
        throw new IllegalStateException("Selection view no longer has complete native support");
      var proof =
          Utils.Json.parseObject(
              checked
                  .getMetadata()
                  .get(org.integratedmodelling.klab.api.knowledge.CollectiveSelectionView.DATA_KEY)
                  .toString(),
              org.integratedmodelling.klab.api.knowledge.CollectiveSelectionView.class);
      return proof.selectedIds().stream()
          .map(
              id -> {
                var member =
                    serviceScope.getCurrentTransaction() == null
                        ? serviceScope.getObservation(id)
                        : serviceScope
                            .getCurrentTransaction()
                            .readObservation(serviceScope.getObservation(id));
                if (member == null || member.isEmpty())
                  throw new IllegalStateException("Selection member unavailable");
                return member;
              })
          .toList();
    }
    var semantics = collective.getObservable().getSemantics().singular();
    var reasoner = scope.getService(Reasoner.class);
    return classificationMembers(collective, collective.getGeometry(), serviceScope).stream()
        .filter(
            member ->
                member.getObservable().getSemantics().equals(semantics)
                    || reasoner.is(member.getObservable(), semantics))
        .toList();
  }

  @Override
  public CompletableFuture<MemberQualityCollection> resolveMemberQualities(
      MemberQualityRequest request, ContextScope scope) {
    return resolveMemberQualities(request, scope, null);
  }

  CompletableFuture<MemberQualityCollection> resolveMemberQualities(
      MemberQualityRequest request, ContextScope scope,
      org.integratedmodelling.klab.runtime.language.MemberPresence selection) {
    return resolveMemberQualities(request, scope, selection, null);
  }

  CompletableFuture<MemberQualityCollection> resolveDistributedQualities(
      MemberQualityRequest request, ContextScope scope, boolean intersecting) {
    try {
      request.validate();
      var binding = new DistributedQualityBinding(request.members(), request.quality(), intersecting);
      return resolveDistributedQualities(binding, request.container().requireMemberContext(scope).getGeometry(),
          scope, request);
    } catch (RuntimeException failure) {
      return CompletableFuture.failedFuture(failure);
    }
  }

  CompletableFuture<MemberQualityCollection> resolveDistributedQualities(
      DistributedQualityBinding binding, Geometry support, ContextScope scope) {
    return resolveDistributedQualities(binding, support, scope, null);
  }

  private CompletableFuture<MemberQualityCollection> resolveDistributedQualities(
      DistributedQualityBinding binding, Geometry support, ContextScope scope,
      MemberQualityRequest request) {
    try {
      if (!(scope instanceof ServiceContextScope local) || support == null || support.isEmpty())
        throw new IllegalArgumentException("Distributed qualities require a runtime support");
      var invocation = new DistributedMemberQualityCollection(binding, support, local, request);
      // The independent submit path needs durable child identities. Keep the semantic cycle,
      // cancellation and the recursion path while detaching the pending output transaction.
      var effective = local.forMemberSelection("quality|" + binding + "|"
          + (local.getContextObservation() == null ? 0 : local.getContextObservation().getId())
          + "|" + Geometry.forTransport(support).encode());
      return resolveMemberQualities(invocation.getRequest(), effective, null, invocation);
    } catch (RuntimeException failure) {
      return CompletableFuture.failedFuture(failure);
    }
  }

  private CompletableFuture<MemberQualityCollection> resolveMemberQualities(
      MemberQualityRequest request, ContextScope scope,
      org.integratedmodelling.klab.runtime.language.MemberPresence selection,
      DistributedMemberQualityCollection distribution) {
    var task = new MemberQualityTask<MemberQualityCollection>();
    try {
      var admitted = distribution != null ? MemberQualityResolution.distributed(distribution, scope)
          : selection == null ? MemberQualityResolution.preflight(request, scope)
              : MemberQualityResolution.requireSelection(request, selection, scope);
      if (!(scope instanceof ServiceContextScope serviceScope))
        throw new IllegalArgumentException(
            "Member qualities require an authorized runtime context");
      var members = admitted.members();
      if (members == null || !members.getSemantics().isCollective())
        throw new IllegalArgumentException("Member discovery requires collective semantics");
      var discoveryBuilder = new Observation.NaiveBuilder(members, scope);
      var support = distribution == null ? scope.getContextObservation().getGeometry() : distribution.support();
      discoveryBuilder.geometry(support);
      var discovery = discoveryBuilder.make();
      // Independent discovery may execute at the cohort root. The invocation and its witness
      // remain the caller's container, rather than being replaced by that execution scope.
      var effective = scope;
      // Ordinary submit retains discovery-model precedence and actual execution provenance.
      var discoveryTask = submit(discovery, effective);
      task.active(discoveryTask);
      discoveryTask.whenComplete(
          (resolved, error) -> {
            if (task.isDone()) return;
            if (error != null) {
              task.completeExceptionally(error);
              return;
            }
            try {
              task.requireActive();
              if (resolved == null || resolved.isEmpty())
                throw new IllegalStateException("Member discovery failed");
              MemberQualityResolution.resolve(
                  this,
                  request,
                  effective,
                  (observable, view) -> {
                    // A qualified selection is a virtual result. Its producer is the native
                    // collective, so a new query under the qualified URN loses its members.
                    // getMembers revalidates the original receipt before it yields any ID.
                    if (resolved.getMetadata().get(CollectiveSelectionView.DATA_KEY) != null)
                      return resolved;
                    var queryBuilder = new Observation.NaiveBuilder(observable, effective);
                    queryBuilder.geometry(support);
                    queryBuilder.query();
                    var query = queryBuilder.make();
                    return queryCollective(query, (ServiceContextScope) effective, null, view);
                  },
                  task, admitted, distribution);
            } catch (Exception failure) {
              task.completeExceptionally(failure);
            }
          });
    } catch (Exception failure) {
      task.completeExceptionally(failure);
    }
    return task;
  }

  @Override
  public boolean supportsMemberQualityInput(ServiceCall call, String port, ContextScope scope) {
    if (scope == null || scope.isInterrupted() || scope.getContextObservation() == null)
      return false;
    return MemberQualityConsumerSupport.supports(getComponentRegistry(), call, port);
  }

  @Override
  public org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityConsumerInspection
      inspectMemberQualityInputs(ServiceCall call, Scope scope) {
    if (scope == null || scope.isInterrupted() || call == null)
      return org.integratedmodelling.klab.api.services.runtime.objects
          .MemberQualityConsumerInspection.unavailable();
    // Core functors use their existing fixed Observation/scalar IR and have no collection-input
    // ABI.
    if (org.integratedmodelling.klab.api.services.RuntimeService.CoreFunctor.classify(call) != null)
      return org.integratedmodelling.klab.api.services.runtime.objects
          .MemberQualityConsumerInspection.known(java.util.Set.of());
    return MemberQualityConsumerSupport.inspect(getComponentRegistry(), call);
  }

  /** Enumerate the completed member binding, including transaction-local instantiations. */
  /**
   * Bounded explicit prerequisite entry point; does not admit or bind generic parent-model fanout.
   */
  public java.util.concurrent.CompletionStage<ClassifierDependencyContinuation.Outcome>
      resolveClassifiedDependencies(
          org.integratedmodelling.klab.api.lang.kim.DependencyExpansion.Prepared prepared,
          Map<
                  org.integratedmodelling.klab.api.lang.kim.DependencyExpansion.RequestIdentity,
                  ClassifierDependencyContinuation.Prerequisite>
              prerequisites,
          Geometry support,
          org.integratedmodelling.klab.api.digitaltwin.Scheduler.Event event,
          ServiceContextScope scope) {
    return ClassifierDependencyContinuation.resolve(
        this, prepared, prerequisites, support, event, scope);
  }

  /** Satisfaction requires affirmative discovery and a read set stable through root commit. */
  void captureSelectionBaseline(
      org.integratedmodelling.klab.api.knowledge.Observable nativeMembers,
      ServiceContextScope scope) {
    if (!(scope.getCurrentTransaction() instanceof DigitalTwinImpl.TransactionImpl transaction))
      throw new IllegalStateException("Selection baseline requires a native attempt");
    var cohort = getCohortFor(nativeMembers.getSemantics().singular(), scope, false);
    if (cohort == null
        || cohort.getId() <= 0
        || transaction.hasClassificationBaseline(cohort.getId())) return;
    var graph = scope.getDigitalTwin().getKnowledgeGraph();
    KnowledgeGraph.ClassificationReadSet read;
    try (var capture = graph.createTransaction(scope)) {
      read = capture.captureClassificationMembers(cohort.getId());
    } catch (java.io.IOException failure) {
      throw new IllegalStateException("Cannot capture selection baseline", failure);
    }
    if (!Objects.equals(read.cohortObservable(), cohort.getObservable().getUrn()))
      throw new IllegalStateException("Selection cohort changed during baseline capture");
    var members = new ArrayList<Observation>();
    for (var snapshot : read.members()) {
      var member = graph.materializeClassificationMember(snapshot, scope);
      if (member == null
          || member.getId() != snapshot.id()
          || !Objects.equals(member.getObservable().getUrn(), snapshot.observable())
          || !Objects.equals(
              GeometryRepository.INSTANCE.sanitize(member.getGeometry()).encode(),
              GeometryRepository.INSTANCE.sanitize(Geometry.create(snapshot.geometry())).encode()))
        throw new IllegalStateException("Selection baseline materialization changed");
      members.add(member);
    }
    transaction.guardClassificationBaseline(read, members);
  }

  List<Observation> classificationMembersForCheck(
      Observation producer, Geometry requested, ServiceContextScope scope) {
    if (!(scope.getCurrentTransaction() instanceof DigitalTwinImpl.TransactionImpl transaction))
      throw new IllegalStateException("Classification satisfaction requires a live local attempt");
    // Direct operation dependencies can classify a different cohort from their enclosing
    // selection. Pin its native payload before even completion/source inspection, including no-op
    // checks.
    captureSelectionBaseline(producer.getObservable(), scope);
    // Reuse the read-only query's completion/provenance rules, including completed empty cohorts.
    var request =
        new Observation.NaiveBuilder(producer.getObservable(), scope)
            .geometry(requested)
            .query()
            .build();
    var cohort = getCohortFor(producer.getObservable().getSemantics().singular(), scope, false);
    if (cohort == null) throw new IllegalStateException("Completed producer has no cohort");
    // Bracket completion proof and member capture with actual contributor snapshots.
    var sources = new LinkedHashMap<Long, Observation>();
    var sourceStates =
        new LinkedHashMap<Long, DigitalTwinImpl.TransactionImpl.ClassificationOverlay>();
    for (var contribution : findCollectiveContributors(request, cohort, scope, null, null)) {
      var source = contribution.observation();
      sources.put(source.getId(), source);
      sourceStates.put(source.getId(), transaction.classificationOverlay(cohort, source));
    }
    var completed = query(request, scope);
    if (completed == null
        || completed.isEmpty()
        || completed.getGeometry() == null
        || coverage(requested, completed.getGeometry()) < 1.0 - 1.0e-9)
      throw new IllegalStateException("Classification member discovery is incomplete or unknown");
    // Internal collective views bind a semantic domain and support, not one durable storage owner.
    // A completed cover may add contributors (including provisional IDs) to a fragment query.
    // The captured cohort and transaction overlay below guard the actual member read set.
    long stamp = transaction.classificationMutationStamp();
    var before = transaction.classificationOverlay(cohort, producer);
    var persisted = new ArrayList<Observation>();
    if (cohort.getId() > 0) {
      var graph = scope.getDigitalTwin().getKnowledgeGraph();
      KnowledgeGraph.ClassificationReadSet read;
      try (var nativeTransaction = graph.createTransaction(scope)) {
        read = nativeTransaction.captureClassificationMembers(cohort.getId());
      } catch (java.io.IOException failure) {
        throw new IllegalStateException("Cannot capture classification inputs", failure);
      }
      if (!Objects.equals(read.cohortObservable(), cohort.getObservable().getUrn()))
        throw new IllegalStateException("Classification cohort meaning changed");
      for (var snapshot : read.members()) {
        var member = graph.materializeClassificationMember(snapshot, scope);
        if (member == null
            || member.getId() != snapshot.id()
            || !Objects.equals(member.getObservable().getUrn(), snapshot.observable())
            || snapshot.geometry() == null
            || !Objects.equals(
                GeometryRepository.INSTANCE.sanitize(member.getGeometry()).encode(),
                GeometryRepository.INSTANCE
                    .sanitize(Geometry.create(snapshot.geometry()))
                    .encode()))
          throw new IllegalStateException(
              "Captured classification member is unavailable or changed");
        persisted.add(member);
      }
      transaction.guardClassificationReadSet(read);
    }
    if (stamp != transaction.classificationMutationStamp()
        || !before.state().equals(transaction.classificationOverlay(cohort, producer).state()))
      throw new IllegalStateException("Classification inputs changed while captured");
    var overlay = transaction.classificationOverlay(cohort, producer, persisted);
    transaction.guardClassificationOverlay(cohort, producer, persisted, overlay.state());
    // A composed view is not an execution witness: certify the contributors used by its proof.
    var sourceIds = completed.getMetadata().get(Metadata.IM_QUERY_SOURCE_IDS);
    if (!(sourceIds instanceof List<?> ids) || ids.isEmpty())
      throw new IllegalStateException("Completed cohort has no producer witnesses");
    for (var id : ids) {
      var source = sources.get(id);
      var captured = sourceStates.get(id);
      if (source == null
          || captured == null
          || !captured.state().equals(transaction.classificationOverlay(cohort, source).state()))
        throw new IllegalStateException(
            "Classification completion evidence changed while captured");
      transaction.guardClassificationOverlay(cohort, source, List.of(), captured.state());
    }
    return overlay.members().stream()
        .filter(
            member ->
                scope.getDigitalTwin().getKnowledgeGraph().isObservationCurrent(member, scope))
        .filter(member -> hasMemberSupport(intersection(member.getGeometry(), requested)))
        .filter(member -> nativeMemberMatches(member, producer, scope))
        .toList();
  }

  List<Observation> classificationMembers(
      Observation producer, Geometry requested, ServiceContextScope scope) {
    return classificationMembers(producer, requested, scope,
        member -> nativeMemberMatches(member, producer, scope), false);
  }

  private List<Observation> classificationMembers(
      Observation producer, Geometry requested, ServiceContextScope scope,
      java.util.function.Predicate<Observation> matches, boolean objectTable) {
    // Capture before graph/cache member reads, even if every member already has its family.
    // The outer selection's native baseline cannot guard an independent prerequisite cohort.
    if (scope.getCurrentTransaction() instanceof DigitalTwinImpl.TransactionImpl)
      captureSelectionBaseline(producer.getObservable(), scope);
    var cohort = getCohortFor(producer.getObservable().getSemantics().singular(), scope, false);
    if (cohort == null) throw new IllegalStateException("Completed producer has no cohort");
    var members = new LinkedHashMap<String, Observation>();
    var graph = scope.getDigitalTwin().getKnowledgeGraph();
    if (cohort.getId() > 0) {
      for (var member :
          graph
              .query(Observation.class, scope)
              .source(cohort)
              .along(GraphModel.Relationship.HAS_MEMBER)
              .run(scope)) members.put(querySourceKey(member), member);
    }
    // A contextualizer runs in a child transaction; completed prerequisites have merged
    // their members into its ancestors but may not yet have reached the persistent graph.
    var transactions = new ArrayList<DigitalTwin.Transaction>();
    for (var transaction = scope.getCurrentTransaction();
        transaction != null;
        transaction = transaction.getParent()) transactions.add(transaction);
    Collections.reverse(transactions);
    for (var transaction : transactions) {
      for (var link : transaction.outgoing(cohort)) {
        if (link.type() == GraphModel.Relationship.HAS_MEMBER
            && link.target() instanceof Observation member)
          members.put(querySourceKey(member), member);
      }
    }
    var support = intersection(producer.getGeometry(), requested);
    if (coverage(requested, support) < 1.0 - 1.0e-9) {
      var request =
          new Observation.NaiveBuilder(producer.getObservable(), scope)
              .geometry(requested)
              .query()
              .build();
      var complete = completedCohortReference(request, scope);
      support = complete.getGeometry();
    }
    if (!hasMemberSupport(support)) throw new IllegalStateException("Missing member support");
    Set<Long> current = objectTable && !members.isEmpty()
        && graph instanceof org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j neo4j
        ? neo4j.currentObservationIds(members.values().stream().map(Observation::getId).toList(), scope) : null;
    var ret = new ArrayList<Observation>();
    for (var candidate : members.values()) {
      if (!(current == null ? graph.isObservationCurrent(candidate, scope) : current.contains(candidate.getId())))
        continue;
      var member =
          scope.getCurrentTransaction() == null
              ? candidate
              : scope.getCurrentTransaction().readObservation(candidate);
      var overlap = intersection(member.getGeometry(), support);
      if (hasMemberSupport(overlap) && matches.test(member))
        ret.add(member);
    }
    return ret;
  }

  /** Cohort identity alone does not prove a retained inherency, role or other native clause. */
  private static boolean nativeMemberMatches(
      Observation member, Observation producer, ContextScope scope) {
    var actual = member.getObservable().getSemantics();
    var requested = producer.getObservable().getSemantics().singular();
    if (!actual.equals(requested) && !scope.getService(Reasoner.class).is(actual, requested))
      return false;
    if (member.getObservable().getObserverSemantics() != null
        || producer.getObservable().getObserverSemantics() != null) {
      var expected = producer.getObservable().builder(scope).collective(false).buildObservable();
      return org.integratedmodelling.klab.runtime.ObserverResolution.preference(
              member.getObservable(), expected, scope)
          >= 0;
    }
    return true;
  }

  static boolean hasMemberSupport(Geometry geometry) {
    if (geometry == null || geometry.isEmpty() || geometry.size() == 0) return false;
    // Portable geometry cardinality does not describe emptiness of its encoded spatial shape.
    var scale = GeometryRepository.INSTANCE.scale(geometry);
    return scale != null
        && scale.size() > 0
        && scale.getExtents().stream().noneMatch(Extent::isEmpty);
  }

  Observation queryCollective(Observation query, ServiceContextScope scope) {
    return queryCollective(query, scope, null);
  }

  Observation queryCollective(
      Observation query,
      ServiceContextScope scope,
      org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding reduction) {
    return queryCollective(query, scope, reduction, null);
  }

  Observation queryCollective(
      Observation query,
      ServiceContextScope scope,
      org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding reduction,
      org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection
          memberView) {
    return queryCollective(query, scope, reduction, memberView, null);
  }

  Observation queryCollective(
      Observation query,
      ServiceContextScope scope,
      org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding reduction,
      org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection memberView,
      org.integratedmodelling.klab.api.knowledge.CollectiveSelectionBinding selection) {
    return queryCollective(query, scope, reduction, memberView, selection, null);
  }

  private Observation queryCollective(
      Observation query,
      ServiceContextScope scope,
      org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding reduction,
      org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection memberView,
      org.integratedmodelling.klab.api.knowledge.CollectiveSelectionBinding selection,
      java.util.function.Predicate<Activity> tableCompletion) {
    if (scope.getCurrentTransaction() != null && scope.getCurrentTransaction().isFailed())
      return Observation.empty(
          Notification.error("Cannot query completed discovery from a failed attempt"));

    var cohort = getCohortFor(query.getObservable().getSemantics().singular(), scope, false);
    if (cohort == null) {
      return Observation.empty(
          Notification.info("No cohort exists for " + query.getObservable().getUrn()));
    }

    List<Object> completionChecks = selection == null ? null : new ArrayList<>();
    var contributors =
        findCollectiveContributors(
            query, cohort, scope, reduction, memberView, selection, completionChecks, tableCompletion);
    if (contributors.isEmpty()) {
      return Observation.empty(
          Notification.info(
              "No collective observation contributes to the cohort for "
                  + query.getObservable().getUrn()
                  + (selection == null
                      ? ""
                      : "; proofs="
                          + nativeProofDiagnostics(cohort, scope, selection)
                          + "; completionChecks="
                          + Utils.Json.asString(completionChecks))));
    }

    // A single Geometry cannot represent every union of discovery supports. Time union
    // can fill gaps and independent dimension unions can invent space-time combinations.
    // Return one proven fragment until exact multi-support composition is available.
    var requestedGeometry = sanitizeQueryGeometry(query.getGeometry());
    CollectiveContribution selected = null;
    Geometry actualGeometry = null;
    double collectiveCoverage = -1;
    for (var contributor : contributors) {
      if (requestedGeometry != null
          && !sameSupportDimensions(requestedGeometry, contributor.support())) continue;
      var fragment =
          requestedGeometry == null
              ? contributor.support()
              : intersection(requestedGeometry, contributor.support());
      if (!hasMemberSupport(fragment)) continue;
      double supported = requestedGeometry == null ? 1 : coverage(requestedGeometry, fragment);
      if (supported > collectiveCoverage) {
        selected = contributor;
        actualGeometry = fragment;
        collectiveCoverage = supported;
      }
    }
    if (selected == null) {
      return Observation.empty(
          Notification.info(
              "No collective observation covers the requested geometry for "
                  + query.getObservable().getUrn()));
    }

    List<CollectiveContribution> composition =
        requestedGeometry != null && collectiveCoverage < 1.0 - 1.0e-9
            ? completeContributions(requestedGeometry, contributors)
            : List.of();
    if (!composition.isEmpty()) {
      actualGeometry = requestedGeometry;
      collectiveCoverage = 1.0;
    }
    if (requestedGeometry == null) requestedGeometry = actualGeometry;
    var result = queryResult(query, actualGeometry, requestedGeometry, collectiveCoverage);
    result.setChildrenCount(selected.observation().getChildrenCount());
    result.getMetadata().put(Metadata.IM_QUERY_COHORT_ID, cohort.getId());
    result
        .getMetadata()
        .put(
            Metadata.IM_QUERY_SOURCE_IDS,
            composition.isEmpty()
                ? List.of(selected.observation().getId())
                : composition.stream().map(c -> c.observation().getId()).distinct().toList());
    if (!composition.isEmpty() && tableCompletion == null)
      result.setChildrenCount(classificationMembers(result, requestedGeometry, scope).size());
    var semanticSources = new SemanticExecutionEvidence.Collector();
    for (var contribution : composition.isEmpty() ? List.of(selected) : composition)
      semanticSources.inherit(contribution.semanticEvidence(), scope);
    var semanticSourceProof = semanticSources.finish(scope);
    result
        .getMetadata()
        .put(SemanticExecutionEvidence.DATA_KEY, Utils.Json.asString(semanticSourceProof));
    if (collectiveCoverage < 1.0 - 1.0e-9) {
      String warning =
          "Collective query result covers "
              + String.format(Locale.ROOT, "%.2f%%", collectiveCoverage * 100.0)
              + " of the requested geometry";
      // queryResult preserves the consumed query's notifications. Replay of the same fragment
      // must preserve its warning, including timestamp, rather than mutate that input payload.
      if (result.getNotifications().stream()
          .noneMatch(
              note ->
                  note.getLevel() == Notification.Level.Warning
                      && warning.equals(note.getMessage())))
        result.getNotifications().add(Notification.warning(warning));
    }
    SemanticExecutionEvidence.issue(result, semanticSourceProof, scope);
    return result;
  }

  /** Native completion query only: never invokes resolution, allocation or contextualization. */
  Observation completedCohortReference(Observation request, ServiceContextScope scope) {
    return completedCohortReference(request, scope, null);
  }

  private Observation completedCohortReference(Observation request, ServiceContextScope scope,
      java.util.function.Predicate<Activity> tableCompletion) {
    var result = queryCollective(request, scope, null, null, null, tableCompletion);
    if (result == null
        || result.isEmpty()
        || result.getGeometry() == null
        || coverage(request.getGeometry(), result.getGeometry()) < 1.0 - 1.0e-9)
      throw new IllegalStateException(
          "Native cohort discovery is not complete over the requested support");
    return result;
  }

  /**
   * Compose only a support that the existing native fragment-cover proof can certify. In
   * particular, a bounding union of diagonal space/time fragments is not sufficient evidence. Null
   * denotes unavailable representation/proof, rather than successfully empty support.
   */
  public static Geometry exactConfigurationSupport(List<Geometry> fragments) {
    if (fragments == null
        || fragments.isEmpty()
        || fragments.stream().anyMatch(g -> g == null || !hasMemberSupport(g))) return null;
    var first = fragments.getFirst();
    if (fragments.stream().anyMatch(g -> !sameSupportDimensions(first, g))) return null;
    if (fragments.stream().allMatch(g -> first.encode().equals(g.encode()))) return first;
    try {
      Geometry union = first;
      for (int i = 1; i < fragments.size(); i++) union = union(union, fragments.get(i));
      if (!hasMemberSupport(union)) return null;
      var candidate = union;
      if (fragments.stream().anyMatch(g -> candidate.encode().equals(g.encode()))) return candidate;
      var supplied =
          fragments.stream().map(g -> new CollectiveContribution(null, g, null)).toList();
      return completeContributions(candidate, supplied).isEmpty() ? null : candidate;
    } catch (RuntimeException unsupported) {
      return null;
    }
  }

  /** A positional native cover, not a ratio of the sizes of unrelated extents. */
  static boolean configurationSupportCovered(Geometry requested, Collection<Geometry> completed) {
    if (requested == null
        || completed == null
        || completed.isEmpty()
        || completed.stream().anyMatch(actual -> actual == null || !hasMemberSupport(actual)))
      return false;
    try {
      if (completed.stream().anyMatch(actual -> requested.encode().equals(actual.encode())))
        return true;
      return !completeContributions(
              requested,
              completed.stream()
                  .map(actual -> new CollectiveContribution(null, actual, null))
                  .toList())
          .isEmpty();
    } catch (RuntimeException unsupported) {
      return false;
    }
  }

  private record CollectiveContribution(
      Observation observation,
      Geometry support,
      org.integratedmodelling.klab.api.knowledge.SemanticEvidenceBinding semanticEvidence) {}

  /** Failure diagnostics only: no matching/revalidation RPC and no credentials or source code. */
  private String nativeProofDiagnostics(
      Cohort cohort, ServiceContextScope scope, CollectiveSelectionBinding selection) {
    var producers = new LinkedHashMap<Object, Observation>();
    for (var tx = scope.getCurrentTransaction(); tx != null; tx = tx.getParent())
      for (var link : tx.incoming(cohort))
        if (link.type() == GraphModel.Relationship.CONTRIBUTED_TO
            && link.source() instanceof Observation producer)
          producers.put(querySourceKey(producer), producer);
    if (cohort.getId() > 0)
      for (var producer :
          scope
              .getDigitalTwin()
              .getKnowledgeGraph()
              .query(Observation.class, scope)
              .target(cohort)
              .along(GraphModel.Relationship.CONTRIBUTED_TO)
              .run(scope)) producers.put(querySourceKey(producer), producer);
    var rows = new ArrayList<Object>();
    for (var producer : producers.values())
      for (var activity : SemanticExecutionEvidence.sourceActivities(producer, scope)) {
        var metadata = activity.getMetadata();
        var evidence = SemanticExecutionEvidence.decode(activity);
        var context = metadata.get(COLLECTIVE_CONTEXT);
        var recorded =
            context instanceof String text
                ? Utils.Json.parseObject(text, CollectiveSelectionBinding.Context.class)
                : null;
        rows.add(
            SemanticExecutionEvidence.diagnostic(
                "producer",
                producer.getId(),
                "activity",
                activity.getId(),
                "type",
                activity.getType(),
                "outcome",
                activity.getOutcome(),
                "context",
                recorded,
                "contextMatches",
                Objects.equals(recorded, selection.context()),
                "observer",
                metadata.get(Metadata.IM_OBSERVER_SELECTION_ID),
                "expectedObserver",
                selection.observerId(),
                "observerClass",
                metadata.get(COLLECTIVE_OBSERVER_CLASS),
                "expectedObserverClass",
                selection.observerClass(),
                "reasoner",
                metadata.get(COLLECTIVE_REASONER),
                "revision",
                metadata.get(COLLECTIVE_REVISION),
                "fingerprint",
                metadata.get(COLLECTIVE_FINGERPRINT),
                "session",
                metadata.get(COLLECTIVE_SESSION),
                "support",
                metadata.get(Metadata.IM_EXECUTION_GEOMETRY),
                "executionEvidence",
                evidence));
      }
    return Utils.Json.asString(rows);
  }

  /**
   * Prove a full slab cover; never turn diagonal space/time fragments into their Cartesian hull.
   */
  private static List<CollectiveContribution> completeContributions(
      Geometry requested, List<CollectiveContribution> supplied) {
    var target = GeometryRepository.INSTANCE.scale(requested);
    for (var axis : List.of(Geometry.Dimension.Type.SPACE, Geometry.Dimension.Type.TIME)) {
      if (target.extent(axis) == null) continue;
      var eligible =
          supplied.stream()
              .filter(c -> sameSupportDimensions(requested, c.support()))
              .map(
                  c ->
                      new CollectiveContribution(
                          c.observation(),
                          intersection(requested, c.support()),
                          c.semanticEvidence()))
              .filter(c -> hasMemberSupport(c.support()))
              .filter(
                  c ->
                      coverage(
                              target.without(axis),
                              GeometryRepository.INSTANCE.scale(c.support()).without(axis))
                          >= 1.0 - 1.0e-9)
              .toList();
      if (eligible.isEmpty()) continue;
      if (axis == Geometry.Dimension.Type.SPACE
          && target.getSpace() != null
          && target.getSpace().getGeometricShape() != null) {
        var remaining = target.getSpace().getGeometricShape();
        try {
          for (var contribution : eligible) {
            var space = GeometryRepository.INSTANCE.scale(contribution.support()).getSpace();
            if (space == null || space.getGeometricShape() == null) continue;
            remaining = remaining.difference(space.getGeometricShape());
            if (remaining.isEmpty()) return eligible;
          }
        } catch (RuntimeException unsupported) {
          /* No proof: retain a single supported fragment. */
        }
      } else if (axis == Geometry.Dimension.Type.TIME
          && target.getTime() != null
          && target.getTime().getStart() != null
          && target.getTime().getEnd() != null) {
        long start = target.getTime().getStart().getMilliseconds(),
            end = target.getTime().getEnd().getMilliseconds();
        var intervals = new ArrayList<long[]>();
        for (var contribution : eligible) {
          var time = GeometryRepository.INSTANCE.scale(contribution.support()).getTime();
          if (time != null && time.getStart() != null && time.getEnd() != null)
            intervals.add(
                new long[] {time.getStart().getMilliseconds(), time.getEnd().getMilliseconds()});
        }
        intervals.sort(java.util.Comparator.comparingLong(interval -> interval[0]));
        long cursor = start;
        for (var interval : intervals) {
          if (interval[0] > cursor) break;
          cursor = Math.max(cursor, interval[1]);
          if (end > start && cursor >= end) return eligible;
        }
      }
    }
    return List.of();
  }

  private List<CollectiveContribution> findCollectiveContributors(
      Observation query,
      Cohort cohort,
      ServiceContextScope scope,
      org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding reduction,
      org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection
          memberView) {
    return findCollectiveContributors(query, cohort, scope, reduction, memberView, null);
  }

  private List<CollectiveContribution> findCollectiveContributors(
      Observation query,
      Cohort cohort,
      ServiceContextScope scope,
      org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding reduction,
      org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection memberView,
      org.integratedmodelling.klab.api.knowledge.CollectiveSelectionBinding selection) {

    return findCollectiveContributors(query, cohort, scope, reduction, memberView, selection, null, null);
  }

  private List<CollectiveContribution> findCollectiveContributors(
      Observation query,
      Cohort cohort,
      ServiceContextScope scope,
      org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding reduction,
      org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection memberView,
      org.integratedmodelling.klab.api.knowledge.CollectiveSelectionBinding selection,
      List<Object> completionChecks,
      java.util.function.Predicate<Activity> tableCompletion) {
    var ret = new LinkedHashMap<String, Observation>();
    var observableUrn = query.getObservable().getUrn();
    var transaction = scope.getCurrentTransaction();
    if (transaction != null) {
      transaction.incoming(cohort).stream()
          .filter(link -> link.type() == GraphModel.Relationship.CONTRIBUTED_TO)
          .map(KnowledgeGraph.Link::source)
          .filter(Observation.class::isInstance)
          .map(Observation.class::cast)
          .filter(o -> observableUrn.equals(o.getObservable().getUrn()))
          .forEach(o -> ret.put(querySourceKey(o), o));
    }

    if (cohort.getId() > 0) {
      scope
          .getDigitalTwin()
          .getKnowledgeGraph()
          .query(Observation.class, scope)
          .target(cohort)
          .along(GraphModel.Relationship.CONTRIBUTED_TO)
          .where("observable", KnowledgeGraph.Query.Operator.EQUALS, observableUrn)
          .run(scope)
          .forEach(o -> ret.put(querySourceKey(o), o));
    }
    boolean markedSelection = selection != null
        && query.getMetadata().get(ValueOperatorPlan.INPUT_REQUEST) instanceof String;
    boolean memberRequest = markedSelection || memberDiscovery(scope, transaction);
    // Admission may already have rebound the local cycle to a Resolver callback. The
    // callback itself lacks the original project/namespace. For receipt validation only,
    // let the cache authenticate the transaction owner against the transported identities
    // and match the requested visibility. Keep all graph reads on the admitted scope.
    var receiptScope = markedSelection && !scope.isValueMemberRequest()
            && scope.getResolutionCycle() != null
            && memberTransaction(scope, transaction)
        ? scope.withResolutionCycleBinding(scope.getResolutionCycleBinding()) : scope;
    return ret.values().stream()
        .filter(producer -> !memberRequest
            // A selection must read its own discovery before it can classify and commit.
            // Only its owned successful activity below can certify a provisional producer.
            || producer.getId() < 0 && transaction != null && producer.getMetadata().containsKey(
                org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan.PROTECTED)
            || scope.getDigitalTwin() instanceof org.integratedmodelling.klab.runtime.ValueResultReuse owner
                && owner.currentValue(query, producer, receiptScope))
        .flatMap(
            producer ->
                completedCollectiveEvidence(
                        producer, scope, reduction, memberView, selection, memberRequest,
                        completionChecks, tableCompletion)
                    .stream()
                    .map(
                        proof ->
                            new CollectiveContribution(
                                producer, proof.support(), proof.semanticEvidence())))
        .filter(contribution -> hasMemberSupport(contribution.support()))
        .toList();
  }

  /** A Resolver callback carries the transaction but not the local member-selection path.
   * Recover only the need for a receipt. The receipt must still match the caller's own scope. */
  private static boolean memberDiscovery(ServiceContextScope scope, DigitalTwin.Transaction transaction) {
    if (scope.isValueMemberRequest()) return true;
    return scope.getResolutionCycle() == null && memberTransaction(scope, transaction);
  }

  private static boolean memberTransaction(ServiceContextScope scope, DigitalTwin.Transaction transaction) {
    if (!(transaction instanceof DigitalTwinImpl.TransactionImpl local)) return false;
    var owner = local.executionScope();
    return owner != null && owner != scope && owner.isValueMemberRequest();
  }

  /** Existing execution provenance is completion evidence; a contribution link alone is not. */
  static boolean completedCollective(Observation producer, ServiceContextScope scope) {
    return !completedCollectiveGeometries(producer, scope).isEmpty();
  }

  private static List<Geometry> completedCollectiveGeometries(
      Observation producer, ServiceContextScope scope) {
    return completedCollectiveGeometries(producer, scope, null);
  }

  private static List<Geometry> completedCollectiveGeometries(
      Observation producer,
      ServiceContextScope scope,
      org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding reduction) {
    return completedCollectiveGeometries(producer, scope, reduction, null);
  }

  private static List<Geometry> completedCollectiveGeometries(
      Observation producer,
      ServiceContextScope scope,
      org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding reduction,
      org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection
          memberView) {
    return completedCollectiveGeometries(producer, scope, reduction, memberView, null);
  }

  private static List<Geometry> completedCollectiveGeometries(
      Observation producer,
      ServiceContextScope scope,
      org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding reduction,
      org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection memberView,
      org.integratedmodelling.klab.api.knowledge.CollectiveSelectionBinding selection) {
    return completedCollectiveEvidence(producer, scope, reduction, memberView, selection).stream()
        .map(CollectiveCompletionEvidence::support)
        .toList();
  }

  private record CollectiveCompletionEvidence(
      Geometry support,
      org.integratedmodelling.klab.api.knowledge.SemanticEvidenceBinding semanticEvidence) {}

  private static List<CollectiveCompletionEvidence> completedCollectiveEvidence(
      Observation producer,
      ServiceContextScope scope,
      org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding reduction,
      org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection memberView,
      org.integratedmodelling.klab.api.knowledge.CollectiveSelectionBinding selection) {
    return completedCollectiveEvidence(producer, scope, reduction, memberView, selection,
        memberDiscovery(scope, scope.getCurrentTransaction()), null, null);
  }

  private static List<CollectiveCompletionEvidence> completedCollectiveEvidence(
      Observation producer,
      ServiceContextScope scope,
      org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding reduction,
      org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection memberView,
      org.integratedmodelling.klab.api.knowledge.CollectiveSelectionBinding selection,
      boolean memberRequest,
      List<Object> checks,
      java.util.function.Predicate<Activity> tableCompletion) {
    var diagnostic =
        checks == null
            ? null
            : SemanticExecutionEvidence.diagnostic(
                "producer",
                producer.getId(),
                "meaning",
                producer.getObservable().getUrn(),
                "gate",
                "contextualization",
                "contextualization",
                producer.getObservable().getContextualization());
    if (checks != null) checks.add(diagnostic);
    var contextualization = producer.getObservable().getContextualization();
    if (contextualization != Contextualization.INSTANTIATION
        && contextualization != Contextualization.CONNECTION) return List.of();
    var effect = GraphModel.Relationship.forContextualization(contextualization);
    var type = Activity.Type.forContextualization(contextualization);
    var activities = new ArrayList<Activity>();
    var currentActivities = Collections.newSetFromMap(new IdentityHashMap<Activity, Boolean>());
    for (var transaction = scope.getCurrentTransaction();
        transaction != null;
        transaction = transaction.getParent()) {
      if (transaction.isFailed()) {
        if (diagnostic != null) diagnostic.put("gate", "failedTransaction");
        return List.of();
      }
      transaction.incoming(producer).stream()
          .filter(link -> link.type() == effect)
          .map(KnowledgeGraph.Link::source)
          .filter(Activity.class::isInstance)
          .map(Activity.class::cast)
          .forEach(
              activity -> {
                activities.add(activity);
                if (scope.getCurrentTransaction()
                        instanceof DigitalTwinImpl.TransactionImpl nativeAttempt
                    && nativeAttempt.ownsExecutionActivity(activity))
                  currentActivities.add(activity);
              });
    }
    // Positive IDs/commit metadata can already have been assigned before a failed durable close.
    // Read the successful typed activity from the committed graph, never from those fields alone.
    if (producer.getId() > 0)
      scope
          .getDigitalTwin()
          .getKnowledgeGraph()
          .query(Activity.class, scope)
          .target(producer)
          .along(effect)
          .run(scope)
          .stream()
          .filter(activity -> activity.getId() > 0)
          .forEach(activities::add);
    var support = new ArrayList<CollectiveCompletionEvidence>();
    if (diagnostic != null) {
      diagnostic.put("gate", "activities");
      diagnostic.put("activityCount", activities.size());
    }
    for (var activity : activities) {
      var row =
          checks == null
              ? null
              : SemanticExecutionEvidence.diagnostic(
                  "producer",
                  producer.getId(),
                  "activity",
                  activity.getId(),
                  "gate",
                  "activityTypeAndOutcome",
                  "expectedType",
                  type,
                  "actualType",
                  activity.getType(),
                  "outcome",
                  activity.getOutcome(),
                  "currentExecution",
                  currentActivities.contains(activity));
      if (checks != null) checks.add(row);
      if (activity.getType() != type || activity.getOutcome() != Activity.Outcome.SUCCESS) continue;
      if (producer.getId() < 0 && memberRequest
          && !currentActivities.contains(activity)) continue;
      if (tableCompletion != null && !tableCompletion.test(activity)) continue;
      if (row != null) row.put("gate", "reductionAdmission");
      if (reduction != null
          && !reductionActivityMatches(
              activity, reduction, currentActivities.contains(activity), scope)) continue;
      if (row != null) row.put("gate", "selectionAdmission");
      if (selection != null
          && !CollectiveSelectionExecution.activityMatches(
              activity, selection, currentActivities.contains(activity), scope, row)) continue;
      if (memberView != null) {
        if (row != null) row.put("gate", "memberViewAdmission");
        MemberQualityResolution.requireScope(memberView, scope);
        var selected = activity.getMetadata().get(Metadata.IM_OBSERVER_SELECTION_ID);
        if (!MemberQualityResolution.activityMatches(
                memberView, activity, currentActivities.contains(activity), scope)
            || !(selected instanceof Number id)
            || id.longValue()
                != (memberView.getObserverId() == null ? 0 : memberView.getObserverId())) continue;
      }
      var encoded = activity.getMetadata().get(Metadata.IM_EXECUTION_GEOMETRY);
      if (row != null) {
        row.put("gate", "executionGeometry");
        row.put("recordedSupport", encoded);
        row.put(
            "producerSupport",
            (producer.getGeometry() == null
                ? null
                : Geometry.forTransport(producer.getGeometry()).encode()));
      }
      if (!(encoded instanceof String text) || text.isBlank()) continue;
      try {
        var invocation = Geometry.create(text);
        boolean dimensions = sameSupportDimensions(producer.getGeometry(), invocation);
        if (row != null) {
          row.put("gate", "supportDimensions");
          row.put("sameDimensions", dimensions);
        }
        if (!dimensions) continue;
        var contribution = intersection(producer.getGeometry(), invocation);
        boolean nonempty = hasMemberSupport(contribution);
        if (row != null) {
          row.put("gate", "supportIntersection");
          row.put("hasMemberSupport", nonempty);
          row.put(
              "contribution",
              contribution == null ? null : Geometry.forTransport(contribution).encode());
        }
        if (nonempty)
          support.add(
              new CollectiveCompletionEvidence(
                  contribution, SemanticExecutionEvidence.decode(activity)));
        if (row != null) row.put("accepted", nonempty);
      } catch (IllegalArgumentException | KlabIllegalArgumentException invalidSupport) {
        if (row != null) {
          row.put("gate", "invalidSupport");
          row.put("supportFailure", invalidSupport.getMessage());
        }
        // Legacy or malformed provenance does not establish discovery support.
      }
    }
    return support;
  }

  static final String COLLECTIVE_REASONER = "collectiveReasonerId";
  static final String COLLECTIVE_REVISION = "collectiveKnowledgeRevision";
  static final String COLLECTIVE_FINGERPRINT = "collectiveSemanticFingerprint";
  static final String COLLECTIVE_SESSION = "collectiveSemanticSession";
  static final String COLLECTIVE_CONTEXT = "collectiveNativeContext";
  static final String COLLECTIVE_OBSERVER_CLASS = "collectiveObserverClass";

  static void recordCollectiveSemanticRevision(Activity activity, ServiceContextScope scope) {
    var reasoner = scope.getService(Reasoner.class);
    var capabilities = reasoner == null ? null : reasoner.capabilities(scope);
    if (capabilities instanceof Reasoner.Capabilities semantic
        && semantic.getKnowledgeRevision() >= 0) {
      activity.getMetadata().put(COLLECTIVE_REASONER, semantic.getServiceId());
      activity.getMetadata().put(COLLECTIVE_REVISION, semantic.getKnowledgeRevision());
      activity.getMetadata().put(COLLECTIVE_FINGERPRINT, semantic.getSemanticContentFingerprint());
      activity.getMetadata().put(COLLECTIVE_SESSION, semantic.getSemanticSessionId());
    }
    Runnable context =
        () ->
            activity
                .getMetadata()
                .put(
                    COLLECTIVE_CONTEXT,
                    Utils.Json.asString(CollectiveSelectionExecution.projectedContext(scope)));
    // Provisional completion is scoped by the immutable admitted input, even if an earlier
    // prerequisite has already staged attribution. Publish the final projected context only
    // at the root commit, alongside the attributed observations and returned view receipts.
    activity
        .getMetadata()
        .put(COLLECTIVE_CONTEXT, Utils.Json.asString(CollectiveSelectionBinding.context(scope)));
    var observer = scope.getObserver();
    activity
        .getMetadata()
        .put(
            COLLECTIVE_OBSERVER_CLASS,
            observer == null || observer.getObservable() == null
                ? null
                : observer.getObservable().getSemantics().getUrn());
    if (scope.getCurrentTransaction() != null) {
      scope.getCurrentTransaction().update(activity);
      scope.getCurrentTransaction().beforeCommit(context);
    } else context.run();
  }

  private static boolean reductionActivityMatches(
      Activity activity,
      org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding reduction,
      boolean currentExecution,
      ServiceContextScope scope) {
    var observer = activity.getMetadata().get(Metadata.IM_OBSERVER_SELECTION_ID);
    return SemanticEvidence.matches(
            activity,
            reduction.context().reasonerId(),
            reduction.context().knowledgeRevision(),
            reduction.context().semanticFingerprint(),
            reduction.context().semanticSessionId(),
            currentExecution,
            scope)
        && observer instanceof Number id
        && id.longValue() == (reduction.observerId() == null ? 0 : reduction.observerId());
  }

  void requireReductionMemberObserver(
      Observation member,
      ServiceContextScope scope,
      org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding reduction) {
    var operand = scope.getService(Reasoner.class).resolveObservable(reduction.operand());
    var requested =
        org.integratedmodelling.common.knowledge.ObservableImpl.promote(
            operand.asConcept().singular(), scope);
    if (org.integratedmodelling.klab.runtime.ObserverResolution.preference(
            member.getObservable(), requested, scope)
        < 0)
      throw new IllegalStateException(
          "Collective member perspective is not eligible; a whole-support reduction cannot be certified");
  }

  static boolean sameSupportDimensions(Geometry first, Geometry second) {
    if (first == null || second == null) return false;
    return first.getDimensions().stream()
        .map(Geometry.Dimension::getType)
        .collect(java.util.stream.Collectors.toSet())
        .equals(
            second.getDimensions().stream()
                .map(Geometry.Dimension::getType)
                .collect(java.util.stream.Collectors.toSet()));
  }

  private String querySourceKey(Observation observation) {
    return observation.getId() > 0
        ? "id:" + observation.getId()
        : "transient:" + observation.getTransientId();
  }

  private Geometry sanitizeQueryGeometry(Geometry geometry) {
    return geometry == null ? null : GeometryRepository.INSTANCE.sanitize(geometry);
  }

  static Geometry union(Geometry first, Geometry second) {
    if (first == null) {
      return second;
    }
    if (second == null) {
      return first;
    }
    return GeometryRepository.INSTANCE.getUnion(first, second, Geometry.class);
  }

  static Geometry intersection(Geometry first, Geometry second) {
    if (first == null || second == null) {
      return null;
    }
    return GeometryRepository.INSTANCE.getIntersection(first, second, Geometry.class);
  }

  /** Compute exact dimensional coverage without the resolver's minimum-contribution thresholds. */
  static double coverage(Geometry requested, Geometry actual) {
    if (requested == null || actual == null) {
      return 0.0;
    }
    Scale requestedScale = GeometryRepository.INSTANCE.scale(requested);
    Scale actualScale = GeometryRepository.INSTANCE.scale(actual);
    if (requestedScale == null || actualScale == null || actualScale.size() == 0) {
      return 0.0;
    }

    double coverage = 1.0;
    for (Extent<?> requestedExtent : requestedScale.getExtents()) {
      var actualExtent = actualScale.extent(requestedExtent.getType());
      if (actualExtent == null || actualExtent.isEmpty()) {
        return 0.0;
      }
      double requestedSize = requestedExtent.getDimensionSize();
      double actualSize = actualExtent.getDimensionSize();
      double dimensionalCoverage;
      if (Double.isFinite(requestedSize) && requestedSize > 0) {
        dimensionalCoverage = actualSize / requestedSize;
      } else {
        dimensionalCoverage = requestedExtent.equals(actualExtent) ? 1.0 : 0.0;
      }
      coverage *= Math.max(0.0, Math.min(1.0, dimensionalCoverage));
    }
    return Math.max(0.0, Math.min(1.0, coverage));
  }

  @Override
  public CompletableFuture<org.integratedmodelling.klab.api.data.table.ObservationTableResult>
      readTable(long observationId, ContextScope scope) {
    if (observationId <= 0 || !(scope instanceof ServiceContextScope context)
        || !(scope.getDigitalTwin() instanceof DigitalTwinImpl twin) || scope.getCurrentTransaction() != null)
      throw new IllegalArgumentException("Expected a committed table observation in the owning twin");
    return twin.getResolutionCycles().submit(context, true, admitted -> CompletableFuture.supplyAsync(() -> {
      var observation = admitted.getObservation(observationId);
      if (observation == null || !org.integratedmodelling.common.services.client.engine.TableObservation.isTable(
          observation.getObservable()) || !(observation.getResolvedCoverage() > 0))
        throw new IllegalArgumentException("Resolved table observation is unavailable");
      var encoded = observation.getMetadata().get(org.integratedmodelling.common.services.client.engine.TableObservation.BINDING);
      if (!(encoded instanceof String json)) throw new IllegalStateException("Table has no committed model binding");
      var binding = Utils.Json.parseObject(json, org.integratedmodelling.common.services.client.engine.TableObservation.Binding.class);
      var graph = twin.getKnowledgeGraph();
      var actuators = graph.query(Actuator.class, admitted).source(observation)
          .along(GraphModel.Relationship.CONTEXTUALIZED_BY).run(admitted);
      if (actuators.stream().noneMatch(a -> a.getId() == binding.actuator()
          && Objects.equals(a.getData().get(org.integratedmodelling.common.services.client.engine.TableObservation.PLAN),
              Utils.Json.asString(binding.model()))))
        throw new IllegalStateException("Table model actuator is unavailable");
      var processor = org.integratedmodelling.klab.runtime.table.ObservationTableProcessor.prepare(binding.model().model(), admitted);
      if (!processor.revision().equals(binding.model().revision()))
        throw new IllegalStateException("Table definition changed since resolution; resubmit " + binding.model().model());
      var sources = graph.query(Observation.class, admitted).target(observation)
          .along(GraphModel.Relationship.AFFECTS).run(admitted);
      var byId = new java.util.HashMap<Long, Observation>();
      sources.forEach(source -> byId.put(source.getId(), source));
      var ordered = binding.sources().stream().map(byId::get).toList();
      return processor.compute(ordered, admitted, admitted::isInterrupted, binding.actuator(),
          (port, requested, grid) -> readTableCohort(observation, binding.objectObserver(),
              ordered.get(port), requested, grid, admitted));
    }, Thread::startVirtualThread));
  }

  org.integratedmodelling.klab.runtime.table.ObservationTableProcessor.Cohort readTableCohort(
      Observation table, Long observer, Observation witness, Observable requested, Observation grid,
      ServiceContextScope scope) {
    if (scope.getCurrentTransaction() != null)
      throw new IllegalStateException("Object tables require committed cohort discovery");
    if (witness == null || !witness.getObservable().getSemantics().isCollective())
      throw new IllegalStateException("Object table has no committed collective producer");
    long selectedObserver = scope.getObserver() == null ? 0 : scope.getObserver().getId();
    if (observer == null || observer != selectedObserver || scope.getContextObservation() == null
        || table.getParentId() != scope.getContextObservation().getId())
      throw new IllegalArgumentException("Read an object table in its original bearer and observer scope");
    var geometry = grid.getGeometry();
    var time = geometry.dimension(Geometry.Dimension.Type.TIME);
    if (time != null && time.size() > 1)
      throw new IllegalArgumentException("Object table geometry requires untimed or single-state support");
    var query = new Observation.NaiveBuilder(requested, scope).geometry(geometry).query().build();
    var completed = completedCohortReference(query, scope, activity ->
        activity.getMetadata().get(Metadata.IM_OBSERVER_SELECTION_ID) instanceof Number selected
            && selected.longValue() == observer);
    var sources = completed.getMetadata().get(Metadata.IM_QUERY_SOURCE_IDS);
    if (!(sources instanceof List<?> ids)
        || ids.stream().noneMatch(id -> id instanceof Number number && number.longValue() == witness.getId()))
      throw new IllegalStateException("Object table discovery changed; resubmit the table");
    var memberEligibility = new HashMap<List<String>, Boolean>();
    var members = classificationMembers(completed, geometry, scope, member ->
        memberEligibility.computeIfAbsent(java.util.Arrays.asList(member.getObservable().getUrn(),
                member.getObservable().getObserverSemantics() == null
                    ? null : member.getObservable().getObserverSemantics().getUrn()),
            meaning -> nativeMemberMatches(member, completed, scope)), true);
    return new org.integratedmodelling.klab.runtime.table.ObservationTableProcessor.Cohort(
        witness, ids.stream().map(id -> ((Number) id).longValue()).toList(), members);
  }

  @Override
  public String readValue(
      org.integratedmodelling.klab.api.data.StorageScan.Point point, ContextScope scope) {
    return org.integratedmodelling.klab.runtime.storage.StorageReads.text(point, scope);
  }

  static ObservationImpl qualityQueryResult(
      Observation source, Observation query, Geometry geometry) {
    if (source.getId() <= 0)
      throw new IllegalArgumentException("Quality query source must be committed");
    var result = queryResult(source, geometry, geometry, 1.0);
    result.setObservable(query.getObservable());
    result.mergeAnnotations(query);
    // Source histograms describe native values and support, not a mediated consumer view.
    result.setHistograms(Map.of());
    result.getMetadata().remove(org.integratedmodelling.klab.runtime.storage.StorageReads.RATE);
    if (query
        .getMetadata()
        .containsKey(org.integratedmodelling.klab.runtime.storage.StorageReads.RATE))
      result
          .getMetadata()
          .put(
              org.integratedmodelling.klab.runtime.storage.StorageReads.RATE,
              query
                  .getMetadata()
                  .get(org.integratedmodelling.klab.runtime.storage.StorageReads.RATE));
    if (source.getContextualizationData() != null) {
      var original = source.getContextualizationData();
      var copy = new ObservationImpl.ContextualizationDataImpl();
      copy.setAdapterId(original.getAdapterId());
      copy.setServiceId(original.getServiceId());
      copy.setServiceUrl(original.getServiceUrl());
      copy.setPersistent(original.isPersistent());
      copy.setParameters(
          org.integratedmodelling.klab.api.collections.Parameters.create(original.getParameters()));
      if (original.getNativeShardingStrategy() != null)
        copy.setNativeShardingStrategy(
            org.integratedmodelling.klab.api.data.StorageScan.Layout.of(
                    original.getNativeShardingStrategy())
                .strategy());
      result.setContextualizationData(copy);
    }
    result.getMetadata().put(Metadata.IM_QUERY_SOURCE_IDS, List.of(source.getId()));
    return result;
  }

  @Override
  public InputStream exportObservation(
      Observation observation,
      String mediaType,
      Parameters<String> parameters,
      ContextScope scope) {
    if (observation == null || observation.isEmpty() || observation.getId() < Observation.QUERY_ID)
      throw new IllegalArgumentException("An existing observation or query result is required");
    if (observation.getId() > 0)
      return exportAsset(
          observation.getUrn(), KlabAsset.KnowledgeClass.OBSERVATION, mediaType, parameters, scope);
    // Revalidate through the read-only query path. Never trust a client-supplied storage owner,
    // contextualization parameters or source IDs, and never resolve missing coverage.
    var view = query(observation, scope);
    if (view.isEmpty()) throw new IllegalArgumentException("The query view is no longer available");
    // An open card must not silently switch to a different source after focus or graph changes.
    if (!querySourceIds(observation).equals(querySourceIds(view)))
      throw new IllegalArgumentException("Query sources changed; submit the query again");
    return exportResolvedAsset(
        view, view.getUrn(), KlabAsset.KnowledgeClass.OBSERVATION, mediaType, parameters, scope);
  }

  private static Set<Long> querySourceIds(Observation observation) {
    Object value = observation.getMetadata().get(Metadata.IM_QUERY_SOURCE_IDS);
    if (!(value instanceof Collection<?> ids) || ids.isEmpty())
      throw new IllegalArgumentException("A query view requires durable source IDs");
    var result = new HashSet<Long>();
    for (Object id : ids) {
      if (!(id instanceof Number number) || number.longValue() <= 0)
        throw new IllegalArgumentException("Invalid query source ID");
      result.add(number.longValue());
    }
    return result;
  }

  static ObservationImpl queryResult(
      Observation source, Geometry actualGeometry, Geometry requestedGeometry, double coverage) {
    var result = new ObservationImpl();
    result.setId(Observation.QUERY_ID);
    result.setObservable(source.getObservable());
    result.mergeAnnotations(source);
    result.setName(source.getName());
    result.setUrn(source.getUrn());
    result.setGeometry(actualGeometry);
    result.setValue(source.getValue());
    result.setMetadata(Metadata.create(source.getMetadata()));
    result.getMetadata().remove(Metadata.IM_COMMIT);
    result.setHistograms(source.getHistograms());
    result.setEventTimestamps(new ArrayList<>(source.getEventTimestamps()));
    result.setContextualizationData(source.getContextualizationData());
    result.setNotifications(new ArrayList<>(source.getNotifications()));
    result.setResolvedCoverage(coverage);
    result.getMetadata().put(Metadata.IM_QUERY_COVERAGE, coverage);
    result
        .getMetadata()
        .put(
            Metadata.IM_QUERY_GEOMETRY,
            requestedGeometry == null ? null : requestedGeometry.encode());
    return result;
  }

  /**
   * Check if the passed cohort is the same as an upstream collective contextualization. If so, we
   * have set the cohort as metadata, so we just have to check the observable.
   *
   * @param currentTransaction
   * @param cohort
   * @return
   */
  private boolean isContextualizingCollective(
      DigitalTwin.Transaction currentTransaction, Cohort cohort) {
    var parent = currentTransaction.getParent();
    if (parent != null) {
      if (parent.getActivity().getType().isContextualization()) {
        // cohort is in the metadata only if the observable was a collective.
        //        var collectiveCohort =
        //            parent.getActivity().getMetadata().get(COLLECTIVE_COHORT_ID, Cohort.class);
        //        if (collectiveCohort != null) {
        //          return collectiveCohort.getObservable().equals(cohort.getObservable());
        //        }
      }
    }
    return false;
  }

  /**
   * Find an observation with the same identity as the given observation in the given cohort.
   *
   * @param observation
   * @param cohort
   * @param submissionScope
   * @return
   */
  private Observation checkIdentity(
      Observation observation, Cohort cohort, ServiceContextScope submissionScope) {
    //    var comparisonStrategy =
    //        reasoner.computeIdentificationStrategies(observation.getObservable(),
    // submissionScope);
    var identificationStrategy = defaultIdentificationStrategy;
    //    if (comparisonStrategy != null) {
    // TODO compile into identificationStrategy
    //    }

    /*
     * Child observations produced by an instantiator are submitted before the enclosing
     * transaction commits. They are therefore not visible through the knowledge-graph query yet,
     * even though they have already been linked to the cohort. Check those pending links first so
     * the identification strategy applies uniformly to individual submissions and collective
     * results.
     */
    var transaction = submissionScope.getCurrentTransaction();
    if (transaction != null) {
      var existing =
          findIdenticalMember(observation, transaction.outgoing(cohort), identificationStrategy);
      if (existing != null) {
        return existing;
      }
    }

    if (cohort.getId() < 0) {
      return null;
    }

    var graph = submissionScope.getDigitalTwin().getKnowledgeGraph();
    var members = graph.query(Observation.class, submissionScope)
        .source(cohort).along(GraphModel.Relationship.HAS_MEMBER);
    var parent = templateParent(submissionScope);
    if (parent != null && observation.getUrn() != null) {
      // Preserve named identity across the two catalogs in the same graph request.
      members = members.or(graph.query(Observation.class, submissionScope).where(
          GraphModel.Fields.URN, KnowledgeGraph.Query.Operator.EQUALS,
          ObservationImpl.catalogUrn(parent, observation.getUrn())));
    }
    for (var sibling : members.run(submissionScope)) {
      if (identificationStrategy.compare(observation, sibling) == 0) {
        return sibling;
      }
    }

    return null;
  }

  static int compareDefaultIdentity(Observation first, Observation second) {
    return Comparator.nullsFirst(String::compareTo)
        .compare(
            ObservationImpl.logicalUrn(first.getUrn()),
            ObservationImpl.logicalUrn(second.getUrn()));
  }

  static Observation findIdenticalMember(
      Observation observation,
      Collection<KnowledgeGraph.Link> cohortLinks,
      Comparator<Observation> identificationStrategy) {
    for (var link : cohortLinks) {
      if (link.type() == GraphModel.Relationship.HAS_MEMBER
          && link.target() instanceof Observation sibling
          && identificationStrategy.compare(observation, sibling) == 0) {
        return sibling;
      }
    }
    return null;
  }

  /**
   * Called after local compilation, before commit emits ActivityFinished. Do not copy arbitrary
   * metadata.
   */
  static void attachResolutionDiagnostics(Dataflow dataflow, Activity resolution) {
    if (dataflow.getMetadata() == null || resolution.getType() != Activity.Type.RESOLUTION) return;
    var value = dataflow.getMetadata().get(Metadata.IM_RESOLUTION_GRAPH);
    if (value instanceof org.integratedmodelling.klab.api.documentation.FlowChart chart) {
      chart.validate();
      resolution.getMetadata().put(Metadata.IM_RESOLUTION_GRAPH, chart);
    }
  }

  @Override
  public org.integratedmodelling.klab.api.digitaltwin.GridAlignment configureGrid(
      String definitionUrn, ContextScope scope) {
    if (definitionUrn == null || definitionUrn.isBlank())
      throw new IllegalArgumentException("Missing grid definition URN");
    if (!(scope instanceof ServiceContextScope context))
      throw new IllegalArgumentException("Grid configuration requires a runtime context");
    return configureGrid(definitionUrn, context, () ->
        org.integratedmodelling.klab.runtime.scale.space.GridAlignmentSupport.resolve(definitionUrn, context));
  }

  org.integratedmodelling.klab.api.digitaltwin.GridAlignment configureDeploymentGrid(
      org.integratedmodelling.klab.api.digitaltwin.GridAlignment grid,
      ServiceContextScope context) {
    return configureGrid(grid.definitionUrn(), context, () -> grid);
  }

  private org.integratedmodelling.klab.api.digitaltwin.GridAlignment configureGrid(
      String definitionUrn, ServiceContextScope context,
      java.util.function.Supplier<org.integratedmodelling.klab.api.digitaltwin.GridAlignment> resolve) {
    synchronized (context.getData()) {
      var existing = context.getConfiguration().getGridAlignment();
      if (existing != null) {
        if (!existing.definitionUrn().equals(definitionUrn))
          throw new IllegalStateException("A digital twin supports only one grid instruction");
        return existing;
      }
      if (Boolean.TRUE.equals(context.getData().get("klab.grid.observationsStarted")))
        throw new IllegalStateException("Install a grid before making observations");
      var grid = resolve.get();
      grid = ((KnowledgeGraphNeo4j) context.getDigitalTwin().getKnowledgeGraph()).installGrid(grid);
      ((org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl)
              context.getConfiguration())
          .setGridAlignment(grid);
      ((org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl)
              context.getDigitalTwin().getOptions())
          .setGridAlignment(grid);
      context
          .getData()
          .put(org.integratedmodelling.klab.api.digitaltwin.GridAlignment.SCOPE_KEY, grid);
      for (String warning : grid.emittedWarnings()) context.warn(warning);
      return grid;
    }
  }

  private void alignObservation(Observation observation, ContextScope scope) {
    if (observation.getId() > 0
        || observation.getId() == Observation.QUERY_ID
        || observation.isEmpty()) return;
    if (scope instanceof ServiceContextScope context
        && observation instanceof ObservationImpl mutable) {
      // The implicit user agent has no spatial cells; allow installing a grid in a fresh IDE twin.
      if (Boolean.TRUE.equals(
              observation
                  .getMetadata()
                  .get(org.integratedmodelling.klab.api.knowledge.DefaultObserver.AUTOMATIC))
          && observation.getGeometry() != null
          && observation.getGeometry().isUniversal()) return;
      synchronized (context.getData()) {
        if (!Boolean.TRUE.equals(context.getData().get("klab.grid.observationsStarted"))) {
          var grid =
              ((KnowledgeGraphNeo4j) context.getDigitalTwin().getKnowledgeGraph()).sealGrid();
          ((org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl)
                  context.getConfiguration())
              .setGridAlignment(grid);
          ((org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl)
                  context.getDigitalTwin().getOptions())
              .setGridAlignment(grid);
          if (grid != null)
            context
                .getData()
                .put(org.integratedmodelling.klab.api.digitaltwin.GridAlignment.SCOPE_KEY, grid);
          context.getData().put("klab.grid.observationsStarted", true);
        }
        mutable.setGeometry(
            org.integratedmodelling.klab.runtime.scale.space.GridAlignmentSupport.alignGeometry(
                observation.getGeometry(), context.getConfiguration().getGridAlignment()));
      }
    }
  }

  @Override
  public Observation register(Observation observation, ContextScope scope) {
    if (scope instanceof ServiceContextScope projected && projected.isProjected()) throw ProjectionGraph.readOnly();

    if (observation.getObservable() != null
        && observation.getObservable().getContextualization() != null
        && observation.getObservable().getContextualization().modifiesExistingObservations()) {
      throw new IllegalArgumentException(
          "Semantic-update directives are Dataflow operations, not observations");
    }
    if (observation.getId() == Observation.QUERY_ID
        || observation.getId() > 0
        || observation.isEmpty()) {
      return observation;
    }

    alignObservation(observation, scope);
    if (observation.getObservable().is(SemanticType.QUALITY)
        && observation.getMetadata().containsKey(org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan.INPUT_REQUEST)) {
      var existing = scope.getObservation(observation);
      observation.getMetadata().remove(org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan.INPUT_REQUEST);
      if (existing != null && existing.getId() > 0) return existing;
    }

    var mayExistInCohort =
        SemanticType.isEnumerableSubstantial(observation.getObservable().getSemantics().getType())
            && !observation.getObservable().getSemantics().isCollective();

    if (observation instanceof ObservationImpl observationImpl
        && scope instanceof ServiceContextScope serviceContextScope) {

      // TODO this will need to be more sophisticated re: contextualization when looking for events
      //  and relationships

      if (mayExistInCohort) {
        /*
         * Query for the object's identity within the cohort. Cohorts are durable context-catalog
         * assets, not products of an individual observation transaction, so the first lookup must
         * create one even when registration precedes creation of the submission transaction.
         */
        var cohort = getCohortFor(observation.getObservable(), scope, true);
        if (cohort != null) {
          var existing = checkIdentity(observation, cohort, serviceContextScope);
          if (existing != null) {
            ConnectionSupport.checkIdentity(existing, observation, scope);
            return existing;
          }
        } else {
          /*
           * Compatibility for observations committed by versions that failed to create cohorts:
           * those root observations were linked directly to the context. Do not duplicate them.
           * Cohort repair remains a separate graph-migration operation.
           */
          var existing = scope.getObservation(observation);
          if (existing != null && existing.getId() > 0) {
            return existing;
          }
        }
      }

      if (observation.getId() == Observation.UNASSIGNED_ID) {
        observationImpl.setId(serviceContextScope.getNextObservationId());
      }

      serviceContextScope.registerProvisionalObservation(observation);

      return observation;
    }

    throw new KlabInternalErrorException(
        "RuntimeService::register() called with unexpected scope implementation");
  }

  @Override
  public org.integratedmodelling.klab.api.actors.Agent getContextAgent(ContextScope scope) {
    if (!(scope instanceof ServiceContextScope requester) || !(scope.getDigitalTwin() instanceof DigitalTwinImpl twin)) return null;
    return twin.observationAgent(org.integratedmodelling.klab.services.runtime.neo4j.ObservationBindingStore.CONTEXT, requester);
  }

  @Override
  public org.integratedmodelling.klab.api.actors.Agent getObservationAgent(long observationId, ContextScope scope) {
    if (observationId <= 0 || !(scope instanceof ServiceContextScope requester)
        || !(scope.getDigitalTwin() instanceof DigitalTwinImpl twin)) return null;
    return twin.observationAgent(observationId, requester);
  }

  @Override
  public org.integratedmodelling.klab.api.actors.Agent createAgent(
      KActorsBehavior behavior,
      String suggestedAgentName,
      Collection<RuntimeAgent.CompilationOptions> options,
      UserScope scope) {
    return compileAndRunAgent(behavior, suggestedAgentName, options, scope);
  }

  @Override
  public org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.Source twinWebSource(
      String twinId, UserScope viewer) {
    if (viewer == null || viewer.getUser() == null || viewer.getUser().isAnonymous())
      throw new org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException("Twin unavailable");
    var configuration = getConfiguration(twinId, viewer);
    if (configuration == null)
      throw new org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException("Twin unavailable");
    var source = configuration instanceof ConfigurationImpl implementation
        ? implementation.deploymentSource() : null;
    if (source != null && source.pending())
      throw new org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException("Twin unavailable");
    return source;
  }

  @Override
  public org.integratedmodelling.klab.api.actors.Agent createTwinApplication(
      String twinId, KActorsBehavior behavior, UserScope viewer) {
    var configuration = DigitalTwin.Configuration.builder().id(twinId).build();
    var connection = connectContext(configuration, viewer);
    var source = connection != null && connection.getConfiguration() instanceof ConfigurationImpl impl
        ? impl.deploymentSource() : null;
    var app = source == null || source.pending() ? null : source.webApplication();
    if (app == null || !app.urn().equals(behavior.getUrn())
        || !app.project().equals(behavior.getProjectName())
        || !org.integratedmodelling.klab.services.application.ui.UiApplicationLauncher.isWebApplication(behavior)) {
      throw new org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException("Twin application unavailable");
    }
    return compileAndRunAgent(behavior, behavior.getUrn(),
        Set.of(RuntimeAgent.CompilationOptions.DO_NOT_START), connection, true);
  }

  /**
   * Util to ensure that the agent is a serializable AgentImpl.
   *
   * @param agent
   * @return
   */
  public static AgentImpl adaptAgent(org.integratedmodelling.klab.api.actors.Agent agent) {

    if (agent instanceof AgentImpl agent1) {
      return agent1;
    }
    var ret = new AgentImpl();
    ret.setBehaviorUrn(agent.getBehaviorUrn());
    ret.setViable(agent.isViable());
    ret.setUrn(agent.getUrn());
    ret.setName(agent.getName());
    ret.setAlive(agent.isAlive());
    ret.setHandledMessageClasses(agent.getHandledMessageClasses());
    if (agent instanceof AgentRegistry.ManagedAgent managedAgent) {
      ret.setJavaCode(managedAgent.getJavaCode());
      ret.setObservationId(managedAgent.getObservationId());
      ret.setStartedAt(managedAgent.getStartedAt());
      ret.setLastActivityAt(managedAgent.getLastActivityAt());
      ret.setMessagingConnected(managedAgent.isMessagingConnected());
      ret.setScopeId(managedAgent.getScopeId());
    }

    return ret;
  }

  /**
   * Produce a ClientAgent which can be serialized for JSON transmission. The agent manager will
   * store a ServiceAgent peer.
   *
   * @param behavior
   * @param suggestedAgentName
   * @param options
   * @param scope
   * @return
   */
  private org.integratedmodelling.klab.api.actors.Agent compileAndRunAgent(
      KActorsBehavior behavior,
      String suggestedAgentName,
      Collection<RuntimeAgent.CompilationOptions> options,
      UserScope scope) {
    return compileAndRunAgent(behavior, suggestedAgentName, options, scope, false);
  }

  private org.integratedmodelling.klab.api.actors.Agent compileAndRunAgent(
      KActorsBehavior behavior,
      String suggestedAgentName,
      Collection<RuntimeAgent.CompilationOptions> options,
      UserScope scope,
      boolean existingTwin) {
    var requestedOptions =
        options == null
            ? java.util.Set.<RuntimeAgent.CompilationOptions>of()
            : java.util.Set.copyOf(options);
    var creation =
        existingTwin ? new AgentCreationScope(scope, null) : selectAgentCreationScope(
            behavior,
            suggestedAgentName,
            scope,
            requestedOptions.contains(RuntimeAgent.CompilationOptions.DO_NOT_COMPILE_JAVA));
    var creationScope = creation.scope();
    var ownedSession = creation.ownedSession();

    var request = new AgentImpl();
    request.setBehaviorUrn(behavior.getUrn());
    request.setName(suggestedAgentName);
    var observation = representedObservation(behavior, requestedOptions, creationScope);
    if (observation != null)
      org.integratedmodelling.klab.api.knowledge.ObservationBehavior.requireCompatible(behavior, observation);

    var environment =
        existingTwin ? AgentCompiler.runtimeEnvironment(getComponentRegistry(), creationScope)
            : agentCompilerEnvironments.computeIfAbsent(
            creationScope,
            ignored -> AgentCompiler.runtimeEnvironment(getComponentRegistry(), creationScope));

    org.integratedmodelling.klab.api.actors.Agent ret;
    try {
      ret =
          AgentRegistry.INSTANCE.getOrCreateAgent(
              request,
              behavior,
              creationScope,
              observation,
              environment.validator(),
              environment.resolver(),
              requestedOptions.toArray(RuntimeAgent.CompilationOptions[]::new));
    } catch (Throwable failure) {
      if (ownedSession != null) {
        releaseAgentSession(ownedSession);
      }
      if (failure instanceof RuntimeException runtimeFailure) {
        throw runtimeFailure;
      }
      if (failure instanceof Error error) {
        throw error;
      }
      throw new KlabInternalErrorException(failure);
    }

    Runnable releaseOwnedSession = null;
    if (ownedSession != null) {
      var released = new AtomicBoolean(false);
      releaseOwnedSession =
          () -> {
            if (released.compareAndSet(false, true) && !releaseAgentSession(ownedSession)) {
              Logging.INSTANCE.warn("Cannot release agent-owned session " + ownedSession.getId());
            }
          };
      var runtime = AgentRegistry.INSTANCE.getRuntimeAgent(ret.getUrn());
      if (ret.isViable() && runtime instanceof RuntimeAgentBase runtimeAgent) {
        runtimeAgent.onTermination(releaseOwnedSession);
      } else {
        releaseOwnedSession.run();
      }
    }

    if (!requestedOptions.contains(RuntimeAgent.CompilationOptions.DO_NOT_COMPILE_JAVA)
        && !requestedOptions.contains(RuntimeAgent.CompilationOptions.DO_NOT_START)
        && ret.isViable()) {
      if (!ret.start() && releaseOwnedSession != null) {
        releaseOwnedSession.run();
      }
    }

    return ret;
  }

  private record AgentCreationScope(UserScope scope, ServiceSessionScope ownedSession) {}

  private AgentCreationScope selectAgentCreationScope(
      KActorsBehavior behavior,
      String suggestedAgentName,
      UserScope requestScope,
      boolean compileOnly) {
    Objects.requireNonNull(behavior, "behavior");
    Objects.requireNonNull(requestScope, "scope");
    if (behavior.getBehaviorType() == KActorsBehavior.Type.COMPONENT
        || behavior.getBehaviorType() == KActorsBehavior.Type.TRAIT) {
      throw new KlabIllegalArgumentException(
          behavior.getBehaviorType()
              + " behaviors cannot be created as independent runtime agents");
    }
    if (behavior.getBehaviorType() == KActorsBehavior.Type.USER) {
      return new AgentCreationScope(rootServiceUserScope(requestScope), null);
    }
    if (compileOnly
        || (behavior.getBehaviorType() != KActorsBehavior.Type.SCRIPT
            && behavior.getBehaviorType() != KActorsBehavior.Type.APP
            && behavior.getBehaviorType() != KActorsBehavior.Type.UNITTEST)) {
      return new AgentCreationScope(requestScope, null);
    }

    ServiceUserScope userScope = rootServiceUserScope(requestScope);

    var session = new ServiceSessionScope(userScope);
    String userId = userScope.getId();
    session.setId(
        (userId == null || userId.isBlank() ? "agent" : userId.replace('.', '_'))
            + "_agent-"
            + Utils.Names.shortUUID());
    session.setName(
        suggestedAgentName == null || suggestedAgentName.isBlank()
            ? behavior.getUrn()
            : suggestedAgentName);
    session.setHostServiceId(serviceId());
    session.setStatus(Scope.Status.WAITING);
    declareSessionScope(session, userScope, behavior);
    instrumentAgentSession(session, userScope);
    return new AgentCreationScope(session, session);
  }

  /**
   * Agent-owned sessions are monitored by default. Keeping the instrumentation here, where these
   * sessions are exclusively created, allows a future compilation option to select an
   * uninstrumented batch execution without changing ordinary session creation.
   */
  private void instrumentAgentSession(ServiceSessionScope session, ServiceUserScope userScope) {
    var federation = Klab.INSTANCE.getFederationData(userScope.getUser());
    if (federation == null || federation.getBroker() == null || federation.getBroker().isBlank()) {
      return;
    }
    session.setupMessaging(federation, session.getId(), session.defaultQueues());
  }

  private ServiceUserScope rootServiceUserScope(UserScope requestScope) {
    ServiceUserScope userScope =
        requestScope.getType() == Scope.Type.USER && requestScope instanceof ServiceUserScope user
            ? user
            : requestScope.getParentScope(Scope.Type.USER, ServiceUserScope.class);
    if (userScope == null || userScope.getType() != Scope.Type.USER) {
      throw new KlabInternalErrorException(
          "Cannot trace a legitimate root service user scope for agent creation");
    }
    return userScope;
  }

  private boolean releaseAgentSession(ServiceSessionScope session) {
    return releaseSession(session, true);
  }

  private Observation representedObservation(
      KActorsBehavior behavior, Set<RuntimeAgent.CompilationOptions> options, UserScope scope) {
    if (options.contains(RuntimeAgent.CompilationOptions.DO_NOT_BIND_OBSERVATION)
        || !(scope instanceof ContextScope contextScope)) {
      return null;
    }
    var observation = contextScope.getContextObservation();
    if (observation == null) {
      return null;
    }
    return switch (behavior.getBehaviorType()) {
      case BEHAVIOR, TASK -> observation;
      default -> null;
    };
  }

  /**
   * Find the cohort for the passed observation and optionally create it if missing. Missing cohorts
   * are committed in their own knowledge-graph transaction: they are durable context-catalog assets
   * and remain valid (and possibly empty) if the observation submission subsequently fails.
   *
   * @param observable
   * @param scope
   * @param addCohortIfMissing
   * @return the (existing or newly created) cohort
   */
  public Cohort getCohortFor(Semantics observable, ContextScope scope, boolean addCohortIfMissing) {
    return cohortFor(observable, scope, addCohortIfMissing, false);
  }

  /** A detected root-level configuration has its own catalogue; dependent configurations do not. */
  public Cohort getConfigurationCohortFor(
      Semantics observable, ContextScope scope, boolean addCohortIfMissing) {
    if (observable == null
        || !observable.is(SemanticType.CONFIGURATION)
        || observable.asConcept().isCollective())
      throw new IllegalArgumentException("A singular configuration meaning is required");
    return cohortFor(observable, scope, addCohortIfMissing, true);
  }

  private static String templateParent(ContextScope scope) {
    return scope.getConfiguration() instanceof ConfigurationImpl config && config.deploymentSource() != null
        ? config.deploymentSource().parentId() : null;
  }

  private static List<Cohort> matchingCohorts(KnowledgeGraph graph, ContextScope scope,
      String observable, boolean writable) {
    var candidates = graph.query(Cohort.class, scope).source(RuntimeAsset.CONTEXT_ASSET)
        .along(GraphModel.Relationship.HAS_CHILD)
        .where(GraphModel.Cohort.OBSERVABLE_FIELD, KnowledgeGraph.Query.Operator.EQUALS, observable)
        .run(scope);
    if (!writable) return candidates;
    return candidates.stream().filter(cohort -> !cohort.isInherited()).toList();
  }

  private Cohort cohortFor(
      Semantics observable,
      ContextScope scope,
      boolean addCohortIfMissing,
      boolean configurationRoot) {

    var needsCohort = configurationRoot || requiresCohort(observable);

    if (needsCohort) {

      var reasoner = scope.getService(Reasoner.class);
      var cohortObservable =
          configurationRoot
              ? observable.asConcept()
              : reasoner.baseSubstantialType(observable, scope);
      if (cohortObservable == null
          || cohortObservable.is(SemanticType.NOTHING)
          || !configurationRoot
              && !SemanticType.isEnumerableSubstantial(cohortObservable.getType())) {
        Logging.INSTANCE.warn(
            "Reasoner returned an invalid base substantial type for cohort {}; using the original semantics",
            observable.getUrn());
        cohortObservable = observable.asConcept();
      }
      if (cohortObservable.isCollective()) {
        cohortObservable = cohortObservable.singular();
      }
      var canonicalCohortObservable = cohortObservable;

      boolean writable = addCohortIfMissing && templateParent(scope) != null;
      // local uncommitted
      for (var transaction = scope.getCurrentTransaction();
          transaction != null;
          transaction = transaction.getParent()) {
        var existing =
            transaction.assets().stream()
                .filter(
                    a ->
                        a instanceof Cohort cohort
                            && (!writable || !cohort.isInherited())
                            && cohort
                                .getObservable()
                                .getUrn()
                                .equals(canonicalCohortObservable.getUrn()))
                .findFirst()
                .orElse(null);

        if (existing != null) {
          return (Cohort) existing;
        }
      }

      var knowledgeGraph = scope.getDigitalTwin().getKnowledgeGraph();
      var result = matchingCohorts(knowledgeGraph, scope, canonicalCohortObservable.getUrn(), writable);

      if (result.isEmpty() && !configurationRoot) {
        /*
         * Compatibility with cohorts stored using a non-canonical observable by older reasoner
         * implementations. Re-normalize their observable now and reuse the matching cohort rather
         * than creating a parallel cohort for the same substantial category.
         */
        result =
            knowledgeGraph
                .query(Cohort.class, scope)
                .source(RuntimeAsset.CONTEXT_ASSET)
                .along(GraphModel.Relationship.HAS_CHILD)
                .run(scope)
                .stream()
                .filter(
                    cohort -> {
                      if (writable && cohort.isInherited()) return false;
                      var existingBase =
                          reasoner.baseSubstantialType(
                              cohort.getObservable().getSemantics(), scope);
                      return existingBase != null
                          && !existingBase.is(SemanticType.NOTHING)
                          && canonicalCohortObservable.getUrn().equals(existingBase.getUrn());
                    })
                .toList();
        if (!result.isEmpty()) {
          Logging.INSTANCE.warn(
              "Reusing cohort {} stored under non-canonical observable {} instead of {}",
              result.getFirst().getId(),
              result.getFirst().getObservable().getUrn(),
              canonicalCohortObservable.getUrn());
        }
      }

      if (result.isEmpty()) {

        if (addCohortIfMissing) {
          /*
           * Registration can run before the observation transaction exists. Serialize creation on
           * this context's graph, recheck after acquiring the lock, then atomically store and link
           * the cohort in an independent KG transaction. It must not be rolled back merely because
           * the observation that first required it later fails.
           */
          synchronized (knowledgeGraph) {
            result = matchingCohorts(knowledgeGraph, scope, canonicalCohortObservable.getUrn(), writable);
            if (!result.isEmpty()) {
              return result.getFirst();
            }

            try (var transaction = knowledgeGraph.createTransaction(scope)) {
              storeNewCohort(canonicalCohortObservable, transaction);
            } catch (Exception e) {
              throw new KlabIllegalStateException(e);
            }

            result = matchingCohorts(knowledgeGraph, scope, canonicalCohortObservable.getUrn(), writable);
            if (result.isEmpty()) {
              throw new KlabIllegalStateException(
                  "Cohort transaction completed without persisting "
                      + canonicalCohortObservable.getUrn());
            }
            return result.getFirst();
          }
        }
      } else {
        return result.getFirst();
      }
    }
    return null;
  }

  static Cohort storeNewCohort(
      Semantics canonicalCohortObservable, KnowledgeGraph.Transaction transaction) {
    var cohort = new CohortImpl();
    cohort.setObservable(Observable.promote(canonicalCohortObservable));
    cohort.setChildrenCount(0);
    transaction.store(cohort);
    transaction.link(RuntimeAsset.CONTEXT_ASSET, cohort, GraphModel.Relationship.HAS_CHILD);
    return cohort;
  }

  static boolean requiresCohort(Semantics semantics) {
    return semantics != null
        && semantics.asConcept() != null
        && !semantics.asConcept().isCollective()
        && SemanticType.isEnumerableSubstantial(semantics.asConcept().getType());
  }

  private void publishContextualization(
      Observation observation, ServiceContextScope resolutionScope) {
    if (observation.getContextualizationData().isPersistent()) {
      resolutionScope.getService(Resolver.class).submitResource(observation, resolutionScope);
    }
  }

  private CompletableFuture<Dataflow> createPredefinedDataflow(
      Observation.ContextualizationData predefinedContextualization,
      Observation observation,
      ContextScope scope) {

    var ret = new DataflowImpl();
    ret.setChildrenCount(1);

    var actuator = new ActuatorImpl();
    actuator.setObservation(observation);
    actuator.setId(observation.getId());
    actuator.setActuatorType(Actuator.Type.OBSERVE);
    actuator
        .getComputation()
        .add(
            new ServiceCallImpl(
                CoreFunctor.ADAPTER_RESOLVER.getServiceCallName(),
                "value",
                predefinedContextualization));

    ret.getComputation().add(actuator);

    return CompletableFuture.completedFuture(ret);
  }

  /**
   * Internal semantic-update path: never registers a characterization directive as an observation.
   */
  public Dataflow.ResolutionOutcome characterizeConsequence(
      Observation recipient,
      org.integratedmodelling.klab.api.knowledge.Observable requested,
      ServiceContextScope admitted)
      throws InterruptedException {
    return ConsequenceCharacterizationLifecycle.run(this, recipient, requested, admitted);
  }

  void characterizePending(
      List<MemberClassifierExecutor.PendingAttribution> pending, ServiceContextScope scope) {
    CharacterizationLifecycle.run(pending, scope, this);
  }

  void executeCharacterization(
      Dataflow plan, Observation member, Scheduler.Event event, ServiceContextScope scope) {
    for (var node : plan.getComputation()) {
      if (node.getContextualization() != Contextualization.CHARACTERIZATION
          || node.getActuatorType() != Actuator.Type.UPDATE
          || node.getTargetBindings().size() != 1
          || node.getTargetBindings().getFirst().getKind()
              != Actuator.TargetBinding.Kind.OBSERVATION
          || node.getTargetBindings().getFirst().getTarget() == null
          || node.getTargetBindings().getFirst().getTarget().getId() != member.getId())
        throw new IllegalArgumentException("Characterization requires an UPDATE root");
      var compiled = new CompiledDataflow(this, member, scope, plan);
      if (!compiled.compile(node)
          || !compiled.store((DigitalTwinImpl.TransactionImpl) scope.getCurrentTransaction()))
        throw new IllegalStateException("Cannot compile characterization plan");
      scope.getCurrentTransaction().registerExecutors();
      if (!compiled.executeRoot(member.getGeometry(), event, scope))
        throw new IllegalStateException("Characterization execution failed");
    }
  }

  Observation executeClassifierProducer(
      Actuator plan, Geometry support, ServiceContextScope parent) {
    return executeClassifierProducer(plan, support, parent, false);
  }

  /** Verified selection discovery can contribute a distinct fragment of the same producer. */
  Observation executeSelectionProducer(
      Actuator plan, Geometry support, ServiceContextScope parent) {
    return executeClassifierProducer(plan, support, parent, true);
  }

  private Observation executeClassifierProducer(
      Actuator plan, Geometry support, ServiceContextScope parent, boolean selectionFragment) {
    checkSubmissionCancellation(parent);
    if (plan.getActuatorType() == Actuator.Type.REFERENCE)
      throw new UnsupportedOperationException(
          "Persistent producer reuse needs a completion certificate");
    if (plan.getExecutionRole() != Actuator.ExecutionRole.INITIALIZATION
        || plan.getObservation() == null)
      throw new UnsupportedOperationException(
          "Classifier member producer must be an INIT observation");
    var producer = register(plan.getObservation(), parent);
    if (producer instanceof ObservationImpl mutable)
      mutable.setParentId(
          parent.getContextObservation() == null ? 0 : parent.getContextObservation().getId());
    ((org.integratedmodelling.common.runtime.ActuatorImpl) plan).setObservation(producer);
    ((org.integratedmodelling.common.runtime.ActuatorImpl) plan).setId(producer.getId());
    var activity =
        Activity.of(
            Activity.Type.RESOLUTION, parent.getActivity(), "Classifier member producer plan");
    var execution = parent.executing(activity, null, producer);
    var tx = execution.getCurrentTransaction();
    var cohort = getCohortFor(producer.getObservable().getSemantics().singular(), execution, true);
    if (cohort == null || !producer.getObservable().getSemantics().isCollective())
      throw new IllegalArgumentException("Classifier requires a collective native producer");
    captureSelectionBaseline(producer.getObservable(), execution);
    tx.link(
        parent.getContextObservation() == null
            ? RuntimeAsset.CONTEXT_ASSET
            : parent.getContextObservation(),
        producer,
        GraphModel.Relationship.HAS_CHILD);
    tx.link(producer, cohort, GraphModel.Relationship.CONTRIBUTED_TO);
    tx.checkCohortGeometry(cohort, producer.getGeometry());
    var dataflow = new org.integratedmodelling.common.runtime.DataflowImpl();
    dataflow.setCoverage(support);
    dataflow.getComputation().add(plan);
    if (!compile(producer, dataflow, execution) || execution.commit() < 0)
      throw new IllegalStateException("Classifier producer compilation failed");
    parent.getCurrentTransaction().registerExecutors();
    var scheduler = parent.getDigitalTwin().getScheduler();
    boolean success =
        selectionFragment
            ? scheduler
                    instanceof
                    org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler
                            .SchedulerImpl
                        nativeScheduler
                && nativeScheduler.executeCollectiveContribution(producer, support, parent)
            : scheduler.executeDependency(
                producer, support, Scheduler.Event.initialization(), parent);
    if (!success) throw new IllegalStateException("Classifier member producer execution failed");
    checkSubmissionCancellation(parent);
    return producer;
  }

  /** Install only server-owned handlers. Clients never issue consequence evidence. */
  public void installConsequenceHandlers(
      org.integratedmodelling.klab.services.runtime.digitaltwin.ConsequenceEngine engine,
      org.integratedmodelling.klab.services.runtime.digitaltwin.ResolutionCycles cycles) {
    Objects.requireNonNull(engine);
    Objects.requireNonNull(cycles);
    var configurations =
        new org.integratedmodelling.klab.services.runtime.digitaltwin.DefaultConfigurationBackend(
            this, cycles::require, this::completeConfigurationDetection);
    var roles =
        new org.integratedmodelling.klab.services.runtime.digitaltwin.DefaultRoleConsequenceRuntime(
            this, cycles::require, null);
    engine.register(
        org.integratedmodelling.klab.api.digitaltwin.Consequence.Kind.CONFIGURATION_DETECTION,
        configurations);
    engine.register(
        org.integratedmodelling.klab.api.digitaltwin.Consequence.Kind.ROLE_CONFERRAL,
        new org.integratedmodelling.klab.services.runtime.digitaltwin.RoleConferralHandler(roles));
    engine.register(
        org.integratedmodelling.klab.api.digitaltwin.Consequence.Kind.ROLE_IMPLICATION,
        new org.integratedmodelling.klab.services.runtime.digitaltwin.RoleImplicationHandler(
            roles));
  }

  /**
   * Private completion capability supplied to this Runtime's concrete detector, not an API
   * accepting a caller's assertion that a semantic request accounts for an execution. The fixed
   * detector has captured and guarded every consumed native input, inherited actual source-model
   * and attribution closure, and admitted the authored rule before reaching this continuation.
   */
  private void completeConfigurationDetection(
      DigitalTwinImpl.TransactionImpl transaction,
      List<Observation> configurations,
      List<
              org.integratedmodelling.klab.services.runtime.digitaltwin
                  .GuardedConfigurationPublisher.Prepared>
          prepared,
      List<
              org.integratedmodelling.klab.services.runtime.digitaltwin
                  .ConfigurationConsequenceRuntime.Update>
          updates,
      List<
              org.integratedmodelling.klab.services.runtime.digitaltwin
                  .GuardedConfigurationPublisher.Birth>
          births,
      ServiceContextScope requested) {
    if (!(requested.getDigitalTwin() instanceof DigitalTwinImpl twin))
      throw new SecurityException("Configuration completion requires its local twin");
    var execution = twin.getResolutionCycles().require(requested);
    var cause = execution.getConsequenceCause();
    var activity = transaction.getActivity();
    if (execution.getCurrentTransaction() != transaction
        || transaction.isFailed()
        || cause == null
        || cause.kind()
            != org.integratedmodelling.klab.api.digitaltwin.Consequence.Kind.CONFIGURATION_DETECTION
        || activity == null
        || activity.getType() != Activity.Type.DETECTION
        || !transaction.ownsExecutionActivity(activity)
        || configurations.isEmpty()
        || configurations.size() != prepared.size()
        || configurations.size() != updates.size() + births.size())
      throw new SecurityException("Configuration completion is not the owned detection attempt");
    var collector = new SemanticExecutionEvidence.Collector();
    collector.scope(execution);
    var identities = new HashSet<Long>();
    for (int n = 0; n < configurations.size(); n++) {
      var target = configurations.get(n);
      var preparation = prepared.get(n);
      if (!identities.add(target.getId())
          || !(preparation.receipt() instanceof ConfigurationPreparation receipt))
        throw new SecurityException("Configuration preparation receipt missing or duplicated");
      receipt.require(this, target, execution);
      if (!preparation.status().name().equals(receipt.status().name())
          || receipt.status() == ConfigurationPreparation.Status.DEFERRED)
        throw new SecurityException("Configuration explanation has not completed admission");
      if (receipt.status() == ConfigurationPreparation.Status.READY) {
        if (preparation.support() == null
            || !preparation.support().encode().equals(receipt.support().encode()))
          throw new SecurityException("Configuration explanation support differs from preparation");
        receipt.requireScientificCompletion(target, execution);
        if (receipt.initialCharacterization()) {
          target
              .getMetadata()
              .put(CONFIGURATION_SCIENTIFIC_INITIALIZED, CONFIGURATION_INITIALIZATION_VERSION);
          transaction.update(target);
        }
      }
      collector.observation(transaction.readObservation(target));
    }
    var authorities =
        new ArrayList<
            org.integratedmodelling.klab.services.runtime.digitaltwin
                .ConfigurationConsequenceRuntime.AuthorityReceipt>();
    updates.forEach(update -> authorities.addAll(update.authorities()));
    births.forEach(birth -> authorities.addAll(birth.authorities()));
    if (authorities.isEmpty())
      throw new SecurityException("Configuration source accounting is absent");
    for (var authority : authorities) {
      if (authority
          instanceof
          org.integratedmodelling.klab.services.runtime.digitaltwin.ConfigurationConsequenceRuntime
                  .SourceReceipt
              source)
        accountConfigurationInputs(
            collector, source.admissionRequest(), source.admissionWitness(), execution);
      else if (authority
          instanceof
          org.integratedmodelling.klab.services.runtime.digitaltwin.ConfigurationConsequenceRuntime
                  .AffectsReceipt
              affected)
        accountConfigurationInputs(collector, affected.request(), affected.witness(), execution);
      else throw new SecurityException("Unknown configuration accounting authority");
    }
    collector.activityChildren(activity, execution);
    if (execution.isInterrupted()) collector.unknown();
    var evidence = collector.finish(execution);
    if (!evidence.complete() || !SemanticExecutionEvidence.completeWitness(evidence.witness()))
      throw new IllegalStateException("Configuration detection execution accounting is incomplete");
    activity
        .getMetadata()
        .put(
            org.integratedmodelling.klab.api.knowledge.SemanticEvidenceBinding.DATA_KEY,
            Utils.Json.asString(evidence));
    transaction.update(activity);
  }

  private void accountConfigurationInputs(
      SemanticExecutionEvidence.Collector collector,
      org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyRequest request,
      org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness previous,
      ServiceContextScope scope) {
    var cycle = Objects.requireNonNull(scope.getResolutionCycleBinding()).semanticBinding();
    if (cycle == null
        || request == null
        || previous == null
        || request.obligations().isEmpty()
        || !Objects.equals(request.expectedServiceId(), cycle.reasonerServiceId())
        || request.expectedKnowledgeRevision() != cycle.knowledgeRevision()
        || !Objects.equals(request.expectedBaseFingerprint(), cycle.semanticFingerprint())
        || !request.inputHash().equals(previous.inputHash()))
      throw new SecurityException(
          "Configuration input accounting belongs to another semantic view");
    var current = scope.getService(Reasoner.class).semanticDependencies(request, scope);
    if (!SemanticExecutionEvidence.completeWitness(current)
        || !Objects.equals(current.serviceId(), request.expectedServiceId())
        || current.knowledgeRevision() != request.expectedKnowledgeRevision()
        || !Objects.equals(current.baseFingerprint(), request.expectedBaseFingerprint())
        || !request.inputHash().equals(current.inputHash())
        || !org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness
            .revalidates(previous, current))
      throw new IllegalStateException(
          "Configuration original input/model accounting no longer validates");
    request.obligations().forEach(collector::term);
  }

  public static final String CONFIGURATION_EXPLANATION_METADATA = "klab.configuration.explanation";
  private static final String CONFIGURATION_SCIENTIFIC_INITIALIZED =
      "klab.configuration.scientificInitialization";
  private static final String CONFIGURATION_INITIALIZATION_VERSION =
      "configuration-scientific-initialization-v1";

  /** Server-minted preparation result; a missing executor is never a no-model receipt. */
  public static final class ConfigurationPreparation {
    public enum Status {
      READY,
      NO_MODEL,
      DEFERRED
    }

    private final RuntimeService issuer;
    private final long target;
    private final org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding
        cycle;
    private final org.integratedmodelling.klab.services.runtime.digitaltwin.ConfigurationPerspective
        perspective;
    private final Status status;
    private final String support;
    private final String provenance;
    private final List<CompiledDataflow> scientificCompilations;
    private final ServiceContextScope scientificScope;
    private final org.integratedmodelling.klab.services.runtime.digitaltwin.ConfigurationPerspective
        scientificPerspective;
    private final boolean initialCharacterization;
    private final java.util.concurrent.atomic.AtomicReference<String> executedSupport =
        new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicBoolean rootInvoked =
        new java.util.concurrent.atomic.AtomicBoolean();
    private volatile boolean executionAuthorized;

    private ConfigurationPreparation(
        RuntimeService issuer,
        Observation target,
        ServiceContextScope scope,
        Status status,
        Geometry support,
        String provenance) {
      this(issuer, target, scope, status, support, provenance, List.of(), scope, false);
    }

    private ConfigurationPreparation(
        RuntimeService issuer,
        Observation target,
        ServiceContextScope scope,
        Status status,
        Geometry support,
        String provenance,
        List<CompiledDataflow> compiled,
        ServiceContextScope scientificScope,
        boolean initialCharacterization) {
      this.scientificCompilations = List.copyOf(compiled);
      this.scientificScope = scientificScope;
      this.scientificPerspective =
          org.integratedmodelling.klab.services.runtime.digitaltwin.ConfigurationPerspective
              .capture(scientificScope);
      this.initialCharacterization = initialCharacterization;
      this.issuer = issuer;
      this.target = target.getId();
      this.cycle = scope.getResolutionCycleBinding();
      this.perspective =
          org.integratedmodelling.klab.services.runtime.digitaltwin.ConfigurationPerspective
              .capture(scope);
      this.status = status;
      this.support = support == null ? null : support.encode();
      this.provenance = provenance;
    }

    public Status status() {
      return status;
    }

    public Geometry support() {
      return support == null ? null : Geometry.create(support);
    }

    public String provenance() {
      return provenance;
    }

    private void requireScientificCompletion(
        Observation observation, ServiceContextScope execution) {
      require(issuer, observation, execution);
      if (status != Status.READY || scientificCompilations.isEmpty())
        throw new IllegalStateException("Configuration has no prepared scientific execution");
      var completed = new ArrayList<Geometry>();
      for (var compiled : scientificCompilations)
        completed.add(
            compiled
                .scientificRootCompletionSupport(observation, scientificScope)
                .orElseThrow(
                    () ->
                        new IllegalStateException(
                            "Prepared configuration model did not complete its real execution")));
      var expected = executedSupport.get();
      if (expected == null || !configurationSupportCovered(Geometry.create(expected), completed))
        throw new IllegalStateException(
            "Configuration explanatory execution does not cover its admitted support");
    }

    public boolean initialCharacterization() {
      return initialCharacterization;
    }

    /**
     * Scheduler-only opaque execution capability. The admitted compiler may have a no-op root, so a
     * per-actuator transaction executor is not a substitute for this exact prepared plan. Scheduler
     * retains its ordinary prerequisite traversal before invoking this root.
     */
    public boolean executePreparedRoot(
        Observation observation,
        ServiceContextScope execution,
        Geometry actual,
        Scheduler.Event event) {
      if (status != Status.READY || scientificCompilations.size() != 1)
        throw new SecurityException("Configuration has no single prepared scientific root");
      var recorded = executedSupport.get();
      if (recorded == null || actual == null || !recorded.equals(actual.encode()))
        throw new SecurityException(
            "Configuration root has no recorded Scheduler invocation support");
      recordExecutionSupport(observation, execution, actual, event);
      if (!rootInvoked.compareAndSet(false, true))
        throw new SecurityException("Configuration prepared scientific root was already invoked");
      return scientificCompilations.getFirst().executeRoot(actual, event, execution);
    }

    /**
     * This private preparation capability keeps legitimate transaction-local targets out of the
     * ordinary persisted-observation recovery path; it never changes global negative-ID rules.
     */
    public ServiceContextScope executionScope(Observation observation, ServiceContextScope origin) {
      require(issuer, observation, origin);
      if (status != Status.READY
          || !(origin.getDigitalTwin() instanceof DigitalTwinImpl twin)
          || origin.getCurrentTransaction() == null
          || origin.getCurrentTransaction().isFailed()
          || scientificScope.getCurrentTransaction() != origin.getCurrentTransaction())
        throw new SecurityException(
            "Configuration execution is outside its prepared live transaction");
      var admitted = twin.getResolutionCycles().require(scientificScope);
      executionAuthorized = true;
      return admitted;
    }

    /**
     * Called by Scheduler immediately before invocation, under its clock monitor. No semantic or
     * asset refresh occurs here: executionScope has already validated the private capability.
     */
    public void recordExecutionSupport(
        Observation observation,
        ServiceContextScope execution,
        Geometry actual,
        Scheduler.Event event) {
      var focus = execution.getContextObservation();
      var identity =
          new org.integratedmodelling.klab.services.runtime.digitaltwin.ConfigurationPerspective(
              execution.getId(),
              execution.getObserverId() == null ? 0 : execution.getObserverId(),
              focus == null ? 0 : focus.getId());
      if (!executionAuthorized
          || observation == null
          || observation.getId() != target
          || !cycle.equals(execution.getResolutionCycleBinding())
          || !scientificPerspective.equals(identity)
          || execution.getCurrentTransaction() == null
          || execution.getCurrentTransaction().isFailed()
          || scientificScope.getCurrentTransaction() != execution.getCurrentTransaction()
          || event == null
          || initialCharacterization != (event.getType() == Scheduler.Event.Type.INITIALIZATION)
          || !initialCharacterization && event.getType() != Scheduler.Event.Type.INPUT_CHANGE)
        throw new SecurityException(
            "Configuration invocation differs from its private preparation");
      if (event.getType() == Scheduler.Event.Type.INPUT_CHANGE) {
        var current = execution.getDigitalTwin().getScheduler().currentModeledInstant();
        if (event.hasTime() != current.isPresent()
            || event.hasTime()
                && (event.getTime().getStart().getMilliseconds() != current.getAsLong()
                    || event.getTime().getEnd().getMilliseconds() != current.getAsLong()))
          throw new SecurityException("Configuration invocation does not use current modeled time");
      }
      var expected = TemporalGeometry.localize(support(), event);
      if (actual == null || !expected.encode().equals(actual.encode()))
        throw new SecurityException(
            "Configuration invocation support differs from admitted localization");
      var previous = executedSupport.get();
      if (previous == null) executedSupport.compareAndSet(null, expected.encode());
      if (!expected.encode().equals(executedSupport.get()))
        throw new SecurityException(
            "Configuration preparation cannot authorize another invocation support");
    }

    public void require(
        RuntimeService runtime, Observation observation, ServiceContextScope scope) {
      if (issuer != runtime
          || observation == null
          || target != observation.getId()
          || !cycle.equals(scope.getResolutionCycleBinding())
          || !perspective.equals(
              org.integratedmodelling.klab.services.runtime.digitaltwin.ConfigurationPerspective
                  .capture(scope)))
        throw new SecurityException(
            "Configuration explanation receipt has another issuer or target cycle");
    }
  }

  /**
   * Prepare an explanation in the caller's guarded DETECTION transaction. Detection has already
   * established existence; it must not serve as its own model. Model selection and compilation use
   * the ordinary resolver, source admission and classifier continuation. Execution belongs to
   * Scheduler's input-revision path, so this method neither initializes nor commits the twin.
   */
  public ConfigurationPreparation prepareConfigurationExplanation(
      Observation configuration, ServiceContextScope execution) throws Exception {
    if (!(execution.getDigitalTwin() instanceof DigitalTwinImpl twin)
        || !(execution.getCurrentTransaction()
            instanceof DigitalTwinImpl.TransactionImpl transaction)
        || execution.getConsequenceCause() == null
        || execution.getConsequenceCause().kind()
            != org.integratedmodelling.klab.api.digitaltwin.Consequence.Kind.CONFIGURATION_DETECTION
        || configuration == null
        || configuration.getObservable() == null
        || !configuration.getObservable().is(SemanticType.CONFIGURATION)
        || configuration.getId() == Observation.UNASSIGNED_ID
        || configuration.getId() == Observation.QUERY_ID)
      throw new IllegalArgumentException(
          "Configuration explanation requires its guarded detection transaction");
    var scope = twin.getResolutionCycles().require(execution);
    var initialized = configuration.getMetadata().get(CONFIGURATION_SCIENTIFIC_INITIALIZED);
    if (initialized != null && !CONFIGURATION_INITIALIZATION_VERSION.equals(initialized))
      throw new IllegalStateException(
          "Configuration scientific initialization receipt is malformed");
    boolean initialCharacterization = initialized == null;
    var modelScope = configurationModelScope(configuration, scope, transaction);
    var binding = scope.getResolutionCycleBinding();
    if (binding.semanticBinding() == null)
      return new ConfigurationPreparation(
          this,
          configuration,
          scope,
          ConfigurationPreparation.Status.DEFERRED,
          null,
          "Retained semantic view is unavailable");
    checkSubmissionCancellation(scope);
    // Native existence and persisted coverage-only plans are not scientific source admission.
    // Even an existing executor must pass ordinary model resolution in this admitted cycle.
    var request = (ObservationImpl) Observation.forTransport(configuration);
    // Optional explanatory discovery is the exact-target request purpose below. Rebuilding
    // this native observable as optional would change its URN and invalidate executable binding.
    var requested =
        (ServiceContextScope)
            modelScope.withResolutionConstraints(
                ResolutionConstraint.of(
                    ResolutionConstraint.Type.ConfigurationExplanation, configuration.getId()));
    var checks = new java.util.concurrent.CopyOnWriteArrayList<Runnable>();
    var finalizers = new java.util.concurrent.CopyOnWriteArrayList<Runnable>();
    var future =
        requested
            .getService(Resolver.class)
            .resolve(request, requested)
            .thenCompose(
                flow ->
                    SelectedModelClassifierContinuation.resume(
                        this, flow, requested, checks, finalizers));
    Dataflow dataflow;
    boolean interrupted = false;
    try {
      for (; ; )
        try {
          dataflow = future.get(100, java.util.concurrent.TimeUnit.MILLISECONDS);
          break;
        } catch (java.util.concurrent.TimeoutException waiting) {
          if (scope.isInterrupted()) interrupted = true;
        } catch (InterruptedException cancellation) {
          interrupted = true;
        }
    } finally {
      if (interrupted) Thread.currentThread().interrupt();
    }
    if (interrupted)
      throw new InterruptedException("Configuration explanation cancelled after resolver drained");
    checkSubmissionCancellation(requested);
    checks.forEach(Runnable::run);
    if (dataflow == null || Utils.Notifications.hasErrors(dataflow.getNotifications()))
      throw new IllegalStateException("Configuration explanation resolution failed");
    var outcome = dataflow.getResolutionOutcome();
    var receiptData = new LinkedHashMap<String, Object>();
    receiptData.put("outcome", outcome.name());
    receiptData.put("cycle", binding);
    receiptData.put("configuration", configuration.getId());
    receiptData.put("requirements", dataflow.getRequirements());
    receiptData.put("metadata", dataflow.getMetadata());
    var provenance = Utils.Json.asString(receiptData);
    if (dataflow.isEmpty()) {
      if (outcome == Dataflow.ResolutionOutcome.NO_MODEL) {
        configuration.getMetadata().put(CONFIGURATION_EXPLANATION_METADATA, provenance);
        transaction.update(configuration);
        return new ConfigurationPreparation(
            this,
            configuration,
            scope,
            ConfigurationPreparation.Status.NO_MODEL,
            configuration.getGeometry(),
            provenance);
      }
      if (outcome == Dataflow.ResolutionOutcome.DEFERRED)
        return new ConfigurationPreparation(
            this, configuration, scope, ConfigurationPreparation.Status.DEFERRED, null, provenance);
      throw new IllegalStateException(
          "Configuration explanation has no completed model resolution");
    }
    // The existing transaction initializer stores one root executor per target. Until a real
    // source-model aggregate is supported, never report a composed explanation READY after only
    // its last root could run. This limitation is specific to automatic configuration explanation.
    if (dataflow.getComputation().size() != 1)
      return new ConfigurationPreparation(
          this,
          configuration,
          scope,
          ConfigurationPreparation.Status.DEFERRED,
          null,
          "Multiple configuration explanation roots require aggregate execution");
    var scientificCompilations = new ArrayList<CompiledDataflow>();
    traceConfigurationRoot(configuration, dataflow.getComputation().getFirst(), requested);
    if (outcome != Dataflow.ResolutionOutcome.RESOLVED
        || !compile(configuration, dataflow, requested, scientificCompilations))
      throw new IllegalStateException("Configuration explanation did not compile completely");
    checks.forEach(Runnable::run);
    finalizers.forEach(Runnable::run);
    transaction.registerExecutors();
    configuration.getMetadata().put(CONFIGURATION_EXPLANATION_METADATA, provenance);
    transaction.update(configuration);
    var support =
        dataflow.getCoverage() == null ? configuration.getGeometry() : dataflow.getCoverage();
    return new ConfigurationPreparation(
        this,
        configuration,
        scope,
        ConfigurationPreparation.Status.READY,
        support,
        provenance,
        scientificCompilations,
        requested,
        initialCharacterization);
  }

  private static void traceConfigurationRoot(
      Observation bound, Actuator plan, ServiceContextScope scope) {
    if (!Boolean.getBoolean("klab.consequences.trace")) return;
    try {
      var trace = new LinkedHashMap<String, Object>();
      trace.put("context", scope.getId());
      trace.put("actuatorId", plan.getId());
      for (var item : Map.of("bound", bound, "declared", plan.getObservation()).entrySet()) {
        var observation = item.getValue();
        var fields = new LinkedHashMap<String, Object>();
        fields.put("id", observation.getId());
        fields.put("parent", observation.getParentId());
        fields.put(
            "urn",
            observation.getObservable() == null ? null : observation.getObservable().getUrn());
        fields.put(
            "optional",
            observation.getObservable() == null ? null : observation.getObservable().isOptional());
        fields.put(
            "support",
            observation.getGeometry() == null
                ? null
                : Geometry.forTransport(observation.getGeometry()).encode());
        trace.put(item.getKey(), fields);
      }
      Logging.INSTANCE.info("CONFIGURATION_EXECUTABLE_ROOT " + Utils.Json.asString(trace));
    } catch (RuntimeException unavailable) {
      /* Diagnostics never replace the strict compiler guard. */
    }
  }

  private ServiceContextScope configurationModelScope(
      Observation target, ServiceContextScope origin, DigitalTwinImpl.TransactionImpl transaction) {
    var placements = new LinkedHashMap<String, KnowledgeGraph.Link>();
    for (var link : transaction.incoming(target))
      if (link.type() == GraphModel.Relationship.HAS_CHILD
          || link.type() == GraphModel.Relationship.HAS_MEMBER)
        placements.put(link.type() + ":" + link.source().getId(), link);
    if (target.getId() > 0 && origin.getDigitalTwin().getKnowledgeGraph() != null)
      for (var link :
          origin
              .getDigitalTwin()
              .getKnowledgeGraph()
              .getLinks(
                  target,
                  GraphModel.Relationship.Direction.INCOMING,
                  origin,
                  GraphModel.Relationship.HAS_CHILD,
                  GraphModel.Relationship.HAS_MEMBER))
        placements.putIfAbsent(link.type() + ":" + link.source().getId(), link);
    if (placements.size() != 1)
      throw new IllegalStateException(
          "Configuration explanation requires one actual native placement");
    var placement = placements.values().iterator().next();
    if (placement.type() == GraphModel.Relationship.HAS_MEMBER
        && placement.source() instanceof Cohort) return origin;
    if (placement.type() != GraphModel.Relationship.HAS_CHILD
        || !(placement.source() instanceof Observation bearer)
        || bearer.getId() <= 0
        || bearer.getObservable() == null
        || !SemanticType.isEnumerableSubstantial(bearer.getObservable().getSemantics().getType()))
      throw new IllegalStateException("Configuration explanation has no actual substantial bearer");
    return origin.getContextObservation() == bearer ? origin : origin.within(bearer);
  }

  private boolean compile(
      Observation rootObservation, Dataflow dataflow, ServiceContextScope scope) {
    return compile(rootObservation, dataflow, scope, null);
  }

  private boolean compile(
      Observation rootObservation,
      Dataflow dataflow,
      ServiceContextScope scope,
      List<CompiledDataflow> compiledOutput) {

    scope
        .getCurrentTransaction()
        .link(
            scope.getCurrentTransaction().getActivity(),
            rootObservation,
            rootObservation.getId() < 0
                ? GraphModel.Relationship.CREATED
                : GraphModel.Relationship.RESOLVED);

    if (scope.getCurrentTransaction() instanceof DigitalTwinImpl.TransactionImpl transactionImpl) {
      for (var rootActuator : dataflow.getComputation()) {
        var executionSequence = new CompiledDataflow(this, rootObservation, scope, dataflow);
        if (compiledOutput != null) executionSequence.enableScientificConfigurationAccounting();
        if (!executionSequence.compile(rootActuator)) {
          scope
              .getCurrentTransaction()
              .fail(
                  new KlabCompilationError(
                      "Could not compile execution sequence for target observation "
                          + rootObservation));
          return false;
        }

        if (!executionSequence.store(transactionImpl)) {
          scope
              .getCurrentTransaction()
              .fail(
                  new KlabCompilationError(
                      "Could not store execution sequence for target observation "
                          + rootObservation));
          return false;
        }
        if (compiledOutput != null) compiledOutput.add(executionSequence);
      }

      return true;
    }

    // won't happen
    throw new KlabInternalErrorException(
        "RuntimeService::observe() called with unexpected transaction implementation");
  }

  // TODO if we keep this, it must become asynchronous
  public Observation runDataflow(
      Dataflow dataflow, Geometry geometry, ContextScope contextScope /*,
      KnowledgeGraph.Operation contextualization*/) {

    /*
    TODO Load or confirm availability of all needed resources and create any non-existing observations
     */

    /*
    TODO find contextualization scale and hook point into the DT from the scope
     */

    if (contextScope instanceof ServiceContextScope serviceContextScope) {
      /** Run each actuator set in order */
      for (var rootActuator : dataflow.getComputation()) {
        var executionSequence =
            new CompiledDataflow(
                this, /*contextualization,*/ dataflow, getComponentRegistry(), serviceContextScope);
        var compiled = executionSequence.compile(rootActuator);
        if (!compiled) {
          //          contextualization.fail(
          //              contextScope,
          //              dataflow.getTarget(),
          //              new KlabCompilationError(
          //                  "Could not compile execution sequence for this target observation"));
          return Observation.empty();
        } else if (!executionSequence.isEmpty()) {
          // TODO run it the old way, calling the executors one by one. This is for explicit
          // dataflows and may not be
          //  needed.
          //          executionSequence.run(geometry);
        }
      }

      /*
      intersect coverage from dataflow with contextualization scale
       */

      //      if (dataflow instanceof DataflowImpl df
      //          && dataflow.getTarget() instanceof ObservationImpl obs) {
      //        obs.setResolvedCoverage(df.getResolvedCoverage());
      //      }

      //      contextualization.success(contextScope, dataflow.getTarget(), dataflow);
    }

    return null; // dataflow.getTarget();
  }

  @Override
  public ResourceSet resolveContextualizables(
      List<Contextualizable> contextualizables, ContextScope scope) {

    ResourceSet ret = new ResourceSet();
    // TODO FIXME USE ALL SERVICES
    var resourcesService = scope.getService(ResourcesService.class);
    /*
     * These are the contextualizables that need resolution at the runtime side, the others come
     * with their definition and are directly inserted in the dataflow
     */
    for (var contextualizable : contextualizables) {
      if (contextualizable.getServiceCall() != null) {

        ResourceSet resolution = ResourceSet.empty();

        /*
        first check if we have the service in our own catalog.
        */
        var executor =
            getComponentRegistry().getFunctionDescriptor(contextualizable.getServiceCall(), scope);

        if (executor != null && !executor.isEmpty()) {
          resolution =
              ResourceSet.of(
                  new ResourceSet.Resource(
                      this.serviceId(),
                      contextualizable.getServiceCall().getUrn(),
                      null,
                      Version.CURRENT_VERSION,
                      KlabAsset.KnowledgeClass.SERVICE_IMPLEMENTATION,
                      System.currentTimeMillis(),
                      false));
        } else {

          /*
          Lookup a component that implements the service
           */
          var requiredVersion = contextualizable.getServiceCall().getRequiredVersion();
          var serviceUrn =
              contextualizable.getServiceCall().getUrn()
                  + (requiredVersion == null ? "" : "@" + requiredVersion);
          resolution =
              resourcesService.resolve(
                  serviceUrn, KlabAsset.KnowledgeClass.SERVICE_IMPLEMENTATION, scope);
        }

        if (resolution.isEmpty()) {
          return resolution;
        }

        if (!ingestResources(
            resolution,
            scope,
            settings.get(Setting.LOAD_REMOTE_RUNTIME_COMPONENTS, Boolean.class))) {
          return ResourceSet.empty(
              Notification.error(
                  "Cannot receive resources from service " + resourcesService.serviceName()));
        }

        // A Resources service resolves an implementation by returning the component that carries
        // it. Once that component has been ingested, expose the requested implementation itself in
        // the requirements so the resolver can retrieve its prototype and compile the dataflow.
        var installedExecutor =
            getComponentRegistry().getFunctionDescriptor(contextualizable.getServiceCall());
        if (installedExecutor == null || installedExecutor.isEmpty()) {
          return ResourceSet.empty(
              Notification.error(
                  "Component synchronization did not install service implementation "
                      + contextualizable.getServiceCall().getUrn()));
        }
        IllegalArgumentException settingError = null;
        for (var descriptor : installedExecutor) {
          var implementation = getComponentRegistry().implementation(descriptor);
          if (implementation == null || !implementation.hasTypedSettings) {
            settingError = null;
            break;
          }
          try {
            org.integratedmodelling.klab.components.ContextualizerArguments.prepare(
                implementation.method, contextualizable.getServiceCall());
            settingError = null;
            break;
          } catch (IllegalArgumentException invalid) {
            settingError = invalid;
          }
        }
        if (settingError != null)
          return ResourceSet.empty(Notification.error(settingError.getMessage()));
        if (resolution.getResults().stream()
            .noneMatch(
                resource ->
                    resource.getKnowledgeClass() == KlabAsset.KnowledgeClass.SERVICE_IMPLEMENTATION
                        && contextualizable
                            .getServiceCall()
                            .getUrn()
                            .equals(resource.getResourceUrn()))) {
          resolution
              .getResults()
              .add(
                  new ResourceSet.Resource(
                      this.serviceId(),
                      contextualizable.getServiceCall().getUrn(),
                      null,
                      contextualizable.getServiceCall().getRequiredVersion(),
                      KlabAsset.KnowledgeClass.SERVICE_IMPLEMENTATION,
                      System.currentTimeMillis(),
                      false));
        }
        ret = Utils.Resources.merge(ret, resolution);
      }

      var identifiers = contextualizable.getResourceUrns();
      if (identifiers.size() > 1) {
        var mosaic = resolveMosaic(identifiers, resourcesService, scope);
        if (mosaic.isEmpty()) return mosaic;
        ret = Utils.Resources.merge(ret, mosaic);
      } else if (!identifiers.isEmpty()) {
        var identifier = identifiers.getFirst();
        var preResolveResourceData = preResolveResource(identifier, scope);
        if (preResolveResourceData == null) {
          return ResourceSet.empty(
              Notification.error(
                  "Resource " + identifier + " not available"));
        }
        if (preResolveResourceData.getSecond() != null) {
          var local = preResolveResourceData.getSecond();
          if (local.getGeometry() != null && local.getGeometry().dimension(Geometry.Dimension.Type.TIME) != null) {
            var descriptor = new ResourceSet.Resource(serviceId(), preResolveResourceData.getFirst(), null,
                local.getVersion(), KlabAsset.KnowledgeClass.RESOURCE, local.getTimestamp(), false);
            org.integratedmodelling.common.knowledge.ResourceTime.describe(local, false, descriptor.getMetadata());
            ret.getResults().add(descriptor);
          }
          // put the resource away for later and return
          scope
              .getData()
              .put(preResolveResourceData.getFirst(), preResolveResourceData.getSecond());

        } else {

          var resolvedUrn = Urn.of(preResolveResourceData.getFirst());
          // A universal-resource provider may run an older implementation that
          // advertises the adapter component but does not synthesize a RESOURCE result. Do not let
          // that compatibility gap prevent an embeddable adapter from being discovered.
          var resolution =
              resourcesService.resolve(
                  preResolveResourceData.getFirst(), KlabAsset.KnowledgeClass.RESOURCE, scope);
          if (resolution == null) {
            resolution = ResourceSet.empty();
          }
          if (resolution.isEmpty() && resolvedUrn.isUniversal()) {
            ResourceSet adapterRequirements = null;
            var installedAdapter =
                getComponentRegistry()
                    .getAdapter(resolvedUrn.getCatalog(), resolvedUrn.getVersion(), scope);
            if (installedAdapter == null) {
              scope.send(
                  Notification.info(
                      "Discovering component for universal resource adapter '"
                          + resolvedUrn.getCatalog()
                          + "'"));
              adapterRequirements =
                  resourcesService.resolve(
                      Version.isAny(resolvedUrn.getVersion())
                          ? resolvedUrn.getCatalog()
                          : resolvedUrn.getCatalog() + "@" + resolvedUrn.getVersion(),
                      KlabAsset.KnowledgeClass.RESOURCE_ADAPTER,
                      scope);
              if (adapterRequirements != null
                  && !adapterRequirements.isEmpty()
                  && ingestResources(
                      adapterRequirements,
                      scope,
                      settings.get(Setting.LOAD_REMOTE_RUNTIME_COMPONENTS, Boolean.class))) {
                installedAdapter =
                    getComponentRegistry()
                        .getAdapter(resolvedUrn.getCatalog(), resolvedUrn.getVersion(), scope);
              }
            }
            if (installedAdapter != null && installedAdapter.isEmbeddable()) {
              var adapterInfo = installedAdapter.getAdapterInfo();
              var syntheticResource =
                  ResourceSet.of(
                      new ResourceSet.Resource(
                          this.serviceId(),
                          resolvedUrn.getUrn(),
                          null,
                          installedAdapter.getVersion(),
                          KlabAsset.KnowledgeClass.RESOURCE,
                          adapterInfo == null
                              ? System.currentTimeMillis()
                              : adapterInfo.getTimestamp(),
                          false));
              resolution =
                  adapterRequirements == null
                      ? syntheticResource
                      : Utils.Resources.merge(adapterRequirements, syntheticResource);
              if (adapterRequirements != null) {
                scope.send(
                    Notification.info(
                        "Installed component for universal resource adapter '"
                            + resolvedUrn.getCatalog()
                            + "'"));
              }
            }
          }
          if (resolution.isEmpty()) {
            return resolution;
          }
          ret = Utils.Resources.merge(ret, resolution);

          if (resolvedUrn.isUniversal()
              && getComponentRegistry()
                      .getAdapter(resolvedUrn.getCatalog(), resolvedUrn.getVersion(), scope)
                  == null) {
            var universalResource =
                resolution.getResults().stream()
                    .filter(
                        resource ->
                            resource.getKnowledgeClass() == KlabAsset.KnowledgeClass.RESOURCE
                                && Objects.equals(resource.getResourceUrn(), resolvedUrn.getUrn()))
                    .findFirst()
                    .orElse(null);
            var universalProvider =
                universalResource == null
                    ? null
                    : scope
                        .findService(
                            ResourcesService.class,
                            service ->
                                Objects.equals(
                                    service.serviceId(), universalResource.getServiceId()))
                        .orElse(null);
            var remoteAdapter =
                universalProvider == null
                    ? null
                    : universalProvider.info(
                        resolvedUrn.getCatalog(),
                        KlabAsset.KnowledgeClass.RESOURCE_ADAPTER,
                        AdapterDescriptor.class,
                        scope);

            if (remoteAdapter != null && !remoteAdapter.isEmbeddable()) {
              // The resource has no catalog entry, but its hosting service can synthesize it and
              // execute the adapter through the remote Avro data route. Preserve that service ID
              // for RemoteAdapterExecutor and do not attempt to transfer its component.
              if (universalProvider.retrieve(resolvedUrn.getUrn(), Resource.class, scope) == null) {
                return ResourceSet.empty(
                    Notification.error(
                        "Remote adapter "
                            + resolvedUrn.getCatalog()
                            + " cannot create universal resource "
                            + resolvedUrn.getUrn()));
              }
            } else {
              /*
               * Universal resources have no catalog entry: klab:<adapter>:... is both the resource
               * identifier and the declaration of the adapter that must handle it. Older providers,
               * and providers hosting a non-local copy of the resource adapter, may return only the
               * synthetic RESOURCE result. Resolve the adapter contribution explicitly when the
               * resource dependency set did not already include it.
               */
              var adapterRequirements = resolution;
              var resourceCarriedComponents =
                  resolution.getResults().stream()
                      .anyMatch(
                          resource ->
                              resource.getKnowledgeClass() == KlabAsset.KnowledgeClass.COMPONENT);
              if (resourceCarriedComponents
                  && !ingestResources(
                      resolution,
                      scope,
                      settings.get(Setting.LOAD_REMOTE_RUNTIME_COMPONENTS, Boolean.class))) {
                return ResourceSet.empty(
                    Notification.error(
                        "Cannot install adapter for universal resource " + resolvedUrn.getUrn()));
              }

              // A returned component may be another resource dependency, so only its successful
              // registration of the named adapter suppresses explicit adapter discovery.
              if (!resourceCarriedComponents
                  || getComponentRegistry()
                          .getAdapter(resolvedUrn.getCatalog(), resolvedUrn.getVersion(), scope)
                      == null) {
                adapterRequirements =
                    resourcesService.resolve(
                        Version.isAny(resolvedUrn.getVersion())
                            ? resolvedUrn.getCatalog()
                            : resolvedUrn.getCatalog() + "@" + resolvedUrn.getVersion(),
                        KlabAsset.KnowledgeClass.RESOURCE_ADAPTER,
                        scope);
              }
              if (adapterRequirements == null || adapterRequirements.isEmpty()) {
                return adapterRequirements == null
                    ? ResourceSet.empty(
                        Notification.error(
                            "Cannot discover adapter "
                                + resolvedUrn.getCatalog()
                                + " for universal resource "
                                + resolvedUrn.getUrn()))
                    : adapterRequirements;
              }
              if (adapterRequirements != resolution
                  && !ingestResources(
                      adapterRequirements,
                      scope,
                      settings.get(Setting.LOAD_REMOTE_RUNTIME_COMPONENTS, Boolean.class))) {
                return ResourceSet.empty(
                    Notification.error(
                        "Cannot install adapter "
                            + resolvedUrn.getCatalog()
                            + " for universal resource "
                            + resolvedUrn.getUrn()));
              }
              ret = Utils.Resources.merge(ret, adapterRequirements);
              var installedAdapter =
                  getComponentRegistry()
                      .getAdapter(resolvedUrn.getCatalog(), resolvedUrn.getVersion(), scope);
              if (installedAdapter == null || !installedAdapter.isEmbeddable()) {
                return ResourceSet.empty(
                    Notification.error(
                        "Adapter "
                            + resolvedUrn.getCatalog()
                            + " for universal resource "
                            + resolvedUrn.getUrn()
                            + " is not available as an embeddable Runtime contribution"));
              }
            }
          }

          if (!ret.isEmpty()) {
            for (var resource : resolution.getResults()) {
              if (resource.getKnowledgeClass() == KlabAsset.KnowledgeClass.RESOURCE) {
                // Universal resources deliberately have no catalog object. Embedded adapters
                // synthesize them in CompiledDataflow; remote adapters were checked against their
                // hosting service above and will retrieve the synthetic object when compiled.
                var descriptorUrn = Urn.of(resource.getResourceUrn());
                if (descriptorUrn.isUniversal()) {
                  continue;
                }
                var service =
                    scope
                        .findService(
                            ResourcesService.class,
                            ks -> ks.serviceId().equals(resource.getServiceId()))
                        .orElse(null);
                if (service == null) {
                  return ResourceSet.empty(
                      Notification.error(
                          "Resource "
                              + resource.getResourceUrn()
                              + " is in a service that is not available"));
                }
                // A profile-aware provider already authorized and bound this exact invocation.
                // No need to transfer the source descriptor for admission.
                if (resource.getMetadata().containsKey(
                    org.integratedmodelling.klab.api.services.resources.adapters.Adapter.Binding.PROFILE)
                    && identifier.toInvocationString().equals(resource.getResourceUrn())) continue;
                // Older providers describe the base. Never apply the selector to dependencies.
                var requested = resource.getResourceUrn();
                if (!identifier.getParameters().isEmpty()
                    && identifier.getUrn().equals(descriptorUrn.getUrn())) {
                  requested = identifier.toInvocationString();
                }
                var res = service.retrieve(requested, Resource.class, scope);
                if (res != null && !resource.getMetadata().containsKey(
                    org.integratedmodelling.common.knowledge.ResourceTime.DECLARATION)) {
                  // Older providers cannot attest to dynamic support. Keep the finite declaration only.
                  org.integratedmodelling.common.knowledge.ResourceTime.describe(res, false, resource.getMetadata());
                }
                if (res == null) {
                  return ResourceSet.empty(
                      Notification.error(
                          "Resource " + resource.getResourceUrn() + " is not available"));
                }
              }
            }
          }
        }
      }

      // if any embeddable component was returned, attempt to load it
      if (settings.get(Setting.LOAD_REMOTE_RUNTIME_COMPONENTS, Boolean.class)
          && !getComponentRegistry().loadComponents(ret, scope)) {
        Logging.INSTANCE.warn("Could not load components suggested after ingestion of resource");
      }
    }

    return ret;
  }

  /**
   * Called only with a private actual-compiled-execution capability; no remote mutation endpoint.
   */
  public void stageModeledCessations(
      CompiledDataflow.ModeledCessationAuthority authority, ServiceContextScope execution) {
    org.integratedmodelling.klab.services.runtime.digitaltwin.ModeledCessations.stage(
        authority, execution);
  }

  @Override
  public void submitContextualizationResult(
      ContextualizationScope scope, ContextScope contextScope, Activity.Outcome outcome) {

    /*
    Any submission tasks to be spawned for sub-contextualizations
     */
    List<CompletableFuture<Observation>> tasks = new ArrayList<>();

    if (outcome == Activity.Outcome.SUCCESS) {
      var activity = scope.getTarget().getObservable().getContextualization();
      if (activity == Contextualization.CLASSIFICATION) {
        // the execution scope must contain all attributions
        throw new KlabUnimplementedException("Contextualization not implemented");
      } else if (activity == Contextualization.INSTANTIATION || activity == Contextualization.CONNECTION) {

        /*
         * Outcomes of an instantiator are independent observations, but they are children of the
         * collective observation that produced them. The execution scope still carries the
         * enclosing context, so submitting it unchanged loses that parent relationship. Focus a
         * child scope on the collective for registration; contextualizeFor() will subsequently
         * remove that focus while resolving each countable child.
         */
        // Check every pair before opening any member submissions.
        var children = scope.getOutcomes();
        var participants = activity == Contextualization.CONNECTION
            ? children.stream().map(child -> ConnectionSupport.participants(child, contextScope)).toList()
            : List.<List<Observation>>of();
        var instantiationScope = contextScope.within(scope.getTarget());
        boolean eventBatch = scope.getTarget().getObservable().is(SemanticType.EVENT);
        if (eventBatch) {
          // Validate the complete batch before opening any child resolutions.
          for (var child : scope.getOutcomes()) EventSupport.validate(child, scope.getEvent());
          if (contextScope.getCurrentTransaction() != null
              && scope.getTarget()
                  instanceof
                  org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl
                      collective) {
            int previousCount = collective.getChildrenCount();
            contextScope
                .getCurrentTransaction()
                .afterRollback(() -> collective.setChildrenCount(previousCount));
          }
        }
        var planners = InstantiationPlanning.prepare(scope, contextScope);
        if (eventBatch)
          EventSupport.markPending(children, contextScope.getCurrentTransaction());
        Map<String, CompletableFuture<Observation>> pendingIdentities =
            scope instanceof ContextualizationScopeImpl invocation && invocation.hasObjectPredicates()
                ? new HashMap<>() : null;
        for (int i = 0; i < children.size(); i++) {
          var child = children.get(i);
          var parentScope = participants.isEmpty() ? instantiationScope
              : instantiationScope.between(participants.get(i).get(0), participants.get(i).get(1));
          var memberScope =
              parentScope.withResolutionConstraints(
                  scope.getResolutionConstraints(child).toArray(ResolutionConstraint[]::new));
          // Retain collective registration and all unrelated constraints, replacing lexical scope
          // with the producing instantiation model's namespace/project for this member only.
          var planner = planners.get(child);
          try {
            java.util.function.Supplier<CompletableFuture<Observation>> submit = () ->
                planner != null ? submitInstantiated(child, memberScope, planner) :
                    memberScope.getService(org.integratedmodelling.klab.api.services.RuntimeService.class)
                        .submit(child, memberScope);
            // A repeated identity must see the preceding member's final, qualified meaning.
            var identity = pendingIdentities == null ? null : ObservationImpl.logicalUrn(child.getUrn());
            var previous = identity == null ? null : pendingIdentities.get(identity);
            var task = previous == null ? submit.get() : previous.thenCompose(member ->
                member == null || member.isEmpty() ? CompletableFuture.completedFuture(member) : submit.get());
            if (identity != null) pendingIdentities.put(identity, task);
            tasks.add(task);
          } catch (RuntimeException failure) {
            // Keep ownership of earlier asynchronous children until they have drained.
            tasks.add(CompletableFuture.failedFuture(failure));
            break;
          }
        }

      } else if (scope.getTarget().getObservable().is(SemanticType.QUALITY)
          && scope.getEvent().getType() == Scheduler.Event.Type.INITIALIZATION) {
        // TODO the finalizeStorage() could be done here as a sub-task instead of coming with the
        // executors
      } // TODO check if value ops should be handled here. Same for transformation instead of
      // surgically
      //  altering the dataflow?

      /*
      TODO update statistics. We can use the transaction to check if this was the top-level contextualization.
       */

      if (!tasks.isEmpty()) {
        try {
          CompletableFuture.allOf(tasks.toArray(CompletableFuture[]::new)).join();
          for (var task : tasks) {
            var result = task.join();
            if (result == null || result.isEmpty()) {
              if (result != null) {
                scope.getTarget().getNotifications().addAll(result.getNotifications());
              }
              throw new KlabIllegalStateException(
                  "One or more instantiated observations failed contextualization");
            }
          }
        } catch (CompletionException e) {
          var cause = e.getCause() == null ? e : e.getCause();
          scope.getTarget().getNotifications().add(Notification.error(cause.getMessage(), cause));
          throw e;
        }
      }

    } else {
      // the KG is self-cleaning
      // the storage may not be transactional so any observation storage must be cleaned up
      // TODO the filesystem location of the storage could be linked to a unique ID for the ctxscope
      // report for debugging/posterity if so configured
    }
  }

  /** Check catalog coverage once during candidate preparation. Merge dependencies in one pass. */
  private ResourceSet resolveMosaic(List<Urn> identifiers, ResourcesService resources, ContextScope scope) {
    var requirements = new ArrayList<ResourceSet>();
    var members = new ArrayList<Resource>();
    for (var identifier : identifiers) {
      var urn = identifier.getUrn();
      if (identifier.isUniversal() || Utils.Urns.isNamespaceBound(urn))
        return ResourceSet.empty(Notification.error("A mosaic requires catalog resources: " + urn));
      var resolution = resources.resolve(urn, KlabAsset.KnowledgeClass.RESOURCE, scope);
      if (resolution == null || resolution.isEmpty())
        return resolution == null ? ResourceSet.empty(Notification.error("Missing resource " + urn)) : resolution;
      var descriptor = resolution.getResults().stream()
          .filter(r -> r.getKnowledgeClass() == KlabAsset.KnowledgeClass.RESOURCE
              && urn.equals(r.getResourceUrn())).findFirst().orElse(null);
      var provider = descriptor == null ? null : scope.findService(ResourcesService.class,
          service -> service.serviceId().equals(descriptor.getServiceId())).orElse(null);
      var resource = provider == null ? null
          : provider.retrieve(identifier.toInvocationString(), Resource.class, scope);
      if (resource == null)
        return ResourceSet.empty(Notification.error("Unavailable mosaic member " + urn));
      if (!descriptor.getMetadata().containsKey(org.integratedmodelling.common.knowledge.ResourceTime.DECLARATION))
        org.integratedmodelling.common.knowledge.ResourceTime.describe(resource, false, descriptor.getMetadata());
      members.add(resource);
      requirements.add(resolution);
    }
    try {
      ResourceMosaic.of(members).requireCoverage(ContextScope.getResolutionGeometry(scope));
    } catch (IllegalArgumentException | ArithmeticException invalid) {
      return ResourceSet.empty(Notification.error(invalid.getMessage()));
    }
    return Utils.Resources.merge(requirements.toArray(ResourceSet[]::new));
  }

  /** Resolve namespace-local definitions before asking the resource service. */
  private Pair<String, Resource> preResolveResource(Urn identifier, ContextScope scope) {
    String urn = identifier.getUrn();
    var key = identifier.getParameters().isEmpty() ? urn : identifier.toInvocationString();
    if (scope.getData().containsKey(key))
      return Pair.of(key, scope.getData().get(key, Resource.class));
    if (Utils.Urns.isNamespaceBound(urn)) {
      var namespace = Utils.Resources.resolveNamespace(identifier.getNamespace(), scope);
      if (namespace == null) return null;
      var definitionUrn = identifier.getNamespace() + "." + identifier.getResourceId();
      var definition = namespace.getStatements().stream()
          .filter(s -> s.getUrn().equals(definitionUrn)).findFirst().orElse(null);
      if (definition instanceof KimSymbolDefinition symbolDefinition
          && symbolDefinition.getValue() instanceof Map<?, ?> map) {
        var adapterId = map.get("adapter");
        var adapter = adapterId == null ? null : Utils.Resources.resolveAdapter(adapterId.toString(), scope, this);
        if (adapter == null || !adapter.isEmbeddable()) return null;
        var resource = (ResourceImpl) Resource.builder(key).withInlineDefinition(map).build();
        if (adapter.hasProfiles()) {
          adapter.bind(resource, scope).applyTo(resource);
        } else if (adapter.hasInvocationType()) {
          resource.setType(adapter.resourceType(resource, scope));
        }
        return Pair.of(key, resource);
      }
    }
    return Pair.of(identifier.isUniversal() ? urn : key, null);
  }

  @Override
  public List<ContextInfo> getContextInfo(Scope scope) {
    if (!(scope instanceof ServiceUserScope requester) || requester.getUser() == null || requester.getUser().isAnonymous()
        || scope instanceof ContextScope context && !TwinComposition.isProjection(context.getId()))
      return knowledgeGraph.getContextInfo(scope);
    var caller = scope.getType() == Scope.Type.USER ? requester : scope.getParentScope(Scope.Type.USER,ServiceUserScope.class);
    var results = scope instanceof ContextScope ? new ArrayList<ContextInfo>() : new ArrayList<>(knowledgeGraph.getContextInfo(scope));
    if (caller == null) return results;
    for (var candidate : knowledgeGraph.activeProjections(compositionPrincipal(caller), scope)) {
      try {
        var config = getConfiguration(candidate.getConfiguration().getId(),caller);
        if (config != null) {
          candidate.setConfiguration(config);
          results.add(candidate);
        }
      } catch (SourceExport.Failure denied) {
        // A listing may only include entries for which all source authorities still answer.
        if (denied.reason != SourceExport.Reason.FORBIDDEN && denied.reason != SourceExport.Reason.NOT_FOUND
            && denied.reason != SourceExport.Reason.EXPIRED && denied.reason != SourceExport.Reason.GENERATION) throw denied;
      }
    }
    return results;
  }

  @Override
  public synchronized ContextScope connectContext(
      DigitalTwin.Configuration configuration, UserScope userScope) {
    if (configuration == null || configuration.getId() == null || userScope == null) return null;
    configuration = getConfiguration(configuration.getId(), userScope);
    if (configuration == null) return null;
    if (TwinComposition.isProjection(configuration.getId()))
      return attachProjection(configuration, (ServiceUserScope) userScope);
    if (templateInstance(configuration) && configuration.getOwner().equals(userScope.getUser().getUsername())
        && !renewTemplateLease(configuration.getId(), userScope)) return null;
    var scope = getScopeManager().getScope(configuration.getId(), ContextScope.class);
    if (scope == null) {
      scope = reconstructContext(configuration, userScope);
    }
    if (scope instanceof ServiceContextScope serviceScope && userScope instanceof ServiceUserScope requester) {
      var authorized = serviceScope.forRequest(requester);
      if (scope.getDigitalTwin() instanceof DigitalTwinImpl twin) twin.connectObservationBehaviors(authorized, false);
      return observerConnection(authorized, userScope);
    }
    return scope;
  }

  private ServiceContextScope observerConnection(ServiceContextScope shared, UserScope userScope) {
    // Opening a twin cannot honor per-submission opt-outs. Defer preparation until root submit.
    var source = shared.getConfiguration() instanceof ConfigurationImpl implementation
        ? implementation.deploymentSource() : null;
    var observer = source == null || source.observer() == null
        ? null : shared.getObservation(source.observer());
    return shared
        .within(null)
        .withObserver(null)
        .withIdentity(userScope.getUser())
        .forObserverConnection(observer);
  }

  private ServiceContextScope prepareObserverConnection(
      ServiceContextScope shared, UserScope userScope) {
    var connection = shared.within(null).withObserver(null).withIdentity(userScope.getUser());
    try {
      org.integratedmodelling.klab.api.knowledge.Worldview worldview = null;
      for (var resources : userScope.getServices(ResourcesService.class)) {
        try {
          var available =
              resources.list(org.integratedmodelling.klab.api.knowledge.Worldview.class, userScope);
          if (available != null && !available.isEmpty()) {
            worldview = available.getFirst();
            break;
          }
        } catch (RuntimeException unavailable) {
          userScope.warn(
              "Cannot retrieve observer defaults from resources service " + resources.serviceId());
        }
      }
      var observer =
          org.integratedmodelling.klab.runtime.DefaultObserverPreparation.prepare(
                  worldview, connection, Geometry.UNIVERSAL)
              .join();
      if (observer != null && observer.isEmpty()) {
        throw new IllegalStateException(
            "Default observer resolution returned an empty observation: "
                + observer.getNotifications().stream()
                    .map(Notification::getMessage)
                    .collect(java.util.stream.Collectors.joining("; ")));
      }
      if (observer != null && !observer.isEmpty()) {
        connection.send(
            Message.MessageClass.DigitalTwin,
            Message.MessageType.ObserverResolved,
            Observation.forTransport(observer));
      }
      return connection.forObserverConnection(observer);
    } catch (RuntimeException failure) {
      userScope.warn("Default observer could not be prepared: " + failure.getMessage());
      var ret = connection.forObserverConnection(null);
      ret.getConfiguration()
          .getNotifications()
          .add(
              Notification.warning(
                  "Default observer could not be prepared: " + failure.getMessage()));
      return ret;
    }
  }

  @Override
  public TwinComposition.Activated composeContexts(TwinComposition request, UserScope caller) {
    if (request == null || request.scientific() &&
        !(Boolean.getBoolean("klab.federation.science.enabled") && delegatedSources!=null
            && StorageManagerImpl.canPublishSharedRevisions(this)
            && request.sources().stream().allMatch(s -> s.focusPath().isEmpty()
                && s.observerId()==null)))
      throw new UnsupportedOperationException("Request the fixed-host read-only composition profile");
    if (!serviceId().equals(request.hostId()))
      throw new IllegalArgumentException("Send the composition request to its selected coordinator");
    String principal = compositionPrincipal(caller);
    // The verified caller's default session is independent of either source's owner.
    var session = caller.getUserSession(this);
    if (!(session instanceof ServiceSessionScope destination) || !ScopeManager.allowsManagedScope(destination,caller)
        || !serviceId().equals(destination.getHostServiceId()))
      throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    var coordinator=coordinator(principal,request.requestId(),null);
    if (request.sources().stream().noneMatch(s -> serviceId().equals(s.runtimeId()) && TwinComposition.isProjection(s.contextId())))
      return coordinator.compose(principal,session.getId(),request,compositionSources(caller));
    return coordinator.compose(linkReader(caller,principal),session.getId(),request,compositionSources(caller));
  }

  private static TwinLinkPolicy.Identity linkReader(UserScope caller,String principal) {
    var scope=(ServiceUserScope)caller;
    return TwinLinkPolicy.Identity.verified(principal,scope.authenticatedIssuer(),scope.authenticatedGroupNames());
  }

  private static String compositionPrincipal(UserScope caller) {
    if (!(caller instanceof ServiceUserScope requester) || caller.getType() != Scope.Type.USER
        || caller.getUser() == null || caller.getUser().isAnonymous() || caller.getUser().getUsername() == null
        || caller.getUser().getUsername().isBlank()) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    return org.integratedmodelling.klab.api.knowledge.DefaultObserver.identity(caller.getUser(),
        Objects.toString(requester.authenticatedIssuer(),""));
  }

  private FixedHostCompositions coordinator(String principal,UUID request,String context) {
    var coordinator = knowledgeGraph.compositions();
    if (compositionDirectory != null && Boolean.getBoolean("klab.federation.placement.shared")) {
      var managed = coordinator.placement().managed(principal,request,context);
      if (managed != null) {
        var writer = compositionDirectory.writer(managed);
        if (!serviceId().equals(writer.placement().host())) throw new TwinComposition.Conflict("The composition moved to another host");
        return coordinator.asWriter(writer).notifying(this::notifyDownstream);
      }
    }
    return coordinator.onHost(serviceId()).notifying(this::notifyDownstream);
  }

  private void requireSharedPlacement() {
    if (compositionDirectory == null || !Boolean.getBoolean("klab.federation.placement.shared"))
      throw new UnsupportedOperationException("The shared-store placement profile is disabled");
  }

  /** The creator opts a qualified C into deployment-managed placement. */
  @Override public Coordination.Twin enrollCompositionPlacement(UUID request,UserScope caller) {
    requireSharedPlacement();
    String principal = compositionPrincipal(caller);
    var coordinator = knowledgeGraph.compositions();
    var cut = coordinator.outcome(principal,request);
    if (cut.contextId() == null) throw new TwinComposition.Pending();
    var placement = coordinator.placement();
    String witness = placement.witness(principal,request);
    if (witness == null) {
      authorizeProjection(cut.contextId(),caller);
      witness = StorageManagerImpl.placementWitness(this,cut.contextId(),null);
    }
    var frozen = placement.begin(principal,request,serviceId(),cut.contextId(),witness);
    StorageManagerImpl.placementWitness(this,cut.contextId(),frozen.witness());
    var writer = compositionDirectory.enrollWriter(frozen.twin(),frozen.witness());
    placement.activate(writer);
    return writer.placement();
  }

  /** Operator on the destination. Repeating the request finishes an interrupted two-phase transfer. */
  @Override public Coordination.Twin acceptCompositionHandoff(Coordination.Transfer request,UserScope caller) {
    requireSharedPlacement();
    if (!(caller instanceof ServiceUserScope user) || !user.getRoles().contains(Role.ROLE_ADMINISTRATOR))
      throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    var transfer = compositionDirectory.prepare(request.request(),request.twin(),request.expectedEpoch());
    var target = transfer.successor();
    if (!serviceId().equals(target.placement().host())) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    StorageManagerImpl.placementWitness(this,target.placement().context(),target.storageWitness());
    knowledgeGraph.compositions().placement().install(transfer);
    return compositionDirectory.confirm(transfer).placement();
  }

  @Override public SourceValues.Window readSourceValues(SourceValues.Request request, UserScope caller) {
    compositionPrincipal(caller);
    if (request == null || !serviceId().equals(request.source().runtimeId()))
      throw new SourceExport.Failure(SourceExport.Reason.INVALID);
    String id = request.source().contextId();
    var live = getScopeManager().getScope(id,ContextScope.class);
    if (live != null && authorizedLiveConfiguration(id, caller, live) == null)
      throw new SourceExport.Failure(SourceExport.Reason.NOT_FOUND);
    String operation = knowledgeGraph.authorizeWindow(request,caller);
    var window = StorageManagerImpl.readPublishedWindow(this,request,operation);
    if (!operation.equals(knowledgeGraph.authorizeWindow(request,caller)))
      throw new TwinComposition.Conflict("The source changed while reading the window");
    return window;
  }

  @Override public TwinLinkPolicy twinLinks(String id,UserScope owner) {
    compositionPrincipal(owner);
    return knowledgeGraph.twinLinks(id,serviceId(),owner,null);
  }

  @Override public TwinLinkPolicy setTwinLinks(String id,TwinLinkPolicy policy,UserScope owner) {
    compositionPrincipal(owner);
    return knowledgeGraph.twinLinks(id,serviceId(),owner,Objects.requireNonNull(policy));
  }

  public void setSourcePolicy(String id,UUID grant,org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Policy policy,
                              UserScope caller) {
    compositionPrincipal(caller);
    if (policy != null && (!policy.selection().source().identifies(serviceId(),id) || !grant.equals(policy.grant())
        || policy.expires() <= System.currentTimeMillis())) throw new SourceExport.Failure(SourceExport.Reason.INVALID);
    knowledgeGraph.setSourcePolicy(id,grant,policy,caller);
  }

  public SourceValues.Window readDelegatedValues(SourceValues.Request request,
      java.util.function.Supplier<org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Decision> authority) {
    return readDelegatedValues(request,null,authority);
  }

  public SourceValues.Window readDelegatedValues(SourceValues.Request request,Long sequence,
                                                 java.util.function.Supplier<TwinDelegation.Decision> authority) {
    var before = authority.get();
    if (before.permission() != org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Permission.VALUES)
      throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    String operation = sequence==null ? knowledgeGraph.delegatedWindow(request,before) : knowledgeGraph.delegatedWindow(request,before,sequence);
    var window = StorageManagerImpl.readPublishedWindow(this,request,operation);
    var after = authority.get();
    if (!before.grant().equals(after.grant()) || !before.selection().equals(after.selection())
        || !operation.equals(sequence==null ? knowledgeGraph.delegatedWindow(request,after) : knowledgeGraph.delegatedWindow(request,after,sequence)))
      throw new TwinComposition.Conflict("The source changed while reading a delegated window");
    verifyUpstreamResult(request.publication(),after,null);
    return window;
  }

  public SourceExport.Reply exportDelegated(SourceExport.Request request,TwinDelegation.Decision reader) {
    var reply=knowledgeGraph.delegatedExport(request,reader);
    if (!TwinComposition.isProjection(request.source().contextId())) return reply;
    return releasePublication(request,reply,reader.reader(),release -> knowledgeGraph.delegatedExport(release,reader));
  }

  /** Recheck a producer before handing out a page, including between follower sweeps. */
  private SourceExport.Reply releasePublication(SourceExport.Request request,SourceExport.Reply reply,TwinLinkPolicy.Identity reader,
                                                java.util.function.Consumer<SourceExport.Request> discard) {
    if (request.operation()==SourceExport.Operation.RELEASE) return reply;
    try {
      confirmPublisher(request.source(),reply.generation(),reader,reader);
      return reply;
    } catch (RuntimeException denied) {
      if (request.operation()==SourceExport.Operation.OPEN) {
        try { discard.accept(reply.resume(SourceExport.Operation.RELEASE,null,0)); }
        catch (RuntimeException cleanup) { denied.addSuppressed(cleanup); }
      }
      throw denied;
    }
  }

  /** A producer may name a new recipient only with the contributing providers' approval.
   * No new reader acquires another account's credentials or context privileges. */
  public void checkPublicationPolicy(TwinDelegation.Decision decision,TwinLinkPolicy.Identity beneficiary) {
    knowledgeGraph.checkSourcePolicy(decision,beneficiary);
    var input=decision.selection().source();
    if (beneficiary!=null && TwinComposition.isProjection(input.contextId())) {
      confirmPublisher(input,decision.selection().generation(),decision.reader(),beneficiary);
    }
  }

  private void confirmPublisher(TwinComposition.Source source,UUID generation,TwinLinkPolicy.Identity reader,
                                TwinLinkPolicy.Identity beneficiary) {
    var binding=knowledgeGraph.compositions().onHost(serviceId()).publicationAuthority(reader,source,generation,beneficiary.principal());
    if (binding.isEmpty()) return;
    if (delegatedSources==null) throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
    var authority=binding.get();
    for (var origin : authority.origins()) {
      boolean contributes=authority.contributors().contains(origin.twin()+"/"+origin.generation());
      confirmOrigin(authority.producer(),source.contextId(),authority.grant(),origin.source(),origin.twin(),
          origin.generation(),contributes ? beneficiary : null);
    }
    checkDependencies(source.contextId(),authority.grant(),authority.dependencies());
  }

  public SourceValues.Evidence readDelegatedEvidence(TwinDelegation.Provenance call,TwinDelegation.Decision authority) {
    var evidence=knowledgeGraph.productionEvidence(call,authority);
    verifyUpstreamResult(call.revision(),authority,call.bearer());
    return evidence;
  }

  /** Downstream consent cannot outlive the actual producer's input and dependency proofs. */
  private void verifyUpstreamResult(SourceValues.Revision revision,TwinDelegation.Decision reader,
                                    SourceValues.AuthorityIdentity bearer) {
    if (!TwinComposition.isProjection(revision.source().contextId())) return;
    if (delegatedSources==null) throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
    var recipient=reader.reader();
    var owner=knowledgeGraph.compositions().onHost(serviceId());
    String context=revision.source().contextId();
    var publication=owner.calculations().exported(recipient,revision);
    String principal=publication.producer();
    var stored=publication.stored();
    if (bearer!=null && stored.version().evidence().ports().stream()
        .anyMatch(p -> !bearer.equals(p.evidence().bearerIdentity())))
      throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    var request=owner.requestId(context,principal);
    owner.authorize(context,principal,compositionSources(null));
    checkResultEvidence(request,stored,owner,principal,principal.equals(recipient.principal()) ? null : recipient);
  }

  private java.util.function.Function<SourceExport.Request,SourceExport.Reply> sourceExchange(UserScope caller) {
    var hosts = new HashMap<String,org.integratedmodelling.klab.api.services.RuntimeService>();
    hosts.put(serviceId(),this);
    return request -> {
      var source = hosts.computeIfAbsent(request.source().runtimeId(), id -> compositionSourceHost(id,caller));
      try { return source.exportSource(request,caller); }
      catch (org.integratedmodelling.common.utils.Utils.Http.Client.RequestFailure failure) {
        throw switch (failure.getStatus()) {
          case 400 -> new SourceExport.Failure(SourceExport.Reason.INVALID);
          case 401,403 -> new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
          case 404 -> new SourceExport.Failure(SourceExport.Reason.NOT_FOUND);
          case 409 -> new SourceExport.Failure(SourceExport.Reason.GENERATION);
          case 410 -> new SourceExport.Failure(SourceExport.Reason.EXPIRED);
          case 422 -> new SourceExport.Failure(SourceExport.Reason.SELECTION);
          case 429 -> new SourceExport.Failure(SourceExport.Reason.LEASE_LIMIT);
          case 501 -> new UnsupportedOperationException("The source Runtime does not provide authorized export");
          default -> failure;
        };
      }
    };
  }

  private FixedHostCompositions.Sources compositionSources(UserScope caller) {
    return (context,grant) -> {
      if (grant != null) {
        if (delegatedSources == null) throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
        return delegatedSources.exchange(context,grant);
      }
      if (caller == null) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
      return sourceExchange(caller);
    };
  }

  private java.net.URI delegatedSourceRoute(String host) {
    if (compositionDirectory != null) {
      var service = compositionDirectory.service(host);
      if (service.type() != KlabService.Type.RUNTIME || !service.ready() || !service.protocols().contains(SourceExport.PROFILE))
        throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
      return service.endpoint();
    }
    String url = System.getProperty("klab.federation.source." + host + ".url");
    if (url == null) throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
    return java.net.URI.create(url);
  }

  private java.net.URI dependencyProviderRoute(TwinDelegation.Dependency asset) {
    if (compositionDirectory != null) {
      var service = compositionDirectory.service(asset.provider());
      var type = asset.kind()==TwinDelegation.Kind.MODEL ? KlabService.Type.RESOURCES : KlabService.Type.REASONER;
      if (service.type()!=type || !service.ready() || !service.protocols().contains(TwinDelegation.DEPENDENCY_PROTOCOL))
        throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
      return service.endpoint();
    }
    String url = System.getProperty("klab.federation.dependency."+asset.provider()+".url");
    if (url==null) throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
    return java.net.URI.create(url);
  }

  /** Redeem only a Hub grant that each source recognizes for the creator and this published cut. */
  @Override public TwinComposition.Outcome bindCompositionDelegation(UUID request,UUID grant,UserScope caller) {
    if (grant==null) throw new SourceExport.Failure(SourceExport.Reason.INVALID);
    return bindDependencies(request,new TwinDelegation.Binding(grant,List.of()),caller);
  }

  @Override public TwinComposition.Outcome bindCompositionDependencies(UUID request,TwinDelegation.Binding binding,UserScope caller) {
    return bindDependencies(request,binding,caller);
  }

  private TwinComposition.Outcome bindDependencies(UUID request,TwinDelegation.Binding binding,UserScope caller) {
    var grant = binding.grant();
    String principal = compositionPrincipal(caller);
    if (delegatedSources == null) throw new UnsupportedOperationException("Delegated source reads are disabled");
    var coordinator = coordinator(principal,request,null);
    if (coordinator.boundTo(principal,request,grant)) {
      if (!binding.dependencies().equals(coordinator.dependencies(principal,request,grant)))
        throw new TwinComposition.Conflict("The grant already has a different dependency manifest");
      return coordinator.refresh(principal,request,compositionSources(caller));
    }
    // A nested subscription needs new authority for every original selection, even when two
    // routes reach the same native source. No parent's delegation is inherited by a descendant.
    var branches = coordinator.origins(principal,request);
    var cut = coordinator.outcome(principal,request);
    if (cut.state() != TwinComposition.State.ACTIVE) throw new TwinComposition.Pending();
    if (branches.size()!=cut.sources().size()) throw new TwinComposition.Pending();
    var historySides = new ArrayList<Integer>();
    for (int i = 0; i < branches.size(); i++) {
      var source = branches.get(i);
      var origin = cut.sources().get(i);
      var decision = confirmOrigin(principal,cut.contextId(),grant,source,origin.twin(),origin.generation(),null);
      if (decision.selection().permissions().contains(TwinDelegation.Permission.HISTORY)) historySides.add(i);
    }
    checkDependencies(cut.contextId(),grant,binding.dependencies());
    coordinator.bind(principal,request,binding,cut.projectionRevision(),compositionSources(caller),historySides);
    return coordinator.refresh(principal,request,compositionSources(caller));
  }

  private TwinDelegation.Decision confirmOrigin(String principal,String context,UUID grant,
                                                 TwinComposition.Source source,UUID twin,UUID generation,TwinLinkPolicy.Identity beneficiary) {
    var decision = delegatedSources.check(source.runtimeId(),TwinDelegation.Authorization.release(grant,context,
        source.contextId(),TwinDelegation.Permission.HEADERS,beneficiary));
    if (decision == null || !grant.equals(decision.grant()) || !serviceId().equals(decision.host())
        || !context.equals(decision.context()) || decision.permission()!=TwinDelegation.Permission.HEADERS
        || !principal.equals(org.integratedmodelling.klab.api.knowledge.DefaultObserver.accountIdentity(
            decision.subject(),decision.issuer())) || decision.expires()<=System.currentTimeMillis()
        || !source.equals(decision.selection().source()) || !twin.equals(decision.selection().twin())
        || !generation.equals(decision.selection().generation()))
      throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    return decision;
  }

  private void checkDependencies(String context,UUID grant,List<TwinDelegation.Dependency> dependencies) {
    for (var dependency : dependencies) {
      var check = new TwinDelegation.DependencyRead(grant,context,dependency,null,TwinDelegation.Use.CHECK);
      delegatedSources.dependency(check).verify(check);
    }
  }

  private static int replaySetting(String name,int fallback,int maximum) {
    String key="klab.federation.replay."+name;
    int configured=Integer.parseInt(System.getProperty(key,Integer.toString(fallback)));
    if (configured<1 || configured>maximum) throw new IllegalArgumentException(key+" must be between 1 and "+maximum);
    return configured;
  }

  private void followCompositions() {
    try {
      lastSubscription = knowledgeGraph.compositions().onHost(serviceId()).notifying(this::notifyDownstream)
          .follow(lastSubscription,federationReplayBatch,compositionSources(null),
          federationBoot, s -> checkDependencies(s.context(),s.grant(),s.dependencies()),this::recomputePending);
    } catch (RuntimeException unavailable) {
      Logging.INSTANCE.warn("Could not read the composition replay queue",unavailable);
    }
  }

  /** The worker never borrows a user's logged-in service clients. Its semantic actor lives in C's trust domain. */
  private void recomputePending(FixedHostCompositions.Subscription subscription) {
    var coordinator=knowledgeGraph.compositions().onHost(serviceId());
    var store=coordinator.calculations();
    var jobs=store.pending(subscription);
    if (jobs.isEmpty()) return;
    if (!Boolean.getBoolean("klab.federation.science.enabled")) throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
    // The intent's routes are immutable. Recheck permissions for each actual execution.
    var origins=coordinator.origins(subscription.principal(),subscription.request());
    for (var output : jobs) {
      var actorId=output.calculation().inputs().bearer().authority().provider();
      var reasoner=serviceScope().getServices(Reasoner.class).stream().filter(r -> r instanceof org.integratedmodelling.klab.services.base.BaseService
          && actorId.equals(r.serviceId())).findFirst().orElseThrow(() -> new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE));
      TwinDelegation.Decision principal=null;
      var groups=new HashSet<String>();
      for (var source : origins) {
        var decision=delegatedSources.check(source.runtimeId(),new TwinDelegation.Authorization(subscription.grant(),subscription.context(),
            source.contextId(),TwinDelegation.Permission.HEADERS));
        if (decision==null || !subscription.grant().equals(decision.grant()) || !serviceId().equals(decision.host())
            || !subscription.context().equals(decision.context()) || decision.expires()<=System.currentTimeMillis()
            || !source.equals(decision.selection().source()) || decision.permission()!=TwinDelegation.Permission.HEADERS)
          throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
        if (principal==null) { principal=decision; groups.addAll(decision.groups()); }
        else {
          if (!principal.issuer().equals(decision.issuer()) || !principal.subject().equals(decision.subject())) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
          groups.retainAll(decision.groups());
        }
      }
      var reader=org.integratedmodelling.klab.services.federation.DependencyAccess.localReader(this,principal.issuer(),principal.subject(),List.copyOf(groups));
      if (!subscription.principal().equals(compositionPrincipal(reader))) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
      reader.addService(this); reader.addService(reasoner);
      var session=new ServiceSessionScope(reader);
      session.setId(subscription.context().substring(0,subscription.context().lastIndexOf('.')));
      session.setHostServiceId(serviceId());
      var config=getConfiguration(subscription.context(),reader);
      if (config==null) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
      var scope=new ServiceContextScope(session,config,reader.getUser());
      scope.setId(subscription.context()); scope.setHostServiceId(serviceId());
      var twin=new ProjectedDigitalTwin(config,projectionGraph(subscription.context()));
      scope.setDigitalTwin(twin);
      scope.bindProjectionHost(this);
      try {
        if (scope.getService(Reasoner.class)!=reasoner) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
        var calc=output.calculation();
        prepareComposition(subscription.request(),calc.inputs(),calc,output,reader,null,scope);
      } finally { twin.dispose(); }
    }
    if (jobs.size()==8 && !store.pending(subscription).isEmpty()) throw new TwinComposition.Pending();
  }

  private org.integratedmodelling.klab.api.services.RuntimeService compositionSourceHost(String id,UserScope caller) {
    if (compositionDirectory == null)
      return caller.findService(org.integratedmodelling.klab.api.services.RuntimeService.class,host -> id.equals(host.serviceId()))
          .orElseThrow(() -> new SourceExport.Failure(SourceExport.Reason.NOT_FOUND));
    org.integratedmodelling.klab.api.services.runtime.objects.Coordination.Service route;
    try {
      route = compositionDirectory.service(id);
    } catch (org.integratedmodelling.common.services.federation.FederationHttp.Failure unavailable) {
      if (unavailable.status == 404) throw new SourceExport.Failure(SourceExport.Reason.NOT_FOUND);
      throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
    }
    if (!route.ready() || route.type() != KlabService.Type.RUNTIME || !route.protocols().contains(SourceExport.PROFILE))
      throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
    return org.integratedmodelling.common.services.client.ServiceClientCatalog.INSTANCE.certifiedRuntime(
        route.id(),route.endpoint(),this,caller);
  }

  @Override public TwinComposition.Outcome compositionOutcome(UUID requestId, UserScope caller) {
    String principal = compositionPrincipal(caller);
    var outcome = coordinator(principal,requestId,null).outcome(principal,requestId);
    if (outcome.contextId() != null && authorizeProjection(outcome.contextId(),caller) != outcome.projectionRevision())
      throw new TwinComposition.Conflict("The projection changed during outcome lookup");
    return outcome;
  }

  @Override public TwinComposition.Outcome refreshComposition(UUID requestId, UserScope caller) {
    String principal = compositionPrincipal(caller);
    return coordinator(principal,requestId,null).refresh(principal,requestId,compositionSources(caller));
  }

  private FixedHostCompositions.SelectedRevision selectedRevision(UUID requestId,SourceValues.ProjectedRevision wanted,UserScope caller) {
    String principal = compositionPrincipal(caller);
    var coordinator = coordinator(principal,requestId,null);
    var cut = coordinator.outcome(principal,requestId);
    if (cut.state() != TwinComposition.State.ACTIVE) throw new TwinComposition.Pending();
    if (authorizeProjection(cut.contextId(),caller) != wanted.projectionRevision())
      throw new TwinComposition.Conflict("The composition cut changed");
    return coordinator.selectedRevision(principal,requestId,wanted);
  }

  @Override public SourceValues.Evidence readCompositionEvidence(UUID requestId,SourceValues.ProjectedRevision revision,UserScope caller) {
    var input = selectedRevision(requestId,revision,caller);
    if (input.grant() == null) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    var evidence = delegatedSources.evidence(input.context(),input.grant(),input.revision());
    if (!input.equals(selectedRevision(requestId,revision,caller))) throw new TwinComposition.Conflict("The source cut changed");
    return evidence.verify(input.revision());
  }

  @Override public SourceValues.VerifiedInputs verifyCompositionInputs(UUID requestId,SourceValues.Inputs inputs,UserScope caller) {
    return prepareComposition(requestId,inputs,null,null,caller,null).evidence();
  }

  @Override public SourceValues.CalculatedWindow calculateCompositionWindow(UUID requestId,SourceValues.Calculation request,UserScope caller) {
    return prepareComposition(requestId,request.inputs(),request,null,caller,null).window();
  }

  @Override public SourceValues.ResultVersion publishCompositionResult(UUID requestId,SourceValues.Output output,UserScope caller) {
    var calculation=output.calculation();
    return prepareComposition(requestId,calculation.inputs(),calculation,output,caller,null).stored().version();
  }

  private record InputCheck(SourceValues.VerifiedInputs evidence,SourceValues.CalculatedWindow window,RetainedCalculations.Stored stored) {}

  private InputCheck prepareComposition(UUID requestId,SourceValues.Inputs inputs,SourceValues.Calculation calculation,
                                        SourceValues.Output output,UserScope caller,Observation submitted) {
    return prepareComposition(requestId,inputs,calculation,output,caller,submitted,null);
  }

  private InputCheck prepareComposition(UUID requestId,SourceValues.Inputs inputs,SourceValues.Calculation calculation,
                                        SourceValues.Output output,UserScope caller,Observation submitted,ServiceContextScope workerScope) {
    String principal = compositionPrincipal(caller);
    if (delegatedSources == null) throw new UnsupportedOperationException("Delegated source evidence is disabled");
    var coordinator = coordinator(principal,requestId,null);
    if (calculation!=null && (!Boolean.getBoolean("klab.federation.science.enabled") || !coordinator.request(principal,requestId).scientific()))
      throw ProjectionGraph.readOnly();
    var cut = coordinator.outcome(principal,requestId);
    if (cut.contextId() == null) throw new TwinComposition.Pending();
    if (output!=null) {
      var prior=coordinator.calculations().submitted(cut.contextId(),principal,output);
      if (prior!=null) {
        authorizeResult(requestId,prior,coordinator,principal,caller);
        verifySubmitted(submitted,prior.version().evidence(),prior.version().unit());
        return new InputCheck(prior.version().evidence(),null,prior);
      }
    }
    var config = workerScope==null ? getConfiguration(cut.contextId(),caller) : workerScope.getConfiguration();
    if (config == null || !cut.contextId().equals(config.getId())) throw new SourceExport.Failure(SourceExport.Reason.NOT_FOUND);
    var scope = workerScope==null ? (ServiceContextScope)attachProjection(config,(ServiceUserScope)caller) : workerScope;
    var heads = new LinkedHashMap<Long,String>();
    for (var port : inputs.ports()) {
      String prior = heads.putIfAbsent(port.observationId(),port.revision());
      if (prior != null && !prior.equals(port.revision()))
        throw new TwinComposition.Conflict("One observation has two requested publications at this cut");
    }
    var selected = coordinator.selectedRevisions(principal,requestId,inputs.projectionRevision(),heads);
    var grant = selected.values().iterator().next().grant();
    if (grant==null) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    var dependencies = coordinator.dependencies(principal,requestId,grant);
    if (inputs.bearer()!=null && !dependencies.contains(inputs.bearer().authority())
        || inputs.model()!=null && !dependencies.contains(inputs.model()))
      throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    var evidence = new HashMap<Long,SourceValues.Evidence>();
    var sequences = new HashMap<UUID,Long>();
    if (output!=null) for (var checkpoint : cut.sources()) sequences.put(checkpoint.twin(),checkpoint.sequence());
    var authorities = new LinkedHashMap<TwinComposition.Source,TwinDelegation.Authorization>();
    for (var entry : selected.entrySet()) {
      var input = entry.getValue();
      if (input.grant() == null) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
      var origin = input.revision();
      evidence.put(entry.getKey(),sourceEvidence(input,inputs.bearer(),sequences.get(origin.twin())));
      authorities.putIfAbsent(origin.source(),new TwinDelegation.Authorization(input.grant(),input.context(),
          origin.source().contextId(),TwinDelegation.Permission.PROVENANCE));
    }
    if (inputs.model()!=null) for (var source : authorities.keySet()) checkDerivation(source,grant,cut.contextId(),calculation!=null,output!=null);
    var twin = (ProjectedDigitalTwin)scope.getDigitalTwin();
    try (var admission = twin.evidenceCycles(this).admit(scope,true).join()) {
      var verified = FederatedInputEvidence.verify(admission.scope(),inputs,evidence);
      TwinDelegation.AuthorityTerm commonBearer = null;
      TwinDelegation.DependencyReply preparation = null;
      var releases = new ArrayList<TwinDelegation.DependencyRead>();
      for (var asset : dependencies) {
        String code = inputs.bearer()!=null && asset.equals(inputs.bearer().authority()) ? inputs.bearer().code() : null;
        boolean anotherModel = inputs.model()!=null && asset.kind()==TwinDelegation.Kind.MODEL && !asset.equals(inputs.model());
        var use = asset.equals(inputs.model()) ? TwinDelegation.Use.PREPARE : anotherModel ? TwinDelegation.Use.CHECK : TwinDelegation.Use.READ;
        TwinDelegation.SemanticRecipient recipient = null;
        if (asset.kind()==TwinDelegation.Kind.MODEL && !anotherModel) {
          var endpoint = admission.scope().getService(Reasoner.class).getUrl();
          if (endpoint==null) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
          recipient = new TwinDelegation.SemanticRecipient(verified.reasoner(),java.net.URI.create(endpoint.toExternalForm()));
        }
        var read = new TwinDelegation.DependencyRead(grant,cut.contextId(),asset,code,use,recipient);
        var reply = delegatedSources.dependency(read).verify(read);
        releases.add(new TwinDelegation.DependencyRead(grant,cut.contextId(),asset,null,TwinDelegation.Use.CHECK,recipient));
        if (use==TwinDelegation.Use.PREPARE) preparation=reply;
        else if (use==TwinDelegation.Use.READ) FederatedInputEvidence.verifyDependency(reply,verified,admission.scope());
        if (code!=null) {
          FederatedInputEvidence.verifyBearer(reply,admission.scope());
          commonBearer = reply.term();
        }
      }
      SourceValues.ModelAdmission modelAdmission = null;
      FederatedInputEvidence.Prepared program = null;
      if (preparation!=null && commonBearer!=null) {
        var focus = output==null ? admission.scope().getObservation(coordinator.bearerId(principal,requestId,inputs.projectionRevision(),
            verified.ports().getFirst().evidence())) : coordinator.calculations().studyArea(cut.contextId(),principal,grant,verified,inputs.bearer());
        var bound = FederatedInputEvidence.admit(preparation,verified,dependencies,admission.scope(),focus);
        program = FederatedInputEvidence.compile(bound,preparation.dependency(),verified);
        modelAdmission = program.evidence();
      }
      var result = new SourceValues.VerifiedInputs(verified.context(),verified.projectionRevision(),verified.reasoner(),
          verified.semanticFingerprint(),verified.ports(),commonBearer,modelAdmission).verify(inputs);
      if (submitted!=null)
        verifySubmitted(submitted,result,Objects.toString(program.actuator().getObservation().getObservable().getUnit(),null));
      var store = output==null ? null : coordinator.calculations();
      String operation = output==null ? null : RetainedCalculations.operation(output,result);
      var previous = store==null ? null : store.head(cut.contextId(),principal,grant,output,operation);
      var stored = previous==null ? null : previous.sameOperation();
      var window = calculation==null || stored!=null ? null : calculateWindow(program,calculation,result,selected,sequences);
      var proof = output==null || stored!=null ? null : FederatedInputEvidence.resultProof(program,result,dependencies);
      var target = program==null ? null : (ObservationImpl)program.actuator().getObservation();
      var staged = proof==null ? null : StorageManagerImpl.stageCalculation(this,cut.contextId(),target,window,operation,previous.root());
      for (var entry : authorities.entrySet()) {
        var source = entry.getKey();
        delegatedSources.check(source.runtimeId(),entry.getValue());
        if (inputs.model()!=null) checkDerivation(source,grant,cut.contextId(),calculation!=null,output!=null);
      }
      if (calculation!=null) {
        // A selected observation or its recorded participant can leave the export while its source ACL stays valid.
        for (var entry : selected.entrySet()) {
          var input=entry.getValue();
          if (!evidence.get(entry.getKey()).equals(sourceEvidence(input,inputs.bearer(),sequences.get(input.revision().twin()))))
            throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
        }
      }
      for (var release : releases) delegatedSources.dependency(release).verify(release);
      if (coordinator.authorize(cut.contextId(),principal,compositionSources(caller)) != inputs.projectionRevision()
          || !selected.equals(coordinator.selectedRevisions(principal,requestId,inputs.projectionRevision(),heads)))
        throw new TwinComposition.Conflict("The selected source cut changed during verification");
      if (staged!=null) {
        var checkpoints = selected.values().stream().map(input -> {
          var origin=input.revision();
          var sourceCut=cut.sources().stream().filter(c -> origin.twin().equals(c.twin()) && origin.generation().equals(c.generation())).findFirst().orElseThrow();
          return new FixedHostCompositions.HistoricalRevision(input,sourceCut.sequence());
        }).toList();
        stored=store.publish(cut.contextId(),principal,grant,output,window,proof,checkpoints,target,staged);
      } else if (stored!=null && (previous.pending() || !Objects.equals(stored.version().revision(),previous.root()))) {
        store.reuse(cut.contextId(),principal,grant,output,stored);
      }
      return new InputCheck(result,window,stored);
    }
  }

  private SourceValues.Evidence sourceEvidence(FixedHostCompositions.SelectedRevision input,SourceValues.AuthorityIdentity bearer,Long sequence) {
    var origin=input.revision();
    var reply=sequence!=null ? delegatedSources.evidence(input.context(),input.grant(),origin,bearer,sequence)
        : bearer==null ? delegatedSources.evidence(input.context(),input.grant(),origin)
        : delegatedSources.evidence(input.context(),input.grant(),origin,bearer);
    return reply.verify(origin,bearer);
  }

  private static void verifySubmitted(Observation submitted,SourceValues.VerifiedInputs result,String unit) {
    if (submitted!=null && (!result.admission().observable().equals(submitted.getObservable().getUrn())
        || submitted.getObservable().getUnit()!=null && !Objects.equals(unit,submitted.getObservable().getUnit().toString())
        || submitted.getObservable().getArtifactType()!=null && submitted.getObservable().getArtifactType()!=org.integratedmodelling.klab.api.knowledge.Artifact.Type.NUMBER
        || submitted.getGeometry()!=null && !submitted.getGeometry().encode().equals(result.ports().getFirst().evidence().production().support())))
      throw new TwinComposition.Conflict("The selected model differs from the submitted observable, unit or support");
  }

  private void checkDerivation(TwinComposition.Source source,UUID grant,String context,boolean releaseValues,boolean retain) {
    checkDerivation(source,grant,context,releaseValues,retain,null);
  }

  private void checkDerivation(TwinComposition.Source source,UUID grant,String context,boolean releaseValues,
                               boolean retain,TwinLinkPolicy.Identity beneficiary) {
    delegatedSources.check(source.runtimeId(),new TwinDelegation.Authorization(grant,context,source.contextId(),TwinDelegation.Permission.DERIVE));
    if (releaseValues)
      delegatedSources.check(source.runtimeId(),new TwinDelegation.Authorization(grant,context,source.contextId(),TwinDelegation.Permission.VALUES));
    if (retain) {
      delegatedSources.check(source.runtimeId(),TwinDelegation.Authorization.release(grant,context,source.contextId(),TwinDelegation.Permission.RETAIN,beneficiary));
      delegatedSources.check(source.runtimeId(),new TwinDelegation.Authorization(grant,context,source.contextId(),TwinDelegation.Permission.HISTORY));
    }
  }

  @Override public SourceValues.RetainedResult readCompositionResult(UUID request,SourceValues.ResultLookup lookup,UserScope caller) {
    var principal=compositionPrincipal(caller);
    var coordinator=coordinator(principal,request,null);
    var cut=coordinator.outcome(principal,request);
    if (cut.contextId()==null || delegatedSources==null) throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
    coordinator.authorize(cut.contextId(),principal,compositionSources(caller));
    var store=coordinator.calculations();
    var stored=store.read(cut.contextId(),principal,lookup);
    checkResultEvidence(request,stored,coordinator,principal);
    var window=StorageManagerImpl.readCalculation(this,cut.contextId(),stored.version());
    authorizeResult(request,stored,coordinator,principal,caller);
    return new SourceValues.RetainedResult(stored.version(),window).verify(lookup);
  }

  private void authorizeResult(UUID request,RetainedCalculations.Stored stored,FixedHostCompositions coordinator,String principal,UserScope caller) {
    coordinator.authorize(stored.version().evidence().context(),principal,compositionSources(caller));
    checkResultEvidence(request,stored,coordinator,principal);
  }

  private void checkResultEvidence(UUID request,RetainedCalculations.Stored stored,FixedHostCompositions coordinator,String principal) {
    checkResultEvidence(request,stored,coordinator,principal,null);
  }

  private void checkResultEvidence(UUID request,RetainedCalculations.Stored stored,FixedHostCompositions coordinator,
                                   String principal,TwinLinkPolicy.Identity beneficiary) {
    var evidence=stored.version().evidence();
    var context=evidence.context();
    var dependencies=coordinator.dependencies(principal,request,stored.grant());
    checkDependencies(context,stored.grant(),dependencies);
    for (var source : stored.sources()) {
      var input=source.input().revision();
      var expected=evidence.ports().stream().map(SourceValues.VerifiedPort::evidence).filter(p -> p.twin().equals(input.twin())
          && p.generation().equals(input.generation()) && p.observationId()==input.observationId() && p.revision().equals(input.revision())).findFirst().orElseThrow();
      checkDerivation(input.source(),stored.grant(),context,true,true,beneficiary);
      var actual=delegatedSources.evidence(context,stored.grant(),input,expected.bearerIdentity(),source.sequence()).verify(input,expected.bearerIdentity());
      if (!expected.equals(actual)) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    }
    if (!coordinator.boundTo(principal,request,stored.grant())) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
  }

  private SourceValues.CalculatedWindow calculateWindow(FederatedInputEvidence.Prepared program,SourceValues.Calculation calculation,
      SourceValues.VerifiedInputs verified,Map<Long,FixedHostCompositions.SelectedRevision> selected,Map<UUID,Long> sequences) {
    var model = program.producer().model();
    if (model.getComputation().size()!=1 || !(model.getObservables().getFirst().getUnit()
        instanceof org.integratedmodelling.klab.api.data.mediation.impl.UnitImpl outputUnit))
      throw new UnsupportedOperationException("The selected numeric model requires one expression and a declared output unit");
    var windows = new LinkedHashMap<String,SourceValues.Window>();
    var distinct = new HashMap<Long,SourceValues.Window>();
    for (var input : verified.ports()) {
      var port = input.port();
      var range = calculation.range(port);
      var data = distinct.computeIfAbsent(port.observationId(),id -> {
        var source = selected.get(id);
        var request = source.range(range);
        var sequence=sequences.get(request.twin());
        var window=sequence==null ? delegatedSources.values(source.context(),source.grant(),request)
            : delegatedSources.values(source.context(),source.grant(),request,sequence);
        return window.verify(request);
      });
      if (!input.evidence().production().support().equals(data.geometry()) || !input.evidence().production().observable().equals(data.observable()))
        throw new TwinComposition.Conflict("The immutable window differs from the producing activity");
      windows.put(port.name(),data);
    }
    var bytes = org.integratedmodelling.klab.runtime.computation.FederatedScalarComputation.execute(
        program.actuator(),model.getComputation().getFirst(),program.producer().context(),windows);
    var layout = windows.values().iterator().next();
    return new SourceValues.CalculatedWindow(verified,calculation.partition(),calculation.offset(),calculation.count(),
        outputUnit.getDefinition(),layout.geometry(),layout.partitionGeometry(),layout.slice(),layout.timestamp(),layout.curve(),bytes).verify(calculation);
  }

  @Override public SourceValues.Window readCompositionValues(UUID requestId,SourceValues.InProjection window,UserScope caller) {
    var input = selectedRevision(requestId,window.publication(),caller);
    var selectedRange = input.range(window);
    SourceValues.Window result;
    if (input.grant() != null) {
      if (delegatedSources == null) throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
      result = delegatedSources.values(input.context(),input.grant(),selectedRange);
    } else {
      String host = selectedRange.source().runtimeId();
      var owner = serviceId().equals(host) ? this : compositionSourceHost(host,caller);
      result = owner.readSourceValues(selectedRange,caller);
    }
    if (!input.equals(selectedRevision(requestId,window.publication(),caller))) throw new TwinComposition.Conflict("The source cut changed");
    return result.verify(selectedRange);
  }

  private FixedHostCompositions.HistoricalRevision historicalRevision(UUID request,SourceValues.ProjectedRevision wanted,UserScope caller) {
    String principal = compositionPrincipal(caller);
    if (delegatedSources==null) throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
    var coordinator = coordinator(principal,request,null);
    var stored = coordinator.historicalRevision(principal,request,wanted);
    coordinator.authorize(stored.input().context(),principal,compositionSources(caller));
    return stored;
  }

  @Override public SourceValues.Window readCompositionHistoricalValues(UUID request,SourceValues.InProjection window,UserScope caller) {
    var cut = historicalRevision(request,window.publication(),caller);
    var input = cut.input();
    var range = input.range(window);
    var result = delegatedSources.values(input.context(),input.grant(),range,cut.sequence()).verify(range);
    if (!cut.equals(historicalRevision(request,window.publication(),caller))) throw new TwinComposition.Conflict("The historical grant changed");
    return result;
  }

  @Override public SourceValues.Evidence readCompositionHistoricalEvidence(UUID request,SourceValues.ProjectedRevision revision,UserScope caller) {
    var cut = historicalRevision(request,revision,caller);
    var input = cut.input();
    var result = delegatedSources.evidence(input.context(),input.grant(),input.revision(),null,cut.sequence()).verify(input.revision());
    if (!cut.equals(historicalRevision(request,revision,caller))) throw new TwinComposition.Conflict("The historical grant changed");
    return result;
  }

  @Override public synchronized void deleteComposition(UUID requestId, UserScope caller) {
    String principal = compositionPrincipal(caller);
    FixedHostCompositions coordinator;
    try { coordinator = coordinator(principal,requestId,null); }
    catch (FederationHttp.Failure retired) {
      if (retired.status != 410) throw retired;
      return;
    }
    var outcome = coordinator.outcome(principal,requestId);
    try {
      coordinator.delete(principal,requestId,compositionSources(caller));
      if (coordinator.writer() != null) compositionDirectory.retire(coordinator.writer());
    }
    finally { if (outcome.contextId() != null) getScopeManager().releaseScope(outcome.contextId()); }
  }

  /** A signal-only watch must be explicitly installed by the owner of both contexts. */
  @Override
  public void watchComposition(String destination, String source, boolean subscribe, UserScope caller) {
    String principal = compositionPrincipal(caller);
    var host = coordinator(principal, null, source);
    long authorized = subscribe ? host.authorize(source, principal, compositionSources(caller)) : 0;
    host.watch(source, principal, destination, subscribe, authorized);
  }

  /** Only called after commit. Offline contexts consume their durable handler backlog on reopen. */
  public void notifyDownstream(String source, Collection<String> destinations, long revision) {
    notifyDownstream(source, destinations, revision, false);
  }

  public void notifyDownstream(String source, Collection<String> destinations, long revision,
                               boolean parentValuesChanged) {
    for (String id : destinations) {
      try {
        var scope = getScopeManager().getScope(id, ServiceContextScope.class);
        if (scope == null || !(scope.getDigitalTwin() instanceof DigitalTwinImpl twin)) continue;
        if (parentValuesChanged) twin.parentValuesCommitted(source, scope);
        twin.contextEventsCommitted();
        scope.publishUpstream(new org.integratedmodelling.klab.api.digitaltwin.ContextEvent.UpstreamChange(
            id, source, revision));
      } catch (RuntimeException failure) {
        Logging.INSTANCE.warn("Unable to notify downstream context " + id + ": " + failure.getMessage());
      }
    }
  }

  private long authorizeProjection(String id, UserScope caller) {
    String principal = compositionPrincipal(caller);
    return coordinator(principal,null,id).authorize(id,principal,compositionSources(caller));
  }

  private ProjectionGraph projectionGraph(String context) {
    return knowledgeGraph.projection(context,viewer -> authorizeProjection(context,viewer),(viewer,result) -> {
      String principal=compositionPrincipal(viewer);
      var host=coordinator(principal,null,context);
      authorizeResult(host.requestId(context,principal),result,host,principal,viewer);
    });
  }

  private ContextScope attachProjection(DigitalTwin.Configuration config, ServiceUserScope caller) {
    String id = config.getId();
    var live = getScopeManager().getScope(id,ServiceContextScope.class);
    if (live == null) {
      String sessionId = id.substring(0,id.lastIndexOf('.'));
      var session = getScopeManager().getOrCreateSessionScope(sessionId,null,caller,serviceId());
      if (session == null) throw new IllegalStateException("Could not recover the composition's destination session");
      live = new ServiceContextScope(session.forRequest(caller),config,caller.getUser());
      live.setId(id);
      live.setHostServiceId(serviceId());
      var graph = projectionGraph(id);
      live.setDigitalTwin(new ProjectedDigitalTwin(config,graph));
      live.bindProjectionHost(this);
      getScopeManager().registerScope(live);
    }
    return observerConnection(live.forRequest(caller),caller);
  }

  @Override
  public SourceExport.Reply exportSource(SourceExport.Request request, UserScope caller) {
    if (caller == null || caller.getUser() == null || caller.getType() != Scope.Type.USER || caller.getUser().isAnonymous()
        || caller.getUser().getUsername() == null || caller.getUser().getUsername().isBlank())
      throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    if (request == null || !serviceId().equals(request.source().runtimeId()))
      throw new SourceExport.Failure(SourceExport.Reason.INVALID);
    var id = request.source().contextId();
    if (TwinComposition.isProjection(id)) {
      var reader=linkReader(caller,compositionPrincipal(caller));
      var publication=request.operation()==SourceExport.Operation.LINEAGE
          ? knowledgeGraph.compositions().onHost(serviceId()).lineage(reader,request.source())
          : knowledgeGraph.exportSource(request,caller);
      return releasePublication(request,publication,reader,release -> knowledgeGraph.exportSource(release,caller));
    }
    var live = getScopeManager().getScope(id, ContextScope.class);
    if (live != null && authorizedLiveConfiguration(id, caller, live,
        caller instanceof ServiceUserScope service ? service.authenticatedGroups() : caller.getUser().getGroups()) == null)
      throw new SourceExport.Failure(SourceExport.Reason.NOT_FOUND);
    var reply = knowledgeGraph.exportSource(request, caller);
    if (compositionDirectory != null && request.operation() == SourceExport.Operation.OPEN) {
      try {
        compositionDirectory.place(new org.integratedmodelling.klab.api.services.runtime.objects.Coordination.Twin(
            reply.twin(),reply.generation(),reply.contextId(),serviceId(),0,1));
      } catch (RuntimeException unavailable) {
        // The caller has not received the grant. Release the pin on the enrolled source.
        knowledgeGraph.exportSource(reply.resume(SourceExport.Operation.RELEASE,null,0),caller);
        throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
      }
    }
    return reply;
  }

  @Override
  public DigitalTwin.Configuration getConfiguration(String scopeId, UserScope scope) {
    if (scope == null || scope.getUser() == null) return null;
    if (TwinComposition.isProjection(scopeId)) {
      try { authorizeProjection(scopeId,scope); }
      catch (SourceExport.Failure e) {
        if (e.reason == SourceExport.Reason.NOT_FOUND) return null;
        throw e;
      }
      return DigitalTwin.Configuration.builder().id(scopeId).serviceId(serviceId()).serverUrl(getUrl())
          .url(Utils.URLs.newURL(getUrl()+"/dt/"+scopeId)).owner(scope.getUser().getUsername())
          .accessRights(ResourcePrivileges.empty()).name("Federated observation headers")
          .persistence(Persistence.EXPLICIT_ACTION).build();
    }
    var contextScope = getScopeManager().getScope(scopeId, ContextScope.class);
    if (contextScope == null) {
      var persisted = knowledgeGraph.getAuthorizedConfiguration(scopeId, scope);
      if (persisted instanceof ConfigurationImpl configuration) {
        configuration.setServiceId(serviceId());
        configuration.setServiceUrl(getUrl());
        configuration.setUrl(Utils.URLs.newURL(getUrl() + "/dt/" + scopeId));
      }
      return persisted;
    }

    return authorizedLiveConfiguration(scopeId, scope, contextScope);
  }

  private DigitalTwin.Configuration authorizedLiveConfiguration(String scopeId, UserScope scope, ContextScope contextScope) {
    return authorizedLiveConfiguration(scopeId,scope,contextScope,scope.getUser().getGroups());
  }

  private DigitalTwin.Configuration authorizedLiveConfiguration(String scopeId,UserScope scope,ContextScope contextScope,
      java.util.Collection<org.integratedmodelling.klab.api.identities.Group> groups) {
    var configuration = contextScope.getConfiguration();
    if (templateInstance(configuration) && !knowledgeGraph.isPublishedDeployment(scopeId)) return null;
    var requestingUser = scope.getUser();
    var owner = configuration.getOwner();
    var accessRights = configuration.getAccessRights();
    if ((owner != null && owner.equals(requestingUser.getUsername()))
        || (accessRights != null
            && accessRights.checkAuthorization(
                requestingUser.getUsername(), groups))) {
      return configuration;
    }

    Logging.INSTANCE.warn(
        "User "
            + requestingUser.getUsername()
            + " is not authorized to retrieve configuration for context "
            + scopeId);
    throw new org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException(
        "Context is not accessible to the requesting user");
  }

  private ContextScope reconstructContext(
      DigitalTwin.Configuration configuration, UserScope userScope) {
    // TODO find the scope in the knowledge graph. If existing, recreate the scope and the owning
    //  session.
    if (configuration == null || configuration.getId() == null) {
      Logging.INSTANCE.error(
          "Cannot reconstruct context: missing configuration or context ID for user "
              + (userScope == null || userScope.getUser() == null
                  ? "<unknown>"
                  : userScope.getUser().getUsername()));
      return null;
    }

    if (userScope == null) {
      Logging.INSTANCE.error(
          "Cannot reconstruct context " + configuration.getId() + ": missing user scope");
      return null;
    }

    if (!configuration.getId().contains(".")) {
      Logging.INSTANCE.error(
          "Cannot reconstruct context "
              + configuration.getId()
              + ": context ID does not contain a session prefix");
      return null;
    }

    var sessionId = configuration.getId().substring(0, configuration.getId().lastIndexOf("."));
    var session = getScopeManager().getScope(sessionId, SessionScope.class);
    if (session == null) {
      if (userScope instanceof ServiceUserScope serviceUserScope) {
        var serviceSession = new ServiceSessionScope(serviceUserScope);
        serviceSession.setStatus(Scope.Status.WAITING);
        serviceSession.setId(sessionId);
        serviceSession.setName(sessionId);
        serviceSession.setHostServiceId(serviceId());
        serviceSession
            .getData()
            .put(
                org.integratedmodelling.klab.services.scopes.ScopeManager.PERSISTED_SESSION_OWNER,
                configuration.getOwner());
        if (configuration.getSessionFederationId() != null) {
          serviceSession
              .getData()
              .put(
                  org.integratedmodelling.klab.services.scopes.ScopeManager.SESSION_FEDERATION,
                  configuration.getSessionFederationId());
        }
        for (var service : userScope.getServices(KlabService.class)) {
          serviceSession.addService(service);
        }
        declareSessionScope(serviceSession, userScope, null);
        session = serviceSession;
        Logging.INSTANCE.info(
            "Reconstructed missing parent session "
                + sessionId
                + " while reconnecting context "
                + configuration.getId());
      } else {
        Logging.INSTANCE.error(
            "Cannot reconstruct context "
                + configuration.getId()
                + ": user scope is not service-side ("
                + (userScope == null ? "<null>" : userScope.getClass().getName())
                + ")");
        return null;
      }
    }

    if (!(session instanceof ServiceSessionScope serviceSessionScope)) {
      Logging.INSTANCE.error(
          "Cannot reconstruct context "
              + configuration.getId()
              + ": session "
              + sessionId
              + " is "
              + session.getClass().getName());
      return null;
    }
    var requester = (ServiceUserScope) userScope;
    var ret =
        new ServiceContextScope(
            serviceSessionScope.forRequest(requester), configuration, userScope.getUser());
    if (!userScope.getUser().getUsername().equals(ret.getUser().getUsername())) {
      ret = ret.withIdentity(userScope.getIdentity());
    }

    declareContextScope(ret, session, userScope);

    return ret;
  }

  @Override
  public boolean releaseSession(SessionScope scope) {
    return releaseSession(scope, false);
  }

  private synchronized boolean releaseSession(SessionScope scope, boolean agentTerminated) {
    if (!(scope instanceof ServiceSessionScope requester)) return false;
    var registered = getScopeManager().getScope(scope.getId(), ServiceSessionScope.class);
    if (registered == null
        || !org.integratedmodelling.klab.services.scopes.ScopeManager.allowsManagedScope(
            registered, requester)
        || (org.integratedmodelling.klab.services.scopes.ScopeManager.isSharedDefaultSession(
                registered)
            && !requester
                .getRoles()
                .contains(
                    org.integratedmodelling.klab.services.application.security.Role
                        .ROLE_ADMINISTRATOR))) return false;
    try {
      if (agentTerminated) {
        registered.closeAfterAgentTermination();
      } else {
        registered.close();
      }
      return true;
    } catch (Throwable t) {
      // shut up
    }
    return false;
  }

  @Override
  public synchronized boolean releaseContext(ContextScope scope) {
    if (scope != null && TwinComposition.isProjection(scope.getId())) {
      var caller = scope.getParentScope(Scope.Type.USER, UserScope.class);
      knowledgeGraph.compositions().requestId(scope.getId(), compositionPrincipal(caller));
      scope.close();
      return true;
    }
    try {
      scope.close();
      return true;
    } catch (Throwable t) {
      // shut up
    }
    return false;
  }

  /** Delete an inactive twin using the same graph and storage cleanup as orphan maintenance. */
  public synchronized void deleteInactiveTwin(DigitalTwin.Configuration configuration) {
    var id = configuration.getId();
    if (TwinComposition.isProjection(id))
      throw new KlabIllegalArgumentException("Delete the projection through its composition request");
    if (id == null || id.lastIndexOf('.') <= 0 || id.endsWith(".") || !id.equals(id.strip())
        || id.indexOf('/') >= 0 || id.indexOf('\\') >= 0 || id.indexOf(':') >= 0) {
      throw new KlabIllegalArgumentException("Invalid digital twin identifier");
    }
    if (getScopeManager().getScope(id, ContextScope.class) != null) {
      throw new KlabIllegalArgumentException("The digital twin is active");
    }
    var context = new ContextInfo();
    context.setConfiguration(configuration);
    knowledgeGraph.deleteContext(context, serviceScope());
    StorageManagerImpl.removeStorage(context, this);
  }

  @Override
  public <T extends RuntimeAsset> List<T> queryKnowledgeGraph(
      KnowledgeGraph.Query<T> knowledgeGraphQuery, Scope scope) {
    if (scope == null)
      throw new KnowledgeGraph.QueryException(
          KnowledgeGraph.QueryException.Code.BACKEND_UNAVAILABLE,
          "Context is unavailable; reconnect the digital twin or retry after initialization");
    if (scope instanceof ContextScope contextScope) {
      var twin = contextScope.getDigitalTwin();
      var knowledgeGraph = twin == null ? null : twin.getKnowledgeGraph();
      if (knowledgeGraph == null)
        throw new KnowledgeGraph.QueryException(
            KnowledgeGraph.QueryException.Code.BACKEND_UNAVAILABLE,
            "Knowledge graph is not ready for context " + contextScope.getId());
      if (knowledgeGraphQuery instanceof KnowledgeGraphQuery<T> qc) {
        if (qc.getResultType() == null) {
          throw new KnowledgeGraph.QueryException(
              KnowledgeGraph.QueryException.Code.INVALID_QUERY, "Missing result type");
        }
        return knowledgeGraph.query(
            knowledgeGraphQuery, (Class<T>) qc.getResultType().getAssetClass(), scope);
      }
      throw new KnowledgeGraph.QueryException(
          KnowledgeGraph.QueryException.Code.UNSUPPORTED_QUERY, "Unsupported query representation");
    }
    throw new KnowledgeGraph.QueryException(
        KnowledgeGraph.QueryException.Code.INVALID_QUERY, "A context scope is required");
  }

  @Override
  public <T extends Serializable> T retrieveAsset(
      String urn, Scheduler.Event locator, Class<T> assetClass, Scope scope) {
    if (scope instanceof ContextScope && RuntimeAsset.class.isAssignableFrom(assetClass)) {
      var asset =
          Observation.class.isAssignableFrom(assetClass)
              ? resolveUrn(urn, KlabAsset.KnowledgeClass.OBSERVATION, scope)
              : ((ContextScope) scope)
                  .getDigitalTwin()
                  .getKnowledgeGraph()
                  .getAsset(urn, scope, RuntimeAsset.class);
      if (asset != null && assetClass.isInstance(asset)) {
        return assetClass.cast(asset);
      }
    }
    return null;
  }

  /**
   * Return a default sharding strategy for any observation based on the stored settings
   *
   * @return
   */
  @Override
  public Data.ShardingStrategy getDefaultShardingStrategy(
      Observation observation, ContextScope scope) {

    var ret = Data.ShardingStrategy.neutral();
    ret.setDataType(
        switch (observation.getObservable().getContextualization()) {
          case QUANTIFICATION, MEASURE, VALUATION -> Storage.Type.DOUBLE;
          case CATEGORIZATION -> Storage.Type.KEYED;
          case VERIFICATION -> Storage.Type.BOOLEAN;
          default ->
              throw new KlabIllegalStateException(
                  "Unexpected observable type for sharding strategy");
        });

    // apply settings to modify defaults. TODO may need the short float option in the scope config
    // too
    var forceFloats = settings.get(Setting.USE_SHORT_FLOAT_REPRESENTATION, Boolean.class);
    var forceScalar = !settings.get(Setting.PARALLELIZE_OBSERVATIONS, Boolean.class);
    if (ret.getDataType() == Storage.Type.DOUBLE && forceFloats) {
      ret.setDataType(Storage.Type.FLOAT);
    }

    var geometrySlice = observation.getGeometry().without(Geometry.Dimension.Type.TIME);
    var space = geometrySlice.dimension(Geometry.Dimension.Type.SPACE);

    var fillCurve = Data.FillCurve.D1_LINEAR;
    if (space != null && space.isRegular()) {
      fillCurve =
          switch (space.getDimensionality()) {
            case 2 -> Data.FillCurve.D2_XY;
            case 3 -> Data.FillCurve.D3_XYZ;
            default -> Data.FillCurve.D1_LINEAR;
          };
    }
    ret.setCurve(fillCurve);

    if (forceScalar) {
      ret.setSuggestedSplits(1);
    } else {
      ret.setSuggestedSplits(Parallelism.CORES.getAsInt());
    }

    return ret;
  }

  /**
   * Matches the provided service implementation with the specified service call and observation.
   * Typically used to determine compatibility or processing suitability between a service
   * implementation, a service call, and an observation. Matches parameters to best scanner types,
   * fill curve w.r.t. observation geometry, and scope preferences.
   *
   * @param serviceInfo the service info to be matched, which may contain additional information
   * @param implementation the service implementation to be matched
   * @param call the service call to be matched
   * @param observation the observation used in the matching process
   * @return an integer representing the match result, where the specific value and its meaning
   *     depend on the context of the matching logic
   */
  public int matchImplementation(
      ServiceInfo serviceInfo,
      ComponentRegistry.ServiceImplementation implementation,
      ServiceCall call,
      Observation observation,
      ContextScope scope) {
    // TODO
    var scannerScore =
        0; // appropriateness of scanner parameter w.r.t. observable type & scope prefs
    var geometryScore = 0; // appropriateness of geometry parameter w.r.t. observation geometry
    var eventScore = 0; // appropriateness of scheduler parameters w.r.t. observation geometry

    // TODO match geometry to fill curve and geometry in service info
    if (serviceInfo.getGeometry() != null && !serviceInfo.getGeometry().isUniversal()) {}

    for (var parameter :
        (implementation.constructor == null
            ? implementation.method.getParameterTypes()
            : implementation.constructor.getParameterTypes())) {
      if (Scanner.class.isAssignableFrom(parameter)) {
        if (SemanticType.isNumeric(observation.getObservable().getSemantics().getType())) {
          var preferredType = configuration.getNumericStorageType();
          if (Storage.DoubleScanner.class.isAssignableFrom(parameter)) {
            scannerScore = preferredType == Storage.Type.DOUBLE ? 0 : 1;
          } else if (Storage.FloatScanner.class.isAssignableFrom(parameter)) {
            scannerScore = preferredType == Storage.Type.FLOAT ? 0 : 1;
          }
        } else if (observation
            .getObservable()
            .getSemantics()
            .getType()
            .contains(SemanticType.CLASS)) {
          scannerScore = Storage.KeyScanner.class.isAssignableFrom(parameter) ? 0 : -1;
        } else if (observation
            .getObservable()
            .getSemantics()
            .getType()
            .contains(SemanticType.PRESENCE)) {
          scannerScore = Storage.BooleanScanner.class.isAssignableFrom(parameter) ? 0 : -1;
        } else {
          scannerScore = 1;
        }
      } // TODO match the rest!

      if (DataKey.class.isAssignableFrom(parameter)) {
        var storage = scope.getDigitalTwin().getStorageManager().getStorage(observation);
        if (storage == null || storage.getKey() == null) {
          return -1;
        }
      }
    }

    if (scannerScore < 0 || geometryScore < 0 || eventScore < 0) {
      return -1;
    }
    return Math.max(Math.max(scannerScore, geometryScore), eventScore);
  }
}
