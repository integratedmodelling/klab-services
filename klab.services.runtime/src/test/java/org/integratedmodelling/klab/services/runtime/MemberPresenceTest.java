package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.data.mediation.impl.CurrencyImpl;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.SingularContextBinding;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollectionImpl;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityRequest;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.storage.MemberFootprints;
import org.integratedmodelling.klab.runtime.storage.StorageReads;
import org.integratedmodelling.klab.runtime.storage.ValueConditionKernel;
import org.integratedmodelling.klab.utilities.Utils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.ojalgo.array.BufferArray;

class MemberPresenceTest {
  private static final String GRID = StorageConsumerExecutionTest.GRID;
  private static final String BUILDING = "infrastructure:Building";
  private static final String MONEY = "economics:MarketValue";
  private static final String FLOOD = "probability of earth:Flood";
  private static final String PORT = "value_operand_0";
  private static final Data.FillCurve CURVE = Data.FillCurve.D2_YX;

  @BeforeAll static void configure() { ServiceConfiguration.injectInstantiators(); }

  private static ObservableImpl observable(String name, SemanticType type) {
    var concept = new ConceptImpl();
    concept.setName(name);
    concept.setUrn(name);
    concept.setReferenceName(name.replace(' ', '_'));
    concept.getType().add(type);
    if (type != SemanticType.SUBJECT) concept.getType().add(SemanticType.QUALITY);
    return ObservableImpl.promote(concept, null);
  }

  private static ValueExpression.Operation field(String owner, ValueOperator operator, String term) {
    return new ValueExpression.Operation(owner, 0, operator,
        new ValueExpression.Operand(ValueExpression.Kind.OBSERVABLE, term, null, null, null), -1, 0);
  }

  private static class Fixture extends StorageConsumerExecutionTest.Fixture {
    final MemberQualityCollectionImpl view = new MemberQualityCollectionImpl();
    final ObservableImpl measured = observable(MONEY, SemanticType.MONEY);
    final ObservableImpl result = observable("presence of " + BUILDING, SemanticType.PRESENCE);
    final Observation flood = quality(44, 1, CURVE, Storage.Type.DOUBLE, GRID,
        observable(FLOOD, SemanticType.PROBABILITY));
    final ValueOperatorPlan plan;

    Fixture(ValueOperator operator, boolean masked) {
      when(manager.getBooleanBuffer(anyLong())).thenAnswer(call ->
          (BufferArray) BufferArray.Z008.make(call.getArgument(0, Long.class)));
      measured.setCurrency(new CurrencyImpl("EUR@2015"));
      measured.setUrn(MONEY + " in EUR@2015");
      var container = new SingularContextBinding(1, "test:1", "earth:Region",
          GRID, measured.getUrn(), "reasoner", 3);
      view.setRequest(new MemberQualityRequest(container, "each " + BUILDING, measured.getUrn()));
      var ops = new ArrayList<ValueExpression.Operation>();
      var bindings = new ArrayList<ValueOperatorPlan.Binding>();
      var selector = field("semantics.observable.observable", operator, MONEY + " > 2000000.EUR@2015");
      var text = "presence of (" + BUILDING + " " + operator.declaration + " " + selector.operand().source() + ")";
      if (masked) {
        var where = field("semantics", ValueOperator.WHERE, FLOOD + " > 0.7");
        text += " where " + where.operand().source();
        ops.add(where);
        ops.add(new ValueExpression.Operation(where.operandOwner(), 0, ValueOperator.GREATER,
            new ValueExpression.Operand(ValueExpression.Kind.NUMBER, "0.7", "0.7", null, null), -1, 0));
        bindings.add(new ValueOperatorPlan.Binding(where.operandOwner(), PORT,
            StorageScan.semantics(flood.getObservable()), flood.getObservable().getArtifactType()));
      }
      ops.add(selector);
      ops.add(new ValueExpression.Operation(selector.operandOwner(), 0, ValueOperator.GREATER,
          new ValueExpression.Operand(ValueExpression.Kind.QUANTITY, "2000000.EUR@2015",
              "2000000", null, "EUR@2015"), -1, 0));
      var base = StorageScan.semantics(result);
      result.applyValueExpression(new ValueExpression(ValueExpression.VERSION, text, ops));
      var original = new ValueOperatorPlan(result.getValueExpression(), base, StorageScan.semantics(result),
          null, bindings, view.getRequest());
      plan = Utils.Json.parseObject(Utils.Json.asString(original), ValueOperatorPlan.class);
      assertEquals(original, plan);
    }

    void write(Observation observation, double... values) {
      var storage = manager.getStorage(observation);
      var scanner = storage.scan(Scheduler.Event.initialization(), storage.getNativeShardingStrategy(),
          Storage.DoubleScanner.class, false).getFirst();
      for (double value : values) scanner.add(value);
      assertFalse(scanner.hasNext());
      storage.finalizeRun(scanner);
    }

    void building(int id, int start, int end, double euros) {
      String footprint = "EPSG:4326 POLYGON ((" + start + " 0," + start + " 4," + end + " 4,"
          + end + " 0," + start + " 0))";
      String support = GRID.substring(0, GRID.indexOf("S2")) + "s2(1,1){proj=EPSG:4326,shape="
          + footprint.replace(",", "&comma;") + "}";
      var building = new ObservationImpl();
      building.setObservable(observable(BUILDING, SemanticType.SUBJECT));
      building.setId(id);
      building.setUrn("test:" + id);
      building.setGeometry(Geometry.create(support));
      var price = quality(100 + id, 1, CURVE, Storage.Type.DOUBLE, support, measured);
      price.setParentId(id);
      write(price, euros);
      when(scope.getObservation(price.getId())).thenReturn(price);
      view.getEntries().add(new MemberQualityCollectionImpl.EntryImpl(building, price));
    }

    MemberFootprints select() {
      return MemberFootprints.read(plan, measured, view, Geometry.create(GRID), scope);
    }

    Boolean[] read(MemberFootprints footprints) {
      var output = quality(-3, 1, CURVE, Storage.Type.BOOLEAN, GRID, result);
      var storage = manager.getStorage(output);
      var destination = storage.scan(Scheduler.Event.initialization(), storage.getNativeShardingStrategy(),
          Storage.BooleanScanner.class, false).getFirst();
      var kernel = new ValueConditionKernel(plan, result, Map.of(PORT, flood), null);
      if (plan.inputs().isEmpty()) {
        kernel.apply(Map.of(), destination, () -> false, footprints);
      } else {
        try (var source = StorageReads.open(flood, scope, null, CURVE, Storage.DoubleScanner.class)) {
          kernel.apply(Map.of(PORT, source.scanners().getFirst()), destination, () -> false, footprints);
        }
      }
      storage.finalizeRun(destination);
      var cells = new Boolean[20];
      try (var data = StorageReads.open(output, scope, null, CURVE, Storage.BooleanScanner.class)) {
        var scanner = data.scanners().getFirst();
        for (int i = 0; i < cells.length; i++) {
          boolean valid = scanner.isValid();
          boolean present = scanner.get();
          cells[i] = valid ? present : null;
        }
      }
      return cells;
    }
  }

  @Test void whosePriceExceedsTwoMillion2015EurosWhereFloodExceedsPointSeven() {
    try (var f = new Fixture(ValueOperator.WHOSE, true)) {
      f.building(11, 0, 2, 2_000_001);
      f.building(12, 2, 3, 2_000_000);
      f.building(13, 1, 2, Double.NaN);
      f.building(14, 4, 5, Double.NaN);
      f.write(f.flood, .71, .70, .90, .90, .90, Double.NaN, .71, .71, .71, .71,
          .71, .71, .71, .71, .71, .71, .71, .71, .71, .71);
      var selected = f.select();
      assertEquals(List.of(new ValueOperatorPlan.Evidence(11, 111, true),
          new ValueOperatorPlan.Evidence(12, 112, false),
          new ValueOperatorPlan.Evidence(13, 113, null),
          new ValueOperatorPlan.Evidence(14, 114, null)), selected.evidence());
      assertArrayEquals(new Boolean[]{true, null, false, false, null, null, true, false, false, null,
          true, true, false, false, null, true, true, false, false, null}, f.read(selected));
    }
  }

  @Test void withoutKeepsOnlyKnownNonMatchesAndDoesNotPromoteUnknownToTrue() {
    try (var f = new Fixture(ValueOperator.WITHOUT, false)) {
      f.building(11, 0, 1, 2_000_001);
      f.building(12, 1, 2, 2_000_000);
      f.building(13, 2, 3, 1_999_999);
      f.building(14, 3, 4, Double.NaN);
      var cells = f.read(f.select());
      assertArrayEquals(new Boolean[]{false, true, true, null, false},
          java.util.Arrays.copyOf(cells, 5));
    }
  }

  @Test void completedDiscoveryCanReturnTheSamePolygonWithoutTheGrid() {
    var requested = Geometry.create(GRID);
    var actual = GRID.replace("S2(5,4)", "s2(1,1)");
    assertTrue(MemberFootprints.sameDomain(Geometry.create(actual), requested));
    assertFalse(MemberFootprints.sameDomain(Geometry.create(actual.replace("tend=10000", "tend=9000")), requested));
    assertFalse(MemberFootprints.sameDomain(Geometry.create(actual.replace("4326", "3857")), requested));
    // Identical envelope but a triangular gap.
    assertFalse(MemberFootprints.sameDomain(Geometry.create(actual.replace("5 4&comma;", "")), requested));
  }

  @Test void staleDenominationAndInterruptedReadsCannotProduceEvidence() {
    try (var f = new Fixture(ValueOperator.WHOSE, false)) {
      f.building(11, 0, 1, 2_000_001);
      var other = observable(MONEY, SemanticType.MONEY);
      other.setCurrency(new CurrencyImpl("USD@2015"));
      other.setUrn(MONEY + " in USD@2015");
      assertThrows(IllegalArgumentException.class, () ->
          MemberFootprints.read(f.plan, other, f.view, Geometry.create(GRID), f.scope));
      when(f.scope.isInterrupted()).thenReturn(true);
      assertThrows(java.util.concurrent.CancellationException.class, f::select);
    }
  }

  @Test void completeEmptyDiscoveryMeansKnownAbsence() {
    try (var f = new Fixture(ValueOperator.WHOSE, false)) {
      var selection = f.select();
      assertTrue(selection.evidence().isEmpty());
      for (Boolean value : f.read(selection)) assertEquals(Boolean.FALSE, value);
    }
  }
}
