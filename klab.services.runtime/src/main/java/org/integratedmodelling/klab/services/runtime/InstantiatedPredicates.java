package org.integratedmodelling.klab.services.runtime;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.InstantiationResolution.Mode;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.Resolver;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.api.utils.Utils;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;

/** Source attributions and explanation policy for exactly one new member of an instantiation. */
final class InstantiatedPredicates implements InstantiationPlanning.Planner {
  private final Observable base;
  private final Observable qualified;
  private final List<Concept> added;
  private final Scheduler.Event event;
  private final InstantiationPlanning.Planner basePlanner;
  private boolean explainPredicates;

  private InstantiatedPredicates(Observable base, Observable qualified, List<Concept> added,
      Scheduler.Event event, InstantiationPlanning.Planner basePlanner) {
    this.base = base;
    this.qualified = qualified;
    this.added = added;
    this.event = event;
    this.basePlanner = basePlanner;
  }

  static InstantiatedPredicates prepare(Observable base, List<String> declarations,
      Scheduler.Event event, ContextScope scope, InstantiationPlanning.Planner basePlanner) {
    var meaning = scope.getService(Reasoner.class).qualifyObject(base, declarations, scope);
    return new InstantiatedPredicates(base, meaning.observable(), meaning.added(), event, basePlanner);
  }

  Observable qualified() {
    return qualified;
  }

  @Override
  public Mode mode() {
    return basePlanner == null ? Mode.INDIVIDUAL : basePlanner.mode();
  }

  @Override
  public CompletableFuture<Dataflow> plan(Observation member, ServiceContextScope scope) {
    if (mode() == Mode.NONE || added.isEmpty()) return planBase(member, scope);
    var probe = scope.withResolutionConstraints(ResolutionConstraint.of(
        ResolutionConstraint.Type.InstantiationTierZero, member.getId()));
    return probe.getService(Resolver.class).resolve(member, probe).thenCompose(direct -> {
      if (scope.isInterrupted() || Thread.currentThread().isInterrupted())
        throw new CancellationException("Instantiated member resolution cancelled");
      if (direct == null || direct.isEmpty() || Utils.Notifications.hasErrors(direct.getNotifications()))
        throw new IllegalStateException("Qualified member resolution failed for " + member.getUrn());
      if (direct.getResolutionOutcome() == Dataflow.ResolutionOutcome.RESOLVED
          && !direct.getComputation().isEmpty()) return CompletableFuture.completedFuture(direct);
      if (direct.getResolutionOutcome() != Dataflow.ResolutionOutcome.NO_MODEL
          || !direct.getComputation().isEmpty())
        throw new IllegalStateException("Incomplete qualified member resolution for " + member.getUrn());

      // The base model is admitted, compiled and executed against its own observable. Both
      // phases use this same new member, geometry, registration and enclosing transaction.
      explainPredicates = true;
      ((ObservationImpl) member).setObservable(base);
      return planBase(member, scope);
    });
  }

  private CompletableFuture<Dataflow> planBase(Observation member, ServiceContextScope scope) {
    return basePlanner == null ? scope.getService(Resolver.class).resolve(member, scope)
        : basePlanner.plan(member, scope);
  }

  void afterContextualization(Observation member, ServiceContextScope scope, RuntimeService runtime) {
    if (!explainPredicates) return;
    var explainedBase = member.getObservable();
    // Base execution may have acquired a verified observer refinement.
    ((ObservationImpl) member).setObservable(Objects.equals(explainedBase.getUrn(), base.getUrn())
        ? qualified : scope.getService(Reasoner.class).qualifyObject(explainedBase,
            added.stream().map(Concept::getUrn).toList(), scope).observable());
    for (var predicate : added)
      CharacterizationLifecycle.characterize(member, explainedBase, predicate, event, scope, runtime);
  }

  Observation checkExisting(Observation requested, Observation result, ContextScope scope) {
    if (result != null && result != requested && !result.isEmpty()) {
      if (!Objects.equals(result.getObservable().getUrn(), qualified.getUrn())
          && !scope.getService(Reasoner.class).is(result.getObservable(), qualified))
        throw new IllegalStateException("Existing member " + result.getUrn()
            + " conflicts with the emitted meaning " + qualified.getUrn());
      InstantiationPlanning.requireCoverage(result.getGeometry(), requested.getGeometry());
      ConnectionSupport.checkIdentity(result, requested, scope);
    }
    return result;
  }
}
