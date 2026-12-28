package org.integratedmodelling.klab.services.resolver;

import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.integratedmodelling.common.knowledge.CandidateHeadMatcher;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.common.knowledge.ResourceTime;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.digitaltwin.ProcessPlan;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.scale.Scale;
import org.integratedmodelling.klab.api.lang.LogicalConnector;
import org.integratedmodelling.klab.api.provenance.Agent;
import org.integratedmodelling.klab.api.provenance.impl.AgentImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.resolver.Coverage;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.utils.Utils;
import org.integratedmodelling.klab.common.data.Notification;
import org.jgrapht.Graph;
import org.jgrapht.graph.DefaultDirectedGraph;
import org.jgrapht.graph.DefaultEdge;

/** Resolution compiler for k.LAB 1.0. Contains the majority of the resolution logics. */
public class ResolutionCompiler {

  /** Compile a certified, explicitly selected producer against completed named observations.
   * Uses the same strategy service, resolution graph, coverage and actuator compiler as discovery.
   * The certified model stays with the coordinator named in the provider grant. */
  public static org.integratedmodelling.klab.api.services.runtime.Dataflow compileSelectedModel(
      org.integratedmodelling.klab.runtime.language.ModelValidationGate.BoundModel bound,
      Observation target, Map<String, Observation> inputs) {
    var scope = bound.context();
    var model = bound.model();
    if (target.getId() >= 0 || target.getParentId() != scope.getContextObservation().getId()
        || model.getObservables().size() != 1
        || !model.getObservables().getFirst().getUrn().equals(target.getObservable().getUrn()))
      throw new IllegalArgumentException("The selected model requires a new output on its admitted bearer");
    var strategies = scope.getService(Reasoner.class).computeObservationStrategies(target, scope);
    var strategy = strategies.stream().min(java.util.Comparator.comparingInt(ObservationStrategy::getRank))
        .orElseThrow(() -> new KlabIllegalStateException("No observation strategy for the selected output"));
    if (strategy.getOperations().size() != 1 || strategy.getCollectiveReduction() != null
        || strategy.getContextBinding() != null || strategy.getCollectiveSelection() != null)
      throw new KlabIllegalStateException("The selected model requires a direct observation strategy");
    var operation = strategy.getOperations().getFirst();
    if (operation.getType() != ObservationStrategy.Operation.Type.OBSERVE || operation.getObservable() == null
        || !target.getObservable().getUrn().equals(operation.getObservable().getUrn())
        || !operation.getInputs().isEmpty() || !operation.getContextualStrategies().isEmpty()
        || !operation.getContextualizables().isEmpty() || operation.getTransformationTarget() != null)
      throw new KlabIllegalStateException("The strategy requires additional resolution operations");
    var scale = GeometryRepository.INSTANCE.scale(target.getGeometry(),scope);
    var root = ResolutionGraph.create(scope).createChild(target,scale);
    var selected = root.createChild(strategy,scale);
    var producer = selected.createChild(model,scale);
    producer.admitModel(model,bound.admission());
    if (model.getComputation().stream().anyMatch(c -> !c.getResourceUrns().isEmpty())) {
      var requirements = scope.getService(RuntimeService.class)
          .resolveContextualizables(model.getComputation(), scope);
      if (requirements == null || requirements.isEmpty())
        throw new KlabIllegalStateException("Selected resource unavailable");
      checkResourceProfiles(requirements, target.getObservable());
      producer.resourcePlans = new ResourceTimePlanner(target.getGeometry())
          .stages(model.getComputation(), requirements, scope, false);
    }
    var remaining = new LinkedHashMap<>(inputs);
    for (var dependency : model.getDependencies()) {
      String name = ProcessModelBindings.name(dependency);
      var reference = remaining.remove(name);
      if (reference == null || reference.getId() <= 0 || reference.getResolvedCoverage() != 1
          || !dependency.getUrn().equals(reference.getObservable().getUrn())
          || !target.getGeometry().encode().equals(reference.getGeometry().encode()))
        throw new KlabIllegalStateException("The selected input requires complete, identical support for " + name);
      producer.merge(producer.createReference(dependency,reference),name);
    }
    if (!remaining.isEmpty() || !producer.getCoverage().isComplete())
      throw new KlabIllegalStateException("The selected references do not cover the model");
    selected.merge(producer);
    root.merge(selected);
    return new DataflowCompiler(target,root,scope).compile();
  }
  static void checkResourceProfiles(ResourceSet requirements, Observable target) {
    for (var result : requirements.getResults()) {
      if (result.getKnowledgeClass() == org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass.RESOURCE)
        org.integratedmodelling.klab.api.services.resources.adapters.Adapter.Binding.requireCompatible(
            result.getMetadata(), target);
    }
  }

  static boolean supportsTransformer(Model model, String base, ResolutionGraph graph) {
    var ports = new java.util.HashSet<String>();
    for (var dependency : model.getDependencies()) ports.add(ProcessModelBindings.name(dependency));
    var computation = model.getComputation();
    if (computation.isEmpty()) return false;
    for (int index = 0; index < computation.size(); index++) {
      var call = computation.get(index).getServiceCall();
      if (call == null) return false;
      var prototype = graph.getServiceInfo(call.getUrn());
      if (prototype == null) return false;
      var basePort = index == 0 ? transformerBasePort(prototype, base) : base;
      if (basePort == null) return false;
      if (computation.size() > 1
          && (prototype.listOutputs().size() != 1
              || !org.integratedmodelling.klab.api.services.runtime.Dataflow.SELF_ID.equals(
                  prototype.listOutputs().getFirst().getName())
              || prototype.listInputs().stream().anyMatch(input ->
                  !input.getName().equals(basePort) && !ports.contains(input.getName())))) {
        return false;
      }
    }
    return true;
  }

  static String transformerBasePort(
      org.integratedmodelling.klab.api.lang.ServiceInfo prototype, String base) {
    if (prototype.listInputs().stream().anyMatch(input -> base.equals(input.getName()))) return base;
    var tagged = prototype.listInputs().stream()
        .filter(input -> input.getTags().contains(
            org.integratedmodelling.klab.api.lang.ServiceInfo.Tag.INPUT))
        .toList();
    return tagged.size() == 1 ? tagged.getFirst().getName() : null;
  }

  private static final boolean PROFILE_CHARACTERIZATION =
      Boolean.getBoolean("klab.profile.characterization");

  record QueryMatch(
      Observation result,
      Observation reference,
      Scale requestedScale,
      Scale coveredScale,
      Coverage coverage,
      boolean deferredAbsolute) {

    QueryMatch(
        Observation result,
        Observation reference,
        Scale requestedScale,
        Scale coveredScale,
        Coverage coverage) {
      this(result, reference, requestedScale, coveredScale, coverage, false);
    }

    boolean hasCoverage() {
      return !deferredAbsolute && result != null && !result.isEmpty() && !coverage.isEmpty();
    }
  }

  private Graph<RuntimeAsset, DefaultEdge> resolutionCache =
      new DefaultDirectedGraph<>(DefaultEdge.class);
  private final ResolverService resolver;
  private final java.util.Set<String> activeContextBindings = new java.util.HashSet<>();
  private final java.util.Set<String> activeClassifierDependencies = new java.util.HashSet<>();
  private final Set<String> activeValues = new java.util.LinkedHashSet<>();
  private ValueOperandPlanner valueOperands;
  private boolean automaticClassifiersAllowed = true;
  private boolean strictTierZeroOnly;
  private boolean profileCharacterization;

  /** Identity keys prevent mutable Model equality from moving cached grants between instances. */
  private record ModelIdentity(Model model) {
    @Override
    public boolean equals(Object other) {
      return other instanceof ModelIdentity key && key.model == model;
    }

    @Override
    public int hashCode() {
      return System.identityHashCode(model);
    }
  }

  private final Map<
          ModelIdentity,
          org.integratedmodelling.klab.runtime.language.ModelValidationGate.AdmissionReceipt>
      modelAdmissions = new java.util.concurrent.ConcurrentHashMap<>();

  org.integratedmodelling.klab.runtime.language.ModelValidationGate.AdmissionReceipt
      admissionReceipt(Model model) {
    return modelAdmissions.get(new ModelIdentity(model));
  }

  /** Prerequisites are private to this compiler and exact invocation, never catalog grants. */
  private record PreparationKey(Model model, ContextScope scope, String witness) {
    @Override
    public boolean equals(Object other) {
      return other instanceof PreparationKey key
          && key.model == model
          && key.scope == scope
          && key.witness.equals(witness);
    }

    @Override
    public int hashCode() {
      return 31 * (31 * System.identityHashCode(model) + System.identityHashCode(scope))
          + witness.hashCode();
    }
  }

  private record PreparedCandidate(
      org.integratedmodelling.klab.runtime.language.ModelValidationGate.PreparationReceipt receipt,
      ResourceSet requirements) {}

  private final java.util.concurrent.ConcurrentMap<PreparationKey, PreparedCandidate>
      preparedCandidates = new java.util.concurrent.ConcurrentHashMap<>();

  private static String observationWitness(Observation observation) {
    if (observation == null) return "null";
    return observation.getId()
        + "|"
        + observation.getUrn()
        + "|"
        + (observation.getObservable() == null ? null : observation.getObservable().getUrn())
        + "|"
        + (observation.getGeometry() == null ? null : observation.getGeometry().encode());
  }

  static String preparationScopeWitness(ContextScope scope) {
    return observationWitness(scope.getContextObservation())
        + "#"
        + observationWitness(scope.getObserver())
        + "#"
        + org.integratedmodelling.klab.utilities.Utils.Json.asString(
            scope.getResolutionConstraints());
  }

  private PreparedCandidate preparedCandidate(Model model, ContextScope scope) {
    return preparedCandidates.get(new PreparationKey(model, scope, preparationScopeWitness(scope)));
  }

  private boolean hasPreparedModel(Model model) {
    return preparedCandidates.keySet().stream().anyMatch(key -> key.model() == model);
  }

  /**
   * Source proof precedes authorized prerequisite preparation; full installed admission follows it.
   */
  boolean prepareCandidate(Model model, Observable requested, ContextScope scope) {
    var key = new PreparationKey(model, scope, preparationScopeWitness(scope));
    // Per-key atomic preparation; unrelated contexts/models never share an invocation lock.
    var prepared =
        preparedCandidates.computeIfAbsent(
            key,
            ignored -> {
              var receipt =
                  org.integratedmodelling.klab.runtime.language.ModelValidationGate
                      .validatedSourcePreparation(model, scope, requested);
              if (receipt == null) {
                scope.warn(
                    "Model "
                        + model.getUrn()
                        + " rejected before prerequisite preparation for "
                        + requested.getUrn()
                        + ": no stable source admission");
                return null;
              }
              var lexical =
                  scope.withResolutionConstraints(
                      ResolutionConstraint.of(
                          ResolutionConstraint.Type.ResolutionNamespace, model.getNamespace()),
                      ResolutionConstraint.of(
                          ResolutionConstraint.Type.ResolutionProject, model.getProjectName()));
              var runtime = lexical == null ? null : lexical.getService(RuntimeService.class);
              if (runtime == null) return null;
              ResourceSet requirements;
              try {
                requirements = runtime.resolveContextualizables(model.getComputation(), lexical);
              } catch (RuntimeException failure) {
                scope.warn(
                    "Contextualizer prerequisites unavailable for "
                        + model.getUrn()
                        + ": "
                        + failure.getMessage());
                return null;
              }
              if (requirements == null
                  || requirements.isEmpty()
                  || org.integratedmodelling.common.utils.Utils.Notifications.hasErrors(
                      requirements.getNotifications())) {
                scope.warn(
                    "Model "
                        + model.getUrn()
                        + " rejected during prerequisite preparation for "
                        + requested.getUrn()
                        + ": "
                        + (requirements == null
                            ? "no Runtime response"
                            : requirements.getNotifications()));
                return null;
              }
              if (!key.witness().equals(preparationScopeWitness(scope))
                  || !org.integratedmodelling.klab.runtime.language.ModelValidationGate.matches(
                      receipt, model, scope)) return null;
              return new PreparedCandidate(receipt, requirements);
            });
    return prepared != null
        && key.witness().equals(preparationScopeWitness(scope))
        && org.integratedmodelling.klab.runtime.language.ModelValidationGate.matches(
            prepared.receipt(), model, scope);
  }

  private org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding
      activeCollectiveReduction;

  private static final class ClassifierPhaseDeferred extends RuntimeException {
    ClassifierPhaseDeferred() {
      super(null, null, false, false);
    }
  }

  private int modelQueries;
  private final Map<ResourceTimePlanner.Key, ResourceTimePlanner.Selection> temporalSelections =
      new java.util.concurrent.ConcurrentHashMap<>();
  private int matchedModels;
  private boolean discoveryIncomplete;
  private final List<org.integratedmodelling.klab.api.services.runtime.Notification> discoveryNotifications = new ArrayList<>();
  boolean isDiscoveryIncomplete() { return discoveryIncomplete; }
  List<org.integratedmodelling.klab.api.services.runtime.Notification> discoveryNotifications() {
    return List.copyOf(discoveryNotifications);
  }

  boolean hasNoExplanatoryModel() {
    return !discoveryIncomplete && (modelQueries > 0 || strictTierZeroOnly) && matchedModels == 0;
  }

  static boolean isTierZeroMember(Observation observation, ContextScope scope) {
    var member = scope.getConstraint(ResolutionConstraint.Type.InstantiationTierZero, Number.class);
    return member != null && member.longValue() == observation.getId();
  }

  private double MINIMUM_WORTHWHILE_CONTRIBUTION = 0.15;
  private List<Notification> notifications = new ArrayList<>();

  private final boolean matchingResolutionHeads;
  private final boolean batchCandidateFiltering;

  public ResolutionCompiler(ResolverService service) {
    this(service, false, false);
  }

  ResolutionCompiler(ResolverService service, boolean matchingResolutionHeads,
      boolean batchCandidateFiltering) {
    this.resolutionCache.addVertex(RuntimeAsset.CONTEXT_ASSET);
    this.resolver = service;
    this.matchingResolutionHeads = matchingResolutionHeads;
    this.batchCandidateFiltering = batchCandidateFiltering;
  }

  /**
   * Entry point for observations at root level.
   *
   * @param observation
   * @param scope
   * @return
   */
  public ResolutionGraph resolve(Observation observation, ContextScope scope) {
    notifications.clear();
    if (observation != null) org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard.requireExecutable(observation.getObservable());
    strictTierZeroOnly = isTierZeroMember(observation, scope);
    profileCharacterization = PROFILE_CHARACTERIZATION && observation.getObservable() != null
        && observation.getObservable().getContextualization() == Contextualization.CHARACTERIZATION;
    long started = System.nanoTime();
    var semanticStart = org.integratedmodelling.common.services.client.SemanticCycleFacade.metrics();
    try (var validation =
        org.integratedmodelling.klab.runtime.language.ModelValidationGate.openSession();
        var candidates = resolver.openCandidateSession(scope)) {
      return resolveAttempt(observation, scope);
    } finally {
      temporalSelections.clear();
      valueOperands = null;
      activeValues.clear();
      long elapsed = System.nanoTime() - started;
      if (profileCharacterization || elapsed >= java.util.concurrent.TimeUnit.SECONDS.toNanos(1)) {
        var semanticEnd = org.integratedmodelling.common.services.client.SemanticCycleFacade.metrics();
        org.integratedmodelling.common.logging.Logging.INSTANCE.info(
            "Resolution attempt timing: total=" + elapsed / 1_000_000 + "ms"
                + ", semanticCalls=" + (semanticEnd.calls() - semanticStart.calls())
                + ", semanticTime=" + (semanticEnd.elapsedNanos() - semanticStart.elapsedNanos()) / 1_000_000 + "ms"
                + ", modelQueries=" + modelQueries);
      }
    }
  }

  private Observation rootRequest;

  private ResolutionGraph resolveAttempt(Observation observation, ContextScope scope) {
    rootRequest = observation;
    if (scope.isInterrupted()) return ResolutionGraph.empty();
    var contextGraph = ResolverService.getResolutionGraph(scope);
    if (contextGraph == null) {
      throw new KlabIllegalStateException(
          "Resolver context was not declared before starting observation resolution");
    }
    if (org.integratedmodelling.common.services.client.engine.TableObservation.isTable(observation.getObservable()))
      return resolveTable(observation, scope, contextGraph.createAttempt());
    var result = resolve(observation, scope, contextGraph.createAttempt());
    if (result.isEmpty()) {
      for (var diagnostic : notifications)
        result
            .getNotifications()
            .add(
                org.integratedmodelling.klab.api.services.runtime.Notification.error(
                    diagnostic.getMessage().toString()));
    }
    return result;
  }

  public List<Notification> getNotifications() {
    return notifications;
  }

  /** Explicit non-semantic terminal. Every port enters ordinary dependency resolution in this attempt. */
  private ResolutionGraph resolveTable(Observation observation, ContextScope scope, ResolutionGraph attempt) {
    var models = ResolutionConstraint.getPayload(scope, ResolutionConstraint.Type.Model,
        org.integratedmodelling.klab.api.lang.kim.KimModel.class);
    if (models.size() != 1 || !observation.getObservable().getUrn().equals(
        org.integratedmodelling.common.services.client.engine.TableObservation.PREFIX + models.getFirst().getUrn()))
      throw new IllegalArgumentException("A table observation requires its named model constraint");
    var submitted = models.getFirst();
    var definition = scope.getService(org.integratedmodelling.klab.api.services.ResourcesService.class)
        .retrieve(submitted.getUrn(), org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition.class, scope);
    if (definition == null || !submitted.getUrn().equals(definition.getUrn()))
      throw new IllegalArgumentException("Table model is unavailable: " + submitted.getUrn());
    var source = new org.integratedmodelling.common.services.client.engine.TableModel(definition);
    if (!source.matches(submitted)) throw new IllegalArgumentException("Submitted table model differs from its published definition");
    var ports = source.resolvePorts(scope);
    var model = new org.integratedmodelling.common.knowledge.ModelImpl();
    model.setUrn(definition.getUrn());
    model.setNamespace(definition.getNamespace());
    model.setProjectName(definition.getProjectName());
    model.setCoverage(observation.getGeometry());
    model.setType(org.integratedmodelling.klab.api.knowledge.Artifact.Type.VOID);
    model.getObservables().add(observation.getObservable());
    model.getDependencies().addAll(ports);
    var scale = GeometryRepository.INSTANCE.scale(observation.getGeometry(), scope);
    var root = attempt.createChild(observation, scale);
    var strategy = new org.integratedmodelling.klab.api.services.resolver.objects.ObservationStrategyImpl();
    strategy.setUrn("klab.table");
    var selected = root.createChild(strategy, scale);
    var terminal = selected.createChild(model, scale);
    var portNames = source.ports().stream().map(p -> p.aliases().getFirst()).toList();
    // The projected model selects only the terminal. Do not send it with each input query.
    var inherited = scope.getResolutionConstraints().stream().filter(c -> c.getType() != ResolutionConstraint.Type.Model)
        .toArray(ResolutionConstraint[]::new);
    var lexical = scope.withResolutionConstraints((ResolutionConstraint[]) null).withResolutionConstraints(inherited).withResolutionConstraints(
        ResolutionConstraint.of(ResolutionConstraint.Type.ResolutionNamespace, definition.getNamespace()),
        ResolutionConstraint.of(ResolutionConstraint.Type.ResolutionProject, definition.getProjectName()));
    for (int i = 0; i < ports.size(); i++) {
      if (scope.isInterrupted()) throw new java.util.concurrent.CancellationException("Table resolution cancelled");
      var child = resolve(ports.get(i), scale, terminal, lexical);
      if (child.isEmpty() || child.getCoverage() == null || !child.getCoverage().isRelevant())
        throw new IllegalStateException("Unresolved table input " + portNames.get(i) + ": " + ports.get(i).getUrn());
      terminal.merge(child, portNames.get(i));
    }
    selected.merge(terminal);
    root.merge(selected);
    root.tableModel = model;
    root.tablePlan = new org.integratedmodelling.common.services.client.engine.TableObservation.Plan(
        model.getUrn(), source.revision(), portNames);
    return root;
  }

  private Geometry getObservationGeometry(Observation observation, ContextScope scope) {

    var parent =
        scope.getContextObservation() == null
            ? RuntimeAsset.CONTEXT_ASSET
            : scope.getContextObservation();

    resolutionCache.addVertex(observation);
    resolutionCache.addVertex(parent);
    resolutionCache.addEdge(parent, observation);

    var geometry = observation.getGeometry();
    if (geometry == null) {
      if (SemanticType.isDependent(observation.getObservable().getSemantics().getType())
          && scope.getContextObservation() != null) {
        geometry = scope.getContextObservation().getGeometry();
      }
    }

    return geometry;
  }

  private ResolutionGraph resolve(
      Observation observation, ContextScope scope, ResolutionGraph parentGraph) {

    if (observation.getObservable().getContextualization() != null
        && observation.getObservable().getContextualization().modifiesExistingObservations()) {
      var geometry = observation.getGeometry();
      if (observation.getObservable().getContextualization() == Contextualization.CLASSIFICATION
          && (geometry == null || geometry.isEmpty())) {
        // Collective classification needs support, not a singular context observation.
        // The existing scope contract prefers an explicit geometry constraint, then context,
        // then the observer's PERCEIVES geometry (never its occupied geometry).
        geometry = ContextScope.getResolutionGeometry(scope);
      } else if (geometry == null && scope.getContextObservation() != null) {
        geometry = scope.getContextObservation().getGeometry();
      }
      if (geometry == null || geometry.isEmpty()) {
        if (observation.getObservable().getContextualization() == Contextualization.CLASSIFICATION)
          scope.warn("Classification requires geometry from the request, context or observer");
        return ResolutionGraph.empty();
      }
      return resolveOperation(
          observation.getObservable(),
          GeometryRepository.INSTANCE.scale(geometry, scope),
          parentGraph,
          scope);
    }
    return resolve(observation, scope, parentGraph, null);
  }

  /** Resolve a directive without querying or registering it as an observation. */
  private ResolutionGraph resolveOperation(
      Observable observable, Scale scale, ResolutionGraph parent, ContextScope scope) {
    return resolveOperation(observable, scale, parent, scope, null);
  }

  private ResolutionGraph resolveOperation(
      Observable observable,
      Scale scale,
      ResolutionGraph parent,
      ContextScope scope,
      Observable modelDependency) {
    if (scale == null || scale.isEmpty()) return ResolutionGraph.empty();
    if (observable.getContextualization() != Contextualization.CLASSIFICATION
        && scope.getContextObservation() == null) return ResolutionGraph.empty();
    var target = new OperationTarget(observable, scope.getContextObservation(), modelDependency);
    var result = parent.createChild(target, scale);
    // The existing Reasoner API accepts an observation-shaped request, not a runtime identity.
    var builder = new Observation.NaiveBuilder(observable, scope);
    builder.geometry(scale.as(Geometry.class));
    var probe = builder.make();
    for (var strategy :
        scope.getService(Reasoner.class).computeObservationStrategies(probe, scope)) {
      if (observable.getContextualization() == Contextualization.CLASSIFICATION) {
        var terminal =
            strategy.getOperations().isEmpty() ? null : strategy.getOperations().getLast();
        if (terminal == null
            || terminal.getType() != ObservationStrategy.Operation.Type.OBSERVE
            || !terminal.getInputs().containsKey("members")) continue;
      }
      var candidate = resolve(strategy, scale, result, scope, null);
      if (candidate.isEmpty()) continue;
      result.merge(candidate);
      if (result.getCoverage().isComplete()) return result;
    }
    return ResolutionGraph.empty();
  }

  private ResolutionGraph resolve(
      Observation observation,
      ContextScope scope,
      ResolutionGraph parentGraph,
      QueryMatch suppliedQuery) {
    org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard.requireExecutable(observation.getObservable());

    if (observation.getId() > 0
        && !org.integratedmodelling.klab.runtime.consequence.ConfigurationExplanation.requested(
            observation, scope)) {
      ScheduleNegotiationSupport.checkReuse(
          observation,
          parentGraph.scheduleRequest,
          GeometryRepository.INSTANCE.scale(observation.getGeometry()).getTime(),
          scope);
      return parentGraph;
    }

    var resolutionGeometry = getObservationGeometry(observation, scope);
    if (resolutionGeometry == null || resolutionGeometry.isEmpty()) {
      return ResolutionGraph.empty();
    }
    var scale =
        suppliedQuery == null
            ? GeometryRepository.INSTANCE.scale(resolutionGeometry, scope)
            : suppliedQuery.requestedScale();
    var query = suppliedQuery;
    if (query == null && observation.getMetadata() != null
        && Boolean.TRUE.equals(observation.getMetadata().get(ValueOperatorPlan.INPUT_REQUEST))) {
      // The owning Runtime already rejected a previous discovery. A remote graph query
      // has no receipt and must not reintroduce the old cohort or member quality.
      query = new QueryMatch(null, null, scale, null, Coverage.create(scale, 0));
    }
    if (query == null) {
      var observable = observation.getObservable();
      query = observable.getValueExpression() == null
          ? query(observable, scale, scope)
          : query(observable, scale, scope, observation.getMetadata().get(ValueOperatorPlan.RATE_KEY));
    }
    if (query.hasCoverage() && query.coverage().isComplete()) {
      ScheduleNegotiationSupport.checkReuse(
          query.reference(), parentGraph.scheduleRequest, scale.getTime(), scope);
      var ret = parentGraph.createChild(observation, scale);
      ret.addReference(query.reference(), query.coverage(), query.coveredScale());
      return ret;
    }

    var requested = observation.getObservable();
    boolean derived = requested.getValueExpression() != null;
    if (derived && (activeValues.size() >= org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard.MAX_DEPTH
        || !activeValues.add(requested.getUrn())))
      return valueFailure("Cycle or excessive nesting in " + activeValues + " -> " + requested.getUrn());
    try {
      return resolveUncovered(observation, scope, parentGraph, suppliedQuery, scale, query, derived);
    } finally {
      if (derived) activeValues.remove(requested.getUrn());
    }
  }

  private ResolutionGraph resolveUncovered(
      Observation observation, ContextScope scope, ResolutionGraph parentGraph,
      QueryMatch suppliedQuery, Scale scale, QueryMatch query, boolean derived) {
    var scaleToResolve = scale;
    if (query.hasCoverage()) {
      scaleToResolve = missingScale(scale, query.coveredScale());
      if (scaleToResolve == null || scaleToResolve.isEmpty()) {
        // An unrepresentable complement cannot turn reported partial coverage into success.
        scaleToResolve = scale;
      }
    }
    Coverage coverage = Coverage.create(scale, 0.0);
    for (var resolvable : parentGraph.getResolving(observation.getObservable(), scale)) {
      // Native detection is not an explanatory model for that same configuration. Ordinary
      // strategy tiers and their scientific precomputed models remain available below.
      if (org.integratedmodelling.klab.runtime.consequence.ConfigurationExplanation.requested(
          observation, scope)) continue;
      if (parentGraph.scheduleRequest != null
          || observation.getObservable().is(SemanticType.PROCESS)
          || observation.getObservable().is(SemanticType.EVENT)) {
        // A semantic/coverage cache entry alone cannot prove occurrence compatibility.
        if (!(resolvable.getFirst() instanceof Observation cached)) continue;
        ScheduleNegotiationSupport.checkReuse(
            cached, parentGraph.scheduleRequest, scale.getTime(), scope);
      }
      if (resolvable.getSecond().getGain() < MINIMUM_WORTHWHILE_CONTRIBUTION) {
        continue;
      }
      parentGraph.accept(resolvable.getFirst(), resolvable.getSecond());
      coverage.merge(resolvable.getSecond(), LogicalConnector.UNION);
      if (coverage.isComplete()) {
        break;
      }
    }

    if (coverage.isComplete()) {
      return parentGraph;
    }

    ResolutionGraph ret = parentGraph.createChild(observation, scale);
    if (query.hasCoverage()) {
      ret.addReference(query.reference(), query.coverage(), query.coveredScale());
    }
    scope =
        scope.withResolutionConstraints(
            ResolutionConstraint.of(
                ResolutionConstraint.Type.Provenance, Agent.create(AgentImpl.KLAB_AGENT_NAME)));

    if (observation.getContextualizationData() != null) {
      if (observation.getContextualizationData().getData() != null) {
        // TODO compile data in (inline contextualizer?), return
      } else if (observation.getContextualizationData().getAdapterId() != null) {
        // TODO validate and compile adapter call in (resource?), return
      }
    }

    List<ResolutionGraph> strategyGraphs = new ArrayList<>();
    var strategies =
        scope.getService(Reasoner.class).computeObservationStrategies(observation, scope).stream()
            .sorted(java.util.Comparator.comparingInt(ObservationStrategy::getRank))
            .toList();
    if (strategies.isEmpty()
        && suppliedQuery != null
        && !observation.getObservable().isOptional()) {
      scope.warn(
          "No observation strategy for dependency "
              + observation.getObservable().getUrn()
              + " (abstract="
              + observation.getObservable().isAbstract()
              + ")");
    }
    boolean inheritedBudget = automaticClassifiersAllowed;
    boolean inheritedStrictTier = strictTierZeroOnly;
    try {
      // Exhaust all precomputed rank-0 alternatives before any automatic classifier plan or
      // rank-1 native binding can be launched. A nested target cannot expand its ancestor's budget.
      for (int phase = 0; phase < (inheritedStrictTier ? 1 : 2); phase++) {
        strictTierZeroOnly = phase == 0 || inheritedStrictTier;
        // This singleton capability needs whole native support; it does not compose a deferred
        // parent with already accepted partial precomputed parent results.
        automaticClassifiersAllowed =
            !strictTierZeroOnly && inheritedBudget && ret.getResolvedCoverage() == 0;
        for (ObservationStrategy strategy : strategies) {
          if (phase == 0 && strategy.getRank() > 0) continue;
          if (strategy.getRank() > 0 && strategy.getDistributedQuality() != null) {
            if (derived || !automaticClassifiersAllowed || discoveryIncomplete
                || ret.hasPartialOutputAncestor() || scope.isInterrupted()) continue;
            var binding = strategy.getDistributedQuality();
            if (binding.contained()) {
              if (resolveProjection(strategy, observation, ret, scaleToResolve, scope)) return ret;
            } else if (observation == rootRequest && suppliedQuery == null && !query.hasCoverage()) {
              // A collection is a terminal result, never an ordinary scalar model input.
              ret.requireSemanticSnapshot(scope);
              ret.acceptMemberResult(scale, org.integratedmodelling.klab.api.knowledge.DistributedQualityPlan
                  .capture(binding, observation, scope, ret.semanticReasonerId(), ret.semanticRevision(),
                      ret.semanticFingerprint(), ret.semanticSessionId()));
              return ret;
            }
            continue;
          }
          if (derived && (strategy.getOperations().size() != 1
              || strategy.getOperations().getFirst().getType() != ObservationStrategy.Operation.Type.OBSERVE
              || !ValueOperatorPlan.compatible(observation.getObservable(),
                  strategy.getOperations().getFirst().getObservable()))) continue;
          var strategyResolution =
              resolve(
                  strategy,
                  scaleToResolve,
                  ret,
                  scope,
                  observation,
                  query.deferredAbsolute() && phase == 0 ? query : null);
          var cov = ret.checkCoverage(strategyResolution);
          if (!cov.isRelevant() || derived && !cov.isComplete()) continue;
          strategyGraphs.add(strategyResolution);
          ret.merge(strategyResolution);
          if (cov.isComplete()) return ret;
        }
        // A committed absolute answer remains legal for an implicit request. Prefer reusable
        // knowledge to recursive discovery, after all Tier-0 observer-specific attempts fail.
        if (phase == 0 && query.deferredAbsolute()) {
          ScheduleNegotiationSupport.checkReuse(
              query.reference(), parentGraph.scheduleRequest, scale.getTime(), scope);
          ret.addReference(query.reference(), query.coverage(), query.coveredScale());
          if (ret.getCoverage().isComplete()) return ret;
          scaleToResolve = missingScale(scale, query.coveredScale());
        }
      }
    } finally {
      automaticClassifiersAllowed = inheritedBudget;
      strictTierZeroOnly = inheritedStrictTier;
    }

    if (derived) return resolveValueInput(observation, scale, ret, scope);
    return ResolutionGraph.empty();
  }

  private ResolutionGraph valueFailure(String message) {
    var diagnostic = new Notification();
    diagnostic.setMessage(message);
    diagnostic.setLevel(org.integratedmodelling.klab.common.data.Level.WARNING);
    notifications.add(diagnostic);
    return ResolutionGraph.empty();
  }

  private ResolutionGraph resolveValueInput(
      Observation target, Scale scale, ResolutionGraph result, ContextScope scope) {
    var output = target.getObservable();
    var input = org.integratedmodelling.common.knowledge.ObservableImpl.valueInput(output);
    var strategy = new org.integratedmodelling.klab.api.services.resolver.objects.ObservationStrategyImpl();
    strategy.setNamespace("klab");
    strategy.setUrn("klab:value-input:" + output.getUrn());
    var transform = result.createChild(strategy, scale);
    if (output.getValueExpression().reduction() != null
        || output.getValueExpression().operations().stream().anyMatch(op ->
        op.operand().kind() == ValueExpression.Kind.OBSERVABLE)) {
      if (valueOperands == null) valueOperands = new ValueOperandPlanner();
      try {
        transform.valuePlan = valueOperands.plan(target, input, scale, transform, scope,
            strictTierZeroOnly, field -> resolve(field, scale, transform, scope));
        if (transform.valuePlan.selection() != null) transform.acceptMemberPresence(scale);
      } catch (org.integratedmodelling.klab.api.exceptions.KlabValidationException
          | IllegalArgumentException | UnsupportedOperationException rejected) {
        return valueFailure(output.getUrn() + " -> " + rejected.getMessage());
      }
    } else {
      var source = resolve(input, scale, transform, scope);
      if (source.isEmpty() || !source.getCoverage().isComplete()) return ResolutionGraph.empty();
      transform.valuePlan = new ValueOperatorPlan(
          output.getValueExpression(), org.integratedmodelling.klab.api.data.StorageScan.semantics(input),
          org.integratedmodelling.klab.api.data.StorageScan.semantics(output),
          org.integratedmodelling.klab.runtime.storage.StorageReads.valueOperatorRate(target));
      transform.merge(source, ValueOperatorPlan.INPUT);
    }
    result.merge(transform);
    return result;
  }

  ResolutionGraph resolve(
      ObservationStrategy observationStrategy,
      Scale scaleToCover,
      ResolutionGraph graph,
      ContextScope scope) {
    return resolve(observationStrategy, scaleToCover, graph, scope, null);
  }

  private ResolutionGraph resolve(
      ObservationStrategy observationStrategy,
      Scale scaleToCover,
      ResolutionGraph graph,
      ContextScope scope,
      Observation explainedObservation) {
    return resolve(observationStrategy, scaleToCover, graph, scope, explainedObservation, null);
  }

  private ResolutionGraph resolve(
      ObservationStrategy observationStrategy,
      Scale scaleToCover,
      ResolutionGraph graph,
      ContextScope scope,
      Observation explainedObservation,
      QueryMatch fallback) {
    var binding = observationStrategy.getContextBinding();
    if (strictTierZeroOnly && observationStrategy.getRank() > 0) return ResolutionGraph.empty();
    if (scope.isInterrupted()) return ResolutionGraph.empty();
    if (observationStrategy.getCollectiveSelection() != null)
      return resolveCollectiveSelection(
          observationStrategy, scaleToCover, graph, scope, explainedObservation);
    if (observationStrategy.getCollectiveReduction() != null)
      return resolveCollectiveReduction(
          observationStrategy, scaleToCover, graph, scope, explainedObservation);
    if (binding == null)
      return resolveStrategyBody(
          observationStrategy, scaleToCover, graph, scope, explainedObservation, fallback);
    if (observationStrategy.getRank() < 1
        || observationStrategy.getOperations().size() != 1
        || observationStrategy.getOperations().getFirst().getType()
            != ObservationStrategy.Operation.Type.OBSERVE
        || explainedObservation == null
        || !java.util.Objects.equals(
            binding.childObservable(), explainedObservation.getObservable().getUrn()))
      return ResolutionGraph.empty();
    String key =
        binding.contextId() + "|" + binding.childObservable() + "|" + observationStrategy.getUrn();
    if (activeContextBindings.size() >= 32 || !activeContextBindings.add(key)) {
      scope.warn("Recursive singular binding made no progress: " + key);
      return ResolutionGraph.empty();
    }
    try {
      binding.require(scope, observationStrategy.getOperations().getFirst().getObservable());
      if (!java.util.Objects.equals(
              binding.contextSupport(), Geometry.forTransport(scaleToCover).encode())
          || explainedObservation.getParentId() > 0
              && explainedObservation.getParentId() != binding.contextId())
        return ResolutionGraph.empty();
      var result =
          resolveStrategyBody(
              observationStrategy, scaleToCover, graph, scope, explainedObservation, fallback);
      binding.require(scope, observationStrategy.getOperations().getFirst().getObservable());
      return scope.isInterrupted() ? ResolutionGraph.empty() : result;
    } catch (IllegalStateException invalidBinding) {
      scope.warn(invalidBinding.getMessage());
      return ResolutionGraph.empty();
    } finally {
      activeContextBindings.remove(key);
    }
  }

  private ResolutionGraph activeSelectionNative;
  private Observable activeSelectionDomain;
  private org.integratedmodelling.klab.api.knowledge.CollectiveSelectionBinding
      activeSelectionQuery;

  /** All family operations share one finite native discovery graph and one enclosing attempt. */
  private ResolutionGraph resolveCollectiveSelection(
      ObservationStrategy strategy,
      Scale scale,
      ResolutionGraph graph,
      ContextScope scope,
      Observation request) {
    var binding = strategy.getCollectiveSelection();
    if (strategy.getRank() < 1
        || request == null
        || strictTierZeroOnly
        || !automaticClassifiersAllowed
        || graph.hasPartialOutputAncestor()) return ResolutionGraph.empty();
    var reasoner = scope.getService(Reasoner.class);
    var nativeMembers = reasoner.resolveObservable(binding.nativeMembers());
    if (nativeMembers == null) return ResolutionGraph.empty();
    String key = "select|" + binding.requested();
    if (activeContextBindings.size() >= 32 || !activeContextBindings.add(key))
      return ResolutionGraph.empty();
    var previousNative = activeSelectionNative;
    var previousDomain = activeSelectionDomain;
    try {
      binding.require(scope, request.getObservable(), scale);
      var result = graph.createChild(strategy, scale);
      ResolutionGraph nativePlan;
      var previousQuery = activeSelectionQuery;
      activeSelectionQuery = binding;
      try {
        nativePlan = resolve(nativeMembers, scale, result.withScheduleRequest(null), scope);
      } finally {
        activeSelectionQuery = previousQuery;
      }
      if (nativePlan.isEmpty() || !nativePlan.getCoverage().isComplete())
        return ResolutionGraph.empty();
      activeSelectionNative = nativePlan;
      activeSelectionDomain = nativeMembers;
      result.merge(nativePlan, "native");
      for (var syntax : binding.directives()) {
        if (scope.isInterrupted()) return ResolutionGraph.empty();
        var directive = reasoner.resolveObservable(syntax);
        if (directive == null
            || directive.getContextualization() != Contextualization.CLASSIFICATION)
          return ResolutionGraph.empty();
        var operation = resolveOperation(directive, scale, result, scope);
        if (operation.isEmpty() || !operation.getCoverage().isComplete())
          return ResolutionGraph.empty();
        result.merge(operation);
        result.selectionOperations.add((OperationTarget) operation.target());
      }
      binding.require(scope, request.getObservable(), scale);
      result.collectiveSelection = binding;
      result.selectionNative = nativePlan;
      return result;
    } catch (IllegalStateException failure) {
      scope.warn(failure.getMessage());
      return ResolutionGraph.empty();
    } finally {
      activeSelectionNative = previousNative;
      activeSelectionDomain = previousDomain;
      activeContextBindings.remove(key);
    }
  }

  private ResolutionGraph resolveCollectiveReduction(
      ObservationStrategy strategy,
      Scale scale,
      ResolutionGraph graph,
      ContextScope scope,
      Observation request) {
    var binding = strategy.getCollectiveReduction();
    if (strategy.getRank() < 1
        || strategy.getContextBinding() != null
        || request == null
        || strategy.getOperations().size() != 1
        || strategy.getOperations().getFirst().getType()
            != ObservationStrategy.Operation.Type.RESOLVE
        || !java.util.Objects.equals(
            binding.operand(), strategy.getOperations().getFirst().getObservable().getUrn()))
      return ResolutionGraph.empty();
    String key =
        "reduce|" + binding.context().contextId() + "|" + binding.context().childObservable();
    if (activeContextBindings.size() >= 32 || !activeContextBindings.add(key))
      return ResolutionGraph.empty();
    var previousReduction = activeCollectiveReduction;
    try {
      binding.require(scope, request.getObservable(), scale);
      activeCollectiveReduction = binding;
      var result = graph.createChild(strategy, scale);
      var members =
          resolve(
              strategy.getOperations().getFirst().getObservable(),
              scale,
              result.withScheduleRequest(null),
              scope);
      if (members.isEmpty() || !members.getCoverage().isComplete()) return ResolutionGraph.empty();
      var operand = strategy.getOperations().getFirst().getObservable();
      if (members.graph().vertexSet().stream()
          .filter(Model.class::isInstance)
          .map(Model.class::cast)
          .flatMap(model -> model.getObservables().stream())
          .anyMatch(
              output ->
                  output.getObserverSemantics() != null
                      && java.util.Objects.equals(
                          output.asConcept().getUrn(), operand.asConcept().getUrn()))) {
        scope.warn(
            "Collective reduction does not yet support observer-specific substantial discovery outputs");
        return ResolutionGraph.empty();
      }
      binding.require(scope, request.getObservable(), scale);
      result.merge(members, "members");
      return result;
    } catch (IllegalStateException failure) {
      scope.warn(failure.getMessage());
      return ResolutionGraph.empty();
    } finally {
      activeCollectiveReduction = previousReduction;
      activeContextBindings.remove(key);
    }
  }

  /** Reuse already ranked candidates and their admitted source snapshots. A mapper may
   * never compete against direct data or a native member's own producer. */
  private boolean resolveProjection(ObservationStrategy strategy, Observation request,
      ResolutionGraph graph, Scale scale, ContextScope scope) {
    var binding = strategy.getDistributedQuality();
    if (graph.projectionCandidates == null || scope.getContextObservation() == null
        || !Objects.equals(binding.quality(), request.getObservable().getUrn())) return false;
    for (var entry : graph.projectionCandidates.entrySet()) {
      var parent = graph.createChild(strategy, scale);
      var model = resolve(entry.getKey(), scale, parent, entry.getValue(), request,
          entry.getValue(), request.getObservable(), null);
      if (model.isEmpty() || !model.getCoverage().isComplete()) continue;
      var ports = model.memberQualityInputs.get(entry.getKey());
      if (ports == null || ports.size() != 1
          || !binding.members().equals(ports.values().iterator().next().request().members())) continue;
      model.projections = Map.of(entry.getKey(), binding);
      parent.merge(model);
      graph.merge(parent);
      return true;
    }
    return false;
  }

  private ResolutionGraph resolveStrategyBody(
      ObservationStrategy observationStrategy,
      Scale scaleToCover,
      ResolutionGraph graph,
      ContextScope scope,
      Observation explainedObservation,
      QueryMatch fallback) {
    var ret = graph.createChild(observationStrategy, scaleToCover);
    Map<String, ResolutionGraph> produced = new LinkedHashMap<>();
    // Named ports may request the same collective (e.g. both ends of a connection).
    // Share the producer within this strategy, before it exists in the runtime catalog.
    Map<String, ResolutionGraph> collectives = new LinkedHashMap<>();
    boolean namedPlan =
        observationStrategy.getOperations().stream().allMatch(o -> o.getId() != null);

    for (var operation : observationStrategy.getOperations()) {
      if (scope.isInterrupted()) return ResolutionGraph.empty();

      switch (operation.getType()) {
        case RESOLVE -> {
          var contextualizedScope =
              contextualizeScope(scope, operation.getObservable(), scaleToCover, graph);

          var observable = operation.getObservable();
          boolean share =
              observable.getSemantics().isCollective()
                  && (observable.getContextualization() == null
                      || !observable.getContextualization().modifiesExistingObservations());
          String key = observable.getUrn() + "|" + observable.getContextualization();
          var observableResolution = share ? collectives.get(key) : null;
          if (observableResolution == null)
            observableResolution =
                resolve(
                    operation.getObservable(),
                    contextualizedScope.getSecond(),
                    ret.withScheduleRequest(null),
                    contextualizedScope.getFirst());
          if (observableResolution.isEmpty() || !observableResolution.getCoverage().isComplete()) {
            return ResolutionGraph.empty();
          }
          if (share) collectives.put(key, observableResolution);
          if (namedPlan) {
            produced.put(operation.getId(), observableResolution);
            if (operation == observationStrategy.getOperations().getLast())
              ret.merge(observableResolution);
          } else ret.merge(observableResolution, operation.getId());
        }
        case OBSERVE -> {
          boolean acceptedModel = false;
          boolean preferSpecific =
              fallback != null
                  && java.util.Objects.equals(
                      operation.getObservable().asConcept().getUrn(),
                      fallback.reference().getObservable().asConcept().getUrn());
          // Each producer accumulates its own output coverage, independently of prerequisites.
          boolean exactProvider = DistributedQualityBinding.DIRECT_PROVIDER.equals(observationStrategy.getUrn());
          if (exactProvider && graph.distributedProviderAbsent) return ResolutionGraph.empty();
          var contextualizedScope =
              contextualizeScope(scope, operation.getObservable(), scaleToCover, exactProvider);
          var contextObservable =
              contextualizedScope.getFirst().getContextObservation() == null
                  ? null
                  : contextualizedScope
                      .getFirst()
                      .getContextObservation()
                      .getObservable()
                      .getSemantics();

          var planner = new ResourceTimePlanner(contextualizedScope.getSecond(), temporalSelections);
          ResourceTime.Remaining remaining = null;
          var contributions = new ArrayList<ResolutionGraph>();
          var candidatesForOutput = exactProvider
              ? queryModels(operation.getObservable(), contextObservable,
                  contextualizedScope.getFirst(), contextualizedScope.getSecond(), true)
              : queryModels(operation.getObservable(), contextObservable,
                  contextualizedScope.getFirst(), contextualizedScope.getSecond());
          if (exactProvider && candidatesForOutput.isEmpty() && !discoveryIncomplete)
            graph.distributedProviderAbsent = true;
          candidates:
          for (Model model : candidatesForOutput) {

            var proof = admissionReceipt(model);
            if (proof != null && !proof.pendingMemberQualities().isEmpty()
                && proof.pendingMemberQualities().stream().anyMatch(p -> p.quality().contains("each "))) {
              if (explainedObservation != null && operation.getObservable().getUrn()
                  .equals(explainedObservation.getObservable().getUrn())) {
                if (graph.projectionCandidates == null) graph.projectionCandidates = new LinkedHashMap<>();
                graph.projectionCandidates.putIfAbsent(model, contextualizedScope.getFirst());
              }
              continue;
            }
            if (preferSpecific
                && model.getObservables().stream()
                    .noneMatch(
                        output ->
                            output.getObserverSemantics() != null
                                && org.integratedmodelling.klab.runtime.ObserverResolution
                                        .preference(
                                            output,
                                            operation.getObservable(),
                                            contextualizedScope.getFirst())
                                    == 0)) continue;
            // Select strategies and models in the requesting context. Only the model's
            // computation/dependencies enter the substantial it explains; otherwise a
            // root substantial would incorrectly be its own context during model lookup.
            var modelScope = contextualizedScope.getFirst();
            if (explainedObservation != null
                && !explainedObservation.getObservable().is(SemanticType.EVENT)
                && SemanticType.isEnumerableSubstantial(
                    explainedObservation.getObservable().getSemantics().getType())
                && java.util.Objects.equals(
                    operation.getObservable().getUrn(),
                    explainedObservation.getObservable().getUrn())) {
              modelScope = modelScope.within(explainedObservation);
            }
            var modelResolution =
                resolve(
                    model,
                    contextualizedScope.getSecond(),
                    ret,
                    modelScope,
                    explainedObservation,
                    contextualizedScope.getFirst(),
                    operation.getObservable(), planner, proof);
            if (modelResolution.isEmpty()) continue;
            if (operation.getTransformationTarget() != null
                && !supportsTransformer(model, operation.getTransformationTarget(), modelResolution)) {
              scope.warn("Transformer requires a declared base input and compatible stages: "
                  + model.getUrn());
              continue;
            }
            for (var input : operation.getInputs().entrySet()) {
              var prerequisite = produced.get(input.getValue());
              if (prerequisite == null || prerequisite.isEmpty()) {
                scope.error("Unknown strategy graph input " + input.getValue());
                return ResolutionGraph.empty();
              }
              modelResolution.merge(prerequisite, input.getKey());
            }
            if (!modelResolution.resourcePlans.isEmpty()) {
              // Only direct, independently writable qualities can be composed by time.
              // Hold their graphs aside until every step has one producer.
              boolean direct = model.getComputation().size() == 1 && model.getDependencies().isEmpty()
                  && model.getObservables().size() == 1 && operation.getObservable().is(SemanticType.QUALITY)
                  && operation.getInputs().isEmpty() && operation.getTransformationTarget() == null
                  && modelResolution.processPlan == null && modelResolution.scheduleNegotiation == null;
              if (modelResolution.getResolvedCoverage() < 1.0) continue;
              if (direct) {
                if (remaining == null) remaining = new ResourceTime.Remaining(planner.request());
                var plan = modelResolution.resourcePlans.get(0);
                var claimed = remaining.claim(plan.selection());
                if (claimed.spans().isEmpty()) continue;
                modelResolution.resourcePlans = Map.of(0,
                    new ResourceTime.Plan(plan.invocation(), plan.declaration(), claimed));
                contributions.add(modelResolution);
                if (!remaining.complete()) continue;
                for (var contribution : contributions) ret.merge(contribution);
                acceptedModel = true;
                break;
              }
              for (var plan : modelResolution.resourcePlans.values()) {
                // A mosaic and its scalar actions run together at each step. Other pipelines
                // still need one selection for the entire observation.
                if (plan.selection().spans().size() != 1
                    && !ResourceTimePlanner.mosaicPipeline(model.getComputation())) continue candidates;
                var required = new ResourceTime.Remaining(planner.request());
                required.claim(plan.selection());
                if (!required.complete()) continue candidates;
              }
            }
            var cov = ret.checkCoverage(modelResolution);
            if (!cov.isRelevant()) {
              continue;
            }
            ret.merge(modelResolution, operation.getTransformationTarget());
            acceptedModel = true;
            if (cov.isComplete()) {
              break;
            }
          }

          if (!acceptedModel && remaining != null && !remaining.complete())
            scope.warn("Incomplete resource coverage. First missing instant (UTC ms) " + remaining.firstGap());
          // A REFERENCE is an input, not an output-value fill operator. Partial specific
          // computation cannot be declared complete by unioning absolute reference coverage.
          // Keep trying complete models; the outer phase can return the full absolute source.
          if (!acceptedModel
              && operation.getObservable().getContextualization()
                  == Contextualization.CLASSIFICATION
              && operation.getInputs().size() == 1
              && operation.getInputs().containsKey("members")) {
            // No model is needed to acknowledge existing member predicates. This is a checked
            // runtime operation, never an empty-dataflow success or a fabricated model admission.
            var members = produced.get(operation.getInputs().get("members"));
            if (members != null && !members.isEmpty() && members.getCoverage().isComplete()) {
              ret.merge(members, "members");
              ret.classificationChecks.add(observationStrategy);
              acceptedModel = true;
            }
          }
          if (!acceptedModel || !ret.getCoverage().isComplete()) {
            return ResolutionGraph.empty();
          }
          if (operation.getTransformationTarget() != null) {
            var base = produced.get(operation.getTransformationTarget());
            if (base == null
                || base.isEmpty()
                || !base.getCoverage().isComplete()
                || operation.getObservable().getContextualization()
                    != org.integratedmodelling.klab.api.knowledge.Contextualization
                        .TRANSFORMATION) {
              scope.error(
                  "Invalid transformation input graph " + operation.getTransformationTarget());
              return ResolutionGraph.empty();
            }
            // Attach the base only after the transformer has independently resolved. Its graph
            // name binds the transformer's INPUT parameter during dataflow compilation.
            ret.merge(base, operation.getTransformationTarget());
          }
          if (namedPlan && operation != observationStrategy.getOperations().getLast()) {
            scope.error("Intermediate observe producers require graph composition support");
            return ResolutionGraph.empty();
          }
        }
        case APPLY -> {
          if (operation.getType()
                  == org.integratedmodelling.klab.api.knowledge.ObservationStrategy.Operation.Type
                      .APPLY
              && !operation.getContextualizables().isEmpty()) {
            /**
             * We ask the runtime to resolve all the contextualizables as a single operation. This
             * will enable using anything that's supported natively in the runtime as well as using
             * the resources service to locate and install any needed components or resources.
             *
             * <p>The strategy goes in the graph so there is no need for further storage of the
             * contextualizers.
             */
            var runtime = scope.getService(RuntimeService.class);
            ResourceSet requirements =
                runtime.resolveContextualizables(operation.getContextualizables(), scope);

            if (requirements == null) {
              scope.error(
                  "Runtime returned no contextualizer resolution; check that the Runtime and "
                      + "Resolver services use compatible API versions");
              return ResolutionGraph.empty();
            }
            if (requirements.isEmpty()) {
              return ResolutionGraph.empty();
            }

            try {
              checkResourceProfiles(requirements, operation.getObservable());
              var plans = new ResourceTimePlanner(scaleToCover, temporalSelections).stages(
                  operation.getContextualizables(), requirements, scope, false);
              if (!plans.isEmpty()) {
                if (observationStrategy.getOperations().size() != 1
                    || operation.getContextualizables().size() != 1
                    || explainedObservation == null || !explainedObservation.getObservable().is(SemanticType.QUALITY)
                    || plans.get(0).invocation() == null)
                  throw new IllegalArgumentException("A dated APPLY must directly supply a single quality");
                ret.acceptResource(scaleToCover, plans.get(0));
              }
            } catch (RuntimeException unavailable) {
              scope.warn(unavailable.getMessage());
              return ResolutionGraph.empty();
            }
            updateServiceInfo(requirements, ret, scope);
            ret.setDependencies(Utils.Resources.merge(ret.getDependencies(), requirements));
          }
        }
      }
    }

    return ret;
  }

  /*
   * Retrieve any missing service info from the runtime so that the dataflow compiler
   * can analyze the prototype and link arguments as required.
   */
  private void updateServiceInfo(
      ResourceSet requirements, ResolutionGraph ret, ContextScope scope) {

    for (var resource : requirements.getResults()) {
      if (resource.getKnowledgeClass() == KlabAsset.KnowledgeClass.SERVICE_IMPLEMENTATION) {
        var serviceInfo = ret.getServiceInfo(resource.getResourceUrn());
        if (serviceInfo == null) {
          serviceInfo =
              scope
                  .getService(RuntimeService.class)
                  .getServiceInfo(resource.getResourceUrn(), scope);
          if (serviceInfo != null) {
            ret.addServiceInfo(resource.getResourceUrn(), serviceInfo);
          } // null should never happen
        }
      }
    }
  }

  /**
   * TODO the resolution must also check any geometry constraints that come with the
   * contextualizables, taken from function and adapter specs. These probably should come along with
   * the ResourceSet results.
   *
   * @param model
   * @param scaleToCover
   * @param graph
   * @param scope
   * @return
   */
  private ResolutionGraph resolve(
      Model model, Scale scaleToCover, ResolutionGraph graph, ContextScope scope) {
    return resolve(
        model,
        scaleToCover,
        graph,
        scope,
        null,
        scope,
        model.getObservables().isEmpty() ? null : model.getObservables().getFirst(), null);
  }

  private ResolutionGraph resolve(
      Model model,
      Scale scaleToCover,
      ResolutionGraph graph,
      ContextScope scope,
      Observation occurrentObservation,
      ContextScope selectionScope,
      Observable selectedRequest, ResourceTimePlanner planner) {
    return resolve(model, scaleToCover, graph, scope, occurrentObservation, selectionScope,
        selectedRequest, planner, admissionReceipt(model));
  }

  private ResolutionGraph resolve(
      Model model,
      Scale scaleToCover,
      ResolutionGraph graph,
      ContextScope scope,
      Observation occurrentObservation,
      ContextScope selectionScope,
      Observable selectedRequest, ResourceTimePlanner planner,
      org.integratedmodelling.klab.runtime.language.ModelValidationGate.AdmissionReceipt admitted) {

    if (model.isLearningModel())
      throw new IllegalArgumentException("Learning models require an explicit training operation");
    if (model.getNamespace() != null && !model.getNamespace().isBlank()) {
      if (admitted == null
          || !java.util.Objects.equals(
              admitted.executableHash(),
              org.integratedmodelling.klab.runtime.language.ModelValidationGate.executableHash(
                  model))
          || admitted.knowledgeRevision() != graph.semanticRevision()
          || !java.util.Objects.equals(admitted.reasonerId(), graph.semanticReasonerId())) {
        scope.warn("Named model lacks its original stable source admission: " + model.getUrn());
        return ResolutionGraph.empty();
      }
      graph.admitModel(model, admitted);
    }
    var ret = graph.createChild(model, scaleToCover);
    org.integratedmodelling.klab.api.digitaltwin.ProcessPlan processPlan;
    try {
      processPlan = ProcessModelBindings.analyze(model, scope);
    } catch (org.integratedmodelling.klab.api.exceptions.KlabValidationException rejected) {
      scope.warn(
          "Rejected occurrence bindings in " + model.getUrn() + ": " + rejected.getMessage());
      return ResolutionGraph.empty();
    }
    ret.processPlan = processPlan;

    // Model lookup is performed in the requesting scope. For a root substantial,
    // only computation/dependencies enter the explained observation; preserve that
    // explicit internal transition without treating arbitrary contexts as equivalent.
    var originalScope = selectionScope;
    var prepared = preparedCandidate(model, originalScope);
    if (prepared == null && hasPreparedModel(model)) {
      scope.warn("Context changed after model prerequisite preparation: " + model.getUrn());
      return ResolutionGraph.empty();
    }
    if (prepared != null
        && (!org.integratedmodelling.klab.runtime.language.ModelValidationGate.matches(
                prepared.receipt(), model, originalScope)
            || !org.integratedmodelling.klab.runtime.language.ModelValidationGate.sameSnapshot(
                prepared.receipt(), admitted))) {
      scope.warn("Model changed after contextualizer prerequisite preparation: " + model.getUrn());
      return ResolutionGraph.empty();
    }

    if (prepared != null
        && (scope != selectionScope
            || !preparationScopeWitness(scope).equals(preparationScopeWitness(selectionScope)))) {
      // The existing root-substantial path deliberately enters the explained subject.
      // Resource prerequisites may depend on this scope: prepare there independently,
      // never transfer the requesting context's ResourceSet or contextual eligibility.
      var selectionPreparation = prepared;
      if (!prepareCandidate(model, selectedRequest, scope)) return ResolutionGraph.empty();
      prepared = preparedCandidate(model, scope);
      var computationAdmission =
          org.integratedmodelling.klab.runtime.language.ModelValidationGate
              .validatedPreparableAdmission(model, scope, selectedRequest);
      if (prepared == null
          || !org.integratedmodelling.klab.runtime.language.ModelValidationGate.sameSnapshot(
              selectionPreparation.receipt(), computationAdmission)
          || !org.integratedmodelling.klab.runtime.language.ModelValidationGate.sameSnapshot(
              prepared.receipt(), computationAdmission)) return ResolutionGraph.empty();
    }

    scope =
        scope.withResolutionConstraints(
            ResolutionConstraint.of(
                ResolutionConstraint.Type.ResolutionNamespace, model.getNamespace()),
            ResolutionConstraint.of(
                ResolutionConstraint.Type.ResolutionProject, model.getProjectName()));

    // check that all contextualizers are supported
    var runtime = scope.getService(RuntimeService.class);
    ResourceSet requirements =
        prepared == null
            ? runtime.resolveContextualizables(model.getComputation(), scope)
            : prepared.requirements();

    if (requirements == null) {
      scope.error(
          "Runtime returned no contextualizer resolution for model ",
          model.getUrn(),
          "; check that the Runtime and Resolver services use compatible API versions");
      return ResolutionGraph.empty();
    }
    if (requirements.isEmpty()) {
      return ResolutionGraph.empty();
    }

    try {
      if (!model.getObservables().isEmpty())
        checkResourceProfiles(requirements, model.getObservables().getFirst());
      ret.resourcePlans = (planner == null ? new ResourceTimePlanner(scaleToCover) : planner)
          .stages(model.getComputation(), requirements, scope, planner != null);
    } catch (RuntimeException unavailable) {
      scope.warn("Cannot bind resource for " + model.getUrn() + ": " + unavailable.getMessage());
      return ResolutionGraph.empty();
    }

    updateServiceInfo(requirements, ret, scope);
    if (selectedRequest != null && selectedRequest.is(SemanticType.QUALITY)
        && model.getObservables().size() > 1) {
      for (var computation : model.getComputation()) {
        var call = computation.getServiceCall();
        var prototype = call == null ? null : ret.getServiceInfo(call.getUrn());
        if (prototype == null || prototype.listOutputs().size() <= 1) continue;
        try {
          org.integratedmodelling.klab.runtime.language.InitializationOutputs.fromModel(
              model, selectedRequest, prototype);
        } catch (IllegalArgumentException invalid) {
          scope.warn("Rejected initialization outputs in " + model.getUrn() + ": " + invalid.getMessage());
          return ResolutionGraph.empty();
        }
      }
    }
    try {
      ret.scheduleNegotiation =
          ScheduleNegotiationSupport.negotiate(model, ret, scope, scaleToCover.getTime());
    } catch (org.integratedmodelling.klab.api.exceptions.KlabValidationException rejected) {
      scheduleRejected(model, ret.scheduleRequest, rejected, scope);
      return ResolutionGraph.empty();
    }
    ret.setDependencies(Utils.Resources.merge(requirements, ret.getDependencies()));

    /*
    resolve all dependencies
     */
    //    boolean complete = model.getDependencies().isEmpty();
    List<Pair<ResolutionGraph, String>> modelGraphs = new ArrayList<>();
    var inputs = new ArrayList<>(model.getDependencies());
    if (processPlan != null) {
      for (var binding : processPlan.bindings()) {
        if (!binding.dependency()
            && binding.effect()
                != org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.Effect.CREATED)
          inputs.add(binding.observable());
      }
    }
    for (int dependencyIndex = 0; dependencyIndex < inputs.size(); dependencyIndex++) {
      final int sourceDependencyIndex = dependencyIndex;
      var dependency = inputs.get(dependencyIndex);
      var binding =
          processPlan == null ? null : processPlan.binding(ProcessModelBindings.name(dependency));
      // An epiphenomenon is a transition output, never an observation/INIT prerequisite.
      if (binding != null
          && binding.effect()
              == org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.Effect.CREATED) continue;

      ResolutionGraph dependencyResolution;
      try {
        var pendingMember =
            ret.admission(model) == null
                ? null
                : ret.admission(model).pendingMemberQualities().stream()
                    .filter(p -> p.dependencyIndex() == sourceDependencyIndex)
                    .findFirst()
                    .orElse(null);
        if (pendingMember != null) {
          // Expected result kind is a complete native collection, not an ordinary Observation.
          // No direct-view Tier-0 provider exists yet; Tier-1 discovery reuses native per-member
          // Tier-0 normally.
          if (!planMemberQualityInput(model, dependency, sourceDependencyIndex, ret, scope))
            return ResolutionGraph.empty();
          continue;
        }
        if (planCollectiveClassification(
            model, dependency, sourceDependencyIndex, scaleToCover, ret, scope)) continue;
        if (planClassifiedDependency(
            model, dependency, sourceDependencyIndex, scaleToCover, ret, scope)) continue;
        var dependencyScope = scope;
        var primary = model.getObservables().getFirst();
        if (dependency.is(SemanticType.QUALITY)
            && (primary.is(SemanticType.PROCESS)
                || primary.is(SemanticType.EVENT) && !primary.getSemantics().isCollective())) {
          var context = scope.getContextObservation();
          var bearer =
              org.integratedmodelling.klab.runtime.language.OccurrentSemantics.bearer(
                  dependency,
                  primary,
                  context == null ? null : context.getObservable(),
                  scope.getService(Reasoner.class));
          if (bearer == org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.Bearer.OCCURRENT) {
            if (occurrentObservation == null)
              throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
                  "Missing occurrence observation for " + dependency.getUrn());
            dependencyScope = scope.within(occurrentObservation);
          }
        }
        var requestedSchedule =
            dependency.is(SemanticType.PROCESS)
                ? org.integratedmodelling.klab.api.digitaltwin.OccurrenceSchedule.fromDependency(
                    dependency.getAnnotations())
                : null;
        var request =
            requestedSchedule == null
                ? null
                : new org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.Request(
                    model.getUrn(),
                    ProcessModelBindings.name(dependency),
                    dependency.getUrn(),
                    requestedSchedule);
        var dependencyGraph = ret.withScheduleRequest(request);
        dependencyResolution =
            dependency.getContextualization() != null
                    && dependency.getContextualization().modifiesExistingObservations()
                ? resolveOperation(
                    dependency, scaleToCover, dependencyGraph, dependencyScope, dependency)
                : resolve(
                    dependency, scaleToCover, dependencyGraph, dependencyScope,
                    binding != null && binding.effect() == ProcessPlan.Effect.AFFECTED);
      } catch (ClassifierPhaseDeferred deferred) {
        return ResolutionGraph.empty();
      } catch (org.integratedmodelling.klab.api.exceptions.KlabValidationException rejected) {
        scheduleRejected(model, ret.scheduleRequest, rejected, scope);
        return ResolutionGraph.empty();
      }

      // FIXME if the dep is on a collective, the geom of the obs will be the observer's and this
      //  will be irrelevant 00 FIXME HERE - dependencyResolution.targetCoverage merges to
      // insufficient the FIRST time only
      var cov = ret.checkCoverage(dependencyResolution);
      if (!cov.isRelevant()) {
        if (dependency.isOptional()) {
          continue;
        } else {
          scope.warn(
              "Model "
                  + model.getUrn()
                  + " rejected: mandatory dependency "
                  + dependency.getUrn()
                  + " has no relevant resolution coverage");
          return ResolutionGraph.empty();
        }
      }
      modelGraphs.add(Pair.of(dependencyResolution, dependency.getStatedName()));
    }

    for (var modelGraph : modelGraphs) {
      ret.merge(modelGraph.getFirst(), modelGraph.getSecond());
    }

    return ret;
  }

  private boolean planMemberQualityInput(
      Model model, Observable dependency, int index, ResolutionGraph graph, ContextScope scope) {
    var receipt = graph.admission(model);
    if (receipt == null
        || !org.integratedmodelling.klab.runtime.language.ModelValidationGate.matches(
            receipt, model, scope)) return false;
    var pending =
        receipt.pendingMemberQualities().stream()
            .filter(p -> p.dependencyIndex() == index)
            .findFirst()
            .orElse(null);
    if (pending == null
        || !Objects.equals(pending.quality(), dependency.getUrn())
        || !Objects.equals(pending.port(), dependency.getStatedName())
        || model.getComputation().size() != 1
        || model.getComputation().getFirst().getServiceCall() == null) return false;
    var resources =
        scope.getService(org.integratedmodelling.klab.api.services.ResourcesService.class);
    var saved =
        resources == null
            ? null
            : resources.retrieve(
                model.getNamespace(),
                org.integratedmodelling.klab.api.lang.kim.KimNamespace.class,
                scope);
    var source =
        saved == null
            ? null
            : saved.getStatements().stream()
                .filter(
                    s ->
                        s instanceof org.integratedmodelling.klab.api.lang.kim.KimModel
                            && model.getUrn().equals(s.getUrn()))
                .map(org.integratedmodelling.klab.api.lang.kim.KimModel.class::cast)
                .findFirst()
                .orElse(null);
    if (source == null || index >= source.getDependencies().size()) return false;
    var occurrence = source.getDependencies().get(index);
    if (org.integratedmodelling.klab.runtime.language.ModelValidationGate.explicitMemberInherent(
                occurrence)
            == null
        || !Objects.equals(occurrence.getUrn(), pending.sourceObservable())
        || !Objects.equals(occurrence.getFormalName(), pending.port())) return false;
    var runtime = scope.getService(org.integratedmodelling.klab.api.services.RuntimeService.class);
    if (runtime == null
        || !runtime.supportsMemberQualityInput(
            model.getComputation().getFirst().getServiceCall(), pending.port(), scope))
      return false;
    var context = scope.getContextObservation();
    var reasoner = scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);
    boolean projection = occurrence.getSemantics().getInherent().isCollective();
    if (projection
        ? !org.integratedmodelling.klab.api.knowledge.SingularContextBinding.spatialMember(context)
        : !org.integratedmodelling.klab.api.knowledge.SingularContextBinding.eligible(context))
      return false;
    graph.requireSemanticSnapshot(scope);
    var nativeBearer = reasoner.resolveConcept(pending.nativeBearer());
    var members =
        nativeBearer == null
            ? null
            : reasoner.resolveObservable(nativeBearer.collective().getUrn());
    if (members == null || members.isAbstract() || !members.getSemantics().isCollective())
      return false;
    var container =
        new org.integratedmodelling.klab.api.knowledge.SingularContextBinding(
            context.getId(),
            context.getUrn(),
            context.getObservable().getUrn(),
            Geometry.forTransport(context.getGeometry()).encode(),
            pending.quality(),
            graph.semanticReasonerId(),
            graph.semanticRevision(),
            graph.semanticFingerprint(),
            graph.semanticSessionId());
    var request =
        new org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityRequest(
            container,
            members.getUrn(),
            pending.quality(),
            null,
            scope.getResolutionConstraints() == null
                ? List.of()
                : List.copyOf(scope.getResolutionConstraints()));
    var plan =
        new org.integratedmodelling.klab.api.services.runtime.MemberQualityInputPlan(
            model.getUrn(),
            model.getNamespace(),
            receipt.sourceVersion(),
            receipt.sourceHash(),
            index,
            pending.port(),
            pending.sourceObservable(),
            request);
    var prior =
        graph
            .memberQualityInputs
            .computeIfAbsent(model, ignored -> new java.util.LinkedHashMap<>())
            .putIfAbsent(pending.port(), plan);
    if (prior != null && !prior.equals(plan)) return false;
    graph.requireSemanticSnapshot(scope);
    return org.integratedmodelling.klab.runtime.language.ModelValidationGate.matches(
        receipt, model, scope);
  }

  /** Keep saved selector syntax authoritative; runtime URNs use canonical declarations. */
  static org.integratedmodelling.klab.api.lang.kim.CollectiveClassification.Plan
      prepareCollectiveDependencySource(
          Model model,
          Observable dependency,
          int index,
          ResourcesService resources,
          Reasoner reasoner,
          ContextScope scope) {
    org.integratedmodelling.klab.api.lang.kim.KimObservable source;
    boolean savedSource = model.getNamespace() != null && !model.getNamespace().isBlank();
    if (savedSource) {
      var saved =
          resources.retrieve(
              model.getNamespace(),
              org.integratedmodelling.klab.api.lang.kim.KimNamespace.class,
              scope);
      var authored =
          saved == null
              ? null
              : saved.getStatements().stream()
                  .filter(
                      s ->
                          s instanceof org.integratedmodelling.klab.api.lang.kim.KimModel
                              && Objects.equals(s.getUrn(), model.getUrn()))
                  .map(org.integratedmodelling.klab.api.lang.kim.KimModel.class::cast)
                  .findFirst()
                  .orElse(null);
      if (authored == null || index >= authored.getDependencies().size())
        throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
            "Missing selected collective dependency source");
      source = authored.getDependencies().get(index);
    } else source = resources.declareObservable(dependency.getUrn());
    var prepared =
        org.integratedmodelling.klab.api.lang.kim.CollectiveClassification.prepare(
            source, resources::declareConcept);
    if (prepared == null) return null;
    if (savedSource) {
      var canonical = reasoner.declareObservable(source);
      if (canonical == null
          || canonical.getSemantics() == null
          || canonical.is(SemanticType.NOTHING)
          || !org.integratedmodelling.klab.runtime.language.DependencyContract.matches(
              canonical, dependency)
          || source.isOptional() != dependency.isOptional())
        throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
            "Collective dependency differs from saved authored occurrence");
    }
    return prepared;
  }

  /** Qualified collective inputs classify the same native cohort, without quality expansion. */
  boolean planCollectiveClassification(
      Model model,
      Observable dependency,
      int index,
      Scale scale,
      ResolutionGraph graph,
      ContextScope scope) {
    boolean qualifiedMembers = !dependency.is(SemanticType.PREDICATE);
    if (qualifiedMembers) {
      var meaning = dependency.getSemantics();
      if (!meaning.isCollective() || !SemanticType.isEnumerableSubstantial(meaning.getType())) return false;
      // A single atomic name after "each" has no authored classifier. Avoid a Resources
      // namespace lookup for plain collective dependencies in the model-port loop.
      String urn = meaning.getUrn();
      if (urn != null && urn.indexOf(':') >= 0 && urn.indexOf(' ', urn.startsWith("each ") ? 5 : 0) < 0)
        return false;
    }
    var resources = scope.getService(ResourcesService.class);
    if (resources == null) return false;
    var reasoner = scope.getService(Reasoner.class);
    var prepared =
        prepareCollectiveDependencySource(model, dependency, index, resources, reasoner, scope);
    if (prepared == null) return false;
    var nativeMembers = reasoner.declareObservable(prepared.members());
    if (nativeMembers == null || nativeMembers.isAbstract() || nativeMembers.isGeneric())
      throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
          "Collective classification has no concrete native member domain");
    for (var syntax : prepared.directives()) {
      var directive = reasoner.declareObservable(syntax);
      if (directive == null || directive.getContextualization() != Contextualization.CLASSIFICATION)
        throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
            "Invalid collective classification directive");
      var plan = resolveOperation(directive, scale, graph, scope, dependency);
      if (plan.isEmpty() || !plan.getCoverage().isComplete())
        throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
            "Collective classification has no complete plan");
      if (qualifiedMembers) {
        // The qualified form is also an observation input. Bind the exact producer already
        // owned by the classification plan; resolving it again would duplicate instantiation.
        var producers = new java.util.LinkedHashMap<Long, Observation>();
        for (var edge : plan.graph().edgeSet()) {
          if (!"members".equals(edge.localName)) continue;
          var target = plan.graph().getEdgeTarget(edge);
          var producer =
              target instanceof Observation observation
                  ? observation
                  : target instanceof Observable observable
                          && Objects.equals(observable.getUrn(), nativeMembers.getUrn())
                      ? plan.getResolved(edge.observationId)
                      : null;
          if (producer != null
              && Objects.equals(producer.getObservable().getUrn(), nativeMembers.getUrn()))
            producers.put(producer.getId(), producer);
        }
        if (producers.size() != 1)
          throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
              "Qualified classification requires one native member producer");
        var producer = producers.values().iterator().next();
        var complete =
            Coverage.create(scale, 0)
                .merge(
                    Coverage.create(GeometryRepository.INSTANCE.scale(producer.getGeometry()), 1),
                    LogicalConnector.UNION)
                .isComplete();
        var partial =
            plan.graph().containsVertex(producer)
                && plan.graph().outgoingEdgesOf(producer).stream()
                    .anyMatch(edge -> plan.graph().getEdgeTarget(edge) instanceof Observable);
        graph.merge(plan);
        if (!complete || partial) {
          // Expose the existing native cohort query contract, not the missing-fragment producer.
          // Runtime refreshes this read-only reference after all classification dependencies ran.
          var view =
              new Observation.NaiveBuilder(nativeMembers, scope)
                  .geometry(scale.as(Geometry.class))
                  .query()
                  .metadata(
                      org.integratedmodelling.klab.api.services.runtime.Actuator
                          .COMPLETE_COHORT_REFERENCE,
                      true)
                  .metadata(
                      org.integratedmodelling.klab.api.services.runtime.Actuator
                          .COMPLETE_COHORT_OPERATION,
                      directive.getUrn())
                  .build();
          graph.merge(graph.createReference(nativeMembers, view), dependency.getStatedName());
        } else
          graph.merge(graph.createReference(nativeMembers, producer), dependency.getStatedName());
      } else graph.merge(plan, dependency.getStatedName());
    }
    return true;
  }

  /** Freeze and plan classifier work; this method performs no Runtime mutation or execution. */
  private boolean planClassifiedDependency(
      Model model,
      Observable dependency,
      int index,
      Scale scale,
      ResolutionGraph graph,
      ContextScope scope) {
    var resources =
        scope.getService(org.integratedmodelling.klab.api.services.ResourcesService.class);
    if (resources == null) return false;
    String namespace = model.getNamespace();
    long version = -1;
    String fingerprint = null;
    org.integratedmodelling.klab.api.lang.kim.KimObservable parsed;
    if (namespace != null && !namespace.isBlank()) {
      var saved =
          resources.retrieve(
              namespace, org.integratedmodelling.klab.api.lang.kim.KimNamespace.class, scope);
      if (saved == null)
        throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
            "Missing selected model source");
      var authored =
          saved.getStatements().stream()
              .filter(
                  statement ->
                      statement instanceof org.integratedmodelling.klab.api.lang.kim.KimModel
                          && Objects.equals(statement.getUrn(), model.getUrn()))
              .map(org.integratedmodelling.klab.api.lang.kim.KimModel.class::cast)
              .findFirst()
              .orElseThrow();
      if (index >= authored.getDependencies().size()) return false;
      parsed = authored.getDependencies().get(index);
      if (!org.integratedmodelling.klab.runtime.language.DependencyContract.matches(
              scope.getService(Reasoner.class).declareObservable(parsed), dependency)
          || parsed.isOptional() != dependency.isOptional())
        throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
            "Selected dependency differs from saved authored occurrence");
      version = saved.getLastUpdateTimestamp();
      fingerprint = org.integratedmodelling.common.utils.Utils.Json.asString(saved);
    } else parsed = resources.declareObservable(dependency.getUrn());
    if (!(parsed
        instanceof org.integratedmodelling.klab.api.lang.kim.impl.KimObservableImpl implementation))
      return false;
    var source =
        new org.integratedmodelling.klab.api.lang.kim.impl.KimObservableImpl(implementation);
    var prepared =
        org.integratedmodelling.klab.api.lang.kim.DependencyExpansion.prepare(
            source, resources::declareConcept);
    if (prepared.requests().isEmpty()) return false;
    if (!automaticClassifiersAllowed || graph.hasPartialOutputAncestor())
      throw new ClassifierPhaseDeferred();
    if (namespace == null || namespace.isBlank())
      throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
          "Classifier dependency continuation requires exact saved model source");
    if (scope.getContextObservation() == null
        || scope.getContextObservation().getId() <= 0
        || scope.getContextObservation().getObservable().getSemantics().isCollective())
      throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
          "Classifier dependency requires an already observed singular native context");
    var reasoner = scope.getService(Reasoner.class);
    var caps = reasoner.capabilities(scope);
    if (!(caps instanceof Reasoner.Capabilities commitment)
        || commitment.getKnowledgeRevision() < 0)
      throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
          "Classifier dependency requires an accepted semantic commitment");
    var operations = new LinkedHashMap<List<String>, OperationTarget>();
    var plans = new ArrayList<ResolutionGraph>();
    String recursionKey =
        model.getUrn()
            + "/"
            + index
            + "/"
            + scope.getContextObservation().getId()
            + "/"
            + scale.encode();
    if (activeClassifierDependencies.size() >= 64
        || !activeClassifierDependencies.add(recursionKey))
      throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
          "Recursive classifier producer dependency: " + recursionKey);
    try {
      for (var request : prepared.requests()) {
        var path = request.identity().path();
        boolean directAttribute =
            dependency.is(org.integratedmodelling.klab.api.knowledge.SemanticType.QUALITY)
                && path.size() == 3
                && path.get(0).equals("semantics")
                && path.get(1).equals("traits")
                && request
                    .declaration()
                    .is(org.integratedmodelling.klab.api.knowledge.SemanticType.ATTRIBUTE);
        boolean bearerAttribute =
            path.size() == 4
                && path.get(0).equals("semantics")
                && path.get(1).equals("inherent")
                && (path.get(2).equals("traits") || path.get(2).equals("roles"));
        if (!directAttribute && !bearerAttribute)
          throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
              "Unsupported classifier dependency occurrence " + path);
        var bearer = request.originalObservable().getSemantics().getInherent();
        if (bearer == null || bearer.getName() == null || bearer.getObservable() != null)
          throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
              "Classifier dependency requires a named native bearer");
        var member = resources.declareConcept(bearer.getName());
        if (!(member
            instanceof org.integratedmodelling.klab.api.lang.kim.impl.KimConceptImpl memberSyntax))
          throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
              "Missing native member syntax");
        var collective = memberSyntax.mapSyntax(node -> {});
        collective.setCollective(true);
        collective.finalizeDefinition();
        var predicate =
            (org.integratedmodelling.klab.api.lang.kim.impl.KimConceptImpl) request.declaration();
        var directive = predicate.mapSyntax(node -> {});
        directive.setInherent(collective);
        directive.finalizeDefinition();
        var syntax = new org.integratedmodelling.klab.api.lang.kim.impl.KimObservableImpl();
        syntax.setSemantics(directive);
        var declared = reasoner.declareObservable(syntax);
        var plan = resolveOperation(declared, scale, graph, scope, dependency);
        if (plan.isEmpty() || !(plan.target() instanceof OperationTarget target))
          throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
              "Required concretizing classifier has no plan");
        operations.put(path, target);
        plans.add(plan);
      }
      for (var plan : plans) graph.merge(plan);
      graph
          .classifierDependencies
          .computeIfAbsent(model, ignored -> new ArrayList<>())
          .add(
              new DeferredDependency(
                  source,
                  index,
                  dependency.getStatedName(),
                  namespace,
                  version,
                  fingerprint,
                  commitment.getKnowledgeRevision(),
                  commitment.getServiceId(),
                  Map.copyOf(operations),
                  org.integratedmodelling.klab.api.services.runtime.ClassifierDependencyPlan
                      .ContextWitness.capture(scope.getContextObservation(), scope.getId())));
      return true;
    } finally {
      activeClassifierDependencies.remove(recursionKey);
    }
  }

  private void scheduleRejected(
      Model model,
      org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.Request request,
      RuntimeException failure,
      ContextScope scope) {
    var message =
        "Rejected occurrence schedule in model "
            + model.getUrn()
            + (request == null ? "" : " for " + request.model() + "/" + request.dependency())
            + ": "
            + failure.getMessage();
    var diagnostic = new Notification();
    diagnostic.setMessage(message);
    diagnostic.setLevel(org.integratedmodelling.klab.common.data.Level.WARNING);
    notifications.add(diagnostic);
    scope.warn(message);
  }

  private Pair<ContextScope, Scale> contextualizeScope(
      ContextScope originalScope,
      Observable observable,
      Scale originalScale,
      ResolutionGraph resolutionSoFar) {
    return contextualizeScope(originalScope, observable, originalScale, false);
  }

  private Pair<ContextScope, Scale> contextualizeScope(
      ContextScope originalScope, Observable observable, Scale originalScale, boolean exactProvider) {
    Scale scale = originalScale;
    ContextScope scope = originalScope;

    Observation context = scope.getContextObservation();
    if (context == null && !exactProvider
        && observable.getContextualization() != Contextualization.CLASSIFICATION
        && !SemanticType.isEnumerableSubstantial(observable.getSemantics().getType())) {
      scope.error(
          "Cannot resolve a dependent without a context substantial observation: "
              + observable.getUrn());
    }

    return Pair.of(
        scope.withResolutionConstraints(
            ResolutionConstraint.of(ResolutionConstraint.Type.Geometry, scale.as(Geometry.class))),
        scale);
  }

  private ResolutionGraph resolve(
      Observable observable, Scale scaleToCover, ResolutionGraph graph, ContextScope scope) {
    return resolve(observable, scaleToCover, graph, scope, false);
  }

  private ResolutionGraph resolve(
      Observable observable, Scale scaleToCover, ResolutionGraph graph, ContextScope scope,
      boolean affectedQuality) {

    if (!activeValues.isEmpty()) {
      if (valueOperands != null) valueOperands.enter(scope, observable.getUrn());
      if (graph.hasValueAncestor(observable.getUrn()))
        return valueFailure("Cyclic value dependency " + activeValues + " -> " + observable.getUrn());
      if (valueOperands != null) {
        var input = valueOperands.groupingInput(observable, scaleToCover, graph, scope);
        if (input != null) return input;
      }
    }
    if (activeSelectionNative != null
        && activeSelectionDomain != null
        && org.integratedmodelling.klab.runtime.language.DependencyContract.matches(
            observable, activeSelectionDomain)) return activeSelectionNative;

    var contextualizedScope = contextualizeScope(scope, observable, scaleToCover, graph);

    if (observable.getContextualization() != null
        && observable.getContextualization().modifiesExistingObservations()) {
      return resolveOperation(
          observable, contextualizedScope.getSecond(), graph, contextualizedScope.getFirst());
    }
    var query = query(observable, contextualizedScope.getSecond(), contextualizedScope.getFirst());
    if (query.hasCoverage() && query.coverage().isComplete()) {
      ScheduleNegotiationSupport.checkReuse(
          query.reference(),
          graph.scheduleRequest,
          contextualizedScope.getSecond().getTime(),
          contextualizedScope.getFirst());
      return graph.createReference(observable, query.reference());
    }

    var geometry = contextualizedScope.getSecond().as(Geometry.class);
    if (query.hasCoverage()) {
      var missing = missingScale(contextualizedScope.getSecond(), query.coveredScale());
      if (missing != null && !missing.isEmpty()) geometry = missing.as(Geometry.class);
    }

    // create the observation in unresolved state, restricted to the uncovered geometry
    var observation = requireObservation(
        observable, contextualizedScope.getFirst(), geometry, affectedQuality);

    if (observation.isEmpty()) {
      return ResolutionGraph.empty();
    } else if (observation.getId() > 0) {
      ScheduleNegotiationSupport.checkReuse(
          observation,
          graph.scheduleRequest,
          contextualizedScope.getSecond().getTime(),
          contextualizedScope.getFirst());
      return graph.createReference(observable, observation);
    }

    // resolve the observation in the scope
    return resolve(observation, contextualizedScope.getFirst(), graph, query);
  }

  /** Query the runtime without changing its state and normalize the result for resolution. */
  QueryMatch query(Observable observable, Scale requestedScale, ContextScope scope) {
    return query(observable, requestedScale, scope, null);
  }

  private QueryMatch query(Observable observable, Scale requestedScale, ContextScope scope,
      Object operandQuote) {

    if (observable.is(SemanticType.QUALITY) || observable.is(SemanticType.PROCESS)) {
      // Registration at the owning Runtime checks existing native inputs against its retained
      // receipt. Avoid a remote graph query that could only return an unverified observation.
      if (!activeValues.isEmpty() && scope instanceof org.integratedmodelling.klab.services.scopes.ServiceContextScope)
        return new QueryMatch(null, null, requestedScale, null, Coverage.create(requestedScale, 0));
      var probe = new Observation.NaiveBuilder(observable, scope);
      probe.geometry(requestedScale.as(Geometry.class));
      var request = probe.make();
      if (operandQuote != null) request.getMetadata().put(ValueOperatorPlan.RATE_KEY, operandQuote);
      var existing = scope.getObservation(request);
      var coverage =
          org.integratedmodelling.klab.runtime.ObserverReuseSupport.coverage(
              existing, requestedScale);
      if (existing == null
          || existing.isEmpty()
          || existing.getId() <= 0
          || !ValueOperatorPlan.reusable(request, existing)
          || coverage == null
          || coverage.isEmpty()
          || observable.getValueExpression() != null && !coverage.isComplete())
        return new QueryMatch(
            existing, null, requestedScale, null, Coverage.create(requestedScale, 0));
      var covered =
          existing.getGeometry() == requestedScale
              ? requestedScale
              : GeometryRepository.INSTANCE.getMerged(
                  requestedScale,
                  GeometryRepository.INSTANCE.scale(existing.getGeometry(), scope),
                  LogicalConnector.INTERSECTION,
                  Scale.class);
      if (covered == null || covered.isEmpty())
        return new QueryMatch(
            existing, null, requestedScale, null, Coverage.create(requestedScale, 0));
      org.integratedmodelling.klab.runtime.storage.StorageReads.validateSpatialReuse(
          existing, requestedScale, scope);
      return new QueryMatch(
          existing,
          existing,
          requestedScale,
          covered,
          coverage,
          org.integratedmodelling.klab.runtime.ObserverResolution.deferred(
              existing, observable, scope));
    }

    if (!(SemanticType.isEnumerableSubstantial(observable.getSemantics().getType())
        && observable.getSemantics().isCollective())) {
      return new QueryMatch(null, null, requestedScale, null, Coverage.create(requestedScale, 0.0));
    }

    var query = scope.observation(observable).geometry(requestedScale.as(Geometry.class)).query();
    if (activeCollectiveReduction != null
        && java.util.Objects.equals(activeCollectiveReduction.operand(), observable.getUrn()))
      query.metadata(
          org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding.DATA_KEY,
          org.integratedmodelling.klab.utilities.Utils.Json.asString(activeCollectiveReduction));
    if (activeSelectionQuery != null
        && Objects.equals(activeSelectionQuery.nativeMembers(), observable.getUrn())) {
      query.metadata(
          org.integratedmodelling.klab.api.knowledge.CollectiveSelectionBinding.DATA_KEY,
          org.integratedmodelling.klab.utilities.Utils.Json.asString(activeSelectionQuery));
      // Only a member discovery needs a current native receipt. Carry the requesting
      // invocation's visibility across the callback without hashing ordinary selections.
      if (rootRequest != null && rootRequest.getMetadata() != null
          && Boolean.TRUE.equals(rootRequest.getMetadata().get(ValueOperatorPlan.INPUT_REQUEST)))
        query.metadata(ValueOperatorPlan.INPUT_REQUEST,
            org.integratedmodelling.klab.runtime.ValueResultReuse.visibility(scope));
    }
    var result = query.submit().join();
    if (result == null || result.isEmpty() || result.getGeometry() == null) {
      return new QueryMatch(
          result, null, requestedScale, null, Coverage.create(requestedScale, 0.0));
    }

    var coveredScale = GeometryRepository.INSTANCE.scale(result.getGeometry(), scope);
    var coverage = Coverage.create(requestedScale, 0.0).merge(coveredScale, LogicalConnector.UNION);
    return new QueryMatch(result, result, requestedScale, coveredScale, coverage);
  }

  private Scale missingScale(Scale requested, Scale covered) {
    var missing =
        GeometryRepository.INSTANCE.getMerged(
            requested, covered, LogicalConnector.EXCLUSION, Scale.class);
    if (missing == null) {
      return requested;
    }

    /*
     * A Scale is a Cartesian product of extents, so some complements (and extents that do not yet
     * implement EXCLUSION) cannot be represented by one Scale. Never under-resolve in that case:
     * retain the reference but let the new actuator cover the full request.
     */
    var coveredProportion =
        Coverage.create(requested, 0.0).merge(covered, LogicalConnector.UNION).getCoverage();
    var missingProportion =
        Coverage.create(requested, 0.0).merge(missing, LogicalConnector.UNION).getCoverage();
    return Math.abs((1.0 - coveredProportion) - missingProportion) <= 1.0e-6 ? missing : requested;
  }

  /**
   * Query all the resource servers available in the scope to find the models that can observe the
   * passed observable. The result should be ranked in decreasing order of fit to the context and
   * the RESOLUTION_SCORE ranking should be in their metadata.
   *
   * @param observable
   * @param scope
   * @return
   */
  public List<Model> queryModels(
      Observable observable, Concept contextObservable, ContextScope scope, Scale scale) {
    return queryModels(observable, contextObservable, scope, scale, false);
  }

  private List<Model> queryModels(
      Observable observable, Concept contextObservable, ContextScope scope, Scale scale,
      boolean exactProvider) {

    long started = System.nanoTime();
    var semanticStart = org.integratedmodelling.common.services.client.SemanticCycleFacade.metrics();
    var resources = scope.getService(ResourcesService.class);
    ResourceSet models =
        resources
            .query(
                Parameters.create(
                    "observable",
                    observable,
                    "geometry",
                    GeometryRepository.INSTANCE.geometry(scale),
                    "contextObservable",
                    contextObservable,
                    "resolutionConstraints",
                    scope.getResolutionConstraints(),
                    org.integratedmodelling.klab.api.services.resources.ModelDiscoveryMode
                        .PARAMETER,
                    org.integratedmodelling.klab.api.services.resources.ModelDiscoveryMode
                        .PREPARABLE
                        .name()),
                KlabAsset.KnowledgeClass.MODEL,
                ResourceSet.class,
                scope)
            .stream()
            .reduce(ResourceSet.empty(), Utils.Resources::merge);
    long discovered = System.nanoTime();
    var discoverySemantics = profileCharacterization
        ? org.integratedmodelling.common.services.client.SemanticCycleFacade.metrics() : null;
    var ret = new ArrayList<>(resolver.ingestResources(models, scope, Model.class, true));
    long mapped = System.nanoTime();
    var mappingSemantics = profileCharacterization
        ? org.integratedmodelling.common.services.client.SemanticCycleFacade.metrics() : null;
    int suppliedCount = ret.size();
    if (org.integratedmodelling.common.utils.Utils.Notifications.hasErrors(
        models.getNotifications())) throw new KlabIllegalStateException("Model discovery failed");
    discoveryNotifications.addAll(models.getNotifications());
    discoveryIncomplete |= models.getNotifications().stream().anyMatch(n -> n.getMessage() != null
        && n.getMessage().contains(org.integratedmodelling.common.knowledge.ModelCandidateSources.INCOMPLETE));
    modelQueries++;
    // The provider supplies syntax, not semantic eligibility. Repeat the catalog's coarse core
    // lookup with this workflow's retained Reasoner before preparing any contextualizers.
    // Discard incompatible outputs before admitting the model or querying semantic distance.
    var selection = org.integratedmodelling.klab.api.services.resources.ModelCandidateRequest.from(
        Parameters.create("resolutionConstraints", scope.getResolutionConstraints()));
    if (exactProvider) {
      // Only a declaration for the whole measurement can answer a geometry-only
      // request directly. Generalizing its bearer would both broaden the search
      // incorrectly and materialize unrelated ancestors in the retained actor.
      ret.removeIf(model -> !declaresMeasurement(model, observable, observable.getUrn(), selection));
    } else {
      ret.removeIf(model -> !model.getObservables().isEmpty() && model.getObservables().stream()
          .noneMatch(output -> ValueOperatorPlan.compatible(observable, output)));
    }
    var sourceCandidates = ret.stream().filter(model ->
        model.getMetadata() != null && model.getMetadata().containsKey(
            org.integratedmodelling.common.knowledge.ModelCandidateSources.SOURCE)).toList();
    if (!sourceCandidates.isEmpty()) {
      java.util.function.Predicate<Model> filter = exactProvider ? model -> true
          : batchCandidateFiltering || matchingResolutionHeads
          ? candidateCoreFilter(observable, scope, sourceCandidates, batchCandidateFiltering)
          : candidateCoreFilter(observable, scope);
      var explicit = exactProvider ? null
          : explicitNativeHead(observable, contextObservable, sourceCandidates, scope);
      ret.removeIf(model -> model.getMetadata() != null && model.getMetadata().containsKey(
          org.integratedmodelling.common.knowledge.ModelCandidateSources.SOURCE)
          && ((!filter.test(model) && (explicit == null
                  || !declaresMeasurement(model, observable, explicit, selection)))
              || !candidateSpaceMatches(model, scale)));
    }
    if (observable.is(SemanticType.CLASS) && !ret.isEmpty())
      ret.removeIf(ClassificationProjection.supported(observable, scope).negate());
    matchedModels += ret.size();
    // Catalog PREPARABLE results have no executable/ranking grant. Preserve the original
    // source snapshot while the existing Runtime path prepares components/resources under
    // its normal load policy, then require installed admission BEFORE semantic distance.
    ret.removeIf(model -> model.getResolutionInfo() != null
        && !selection.visible(model.getNamespace(), model.getProjectName(), model.getResolutionInfo().getScope(),
            model.getResolutionInfo().isInScenario()));
    long filtered = System.nanoTime();
    var filteringSemantics = profileCharacterization
        ? org.integratedmodelling.common.services.client.SemanticCycleFacade.metrics() : null;
    int eligibleCount = ret.size();
    ret.removeIf(model -> !prepareCandidate(model, observable, scope));
    if (!ret.isEmpty()) {
      var prioritizer = new PrioritizerImpl(scope, scale,
          resolver.getServiceConfiguration().getRankingStrategy(), observable, contextObservable);
      ret.removeIf(
          model -> {
            var prepared = preparedCandidate(model, scope);
            if (prepared == null
                || !org.integratedmodelling.klab.runtime.language.ModelValidationGate.matches(
                    prepared.receipt(), model, scope)) return true;
            if (prioritizer.semanticDistance(model) == Integer.MAX_VALUE) {
              scope.warn(
                  "Model "
                      + model.getUrn()
                      + " rejected during admission/ranking for "
                      + observable.getUrn()
                      + " (coverage="
                      + (model.getCoverage() == null ? "null" : model.getCoverage().encode())
                      + ")");
              return true;
            }
            return !org.integratedmodelling.klab.runtime.language.ModelValidationGate.sameSnapshot(
                prepared.receipt(), prioritizer.admission(model));
          });
      for (var model : ret) {
        var receipt = prioritizer.admission(model);
        if (receipt != null) modelAdmissions.put(new ModelIdentity(model), receipt);
      }
      prioritizer.prepare(ret);
      ret.sort(prioritizer);
    }
    long finished = System.nanoTime();
    var semanticEnd = org.integratedmodelling.common.services.client.SemanticCycleFacade.metrics();
    if (profileCharacterization || finished - started >= java.util.concurrent.TimeUnit.SECONDS.toNanos(1))
      org.integratedmodelling.common.logging.Logging.INSTANCE.info(
          "Model query timing for " + observable.getUrn()
              + ": discovery=" + (discovered - started) / 1_000_000 + "ms"
              + ", mapping=" + (mapped - discovered) / 1_000_000 + "ms"
              + ", filtering=" + (filtered - mapped) / 1_000_000 + "ms"
              + ", admission/ranking=" + (finished - filtered) / 1_000_000 + "ms"
              + ", semanticCalls=" + (semanticEnd.calls() - semanticStart.calls())
              + ", semanticTime=" + (semanticEnd.elapsedNanos() - semanticStart.elapsedNanos()) / 1_000_000 + "ms"
              + ", candidates=" + suppliedCount + "/" + eligibleCount + "/" + ret.size());
    if (profileCharacterization)
      org.integratedmodelling.common.logging.Logging.INSTANCE.info(
          "Characterization model phase timing: discovery=" + (discovered - started) / 1_000_000 + "ms"
              + ", mapping=" + (mapped - discovered) / 1_000_000 + "ms"
              + ", filtering=" + (filtered - mapped) / 1_000_000 + "ms"
              + ", admission=" + (finished - filtered) / 1_000_000 + "ms"
              + ", mappingCalls=" + (mappingSemantics.calls() - discoverySemantics.calls())
              + ", mappingReasoner=" + (mappingSemantics.elapsedNanos() - discoverySemantics.elapsedNanos()) / 1_000_000 + "ms"
              + ", filteringCalls=" + (filteringSemantics.calls() - mappingSemantics.calls())
              + ", filteringReasoner=" + (filteringSemantics.elapsedNanos() - mappingSemantics.elapsedNanos()) / 1_000_000 + "ms");
    return ret;
  }

  static boolean candidateCoreMatches(Model model, Observable requested, ContextScope scope) {
    return candidateCoreFilter(requested, scope).test(model);
  }

  // The head index treats an authored Q of S as a distinct concept. For Q
  // requested inside an actual S include that exact native declaration in
  // the candidates for ordinary contextual admission and semantic distance.
  // Do not widen it to a container or generalize an arbitrary expression.
  private static String explicitNativeHead(
      Observable requested, Concept context, List<Model> candidates, ContextScope scope) {
    if (context == null || !requested.is(SemanticType.QUALITY)
        || requested.getValueExpression() != null || context.isCollective()
        || !context.is(SemanticType.COUNTABLE)) return null;
    var quality = requested.getUrn();
    var bearer = context.getUrn();
    if (quality == null || bearer == null || quality.contains(" ")) return null;
    if (!bearer.contains(" ")) return quality + " of " + bearer;
    // Classification can qualify the actual member between discovery and the
    // next request. Only consult the retained actor if there is an explicit
    // output to recover. The proof is shared across the whole candidate list.
    var prefix = quality + " of ";
    if (candidates.stream().flatMap(model -> model.getObservables().stream())
        .noneMatch(output -> output != null && output.getUrn() != null
            && output.getUrn().startsWith(prefix))) return null;
    var reasoner = scope.getService(Reasoner.class);
    var nativeBearer = reasoner.inherent(requested);
    return nativeBearer != null && !nativeBearer.isCollective() && reasoner.is(context, nativeBearer)
        ? prefix + nativeBearer.getUrn() : null;
  }

  static boolean declaresMeasurement(Model model, Observable requested, String head,
      org.integratedmodelling.klab.api.services.resources.ModelCandidateRequest selection) {
    if (model.isLearningModel()) return false;
    for (var output : model.getObservables()) {
      if (output != null && head.equals(output.getUrn())
          && (!output.is(SemanticType.SUBJECTIVE) || selection.namespaces().contains(model.getNamespace()))
          && ValueOperatorPlan.compatible(requested, output)) return true;
    }
    return false;
  }

  static java.util.function.Predicate<Model> candidateCoreFilter(Observable requested, ContextScope scope) {
    var reasoner = scope.getService(Reasoner.class);
    var core = reasoner.coreObservable(requested);
    if (core == null) return model -> false;
    var heads = com.google.common.base.Suppliers.memoize(() -> reasoner.resolving(core).stream()
        .map(Concept::getUrn).collect(java.util.stream.Collectors.toSet()));
    var lexical = org.integratedmodelling.klab.api.services.resources.ModelCandidateRequest.from(
        Parameters.create("resolutionConstraints", scope.getResolutionConstraints()));
    return model -> !model.isLearningModel() && model.getObservables().stream().filter(Objects::nonNull)
        .filter(output -> !output.is(SemanticType.SUBJECTIVE) || lexical.namespaces().contains(model.getNamespace()))
        .anyMatch(output -> {
      var candidate = reasoner.coreObservable(output);
      if (candidate == null) return false;
      if (Objects.equals(core.getUrn(), candidate.getUrn())) return true;
        if (CandidateHeadMatcher.disjointCoreTypes(core, candidate)) return false;
      return heads.get().contains(candidate.getUrn());
    });
  }

  static java.util.function.Predicate<Model> candidateCoreFilter(
      Observable requested, ContextScope scope, List<Model> candidates, boolean batch) {
    var reasoner = scope.getService(Reasoner.class);
    var lexical = org.integratedmodelling.klab.api.services.resources.ModelCandidateRequest.from(
        Parameters.create("resolutionConstraints", scope.getResolutionConstraints()));
    var outputs = new ArrayList<List<Observable>>(candidates.size());
    for (var model : candidates) {
      outputs.add(model.isLearningModel() ? List.of() : model.getObservables().stream()
          .filter(Objects::nonNull)
          .filter(output -> !output.is(SemanticType.SUBJECTIVE)
              || lexical.namespaces().contains(model.getNamespace()))
          .toList());
    }
    var matches = batch
        ? reasoner.matchingCandidateOutputs(requested.asConcept(), outputs.stream()
            .map(group -> group.stream().map(Observable::asConcept).toList()).toList())
        : CandidateHeadMatcher.match(reasoner, requested, outputs);
    var accepted = Collections.newSetFromMap(new IdentityHashMap<Model, Boolean>());
    for (var index : matches) accepted.add(candidates.get(index));
    return accepted::contains;
  }

  /** Preserve the supplier catalog's conservative spatial prefilter in the owning workflow. */
  static boolean candidateSpaceMatches(Model model, Scale requested) {
    if (requested == null || requested.getSpace() == null) return true;
    var space = requested.getSpace();
    int rank = space.getRank();
    if (rank < model.getMetadata().get(org.integratedmodelling.klab.api.data.Metadata.IM_MIN_SPATIAL_SCALE,
            org.integratedmodelling.klab.api.knowledge.observation.scale.space.Space.MIN_SCALE_RANK)
        || rank > model.getMetadata().get(org.integratedmodelling.klab.api.data.Metadata.IM_MAX_SPATIAL_SCALE,
            org.integratedmodelling.klab.api.knowledge.observation.scale.space.Space.MAX_SCALE_RANK)) return false;
    var source = org.integratedmodelling.common.knowledge.ModelCandidateSources.read(model);
    if (source == null || space.getGeometricShape() == null || space.getGeometricShape().isEmpty()) return true;
    var coverages = new ArrayList<Geometry>();
    if (source.getCoverage() != null) coverages.add(source.getCoverage());
    source.getStatements().stream().filter(org.integratedmodelling.klab.api.lang.kim.KimModel.class::isInstance)
        .map(org.integratedmodelling.klab.api.lang.kim.KimModel.class::cast)
        .filter(m -> model.getUrn().equals(m.getUrn()) && m.getCoverage() != null)
        .forEach(m -> coverages.add(m.getCoverage()));
    var envelope = org.integratedmodelling.klab.runtime.scale.space.ShapeImpl.promote(space.getGeometricShape())
        .getStandardizedGeometry().getEnvelopeInternal();
    for (var geometry : coverages) {
      var provided = GeometryRepository.INSTANCE.scale(geometry).getSpace();
      if (provided != null && provided.getGeometricShape() != null && !provided.getGeometricShape().isEmpty()
          && !envelope.intersects(org.integratedmodelling.klab.runtime.scale.space.ShapeImpl
              .promote(provided.getGeometricShape()).getStandardizedGeometry().getEnvelopeInternal())) return false;
    }
    return true;
  }

  /**
   * Register a provisional observation for the geometry that remains after the runtime query. The
   * query itself is performed before this method so registration cannot hide partial coverage by
   * returning a semantic match whose geometry is insufficient.
   *
   * @param observable
   * @param scope
   * @return a non-null observation
   */
  private Observation requireObservation(
      Observable observable, ContextScope scope, Geometry geometry, boolean affectedQuality) {

    /**
     * Validate and register an observation with a unique ID with the digital twin. If the ID is
     * negative, the observation will be resolved.
     */
    var candidateScope = observable.getSemantics().isCollective() ? scope.within(null) : scope;
    var builder = candidateScope.observation(observable).geometry(geometry);
    // A process must update the original native measurement when its receipt is still valid.
    // Only the owning Runtime can check protected inputs, as part of this same registration.
    if ((!activeValues.isEmpty() || affectedQuality && observable.getValueExpression() == null)
        && observable.is(SemanticType.QUALITY)
        && scope instanceof org.integratedmodelling.klab.services.scopes.ServiceContextScope)
      builder.metadata(ValueOperatorPlan.INPUT_REQUEST,
          org.integratedmodelling.klab.runtime.ValueResultReuse.visibility(candidateScope));
    var ret = builder.register();
    if (!ret.isEmpty() && !ValueOperatorPlan.compatible(observable, ret.getObservable()))
      throw new KlabIllegalStateException("Registration changed the requested value expression");
    if (ret.getId() > 0 || ret.isEmpty()) {
      return ret;
    }

    resolutionCache.addVertex(ret);
    var parent =
        candidateScope.getContextObservation() == null
            ? RuntimeAsset.CONTEXT_ASSET
            : scope.getContextObservation();
    resolutionCache.addVertex(parent);
    resolutionCache.addEdge(parent, ret);

    return ret;
  }
}
