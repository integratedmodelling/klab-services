package org.integratedmodelling.klab.services.resolver;

import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import java.util.*;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.common.runtime.DataflowImpl;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.collections.Identifier;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Model;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.ObservationBehavior;
import org.integratedmodelling.klab.api.knowledge.ObservationStrategy;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.lang.ServiceInfo;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.resolver.Coverage;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.runtime.language.InitializationOutputs;

/**
 * A Compiler is instantiated in context. TODO should also take a parent Dataflow and fill the
 * catalog in from it.
 */
public class DataflowCompiler {
  static final String OBSERVER_CONTRIBUTIONS = "im:observer-contributions";

  record ObserverContribution(String modelUrn, String observerUrn, String support, long revision) {}

  private final ResolutionGraph resolutionGraph;
  private final ContextScope scope;
  private final Observation observation;
  // NO this must be a graph as in the RG
  private Set<Long> catalog = new HashSet<>();

  /**
   * TODO add the context dataflow.
   *
   * @param resolutionGraph
   * @param scope
   */
  public DataflowCompiler(
      Observation observation, ResolutionGraph resolutionGraph, ContextScope scope) {
    this.resolutionGraph = resolutionGraph;
    this.scope = scope;
    this.observation = observation;
  }

  /**
   * Main entry point. When we resolve an ObservationStrategy from the runtime we should use the
   * correspondent worker below, after locating the context actuator.
   *
   * @return
   */
  public Dataflow compile() {

    if (resolutionGraph.isEmpty()) {
      var ret = Dataflow.empty();
      ret.getNotifications().addAll(resolutionGraph.getNotifications());
      return ret;
    }

    // TODO remove eventually, or make it debug-level
    var dump = Utils.Graphs.dump(resolutionGraph.graph());
    Logging.INSTANCE.info("Resolution graph for " + observation + ":\n\n" + dump);

    Map<Observable, String> catalog = new HashMap<>();
    var ret = new DataflowImpl();
    ret.setName(observation.getName() + "_" + scope.getId());
    var coverage = resolutionGraph.getCoverage();
    ret.setCoverage(coverage == null ? null : Geometry.forTransport(coverage));
    ret.setResolvedCoverage(resolutionGraph.getResolvedCoverage());
    ret.setRequirements(resolutionGraph.getDependencies());
    if (resolutionGraph.memberResult != null) {
      ret.getMetadata().put(org.integratedmodelling.klab.api.knowledge.DistributedQualityBinding.DATA_KEY,
          Utils.Json.asString(resolutionGraph.memberResult));
      ret.getNotifications().addAll(resolutionGraph.getNotifications());
      return ret;
    }
    if (resolutionGraph.collectiveSelection != null) {
      compileCollectiveSelection(ret, observation.getGeometry());
      ret.getNotifications().addAll(resolutionGraph.getNotifications());
      return ret;
    }
    for (var node : resolutionGraph.rootNodes()) {
      /*
      These MUST be observations. We check for now but it shouldn't happen.
       */
      if (node instanceof OperationTarget operation) {
        ret.getComputation().addAll(compileOperation(operation, coverage, null));
        continue;
      }
      if (!(node instanceof Observation rootObservation)) {
        throw new KlabIllegalStateException("Resolution root is not an observation");
      }
      ret.getComputation()
          .addAll(
              compileObservation(
                  rootObservation,
                  GeometryRepository.INSTANCE.scale(rootObservation.getGeometry()),
                  null,
                  null));
    }

    if (ret.getComputation().stream().anyMatch(this::hasClassifierDependencies))
      ret.setResolutionOutcome(Dataflow.ResolutionOutcome.DEFERRED);
    ret.getNotifications().addAll(resolutionGraph.getNotifications());
    ret.getMetadata()
        .put(
            org.integratedmodelling.klab.api.data.Metadata.IM_RESOLUTION_GRAPH,
            new ResolutionFlowChartAdapter().adapt(resolutionGraph));

    return ret;
  }

  /**
   * Native producer roots precede operation roots. Operations only read the completed native
   * cohort: they never own another copy of discovery, including when its support was partial.
   */
  private void compileCollectiveSelection(DataflowImpl flow, Geometry support) {
    var binding = resolutionGraph.collectiveSelection;
    var nativePlan = resolutionGraph.selectionNative;
    var reasoner = scope.getService(Reasoner.class);
    var nativeMembers = reasoner.resolveObservable(binding.nativeMembers());
    if (nativePlan.getResolved() != null) {
      flow.getComputation()
          .add(compileReference(nativePlan.getResolved(), support, "native", null));
    } else if (nativePlan.target() instanceof Observation nativeObservation) {
      flow.getComputation()
          .addAll(
              compileObservation(
                  nativeObservation,
                  GeometryRepository.INSTANCE.scale(nativeObservation.getGeometry()),
                  null,
                  "native",
                  true));
    } else
      throw new KlabIllegalStateException(
          "Selection has no native observation or completed reference");
    var names = new ArrayList<String>();
    int index = 0;
    for (var target : resolutionGraph.selectionOperations) {
      var operations = compileOperation(target, support, "selection_family_" + index++);
      if (operations.size() != 1)
        throw new KlabIllegalStateException("Selection requires one complete family operation");
      var operation = operations.getFirst();
      // Preserve classifier model dependencies, but replace its shared member discovery subtree
      // with an execution-time completed-cohort reference across the entire requested support.
      var sourceNames = operation.getTargetBindings().getFirst().getSources();
      operation.getChildren().removeIf(child -> sourceNames.contains(child.getName()));
      sourceNames.clear();
      sourceNames.add("members_0");
      var query =
          new Observation.NaiveBuilder(nativeMembers, scope)
              .geometry(support)
              .query()
              .metadata(Actuator.COMPLETE_COHORT_REFERENCE, true)
              .metadata(Actuator.COMPLETE_COHORT_OPERATION, target.observable().getUrn())
              .build();
      operation.getChildren().add(compileReference(query, support, "members_0", null));
      names.add(operation.getName());
      flow.getComputation().add(operation);
    }
    flow.setCollectiveSelection(
        new Dataflow.CollectiveSelection(
            observation.getObservable(),
            nativeMembers,
            binding.predicates().stream().map(reasoner::resolveConcept).toList(),
            binding.families().stream().map(reasoner::resolveConcept).toList(),
            names));
    flow.getMetadata()
        .put(
            org.integratedmodelling.klab.api.knowledge.CollectiveSelectionBinding.DATA_KEY,
            org.integratedmodelling.klab.utilities.Utils.Json.asString(binding));
    flow.setResolutionOutcome(
        flow.getComputation().stream().anyMatch(this::hasClassifierDependencies)
            ? Dataflow.ResolutionOutcome.DEFERRED
            : Dataflow.ResolutionOutcome.RESOLVED);
    flow.getMetadata()
        .put(
            org.integratedmodelling.klab.api.data.Metadata.IM_RESOLUTION_GRAPH,
            new ResolutionFlowChartAdapter().adapt(resolutionGraph));
  }

  /**
   * The entry point is calling this with a null strategy for all root observation nodes. Otherwise
   * locate and contextualize the entry point and call one of the others on the correspondent
   * actuator.
   *
   * @param observation
   * @param strategy
   * @return
   */
  List<Actuator> compileObservation(
      Observation observation, Geometry coverage, ObservationStrategy strategy, String localName) {
    return compileObservation(observation, coverage, strategy, localName, false);
  }

  private List<Actuator> compileObservation(
      Observation observation, Geometry coverage, ObservationStrategy strategy, String localName,
      boolean selectionContributions) {

    var selection = resolutionGraph.selectionDependencies.get(observation);
    if (selection != null) {
      var input = new ActuatorImpl();
      input.setActuatorType(Actuator.Type.REFERENCE);
      input.setObservation(Observation.forTransport(observation));
      ((ObservationImpl) input.getObservation()).setId(Observation.QUERY_ID);
      input.setId(Observation.QUERY_ID);
      input.setName(localName == null ? observation.getObservable().getName() : localName);
      input.setCoverage(Geometry.forTransport(coverage));
      input.setRequestedSupport(Geometry.forTransport(observation.getGeometry()));
      input.setResolvedGeometry(Geometry.forTransport(observation.getGeometry()));
      input.setCollectiveSelectionDependency(
          new DataflowCompiler(observation, selection, scope).compile());
      return List.of(input);
    }

    // compile references for any obs with ID > 0 (coming from the remote KG) or already compiled
    if ((observation.getId() > 0
            && !org.integratedmodelling.klab.runtime.consequence.ConfigurationExplanation.requested(
                observation, scope))
        || catalog.contains(observation.getId())) {
      var ret = new ActuatorImpl();
      ret.setObservation(Observation.forTransport(observation));
      ret.setId(observation.getId());
      ret.setName(
          localName == null
              ? (observation.getObservable().is(SemanticType.COUNTABLE)
                  ? observation.getName()
                  : observation.getObservable().getName())
              : localName);
      ret.setCoverage(Geometry.forTransport(coverage));
      ret.setResolvedCoverage(observation.getResolvedCoverage());
      ret.setActuatorType(Actuator.Type.REFERENCE);
      return List.of(ret);
    }

    catalog.add(observation.getId());

    // Each observation (including computed children) needs its own resolution receipt.
    // Union accepted contributions spatially; overlapping strategies must not add fractions.
    Coverage resolved =
        Coverage.create(GeometryRepository.INSTANCE.scale(observation.getGeometry()), 0.0);
    for (var edge : resolutionGraph.graph().outgoingEdgesOf(observation)) {
      if (edge.coverage != null)
        resolved =
            resolved.merge(
                edge.coverage, org.integratedmodelling.klab.api.lang.LogicalConnector.UNION);
    }
    double resolvedFraction = resolved.getCoverage();

    var ret = new ArrayList<Actuator>();
    var references = new ArrayList<Actuator>();
    for (var edge : resolutionGraph.graph().outgoingEdgesOf(observation)) {

      var child = resolutionGraph.graph().getEdgeTarget(edge);
      var childCoverage = edge.coverage;

      if (child instanceof ObservationStrategy observationStrategy) {
        var actuator = new ActuatorImpl();
        actuator.setObservation(Observation.forTransport(observation));
        ((ObservationImpl) actuator.getObservation()).setResolvedCoverage(resolvedFraction);
        actuator.setResolvedCoverage(childCoverage == null ? 0.0 : childCoverage.getCoverage());
        actuator.setOperationObservable(observation.getObservable());
        actuator.setContextualization(observation.getObservable().getContextualization());
        actuator.setName(localName == null ? observation.getObservable().getName() : localName);
        actuator.setId(observation.getId());
        actuator.setActuatorType(Actuator.Type.OBSERVE);
        actuator.setCoverage(childCoverage == null ? null : Geometry.forTransport(childCoverage));
        actuator.setResolvedGeometry(Geometry.forTransport(observation.getGeometry()));
        actuator.setRequestedSupport(Geometry.forTransport(observation.getGeometry()));
        if (observationStrategy.getCollectiveReduction() != null) {
          var wholeSupport =
              Geometry.create(observationStrategy.getCollectiveReduction().support());
          ((org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl)
                  actuator.getObservation())
              .setGeometry(wholeSupport);
          actuator.setRequestedSupport(wholeSupport);
          actuator.setResolvedGeometry(wholeSupport);
        }
        actuator.setStrategyUrn(observationStrategy.getUrn());
        actuator.setContextBinding(observationStrategy.getContextBinding());
        if (edge.valuePlan != null)
          actuator.getData().put(ValueOperatorPlan.DATA_KEY,
              org.integratedmodelling.klab.utilities.Utils.Json.asString(edge.valuePlan));
        compileStrategy(actuator, observation, childCoverage, observationStrategy);
        if (!edge.resourcePlans.isEmpty()) {
          var direct = observationStrategy.getOperations().getFirst().getContextualizables().getFirst();
          actuator.getComputation().add(adaptContextualizer(direct, Map.of(), null));
          actuator.getData().put(org.integratedmodelling.common.knowledge.ResourceTime.PLAN + 0,
              org.integratedmodelling.klab.utilities.Utils.Json.asString(edge.resourcePlans.get(0)));
        }
        ret.add(actuator);
      } else if (child instanceof Observable) {
        references.add(
            compileReference(
                resolutionGraph.getResolved(edge.observationId),
                edge.referenceSupport == null ? childCoverage : edge.referenceSupport,
                edge.localName,
                edge.scheduleRequest));
      }
    }

    if (ret.isEmpty() || selectionContributions) {
      // Completed native fragments already contribute to the selection's cohort. They are
      // separately checked by the selection executor, not inputs to the missing-fragment
      // producer. In particular, a composed query has no durable source observation ID.
      ret.addAll(references);
    } else {
      for (var actuator : ret) {
        actuator.getChildren().addAll(references);
      }
    }
    for (var actuator : ret) {
      if (actuator.getActuatorType() == Actuator.Type.OBSERVE) {
        for (var reference : references)
          addObserverContribution(
              actuator,
              new ObserverContribution(
                  null,
                  reference.getObservation().getObservable().getObserverSemantics() == null
                      ? null
                      : reference.getObservation().getObservable().getObserverSemantics().getUrn(),
                  reference.getCoverage() == null ? null : reference.getCoverage().encode(),
                  -1));
        refineObserverResult(actuator);
      }
    }
    return ret;
  }

  /**
   * The strategy produces model actuators within the observation's
   *
   * @param observationActuator
   * @param observation
   * @param scale
   * @param observationStrategy
   * @return
   */
  void compileStrategy(
      Actuator observationActuator,
      Observation observation,
      Geometry scale,
      ObservationStrategy observationStrategy) {

    if (observationStrategy.getCollectiveReduction() != null)
      observationActuator
          .getData()
          .put(
              org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding.DATA_KEY,
              org.integratedmodelling.klab.utilities.Utils.Json.asString(
                  observationStrategy.getCollectiveReduction()));
    for (var edge : resolutionGraph.graph().outgoingEdgesOf(observationStrategy)) {

      var child = resolutionGraph.graph().getEdgeTarget(edge);
      var coverage = edge.coverage;

      // There can be 1+ nodes: if OBS it's the result of a RESOLVE, otherwise a MODEL.
      if (child instanceof Model model) {
        if (edge.scheduleNegotiation != null) {
          var encoded =
              org.integratedmodelling.klab.utilities.Utils.Json.asString(edge.scheduleNegotiation);
          var previous =
              observationActuator
                  .getData()
                  .putIfAbsent(
                      org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.DATA_KEY,
                      encoded);
          if (previous != null && !previous.equals(encoded))
            throw new UnsupportedOperationException("Competing occurrence schedule negotiations");
        }
        if (edge.processPlan != null) {
          var encoded =
              org.integratedmodelling.klab.utilities.Utils.Json.asString(edge.processPlan);
          var previous =
              observationActuator
                  .getData()
                  .putIfAbsent(
                      org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.DATA_KEY, encoded);
          if (previous != null && !previous.equals(encoded))
            throw new UnsupportedOperationException(
                "Competing process model plans require temporal coverage selection");
        }
        /**
         * Result of OBSERVE in the strategy. Depending on the model's description type, the result
         * may be transforming the dependencies and must be appropriately linked. This happens using
         * the transformation ID that brought along from the strategy's operation, which is the
         * localName in the edge connecting to the strategy.
         */
        int first = observationActuator.getComputation().size();
        edge.resourcePlans.forEach((stage, plan) -> observationActuator.getData().put(
            org.integratedmodelling.common.knowledge.ResourceTime.PLAN + (first + stage),
            org.integratedmodelling.klab.utilities.Utils.Json.asString(plan)));
        compileModel(
            observationActuator, observation, coverage, observationStrategy, model, edge.localName);

      } else if (child instanceof OperationTarget operation) {
        observationActuator
            .getChildren()
            .addAll(compileOperation(operation, coverage, edge.localName));
      } else if (child instanceof Observation childObservation) {
        // new dependencies brought in by the strategy
        observationActuator
            .getChildren()
            .addAll(
                compileObservation(
                    childObservation, coverage, observationStrategy, edge.localName));
      } else if (child instanceof Observable) {
        var source = resolutionGraph.getResolved(edge.observationId);
        var referenceSupport = edge.referenceSupport == null ? coverage : edge.referenceSupport;
        observationActuator
            .getChildren()
            .add(compileReference(source, referenceSupport, edge.localName, edge.scheduleRequest));
        if (observationStrategy.getCollectiveReduction() == null
            && !observationActuator.getData().containsKey(ValueOperatorPlan.DATA_KEY))
          addObserverContribution(
              observationActuator,
              new ObserverContribution(
                  null,
                  source.getObservable().getObserverSemantics() == null
                      ? null
                      : source.getObservable().getObserverSemantics().getUrn(),
                  referenceSupport == null ? null : referenceSupport.encode(),
                  -1));
      }
    }

  }

  /**
   * Compile a model's actuators within the observation's under a strategy
   *
   * @param observationActuator
   * @param observation
   * @param scale
   * @param observationStrategy
   * @param model
   */
  void compileModel(
      Actuator observationActuator,
      Observation observation,
      Geometry scale,
      ObservationStrategy observationStrategy,
      Model model,
      String localName) {

    if (resolutionGraph.tableModel == model) {
      observationActuator.getData().put(
          org.integratedmodelling.common.services.client.engine.TableObservation.PLAN,
          org.integratedmodelling.klab.utilities.Utils.Json.asString(resolutionGraph.tablePlan));
      compileModelInputs(observationActuator, observationStrategy, model);
      return;
    }

    var instantiationResolution =
        org.integratedmodelling.klab.api.knowledge.InstantiationResolution.declaration(model);
    String memberBehavior = instantiationResolution == null ? null
        : ObservationBehavior.urn(ObservationBehavior.annotation(model.getAnnotations()));

    var priorModels = observationActuator.getData().get(Actuator.PRODUCING_MODELS_KEY);
    var contributions = new ArrayList<String>();
    if (priorModels != null) {
      if (!(priorModels instanceof List<?> entries)
          || entries.stream().anyMatch(entry -> !(entry instanceof String)))
        throw new KlabIllegalStateException("Malformed producing-model provenance");
      entries.forEach(entry -> contributions.add((String) entry));
    }
    // Unknown/ad-hoc models may execute normally, but their contribution prevents source
    // coalescing.
    boolean sourced = model.getNamespace() != null && !model.getNamespace().isBlank();
    var admission = sourced ? resolutionGraph.admission(model) : null;
    contributions.add(sourced ? Objects.toString(model.getUrn(), "") : "");
    observationActuator.getData().put(Actuator.PRODUCING_MODELS_KEY, List.copyOf(contributions));
    if (sourced) {
      resolutionGraph.requireSemanticSnapshot(scope);
      var receipt = admission;
      if (receipt == null
          || !Objects.equals(receipt.modelUrn(), model.getUrn())
          || !Objects.equals(receipt.namespace(), model.getNamespace())
          || !Objects.equals(
              receipt.executableHash(),
              org.integratedmodelling.klab.runtime.language.ModelValidationGate.executableHash(
                  model))
          || receipt.knowledgeRevision() != resolutionGraph.semanticRevision()
          || !Objects.equals(receipt.reasonerId(), resolutionGraph.semanticReasonerId())
          || !Objects.equals(receipt.semanticFingerprint(), resolutionGraph.semanticFingerprint())
          || !Objects.equals(receipt.semanticSessionId(), resolutionGraph.semanticSessionId()))
        throw new KlabIllegalStateException("Missing or changed original model admission receipt");
      var receipts = new ArrayList<String>();
      var previousAdmissions =
          observationActuator
              .getData()
              .get(
                  org.integratedmodelling.klab.runtime.language.ModelValidationGate
                      .PRODUCER_ADMISSIONS);
      if (previousAdmissions instanceof List<?> values)
        for (var value : values) {
          if (!(value instanceof String text))
            throw new KlabIllegalStateException("Malformed model admission receipts");
          var prior =
              org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
                  text,
                  org.integratedmodelling.klab.runtime.language.ModelValidationGate.AdmissionReceipt
                      .class);
          if (Objects.equals(prior.modelUrn(), receipt.modelUrn()) && !prior.equals(receipt))
            throw new KlabIllegalStateException("Competing source admissions for one model");
          receipts.add(text);
        }
      var encodedReceipt = org.integratedmodelling.klab.utilities.Utils.Json.asString(receipt);
      if (!receipts.contains(encodedReceipt)) receipts.add(encodedReceipt);
      observationActuator
          .getData()
          .put(
              org.integratedmodelling.klab.runtime.language.ModelValidationGate.PRODUCER_ADMISSIONS,
              List.copyOf(receipts));
      var snapshots = new ArrayList<String>();
      var previousSnapshots =
          observationActuator
              .getData()
              .get(
                  org.integratedmodelling.klab.runtime.language.ModelValidationGate
                      .PRODUCER_SNAPSHOTS);
      if (previousSnapshots instanceof List<?> values)
        for (var value : values) {
          if (!(value instanceof String text))
            throw new KlabIllegalStateException("Malformed model snapshots");
          snapshots.add(text);
        }
      var snapshot =
          org.integratedmodelling.klab.utilities.Utils.Json.asString(
              org.integratedmodelling.klab.runtime.language.ModelValidationGate.snapshot(model));
      if (!snapshots.contains(snapshot)) snapshots.add(snapshot);
      observationActuator
          .getData()
          .put(
              org.integratedmodelling.klab.runtime.language.ModelValidationGate.PRODUCER_SNAPSHOTS,
              List.copyOf(snapshots));
      long revision = receipt.knowledgeRevision();
      var previous = observationActuator.getData().putIfAbsent("modelAdmissionRevision", revision);
      var previousService =
          observationActuator
              .getData()
              .putIfAbsent("modelAdmissionReasonerId", resolutionGraph.semanticReasonerId());
      if (previous instanceof Number value && value.longValue() != revision
          || previousService != null
              && !Objects.equals(previousService, resolutionGraph.semanticReasonerId()))
        throw new KlabIllegalStateException("Mixed model admission snapshots");
    }
    if (observation != null
        && (scope.getObserver() != null
            || observation.getObservable().getObserverSemantics() != null
            || model.getObservables().stream()
                .anyMatch(candidate -> candidate.getObserverSemantics() != null))
        && (observation.getObservable().is(SemanticType.QUALITY)
            || observation.getObservable().is(SemanticType.PROCESS))) {
      // Compilation consumes the selected producer's original evidence. Re-admitting here
      // discards the planning snapshot and repeats document validation once per observer-aware
      // output, after ResolutionCompiler's validation session has already closed. Ad-hoc models
      // have no source-backed graph receipt and retain their ordinary admission path.
      long revision = admission != null ? admission.knowledgeRevision()
          : org.integratedmodelling.klab.runtime.language.ModelValidationGate
              .validatedPreparableRevision(model, scope, observation.getObservable());
      var output =
          model.getObservables().stream()
              .filter(
                  candidate ->
                      ValueOperatorPlan.compatible(observation.getObservable(), candidate)
                          && Objects.equals(
                              candidate.asConcept().getUrn(),
                              observation.getObservable().asConcept().getUrn())
                          && org.integratedmodelling.klab.runtime.ObserverResolution.preference(
                                  candidate, observation.getObservable(), scope)
                              >= 0)
              .min(
                  Comparator.comparingInt(
                          (Observable candidate) ->
                              org.integratedmodelling.klab.runtime.ObserverResolution.preference(
                                  candidate, observation.getObservable(), scope))
                      .thenComparingInt(
                          candidate ->
                              scope
                                  .getService(Reasoner.class)
                                  .semanticDistance(
                                      candidate, observation.getObservable(), null, revision)))
              .orElse(null);
      if (output != null) {
        if (output.getObserverSemantics() != null
            && (model.getUrn() == null || model.getUrn().isBlank() || revision < 0))
          throw new KlabIllegalStateException(
              "Observer-specific producing output requires admitted retrievable model source");
        addObserverContribution(
            observationActuator,
            new ObserverContribution(
                model.getUrn(),
                output.getObserverSemantics() == null
                    ? null
                    : output.getObserverSemantics().getUrn(),
                GeometryRepository.INSTANCE
                    .getMerged(
                        GeometryRepository.INSTANCE.scale(observation.getGeometry()),
                        GeometryRepository.INSTANCE.scale(model.getCoverage()),
                        org.integratedmodelling.klab.api.lang.LogicalConnector.INTERSECTION,
                        org.integratedmodelling.klab.api.knowledge.observation.scale.Scale.class)
                    .encode(),
                revision));
      }
    }
    for (var entry :
        resolutionGraph.memberQualityInputs.getOrDefault(model, java.util.Map.of()).entrySet()) {
      var prior =
          observationActuator
              .getMemberQualityInputs()
              .putIfAbsent(entry.getKey(), entry.getValue());
      if (prior != null && !prior.equals(entry.getValue()))
        throw new KlabIllegalStateException("Competing native collection input ports");
      var binding = resolutionGraph.projections == null ? null : resolutionGraph.projections.get(model);
      if (binding != null) {
        if (!binding.quality().equals(observation.getObservable().getUrn())
            || !binding.members().equals(entry.getValue().request().members()))
          throw new KlabIllegalStateException("Contained mapping differs from the selected input");
        observationActuator.getData().put(
            org.integratedmodelling.klab.api.knowledge.DistributedQualityBinding.DATA_KEY,
            Utils.Json.asString(binding));
      }
    }
    var occurrenceSchedule = compileOccurrenceSchedule(observationActuator, model);
    if ((observationActuator.getExecutionRole() == Actuator.ExecutionRole.PROCESS
            || observationActuator.getExecutionRole() == Actuator.ExecutionRole.EVENT)
        && !observationActuator
            .getData()
            .containsKey(org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.DATA_KEY)) {
      var processPlan = ProcessModelBindings.analyze(model, scope);
      if (processPlan != null) {
        observationActuator
            .getData()
            .put(
                org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.DATA_KEY,
                org.integratedmodelling.klab.utilities.Utils.Json.asString(processPlan));
      }
    }

    if (observation != null
        && isMainObservable(observation.getObservable(), model)
        && observationActuator.getObservation() instanceof ObservationImpl target) {
      target.mergeAnnotations(
          model.getObservables().getFirst().getSemantics().getAnnotations(),
          ObservationImpl.CONCEPT_ANNOTATIONS);
      target.mergeAnnotations(
          model.getObservables().getFirst().getAnnotations(), ObservationImpl.MODEL_ANNOTATIONS);
      target.mergeAnnotations(model.getAnnotations(), ObservationImpl.MODEL_ANNOTATIONS);
    }

    compileModelInputs(observationActuator, observationStrategy, model);


    for (var deferred : resolutionGraph.classifierDependencies.getOrDefault(model, List.of())) {
      var occurrences =
          new ArrayList<
              org.integratedmodelling.klab.api.services.runtime.ClassifierDependencyPlan
                  .Occurrence>();
      for (var entry : deferred.operations().entrySet()) {
        var lowered = compileOperation(entry.getValue(), observationActuator.getCoverage(), null);
        if (lowered.size() != 1)
          throw new KlabValidationException(
              "Exactly one classifier strategy is required per occurrence");
        occurrences.add(
            new org.integratedmodelling.klab.api.services.runtime.ClassifierDependencyPlan
                .Occurrence(entry.getKey(), lowered.getFirst()));
      }
      var context = deferred.context();
      observationActuator
          .getClassifierDependencies()
          .add(
              new org.integratedmodelling.klab.api.services.runtime.ClassifierDependencyPlan(
                  model.getUrn(),
                  deferred.namespace(),
                  deferred.sourceVersion(),
                  deferred.sourceFingerprint(),
                  deferred.index(),
                  deferred.name(),
                  deferred.source(),
                  context.id(),
                  context.semantics(),
                  org.integratedmodelling.common.knowledge.GeometryRepository.INSTANCE
                      .sanitize(observationActuator.getCoverage())
                      .encode(),
                  deferred.reasonerId(),
                  deferred.semanticRevision(),
                  occurrences,
                  context));
    }
    int stage = 0;
    for (var contextualizer : model.getComputation()) {

      Map<String, Object> overriddenParameters = new HashMap<>();
      for (var port :
          resolutionGraph.memberQualityInputs.getOrDefault(model, java.util.Map.of()).keySet())
        overriddenParameters.put(port, Identifier.create(port));
      for (var deferred : resolutionGraph.classifierDependencies.getOrDefault(model, List.of()))
        if (deferred.name() != null)
          overriddenParameters.put(deferred.name(), Identifier.create(deferred.name()));
      // Named prerequisite ports are bound to child actuator names, not to producer graph IDs.
      for (var edge : resolutionGraph.graph().outgoingEdgesOf(model)) {
        if (edge.localName != null
            && !(observationActuator.getEffect() == Actuator.Effect.SEMANTIC_UPDATE
                && edge.localName.equals("members")))
          overriddenParameters.put(edge.localName, Identifier.create(edge.localName));
      }
      // If there is a link from the strategy, the contextualizer carries the transformation
      //  localName to be matched with any input tags from the prototype
      if (contextualizer.getServiceCall() != null) {
        var prototype = resolutionGraph.getServiceInfo(contextualizer.getServiceCall().getUrn());
        if (prototype != null && !prototype.listInputs().isEmpty()) {
          var names = prototype.listInputs().stream().map(ServiceInfo.Argument::getName)
              .collect(java.util.stream.Collectors.toSet());
          var optional = model.getDependencies().stream().filter(Observable::isOptional)
              .map(ProcessModelBindings::name).filter(names::contains).distinct().sorted().toList();
          observationActuator.getData().put(
              Actuator.OPTIONAL_INPUTS_KEY + observationActuator.getComputation().size(), optional);
        }
        if (prototype != null && prototype.listOutputs().size() > 1
            && observation != null && observation.getObservable().is(SemanticType.QUALITY)) {
          bindInitializationOutputs(observationActuator, observation, model, prototype);
        }
        if (prototype != null && localName != null) {
          if (model.getObservables().getFirst().getContextualization()
              == org.integratedmodelling.klab.api.knowledge.Contextualization.TRANSFORMATION) {
            var port = stage == 0 ? ResolutionCompiler.transformerBasePort(prototype, localName)
                : localName;
            if (port != null && prototype.listInputs().stream()
                .anyMatch(input -> port.equals(input.getName()))) {
              overriddenParameters.put(port, Identifier.create(localName));
            }
          } else {
            prototype.listInputs().stream()
                .filter(input -> input.getTags().contains(ServiceInfo.Tag.INPUT)
                    || input.getName().equals(localName))
                .findFirst()
                .ifPresent(input ->
                    overriddenParameters.put(input.getName(), Identifier.create(localName)));
          }
        }
      }
      var lexicalConstraints =
          new java.util.ArrayList<
              org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint>();
      if (model.getNamespace() != null)
        lexicalConstraints.add(
            org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint.of(
                org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint.Type
                    .ResolutionNamespace,
                model.getNamespace()));
      if (model.getProjectName() != null)
        lexicalConstraints.add(
            org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint.of(
                org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint.Type
                    .ResolutionProject,
                model.getProjectName()));
      observationActuator
          .getComputationConstraints()
          .put(observationActuator.getComputation().size(), lexicalConstraints);
      if (memberBehavior != null)
        observationActuator.getData().put(
            ObservationBehavior.COMPUTATION_KEY + observationActuator.getComputation().size(), memberBehavior);
      if (instantiationResolution != null)
        observationActuator.getData().put(
            org.integratedmodelling.klab.api.knowledge.InstantiationResolution.DATA_PREFIX
                + observationActuator.getComputation().size(),
            org.integratedmodelling.klab.utilities.Utils.Json.asString(instantiationResolution));
      if (occurrenceSchedule != null) {
        observationActuator
            .getOccurrenceSchedules()
            .put(observationActuator.getComputation().size(), occurrenceSchedule);
      }
      var compiledCall = adaptContextualizer(contextualizer, overriddenParameters, model);
      if (observation != null && stage == model.getComputation().size() - 1) {
        compiledCall = ClassificationProjection.bind(
            compiledCall, model, observation.getObservable(), scope);
      }
      observationActuator.getComputation().add(compiledCall);
      stage++;
    }

    if (observationActuator.getObservation() != null
        && observationActuator.getObservation().getObservable().is(SemanticType.QUALITY)) {
      var shardingStrategy =
          org.integratedmodelling.klab.api.data.ShardingAnnotations.parse(
              observationActuator.getObservation().getAnnotations());
      ((ActuatorImpl) observationActuator).setShardingStrategy(shardingStrategy);
    }
  }

  private void bindInitializationOutputs(
      Actuator actuator, Observation target, Model model, ServiceInfo prototype) {
    var plan = InitializationOutputs.fromModel(model, target.getObservable(), prototype);
    var previous = actuator.getData().putIfAbsent(
        InitializationOutputs.DATA_KEY,
        org.integratedmodelling.klab.utilities.Utils.Json.asString(plan));
    if (previous != null) throw new KlabIllegalStateException("Competing initialization outputs");
  }

  /** S1 metadata only: the runtime capability gate prevents premature INIT execution. */
  private org.integratedmodelling.klab.api.digitaltwin.OccurrenceSchedule compileOccurrenceSchedule(
      Actuator actuator, Model model) {
    if (model.getObservables().isEmpty()) return null;
    var primary = model.getObservables().getFirst();
    if (primary.is(SemanticType.EVENT) && !primary.getSemantics().isCollective()) {
      ((ActuatorImpl) actuator).setExecutionRole(Actuator.ExecutionRole.EVENT);
      return null;
    }
    var role =
        primary.is(SemanticType.PROCESS)
            ? Actuator.ExecutionRole.PROCESS
            : primary.is(SemanticType.EVENT) && primary.getSemantics().isCollective()
                ? Actuator.ExecutionRole.EVENT_INSTANTIATOR
                : Actuator.ExecutionRole.INITIALIZATION;
    if (role == Actuator.ExecutionRole.INITIALIZATION) return null;
    if (!(actuator instanceof ActuatorImpl implementation)) {
      throw new KlabIllegalStateException("Occurrence compilation requires a portable actuator");
    }
    try {
      var accepted =
          actuator
              .getData()
              .get(org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.DATA_KEY);
      if (accepted != null) {
        var negotiation =
            org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
                accepted.toString(),
                org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.class);
        if (!model.getUrn().equals(negotiation.model()))
          throw new KlabIllegalStateException("Schedule model mismatch");
        implementation.setExecutionRole(role);
        return negotiation.effective();
      }
      var declared =
          org.integratedmodelling.klab.api.digitaltwin.OccurrenceSchedule.fromModel(
              model.getAnnotations());
      var javaSchedules =
          new ArrayList<org.integratedmodelling.klab.api.digitaltwin.OccurrenceSchedule>();
      for (var computation : model.getComputation()) {
        if (computation.getServiceCall() != null) {
          var prototype = resolutionGraph.getServiceInfo(computation.getServiceCall().getUrn());
          if (prototype != null && prototype.getOccurrenceSchedule() != null) {
            javaSchedules.add(prototype.getOccurrenceSchedule());
          }
        }
      }
      var selected =
          org.integratedmodelling.klab.api.digitaltwin.OccurrenceSchedule.select(
              declared, javaSchedules);
      if ((declared != null
              && (declared.minStep() != null
                  || declared.maxStep() != null
                  || !declared.overridable()))
          || javaSchedules.stream().anyMatch(s -> s.minStep() != null || s.maxStep() != null))
        throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
            "Constrained occurrence requires accepted candidate negotiation");
      if (model.getComputation().isEmpty()) {
        throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
            "Scheduled occurrence model has no executable computation");
      }
      implementation.setExecutionRole(role);
      return selected;
    } catch (org.integratedmodelling.klab.api.exceptions.KlabValidationException e) {
      throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
          "Occurrence schedule for model " + model.getUrn() + ": " + e.getMessage());
    }
  }

  private boolean isMainObservable(Observable observable, Model model) {
    for (int i = 0; i < model.getObservables().size(); i++) {
      if (ValueOperatorPlan.compatible(observable, model.getObservables().get(i))
          && observable.getSemantics().equals(model.getObservables().get(i).getSemantics())) {
        return i == 0;
      }
    }
    if (model.getObservables().isEmpty()
        || !ValueOperatorPlan.compatible(observable, model.getObservables().getFirst())) return false;
    var reasoner = scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);
    return reasoner != null
        && reasoner.resolves(
            observable,
            model.getObservables().getFirst(),
            scope.getContextObservation() == null
                ? null
                : scope.getContextObservation().getObservable());
  }

  private boolean hasClassifierDependencies(Actuator actuator) {
    return actuator.getCollectiveSelectionDependency() != null
        || !actuator.getClassifierDependencies().isEmpty()
        || actuator.getChildren().stream().anyMatch(this::hasClassifierDependencies);
  }

  private List<Actuator> compileOperation(
      OperationTarget target, Geometry support, String localName) {

    var result = new ArrayList<Actuator>();

    for (var edge : resolutionGraph.graph().outgoingEdgesOf(target)) {
      if (!(resolutionGraph.graph().getEdgeTarget(edge) instanceof ObservationStrategy strategy))
        throw new KlabIllegalStateException("Operation target must resolve through a strategy");
      var actuator = new ActuatorImpl();
      actuator.setActuatorType(Actuator.Type.UPDATE);
      actuator.setEffect(Actuator.Effect.SEMANTIC_UPDATE);
      actuator.setOperationObservable(target.observable());
      actuator.setModelDependency(target.modelDependency());
      actuator.setContextualization(target.observable().getContextualization());
      actuator.setName(localName == null ? target.observable().getName() : localName);
      // ID zero means there is no result observation. Runtime node identity is transientId.
      actuator.setCoverage(Geometry.forTransport(edge.coverage));
      actuator.setResolvedGeometry(Geometry.forTransport(support));
      actuator.setRequestedSupport(Geometry.forTransport(support));
      actuator.setStrategyUrn(strategy.getUrn());
      compileStrategy(actuator, null, edge.coverage, strategy);
      if (resolutionGraph.classificationChecks.contains(strategy))
        actuator.getData().put(Actuator.CLASSIFICATION_CHECK_ONLY, true);
      var binding = new ActuatorImpl.TargetBindingImpl();
      if (actuator.getContextualization()
          == org.integratedmodelling.klab.api.knowledge.Contextualization.CLASSIFICATION) {
        binding.setKind(Actuator.TargetBinding.Kind.COHORT_MEMBERS);
        int index = 0;
        for (var child : actuator.getChildren()) {
          if ("members".equals(child.getName())) {
            String name = "members_" + index++;
            ((ActuatorImpl) child).setName(name);
            binding.getSources().add(name);
          }
        }
        if (binding.getSources().isEmpty())
          throw new KlabIllegalStateException("Classification has no resolved member cohort");
      } else {
        binding.setKind(Actuator.TargetBinding.Kind.OBSERVATION);
        binding.setTarget(Observation.forTransport(target.context()));
      }
      actuator.getTargetBindings().add(binding);
      result.add(actuator);
    }
    return result;
  }

  private void addObserverContribution(Actuator actuator, ObserverContribution contribution) {
    var entries = new ArrayList<String>();
    if (actuator.getData().get(OBSERVER_CONTRIBUTIONS) instanceof List<?> existing)
      for (var entry : existing) {
        if (!(entry instanceof String text))
          throw new KlabIllegalStateException("Malformed observer contribution");
        entries.add(text);
      }
    entries.add(org.integratedmodelling.klab.utilities.Utils.Json.asString(contribution));
    actuator.getData().put(OBSERVER_CONTRIBUTIONS, List.copyOf(entries));
  }

  /**
   * The request stays in operationObservable. Mixed contributions keep their original implicit
   * wrapper and carry separate support/provenance, never a fictitious uniform specific observer.
   */
  private void refineObserverResult(Actuator actuator) {
    var requested = actuator.getOperationObservable();
    if (requested == null
        || requested.getObserverSemantics() != null
        || !(requested instanceof org.integratedmodelling.common.knowledge.ObservableImpl original)
        || !(actuator.getObservation() instanceof ObservationImpl target)
        || !(actuator.getData().get(OBSERVER_CONTRIBUTIONS) instanceof List<?> entries)
        || entries.isEmpty()) return;
    String uniform = null;
    for (var entry : entries) {
      var contribution =
          org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
              entry.toString(), ObserverContribution.class);
      if (contribution.modelUrn() == null
          || contribution.observerUrn() == null
          || contribution.revision() < 0) return;
      if (uniform != null && !uniform.equals(contribution.observerUrn())) return;
      uniform = contribution.observerUrn();
    }
    var observer = scope.getService(Reasoner.class).resolveConcept(uniform);
    if (observer == null || !observer.is(SemanticType.AGENT))
      throw new KlabIllegalStateException("Producing observer is no longer an Agent");
    var result =
        org.integratedmodelling.common.knowledge.ObservableImpl.withObserverSemantics(
            original, observer);
    target.setObservable(result);
  }

  private void compileModelInputs(Actuator observationActuator, ObservationStrategy observationStrategy,
      Model model) {
    for (var edge : resolutionGraph.graph().outgoingEdgesOf(model)) {

      var child = resolutionGraph.graph().getEdgeTarget(edge);
      var coverage = edge.coverage;

      if (child instanceof OperationTarget operation) {
        boolean deferred =
            resolutionGraph.classifierDependencies.getOrDefault(model, List.of()).stream()
                .anyMatch(plan -> plan.operations().containsValue(operation));
        if (!deferred)
          observationActuator
              .getChildren()
              .addAll(compileOperation(operation, coverage, edge.localName));
      } else if (child instanceof Observation dependentObservation) {
        observationActuator
            .getChildren()
            .addAll(
                compileObservation(
                    dependentObservation, coverage, observationStrategy, edge.localName));
      } else if (child instanceof Observable observable) {
        observationActuator
            .getChildren()
            .add(
                compileReference(
                    resolutionGraph.getResolved(edge.observationId),
                    coverage,
                    edge.localName,
                    edge.scheduleRequest));
      }
    }
  }

  private Actuator compileReference(
      Observation observation,
      Geometry coverage,
      String localName,
      org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.Request request) {
    var ret = new ActuatorImpl();
    if (request != null)
      ret.getData()
          .put(
              org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.REQUEST_KEY,
              org.integratedmodelling.klab.utilities.Utils.Json.asString(request));
    ret.setObservation(Observation.forTransport(observation));
    ret.setId(observation.getId());
    ret.setName(localName == null ? observation.getObservable().getName() : localName);
    ret.setCoverage(Geometry.forTransport(coverage));
    ret.setResolvedCoverage(observation.getResolvedCoverage());
    ret.setActuatorType(Actuator.Type.REFERENCE);
    if (Boolean.TRUE.equals(observation.getMetadata().get(Actuator.COMPLETE_COHORT_REFERENCE))) {
      ret.getData().put(Actuator.COMPLETE_COHORT_REFERENCE, true);
      ret.getData()
          .put(
              Actuator.COMPLETE_COHORT_OPERATION,
              observation.getMetadata().get(Actuator.COMPLETE_COHORT_OPERATION));
    }
    return ret;
  }

  /**
   * Turn each contextualizer into a runtime-supported call and return the call.
   *
   * @param contextualizer
   * @return
   */
  private ServiceCall adaptContextualizer(
      Contextualizable contextualizer, Map<String, Object> parameters, Model model) {

    ServiceCall ret = null;

    if (contextualizer.getServiceCall() != null) {
      ret =
          parameters.isEmpty()
              ? contextualizer.getServiceCall()
              : new ServiceCallImpl(contextualizer.getServiceCall(), parameters);
    } else if (!contextualizer.getResourceUrns().isEmpty()) {
      ret =
          new ServiceCallImpl(
              RuntimeService.CoreFunctor.URN_RESOLVER.getServiceCallName(),
              "urns",
              contextualizer.getResourceUrns());
    } else if (contextualizer.getMappingReference() != null) {
      ret = org.integratedmodelling.klab.runtime.language.ModelValidationGate
          .mappingCall(model,contextualizer,scope);
      if (model.getNamespace() != null && !model.getNamespace().isBlank()) {
        var receipt = resolutionGraph.admission(model);
        var invocation = ret.getParameters().get("mappingUrn", String.class);
        var revision = ret.getParameters().get("mappingRevision", String.class);
        if (receipt == null || !revision.equals(receipt.mappingRevisions().get(invocation)))
          throw new KlabIllegalStateException("Mapping changed after model admission " + invocation);
      }
    } else if (contextualizer.getAccordingTo() != null) {
      var codelist = resolveCodelist(contextualizer.getAccordingTo(), model);
      ret =
          new ServiceCallImpl(
              RuntimeService.CoreFunctor.LUT_RESOLVER.getServiceCallName(),
              "accordingTo",
              contextualizer.getAccordingTo(),
              "codelist",
              codelist);
    } else if (contextualizer.getClassification() != null) {
      ret =
          new ServiceCallImpl(
              RuntimeService.CoreFunctor.LUT_RESOLVER.getServiceCallName(),
              "classification",
              contextualizer.getClassification());
    } else if (contextualizer.getLookupTable() != null) {
      ret =
          new ServiceCallImpl(
              RuntimeService.CoreFunctor.LUT_RESOLVER.getServiceCallName(),
              "lookupTable",
              contextualizer.getLookupTable());
    } else if (contextualizer.getExpression() != null) {
      var functor = switch (contextualizer.getAction()) {
        case DO -> RuntimeService.CoreFunctor.PROCEDURE;
        case INTEGRATE -> RuntimeService.CoreFunctor.RATE_INTEGRATOR;
        case null, default -> RuntimeService.CoreFunctor.EXPRESSION_RESOLVER;
      };
      ret =
          new ServiceCallImpl(
              functor.getServiceCallName(),
              "expression",
              contextualizer.getExpression());
    } else if (contextualizer.getLiteral() != null) {
      ret =
          new ServiceCallImpl(
              RuntimeService.CoreFunctor.CONSTANT_RESOLVER.getServiceCallName(),
              "value",
              contextualizer.getLiteral());
    }

    // TODO add remaining info from the contextualizable in the call's metadata
    // TODO more?
    if (ret != null && contextualizer.getTargetId() != null) {
      if (contextualizer.getTarget() != null)
        ret.getParameters().put("_target", contextualizer.getTarget());
      ret.getParameters().put("_targetId", contextualizer.getTargetId());
    }

    if (ret != null) {
      ret = new ServiceCallImpl(ret);
      ret.getParameters().replaceAll((key, value) -> Geometry.valueForTransport(value));
    }

    return ret;
  }

  org.integratedmodelling.klab.api.knowledge.Codelist resolveCodelist(
      String authorityId, Model model) {
    if (model.getObservables().isEmpty())
      throw new KlabValidationException("according to requires a semantic model output");
    var semantics = model.getObservables().getFirst().getSemantics();
    if (!semantics.is(SemanticType.CLASS))
      throw new KlabValidationException(
          "according to " + authorityId + " requires the model to produce type of X");
    var reasoner = scope.getService(Reasoner.class);
    if (reasoner == null)
      throw new KlabIllegalStateException("according to requires a Reasoner service");
    var root = reasoner.describedType(semantics);
    if (root == null || !root.is(SemanticType.PREDICATE))
      throw new KlabValidationException(
          "Cannot determine the predicate X in the model output type of X");

    var services = new ArrayList<>(scope.getServices(ResourcesService.class));
    var preferredServiceIds = new LinkedHashSet<String>();
    if (root.getServiceId() != null) preferredServiceIds.add(root.getServiceId());
    if (model.getObservables().getFirst().getServiceId() != null)
      preferredServiceIds.add(model.getObservables().getFirst().getServiceId());
    if (model.getServiceId() != null) preferredServiceIds.add(model.getServiceId());
    if (root.getServiceId() != null)
      services.removeIf(service -> !root.getServiceId().equals(service.serviceId()));
    services.sort(
        Comparator.comparingInt(
            service -> preferredServiceIds.contains(service.serviceId()) ? 0 : 1));

    org.integratedmodelling.klab.api.knowledge.Codelist found = null;
    for (var resources : services) {
      var candidate =
          resources.retrieve(
              root.getUrn(), org.integratedmodelling.klab.api.knowledge.Codelist.class, scope);
      if (candidate == null) continue;
      found = candidate;
      break;
    }
    if (found == null)
      throw new KlabValidationException(
          "No Resources service owns the concept hierarchy rooted at " + root.getUrn());
    if (!found.getAuthorityIds().contains(authorityId))
      throw new KlabValidationException(
          "Concept hierarchy "
              + root.getUrn()
              + " has no @code annotations for scheme "
              + authorityId);
    if (found.codes(authorityId).isEmpty())
      throw new KlabValidationException(
          "Code scheme " + authorityId + " is empty below " + root.getUrn());
    return found;
  }
}
