package org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler;

import java.util.*;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.ProcessPlan;
import org.integratedmodelling.klab.api.knowledge.Cohort;
import org.integratedmodelling.klab.api.knowledge.DistributedQualityBinding;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.utilities.Utils;

/**
 * Durable scheduler subscriptions for an actual projected observation. An edge wakes the
 * consumer. The restored mapper still has to re-discover the authorized current members
 * and validate their native observations before writing any values.
 */
public final class DistributedQualityDependencies {
  private DistributedQualityDependencies() {}

  public static final String INPUTS = "im:distributed-quality-inputs";
  static final String EDGE = "distributedInput";
  private static final String COHORT = "cohort", MEMBER = "member", VALUE = "value";

  // Positive keys identify all candidates, including those currently excluded (value zero).
  // Keep the IDs of retired subscriptions to avoid duplicate edges when a member re-enters.
  record Inputs(long cohort, long context, String plan, Map<Long, Long> candidates, Set<Long> retired) {
    boolean subscribed(long member) {
      return candidates.containsKey(member) || retired.contains(member);
    }
  }

  private static Inputs inputs(Object encoded) {
    if (!(encoded instanceof String json))
      throw new IllegalStateException("Missing distributed quality input evidence");
    return Utils.Json.parseObject(json, Inputs.class);
  }

  /** Called after validating the exact local collection and before committing its projection. */
  public static void record(ServiceContextScope scope, Observation output,
      Observation collectiveView, List<Observation> candidates, MemberQualityCollection collection,
      String plan) {
    var transaction = scope.getCurrentTransaction();
    var request = Objects.requireNonNull(collection.getRequest());
    var binding = Utils.Json.parseObject(plan, DistributedQualityBinding.class);
    var context = scope.getContextObservation();
    var id = collectiveView.getMetadata().get(Metadata.IM_QUERY_COHORT_ID, Number.class);
    if (transaction == null || transaction.isFailed() || scope.isInterrupted()
        || context == null || context.getId() <= 0 || context.getId() != request.container().contextId()
        || output.getParentId() > 0 && output.getParentId() != context.getId()
        || id == null || id.longValue() <= 0
        || !Objects.equals(binding.members(), request.members())
        || !Objects.equals(binding.quality(), request.quality())
        || !Objects.equals(binding.members(), collectiveView.getObservable().getUrn()))
      throw new IllegalStateException("Projection does not match the admitted discovery and container");
    long cohortId = id.longValue();
    var previous = output.getMetadata().get(INPUTS);
    var old = previous == null ? null : inputs(previous);
    if (old != null && (old.context() != context.getId() || old.cohort() != cohortId
        || !old.plan().equals(plan)))
      throw new IllegalStateException("Projection source changed. Resolve the outer quality again");

    var active = new TreeMap<Long,Long>();
    var retired = new TreeSet<Long>();
    if (old != null) {
      retired.addAll(old.retired());
      old.candidates().forEach((member, quality) -> {
        retired.add(member);
        if (quality > 0) retired.add(quality);
      });
    }
    for (var member : candidates) {
      if (member.getId() <= 0 || active.putIfAbsent(member.getId(), 0L) != null)
        throw new IllegalStateException("Uncommitted or duplicate projection member");
      retired.remove(member.getId());
    }
    for (var entry : collection.getEntries()) {
      long member = entry.getMember().getId();
      var quality = entry.getQuality();
      if (quality.getId() <= 0 || quality.getParentId() != member
          || !active.replace(member, 0L, quality.getId()))
        throw new IllegalStateException("Native result is not bound to a unique discovery member");
      retired.remove(quality.getId());
    }
    var next = new Inputs(cohortId, context.getId(), plan, active, retired);
    if (next.equals(old)) return;

    if (old == null) {
      var graph = scope.getDigitalTwin().getKnowledgeGraph();
      var cohort = graph instanceof KnowledgeGraphNeo4j neo
          ? neo.cohortHeader(cohortId, scope) : graph.getAsset(cohortId, scope, Cohort.class);
      if (cohort == null || cohort.getId() != cohortId || cohort.getObservable() == null)
        throw new IllegalStateException("Projection cohort is unavailable");
      var header = cohort.getObservable().getUrn();
      MembershipInputChange.requireCohortOperand(scope, binding.members(), header);
      transaction.link(cohort, output, GraphModel.Relationship.AFFECTS,
          ProcessPlan.EDGE_ROLE, ProcessPlan.PREREQUISITE, EDGE, COHORT,
          ProcessPlan.COLLECTIVE_COHORT_OBSERVABLE, header);
    }
    var newMembers = new ArrayList<Observation>();
    for (var member : candidates)
      if (old == null || !old.subscribed(member.getId())) newMembers.add(member);
    link(transaction, output, newMembers, MEMBER);
    var newValues = new ArrayList<Observation>();
    for (var entry : collection.getEntries()) {
      var quality = entry.getQuality();
      if (old == null || !Objects.equals(old.candidates().get(quality.getParentId()), quality.getId())
          && !old.retired().contains(quality.getId()))
        newValues.add(quality);
    }
    link(transaction, output, newValues, VALUE);
    transaction.afterRollback(() -> {
      if (previous == null) output.getMetadata().remove(INPUTS);
      else output.getMetadata().put(INPUTS, previous);
    });
    output.getMetadata().put(INPUTS, Utils.Json.asString(next));
    transaction.update(output);
  }

  private static void link(DigitalTwin.Transaction transaction, Observation output,
      List<Observation> sources, String role) {
    if (sources.isEmpty()) return;
    if (transaction instanceof DigitalTwinImpl.TransactionImpl local)
      local.linkObservationInputs(output, sources, ProcessPlan.EDGE_ROLE,
          ProcessPlan.PREREQUISITE, EDGE, role);
    else for (var source : sources)
      transaction.link(source, output, GraphModel.Relationship.AFFECTS,
          ProcessPlan.EDGE_ROLE, ProcessPlan.PREREQUISITE, EDGE, role);
  }

  /** Parse only for a projection edge, once per consumer regardless of the changed source count. */
  static Inputs requirePlan(Observation target, Actuator plan) {
    var receipt = inputs(target.getMetadata().get(INPUTS));
    if (target.getId() <= 0 || target.getParentId() != receipt.context()
        || plan.getObservation() == null || target.getId() != plan.getObservation().getId()
        || !Objects.equals(plan.getData().get(DistributedQualityBinding.DATA_KEY), receipt.plan()))
      throw new IllegalStateException("Recorded projection disagrees with the restored actuator");
    return receipt;
  }

  static void requireCohort(Cohort cohort, KnowledgeGraph.Link edge, Actuator plan, ContextScope scope) {
    if (!(edge.target() instanceof Observation target)
        || !COHORT.equals(edge.properties().get(EDGE))
        || !Objects.equals(edge.properties().get(ProcessPlan.COLLECTIVE_COHORT_OBSERVABLE),
            cohort.getObservable().getUrn()))
      throw new IllegalStateException("Invalid projection cohort input");
    var receipt = requirePlan(target, plan);
    if (cohort.getId() != receipt.cohort())
      throw new IllegalStateException("Projection belongs to a different cohort");
    var binding = Utils.Json.parseObject(receipt.plan(), DistributedQualityBinding.class);
    MembershipInputChange.requireCohortOperand(scope, binding.members(), cohort.getObservable().getUrn());
  }

  static boolean active(Observation source, KnowledgeGraph.Link edge, Inputs receipt) {
    if (receipt.retired().contains(source.getId())) return false;
    var role = edge.properties().get(EDGE);
    if (MEMBER.equals(role) && receipt.candidates().containsKey(source.getId())
        || VALUE.equals(role) && Objects.equals(receipt.candidates().get(source.getParentId()), source.getId()))
      return true;
    throw new IllegalStateException("Projection dependency is absent from the committed input set");
  }
}
