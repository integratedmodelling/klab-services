package org.integratedmodelling.klab.api.knowledge;

import java.io.Serializable;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.lang.Quantity;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.lang.kim.KimConcept;
import org.integratedmodelling.klab.api.lang.kim.KimObservable;
import org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard;
import org.integratedmodelling.klab.api.lang.kim.impl.KimConceptImpl;

/**
 * Immutable syntax projection. Owners are relative to the semantic root, including
 * occurrences inside operands. The base concept alone is never the derived request.
 */
public record ValueExpression(int version, String declaration, List<Operation> operations)
    implements Serializable {
  /** Grammar editing does not authorize execution. Version 2 requires revision-aware result reuse. */
  public static final int SYNTAX_VERSION = 1;
  public static final int VERSION = 2;

  public ValueExpression {
    if (version != VERSION)
      throw new KlabValidationException("VALUE_OPERATOR_VERSION: Re-declare from source with compatible services");
    if (declaration == null || declaration.isBlank() || operations == null || operations.isEmpty())
      throw new KlabValidationException("Invalid value expression");
    operations = List.copyOf(operations);
  }

  /** A member filter belongs to the subject of presence, never to its spatial mask. */
  public Operation selection() {
    for (var op : operations)
      if (op.operator() == ValueOperator.WHOSE || op.operator() == ValueOperator.WITHOUT) return op;
    return null;
  }

  public Operation memberTest() {
    var selector = selection();
    if (selector == null) return null;
    String owner = selector.operandOwner();
    return operations.stream().filter(op -> op.owner().equals(owner)).findFirst().orElse(null);
  }

  public Operation reduction() {
    for (var op : operations) if (op.isReduction()) return op;
    return null;
  }

  public Operation grouping() {
    for (var op : operations) if (op.isGrouping()) return op;
    return null;
  }

  public enum Kind { NONE, NUMBER, QUANTITY, CONCEPT, OBSERVABLE }

  public record Operand(Kind kind, String source, String number, String unit, String currency)
      implements Serializable {
    public Operand {
      Objects.requireNonNull(kind);
      if (kind != Kind.NONE && (source == null || source.isBlank()))
        throw new KlabValidationException("Missing value operand");
    }

    private static String decimal(Number n) {
      return new BigDecimal(n.toString()).stripTrailingZeros().toPlainString();
    }

    static Operand of(Object value) {
      if (value == null) return new Operand(Kind.NONE, null, null, null, null);
      if (value instanceof Quantity q)
        return new Operand(Kind.QUANTITY, q.toString(), decimal(q.getValue()), q.getUnit(), q.getCurrency());
      if (value instanceof Number n)
        return new Operand(Kind.NUMBER, n.toString(), decimal(n), null, null);
      if (value instanceof KimObservable o)
        return new Operand(Kind.OBSERVABLE, o.getUrn(), null, null, null);
      if (value instanceof Observable o)
        return new Operand(Kind.OBSERVABLE, o.getUrn(), null, null, null);
      if (value instanceof KimConcept c)
        return new Operand(Kind.CONCEPT, c.getUrn(), null, null, null);
      if (value instanceof Concept c)
        return new Operand(Kind.CONCEPT, c.getUrn(), null, null, null);
      throw new KlabValidationException("Unsupported value operand " + value.getClass().getSimpleName());
    }
  }

  public record Operation(String owner, int ordinal, ValueOperator operator, Operand operand,
                          int offset, int length) implements Serializable {
    public Operation {
      Objects.requireNonNull(operator);
      Objects.requireNonNull(owner);
      if (ordinal < 0 || !accepts(operator, operand.kind()))
        throw new KlabValidationException("Invalid operand for " + operator.declaration);
    }

    /** Location of a nested observable, relative to the root of this projection. */
    public String operandOwner() {
      return owner + ".valueOperators[" + ordinal + "].operand.semantics";
    }

    public boolean isGrouping() {
      return operator == ValueOperator.BY || operator == ValueOperator.DOWN_TO;
    }

    public boolean isReduction() {
      return operator == ValueOperator.TOTAL || operator == ValueOperator.SUMMED
          || operator == ValueOperator.AVERAGED;
    }

    private static boolean accepts(ValueOperator op, Kind kind) {
      return switch (op) {
        case TOTAL, SUMMED, AVERAGED, EXISTS -> kind == Kind.NONE;
        case PLUS, MINUS, TIMES, OVER -> kind == Kind.NUMBER;
        case GREATER, GREATEREQUAL, LESS, LESSEQUAL -> kind == Kind.NUMBER || kind == Kind.QUANTITY;
        case SAMEAS, NOTEQUAL -> kind == Kind.NUMBER || kind == Kind.QUANTITY || kind == Kind.OBSERVABLE;
        case IS -> kind == Kind.CONCEPT;
        default -> kind == Kind.OBSERVABLE;
      };
    }

    /** Source coordinates are diagnostics, never identity. */
    @Override public boolean equals(Object other) {
      return other instanceof Operation op && owner.equals(op.owner) && ordinal == op.ordinal
          && operator == op.operator && operand.equals(op.operand);
    }
    @Override public int hashCode() { return Objects.hash(owner, ordinal, operator, operand); }
  }

  /** Check that a separately declared operand retained every operation, in source order. */
  public boolean matchesOperand(Operation parent, Observable child) {
    if (child == null || !parent.operand().source().equals(child.getUrn())) return false;
    String owner = parent.operandOwner();
    var nested = child.getValueExpression();
    var expected = nested == null ? List.<Operation>of() : nested.operations();
    int index = 0;
    for (var operation : operations) {
      if (!operation.owner().equals(owner) && !operation.owner().startsWith(owner + ".")) continue;
      if (index >= expected.size()) return false;
      var relative = new Operation("semantics" + operation.owner().substring(owner.length()),
          operation.ordinal(), operation.operator(), operation.operand(), operation.offset(), operation.length());
      if (!relative.equals(expected.get(index++))) return false;
    }
    return index == expected.size();
  }

  public record Projection(KimConcept base, ValueExpression expression) {}

  public static Projection project(KimObservable source) {
    var root = source.getSemantics();
    var legacy = source.getValueOperators();
    if (legacy == null || legacy.isEmpty()) return project(root);
    if (!(root instanceof KimConceptImpl syntax))
      throw new KlabValidationException("Value operators require a semantic owner");
    if (!root.getValueOperators().isEmpty()) {
      if (!entries(root, "semantics", legacy).equals(entries(root, "semantics", root.getValueOperators())))
        throw new KlabValidationException("Conflicting value operator representations");
    } else {
      if (ValueOperatorGuard.hasOperators(root))
        throw new KlabValidationException("A legacy operator list cannot identify nested owners");
      var copy = (KimConceptImpl) KimConceptImpl.copyValue(syntax);
      copy.getValueOperators().addAll(legacy);
      copy.resetDefinition();
      root = copy;
    }
    return project(root);
  }

  /** No copying, parsing or service call on the plain path. */
  public static Projection project(KimConcept root) {
    if (root == null || !ValueOperatorGuard.hasOperators(root)) return new Projection(root, null);
    if (!(root instanceof KimConceptImpl syntax))
      throw new KlabValidationException("Unsupported syntax implementation for a value expression");
    var operations = new ArrayList<Operation>();
    collect(syntax, "semantics", operations);
    var copy = (KimConceptImpl) KimConceptImpl.copyValue(syntax);
    copy.resetDefinition();
    String declaration = copy.finalizeDefinition();
    var base = syntax.mapSyntax(node -> node.getValueOperators().clear());
    base.finalizeDefinition();
    return new Projection(base, new ValueExpression(VERSION, declaration, operations));
  }

  private static List<Operation> entries(KimConcept node, String owner,
      List<Pair<ValueOperator, Object>> pairs) {
    var entries = new ArrayList<Operation>();
    for (var pair : pairs) {
      if (pair == null || pair.getFirst() == null) throw new KlabValidationException("Missing value operator");
      entries.add(new Operation(owner, entries.size(), pair.getFirst(), Operand.of(pair.getSecond()),
          node.getOffsetInDocument(), node.getLength()));
    }
    return entries;
  }

  private static void collect(KimConcept root, String path, List<Operation> result) {
    ValueOperatorGuard.visit(root, path, (node, owner) -> {
      var pairs = node.getValueOperators();
      if (pairs.isEmpty()) return false;
      for (var operation : entries(node, owner, pairs)) {
        result.add(operation);
        Object value = pairs.get(operation.ordinal()).getSecond();
        String child = owner + ".valueOperators[" + operation.ordinal() + "].operand";
        if (value instanceof KimObservable o) collect(o.getSemantics(), child + ".semantics", result);
        else if (value instanceof KimConcept c) collect(c, child, result);
        else if (value instanceof Observable o && o.getValueExpression() != null)
          for (var nested : o.getValueExpression().operations())
            result.add(new Operation(child + "." + nested.owner(), nested.ordinal(), nested.operator(),
                nested.operand(), nested.offset(), nested.length()));
      }
      return false;
    });
  }
}
