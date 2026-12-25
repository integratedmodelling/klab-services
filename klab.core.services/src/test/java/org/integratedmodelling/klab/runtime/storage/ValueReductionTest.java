package org.integratedmodelling.klab.runtime.storage;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.data.mediation.classification.DataKey;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.SingularContextBinding;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityRequest;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ValueReductionTest {
  private static final String BUILDING = "infrastructure:Building";
  private static final String CLASS = "type of test:Cover";
  private static final String VALUE = "test:Amount";
  private static final String GRID = "S2(3,1){proj=EPSG:3857,shape=EPSG:3857 POLYGON ((0 0&comma;0 1&comma;3 1&comma;3 0&comma;0 0))}";

  @BeforeAll static void configure() { ServiceConfiguration.injectInstantiators(); }

  private static StorageScan.Semantics semantics(String name) {
    return new StorageScan.Semantics(name, "", "", "", "", name);
  }

  private static ValueOperatorPlan plan(ValueOperator grouping, ValueOperator reduction, String key) {
    var group = new ValueExpression.Operation("semantics", 0, grouping,
        new ValueExpression.Operand(ValueExpression.Kind.OBSERVABLE, key, null, null, null), -1, 0);
    var reduce = new ValueExpression.Operation("semantics", 1, reduction,
        new ValueExpression.Operand(ValueExpression.Kind.NONE, null, null, null, null), -1, 0);
    String declaration = "(" + VALUE + " " + grouping.declaration + " " + key + ") " + reduction.declaration;
    var expression = new ValueExpression(ValueExpression.VERSION, declaration, List.of(group, reduce));
    return new ValueOperatorPlan(expression, semantics(VALUE), semantics(declaration), null,
        key.equals(CLASS) ? List.of(new ValueOperatorPlan.Binding(group.operandOwner(),
            "value_operand_0", semantics(CLASS), Artifact.Type.CONCEPT)) : List.of(), null,
        key.equals(BUILDING) ? new MemberQualityRequest(
            new SingularContextBinding(1, "test:1", "earth:Region", GRID, VALUE, "reasoner", 3),
            "each " + BUILDING, VALUE) : null);
  }

  private static ConceptImpl concept(String urn) {
    var ret = new ConceptImpl();
    ret.setUrn(urn);
    ret.setName(urn);
    return ret;
  }

  private static Observation member(long id, double from, double to) {
    var ret = mock(Observation.class);
    when(ret.getId()).thenReturn(id);
    String wkt = "POLYGON ((" + from + " 0," + from + " 1," + to + " 1," + to + " 0," + from + " 0))";
    when(ret.getGeometry()).thenReturn(Geometry.create("s2(1,1){proj=EPSG:3857,shape=EPSG:3857 "
        + wkt.replace(",", "&comma;") + "}"));
    return ret;
  }

  private static StorageScan.Cell cell(int x) {
    return new StorageScan.Cell(x, 0, "EPSG:3857", List.of(new StorageScan.CellBounds(x, x + 1, 0, 1)));
  }

  @Test void partialBuildingAreasSplitAmountsAndOverlapsPreserveSeparateValues() {
    var members = List.of(member(11, 0, 1.5), member(12, 1, 3), member(13, 2, 3));
    for (var op : List.of(ValueOperator.SUMMED, ValueOperator.AVERAGED)) {
      var index = new ValueReduction(plan(ValueOperator.BY, op, BUILDING),
          Geometry.create(GRID), null, null, null, members);
      index.visit(null, cell(0), 30, 1, true);
      index.visit(null, cell(1), 60, 1, true);
      // Cell two has no data. Neither index edge nor missing data supplies a zero.
      boolean sum = op == ValueOperator.SUMMED;
      assertEquals(List.of(new ValueOperatorPlan.Group("11", 2, sum ? 60. : 40.),
          new ValueOperatorPlan.Group("12", 1, 60.), new ValueOperatorPlan.Group("13", 0, null)), index.summary());
      assertEquals(sum ? 60 : 40, index.visit(null, cell(0), 30, 1, false));
      double shared = index.visit(null, cell(1), 60, 1, false);
      if (sum) assertEquals(60, shared);
      else assertTrue(Double.isNaN(shared));
    }
  }

  @Test void dynamicWeightsAndCompensatedAmounts() {
    var mean = new ValueReduction.Bucket();
    mean.add(10, 2, 2, 1000, true);
    mean.add(30, 1, 1, 6000, true);
    mean.add(Double.NaN, 1, 1, 6000, true);
    assertEquals(25, mean.value(true));
    var sum = new ValueReduction.Bucket();
    for (var n : new double[]{1e16, 1, -1e16}) sum.add(n, 1, 1, 1, false);
    assertEquals(1, sum.value(false));
    assertThrows(IllegalArgumentException.class, () -> mean.add(1, 1, 1, 0, true));
    assertThrows(IllegalArgumentException.class, () -> mean.add(Double.POSITIVE_INFINITY, 1, 1, 1, true));
  }

  @Test void classKeysUseSemanticIdentityAcrossDictionariesAndOneHierarchyPass() {
    var reasoner = mock(Reasoner.class);
    var field = mock(Observable.class);
    when(field.is(SemanticType.CLASS)).thenReturn(true);
    var root = concept("test:Cover");
    var a = concept("test:Built");
    var b = concept("test:Natural");
    var roof = concept("test:Roof");
    when(reasoner.describedType(field)).thenReturn(root);
    when(reasoner.children(root)).thenReturn(List.of(a, b));
    when(reasoner.allParents(roof)).thenReturn(List.of(a, root));
    var scanner = mock(Storage.KeyScanner.class);
    var other = mock(Storage.KeyScanner.class);
    for (var source : List.of(scanner, other)) {
      var dictionary = mock(DataKey.class);
      when(source.key()).thenReturn(dictionary);
      when(dictionary.size()).thenReturn(3);
      when(dictionary.lookup(0)).thenReturn(source == scanner ? a : b);
      when(dictionary.lookup(1)).thenReturn(roof);
      when(dictionary.lookup(2)).thenReturn(source == scanner ? b : a);
    }
    for (var grouping : List.of(ValueOperator.BY, ValueOperator.DOWN_TO)) {
      var index = new ValueReduction(plan(grouping, ValueOperator.TOTAL, CLASS),
          Geometry.create(GRID), reasoner, field, List.of(scanner, other), null);
      index.visit(a, null, 2, 1, true);
      index.visit(roof, null, 5, 1, true);
      index.visit(null, null, 10, 1, true);
      for (int i = 0; i < 100; i++)
        assertEquals(grouping == ValueOperator.BY ? 5 : 7, index.visit(roof, null, 5, 1, false));
      assertTrue(Double.isNaN(index.visit(b, null, 5, 1, false)));
      assertTrue(Double.isNaN(index.visit(null, null, 5, 1, false)));
    }
    verify(reasoner).children(root);
    verify(reasoner).allParents(roof);
    for (var bad : List.of(List.of(root), List.of(root, a, b))) {
      doReturn(bad).when(reasoner).allParents(roof);
      assertThrows(IllegalArgumentException.class, () -> new ValueReduction(
          plan(ValueOperator.DOWN_TO, ValueOperator.TOTAL, CLASS), Geometry.create(GRID), reasoner, field,
          List.of(scanner), null));
    }
  }
}
