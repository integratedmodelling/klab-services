package org.integratedmodelling.klab.services.runtime.digitaltwin;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.junit.jupiter.api.Test;

class ValueExpressionReadViewTest {
  @Test void transactionReadSharesOnlyTheImmutableExpressionAndCanBeTransported() throws Exception {
    var concept = new ConceptImpl();
    concept.setUrn("test:Height");
    concept.setName("Height");
    concept.setNamespace("test");
    concept.getType().add(SemanticType.QUALITY);
    var observable = (ObservableImpl) ObservableImpl.promote(concept, null);
    var expression = new ValueExpression(ValueExpression.VERSION, "test:Height times 2", List.of(
        new ValueExpression.Operation("semantics", 0, ValueOperator.TIMES,
            new ValueExpression.Operand(ValueExpression.Kind.NUMBER, "2", "2", null, null), -1, 0)));
    observable.applyValueExpression(expression);
    var source = new ObservationImpl();
    source.setId(42);
    source.setObservable(observable);
    var view = HistogramReadViewTransportTest.readView(source);
    assertNotSame(observable, view.getObservable());
    assertSame(expression, view.getObservable().getValueExpression());
    assertThrows(UnsupportedOperationException.class, () -> view.getObservable().getValueExpression()
        .operations().clear());
    observable.setValueExpression(null);
    assertEquals(expression, Observation.forTransport(view).getObservable().getValueExpression());
  }
}
