package org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import java.util.*;
import java.util.concurrent.*;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.klab.api.collections.Triple;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.digitaltwin.ObservedEvent;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.exceptions.KlabUnimplementedException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.geometry.impl.GeometryImpl;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.TimeInstant;
import org.integratedmodelling.klab.api.lang.TriFunction;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.runtime.storage.TemporalHistory;
import org.integratedmodelling.klab.services.runtime.CompiledDataflow;
import org.integratedmodelling.klab.services.runtime.EventSupport;
import org.integratedmodelling.klab.services.runtime.RuntimeService;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.utilities.Utils;
import reactor.core.Disposables;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/** INIT registration and finite temporal advances with durable per-plan progress. */
public class SchedulerImpl implements Scheduler, AutoCloseable {

  private final ServiceContextScope rootScope;
  private long epochStart = 0L;
  private long epochEnd = 0L;
  private Time.Resolution resolution = null;
  private KnowledgeGraph knowledgeGraph;
  private volatile Thread clock;
  private RealtimeGrid realtimeGrid;
  private volatile long wallThrough = Long.MIN_VALUE;
  private volatile long nextDue = Long.MAX_VALUE;
  private Event initializationEvent;
  private final reactor.core.Disposable.Composite subscriptions = Disposables.composite();
  private boolean hasTimeBounds;
  private final Map<Long, OccurrenceRegistration> occurrences = new ConcurrentHashMap<>();
  private final Map<Long, Observation> occurrenceObservations = new ConcurrentHashMap<>();
  private final Map<Long, Observation> individualEvents = new ConcurrentHashMap<>();
  private final java.util.concurrent.atomic.AtomicLong requestedThrough =
      new java.util.concurrent.atomic.AtomicLong(Long.MIN_VALUE);
  private final Map<DigitalTwin.Transaction, Set<Observation>> pending = new IdentityHashMap<>();
  private final InitializationRuns initializationRuns = new InitializationRuns();
  private final DigitalTwinImpl digitalTwin;
  private final ThreadLocal<ServiceContextScope> cycleScope = new ThreadLocal<>();
  final Map<String, DigitalTwin.Transaction> inputChangesInFlight = new HashMap<>();
  private final Map<org.integratedmodelling.klab.runtime.lifecycle.ResolutionCycle<?>, Set<String>>
      membershipCompleted = new IdentityHashMap<>();

  synchronized boolean membershipCompleted(
      ServiceContextScope scope, String receipt, boolean record) {
    var cycle = Objects.requireNonNull(scope.getResolutionCycle());
    var done = membershipCompleted.get(cycle);
    if (done == null) {
      done = new HashSet<>();
      membershipCompleted.put(cycle, done);
      cycle
          .quiescence()
          .whenComplete(
              (ignored, failure) -> {
                synchronized (this) {
                  membershipCompleted.remove(cycle);
                }
              });
    }
    return record ? done.add(receipt) : done.contains(receipt);
  }

  final Map<Long, DigitalTwin.Transaction> configurationsInFlight = new HashMap<>();
  private long committedModeledInstant = Long.MIN_VALUE;
  private boolean draining;
  private boolean advancePending;

  public Map<Long, OccurrenceRegistration> getOccurrenceRegistrations() {
    return Map.copyOf(occurrences);
  }

  /*
   * The event processor is a fully replayable multicast with synchronized behavior.
   * Events don't end up in provenance, although the activities they engender do. The scheduler acts
   * as a provenance agent and is recorded as the agent for activities triggered by temporal events.
   */
  private final Sinks.Many<Event> processor;

  /*¶
   * Executors are loaded upon dataflow validation/compilation before registering the observations,
   * which triggers their usage. The cache loads actuator definitions from the knowledge graph on
   * demand and recompiles the executors if they are missing.
   */
  private final Cache<Observation, TriFunction<Geometry, Event, ContextScope, Boolean>> executors =
      CacheBuilder.newBuilder().maximumSize(200).build();

  public SchedulerImpl(ServiceContextScope scope, DigitalTwinImpl digitalTwin) {
    this.rootScope = scope;
    this.digitalTwin = digitalTwin;
    this.knowledgeGraph = digitalTwin.getKnowledgeGraph();
    this.processor = Sinks.many().replay().all();
    initializeScheduler();
  }

  private final java.util.concurrent.atomic.AtomicReference<ServiceContextScope> parentWork =
      new java.util.concurrent.atomic.AtomicReference<>();
  private final java.util.concurrent.atomic.AtomicBoolean drainingParent = new java.util.concurrent.atomic.AtomicBoolean();
  private volatile boolean stopped;

  /**
   * An empty Neo4j backlog alone does not imply the local storage activation has completed.
   * Check both sides of the read since the worker can commit while this thread reads the graph.
   */
  public boolean hasPendingParentWork(ServiceContextScope scope) {
    return knowledgeGraph instanceof org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j graph
        && (drainingParent.get() || parentWork.get() != null || !graph.pendingInputs(scope).isEmpty()
            || drainingParent.get() || parentWork.get() != null);
  }

  /** One coalescing worker per active sandbox. A parent never waits for a child's execution. */
  public void parentCommitted(String source, ServiceContextScope recipient) {
    if (stopped || !(knowledgeGraph instanceof org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j graph)
        || !graph.followsInputsFrom(source) || recipient.getUser()==null
        || !Objects.equals(recipient.getUser().getUsername(),recipient.getConfiguration().getOwner())) return;
    parentWork.set(recipient);
    if (drainingParent.compareAndSet(false,true)) Thread.startVirtualThread(() -> {
      try {
        int failures=0;
        ServiceContextScope scope;
        while (!stopped && (scope=parentWork.getAndSet(null))!=null) {
          try {
            InheritedRecompute.execute(this,graph,scope);
            failures=0;
          } catch (RuntimeException failure) {
            if (stopped) return;
            if (++failures>=3) {
              scope.warn("Child computation is still pending for "+source,failure);
              continue;
            }
            parentWork.compareAndSet(null,scope);
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(100L*failures));
          }
        }
      } finally {
        drainingParent.set(false);
        var next = parentWork.get();
        if (next!=null) parentCommitted(source,next);
      }
    });
  }

  private void initializeScheduler() {
    // The INIT event is created before anything happens and applies to every new observation
    // registered.
    post(this.initializationEvent = Event.initialization(), rootScope);
    // Restore committed registrations without rerunning initialization or changing timestamps.
    // Resumption is explicitly driven by advanceTo; construction must never execute user code.
    for (var observation : knowledgeGraph.getScheduledObservations(rootScope)) {
      var progress = observation.getMetadata().get(DispatchProgress.KEY);
      if (progress != null)
        committedModeledInstant =
            Math.max(
                committedModeledInstant,
                Utils.Json.parseObject(progress.toString(), DispatchProgress.class).through());
      // INIT records its established starting position; zero is its sentinel, not modeled time.
      for (int n = 1; n < observation.getEventTimestamps().size(); n++)
        committedModeledInstant =
            Math.max(committedModeledInstant, observation.getEventTimestamps().get(n));
      if (!knowledgeGraph.isObservationCurrent(observation, rootScope)) continue;
      if (EventSupport.individual(observation)) {
        EventSupport.validate(observation, null);
        individualEvents.put(observation.getId(), observation);
        continue;
      }
      if (observation.getMetadata().containsKey(OccurrenceRegistration.METADATA_KEY)) {
        activateOccurrence(observation);
        continue;
      }
      var time = register(observation.getGeometry());
      subscriptions.add(
          subscribe(
              new Registration(
                  observation,
                  SemanticType.fundamentalType(
                      observation.getObservable().getSemantics().getType()),
                  time.getFirst(),
                  time.getSecond(),
                  time.getThird(),
                  rootScope)));
    }
  }

  @Override
  public boolean submit(Observation observation, ContextScope scope) {

    // TODO we should not register observations that are unaffected by others unless they're events
    if (observation.isEmpty() || !knowledgeGraph.isObservationCurrent(observation, scope)) {
      return false;
    }

    if (scope instanceof ServiceContextScope serviceContextScope) {

      var initialized = initialize(observation, serviceContextScope);
      if (initialized) {
        if (EventSupport.individual(observation)) stageIndividual(observation, serviceContextScope);
        var previous = observation.getMetadata().get(Scheduler.REGISTRATION_METADATA_KEY);
        if (scope.getCurrentTransaction() instanceof DigitalTwinImpl.TransactionImpl local)
          local.markSchedulerRegistered(observation);
        else observation.getMetadata().put(Scheduler.REGISTRATION_METADATA_KEY, true);
        var transaction = scope.getCurrentTransaction();
        transaction.update(observation);
        if (!(transaction instanceof DigitalTwinImpl.TransactionImpl))
          transaction.afterRollback(
              () -> restoreMetadata(observation, Scheduler.REGISTRATION_METADATA_KEY, previous));
        transaction.afterCommit(
            () -> {
              if (observation.getMetadata().containsKey(OccurrenceRegistration.METADATA_KEY))
                return;
              if (EventSupport.individual(observation)) return;
              var time = register(observation.getGeometry());
              subscriptions.add(
                  subscribe(
                      new Registration(
                          observation,
                          SemanticType.fundamentalType(
                              observation.getObservable().getSemantics().getType()),
                          time.getFirst(),
                          time.getSecond(),
                          time.getThird(),
                          rootScope)));
            });
      }
      return initialized;
    }
    return false;
  }

  private reactor.core.Disposable subscribe(Registration registration) {
    return processor
        .asFlux()
        .filter(event -> event.getType() != Event.Type.INITIALIZATION)
        .filterWhen(event -> Mono.just(checkApplies(registration, event)))
        .subscribe(event -> handleEvent(registration, event));
  }

  @Override
  public void registerExecutor(
      Observation observation, TriFunction<Geometry, Event, ContextScope, Boolean> executor) {
    executors.put(observation, executor);
    observation.getMetadata().put(Scheduler.EXECUTION_METADATA_KEY, true);
  }

  public synchronized void restoreModeledFrontier(long frontier) {
    committedModeledInstant = Math.max(committedModeledInstant, frontier);
    requestedThrough.accumulateAndGet(frontier, Math::max);
  }

  @Override
  public synchronized java.util.OptionalLong currentModeledInstant() {
    return committedModeledInstant == Long.MIN_VALUE
        ? java.util.OptionalLong.empty()
        : java.util.OptionalLong.of(committedModeledInstant);
  }

  @Override
  public ConfigurationRecomputeOutcome recomputeConfiguration(
      Observation configuration,
      Geometry actualSupport,
      long triggeringCommitId,
      long configurationRevision,
      ContextScope execution) {
    if (!(execution instanceof ServiceContextScope source))
      return ConfigurationRecomputeOutcome.DEFERRED;
    // Admission may wait on another cycle: never hold the scheduler monitor while waiting.
    try (var admission = digitalTwin.getResolutionCycles().admit(source, true).join()) {
      synchronized (this) {
        return ConfigurationRecompute.execute(
            this,
            configuration,
            actualSupport,
            triggeringCommitId,
            configurationRevision,
            admission.scope(),
            currentModeledInstant(),
            knowledgeGraph);
      }
    } catch (Throwable failure) {
      ConfigurationRecompute.diagnose(
          "prepared-scheduler",
          configuration,
          triggeringCommitId,
          configurationRevision,
          source,
          currentModeledInstant(),
          false,
          failure);
      source.error(failure);
      return ConfigurationRecomputeOutcome.FAILED;
    }
  }

  @Override
  public ConfigurationRecomputeOutcome recomputeConfiguration(
      Observation configuration,
      Geometry actualSupport,
      long triggeringCommitId,
      long configurationRevision,
      ContextScope execution,
      Object preparationReceipt) {
    if (!(execution instanceof ServiceContextScope source)
        || !(preparationReceipt
            instanceof
            org.integratedmodelling.klab.services.runtime.RuntimeService.ConfigurationPreparation
                preparation)) return ConfigurationRecomputeOutcome.DEFERRED;
    try (var admission = digitalTwin.getResolutionCycles().admit(source, true).join()) {
      // Private issuance, target, cycle and origin validation can consult semantics: do not hold
      // the scheduler monitor or rebuild perspective from an uncommitted observation ID.
      var prepared = preparation.executionScope(configuration, admission.scope());
      boolean initial = preparation.initialCharacterization();
      synchronized (this) {
        return ConfigurationRecompute.executePrepared(
            this,
            configuration,
            actualSupport,
            triggeringCommitId,
            configurationRevision,
            prepared,
            currentModeledInstant(),
            knowledgeGraph,
            initial,
            (geometry, event) ->
                preparation.recordExecutionSupport(configuration, prepared, geometry, event),
            (geometry, event, scope) ->
                preparation.executePreparedRoot(
                    configuration, (ServiceContextScope) scope, geometry, event));
      }
    } catch (Throwable failure) {
      ConfigurationRecompute.diagnose(
          "prepared-scheduler",
          configuration,
          triggeringCommitId,
          configurationRevision,
          source,
          currentModeledInstant(),
          false,
          failure);
      source.error(failure);
      return ConfigurationRecomputeOutcome.FAILED;
    }
  }

  boolean executePreparedConfiguration(
      Observation configuration,
      Geometry support,
      ServiceContextScope prepared,
      Event event,
      TriFunction<Geometry, Event, ContextScope, Boolean> exactRoot) {
    if (event.getType() == Event.Type.INITIALIZATION)
      return initializationRuns.execute(
          prepared.getCurrentTransaction(),
          configuration.getId(),
          () -> contextualizeOnce(configuration, support, prepared, event, exactRoot));
    return contextualizeOnce(configuration, support, prepared, event, exactRoot);
  }

  @Override
  public MembershipPropagationOutcome membershipChanged(
      DigitalTwin.CommittedMembershipChange committed, ContextScope execution) {
    if (!(execution instanceof ServiceContextScope source)
        || !(committed instanceof DigitalTwinImpl.CommittedMembershipChange receipt))
      return MembershipPropagationOutcome.FAILED;
    try {
      receipt.require(source);
      // The source commit still owns its causal lease; inherited admission bypasses the explicit
      // root queue. Never wait for admission while holding the scheduler's clock monitor.
      try (var admission = digitalTwin.getResolutionCycles().admit(source, true).join()) {
        synchronized (this) {
          return MembershipRecompute.execute(
              this, receipt, admission.scope(), knowledgeGraph, currentModeledInstant());
        }
      }
    } catch (Throwable failure) {
      source.error(failure);
      return MembershipPropagationOutcome.FAILED;
    }
  }

  TriFunction<Geometry, Event, ContextScope, Boolean> recomputeExecutor(
      Observation observation, ServiceContextScope scope) {
    var executor = executors.getIfPresent(observation);
    return executor == null ? restoreExecutor(observation, scope) : executor;
  }

  /** Called after publication and on reconnect. Pending deployments cannot run user code here. */
  public void startObserverClock() {
    if (clock != null || stopped) return;
    var time = observerTime();
    if (time != null) startClock(time, -1);
  }

  private Geometry.Dimension observerTime() {
    if (!(digitalTwin.getOptions() instanceof ConfigurationImpl options)) return null;
    var source = options.deploymentSource();
    if (source == null || source.pending() || source.observer() == null || source.geometry() == null
        || !source.geometry().contains(GeometryImpl.PARAMETER_TIME_REALTIME)) return null;
    var time = Geometry.create(source.geometry()).dimension(Geometry.Dimension.Type.TIME);
    return time != null && Boolean.parseBoolean(
        String.valueOf(time.getParameters().get(GeometryImpl.PARAMETER_TIME_REALTIME))) ? time : null;
  }

  @Override
  public boolean switchToRealTime(long until) {
    if (stopped) return false;
    if (clock != null) return true;
    var time = observerTime();
    if (time == null)
      throw new UnsupportedOperationException("A ready deployment with a real-time observer is required");
    return startClock(time, until);
  }

  private synchronized boolean startClock(Geometry.Dimension time, long until) {
    if (stopped) return false;
    if (clock != null) return true;
    if (until >= 0 && until < wallTime()) return false;
    realtimeGrid = new RealtimeGrid(time);
    clock = Thread.ofVirtual().name("observer-clock-" + rootScope.getId())
        .unstarted(() -> followClock(realtimeGrid, until < 0 ? Long.MAX_VALUE : until));
    clock.start();
    return true;
  }

  protected long wallTime() {
    return System.currentTimeMillis();
  }

  private void followClock(RealtimeGrid grid, long stopAt) {
    try {
      long tick = grid.origin;
      while (!stopped) {
        long now = Math.min(wallTime(), stopAt);
        wallThrough = now;
        // Admission can wait for an active resolution. Never hold the scheduler monitor here.
        if (!advanceTo(Math.min(stopAt, Math.max(grid.initialEnd, now)))) {
          if (!stopped) rootScope.error("Observer clock stopped after failed temporal dispatch");
          return;
        }
        if (now >= stopAt) return;
        tick = grid.nextTick(tick, now);
        // The last queue scan already knows the first pending model or event deadline.
        // A newly committed schedule can wake us early without polling the graph.
        while (!stopped) {
          long deadline = Math.min(stopAt, Math.min(tick, nextDue));
          if (deadline <= wallTime()) break;
          java.util.concurrent.locks.LockSupport.parkUntil(deadline);
        }
      }
    } catch (RuntimeException failure) {
      if (!stopped) rootScope.error(failure);
    } finally {
      synchronized (this) {
        wallThrough = Long.MIN_VALUE;
        realtimeGrid = null;
        clock = null;
      }
    }
  }

  /** Explicit bounded clock driver. Restart and newly introduced cadences use their own cursors. */
  @Override
  public boolean advanceTo(long until) {
    return advanceTo(until, cycleScope.get() == null ? rootScope : cycleScope.get());
  }

  private boolean advanceTo(long until, ServiceContextScope source) {
    if (until == Long.MAX_VALUE)
      throw new IllegalArgumentException("A finite simulation horizon is required");
    // Admission never waits while holding the scheduler monitor. Recursive callbacks retain the
    // existing cycle and bypass the root queue; only cycle identity overlays cached perspective.
    try (var admission =
        digitalTwin
            .getResolutionCycles()
            .admit(source, () -> !occurrences.isEmpty() || !individualEvents.isEmpty())
            .join()) {
      var previous = cycleScope.get();
      cycleScope.set(admission.scope());
      try {
        return advanceFrozen(until);
      } finally {
        if (previous == null) cycleScope.remove();
        else cycleScope.set(previous);
      }
    }
  }

  private synchronized boolean advanceFrozen(long until) {
    if (stopped) return false;
    if (until == Long.MAX_VALUE)
      throw new IllegalArgumentException("A finite simulation horizon is required");
    until = requestedThrough.accumulateAndGet(until, Math::max);
    advancePending = true;
    if (draining) return true;
    draining = true;
    long previous = currentModeledInstant().orElse(hasTimeBounds ? epochStart : until);
    try {
      do {
        advancePending = false;
        if (!drainThrough(requestedThrough.get())) return false;
      } while (advancePending);
      digitalTwin.publishModeledAdvance(previous, requestedThrough.get());
      if (digitalTwin.hasContextClock() || clock != null)
        committedModeledInstant = Math.max(committedModeledInstant, requestedThrough.get());
      return true;
    } finally {
      draining = false;
    }
  }

  private boolean drainThrough(long until) {
    // Rebuild after every commit: an instantiator may introduce boundaries before the next tick.
    record Due(
        long instant,
        int priority,
        Observation observation,
        OccurrenceRegistration registration,
        TransitionEvent event) {}
    while (true) {
      if (stopped) return false;
      long pendingDeadline = Long.MAX_VALUE;
      var queue =
          new PriorityQueue<Due>(
              Comparator.comparingLong(Due::instant)
                  .thenComparingInt(Due::priority)
                  .thenComparing(d -> d.event().id()));
      for (var entry : occurrences.entrySet()) {
        var registration = entry.getValue();
        var schedule = registration.schedules().getFirst().bound();
        if (registration.schedules().stream().anyMatch(s -> !s.bound().equals(schedule)))
          throw new UnsupportedOperationException(
              "An actuator chain must have one accepted schedule");
        var observation = occurrenceObservations.get(entry.getKey());
        if (observation == null || !knowledgeGraph.isObservationCurrent(observation, rootScope)) {
          occurrences.remove(entry.getKey());
          occurrenceObservations.remove(entry.getKey());
          continue;
        }
        long completed = completedThrough(observation, registration);
        var period = registration.nextPeriod(completed, realtimeGrid);
        if (period == null) continue;
        boolean instantiator =
            registration.role()
                == org.integratedmodelling.klab.api.services.runtime.Actuator.ExecutionRole
                    .EVENT_INSTANTIATOR;
        long instant = instantiator ? period.start() : period.end();
        long limit = completed >= schedule.end() ? Math.min(until, wallThrough) : until;
        if (instant > limit) {
          pendingDeadline = Math.min(pendingDeadline, instant);
          continue;
        }
        queue.add(
            new Due(
                instant,
                instantiator ? 0 : 2,
                observation,
                registration,
                new TransitionEvent(
                    registration.id()
                        + "/"
                        + registration.planRevision()
                        + "/"
                        + period.start()
                        + "/"
                        + period.end(),
                    period.start(),
                    period.end(),
                    null)));
      }
      for (var observation : individualEvents.values()) {
        if (!knowledgeGraph.isObservationCurrent(observation, rootScope)) {
          individualEvents.remove(observation.getId());
          continue;
        }
        var time = EventSupport.validate(observation, null);
        var boundary =
            !Boolean.TRUE.equals(observation.getMetadata().get(ObservedEvent.STARTED))
                ? Event.Boundary.START
                : !Boolean.TRUE.equals(observation.getMetadata().get(ObservedEvent.ENDED))
                    ? Event.Boundary.END
                    : Event.Boundary.NONE;
        if (boundary == Event.Boundary.NONE) continue;
        long instant =
            (boundary == Event.Boundary.START ? time.getStart() : time.getEnd()).getMilliseconds();
        if (instant > until) {
          pendingDeadline = Math.min(pendingDeadline, instant);
          continue;
        }
        queue.add(
            new Due(
                instant,
                1,
                observation,
                null,
                new TransitionEvent(
                    "observed:" + observation.getId() + ":" + boundary,
                    instant,
                    instant,
                    observation,
                    boundary)));
      }
      if (queue.isEmpty()) {
        if (clock != null) {
          nextDue = pendingDeadline;
          if (Thread.currentThread() != clock) java.util.concurrent.locks.LockSupport.unpark(clock);
        }
        digitalTwin.releaseContextAlarms(until);
        return true;
      }
      var due = queue.remove();
      digitalTwin.releaseContextAlarms(due.instant());
      if (!dispatch(due.observation(), due.registration(), due.event(), true)) return false;
    }
  }

  private long completedThrough(Observation observation, OccurrenceRegistration registration) {
    var encoded = observation.getMetadata().get(DispatchProgress.KEY);
    if (encoded == null) return Long.MIN_VALUE;
    var progress = Utils.Json.parseObject(encoded.toString(), DispatchProgress.class);
    if (!progress.registration().equals(registration.id())
        || !progress.revision().equals(registration.planRevision()))
      throw new IllegalStateException(
          "Temporal cursor belongs to another accepted plan; re-resolution required");
    return progress.through();
  }

  @Override
  public boolean dispatchObserved(Observation observation) {
    if (!knowledgeGraph.isObservationCurrent(observation, rootScope)) return false;
    if (observation.getId() <= 0
        || !observation.getObservable().is(SemanticType.EVENT)
        || observation.getObservable().getSemantics().isCollective())
      throw new IllegalArgumentException("A durable individual event observation is required");
    EventSupport.validate(observation, null);
    individualEvents.putIfAbsent(observation.getId(), observation);
    return requestedThrough.get() == Long.MIN_VALUE || advanceTo(requestedThrough.get());
  }

  private void stageIndividual(Observation observation, ServiceContextScope scope) {
    EventSupport.validate(observation, null);
    var transaction = scope.getCurrentTransaction();
    var previous = observation.getMetadata().get(ObservedEvent.PENDING);
    if (!Boolean.TRUE.equals(observation.getMetadata().get(ObservedEvent.STARTED)))
      observation.getMetadata().put(ObservedEvent.PENDING, true);
    transaction.update(observation);
    transaction.afterRollback(() -> restoreMetadata(observation, ObservedEvent.PENDING, previous));
    transaction.afterCommit(
        () -> {
          individualEvents.put(observation.getId(), observation);
          advanceCommittedOccurrences(scope);
        });
  }

  private boolean dispatch(
      Observation observation,
      OccurrenceRegistration registration,
      TransitionEvent event,
      boolean runOccurrence) {
    if (!knowledgeGraph.isObservationCurrent(observation, rootScope)) {
      occurrences.remove(observation.getId());
      occurrenceObservations.remove(observation.getId());
      individualEvents.remove(observation.getId());
      return true;
    }
    var geometry =
        org.integratedmodelling.klab.services.runtime.TemporalGeometry.localize(
            observation.getGeometry(), event);
    ServiceContextScope attempt = null;
    try {
      var original = rootScope.of(observation);
      var frozen = cycleScope.get();
      if (frozen != null)
        original =
            original
                .withResolutionCycle(
                    frozen.getResolutionCycle(), frozen.getResolutionCycleBinding())
                .withCycleReasoner(
                    frozen.getService(org.integratedmodelling.klab.api.services.Reasoner.class));
      Activity activation = null;
      if (registration != null && registration.activationActivityId() > 0) {
        activation = knowledgeGraph.getAsset(registration.activationActivityId(), original, Activity.class);
        if (activation == null
            || activation.getType() != Activity.Type.INITIALIZATION
            || !Objects.equals(activation.getObservationUrn(), observation.getUrn()))
          throw new KlabIllegalStateException("Process activation provenance is unavailable");
      }
      var activityType =
          registration == null
              ? Activity.Type.ACKNOWLEDGEMENT
              : switch (registration.role()) {
                case EVENT_INSTANTIATOR -> Activity.Type.INSTANTIATION;
                case PROCESS -> Activity.Type.SIMULATION;
                case SAMPLED_RESOURCE -> Activity.Type.forContextualization(
                    observation.getObservable().getContextualization());
                default ->
                    throw new IllegalStateException("Unexpected scheduled role " + registration.role());
              };
      var activity = Activity.of(activityType, activation);
      if (activation != null) activity.setParentId(activation.getId());
      org.integratedmodelling.common.runtime.ObserverProvenance.recordSelection(
          activity, original.getObserver());
      var scope = activation == null ? original.executingFresh(activity, observation)
          : original.executingFresh(activity, observation, activation);
      if (activation != null && original.getConsequenceCause() != null)
        scope.getCurrentTransaction().link(activation, activity, GraphModel.Relationship.TRIGGERED);
      if (scope.getCurrentTransaction() instanceof DigitalTwinImpl.TransactionImpl local
          && local.usage() != null && original.getConsequenceCause() == null)
        local.usage().continuation(activation == null ? -1 : activation.getId());
      attempt = scope;
      if (original.getObserver() != null)
        scope
            .getCurrentTransaction()
            .link(activity, original.getObserver(), GraphModel.Relationship.HAS_OBSERVER);
      var bearer = registration == null ? observation.getParentId() : registration.bearerId();
      if (registration == null
          && observation.getMetadata().get(Scheduler.PLAN_METADATA_KEY) instanceof String encoded) {
        var plan =
            Utils.Json.parseObject(
                encoded, org.integratedmodelling.klab.api.services.runtime.Actuator.class);
        var bindings =
            plan.getData().get(org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.DATA_KEY);
        if (bindings != null)
          bearer =
              Utils.Json.parseObject(
                      bindings.toString(),
                      org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.class)
                  .bearerId();
      }
      var consequences =
          ComputationalClosure.ordered(observation, bearer, geometry, knowledgeGraph, scope);
      var writes =
          new org.integratedmodelling.klab.runtime.storage.LocalTemporalWriteSet(event, scope);
      if (runOccurrence) {
        // Compile against this attempt's scope, never a cached/committed transaction.
        var executor = restoreExecutor(observation, scope);
        if (executor == null
                && (registration != null
                    || Boolean.TRUE.equals(
                        observation.getMetadata().get(Scheduler.EXECUTION_METADATA_KEY)))
            || executor != null && !execute(executor, observation, geometry, event, scope))
          throw new IllegalStateException(
              "Temporal contextualization failed for " + observation.getUrn());
      }
      for (var consequence : consequences) {
        boolean triggered =
            knowledgeGraph
                .getLinks(
                    consequence,
                    GraphModel.Relationship.Direction.INCOMING,
                    scope,
                    GraphModel.Relationship.AFFECTS)
                .stream()
                .anyMatch(
                    link ->
                        org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.PREREQUISITE
                                .equals(
                                    link.properties()
                                        .get(
                                            org.integratedmodelling.klab.api.digitaltwin.ProcessPlan
                                                .EDGE_ROLE))
                            && link.source() instanceof Observation input
                            && (writes.changed(input) || input.getId() == observation.getId()));
        if (!triggered) continue;
        var consequenceScope = scope.of(consequence);
        var executor = restoreExecutor(consequence, consequenceScope);
        var support =
            org.integratedmodelling.klab.services.runtime.TemporalGeometry.localize(
                consequence.getGeometry(), event);
        if (executor == null || !execute(executor, consequence, support, event, consequenceScope))
          throw new IllegalStateException(
              "Causal contextualization failed for " + consequence.getUrn());
      }
      var changed = writes.changedObservations();
      writes.prepare();
      var id = registration == null ? event.id() : registration.id();
      var revision =
          registration == null
              ? "observed-v1:" + observation.getGeometry().encode()
              : registration.planRevision();
      var previous = observation.getMetadata().get(DispatchProgress.KEY);
      var transaction = scope.getCurrentTransaction();
      if (event.getBoundary() != Event.Boundary.NONE) {
        String phaseKey =
            event.getBoundary() == Event.Boundary.START
                ? ObservedEvent.STARTED
                : ObservedEvent.ENDED;
        var previousPhase = observation.getMetadata().get(phaseKey);
        var previousPending = observation.getMetadata().get(ObservedEvent.PENDING);
        transaction.afterRollback(
            () -> {
              restoreMetadata(observation, phaseKey, previousPhase);
              restoreMetadata(observation, ObservedEvent.PENDING, previousPending);
            });
        observation.getMetadata().put(phaseKey, true);
        observation.getMetadata().put(ObservedEvent.PENDING, false);
        if (event.getBoundary() == Event.Boundary.START && observation.getParentId() > 0) {
          var parent = scope.getObservation(observation.getParentId());
          if (parent != null) transaction.update(parent);
        }
      }
      transaction.afterRollback(() -> restoreMetadata(observation, DispatchProgress.KEY, previous));
      observation
          .getMetadata()
          .put(
              DispatchProgress.KEY,
              Utils.Json.asString(
                  new DispatchProgress(
                      1,
                      id,
                      revision,
                      event.end(),
                      event.id(),
                      registration == null ? event.end() : requestedThrough.get())));
      transaction.update(observation);
      transaction.beforeCommit(
          () -> {
            var deltas =
                changed.stream()
                    .sorted(java.util.Comparator.comparingLong(Observation::getId))
                    .map(
                        quality -> {
                          var history =
                              Utils.Json.parseObject(
                                  quality
                                      .getMetadata()
                                      .get(
                                          org.integratedmodelling.klab.runtime.storage
                                              .TemporalHistory.KEY)
                                      .toString(),
                                  org.integratedmodelling.klab.runtime.storage.TemporalHistory
                                      .class);
                          var state =
                              history.revisions().stream()
                                  .filter(r -> r.event().equals(event.toKey()))
                                  .findFirst()
                                  .orElseThrow();
                          return Utils.Json.asString(
                              new org.integratedmodelling.klab.api.digitaltwin.TemporalStateDelta(
                                  1,
                                  quality.getId(),
                                  event.toKey(),
                                  state.support(),
                                  state.shards()));
                        })
                    .toList();
            if (!deltas.isEmpty())
              transaction
                  .getActivity()
                  .getMetadata()
                  .put(
                      org.integratedmodelling.klab.api.digitaltwin.TemporalStateDelta.METADATA_KEY,
                      deltas);
          });
      transaction.stageSchedulerJournal(
          () ->
              new org.integratedmodelling.klab.api.digitaltwin.SchedulerJournal(
                  event.getBoundary() == Event.Boundary.NONE ? 1 : 2,
                  event.id(),
                  null,
                  event.getType(),
                  event.start(),
                  event.end(),
                  id,
                  revision,
                  geometry.encode(),
                  0,
                  changed.stream().map(Observation::getId).sorted().toList(),
                  !changed.isEmpty(),
                  event.getBoundary() == Event.Boundary.NONE
                      ? null
                      : new ObservedEvent(
                          observation.getId(),
                          observation.getObservable().getSemantics().getUrn(),
                          observation.getName(),
                          EventSupport.validate(observation, null).getStart().getMilliseconds(),
                          EventSupport.validate(observation, null).getEnd().getMilliseconds(),
                          observation.getGeometry().encode(),
                          event.getBoundary())));
      transaction.afterCommit(
          () -> {
            synchronized (this) {
              committedModeledInstant = Math.max(committedModeledInstant, event.end());
            }
          });
      if (scope.commit() < 0)
        throw new IllegalStateException("Temporal transaction did not commit");
      return true;
    } catch (Throwable failure) {
      if (attempt != null) attempt.fail(failure);
      rootScope.error(failure);
      return false;
    }
  }

  private Triple<Long, Long, Time.Resolution> register(Geometry geometry) {
    // TODO record frequency @ starting point and determine which events to send
    Time time = GeometryRepository.INSTANCE.scale(geometry).getTime();
    if (time != null && !time.isEmpty()) {
      return notifyTime(time);
    }
    return Triple.of(0L, 0L, null);
  }

  /**
   * This is called in response to the INIT event received by any root-level observation that was
   * successfully resolved. Successive executions of the same executors will happen by directly
   * calling {@link #contextualize(Observation, Geometry, ServiceContextScope, Event)}
   *
   * @param observation
   */
  @Override
  public boolean executeDependency(
      Observation observation, Geometry geometry, Event event, ContextScope scope) {
    if (event.getType() != Event.Type.INITIALIZATION)
      throw new UnsupportedOperationException(
          "Temporal prerequisites are selected by causal dispatch, not INIT recursion");
    if (!knowledgeGraph.isObservationCurrent(observation, scope)) return false;
    return checkEvent(observation, event)
        || contextualize(observation, geometry, (ServiceContextScope) scope, event);
  }

  /**
   * Execute one verified native discovery fragment. Observation-wide INIT timestamps cannot certify
   * a different spatial fragment of that same producer. Ordinary dependencies retain their existing
   * once-per-observation guard; this entry point is only used after the Runtime has checked the
   * fragment against the selected request and its completion evidence.
   */
  public boolean executeCollectiveContribution(
      Observation observation, Geometry support, ServiceContextScope scope) {
    if (observation == null
        || !observation.getObservable().getSemantics().isCollective()
        || !(observation.getObservable().is(SemanticType.SUBJECT)
            || observation.getObservable().is(SemanticType.AGENT))
        || support == null
        || support.isUniversal()
        || scope.getCurrentTransaction() == null)
      throw new IllegalArgumentException(
          "A bounded collective contribution requires a transaction");
    if (scope.isInterrupted() || Thread.currentThread().isInterrupted()) return false;
    return initializationRuns.executeContribution(
        scope.getCurrentTransaction(),
        observation.getId(),
        Geometry.forTransport(support).encode(),
        () -> contextualizeOnce(observation, support, scope, Event.initialization()));
  }

  private boolean initialize(Observation observation, ServiceContextScope scope) {
    var scale = GeometryRepository.INSTANCE.scale(observation.getGeometry());
    try {
      return contextualize(observation, scale, scope, this.initializationEvent);
    } catch (Throwable t) {
      Logging.INSTANCE.error(t);
      scope.fail(t);
      observation.getNotifications().add(Notification.error(t.getMessage(), t));
      return false;
    }
  }

  /**
   * Returns true if anything was done. By returning false we don't add activities when they don't
   * do any operations.
   *
   * @param observation
   * @param geometry
   * @param requestedScope
   * @param causingEvent
   * @return
   */
  private boolean contextualize(
      Observation observation,
      Geometry geometry,
      ServiceContextScope requestedScope,
      Event causingEvent) {

    if (causingEvent.getType() == Event.Type.INITIALIZATION) {
      return initializationRuns.execute(
          requestedScope.getCurrentTransaction(),
          observation.getId(),
          () ->
              checkEvent(observation, causingEvent)
                  || contextualizeOnce(observation, geometry, requestedScope, causingEvent));
    }
    return contextualizeOnce(observation, geometry, requestedScope, causingEvent);
  }

  private boolean contextualizeOnce(
      Observation observation,
      Geometry geometry,
      ServiceContextScope requestedScope,
      Event causingEvent) {
    return contextualizeOnce(observation, geometry, requestedScope, causingEvent, null);
  }

  /** Diagnostic arguments in prerequisite threads may only read their immutable event. */
  private static OptionalLong diagnosticInstant(Event event) {
    try {
      return event.hasTime()
          ? OptionalLong.of(event.getTime().getEnd().getMilliseconds())
          : OptionalLong.empty();
    } catch (RuntimeException unavailable) {
      return OptionalLong.empty();
    }
  }

  private void diagnosePrerequisite(
      String stage,
      Observation target,
      ServiceContextScope scope,
      Event event,
      Object executor,
      Boolean result) {
    if (!Boolean.getBoolean("klab.diagnostics.configurationRecompute")) return;
    try {
      var data = new LinkedHashMap<String, Object>();
      data.put("stage", stage);
      data.put("target", target.getId());
      data.put("parent", target.getParentId());
      data.put("meaning", target.getObservable() == null ? null : target.getObservable().getUrn());
      data.put("event", event.getType());
      data.put("timestamps", target.getEventTimestamps().stream().limit(8).toList());
      data.put(
          "notificationErrorCount",
          target.getNotifications().stream().filter(n -> n.getLevel().severity >= 3).count());
      data.put("thread", Thread.currentThread().threadId());
      data.put("nanoTime", System.nanoTime());
      data.put("context", scope.getId());
      var tx = scope.getCurrentTransaction();
      data.put("transaction", tx == null ? null : System.identityHashCode(tx));
      var root = tx;
      while (root != null && root.getParent() != null) root = root.getParent();
      data.put("rootTransaction", root == null ? null : System.identityHashCode(root));
      data.put("transactionFailed", tx == null ? null : tx.isFailed());
      data.put("executor", executor == null ? null : executor.getClass().getName());
      data.put("result", result);
      org.integratedmodelling.common.logging.Logging.INSTANCE.info(
          "PREREQUISITE_DISPATCH_DIAGNOSTIC " + Utils.Json.asString(data));
    } catch (RuntimeException ignored) {
      /* Only immutable local facts, no query or repair. */
    }
  }

  /**
   * A newly compiled quality has no committed value to update. Only the private prepared
   * configuration path may initialize its exact transaction-owned producer before consuming it.
   * Persisted observations retain temporal dispatch; foreign/unbound fresh inputs fail closed.
   */
  private boolean contextualizePreparedPrerequisite(
      Observation input,
      Geometry geometry,
      ServiceContextScope scope,
      Event event,
      boolean prepared) {
    diagnosePrerequisite("entry", input, scope, event, null, null);
    var transaction = scope.getCurrentTransaction();
    if (prepared
        && event.getType() == Event.Type.INPUT_CHANGE
        && input.getId() < Observation.UNASSIGNED_ID
        && input.getObservable() != null
        && input.getObservable().is(SemanticType.QUALITY)) {
      if (transaction == null
          || transaction.isFailed()
          || transaction.assets().stream().noneMatch(asset -> asset == input))
        throw new SecurityException("Prepared fresh prerequisite is not owned by this transaction");
      var producer = transaction.getExecutor(input);
      var plan = producer == null ? null : producer.getActuator();
      if (plan != null
          && plan.getObservation() != null
          && plan.getObservation().getId() == input.getId()
          && plan.getExecutionRole()
              == org.integratedmodelling.klab.api.services.runtime.Actuator.ExecutionRole
                  .INITIALIZATION
          && plan.getActuatorType()
              != org.integratedmodelling.klab.api.services.runtime.Actuator.Type.REFERENCE
          && plan.getActuatorType()
              != org.integratedmodelling.klab.api.services.runtime.Actuator.Type.UPDATE) {
        var selected = (ServiceContextScope) producer.executionScope(scope);
        if (selected.getCurrentTransaction() != transaction
            || !Objects.equals(selected.getId(), scope.getId())
            || !Objects.equals(
                selected.getResolutionCycleBinding(), scope.getResolutionCycleBinding())
            || !Objects.equals(selected.getObserverId(), scope.getObserverId())
            || !Objects.equals(selected.getUser(), scope.getUser()))
          throw new SecurityException(
              "Prepared prerequisite changed its owning transaction or perspective");
        // The waiting parent owns the clock monitor. Use its captured event, never reenter
        // that monitor from this prerequisite thread (even when diagnostics are disabled).
        var capturedInstant = diagnosticInstant(event);
        ConfigurationRecompute.diagnose(
            "new-prerequisite-initialization", input, 0, 0, selected, capturedInstant, true, null);
        var result =
            executeDependency(input, input.getGeometry(), Event.initialization(), selected);
        diagnosePrerequisite("fresh-init-result", input, selected, event, producer, result);
        return result;
      }
      throw new SecurityException(
          "Prepared fresh prerequisite lacks its current compiled INIT producer");
    }
    var result = contextualize(input, geometry, scope, event);
    diagnosePrerequisite("result", input, scope, event, null, result);
    return result;
  }

  private boolean contextualizeOnce(
      Observation observation,
      Geometry geometry,
      ServiceContextScope requestedScope,
      Event causingEvent,
      TriFunction<Geometry, Event, ContextScope, Boolean> preparedRoot) {
    if (!knowledgeGraph.isObservationCurrent(observation, requestedScope)) return false;
    var transactionExecutor =
        preparedRoot != null || requestedScope.getCurrentTransaction() == null
            ? null
            : requestedScope.getCurrentTransaction().getExecutor(observation);
    var scope =
        (ServiceContextScope)
            (transactionExecutor == null
                ? requestedScope
                : transactionExecutor.executionScope(requestedScope));

    // follow the dependency chain first, then execute self
    Map<Integer, List<Callable<Boolean>>> tasks = new HashMap<>();
    for (var affecting :
        scope
            .getDigitalTwin()
            .getKnowledgeGraph()
            .getLinks(
                observation,
                GraphModel.Relationship.Direction.INCOMING,
                scope,
                GraphModel.Relationship.AFFECTS)) {

      var role =
          affecting
              .properties()
              .get(org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.EDGE_ROLE);
      // Managed ingredient/context links trigger detection; they do not ask the scheduler
      // to recompute the evidence that caused this configuration update. A dual-purpose
      // edge with an explicit scientific prerequisite still keeps its normal execution.
      if ("configuration-input".equals(affecting.properties().get("role"))
          && !org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.PREREQUISITE.equals(role))
        continue;
      if (org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.INFLUENCE.equals(role)
          || org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.DESCRIPTIVE.equals(role))
        continue;

      if (affecting.source() instanceof org.integratedmodelling.klab.api.knowledge.Cohort cohort) {
        var plan = scope.getCurrentTransaction() == null
            ? null : scope.getCurrentTransaction().getInputPlan(observation);
        if (plan == null) {
          var encoded = observation.getMetadata().get(PLAN_METADATA_KEY);
          if (encoded == null)
            throw new IllegalStateException("Collective consumer has no actual input plan");
          plan =
              Utils.Json.parseObject(
                  encoded.toString(),
                  org.integratedmodelling.klab.api.services.runtime.Actuator.class);
        }
        ComputationalClosure.requireCollectiveInput(cohort, affecting, plan, scope);
        // The actual consumer executes its completed collective query. Ordinary producer
        // observations retain their separate prerequisite edges and normal execution path.
        continue;
      }

      // INIT consumes the committed parent value. Only its owning scheduler can execute it.
      if (affecting.source() instanceof Observation inherited && inherited.isInherited()
          || checkEvent((Observation) affecting.source(), causingEvent)) {
        continue;
      }

      // Sequence belongs to this dependency edge, not an arbitrary edge from its source.
      var sequence = affecting.properties().get(/* TODO use formal property */ "sequence", 0);

      tasks
          .computeIfAbsent(sequence, n -> new ArrayList<>())
          .add(
              () ->
                  contextualizePreparedPrerequisite(
                      (Observation) affecting.source(),
                      geometry,
                      scope,
                      causingEvent,
                      preparedRoot != null));
    }

    var sortedTasks =
        tasks.entrySet().stream()
            .sorted(Comparator.comparing(Map.Entry::getKey))
            .map(Map.Entry::getValue)
            .toList();

    for (var group : sortedTasks) {
      if (!group.isEmpty())
        try (var executorService = Executors.newVirtualThreadPerTaskExecutor()) {
          var ret = executorService.invokeAll(group);
          if (ret.stream().anyMatch(objectFuture -> objectFuture.state() == Future.State.FAILED)) {
            for (var failed : ret)
              if (failed.state() == Future.State.FAILED)
                ConfigurationRecompute.diagnose(
                    "prerequisite-task",
                    observation,
                    0,
                    0,
                    scope,
                    diagnosticInstant(causingEvent),
                    causingEvent.getType() == Event.Type.INITIALIZATION,
                    failed.exceptionNow());
            return false;
          }
          // check if anything has returned false
          if (ret.stream()
              .anyMatch(
                  future -> {
                    try {
                      return !future.get();
                    } catch (Exception e) {
                      return false;
                    }
                  })) {
            observation
                .getNotifications()
                .add(
                    Notification.error(
                        "Some concurrent tasks failed during contextualization of " + observation));
            return false;
          }
        } catch (Throwable t) {
          observation.getNotifications().add(Notification.error(t.getMessage(), t));
          scope.error(t);
          return false;
        }
    }

    /*
     * The actual execution for self
     */
    TriFunction<Geometry, Event, ContextScope, Boolean> executor =
        preparedRoot != null
            ? preparedRoot
            : transactionExecutor == null
                ? executors.getIfPresent(observation)
                : transactionExecutor::run;
    if (transactionExecutor != null
        && transactionExecutor.getActuator() != null
        && transactionExecutor.getActuator().getExecutionRole()
            != org.integratedmodelling.klab.api.services.runtime.Actuator.ExecutionRole
                .INITIALIZATION) {
      if (causingEvent.getType() != Event.Type.INITIALIZATION)
        throw new UnsupportedOperationException(
            "Temporal execution must enter the transactional dispatcher");
      if (transactionExecutor.getActuator().getExecutionRole() == Actuator.ExecutionRole.SAMPLED_RESOURCE) {
        // Keep the ordinary whole-period INIT available to consumers. Each scheduled interval
        // is an independent measurement: a missing cell cannot inherit a previous value.
        var previous = observation.getMetadata().put(TemporalHistory.EPHEMERAL, true);
        scope.getCurrentTransaction().afterRollback(
            () -> restoreMetadata(observation, TemporalHistory.EPHEMERAL, previous));
        if (!execute(transactionExecutor::run, observation, geometry, causingEvent, scope)) return false;
      } else if (!transactionExecutor.run(geometry, causingEvent, scope)) return false;
      if (!EventSupport.individual(observation))
        stageOccurrence(observation, transactionExecutor.getActuator(), scope);
      return true;
    }
    if (observation.getMetadata().containsKey(OccurrenceRegistration.METADATA_KEY)) {
      if (causingEvent.getType() != Event.Type.INITIALIZATION)
        throw new UnsupportedOperationException(
            "Temporal execution must enter the transactional dispatcher");
      return true;
    }
    if (executor == null && observation.getId() > 0) {
      executor = restoreExecutor(observation, scope);
      if (executor != null) {
        executors.put(observation, executor);
      }
    }
    if (executor != null) {
      var ret = execute(executor, observation, geometry, causingEvent, scope);

      /**
       * At this point if ret == true there have been no errors within the runtime, but the
       * observation may still contain non-fatal error notifications coming from a plug-in adapter
       * or external service. Those must be handled separately.
       */
      return ret && !Utils.Notifications.hasErrors(observation.getNotifications());
    }

    return true;
  }

  TriFunction<Geometry, Event, ContextScope, Boolean> restoreExecutor(
      Observation observation, ServiceContextScope scope) {
    if (!knowledgeGraph.isObservationCurrent(observation, scope)) return null;
    if (observation.getMetadata().containsKey(OccurrenceRegistration.METADATA_KEY)) {
      var registration = readOccurrence(observation);
      var plan =
          Utils.Json.parseObject(
              registration.plan(),
              org.integratedmodelling.klab.api.services.runtime.Actuator.class);
      var boundScope = scope;
      if (registration.bearerId() > 0) {
        var bearer = scope.getObservation(registration.bearerId());
        if (bearer == null)
          throw new IllegalStateException("Missing occurrence bearer " + registration.bearerId());
        boundScope = scope.within(bearer);
      }
      var compiled =
          new CompiledDataflow(scope.getService(RuntimeService.class), observation, boundScope);
      // A mosaic can reopen just the sources for the actual interval in this transaction.
      if (registration.role() == Actuator.ExecutionRole.SAMPLED_RESOURCE)
        return (geometry, event, execution) ->
            compiled.restoreOccurrenceExecutor(plan, event).run(geometry, event, execution);
      return compiled.restoreOccurrenceExecutor(plan)::run;
    }
    var snapshot = observation.getMetadata().get(Scheduler.PLAN_METADATA_KEY);
    if (snapshot != null) {
      var plan =
          Utils.Json.parseObject(
              snapshot.toString(),
              org.integratedmodelling.klab.api.services.runtime.Actuator.class);
      return new CompiledDataflow(scope.getService(RuntimeService.class), observation, scope)
              .restoreOccurrenceExecutor(plan)
          ::run;
    }
    var implementations =
        knowledgeGraph.getLinks(
            observation,
            GraphModel.Relationship.Direction.OUTGOING,
            scope,
            GraphModel.Relationship.CONTEXTUALIZED_BY);
    if (implementations.isEmpty()) {
      if (Boolean.TRUE.equals(observation.getMetadata().get(Scheduler.EXECUTION_METADATA_KEY))) {
        throw new KlabIllegalStateException(
            "Missing persisted execution plan for " + observation.getUrn());
      }
      return null; // An acknowledged/input observation need not have executable computation.
    }
    if (implementations.size() != 1) {
      throw new KlabUnimplementedException(
          "Restoring multiple actuators requires coverage selection for " + observation.getUrn());
    }
    var link = implementations.iterator().next();
    if (!(link.target() instanceof ActuatorImpl actuator)
        || actuator.getComputation().isEmpty()
        || actuator.getActuatorType() == null
        || actuator.getType() == null) {
      throw new KlabIllegalStateException(
          "No restorable actuator definition for " + observation.getUrn());
    }
    if (actuator.getChildrenCount() > 0
        || !knowledgeGraph
            .getLinks(
                actuator,
                GraphModel.Relationship.Direction.OUTGOING,
                scope,
                GraphModel.Relationship.HAS_CHILD)
            .isEmpty()) {
      throw new KlabUnimplementedException(
          "Restoring actuator input bindings is not implemented for " + observation.getUrn());
    }
    var coverage = actuator.getCoverage();
    if (coverage != null
        && !coverage.isUniversal()
        && !GeometryRepository.INSTANCE
            .scale(coverage)
            .encode()
            .equals(GeometryRepository.INSTANCE.scale(observation.getGeometry()).encode())) {
      throw new KlabUnimplementedException(
          "Restoring partial-coverage actuators is not implemented for " + observation.getUrn());
    }
    actuator.setObservation(observation);
    var compiled = new CompiledDataflow(scope.getService(RuntimeService.class), observation, scope);
    var restored = compiled.restoreLeafExecutor(actuator);
    return restored::run;
  }

  @Override
  public void close() {
    stopped=true;
    parentWork.set(null);
    java.util.concurrent.locks.LockSupport.unpark(clock);
    subscriptions.dispose();
    processor.tryEmitComplete();
    executors.invalidateAll();
    occurrences.clear();
    occurrenceObservations.clear();
    individualEvents.clear();
    synchronized (pending) {
      pending.clear();
    }
  }

  private boolean execute(
      TriFunction<Geometry, Event, ContextScope, Boolean> executor,
      Observation observation,
      Geometry geometry,
      Scheduler.Event event,
      ServiceContextScope scope) {
    if (!knowledgeGraph.isObservationCurrent(observation, scope)) return false;
    if (event.getType() != Event.Type.INITIALIZATION) {
      diagnosePrerequisite("executor-enter", observation, scope, event, executor, null);
      try {
        var result = executor.apply(geometry, event, scope);
        diagnosePrerequisite("executor-result", observation, scope, event, executor, result);
        return result;
      } catch (RuntimeException | Error failure) {
        org.integratedmodelling.klab.runtime.computation.ScalarComputationGroovy.diagnoseFailure(
            failure, observation, event, scope);
        throw failure;
      }
    }
    // Dependency traversal may supply a detached graph snapshot. Transaction.update() resolves
    // identities to its own graph vertex, so publish summaries on that same instance.
    if (scope.getCurrentTransaction() != null && observation.getId() != Observation.UNASSIGNED_ID) {
      long observationId = observation.getId();
      observation =
          scope.getCurrentTransaction().assets().stream()
              .filter(Observation.class::isInstance)
              .map(Observation.class::cast)
              .filter(candidate -> candidate.getId() == observationId)
              .findFirst()
              .orElse(observation);
    }
    if (observation instanceof ObservationImpl concrete && scope.getCurrentTransaction() != null) {
      var previousTimestamps = new ArrayList<>(observation.getEventTimestamps());
      var previousHistograms = observation.getHistograms();
      boolean ledgerOwnsTimestamps =
          event.getType() == Event.Type.INITIALIZATION
              && scope.getCurrentTransaction() instanceof DigitalTwinImpl.TransactionImpl;
      scope
          .getCurrentTransaction()
          .afterRollback(
              () -> {
                if (!ledgerOwnsTimestamps) concrete.setEventTimestamps(previousTimestamps);
                concrete.setHistograms(previousHistograms);
                if (scope.getDigitalTwin().getStorageManager() instanceof org.integratedmodelling.klab.runtime.storage.StorageManagerImpl manager)
                  manager.discardSharedInitialization(concrete);
              });
    }
    if (executor.apply(geometry, event, scope)) {
      if (observation.getObservable().is(SemanticType.QUALITY)) {
        var storage = scope.getDigitalTwin().getStorageManager().getStorage(observation);
        if (storage != null) {
          // A shard descriptor must never be committed before its durable data file is complete.
          storage.flush();
          if (storage instanceof org.integratedmodelling.klab.runtime.storage.StorageImpl local)
            local.sealInitialization(event, scope.getCurrentTransaction());
          if (observation instanceof ObservationImpl observationImpl) {
            observationImpl.setHistograms(storage.getHistograms());
            scope.getCurrentTransaction().update(observationImpl);
          }
          for (var buffer : storage.getNativeShards(event)) {
            if (buffer.getId() < 0) {
              scope
                  .getCurrentTransaction()
                  .link(observation, buffer, GraphModel.Relationship.HAS_DATA);
            } else {
              // Re-contextualizing an existing time slice updates its histogram and descriptor;
              // creating another Data node would orphan the old shard and duplicate its counts.
              scope.getCurrentTransaction().update(buffer);
            }
          }
        }
      }
      var geometryTime = GeometryRepository.INSTANCE.scale(geometry).getTime();
      recordEvent(observation, event, geometryTime, scope.getCurrentTransaction());
      return true;
    }
    return false;
  }

  private static void restoreMetadata(Observation observation, String key, Object previous) {
    if (previous == null) observation.getMetadata().remove(key);
    else observation.getMetadata().put(key, previous);
  }

  private OccurrenceRegistration readOccurrence(Observation observation) {
    return Utils.Json.parseObject(
        observation.getMetadata().get(OccurrenceRegistration.METADATA_KEY, String.class),
        OccurrenceRegistration.class);
  }

  private void activateOccurrence(Observation observation) {
    if (!knowledgeGraph.isObservationCurrent(observation, rootScope)) return;
    occurrenceObservations.put(observation.getId(), observation);
    occurrences.put(observation.getId(), readOccurrence(observation));
    var encoded = observation.getMetadata().get(DispatchProgress.KEY);
    if (encoded != null) {
      var progress = Utils.Json.parseObject(encoded.toString(), DispatchProgress.class);
      requestedThrough.accumulateAndGet(progress.requestedThrough(), Math::max);
    }
  }

  private void stageOccurrence(
      Observation observation,
      org.integratedmodelling.klab.api.services.runtime.Actuator plan,
      ServiceContextScope scope) {
    var transaction = scope.getCurrentTransaction();
    while (transaction.getParent() != null) transaction = transaction.getParent();
    final var root = transaction;
    var activation = root instanceof DigitalTwinImpl.TransactionImpl owned
        ? owned.processActivation(observation) : null;
    var schedules =
        plan.getOccurrenceSchedules().entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .map(
                entry ->
                    new OccurrenceRegistration.Schedule(
                        entry.getKey(),
                        entry.getValue(),
                        entry
                            .getValue()
                            .bind(
                                GeometryRepository.INSTANCE
                                    .scale(observation.getGeometry())
                                    .getTime())))
            .toList();
    synchronized (pending) {
      if (!pending
          .computeIfAbsent(root, ignored -> Collections.newSetFromMap(new IdentityHashMap<>()))
          .add(observation)) return;
    }
    var id = UUID.randomUUID().toString();
    var previous = observation.getMetadata().get(OccurrenceRegistration.METADATA_KEY);
    var previousRegistered = observation.getMetadata().get(Scheduler.REGISTRATION_METADATA_KEY);
    var negotiationKey =
        org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.DATA_KEY;
    var previousNegotiation = observation.getMetadata().get(negotiationKey);
    Runnable release =
        () -> {
          synchronized (pending) {
            var values = pending.get(root);
            if (values != null && values.remove(observation) && values.isEmpty())
              pending.remove(root);
          }
        };
    root.afterRollback(
        () -> {
          restoreMetadata(observation, OccurrenceRegistration.METADATA_KEY, previous);
          restoreMetadata(observation, Scheduler.REGISTRATION_METADATA_KEY, previousRegistered);
          restoreMetadata(observation, negotiationKey, previousNegotiation);
          release.run();
        });
    root.update(observation);
    root.beforeCommit(
        () -> {
          if (observation.getId() <= 0)
            throw new KlabIllegalStateException("Occurrence has no durable identity");
          var encodedProcess =
              plan.getData().get(org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.DATA_KEY);
          var bearerId =
              encodedProcess == null
                  ? (scope.getContextObservation() == null
                      ? 0
                      : scope.getContextObservation().getId())
                  : Utils.Json.parseObject(
                          encodedProcess.toString(),
                          org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.class)
                      .bearerId();
          if (encodedProcess != null && bearerId <= 0)
            throw new KlabIllegalStateException("Process bearer has no durable identity");
          if (activation != null && activation.getId() <= 0)
            throw new KlabIllegalStateException("Process activation has no durable identity");
          var registration =
              new OccurrenceRegistration(
                  activation == null ? 1 : 2,
                  id,
                  id,
                  plan.getExecutionRole(),
                  bearerId,
                  schedules,
                  Utils.Json.asString(CompiledDataflow.portableOccurrencePlan(plan)),
                  activation == null ? 0 : activation.getId());
          observation
              .getMetadata()
              .put(OccurrenceRegistration.METADATA_KEY, Utils.Json.asString(registration));
          observation.getMetadata().put(Scheduler.REGISTRATION_METADATA_KEY, true);
          if (plan.getData().containsKey(negotiationKey))
            observation.getMetadata().put(negotiationKey, plan.getData().get(negotiationKey));
        });
    root.afterCommit(
        () -> {
          // The first callback activates the entire root commit before any temporal execution.
          Set<Observation> committed;
          synchronized (pending) {
            committed = pending.remove(root);
          }
          if (committed == null) return;
          committed.forEach(this::activateOccurrence);
          advanceCommittedOccurrences(scope);
        });
  }

  /** Run committed bounded registrations; the accepted bounds are also durable retry intent. */
  void advanceCommittedOccurrences() {
    advanceCommittedOccurrences(rootScope);
  }

  void advanceCommittedOccurrences(ServiceContextScope source) {
    long horizon =
        occurrences.values().stream()
            .flatMap(registration -> registration.schedules().stream())
            .mapToLong(schedule -> schedule.bound().end())
            .max()
            .orElse(Long.MIN_VALUE);
    if (horizon == Long.MIN_VALUE
        && !individualEvents.isEmpty()
        && rootScope.getContextObservation() != null) {
      var time =
          GeometryRepository.INSTANCE
              .scale(rootScope.getContextObservation().getGeometry())
              .getTime();
      if (time != null && time.getEnd() != null) horizon = time.getEnd().getMilliseconds();
    }
    if (clock != null) horizon = Math.max(horizon, wallThrough);
    if (horizon == Long.MIN_VALUE) return;
    try {
      if (advanceTo(horizon, source)) return;
    } catch (RuntimeException failure) {
      rootScope.error(failure);
    }
    if (source.getCurrentTransaction() instanceof DigitalTwinImpl.TransactionImpl transaction)
      transaction.recordTemporalDispatchFailure();
    rootScope.error(
        "Temporal dispatch stopped after registration commit; retry from durable progress is required");
  }

  private boolean checkEvent(Observation observation, Event event) {
    if (event.getType() == Event.Type.INITIALIZATION
        && (observation.getObservable().is(SemanticType.PROCESS)
            || (observation.getObservable().is(SemanticType.EVENT)
                && observation.getObservable().getSemantics().isCollective()))) return false;
    var timestamps = observation.getEventTimestamps();
    // Untimed input revisions reuse initialized ordinary prerequisites without inventing time.
    // The private prepared root enters without this timestamp shortcut.
    if (event.getType() == Event.Type.INPUT_CHANGE && !event.hasTime())
      return !timestamps.isEmpty();
    if (event.getType() == Event.Type.INITIALIZATION
        && observation instanceof ObservationImpl observation1
        && observation1.isSubstantialQuality()) {
      return !timestamps.isEmpty() && timestamps.getFirst() == 0;
    }
    return !timestamps.isEmpty()
        && timestamps.getLast() >= event.getTime().getEnd().getMilliseconds();
  }

  private void recordEvent(
      Observation observation,
      Event event,
      Time geometryTime,
      DigitalTwin.Transaction transaction) {
    if (observation instanceof ObservationImpl observation1) {
      var timestamps = new ArrayList<>(observation.getEventTimestamps());
      if (event.getType() == Event.Type.INITIALIZATION && observation1.isSubstantialQuality()) {
        timestamps.add(0L);
        if (geometryTime != null && geometryTime.getStart() != null) {
          timestamps.add(geometryTime.getStart().getMilliseconds());
        }
      } else {
        timestamps.add(event.getTime().getEnd().getMilliseconds());
      }
      if (event.getType() == Event.Type.INITIALIZATION
          && transaction instanceof DigitalTwinImpl.TransactionImpl local)
        local.appendSchedulerInitializationTimestamps(
            observation,
            timestamps.subList(observation.getEventTimestamps().size(), timestamps.size()));
      else observation1.setEventTimestamps(timestamps);
      transaction.update(observation);
    }
  }

  /**
   * Adjust the internal parameters to reflect the time seen and post any events this extent
   * implies.
   *
   * @param time
   */
  private Triple<Long, Long, Time.Resolution> notifyTime(Time time) {
    if (time.getStart() == null || time.getEnd() == null) {
      // Open extents need an explicit clock/catch-up policy; don't turn missing bounds into zero.
      return Triple.of(0L, 0L, time.getResolution());
    }
    long tStart = time.getStart().getMilliseconds();
    long tEnd = time.getEnd().getMilliseconds();
    if (!hasTimeBounds || this.epochStart > tStart) {
      this.epochStart = tStart;
    }
    if (!hasTimeBounds || this.epochEnd < tEnd) {
      this.epochEnd = tEnd;
    }
    hasTimeBounds = true;
    return Triple.of(tStart, tEnd, time.getResolution());
  }

  @Override
  public TimeInstant epochStart() {
    return TimeInstant.create(epochStart);
  }

  @Override
  public TimeInstant epochEnd() {
    return TimeInstant.create(epochEnd);
  }

  @Override
  public Time.Resolution resolution() {
    return resolution;
  }

  /**
   * TODO instead of observation, just store a pair of longs (observation ID in DT + last time of
   * update, -1, 0 or N). A third long is a key to a map of event checkers which are reused on
   * demand. A fourth could be the ID of a linked DT when the event is external. We can also keep
   * the IDs of the affected and maybe affecting observations as a Set of longs.
   *
   * <p>TODO the registrations should be cached and reconstructed from the KG based on the
   * resolution status and last time of update.
   *
   * <p>TODO add info for filtering, e.g. a <em>substantial</em> flag to filter initialization
   *
   * <p>The observation should also know if it's a dependent or not, in which case only actual
   * observation events affect it, given that contextualization actions are handled through the
   * influence diagram in the DT.
   *
   * @param observation
   * @param type
   * @param start
   * @param end
   * @param scope the scope executing the activity that made the registration
   */
  public record Registration(
      Observation observation,
      SemanticType type,
      long start,
      long end,
      Time.Resolution resolution,
      ServiceContextScope scope) {}

  private void post(Event event, Scope scope) {
    processor.emitNext(
        event,
        (signalType, emitResult) -> {
          scope.error(
              "Scheduler: internal: failed to emit event " + event + ": result is " + emitResult);
          return false;
        });
  }

  private Boolean checkApplies(Registration observation, Event event) {
    // TODO filter INITIALIZATION for substantials and their qualities
    // TODO check observed event based on 'affects' semantics
    return true;
  }

  /**
   * These are guaranteed synchronous. Communication between actors will be synchronous at the actor
   * level, not at the scheduler level, so the actor system remains necessary.
   *
   * @param registration
   * @param event
   */
  private void handleEvent(Registration registration, Event event) {
    //    System.out.println(registration + " got event " + event);
    if (event.getType() == Event.Type.INITIALIZATION) {
      // FIXME this should not be necessary when the filter works
      initialize(registration.observation(), registration.scope);
    }
  }
}
