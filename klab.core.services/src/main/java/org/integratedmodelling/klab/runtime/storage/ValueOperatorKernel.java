package org.integratedmodelling.klab.runtime.storage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleUnaryOperator;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.data.mediation.classification.DataKey;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard;
import org.integratedmodelling.klab.api.services.Reasoner;

/** Compile constants once per actuator. Only dictionary binding needs the Reasoner. */
public final class ValueOperatorKernel {
  private final Artifact.Type type;
  private final List<DoubleUnaryOperator> steps = new ArrayList<>();
  private final List<Concept> selectors = new ArrayList<>();
  private final Reasoner reasoner;
  private volatile Map<String, Boolean> membership = Map.of();

  public ValueOperatorKernel(ValueOperatorPlan plan, Observable output, Reasoner reasoner) {
    this(output.getArtifactType(), reasoner);
    ValueOperatorGuard.requireExecutable(output);
    if (!plan.expression().equals(output.getValueExpression())
        || !plan.result().equals(StorageScan.semantics(output)))
      throw new IllegalArgumentException("Value expression differs from its declared result");
    if (!plan.operands().isEmpty()) throw new IllegalArgumentException("Expected a scalar plan");
    boolean usedRate = false;
    for (var operation : plan.expression().operations()) {
      usedRate |= compile(operation, output, plan.input(), plan.rate());
    }
    if (!usedRate && plan.rate() != null) throw new IllegalArgumentException("Unused currency quote");
  }

  ValueOperatorKernel(Artifact.Type type, Reasoner reasoner) {
    this.type = type;
    this.reasoner = reasoner;
  }

  /** Compile a scalar step. Returns whether the pinned currency quote was consumed. */
  boolean compile(ValueExpression.Operation operation, Observable field, StorageScan.Semantics target,
      org.integratedmodelling.klab.api.services.CurrencyService.Rate rate) {
    var operand = operation.operand();
    boolean usedRate = false;
    if (operation.operator() == ValueOperator.EXISTS) return false;
    if (operation.operator() == ValueOperator.IS) {
      var selector = reasoner.resolveConcept(operand.source());
      if (selector == null || selector.is(SemanticType.NOTHING))
        throw new IllegalArgumentException("Unknown category " + operand.source());
      selectors.add(selector);
      return false;
    }
    double value = Double.parseDouble(operand.number());
    if (operand.kind() == ValueExpression.Kind.QUANTITY) {
      boolean currency = operand.currency() != null;
      if (currency == (operand.unit() != null))
        throw new IllegalArgumentException("A threshold requires exactly one unit or currency");
      if (!currency && target.unit().isEmpty()) {
        var unit = ValueMediation.defaultUnit(field.getSemantics());
        if (unit != null)
          target = new StorageScan.Semantics(target.observable(), unit, target.range(),
              target.currency(), "{}", target.meaning());
      }
      if (currency ? target.currency().isEmpty() : target.unit().isEmpty())
        throw new IllegalArgumentException("Missing input mediator for " + operand.source());
      boolean convertMoney = currency && !operand.currency().equals(target.currency());
      var literal = new StorageScan.Semantics(target.observable(),
          currency ? target.unit() : operand.unit(), target.range(),
          currency ? operand.currency() : target.currency(),
          target.contextualDimensions(), target.meaning());
      var conversion = ValueMediation.compile(literal, target, convertMoney ? rate : null);
      value = ValueMediation.kernel(conversion).apply(value);
      if (!Double.isFinite(value)) throw new IllegalArgumentException("Non-finite threshold");
      usedRate |= convertMoney;
    }
    steps.add(numeric(operation.operator(), value));
    return usedRate;
  }

  DoubleUnaryOperator step(int index) {
    return steps.get(index);
  }

  private static DoubleUnaryOperator numeric(ValueOperator operator, double operand) {
    return switch (operator) {
      case PLUS -> x -> x + operand;
      case MINUS -> x -> x - operand;
      case TIMES -> x -> x * operand;
      case OVER -> x -> x / operand;
      case GREATER -> x -> x > operand ? x : Double.NaN;
      case GREATEREQUAL -> x -> x >= operand ? x : Double.NaN;
      case LESS -> x -> x < operand ? x : Double.NaN;
      case LESSEQUAL -> x -> x <= operand ? x : Double.NaN;
      case SAMEAS -> x -> x == operand ? x : Double.NaN;
      case NOTEQUAL -> x -> x != operand ? x : Double.NaN;
      default -> throw new IllegalArgumentException("Not a numeric operation: " + operator);
    };
  }

  /** Called after opening read plans and before opening any output writer. */
  public void bind(List<Storage.Scanner> inputs) {
    if (inputs == null || inputs.isEmpty()) throw new IllegalArgumentException("Missing scalar input");
    Set<DataKey> dictionaries = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    var matches = new HashMap<String, Boolean>();
    for (var input : inputs) {
      boolean compatible = switch (type) {
        case CONCEPT -> input instanceof Storage.KeyScanner<?>;
        case BOOLEAN -> input instanceof Storage.BooleanScanner;
        case NUMBER -> input instanceof Storage.DoubleScanner || input instanceof Storage.FloatScanner
            || input instanceof Storage.IntScanner || input instanceof Storage.LongScanner;
        default -> false;
      };
      if (!compatible) throw new IllegalArgumentException("Unexpected scanner for " + type);
      if (selectors.isEmpty() || !(input instanceof Storage.KeyScanner<?> keyed)) continue;
      var key = keyed.key();
      if (!dictionaries.add(key)) continue;
      int size = key.size();
      for (int i = 0; i < size; i++) {
        Object term = key.lookup(i);
        if (term == null) continue;
        if (!(term instanceof Concept category)) throw new IllegalArgumentException("Not a semantic category");
        matches.computeIfAbsent(category.getUrn(), urn -> selectors.stream().allMatch(
            selector -> urn.equals(selector.getUrn()) || reasoner.is(category, selector)));
      }
    }
    membership = Map.copyOf(matches);
  }

  public void apply(Storage.Scanner source, Storage.Scanner destination) {
    if (source == destination) throw new IllegalArgumentException("Cannot overwrite the scalar input");
    while (source.hasNext()) {
      if (!destination.hasNext()) throw new IllegalArgumentException("Short value output");
      switch (type) {
        case NUMBER -> write(destination, evaluate(read(source)));
        case BOOLEAN -> {
          var input = (Storage.BooleanScanner) source;
          var output = (Storage.BooleanScanner) destination;
          boolean valid = input.isValid();
          boolean value = input.get();
          if (valid && value) output.add(true);
          else output.addMissing();
        }
        case CONCEPT -> filterCategory(source, destination);
        default -> throw new IllegalArgumentException("Unsupported quality " + type);
      }
    }
    if (destination.hasNext()) throw new IllegalArgumentException("Short value input");
  }

  @SuppressWarnings("unchecked")
  private void filterCategory(Storage.Scanner source, Storage.Scanner destination) {
    var term = (Concept) ((Storage.KeyScanner<?>) source).get();
    ((Storage.KeyScanner<Concept>) destination).add(matches(term) ? term : null);
  }

  boolean matches(Concept term) {
    if (term == null || selectors.isEmpty()) return term != null;
    var keep = membership.get(term.getUrn());
    if (keep == null) throw new IllegalStateException("Category dictionary changed after binding");
    return keep;
  }

  double evaluate(double value) {
    for (int i = 0; i < steps.size() && !Double.isNaN(value); i++)
      value = steps.get(i).applyAsDouble(value);
    return value;
  }

  static double read(Storage.Scanner source) {
    return switch (source) {
      case Storage.DoubleScanner scanner -> scanner.get();
      case Storage.FloatScanner scanner -> scanner.get();
      case Storage.IntScanner scanner -> {
        int value = scanner.get();
        yield value == Integer.MIN_VALUE ? Double.NaN : value;
      }
      case Storage.LongScanner scanner -> {
        long value = scanner.get();
        if (value == Long.MIN_VALUE) yield Double.NaN;
        if (value < -(1L << 53) || value > (1L << 53))
          throw new ArithmeticException("Value exceeds exact binary64 integer range");
        yield value;
      }
      default -> throw new IllegalArgumentException("Expected numeric input");
    };
  }

  static void write(Storage.Scanner destination, double value) {
    switch (destination) {
      case Storage.DoubleScanner scanner -> scanner.add(value);
      case Storage.FloatScanner scanner -> scanner.add((float) value);
      case Storage.IntScanner scanner -> {
        if (!Double.isNaN(value) && (value <= Integer.MIN_VALUE || value != (int) value))
          throw new ArithmeticException("Non-representable integer result");
        scanner.add(Double.isNaN(value) ? Integer.MIN_VALUE : (int) value);
      }
      case Storage.LongScanner scanner -> {
        if (!Double.isNaN(value) && (Math.abs(value) > (1L << 53) || value != (long) value))
          throw new ArithmeticException("Non-representable long result");
        scanner.add(Double.isNaN(value) ? Long.MIN_VALUE : (long) value);
      }
      default -> throw new IllegalArgumentException("Expected numeric output");
    }
  }
}
