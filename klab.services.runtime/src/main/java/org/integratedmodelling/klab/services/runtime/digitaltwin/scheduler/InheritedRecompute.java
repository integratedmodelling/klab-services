package org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler;

import java.util.*;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.digitaltwin.ProcessPlan;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.runtime.storage.LocalTemporalWriteSet;
import org.integratedmodelling.klab.services.runtime.TemporalGeometry;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.services.runtime.neo4j.InheritedInputs;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;

/** Reconcile a published parent state in one independent child transaction. */
final class InheritedRecompute {
  private InheritedRecompute() {}

  static void execute(SchedulerImpl scheduler, KnowledgeGraphNeo4j graph, ServiceContextScope root) {
    var changes = graph.pendingInputs(root);
    if (changes.isEmpty()) return;
    var revision = changes.getFirst().parentRevision();
    var instant = changes.stream().map(InheritedInputs.Change::instant).filter(Objects::nonNull)
        .mapToLong(Long::longValue).max();
    var event = new ConfigurationRecompute.InputChange("parent-" + revision,instant);
    var activity = Activity.of(Activity.Type.SIMULATION);
    activity.getMetadata().put("klab.scheduler.sourceContext",root.getConfiguration().getTemplateParentId());
    activity.getMetadata().put("klab.scheduler.sourceRevision",revision);
    activity.getMetadata().put("klab.scheduler.sourceInputs",
        changes.stream().map(c -> c.input()+"@"+c.version()).distinct().toList());
    var attempt = root.withDeploymentResolutionScope().executingFresh(activity);
    try {
      var transaction = (DigitalTwinImpl.TransactionImpl)attempt.getCurrentTransaction();
      var writes = new LocalTemporalWriteSet(event,attempt);
      var inputs = new LinkedHashMap<Long,Map<Long,Observation>>();
      var required = new HashMap<Long,String>();
      for (var change : changes) {
        var input = inputs.computeIfAbsent(change.bearer(),id -> new TreeMap<>())
            .computeIfAbsent(change.input(),attempt::getObservation);
        if (!(input instanceof ObservationImpl nativeInput)
            || nativeInput.inheritedInputRevision()!=change.version())
          throw new IllegalStateException("Parent input advanced during selection");
        required.put(change.target(),change.plan());
      }
      var triggered = new HashSet<Long>();
      inputs.values().forEach(group -> triggered.addAll(group.keySet()));
      for (var group : inputs.entrySet()) {
        var bearer = attempt.getObservation(group.getKey());
        if (bearer==null || !bearer.isInherited()) throw new IllegalStateException("Missing parent bearer");
        for (var target : ComputationalClosure.inherited(group.getValue().values(),group.getKey(),graph,attempt)) {
          var expected = required.remove(target.getId());
          if (expected!=null && !expected.equals(InheritedInputs.planHash(target)))
            throw new IllegalStateException("Child plan changed. Resolve the affected quality again");
          if (expected==null && graph.getLinks(target,GraphModel.Relationship.Direction.INCOMING,
              attempt,GraphModel.Relationship.AFFECTS).stream().noneMatch(edge ->
                  ProcessPlan.PREREQUISITE.equals(edge.properties().get(ProcessPlan.EDGE_ROLE))
                      && triggered.contains(edge.source().getId()))) continue;
          var owner = writes.outputOwner(target);
          if (owner!=target && (!Objects.equals(owner.getUrn(),target.getUrn())
              || !InheritedInputs.planHash(owner).equals(InheritedInputs.planHash(target))))
            throw new IllegalStateException("Stale sandbox storage owner");
          transaction.retainOutputOwner(owner);
          var observer = org.integratedmodelling.common.runtime.ObserverProvenance.recover(attempt,target).requireKnown();
          var execution = attempt.withObserver(observer).within(bearer);
          if (execution.isInterrupted()) throw new IllegalStateException("Child computation cancelled");
          var executor = scheduler.restoreExecutor(target,execution);
          if (executor==null || !executor.apply(TemporalGeometry.localize(target.getGeometry(),event),event,execution))
            throw new IllegalStateException("Cannot restore child computation for "+target.getUrn());
          if (writes.changed(target)) triggered.add(target.getId());
        }
      }
      if (!required.isEmpty()) throw new IllegalStateException("Missing executable child prerequisites");
      writes.prepare();
      for (var output : writes.changedObservations()) {
        if (output.isInherited()) throw new IllegalStateException("Cannot publish an inherited output");
        transaction.link(activity,output,GraphModel.Relationship.SIMULATED);
      }
      transaction.acknowledgeInherited(changes);
      if (attempt.commit()<=0) throw new IllegalStateException("Child input revision did not commit");
      for (var output : writes.changedObservations()) root.invalidateObservation(output.getId());
    } catch (RuntimeException | Error failure) {
      attempt.fail(failure);
      throw failure;
    }
  }
}
