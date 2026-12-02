package org.integratedmodelling.klab.services.runtime.digitaltwin;

import static org.integratedmodelling.klab.services.runtime.neo4j.ObservationBindingStore.State.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.integratedmodelling.klab.components.ComponentRegistry;
import static org.integratedmodelling.klab.services.runtime.neo4j.ObservationBindingStore.CONTEXT;
import org.integratedmodelling.common.runtime.actors.AgentImpl;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.actors.Agent;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.knowledge.DefaultObserver;
import org.integratedmodelling.klab.api.knowledge.ObservationBehavior;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.runtime.kactors.ObservationExecution;
import org.integratedmodelling.klab.runtime.kactors.RuntimeAgentBase;
import org.integratedmodelling.klab.runtime.kactors.compiler.AgentCompiler;
import org.integratedmodelling.klab.runtime.kactors.compiler.runtime.AgentRegistry;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j;
import org.integratedmodelling.klab.services.runtime.neo4j.ObservationBindingStore;
import org.integratedmodelling.klab.services.runtime.neo4j.ObservationBindingStore.Binding;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;

/** Process-local incarnations of the durable bindings owned by one hosted twin. */
public final class ObservationBehaviors {
  private final KnowledgeGraphNeo4j graph;
  private final ObservationBindingStore store;
  private final ComponentRegistry components;
  private final ReentrantReadWriteLock lifecycle = new ReentrantReadWriteLock(true);
  private final Map<Long, Live> live = new ConcurrentHashMap<>();
  private final Map<Long, Binding> waiting = new ConcurrentHashMap<>();
  private volatile boolean closed;
  private boolean loaded;

  ObservationBehaviors(KnowledgeGraphNeo4j graph, ComponentRegistry components) {
    this.graph = graph;
    this.store = graph.observationBindings();
    this.components = components;
  }

  private static final class Live {
    final Binding binding;
    final ObservationExecution execution;
    final java.util.concurrent.locks.ReentrantLock startup = new java.util.concurrent.locks.ReentrantLock();
    volatile Agent handle;
    volatile RuntimeAgentBase runtime;
    volatile boolean stopping;

    Live(Binding binding, ObservationExecution execution) {
      this.binding = binding;
      this.execution = execution;
    }
  }
  private record Source(KActorsBehavior behavior, String revision) {}

  private static String authority(ServiceContextScope scope) {
    var user = scope.getUser();
    if (user == null || !user.isAuthenticated() || user.isAnonymous()
        || user.getUsername() == null || user.getUsername().isBlank())
      throw new SecurityException("Observation behavior requires an authenticated principal");
    String issuer = scope.authenticatedIssuer();
    if (issuer == null || issuer.isBlank())
      throw new SecurityException("Cannot verify the original credential issuer");
    return DefaultObserver.identity(user, issuer);
  }

  /** Resolution and its dependency proof are shared by all members of this authorized root. */
  static final class Batch {
    final ServiceContextScope scope;
    final String principal;
    final AgentCompiler.Environment environment;
    final Map<String, Source> sources = new HashMap<>();

    Batch(ServiceContextScope request, ComponentRegistry components, boolean contextPeer) {
      this.principal = authority(request);
      this.scope = request.forObservationBehavior();
      this.environment = AgentCompiler.observationEnvironment(components, scope, contextPeer);
    }

    Source resolve(String urn) {
      return sources.computeIfAbsent(urn, key -> {
        var behavior = environment.resolver().resolveBehavior(key, scope);
        if (behavior == null) throw new SecurityException("Behavior unavailable to " + scope.getUser().getUsername() + ": " + key);
        if (behavior.getUrn() == null || behavior.getUrn().isBlank())
          throw new IllegalStateException("Missing canonical URN for " + key);
        var revisions = new LinkedHashMap<String, String>();
        collectRevision(behavior, revisions);
        return new Source(behavior, Utils.Json.asString(revisions));
      });
    }

    private void collectRevision(KActorsBehavior behavior, Map<String, String> revisions) {
      if (behavior.getSourceCode() == null || behavior.getSourceCode().isBlank())
        throw new IllegalStateException("Missing behavior source for " + behavior.getUrn());
      if (revisions.putIfAbsent(behavior.getUrn(), behavior.getVersion() + "/" +
          AgentRegistry.sourceFingerprint(behavior)) != null) return;
      var dependencies = new ArrayList<>(behavior.getInheritedBehaviors());
      dependencies.addAll(behavior.getImports());
      for (var dependency : dependencies) {
        String urn = dependency.getImportedBehavior();
        if (revisions.containsKey(urn) || AgentCompiler.CORE_AGENT_URN.equals(urn)
            || environment.resolver().resolveActor(urn, scope) != null) continue;
        var source = environment.resolver().resolveBehavior(urn, scope);
        if (source == null) throw new IllegalStateException("Unavailable behavior dependency " + urn);
        collectRevision(source, revisions);
      }
    }
  }

  record Prepared(Batch batch, Source source) {
    Binding intent(long id) {
      return Binding.initial(id, source.behavior().getUrn(), source.behavior().getBehaviorType().name(),
          source.revision(), batch.principal);
    }

    Binding persist(KnowledgeGraph.Transaction tx, Observation observation) {
      var binding = intent(observation.getId());
      tx.bindObservation(binding.id(), binding.urn(), binding.kind(), binding.sourceRevision(), binding.authority());
      return binding;
    }
  }

  static Prepared prepareContext(ServiceContextScope request, ComponentRegistry components, String urn) {
    var batch = new Batch(request, components, true);
    var source = batch.resolve(urn);
    requireContextKind(source.behavior());
    return new Prepared(batch, source);
  }

  private static void requireContextKind(KActorsBehavior behavior) {
    if (behavior.getBehaviorType() != KActorsBehavior.Type.BEHAVIOR && behavior.getBehaviorType() != KActorsBehavior.Type.TASK)
      throw new IllegalArgumentException("A twin can bind a behavior or task: " + behavior.getUrn());
  }

  Map<Observation, Prepared> prepare(ServiceContextScope request, Map<Observation, String> declarations) {
    if (closed) throw new IllegalStateException("Digital twin is stopping");
    var batch = new Batch(request, components, false);
    var result = new IdentityHashMap<Observation, Prepared>();
    declarations.forEach((observation, urn) -> {
      var source = batch.resolve(urn);
      ObservationBehavior.requireCompatible(source.behavior(), observation);
      result.put(observation, new Prepared(batch, source));
    });
    return result;
  }

  void launch(Binding intent, Prepared prepared, Observation observation) {
    Thread.ofVirtual().name("observation-behavior-" + intent.id()).start(() -> {
      try {
        activate(intent, prepared, observation);
      } catch (RuntimeException failure) {
        prepared.batch().scope.error(failure);
      }
    });
  }

  private void activate(Binding intent, Prepared prepared, Observation observation) {
    Live instance;
    lifecycle.readLock().lock();
    try {
      if (closed) return;
      var claim = store.transition(intent, RUNNING, null, null);
      if (claim == null) return;
      try {
        Map<String, Object> snapshot = intent.checkpoint() == null ? null
            : ObservationCheckpoint.decode(intent.checkpoint());
        instance = new Live(claim, new ObservationExecution(snapshot, claim.id() == CONTEXT));
        if (live.putIfAbsent(claim.id(), instance) != null)
          throw new IllegalStateException("Duplicate live binding");
      } catch (RuntimeException failure) {
        store.transition(claim, PAUSED, intent.checkpoint(), failure.toString());
        throw failure;
      }
    } finally {
      lifecycle.readLock().unlock();
    }

    // User initialization can submit more observations or retire this very observation.
    instance.startup.lock();
    try {
      if (instance.stopping) return;
      var request = new AgentImpl();
      request.setBehaviorUrn(intent.urn());
      var batch = prepared.batch();
      var scope = intent.id() == CONTEXT ? batch.scope : batch.scope.within(observation);
      instance.handle = instance.execution.construct(() -> AgentRegistry.INSTANCE.getOrCreateAgent(request,
          prepared.source().behavior(), scope, observation, batch.environment.validator(), batch.environment.resolver()));
      if (!instance.handle.isViable())
        throw new IllegalStateException("Cannot construct " + intent.urn() + ": " + instance.handle.getNotifications());
      instance.runtime = (RuntimeAgentBase) AgentRegistry.INSTANCE.getRuntimeAgent(instance.handle.getUrn());
      if (!instance.stopping) {
        if (!instance.handle.start())
          throw new IllegalStateException("Cannot start " + intent.urn() + ": " + instance.handle.getNotifications());
        instance.runtime.onTermination(() -> completed(instance));
      }
    } catch (RuntimeException failure) {
      if (live.remove(intent.id(), instance))
        store.transition(instance.binding, PAUSED, intent.checkpoint(), failure.toString());
      instance.stopping = true;
      prepared.batch().scope.error(failure);
    } finally {
      if (instance.stopping && instance.handle != null && instance.handle.getUrn() != null)
        instance.handle.stop();
      instance.startup.unlock();
    }
  }


  private void completed(Live instance) {
    if (live.remove(instance.binding.id(), instance)) {
      try {
        boolean failed = instance.runtime.failedExecution();
        store.transition(instance.binding, failed ? PAUSED : COMPLETED, null, failed ? "Actor execution failed" : null);
      } finally {
        instance.handle.stop();
      }
    }
  }

  Agent handle(long id, ServiceContextScope requester) {
    var instance = live.get(id);
    if (closed || instance == null || instance.stopping) return null;
    var handle = instance.handle;
    if (handle == null || !handle.isAlive()) return null;
    try {
      if (!instance.binding.authority().equals(authority(requester))) return null;
    } catch (SecurityException unavailable) {
      return null;
    }
    if (graph.getAuthorizedConfiguration(requester.getId(), requester) == null) return null;
    return handle;
  }

  synchronized void markNew() { loaded = true; }

  /** Read the binding index once per reopened twin. Subsequent callers retry only waiting bindings. */
  synchronized void connect(ServiceContextScope request, boolean contextBound) {
    if (closed) return;
    if (!loaded) {
      for (var binding : store.recoverable(contextBound)) {
        if (binding.state() == RUNNING) {
          store.transition(binding, PAUSED, null, "Runtime stopped without a clean behavior checkpoint");
        } else {
          waiting.put(binding.id(), binding);
        }
      }
      loaded = true;
    }
    if (waiting.isEmpty()) return;
    String principal = null;
    try { principal = authority(request); } catch (SecurityException unavailable) { request.warn(unavailable.getMessage()); }
    var eligible = new ArrayList<Binding>();
    for (var binding : List.copyOf(waiting.values())) {
      if (binding.authority().equals(principal)) {
        if (waiting.remove(binding.id(), binding)) eligible.add(binding);
      } else if (binding.state() != WAITING_AUTHORITY) {
        waitForAuthority(binding, "Awaiting authenticated principal " + binding.authority());
      }
    }
    if (!eligible.isEmpty()) Thread.startVirtualThread(() -> recover(request, eligible));
  }

  private void waitForAuthority(Binding binding, String reason) {
    if (binding.state() == WAITING_AUTHORITY && Objects.equals(binding.reason(), reason)) {
      waiting.putIfAbsent(binding.id(), binding);
      return;
    }
    var next = store.transition(binding, WAITING_AUTHORITY, binding.checkpoint(), reason);
    if (next != null) waiting.put(next.id(), next);
  }

  private void recover(ServiceContextScope request, List<Binding> eligible) {
    lifecycle.readLock().lock();
    try {
      if (closed) return;
      try {
        if (graph.getAuthorizedConfiguration(request.getId(), request) == null)
          throw new SecurityException("Twin access is unavailable");
        authority(request);
      } catch (RuntimeException failure) {
        request.warn("Observation behaviors are awaiting twin access for their original principal", failure);
        eligible.forEach(b -> waitForAuthority(b, failure.toString()));
        return;
      }
      var unavailable = new HashMap<String, String>();
      var batches = new HashMap<Boolean, Batch>();
      for (var binding : eligible) {
        Batch batch;
        Source source;
        try {
          if (unavailable.containsKey(binding.urn())) {
            waitForAuthority(binding, unavailable.get(binding.urn()));
            continue;
          }
          batch = batches.computeIfAbsent(binding.id() == CONTEXT, root -> new Batch(request, components, root));
          source = batch.resolve(binding.urn());
        } catch (RuntimeException failure) {
          request.warn("Observation behavior is awaiting access to " + binding.urn(), failure);
          unavailable.put(binding.urn(), failure.toString());
          waitForAuthority(binding, failure.toString());
          continue;
        }
        try {
          if (!Objects.equals(source.revision(), binding.sourceRevision())
              || !source.behavior().getBehaviorType().name().equals(binding.kind()))
            throw new IllegalStateException("Bound behavior revision changed");
          Observation observation = null;
          if (binding.id() == CONTEXT) {
            requireContextKind(source.behavior());
          } else {
            observation = graph.getAsset(binding.id(), batch.scope, Observation.class);
            if (observation == null || observation.getId() != binding.id())
              throw new IllegalStateException("Bound observation is unavailable");
            ObservationBehavior.requireCompatible(source.behavior(), observation);
          }
          launch(binding, new Prepared(batch, source), observation);
        } catch (RuntimeException failure) {
          request.warn("Paused observation behavior " + binding.urn() + " on " + binding.id(), failure);
          store.transition(binding, PAUSED, binding.checkpoint(), failure.toString());
        }
      }
    } finally {
      lifecycle.readLock().unlock();
    }
  }

  void retire(long id) {
    Live instance;
    lifecycle.writeLock().lock();
    try {
      // A claim and its live registration must both precede retirement, or both see it.
      waiting.remove(id);
      instance = live.remove(id);
      if (instance != null) instance.stopping = true;
    } finally {
      lifecycle.writeLock().unlock();
    }
    if (instance != null && instance.handle != null) instance.handle.stop();
  }


  void close(boolean preserve) {
    List<Live> instances;
    lifecycle.writeLock().lock();
    try {
      closed = true;
      instances = List.copyOf(live.values());
    } finally {
      lifecycle.writeLock().unlock();
    }
    for (var instance : instances) {
      if (!live.remove(instance.binding.id(), instance)) continue;
      boolean locked = false;
      try {
        if (preserve) {
          if (instance.startup.isHeldByCurrentThread()
              || !(locked = instance.startup.tryLock(10, java.util.concurrent.TimeUnit.SECONDS))
              || instance.runtime == null)
            throw new IllegalStateException("Observation initialization did not quiesce");
          var checkpoint = instance.execution.checkpoint(instance.runtime);
          if (checkpoint == null) {
            boolean failed = instance.runtime.failedExecution();
            store.transition(instance.binding, failed ? PAUSED : COMPLETED, null, failed ? "Actor execution failed" : null);
          } else {
            store.transition(instance.binding, SUSPENDED, ObservationCheckpoint.encode(checkpoint), null);
          }
        }
      } catch (Exception failure) {
        store.transition(instance.binding, PAUSED, null, failure.toString());
        if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
      } finally {
        instance.stopping = true;
        if (instance.handle != null && instance.handle.getUrn() != null) instance.handle.stop();
        if (locked) instance.startup.unlock();
      }
    }
  }
}
