package org.integratedmodelling.klab.services.runtime;

import java.util.List;
import java.util.Map;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.Expression;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.ExpressionCode;
import org.integratedmodelling.klab.runtime.computation.GroovyProcessor;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;

/** Evaluates a k.IM procedure with whole observations bound to its model port names. */
final class ProcedureExecutor implements CompiledDataflow.ContextualExecutor {
  private final Expression expression;
  private final Map<String, Observation> references;

  ProcedureExecutor(ExpressionCode code, ServiceContextScope scope, Map<String, Observation> references) {
    this.expression = new GroovyProcessor().analyze(code, scope, List.of(), List.of()).compile();
    this.references = references;
  }

  void invoke(Scheduler.Event event, ServiceContextScope scope, Map<String, Observation> bindings) {
    expression.eval(scope, bindings, "event", event, "time", event.getTime());
  }

  @Override
  public boolean execute(Scheduler.Event event, ServiceContextScope scope,
      RuntimeService.ContextualizationScope result) {
    invoke(event, scope, result instanceof ContextualizationScopeImpl local
        ? local.temporalReferences(references) : references);
    return true;
  }

  @Override public boolean validate() { return true; }
  @Override public Throwable getCause() { return null; }
}
