package org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.digitaltwin.*;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.services.runtime.CompiledDataflow;
import org.integratedmodelling.klab.utilities.Utils;
import org.junit.jupiter.api.*;

class ComputationalClosureTest {
  @BeforeAll static void configure() { org.integratedmodelling.klab.configuration.ServiceConfiguration.injectInstantiators(); }
  static void plan(Observation target, Observation... inputs) {
    var plan = new ActuatorImpl(); plan.setName("compute"); plan.setObservation(target);
    plan.setActuatorType(Actuator.Type.RESOLVE); plan.getComputation().add(new ServiceCallImpl("test.compute"));
    for (var input : inputs) {
      var child = new ActuatorImpl(); child.setName(input.getUrn()); child.setObservation(input);
      child.setActuatorType(Actuator.Type.REFERENCE); plan.getChildren().add(child);
    }
    target.getMetadata().put(Scheduler.PLAN_METADATA_KEY, Utils.Json.asString(CompiledDataflow.portableOccurrencePlan(plan)));
  }

  @Test void scalarOutputIsRecomputedBetweenItsInputAndDownstreamModel() {
    var base = OccurrenceRegistrationTest.observation("Height", SemanticType.QUALITY, 1);
    var derived = OccurrenceRegistrationTest.observation("Height", SemanticType.QUALITY, 2);
    var risk = OccurrenceRegistrationTest.observation("Risk", SemanticType.QUALITY, 3);
    for (var o : List.of(base, derived, risk)) o.setParentId(10);
    base.setInherited(true);
    var expression = new ValueExpression(ValueExpression.VERSION, "test:Height times 2", List.of(
        new ValueExpression.Operation("semantics", 0, ValueOperator.TIMES,
            new ValueExpression.Operand(ValueExpression.Kind.NUMBER, "2", "2", null, null), -1, 0)));
    ((ObservableImpl) derived.getObservable()).applyValueExpression(expression);
    var scalar = new ActuatorImpl();
    scalar.setActuatorType(Actuator.Type.OBSERVE);
    scalar.setObservation(derived);
    var child = new ActuatorImpl();
    child.setActuatorType(Actuator.Type.REFERENCE);
    child.setName(ValueOperatorPlan.INPUT);
    child.setObservation(base);
    scalar.getChildren().add(child);
    scalar.getData().put(ValueOperatorPlan.DATA_KEY, Utils.Json.asString(new ValueOperatorPlan(
        expression, StorageScan.semantics(base.getObservable()), StorageScan.semantics(derived.getObservable()), null)));
    derived.getMetadata().put(Scheduler.PLAN_METADATA_KEY,
        Utils.Json.asString(CompiledDataflow.portableOccurrencePlan(scalar)));
    plan(risk, derived);
    var edges = List.of(ConsequenceClosureTest.link(base, derived, ProcessPlan.PREREQUISITE, 10),
        ConsequenceClosureTest.link(derived, risk, ProcessPlan.PREREQUISITE, 10));
    var graph = mock(KnowledgeGraph.class);
    var scope = mock(ContextScope.class);
    when(graph.isObservationCurrent(any(), same(scope))).thenReturn(true);
    when(graph.getLinks(any(), eq(GraphModel.Relationship.Direction.OUTGOING), same(scope),
        eq(GraphModel.Relationship.AFFECTS)))
        .thenAnswer(call -> edges.stream().filter(e -> e.source() == call.getArgument(0)).toList());
    assertEquals(List.of(derived, risk), ComputationalClosure.inherited(List.of(base), 10, graph, scope));
    verify(graph, times(3)).getLinks(any(), eq(GraphModel.Relationship.Direction.OUTGOING),
        same(scope), eq(GraphModel.Relationship.AFFECTS));
  }

  @Test void inheritedClosureRequiresTheActualBearerAndDeduplicatesConvergingPaths() {
    var first=OccurrenceRegistrationTest.observation("elevation",SemanticType.QUALITY,1);
    var second=OccurrenceRegistrationTest.observation("surface",SemanticType.QUALITY,2);
    var depth=OccurrenceRegistrationTest.observation("depth",SemanticType.QUALITY,3);
    var risk=OccurrenceRegistrationTest.observation("risk",SemanticType.QUALITY,4);
    var elsewhere=OccurrenceRegistrationTest.observation("otherSite",SemanticType.QUALITY,5);
    for (var o:List.of(first,second,depth,risk)) o.setParentId(10);
    first.setInherited(true); second.setInherited(true); elsewhere.setParentId(20);
    plan(depth,first,second); plan(risk,depth,second);
    var edges=List.of(ConsequenceClosureTest.link(first,depth,ProcessPlan.PREREQUISITE,10),
        ConsequenceClosureTest.link(second,depth,ProcessPlan.PREREQUISITE,10),
        ConsequenceClosureTest.link(second,risk,ProcessPlan.PREREQUISITE,10),
        ConsequenceClosureTest.link(depth,risk,ProcessPlan.PREREQUISITE,10),
        ConsequenceClosureTest.link(first,elsewhere,ProcessPlan.PREREQUISITE,20));
    var graph=mock(KnowledgeGraph.class); var scope=mock(ContextScope.class);
    when(graph.isObservationCurrent(any(),same(scope))).thenReturn(true);
    when(graph.getLinks(any(),eq(GraphModel.Relationship.Direction.OUTGOING),same(scope),eq(GraphModel.Relationship.AFFECTS)))
        .thenAnswer(call -> edges.stream().filter(e -> e.source()==call.getArgument(0)).toList());
    assertEquals(List.of(depth,risk),ComputationalClosure.inherited(List.of(first,second),10,graph,scope));
    assertThrows(IllegalStateException.class,() -> ComputationalClosure.inherited(List.of(first),20,graph,scope));
    verify(graph,times(4)).getLinks(any(),eq(GraphModel.Relationship.Direction.OUTGOING),same(scope),eq(GraphModel.Relationship.AFFECTS));
  }

  @Test void semanticCyclesDoNotExecuteButOriginalComputationPathsDo() {
    var process = OccurrenceRegistrationTest.observation("process",SemanticType.PROCESS,1);
    var a = OccurrenceRegistrationTest.observation("a",SemanticType.QUALITY,2);
    var b = OccurrenceRegistrationTest.observation("b",SemanticType.QUALITY,3);
    var c = OccurrenceRegistrationTest.observation("c",SemanticType.QUALITY,4);
    var onlySemantic = OccurrenceRegistrationTest.observation("semantic",SemanticType.QUALITY,5);
    var foreign = OccurrenceRegistrationTest.observation("foreign",SemanticType.QUALITY,6);
    foreign.setParentId(20);
    plan(b,a); plan(c,a,b);
    var links = new ArrayList<KnowledgeGraph.Link>(List.of(
        ConsequenceClosureTest.link(process,a,ProcessPlan.INFLUENCE,10),
        ConsequenceClosureTest.link(b,a,ProcessPlan.DESCRIPTIVE,10),
        ConsequenceClosureTest.link(a,onlySemantic,ProcessPlan.DESCRIPTIVE,10),
        ConsequenceClosureTest.link(onlySemantic,a,ProcessPlan.DESCRIPTIVE,10),
        ConsequenceClosureTest.link(a,b,ProcessPlan.PREREQUISITE,10),
        ConsequenceClosureTest.link(a,c,ProcessPlan.PREREQUISITE,10),
        ConsequenceClosureTest.link(b,c,ProcessPlan.PREREQUISITE,10),
        ConsequenceClosureTest.link(a,foreign,ProcessPlan.PREREQUISITE,10)));
    var graph = mock(KnowledgeGraph.class); var scope = mock(ContextScope.class);
    when(graph.isObservationCurrent(argThat(o->o!=null&&Set.of(1L,2L,3L,4L).contains(o.getId())),same(scope))).thenReturn(true);
    when(graph.getLinks(any(),eq(GraphModel.Relationship.Direction.OUTGOING),eq(scope),eq(GraphModel.Relationship.AFFECTS)))
        .thenAnswer(call -> links.stream().filter(l -> l.source().getId() == ((Observation)call.getArgument(0)).getId()).toList());
    assertEquals(List.of(b,c),ComputationalClosure.ordered(process,10,process.getGeometry(),graph,scope));
    b.getMetadata().remove(Scheduler.PLAN_METADATA_KEY);
    assertThrows(IllegalStateException.class,()->ComputationalClosure.ordered(process,10,process.getGeometry(),graph,scope));
    plan(b,a,c);
    links.add(ConsequenceClosureTest.link(c,b,ProcessPlan.PREREQUISITE,10));
    assertThrows(IllegalStateException.class,()->ComputationalClosure.ordered(process,10,process.getGeometry(),graph,scope));
  }
}
