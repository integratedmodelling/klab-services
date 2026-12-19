package org.integratedmodelling.klab.services.resources.workflow;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass;

/** Per-service invalidations. Only the fact that a target needs refreshing crosses this boundary. */
public final class WorkflowChanges {
  private record Target(String urn, KnowledgeClass type) {}

  private final HashMap<Target, Set<Subscription>> subscribers = new HashMap<>();

  public synchronized Subscription subscribe(String urn, KnowledgeClass type) {
    var target = new Target(urn, type);
    var subscription = new Subscription(target);
    subscribers.computeIfAbsent(target, ignored -> new HashSet<>()).add(subscription);
    return subscription;
  }

  synchronized void changed(String urn, KnowledgeClass type) {
    if (subscribers.isEmpty()) return;
    var listeners = subscribers.get(new Target(urn, type));
    // Coalesce bursts. A slow connection must never block a workflow mutation.
    if (listeners != null) for (var listener : listeners) listener.pending.offer(true);
  }

  public final class Subscription implements AutoCloseable {
    private final Target target;
    private final ArrayBlockingQueue<Boolean> pending = new ArrayBlockingQueue<>(1);

    private Subscription(Target target) {
      this.target = target;
    }

    public boolean awaitChange(long timeout, TimeUnit unit) throws InterruptedException {
      return pending.poll(timeout, unit) != null;
    }

    @Override
    public void close() {
      synchronized (WorkflowChanges.this) {
        var listeners = subscribers.get(target);
        if (listeners != null && listeners.remove(this) && listeners.isEmpty()) subscribers.remove(target);
      }
    }
  }
}
