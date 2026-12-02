package org.integratedmodelling.klab.runtime.kactors;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/** A single admission gate shared by the generated observation actor and its inherited delegates. */
public final class ObservationExecution {
  private static final ThreadLocal<ObservationExecution> CONSTRUCTING = new ThreadLocal<>();
  private final ReentrantReadWriteLock delivery = new ReentrantReadWriteLock(true);
  private Map<String, Object> snapshot;
  private final boolean resuming;
  final boolean contextPeer;
  private TwinCommunication communication;

  public void setCommunication(TwinCommunication communication) { this.communication = communication; }
  TwinCommunication communication() { return communication; }
  private final java.util.concurrent.atomic.AtomicInteger pendingSuppliers = new java.util.concurrent.atomic.AtomicInteger();
  private volatile boolean closing;

  public ObservationExecution(Map<String, Object> snapshot) {
    this(snapshot, false);
  }

  public ObservationExecution(Map<String, Object> snapshot, boolean contextPeer) {
    this.contextPeer = contextPeer;
    this.snapshot = snapshot;
    resuming = snapshot != null;
  }

  static ObservationExecution current() { return CONSTRUCTING.get(); }
  boolean restoring() { return resuming; }
  boolean initializing() { return snapshot == null; }

  static void restore(RuntimeAgentBase actor) {
    var execution = current();
    if (execution != null && execution.snapshot != null) {
      actor.restoreCheckpointState(execution.snapshot);
      execution.snapshot = null;
    }
  }

  public <T> T construct(Supplier<T> constructor) {
    var previous = CONSTRUCTING.get();
    CONSTRUCTING.set(this);
    try {
      return constructor.get();
    } finally {
      if (previous == null) CONSTRUCTING.remove(); else CONSTRUCTING.set(previous);
    }
  }

  <T> T deliver(Supplier<T> action) {
    delivery.readLock().lock();
    try {
      if (closing) throw new IllegalStateException("Observation behavior is stopping");
      return action.get();
    } finally {
      delivery.readLock().unlock();
    }
  }

  void deliverIfOpen(Runnable action) {
    delivery.readLock().lock();
    try {
      if (!closing) action.run();
    } finally {
      delivery.readLock().unlock();
    }
  }

  void track(java.util.concurrent.CompletableFuture<?> future) {
    pendingSuppliers.incrementAndGet();
    future.whenComplete((v, failure) -> pendingSuppliers.decrementAndGet());
  }

  public Map<String,Object> snapshot(RuntimeAgentBase actor) throws InterruptedException {
    delivery.writeLock().lockInterruptibly();
    try { return actor.checkpointState(); }
    finally { delivery.writeLock().unlock(); }
  }

  public Map<String, Object> checkpoint(RuntimeAgentBase actor) throws InterruptedException {
    if (!delivery.writeLock().tryLock(10, TimeUnit.SECONDS))
      throw new IllegalStateException("An observation handler did not quiesce");
    try {
      closing = true;
      if ("stopped".equals(actor.status())) return null;
      if (pendingSuppliers.get() != 0)
        throw new IllegalStateException("Observation has an unfinished asynchronous action");
      return actor.checkpointState();
    } finally {
      delivery.writeLock().unlock();
    }
  }
}
