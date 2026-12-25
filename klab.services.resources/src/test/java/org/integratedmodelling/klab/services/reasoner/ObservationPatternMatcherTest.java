package org.integratedmodelling.klab.services.reasoner;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.kim.KimObservationPlan.*;
import org.integratedmodelling.klab.api.lang.kim.impl.KimObservationPlanImpl.*;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.junit.jupiter.api.Test;

class ObservationPatternMatcherTest {
  private final Reasoner reasoner = mock(Reasoner.class);
  private final ObservationPatternMatcher matcher = new ObservationPatternMatcher(reasoner, ignored -> null);

  private static CapturePattern capture(String name) {
    var p = new CapturePatternImpl(); p.setName(name); p.setOperand(new AnyPatternImpl()); return p;
  }
  private static BooleanPattern group(PatternBooleanMode mode, PatternExpression... operands) {
    var p = new BooleanPatternImpl(); p.setMode(mode); p.setOperands(List.of(operands)); return p;
  }
  private static ConceptImpl concept(String name, SemanticType type) {
    var c = new ConceptImpl(); c.setUrn(name); c.setType(EnumSet.of(type)); return c;
  }

  @Test void failedBooleanBranchesAndNegationDoNotLeakCaptures() {
    var captures = new LinkedHashMap<String, Object>();
    var failing = group(PatternBooleanMode.ALL, capture("lost"), new AbsentPatternImpl());
    assertFalse(matcher.match(failing, "value", captures));
    assertTrue(captures.isEmpty());
    assertTrue(matcher.match(group(PatternBooleanMode.EITHER, failing, capture("kept")), "value", captures));
    assertEquals(Map.of("kept", "value"), captures);
    var not = new NotPatternImpl(); not.setOperand(failing);
    assertTrue(matcher.match(not, "value", captures));
    assertEquals(Map.of("kept", "value"), captures);
  }

  @Test void absentFalseAndReservedNamesAreDistinct() {
    var captures = new LinkedHashMap<String, Object>();
    var scalar = new StrategyScalarImpl(); scalar.setBooleanValue(false);
    var p = new ScalarPatternImpl(); p.setValue(scalar);
    assertTrue(matcher.match(p, false, captures));
    assertFalse(matcher.match(p, null, captures));
    assertFalse(matcher.match(new AnyPatternImpl(), null, captures));
    assertTrue(matcher.match(new AbsentPatternImpl(), List.of(), captures));
    assertThrows(IllegalArgumentException.class, () -> matcher.match(capture("this"), "value", captures));
  }

  @Test void sameRequiresAnExistingCapture() {
    var same = new SamePatternImpl(); same.setName("item");
    var captures = new LinkedHashMap<String, Object>();
    assertThrows(IllegalArgumentException.class, () -> matcher.match(same, "a", captures));
    assertTrue(matcher.match(capture("item"), "a", captures));
    assertTrue(matcher.match(same, "a", captures));
    assertFalse(matcher.match(same, "b", captures));
  }

  @Test void logicalOperandsUseCanonicalOrderAndARealRemainder() {
    var root = concept("root", SemanticType.UNION);
    var a = concept("a", SemanticType.SUBJECT);
    var b = concept("b", SemanticType.SUBJECT);
    when(reasoner.operands(root)).thenReturn(List.of(b, a));
    var p = new LogicalPatternImpl(); p.setConnector(LogicalPatternConnector.OR);
    p.setOrdering(OperandOrdering.CANONICAL); p.setOperands(List.of(capture("first")));
    var rest = new RemainderCaptureImpl(); rest.setName("remaining"); p.setRemainder(rest);
    var captures = new LinkedHashMap<String, Object>();
    assertTrue(matcher.match(p, root, captures));
    assertSame(a, captures.get("first")); assertSame(b, captures.get("remaining"));
  }

  @Test void unorderedCollectionsBacktrackWithoutLeakingBindings() {
    var p = new ExactCollectionPatternImpl();
    var scalar = new StrategyScalarImpl(); scalar.setText("a");
    var a = new ScalarPatternImpl(); a.setValue(scalar);
    p.setElements(List.of(capture("other"), a));
    var captures = new LinkedHashMap<String, Object>();
    assertTrue(matcher.match(p, List.of("a", "b"), captures));
    assertEquals(Map.of("other", "b"), captures);
  }

  private static NodePattern operators(PatternExpression... entries) {
    var exact = new ExactCollectionPatternImpl();
    exact.setElements(List.of(entries));
    var field = new ChildPatternFieldImpl();
    field.setChild(PatternChild.VALUE_OPERATORS);
    field.setValue(exact);
    var node = new NodePatternImpl();
    node.setFields(List.of(field));
    return node;
  }

  private static ValueOperatorPattern operator(String token, OperatorSlotName slot, PatternExpression value) {
    var pattern = new ValueOperatorPatternImpl();
    pattern.setOperator("\"" + token + "\"");
    var operand = new OperatorPatternSlotImpl();
    operand.setSlot(slot);
    operand.setPattern(value);
    pattern.setSlots(List.of(operand));
    return pattern;
  }

  private static ObservableImpl derived(String source, ValueExpression.Operation... operations) {
    var observable = new ObservableImpl();
    observable.setUrn(source);
    observable.setValueExpression(new ValueExpression(ValueExpression.VERSION, source, List.of(operations)));
    return observable;
  }

  @Test void operatorSlotsAreTypedOrderedAndTransactional() {
    var price = new ValueExpression.Operand(ValueExpression.Kind.QUANTITY,
        "2000000.EUR@2015", "2000000", null, "EUR@2015");
    var number = new ValueExpression.Operand(ValueExpression.Kind.NUMBER, "2", "2", null, null);
    var value = derived("economics:MarketValue times 2 > 2000000.EUR@2015",
        new ValueExpression.Operation("semantics", 0, ValueOperator.TIMES, number, 0, 0),
        new ValueExpression.Operation("semantics", 1, ValueOperator.GREATER, price, 0, 0));
    var multiply = operator("times", OperatorSlotName.OPERAND, capture("factor"));
    var compare = operator(">", OperatorSlotName.COMPARISON, capture("threshold"));
    var captures = new LinkedHashMap<String, Object>();
    assertFalse(matcher.match(operators(compare, multiply), value, captures));
    assertFalse(matcher.match(operators(multiply, operator("<", OperatorSlotName.COMPARISON,
        capture("threshold"))), value, captures));
    assertTrue(captures.isEmpty());
    assertThrows(UnsupportedOperationException.class, () -> matcher.match(operators(
        operator("times", OperatorSlotName.CONDITION, capture("bad")), compare), value, captures));
    assertTrue(matcher.match(operators(multiply, compare), value, captures));
    assertEquals(Map.of("factor", number, "threshold", price), captures);
    verifyNoInteractions(reasoner);
  }

  @Test void nestedConditionResolvesOnlyForASemanticTest() {
    var probability = new ValueExpression.Operand(ValueExpression.Kind.NUMBER, "0.7", "0.7", null, null);
    var condition = new ValueExpression.Operand(ValueExpression.Kind.OBSERVABLE,
        "probability of earth:Flood > 0.7", null, null, null);
    var flood = derived(condition.source(),
        new ValueExpression.Operation("semantics", 0, ValueOperator.GREATER, probability, 0, 0));
    var result = derived("presence of infrastructure:Building where " + condition.source(),
        new ValueExpression.Operation("semantics", 0, ValueOperator.WHERE, condition, 0, 0),
        new ValueExpression.Operation("semantics.valueOperators[0].operand.semantics",
            0, ValueOperator.GREATER, probability, 0, 0));
    var captures = new LinkedHashMap<String, Object>();
    assertTrue(matcher.match(operators(operator("where", OperatorSlotName.CONDITION,
        capture("mask"))), result, captures));
    assertEquals(condition, captures.get("mask"));
    verifyNoInteractions(reasoner);
    when(reasoner.resolveObservable(condition.source())).thenReturn(flood);
    assertTrue(matcher.match(operators(operator("where", OperatorSlotName.CONDITION,
        operators(operator(">", OperatorSlotName.COMPARISON, capture("risk"))))), result, captures));
    assertEquals(probability, captures.get("risk"));
    verify(reasoner).resolveObservable(condition.source());
  }

  @Test void unsupportedPatternFieldsFailExplicitly() {
    var field = new ChildPatternFieldImpl(); field.setChild(PatternChild.VALUE_OPERATORS);
    field.setValue(new AnyPatternImpl());
    var p = new NodePatternImpl(); p.setFields(List.of(field));
    assertThrows(UnsupportedOperationException.class,
        () -> matcher.match(p, concept("subject", SemanticType.SUBJECT), new HashMap<>()));
  }
}
