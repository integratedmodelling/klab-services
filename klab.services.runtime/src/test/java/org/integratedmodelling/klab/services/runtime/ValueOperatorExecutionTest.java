package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.ValueMask;
import org.ojalgo.array.BufferArray;
import static org.mockito.Mockito.*;
import java.util.Map;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.storage.StorageReads;
import org.integratedmodelling.klab.utilities.Utils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ValueOperatorExecutionTest {
  @BeforeAll static void configure() { ServiceConfiguration.injectInstantiators(); }

  private static ValueOperatorPlan plan(Observation input, Observation output, boolean reverse) {
    var operations = new ArrayList<ValueExpression.Operation>();
    for (int i = 0; i < 2; i++) {
      boolean times = (i == 0) != reverse;
      var value = times ? "2" : "3";
      operations.add(new ValueExpression.Operation("semantics", i,
          times ? ValueOperator.TIMES : ValueOperator.MINUS, new ValueExpression.Operand(
              ValueExpression.Kind.NUMBER, value, value, null, null), -1, 0));
    }
    var result = (ObservableImpl) output.getObservable();
    var expression = new ValueExpression(ValueExpression.VERSION, result.getUrn()
        + (reverse ? " minus 3 times 2" : " times 2 minus 3"), operations);
    result.applyValueExpression(expression);
    return new ValueOperatorPlan(expression, StorageScan.semantics(input.getObservable()),
        StorageScan.semantics(result), null);
  }

  private static ActuatorImpl actuator(Observation observation, String name, Actuator.Type type) {
    var actuator = new ActuatorImpl();
    actuator.setObservation(Observation.forTransport(observation));
    actuator.setName(name);
    actuator.setId(observation.getId());
    actuator.setActuatorType(type);
    return actuator;
  }

  @Test void actuatorRoundTripAndDistinctWritersPreserveBothOrdersAndTheReadOnlyInput() throws Exception {
    try (var fixture = new StorageConsumerExecutionTest.Fixture()) {
      var input = fixture.quality(51, 2, Data.FillCurve.D2_XInvY, Storage.Type.DOUBLE,
          StorageConsumerExecutionTest.GRID);
      var storage = fixture.manager.getStorage(input);
      for (var scanner : storage.scan(Scheduler.Event.initialization(),
          storage.getNativeShardingStrategy(), Storage.DoubleScanner.class, false)) {
        while (scanner.hasNext()) scanner.add(4);
        storage.finalizeRun(scanner);
      }
      for (boolean reverse : new boolean[]{false, true}) {
        var output = fixture.quality(reverse ? -3 : -2, 4, Data.FillCurve.D2_XY, Storage.Type.DOUBLE,
            StorageConsumerExecutionTest.GRID);
        var plan = plan(input, output, reverse);
        assertNotEquals(plan.input().meaning(), plan.result().meaning());
        var root = actuator(output, "adjusted", Actuator.Type.OBSERVE);
        root.getData().put(ValueOperatorPlan.DATA_KEY, Utils.Json.asString(plan));
        root.getChildren().add(actuator(input, ValueOperatorPlan.INPUT, Actuator.Type.REFERENCE));
        var mapper = org.integratedmodelling.common.data.jackson.JacksonConfiguration.newObjectMapper();
        var transported = mapper.readValue(mapper.writerFor(Actuator.class).writeValueAsBytes(root),
            Actuator.class);
        CompiledDataflow.validateSupportedPlan(transported);
        var restored = Utils.Json.parseObject(transported.getData().get(ValueOperatorPlan.DATA_KEY)
            .toString(), ValueOperatorPlan.class);
        assertEquals(plan, restored);
        var executor = new ValueOperatorExecutor(restored, output, fixture.scope,
            Map.of(Dataflow.SELF_ID, output, ValueOperatorPlan.INPUT, input), fixture.execution);
        assertTrue(executor.execute(Scheduler.Event.initialization(), fixture.scope, null),
            () -> String.valueOf(executor.getCause()));
        assertValues(output, reverse ? 2 : 5, fixture);
        assertValues(input, 4, fixture);

        transported.getData().remove(ValueOperatorPlan.DATA_KEY);
        assertThrows(IllegalArgumentException.class, () -> CompiledDataflow.validateSupportedPlan(transported));
        transported.getData().put(Actuator.PRODUCING_MODELS_KEY, java.util.List.of("test:model"));
        assertDoesNotThrow(() -> CompiledDataflow.validateSupportedPlan(transported));
        root.getChildren().clear();
        root.getChildren().add(actuator(output, ValueOperatorPlan.INPUT, Actuator.Type.REFERENCE));
        assertThrows(IllegalArgumentException.class, () -> CompiledDataflow.validateSupportedPlan(root));
      }
    }
  }

  private static ObservableImpl quality(String name, SemanticType type) {
    var concept = new ConceptImpl();
    concept.setName(name);
    concept.setUrn(name);
    concept.setReferenceName(name.replace(' ', '_'));
    concept.getType().addAll(List.of(SemanticType.QUALITY, type));
    return ObservableImpl.promote(concept, null);
  }

  private static ValueExpression.Operation number(String owner, int index, ValueOperator op, String value) {
    return new ValueExpression.Operation(owner, index, op,
        new ValueExpression.Operand(ValueExpression.Kind.NUMBER, value, value, null, null), -1, 0);
  }

  private static ValueExpression.Operation field(String owner, int index, ValueOperator op, String source) {
    return new ValueExpression.Operation(owner, index, op,
        new ValueExpression.Operand(ValueExpression.Kind.OBSERVABLE, source, null, null, null), -1, 0);
  }

  private static ValueOperatorPlan.Binding binding(ValueExpression.Operation op, String port, Observation field) {
    return new ValueOperatorPlan.Binding(op.operandOwner(), port, StorageScan.semantics(field.getObservable()),
        field.getObservable().getArtifactType());
  }

  @Test void buildingPresenceWhereFloodDistinguishesFalseExclusionAndUnknownAfterTransport() throws Exception {
    try (var fixture = new StorageConsumerExecutionTest.Fixture()) {
      when(fixture.manager.getBooleanBuffer(anyLong())).thenAnswer(call ->
          (BufferArray) BufferArray.Z008.make(call.getArgument(0, Long.class)));
      String building = "presence of infrastructure:Building";
      String probability = "probability of earth:Flood";
      var grid = StorageConsumerExecutionTest.GRID;
      var curve = Data.FillCurve.D2_YX;
      var base = fixture.quality(51, 1, curve, Storage.Type.BOOLEAN, grid, quality(building, SemanticType.PRESENCE));
      var flood = fixture.quality(52, 1, curve, Storage.Type.DOUBLE, grid, quality(probability, SemanticType.PROBABILITY));
      var event = Scheduler.Event.initialization();
      var presence = fixture.manager.getStorage(base);
      var risk = fixture.manager.getStorage(flood);
      var values = presence.scan(event, presence.getNativeShardingStrategy(), Storage.BooleanScanner.class, false).getFirst();
      var probabilities = risk.scan(event, risk.getNativeShardingStrategy(), Storage.DoubleScanner.class, false).getFirst();
      double[] risks = {.71, .70, .90, .90, Double.NaN, .69};
      for (int i = 0; i < 20; i++) {
        if (i == 3) values.addMissing();
        else values.add(i != 2);
        probabilities.add(i < risks.length ? risks[i] : .71);
      }
      presence.finalizeRun(values);
      risk.finalizeRun(probabilities);
      var where = field("semantics", 0, ValueOperator.WHERE, probability + " > 0.7");
      var expression = new ValueExpression(ValueExpression.VERSION, building + " where " + probability + " > 0.7",
          List.of(where, number(where.operandOwner(), 0, ValueOperator.GREATER, "0.7")));
      var result = quality(building, SemanticType.PRESENCE);
      result.applyValueExpression(expression);
      var output = fixture.quality(-2, 1, curve, Storage.Type.BOOLEAN, grid, result);
      var port = "value_operand_0";
      var plan = new ValueOperatorPlan(expression, StorageScan.semantics(base.getObservable()),
          StorageScan.semantics(result), null, List.of(binding(where, port, flood)));
      var root = actuator(output, "exposed", Actuator.Type.OBSERVE);
      root.getData().put(ValueOperatorPlan.DATA_KEY, Utils.Json.asString(plan));
      root.getChildren().add(actuator(base, ValueOperatorPlan.INPUT, Actuator.Type.REFERENCE));
      root.getChildren().add(actuator(flood, port, Actuator.Type.REFERENCE));
      var mapper = org.integratedmodelling.common.data.jackson.JacksonConfiguration.newObjectMapper();
      var transported = mapper.readValue(mapper.writerFor(Actuator.class).writeValueAsBytes(root), Actuator.class);
      CompiledDataflow.validateSupportedPlan(transported);
      var restored = Utils.Json.parseObject(transported.getData().get(ValueOperatorPlan.DATA_KEY)
          .toString(), ValueOperatorPlan.class);
      assertEquals(plan, restored);
      var executor = new ValueOperatorExecutor(restored, output, fixture.scope, Map.of(
          Dataflow.SELF_ID, output, ValueOperatorPlan.INPUT, base, port, flood), fixture.execution);
      assertTrue(executor.execute(event, fixture.scope, null), () -> String.valueOf(executor.getCause()));
      try (var read = StorageReads.open(output, fixture.scope, null, curve, Storage.BooleanScanner.class)) {
        var scan = read.scanners().getFirst();
        for (int i = 0; i < 20; i++) {
          boolean valid = i == 0 || i == 2 || i >= 6;
          assertEquals(valid, scan.isValid(), "validity at " + i);
          boolean value = scan.get();
          if (valid) assertEquals(i != 2, value, "presence at " + i);
        }
      }
      var mask = Utils.Json.parseObject(Observation.forTransport(output).getMetadata()
          .get(ValueMask.METADATA_KEY).toString(), ValueMask.class);
      assertEquals(1, mask.parts().size());
      assertEquals(curve, mask.parts().getFirst().curve());
      assertArrayEquals(new int[]{1, 5}, mask.parts().getFirst().exclusions().stream().toArray());
      assertFalse(flood.getMetadata().containsKey(ValueMask.METADATA_KEY));
      var undo = org.mockito.ArgumentCaptor.forClass(Runnable.class);
      verify(fixture.scope.getCurrentTransaction(), atLeastOnce()).afterRollback(undo.capture());
      undo.getAllValues().reversed().forEach(Runnable::run);
      assertFalse(output.getMetadata().containsKey(ValueMask.METADATA_KEY));
      transported.getChildren().removeLast();
      assertThrows(IllegalArgumentException.class, () -> CompiledDataflow.validateSupportedPlan(transported));
      root.getChildren().set(1, actuator(base, port, Actuator.Type.REFERENCE));
      assertThrows(IllegalArgumentException.class, () -> CompiledDataflow.validateSupportedPlan(root));
    }
  }

  @Test void nestedWhenAndObservableEqualityReuseOneFieldWithoutAdvancingItTwice() {
    try (var fixture = new StorageConsumerExecutionTest.Fixture()) {
      var input = fixture.quality(51, 2, Data.FillCurve.D2_XInvY, Storage.Type.DOUBLE, StorageConsumerExecutionTest.GRID);
      var storage = fixture.manager.getStorage(input);
      for (var scanner : storage.scan(Scheduler.Event.initialization(),
          storage.getNativeShardingStrategy(), Storage.DoubleScanner.class, false)) {
        while (scanner.hasNext()) scanner.add(4);
        storage.finalizeRun(scanner);
      }
      var output = fixture.quality(-2, 4, Data.FillCurve.D2_XY, Storage.Type.DOUBLE, StorageConsumerExecutionTest.GRID);
      var observable = (ObservableImpl) output.getObservable();
      var when = field("semantics", 1, ValueOperator.WHEN, "test:quality times 2 == test:quality plus 4");
      var same = field(when.operandOwner(), 1, ValueOperator.SAMEAS, "test:quality plus 4");
      var expression = new ValueExpression(ValueExpression.VERSION, "test:quality plus 3 when " + when.operand().source(), List.of(
          number("semantics", 0, ValueOperator.PLUS, "3"), when,
          number(when.operandOwner(), 0, ValueOperator.TIMES, "2"), same,
          number(same.operandOwner(), 0, ValueOperator.PLUS, "4")));
      observable.applyValueExpression(expression);
      var plan = new ValueOperatorPlan(expression, StorageScan.semantics(input.getObservable()),
          StorageScan.semantics(observable), null, List.of(
              binding(when, ValueOperatorPlan.INPUT, input), binding(same, ValueOperatorPlan.INPUT, input)));
      assertEquals(1, plan.inputs().size());
      var executor = new ValueOperatorExecutor(plan, output, fixture.scope,
          Map.of(Dataflow.SELF_ID, output, ValueOperatorPlan.INPUT, input), fixture.execution);
      assertTrue(executor.execute(Scheduler.Event.initialization(), fixture.scope, null),
          () -> String.valueOf(executor.getCause()));
      assertValues(output, 7, fixture);
      assertValues(input, 4, fixture);
      assertFalse(output.getMetadata().containsKey(ValueMask.METADATA_KEY));
    }
  }

  private static void assertValues(Observation observation, double expected,
      StorageConsumerExecutionTest.Fixture fixture) {
    try (var read = StorageReads.open(observation, fixture.scope, null, Data.FillCurve.D2_YX,
        Storage.DoubleScanner.class)) {
      int count = 0;
      for (var scanner : read.scanners()) {
        while (scanner.hasNext()) {
          assertEquals(expected, scanner.get());
          count++;
        }
      }
      assertEquals(20, count);
    }
  }
}
