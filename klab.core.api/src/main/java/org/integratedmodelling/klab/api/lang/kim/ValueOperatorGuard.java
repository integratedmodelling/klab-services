package org.integratedmodelling.klab.api.lang.kim;

import java.util.List;
import java.util.Set;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.knowledge.ObservableBuildStrategy;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.lang.ValueOperator;

/** Keep concept-only APIs strict and admit only executable value plans on observable ports. */
public final class ValueOperatorGuard {
  private ValueOperatorGuard() {}

  public static void requireExecutable(org.integratedmodelling.klab.api.knowledge.Observable observable) {
    if (observable == null) return;
    var expression = observable.getValueExpression();
    if (expression == null) {
      // A transport that discarded a known expression cannot turn it into the base request.
      var reference = observable.getReferenceName();
      if (reference != null && reference.contains("_v_")
          && (observable.getSemantics() == null
              || !reference.equals(observable.getSemantics().getReferenceName()))
          && reference.matches(".*_v_[0-9a-f]{8,}(_observed_as_.*)?"))
        throw new KlabValidationException("VALUE_OPERATOR_LOST: Re-declare the observable from source");
      return;
    }
    if (observable.getUrn() == null || !observable.getUrn().startsWith(expression.declaration()))
      throw new KlabValidationException("VALUE_OPERATOR_INVALID: Declaration and observable differ");
    if (expression.reduction() != null || expression.grouping() != null)
      requireAggregate(expression, observable.getArtifactType(),
          observable.getSemantics() == null ? Set.of() : observable.getSemantics().getType(), "");
    requireScalar(observable.getValueExpression(), observable.getArtifactType(),
        observable.is(org.integratedmodelling.klab.api.knowledge.SemanticType.PRESENCE), "");
  }

  public static boolean executable(org.integratedmodelling.klab.api.knowledge.Observable observable) {
    try {
      requireExecutable(observable);
      return true;
    } catch (KlabValidationException invalid) {
      return false;
    }
  }

  public static final int MAX_DEPTH = 8;
  public static final int MAX_OPERATIONS = 64;

  /** Additive amounts keep their mediator. No integration of rates or densities is implied. */
  public static boolean additive(Set<SemanticType> types) {
    return !types.contains(SemanticType.INTENSIVE) && !types.contains(SemanticType.PROBABILITY)
        && (types.contains(SemanticType.EXTENSIVE) || types.contains(SemanticType.NUMEROSITY)
            || types.contains(SemanticType.MONETARY_VALUE) || types.contains(SemanticType.MONEY));
  }

  private static void requireAggregate(ValueExpression expression, Artifact.Type type, Set<SemanticType> types, String path) {
    var reduction = expression.reduction();
    var group = expression.grouping();
    if (reduction == null && group == null) return;
    if (reduction == null || type != Artifact.Type.NUMBER || expression.selection() != null)
      throw new KlabValidationException("VALUE_OPERATOR_UNSUPPORTED: Grouping requires a numeric reduction at " + path + "semantics");
    if (reduction.operator() != ValueOperator.AVERAGED && !additive(types))
      throw new KlabValidationException("VALUE_OPERATOR_UNSUPPORTED: Sums require an additive quantity at " + path + "semantics");
    for (var op : expression.operations()) {
      if ((op.isReduction() && op != reduction) || (op.isGrouping() && op != group)
          || (op.isReduction() || op.isGrouping()) && !"semantics".equals(op.owner())
          || group != null && op.owner().startsWith(group.operandOwner()))
        throw unsupported(op.operator(), path + op.owner(), op.offset(), op.length());
    }
  }

  private static void requireScalar(ValueExpression expression, Artifact.Type type, boolean presence, String path) {
    if (expression.operations().size() > MAX_OPERATIONS)
      throw new KlabValidationException("Value expression exceeds " + MAX_OPERATIONS + " operations");
    // Only presence may introduce a second evaluation domain, the actual member.
    var selector = expression.selection();
    var memberTest = expression.memberTest();
    if (selector != null) {
      if (!presence || type != Artifact.Type.BOOLEAN
          || !(selector.owner().equals("semantics.observable")
              || selector.owner().equals("semantics.observable.observable"))
          || selector.ordinal() != 0 || memberTest == null || memberTest.ordinal() != 0
          || !switch (memberTest.operator()) {
            case GREATER, GREATEREQUAL, LESS, LESSEQUAL, SAMEAS, NOTEQUAL ->
                memberTest.operand().kind() == ValueExpression.Kind.NUMBER
                    || memberTest.operand().kind() == ValueExpression.Kind.QUANTITY;
            default -> false;
          }) throw unsupported(selector.operator(), path + selector.owner(), selector.offset(), selector.length());
    }
    var depths = new java.util.HashMap<String, Integer>();
    var ordinals = new java.util.HashMap<String, Integer>();
    depths.put("semantics", 0);
    for (var op : expression.operations()) {
      var operand = op.operand();
      if (op == selector) {
        depths.put(op.operandOwner(), 1);
        continue;
      }
      if (selector != null && op.owner().equals(selector.operandOwner()) && op != memberTest)
        throw unsupported(op.operator(), path + op.owner(), op.offset(), op.length());
      var depth = depths.get(op.owner());
      String location = path + op.owner() + ".valueOperators[" + op.ordinal() + "]";
      if (depth == null || op.ordinal() != ordinals.getOrDefault(op.owner(), 0)
          || !supports(op, depth == 0 ? type : null, depth != null && depth > 0))
        throw unsupported(op.operator(), location, op.offset(), op.length());
      ordinals.put(op.owner(), op.ordinal() + 1);
      if (operand.kind() == ValueExpression.Kind.OBSERVABLE) {
        if (depth >= MAX_DEPTH)
          throw new KlabValidationException("Value operand nesting exceeds " + MAX_DEPTH + " at " + location);
        depths.put(op.operandOwner(), depth + 1);
      }
      if (operand.kind() == ValueExpression.Kind.NUMBER || operand.kind() == ValueExpression.Kind.QUANTITY) {
        double value;
        try {
          value = Double.parseDouble(operand.number());
        } catch (NumberFormatException | NullPointerException malformed) {
          throw new KlabValidationException("Invalid numeric operand at " + location);
        }
        if (!Double.isFinite(value) || (op.operator() == ValueOperator.OVER && value == 0))
          throw new KlabValidationException("Invalid operand for " + op.operator().declaration + " at " + location);
      }
    }
  }

  // The actual child type is checked after declaration, without resolving anything in autocomplete.
  private static boolean supports(ValueExpression.Operation op, Artifact.Type type, boolean deferred) {
    boolean quality = deferred || type == Artifact.Type.NUMBER || type == Artifact.Type.BOOLEAN
        || type == Artifact.Type.CONCEPT;
    return switch (op.operator()) {
      case WHERE, WHEN, EXISTS -> quality;
      case BY, DOWN_TO, TOTAL, SUMMED, AVERAGED -> !deferred && type == Artifact.Type.NUMBER;
      case IS -> deferred || type == Artifact.Type.CONCEPT;
      case PLUS, MINUS, TIMES, OVER, GREATER, GREATEREQUAL, LESS, LESSEQUAL, SAMEAS, NOTEQUAL ->
          deferred || type == Artifact.Type.NUMBER;
      default -> false;
    };
  }

  /** Verify the typed leaf contract when building or reading a portable execution plan. */
  public static void requireOperand(ValueExpression expression, ValueExpression.Operation parent,
      Artifact.Type type) {
    var path = parent.operandOwner();
    if (parent.isGrouping()) {
      if (type != Artifact.Type.CONCEPT)
        throw new KlabValidationException("Expected a categorical group field at " + path);
      return;
    }
    boolean mask = parent.operator() == ValueOperator.WHERE || parent.operator() == ValueOperator.WHEN;
    if (!mask && type != Artifact.Type.NUMBER)
      throw new KlabValidationException("A numeric comparison requires a numeric field at " + path);
    boolean tested = type == Artifact.Type.BOOLEAN;
    for (var op : expression.operations()) {
      if (!path.equals(op.owner())) continue;
      if (!supports(op, type, false)) throw unsupported(op.operator(), path, op.offset(), op.length());
      tested |= switch (op.operator()) {
        case IS, EXISTS, GREATER, GREATEREQUAL, LESS, LESSEQUAL, SAMEAS, NOTEQUAL -> true;
        default -> false;
      };
    }
    if (mask && !tested)
      throw new KlabValidationException("A condition requires a Boolean or an explicit test at " + path);
  }

  private static void checkPort(KimObservable port, String path) {
    if (port == null) return;
    if (port.getObserverSemantics() != null) check(port.getObserverSemantics(), path + ".observer");
    var projection = ValueExpression.project(port);
    if (projection.expression() != null) {
      requireAggregate(projection.expression(), Artifact.Type.forSemantics(projection.base().getType()),
          projection.base().getType(), path + ".");
      requireScalar(projection.expression(), Artifact.Type.forSemantics(projection.base().getType()),
          projection.base().getType().contains(org.integratedmodelling.klab.api.knowledge.SemanticType.PRESENCE), path + ".");
    }
  }

  public static void requireExecutable(ObservableBuildStrategy builder) {
    var operations = builder.getOperations();
    for (int i = operations.size() - 1; i >= 0; i--) {
      var operation = operations.get(i);
      if (operation.getType() == ObservableBuildStrategy.OperationType.WITHOUT_VALUE_OPERATORS) return;
      if (operation.getType() == ObservableBuildStrategy.OperationType.WITH_VALUE_OPERATOR) {
        var pair = operation.getValueOperation();
        throw unsupported(pair == null ? null : pair.getFirst(), "builder.operations[" + i + "]", -1, 0);
      }
    }
    var base = builder.getBaseObservable();
    if (base != null && base.getValueExpression() != null) {
      var op = base.getValueExpression().operations().getFirst();
      throw unsupported(op.operator(), "builder.base." + op.owner(), op.offset(), op.length());
    }
  }

  public static void requireExecutable(KimNamespace namespace) {
    for (var statement : namespace.getStatements())
      if (statement instanceof KimModel model) requireExecutable(model);
  }

  public static void requireExecutable(KimModel model) {
    for (int i = 0; i < model.getObservables().size(); i++)
      checkPort(model.getObservables().get(i), "outputs[" + i + "]");
    for (int i = 0; i < model.getDependencies().size(); i++)
      checkPort(model.getDependencies().get(i), "dependencies[" + i + "]");
  }

  public static void requireExecutable(KimObservable observable) {
    check(observable, "observable");
  }

  public static void requireExecutable(KimConcept concept) {
    check(concept, "concept");
  }

  private static void check(KimObservable observable, String path) {
    if (observable == null) return;
    reject(observable, observable.getValueOperators(), path);
    check(observable.getSemantics(), path + ".semantics");
    if (observable.getObserverSemantics() != null)
      check(observable.getObserverSemantics(), path + ".observer");
  }

  private static void check(KimConcept node, String path) {
    visit(node, path, (owner, position) -> {
      reject(owner, owner.getValueOperators(), position);
      return false;
    });
  }

  public static boolean hasOperators(KimConcept root) {
    return visit(root, "semantics", (node, path) -> !node.getValueOperators().isEmpty());
  }

  /** Visit possible owners in source structure, excluding back-references and operand subtrees. */
  public static boolean visit(KimConcept node, String path,
      java.util.function.BiPredicate<KimConcept, String> visitor) {
    if (node == null) return false;
    if (visitor.test(node, path)) return true;
    if (node.getObservable() != null && visit(node.getObservable(), path + ".observable", visitor)) return true;
    if (node.getComparisonConcept() != null && visit(node.getComparisonConcept(), path + ".comparison", visitor)) return true;
    if (node.getChangedFrom() != null && visit(node.getChangedFrom(), path + ".changedFrom", visitor)) return true;
    if (node.getChangedTo() != null && visit(node.getChangedTo(), path + ".changedTo", visitor)) return true;
    if (node.getPortionIdentity() != null && visit(node.getPortionIdentity(), path + ".portion", visitor)) return true;
    if (node.getWholeIdentity() != null && visit(node.getWholeIdentity(), path + ".whole", visitor)) return true;
    if (node.getInherent() != null && visit(node.getInherent(), path + ".inherent", visitor)) return true;
    if (node.getGoal() != null && visit(node.getGoal(), path + ".goal", visitor)) return true;
    if (node.getCaused() != null && visit(node.getCaused(), path + ".caused", visitor)) return true;
    if (node.getCausant() != null && visit(node.getCausant(), path + ".causant", visitor)) return true;
    if (node.getCompresent() != null && visit(node.getCompresent(), path + ".compresent", visitor)) return true;
    if (node.getCooccurrent() != null && visit(node.getCooccurrent(), path + ".cooccurrent", visitor)) return true;
    if (node.getAdjacent() != null && visit(node.getAdjacent(), path + ".adjacent", visitor)) return true;
    if (node.getRelationshipSource() != null && visit(node.getRelationshipSource(), path + ".source", visitor)) return true;
    if (node.getRelationshipTarget() != null && visit(node.getRelationshipTarget(), path + ".target", visitor)) return true;
    if (children(node.getTraits(), path, "traits", visitor)) return true;
    if (children(node.getRoles(), path, "roles", visitor)) return true;
    if (children(node.getAbout(), path, "about", visitor)) return true;
    if (children(node.getOperands(), path, "operands", visitor)) return true;
    return false;
  }

  private static boolean children(List<KimConcept> children, String path, String role,
      java.util.function.BiPredicate<KimConcept, String> visitor) {
    for (int i = 0; i < children.size(); i++)
      if (visit(children.get(i), path + "." + role + "[" + i + "]", visitor)) return true;
    return false;
  }

  private static void reject(KlabStatement owner, List<Pair<ValueOperator, Object>> operators, String path) {
    if (operators == null || operators.isEmpty()) return;
    var first = operators.getFirst();
    var op = first == null ? null : first.getFirst();
    throw unsupported(op, path + ".valueOperators[0]", owner.getOffsetInDocument(), owner.getLength());
  }

  public static KlabValidationException unsupported(ValueOperator op, String path, int offset, int length) {
    return new KlabValidationException("VALUE_OPERATOR_UNSUPPORTED: cannot execute "
        + (op == null ? "value operator" : "'" + op.declaration + "'") + " at " + path
        + (offset >= 0 && length > 0 ? " (source offset " + offset + ", length " + length + ")" : ""));
  }
}
