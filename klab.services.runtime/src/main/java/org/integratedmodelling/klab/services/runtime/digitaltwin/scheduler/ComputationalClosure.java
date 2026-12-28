package org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler;

import java.util.*;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.digitaltwin.*;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Cohort;
import org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding;
import org.integratedmodelling.klab.api.knowledge.DistributedQualityBinding;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.utilities.Utils;

/** Computational dependency closure; descriptive reachability never supplies execution ordering. */
public final class ComputationalClosure {
  private ComputationalClosure() {}

  /**
   * A cohort is a dependency catalogue, not an executable observation. This validates its
   * association only; the consumer must still obtain fresh issued query evidence.
   */
  static void requireCollectiveInput(
      Cohort cohort, KnowledgeGraph.Link edge, Actuator plan, ContextScope scope) {
    if (!ProcessPlan.PREREQUISITE.equals(edge.properties().get(ProcessPlan.EDGE_ROLE)))
      throw new IllegalStateException("Unbound collective computational prerequisite");
    if (edge.properties().containsKey(DistributedQualityDependencies.EDGE)) {
      DistributedQualityDependencies.requireCohort(cohort, edge, plan, scope);
      return;
    }
    boolean reduction = plan.getData().containsKey(CollectiveReductionBinding.DATA_KEY);
    var edgeBinding = edge.properties().get(CollectiveReductionBinding.DATA_KEY);
    if (reduction) {
      var binding =
          Utils.Json.parseObject(
              plan.getData().get(CollectiveReductionBinding.DATA_KEY).toString(),
              CollectiveReductionBinding.class);
      if (edgeBinding == null
          || !edgeBinding
              .toString()
              .equals(plan.getData().get(CollectiveReductionBinding.DATA_KEY).toString())
          || !java.util.Objects.equals(
              edge.properties().get(ProcessPlan.COLLECTIVE_COHORT_OBSERVABLE),
              cohort.getObservable().getUrn()))
        throw new IllegalStateException(
            "Collective edge disagrees with its certified reduction input");
      MembershipInputChange.requireCohortOperand(
          scope, binding.operand(), cohort.getObservable().getUrn());
    } else if (edge.properties().containsKey(
        org.integratedmodelling.klab.services.runtime.SelectedQueryInput.DATA_KEY)) {
      var child = org.integratedmodelling.klab.services.runtime.SelectedQueryInput.requireBinding(
          edge.properties().get(org.integratedmodelling.klab.services.runtime.SelectedQueryInput.DATA_KEY), plan);
      if (!Objects.equals(edge.properties().get(ProcessPlan.COLLECTIVE_COHORT_OBSERVABLE),
          cohort.getObservable().getUrn()))
        throw new IllegalStateException("Selected-query cohort header changed");
      MembershipInputChange.requireCohortOperand(
          scope, child.getObservable().getUrn(), cohort.getObservable().getUrn());
    } else {
      var original = edge.properties().get(ProcessPlan.COLLECTIVE_SOURCE_OBSERVATION);
      if (!(original instanceof Number id)
          || plan.getChildren().stream()
              .noneMatch(
                  c ->
                      c.getObservation() != null
                          && c.getObservation().getId() == id.longValue()
                          && c.getObservation().getObservable().getSemantics().isCollective()))
        throw new IllegalStateException(
            "Collective edge disagrees with original model input bindings");
      if (!java.util.Objects.equals(
          edge.properties().get(ProcessPlan.COLLECTIVE_COHORT_OBSERVABLE),
          cohort.getObservable().getUrn()))
        throw new IllegalStateException("Collective cohort header changed");
      var child =
          plan.getChildren().stream()
              .filter(
                  c ->
                      c.getObservation() != null
                          && c.getObservation().getId() == ((Number) original).longValue())
              .findFirst()
              .orElseThrow();
      MembershipInputChange.requireCohortOperand(
          scope, child.getObservation().getObservable().getUrn(), cohort.getObservable().getUrn());
    }
  }

  public static List<Observation> ordered(
      Observation seed, long bearer, Geometry support, KnowledgeGraph graph, ContextScope scope) {
    return dispatch(seed, bearer, support, graph, scope).order();
  }

  public static List<Observation> ordered(
      Cohort seed, long bearer, Geometry support, KnowledgeGraph graph, ContextScope scope) {
    return dispatch(seed, bearer, support, graph, scope).order();
  }

  /** Reuse already validated causal edges. Walking the reverse graph again for each
   * triggered mapper would load every member even for a single changed observation. */
  record Dispatch(List<Observation> order, Map<Long, Set<Long>> dependencies) {
    boolean triggered(Observation consumer, Observation seed, java.util.function.LongPredicate changed) {
      for (long input : dependencies.getOrDefault(consumer.getId(), Set.of()))
        if (input == seed.getId() || changed.test(input)) return true;
      return false;
    }
  }

  static Dispatch dispatch(
      org.integratedmodelling.klab.api.data.RuntimeAsset seed,
      long bearer,
      Geometry support,
      KnowledgeGraph graph,
      ContextScope scope) {
    var roots = new TreeMap<Long, org.integratedmodelling.klab.api.data.RuntimeAsset>();
    roots.put(seed.getId(), seed);
    for (var edge :
        graph.getLinks(
            seed,
            GraphModel.Relationship.Direction.OUTGOING,
            scope,
            GraphModel.Relationship.AFFECTS)) {
      if (seed instanceof Observation
          && ProcessPlan.INFLUENCE.equals(edge.properties().get(ProcessPlan.EDGE_ROLE))
          && edge.target() instanceof Observation quality
          && eligible(quality, bearer, seed.getId(), support)) roots.put(quality.getId(), quality);
    }
    return ordered(roots,seed,bearer,support,graph,scope,false);
  }

  /** One topological order for all changed inputs of a bearer, including diamonds. */
  static List<Observation> inherited(Collection<Observation> inputs, long bearer,
      KnowledgeGraph graph, ContextScope scope) {
    var roots = new TreeMap<Long, org.integratedmodelling.klab.api.data.RuntimeAsset>();
    for (var input : inputs) {
      if (!input.isInherited() || input.getParentId()!=bearer || bearer<=0)
        throw new IllegalStateException("Changed input has a different native bearer");
      roots.put(input.getId(),input);
    }
    return ordered(roots,roots.firstEntry().getValue(),bearer,null,graph,scope,true).order();
  }

  private static Dispatch ordered(
      Map<Long, org.integratedmodelling.klab.api.data.RuntimeAsset> roots,
      org.integratedmodelling.klab.api.data.RuntimeAsset seed, long bearer, Geometry support,
      KnowledgeGraph graph, ContextScope scope, boolean inherited) {
    var queue = new ArrayDeque<>(roots.values());
    var visited = new HashSet<Long>();
    var selected = new TreeMap<Long, Observation>();
    var dependencies = new HashMap<Long, Set<Long>>();
    Map<Long, DistributedQualityDependencies.Inputs> projections = null;
    while (!queue.isEmpty()) {
      var source = queue.removeFirst();
      if (!visited.add(source.getId())) continue;
      for (var edge :
          graph.getLinks(
              source,
              GraphModel.Relationship.Direction.OUTGOING,
              scope,
              GraphModel.Relationship.AFFECTS)) {
        var projection = edge.properties().containsKey(DistributedQualityDependencies.EDGE);
        // Only a verified subscription may cross the member/container boundary. Subsequent
        // ordinary dependencies execute in that consumer's native bearer.
        var owner = projections != null && selected.containsKey(source.getId())
            ? ((Observation) source).getParentId() : bearer;
        if (!ProcessPlan.PREREQUISITE.equals(edge.properties().get(ProcessPlan.EDGE_ROLE))
            || !(edge.target() instanceof Observation target)
            || roots.containsKey(target.getId())
            || target.isInherited()
            || (inherited && target.getParentId()!=bearer)
            || !eligible(target, owner, seed.getId(),
                inherited ? ((Observation)source).getGeometry() : support,
                seed instanceof Cohort || projection)
            || !graph.isObservationCurrent(target, scope)) continue;
        var encoded = target.getMetadata().get(Scheduler.PLAN_METADATA_KEY);
        if (encoded == null)
          throw new IllegalStateException(
              "Causal computation has no portable input bindings; re-resolve " + target.getUrn());
        var plan = Utils.Json.parseObject(encoded.toString(), Actuator.class);
        if (plan.getExecutionRole() != Actuator.ExecutionRole.INITIALIZATION
            || plan.getActuatorType() == Actuator.Type.REFERENCE) continue;
        if (plan.getComputation().isEmpty()
            && !plan.getData().containsKey(CollectiveReductionBinding.DATA_KEY)
            && !plan.getData().containsKey(DistributedQualityBinding.DATA_KEY)
            && !plan.getData().containsKey(ValueOperatorPlan.DATA_KEY)) continue;
        if (source instanceof Cohort cohort) {
          requireCollectiveInput(cohort, edge, plan, scope);
        } else if (projection) {
          if (projections == null) projections = new HashMap<>();
          var receipt = projections.computeIfAbsent(target.getId(),
              ignored -> DistributedQualityDependencies.requirePlan(target, plan));
          if (!DistributedQualityDependencies.active((Observation) source, edge, receipt)) continue;
        } else if (plan.getChildren().stream()
            .noneMatch(
                c -> c.getObservation() != null && c.getObservation().getId() == source.getId()))
          throw new IllegalStateException(
              "Causal edge disagrees with original model input bindings");
        selected.put(target.getId(), target);
        dependencies
            .computeIfAbsent(target.getId(), ignored -> new HashSet<>())
            .add(source.getId());
        queue.add(target);
      }
    }
    var result = new ArrayList<Observation>();
    var completed = new HashSet<>(roots.keySet());
    while (!selected.isEmpty()) {
      var ready =
          selected.keySet().stream()
              .filter(id -> completed.containsAll(dependencies.getOrDefault(id, Set.of())))
              .toList();
      if (ready.isEmpty()) throw new IllegalStateException("Cycle in causal model computations");
      for (var id : ready) {
        result.add(selected.remove(id));
        completed.add(id);
      }
    }
    return new Dispatch(List.copyOf(result), dependencies);
  }

  private static boolean eligible(
      Observation quality, long bearer, long occurrence, Geometry support) {
    return eligible(quality, bearer, occurrence, support, false);
  }

  private static boolean eligible(
      Observation quality, long bearer, long occurrence, Geometry support, boolean cohortInput) {
    var repository = org.integratedmodelling.common.knowledge.GeometryRepository.INSTANCE;
    var boundary = repository.scale(support);
    boolean instant =
        boundary.getTime() != null
            && boundary.getTime().getStart() != null
            && boundary.getTime().getEnd() != null
            && boundary.getTime().getStart().getMilliseconds()
                == boundary.getTime().getEnd().getMilliseconds();
    // Quality temporal geometry records computed support, not the lifetime of its bearer.
    // Event boundaries may extend that support, including beyond the original simulation horizon.
    var space = instant ? repository.scale(quality.getGeometry()).getSpace() : null;
    return quality.getId() > 0
        && quality.getObservable().is(SemanticType.QUALITY)
        && (cohortInput
            || quality.getParentId() <= 0
            || quality.getParentId() == bearer
            || quality.getParentId() == occurrence)
        && (instant
            ? space == null || boundary.getSpace() == null || space.intersects(boundary.getSpace())
            : ConsequenceClosure.overlaps(quality.getGeometry(), support));
  }
}
