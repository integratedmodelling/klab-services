package org.integratedmodelling.klab.runtime.storage;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.List;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.data.mediation.classification.DataKey;
import org.integratedmodelling.klab.api.data.mediation.impl.CurrencyImpl;
import org.integratedmodelling.klab.api.data.mediation.impl.UnitImpl;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.services.CurrencyService;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ValueOperatorKernelTest {
  @BeforeAll static void configure() { ServiceConfiguration.injectInstantiators(); }

  private static ObservableImpl quality(SemanticType type) {
    var concept = new ConceptImpl();
    concept.setName("Value");
    concept.setUrn("test:Value");
    concept.getType().add(SemanticType.QUALITY);
    concept.getType().add(type);
    return ObservableImpl.promote(concept, null);
  }

  private static ValueOperatorKernel kernel(ObservableImpl output, ValueOperator operation,
      ValueExpression.Operand operand, CurrencyService.Rate quote, Reasoner reasoner) {
    var base = StorageScan.semantics(output);
    var expression = new ValueExpression(ValueExpression.VERSION, "test:Value " + operation.declaration
        + (operand.source() == null ? "" : " " + operand.source()),
        List.of(new ValueExpression.Operation("semantics", 0, operation, operand, -1, 0)));
    output.applyValueExpression(expression);
    return new ValueOperatorKernel(new ValueOperatorPlan(expression, base,
        StorageScan.semantics(output), quote), output, reasoner);
  }

  private static ValueOperatorKernel scalar(ValueOperator operator, String number) {
    return kernel(quality(SemanticType.QUANTIFIABLE), operator,
        new ValueExpression.Operand(ValueExpression.Kind.NUMBER, number, number, null, null), null, null);
  }

  @Test void comparisonsRetainTheValueAndPropagateMissing() {
    for (var operator : List.of(ValueOperator.GREATER, ValueOperator.GREATEREQUAL, ValueOperator.LESS,
        ValueOperator.LESSEQUAL, ValueOperator.SAMEAS, ValueOperator.NOTEQUAL)) {
      var kernel = scalar(operator, "4");
      for (double value : new double[]{3, 4, 5, Double.NaN}) {
        boolean keep = switch (operator) {
          case GREATER -> value > 4;
          case GREATEREQUAL -> value >= 4;
          case LESS -> value < 4;
          case LESSEQUAL -> value <= 4;
          case SAMEAS -> value == 4;
          case NOTEQUAL -> value != 4;
          default -> throw new AssertionError();
        };
        assertEquals(keep ? value : Double.NaN, kernel.evaluate(value));
      }
    }
    assertEquals(7, scalar(ValueOperator.PLUS, "3").evaluate(4));
    assertEquals(0.5, scalar(ValueOperator.OVER, "8").evaluate(4));
    assertThrows(RuntimeException.class, () -> scalar(ValueOperator.OVER, "-0"));
    assertThrows(RuntimeException.class, () -> scalar(ValueOperator.TIMES, "1e999"));
  }

  private static ValueOperatorKernel threshold(String unit) {
    var height = quality(SemanticType.LENGTH);
    height.setUnit(new UnitImpl("m"));
    return kernel(height, ValueOperator.GREATEREQUAL, new ValueExpression.Operand(
        ValueExpression.Kind.QUANTITY, "5000." + unit, "5000", unit, null), null, null);
  }

  @Test void thresholdsConvertInTheDirectionOfTheInput() {
    var metres = threshold("mm");
    assertEquals(5, metres.evaluate(5));
    assertTrue(Double.isNaN(metres.evaluate(4.99)));
    assertThrows(IllegalArgumentException.class, () -> threshold("s"));
  }

  private static ValueOperatorKernel market(String target, CurrencyService.Rate rate) {
    var market = quality(SemanticType.QUANTIFIABLE);
    market.setCurrency(new CurrencyImpl(target));
    return kernel(market, ValueOperator.GREATER, new ValueExpression.Operand(
        ValueExpression.Kind.QUANTITY, "2000000.EUR@2015", "2000000", null, "EUR@2015"), rate, null);
  }

  private static CurrencyService.Rate rate(String target, CurrencyService.Operation operation) {
    return new CurrencyService.Rate("EUR@2015", target, Instant.EPOCH, "fixture", "v1",
        operation, CurrencyService.Rounding.IEEE_754_BINARY64, 1.5);
  }

  @Test void priceYearAndExchangeAreIndependentPinnedConversions() {
    assertEquals(2000001, market("EUR@2015", null).evaluate(2000001));
    assertThrows(IllegalArgumentException.class, () -> market("EUR@2020", null));
    assertThrows(IllegalArgumentException.class, () -> market("USD@2015", null));
    var inflation = rate("EUR@2020", CurrencyService.Operation.INFLATION);
    var request = new org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl();
    request.getMetadata().put(ValueOperatorPlan.RATE_KEY,
        org.integratedmodelling.klab.utilities.Utils.Json.asString(inflation));
    assertEquals(inflation, StorageReads.valueOperatorRate(request));
    assertNull(StorageReads.rate(request), "An operand quote must not convert subsequent storage reads");
    assertThrows(IllegalArgumentException.class, () -> market("USD@2015", inflation));
    assertThrows(IllegalArgumentException.class, () -> rate("USD@2020", CurrencyService.Operation.EXCHANGE));
    for (var quote : List.of(inflation, rate("USD@2015", CurrencyService.Operation.EXCHANGE))) {
      var kernel = market(quote.target(), quote);
      assertTrue(Double.isNaN(kernel.evaluate(3000000)));
      assertEquals(3000001, kernel.evaluate(3000001));
    }
  }

  @Test void existenceKeepsNumericZeroButRequiresBooleanTruth() {
    var none = new ValueExpression.Operand(ValueExpression.Kind.NONE, null, null, null, null);
    var numeric = kernel(quality(SemanticType.LENGTH), ValueOperator.EXISTS, none, null, null);
    assertEquals(0, numeric.evaluate(0));
    assertTrue(Double.isNaN(numeric.evaluate(Double.NaN)));
    var presence = kernel(quality(SemanticType.PRESENCE), ValueOperator.EXISTS, none, null, null);
    var source = mock(Storage.BooleanScanner.class);
    var result = mock(Storage.BooleanScanner.class);
    when(source.hasNext()).thenReturn(true, true, true, false);
    when(result.hasNext()).thenReturn(true, true, true, false);
    when(source.isValid()).thenReturn(true, true, false);
    when(source.get()).thenReturn(true, false, false);
    presence.bind(List.of(source));
    presence.apply(source, result);
    verify(result).add(true);
    verify(result, times(2)).addMissing();
    verify(source, never()).add(anyBoolean());
  }

  @Test @SuppressWarnings("unchecked")
  void categoryMembershipIsBoundOncePerTermAcrossShards() {
    var reasoner = mock(Reasoner.class);
    var category = quality(SemanticType.CLASS).asConcept();
    var child = new ConceptImpl();
    child.setUrn("test:Child");
    var other = new ConceptImpl();
    other.setUrn("test:Other");
    when(reasoner.resolveConcept(category.getUrn())).thenReturn(category);
    when(reasoner.is(child, category)).thenReturn(true);
    var filter = kernel(quality(SemanticType.CLASS), ValueOperator.IS,
        new ValueExpression.Operand(ValueExpression.Kind.CONCEPT, category.getUrn(), null, null, null),
        null, reasoner);
    var dictionary = mock(DataKey.class);
    when(dictionary.size()).thenReturn(4);
    when(dictionary.lookup(1)).thenReturn(child);
    when(dictionary.lookup(2)).thenReturn(other);
    when(dictionary.lookup(3)).thenReturn(category);
    Storage.KeyScanner<Concept> input = mock(Storage.KeyScanner.class);
    Storage.KeyScanner<Concept> output = mock(Storage.KeyScanner.class);
    when(input.key()).thenReturn(dictionary);
    when(input.hasNext()).thenReturn(true, true, true, true, true, false);
    when(output.hasNext()).thenReturn(true, true, true, true, true, false);
    when(input.get()).thenReturn(child, other, child, null, category);
    filter.bind(List.of(input, input));
    verify(reasoner).is(child, category);
    verify(reasoner).is(other, category);
    clearInvocations(reasoner);
    filter.apply(input, output);
    verify(output, times(2)).add(child);
    verify(output).add(category);
    verify(output, times(2)).add(null);
    verifyNoInteractions(reasoner);
  }
}
