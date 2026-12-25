package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.knowledge.ValueMask;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.storage.StorageReads;
import org.integratedmodelling.klab.utilities.Utils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ValueAggregationTest {
  private static final String GRID = StorageConsumerExecutionTest.GRID;
  private static final String VALUE = "test:Amount";
  private static final String RISK = "probability of earth:Flood";
  private static final Data.FillCurve CURVE = Data.FillCurve.D2_YX;

  @BeforeAll static void configure() { ServiceConfiguration.injectInstantiators(); }

  private static ObservableImpl quality(String name, SemanticType type) {
    var concept = new ConceptImpl();
    concept.setName(name);
    concept.setUrn(name);
    concept.setReferenceName(name.replace(' ', '_'));
    concept.getType().addAll(List.of(SemanticType.QUALITY, SemanticType.QUANTIFIABLE, type));
    return ObservableImpl.promote(concept, null);
  }

  private static ValueExpression.Operation reduce(int ordinal, ValueOperator operator) {
    return new ValueExpression.Operation("semantics", ordinal, operator, new ValueExpression.Operand(
        ValueExpression.Kind.NONE, null, null, null, null), -1, 0);
  }

  private static class Fixture extends StorageConsumerExecutionTest.Fixture {
    final Observation field = quality(12, 1, CURVE, Storage.Type.DOUBLE, GRID,
        ValueAggregationTest.quality(VALUE, SemanticType.EXTENSIVE));
    final Observation flood = quality(13, 1, CURVE, Storage.Type.DOUBLE, GRID,
        ValueAggregationTest.quality(RISK, SemanticType.PROBABILITY));

    void fill(Observation input, java.util.function.IntToDoubleFunction value) {
      var storage = manager.getStorage(input);
      var scanner = storage.scan(Scheduler.Event.initialization(), storage.getNativeShardingStrategy(),
          Storage.DoubleScanner.class, false).getFirst();
      for (int i = 0; i < 20; i++) scanner.add(value.applyAsDouble(i));
      storage.finalizeRun(scanner);
    }

    double[] execute(ValueExpression expression, int splits, ValueExpression.Operation mask) {
      var observable = ValueAggregationTest.quality(VALUE, SemanticType.EXTENSIVE);
      observable.applyValueExpression(expression);
      var output = quality(-stores.size(), splits, Data.FillCurve.D2_XY, Storage.Type.DOUBLE, GRID, observable);
      var operands = mask == null ? List.<ValueOperatorPlan.Binding>of() : List.of(
          new ValueOperatorPlan.Binding(mask.operandOwner(), "value_operand_0",
              StorageScan.semantics(flood.getObservable()), flood.getObservable().getArtifactType()));
      var plan = new ValueOperatorPlan(expression, StorageScan.semantics(field.getObservable()),
          StorageScan.semantics(observable), null, operands);
      var transported = Utils.Json.parseObject(Utils.Json.asString(plan), ValueOperatorPlan.class);
      assertEquals(plan, transported);
      var references = new java.util.HashMap<String, Observation>(
          Map.of(Dataflow.SELF_ID, output, ValueOperatorPlan.INPUT, field));
      if (mask != null) references.put("value_operand_0", flood);
      var executor = new ValueOperatorExecutor(transported, output, scope, references, execution);
      assertTrue(executor.execute(Scheduler.Event.initialization(), scope, null),
          () -> String.valueOf(executor.getCause()));
      if (mask != null) assertTrue(output.getMetadata().containsKey(ValueMask.METADATA_KEY));
      var result = new double[20];
      try (var data = StorageReads.open(output, scope, null, CURVE, Storage.DoubleScanner.class)) {
        var scanner = data.scanners().getFirst();
        for (int i = 0; i < result.length; i++) result[i] = scanner.get();
      }
      return result;
    }
  }

  @Test void reductionsCombineAllShardsAndRetainTheOriginalInput() {
    try (var f = new Fixture()) {
      f.fill(f.field, i -> i == 19 ? Double.NaN : i + 1);
      for (var op : List.of(ValueOperator.SUMMED, ValueOperator.TOTAL)) {
        var expression = new ValueExpression(ValueExpression.VERSION, VALUE + " " + op.declaration, List.of(reduce(0, op)));
        for (int splits : List.of(1, 4)) {
          var values = f.execute(expression, splits, null);
          for (int i = 0; i < 19; i++) assertEquals(190, values[i]);
          assertTrue(Double.isNaN(values[19]));
        }
      }
      try (var data = StorageReads.open(f.field, f.scope, null, CURVE, Storage.DoubleScanner.class)) {
        assertEquals(1, data.scanners().getFirst().get());
      }
    }
  }

  @Test void latitudeWeightsSurviveRepartitioningAndOppositeFillCurves() {
    try (var f = new Fixture()) {
      f.fill(f.field, i -> i < 10 ? 10 : 30);
      double expected = 30 - 20 * Math.sin(Math.toRadians(2)) / Math.sin(Math.toRadians(4));
      var expression = new ValueExpression(ValueExpression.VERSION, VALUE + " averaged", List.of(reduce(0, ValueOperator.AVERAGED)));
      for (double value : f.execute(expression, 4, null)) assertEquals(expected, value, 1e-10);
    }
  }

  @Test void floodThresholdBeforeAggregationAndAfterProjectionGiveDifferentResults() {
    try (var f = new Fixture()) {
      f.fill(f.field, i -> i == 0 ? 2_000_001 : 1);
      f.fill(f.flood, i -> i == 0 ? .71 : i == 1 ? Double.NaN : .70);
      for (boolean first : List.of(true, false)) {
        var where = new ValueExpression.Operation("semantics", first ? 0 : 1, ValueOperator.WHERE,
            new ValueExpression.Operand(ValueExpression.Kind.OBSERVABLE, RISK + " > 0.7", null, null, null), -1, 0);
        var test = new ValueExpression.Operation(where.operandOwner(), 0, ValueOperator.GREATER,
            new ValueExpression.Operand(ValueExpression.Kind.NUMBER, "0.7", "0.7", null, null), -1, 0);
        var total = reduce(first ? 1 : 0, ValueOperator.TOTAL);
        var expression = new ValueExpression(ValueExpression.VERSION, first ? "(" + VALUE + " where " + RISK + " > 0.7) total"
            : VALUE + " total where " + RISK + " > 0.7",
            first ? List.of(where, test, total) : List.of(total, where, test));
        var values = f.execute(expression, 4, where);
        assertEquals(first ? 2_000_001 : 2_000_020, values[0]);
        for (int i = 1; i < values.length; i++) assertTrue(Double.isNaN(values[i]));
      }
    }
  }
}
