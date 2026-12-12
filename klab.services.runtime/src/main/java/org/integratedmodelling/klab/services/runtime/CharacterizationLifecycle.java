package org.integratedmodelling.klab.services.runtime;

import java.util.*;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Contextualization;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.services.Resolver;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;

/** Runtime-owned child lifecycle. Called once after staging, before classification can commit. */
final class CharacterizationLifecycle {
  private static final boolean PROFILE_CHARACTERIZATION =
      Boolean.getBoolean("klab.profile.characterization");

  static void run(
      List<MemberClassifierExecutor.PendingAttribution> pending,
      ServiceContextScope classificationScope,
      RuntimeService runtime) {
    var visited = new HashSet<String>();
    for (var attribution : pending) {
      if (classificationScope.isInterrupted() || Thread.currentThread().isInterrupted())
        throw new java.util.concurrent.CancellationException("Member characterization cancelled");
      var key = attribution.member().getId() + ":" + attribution.predicate().getUrn();
      if (!visited.add(key)) continue;
      var member = classificationScope.getObservation(attribution.member().getId());
      if (member == null) throw new IllegalStateException("Missing staged classified member");
      characterize(member, attribution.originalObservable(), attribution.predicate(),
          attribution.event(), classificationScope, runtime);
    }
  }

  static void characterize(Observation member, Observable original, Concept predicate,
      Scheduler.Event event, ServiceContextScope scope, RuntimeService runtime) {
    if (scope.isInterrupted() || Thread.currentThread().isInterrupted())
      throw new java.util.concurrent.CancellationException("Member characterization cancelled");
    long started = PROFILE_CHARACTERIZATION ? System.nanoTime() : 0;
    var memberScope = scope.within(member);
    var observable =
        Observable.promote(predicate)
            .builder(memberScope)
            .of(original.getSemantics().singular())
            .buildObservable();
    if (observable == null
        || observable.getContextualization() != Contextualization.CHARACTERIZATION)
      throw new IllegalStateException("Invalid concrete characterization observable");
    var activity =
        Activity.of(
            Activity.Type.RESOLUTION,
            scope.getActivity(),
            "Characterization resolution of " + observable);
    var resolutionScope = memberScope.executing(activity);
    try {
      var builder = new Observation.NaiveBuilder(observable, resolutionScope);
      builder.geometry(member.getGeometry());
      var request = builder.make();
      long submitted = PROFILE_CHARACTERIZATION ? System.nanoTime() : 0;
      var plan =
          resolutionScope.getService(Resolver.class).resolve(request, resolutionScope).join();
      long resolved = PROFILE_CHARACTERIZATION ? System.nanoTime() : 0;
      validate(plan);
      RuntimeService.attachResolutionDiagnostics(plan, activity);
      activity.getMetadata().put("resolutionOutcome", plan.getResolutionOutcome().name());
      if (plan.getResolutionOutcome() != Dataflow.ResolutionOutcome.NO_MODEL) {
        runtime.executeCharacterization(plan, member, event, resolutionScope);
      }
      long readyToCommit = PROFILE_CHARACTERIZATION ? System.nanoTime() : 0;
      if (resolutionScope.commit() < 0)
        throw new IllegalStateException("Characterization resolution commit failed");
      if (PROFILE_CHARACTERIZATION)
        org.integratedmodelling.common.logging.Logging.INSTANCE.info(
            "Characterization child timing: outcome=" + plan.getResolutionOutcome()
                + ", prepare=" + (submitted - started) / 1_000_000 + "ms"
                + ", resolver=" + (resolved - submitted) / 1_000_000 + "ms"
                + ", apply=" + (readyToCommit - resolved) / 1_000_000 + "ms"
                + ", commit=" + (System.nanoTime() - readyToCommit) / 1_000_000 + "ms");
    } catch (Throwable failure) {
      resolutionScope.fail(failure);
      throw new IllegalStateException("Member characterization failed", failure);
    }
  }

  static void validate(Dataflow plan) {
    if (plan == null
        || plan.isEmpty()
        || (plan.getResolutionOutcome() != Dataflow.ResolutionOutcome.NO_MODEL
            && plan.getResolutionOutcome() != Dataflow.ResolutionOutcome.RESOLVED)
        || org.integratedmodelling.common.utils.Utils.Notifications.hasErrors(
            plan.getNotifications()))
      throw new IllegalStateException("Characterization resolution failed");
    if (plan.getResolutionOutcome() == Dataflow.ResolutionOutcome.NO_MODEL) {
      if (!plan.getComputation().isEmpty())
        throw new IllegalStateException("NO_MODEL plan contains work");
    } else if (plan.getComputation().isEmpty()) {
      throw new IllegalStateException("Missing explicit no-model outcome");
    }
  }
}
