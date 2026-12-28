package org.integratedmodelling.klab.services.resolver;

import java.io.File;
import java.io.Serializable;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import org.integratedmodelling.common.knowledge.KnowledgeRepository;
import org.integratedmodelling.common.knowledge.ModelCandidateSources;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.services.ResolverCapabilitiesImpl;
import org.integratedmodelling.common.services.ServiceStartupOptions;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.TimeInstant;
import org.integratedmodelling.klab.api.lang.KlabLanguage;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.lang.kim.KimModel;
import org.integratedmodelling.klab.api.lang.kim.KimNamespace;
import org.integratedmodelling.klab.api.lang.kim.KimObservable;
import org.integratedmodelling.klab.api.scope.*;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.Resolver;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.ResourceTransport;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.resources.ResourcesKBox;
import org.integratedmodelling.klab.runtime.language.SourceModelMapper;
import org.integratedmodelling.klab.services.base.BaseService;
import org.integratedmodelling.klab.services.configuration.ResolverConfiguration;
import org.integratedmodelling.klab.utilities.Utils;

public class ResolverService extends BaseService implements Resolver {

  private static final String RESOLUTION_GRAPH_KEY = "__RESOLUTION_GRAPH__";

  /** FIXME this should be modifiable at the scope level */
  private static double MINIMUM_WORTHWHILE_CONTRIBUTION = 0.15;

  private final String hardwareSignature = Utils.Names.getHardwareId();
  private ResolverConfiguration configuration;
  // resource kbox for scope-bound persistent resources from observations that come with
  // contextualization data and request to be persisted.
  private final ResourcesKBox resourcesKbox;
  private final org.integratedmodelling.klab.resources.LearningResourceCommitter learningCommits;
  private static final String LEARNING_RESOURCES = "__LEARNING_RESOURCES__";
  private static final String LEARNING_COMMITS = "__LEARNING_COMMITS__";
  private final ExecutorService resolutionExecutor = Executors.newVirtualThreadPerTaskExecutor();
  private final ModelCandidateSources.SharedCatalogs candidateCatalogs =
      new ModelCandidateSources.SharedCatalogs();
  private static final boolean PROFILE_PROJECTIONS = Boolean.getBoolean("klab.profile.characterization");
  private final java.util.concurrent.ConcurrentMap<String, java.util.concurrent.atomic.LongAdder>
      projectionCounts = new java.util.concurrent.ConcurrentHashMap<>();

  private void countProjection(String event) {
    if (PROFILE_PROJECTIONS)
      projectionCounts.computeIfAbsent(event, ignored -> new java.util.concurrent.atomic.LongAdder()).increment();
  }

  @Override
  public ServiceStatus status() {
    var status = super.status();
    status.getMetadata().put(Resolver.JOB_STATUS_WAIT_METADATA, true);
    status.getMetadata().put(Resolver.JOB_PUBLICATION_WAIT_METADATA, true);
    if (PROFILE_PROJECTIONS && projectionCounts != null) {
      var counts = new java.util.TreeMap<String, Long>();
      projectionCounts.forEach((event, count) -> counts.put(event, count.sum()));
      status.getMetadata().put("model.projection.profile", counts);
    }
    return status;
  }

  private record CatalogOwner(
      org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding cycle,
      String username, String credentialDigest, String federation) {}

  ModelCandidateSources.Session openCandidateSession(ContextScope scope) {
    var cycle = scope.getResolutionCycleBinding();
    var user = scope.getUser();
    if (cycle == null || cycle.semanticBinding() == null || user == null || user.isAnonymous()
        || user.getId() == null || user.getUsername() == null
        || !Objects.equals(scope.getId(), cycle.contextId())
        || !Objects.equals(scope.getHostServiceId(), cycle.runtimeServiceId())) {
      if (PROFILE_PROJECTIONS) {
        if (cycle == null || cycle.semanticBinding() == null) countProjection("session.noCycle");
        else if (!Objects.equals(scope.getId(), cycle.contextId())) countProjection("session.contextMismatch");
        else if (!Objects.equals(scope.getHostServiceId(), cycle.runtimeServiceId())) countProjection("session.hostMismatch");
        else countProjection("session.noCaller");
      }
      return ModelCandidateSources.openSession();
    }
    countProjection("session.shared");
    var federation = org.integratedmodelling.klab.api.Klab.INSTANCE.getFederationData(user);
    return candidateCatalogs.openSession(new CatalogOwner(cycle, user.getUsername(),
        org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest.sourceHash(user.getId()),
        federation == null ? null : federation.getId()));
  }

  //  private final ResolutionCompiler resolutionCompiler = new ResolutionCompiler(this);

  public ResolverService(ServiceScope scope, ServiceStartupOptions options) {
    super(scope, Type.RESOLVER, options);
    readConfiguration(options);
    setComponentRegistry();
    ServiceConfiguration.INSTANCE.setMainService(this);
    this.resourcesKbox = new ResourcesKBox(scope, options, this);
    this.learningCommits = new org.integratedmodelling.klab.resources.LearningResourceCommitter(
        urn -> resourcesKbox.getResource(urn, Version.ANY_VERSION), resourcesKbox::putResource);
  }

  @Override
  protected <T extends KlabAsset> List<T> ingestResources(
      ResourceSet resourceSet, Scope scope, Class<T> resultClass, boolean loadComponents) {

    List<T> ret = new ArrayList<>();

    // Map supplier sources using this Resolver's retained actor, bypassing the global URN cache.
    if (resultClass == Model.class && resourceSet.getResults().stream().anyMatch(r ->
        r.getMetadata().containsKey(org.integratedmodelling.common.knowledge.ModelCandidateSources.SOURCE))) {
      var reasoner = scope.getService(Reasoner.class);
      var cycle = scope instanceof ContextScope context ? context.getResolutionCycleBinding() : null;
      var status = reasoner != null && cycle != null && cycle.semanticBinding() != null
          ? reasoner.status() : null;
      boolean batchPorts = status != null && status.getMetadata() != null && Boolean.TRUE.equals(
          status.getMetadata().get(Reasoner.MODEL_PORT_BATCH_METADATA));
      var mapper = new CandidateMapping<>(scope, batchPorts ? reasoner : null, resourceSet, resultClass, ret);
      for (var descriptor : resourceSet.getResults()) {
        if (descriptor.getKnowledgeClass() != KlabAsset.KnowledgeClass.MODEL) continue;
        try {
          mapper.add(descriptor);
        } catch (RuntimeException invalid) {
          mapper.flush();
          mapper.reject(descriptor, invalid);
        }
      }
      mapper.flush();
      return ret;
    }

    final Function<KlabAsset, List<KlabAsset>> namespaceTranslator =
        (namespace) -> {
          if (namespace instanceof KimNamespace kimNamespace) {
            List<KlabAsset> mods = new ArrayList<>();
            kimNamespace.getStatements().stream()
                .filter(statement -> statement instanceof KimModel kimModel)
                .forEach(kimModel -> mods.add(loadModel((KimModel) kimModel, kimNamespace, scope)));
            return mods;
          }
          return List.of();
        };

    return KnowledgeRepository.INSTANCE.ingest(
        resourceSet,
        scope,
        resultClass,
        Pair.of(KlabAsset.KnowledgeClass.NAMESPACE, namespaceTranslator));
  }

  private record Candidate(ResourceSet.Resource descriptor, ModelCandidateSources.Projection projection,
      KimModel statement, int portCount) {}

  /** One discovery query only. Proofs remain per model, and every new attempt maps its own
   * authority-dependent ports. Bound both the request and the number of retained syntax trees. */
  private final class CandidateMapping<T extends KlabAsset> {
    private static final int MAX_PORTS = 64;
    private final Scope scope;
    private final Reasoner batchActor;
    private final ResourceSet resources;
    private final Class<T> type;
    private final List<T> result;
    private final List<Candidate> pending = new ArrayList<>();
    private final List<KimObservable> ports = new ArrayList<>();

    CandidateMapping(Scope scope, Reasoner batchActor, ResourceSet resources, Class<T> type,
        List<T> result) {
      this.scope = scope;
      this.batchActor = batchActor;
      this.resources = resources;
      this.type = type;
      this.result = result;
    }

    private static KimModel find(KimNamespace source, ResourceSet.Resource descriptor) {
      return source.getStatements().stream().filter(KimModel.class::isInstance)
          .map(KimModel.class::cast).filter(m -> descriptor.getResourceUrn().equals(m.getUrn()))
          .findFirst().orElseThrow();
    }

    void add(ResourceSet.Resource descriptor) {
      var projection = ModelCandidateSources.prepare(descriptor, scope);
      var source = batchActor == null ? null : projection.localSource();
      var statement = source == null ? null : find(source, descriptor);
      int count = statement == null ? 0
          : statement.getObservables().size() + statement.getDependencies().size();
      var candidate = new Candidate(descriptor, projection, statement, count);
      if (count == 0 || count > MAX_PORTS) {
        flush();
        accept(candidate, null);
      } else {
        if (ports.size() + count > MAX_PORTS) flush();
        pending.add(candidate);
        ports.addAll(statement.getObservables());
        ports.addAll(statement.getDependencies());
      }
    }

    void flush() {
      if (pending.isEmpty()) return;
      List<Observable> projected = null;
      if (pending.size() > 1) {
        try {
          var batch = batchActor.resolveModelPorts(ports, false);
          if (batch != null && batch.ports().size() == ports.size()) projected = batch.ports();
        } catch (RuntimeException unavailable) {
          // Retry individually below. A malformed port must not suppress valid siblings or
          // turn an unavailable model into an authoritative NO_MODEL answer.
        }
      }
      int offset = 0;
      for (var candidate : pending) {
        int end = offset + candidate.portCount();
        accept(candidate, projected == null ? null : projected.subList(offset, end));
        offset = end;
      }
      pending.clear();
      ports.clear();
    }

    private void accept(Candidate candidate, List<Observable> projected) {
      var descriptor = candidate.descriptor();
      try {
        var model = candidate.projection().project((source, prove) -> {
          countProjection(prove ? "mapping.requestedProof" : "mapping.local");
          var statement = candidate.statement() == null ? find(source, descriptor) : candidate.statement();
          var reads = prove ? new HashSet<String>() : null;
          var mapped = projected == null
              ? SourceModelMapper.load(statement, source, scope, reads, batchActor != null)
              : SourceModelMapper.fromPorts(statement, source, projected);
          return new ModelCandidateSources.CandidateProjection(
              mapped, prove && projectionIsAuthorityFree((ContextScope) scope, reads));
        });
        model.getMetadata().put(ModelCandidateSources.SOURCE,
            descriptor.getMetadata().get(ModelCandidateSources.SOURCE));
        model.getMetadata().put(ModelCandidateSources.HASH,
            descriptor.getMetadata().get(ModelCandidateSources.HASH));
        result.add(type.cast(model));
      } catch (RuntimeException invalid) {
        reject(descriptor, invalid);
      }
    }

    void reject(ResourceSet.Resource descriptor, RuntimeException invalid) {
      resources.getNotifications().add(Notification.warning(
          ModelCandidateSources.INCOMPLETE + ": rejected source snapshot " + descriptor.getResourceUrn()
              + " (" + invalid.getClass().getSimpleName() + ")"));
    }
  }

  private void readConfiguration(ServiceStartupOptions options) {
    File config = BaseService.getFileInConfigurationDirectory(options, "resolver.yaml");
    if (config.exists() && config.length() > 0 && !options.isClean()) {
      try {
        this.configuration = Utils.YAML.load(config, ResolverConfiguration.class);
      } catch (Exception e) {
        Logging.INSTANCE.warn("Configuration file is being reset after corruption was detected");
        Utils.Files.deleteQuietly(config);
        this.configuration = new ResolverConfiguration();
        this.configuration.setServiceId(UUID.randomUUID().toString());
        Utils.YAML.save(this.configuration, config);
      }
    } else {
      // make an empty config
      this.configuration = new ResolverConfiguration();
      this.configuration.setServiceId(UUID.randomUUID().toString());
      // TODO anything else we need
      saveConfiguration();
    }
    // for the local client to know when the service is off
    super.setRuntimeLockfile(this.configuration.getServiceId());
  }

  private void saveConfiguration() {
    File config = BaseService.getFileInConfigurationDirectory(startupOptions, "resolver.yaml");
    org.integratedmodelling.common.utils.Utils.YAML.save(this.configuration, config);
  }

  @Override
  public boolean shutdown() {

    //    serviceScope()
    //        .send(
    //            Message.MessageClass.ServiceLifecycle,
    //            Message.MessageType.ServiceUnavailable,
    //            capabilities(serviceScope()));
    //
    resolutionExecutor.shutdownNow();
    return super.shutdown();
  }

  @Override
  protected ResolverConfiguration getServiceConfiguration() {
    return this.configuration;
  }

  @Override
  public Capabilities capabilities(Scope scope) {

    var ret = new ResolverCapabilitiesImpl();

    // TODO Must reflect the scope
    // permissions and roles! User must be in ADMIN group or be configured to access
    // this service. All permissions are to be given if the service is local.
    ret.setPermissions(permissions(scope));

    ret.setServiceName(serviceName);
    ret.setType(Type.RESOLVER);
    ret.setUrl(getUrl());
    ret.setServerId(hardwareSignature == null ? null : ("RESOLVER_" + hardwareSignature));
    ret.setServiceId(configuration.getServiceId());
    ret.getExportSchemata().putAll(ResourceTransport.INSTANCE.getExportSchemata());
    ret.getImportSchemata().putAll(ResourceTransport.INSTANCE.getImportSchemata());
    ret.getComponents().addAll(getComponentRegistry().getInstalledComponents(scope));
    return ret;
  }

  @Override
  public CompletableFuture<Dataflow> resolve(Observation observation, ContextScope contextScope) {
    if (observation != null) org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard.requireExecutable(observation.getObservable());
    return CompletableFuture.supplyAsync(
        () -> {
          var reasoner =
              contextScope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);
          var generation = Reasoner.SemanticGeneration.read(reasoner, contextScope);
          var owner =
              org.integratedmodelling.klab.runtime.ObserverSemanticUse.Owner.fromGeneration(generation);
          try (var observerUse =
              org.integratedmodelling.klab.runtime.ObserverSemanticUse.capture(
                  contextScope, owner)) {
            var cycle = contextScope.getResolutionCycleBinding();
            var status = reasoner != null && cycle != null && cycle.semanticBinding() != null
                ? reasoner.status() : null;
            var compiler = new ResolutionCompiler(this,
                generation != null && generation.matchingResolutionHeadsSupported(),
                status != null && status.getMetadata() != null && Boolean.TRUE.equals(
                    status.getMetadata().get(org.integratedmodelling.klab.api.services.Reasoner
                        .CANDIDATE_FILTERING_BATCH_METADATA)));
            var ret = compiler.resolve(observation, contextScope);
            if (!ret.isEmpty()) {
              var result = new DataflowCompiler(observation, ret, contextScope).compile();
              result.getNotifications().addAll(compiler.discoveryNotifications());
              var current = Reasoner.SemanticGeneration.read(reasoner, contextScope);
              org.integratedmodelling.klab.runtime.ObserverSemanticUse.stamp(
                  result,
                  observerUse.summary(
                      contextScope,
                      org.integratedmodelling.klab.runtime.ObserverSemanticUse.Owner.fromGeneration(current)));
              return result;
            }

            if (compiler.isDiscoveryIncomplete()) {
              var diagnostics = new ArrayList<>(compiler.discoveryNotifications());
              diagnostics.addAll(ret.getNotifications());
              return incompleteDiscovery(diagnostics);
            }
            return unresolvedOutcome(
                observation,
                contextScope,
                compiler.hasNoExplanatoryModel(),
                ret.getNotifications());
          }
        },
        resolutionExecutor);
  }

  /**
   * A target-specific explanation is an operation purpose, never an optionalized meaning. Only
   * actual, error-free model absence may complete this detected configuration's request. Source
   * admission, access and native publication authority remain their ordinary guards.
   */
  static Dataflow unresolvedOutcome(
      Observation observation,
      ContextScope scope,
      boolean noModel,
      java.util.List<org.integratedmodelling.klab.api.services.runtime.Notification>
          notifications) {
    if (observation == null || observation.getObservable() == null || scope == null)
      throw new IllegalArgumentException("Resolution outcome requires an observation and context");
    if (ResolutionCompiler.isTierZeroMember(observation, scope)
        || org.integratedmodelling.klab.runtime.consequence.ConfigurationExplanation.requested(
            observation, scope))
      return noModel
              && !org.integratedmodelling.common.utils.Utils.Notifications.hasErrors(notifications)
          ? Dataflow.noModel(notifications)
          : Dataflow.empty(notifications);
    return unresolvedOutcome(observation.getObservable(), noModel, notifications);
  }

  static Dataflow incompleteDiscovery(List<Notification> diagnostics) {
    var result = new org.integratedmodelling.klab.api.services.runtime.impl.EmptyDataflow();
    result.setResolutionOutcome(Dataflow.ResolutionOutcome.DEFERRED);
    result.getNotifications().addAll(diagnostics);
    return result;
  }

  static Dataflow unresolvedOutcome(
      org.integratedmodelling.klab.api.knowledge.Observable observable,
      boolean noModel,
      java.util.List<org.integratedmodelling.klab.api.services.runtime.Notification>
          notifications) {
    boolean acknowledge =
        observable.getContextualization()
            == org.integratedmodelling.klab.api.knowledge.Contextualization.ACKNOWLEDGEMENT;
    // Transported/promoted individual concepts may carry an older collective description type.
    // The existence contract is determined by their singular substantial semantics.
    var semantics = observable.getSemantics();
    acknowledge |=
        semantics != null
            && !semantics.isCollective()
            && semantics.getType() != null
            && SemanticType.isEnumerableSubstantial(semantics.getType());
    boolean characterize =
        observable.getContextualization()
            == org.integratedmodelling.klab.api.knowledge.Contextualization.CHARACTERIZATION;
    // A substantial already exists independently of its optional explanation. An empty,
    // error-free resolution must not undo instantiation, even if discovery did not run or
    // candidate models contributed insufficient coverage. Characterization has a stricter
    // no-model contract; neither case suppresses reported errors or exceptional completion.
    return (acknowledge || ((characterize || observable.isOptional()) && noModel))
            && !org.integratedmodelling.common.utils.Utils.Notifications.hasErrors(notifications)
        ? Dataflow.noModel(notifications)
        : Dataflow.empty(notifications);
  }

  @Override
  public String serviceId() {
    return configuration.getServiceId();
  }

  private Model loadModel(KimModel statement, KimNamespace namespace, Scope scope) {
    return org.integratedmodelling.klab.runtime.language.SourceModelMapper.load(
        statement, namespace, scope);
  }

  private boolean projectionIsAuthorityFree(ContextScope scope, java.util.Set<String> reads) {
    if (reads.isEmpty() || reads.contains(null)) {
      countProjection("proof.incompleteReads");
      return false;
    }
    var binding = scope.getResolutionCycleBinding().semanticBinding();
    try {
      var request = new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyRequest(
          binding.reasonerServiceId(), binding.knowledgeRevision(), binding.semanticFingerprint(),
          java.util.List.copyOf(reads));
      var witness = scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class)
          .semanticDependencies(request, scope);
      boolean reusable = witness != null && witness.completeAt(System.currentTimeMillis())
          && witness.authorities().isEmpty()
          && Objects.equals(binding.reasonerServiceId(), witness.serviceId())
          && binding.knowledgeRevision() == witness.knowledgeRevision()
          && Objects.equals(binding.semanticFingerprint(), witness.baseFingerprint())
          && Objects.equals(request.inputHash(), witness.inputHash());
      if (PROFILE_PROJECTIONS) {
        if (reusable) countProjection("proof.reusable");
        else if (witness == null) countProjection("proof.missing");
        else if (!witness.completeAt(System.currentTimeMillis())) countProjection("proof." + witness.status());
        else if (!witness.authorities().isEmpty()) countProjection("proof.authorities");
        else countProjection("proof.bindingMismatch");
      }
      return reusable;
    } catch (RuntimeException unavailable) {
      countProjection("proof.unavailable");
      return false;
    }
  }

  @Override
  public boolean initializeService() {

    Logging.INSTANCE.setSystemIdentifier("Resolver service: ");

    //    serviceScope()
    //        .send(
    //            Message.MessageClass.ServiceLifecycle,
    //            Message.MessageType.ServiceInitializing,
    //            capabilities(serviceScope()).toString());

    /*
     * Components
     */
    Set<String> extensionPackages = new LinkedHashSet<>();
    extensionPackages.add("org.integratedmodelling.klab.runtime");
    /*
     * Check for updates, load and scan all new plug-ins, returning the main packages to scan
     */
    // FIXME update paths and simplify, put in BaseService
    //        extensionPackages.addAll(Configuration.INSTANCE.updateAndLoadComponents("resolver"));

    /*
     * Scan all packages registered under the parent package of all k.LAB services. TODO all
     * assets from there should be given default permissions (or those encoded with their
     * annotations) that are exposed to the admin API.
     */
    getComponentRegistry().loadExtensions(extensionPackages.toArray(new String[] {}));

    //    /**
    //     * Setup an embedded broker, possibly to be shared with other services, if we're local and
    // there
    //     * is no configured broker.
    //     */
    //    if (Utils.URLs.isLocalHost(this.getUrl()) && startupOptions.isStartLocalBroker()) {
    //      this.embeddedBroker = new EmbeddedBroker();
    //    }

    //    serviceScope()
    //        .send(
    //            Message.MessageClass.ServiceLifecycle,
    //            Message.MessageType.ServiceAvailable,
    //            capabilities(serviceScope()));
    return true;
  }

  @Override
  public boolean operationalizeService() {
    return true;
  }

  @Override
  public String encodeDataflow(Dataflow dataflow) {

    StringBuilder kdl = new StringBuilder(1024);

    Map<String, String> resources = new HashMap<>();
    for (Actuator actuator : dataflow.getComputation()) {
      kdl.append("\n");
      kdl.append(encodeActuator(actuator, 0, resources));
    }

    StringBuilder ret = new StringBuilder(2048);
    ret.append(encodePreamble(dataflow));
    ret.append("\n");
    var res = encodeResources(dataflow, resources);
    if (!res.isEmpty()) {
      ret.append(res);
      ret.append("\n");
    }
    ret.append(kdl);

    // if (offset == 0 && parentActuator == null) {
    // ret += "@klab " + Version.CURRENT + "\n";
    // ret += "@author 'k.LAB resolver " + creationTime + "'" + "\n";
    // // TODO should encode coverage after the resolver.
    // // if (coverage != null && coverage.getExtentCount() > 0) {
    // // List<IServiceCall> scaleSpecs = ((Scale) coverage).getKimSpecification();
    // // if (!scaleSpecs.isEmpty()) {
    // // ret += "@coverage load_me_from_some_sidecar_file()";
    // // ret += "\n";
    // // }
    // // }
    // ret += "\n";
    // }
    //
    // Pair<IActuator, List<IActuator>> structure = getResolutionStructure();
    //
    // if (structure == null) {
    // for (IActuator actuator : actuators) {
    // ret += ((Actuator) actuator).encode(offset, null) + "\n";
    // }
    // return ret;
    // }
    //
    // return ret + ((Actuator) structure.getFirst()).encode(0,
    // structure.getSecond().isEmpty() ? (List<IActuator>) null : structure.getSecond());
    return ret.toString();
  }

  @Override
  public Resource submitResource(Observation observation, ContextScope contextScope) {
    Logging.INSTANCE.warn("Submitting resource!");

    var cData = observation.getContextualizationData();

    var resourceBuilder =
        Resource.builder(cData)
            .withServiceId(serviceId())
            .withGeometry(observation.getGeometry())
            .withResourceVersion(Version.create("0.0.1"))
            .withType(observation.getObservable().getArtifactType());
    for (var key : observation.getMetadata().keySet()) {
      resourceBuilder.withMetadata(key, observation.getMetadata().get(key));
    }

    resourceBuilder
        .withNotifications(
            Notification.info(
                "Created upon submission by "
                    + contextScope.getUser().getUsername()
                    + " on "
                    + TimeInstant.create().toRFC3339String()))
        .withMetadata(Metadata.IM_ORIGINAL_OBSERVABLE, observation.getObservable().getUrn());

    var resource = resourceBuilder.build();

    if (contextScope.getConfiguration().getPersistence().survivesShutdown) {

      resourcesKbox.putResource(resource);

      if (cData.getParameters().containsKey("resource")) {
        Thread.ofVirtual()
            .start(() -> publishResourceToService(resource, observation, cData, contextScope));
      }
    }

    // make available to the scope to use during resolution
    contextScope
        .getData()
        .get(RESOLUTION_GRAPH_KEY, ResolutionGraph.class)
        .addLocalResource(resource);

    return resource;
  }

  private void publishResourceToService(
      Resource resource,
      Observation observation,
      Observation.ContextualizationData cData,
      ContextScope contextScope) {

    var definition = cData.getParameters().get("resource", Parameters.class);
    ResourcesService service = null;
    String serviceName = null;
    ResourcesService.SubmissionMode submissionMode = ResourcesService.SubmissionMode.REPLACE;
    if (definition.containsKey("service")) {
      serviceName = definition.get("service").toString();
      service =
          contextScope.getServices(ResourcesService.class).stream()
              .filter(s -> s.serviceName().equals(definition.get("service").toString()))
              .findAny()
              .orElse(null);
    }
    if (service == null) {
      resource
          .getNotifications()
          .add(Notification.error("No service found for resource publishing!"));
      return;
    }

    var catalogDef = definition.get("catalog");
    var namespaceDef = definition.get("namespace");
    var idDef = definition.get("id");

    var catalog = catalogDef == null ? null : catalogDef.toString();
    var namespace = namespaceDef == null ? null : namespaceDef.toString();
    var id = idDef == null ? null : idDef.toString();

    if (definition.containsKey("mode")) {
      submissionMode =
          ResourcesService.SubmissionMode.valueOf(definition.get("mode").toString().toUpperCase());
    }

    if (id == null || namespace == null || catalog == null) {
      resource
          .getNotifications()
          .add(Notification.error("Not enough information to publish resource to service"));
      return;
    }

    var resourceBuilder =
        Resource.builder(cData)
            .withResourceVersion(Version.create("0.0.1"))
            .withType(observation.getObservable().getArtifactType())
            .withServiceId(serviceId())
            .withGeometry(resource.getGeometry())
            .withUrn(serviceName + ":" + catalog + ":" + namespace + ":" + id);
    for (var key : resource.getMetadata().keySet()) {
      resourceBuilder.withMetadata(key, resource.getMetadata().get(key));
    }

    service.submit(resourceBuilder.build(), submissionMode, contextScope);
  }

  @Override
  public List<Resource> getSubmittedResources(ContextScope scope) {
    var graph = scope.getData().get(RESOLUTION_GRAPH_KEY, ResolutionGraph.class);
    var result = new ArrayList<Resource>(graph == null ? List.of() : graph.getLocalResources());
    learningResources(scope).values().forEach(resource -> result.add(
        org.integratedmodelling.common.utils.Utils.Json.parseObject(
            org.integratedmodelling.common.utils.Utils.Json.asString(resource), Resource.class)));
    return List.copyOf(result);
  }

  @SuppressWarnings("unchecked")
  private Map<String, Resource> learningResources(ContextScope scope) {
    synchronized (scope.getData()) {
      return (Map<String, Resource>) scope.getData().computeIfAbsent(
          LEARNING_RESOURCES, ignored -> new java.util.concurrent.ConcurrentHashMap<String, Resource>());
    }
  }

  @Override
  public Resource commitLearnedResource(
      org.integratedmodelling.klab.api.services.runtime.extension.LearnedResourceSubmission submission,
      ContextScope scope) {
    Objects.requireNonNull(scope, "Authorized context required");
    var visible = learningResources(scope);
    org.integratedmodelling.klab.resources.LearningResourceCommitter committer;
    synchronized (scope.getData()) {
      committer = scope.getConfiguration().getPersistence().survivesShutdown ? learningCommits
        : (org.integratedmodelling.klab.resources.LearningResourceCommitter) scope.getData().computeIfAbsent(
            LEARNING_COMMITS, ignored -> new org.integratedmodelling.klab.resources.LearningResourceCommitter(
                visible::get, resource -> { visible.put(resource.getUrn(), resource); return true; }));
    }
    var replay = committer.findCommitted(serviceName(), scope.getId(), scope.getUser().getUsername(), submission);
    if (replay != null) {
      showLearningResource(visible, replay);
      return replay;
    }
    var resources = scope.getService(ResourcesService.class);
    var source = resources.retrieve(submission.namespace(), KimNamespace.class, scope);
    if (source == null || source.isInactive())
      throw new IllegalArgumentException("Learning source namespace is unavailable");
    var model = source.getStatements().stream().filter(KimModel.class::isInstance)
        .map(KimModel.class::cast).filter(m -> submission.modelUrn().equals(m.getUrn()))
        .findFirst().orElseThrow(() -> new IllegalArgumentException("Learning model not found"));
    if (!model.isLearningModel() || model.isInactive()
        || !submission.resourceId().equals(model.getLearnedResourceId()))
      throw new IllegalArgumentException("Submission does not match its learning source");
    org.integratedmodelling.klab.runtime.language.ModelValidationGate.require(model, scope);
    if (getComponentRegistry().getAdapter(
        submission.resource().getAdapterType(), Version.ANY_VERSION, scope) == null)
      throw new IllegalArgumentException("Learned resource inference adapter is unavailable");

    var committed = committer.commit(serviceName(), serviceId(), scope.getId(),
        scope.getUser().getUsername(), submission);
    showLearningResource(visible, committed);
    return committed;
  }

  private void showLearningResource(Map<String, Resource> visible, Resource committed) {
    // Replayed old attempts must not roll back the scope's current visible version.
    visible.compute(committed.getUrn(), (urn, current) -> current == null
        || current.getVersion().compareTo(committed.getVersion()) < 0
            ? org.integratedmodelling.common.utils.Utils.Json.parseObject(
                org.integratedmodelling.common.utils.Utils.Json.asString(committed), Resource.class) : current);
  }

  private StringBuffer encodeResources(Dataflow dataflow, Map<String, String> resources) {
    StringBuffer ret = new StringBuffer(1024);
    // TODO
    return ret;
  }

  private StringBuffer encodePreamble(Dataflow dataflow) {
    StringBuffer ret = new StringBuffer(1024);
    ret.append("@klab " + Version.CURRENT + "\n");
    ret.append("@author 'k.LAB resolver " + TimeInstant.create().toRFC3339String() + "'" + "\n");
    return ret;
  }

  @Override
  public DigitalTwin.Configuration declareContextScope(
      ContextScope contextScope, SessionScope sessionScope, UserScope userScope) {
    // instrument the scope for resolving observations and keeping resolution results across calls.
    var resolutionGraph = ResolutionGraph.create(contextScope);
    contextScope.getData().put(RESOLUTION_GRAPH_KEY, resolutionGraph);

    var ret = super.declareContextScope(contextScope, sessionScope, userScope);

    // load up the resource scenario cache if persistent
    if (contextScope.getConfiguration().getPersistence().survivesShutdown) {
      var urnMatch = Resource.resourceRegexFor(this, ret.getId());
      this.resourcesKbox
          .getResourcesByUrnMatch(urnMatch)
          .forEach(resolutionGraph::addLocalResource);
    }
    return ret;
  }

  private StringBuffer encodeActuator(
      Actuator actuator, int offset, Map<String, String> resources) {
    String ofs = org.integratedmodelling.common.utils.Utils.Strings.spaces(offset);
    StringBuffer ret = new StringBuffer(1024);

    ret.append(
        ofs
            + actuator.getObservation().getObservable().getContextualization().getLanguageForm()
            + " "
            + actuator.getObservation().getObservable().getReferenceName()
            + " (\n");

    for (Actuator child : actuator.getChildren()) {
      ret.append(encodeActuator(child, offset + 2, resources));
    }

    boolean done = false;
    for (ServiceCall contextualizable : actuator.getComputation()) {
      if (!done) {
        ret.append(ofs + ofs + "compute\n");
      }
      ret.append(encodeServiceCall(contextualizable, offset + 6, resources) + "\n");
      done = true;
    }

    /*
     * ? coverage
     */

    //        ret.append(ofs + ")" + (actuator.getAlias() == null ? "" : (" named " +
    // actuator.getAlias
    //        ()))
    //                + (actuator.getObservable().getObserver() == null
    //                ? ""
    //                : (" as " + actuator.getObservable().getObserver().getName()))
    //                + "\n");

    return ret;
  }

  private String encodeServiceCall(
      ServiceCall contextualizable, int offset, Map<String, String> resources) {
    // TODO extract resource parameters and substitute with variables
    return org.integratedmodelling.common.utils.Utils.Strings.spaces(offset)
        + contextualizable.encode(KlabLanguage.OBSERVATION);
  }

  @Override
  public <T extends Serializable> T retrieveAsset(
      String urn, Scheduler.Event locator, Class<T> assetClass, Scope scope) {
    // TODO
    return null;
  }

  public static ResolutionGraph getResolutionGraph(ContextScope scope) {
    return scope.getData().get(RESOLUTION_GRAPH_KEY, ResolutionGraph.class);
  }
}
