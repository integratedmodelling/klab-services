package org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler.OccurrenceRegistrationTest.observation;

import java.util.*;
import org.integratedmodelling.common.knowledge.CohortImpl;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.klab.api.data.*;
import org.integratedmodelling.klab.api.data.impl.LinkImpl;
import org.integratedmodelling.klab.api.digitaltwin.*;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollectionImpl;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityRequest;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.utilities.Utils;
import org.junit.jupiter.api.*;

class DistributedQualityDependenciesTest {
  private final KnowledgeGraph graph = mock(KnowledgeGraph.class);
  private final ServiceContextScope scope = mock(ServiceContextScope.class);
  private final DigitalTwin.Transaction tx = mock(DigitalTwin.Transaction.class);
  private final Reasoner reasoner = mock(Reasoner.class);
  private final CohortImpl cohort = new CohortImpl();
  private final MemberQualityCollectionImpl collection = new MemberQualityCollectionImpl();
  private final ActuatorImpl plan = new ActuatorImpl();
  private final List<KnowledgeGraph.Link> links = new ArrayList<>();
  private final Deque<Runnable> rollbacks = new ArrayDeque<>();
  private final ObservationImpl country = observation("country", SemanticType.SUBJECT, 10);
  private final ObservationImpl member = observation("watershed", SemanticType.SUBJECT, 11);
  private final ObservationImpl excluded = observation("other", SemanticType.SUBJECT, 12);
  private final ObservationImpl view = observation("view", SemanticType.SUBJECT, Observation.QUERY_ID);
  private final ObservationImpl nativeValue = observation("flow", SemanticType.QUALITY, 13);
  private final ObservationImpl output = observation("projected", SemanticType.QUALITY, 14);
  private final String members = "each test:Watershed";
  private final String encoded = Utils.Json.asString(
      new DistributedQualityBinding(members, "test:Flow", true));

  @BeforeAll static void configure() {
    org.integratedmodelling.klab.configuration.ServiceConfiguration.injectInstantiators();
  }

  @BeforeEach void fixture() {
    var twin = mock(DigitalTwin.class);
    when(scope.getDigitalTwin()).thenReturn(twin);
    when(twin.getKnowledgeGraph()).thenReturn(graph);
    when(scope.getContextObservation()).thenReturn(country);
    when(scope.getCurrentTransaction()).thenReturn(tx);
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    var base = new ConceptImpl();
    base.setUrn("test:Watershed");
    base.setType(EnumSet.of(SemanticType.SUBJECT));
    var all = new ConceptImpl();
    all.setUrn(members);
    all.setType(EnumSet.of(SemanticType.SUBJECT));
    all.setCollective(true);
    cohort.setId(70);
    cohort.setObservable(ObservableImpl.promote(base, null));
    when(reasoner.resolveObservable(members)).thenReturn(ObservableImpl.promote(all, null));
    when(reasoner.resolveObservable(base.getUrn())).thenReturn(cohort.getObservable());
    when(reasoner.baseSubstantialType(any(), same(scope))).thenReturn(base);
    when(graph.getAsset(70, scope, Cohort.class)).thenReturn(cohort);
    when(graph.isObservationCurrent(output, scope)).thenReturn(true);
    when(graph.getLinks(any(), eq(GraphModel.Relationship.Direction.OUTGOING),
        same(scope), eq(GraphModel.Relationship.AFFECTS)))
        .thenAnswer(call -> links.stream().filter(link -> link.source() == call.getArgument(0)).toList());
    doAnswer(call -> {
      var args = call.getArguments();
      var link = new LinkImpl((RuntimeAsset)args[0], (RuntimeAsset)args[1], GraphModel.Relationship.AFFECTS);
      for (int i = 3; i < args.length; i += 2)
        link.properties().put((String)args[i], args[i + 1]);
      links.add(link);
      return null;
    }).when(tx).link(any(), any(), eq(GraphModel.Relationship.AFFECTS), any(Object[].class));
    doAnswer(call -> {
      rollbacks.push(call.getArgument(0));
      return null;
    }).when(tx).afterRollback(any());

    var context = new SingularContextBinding(10, "context.10", "test:Country",
        country.getGeometry().encode(), "test:Flow", "reasoner", 1);
    collection.setRequest(new MemberQualityRequest(context, members, "test:Flow"));
    collection.getEntries().add(new MemberQualityCollectionImpl.EntryImpl(member, nativeValue));
    view.setObservable(reasoner.resolveObservable(members));
    view.getMetadata().put(Metadata.IM_QUERY_COHORT_ID, 70L);
    nativeValue.setParentId(member.getId());
    output.setParentId(country.getId());
    plan.setId(output.getId());
    plan.setObservation(output);
    plan.setActuatorType(Actuator.Type.OBSERVE);
    plan.setExecutionRole(Actuator.ExecutionRole.INITIALIZATION);
    plan.getData().put(DistributedQualityBinding.DATA_KEY, encoded);
    output.getMetadata().put(Scheduler.PLAN_METADATA_KEY, Utils.Json.asString(plan));
  }

  private void record() {
    DistributedQualityDependencies.record(scope, output, view,
        List.of(member, excluded), collection, encoded);
  }

  private ComputationalClosure.Dispatch dispatch(Observation source) {
    return ComputationalClosure.dispatch(source, member.getId(), source.getGeometry(), graph, scope);
  }

  @Test void subscriptionsAreIdempotentAndAllowOnlyTheirCertifiedCrossBearerInputs() {
    record();
    assertEquals(4, links.size());
    for (int i = 0; i < 10; i++) record();
    assertEquals(4, links.size());
    verify(graph, times(1)).getAsset(70, scope, Cohort.class);
    verify(reasoner, times(2)).baseSubstantialType(any(), same(scope));
    verify(tx, times(1)).update(output);
    for (var input : List.of(excluded, member, nativeValue)) {
      var dispatch = dispatch(input);
      assertEquals(List.of(output), dispatch.order());
      assertTrue(dispatch.triggered(output, input, id -> false));
      assertFalse(dispatch.triggered(output, country, id -> false));
    }
    assertEquals(List.of(output),
        ComputationalClosure.ordered(cohort, 0, country.getGeometry(), graph, scope));
    var edge = links.getLast();
    assertSame(nativeValue, edge.source());
    var role = edge.properties().remove(DistributedQualityDependencies.EDGE);
    assertTrue(dispatch(nativeValue).order().isEmpty());
    edge.properties().put(DistributedQualityDependencies.EDGE, role);
    plan.getData().put(DistributedQualityBinding.DATA_KEY, "{}");
    output.getMetadata().put(Scheduler.PLAN_METADATA_KEY, Utils.Json.asString(plan));
    assertThrows(IllegalStateException.class, () -> dispatch(nativeValue));
  }

  @Test void deselectionRetiresNativeEdgesButReclassificationCanWakeThemAgain() {
    record();
    var initial = output.getMetadata().get(DistributedQualityDependencies.INPUTS);
    var entry = collection.getEntries().removeFirst();
    record();
    assertTrue(dispatch(nativeValue).order().isEmpty());
    assertEquals(List.of(output), dispatch(member).order());
    assertEquals(List.of(output), dispatch(excluded).order());
    collection.getEntries().add(entry);
    record();
    assertEquals(4, links.size());
    assertEquals(List.of(output), dispatch(nativeValue).order());
    rollbacks.pop().run();
    assertTrue(dispatch(nativeValue).order().isEmpty());
    rollbacks.pop().run();
    assertEquals(initial, output.getMetadata().get(DistributedQualityDependencies.INPUTS));
    rollbacks.pop().run();
    assertFalse(output.getMetadata().containsKey(DistributedQualityDependencies.INPUTS));
  }

  @Test void batchingCanonicalizesEachExistingObservationOnceForManyNewMembers() throws Exception {
    try (var fixture = new OccurrenceRegistrationTest().new Fixture()) {
      var transaction = fixture.transaction;
      var prior = spy(observation("prior", SemanticType.SUBJECT, 500));
      transaction.add(prior);
      transaction.add(member);
      transaction.add(output);
      var inputs = new ArrayList<Observation>();
      inputs.add(observation("detached", SemanticType.SUBJECT, member.getId()));
      for (int i = 0; i < 127; i++)
        inputs.add(observation("region" + i, SemanticType.SUBJECT, 1000 + i));
      clearInvocations(prior);
      transaction.linkObservationInputs(output, inputs,
          ProcessPlan.EDGE_ROLE, ProcessPlan.PREREQUISITE,
          DistributedQualityDependencies.EDGE, "member");
      // The former per-edge canonicalization read prior IDs once per new input.
      verify(prior, atMost(4)).getId();
      var incoming = transaction.incoming(output);
      assertEquals(128, incoming.size());
      assertTrue(incoming.stream().anyMatch(edge -> edge.source() == member));
    }
  }

  @Test void mismatchedDiscoveryOrNativeParentCannotStageAnySubscriptions() {
    collection.getEntries().set(0, new MemberQualityCollectionImpl.EntryImpl(excluded, nativeValue));
    assertThrows(IllegalStateException.class, this::record);
    view.getMetadata().remove(Metadata.IM_QUERY_COHORT_ID);
    assertThrows(IllegalStateException.class, this::record);
    assertTrue(links.isEmpty());
  }
}
