package org.integratedmodelling.klab.services.reasoner.internal;

import java.lang.reflect.*;
import java.time.Duration;
import java.util.*;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.common.diagnostics.DocumentValidationTrace;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.common.services.client.SemanticCycleCodec;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.scope.SessionScope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBeginResult;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleInvocation;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleResult;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.services.reasoner.ReasonerService;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;

/** Production publication owner: one complete actor per accepted generation, one lease per call. */
public final class AcceptedSemanticRuntime implements AutoCloseable {
  /** A caller supplied a concept that cannot be rebound to the retained generation. */
  public static final class InvalidConceptException extends IllegalArgumentException {
    public InvalidConceptException(Throwable cause) {
      super("The supplied concept is invalid or unavailable in the accepted worldview", cause);
    }
  }
  private static final com.fasterxml.jackson.databind.ObjectMapper SEMANTIC_COPY_MAPPER =
      JacksonConfiguration.newObjectMapper();
  private static final com.fasterxml.jackson.databind.ObjectMapper GENERIC_COPY_MAPPER =
      JacksonConfiguration.newObjectMapper()
          .disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

  private final SemanticEnvironmentFactory factory;
  private final SourceValidationRecords validationRecords;
  private final java.util.concurrent.atomic.LongAdder durableSourceHits = new java.util.concurrent.atomic.LongAdder();
  private final CandidatePublicationCoordinator<Worldview, SemanticEnvironment> coordinator;
  private final Object lifecycle = new Object();
  private volatile boolean closed;
  private final java.util.concurrent.atomic.LongAdder sourceProofHits = new java.util.concurrent.atomic.LongAdder();
  private final java.util.concurrent.atomic.LongAdder sourceProofMisses = new java.util.concurrent.atomic.LongAdder();
  private final java.util.concurrent.atomic.LongAdder executableValidations = new java.util.concurrent.atomic.LongAdder();
  private final java.util.concurrent.atomic.LongAdder executableProofHits = new java.util.concurrent.atomic.LongAdder();
  private final java.util.concurrent.atomic.LongAdder acceptedOntologyHits = new java.util.concurrent.atomic.LongAdder();

  public Map<String, Long> sourceValidationMetrics() {
    var result = new java.util.LinkedHashMap<String, Long>();
    result.put("hits", sourceProofHits.sum()); result.put("misses", sourceProofMisses.sum());
    result.put("executableValidations", executableValidations.sum());
    result.put("executableProofHits", executableProofHits.sum());
    result.put("acceptedOntologyHits", acceptedOntologyHits.sum());
    try (var lease = lease()) { result.putAll(lease.state().sourceValidationProofs().metrics()); }
    catch (IllegalStateException unavailable) { /* No accepted environment yet. */ }
    result.put("durableSourceHits", durableSourceHits.sum());
    result.put("durableSourceWrites", validationRecords == null ? 0L : validationRecords.writes());
    return result;
  }

  public Map<String, Map<String, Long>> semanticCacheMetrics() {
    try (var lease = lease()) { return lease.state().actor().semanticCacheMetrics(); }
    catch (IllegalStateException unavailable) { return Map.of(); }
  }

  private record CycleOwner(String user, boolean anonymous, String runtime, String context, String cycle) {}

  private record CycleLease(
      CycleOwner owner,
      SemanticCycleBinding binding,
      CandidatePublicationCoordinator<Worldview, SemanticEnvironment>.Lease lease) {}

  // Explicit Runtime cycle lifetime; unlike interactive searches, active cycles never idle-expire.
  private final Map<CycleOwner, CycleLease> cyclesByOwner = new HashMap<>();
  private final Map<String, CycleLease> cyclesById = new HashMap<>();
  private final Map<CycleOwner, SemanticCycleBeginResult> unavailableCycles = new HashMap<>();
  // Bounded acknowledgement history: retries cannot release a new cycle or another owner's pin.
  private final Map<CycleOwner, SemanticCycleRequest> releasedCycles = new LinkedHashMap<>() {
    @Override protected boolean removeEldestEntry(Map.Entry<CycleOwner, SemanticCycleRequest> entry) {
      return size() > 1024;
    }
  };

  private static UserIdentity cycleUser(Scope scope) {
    var user = scope instanceof UserScope userScope ? userScope.getUser() : null;
    if (user == null || user.getUsername() == null || user.getUsername().isBlank()) return null;
    // The server sets locality on the authenticated request scope after validating its local key.
    if (user.isAnonymous() && !(scope instanceof ServiceUserScope serviceUser
        && serviceUser.isLocal() && user.isAuthenticated())) return null;
    return user;
  }

  private static CycleOwner cycleOwner(SemanticCycleRequest request, Scope scope) {
    var user = cycleUser(scope);
    if (user == null || !(scope instanceof ContextScope context)
        || !Objects.equals(context.getId(), request.contextId()))
      throw new SecurityException("Semantic cycles require their authenticated context");
    var runtime = context.getService(RuntimeService.class);
    if (runtime == null || !Objects.equals(runtime.serviceId(), request.runtimeServiceId())
        || (user.isAnonymous() && !runtime.isLocal()))
      throw new SecurityException("Semantic cycle belongs to another Runtime");
    return cycleOwner(request, user);
  }

  private static CycleOwner cycleOwner(SemanticCycleRequest request, UserIdentity user) {
    return new CycleOwner(user.getUsername(), user.isAnonymous(), request.runtimeServiceId(),
        request.contextId(), request.cycleId());
  }

  public SemanticCycleBinding beginCycle(SemanticCycleRequest request, Scope scope) {
    return beginCycleResult(request, scope).requireBinding();
  }

  public SemanticCycleBeginResult beginCycleResult(SemanticCycleRequest request, Scope scope) {
    var owner = cycleOwner(request, scope);
    synchronized (lifecycle) {
      requireOpen();
      var existing = cyclesByOwner.get(owner);
      if (existing != null)
        return new SemanticCycleBeginResult(
            SemanticCycleBeginResult.Status.BOUND, existing.binding(), null);
      var unavailable = unavailableCycles.get(owner);
      if (unavailable != null) return unavailable;
      if (releasedCycles.containsKey(owner))
        throw new IllegalStateException("Semantic cycle has already been released");
      if (deploymentServiceId == null)
        throw new IllegalStateException("Semantic cycles require deployed service identity");
      var accepted = coordinator.pin();
      if (accepted.isEmpty()) {
        var result =
            new SemanticCycleBeginResult(
                SemanticCycleBeginResult.Status.NO_ACCEPTED_VIEW,
                null,
                "No accepted semantic view is available at cycle start");
        unavailableCycles.put(owner, result);
        return result;
      }
      var lease = accepted.orElseThrow();
      try {
        var binding =
            new SemanticCycleBinding(
                SemanticCycleBinding.VERSION,
                deploymentServiceId,
                semanticSessionId,
                lease.generation(),
                lease.state().semanticContentFingerprint(),
                UUID.randomUUID().toString());
        var entry = new CycleLease(owner, binding, lease);
        cyclesByOwner.put(owner, entry);
        cyclesById.put(binding.leaseId(), entry);
        return new SemanticCycleBeginResult(SemanticCycleBeginResult.Status.BOUND, binding, null);
      } catch (RuntimeException failure) {
        lease.close();
        throw failure;
      }
    }
  }

  private CycleLease requireCycle(SemanticCycleRequest request, CycleOwner owner) {
    requireOpen();
    var binding = Objects.requireNonNull(request.binding(), "Missing semantic cycle binding");
    var entry = cyclesById.get(binding.leaseId());
    if (entry == null || !entry.owner().equals(owner) || !entry.binding().equals(binding))
      throw new SecurityException("Unknown, closed or mismatched semantic cycle");
    return entry;
  }

  public void releaseCycle(SemanticCycleRequest request, Scope scope) {
    // Cleanup must survive removal of the Runtime context. The authenticated user and the
    // complete recorded owner/binding are sufficient to retire a pin, never to invoke it.
    final CycleOwner owner;
    if (scope instanceof ContextScope) owner = cycleOwner(request, scope);
    else {
      var user = cycleUser(scope);
      if (user == null || scope instanceof SessionScope)
        throw new SecurityException("Semantic cycle release requires its authenticated owner");
      owner = cycleOwner(request, user);
    }
    final CycleLease entry;
    synchronized (lifecycle) {
      requireOpen();
      if (request.equals(releasedCycles.get(owner))) return;
      if (request.binding() == null) {
        if (unavailableCycles.remove(owner) != null) {
          releasedCycles.put(owner, request);
          return;
        }
        throw new SecurityException("Unknown or closed unbound semantic cycle");
      }
      entry = requireCycle(request, owner);
      cyclesById.remove(entry.binding().leaseId());
      cyclesByOwner.remove(owner);
      releasedCycles.put(owner, request);
    }
    entry.lease().close();
  }

  public SemanticCycleResult invokeCycle(SemanticCycleInvocation request, Scope authorizedScope) {
    var owner = cycleOwner(request.cycle(), authorizedScope);
    var method = SemanticCycleCodec.method(request.method(), request.parameterTypes());
    final CandidatePublicationCoordinator<Worldview, SemanticEnvironment>.Lease operation;
    synchronized (lifecycle) {
      operation = requireCycle(request.cycle(), owner).lease().retain();
    }
    long started = System.nanoTime();
    try (operation;
        var profile = SemanticExecutionProfile.start(
            method.getName(), semanticSessionId, operation.generation(), request.cycle().cycleId(), started)) {
      // Graph/observer callbacks are completed before acquiring the retained actor monitor.
      // Scope-free operations (including restoring an observable from the native graph) must
      // not refresh observers by calling back into that graph. Validation consumes scope
      // implicitly; the other scoped operations declare it in their method signature.
      var prepared = SemanticCycleCodec.usesPerspective(method)
          ? prepareScopes(authorizedScope) : authorizedScope;
      var arguments = new Object[method.getParameterCount()];
      var types = method.getGenericParameterTypes();
      for (int i = 0; i < arguments.length; i++)
        arguments[i] =
            Scope.class.isAssignableFrom(method.getParameterTypes()[i])
                ? prepared
                : SemanticCycleCodec.decode(request.arguments().get(i), types[i]);
      if (method.getName().equals("authorityCodelists")
          && ((org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistRequest)
                      arguments[0])
                  .operation()
              != org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistRequest
                  .Operation.LIST)
        throw new SecurityException(
            "Authority ledger mutation is not a retained semantic operation");
      long preparedAt = System.nanoTime();
      if (profile != null) profile.preparedAt = preparedAt;
      synchronized (operation.state()) {
        long enteredAt = System.nanoTime();
        if (profile != null) profile.enteredAt = enteredAt;
        requireOpen();
        var actor = operation.state().actor();
        for (int i = 0; i < arguments.length; i++) arguments[i] = bind(arguments[i], actor);
        long boundAt = System.nanoTime();
        if (profile != null)
          profile.input(arguments[0], (Scope) prepared, request.arguments().getFirst(), actor, boundAt);
        Object result;
        if (method.getName().equals("validateDocument")) {
          var validation =
              (org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest)
                  arguments[0];
          result =
              validatePinned(
                  validation,
                  org.integratedmodelling.klab.api.services.reasoner.objects
                      .SemanticValidationResponse.forRequest(validation),
                  (Scope) bind(prepared, actor),
                  operation,
                  true);
        } else
          try (var portable = portableCapabilities(actor, operation.generation())) {
            if (factory.authorityBootstrapEnabled()) actor.enableInteractiveAuthorities();
            if (method.getName().equals("semanticDistance") && method.getParameterCount() == 4) {
              // Admission revisions identify this retained publication, not the actor's local
              // compilation/enrichment counter. Never accept another publication's receipt.
              long expected = (Long) arguments[3];
              result =
                  expected == operation.generation()
                      ? actor.semanticDistance(
                          (org.integratedmodelling.klab.api.knowledge.Semantics) arguments[0],
                          (org.integratedmodelling.klab.api.knowledge.Semantics) arguments[1],
                          (org.integratedmodelling.klab.api.knowledge.Semantics) arguments[2])
                      : -50;
            } else result = method.invoke(actor, arguments);
          }
        long computedAt = System.nanoTime();
        if (profile != null) profile.computed(result, actor, computedAt);
        var response = new SemanticCycleResult(
            SemanticCycleCodec.encode(result, method.getGenericReturnType()),
            SemanticCycleCodec.outputArguments(method, arguments));
        long encodedAt = System.nanoTime();
        if (profile != null) profile.completed(encodedAt);
        logSlowSemantic("cycle." + method.getName(), started, preparedAt, enteredAt,
            boundAt, computedAt, encodedAt);
        return response;
      }
    } catch (InvocationTargetException e) {
      if (e.getCause() instanceof RuntimeException runtime) throw runtime;
      if (e.getCause() instanceof Error error) throw error;
      throw new IllegalStateException(e.getCause());
    } catch (IllegalAccessException e) {
      throw new IllegalStateException("Pinned semantic signature mismatch", e);
    }
  }

  private static void logSlowSemantic(String operation, long started, long prepared, long entered,
      long bound, long computed, long encoded) {
    if (encoded - started < java.util.concurrent.TimeUnit.SECONDS.toNanos(1)) return;
    org.integratedmodelling.common.logging.Logging.INSTANCE.info(
        "Semantic operation timing: operation=" + operation
            + ", total=" + (encoded - started) / 1_000_000 + "ms"
            + ", preparation=" + (prepared - started) / 1_000_000 + "ms"
            + ", actorWait=" + (entered - prepared) / 1_000_000 + "ms"
            + ", binding=" + (bound - entered) / 1_000_000 + "ms"
            + ", execution=" + (computed - bound) / 1_000_000 + "ms"
            + ", encoding=" + (encoded - computed) / 1_000_000 + "ms");
  }

  private void requireOpen() {
    if (closed) throw new IllegalStateException("Semantic runtime is closed");
  }

  private final java.util.function.LongSupplier retryClock;
  private final String deploymentServiceId;
  private final String semanticSessionId = java.util.UUID.randomUUID().toString();

  public String semanticSessionId() {
    return semanticSessionId;
  }

  private String rejectedKey;
  private String submittedKey;
  private long submittedRetryAfter;

  private boolean suppressSubmitted(String key) {
    if (!Objects.equals(key, submittedKey)) return false;
    var status = coordinator.status().logicalStatus();
    return switch (status) {
      case FAILED, UNAVAILABLE, CANCELLED -> retryClock.getAsLong() - submittedRetryAfter < 0;
      default -> true;
    };
  }

  private long retryAfter;
  private int rejectionCount;

  public record PreflightAttempt(Worldview snapshot, String key, long generation, boolean retry) {}

  private final LatestTaxaRelease latestTaxaRelease = new LatestTaxaRelease();

  private volatile Map<String, String> submittedSources = Map.of();

  private record SearchLease(
      Object owner,
      int actorId,
      CandidatePublicationCoordinator<Worldview, SemanticEnvironment>.Lease lease,
      Scope scope) {}

  private final java.util.concurrent.atomic.AtomicInteger searchIds =
      new java.util.concurrent.atomic.AtomicInteger();
  private final com.github.benmanes.caffeine.cache.Cache<Integer, SearchLease> searches =
      com.github.benmanes.caffeine.cache.Caffeine.newBuilder()
          .maximumSize(1000)
          .expireAfterAccess(Duration.ofMinutes(10))
          .executor(Runnable::run)
          .removalListener(
              (Integer key,
                  SearchLease session,
                  com.github.benmanes.caffeine.cache.RemovalCause cause) -> {
                if (session != null) session.lease().close();
              })
          .build();

  public AcceptedSemanticRuntime(SemanticEnvironmentFactory factory) {
    this(factory, System::nanoTime, null);
  }

  public AcceptedSemanticRuntime(SemanticEnvironmentFactory factory, String deploymentServiceId) {
    this(factory, System::nanoTime, Objects.requireNonNull(deploymentServiceId));
    if (deploymentServiceId.isBlank())
      throw new IllegalArgumentException("Missing deployed Reasoner identity");
  }

  AcceptedSemanticRuntime(
      SemanticEnvironmentFactory factory, java.util.function.LongSupplier clock) {
    this(factory, clock, null);
  }

  private AcceptedSemanticRuntime(
      SemanticEnvironmentFactory factory,
      java.util.function.LongSupplier clock,
      String deploymentServiceId) {
    this.factory = Objects.requireNonNull(factory);
    this.retryClock = Objects.requireNonNull(clock);
    this.deploymentServiceId = deploymentServiceId;
    var recordDirectory = deploymentServiceId == null ? null : factory.validationRecordDirectory();
    this.validationRecords = recordDirectory == null ? null : new SourceValidationRecords(recordDirectory);
    coordinator =
        new CandidatePublicationCoordinator<>(
            factory,
            input -> !factory.authorityBootstrapEnabled() || factory.publicationCurrent(input));
  }

  private ReasonerService.PortableCapabilityLease portableCapabilities(
      ReasonerService actor, long generation) {
    return deploymentServiceId == null
        ? () -> {}
        : actor.portableCapabilities(deploymentServiceId, generation, semanticSessionId);
  }

  /**
   * A failed poll is not a new authoritative revision. Recheck transient failures with capped
   * backoff.
   */
  public boolean shouldRetryPreflight(Worldview snapshot, Scope scope) {
    synchronized (lifecycle) {
      if (closed) return false;
    }
    final String key;
    try {
      var selection =
          factory.authorityBootstrapEnabled() && !snapshot.getAuthorityBindings().isEmpty()
              ? factory.authoritySelectionRevision(snapshot, scope)
              : snapshot
                  .getMetadata()
                  .get(
                      org.integratedmodelling.klab.components.AuthorityComponentResolver
                          .SELECTION_METADATA);
      key = preflightKey(snapshot, scope, selection, factory.repositories() == null ? null
          : factory.repositories().currentRevision());
    } catch (IllegalArgumentException malformed) {
      // Let the normal preflight report malformed inputs; an unreadable key must not hide them.
      synchronized (lifecycle) {
        return !closed;
      }
    }
    synchronized (lifecycle) {
      if (suppressSubmitted(key)) return false;
      return !closed
          && (!Objects.equals(key, rejectedKey) || retryClock.getAsLong() - retryAfter >= 0);
    }
  }

  public PreflightAttempt beginPreflight(Worldview snapshot, Scope scope) {
    return beginPreflight(snapshot, scope, false);
  }

  /** Explicit administrator reloads bypass unchanged-input suppression and failure backoff. */
  public PreflightAttempt beginPreflight(Worldview snapshot, Scope scope, boolean force) {
    return beginPreflight(snapshot, scope, force, force, null);
  }

  public PreflightAttempt beginAuthorityRepositoryReload(Worldview snapshot, Scope scope) {
    return beginPreflight(snapshot, scope, true, false, null);
  }

  public PreflightAttempt beginComponentUpdate(
      Worldview snapshot, Scope scope, AuthorityBootstrap.ComponentUpdate update) {
    return beginPreflight(snapshot, scope, true, false, update);
  }

  private PreflightAttempt beginPreflight(
      Worldview snapshot, Scope scope, boolean force, boolean refreshLatest,
      AuthorityBootstrap.ComponentUpdate update) {
    synchronized (lifecycle) {
      if (closed)
        return new PreflightAttempt(null, "", coordinator.status().inputGeneration(), false);
      // The exact component hash is part of the selection key. A component update can retain
      // other successful captures, and a rejected selection need not invalidate pending work.
      if (force && update == null) {
        coordinator.invalidate();
        factory.invalidateBootstrap();
      }
    }
    var owned = BeanIngestionPreflight.snapshot(
        update == null
            ? refreshAuthoritySelection(snapshot, scope)
            : factory.refreshAuthoritySelection(snapshot, scope, update));
    if (factory.authorityBootstrapEnabled()) {
      latestTaxaRelease.pin(owned, refreshLatest, coordinator.status().acceptedGeneration() == 0);
    }
    var key = preflightKey(owned, scope);
    synchronized (lifecycle) {
      if (closed
          || (!force && (suppressSubmitted(key)
              || (Objects.equals(key, rejectedKey) && retryClock.getAsLong() - retryAfter < 0))))
        return new PreflightAttempt(owned, key, coordinator.status().inputGeneration(), false);
      traceInput(owned, scope, key);
      if (CandidateTrace.enabled())
        CandidateTrace.emit(
            CandidateTrace.Event.PREFLIGHT_ALLOWED,
            coordinator.status().inputGeneration(),
            -1,
            -1,
            key,
            submittedKey,
            Objects.equals(key, submittedKey)
                ? CandidateTrace.Reason.SAME_KEY_RETRY
                : CandidateTrace.Reason.NEW_KEY);
      if (force || Objects.equals(key, submittedKey)) factory.retryBootstrapFailures();
      coordinator.beginPreflight();
      return new PreflightAttempt(owned, key, coordinator.status().inputGeneration(), true);
    }
  }

  public boolean rejectPreflight(
      PreflightAttempt attempt,
      List<org.integratedmodelling.klab.api.services.runtime.Notification> failures,
      Scope scope) {
    synchronized (lifecycle) {
      if (!current(attempt, scope)) return false;
      rejectionCount =
          Objects.equals(rejectedKey, attempt.key()) ? Math.min(4, rejectionCount + 1) : 1;
      rejectedKey = attempt.key();
      if (CandidateTrace.enabled())
        CandidateTrace.emit(
            CandidateTrace.Event.REJECTED,
            coordinator.status().inputGeneration(),
            -1,
            -1,
            attempt.key(),
            null,
            CandidateTrace.Reason.FAILURE);
      retryAfter =
          retryClock.getAsLong()
              + Duration.ofSeconds(Math.min(60, 10L << (rejectionCount - 1))).toNanos();
      coordinator.rejectPreflight(
          failures.stream()
              .map(org.integratedmodelling.klab.api.services.runtime.Notification::getMessage)
              .toList());
      return true;
    }
  }

  public boolean submit(Worldview snapshot, PreflightAttempt attempt, Scope scope) {
    return submitGeneration(snapshot, attempt, scope) >= 0;
  }

  /** Return the exact input receipt, or -1 when preflight was superseded. */
  public long submitGeneration(Worldview snapshot, PreflightAttempt attempt, Scope scope) {
    synchronized (lifecycle) {
      if (closed) return -1;
    }
    var input =
        factory.authorityBootstrapEnabled()
            ? factory.capture(snapshot, scope)
            : factory.capture(snapshot);
    synchronized (lifecycle) {
      if (!current(attempt, scope) || !attempt.key().equals(preflightKey(snapshot, scope)))
        return -1;
      clearRejected();
      submittedKey = attempt.key();
      submittedRetryAfter = retryClock.getAsLong() + Duration.ofSeconds(60).toNanos();
      submittedSources = input.sourceHashes();
      long generation = coordinator.submit(input);
      if (CandidateTrace.enabled())
        CandidateTrace.emit(
            CandidateTrace.Event.SUBMITTED,
            generation,
            generation,
            -1,
            attempt.key(),
            CandidateTrace.digest(input.dependencyRevision()),
            CandidateTrace.Reason.NONE);
      return generation;
    }
  }

  private boolean current(PreflightAttempt attempt, Scope scope) {
    return !closed
        && attempt != null
        && attempt.retry()
        && coordinator.status().inputGeneration() == attempt.generation()
        && attempt.key().equals(preflightKey(attempt.snapshot(), scope));
  }

  private void traceInput(Worldview snapshot, Scope scope, String key) {
    if (!CandidateTrace.enabled()) return;
    try {
      long generation = coordinator.status().inputGeneration();
      Object[] fields = {
        new TreeMap<>(SemanticEnvironmentFactory.sources(snapshot)),
        SemanticEnvironmentFactory.sourceOrder(snapshot),
        snapshot.getMetadata().get(Worldview.PROJECT_SOURCES),
        factory.dependencyRevision(),
        SemanticEnvironmentFactory.CONFIGURATION_REVISION,
        snapshot
            .getMetadata()
            .get(
                org.integratedmodelling.klab.components.AuthorityComponentResolver
                    .REVISION_METADATA),
        snapshot
            .getMetadata()
            .get(
                org.integratedmodelling.klab.components.AuthorityComponentResolver
                    .SELECTION_METADATA),
        snapshot.getAuthorityBindings().stream()
            .sorted(Comparator.comparing(Worldview.AuthorityBinding::localId))
            .toList(),
        org.integratedmodelling.klab.components.AuthorityComponentResolver.ownerRevision(scope)
      };
      var events =
          List.of(
              CandidateTrace.Event.FIELD_SOURCES,
              CandidateTrace.Event.FIELD_ORDER,
              CandidateTrace.Event.FIELD_DEPENDENCY,
              CandidateTrace.Event.FIELD_CONFIGURATION,
              CandidateTrace.Event.FIELD_CATALOG,
              CandidateTrace.Event.FIELD_SELECTION,
              CandidateTrace.Event.FIELD_BINDINGS,
              CandidateTrace.Event.FIELD_OWNER);
      for (int i = 0; i < fields.length; i++)
        CandidateTrace.emit(
            events.get(i),
            generation,
            -1,
            -1,
            key,
            CandidateTrace.digest(fields[i]),
            CandidateTrace.Reason.NONE);
    } catch (Throwable ignored) {
      /* Trace only; authoritative fingerprinting is unchanged. */
    }
  }

  private void clearRejected() {
    rejectedKey = null;
    rejectionCount = 0;
    retryAfter = 0;
  }

  private Worldview refreshAuthoritySelection(Worldview source, Scope scope) {
    // Resolve outside the lifecycle lock: accepted generations remain readable during discovery.
    return factory.authorityBootstrapEnabled() && !source.getAuthorityBindings().isEmpty()
        ? factory.refreshAuthoritySelection(source, scope)
        : source;
  }

  private String preflightKey(Worldview snapshot, Scope scope) {
    return preflightKey(
        snapshot,
        scope,
        snapshot
            .getMetadata()
            .get(
                org.integratedmodelling.klab.components.AuthorityComponentResolver
                    .SELECTION_METADATA), snapshot.getMetadata().get(AuthorityRepositories.REVISION));
  }

  private String preflightKey(Worldview snapshot, Scope scope, Object selectionRevision, Object repositoryRevision) {
    try {
      var metadataRevision =
          snapshot
              .getMetadata()
              .get(
                  org.integratedmodelling.klab.components.AuthorityComponentResolver
                      .REVISION_METADATA);
      var payload =
          Arrays.asList(
              new TreeMap<>(SemanticEnvironmentFactory.sources(snapshot)),
              SemanticEnvironmentFactory.sourceOrder(snapshot),
              snapshot.getMetadata().get(Worldview.PROJECT_SOURCES),
              factory.dependencyRevision(),
              SemanticEnvironmentFactory.CONFIGURATION_REVISION,
              metadataRevision,
              selectionRevision,
              repositoryRevision,
              snapshot.getAuthorityBindings().stream()
                  .sorted(Comparator.comparing(Worldview.AuthorityBinding::localId))
                  .toList(),
              org.integratedmodelling.klab.components.AuthorityComponentResolver.ownerRevision(
                  scope));
      var bytes =
          JacksonConfiguration.newObjectMapper()
              .enable(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
              .writeValueAsBytes(payload);
      return HexFormat.of()
          .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (Exception failure) {
      throw new IllegalArgumentException("Cannot fingerprint preflight input", failure);
    }
  }

  public long submit(Worldview snapshot) {
    if (factory.authorityBootstrapEnabled())
      throw new SecurityException("Bootstrap submission requires its requesting scope");
    var input = factory.capture(snapshot);
    synchronized (lifecycle) {
      requireOpen();
      clearRejected();
      submittedSources = input.sourceHashes();
      return coordinator.submit(input);
    }
  }

  public long submit(Worldview snapshot, Scope owner) {
    var attempt = beginPreflight(snapshot, owner);
    if (attempt.retry()) submit(attempt.snapshot(), attempt, owner);
    return coordinator.status().inputGeneration();
  }

  public Map<String, String> submittedSources() {
    return submittedSources;
  }

  public record Metadata(
      long generation,
      SemanticCapabilitiesSnapshot publication,
      List<
              org.integratedmodelling.klab.api.services.runtime.extension.Extensions
                  .ComponentDescriptor>
          components,
      String semanticContentFingerprint) {
    public Metadata(
        long generation,
        SemanticCapabilitiesSnapshot publication,
        List<
                org.integratedmodelling.klab.api.services.runtime.extension.Extensions
                    .ComponentDescriptor>
            components) {
      this(generation, publication, components, null);
    }
  }

  public int activeCycleCount() {
    synchronized (lifecycle) { return cyclesById.size(); }
  }

  public Metadata metadata() {
    try (var lease = lease()) {
      return new Metadata(
          lease.generation(),
          lease.state().actor().semanticCapabilitiesSnapshot(),
          lease.state().actor().capturedAuthorityComponents(),
          lease.state().semanticContentFingerprint());
    } catch (IllegalStateException unavailable) {
      return new Metadata(0, SemanticCapabilitiesSnapshot.initial(), List.of(), null);
    }
  }

  public boolean authorityBootstrapEnabled() {
    return factory.authorityBootstrapEnabled();
  }

  public void invalidate(CandidateTrace.Reason reason) {
    if (CandidateTrace.enabled())
      CandidateTrace.emit(
          CandidateTrace.Event.INVALIDATED,
          coordinator.status().inputGeneration(),
          -1,
          -1,
          null,
          null,
          reason);
    invalidate();
  }

  public void invalidate() {
    synchronized (lifecycle) {
      if (!closed) {
        clearRejected();
        submittedKey = null;
        factory.invalidateBootstrap();
        coordinator.invalidate();
      }
    }
  }

  public void rejectPreflight(
      List<org.integratedmodelling.klab.api.services.runtime.Notification> failures) {
    synchronized (lifecycle) {
      if (closed) return;
      clearRejected();
      coordinator.rejectPreflight(
          failures.stream()
              .map(org.integratedmodelling.klab.api.services.runtime.Notification::getMessage)
              .toList());
    }
  }

  public CandidatePublicationCoordinator.Status status() {
    return coordinator.status();
  }

  public boolean awaitIdle(Duration timeout) throws InterruptedException {
    return coordinator.awaitIdle(timeout);
  }

  public CandidatePublicationCoordinator.Status awaitGeneration(long generation, Duration timeout)
      throws InterruptedException {
    return coordinator.awaitGeneration(generation, timeout);
  }

  public CandidatePublicationCoordinator<Worldview, SemanticEnvironment>.Lease lease() {
    return lease(false);
  }

  private CandidatePublicationCoordinator<Worldview, SemanticEnvironment>.Lease lease(boolean idlePin) {
    synchronized (lifecycle) {
      requireOpen();
      return (idlePin ? coordinator.pin() : coordinator.accepted())
          .orElseThrow(
              () -> new IllegalStateException("Accepted semantic knowledge is unavailable"));
    }
  }

  private Thread previewWorker;
  private long warmedGeneration;

  /** Invoked by the operational service tick. Never run provider code on that thread. */
  public void warmAuthorityPreviews(long generation) {
    synchronized (lifecycle) {
      if (closed || generation <= warmedGeneration || previewWorker != null
          || "false".equalsIgnoreCase(System.getProperty("klab.reasoner.warmAuthorityPreviews"))) return;
      previewWorker = Thread.ofPlatform().daemon().priority(Thread.MIN_PRIORITY)
          .inheritInheritableThreadLocals(false).name("reasoner-preview-warmup")
          .start(() -> warmGeneration(generation));
    }
  }

  private void warmGeneration(long generation) {
    boolean finished = false;
    try {
      while (!closed) {
        long pause = 250;
        try (var lease = coordinator.acceptedForWarmup(generation).orElse(null)) {
          if (lease == null) return;
          if (!lease.shouldYield()) {
            var started = System.nanoTime();
            // The provider resumes the current page on the next step. Never interrupt OWL.
            finished = lease.state().actor().warmAuthorityPreviews(() -> closed || lease.shouldYield());
            if (finished) return;
            if (!lease.shouldYield()) {
              long millis = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
              pause = Math.clamp(2 * millis, 20, 500);
            }
          }
        }
        // No generation pinned while sleeping. A subsequent tick can start a replacement.
        Thread.sleep(pause);
      }
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
    } catch (RuntimeException | LinkageError error) {
      finished = true;
      org.integratedmodelling.common.logging.Logging.INSTANCE.warn(
          "Preview warm-up stopped (" + error.getClass().getSimpleName() + ")");
    } finally {
      synchronized (lifecycle) {
        if (finished) warmedGeneration = generation;
        previewWorker = null;
      }
    }
  }

  public SemanticCapabilitiesSnapshot capabilities() {
    try (var lease = lease()) {
      return lease.state().actor().semanticCapabilitiesSnapshot();
    } catch (IllegalStateException unavailable) {
      return SemanticCapabilitiesSnapshot.initial();
    }
  }

  /** Pin admission and ranking to one accepted actor; stale evidence never invokes its matcher. */
  public int semanticDistanceAtRevision(
      Semantics target, Semantics requested, Semantics context, long expectedKnowledgeRevision) {
    if (expectedKnowledgeRevision < 0) return -50;
    try (var lease = lease()) {
      if (lease.generation() != expectedKnowledgeRevision) return -50;
      synchronized (lease.state()) {
        var actor = lease.state().actor();
        try (var portable = portableCapabilities(actor, lease.generation())) {
          return actor.semanticDistance(target, requested, context);
        }
      }
    } catch (IllegalStateException unavailable) {
      return -50;
    }
  }

  /** Observer hierarchy comparison belongs to the same generation as its metric score. */
  public int assertedDistanceAtRevision(Concept from, Concept to, long expectedKnowledgeRevision) {
    if (expectedKnowledgeRevision < 0) return -1;
    try (var lease = lease()) {
      if (lease.generation() != expectedKnowledgeRevision) return -1;
      synchronized (lease.state()) {
        var actor = lease.state().actor();
        try (var portable = portableCapabilities(actor, lease.generation())) {
          return actor.assertedDistance(from, to);
        }
      }
    } catch (IllegalStateException unavailable) {
      return -1;
    }
  }

  public org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse
      validate(
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest
              request,
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse
              response) {
    return validate(request, response, null);
  }

  public org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse
      validate(
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest
              request,
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse
              response,
          Scope requestingScope) {
    var candidate = coordinator.status();
    if (validationBlocked(candidate) && matchingCandidateSource(candidate, request))
      return unavailableValidation(request, response, candidate);
    try (var lease = lease()) {
      return validatePinned(request, response, requestingScope, lease, false);
    } catch (IllegalStateException unavailable) {
      if (DocumentValidationTrace.enabled())
        DocumentValidationTrace.exception(request, response.getKnowledgeRevision(), unavailable);
      return unavailableValidation(request, response);
    }
  }

  private org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse
      validatePinned(
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest
              request,
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse
              response,
          Scope requestingScope,
          CandidatePublicationCoordinator<Worldview, SemanticEnvironment>.Lease lease,
          boolean retained) {
    long started = System.nanoTime();
    response.setKnowledgeRevision(lease.generation());
    response.setSemanticSessionId(semanticSessionId);
    response.setSemanticContentFingerprint(lease.state().semanticContentFingerprint());
    if (request.getKnowledgeRevision() >= 0
        && request.getKnowledgeRevision() != lease.generation()) {
      response.setStatus(
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse
              .Status.STALE_KNOWLEDGE);
      response.setReason("The accepted semantic generation changed");
      return response;
    }
    if (request.document() instanceof org.integratedmodelling.klab.api.lang.kim.KimOntology
        && !Objects.equals(
            response.getSourceHash(),
            lease.sourceHashes().get(SemanticEnvironmentFactory.sourceKey(request.document())))) {
      if (!retained) return unavailableValidation(request, response);
      response.setStatus(
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse
              .Status.UNAVAILABLE);
      response.setSemanticContentFingerprint(null);
      response.setReason("The saved document is not part of the retained semantic cycle");
      return response;
    }
    long preparedAt = System.nanoTime();
    synchronized (lease.state()) {
      long enteredAt = System.nanoTime();
      var actor = lease.state().actor();
      long refinements = actor.semanticRefinementGeneration();
      String proofKey = null;
      var outcome = DocumentValidationProfile.Outcome.FAILED;
      try (var portable = portableCapabilities(actor, lease.generation())) {
        var acceptedOntology = lease.state().acceptedOntologyValidation(request, refinements);
        if (acceptedOntology != null) {
          copyValidation(acceptedOntology, response);
          // Rebuild any portable witness against this request's authority scope.
          response.setSemanticWitness(validationWitness(actor, lease, response, requestingScope));
          response.setStatus(org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse.Status.COMPLETE);
          acceptedOntologyHits.increment();
          outcome = DocumentValidationProfile.Outcome.ACCEPTED_ONTOLOGY;
          return response;
        }
        var proofCache = lease.state().sourceValidationProofs();
        proofKey = SourceValidationProofCache.key(request);
        if (proofKey != null && request.isExecutableModels()) proofKey += ":" + refinements;
        var identity = requestingScope == null ? null : requestingScope.getIdentity();
        var durableKey = !request.isExecutableModels() && proofKey != null && validationRecords != null
            && identity != null ? SourceValidationRecords.key(deploymentServiceId, response.getSemanticContentFingerprint(),
                SourceValidationRecords.principal(identity), proofKey) : null;
        if (proofKey != null) {
          var cached = proofCache.get(proofKey, terms -> request.isExecutableModels()
              ? executionDependencyProof(actor, lease, terms, requestingScope)
              : sourceDependencyProof(actor, lease, terms, requestingScope));
          if (cached != null && (!request.isExecutableModels()
              || actor.semanticRefinementGeneration() == refinements)) {
            if (request.isExecutableModels()) executableProofHits.increment();
            else sourceProofHits.increment();
            var saved = cached.response();
            copyValidation(saved, response);
            // A complete STATIC proof must never upgrade an incomplete execution footprint.
            response.setSemanticWitness(request.isExecutableModels() ? cached.proof() : saved.getSemanticWitness());
            response.setStatus(org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse.Status.COMPLETE);
            if (durableKey != null) validationRecords.retainForCaller(durableKey, response, cached.proof());
            outcome = DocumentValidationProfile.Outcome.NAMESPACE_PROOF;
            return response;
          }
          if (durableKey != null) {
            var record = validationRecords.read(durableKey, response.getSourceHash(),
                terms -> sourceDependencyProof(actor, lease, terms, requestingScope));
            if (record != null) {
              copyValidation(record.response(), response);
              // Return current request/actor identity and a newly computed executable witness.
              // The stored static proof does not authorize executable models or their contexts.
              response.setSemanticWitness(validationWitness(actor, lease, response, requestingScope));
              response.setStatus(org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse.Status.COMPLETE);
              proofCache.put(proofKey, response, record.proof());
              durableSourceHits.increment();
              outcome = DocumentValidationProfile.Outcome.DURABLE_SOURCE_PROOF;
              return response;
            }
          }
          if (!request.isExecutableModels()) sourceProofMisses.increment();
        }
        if (request.isExecutableModels()) executableValidations.increment();
        var validator =
            new DocumentSemanticValidator(
                actor,
                request.isExecutableModels(),
                request.isClassifierPreparableDependencies(),
                request.getExecutionContext(),
                request.getPreparableMemberQualityDependencies());
        DocumentSemanticValidator.populate(validator, response, validator.validate(request.document()));
        response.setSemanticWitness(validationWitness(actor, lease, response, requestingScope));
        response.setStatus(
            org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse
                .Status.COMPLETE);
        if (proofKey != null && response.valid() && response.isSourceSemanticsComplete()
            && (!request.isExecutableModels() || actor.semanticRefinementGeneration() == refinements)) {
          var proof = request.isExecutableModels() ? response.getSemanticWitness()
              : sourceDependencyProof(actor, lease, validator.getSemanticObligations(), requestingScope);
          proofCache.put(proofKey, response, proof);
          if (durableKey != null) validationRecords.write(durableKey, response, proof);
        }
        long completedAt = System.nanoTime();
        logSlowSemantic("documentValidation", started, preparedAt, enteredAt, enteredAt,
            completedAt, completedAt);
        outcome = DocumentValidationProfile.Outcome.FULL_VALIDATION;
        return response;
      } finally {
        if (Boolean.getBoolean(DocumentValidationProfile.PROPERTY)) {
          DocumentValidationProfile.record(
              request, response, requestingScope, retained, refinements,
              actor.semanticRefinementGeneration(), proofKey, outcome,
              System.nanoTime() - started, enteredAt - preparedAt);
        }
      }
    }
  }

  private static void copyValidation(
      org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse saved,
      org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse response) {
    response.getNotifications().addAll(saved.getNotifications());
    response.getPendingClassifierDependencies().addAll(saved.getPendingClassifierDependencies());
    response.getConditionalModelContexts().addAll(saved.getConditionalModelContexts());
    response.getPendingModelContexts().addAll(saved.getPendingModelContexts());
    response.getPendingMemberQualityDependencies().addAll(saved.getPendingMemberQualityDependencies());
    response.setSemanticObligations(saved.getSemanticObligations());
    response.setSemanticObligationsComplete(saved.isSemanticObligationsComplete());
    response.setSourceSemanticsComplete(saved.isSourceSemanticsComplete());
  }

  private org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness
      validationWitness(
          ReasonerService actor, CandidatePublicationCoordinator<Worldview, SemanticEnvironment>.Lease lease,
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse response,
          Scope scope) {
    if (response.isSemanticObligationsComplete()) {
      return executionDependencyProof(actor, lease, response.getSemanticObligations(), scope);
    }
    var request = new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyRequest(
        deploymentServiceId, lease.generation(), lease.state().semanticContentFingerprint(), response.getSemanticObligations());
    return org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness.unknown(
        request, "Source contains unaccounted or invalid semantic expressions");
  }

  private org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness
      executionDependencyProof(
          ReasonerService actor, CandidatePublicationCoordinator<Worldview, SemanticEnvironment>.Lease lease,
          List<String> terms, Scope scope) {
    var request = new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyRequest(
        deploymentServiceId, lease.generation(), lease.state().semanticContentFingerprint(), terms);
    try { return actor.semanticDependencies(request, scope); }
    catch (SecurityException denied) {
      return org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness.unknown(
          request, "Authority dependency access is not authorized for this validation scope");
    }
  }

  private org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness sourceDependencyProof(
      ReasonerService actor, CandidatePublicationCoordinator<Worldview, SemanticEnvironment>.Lease lease,
      List<String> terms, Scope scope) {
    var request = new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyRequest(
        deploymentServiceId, lease.generation(), lease.state().semanticContentFingerprint(), terms);
    // A complete static visitor can observe no semantic terms (e.g. a namespace header only).
    // Its source result has no external dependencies to recheck. Execution uses its own proof.
    if (terms.isEmpty() && deploymentServiceId != null
        && org.integratedmodelling.klab.api.knowledge.SemanticContentFingerprint.scoped(request.expectedBaseFingerprint()))
      return new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness(
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness.VERSION,
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness.Status.COMPLETE,
          deploymentServiceId, lease.generation(), request.expectedBaseFingerprint(), request.inputHash(), List.of(), null);
    try { return actor.sourceValidationDependencies(request, scope); }
    catch (SecurityException denied) {
      return org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness.unknown(
          request, "Source dependency access is not authorized for this validation scope");
    }
  }

  /** No actor lease or Resources access: this path is safe during failed startup. */
  public org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse
      diagnostics(
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest request,
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse response) {
    return unavailableValidation(request, response, coordinator.status());
  }

  /** Stable, client-readable explanation; polling does not initiate validation. */
  public static boolean validationBlocked(CandidatePublicationCoordinator.Status status) {
    return status.beanStatus() == CandidatePublicationCoordinator.BeanStatus.INVALID
        || switch (status.logicalStatus()) {
          case INVALID, UNRESOLVED, FAILED -> true;
          default -> false;
        };
  }

  public static String validationReason(CandidatePublicationCoordinator.Status status) {
    String reason;
    if (status.beanStatus() == CandidatePublicationCoordinator.BeanStatus.INVALID) {
      reason = "Worldview ingestion blocked by preflight errors";
    } else {
      reason =
          switch (status.logicalStatus()) {
            case VALID -> "Worldview semantic validation completed";
            case PENDING -> "Whole-worldview semantic validation is in progress";
            case NOT_RUN -> "Waiting for worldview ingestion";
            default ->
                "Worldview semantic validation "
                    + status.logicalStatus().name().toLowerCase(Locale.ROOT);
          };
    }
    if (!status.diagnostics().isEmpty()) reason += ": " + String.join("; ", status.diagnostics());
    if (status.acceptedGeneration() > 0
        && status.logicalStatus() != CandidatePublicationCoordinator.LogicalStatus.VALID)
      reason += "; the prior accepted semantic generation remains available";
    return reason;
  }

  private org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse
      unavailableValidation(
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest
              request,
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse
              response) {
    return unavailableValidation(request, response, coordinator.status());
  }

  private static boolean matchingCandidateSource(CandidatePublicationCoordinator.Status status,
      org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest request) {
    var hash = org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest
        .sourceHash(request.document().getSourceCode());
    return hash != null && hash.equals(status.candidateSources().get(
        SemanticEnvironmentFactory.sourceKey(request.document())));
  }

  static org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse
      unavailableValidation(
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest request,
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse response,
          CandidatePublicationCoordinator.Status status) {
    response.setKnowledgeRevision(status.acceptedGeneration());
    response.setSemanticContentFingerprint(null);
    response.setSemanticSessionId(null);
    response.setStatus(
        validationBlocked(status)
            ? org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse
                .Status.FAILED
            : org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse
                .Status.UNAVAILABLE);
    response.setReason(
        status.logicalStatus() == CandidatePublicationCoordinator.LogicalStatus.VALID
            ? "The saved document is not part of the accepted semantic generation; waiting for worldview synchronization"
            : validationReason(status));
    if (matchingCandidateSource(status, request))
      status.sourceDiagnostics().stream()
          .filter(diagnostic -> diagnostic.belongsTo(request.document()))
          .map(CandidateDiagnostic::notification)
          .forEach(response.getNotifications()::add);
    if (response.getNotifications().isEmpty())
      response.addDocumentDiagnostic(
          request,
          validationBlocked(status)
              ? org.integratedmodelling.klab.api.services.runtime.Notification.Level.Error
              : org.integratedmodelling.klab.api.services.runtime.Notification.Level.Warning);
    response.deduplicateNotifications();
    return response;
  }

  /** Catalog names use the accepted actor's authorized, synchronized binding directory.
   * They need neither an observer nor the OWL monitor held by document validation.
   * Searches that may resolve an identity retain the complete semantic dispatch path. */
  public AuthoritySearchResponse searchAuthority(AuthoritySearchRequest request, Scope scope) {
    if (!AuthorityBindings.catalogDiscovery(request))
      return invoke("searchAuthority", new Class<?>[] {AuthoritySearchRequest.class, Scope.class},
          new Object[] {request, scope});
    try (var lease = lease()) {
      var answer = lease.state().actor().searchAuthority(request, scope);
      requireOpen();
      if (coordinator.status().acceptedGeneration() != lease.generation())
        throw new IllegalStateException(
            "Accepted semantic generation changed during authority discovery; replan the request");
      return (AuthoritySearchResponse) copy(answer);
    }
  }

  public <T> T invoke(String name, Class<?>[] signature, Object[] supplied) {
    long started = org.integratedmodelling.common.diagnostics.SemanticOperationTrace.enabled(name)
        ? System.nanoTime() : 0;
    try (var lease = lease();
        var profile = SemanticExecutionProfile.start(name, semanticSessionId, lease.generation(), null, started)) {
      // Retain the generation, but not its monitor, while Runtime materialization calls back.
      // Matching source records needs the caller's authority rights and no observer materialization.
      var prepared = name.equals("matchAuthorityIdentities") ? supplied
          : Arrays.stream(supplied).map(AcceptedSemanticRuntime::prepareScopes).toArray();
      if (profile != null) profile.preparedAt = System.nanoTime();
      requireOpen();
      if (coordinator.status().acceptedGeneration() != lease.generation())
        throw new IllegalStateException(
            "Accepted semantic generation changed during observer preparation; replan the request");
      var environment = lease.state();
      synchronized (environment) {
        if (profile != null) profile.enteredAt = System.nanoTime();
        requireOpen();
        if (coordinator.status().acceptedGeneration() != lease.generation())
          throw new IllegalStateException(
              "Accepted semantic generation changed before evaluation; replan the request");
        var actor = environment.actor();
        try (var portable = portableCapabilities(actor, lease.generation())) {
          if (factory.authorityBootstrapEnabled()) actor.enableInteractiveAuthorities();
          var arguments = new Object[supplied.length];
          for (int i = 0; i < arguments.length; i++) arguments[i] = bind(prepared[i], actor);
          var method = ReasonerService.class.getMethod(name, signature);
          if (profile != null) profile.input(
              prepared[0], (Scope) prepared[1], null, actor, System.nanoTime());
          var result = method.invoke(actor, arguments);
          if (profile != null) profile.computed(result, actor, System.nanoTime());
          requireOpen();
          if (coordinator.status().acceptedGeneration() != lease.generation())
            throw new IllegalStateException(
                "Accepted semantic generation changed during evaluation; replan the request");
          // Only match exposes an output binding map; other maps remain caller-owned inputs.
          for (int i = 0; i < arguments.length; i++)
            if (name.equals("match")
                && supplied[i] instanceof Map original
                && arguments[i] instanceof Map mapped
                && !original.equals(mapped)) {
              original.clear();
              original.putAll((Map) copy(mapped));
            }
          var detached = (T) copy(result);
          if (profile != null) profile.completed(System.nanoTime());
          return detached;
        }
      }
    } catch (InvocationTargetException failure) {
      if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
      if (failure.getCause() instanceof Error error) throw error;
      throw new IllegalStateException(failure.getCause());
    } catch (ReflectiveOperationException failure) {
      throw new IllegalStateException("Semantic routing signature mismatch: " + name, failure);
    }
  }

  public org.integratedmodelling.klab.api.services.reasoner.objects.SemanticSearchResponse search(
      org.integratedmodelling.klab.api.services.reasoner.objects.SemanticSearchRequest request,
      Scope originalScope) {
    requireOpen();
    if (originalScope == null)
      throw new SecurityException("Semantic search requires an authorized scope");
    Object owner =
        originalScope instanceof org.integratedmodelling.klab.api.scope.UserScope user
            ? user.getUser().getUsername()
            : originalScope;
    var existing = request.getSearchId() == 0 ? null : searches.getIfPresent(request.getSearchId());
    if (existing != null && !Objects.equals(owner, existing.owner()))
      throw new SecurityException("Semantic search belongs to another user");
    if (request.getSearchId() != 0 && existing == null) {
      var expired =
          new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticSearchResponse(
              0, request.getRequestId());
      expired.getErrors().add("This search has expired. Start a new expression.");
      return expired;
    }
    var persistent = existing == null ? lease(true) : existing.lease();
    boolean retained = existing != null;
    try (var operation = persistent.retain()) {
      var preparedScope = existing == null ? (Scope) prepareScopes(originalScope) : null;
      if (closed) return closedSearch(request);
      if (existing == null && coordinator.status().acceptedGeneration() != operation.generation())
        throw new IllegalStateException(
            "Accepted semantic generation changed during observer preparation; restart the search");
      synchronized (operation.state()) {
        if (closed) return closedSearch(request);
        if (existing == null && coordinator.status().acceptedGeneration() != operation.generation())
          throw new IllegalStateException(
              "Accepted semantic generation changed before search evaluation; restart the search");
        var actor = operation.state().actor();
        try (var portable = portableCapabilities(actor, operation.generation())) {
          if (factory.authorityBootstrapEnabled()) actor.enableInteractiveAuthorities();
          var scoped = existing == null ? scope(preparedScope, actor) : existing.scope();
          var ownedRequest =
              JacksonConfiguration.newObjectMapper()
                  .convertValue(
                      request,
                      org.integratedmodelling.klab.api.services.reasoner.objects
                          .SemanticSearchRequest.class);
          ownedRequest.setSearchId(existing == null ? 0 : existing.actorId());
          var response =
              (org.integratedmodelling.klab.api.services.reasoner.objects.SemanticSearchResponse)
                  copy(actor.semanticSearch(ownedRequest, scoped));
          if (closed) return closedSearch(request);
          if (existing == null
              && coordinator.status().acceptedGeneration() != operation.generation())
            throw new IllegalStateException(
                "Accepted semantic generation changed during search evaluation; restart the search");
          if (request.isCancelSearch() || response.getSearchId() == 0) {
            if (existing != null) searches.invalidate(request.getSearchId());
            response.setSearchId(0);
            return response;
          }
          synchronized (lifecycle) {
            if (closed) return closedSearch(request);
            int externalId = request.getSearchId();
            if (existing == null) {
              var session = new SearchLease(owner, response.getSearchId(), persistent, scoped);
              do {
                externalId =
                    searchIds.updateAndGet(
                        previous -> previous == Integer.MAX_VALUE ? 1 : previous + 1);
              } while (searches.asMap().putIfAbsent(externalId, session) != null);
              retained = true;
            }
            response.setSearchId(externalId);
            return response;
          }
        }
      }
    } finally {
      if (!retained) persistent.close();
    }
  }

  /** An admitted search closed while waiting returns its established terminal form, no results. */
  private org.integratedmodelling.klab.api.services.reasoner.objects.SemanticSearchResponse
      closedSearch(
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticSearchRequest
              request) {
    var response =
        new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticSearchResponse(
            0, request.getRequestId());
    response.getErrors().add("Semantic runtime is closed");
    return response;
  }

  public Scope scope(Scope original, ReasonerService actor) {
    var interfaces = new LinkedHashSet<Class<?>>();
    for (Class<?> type = original.getClass(); type != null; type = type.getSuperclass())
      for (var implemented : type.getInterfaces())
        if (Scope.class.isAssignableFrom(implemented)) interfaces.add(implemented);
    interfaces.add(Scope.class);
    return (Scope)
        Proxy.newProxyInstance(
            Scope.class.getClassLoader(),
            interfaces.toArray(Class<?>[]::new),
            (proxy, method, arguments) -> {
              if (method.getName().equals("getService")
                  && arguments != null
                  && arguments.length >= 1) {
                if (arguments[0] == Reasoner.class
                    || arguments[0]
                        == org.integratedmodelling.klab.api.services.KlabService.Type.REASONER)
                  return actor;
                if (arguments[0] == ResourcesService.class
                    || arguments[0]
                        == org.integratedmodelling.klab.api.services.KlabService.Type.RESOURCES)
                  return actor.serviceScope().getService(ResourcesService.class);
              }
              if (method.getName().equals("getServices")
                  && arguments != null
                  && arguments.length >= 1) {
                if (arguments[0] == Reasoner.class) return List.of(actor);
                if (arguments[0] == ResourcesService.class)
                  return List.of(actor.serviceScope().getService(ResourcesService.class));
              }
              if (method.getName().equals("findService")
                  && arguments != null
                  && arguments.length >= 2
                  && (arguments[0] == Reasoner.class || arguments[0] == ResourcesService.class)) {
                var service =
                    arguments[0] == Reasoner.class
                        ? actor
                        : actor.serviceScope().getService(ResourcesService.class);
                return ((java.util.function.Predicate) arguments[1]).test(service)
                    ? Optional.of(service)
                    : Optional.empty();
              }
              try {
                var result = method.invoke(original, arguments);
                if (method.getName().equals("getObserver")
                    && result instanceof Observation observer) {
                  var meaning =
                      actor.resolveConcept(observer.getObservable().getSemantics().getUrn());
                  if (meaning == null
                      || !meaning.is(SemanticType.AGENT)
                      || meaning.is(SemanticType.NOTHING))
                    throw new IllegalStateException(
                        "Selected observer is not an Agent in the leased semantic generation");
                }
                if (result instanceof Scope nested)
                  return nested == original ? proxy : scope(nested, actor);
                if (result instanceof Reasoner) return actor;
                if (result instanceof ResourcesService)
                  return actor.serviceScope().getService(ResourcesService.class);
                return bind(result, actor);
              } catch (InvocationTargetException failure) {
                throw failure.getCause();
              }
            });
  }

  /**
   * Request-local observer preparation. No Runtime/graph callback may happen under the semantic
   * monitor.
   */
  static Object prepareScopes(Object value) {
    if (value instanceof ContextScope context) return ObserverScope.prepare(context);
    if (value instanceof Map<?, ?> map) {
      var prepared = new LinkedHashMap<>();
      map.forEach((key, item) -> prepared.put(prepareScopes(key), prepareScopes(item)));
      return prepared;
    }
    if (value instanceof Collection<?> values) {
      Collection<Object> prepared =
          value instanceof Set ? new LinkedHashSet<>() : new ArrayList<>();
      values.forEach(item -> prepared.add(prepareScopes(item)));
      return prepared;
    }
    if (value != null
        && value.getClass().isArray()
        && !value.getClass().getComponentType().isPrimitive()) {
      var prepared = Array.newInstance(value.getClass().getComponentType(), Array.getLength(value));
      for (int i = 0; i < Array.getLength(value); i++)
        Array.set(prepared, i, prepareScopes(Array.get(value, i)));
      return prepared;
    }
    return value;
  }

  /** Keeps root and request selections distinct, and shares only immutable per-call snapshots. */
  private static final class ObserverScope implements InvocationHandler {
    private final ContextScope original;
    private final Observation observer;
    private final IdentityHashMap<ContextScope, Observation> prepared;

    private ObserverScope(
        ContextScope original,
        Observation observer,
        IdentityHashMap<ContextScope, Observation> prepared) {
      this.original = original;
      this.observer = observer;
      this.prepared = prepared;
    }

    static ContextScope prepare(ContextScope original) {
      if (Proxy.isProxyClass(original.getClass())
          && Proxy.getInvocationHandler(original) instanceof ObserverScope) return original;
      var prepared = new IdentityHashMap<ContextScope, Observation>();
      capture(original, prepared);
      return wrap(original, prepared.get(original), prepared);
    }

    private static void capture(
        ContextScope scope, IdentityHashMap<ContextScope, Observation> prepared) {
      if (scope == null || prepared.containsKey(scope)) return;
      prepared.put(scope, null); // identity recursion guard, including roots that return themselves
      prepared.put(scope, snapshot(scope.getObserver()));
      capture(scope.getRootContextScope(), prepared);
      if (scope.getParentScope() instanceof ContextScope parent) capture(parent, prepared);
    }

    private static Observation snapshot(Observation observer) {
      if (observer != null
          && (observer.getId() <= 0
              || observer.getObservable() == null
              || observer.getObservable().getSemantics() == null
              || !observer.getObservable().getSemantics().is(SemanticType.AGENT)))
        throw new IllegalArgumentException(
            "Semantic evaluation requires a persisted Agent observer");
      return observer == null ? null : (Observation) copy(Observation.forTransport(observer));
    }

    private static ContextScope wrap(
        ContextScope scope,
        Observation observer,
        IdentityHashMap<ContextScope, Observation> prepared) {
      var interfaces = new LinkedHashSet<Class<?>>();
      interfaces.add(ContextScope.class);
      for (Class<?> type = scope.getClass(); type != null; type = type.getSuperclass())
        for (var implemented : type.getInterfaces())
          if (Scope.class.isAssignableFrom(implemented)) interfaces.add(implemented);
      return (ContextScope)
          Proxy.newProxyInstance(
              Scope.class.getClassLoader(),
              interfaces.toArray(Class<?>[]::new),
              new ObserverScope(scope, observer, prepared));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] arguments) throws Throwable {
      if (method.getName().equals("getObserver")) return snapshot(observer);
      Observation selection = observer;
      if (method.getName().equals("withObserver")) selection = snapshot((Observation) arguments[0]);
      if (method.getName().equals("withResolutionConstraints")
          && arguments != null
          && arguments.length == 1
          && arguments[0] instanceof ResolutionConstraint[] constraints) {
        var retained = new ArrayList<ResolutionConstraint>();
        // Match the production scope's named-selection precedence over inherited numeric defaults.
        var namedSelections =
            Arrays.stream(constraints)
                .filter(Objects::nonNull)
                .filter(
                    constraint ->
                        constraint.getType() == ResolutionConstraint.Type.ObserverUrn
                            && !constraint.empty())
                .flatMap(constraint -> constraint.payload(String.class).stream())
                .distinct()
                .toList();
        if (namedSelections.size() > 1 || namedSelections.stream().anyMatch(String::isBlank))
          throw new IllegalArgumentException("A submission must select one nonblank observer URN");
        for (var constraint : constraints) {
          if (constraint == null || constraint.empty()) {
            retained.add(constraint);
            continue;
          }
          boolean numeric = constraint.getType() == ResolutionConstraint.Type.Observer;
          boolean named = constraint.getType() == ResolutionConstraint.Type.ObserverUrn;
          if (!numeric && !named) {
            retained.add(constraint);
            continue;
          }
          if (numeric && !namedSelections.isEmpty()) continue;
          boolean matches =
              observer != null
                  && (numeric
                      ? constraint.payload(Long.class).stream()
                          .allMatch(id -> id == observer.getId())
                      : constraint.payload(String.class).stream()
                          .allMatch(urn -> Objects.equals(urn, observer.getUrn())));
          if (!matches)
            throw new IllegalArgumentException(
                "Select the observer before entering semantic evaluation; a leased scope cannot resolve another observer");
          // An identical selection is already hydrated. Delegating it would perform another KG
          // lookup.
        }
        arguments = new Object[] {retained.toArray(ResolutionConstraint[]::new)};
      }
      final Object result;
      try {
        result = method.invoke(original, arguments);
      } catch (InvocationTargetException failure) {
        throw failure.getCause();
      }
      if (result instanceof ContextScope nested) {
        if (nested == original && selection == observer) return proxy;
        if (prepared.containsKey(nested)) return wrap(nested, prepared.get(nested), prepared);
        boolean derived =
            method.getName().startsWith("with")
                || method.getName().equals("within")
                || method.getName().equals("between");
        if (!derived)
          throw new IllegalStateException(
              "Context selection was not prepared before semantic evaluation");
        return wrap(nested, selection, prepared);
      }
      return result;
    }
  }

  private Object bind(Object value, ReasonerService actor) {
    if (value == null) return null;
    if (value instanceof Reasoner) return actor;
    if (value instanceof ResourcesService)
      return actor.serviceScope().getService(ResourcesService.class);
    if (value instanceof Scope scoped) return scope(scoped, actor);
    if (value instanceof org.integratedmodelling.klab.api.lang.kim.KimConcept)
      return SEMANTIC_COPY_MAPPER
          .convertValue(value, org.integratedmodelling.klab.api.lang.kim.KimConcept.class);
    if (value instanceof org.integratedmodelling.klab.api.lang.kim.KimObservable)
      return SEMANTIC_COPY_MAPPER
          .convertValue(value, org.integratedmodelling.klab.api.lang.kim.KimObservable.class);
    if (value
        instanceof org.integratedmodelling.klab.api.knowledge.observation.Observation observation) {
      return Proxy.newProxyInstance(
          org.integratedmodelling.klab.api.knowledge.observation.Observation.class.getClassLoader(),
          new Class<?>[] {org.integratedmodelling.klab.api.knowledge.observation.Observation.class},
          (proxy, method, arguments) -> {
            try {
              var result = method.invoke(observation, arguments);
              return bind(result, actor);
            } catch (InvocationTargetException failure) {
              throw failure.getCause();
            }
          });
    }
    if (value instanceof Concept concept) {
      var urn = concept.getUrn();
      if (urn == null || urn.isBlank()) throw new InvalidConceptException(null);
      Concept owned;
      try {
        owned = actor.resolveConcept(urn);
      } catch (KlabValidationException invalid) {
        throw new InvalidConceptException(invalid);
      }
      // Bottom is a lawful semantic value; unresolved named identities must still be rejected.
      boolean canonicalBottom =
          "owl:Nothing".equals(urn)
              && owned != null
              && "owl:Nothing".equals(owned.getUrn());
      if (owned == null || (owned.is(SemanticType.NOTHING) && !canonicalBottom))
        throw new InvalidConceptException(null);
      return owned;
    }
    if (value instanceof Observable observable) {
      var owned = SEMANTIC_COPY_MAPPER.convertValue(observable, Observable.class);
      ((ObservableImpl) owned).setSemantics((Concept) bind(observable.getSemantics(), actor));
      return owned;
    }
    if (value instanceof Reasoner.AttributionInput input) {
      // Re-resolve every supplied semantic value on the retained actor, as for scalar builds.
      return new Reasoner.AttributionInput(
          (Observable) bind(input.before(), actor),
          (List<Concept>) bind(input.families(), actor),
          (Concept) bind(input.family(), actor),
          (Concept) bind(input.predicate(), actor));
    }
    if (value instanceof ObservableBuildStrategy strategy) {
      var owned =
          SEMANTIC_COPY_MAPPER
              .convertValue(strategy, ObservableBuildStrategy.class);
      owned.setBaseConcept((Concept) bind(strategy.getBaseConcept(), actor));
      owned.setBaseObservable((Observable) bind(strategy.getBaseObservable(), actor));
      for (int i = 0; i < owned.getOperations().size(); i++) {
        var operation = owned.getOperations().get(i);
        var source = strategy.getOperations().get(i);
        operation.setConcepts((List<Concept>) bind(source.getConcepts(), actor));
        operation.setPod(bind(source.getPod(), actor));
        operation.setValueOperation(
            (org.integratedmodelling.klab.api.collections.Pair)
                bind(source.getValueOperation(), actor));
      }
      return owned;
    }
    if (value instanceof org.integratedmodelling.klab.api.collections.Pair<?, ?> pair)
      return org.integratedmodelling.klab.api.collections.Pair.of(
          bind(pair.getFirst(), actor), bind(pair.getSecond(), actor));
    if (value instanceof Optional<?> optional) return optional.map(item -> bind(item, actor));
    // Annotations implement Map, but observation getters and Jackson transport require Annotation.
    // Copy through the configured polymorphic reader before binding semantic parameter values.
    if (value instanceof org.integratedmodelling.klab.api.lang.Annotation annotation) {
      var result = SEMANTIC_COPY_MAPPER
          .convertValue(annotation, org.integratedmodelling.klab.api.lang.Annotation.class);
      annotation.forEach((key, item) -> result.put(key, bind(item, actor)));
      return result;
    }
    // Observation getters declare Metadata, not Map: retain its contract when binding a proxy.
    if (value instanceof org.integratedmodelling.klab.api.data.Metadata metadata) {
      var result = org.integratedmodelling.klab.api.data.Metadata.create();
      metadata.forEach((key, item) -> result.put(key, bind(item, actor)));
      return result;
    }
    if (value instanceof Map<?, ?> map) {
      var result = new LinkedHashMap<>();
      map.forEach((k, v) -> result.put(bind(k, actor), bind(v, actor)));
      return result;
    }
    if (value instanceof Collection<?> collection) {
      Collection<Object> result = value instanceof Set ? new LinkedHashSet<>() : new ArrayList<>();
      collection.forEach(item -> result.add(bind(item, actor)));
      return result;
    }
    if (value.getClass().isArray() && !value.getClass().getComponentType().isPrimitive()) {
      var result = Array.newInstance(value.getClass().getComponentType(), Array.getLength(value));
      for (int i = 0; i < Array.getLength(value); i++)
        Array.set(result, i, bind(Array.get(value, i), actor));
      return result;
    }
    return value;
  }

  public static Object copy(Object value) {
    if (value == null
        || value instanceof String
        || value instanceof Number
        || value instanceof Boolean
        || value instanceof Enum<?>) return value;
    if (value instanceof org.integratedmodelling.klab.api.knowledge.observation.Observation)
      return SEMANTIC_COPY_MAPPER
          .convertValue(
              value, org.integratedmodelling.klab.api.knowledge.observation.Observation.class);
    if (value instanceof Concept)
      return SEMANTIC_COPY_MAPPER.convertValue(value, Concept.class);
    if (value instanceof Observable)
      return SEMANTIC_COPY_MAPPER.convertValue(value, Observable.class);
    if (value instanceof Map<?, ?> map) {
      var result = new LinkedHashMap<>();
      map.forEach((k, v) -> result.put(copy(k), copy(v)));
      return result;
    }
    if (value instanceof Collection<?> collection) {
      Collection<Object> result = value instanceof Set ? new LinkedHashSet<>() : new ArrayList<>();
      collection.forEach(item -> result.add(copy(item)));
      return result;
    }
    if (value instanceof org.integratedmodelling.klab.api.collections.Pair<?, ?> pair)
      return org.integratedmodelling.klab.api.collections.Pair.of(
          copy(pair.getFirst()), copy(pair.getSecond()));
    return GENERIC_COPY_MAPPER.convertValue(value, value.getClass());
  }

  @Override
  public void close() {
    final List<CycleLease> cycles;
    synchronized (lifecycle) {
      if (closed) return;
      closed = true;
      searches.invalidateAll();
      searches.cleanUp();
      cycles = List.copyOf(cyclesById.values());
      cyclesById.clear();
      cyclesByOwner.clear();
      unavailableCycles.clear();
      releasedCycles.clear();
    }
    cycles.forEach(cycle -> cycle.lease().close());
    coordinator.close();
    factory.invalidateBootstrap();
  }
}
