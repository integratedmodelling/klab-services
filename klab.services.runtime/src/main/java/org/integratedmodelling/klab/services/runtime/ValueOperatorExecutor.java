package org.integratedmodelling.klab.services.runtime;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.knowledge.ValueMask;
import org.integratedmodelling.klab.runtime.storage.StorageReads;
import org.integratedmodelling.klab.runtime.storage.MemberFootprints;
import org.integratedmodelling.klab.runtime.language.MemberPresence;
import org.integratedmodelling.klab.runtime.storage.ValueConditionKernel;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.utilities.Utils;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.runtime.storage.ValueOperatorKernel;

/** Uses the same partitioned reads, transaction writers and cancellation as model computations. */
final class ValueOperatorExecutor extends AbstractExecutor {
  private final ValueOperatorKernel kernel;
  private final ValueOperatorPlan plan;
  private final RuntimeService runtime;
  private MemberFootprints presence;
  private List<Observation> groupMembers;
  private final ValueConditionKernel conditions;
  private final ConcurrentLinkedQueue<ValueMask.Part> excluded;

  ValueOperatorExecutor(ValueOperatorPlan plan, Observation observation, ContextScope scope,
      Map<String, Observation> dependencies, ShardExecution shards) {
    this(plan, observation, scope, dependencies, shards, null);
  }

  ValueOperatorExecutor(ValueOperatorPlan plan, Observation observation, ContextScope scope,
      Map<String, Observation> dependencies, ShardExecution shards, RuntimeService runtime) {
    super(null, observation, scope, dependencies, shards);
    this.plan = plan;
    this.runtime = runtime;
    validateFields(plan, observation, dependencies);
    boolean semantic = plan.expression().operations().stream().anyMatch(op -> op.operator() == ValueOperator.IS
        || op.operator() == ValueOperator.DOWN_TO);
    var reasoner = semantic ? scope.getService(Reasoner.class) : null;
    kernel = plan.selection() == null && plan.operands().isEmpty() && plan.expression().reduction() == null
        ? new ValueOperatorKernel(plan, observation.getObservable(), reasoner) : null;
    conditions = kernel == null
        ? new ValueConditionKernel(plan, observation.getObservable(), dependencies, reasoner) : null;
    excluded = conditions == null ? null : new ConcurrentLinkedQueue<>();
  }

  static void validateFields(ValueOperatorPlan plan, Observation observation, Map<String, Observation> fields) {
    var base = ObservableImpl.valueInput(observation.getObservable());
    if (!plan.input().equals(StorageScan.semantics(base)))
      throw new IllegalArgumentException("Invalid value operator base");
    boolean aligned = plan.selection() != null || !plan.operands().isEmpty() || plan.expression().reduction() != null;
    if (aligned)
      StorageReads.requireValueSupport(plan.expression(), observation.getGeometry());
    var ids = new HashSet<Long>();
    ids.add(observation.getId());
    for (var entry : plan.inputs().entrySet()) {
      var field = fields.get(entry.getKey());
      if (field == null || !ids.add(field.getId()) || field.getObservable().getValueExpression() != null
          || !entry.getValue().equals(StorageScan.semantics(field.getObservable())))
        throw new IllegalArgumentException("Invalid bound value input " + entry.getKey());
      if (aligned)
        StorageReads.requireAligned(observation.getGeometry(), field, entry.getKey());
    }
    if (plan.selection() == null
        && base.getArtifactType() != fields.get(ValueOperatorPlan.INPUT).getObservable().getArtifactType())
      throw new IllegalArgumentException("Invalid value operator input type");
    for (var binding : plan.operands()) {
      if (fields.get(binding.port()).getObservable().getArtifactType() != binding.type())
        throw new IllegalArgumentException("Wrong operand type at " + binding.owner());
    }
  }

  private static void checkActive(ContextScope context) {
    if (context.isInterrupted() || Thread.currentThread().isInterrupted())
      throw new java.util.concurrent.CancellationException("Member operation cancelled");
  }

  private static <T> T await(java.util.concurrent.Future<T> task, ContextScope context)
      throws InterruptedException, java.util.concurrent.ExecutionException {
    try {
      while (true) {
        checkActive(context);
        try {
          return task.get(250, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException pending) {
          // Recheck the parent before waiting for the next child.
        }
      }
    } finally {
      if (!task.isDone()) task.cancel(true);
    }
  }

  private List<Observation> discoverGroups(ServiceContextScope context) throws Exception {
    var request = plan.memberGroup();
    var parent = request.container().requireMemberContext(context);
    StorageReads.requireAligned(observation.getGeometry(), parent, request.members());
    var members = context.getService(Reasoner.class).resolveObservable(request.members());
    if (members == null || !request.members().equals(members.getUrn()) || members.isAbstract()
        || !members.getSemantics().isCollective() || members.getValueExpression() != null
        || !(members.is(org.integratedmodelling.klab.api.knowledge.SemanticType.SUBJECT)
            || members.is(org.integratedmodelling.klab.api.knowledge.SemanticType.AGENT)))
      throw new IllegalStateException("Invalid member group " + request.members());
    var nativeScope = context.forMemberSelection(observation.getObservable().getUrn());
    var view = MemberQualityResolution.view(request, nativeScope);
    var builder = new Observation.NaiveBuilder(members, nativeScope);
    builder.geometry(parent.getGeometry());
    checkActive(context);
    var resolved = await(runtime.submit(builder.make(), nativeScope), context);
    if (resolved == null || resolved.isEmpty())
      throw new IllegalStateException("No complete supplier for " + request.members());
    var query = new Observation.NaiveBuilder(members, nativeScope);
    query.geometry(parent.getGeometry());
    query.query();
    var completed = runtime.queryCollective(query.make(), nativeScope, null, view);
    return MemberQualityResolution.validateMembers(runtime, completed, view, context, true,
        () -> checkActive(context));
  }

  @Override public boolean execute(Scheduler.Event event, ServiceContextScope context,
      RuntimeService.ContextualizationScope results) {
    if (conditions == null) return super.execute(event, context, results);
    excluded.clear();
    try {
      if (plan.selection() != null) {
        if (event == null || event.getType() != Scheduler.Event.Type.INITIALIZATION)
          throw new IllegalStateException("Member presence requires fresh native discovery on one time slice");
        var selection = MemberPresence.declare(observation.getObservable(), context.getService(Reasoner.class));
        var request = plan.selection();
        StorageReads.requireAligned(observation.getGeometry(), context.getContextObservation(), request.members());
        var nativeScope = context.forMemberSelection(observation.getObservable().getUrn());
        var members = await(runtime.resolveMemberQualities(request, nativeScope, selection), context);
        if (members == null || !request.equals(members.getRequest()))
          throw new IllegalStateException("Member evidence belongs to a different request");
        MemberQualityResolution.requireForConsumption(members, context, selection);
        presence = MemberFootprints.read(plan, selection.quality(), members, observation.getGeometry(), context);
      } else if (plan.memberGroup() != null) {
        if (event == null || event.getType() != Scheduler.Event.Type.INITIALIZATION)
          throw new IllegalStateException("Member grouping requires one spatial slice");
        groupMembers = discoverGroups(context);
      }
      if (!super.execute(event, context, results)) return false;
      if (plan.expression().grouping() != null)
        record(context, ValueOperatorPlan.GROUPS_KEY, Utils.Json.asString(conditions.groups()));
      if (presence != null)
        record(context, ValueOperatorPlan.MEMBERS_KEY, Utils.Json.asString(presence.evidence()));
    } catch (Exception failure) {
      if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
      cause = plan.selection() == null ? failure : new IllegalStateException("Member presence failed at "
          + plan.expression().selection().operandOwner() + ": " + failure.getMessage(), failure);
      observation.getNotifications().add(org.integratedmodelling.klab.api.services.runtime.Notification.error(
          cause.getMessage(), cause));
      context.error(cause);
      return false;
    } finally {
      presence = null;
      groupMembers = null;
      conditions.release();
    }
    record(context, ValueMask.METADATA_KEY, excluded.isEmpty() ? null : Utils.Json.asString(
        new ValueMask(excluded.stream().sorted(Comparator.comparing(p -> p.partition().id())).toList())));
    return true;
  }

  private void record(ServiceContextScope context, String key, String value) {
    var metadata = observation.getMetadata();
    var previous = metadata.get(key);
    if (value == null && previous == null) return;
    var tx = context.getCurrentTransaction();
    if (tx != null) tx.afterRollback(() -> {
      if (previous == null) metadata.remove(key);
      else metadata.put(key, previous);
    });
    if (value == null) metadata.remove(key);
    else metadata.put(key, value);
  }

  @Override public boolean validate() { return true; }

  @Override protected List<String> temporalOutputPorts() { return List.of(Dataflow.SELF_ID); }

  @Override protected void validateInputBindings(Map<String, List<Storage.Scanner>> scanners) {
    if (conditions == null) kernel.bind(scanners.get(ValueOperatorPlan.INPUT));
    else {
      conditions.bind(scanners);
      if (plan.expression().reduction() != null)
        conditions.reduce(scanners, observation.getGeometry(), groupMembers, scope::isInterrupted);
    }
  }

  @Override protected boolean run(Scheduler.Event event, Map<String, Storage.Scanner> scanners,
      ContextScope scope, RuntimeService.ContextualizationScope results) {
    var output = scanners.get(Dataflow.SELF_ID);
    if (conditions == null) kernel.apply(scanners.get(ValueOperatorPlan.INPUT), output);
    else {
      var mask = conditions.apply(scanners, output, scope::isInterrupted, presence);
      if (mask != null) excluded.add(mask);
    }
    return true;
  }
}
