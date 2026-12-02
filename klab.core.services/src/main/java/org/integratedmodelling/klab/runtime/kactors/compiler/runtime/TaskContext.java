package org.integratedmodelling.klab.runtime.kactors.compiler.runtime;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.Optional;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.scope.SessionScope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.Reasoner;

/** Read capabilities handed to a task, including its generated actions and Java verbs. */
public final class TaskContext {
  private TaskContext() {}

  public static ContextScope readOnly(ContextScope scope) {
    return view(ContextScope.class, scope, scope);
  }

  static Scope readOnly(Scope scope) {
    if (scope instanceof ContextScope context) return readOnly(context);
    if (scope instanceof SessionScope session) return view(SessionScope.class, session, null);
    if (scope instanceof UserScope user) return view(UserScope.class, user, null);
    return scope == null ? null : view(Scope.class, scope, null);
  }

  static Observation observationCopy(Observation observation) {
    return Utils.Json.parseObject(Utils.Json.asString(Observation.forTransport(observation)), Observation.class);
  }

  private static Object detached(Object result) {
    if (result instanceof Observation observation) return observationCopy(observation);
    if (result instanceof Optional<?> optional) return optional.map(TaskContext::detached);
    if (result instanceof Collection<?> values) return values.stream().map(TaskContext::detached).toList();
    if (result instanceof RuntimeAsset asset)
      return Utils.Json.parseObject(Utils.Json.asString(asset), asset.getClass());
    return result;
  }

  private static <T> T view(Class<T> type, T delegate, ContextScope authority) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
        (proxy, method, args) -> {
          var name = method.getName();
          if (method.getDeclaringClass() == Object.class) return switch (name) {
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            default -> "Read-only task " + type.getSimpleName();
          };
          if (type == ContextScope.class) {
            switch (name) {
              case "getParentScope" -> {
                if (args != null && args.length == 2 && args[0] == Scope.Type.SESSION
                    && args[1] == SessionScope.class) {
                  var session = authority.getParentScope(Scope.Type.SESSION, SessionScope.class);
                  return session == null ? null : view(SessionScope.class, session, authority);
                }
                return null;
              }
              case "within", "between", "withObserver", "getRootContextScope" -> {
                return readOnly((ContextScope) invoke(delegate, method, args));
              }
              case "getDigitalTwin" -> { return view(DigitalTwin.class, authority.getDigitalTwin(), authority); }
              case "getService" -> {
                if (args.length == 1 && args[0] == Reasoner.class)
                  return view(Reasoner.class, authority.getService(Reasoner.class), authority);
              }
              case "getObservation", "getContextObservation", "getSourceObservation", "getTargetObservation",
                  "getObservations", "getPerspectives", "getObserver", "getObserverOf", "getChildrenOf",
                  "getParentOf" -> { return detached(invoke(delegate, method, args)); }
              case "getId", "getName", "getType", "getStatus", "isLocal", "isOperative",
                  "info", "warn", "error", "debug" -> { return invoke(delegate, method, args); }
            }
          } else if (type == SessionScope.class || type == UserScope.class || type == Scope.class) {
            switch (name) {
              case "getParentScope" -> { return null; }
              case "getId", "getName", "getType", "getStatus", "info", "warn", "error", "debug" -> {
                return invoke(delegate, method, args);
              }
            }
          } else if (type == DigitalTwin.class && name.equals("getKnowledgeGraph")) {
            return view(KnowledgeGraph.class, authority.getDigitalTwin().getKnowledgeGraph(), authority);
          } else if (type == KnowledgeGraph.class && name.equals("query") && args.length == 2
              && args[0] instanceof Class<?> assetType && RuntimeAsset.class.isAssignableFrom(assetType)) {
            return view(KnowledgeGraph.Query.class,
                ((KnowledgeGraph) delegate).query(assetType.asSubclass(RuntimeAsset.class), authority), authority);
          } else if (type == KnowledgeGraph.Query.class) {
            if (name.equals("run") || name.equals("peek"))
              return detached(invoke(delegate, method, new Object[]{authority}));
            if (method.getReturnType() == KnowledgeGraph.Query.class)
              return view(KnowledgeGraph.Query.class, (KnowledgeGraph.Query<?>) invoke(delegate, method, args), authority);
          } else if (type == Reasoner.class && (name.equals("resolveObservable") || name.equals("resolveConcept"))) {
            var result = invoke(delegate, method, args);
            return result == null ? null : Utils.Json.parseObject(Utils.Json.asString(result), method.getReturnType());
          }
          throw new SecurityException("A task has read-only twin access: " + type.getSimpleName() + "." + name);
        }));
  }

  private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
    try {
      return method.invoke(target, args);
    } catch (InvocationTargetException failure) {
      throw failure.getCause();
    }
  }
}
