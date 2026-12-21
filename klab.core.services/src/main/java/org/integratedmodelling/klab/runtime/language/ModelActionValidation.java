package org.integratedmodelling.klab.runtime.language;

import java.util.List;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.lang.kim.KimModel;
import org.integratedmodelling.klab.api.lang.kim.KimObservable;

/** Source-level checks shared by the editor and the Reasoner's admission path. */
public final class ModelActionValidation {
  public static final String MISSING_QUALITY_VALUE =
      "A do action returns no value for this quality. Use set to [expression] to compute its states.";

  private ModelActionValidation() {}

  public static KimObservable target(KimModel model, Contextualizable action) {
    if (action.getAction() == Contextualizable.Action.DO) return null;
    String name = action.getTargetId();
    if (name == null || name.isBlank()) {
      if (action.getTarget() != null) return action.getTarget();
      return model.getObservables().isEmpty() ? null : model.getObservables().getFirst();
    }
    // Prefer a port's local binding. Older sources can also name an aliased port by its
    // semantic code name when that name identifies exactly one port.
    KimObservable local = null;
    KimObservable fallback = null;
    boolean ambiguousFallback = false;
    for (var ports : List.of(model.getObservables(), model.getDependencies())) {
      for (var port : ports) {
        if (name.equals(port.getFormalName() == null ? port.getCodeName() : port.getFormalName())) {
          if (local != null) return null;
          local = port;
        } else if (name.equals(port.getCodeName())) {
          ambiguousFallback |= fallback != null;
          fallback = port;
        }
      }
    }
    if (local != null) return local;
    return ambiguousFallback ? null : fallback;
  }

  public static String problem(KimModel model, Contextualizable action, KimObservable target) {
    if (action.getMappingReference() != null) {
      var reference = action.getMappingReference();
      if (reference.role() == org.integratedmodelling.klab.api.services.resources.MappingProjection.Role.CODES) {
        if (target == null || target.getSemantics() == null || !is(target, SemanticType.CLASS))
          return "classified according to a mapping requires a type of X output";
        if (model.getResourceUrns().isEmpty() && model.getContextualization().indexOf(action) <= 0
            && model.getDependencies().size() != 1)
          return "Classification needs a prior result or a single numeric input";
      } else {
        for (String name : reference.arguments()) {
          if (name.equals("?") || name.equals("*")) continue;
          if (model.getDependencies().stream().filter(input -> name.equals(
              input.getFormalName() == null ? input.getCodeName() : input.getFormalName())).count() != 1)
            return "Missing or ambiguous lookup dependency " + name;
        }
      }
    }
    var kind = action.getAction();
    if (kind == null && action.getExpression() != null) kind = Contextualizable.Action.SET;
    if ((kind != Contextualizable.Action.SET && kind != Contextualizable.Action.INTEGRATE)
        || model.getObservables().isEmpty()) return null;
    var primary = model.getObservables().getFirst();
    boolean process = is(primary, SemanticType.PROCESS);
    if (kind == Contextualizable.Action.INTEGRATE && !process
        && primary.getSemantics() != null && !is(primary, SemanticType.NOTHING)) {
      return "integrate requires a process model and an explicit quality target.";
    }
    if (process && (target == primary || action.getTargetId() == null)) {
      return "A process cannot be set to a value. Name a quality in set <quality> to [expression] or integrate <quality> as [rate].";
    }
    if (kind == Contextualizable.Action.INTEGRATE && target != null
        && (is(target, SemanticType.CLASS) || is(target, SemanticType.PRESENCE)))
      return "integrate requires a numeric quality target.";
    if (target == null || target.getSemantics() == null || is(target, SemanticType.NOTHING)
        || is(target, SemanticType.QUALITY)) return null;
    if (process) return "Process contextualization target " + action.getTargetId() + " must be a quality";
    if (is(target, SemanticType.COUNTABLE) && !(ConfigurationTerminationValidation.configuration(target)
        && ConfigurationTerminationValidation.termination(action))) {
      return "A scalar assignment needs a quality target. A countable observable has no scalar state to fill.";
    }
    return null;
  }

  private static boolean is(KimObservable observable, SemanticType type) {
    return observable.getSemantics() != null && observable.getSemantics().is(type);
  }

  /** Called on the first procedure only. A quality can combine another value source with side effects. */
  public static boolean missingQualityValue(KimModel model) {
    if (model.getObservables().isEmpty() || !is(model.getObservables().getFirst(), SemanticType.QUALITY)
        || model.isLearningModel() || !model.getResourceUrns().isEmpty()) return false;
    var primary = model.getObservables().getFirst();
    for (var step : model.getContextualization()) {
      if (step.getAction() == Contextualizable.Action.DO
          || step.getAction() == Contextualizable.Action.INTEGRATE) continue;
      if ((!step.getResourceUrns().isEmpty() || step.getExpression() != null || step.getLiteral() != null || step.getServiceCall() != null
          || step.getClassification() != null || step.getLookupTable() != null || step.getAccordingTo() != null
          || step.getMappingReference() != null)
          && (step.getTargetId() == null || target(model, step) == primary)) return false;
    }
    return true;
  }

}
