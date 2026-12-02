package org.integratedmodelling.klab.runtime.kactors;

import java.io.PrintStream;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.collections.impl.ParametersImpl;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.scope.SessionScope;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.runtime.kactors.view.UiExecution;
import reactor.core.Disposable;
import reactor.core.publisher.Sinks;

/**
 * The AgentScope provides state during execution and identifies the blocks being run so that events
 * and actions can be properly handled by {@link RuntimeAgentBase}. Scopes for separate reactive
 * call channels expose unique IDs so their listeners can be tracked in the reactor sink. A scope
 * derived only to isolate an action invocation retains its caller's ID so values still reach the
 * caller's listeners.
 */
public abstract class AgentScope extends ParametersImpl<String> implements RuntimeAgent.Scope {

  private final RuntimeAgentBase actor;
  private final AgentScope parent;
  // Identity keys also distinguish detached query results, which share a synthetic ID.
  private final java.util.concurrent.ConcurrentMap<org.integratedmodelling.klab.api.knowledge.observation.Observation,
      ContextScope> submittedContexts;
  private final long actionId;
  private String currentAction;
  private UiExecution ui;
  private RuntimeAgentBase uiOwner;
  private final CopyOnWriteArrayList<AgentScope> children = new CopyOnWriteArrayList<>();
  private final CopyOnWriteArrayList<Disposable> disposables = new CopyOnWriteArrayList<>();
  private final AtomicBoolean done = new AtomicBoolean(false);

  public AgentScope(RuntimeAgentBase actor) {
    this.actor = actor;
    this.parent = null;
    this.submittedContexts = new com.google.common.collect.MapMaker().weakKeys().makeMap();
    this.actionId = 0;
  }

  public AgentScope(AgentScope parent, long actionId) {
    this.actor = parent.actor;
    this.parent = parent;
    this.submittedContexts = parent.submittedContexts;
    this.actionId = actionId;
    this.currentAction = parent.currentAction;
    this.ui = parent.ui;
    this.uiOwner = parent.uiOwner;
    parent.children.add(this);
  }

  /** Retain the selected, authorized context of a result only for the lifetime of this actor. */
  public void rememberSubmission(org.integratedmodelling.klab.api.knowledge.observation.Observation observation,
      ContextScope context) {
    if (observation != null && !observation.isEmpty() && !isDone()) submittedContexts.put(observation, context);
  }

  @Override
  public ContextScope contextFor(org.integratedmodelling.klab.api.knowledge.observation.Observation observation) {
    if (isDone()) throw new java.util.concurrent.CancellationException("Actor scope has closed");
    var submitted = submittedContexts.get(observation);
    if (submitted == null) return RuntimeAgent.Scope.super.contextFor(observation);
    var caller = getContext();
    if (caller != null && !java.util.Objects.equals(caller.getId(), submitted.getId()))
      throw new IllegalArgumentException("Observation belongs to a different digital twin");
    return submitted;
  }

  @Override
  public RuntimeAgent getAgent() {
    return actor;
  }

  public final UiExecution ui() {
    return ui;
  }

  public final RuntimeAgentBase uiOwner() {
    return uiOwner == null ? actor : uiOwner;
  }

  public final AgentScope uiMount(UiExecution cursor, RuntimeAgentBase owner) {
    return uiMount(cursor, owner, actionId);
  }

  public final AgentScope uiMount(UiExecution cursor, RuntimeAgentBase owner, long id) {
    var child = withId(id);
    child.ui = cursor;
    child.uiOwner = owner;
    return child;
  }

  protected final void ui(UiExecution ui) {
    this.ui = ui;
  }

  /** A derived mount cursor, never a thread-local stack: reactive handlers retain their group. */
  public AgentScope uiGroup(String tag, Metadata metadata) {
    if (ui == null) return this;
    var child = withId(actionId);
    child.ui = ui.group(tag, metadata);
    return child;
  }

  public String localize(String key) {
    return ui == null ? key : ui.model().localize(key);
  }

  @Override
  public void beforeAction(String name, List<Annotation> annotations) {
    if (ui != null) ui = ui.action(name, annotations);
  }

  /**
   * The scope in which the agent was created. Can be user, session or context; never service.
   *
   * @return
   */
  @Override
  public Scope getScope() {
    return actor.getCreationScope();
  }

  /**
   * Each reactive call channel has an ID that is unique within the actor and is used in filtering
   * events that pertain to the call. Invocation-local action scopes share their caller's channel
   * ID. The 0 value is reserved for the root channel.
   *
   * @return
   */
  public long actionId() {
    return actionId;
  }

  @Override
  public String getCurrentAction() {
    return currentAction;
  }

  /**
   * Derive an invocation-local scope for a k.Actors action while retaining the event correlation
   * ID of the calling scope. Retaining the ID is essential: values fired or returned by the action
   * must reach listeners installed for the call that invoked it.
   */
  AgentScope forAction(String actionName) {
    var ret = withId(actionId);
    ret.currentAction = actionName;
    return ret;
  }

  @Override
  public void doFire(Object firedObject) {
    if (isDone()) {
      return;
    }
    var result =
        actor.emitEvent(
            new RuntimeAgentBase.Event(RuntimeAgentBase.EventType.FIRE, actionId, firedObject));
    if (result != Sinks.EmitResult.OK) {
      actor.handleNotification(Notification.error("Failed to emit fire event: " + result));
    }
  }

  /**
   * Create a child scope with the passed action ID. IDs are unique to code blocks and are managed
   * by the compiler.
   *
   * @param actionId
   * @return
   */
  public AgentScope withId(long actionId) {
    final var session = getSession();
    final var context = getContext();
    return new AgentScope(AgentScope.this, actionId) {

      @Override
      public SessionScope getSession() {
        return session;
      }

      @Override
      public ContextScope getContext() {
        return context;
      }
    };
  }

  @Override
  public void doReturn(Object returnedObject) {
    if (isDone()) {
      return;
    }
    var result =
        actor.emitEvent(
            new RuntimeAgentBase.Event(
                RuntimeAgentBase.EventType.RETURN, actionId, returnedObject));
    if (result != Sinks.EmitResult.OK) {
      Logging.INSTANCE.error("Failed to emit return event: " + result);
    }
    done(returnedObject);
  }

  @Override
  public PrintStream getPrintWriter() {
    // TODO configuration!
    // PrintStream noOpStream = new PrintStream(OutputStream.nullOutputStream());
    return System.out;
  }

  @Override
  public boolean isDone() {
    return done.get();
  }

  @Override
  public void done(Object... conditions) {
    if (done.compareAndSet(false, true)) {
      for (var child : children) {
        child.done(conditions);
      }
      var exceptionalValue = exceptionalValue(conditions);
      if (exceptionalValue != null) {
        actor.emitEvent(
            new RuntimeAgentBase.Event(
                RuntimeAgentBase.EventType.EXCEPTION, actionId, exceptionalValue));
      }
      actor.emitEvent(
          new RuntimeAgentBase.Event(
              RuntimeAgentBase.EventType.TERMINATION, actionId, terminationValue(conditions)));
      for (var disposable : disposables) {
        disposable.dispose();
      }
      disposables.clear();
      if (parent != null) parent.children.remove(this);
      else submittedContexts.clear();
    }
    synchronized (this) {
      notifyAll();
    }
  }

  public void disposeWith(Disposable disposable) {
    if (disposable == null) {
      return;
    }
    if (isDone()) {
      disposable.dispose();
      return;
    }
    disposables.add(disposable);
    if (isDone() && disposables.remove(disposable)) {
      disposable.dispose();
    }
  }

  public synchronized void awaitDone() throws InterruptedException {
    while (!done.get()) {
      wait();
    }
  }

  private Object terminationValue(Object... conditions) {
    if (conditions == null || conditions.length == 0) {
      return null;
    }
    return conditions.length == 1 ? conditions[0] : conditions;
  }

  private Object exceptionalValue(Object... conditions) {
    if (conditions != null) {
      for (var condition : conditions) {
        if (condition instanceof Throwable) {
          return condition;
        }
        if (condition instanceof Notification notification
            && notification.getLevel().severity >= Notification.Level.Error.severity) {
          return notification;
        }
      }
    }
    return null;
  }
}
