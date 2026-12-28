package org.integratedmodelling.klab.services.runtime;

import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import com.google.common.collect.ImmutableList;
import java.util.*;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.data.mediation.classification.LookupTable;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.common.services.client.engine.TableObservation;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.digitaltwin.ProcessPlan;
import org.integratedmodelling.klab.runtime.storage.StorageReads;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.exceptions.KlabInternalErrorException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.knowledge.DistributedQualityBinding;
import org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler.DistributedQualityDependencies;
import org.integratedmodelling.klab.api.lang.ExpressionCode;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.ScalarComputation;
import org.integratedmodelling.klab.api.services.runtime.extension.AdapterDescriptor;
import org.integratedmodelling.klab.api.services.runtime.extension.Extensions;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.runtime.language.InitializationOutputs;
import org.integratedmodelling.klab.runtime.language.ModelValidationGate;
import org.integratedmodelling.klab.runtime.libraries.DataflowAdapter;
import org.integratedmodelling.klab.runtime.storage.StorageManagerImpl;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.utilities.Utils;
import org.jgrapht.Graph;
import org.jgrapht.graph.DefaultDirectedGraph;
import org.jgrapht.graph.DefaultEdge;
import org.jgrapht.traverse.TopologicalOrderIterator;

public class CompiledDataflow {
  private static final String OBSERVER_CONTRIBUTIONS = "im:observer-contributions";

  record ObserverContribution(String modelUrn, String observerUrn, String support, long revision) {}

  private final RuntimeService runtimeService;
  private final ServiceContextScope scope;
  private final DigitalTwin digitalTwin;
  private final ComponentRegistry componentRegistry;
  private boolean empty;
  private Throwable cause;
  private List<Pair<Actuator, Integer>> computation = new ArrayList<>();
  private final Map<Actuator, ExecutorImpl> operations = new IdentityHashMap<>();
  private final Map<Long, Observation> dependentObservations = new HashMap<>();
  private final Map<Actuator, Observation> actuatorObservations = new IdentityHashMap<>();
  private Graph<Actuator, DependencyEdge> dependencyGraph;
  private boolean liveSandbox;
  private Observation rootObservation;
  private Actuator rootActuator;
  private Dataflow sourceDataflow;

  private record ExecutionIdentity(
      String context,
      org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding cycle,
      Long observer,
      long focus) {}

  private record ScientificPlan(
      Actuator root,
      Observation target,
      DigitalTwinImpl.TransactionImpl transaction,
      ExecutionIdentity origin,
      String producerState,
      String meaning,
      long parent) {}

  private record ScientificCompletion(
      ScientificPlan plan,
      ServiceContextScope execution,
      ExecutionIdentity actual,
      Activity activity,
      String evidence,
      String support) {}

  /**
   * Capability minted only by the actual successful compiled invocation. A result DTO, arbitrary
   * metadata or a caller-supplied source binding cannot construct this authority.
   */
  public static final class ModeledCessationAuthority {
    private final CompiledDataflow compilation;
    private final Actuator actuator;
    private final ContextualizationScopeImpl result;
    private final ServiceContextScope execution;
    private final DigitalTwinImpl.TransactionImpl root;
    private final Activity activity;
    private final ExecutionIdentity identity;
    private final String producerState, evidence, support;
    private final List<Observation> requests;

    private ModeledCessationAuthority(
        CompiledDataflow compilation,
        Actuator actuator,
        ContextualizationScopeImpl result,
        ServiceContextScope execution,
        Geometry support,
        String producerState) {
      this.compilation = compilation;
      this.actuator = actuator;
      this.result = result;
      this.execution = execution;
      this.root = rootTransaction(execution);
      this.activity = execution.getActivity();
      this.identity = executionIdentity(execution);
      this.producerState = producerState;
      this.support = support == null ? null : Geometry.forTransport(support).encode();
      this.evidence = Utils.Json.asString(SemanticExecutionEvidence.decode(activity));
      for (var requested : result.getCessations())
        if (root == null || !root.ownsModeledCessationInput(requested, execution))
          throw new IllegalStateException(
              "Modeled cessation target is not an owned canonical durable input");
      this.requests =
          result.getCessations().stream()
              .map(
                  o ->
                      org.integratedmodelling.common.data.jackson.JacksonConfiguration
                          .newObjectMapper()
                          .convertValue(Observation.forTransport(o), Observation.class))
              .toList();
    }

    public ServiceContextScope execution() {
      return execution;
    }

    public Activity activity() {
      return activity;
    }

    public Geometry support() {
      return support == null ? null : Geometry.create(support);
    }

    public List<Observation> requests() {
      return requests.stream()
          .map(
              o ->
                  org.integratedmodelling.common.data.jackson.JacksonConfiguration.newObjectMapper()
                      .convertValue(Observation.forTransport(o), Observation.class))
          .toList();
    }

    public DigitalTwinImpl.TransactionImpl root() {
      return root;
    }

    /** Validate outside graph/native monitors, including fresh external authority revalidation. */
    public String require(ServiceContextScope supplied) {
      if (supplied != execution
          || root == null
          || identity == null
          || support == null
          || producerState == null
          || requests.isEmpty()
          || root.isFailed()
          || !root.ownsExecutionActivity(activity)
          || !identity.equals(executionIdentity(execution))
          || !Objects.equals(producerState, compilation.scientificProducerState(actuator, identity))
          || !evidence.equals(Utils.Json.asString(SemanticExecutionEvidence.decode(activity))))
        throw new IllegalStateException(
            "Modeled cessation has no unchanged successful admitted compiled source");
      var binding = SemanticExecutionEvidence.decode(activity);
      var semantic = identity.cycle().semanticBinding();
      if (binding == null || !binding.complete() || binding.witness() == null)
        throw new IllegalStateException(
            "Modeled cessation execution semantic accounting is unknown");
      var request =
          new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyRequest(
              semantic.reasonerServiceId(),
              semantic.knowledgeRevision(),
              semantic.semanticFingerprint(),
              binding.obligations());
      var reasoner = execution.getService(org.integratedmodelling.klab.api.services.Reasoner.class);
      var cap = reasoner.capabilities(execution);
      if (cap == null
          || !Objects.equals(cap.getServiceId(), semantic.reasonerServiceId())
          || cap.getKnowledgeRevision() != semantic.knowledgeRevision()
          || !Objects.equals(cap.getSemanticSessionId(), semantic.reasonerSessionId())
          || !Objects.equals(cap.getSemanticContentFingerprint(), semantic.semanticFingerprint())
          || !request.inputHash().equals(binding.witness().inputHash())
          || !org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness
              .revalidates(binding.witness(), reasoner.semanticDependencies(request, execution)))
        throw new IllegalStateException("Modeled cessation source authority no longer revalidates");
      return Utils.Json.asString(
          Map.of(
              "producer",
              producerState,
              "semanticEvidence",
              binding,
              "support",
              support,
              "origin",
              identity));
    }
  }

  private boolean scientificConfigurationAccounting;

  /** Runtime-private preparation opt-in; request purpose grants no execution authority. */
  void enableScientificConfigurationAccounting() {
    var root = rootTransaction(scope);
    var current = scope.getCurrentTransaction();
    if (rootObservation == null
        || !rootObservation.getObservable().is(SemanticType.CONFIGURATION)
        || !org.integratedmodelling.klab.runtime.consequence.ConfigurationExplanation.requested(
            rootObservation, scope)
        || executionIdentity(scope) == null
        || root == null
        || root.isFailed()
        || current == null
        || current.getActivity().getType() != Activity.Type.DETECTION
        || !root.ownsExecutionActivity(current.getActivity()))
      throw new IllegalStateException(
          "Scientific accounting requires owned configuration detection preparation");
    scientificConfigurationAccounting = true;
  }

  private ScientificPlan scientificPlan;
  private volatile ScientificCompletion scientificCompletion;

  private static DigitalTwinImpl.TransactionImpl rootTransaction(ServiceContextScope execution) {
    if (execution == null) return null;
    var transaction = execution.getCurrentTransaction();
    if (!(transaction instanceof DigitalTwinImpl.TransactionImpl)) return null;
    while (transaction.getParent() != null) transaction = transaction.getParent();
    return transaction instanceof DigitalTwinImpl.TransactionImpl root ? root : null;
  }

  private static ExecutionIdentity executionIdentity(ServiceContextScope execution) {
    if (execution == null) return null;
    var cycle = execution.getResolutionCycleBinding();
    if (cycle == null
        || cycle.semanticBinding() == null
        || !Objects.equals(cycle.contextId(), execution.getId())) return null;
    var focus = execution.getContextObservation();
    return new ExecutionIdentity(
        execution.getId(), cycle, execution.getObserverId(), focus == null ? 0 : focus.getId());
  }

  private static Observation canonical(Observation observation) {
    return observation; // Exact server-held target, never an ID-equivalent transported copy.
  }

  /**
   * Local immutable source/admission stamp. No arbitrary metadata or generic child is a receipt.
   */
  private String scientificProducerState(Actuator actuator, ExecutionIdentity identity) {
    if (identity == null
        || actuator == null
        || actuator.getActuatorType() == Actuator.Type.UPDATE
        || actuator.getActuatorType() == Actuator.Type.REFERENCE
        || Boolean.TRUE.equals(actuator.getData().get(Actuator.CLASSIFICATION_CHECK_ONLY)))
      return null;
    var declared = actuator.getData().get(Actuator.PRODUCING_MODELS_KEY);
    if (!(declared instanceof List<?> models)
        || models.isEmpty()
        || models.stream().anyMatch(m -> !(m instanceof String text) || text.isBlank()))
      return null;
    var encoded =
        actuator
            .getData()
            .get(
                org.integratedmodelling.klab.runtime.language.ModelValidationGate
                    .PRODUCER_ADMISSIONS);
    if (!(encoded instanceof List<?> receipts)) return null;
    var semantic = identity.cycle().semanticBinding();
    try {
      for (var model : models) {
        org.integratedmodelling.klab.runtime.language.ModelValidationGate.AdmissionReceipt
            admitted = null;
        for (var value : receipts)
          if (value instanceof String text) {
            var candidate =
                Utils.Json.parseObject(
                    text,
                    org.integratedmodelling.klab.runtime.language.ModelValidationGate
                        .AdmissionReceipt.class);
            if (Objects.equals(model, candidate.modelUrn())) {
              if (admitted != null) return null;
              admitted = candidate;
            }
          }
        if (admitted == null
            || !admitted.sourceBacked()
            || !admitted.semanticObligationsComplete()
            || !Objects.equals(admitted.reasonerId(), semantic.reasonerServiceId())
            || admitted.knowledgeRevision() != semantic.knowledgeRevision()
            || !Objects.equals(admitted.semanticFingerprint(), semantic.semanticFingerprint())
            || !Objects.equals(admitted.semanticSessionId(), semantic.reasonerSessionId()))
          return null;
      }
      return Utils.Json.asString(
          Arrays.asList(
              models,
              encoded,
              actuator
                  .getData()
                  .get(
                      org.integratedmodelling.klab.runtime.language.ModelValidationGate
                          .PRODUCER_SNAPSHOTS),
              actuator.getData().get("modelAdmissionRevision"),
              actuator.getData().get("modelAdmissionReasonerId"),
              actuator.getContextBinding(),
              actuator.getComputation(),
              actuator.getEffect(),
              actuator.getExecutionRole()));
    } catch (RuntimeException invalid) {
      return null;
    }
  }

  /**
   * Opt-in local IDs/plan shape only: no source, parameters, admission payload or error message.
   */
  private void diagnoseConfigurationStep(
      String stage,
      Actuator plan,
      Observation target,
      Scheduler.Event event,
      ServiceContextScope execution,
      ContextualExecutor engine,
      Throwable failure) {
    if (!Boolean.getBoolean("klab.diagnostics.configurationRecompute")) return;
    try {
      var cause = execution.getConsequenceCause();
      if (cause == null
          || cause.kind()
              != org.integratedmodelling.klab.api.digitaltwin.Consequence.Kind
                  .CONFIGURATION_DETECTION) return;
      var data = new LinkedHashMap<String, Object>();
      data.put("stage", stage);
      data.put("thread", Thread.currentThread().threadId());
      data.put("nanoTime", System.nanoTime());
      data.put("context", execution.getId());
      data.put("rootTarget", rootObservation.getId());
      data.put("actuator", plan.getId());
      data.put("actuatorType", plan.getActuatorType());
      data.put("role", plan.getExecutionRole());
      data.put("target", target.getId());
      data.put("parent", target.getParentId());
      data.put("meaning", target.getObservable() == null ? null : target.getObservable().getUrn());
      data.put("event", event == null ? null : event.getType());
      data.put("timestamps", target.getEventTimestamps().stream().limit(8).toList());
      data.put("resolvedCoverage", target.getResolvedCoverage());
      data.put("engine", engine == null ? null : engine.getClass().getName());
      data.put("failureType", failure == null ? null : failure.getClass().getName());
      var tx = execution.getCurrentTransaction();
      data.put("transaction", tx == null ? null : System.identityHashCode(tx));
      var root = tx;
      while (root != null && root.getParent() != null) root = root.getParent();
      data.put("rootTransaction", root == null ? null : System.identityHashCode(root));
      data.put("transactionFailed", tx == null ? null : tx.isFailed());
      var children = new ArrayList<Map<String, Object>>();
      for (var child : plan.getChildren().stream().limit(32).toList()) {
        var input = actuatorObservations.get(child);
        if (input == null) input = child.getObservation();
        var row = new LinkedHashMap<String, Object>();
        row.put("planId", child.getId());
        row.put("type", child.getActuatorType());
        row.put("id", input == null ? null : input.getId());
        row.put("parent", input == null ? null : input.getParentId());
        row.put(
            "meaning",
            input == null || input.getObservable() == null ? null : input.getObservable().getUrn());
        row.put("resolvedCoverage", input == null ? null : input.getResolvedCoverage());
        children.add(row);
      }
      data.put("inputs", children);
      var models = plan.getData().get(Actuator.PRODUCING_MODELS_KEY);
      data.put("modelCount", models instanceof List<?> list ? list.size() : 0);
      var receipts =
          plan.getData()
              .get(
                  org.integratedmodelling.klab.runtime.language.ModelValidationGate
                      .PRODUCER_ADMISSIONS);
      data.put("sourceReceiptCount", receipts instanceof List<?> list ? list.size() : 0);
      var digest = java.security.MessageDigest.getInstance("SHA-256");
      data.put(
          "sourceReceiptDigests",
          receipts instanceof List<?> list
              ? list.stream()
                  .filter(String.class::isInstance)
                  .map(String.class::cast)
                  .limit(32)
                  .map(
                      value ->
                          java.util.HexFormat.of()
                              .formatHex(
                                  digest.digest(
                                      value.getBytes(java.nio.charset.StandardCharsets.UTF_8))))
                  .toList()
              : List.of());
      org.integratedmodelling.common.logging.Logging.INSTANCE.info(
          "CONFIGURATION_EXECUTOR_DIAGNOSTIC " + Utils.Json.asString(data));
    } catch (Exception ignored) {
      /* No effect on execution or scientific authority. */
    }
  }

  private void prepareScientificPlan() {
    scientificCompletion = null;
    scientificPlan = null;
    if (!scientificConfigurationAccounting) return;
    var identity = executionIdentity(scope);
    var transaction = rootTransaction(scope);
    var state = scientificProducerState(rootActuator, identity);
    if (state != null && transaction != null && rootObservation != null)
      scientificPlan =
          new ScientificPlan(
              rootActuator,
              canonical(rootObservation),
              transaction,
              identity,
              state,
              rootObservation.getObservable().getSemantics().getUrn(),
              rootObservation.getParentId());
    diagnoseConfigurationStep(
        "plan-prepared", rootActuator, rootObservation, null, scope, null, null);
  }

  private void recordScientificCompletion(
      Actuator actuator,
      Observation target,
      Activity activity,
      Geometry support,
      ServiceContextScope execution) {
    if (!scientificConfigurationAccounting) return;
    var prepared = scientificPlan;
    var identity = executionIdentity(execution);
    var transaction = rootTransaction(execution);
    if (prepared == null
        || actuator != prepared.root()
        || canonical(target) != prepared.target()
        || identity == null
        || transaction != prepared.transaction()
        || transaction.isFailed()
        || !transaction.ownsExecutionActivity(activity)
        || activity.getOutcome() != Activity.Outcome.SUCCESS
        || !activity.getType().isContextualization()
        || !Objects.equals(prepared.origin().cycle(), identity.cycle())
        || !Objects.equals(prepared.origin().context(), identity.context())
        || !Objects.equals(prepared.origin().observer(), identity.observer())
        || !Objects.equals(
            prepared.producerState(), scientificProducerState(actuator, prepared.origin()))) return;
    // A derived focus must be one the validated root plan can legitimately select.
    var binding = actuator.getContextBinding();
    if (identity.focus() != prepared.origin().focus()
        && (binding == null || identity.focus() != binding.contextId())
        && (prepared.parent() == 0 || identity.focus() != prepared.parent())) return;
    if (target.getParentId() != prepared.parent()) return;
    var proof = SemanticExecutionEvidence.decode(activity);
    if (proof == null
        || !org.integratedmodelling.klab.api.knowledge.SemanticEvidenceBinding.VERSION.equals(
            proof.contractVersion())
        || !proof.complete()
        || proof.witness() == null
        || support == null) return;
    var epoch = prepared.origin().cycle().semanticBinding();
    var witness = proof.witness();
    var request =
        new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyRequest(
            epoch.reasonerServiceId(),
            epoch.knowledgeRevision(),
            epoch.semanticFingerprint(),
            proof.obligations());
    if (!Objects.equals(witness.serviceId(), epoch.reasonerServiceId())
        || witness.knowledgeRevision() != epoch.knowledgeRevision()
        || !Objects.equals(witness.baseFingerprint(), epoch.semanticFingerprint())
        || !Objects.equals(witness.inputHash(), request.inputHash())) return;
    scientificCompletion =
        new ScientificCompletion(
            prepared,
            execution,
            identity,
            activity,
            Objects.toString(activity.getMetadata().get(SemanticExecutionEvidence.DATA_KEY), null),
            Geometry.forTransport(support).encode());
  }

  /**
   * Private Runtime preparation retains this exact compiler; no transported/public issuer exists.
   * Origin focus may differ from a validated bound child execution focus, which is tracked
   * separately.
   */
  Optional<Geometry> scientificRootCompletionSupport(
      Observation target, ServiceContextScope origin) {
    var completed = scientificCompletion;
    var prepared = scientificPlan;
    if (!scientificConfigurationAccounting
        || completed == null
        || prepared == null
        || completed.plan() != prepared
        || rootActuator != prepared.root()
        || canonical(target) != prepared.target()
        || target.getParentId() != prepared.parent()
        || rootTransaction(origin) != prepared.transaction()
        || !Objects.equals(executionIdentity(origin), prepared.origin())
        || !Objects.equals(executionIdentity(completed.execution()), completed.actual())
        || prepared.transaction().isFailed()
        || !prepared.transaction().ownsExecutionActivity(completed.activity())
        || completed.activity().getOutcome() != Activity.Outcome.SUCCESS
        || !Objects.equals(target.getObservable().getSemantics().getUrn(), prepared.meaning())
        || !Objects.equals(
            prepared.producerState(), scientificProducerState(rootActuator, prepared.origin()))
        || !Objects.equals(
            completed.evidence(),
            completed.activity().getMetadata().get(SemanticExecutionEvidence.DATA_KEY)))
      return Optional.empty();
    return Optional.of(Geometry.create(completed.support()));
  }

  private final Map<Object, CallDescriptors> callInfo = new HashMap<>();
  private final Map<String, String> implementationVersions = new HashMap<>();
  private final Map<ResourceCall, ResourceMosaic> mosaics = new HashMap<>();
  private int restoringResource = -1;

  private record ResourceCall(List<String> urns) {}

  // Different registered resources share the same core functor, but have independent adapters
  // and temporal supports. Preserve the existing functor-level cache for non-resource calls.
  private Object descriptorKey(ServiceCall call) {
    if (!RuntimeService.CoreFunctor.URN_RESOLVER.getServiceCallName().equals(call.getUrn()))
      return call.getUrn();
    var arguments = call.getParameters();
    var values = arguments.get("urns") instanceof Collection<?> collection
        ? collection : arguments.getList("urns", Object.class);
    return new ResourceCall(values.stream().map(
        value -> value instanceof Urn urn ? urn.toInvocationString() : value.toString()).toList());
  }

  public void createStorage() {

    for (var operation : operations.values()) {
      if (operation.observation != null
          && operation.observation.getObservable().is(SemanticType.QUALITY)) {
        digitalTwin.getStorageManager().createStorage(operation.observation);
      }
    }
  }

  /// The executor for each step in a contextualization, each negotiating the various execution
  /// strategies and any sharding logic. These may be executed in parallel or sequentially. Sharding
  /// is always parallel and implemented inside each individual executor.
  ///
  /// Four possible execution strategies corresponding to different subclasses:
  /// - Call a function from a prototype
  /// - Call a local adapter
  /// - Invoke a remote adapter and ingest the outputs into local storage
  /// - Distribute a scalar operation like an expression computation or a table lookup over the
  ///   geometry
  ///
  /// As the only parameter for the execution is the event, the executors must store the
  /// observation, the scope, and any target sharding strategy
  public interface ContextualExecutor {

    /**
     * Called before insertion in the compiled dataflow to ensure everything is OK and online with
     * the resources being contextualized.
     *
     * @return
     */
    boolean validate();

    /// Main executor method
    ///
    /// @return true if successful. A `false` return value will stop contextualization.
    boolean execute(
        Scheduler.Event event,
        ServiceContextScope contextScope,
        RuntimeService.ContextualizationScope contextualizationScope);

    /// If [#execute] has returned false, the cause should be here.
    Throwable getCause();
  }

  // this is used to keep info around during compilation without calling services too many times
  public record CallDescriptors(
      AdapterDescriptor adapterDescriptor,
      Extensions.FunctionDescriptor serviceInfo,
      Resource resource,
      Adapter embeddedAdapter) {

    public Data.ShardingStrategy shardingStrategy() {
      if (adapterDescriptor != null) {
        return adapterDescriptor.shardingStrategy();
      } else if (serviceInfo != null && serviceInfo.serviceInfo.getShardingStrategy() != null) {
        return serviceInfo.serviceInfo.getShardingStrategy();
      }
      return Data.ShardingStrategy.neutral();
    }
  }

  public CompiledDataflow(
      RuntimeService runtimeService,
      Observation rootObservation,
      ServiceContextScope contextScope) {
    this.runtimeService = runtimeService;
    this.scope = contextScope;
    this.rootObservation = rootObservation;
    this.componentRegistry = runtimeService.getComponentRegistry();
    this.digitalTwin = contextScope.getDigitalTwin();
  }

  /* STILL UNUSED - for independent dataflow execution */
  public CompiledDataflow(
      RuntimeService runtimeService,
      Dataflow dataflow,
      ComponentRegistry componentRegistry,
      ServiceContextScope contextScope) {
    this.runtimeService = runtimeService;
    this.scope = contextScope;
    this.componentRegistry = componentRegistry;
    this.digitalTwin = contextScope.getDigitalTwin();
    this.sourceDataflow = dataflow;
  }

  public CompiledDataflow(
      RuntimeService runtimeService,
      Observation rootObservation,
      ServiceContextScope contextScope,
      Dataflow dataflow) {
    this(runtimeService, rootObservation, contextScope);
    this.sourceDataflow = dataflow;
  }

  /**
   * Recognition only: callers must obtain the Activity from owned/native provenance and revalidate
   * its ordinary semantic witness. This marker is never an attribution capability.
   */
  public static final String PROCESS_BIRTH_ACCOUNTING_KEY = "klab.process.birthExecution";

  private record ProcessBirthAccounting(
      String contract, String meaning, List<String> models, String inputHash) {}

  public static boolean processBirthAccounting(
      Activity.Type type, Map<String, Object> metadata, Observation source) {
    if (type != Activity.Type.INITIALIZATION
        || source == null
        || source.getObservable() == null
        || !source.getObservable().is(SemanticType.PROCESS)
        || metadata == null) return false;
    try {
      var encoded = metadata.get(PROCESS_BIRTH_ACCOUNTING_KEY);
      if (!(encoded instanceof String text)) return false;
      var marker = Utils.Json.parseObject(text, ProcessBirthAccounting.class);
      var proof =
          SemanticExecutionEvidence.decode(metadata.get(SemanticExecutionEvidence.DATA_KEY));
      return marker != null
          && "process-birth-v1".equals(marker.contract())
          && Objects.equals(marker.meaning(), source.getObservable().getSemantics().getUrn())
          && marker.models() != null
          && !marker.models().isEmpty()
          && marker.models().stream().allMatch(m -> m != null && !m.isBlank())
          && proof != null
          && org.integratedmodelling.klab.api.knowledge.SemanticEvidenceBinding.VERSION.equals(
              proof.contractVersion())
          && proof.complete()
          && proof.witness() != null
          && proof.obligations().contains(marker.meaning())
          && Objects.equals(marker.inputHash(), proof.witness().inputHash());
    } catch (RuntimeException malformed) {
      return false;
    }
  }

  static Activity createContextualizationActivity(
      org.integratedmodelling.klab.api.documentation.FlowChart plan,
      Observation observation,
      Activity parent) {
    return createContextualizationActivity(plan, observation, parent, observation.getGeometry());
  }

  static Activity createContextualizationActivity(
      org.integratedmodelling.klab.api.documentation.FlowChart plan,
      Observation observation,
      Activity parent,
      Geometry executionGeometry) {
    var activity =
        Activity.of(
            Activity.Type.forContextualization(observation.getObservable().getContextualization()),
            observation,
            parent,
            "Contextualization of " + observation.getObservable());
    activity
        .getMetadata()
        .put(org.integratedmodelling.klab.api.data.Metadata.IM_DATAFLOW_GRAPH, plan);
    if (executionGeometry != null)
      activity
          .getMetadata()
          .put(
              Metadata.IM_EXECUTION_GEOMETRY,
              GeometryRepository.INSTANCE.sanitize(executionGeometry).encode());
    return activity;
  }

  // use the cache to return the call info
  CallDescriptors getCallInfo(ServiceCall call, Observation observation) {
    var key = descriptorKey(call);
    var ret = callInfo.get(key);
    if (ret == null) {
      var preset = RuntimeService.CoreFunctor.classify(call);
      AdapterDescriptor adapterDescriptor = null;
      Extensions.FunctionDescriptor serviceInfo = null;
      Adapter embeddedAdapter = null;
      Resource resource = null;

      if (preset != null) {
        switch (preset) {
          case ADAPTER_RESOLVER -> {
            resource =
                Resource.builder(
                        call.getParameters().get("value", Observation.ContextualizationData.class))
                    .withGeometry(observation.getGeometry())
                    .build();

            if (resource != null) {

              // for now it's only embedded
              embeddedAdapter =
                  componentRegistry.getAdapter(
                      resource.getAdapterType(), /* TODO adapter version! */
                      Version.ANY_VERSION,
                      scope);

              adapterDescriptor =
                  embeddedAdapter == null
                      ? scope
                          .getService(ResourcesService.class)
                          .info(
                              resource.getAdapterType(),
                              KlabAsset.KnowledgeClass.RESOURCE_ADAPTER,
                              AdapterDescriptor.class,
                              scope)
                      : embeddedAdapter.getAdapterInfo();
            }
          }
          case URN_RESOLVER -> {
            var request = (ResourceCall) key;
            if (request.urns().size() > 1) {
              var mosaic = mosaics.computeIfAbsent(request, group -> ResourceMosaic.of(
                  group.urns().stream().map(urn -> resolveResource(List.of(urn), observation, scope)).toList()));
              resource = mosaic.resources().getFirst(); // All members use the same adapter contract.
            } else {
              resource = resolveResource(request.urns(), observation, scope);
            }
            if (resource != null) {

              embeddedAdapter =
                  componentRegistry.getAdapter(
                      resource.getAdapterType(), /* TODO adapter version! */
                      Version.ANY_VERSION,
                      scope);

              adapterDescriptor =
                  embeddedAdapter == null
                      ? scope
                          .getService(ResourcesService.class)
                          .info(
                              resource.getAdapterType(),
                              KlabAsset.KnowledgeClass.RESOURCE_ADAPTER,
                              AdapterDescriptor.class,
                              scope)
                      : embeddedAdapter.getAdapterInfo();
              if (embeddedAdapter != null && !embeddedAdapter.isEmbeddable()
                  && resource.getMetadata().containsKey(Adapter.Binding.PROFILE))
                embeddedAdapter = null;
            }
          }
          default -> {}
        }
      } else {
        // TODO this should return a list of candidates, to match based on the parameters. For
        //  numeric there may be a float and double version.
        serviceInfo = choosePrototype(call, observation);
      }

      if (adapterDescriptor != null || serviceInfo != null) {
        ret = new CallDescriptors(adapterDescriptor, serviceInfo, resource, embeddedAdapter);
        callInfo.put(key, ret);
      }
    }

    // A cached descriptor is shared by calls with the same URN, not by their target observables.
    if (ret != null && ret.resource() != null && observation != null)
      Adapter.Binding.requireCompatible(ret.resource().getMetadata(), observation.getObservable());
    return ret;
  }

  Resource resolveResource(List<String> urns, Observation observation, ServiceContextScope scope) {

    if (urns.size() == 1 && scope.getData().containsKey(urns.getFirst())) {
      // namespace-local resource definition. TODO see if we need to add the observation's geometry
      // to the resource.
      return scope.getData().get(urns.getFirst(), Resource.class);
    }

    if (urns.size() != 1) {
      throw new IllegalArgumentException("Expected one resource identifier");
    }

    var urn = Urn.of(urns.getFirst());
    if (urn.isUniversal()) {
      var adapter = componentRegistry.getAdapter(urn.getCatalog(), urn.getVersion(), scope);
      if (adapter != null) {
        return Resource.builder(urn.toString())
            .withAdapterType(urn.getCatalog())
            .withResourceVersion(adapter.getVersion())
            .withType(adapter.resourceType(urn))
            .withGeometry(Geometry.create("S2"))
            .withParameters(Parameters.create(urn.getParameters()))
            .withServiceId(runtimeService.serviceId())
            .build();
      }
    }

    return scope
        .getService(ResourcesService.class)
        .retrieve(urns.getFirst(), Resource.class, scope);
  }

  static boolean sameConsumedInputs(
      java.util.Optional<List<Observation>> before, java.util.Optional<List<Observation>> after) {
    if (before.isEmpty() || after.isEmpty() || before.get().size() != after.get().size()) return false;
    var original = before.get();
    var current = after.get();
    for (int i = 0; i < original.size(); i++) {
      if (original.get(i) == current.get(i)) continue;
      // Input lists are identity-deduplicated. Preserve order independence without a
      // quadratic rescan when a projection has many native sources.
      var identities = Collections.newSetFromMap(new IdentityHashMap<Observation, Boolean>());
      identities.addAll(current);
      return identities.size() == original.size() && identities.containsAll(original);
    }
    return true;
  }

  /** Called on both sides of the actual invocation. Freeze the issued discovery and the
   * native measurements themselves, never caller metadata or the scheduler's list of IDs.
   * The discovery accounts for classification, including the unselected candidates. */
  static boolean collectProjectionInputs(
      MemberQualityCollection input, Set<Observation> seen, List<Observation> inputs) {
    if (!(input instanceof DistributedMemberQualityCollection local)
        || !local.binding().contained() || local.discovery() == null
        || local.discovery().getId() != Observation.QUERY_ID) return false;
    if (seen.add(local.discovery())) inputs.add(local.discovery());
    for (var entry : local.getEntries()) {
      var quality = entry.getQuality();
      if (quality == null || quality.getId() <= 0 || entry.getMember() == null
          || entry.getMember().getId() <= 0 || quality.getParentId() != entry.getMember().getId())
        return false;
      if (seen.add(quality)) inputs.add(quality);
    }
    return true;
  }

  /** Verify actual compiled engines/receivers and return the exact inputs they used. */
  private java.util.Optional<List<Observation>> semanticInputs(
      Actuator actuator, ServiceContextScope executionScope) {
    return semanticInputs(actuator, executionScope, null);
  }

  private java.util.Optional<List<Observation>> semanticInputs(
      Actuator actuator, ServiceContextScope executionScope, Scheduler.Event event) {
    var compiled = operations.get(actuator);
    if (compiled == null) return java.util.Optional.empty();
    var inputs = new ArrayList<Observation>();
    var seen = Collections.newSetFromMap(new IdentityHashMap<Observation, Boolean>());
    boolean declaredScalar = false;
    int actualScalars = 0;
    for (var call : actuator.getComputation()) {
      var preset = RuntimeService.CoreFunctor.classify(call);
      if (preset == RuntimeService.CoreFunctor.PROCEDURE || preset == RuntimeService.CoreFunctor.RATE_INTEGRATOR)
        return java.util.Optional.empty();
      if (preset == RuntimeService.CoreFunctor.EXPRESSION_RESOLVER
          || preset == RuntimeService.CoreFunctor.CONSTANT_RESOLVER
          || preset == RuntimeService.CoreFunctor.LUT_RESOLVER) {
        declaredScalar = true;
        continue;
      }
      var selected = callInfo.get(descriptorKey(call));
      if (!SemanticExecutionFootprints.call(componentRegistry, selected, call, executionScope))
        return java.util.Optional.empty();
    }
    for (var executor : compiled.executors) {
      if (executor instanceof ScalarOperationExecutor scalar) {
        actualScalars++;
        var proof = scalar.semanticInputs(executionScope);
        if (proof.isEmpty()) return java.util.Optional.empty();
        for (var input : proof.get()) if (seen.add(input)) inputs.add(input);
      } else if (executor instanceof CollectiveReductionExecutor reduction) {
        var proof = reduction.semanticInputs(executionScope, event);
        if (proof.isEmpty()) return java.util.Optional.empty();
        for (var input : proof.get()) if (seen.add(input)) inputs.add(input);
      } else if (executor.getClass() == ContextualizerExecutor.class
          || executor.getClass() == LocalAdapterExecutor.class) {
        var actual = (AbstractExecutor) executor;
        for (var input : actual.dependencies.values())
          if (input != null && seen.add(input)) inputs.add(input);
        var collections = actual.memberQualityInputs();
        if (!collections.isEmpty()) {
          if (!collections.keySet().equals(actuator.getMemberQualityInputs().keySet()))
            return java.util.Optional.empty();
          for (var collection : collections.values())
            if (!collectProjectionInputs(collection, seen, inputs)) return java.util.Optional.empty();
        }
      } else return java.util.Optional.empty();
    }
    if (declaredScalar && actualScalars == 0) return java.util.Optional.empty();
    return java.util.Optional.of(List.copyOf(inputs));
  }

  private Extensions.FunctionDescriptor choosePrototype(ServiceCall call, Observation observation) {
    Extensions.FunctionDescriptor selected = null;
    String version = null;
    int best = Integer.MAX_VALUE;
    for (var prototype : componentRegistry.getFunctionDescriptor(call, scope)) {
      // match parameters, types, fill curve w.r.t. observation geometry; choose best fit
      var implementation = componentRegistry.implementation(prototype);
      if (implementation != null) {
        var score =
            runtimeService.matchImplementation(
                prototype.serviceInfo, implementation, call, observation, scope);
        if (score >= 0 && (selected == null || score < best)) {
          selected = prototype;
          best = score;
          version = implementation.componentVersion();
        }
      }
    }
    if (version != null) implementationVersions.put(call.getUrn(), version);
    return selected;
  }

  /**
   * Build the ordered dependency graph, the executors and the observations, using the sharding
   * strategies computed for each actuator, merged and mapped to the observation's native sharding.
   *
   * @param rootActuator
   * @return
   */
  public boolean compile(Actuator rootActuator) {
    scientificPlan = null;
    scientificCompletion = null;

    requireExpandedDependencies(rootActuator);
    validateBoundContexts(rootActuator, scope);
    validateSupportedPlan(rootActuator);
    validateObserverBindings(rootActuator);
    // Establish root identity before walking descendants. Transport copies of the root must
    // never be allocated as a second observation or scheduled instead of the submitted target.
    validateRootTarget(rootActuator);
    validateProducingModels(rootActuator, scope);
    this.rootActuator = rootActuator;
    liveSandbox = digitalTwin instanceof DigitalTwinImpl && digitalTwin.getKnowledgeGraph() instanceof
        org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j graph && graph.hasLiveParent();
    requireObservations(rootActuator);

    // harmonize the sharding strategies according to runtime configuration, native strategy and
    // model annotations
    harmonizeSharding(rootActuator);

    /**
     * Sort the actuator by run order and parallelism; establish links between observations and
     * local names for executors.
     */
    this.computation = sortComputation(rootActuator);
    this.rootActuator = rootActuator;

    for (var pair : this.computation) {
      // todo change this with a loop over
      var operation = new ExecutorImpl(pair.getFirst());
      if (!operation.isOperational()) {
        return false;
      }
      operations.put(pair.getFirst(), operation);
    }
    prepareScientificPlan();
    return true;
  }

  private void validateRootTarget(Actuator plan) {
    if (plan.getActuatorType() == Actuator.Type.UPDATE) return;
    var declared = plan.getObservation();
    if (rootObservation == null
        || declared == null
        || rootObservation.getId() == Observation.UNASSIGNED_ID
        || rootObservation.getId() == Observation.QUERY_ID
        || rootObservation.getObservable() == null
        || !(Objects.equals(
                rootObservation.getObservable().getUrn(), declared.getObservable().getUrn())
            || verifiedObserverRefinement(plan))
        || rootObservation.getId() != declared.getId()
        || plan.getId() != declared.getId()
        || !sameRootSupport(plan, declared)
        || rootObservation.getParentId() != declared.getParentId())
      throw new IllegalArgumentException(
          "Executable root must retain its bound target identity, meaning, native parent and support");
  }

  private boolean sameRootSupport(Actuator plan, Observation declared) {
    var reduction = collectiveReduction(plan);
    if (reduction == null)
      return Objects.equals(
          GeometryRepository.INSTANCE.sanitize(rootObservation.getGeometry()).encode(),
          GeometryRepository.INSTANCE.sanitize(declared.getGeometry()).encode());
    try {
      // Keep the actual submitted target scalar; the portable witness only repairs loss of flags at
      // transport.
      reduction.require(scope, rootObservation.getObservable(), rootObservation.getGeometry());
      return Objects.equals(
          reduction.support(), Geometry.forTransport(declared.getGeometry()).encode());
    } catch (IllegalStateException rejected) {
      return false;
    }
  }

  /**
   * Accept only a uniform observer refinement evidenced by the selected producing outputs. This
   * does not change the original operation/query or authorize arbitrary meaning changes.
   */
  private boolean verifiedObserverRefinement(Actuator plan) {
    return verifiedObserverRefinement(plan, rootObservation.getObservable());
  }

  private boolean verifiedObserverRefinement(
      Actuator plan, org.integratedmodelling.klab.api.knowledge.Observable original) {
    var actual = plan.getObservation().getObservable();
    if (plan.getActuatorType() != Actuator.Type.OBSERVE
        || original.getObserverSemantics() != null
        || actual.getObserverSemantics() == null
        || plan.getOperationObservable() == null
        || !Objects.equals(original.getUrn(), plan.getOperationObservable().getUrn())
        || !(original.is(SemanticType.QUALITY) || original.is(SemanticType.PROCESS))
        || !Objects.equals(original.asConcept().getUrn(), actual.asConcept().getUrn())
        || !Objects.equals(original.getUnit(), actual.getUnit())
        || !Objects.equals(original.getCurrency(), actual.getCurrency())
        || !Objects.equals(original.getRange(), actual.getRange())
        || original.getContextualization() != actual.getContextualization()
        || !Objects.equals(
            actual.getUrn(),
            org.integratedmodelling.common.knowledge.ObservableImpl.withObserverSemantics(
                    original, actual.getObserverSemantics())
                .getUrn())
        || !(plan.getData().get(OBSERVER_CONTRIBUTIONS) instanceof List<?> entries)
        || entries.isEmpty()
        || !(plan.getData().get(Actuator.PRODUCING_MODELS_KEY) instanceof List<?> models))
      return false;
    var selected = scope.getObserver();
    if (selected != null && selected.getObservable() == null) return false;
    var requestedSupport =
        GeometryRepository.INSTANCE.scale(plan.getObservation().getGeometry(), scope);
    var verifiedSupport =
        org.integratedmodelling.klab.api.services.resolver.Coverage.create(requestedSupport, 0);
    var currentModels =
        new HashMap<
            String,
            org.integratedmodelling.klab.runtime.language.ModelValidationGate.ProducerSnapshot>();
    for (var entry : entries) {
      if (!(entry instanceof String text)) return false;
      var contribution =
          org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
              text, ObserverContribution.class);
      if (contribution.revision() < 0
          || contribution.modelUrn() == null
          || contribution.modelUrn().isBlank()
          || !models.contains(contribution.modelUrn())
          || !Objects.equals(contribution.observerUrn(), actual.getObserverSemantics().getUrn())
          || !(plan.getData().get("modelAdmissionRevision") instanceof Number revision)
          || revision.longValue() != contribution.revision()) return false;
      var source =
          currentModels.computeIfAbsent(
              contribution.modelUrn(), urn -> producingSnapshot(plan, urn));
      if (source == null) return false;
      var content =
          org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
              source.content(), Map.class);
      if (!(content.get("coverage") instanceof String coverage)
          || !(content.get("observables") instanceof List<?> outputs)
          || outputs.stream()
              .noneMatch(
                  output ->
                      output instanceof Map<?, ?> fields
                          && Objects.equals(fields.get("semantics"), original.asConcept().getUrn())
                          && Objects.equals(fields.get("observer"), contribution.observerUrn())))
        return false;
      if (contribution.support() == null) return false;
      var declaredSupport =
          GeometryRepository.INSTANCE.scale(Geometry.create(contribution.support()), scope);
      var supported =
          GeometryRepository.INSTANCE.getMerged(
              requestedSupport,
              GeometryRepository.INSTANCE.scale(Geometry.create(coverage), scope),
              org.integratedmodelling.klab.api.lang.LogicalConnector.INTERSECTION,
              org.integratedmodelling.klab.api.knowledge.observation.scale.Scale.class);
      if (supported == null
          || supported.isEmpty()
          || !Objects.equals(
              Geometry.forTransport(supported).encode(),
              Geometry.forTransport(declaredSupport).encode())) return false;
      var contributionCoverage =
          org.integratedmodelling.klab.runtime.ObserverReuseSupport.coverage(
              supported, requestedSupport);
      if (contributionCoverage == null) return false;
      verifiedSupport =
          contributionCoverage.isComplete()
              ? org.integratedmodelling.klab.api.services.resolver.Coverage.create(
                  requestedSupport, 1)
              : verifiedSupport.merge(
                  supported, org.integratedmodelling.klab.api.lang.LogicalConnector.UNION);
    }
    return verifiedSupport.isComplete();
  }

  /** A plan carries its admitted executable content, independent of later Resources edits. */
  private org.integratedmodelling.klab.runtime.language.ModelValidationGate.ProducerSnapshot
      producingSnapshot(Actuator actuator, String urn) {
    var encoded =
        actuator
            .getData()
            .get(
                org.integratedmodelling.klab.runtime.language.ModelValidationGate
                    .PRODUCER_SNAPSHOTS);
    if (!(encoded instanceof List<?> snapshots)) return null;
    org.integratedmodelling.klab.runtime.language.ModelValidationGate.ProducerSnapshot selected =
        null;
    for (var entry : snapshots) {
      if (!(entry instanceof String text))
        throw new IllegalStateException("Malformed producing-model snapshot");
      var model =
          org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
              text,
              org.integratedmodelling.klab.runtime.language.ModelValidationGate.ProducerSnapshot
                  .class);
      if (Objects.equals(urn, model.modelUrn())) {
        if (selected != null)
          throw new IllegalStateException("Duplicate producing-model snapshot: " + urn);
        selected = model;
      }
    }
    if (selected == null) return null;
    var receipts =
        actuator
            .getData()
            .get(
                org.integratedmodelling.klab.runtime.language.ModelValidationGate
                    .PRODUCER_ADMISSIONS);
    if (!(receipts instanceof List<?> values)) return null;
    for (var value : values) {
      if (!(value instanceof String text)) return null;
      var receipt =
          org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
              text,
              org.integratedmodelling.klab.runtime.language.ModelValidationGate.AdmissionReceipt
                  .class);
      if (Objects.equals(urn, receipt.modelUrn())
          && Objects.equals(receipt.executableHash(), selected.executableHash())) return selected;
    }
    return null;
  }

  private void validateObserverBindings(Actuator actuator) {
    if (actuator.getData().get(OBSERVER_CONTRIBUTIONS) instanceof List<?> entries) {
      var contributions =
          entries.stream()
              .map(
                  entry ->
                      org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
                          entry.toString(), ObserverContribution.class))
              .toList();
      if (contributions.stream().anyMatch(c -> c.observerUrn() != null)
          && contributions.stream().anyMatch(c -> c.modelUrn() != null)
          && contributions.stream().anyMatch(c -> c.modelUrn() == null))
        throw new UnsupportedOperationException(
            "Observer-specific model/reference output composition requires an explicit value-fill operator");
    }
    if (actuator.getActuatorType() == Actuator.Type.OBSERVE
        && actuator.getOperationObservable() != null
        && actuator.getObservation() != null
        && !Objects.equals(
            actuator.getOperationObservable().getObserverSemantics(),
            actuator.getObservation().getObservable().getObserverSemantics())
        && !verifiedObserverRefinement(actuator, actuator.getOperationObservable()))
      throw new IllegalArgumentException("Unverified nested result observer refinement");
    for (var child : actuator.getChildren()) validateObserverBindings(child);
  }

  private static void requireExpandedDependencies(Actuator actuator) {
    if (actuator.getCollectiveSelectionDependency() != null)
      throw new IllegalStateException(
          "Selected collective inputs must complete before eager compilation");
    if (!actuator.getClassifierDependencies().isEmpty())
      throw new IllegalStateException(
          "Selected model classifier obligations must complete before eager compilation");
    for (var child : actuator.getChildren()) requireExpandedDependencies(child);
  }

  /** Prepare the typed classifier without allocating an observation. */
  public MemberClassifierExecutor compileMemberClassifier(Actuator actuator) {
    return MemberClassifierExecutor.compile(actuator, componentRegistry, scope);
  }

  boolean executeRoot(
      Geometry geometry, Scheduler.Event event, ServiceContextScope executionScope) {
    return operations.get(rootActuator).run(geometry, event, executionScope);
  }

  /**
   * A dataflow adapter is already running inside the caller's INIT. Its selected output can
   * be the whole plan or a child of the caller's existing context. Keep that executor and
   * its storage intact while binding the other producers in the same transaction.
   */
  boolean executeEmbedded(
      Actuator root, Observation target, Scheduler.Event event, ServiceContextScope execution) {
    if (root.getChildren().isEmpty())
      return compile(root) && executeRoot(target.getGeometry(), event, execution);
    if (!(execution.getCurrentTransaction() instanceof DigitalTwinImpl.TransactionImpl transaction))
      throw new IllegalStateException("Embedded replay requires the native initialization transaction");
    Actuator inline = rootObservation == target ? root : null;
    for (var child : root.getChildren()) {
      if (child.getActuatorType() != Actuator.Type.REFERENCE && child.getObservation() == target) {
        inline = child;
        actuatorObservations.put(child, target);
      }
    }
    if (!compile(root) || !store(transaction, inline == null ? root : inline)) return false;
    var scheduler = execution.getDigitalTwin().getScheduler();
    for (var child : root.getChildren()) {
      if (child == inline || child.getActuatorType() == Actuator.Type.REFERENCE) continue;
      var input = actuatorObservations.get(child);
      if (!scheduler.executeDependency(input, input.getGeometry(), event, execution)) return false;
    }
    if (inline == null) return true;
    if (inline != root) {
      for (var child : inline.getChildren()) {
        if (child.getActuatorType() == Actuator.Type.REFERENCE) continue;
        var input = actuatorObservations.get(child);
        if (!scheduler.executeDependency(input, input.getGeometry(), event, execution)) return false;
      }
    }
    return (inline.getComputation().isEmpty() && !inline.getData().containsKey(ValueOperatorPlan.DATA_KEY))
        || operations.get(inline).run(target.getGeometry(), event, execution);
  }

  /**
   * Reject unsupported update kinds throughout the tree before observation allocation or storage
   * preparation. Classification dispatch uses the explicit operation contract.
   */
  private static ValueOperatorPlan valuePlan(Actuator actuator) {
    var encoded = actuator.getData().get(ValueOperatorPlan.DATA_KEY);
    return encoded == null ? null : org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
        encoded.toString(), ValueOperatorPlan.class);
  }

  private static void validateValuePlan(Actuator actuator) {
    var output = actuator.getObservation() == null ? null : actuator.getObservation().getObservable();
    var plan = valuePlan(actuator);
    if (plan == null && (output == null || output.getValueExpression() == null)) return;
    org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard.requireExecutable(output);
    if (plan == null) {
      if (actuator.getActuatorType() == Actuator.Type.REFERENCE
          || actuator.getData().get(Actuator.PRODUCING_MODELS_KEY) instanceof List<?> models
              && !models.isEmpty()) return;
      throw new IllegalArgumentException("Derived output needs a value plan or an exact provider");
    }
    if (output == null || actuator.getActuatorType() != Actuator.Type.OBSERVE
        || actuator.getChildren().size() != plan.inputs().size() || !actuator.getComputation().isEmpty()
        || actuator.getData().containsKey(Actuator.PRODUCING_MODELS_KEY)
        || collectiveReduction(actuator) != null
        || !plan.expression().equals(output.getValueExpression())
        || !plan.result().equals(org.integratedmodelling.klab.api.data.StorageScan.semantics(output))
        || !java.util.Objects.equals(plan.rate(),
            org.integratedmodelling.klab.runtime.storage.StorageReads.valueOperatorRate(actuator.getObservation())))
      throw new IllegalArgumentException("Invalid value operator result or competing computation");
    var fields = new HashMap<String, Observation>();
    for (var child : actuator.getChildren()) {
      if (child.getObservation() == null || child.getId() == actuator.getId()
          || fields.put(child.getName(), child.getObservation()) != null)
        throw new IllegalArgumentException("Invalid value operator input " + child.getName());
    }
    ValueOperatorExecutor.validateFields(plan, actuator.getObservation(), fields);
  }

  static void validateSupportedPlan(Actuator actuator) {
    validateValuePlan(actuator);
    if (actuator.getExecutionRole() == Actuator.ExecutionRole.SAMPLED_RESOURCE
        && !SampledResource.directQuality(actuator))
      throw new IllegalArgumentException("Sampled resources must directly supply one quality");
    var requestData =
        actuator
            .getData()
            .get(org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.REQUEST_KEY);
    if (requestData != null) {
      var request =
          org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
              requestData.toString(),
              org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.Request.class);
      var accepted =
          actuator
              .getObservation()
              .getMetadata()
              .get(org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.DATA_KEY);
      if (accepted == null)
        throw new IllegalArgumentException("Cannot verify referenced occurrence schedule");
      org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
              accepted.toString(),
              org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.class)
          .requireCompatible(
              request,
              GeometryRepository.INSTANCE.scale(actuator.getObservation().getGeometry()).getTime());
    }
    var encodedSchedule =
        actuator
            .getData()
            .get(org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.DATA_KEY);
    if (encodedSchedule != null) {
      var negotiated =
          org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
              encodedSchedule.toString(),
              org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.class);
      var time =
          GeometryRepository.INSTANCE.scale(actuator.getObservation().getGeometry()).getTime();
      negotiated.validate(time);
      var existing =
          actuator
              .getObservation()
              .getMetadata()
              .get(org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.DATA_KEY);
      if (existing != null) {
        var registered =
            org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
                existing.toString(),
                org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.class);
        if (!org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.equivalent(
            registered.effective(), negotiated.effective(), time))
          throw new IllegalArgumentException("Implicit occurrence rescheduling is not supported");
      } else if (negotiated.request() != null
          && actuator
              .getObservation()
              .getMetadata()
              .containsKey(
                  org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler
                      .OccurrenceRegistration.METADATA_KEY)) {
        throw new IllegalArgumentException(
            "Cannot verify a dependency request against a legacy registration");
      }
      if (actuator.getOccurrenceSchedules().values().stream()
          .anyMatch(s -> !s.equals(negotiated.effective())))
        throw new IllegalArgumentException("Actuator schedules differ from accepted negotiation");
    }
    var processPlan = processPlan(actuator);
    if (processPlan != null) {
      if (actuator.getExecutionRole() != Actuator.ExecutionRole.PROCESS
          && actuator.getExecutionRole() != Actuator.ExecutionRole.EVENT)
        throw new IllegalArgumentException("Process bindings require a process actuator");
      for (var binding : processPlan.bindings()) {
        var matches =
            actuator.getChildren().stream()
                .filter(child -> binding.name().equals(child.getName()))
                .toList();
        if (binding.effect() == ProcessPlan.Effect.CREATED && !matches.isEmpty())
          throw new IllegalArgumentException(
              "Created quality cannot be an INIT observation: " + binding.name());
        if (binding.effect() != ProcessPlan.Effect.CREATED
            && matches.isEmpty()
            && (binding.assigned() || !binding.observable().isOptional()))
          throw new IllegalArgumentException("Missing process quality binding: " + binding.name());
        if (matches.size() > 1)
          throw new IllegalArgumentException("Ambiguous process input: " + binding.name());
      }
    }
    if (actuator.getExecutionRole() == Actuator.ExecutionRole.EVENT) {
      if (!actuator.getOccurrenceSchedules().isEmpty())
        throw new IllegalArgumentException("Individual events execute at their own boundaries");
      validateRestorableOccurrence(actuator);
    } else if (actuator.getExecutionRole() != Actuator.ExecutionRole.INITIALIZATION) {
      if (actuator.getComputation().isEmpty()
          || actuator.getOccurrenceSchedules().size() != actuator.getComputation().size())
        throw new IllegalArgumentException(
            "Occurrence plan requires a schedule for every computation");
      for (int i = 0; i < actuator.getComputation().size(); i++)
        if (!actuator.getOccurrenceSchedules().containsKey(i))
          throw new IllegalArgumentException("Missing occurrence computation schedule " + i);
      validateRestorableOccurrence(actuator);
    } else if (!actuator.getOccurrenceSchedules().isEmpty()) {
      throw new IllegalArgumentException("Static actuator cannot carry occurrence schedules");
    }
    if (actuator.getActuatorType() == Actuator.Type.UPDATE
        || actuator.getEffect() == Actuator.Effect.SEMANTIC_UPDATE) {
      if (actuator.getActuatorType() != Actuator.Type.UPDATE
          || actuator.getEffect() != Actuator.Effect.SEMANTIC_UPDATE
          || (actuator.getContextualization() != Contextualization.CLASSIFICATION
              && actuator.getContextualization() != Contextualization.CHARACTERIZATION)
          || actuator.getObservation() != null
          || actuator.getId() != 0
          || actuator.getOperationObservable() == null)
        throw new UnsupportedOperationException("Unsupported semantic-update Dataflow node");
    } else if (actuator.getContextualization() != null
        && actuator.getContextualization().modifiesExistingObservations()) {
      throw new IllegalArgumentException("Semantic update must use an UPDATE node");
    }
    for (var child : actuator.getChildren()) validateSupportedPlan(child);
  }

  private static void validateRestorableOccurrence(Actuator actuator) {
    validateRestorableOccurrence(
        actuator, actuator.getExecutionRole() == Actuator.ExecutionRole.EVENT);
  }

  private static void validateRestorableOccurrence(Actuator actuator, boolean event) {
    if (actuator.getActuatorType() == Actuator.Type.UPDATE || actuator.getObservation() == null)
      throw new UnsupportedOperationException(
          "Occurrence closure cannot contain semantic UPDATE nodes yet");
    if (actuator.getObservation().getId() == Observation.QUERY_ID)
      throw new UnsupportedOperationException(
          "Occurrence closure cannot retain detached query observations");
    var coverage = actuator.getCoverage();
    // Resolver coverage collapses temporal multiplicity. Compare both sides using that same
    // support representation; the original observation grid and occurrence cadence stay intact.
    boolean mediatedInput =
        event
            && actuator.getActuatorType() == Actuator.Type.REFERENCE
            && actuator.getObservation().getObservable().is(SemanticType.QUALITY);
    if (!mediatedInput
        && coverage != null
        && !coverage.isUniversal()
        && !occurrenceSupport(coverage)
            .equals(occurrenceSupport(actuator.getObservation().getGeometry())))
      throw new UnsupportedOperationException(
          "Occurrence closure has partial or incompatible coverage for "
              + actuator.getName()
              + "; partial-coverage execution is not supported");
    for (var child : actuator.getChildren()) validateRestorableOccurrence(child, event);
  }

  private static String occurrenceSupport(Geometry geometry) {
    return org.integratedmodelling.klab.api.services.resolver.Coverage.create(
            GeometryRepository.INSTANCE.scale(geometry), 1.0)
        .encode();
  }

  /**
   * Snapshot complete bindings after observation IDs have been assigned, without runtime scales.
   */
  public static ActuatorImpl portableOccurrencePlan(Actuator source) {
    if (source.getObservation() == null || source.getObservation().getId() <= 0)
      throw new KlabInternalErrorException(
          "Occurrence plan binding has no durable observation: " + source.getName());
    var copy = new ActuatorImpl();
    copy.setName(source.getName());
    copy.setType(source.getType());
    copy.setActuatorType(source.getActuatorType());
    copy.setObservation(Observation.forTransport(source.getObservation()));
    copy.setOperationObservable(source.getOperationObservable());
    copy.getObservation().getMetadata().remove(Scheduler.PLAN_METADATA_KEY);
    // The durable observation owns the current member subscriptions. A portable actuator
    // carries the strategy only and must rediscover the actual inputs at replay.
    copy.getObservation().getMetadata().remove(
        org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler
            .DistributedQualityDependencies.INPUTS);
    copy.getObservation()
        .getMetadata()
        .remove(
            org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler
                .OccurrenceRegistration.METADATA_KEY);
    copy.getObservation()
        .getMetadata()
        .remove(
            org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler.DispatchProgress
                .KEY);
    copy.setId(source.getObservation().getId());
    copy.setCoverage(Geometry.forTransport(source.getCoverage()));
    copy.setRequestedSupport(Geometry.forTransport(source.getRequestedSupport()));
    copy.setStrategyUrn(source.getStrategyUrn());
    copy.setExecutionRole(source.getExecutionRole());
    copy.getOccurrenceSchedules().putAll(source.getOccurrenceSchedules());
    copy.getComputation().addAll(source.getComputation());
    copy.getMemberQualityInputs().putAll(source.getMemberQualityInputs());
    copy.getComputationConstraints().putAll(source.getComputationConstraints());
    copy.getData().putAll(source.getData());
    copy.getData().replaceAll((key, value) -> Geometry.valueForTransport(value));
    copy.getAnnotations().addAll(source.getAnnotations());
    copy.setShardingStrategy(source.getShardingStrategy());
    for (var child : source.getChildren()) copy.getChildren().add(portableOccurrencePlan(child));
    return copy;
  }

  static ProcessPlan processPlan(Actuator actuator) {
    var encoded = actuator.getData().get(ProcessPlan.DATA_KEY);
    return encoded == null
        ? null
        : org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
            encoded.toString(), ProcessPlan.class);
  }

  private Observation processBearer(ProcessPlan plan) {
    var context = scope.getContextObservation();
    if (context != null && context.getId() == plan.bearerId()) return context;
    for (var entry : actuatorObservations.entrySet()) {
      if (entry.getKey().getId() == plan.bearerId() || entry.getValue().getId() == plan.bearerId())
        return entry.getValue();
    }
    var bearer = scope.getObservation(plan.bearerId());
    if (bearer == null)
      throw new KlabInternalErrorException("Missing process bearer " + plan.bearerId());
    return bearer;
  }

  private Map<Observation, Observation> processQualityBearers() {
    Map<Observation, Observation> ret = new IdentityHashMap<>();
    for (var actuator : actuatorObservations.keySet()) {
      var plan = processPlan(actuator);
      if (plan == null) {
        var occurrence = actuatorObservations.get(actuator);
        if (occurrence == null
            || !occurrence.getObservable().is(SemanticType.EVENT)
            || occurrence.getObservable().getSemantics().isCollective()) continue;
        var context = scope.getContextObservation();
        for (var child : actuator.getChildren()) {
          var quality = actuatorObservations.get(child);
          if (quality == null || !quality.getObservable().is(SemanticType.QUALITY)) continue;
          var selected =
              org.integratedmodelling.klab.runtime.language.OccurrentSemantics.bearer(
                  quality.getObservable(),
                  occurrence.getObservable(),
                  context == null ? null : context.getObservable(),
                  scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class));
          var owner = selected == ProcessPlan.Bearer.OCCURRENT ? occurrence : context;
          bindQualityBearer(child, owner, ret);
        }
        continue;
      }
      var bearer = processBearer(plan);
      for (var child : actuator.getChildren()) {
        var binding = plan.binding(child.getName());
        if (binding == null) continue;
        var quality = actuatorObservations.get(child);
        if (quality == null || !quality.getObservable().is(SemanticType.QUALITY))
          throw new KlabInternalErrorException("Invalid process quality " + child.getName());
        var qualityBearer =
            binding.bearer() == ProcessPlan.Bearer.OCCURRENT
                ? actuatorObservations.get(actuator)
                : bearer;
        bindQualityBearer(child, qualityBearer, ret);
      }
    }
    return ret;
  }

  /** Explanatory quality models resolve their quality prerequisites in the same scope. */
  private void bindQualityBearer(
      Actuator actuator, Observation bearer, Map<Observation, Observation> bearers) {
    var quality = actuatorObservations.get(actuator);
    if (quality == null || !quality.getObservable().is(SemanticType.QUALITY)) return;
    if (quality.getId() > 0 && quality.getParentId() > 0 && quality.getParentId() != bearer.getId())
      throw new KlabInternalErrorException("Existing quality has a different occurrence bearer");
    var previous = bearers.put(quality, bearer);
    if (previous != null) {
      if (previous != bearer && previous.getId() != bearer.getId())
        throw new KlabInternalErrorException("Quality cannot be rebound across occurrence bearers");
      return;
    }
    for (var child : actuator.getChildren()) bindQualityBearer(child, bearer, bearers);
  }

  /**
   * Restore a complete occurrence closure using durable observations, without allocation or INIT.
   */
  public DigitalTwin.Executor restoreOccurrenceExecutor(Actuator plan) {
    return restoreOccurrenceExecutor(plan, null);
  }

  public DigitalTwin.Executor restoreOccurrenceExecutor(Actuator plan, Scheduler.Event event) {
    validateRestorableOccurrence(plan);
    validateSupportedPlan(plan);
    this.rootActuator = plan;
    bindRestoredOccurrence(plan, new ValueResultCache.Replay(scope));
    validateSupportedPlan(plan);
    if (event != null && event.hasTime() && event.getType() != Scheduler.Event.Type.INITIALIZATION
        && plan.getExecutionRole() == Actuator.ExecutionRole.SAMPLED_RESOURCE) {
      long instant = event.getTime().getStart().getMilliseconds();
      int stage = 0;
      if (SampledResource.planned(plan)) {
        stage = ResourceExecution.writer(plan, instant, event.getTime().getEnd().getMilliseconds());
        instant = ResourceExecution.read(plan, stage).selection().at(instant).source();
      }
      if (plan.getData().get(ResourceMosaic.indexKey(stage)) instanceof String index) {
        var request = (ResourceCall) descriptorKey(plan.getComputation().get(stage));
        mosaics.put(request, ResourceMosaic.restore(index, instant,
            request.urns(), urn -> resolveResource(List.of(urn), plan.getObservation(), scope)));
      }
      restoringResource = stage;
    }
    try {
      compileRestoredOccurrence(plan);
    } finally {
      restoringResource = -1;
    }
    return operations.get(plan);
  }

  private void bindRestoredOccurrence(Actuator plan, ValueResultCache.Replay replay) {
    replay.check(plan);
    var observation = scope.getObservation(plan.getObservation().getId());
    if (observation == null || observation.getId() <= 0)
      throw new KlabInternalErrorException("Missing durable occurrence input " + plan.getName());
    ((ActuatorImpl) plan)
        .setObservation(
            org.integratedmodelling.klab.runtime.storage.StorageReads.binding(
                observation, plan.getObservation()));
    actuatorObservations.put(plan, observation);
    for (var child : plan.getChildren()) bindRestoredOccurrence(child, replay);
  }

  private void compileRestoredOccurrence(Actuator plan) {
    for (var child : plan.getChildren()) compileRestoredOccurrence(child);
    if (plan.getActuatorType() != Actuator.Type.REFERENCE) {
      var operation = new ExecutorImpl(plan);
      if (!operation.isOperational())
        throw new KlabInternalErrorException("Cannot restore " + plan.getName());
      operations.put(plan, operation);
    }
  }

  /** Recompile an already-bound leaf without allocating observations or changing native storage. */
  public DigitalTwin.Executor restoreLeafExecutor(Actuator actuator) {
    validateSupportedPlan(actuator);
    new ValueResultCache.Replay(scope).check(actuator);
    if (!actuator.getChildren().isEmpty()
        || actuator.getChildrenCount() > 0
        || actuator.getObservation() == null
        || actuator.getComputation().isEmpty()) {
      throw new KlabInternalErrorException(
          "Incomplete or non-leaf persisted actuator " + actuator.getId());
    }
    actuatorObservations.put(actuator, actuator.getObservation());
    var operation = new ExecutorImpl(actuator);
    if (!operation.isOperational()) {
      throw new KlabInternalErrorException(
          "Cannot recompile persisted actuator " + actuator.getId());
    }
    operations.put(actuator, operation);
    return operation;
  }

  /**
   * Harmonize the sharding strategy along quality dependency chains, compatibly with runtime
   * settings and pre-defined sharding.
   *
   * <p>TODO this should be implemented in a separate optimizer.
   *
   * @param rootActuator
   */
  private void harmonizeSharding(Actuator rootActuator) {
    harmonizeShardingInternal(rootActuator);
  }

  private Data.ShardingStrategy harmonizeShardingInternal(Actuator actuator) {

    Data.ShardingStrategy ret = null;

    List<Data.ShardingStrategy> priorityOrder = new ArrayList<>();
    for (var child : actuator.getChildren()) {
      harmonizeShardingInternal(
          child); // Every producer owns its layout; consumers mediate at binding.
    }

    if (actuator.getObservation() != null
        && actuator.getObservation().getObservable().is(SemanticType.QUALITY)) {

      var localDriven =
          actuator.getObservation().getContextualizationData() == null
              ? null
              : actuator.getObservation().getContextualizationData().getNativeShardingStrategy();

      if (actuator.getObservation().getId() > 0) {
        // what was done was done -- TODO assert that localDriven != null
        return localDriven;
      }

      var modelDriven = actuator.getShardingStrategy();
      var runtimeDriven =
          scope
              .getService(org.integratedmodelling.klab.api.services.RuntimeService.class)
              .getDefaultShardingStrategy(actuator.getObservation(), scope);

      // Producer-local declarations precede runtime defaults; later concrete fields win.
      // Dependencies keep their own layouts and are mediated when the executor binds inputs.
      for (var call : actuator.getComputation()) {
        var descriptor = getCallInfo(call, actuator.getObservation());
        if (descriptor != null) priorityOrder.add(descriptor.shardingStrategy());
      }
      priorityOrder.addFirst(modelDriven); // second-tier
      priorityOrder.addFirst(localDriven); // first-tier
      priorityOrder.add(runtimeDriven); // highest priority
      var leastPriority =
          priorityOrder.stream()
              .filter(Objects::nonNull)
              .findFirst()
              .orElseThrow(
                  () ->
                      new KlabInternalErrorException(
                          "No sharding strategy could be determined for "
                              + actuator.getObservation().getObservable()));

      ret = leastPriority.mergeUndefined(priorityOrder.toArray(Data.ShardingStrategy[]::new));

      /*
       * The runtime disable switch overrides all producer split and size preferences.
       */
      var runtime = scope.getService(RuntimeService.class);

      // last remaining check: we have splits and don't need them (i.e., geometry w/o time
      //  has size 1). This must be done on the scale, as the geometry may be parametric and not
      //  know its actual size yet.
      // TODO space may eventually not be the only distributable extent.
      var scale = GeometryRepository.INSTANCE.scale(actuator.getObservation().getGeometry());
      var space = scale == null ? null : scale.getSpace();
      var splitsAreUnnecessary = space == null || !space.distributed();

      if (splitsAreUnnecessary
          || !runtime.settings().get(Setting.PARALLELIZE_OBSERVATIONS, Boolean.class)) {
        // force any splits to 0
        ret.setSuggestedSplits(1);
        ret.setMinSplitSize(0);
        ret.setMaxBufferSize(0);
      }

      if (ret.getDataType() == Storage.Type.DOUBLE
          && runtime.settings().get(Setting.USE_SHORT_FLOAT_REPRESENTATION, Boolean.class)) {
        // force to float
        ret.setDataType(Storage.Type.FLOAT);
      }

      if (actuator.getObservation().getContextualizationData()
          instanceof ObservationImpl.ContextualizationDataImpl cd) {
        cd.setNativeShardingStrategy(ret);
      }
    }

    return ret;
  }

  private synchronized void requireObservations(Actuator rootActuator) {
    if (rootActuator.getActuatorType() != Actuator.Type.UPDATE
        && rootObservation instanceof ObservationImpl target) {
      target.mergeAnnotations(rootActuator.getObservation());
      if (!Objects.equals(
          target.getObservable().getUrn(),
          rootActuator.getObservation().getObservable().getUrn())) {
        if (!verifiedObserverRefinement(rootActuator))
          throw new IllegalArgumentException("Unverified result observer refinement");
        target.setObservable(rootActuator.getObservation().getObservable());
      }
      if (rootActuator.getData().containsKey(OBSERVER_CONTRIBUTIONS))
        target
            .getMetadata()
            .put(OBSERVER_CONTRIBUTIONS, rootActuator.getData().get(OBSERVER_CONTRIBUTIONS));
      if (target.getContextualizationData() == null)
        target.setContextualizationData(new ObservationImpl.ContextualizationDataImpl());
      ((ActuatorImpl) rootActuator).setObservation(target);
      ((ActuatorImpl) rootActuator).setId(target.getId());
    }
    if (rootActuator.getActuatorType() != Actuator.Type.UPDATE)
      actuatorObservations.put(rootActuator, rootObservation);
    Map<Long, Observation> observationMap = new HashMap<>();
    requireObservation(rootActuator, observationMap);
    var originatingPolicy = org.integratedmodelling.klab.api.knowledge.InstantiationResolution
        .annotation(rootObservation == null ? List.of() : rootObservation.getAnnotations());
    if (originatingPolicy != null && rootObservation instanceof ObservationImpl origin
        && origin.getAnnotationPriorities().getOrDefault(
            org.integratedmodelling.klab.api.knowledge.InstantiationResolution.ANNOTATION,
            ObservationImpl.DEFINITION_ANNOTATIONS) >= ObservationImpl.DEFINITION_ANNOTATIONS) {
      for (var bound : actuatorObservations.values())
        if (bound instanceof ObservationImpl instantiator
            && bound.getObservable().getContextualization() == Contextualization.INSTANTIATION)
          instantiator.mergeAnnotations(List.of(originatingPolicy), ObservationImpl.DEFINITION_ANNOTATIONS);
    }
    // References carry transport copies. Bind aliases to the actual producer object so
    // both ports see its assigned identity and completed contextualization state.
    bindLocalReferences(rootActuator, observationMap);
    if (liveSandbox) {
      // Transport references carry no trusted revision. Recover one native handle per distinct
      // committed quality at plan binding, outside model discovery and candidate ranking.
      var bound = new HashMap<Long,Observation>();
      actuatorObservations.replaceAll((port, supplied) -> {
        if (port.getActuatorType()!=Actuator.Type.REFERENCE || supplied==null || supplied.getId()<=0
            || !supplied.getObservable().is(SemanticType.QUALITY)) return supplied;
        var current = bound.computeIfAbsent(supplied.getId(),scope::getObservation);
        if (current==null || !Objects.equals(supplied.getObservable().getUrn(),current.getObservable().getUrn()))
          throw new IllegalStateException("The selected sandbox input is no longer available");
        ((ActuatorImpl)port).setObservation(org.integratedmodelling.klab.runtime.storage.StorageReads.binding(current,supplied));
        return current;
      });
    }
    var binding = org.integratedmodelling.klab.api.knowledge.ObservationBehavior.definition(rootObservation);
    if (binding != null && rootObservation.getObservable().getContextualization() == Contextualization.INSTANTIATION)
      for (var bound : actuatorObservations.values())
        if (bound instanceof ObservationImpl producer && producer != rootObservation
            && producer.getObservable().getContextualization() == Contextualization.INSTANTIATION
            && Objects.equals(rootObservation.getObservable().getUrn(), producer.getObservable().getUrn()))
          producer.mergeAnnotations(List.of(binding), ObservationImpl.DEFINITION_ANNOTATIONS);
    dependentObservations.putAll(observationMap);
  }

  private void bindLocalReferences(Actuator actuator, Map<Long, Observation> observations) {
    if (actuator.getActuatorType() == Actuator.Type.REFERENCE
        && observations.containsKey(actuator.getId())) {
      actuatorObservations.put(actuator, observations.get(actuator.getId()));
    }
    for (var child : actuator.getChildren()) bindLocalReferences(child, observations);
  }

  private void linkDependencyFamilies(
      Actuator parent, DigitalTwinImpl.TransactionImpl transaction, java.util.Set<String> emitted) {
    for (int rank = 0; rank < parent.getChildren().size(); rank++) {
      var child = parent.getChildren().get(rank);
      var binding = child.getDependencyFamilyBinding();
      if (binding != null) {
        if (!emitted.add(binding.branchId()))
          throw new IllegalStateException("Duplicate family branch binding");
        var family =
            parent.getDependencyFamilies().stream()
                .filter(f -> f.id().equals(binding.familyId()))
                .findFirst()
                .orElseThrow(
                    () -> new IllegalStateException("Orphan classifier dependency binding"));
        var branch =
            family.branches().stream()
                .filter(b -> b.id().equals(binding.branchId()))
                .findFirst()
                .orElseThrow(
                    () -> new IllegalStateException("Unknown classifier dependency branch"));
        if (branch.outcome()
            != org.integratedmodelling.klab.api.services.runtime.DependencyFamily.Outcome.RESOLVED)
          throw new IllegalStateException("An absent branch cannot have a dependency edge");
        var target = actuatorObservations.get(parent);
        var source = actuatorObservations.get(child);
        if (source == null && child.getActuatorType() == Actuator.Type.REFERENCE)
          source = child.getObservation();
        if (source != null && source.getId() == Observation.QUERY_ID)
          source = org.integratedmodelling.klab.runtime.storage.StorageReads.source(source, scope);
        if (source == null
            || target == null
            || source.getId() == Observation.UNASSIGNED_ID
            || target.getId() == Observation.UNASSIGNED_ID)
          throw new IllegalStateException("A family branch has no bound source or target");
        transaction.link(
            source,
            target,
            GraphModel.Relationship.AFFECTS,
            "rank",
            rank,
            ProcessPlan.EDGE_ROLE,
            ProcessPlan.PREREQUISITE,
            "readState",
            "CURRENT",
            org.integratedmodelling.klab.api.data.StorageScan.Binding.PROPERTY,
            org.integratedmodelling.klab.utilities.Utils.Json.asString(
                storageBinding(child, source, rank)),
            org.integratedmodelling.klab.api.services.runtime.DependencyFamily.Binding.PROPERTY,
            org.integratedmodelling.klab.utilities.Utils.Json.asString(binding));
      }
      linkDependencyFamilies(child, transaction, emitted);
    }
  }

  private org.integratedmodelling.klab.api.data.StorageScan.Binding storageBinding(
      Actuator input, Observation source, int rank) {
    var from = org.integratedmodelling.klab.api.data.StorageScan.semantics(source.getObservable());
    var requested = input.getObservation() == null ? source : input.getObservation();
    var to =
        source.getObservable().is(SemanticType.QUALITY)
            ? org.integratedmodelling.klab.api.data.StorageScan.semantics(requested.getObservable())
            : from;
    var conversion =
        org.integratedmodelling.klab.runtime.storage.ValueMediation.compile(
            from, to, org.integratedmodelling.klab.runtime.storage.StorageReads.rate(requested));
    return new org.integratedmodelling.klab.api.data.StorageScan.Binding(
        1, input.getName() + ":" + rank, from, to, conversion);
  }

  private void requireObservation(Actuator actuator, Map<Long, Observation> observationMap) {
    // we don't add the root observation because it's added externally
    if (actuator.getActuatorType() != Actuator.Type.UPDATE
        && rootActuator != actuator
        && !actuatorObservations.containsKey(actuator)) {
      var observation =
          actuator.getActuatorType() == Actuator.Type.REFERENCE
              ? actuator.getObservation()
              : observationMap.computeIfAbsent(
                  actuator.getId(), id -> requireObservation(actuator));
      actuatorObservations.put(actuator, observation);
    }
    for (var child : actuator.getChildren()) {
      requireObservation(child, observationMap);
    }
  }

  private Observation requireObservation(Actuator actuator) {
    if (actuator.getId() < 0) {
      var ret = actuator.getObservation();
      var transaction = scope.getCurrentTransaction();
      if (transaction != null) {
        transaction.add(ret);
        var supplied = ret;
        ret =
            transaction.assets().stream()
                .filter(Observation.class::isInstance)
                .map(Observation.class::cast)
                .filter(candidate -> candidate.getId() == supplied.getId())
                .findFirst()
                .orElse(supplied);
        if (!Objects.equals(ret.getObservable().getUrn(), supplied.getObservable().getUrn())
            || ret.getParentId() != supplied.getParentId()
            || !Objects.equals(
                GeometryRepository.INSTANCE.sanitize(ret.getGeometry()).encode(),
                GeometryRepository.INSTANCE.sanitize(supplied.getGeometry()).encode()))
          throw new IllegalArgumentException(
              "Dependency identity has another native meaning or support");
        ((ObservationImpl) ret).mergeAnnotations(supplied);
        ((ActuatorImpl) actuator).setObservation(ret);
      }
      var contextualizationData =
          (ObservationImpl.ContextualizationDataImpl) ret.getContextualizationData();
      if (contextualizationData == null) {
        contextualizationData = new ObservationImpl.ContextualizationDataImpl();
        ((ObservationImpl) ret).setContextualizationData(contextualizationData);
      }
      contextualizationData.setServiceUrl(runtimeService.getUrl());
      contextualizationData.setServiceId(runtimeService.serviceId());

      return ret;
    }
    return scope.getObservation(actuator.getId());
  }

  /**
   * Called after successful compilation and insertion of the root observation to add the actuators
   * and sibling observations in the execution sequence and to submit all the compiled executors to
   * the scheduler. The knowledge graph will be modified when the passed transaction is committed.
   *
   * @param transaction
   */
  /** Check the resolver's frozen admissions locally; execution never reopens mutable source. */
  void validateProducingModels(Actuator actuator, ContextScope requested) {
    validateProducingModel(actuator, requested);
    for (var child : actuator.getChildren()) validateProducingModels(child, requested);
  }

  private void validateProducingModel(Actuator actuator, ContextScope requested) {
    var coveredMemberPorts = new HashSet<String>();
    var invocationScope = requested;
    if (actuator.getObservation() != null
        && actuator.getObservation().getObservable().is(SemanticType.QUALITY)
        && actuator.getObservation().getParentId() > 0) {
      var nativeBearer = requested.getObservation(actuator.getObservation().getParentId());
      if (nativeBearer == null)
        throw new IllegalStateException("Producing model native context is inaccessible");
      if (requested.getContextObservation() != nativeBearer)
        invocationScope = requested.within(nativeBearer);
    }
    var encoded = actuator.getData().get(Actuator.PRODUCING_MODELS_KEY);
    if (encoded != null) {
      if (!(encoded instanceof List<?> models)
          || models.stream().anyMatch(m -> !(m instanceof String)))
        throw new IllegalStateException("Malformed producing-model admission receipt");
      for (var entry : models) {
        String urn = (String) entry;
        if (urn.isBlank()) continue; // Truly ad-hoc producers have no saved source contract.
        var revision = actuator.getData().get("modelAdmissionRevision");
        if (!(revision instanceof Number captured)
            || captured.longValue() < 0
            || !(actuator.getData().get("modelAdmissionReasonerId") instanceof String reasonerId)
            || reasonerId.isBlank())
          throw new IllegalStateException("Producing-model semantic admission snapshot is missing");
        if (!(invocationScope instanceof ServiceContextScope))
          throw new IllegalStateException("Model execution requires a service context");
        var receiptData =
            actuator
                .getData()
                .get(
                    org.integratedmodelling.klab.runtime.language.ModelValidationGate
                        .PRODUCER_ADMISSIONS);
        if (!(receiptData instanceof List<?> values))
          throw new IllegalStateException(
              "Missing original model source admission; replan the request");
        org.integratedmodelling.klab.runtime.language.ModelValidationGate.AdmissionReceipt
            admission = null;
        for (var value : values) {
          if (!(value instanceof String text))
            throw new IllegalStateException("Malformed original model admission");
          var candidate =
              org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
                  text,
                  org.integratedmodelling.klab.runtime.language.ModelValidationGate.AdmissionReceipt
                      .class);
          if (Objects.equals(candidate.modelUrn(), urn)) {
            if (admission != null && !admission.equals(candidate))
              throw new IllegalStateException("Conflicting original model source admissions");
            admission = candidate;
          }
        }
        if (admission == null
            || !admission.sourceBacked()
            || admission.knowledgeRevision() != captured.longValue()
            || !Objects.equals(admission.reasonerId(), reasonerId)
            || admission.sourceVersion() == null
            || admission.sourceHash() == null
            || admission.sourceHash().isBlank()
            || admission.executableHash() == null
            || admission.executableHash().isBlank())
          throw new IllegalStateException(
              "Missing or inconsistent producing-model admission snapshot: " + urn);
        var frozen = producingSnapshot(actuator, urn);
        if (frozen == null
            || !Objects.equals(admission.namespace(), frozen.namespace())
            || !Objects.equals(admission.executableHash(), frozen.executableHash()))
          throw new IllegalStateException(
              "Producing-model snapshot differs from its admission: " + urn);
        if (actuator.getObservation() != null
            && actuator.getObservation().getObservable().getValueExpression() != null
            && !ModelValidationGate.declaresValueOutput(frozen, actuator.getObservation().getObservable()))
          throw new IllegalStateException("Provider does not declare this value expression: " + urn);
        requireMemberInputPlans(actuator, admission, invocationScope, coveredMemberPorts);
      }
    }
    if (!coveredMemberPorts.equals(actuator.getMemberQualityInputs().keySet()))
      throw new IllegalStateException("Uncovered or forged typed member-quality input plan");
    var requiredMemberPorts = new HashSet<String>();
    for (var call : actuator.getComputation())
      requiredMemberPorts.addAll(
          MemberQualityConsumerSupport.requiredPorts(componentRegistry, call));
    if (!requiredMemberPorts.equals(actuator.getMemberQualityInputs().keySet()))
      throw new IllegalStateException(
          "Installed typed consumer requires exact source-backed member-quality inputs");
  }

  private void requireMemberInputPlans(
      Actuator actuator,
      org.integratedmodelling.klab.runtime.language.ModelValidationGate.AdmissionReceipt admission,
      ContextScope invocationScope,
      Set<String> covered) {
    for (var pending : admission.pendingMemberQualities()) {
      var plan = actuator.getMemberQualityInputs().get(pending.port());
      if (plan == null)
        throw new IllegalStateException(
            "Pending member-quality dependency has no bound typed port");
      plan.validate();
      if (!covered.add(plan.port())
          || !Objects.equals(plan.modelUrn(), admission.modelUrn())
          || !Objects.equals(plan.namespace(), admission.namespace())
          || !Objects.equals(plan.sourceVersion(), admission.sourceVersion())
          || !Objects.equals(plan.sourceHash(), admission.sourceHash())
          || plan.dependencyIndex() != pending.dependencyIndex()
          || !Objects.equals(plan.port(), pending.port())
          || !Objects.equals(plan.sourceObservable(), pending.sourceObservable())
          || !Objects.equals(plan.request().quality(), pending.quality()))
        throw new IllegalStateException(
            "Typed member-quality input differs from its original source receipt");
      var binding = projectionBinding(actuator);
      if (binding == null) {
        MemberQualityResolution.preflight(plan.request(), invocationScope);
      } else {
        plan.request().container().requireMemberContext(invocationScope);
        if (!binding.contained() || actuator.getObservation() == null
            || admission.pendingMemberQualities().size() != 1
            || !binding.quality().equals(actuator.getObservation().getObservable().getUrn())
            || !binding.members().equals(plan.request().members()))
          throw new IllegalStateException("Projection does not match the admitted member input");
      }
      var reasoner =
          invocationScope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);
      var nativeBearer = reasoner.resolveConcept(pending.nativeBearer());
      var collective =
          nativeBearer == null
              ? null
              : reasoner.resolveObservable(nativeBearer.collective().getUrn());
      if (binding != null) {
        var source = reasoner.resolveObservable(pending.quality());
        var inherent = source == null ? null : reasoner.directInherent(source);
        if (inherent == null || !inherent.isCollective()
            || !binding.members().equals(inherent.getUrn()))
          throw new IllegalStateException("Projection requires a declared collective inherent");
      }
      if (collective == null
          || !Objects.equals(collective.getUrn(), plan.request().members())
          || actuator.getExecutionRole() != Actuator.ExecutionRole.INITIALIZATION
          || actuator.getActuatorType() != Actuator.Type.OBSERVE
          || actuator.getComputation().size() != 1
          || !runtimeService.supportsMemberQualityInput(
              actuator.getComputation().getFirst(), plan.port(), invocationScope))
        throw new IllegalStateException(
            "No installed exact typed consumer for the native collection input");
    }
  }

  private static DistributedQualityBinding projectionBinding(Actuator actuator) {
    var encoded = actuator.getData().get(DistributedQualityBinding.DATA_KEY);
    return encoded == null ? null : org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
        encoded.toString(), DistributedQualityBinding.class);
  }

  private Map<
          String, org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection>
      resolveMemberInputs(Actuator actuator, Observation output,
          ServiceContextScope invocationScope, Scheduler.Event event) {
    var results =
        new LinkedHashMap<
            String,
            org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection>();
    for (var entry : actuator.getMemberQualityInputs().entrySet()) {
      var binding = projectionBinding(actuator);
      var task = binding == null
          ? runtimeService.resolveMemberQualities(entry.getValue().request(), invocationScope)
          : runtimeService.resolveDistributedQualities(
              binding, output.getGeometry(), invocationScope);
      try {
        while (true) {
          if (invocationScope.isInterrupted() || Thread.currentThread().isInterrupted())
            throw new java.util.concurrent.CancellationException("Member-quality input cancelled");
          try {
            results.put(entry.getKey(), task.get(250, java.util.concurrent.TimeUnit.MILLISECONDS));
            break;
          } catch (java.util.concurrent.TimeoutException waiting) {
            /* Keep cooperative cancellation responsive. */
          }
        }
      } catch (Exception failure) {
        task.cancel(true);
        if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
        throw new IllegalStateException("Cannot resolve native member-quality input", failure);
      }
      MemberQualityResolution.requireForConsumption(results.get(entry.getKey()), invocationScope);
      if (binding != null) {
        if (!(results.get(entry.getKey()) instanceof DistributedMemberQualityCollection members)
            || !binding.equals(members.binding()))
          throw new IllegalStateException("Missing native projection results");
        if (event instanceof org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler.MembershipInputChange change)
          change.requireCurrentMembers(invocationScope, output, members.discovery(), members.candidates());
        DistributedQualityDependencies.record(invocationScope, output, members.discovery(),
            members.candidates(), members, actuator.getData().get(DistributedQualityBinding.DATA_KEY).toString());
      }
    }
    validateProducingModel(actuator, invocationScope);
    return Map.copyOf(results);
  }

  static org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding collectiveReduction(
      Actuator actuator) {
    var encoded =
        actuator
            .getData()
            .get(org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding.DATA_KEY);
    return encoded == null
        ? null
        : org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
            encoded.toString(),
            org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding.class);
  }

  private void validateBoundContexts(Actuator actuator, ContextScope requested) {
    var reduction = collectiveReduction(actuator);
    if (reduction != null) {
      reduction.require(
          requested, actuator.getOperationObservable(), actuator.getRequestedSupport());
      if (actuator.getObservation() == null
          || !actuator.getComputation().isEmpty()
          || actuator.getActuatorType() != Actuator.Type.OBSERVE
          || !java.util.Objects.equals(
              actuator.getOperationObservable().getUrn(),
              actuator.getObservation().getObservable().getUrn())
          || actuator.getObservation().getParentId() > 0
              && actuator.getObservation().getParentId() != reduction.context().contextId())
        throw new IllegalStateException("Invalid collective reduction plan");
    }
    if (actuator.getContextBinding() != null) {
      actuator.getContextBinding().require(requested, actuator.getOperationObservable());
      if (actuator.getRequestedSupport() == null
          || !java.util.Objects.equals(
              actuator.getContextBinding().contextSupport(),
              Geometry.forTransport(actuator.getRequestedSupport()).encode())
          || actuator.getObservation() == null
          || !(java.util.Objects.equals(
                  actuator.getOperationObservable().getUrn(),
                  actuator.getObservation().getObservable().getUrn())
              || verifiedObserverRefinement(actuator, actuator.getOperationObservable()))
          || actuator.getObservation().getParentId() > 0
              && actuator.getObservation().getParentId()
                  != actuator.getContextBinding().contextId())
        throw new IllegalStateException(
            "Bound result requires the same native context and support");
    }
    for (var child : actuator.getChildren()) validateBoundContexts(child, requested);
  }

  public boolean store(DigitalTwinImpl.TransactionImpl transaction) {
    return store(transaction, null);
  }

  private boolean store(DigitalTwinImpl.TransactionImpl transaction, Actuator inline) {
    // Validate the complete bound subtree before staging any observations or ownership links.
    for (var actuator : operations.keySet()) {
      if (actuator.getContextBinding() != null) validateBoundContexts(actuator, scope);
    }

    var knowledgeGraph = scope.getDigitalTwin().getKnowledgeGraph();
    // A collective dependency changes when its current native cohort changes, not only when
    // the original discovery producer executes again. Bind it to its exact portable plan.
    for (var entry : actuatorObservations.entrySet()) {
      // The table terminal binds its committed producer witnesses below. Generic process bindings
      // require one durable producer or a selection receipt and cannot bind a native query view.
      if (entry.getKey() == rootActuator && rootActuator.getData().containsKey(TableObservation.PLAN))
        continue;
      var consumer = entry.getValue();
      if (consumer == null) continue;
      var reduction = collectiveReduction(entry.getKey());
      if (reduction != null) {
        var operand =
            scope
                .getService(org.integratedmodelling.klab.api.services.Reasoner.class)
                .resolveObservable(reduction.operand());
        if (operand == null)
          throw new IllegalStateException("Collective reduction operand unavailable");
        var cohort = runtimeService.getCohortFor(operand.getSemantics().singular(), scope, true);
        transaction.linkCollectiveInput(cohort, consumer, null, Utils.Json.asString(reduction));
      } else
        for (var child : entry.getKey().getChildren()) {
          var producer = actuatorObservations.get(child);
          if (producer == null && child.getActuatorType() == Actuator.Type.REFERENCE)
            producer = child.getObservation();
          if (producer != null
              && producer.getObservable() != null
              && producer.getObservable().getSemantics().isCollective()
              && SemanticType.isEnumerableSubstantial(
                  producer.getObservable().getSemantics().getType())) {
            var cohort =
                runtimeService.getCohortFor(
                    producer.getObservable().getSemantics().singular(), scope, true);
            if (producer.getId() == Observation.QUERY_ID
                && producer.getMetadata().containsKey(
                    org.integratedmodelling.klab.api.knowledge.CollectiveSelectionView.DATA_KEY)) {
              var binding = SelectedQueryInput.capture(transaction, cohort, consumer, producer,
                  entry.getKey(), entry.getKey().getChildren().indexOf(child), scope);
              transaction.linkSelectedQueryInput(cohort, consumer, binding, scope);
            } else transaction.linkCollectiveInput(cohort, consumer, producer, null);
          }
        }
    }
    for (var entry : actuatorObservations.entrySet())
      if (!entry.getKey().getDependencyFamilies().isEmpty())
        entry
            .getValue()
            .getMetadata()
            .put(
                org.integratedmodelling.klab.api.services.runtime.DependencyFamily.METADATA_KEY,
                org.integratedmodelling.klab.utilities.Utils.Json.asString(
                    entry.getKey().getDependencyFamilies()));

    /*
    The links to be made depend on the reciprocal nature of the root and its dependents
     */
    boolean operationRoot =
        rootActuator != null
            && rootActuator.getActuatorType() == Actuator.Type.UPDATE
            && rootObservation == null;
    // Characterization can explicitly anchor an UPDATE to its real existing member. Preserve
    // that lifecycle; only an observation-free operation obtains ownership from the within scope.
    var ownershipObservation = operationRoot ? scope.getContextObservation() : rootObservation;
    if (ownershipObservation == null)
      throw new IllegalStateException("An UPDATE plan requires a real ownership context");
    var tablePlan = rootActuator == null ? null : rootActuator.getData().get(TableObservation.PLAN);
    var rootRole = tablePlan == null ? Observation.classifyRole(ownershipObservation) : Observation.Role.DEPENDENT;
    var qualityBearers = processQualityBearers();

    /* Add all missing and unresolved observations. The unresolved ones will be automatically added. */
    dependentObservations
        .values()
        .forEach(
            dependent -> {
              transaction.add(dependent);

              if (dependent.getId() > 0) {
                // only do this for new observations
                return;
              }

              // Autonomous dispatch recovers the observer through this resolution's activity.
              transaction.recordObservationCreation(dependent, scope.getObserver());

              var dependentRole = Observation.classifyRole(dependent);
              if (qualityBearers.containsKey(dependent)) {
                ((ObservationImpl) dependent).setSubstantialQuality(true);
                transaction.link(
                    qualityBearers.get(dependent), dependent, GraphModel.Relationship.HAS_CHILD);
                return;
              }

              if (rootRole == Observation.Role.DEPENDENT) {
                switch (dependentRole) {
                  case DEPENDENT -> {
                    transaction.link(
                        scope.getContextObservation(),
                        dependent,
                        GraphModel.Relationship.HAS_CHILD);
                    if (tablePlan == null) {
                      transaction.link(
                          dependent,
                          ownershipObservation,
                          GraphModel.Relationship.AFFECTS,
                          ProcessPlan.EDGE_ROLE,
                          ProcessPlan.PREREQUISITE);
                    }
                  }
                  case COLLECTIVE_SUBSTANTIAL -> {
                    var cohort =
                        runtimeService.getCohortFor(
                            dependent.getObservable().getSemantics().singular(), scope, true);
                    if (cohort != null) {
                      transaction.link(dependent, cohort, GraphModel.Relationship.CONTRIBUTED_TO);
                    } else {
                      throw new KlabInternalErrorException("cannot find cohort for " + dependent);
                    }
                  }
                  default ->
                      throw new KlabInternalErrorException(
                          "unexpected relationship between dependent and dependency observation");
                }
              } else if (rootRole == Observation.Role.INDIVIDUAL_SUBSTANTIAL
                  || rootRole == Observation.Role.RELATIONAL
                  || rootRole == Observation.Role.COLLECTIVE_SUBSTANTIAL) {

                if (rootRole == Observation.Role.RELATIONAL) {
                  // TODO! Add source and target nodes
                }

                switch (dependentRole) {
                  case COLLECTIVE_SUBSTANTIAL -> {
                    // link to the cohort as a contributor
                    var cohort =
                        runtimeService.getCohortFor(
                            dependent.getObservable().getSemantics().singular(), scope, true);
                    if (cohort != null) {
                      transaction.link(dependent, cohort, GraphModel.Relationship.CONTRIBUTED_TO);
                    } else {
                      throw new KlabInternalErrorException("cannot find cohort for " + dependent);
                    }
                  }
                  case INDIVIDUAL_SUBSTANTIAL, RELATIONAL -> {
                    if (dependentRole == Observation.Role.RELATIONAL) {
                      // TODO source and target
                    }

                    var contextObservation = scope.getContextObservation();
                    if (contextObservation != null
                        && contextObservation.getObservable().getSemantics().isCollective()) {
                      transaction.link(
                          scope.getContextObservation(),
                          dependent,
                          GraphModel.Relationship.HAS_CHILD);
                    } else {
                      // TODO - a single individual substantial outside its collective scope should
                      //  probably be added to a (possibly ad-hoc) collective upstream as discussed
                      // above.
                      transaction.link(
                          knowledgeGraph.scope(), dependent, GraphModel.Relationship.HAS_CHILD);
                    }
                  }
                  case DEPENDENT -> {
                    if (dependent.getObservable().is(SemanticType.QUALITY)
                        && dependent instanceof ObservationImpl obs) {
                      obs.setSubstantialQuality(true);
                    }

                    // AFFECTS and HAS_CHILD
                    transaction.link(
                        ownershipObservation, dependent, GraphModel.Relationship.HAS_CHILD);
                    transaction.link(
                        dependent,
                        ownershipObservation,
                        GraphModel.Relationship.AFFECTS,
                        ProcessPlan.EDGE_ROLE,
                        ProcessPlan.PREREQUISITE);
                  }
                  default ->
                      throw new KlabInternalErrorException(
                          "unexpected relationship between dependent and dependency observation");
                }
              }
            });

    // now add the root to a temporary map so that we can properly set up the links
    /*
     * Establish the computation rank for the scheduler
     */
    int current = -1;
    Set<Actuator> set = null;
    List<Pair<Integer, Set<Actuator>>> order = new ArrayList<>();
    for (var ac : computation) {
      if (ac.getSecond() != current) {
        if (set != null) {
          order.add(Pair.of(current, set));
        }
        set = new HashSet<>();
        current = ac.getSecond();
      }
      set.add(ac.getFirst());
    }
    if (set != null) {
      order.add(Pair.of(current, set));
    }

    for (int i = 1; i < order.size(); i++) {
      var cGroup = order.get(i);
      var pGroup = order.get(i - 1);
      for (var act : cGroup.getSecond()) {
        for (var prv : pGroup.getSecond()) {
          var edge = dependencyGraph.getEdge(prv, act);
          if (edge != null) {
            edge.order = pGroup.getFirst();
          }
        }
      }
    }

    boolean valuePlan = scope.isValueMemberRequest();
    var snapshots = new ArrayList<Runnable>();
    for (var actuator : dependencyGraph.vertexSet()) {
      if (inline != null && (actuator == rootActuator || actuator == inline)) {
        // Record the inner plan for provenance without replacing the caller's input
        // plan, executor, or durable scheduler snapshot.
        transaction.add(actuator);
        transaction.link(actuatorObservations.get(actuator), actuator,
            GraphModel.Relationship.CONTEXTUALIZED_BY, "embedded", true);
        continue;
      }
      if (actuator instanceof ActuatorImpl implementation
          && actuatorObservations.containsKey(actuator)) {
        var bound = actuatorObservations.get(actuator);
        if (!valuePlan && (actuator.getData().containsKey(
                org.integratedmodelling.klab.api.knowledge.DistributedQualityBinding.DATA_KEY)
            || bound.getObservable() != null && bound.getObservable().getValueExpression() != null
            || bound.getMetadata() != null && bound.getMetadata().containsKey(ValueOperatorPlan.PROTECTED))) valuePlan = true;
        if (bound.getId() == Observation.QUERY_ID && bound.getObservable().is(SemanticType.QUALITY))
          bound = org.integratedmodelling.klab.runtime.storage.StorageReads.source(bound, scope);
        implementation.setObservation(
            org.integratedmodelling.klab.runtime.storage.StorageReads.binding(
                bound, actuator.getObservation()));
      }
      if ((actuator.getExecutionRole() == Actuator.ExecutionRole.INITIALIZATION
              || actuator.getExecutionRole() == Actuator.ExecutionRole.EVENT)
          && (!actuator.getComputation().isEmpty()
              || collectiveReduction(actuator) != null
              || Boolean.TRUE.equals(actuator.getData().get(InstantiationPlanning.ACKNOWLEDGMENT))
              || !actuator.getChildren().isEmpty())
          && snapshotSupported(actuator)) {
        var observation = actuatorObservations.get(actuator);
        // INIT runs before durable IDs and portable snapshots exist. Dependency-only explainers
        // still need their exact compiled inputs, even though they have no executable operation.
        transaction.registerInputPlan(observation, actuator);
        var previous = observation.getMetadata().get(Scheduler.PLAN_METADATA_KEY);
        transaction.update(observation);
        transaction.afterRollback(
            () -> {
              if (previous == null) observation.getMetadata().remove(Scheduler.PLAN_METADATA_KEY);
              else observation.getMetadata().put(Scheduler.PLAN_METADATA_KEY, previous);
            });
        snapshots.add(
            () -> {
              bindSnapshotObservations(actuator, actuatorObservations);
              observation
                  .getMetadata()
                  .put(
                      Scheduler.PLAN_METADATA_KEY,
                      org.integratedmodelling.klab.utilities.Utils.Json.asString(
                          portableOccurrencePlan(actuator)));
            });
      }
      if (actuator.getData().containsKey(TableObservation.PLAN)
          || actuator.getData().containsKey(ValueOperatorPlan.DATA_KEY)
          || !actuator.getComputation().isEmpty()
          || collectiveReduction(actuator) != null
          || Boolean.TRUE.equals(actuator.getData().get(InstantiationPlanning.ACKNOWLEDGMENT))
          || actuator.getChildren().stream()
              .anyMatch(child -> child.getActuatorType() == Actuator.Type.UPDATE)) {
        transaction.add(actuator);
        if (actuator.getActuatorType() == Actuator.Type.UPDATE) continue;
        transaction.link(
            actuatorObservations.get(actuator),
            actuator,
            GraphModel.Relationship.CONTEXTUALIZED_BY,
            "geometry",
            actuator.getCoverage() == null
                ? ((ActuatorImpl) actuator).getResolvedGeometry()
                : actuator.getCoverage());
        if (operations.containsKey(actuator)) {
          transaction.resolveWith(actuatorObservations.get(actuator), operations.get(actuator));
          if (actuator.getExecutionRole() == Actuator.ExecutionRole.SAMPLED_RESOURCE
              && actuator.getComputation().stream().anyMatch(call -> mosaics.containsKey(descriptorKey(call)))) {
            var quality = actuatorObservations.get(actuator);
            var bearer = qualityBearers.get(quality);
            if (bearer == null && quality.getParentId() > 0)
              bearer = scope.getObservation(quality.getParentId());
            if (bearer == null) bearer = rootRole == Observation.Role.DEPENDENT
                ? scope.getContextObservation() : ownershipObservation;
            SampledResource.stageChange(transaction, scope, actuator, quality, bearer);
          }
        }
      }
    }

    if (tablePlan instanceof String json) {
      var plan = Utils.Json.parseObject(json, TableObservation.Plan.class);
      snapshots.add(bindTable(transaction, ownershipObservation, plan));
    }
    if (inline == null)
      transaction.link(transaction.getActivity(), rootActuator, GraphModel.Relationship.HAS_PLAN);
    else
      transaction.link(transaction.getActivity(), rootActuator, GraphModel.Relationship.HAS_PLAN,
          "embedded", true);
    transaction.link(knowledgeGraph.dataflow(), rootActuator, GraphModel.Relationship.HAS_CHILD);
    // Effect-only UPDATE roots have plans and real members, but no resolved result observation.
    if (!operationRoot && inline == null)
      transaction.link(
          transaction.getActivity(), ownershipObservation, GraphModel.Relationship.RESOLVED);

    /* Record and link actuators */
    for (var edge : dependencyGraph.edgeSet()) {
      var aSource = dependencyGraph.getEdgeSource(edge);
      var aTarget = dependencyGraph.getEdgeTarget(edge);
      var source = actuatorObservations.get(aSource);
      var target = actuatorObservations.get(aTarget);
      // A detached query view is an execution-time binding, never a graph asset. Positive-ID
      // references retain AFFECTS so that later events can still propagate from them.
      // Process inputs remain in HAS_CHILD and the portable named bindings. Reading a quality
      // does not mean the quality causally affects the process that changes it.
      if (source != null
          && source.getId() == Observation.QUERY_ID
          && source.getObservable().is(SemanticType.QUALITY))
        source = org.integratedmodelling.klab.runtime.storage.StorageReads.source(source, scope);
      if (source != null
          && target != null
          && (inline == null || aTarget != rootActuator && aTarget != inline)
          && (tablePlan == null || aTarget != rootActuator)
          && source.getId() != Observation.QUERY_ID
          && target.getId() != Observation.QUERY_ID
          && aSource.getDependencyFamilyBinding() == null
          && aTarget.getExecutionRole() != Actuator.ExecutionRole.PROCESS
          && aTarget.getExecutionRole() != Actuator.ExecutionRole.EVENT) {
        var processBindings = processPlan(aTarget);
        var binding = processBindings == null ? null : processBindings.binding(aSource.getName());
        // TODO the execution coverage should be recorded when the partial-storage policy is known.
        transaction.link(
            source,
            target,
            GraphModel.Relationship.AFFECTS,
            "position",
            edge.position,
            "port",
            edge.port,
            "rank",
            edge.order,
            ProcessPlan.EDGE_ROLE,
            ProcessPlan.PREREQUISITE,
            "readState",
            aTarget.getExecutionRole() == Actuator.ExecutionRole.PROCESS
                ? "PRIOR_COMMITTED"
                : "CURRENT",
            "semanticRelations",
            binding == null ? List.of() : binding.relations(),
            org.integratedmodelling.klab.api.data.StorageScan.Binding.PROPERTY,
            org.integratedmodelling.klab.utilities.Utils.Json.asString(
                storageBinding(aSource, source, edge.order)));
      }
      if (aSource.getActuatorType()!=Actuator.Type.REFERENCE)
        transaction.link(aTarget, aSource, GraphModel.Relationship.HAS_CHILD, "position", edge.position);
    }

    recordSelectionInputs(transaction);
    if (rootActuator != null)
      linkDependencyFamilies(rootActuator, transaction, new java.util.HashSet<>());
    else if (actuatorObservations.keySet().stream()
        .anyMatch(
            actuator ->
                actuator.getDependencyFamilyBinding() != null
                    || !actuator.getDependencyFamilies().isEmpty()))
      throw new IllegalStateException("Classifier families require an execution root");

    for (var actuator : actuatorObservations.keySet()) {
      var plan = processPlan(actuator);
      if (plan == null) continue;
      var bearer = processBearer(plan);
      var process = actuatorObservations.get(actuator);
      for (var child : actuator.getChildren()) {
        var binding = plan.binding(child.getName());
        if (binding == null || binding.effect() != ProcessPlan.Effect.AFFECTED) continue;
        var quality = actuatorObservations.get(child);
        // A committed process target has no executable producer in this graph. Its
        // reference must still carry the checked source into the scheduler snapshot.
        if (!valuePlan && child.getActuatorType() == Actuator.Type.REFERENCE
            && quality != null && quality.getMetadata().containsKey(ValueOperatorPlan.PROTECTED))
          ValueResultCache.bindAffectedReference(child, quality, scope);
        transaction.linkProcessInfluence(
            process, quality, plan.model(), binding.name(), binding.relations());
      }
      // Only already resolved, bearer-bound qualities become graph endpoints. Missing/created
      // endpoints remain semantic obligations in the portable plan until materialization.
      for (var relation : plan.descriptiveLinks()) {
        var sources =
            actuator.getChildren().stream()
                .filter(c -> plan.binding(c.getName()) != null)
                .map(actuatorObservations::get)
                .filter(java.util.Objects::nonNull)
                .filter(q -> matchesDescription(q, relation.source()))
                .toList();
        var targets =
            actuator.getChildren().stream()
                .filter(c -> plan.binding(c.getName()) != null)
                .map(actuatorObservations::get)
                .filter(java.util.Objects::nonNull)
                .filter(q -> matchesDescription(q, relation.target()))
                .toList();
        for (var source : sources)
          for (var target : targets) {
            if (!org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler
                .ConsequenceClosure.overlaps(source.getGeometry(), target.getGeometry())) continue;
            transaction.link(
                source,
                target,
                GraphModel.Relationship.AFFECTS,
                ProcessPlan.EDGE_ROLE,
                ProcessPlan.DESCRIPTIVE,
                "property",
                relation.kind().property(),
                "semanticRelation",
                relation.kind().name(),
                "provenance",
                relation.provenance(),
                "declaredSource",
                relation.source().getUrn(),
                "declaredTarget",
                relation.target().getUrn(),
                "model",
                plan.model(),
                "bearerId",
                bearer);
          }
      }
      // Replace the provisional bearer ID only after the root transaction assigns durable IDs.
      var originalPlan = actuator.getData().get(ProcessPlan.DATA_KEY);
      transaction.afterRollback(() -> actuator.getData().put(ProcessPlan.DATA_KEY, originalPlan));
      transaction.beforeCommit(
          () ->
              actuator
                  .getData()
                  .put(
                      ProcessPlan.DATA_KEY,
                      org.integratedmodelling.klab.utilities.Utils.Json.asString(
                          new ProcessPlan(
                              plan.version(),
                              bearer.getId(),
                              plan.model(),
                              plan.bindings(),
                              plan.obligations(),
                              plan.descriptiveLinks()))));
      transaction.update(actuator);
    }

    // Process bearer rewrites must precede snapshots of any enclosing computation closure.
    if (valuePlan) ValueResultCache.bind(actuatorObservations, scope, transaction);
    snapshots.forEach(transaction::beforeCommit);

    return true;
  }

  /** Persist the actual virtual ports consumed by a model, without inventing observation assets. */
  /** A referenced input may have no computation edge. Bind every declared terminal port once. */
  private Runnable bindTable(DigitalTwinImpl.TransactionImpl transaction, Observation table,
      TableObservation.Plan plan) {
    var bindings = new HashMap<String, Observation>();
    for (var child : rootActuator.getChildren()) {
      var source = actuatorObservations.get(child);
      if (source == null) source = child.getObservation();
      if (source == null) throw new IllegalStateException("Unbound table port " + child.getName());
      var witnesses = source.getId() == Observation.QUERY_ID
              && source.getObservable().getSemantics().isCollective()
          ? tableCohortWitnesses(source) : List.of(
              source.getId() == Observation.QUERY_ID ? StorageReads.source(source, scope) : source);
      source = witnesses.getFirst();
      if (bindings.putIfAbsent(child.getName(), source) != null)
        throw new IllegalStateException("Ambiguous table port " + child.getName());
      var edge = dependencyGraph.getEdge(child, rootActuator);
      int rank = edge == null ? 0 : edge.order;
      for (var witness : witnesses)
        transaction.link(witness, table, GraphModel.Relationship.AFFECTS,
            "rank", rank, ProcessPlan.EDGE_ROLE, ProcessPlan.PREREQUISITE, "readState", "CURRENT",
            StorageScan.Binding.PROPERTY, Utils.Json.asString(storageBinding(child, witness, rank)));
    }
    if (!bindings.keySet().equals(new HashSet<>(plan.ports())))
      throw new IllegalStateException("Table dataflow does not bind its declared model ports");
    boolean objects = bindings.values().stream().anyMatch(source -> source.getObservable().getSemantics().isCollective());
    Long observer = objects ? (scope.getObserver() == null ? 0L : scope.getObserver().getId()) : null;
    transaction.update(table);
    return () -> table.getMetadata().put(TableObservation.BINDING, Utils.Json.asString(
        new TableObservation.Binding(plan, rootActuator.getId(),
            plan.ports().stream().map(name -> bindings.get(name).getId()).toList(), observer)));
  }

  private List<Observation> tableCohortWitnesses(Observation reference) {
    if (reference.getMetadata().get(org.integratedmodelling.klab.api.knowledge.CollectiveSelectionView.DATA_KEY) != null)
      throw new IllegalArgumentException("Object tables require a native collective discovery");
    var ids = reference.getMetadata().get(Metadata.IM_QUERY_SOURCE_IDS);
    if (!(ids instanceof List<?> list) || list.isEmpty())
      throw new IllegalStateException("Object table discovery has no committed producer evidence");
    return list.stream().map(id -> {
      if (!(id instanceof Number number) || number.longValue() <= 0)
        throw new IllegalStateException("Object table producer evidence is not durable");
      var witness = scope.getObservation(number.longValue());
      if (witness == null || witness.isEmpty())
        throw new IllegalStateException("Object table producer evidence is unavailable");
      return witness;
    }).toList();
  }

  private void recordSelectionInputs(DigitalTwinImpl.TransactionImpl transaction) {
    for (var entry : actuatorObservations.entrySet()) {
      var consumer = entry.getValue();
      if (consumer == null
          || consumer.getId() == Observation.QUERY_ID
          || entry.getKey().getActuatorType() == Actuator.Type.REFERENCE) continue;
      var inputs = new java.util.TreeMap<String, Observation>();
      for (var child : entry.getKey().getChildren()) {
        var source = actuatorObservations.get(child);
        if (source == null
            || source.getId() != Observation.QUERY_ID
            || source
                    .getMetadata()
                    .get(
                        org.integratedmodelling.klab.api.knowledge.CollectiveSelectionView.DATA_KEY)
                == null) continue;
        if (child.getName() == null || inputs.putIfAbsent(child.getName(), source) != null)
          throw new IllegalStateException(
              "Selection input requires one unambiguous model-local alias");
      }
      if (inputs.isEmpty()) continue;
      var key = org.integratedmodelling.klab.api.knowledge.CollectiveSelectionView.INPUTS_KEY;
      var previous = consumer.getMetadata().get(key);
      Runnable capture =
          () -> {
            var receipts = new java.util.TreeMap<String, String>();
            inputs.forEach(
                (alias, source) ->
                    receipts.put(
                        alias,
                        source
                            .getMetadata()
                            .get(
                                org.integratedmodelling.klab.api.knowledge.CollectiveSelectionView
                                    .DATA_KEY)
                            .toString()));
            // Native observation metadata stores POD values. A nested map would be discarded.
            consumer
                .getMetadata()
                .put(key, org.integratedmodelling.klab.utilities.Utils.Json.asString(receipts));
          };
      capture.run();
      transaction.update(consumer);
      transaction.beforeCommit(capture);
      transaction.afterRollback(
          () -> {
            if (previous == null) consumer.getMetadata().remove(key);
            else consumer.getMetadata().put(key, previous);
          });
    }
  }

  private boolean matchesDescription(
      Observation quality, org.integratedmodelling.klab.api.knowledge.Concept endpoint) {
    if (quality.getObservable().getSemantics().equals(endpoint)) return true;
    var reasoner = scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);
    return reasoner != null && reasoner.is(quality.getObservable(), endpoint);
  }

  /**
   * References are not dependency-graph vertices; refresh the entire closure after ID assignment.
   */
  static void bindSnapshotObservations(Actuator actuator, Map<Actuator, Observation> observations) {
    var bound = observations.get(actuator);
    if (bound != null && actuator instanceof ActuatorImpl implementation) {
      implementation.setObservation(
          org.integratedmodelling.klab.runtime.storage.StorageReads.binding(
              bound, actuator.getObservation()));
    }
    for (var child : actuator.getChildren()) bindSnapshotObservations(child, observations);
  }

  private boolean snapshotSupported(Actuator actuator) {
    return actuator.getActuatorType() != Actuator.Type.UPDATE
        && actuatorObservations.get(actuator) != null
        && actuatorObservations.get(actuator).getId() != Observation.QUERY_ID
        && actuator.getChildren().stream().allMatch(this::snapshotSupported);
  }

  /** One operation per observation. Successful execution will update the observation in the DT. */
  class ExecutorImpl implements DigitalTwin.Executor {

    @Override
    public Actuator getActuator() {
      return actuator;
    }

    private final Observation observation;
    private final Actuator actuator;
    private MemberClassifierExecutor classifier;
    private MemberCharacterizerExecutor characterizer;
    private final Map<String, Boolean> updateResults = new HashMap<>();
    private org.integratedmodelling.klab.api.documentation.FlowChart planChart;
    protected List<ContextualExecutor> executors = new ArrayList<>();
    private final Map<
            ContextualExecutor,
            List<org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint>>
        executorConstraints = new java.util.IdentityHashMap<>();
    private final Map<ContextualExecutor, Integer> executorIndices = new java.util.IdentityHashMap<>();
    private final boolean operational;
    private final List<ServiceCall> serviceCalls = new ArrayList<>();
    private record ProcessAction(ServiceCall call, RuntimeService.CoreFunctor kind, ProcedureExecutor procedure) {}
    private final List<ProcessAction> processActions = new ArrayList<>();
    private final Set<String> javaCreatedOutputs = new LinkedHashSet<>();
    private final InitializationOutputs initializationOutputs;

    private record ProcessOutputs(
        Map<String, Observation> references, Map<String, Observation> created) {}
    private Map<String, Observation> localReferences = new HashMap<>();

    public ExecutorImpl(Actuator actuator) {
      this.actuator = actuator;
      var initialization = actuator.getData().get(InitializationOutputs.DATA_KEY);
      this.initializationOutputs = initialization == null ? null
          : Utils.Json.parseObject(initialization.toString(), InitializationOutputs.class);
      this.observation = actuator.getObservation();
      if (observation != null) defineLocalNames(actuator, this.localReferences);
      this.operational = compile(actuator);
    }

    private synchronized org.integratedmodelling.klab.api.documentation.FlowChart planChart() {
      if (planChart == null) {
        var adapter =
            new org.integratedmodelling.klab.api.documentation.DataflowFlowChartAdapter(actuator);
        planChart = sourceDataflow == null
            ? adapter.adapt(rootActuator == null ? actuator : rootActuator)
            : adapter.adapt(sourceDataflow);
      }
      return planChart;
    }

    private boolean compile(Actuator actuator) {
      if (initializationOutputs != null) {
        var snapshot = producingSnapshot(actuator, initializationOutputs.model());
        if (actuator.getExecutionRole() != Actuator.ExecutionRole.INITIALIZATION
            || actuator.getComputation().size() != 1 || snapshot == null
            || observation == null || !observation.getObservable().is(SemanticType.QUALITY)
            || initializationOutputs.ports().keySet().stream().anyMatch(localReferences::containsKey)
            || !ModelValidationGate.declaresInitializationOutputs(snapshot, observation.getObservable(),
                initializationOutputs.ports().values()))
          throw new IllegalArgumentException("Secondary outputs differ from the admitted model");
      }
      var values = valuePlan(actuator);
      if (values != null) {
        executors.add(new ValueOperatorExecutor(
            values, observation, scope, localReferences, runtimeService.shardExecution(), runtimeService));
        return true;
      }
      var reduction = collectiveReduction(actuator);
      if (reduction != null) {
        var executor = new CollectiveReductionExecutor(runtimeService, actuator, reduction);
        if (!executor.validate()) return false;
        executors.add(executor);
        return true;
      }
      if (actuator.getActuatorType() == Actuator.Type.UPDATE) {
        if (actuator.getContextualization() == Contextualization.CHARACTERIZATION)
          characterizer = MemberCharacterizerExecutor.compile(actuator, componentRegistry, scope);
        else classifier = compileMemberClassifier(actuator);
        serviceCalls.addAll(actuator.getComputation());
        return true;
      }

      this.serviceCalls.addAll(actuator.getComputation());

      // TODO compile info for provenance from actuator

      ScalarComputation.Builder scalarBuilder = null;

      /*
       * Now actually compile each computation, adapting the sharding strategy to whatever the
       * specific computation requires.
       *
       * <p>The calls refer to one shard at a time. Ingestion in the DT, when needed, happens AFTER
       * all shards have computed. If there are multiple shards, we must keep the executor functions
       * and wrap them into another one that runs the shard executors in parallel.
       */
      int computationIndex = 0;
      var processBindings = processPlan(actuator);
      Boolean inlineProcedures = null;
      for (var call : actuator.getComputation()) {
        var lexicalConstraints =
            actuator.getComputationConstraints().getOrDefault(computationIndex++, List.of());
        // A scheduled restore skips competing resource writers, never the selected writer's
        // scalar actions. They must be recompiled and reauthorized under this transaction.
        if (restoringResource >= 0 && actuator == rootActuator && computationIndex - 1 != restoringResource
            && RuntimeService.CoreFunctor.classify(call) == RuntimeService.CoreFunctor.URN_RESOLVER)
          continue;
        int firstExecutor = executors.size();

        var preset = RuntimeService.CoreFunctor.classify(call);
        if (preset == RuntimeService.CoreFunctor.RATE_INTEGRATOR
            && (processBindings == null || actuator.getExecutionRole() != Actuator.ExecutionRole.PROCESS))
          throw new IllegalArgumentException("integrate requires a bound process quality and a time step");
        if (preset == RuntimeService.CoreFunctor.PROCEDURE && processBindings != null) {
          if (inlineProcedures == null)
            inlineProcedures = actuator.getComputation().stream().allMatch(step ->
                switch (RuntimeService.CoreFunctor.classify(step)) {
                  case PROCEDURE, RATE_INTEGRATOR, EXPRESSION_RESOLVER, CONSTANT_RESOLVER -> true;
                  case null, default -> false;
                });
          if (inlineProcedures) {
            processActions.add(new ProcessAction(call, preset, new ProcedureExecutor(
                call.getParameters().get("expression", ExpressionCode.class), scope, localReferences)));
            continue;
          }
        }
        if (processBindings != null
            && (preset == RuntimeService.CoreFunctor.EXPRESSION_RESOLVER
                || preset == RuntimeService.CoreFunctor.CONSTANT_RESOLVER
                || preset == RuntimeService.CoreFunctor.RATE_INTEGRATOR)) {
          var target = call.getParameters().get("_targetId", String.class);
          var binding = target == null ? null : processBindings.binding(target);
          if (binding == null || !binding.assigned())
            throw new IllegalArgumentException("Invalid process assignment target: " + target);
          if (preset == RuntimeService.CoreFunctor.RATE_INTEGRATOR
              && !binding.observable().is(SemanticType.QUANTIFIABLE))
            throw new IllegalArgumentException("integrate requires a numeric quality: " + target);
          var boundary = call.getParameters().get("_eventBoundary", String.class);
          if (boundary != null
              && (actuator.getExecutionRole() != Actuator.ExecutionRole.EVENT
                  || !(boundary.equalsIgnoreCase("START") || boundary.equalsIgnoreCase("END"))))
            throw new IllegalArgumentException(
                "Event assignments accept START or END boundaries only");
          if (processActions.stream().map(ProcessAction::call)
              .anyMatch(
                  previous ->
                      target.equals(previous.getParameters().get("_targetId"))
                          && (boundary == null
                              || previous.getParameters().get("_eventBoundary") == null
                              || boundary.equalsIgnoreCase(
                                  previous.getParameters().get("_eventBoundary", String.class)))))
            throw new IllegalArgumentException("Duplicate process assignment for " + target);
          processActions.add(new ProcessAction(call, preset, null));
          continue;
        }

        var callInfo = getCallInfo(call, observation);
        var version = preset == null ? implementationVersions.get(call.getUrn()) : Version.CURRENT;
        if (version != null)
          actuator.getData().put("replayVersion." + (computationIndex - 1), version);
        Expression expression = null;
        LookupTable lookupTable = null;

        // TODO the entire flow here is a bit backwards. Should be revised
        if (callInfo == null
            && preset != RuntimeService.CoreFunctor.PROCEDURE
            && preset != RuntimeService.CoreFunctor.EXPRESSION_RESOLVER
            && preset != RuntimeService.CoreFunctor.LUT_RESOLVER
            && preset != RuntimeService.CoreFunctor.CONSTANT_RESOLVER) {
          scope.error("Cannot compile executor for " + actuator);
          // FIXME this doesn't get to the clients. Should add notifications to the (empty) dataflow
          //  instead.
          observation
              .getNotifications()
              .add(Notification.error("Cannot compile executor for " + actuator));
          return false;
        }

        if (preset != null) {
          switch (preset) {
            case PROCEDURE -> {
              if (scalarBuilder != null) {
                if (!getScalarOperator(scalarBuilder, localReferences)) return false;
                scalarBuilder = null;
              }
              executors.add(new ProcedureExecutor(
                  call.getParameters().get("expression", ExpressionCode.class), scope, localReferences));
            }
            case URN_RESOLVER, ADAPTER_RESOLVER -> {
              if (scalarBuilder != null) {
                if (!getScalarOperator(scalarBuilder, localReferences)) {
                  return false;
                }
                scalarBuilder = null;
              }
              var mosaic = mosaics.isEmpty() ? null : mosaics.get(descriptorKey(call));
              var temporalPlan = ResourceExecution.read(actuator, computationIndex - 1);
              if (mosaic != null) {
                if (!SampledResource.directQuality(actuator))
                  throw new IllegalArgumentException("A mosaic requires one quality and scalar value actions");
                mosaic.requireCoverage(observation.getGeometry());
                mosaic.bindIndex(actuator.getData(), computationIndex - 1);
                SampledResource.configure(actuator, temporalPlan != null || mosaic.temporal());
              } else if (temporalPlan != null) {
                SampledResource.configure(actuator, true);
              } else if (preset == RuntimeService.CoreFunctor.URN_RESOLVER) {
                SampledResource.configure(actuator, callInfo.resource());
              }
              ContextualExecutor executor;
              var shards = runtimeService.shardExecution();
              if (mosaic != null) {
                executor = new MosaicExecutor(callInfo, observation, localReferences, scope, shards, mosaic);
              } else if (callInfo.embeddedAdapter() != null) {
                Map<String, String> outputBindings = Map.of();
                if (DataflowAdapter.NAME.equals(callInfo.embeddedAdapter().getName())
                    && actuator.getData().get(Actuator.PRODUCING_MODELS_KEY) instanceof List<?> models
                    && !models.isEmpty()) {
                  if (models.size() != 1 || !(models.getFirst() instanceof String producer))
                    throw new IllegalArgumentException("Ambiguous dataflow resource producer");
                  if (!producer.isBlank())
                    outputBindings = DataflowAdapter.outputBindings(producingSnapshot(actuator, producer));
                }
                executor = new LocalAdapterExecutor(
                    callInfo, observation, localReferences, scope, shards, outputBindings);
              } else {
                executor = new RemoteAdapterExecutor(callInfo, observation, localReferences, scope, shards);
              }
              if (temporalPlan != null) {
                if (temporalPlan.invocation() != null && temporalPlan.declaration().dynamic()
                    && (callInfo.embeddedAdapter() != null
                        ? !callInfo.embeddedAdapter().hasContextualizer()
                        : callInfo.adapterDescriptor() == null || !callInfo.adapterDescriptor().isTemporalAvailability()))
                  throw new IllegalStateException("Selected adapter no longer supports temporal availability");
                ((AbstractExecutor) executor).resourceExecution =
                    new ResourceExecution(temporalPlan, observation.getGeometry(), callInfo.resource(),
                        actuator.getExecutionRole() == Actuator.ExecutionRole.SAMPLED_RESOURCE);
              }
              if (!executor.validate()) {
                var cause = executor.getCause();
                if (cause != null) {
                  observation.getNotifications().add(Notification.error(cause.getMessage(), cause));
                  scope.error(cause);
                } else {
                  observation
                      .getNotifications()
                      .add(Notification.error("Unknown error in adapter executor"));
                  scope.error("Unknown error in adapter executor");
                }
                return false;
              }
              executors.add(executor);
              if (mosaic == null)
                OpenEOActuatorGraph.capture(actuator, computationIndex - 1, callInfo.resource());
            }
            case EXPRESSION_RESOLVER, LUT_RESOLVER, CONSTANT_RESOLVER -> {
              if (scalarBuilder == null)
                scalarBuilder = runtimeService.getComputationBuilder(observation, scope, actuator, localReferences);
              if (!scalarBuilder.add(call) && executors.size() == 1
                  && executors.getFirst() instanceof MosaicExecutor) return false;
            }
          }
        } else {
          // TODO handle scalar geometry contextualizers! Must add to builder if not preset but
          //  geometry is scalar!!!
          if (scalarBuilder != null) {
            if (!getScalarOperator(scalarBuilder, localReferences)) {
              return false;
            }
            scalarBuilder = null;
          }
          var executor = new ContextualizerExecutor(
              componentRegistry, callInfo, observation, localReferences, call, scope,
              runtimeService.shardExecution(), processBindings, initializationOutputs,
              optionalInputs(actuator, computationIndex - 1));
          executors.add(executor);
          if (processBindings != null
              && (actuator.getExecutionRole() == Actuator.ExecutionRole.PROCESS
                  || actuator.getExecutionRole() == Actuator.ExecutionRole.EVENT)) {
            for (var name : executor.temporalOutputPorts()) {
              var binding = processBindings.binding(name);
              if (binding != null && binding.effect() == ProcessPlan.Effect.CREATED)
                javaCreatedOutputs.add(name);
            }
          }
        }
        // Scalar batches do not instantiate members; bind each non-scalar producing executor.
        for (int i = firstExecutor; i < executors.size(); i++) {
          executorConstraints.put(executors.get(i), lexicalConstraints);
          executorIndices.put(executors.get(i), computationIndex - 1);
        }
      }

      if (initializationOutputs != null
          && !(executors.size() == 1 && executors.getFirst() instanceof ContextualizerExecutor))
        throw new IllegalArgumentException("Secondary initialization needs one local Java method");

      if (scalarBuilder != null) {
        if (!getScalarOperator(scalarBuilder, localReferences)) {
          return false;
        }
      }

      if (!processActions.isEmpty() && processActions.size() != actuator.getComputation().size())
        throw new UnsupportedOperationException(
            "Mixed inline and Java process chains require explicit transactional output composition");

      return true;
    }

    private Set<String> optionalInputs(Actuator actuator, int index) {
      var encoded = actuator.getData().get(Actuator.OPTIONAL_INPUTS_KEY + index);
      if (encoded == null) return null;
      if (!(encoded instanceof List<?> names)
          || names.stream().anyMatch(name -> !(name instanceof String)))
        throw new IllegalArgumentException("Malformed optional contextualizer inputs");
      return names.stream().map(String.class::cast).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private void defineLocalNames(Actuator actuator, Map<String, Observation> localReferences) {
      localReferences.put(Dataflow.SELF_ID, observation);
      // only scan the direct dependents, references or not.
      for (var child : actuator.getChildren()) {
        if (child.getActuatorType() == Actuator.Type.UPDATE) continue;
        var childObservation = actuatorObservations.get(child);
        if (childObservation == null) {
          throw new KlabInternalErrorException(
              "Missing dependent observation for " + child.getObservation().getObservable());
        }
        localReferences.put(
            child.getName(),
            org.integratedmodelling.klab.runtime.storage.StorageReads.binding(
                childObservation, child.getObservation()));
      }
    }

    private boolean getScalarOperator(
        ScalarComputation.Builder scalarBuilder, Map<String, Observation> knownObservations) {
      // The final storage can be keyed. Keep numeric codes local to the source shard and
      // run the whole value pipeline before committing one output per cell.
      if (executors.size() == 1 && executors.getFirst() instanceof MosaicExecutor mosaic) {
        mosaic.transform(scalarBuilder.build());
        return true;
      }
      var executor =
          new ScalarOperationExecutor(
              scalarBuilder,
              observation,
              knownObservations,
              scope,
              runtimeService.shardExecution());
      if (!executor.validate()) {
        var cause = executor.getCause();
        if (cause != null) {
          scope.error(cause);
        }
        return false;
      }
      executors.add(executor);
      return true;
    }

    @Override
    public List<ServiceCall> serialized() {
      return serviceCalls;
    }

    @Override
    public ContextScope executionScope(ContextScope requested) {
      var bindings = processPlan(actuator);
      var bearer =
          bindings == null ? processQualityBearers().get(observation) : processBearer(bindings);
      if (bearer == null
          && observation != null
          && observation.getObservable().is(SemanticType.QUALITY)
          && observation.getParentId() > 0)
        bearer = requested.getObservation(observation.getParentId());
      if (bearer == null) return requested;
      return requested.getContextObservation() == bearer ? requested : requested.within(bearer);
    }

    @Override
    public boolean run(Geometry geometry, Scheduler.Event event, ContextScope scope) {

      var contextScope = (ServiceContextScope) scope;
      diagnoseConfigurationStep(
          "operation-entry", actuator, observation, event, contextScope, null, null);
      if (actuator == rootActuator) scientificCompletion = null;
      if (scope.isInterrupted()) return false;
      try {
        validateProducingModel(actuator, scope);
        for (var child : actuator.getChildren()) {
          var input = child.getObservation();
          if (child.getActuatorType() == Actuator.Type.REFERENCE && input != null
              && input.getId() == Observation.QUERY_ID
              && input.getMetadata().containsKey(
                  org.integratedmodelling.klab.api.knowledge.CollectiveSelectionView.DATA_KEY))
            SelectedQueryInput.requireCurrent(runtimeService, input, contextScope);
        }
      } catch (IllegalStateException invalid) {
        scope.error(invalid.getMessage());
        return false;
      }
      if (collectiveReduction(actuator) != null) {
        try {
          var reduction = collectiveReduction(actuator);
          if (event
              instanceof
              org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler
                      .MembershipInputChange
                  membership) {
            membership.requireInvocation(
                contextScope, observation, actuator.getRequestedSupport(), geometry);
            membership.requireReduction(contextScope, observation, reduction);
          } else reduction.require(scope, actuator.getOperationObservable(), geometry);
          validateBoundContexts(actuator, scope);
          for (var child : actuator.getChildren()) {
            var input = actuatorObservations.get(child);
            if (input == null
                || !digitalTwin
                    .getScheduler()
                    .executeDependency(input, input.getGeometry(), event, contextScope))
              return false;
          }
        } catch (IllegalStateException failure) {
          org.integratedmodelling.klab.runtime.computation.ScalarComputationGroovy.diagnoseFailure(
              failure, observation, event, contextScope);
          scope.error(failure.getMessage());
          return false;
        }
      }
      if (actuator.getContextBinding() != null) {
        try {
          validateBoundContexts(actuator, scope);
          if (geometry == null
              || !java.util.Objects.equals(
                  actuator.getContextBinding().contextSupport(),
                  Geometry.forTransport(geometry).encode()))
            throw new IllegalStateException(
                "Bound child invocation requires the full native support");
        } catch (IllegalStateException invalidBinding) {
          scope.error(invalidBinding.getMessage());
          return false;
        }
      }
      if (actuator.getExecutionRole() != Actuator.ExecutionRole.INITIALIZATION
          && actuator.getExecutionRole() != Actuator.ExecutionRole.SAMPLED_RESOURCE) {
        contextScope = (ServiceContextScope) executionScope(contextScope);
        if (event.getType() == Scheduler.Event.Type.INITIALIZATION) {
          // A process has no INIT value. Its input qualities still require their ordinary INIT.
          for (var child : actuator.getChildren()) {
            var input = actuatorObservations.get(child);
            if (input != null
                && !digitalTwin
                    .getScheduler()
                    .executeDependency(input, input.getGeometry(), event, contextScope))
              return false;
          }
          return actuator.getExecutionRole() != Actuator.ExecutionRole.PROCESS
              || recordProcessExistence(contextScope);
        }
        var bindings = processPlan(actuator);
        if (bindings == null
            && actuator.getComputation().stream()
                .anyMatch(
                    call ->
                        call.getUrn().equals("klab.core.expression.resolver")
                            || call.getUrn().equals("klab.core.constant.resolver")))
          throw new UnsupportedOperationException(
              "Inline process assignments require resolved named quality bindings");
        if (!processActions.isEmpty()) {
          if (!runProcessActions(event, contextScope, bindings)) return false;
          if (executors.isEmpty()) return true;
        }
        if (actuator.getExecutionRole() == Actuator.ExecutionRole.EVENT && executors.isEmpty())
          return true;
        if (executors.isEmpty())
          throw new UnsupportedOperationException("No executable temporal contextualizer");
      }
      if (characterizer != null) return runCharacterization(geometry, event, contextScope);
      if (classifier != null) return runClassification(geometry, event, contextScope);
      // Resolve typed native collections before opening the parent's output storage or invoking its
      // mapper.
      if (!actuator.getMemberQualityInputs().isEmpty()) {
        final Map<
                String,
                org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection>
            inputs;
        try {
          inputs = resolveMemberInputs(actuator, observation, contextScope, event);
        } catch (IllegalStateException invalidInput) {
          contextScope.error(invalidInput);
          return false;
        }
        for (var executor : executors) {
          if (!(executor instanceof ContextualizerExecutor contextualizer))
            throw new IllegalStateException(
                "Native collections require a registered typed contextualizer");
          contextualizer.bindMemberQualityInputs(inputs);
        }
      }
      // Operation prerequisites have no observation and therefore no AFFECTS/scheduler entry.
      for (var child : actuator.getChildren()) {
        if (child.getActuatorType() == Actuator.Type.UPDATE
            && !operations.get(child).run(geometry, event, contextScope)) return false;
      }

      for (var child : actuator.getChildren()) {
        if (child.getActuatorType() == Actuator.Type.REFERENCE
            && Boolean.TRUE.equals(child.getData().get(Actuator.COMPLETE_COHORT_REFERENCE))) {
          try {
            var view =
                runtimeService.completedCohortReference(child.getObservation(), contextScope);
            var operationUrn = child.getData().get(Actuator.COMPLETE_COHORT_OPERATION);
            var matching =
                actuator.getChildren().stream()
                    .filter(
                        a ->
                            a.getActuatorType() == Actuator.Type.UPDATE
                                && a.getContextualization() == Contextualization.CLASSIFICATION
                                && a.getOperationObservable() != null
                                && Objects.equals(
                                    operationUrn, a.getOperationObservable().getUrn()))
                    .toList();
            if (matching.size() != 1)
              throw new IllegalStateException(
                  "Completed cohort requires its classification prerequisite");
            // Certify the refreshed set, including members arriving after the classifier's
            // snapshot.
            // This check cannot invoke a generator and its read guards survive until root commit.
            var prerequisite = matching.getFirst();
            var nativeDomain =
                contextScope
                    .getService(org.integratedmodelling.klab.api.services.Reasoner.class)
                    .directInherent(prerequisite.getOperationObservable());
            if (nativeDomain == null
                || !Objects.equals(
                    nativeDomain.getUrn(), view.getObservable().getSemantics().getUrn()))
              throw new IllegalStateException(
                  "Completed cohort does not match classification member domain");
            var check = new ActuatorImpl();
            check.setActuatorType(Actuator.Type.UPDATE);
            check.setEffect(Actuator.Effect.SEMANTIC_UPDATE);
            check.setContextualization(Contextualization.CLASSIFICATION);
            check.setOperationObservable(prerequisite.getOperationObservable());
            check.setTargetBindings(prerequisite.getTargetBindings());
            check.getData().put(Actuator.CLASSIFICATION_CHECK_ONLY, true);
            var members =
                runtimeService.classificationMembersForCheck(
                    view, view.getGeometry(), contextScope);
            var completed = new HashMap<String, List<Observation>>();
            for (var source : check.getTargetBindings().getFirst().getSources())
              completed.put(source, members);
            MemberClassifierExecutor.compile(check, null, contextScope)
                .executeDetailed(completed, view.getGeometry(), event, contextScope);
            localReferences.put(child.getName(), view);
          } catch (IllegalStateException incomplete) {
            contextScope.error(incomplete);
            return false;
          }
        }
      }

      if (observation.getObservable().is(SemanticType.QUALITY)) {
        if (event.getType() != Scheduler.Event.Type.INITIALIZATION
            && (contextScope.getCurrentTransaction() == null
                || contextScope.getCurrentTransaction().getTemporalWrites() == null))
          throw new UnsupportedOperationException(
              "Temporal quality execution requires a transaction-owned write set");
        createStorage();
      }

      var contextualization =
          createContextualizationActivity(
              planChart(), observation, contextScope.getActivity(), geometry);
      org.integratedmodelling.common.runtime.ObserverProvenance.recordSelection(
          contextualization, contextScope.getObserver());
      if (observation.getObservable().getSemantics().isCollective())
        RuntimeService.recordCollectiveSemanticRevision(contextualization, contextScope);
      var executionScope = contextScope.executing(contextualization, observation);
      if (contextScope.getObserver() != null)
        executionScope
            .getCurrentTransaction()
            .link(
                contextualization,
                contextScope.getObserver(),
                GraphModel.Relationship.HAS_OBSERVER);
      var contextualizationScope =
          new ContextualizationScopeImpl(observation, event, geometry, executionScope);
      if (initializationOutputs != null) {
        try {
          if (event.getType() != Scheduler.Event.Type.INITIALIZATION)
            throw new IllegalStateException("This multi-output model requires initialization");
          contextualizationScope.bindInitializationOutputs(
              prepareInitializationOutputs(executionScope), localReferences);
        } catch (RuntimeException failure) {
          executionScope.fail(failure);
          observation.getNotifications().add(Notification.error(failure.getMessage(), failure));
          return false;
        }
      }

      ProcessOutputs javaOutputs = null;
      if (!javaCreatedOutputs.isEmpty()) {
        javaOutputs = prepareProcessOutputs(executionScope, processPlan(actuator), javaCreatedOutputs);
        contextualizationScope.bindTemporalReferences(javaOutputs.references());
      }

      // Freeze consumed query views before this invocation can add cohort members or change
      // their meanings. Recheck the actual compiled engines and input identities afterwards.
      var consumedInputs = semanticInputs(actuator, executionScope, event);
      var preparedEvidence =
          SemanticExecutionEvidence.prepare(
              actuator, List.of(), consumedInputs.isPresent(), executionScope);
      preparedEvidence.inputs(observation, consumedInputs.orElse(List.of()), executionScope);

      var cessationProducerState =
          scientificProducerState(actuator, executionIdentity(executionScope));
      Throwable failure = null;
      boolean ret = true;
      var usage = UsageCollector.current(executionScope);
      boolean directResource = SampledResource.planned(actuator) && SampledResource.directQuality(actuator);
      if (directResource) {
        long writers = executors.stream().filter(e -> e instanceof AbstractExecutor a
            && a.resourceExecution != null && a.resourceExecution.selected(event) != null).count();
        if (writers != 1) throw new IllegalStateException("Expected one resource writer for this time step");
      }
      for (var executor : executors) {
        if (executor instanceof AbstractExecutor a && a.resourceExecution != null
            && a.resourceExecution.selected(event) == null) {
          if (directResource) continue;
          throw new IllegalStateException("Required resource does not cover this computation interval");
        }
        int firstOutcome = contextualizationScope.getOutcomes().size();
        if (usage != null)
          contextualizationScope.usage = usage.begin(actuator,executor.getClass().getSimpleName(),geometry,event);
        diagnoseConfigurationStep(
            "before-engine", actuator, observation, event, executionScope, executor, null);
        boolean completed;
        try {
          completed = executor.execute(event, executionScope, contextualizationScope);
        } catch (RuntimeException | Error error) {
          diagnoseConfigurationStep(
              "engine-throw", actuator, observation, event, executionScope, executor, error);
          org.integratedmodelling.klab.runtime.computation.ScalarComputationGroovy.diagnoseFailure(
              error, observation, event, executionScope);
          throw error;
        }
        diagnoseConfigurationStep(
            completed ? "engine-success" : "engine-false",
            actuator,
            observation,
            event,
            executionScope,
            executor,
            executor.getCause());
        if (!completed) {
          ret = false;
          failure = executor.getCause();
          org.integratedmodelling.klab.runtime.computation.ScalarComputationGroovy.diagnoseFailure(
              failure, observation, event, executionScope);
          break;
        }
        if (usage != null) contextualizationScope.usage.complete(observation,
            contextualizationScope.getOutcomes().subList(firstOutcome,contextualizationScope.getOutcomes().size()));
        contextualizationScope.bindOutcomes(
            firstOutcome, executorConstraints.getOrDefault(executor, List.of()));
        var index = executorIndices.get(executor);
        if (index != null && firstOutcome < contextualizationScope.getOutcomes().size()
            && actuator.getData().get(org.integratedmodelling.klab.api.knowledge.ObservationBehavior.COMPUTATION_KEY
                + index) instanceof String behavior)
          contextualizationScope.bindBehavior(firstOutcome, behavior);
        var policy = index == null ? null : actuator.getData().get(
            org.integratedmodelling.klab.api.knowledge.InstantiationResolution.DATA_PREFIX + index);
        if (policy != null) contextualizationScope.bindResolution(firstOutcome, index,
            org.integratedmodelling.klab.utilities.Utils.Json.parseObject(policy.toString(),
                org.integratedmodelling.klab.api.knowledge.InstantiationResolution.Declaration.class));
      }

      if (actuator.getContextBinding() != null
          && (scope.isInterrupted() || executionScope.isInterrupted())) {
        ret = false;
        failure = new java.util.concurrent.CancellationException("Bound child was cancelled");
      }
      if (ret) {
        try {
          if (initializationOutputs != null) {
            completeInitializationOutputs(
                executionScope, contextualization, event, contextualizationScope.initializationOutputs());
            contextualizationScope.getOutcomes().addAll(
                contextualizationScope.initializationOutputs().values());
          }
          if (javaOutputs != null)
            publishProcessOutputs(executionScope, processPlan(actuator), javaOutputs.created());
          var activityMetadata = contextualizationScope.activityMetadata();
          if (!activityMetadata.isEmpty())
            contextualization.getMetadata().put(Metadata.IM_CONTEXTUALIZER_METADATA, activityMetadata);
          executionScope
              .getService(RuntimeService.class)
              .submitContextualizationResult(
                  contextualizationScope, executionScope, Activity.Outcome.SUCCESS);
          var actualInputs = semanticInputs(actuator, executionScope, event);
          if (!sameConsumedInputs(consumedInputs, actualInputs)) preparedEvidence.unknown();
          for (var cessation : contextualizationScope.getCessations())
            preparedEvidence.observation(cessation);
          SemanticExecutionEvidence.recordPrepared(
              contextualization,
              preparedEvidence,
              observation,
              contextualizationScope.getOutcomes(),
              List.of(),
              executionScope);
          if (!contextualizationScope.getCessations().isEmpty()) {
            var owner = rootTransaction(executionScope);
            if (owner == null)
              throw new IllegalStateException("Modeled cessation has no actual execution root");
            // Canonical-input lookup during capability construction may materialize semantics;
            // own the root's drain accounting before that first lookup as well as stage RPCs.
            owner.prepareModeledCessation(
                () ->
                    runtimeService.stageModeledCessations(
                        new ModeledCessationAuthority(
                            CompiledDataflow.this,
                            actuator,
                            contextualizationScope,
                            executionScope,
                            geometry,
                            cessationProducerState),
                        executionScope));
          }
          if (executionScope.commit() < 0) {
            throw new KlabInternalErrorException("Could not commit contextualization transaction");
          }
          if (actuator == rootActuator)
            recordScientificCompletion(
                actuator, observation, contextualization, geometry, executionScope);
          diagnoseConfigurationStep(
              "operation-complete", actuator, observation, event, executionScope, null, null);
        } catch (Throwable t) {
          diagnoseConfigurationStep(
              "completion-throw", actuator, observation, event, executionScope, null, t);
          org.integratedmodelling.klab.runtime.computation.ScalarComputationGroovy.diagnoseFailure(
              t, observation, event, executionScope);
          executionScope.fail(t);
          observation.getNotifications().add(Notification.error(t.getMessage(), t));
          ret = false;
        }
      } else {
        executionScope.fail(failure);
        executionScope
            .getService(RuntimeService.class)
            .submitContextualizationResult(
                contextualizationScope, executionScope, Activity.Outcome.FAILURE);
      }

      return ret;
    }

    private Map<String, Observation> prepareInitializationOutputs(ServiceContextScope scope) {
      if (!(digitalTwin.getStorageManager() instanceof StorageManagerImpl storage)
          || !(scope.getCurrentTransaction() instanceof DigitalTwinImpl.TransactionImpl transaction)
          || rootTransaction(scope) == null
          || rootTransaction(scope).assets().stream().noneMatch(asset -> asset == observation))
        throw new IllegalStateException("Secondary initialization requires an owned native transaction");
      storage.ownFreshInitialization(observation, transaction);
      var parent = observation.getParentId() > 0 ? scope.getObservation(observation.getParentId())
          : scope.getContextObservation();
      if (observation.getParentId() > 0 && parent == null)
        throw new IllegalStateException("Secondary initialization bearer is inaccessible");
      var strategy = observation.getContextualizationData().getNativeShardingStrategy();
      var results = new LinkedHashMap<String, Observation>();
      for (var entry : initializationOutputs.ports().entrySet()) {
        var target = new ObservationImpl();
        target.setId(scope.getNextObservationId());
        target.setObservable(entry.getValue());
        target.setName(entry.getKey());
        target.setGeometry(observation.getGeometry());
        target.setParentId(parent == null ? observation.getParentId() : parent.getId());
        if (observation instanceof ObservationImpl primary)
          target.setSubstantialQuality(primary.isSubstantialQuality());
        var nativeType = runtimeService.getDefaultShardingStrategy(target, scope).getDataType();
        var contextualization = new ObservationImpl.ContextualizationDataImpl();
        contextualization.setNativeShardingStrategy(new Data.ShardingStrategy(strategy.getCurve(),
            strategy.getSuggestedSplits(), strategy.getMinSplitSize(), strategy.getMaxBufferSize(),
            nativeType));
        target.setContextualizationData(contextualization);
        storage.ownFreshInitialization(target, transaction);
        if (scope.getObservation(target) != null)
          throw new IllegalStateException("Secondary initialization already exists: " + entry.getKey());
        transaction.add(target);
        transaction.link(parent == null
            ? org.integratedmodelling.klab.api.data.RuntimeAsset.CONTEXT_ASSET : parent,
            target, GraphModel.Relationship.HAS_CHILD);
        results.put(entry.getKey(), target);
      }
      return results;
    }

    private void completeInitializationOutputs(
        ServiceContextScope scope, Activity activity, Scheduler.Event event,
        Map<String, Observation> results) {
      var tx = (DigitalTwinImpl.TransactionImpl) scope.getCurrentTransaction();
      var manager = digitalTwin.getStorageManager();
      manager.getStorage(observation).flush();
      for (var result : results.values()) {
        var storage = manager.getStorage(result);
        storage.flush();
        if (storage instanceof org.integratedmodelling.klab.runtime.storage.StorageImpl local)
          local.sealInitialization(event, tx);
        var target = (ObservationImpl) result;
        target.setHistograms(storage.getHistograms());
        target.setResolvedCoverage(observation.getResolvedCoverage());
        var time = GeometryRepository.INSTANCE.scale(target.getGeometry()).getTime();
        var timestamps = new ArrayList<Long>();
        if (target.isSubstantialQuality()) {
          timestamps.add(0L);
          if (time != null && time.getStart() != null)
            timestamps.add(time.getStart().getMilliseconds());
        } else {
          timestamps.add(event.getTime().getEnd().getMilliseconds());
        }
        tx.appendSchedulerInitializationTimestamps(target, timestamps);
        tx.update(target);
        tx.link(activity, target, GraphModel.Relationship.RESOLVED);
        for (var shard : storage.getNativeShards(event))
          tx.link(target, shard, GraphModel.Relationship.HAS_DATA);
      }
    }

    /** Provenance only: no process computation, INIT value, or CREATED quality is produced. */
    private boolean recordProcessExistence(ServiceContextScope contextScope) {
      var activity =
          Activity.of(
              Activity.Type.INITIALIZATION,
              observation,
              "Record existence of process " + observation.getObservable());
      var observer = contextScope.getObserver();
      org.integratedmodelling.common.runtime.ObserverProvenance.recordSelection(activity, observer);
      var provenance = contextScope.executing(activity, observation);
      var transaction = provenance.getCurrentTransaction();
      if (!(transaction instanceof DigitalTwinImpl.TransactionImpl owned)
          || !owned.ownsExecutionActivity(activity))
        throw new IllegalStateException(
            "Process birth requires its owned native scientific Activity");
      // INIT has initialized these prerequisites. The fixed birth operation does not execute
      // future process assignments or plugin engines, so it must not invent their footprint.
      var inputs = new ArrayList<Observation>();
      boolean bounded = true;
      for (var child : actuator.getChildren()) {
        var input = actuatorObservations.get(child);
        if (input == null) bounded = false;
        else inputs.add(input);
      }
      var accounting =
          SemanticExecutionEvidence.prepare(actuator, List.of(), bounded, contextScope);
      accounting.inputs(observation, inputs, contextScope);
      transaction.link(activity, observation, GraphModel.Relationship.CREATED);
      if (observer != null)
        transaction.link(activity, observer, GraphModel.Relationship.HAS_OBSERVER);
      try {
        SemanticExecutionEvidence.recordPrepared(
            activity, accounting, observation, List.of(), inputs, provenance);
        var proof = SemanticExecutionEvidence.decode(activity);
        var declared = actuator.getData().get(Actuator.PRODUCING_MODELS_KEY);
        var models =
            declared instanceof List<?> values && values.stream().allMatch(String.class::isInstance)
                ? values.stream().map(String.class::cast).toList()
                : List.<String>of();
        var target = transaction.readObservation(observation);
        activity
            .getMetadata()
            .put(
                PROCESS_BIRTH_ACCOUNTING_KEY,
                Utils.Json.asString(
                    new ProcessBirthAccounting(
                        "process-birth-v1",
                        target.getObservable().getSemantics().getUrn(),
                        models,
                        proof == null || proof.witness() == null
                            ? null
                            : proof.witness().inputHash())));
        transaction.update(activity);
        owned.registerProcessActivation(observation, activity);
        if (provenance.commit() < 0)
          throw new KlabInternalErrorException("Could not record process existence");
        return true;
      } catch (Throwable failure) {
        provenance.fail(failure);
        observation.getNotifications().add(Notification.error(failure.getMessage(), failure));
        return false;
      }
    }

    private boolean runProcessActions(
        Scheduler.Event event, ServiceContextScope executionScope, ProcessPlan plan) {
      var transaction = executionScope.getCurrentTransaction();
      var writes = transaction.getTemporalWrites();
      if (writes == null)
        throw new IllegalStateException("Process assignments require transactional storage");
      var outputNames = new LinkedHashSet<String>();
      for (var action : processActions) {
        var name = action.call().getParameters().get("_targetId", String.class);
        if (name != null) outputNames.add(name);
      }
      var outputs = prepareProcessOutputs(executionScope, plan, outputNames);
      var references = outputs.references();
      for (var action : processActions) {
        var call = action.call();
        // Reserved portable qualifier for future `at start/end set` syntax; absent means both.
        var boundary = call.getParameters().get("_eventBoundary", String.class);
        if (boundary != null && !boundary.equalsIgnoreCase(event.getBoundary().name())) continue;
        var usage = UsageCollector.current(executionScope);
        if (action.procedure() != null) {
          var measure = usage == null ? null : usage.begin(actuator,"procedure",observation.getGeometry(),event);
          action.procedure().invoke(event, executionScope, references);
          if (measure != null) measure.complete(observation,List.of());
          continue;
        }
        var name = call.getParameters().get("_targetId", String.class);
        var target = references.get(name);
        if (target == null) throw new IllegalStateException("Unbound process output " + name);
        var targetPlan = new ActuatorImpl();
        targetPlan.setName(name);
        targetPlan.setObservation(target);
        targetPlan.setActuatorType(Actuator.Type.RESOLVE);
        var inputs = new HashMap<>(references);
        inputs.put(Dataflow.SELF_ID, target);
        var binding = plan.binding(name);
        var targetScope =
            binding.bearer() == ProcessPlan.Bearer.OCCURRENT
                ? executionScope.within(observation)
                : executionScope;
        var builder = runtimeService.getComputationBuilder(target, targetScope, targetPlan, inputs);
        boolean integrate = action.kind() == RuntimeService.CoreFunctor.RATE_INTEGRATOR;
        if (integrate) {
          var time = event.getTime();
          if (time == null || time.getStart() == null || time.getEnd() == null)
            throw new IllegalArgumentException("integrate requires a bounded time step");
          double seconds = Math.subtractExact(time.getEnd().getMilliseconds(),
              time.getStart().getMilliseconds()) / 1000.0;
          if (!builder.addIntegration(call.getParameters().get("expression", ExpressionCode.class),
              seconds, outputs.created().containsKey(name))) return false;
        } else if (!builder.add(call)) return false;
        var measure = usage == null ? null : usage.begin(actuator,"assignment",target.getGeometry(),event);
        var computation = builder.build();
        if (computation == null
            || !TemporalScalarExecution.run(
                computation,
                target,
                inputs,
                event,
                targetScope,
                integrate ? TemporalScalarExecution.Inputs.INTEGRAL : TemporalScalarExecution.Inputs.PRIOR,
                runtimeService.shardExecution(),measure)) return false;
        if (measure != null) measure.complete(target,List.of());
      }
      publishProcessOutputs(executionScope, plan, outputs.created());
      return true;
    }

    private ProcessOutputs prepareProcessOutputs(
        ServiceContextScope executionScope, ProcessPlan plan, Set<String> outputNames) {
      var transaction = executionScope.getCurrentTransaction();
      var references = new HashMap<>(localReferences);
      var created = new LinkedHashMap<String, Observation>();
      for (var binding : plan.bindings()) {
        if (binding.effect() != ProcessPlan.Effect.CREATED || !outputNames.contains(binding.name())) continue;
        var key = "klab.process.created." + binding.name();
        var existing = observation.getMetadata().get(key);
        if (existing instanceof Number id) {
          var quality = executionScope.getObservation(id.longValue());
          if (quality == null)
            throw new IllegalStateException("Missing created output " + binding.name());
          references.put(binding.name(), quality);
        } else {
          var quality = new ObservationImpl();
          quality.setId(-1000 - quality.getTransientId());
          quality.setObservable(binding.observable());
          // The binding key remains a code identifier; only an explicit name belongs on the
          // observation.
          quality.setName(binding.observable().getStatedName());
          quality.setGeometry(observation.getGeometry());
          quality.setParentId(
              binding.bearer() == ProcessPlan.Bearer.OCCURRENT
                  ? observation.getId()
                  : plan.bearerId());
          quality.setResolvedCoverage(1);
          quality
              .getMetadata()
              .put(org.integratedmodelling.klab.runtime.storage.TemporalHistory.EPHEMERAL, true);
          var cd = new ObservationImpl.ContextualizationDataImpl();
          cd.setNativeShardingStrategy(
              runtimeService.getDefaultShardingStrategy(quality, executionScope));
          quality.setContextualizationData(cd);
          references.put(binding.name(), quality);
          created.put(binding.name(), quality);
          long temporaryId = quality.getId();
          transaction.afterRollback(
              () -> {
                if (digitalTwin.getStorageManager()
                    instanceof
                    org.integratedmodelling.klab.runtime.storage.StorageManagerImpl local)
                  local.discardProvisionalStorage(temporaryId);
              });
        }
      }
      return new ProcessOutputs(references, created);
    }

    private void publishProcessOutputs(
        ServiceContextScope executionScope, ProcessPlan plan, Map<String, Observation> created) {
      var transaction = executionScope.getCurrentTransaction();
      var writes = transaction.getTemporalWrites();
      for (var entry : created.entrySet()) {
        var quality = entry.getValue();
        if (!writes.changed(quality)) {
          if (digitalTwin.getStorageManager()
              instanceof org.integratedmodelling.klab.runtime.storage.StorageManagerImpl local)
            local.discardProvisionalStorage(quality.getId());
          continue;
        }
        var binding = plan.binding(entry.getKey());
        transaction.add(quality);
        transaction.link(
            binding.bearer() == ProcessPlan.Bearer.OCCURRENT ? observation : processBearer(plan),
            quality,
            GraphModel.Relationship.HAS_CHILD);
        transaction.link(transaction.getActivity(), quality, GraphModel.Relationship.RESOLVED);
        ((DigitalTwinImpl.TransactionImpl) transaction)
            .linkProcessInfluence(
                observation, quality, plan.model(), binding.name(), binding.relations());
        var key = "klab.process.created." + entry.getKey();
        var previous = observation.getMetadata().get(key);
        long temporaryId = quality.getId();
        transaction.beforeCommit(() -> observation.getMetadata().put(key, quality.getId()));
        transaction.update(observation);
        transaction.afterRollback(
            () -> {
              if (previous == null) observation.getMetadata().remove(key);
              else observation.getMetadata().put(key, previous);
            });
        transaction.afterCommit(
            () -> digitalTwin.getStorageManager().finalizeStorage(temporaryId, quality.getId()));
      }
    }

    private synchronized boolean runClassification(
        Geometry geometry, Scheduler.Event event, ServiceContextScope contextScope) {
      var root = contextScope.getCurrentTransaction();
      while (root.getParent() != null) root = root.getParent();
      var key = root.getId() + ":" + event.toKey() + ":" + geometry.encode();
      if (updateResults.containsKey(key)) return updateResults.get(key);
      var activity =
          Activity.of(
              Activity.Type.CLASSIFICATION,
              contextScope.getActivity(),
              "Classification of " + actuator.getOperationObservable());
      activity
          .getMetadata()
          .put(org.integratedmodelling.klab.api.data.Metadata.IM_DATAFLOW_GRAPH, planChart());
      var executionScope = contextScope.executing(activity);
      try {
        var completed = new HashMap<String, List<Observation>>();
        for (var child : actuator.getChildren()) {
          if (child.getActuatorType() == Actuator.Type.UPDATE) {
            if (!operations.get(child).run(geometry, event, executionScope))
              throw new IllegalStateException("Classification prerequisite failed");
          } else {
            var producer = actuatorObservations.get(child);
            if (producer == null) throw new IllegalStateException("Missing member producer");
            if (child.getActuatorType() != Actuator.Type.REFERENCE
                && !digitalTwin
                    .getScheduler()
                    .executeDependency(producer, producer.getGeometry(), event, executionScope))
              throw new IllegalStateException("Member producer failed");
            if (actuator.getTargetBindings().stream()
                .anyMatch(b -> b.getSources().contains(child.getName())))
              completed.put(
                  child.getName(),
                  Boolean.TRUE.equals(actuator.getData().get(Actuator.CLASSIFICATION_CHECK_ONLY))
                      ? runtimeService.classificationMembersForCheck(
                          producer, geometry, executionScope)
                      : runtimeService.classificationMembers(producer, geometry, executionScope));
          }
        }
        var support =
            actuator.getRequestedSupport() == null ? geometry : actuator.getRequestedSupport();
        var attemptClassifier = classifier.forAttempt(executionScope);
        var detailed = attemptClassifier.executeDetailed(completed, support, event, executionScope);
        var pending = detailed.pendingAttributions();
        // Capture the input Concepts before attribution/characterization can replace a read view.
        // Observable wrappers and their local names never enter semantic proof signatures.
        var semanticTerms = new ArrayList<String>();
        for (var cohortMembers : completed.values())
          for (var member : cohortMembers)
            semanticTerms.add(member.getObservable().getSemantics().getUrn());
        for (var attribution : pending) {
          semanticTerms.add(attribution.originalObservable().getSemantics().getUrn());
          semanticTerms.add(attribution.abstractPredicate().getUrn());
          semanticTerms.add(attribution.predicate().getUrn());
        }
        for (var result : detailed.members()) {
          semanticTerms.add(result.requestedPredicate());
          semanticTerms.addAll(result.concretePredicates());
        }
        // These native inputs were consumed before this operation changes the focused member.
        // Verify them now; the private collector remains pinned through characterization and
        // adds resulting read views below. Root read-set/generation guards still own commit.
        var semanticInputs =
            SemanticExecutionEvidence.prepare(
                actuator,
                semanticTerms,
                attemptClassifier.semanticFootprint(componentRegistry, executionScope),
                executionScope);
        ((DigitalTwinImpl.TransactionImpl) executionScope.getCurrentTransaction())
            .stageAttributions(pending, executionScope);
        runtimeService.characterizePending(pending, executionScope);
        attemptClassifier.verifyGeneration(executionScope);
        if (executionScope.isInterrupted() || executionScope.getCurrentTransaction().isFailed())
          throw new java.util.concurrent.CancellationException(
              "Classification stage was cancelled or failed");
        var evidence = new LinkedHashMap<String, Object>();
        evidence.put("version", 1);
        evidence.put("rootAttempt", root.getId());
        evidence.put("context", executionScope.getId());
        evidence.put("reasonerId", detailed.reasonerId());
        evidence.put("knowledgeRevision", detailed.knowledgeRevision());
        evidence.put(
            "memberResults",
            detailed.members().stream()
                .map(
                    org.integratedmodelling.klab.api.services.runtime.objects
                            .ClassificationMemberResult
                        ::metadata)
                .toList());
        activity.getMetadata().put(Metadata.IM_CLASSIFICATION_MEMBER_RESULTS, evidence);
        var semanticResults = new ArrayList<Observation>();
        for (var result : detailed.members()) {
          var member = executionScope.getObservation(result.memberIdAtInvocation());
          if (member != null) semanticResults.add(member);
        }
        SemanticExecutionEvidence.recordPrepared(
            activity, semanticInputs, null, semanticResults, List.of(), executionScope);
        if (executionScope.commit() < 0)
          throw new IllegalStateException("Classification stage failed");
        updateResults.put(key, true);
        return true;
      } catch (Throwable failure) {
        // Preserve the classifier's original failure in native diagnostics. Scope error delivery
        // would also mark an expected-negative test agent nonviable; rollback still owns outcome.
        org.integratedmodelling.common.logging.Logging.INSTANCE.error(failure);
        executionScope.fail(failure);
        updateResults.put(key, false);
        return false;
      }
    }

    private synchronized boolean runCharacterization(
        Geometry geometry, Scheduler.Event event, ServiceContextScope contextScope) {
      var root = contextScope.getCurrentTransaction();
      while (root.getParent() != null) root = root.getParent();
      var key = root.getId() + ":" + event.toKey() + ":" + geometry.encode();
      if (updateResults.containsKey(key)) return updateResults.get(key);
      var binding = actuator.getTargetBindings().getFirst().getTarget();
      var member = contextScope.getObservation(binding.getId());
      if (member == null) throw new IllegalStateException("Missing characterization member");
      var activity =
          Activity.of(
              Activity.Type.CHARACTERIZATION,
              contextScope.getActivity(),
              "Characterization of " + actuator.getOperationObservable());
      activity
          .getMetadata()
          .put(org.integratedmodelling.klab.api.data.Metadata.IM_DATAFLOW_GRAPH, planChart());
      var executionScope = contextScope.within(member).executing(activity);
      try {
        for (var child : actuator.getChildren()) {
          if (child.getActuatorType() == Actuator.Type.UPDATE) {
            if (!operations.get(child).run(geometry, event, executionScope))
              throw new IllegalStateException("Characterization prerequisite failed");
          } else {
            var producer = actuatorObservations.get(child);
            if (producer == null
                || (child.getActuatorType() != Actuator.Type.REFERENCE
                    && !digitalTwin
                        .getScheduler()
                        .executeDependency(
                            producer, producer.getGeometry(), event, executionScope)))
              throw new IllegalStateException("Characterization dependency failed");
          }
        }
        var usage = UsageCollector.current(executionScope);
        var measure = usage == null ? null : usage.begin(actuator,"characterization",geometry,event);
        characterizer.execute(member, geometry, event, executionScope);
        if (measure != null) {
          measure.members(List.of(member),1,false);
          measure.complete(null,List.of());
        }
        executionScope
            .getCurrentTransaction()
            .link(activity, member, GraphModel.Relationship.CHARACTERIZED);
        var semanticInputs = semanticInputs(actuator, executionScope);
        SemanticExecutionEvidence.record(
            activity,
            actuator,
            member,
            List.of(),
            semanticInputs.orElse(List.of()),
            List.of(),
            semanticInputs.isPresent(),
            executionScope);
        if (executionScope.commit() < 0)
          throw new IllegalStateException("Characterization commit failed");
        updateResults.put(key, true);
        return true;
      } catch (Throwable failure) {
        executionScope.fail(failure);
        updateResults.put(key, false);
        return false;
      }
    }

    public boolean isOperational() {
      return operational;
    }
  }

  public String statusLine() {
    return "Execution terminated";
  }

  public Klab.ErrorCode errorCode() {
    return Klab.ErrorCode.NO_ERROR;
  }

  public Klab.ErrorContext errorContext() {
    return Klab.ErrorContext.RUNTIME;
  }

  public boolean isEmpty() {
    return this.empty;
  }

  /**
   * Establish the order of execution and the possible parallelism. Each root actuator should be
   * sorted by dependency and appended in order to the result list along with its order of
   * execution. Successive roots can refer to the previous roots but they must be executed
   * sequentially.
   *
   * <p>The DigitalTwin is asked to register the actuator in the scope and prepare the environment
   * and state for its execution, including defining its contextualization scale in context.
   *
   * @return
   */
  private List<Pair<Actuator, Integer>> sortComputation(Actuator rootActuator) {
    List<Pair<Actuator, Integer>> ret = new ArrayList<>();
    int executionOrder = 0;
    Map<Long, Actuator> branch = new HashMap<>();
    Set<Actuator> group = new HashSet<>();
    this.dependencyGraph = computeActuatorOrder(rootActuator);
    for (var nextActuator : ImmutableList.copyOf(new TopologicalOrderIterator<>(dependencyGraph))) {
      if (nextActuator.getActuatorType() != Actuator.Type.REFERENCE) {
        var order = checkExecutionOrder(executionOrder, nextActuator, dependencyGraph, group);
        ret.add(Pair.of(nextActuator, (executionOrder = order)));
      }
    }
    return ret;
  }

  /**
   * If the actuator depends on any in the currentGroup, empty the group and increment the order;
   * otherwise, add it to the group and return the same order.
   *
   * @param executionOrder
   * @param current
   * @param dependencyGraph
   * @param currentGroup
   * @return
   */
  private int checkExecutionOrder(
      int executionOrder,
      Actuator current,
      Graph<Actuator, DependencyEdge> dependencyGraph,
      Set<Actuator> currentGroup) {
    boolean dependency = false;
    for (Actuator previous : currentGroup) {
      for (var edge : dependencyGraph.incomingEdgesOf(current)) {
        if (currentGroup.contains(dependencyGraph.getEdgeSource(edge))) {
          dependency = true;
          break;
        }
      }
    }

    if (dependency) {
      currentGroup.clear();
      return executionOrder + 1;
    }

    currentGroup.add(current);

    return executionOrder;
  }

  private static class DependencyEdge extends DefaultEdge {
    public int order;
    int position;
    String port;
  }

  private Graph<Actuator, DependencyEdge> computeActuatorOrder(Actuator rootActuator) {
    Graph<Actuator, DependencyEdge> dependencyGraph =
        new DefaultDirectedGraph<>(DependencyEdge.class);
    Map<Long, Actuator> cache = new HashMap<>();
    loadGraph(rootActuator, dependencyGraph, cache /*, this.contextualization*/);
    // keep the actuators that do nothing so we can tag their observation as resolved
    return dependencyGraph;
  }

  private void loadGraph(
      Actuator rootActuator,
      Graph<Actuator, DependencyEdge> dependencyGraph,
      Map<Long, Actuator> cache) {

    if (rootActuator.getActuatorType() != Actuator.Type.UPDATE)
      cache.put(rootActuator.getId(), rootActuator);
    dependencyGraph.addVertex(rootActuator);
    int position = -1;
    for (Actuator child : rootActuator.getChildren()) {
      position++;
      DependencyEdge edge = null;
      if (child.getActuatorType() == Actuator.Type.REFERENCE) {
        // may be satisfied by a previous resolution
        if (cache.containsKey(child.getId())) {
          edge = dependencyGraph.addEdge(cache.get(child.getId()), rootActuator);
        } else if (liveSandbox && child.getObservation()!=null && child.getObservation().getId()>0
            && child.getObservation().getObservable().is(SemanticType.QUALITY)
            && rootActuator.getExecutionRole()==Actuator.ExecutionRole.INITIALIZATION
            && rootActuator.getObservation()!=null && rootActuator.getObservation().getObservable().is(SemanticType.QUALITY)) {
          // A committed prerequisite has no executable producer in this resolution. Keep its
          // AFFECTS edge and named port without registering the publisher's actuator here.
          dependencyGraph.addVertex(child);
          edge = dependencyGraph.addEdge(child,rootActuator);
        }
      } else {
        loadGraph(child, dependencyGraph, cache /*, childContextualization*/);
        edge = dependencyGraph.addEdge(child, rootActuator);
      }
      if (edge != null) {
        edge.position = position;
        edge.port = child.getName();
      }
    }
  }

  public Throwable getCause() {
    return cause;
  }
}
