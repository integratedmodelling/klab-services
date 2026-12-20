package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.ExpressionCode;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument.*;
import org.integratedmodelling.klab.api.services.RuntimeService.CoreFunctor;
import org.integratedmodelling.klab.api.services.runtime.*;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.language.DataflowSource;
import org.integratedmodelling.klab.runtime.libraries.DataflowAdapter;
import org.integratedmodelling.klab.services.runtime.neo4j.ReconstructionSnapshot;
import org.integratedmodelling.klab.services.runtime.neo4j.ReconstructionSnapshot.*;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.utilities.Utils;
import org.junit.jupiter.api.*;

class PortableDataflowTest {
  @BeforeAll static void configure() { ServiceConfiguration.injectInstantiators(); }

  static final DataflowExtractor.Request REQUEST = new DataflowExtractor.Request(
      "test.reconstruction", "1.0.0", Mode.REPLAY, List.of(), null,
      DataflowExtractor.ExternalReferences.INCLUDE_PRODUCERS);

  static ObservationImpl quality(long id, String urn) {
    var concept = new ConceptImpl();
    concept.setType(EnumSet.of(SemanticType.QUALITY, SemanticType.OBSERVABLE));
    concept.setUrn(urn);
    concept.setName(urn.substring(urn.indexOf(':') + 1));
    var observable = new ObservableImpl();
    observable.setSemantics(concept);
    observable.setUrn(urn);
    observable.setArtifactType(Artifact.Type.NUMBER);
    observable.setDescriptionType(Contextualization.QUANTIFICATION);
    var result = new ObservationImpl();
    result.setObservable(observable);
    result.setId(id);
    result.setUrn("oldgraph." + id);
    result.setGeometry(InstantiationPolicyTest.FULL);
    return result;
  }

  private static ActuatorImpl plan(String name, CoreFunctor preset, String key, Object value) {
    var plan = new ActuatorImpl();
    plan.setName(name);
    plan.setActuatorType(Actuator.Type.RESOLVE);
    plan.getData().put("replayVersion.0", Version.CURRENT);
    plan.getData().put(Actuator.PRODUCING_MODELS_KEY, List.of("deleted.original"));
    // Go through the same structured representation as the graph.
    plan.getComputation().add(Utils.Json.parseObject(Utils.Json.asString(
        new ServiceCallImpl(preset.getServiceCallName(), key, value)), ServiceCall.class));
    return plan;
  }

  @Test void namedReplayKeepsAliasesConstantsAndCurrentResourceRequests() throws Exception {
    var region = InstantiationPolicyTest.observation(10, "oldgraph:individuals:demo:area", false,
        InstantiationPolicyTest.FULL);
    region.getMetadata().put("label", "Test area");
    var height = quality(12, "original:Elevation");
    var normalized = quality(14, "original:Normalized");
    var source = plan("height", CoreFunctor.URN_RESOLVER, "urns", List.of(Urn.of("local:demo:maps:height#layer=dtm")));
    var expression = plan("normalized", CoreFunctor.EXPRESSION_RESOLVER, "expression",
        ExpressionCode.of("heightInM / 10", "groovy"));
    var snapshot = new ReconstructionSnapshot("snapshot", List.of(
        new Entry(region, null, null, List.of(), "first"),
        new Entry(height, source, 10L, List.of(), "second"),
        new Entry(normalized, expression, 10L, List.of(new Input(12L, "heightInM")), "third")), "original");
    var document = PortableDataflowExtractor.document(snapshot, REQUEST);
    String code = new DataflowSource().serialize(document);
    assertTrue(code.contains("define observation area"), code);
    assertTrue(code.contains("define value normalized_"), code);
    assertFalse(code.contains("oldgraph"), code);
    assertTrue(code.contains("ref height"), code);
    assertTrue(code.contains("\n@model(\"deleted.original\")"), code);
    var resource = DataflowAdapter.fromSource("local:test:plans:extracted", code);
    var parsed = DataflowAdapter.document(resource);
    assertEquals(document, parsed);
    var fixture = new SubmissionCancellationTest.Fixture();
    when(fixture.reasoner.resolveObservable("test:Road")).thenReturn(region.getObservable());
    var rebound = quality(33, "other:Altitude").getObservable();
    when(fixture.reasoner.resolveObservable("other:Altitude")).thenReturn(rebound);
    when(fixture.reasoner.resolveObservable("original:Normalized")).thenReturn(normalized.getObservable());
    var plans = new ArrayList<Actuator>();
    var ids = new AtomicLong(-100);
    doAnswer(invocation -> {
      var observation = invocation.getArgument(0, ObservationImpl.class);
      observation.setId(ids.decrementAndGet());
      var execution = invocation.getArgument(1, ServiceContextScope.class);
      var planner = invocation.getArgument(2, DataflowReplay.Recorded.class);
      var root = planner.plan(observation, execution).join().getComputation().getFirst();
      assertNull(root.getData().get(Actuator.PRODUCING_MODELS_KEY));
      plans.add(root);
      return observation;
    }).when(fixture.runtime).submitRecorded(any(), any(), any());
    var replacement = InstantiationPolicyTest.time(10, 500);
    var outputs = new DataflowReplay(fixture.runtime, fixture.scope).run(parsed, replacement,
        null, null, null, Map.of("height", "other:Altitude"));
    assertEquals(List.of("area", "height", "normalized"), List.copyOf(outputs.keySet()));
    assertEquals("demo:area", outputs.get("area").getUrn());
    assertEquals("Test area", outputs.get("area").getMetadata().get("label"));
    assertSame(rebound, outputs.get("height").getObservable());
    assertTrue(outputs.values().stream().allMatch(item -> item.getGeometry() == replacement));
    assertEquals(List.of("local:demo:maps:height#layer=dtm"),
        plans.get(1).getComputation().getFirst().getParameters().get("urns"));
    var input = plans.getLast().getChildren().getFirst();
    assertEquals("heightInM", input.getName());
    assertSame(outputs.get("height"), input.getObservation());
    assertEquals(Actuator.Type.REFERENCE, input.getActuatorType());
    var codeValue = plans.getLast().getComputation().getFirst().getParameters().get("expression");
    assertEquals("heightInM / 10", assertInstanceOf(ExpressionCode.class, codeValue).getCode());
    verify(fixture.resolver, never()).resolve(any(), any());
    verify(fixture.reasoner, never()).resolveObservable("original:Elevation");
    expression.getData().remove("replayVersion.0");
    assertThrows(IllegalStateException.class, () -> PortableDataflowExtractor.document(snapshot, REQUEST));
  }

  @Test void directAdapterKeepsItsArgumentsAndDropsSourceServiceCoordinates() throws Exception {
    var config = new ObservationImpl.ContextualizationDataImpl();
    config.setAdapterId("example");
    config.setServiceId("old-runtime");
    config.getParameters().put("column", "altitude");
    var producer = plan("terrain", CoreFunctor.ADAPTER_RESOLVER, "value", config);
    var height = quality(12, "geo:Height");
    var snapshot = new ReconstructionSnapshot("one", List.of(new Entry(height, producer, null, List.of(), "a")));
    var source = new DataflowSource().serialize(PortableDataflowExtractor.document(snapshot, REQUEST));
    assertFalse(source.contains("old-runtime"), source);
    var f = new SubmissionCancellationTest.Fixture();
    when(f.runtime.serviceId()).thenReturn("destination");
    when(f.reasoner.resolveObservable("geo:Height")).thenReturn(height.getObservable());
    doAnswer(invocation -> {
      var recorded = invocation.getArgument(2, DataflowReplay.Recorded.class);
      var restored = assertInstanceOf(Observation.ContextualizationData.class,
          recorded.calls().getFirst().getParameters().get("value"));
      assertEquals("destination", restored.getServiceId());
      assertEquals("example", restored.getAdapterId());
      assertEquals("altitude", restored.getParameters().get("column"));
      return invocation.getArgument(0);
    }).when(f.runtime).submitRecorded(any(), any(), any());
    new DataflowReplay(f.runtime, f.scope).run(DataflowSource.parse(source), null, null, null, null, Map.of());
    verify(f.runtime).submitRecorded(any(), any(), any());
  }

  @Test void replayDefinitionUsesRealSubmissionWithoutModelSearch() throws Exception {
    var f = new InstantiationSubmissionPolicyTest().fixture();
    var road = InstantiationPolicyTest.observation(10, "old:individuals:road", false, InstantiationPolicyTest.FULL);
    var snapshot = new ReconstructionSnapshot("one", List.of(new Entry(road, null, null, List.of(), "a")));
    var document = PortableDataflowExtractor.document(snapshot, REQUEST);
    when(f.reasoner.resolveObservable("test:Road")).thenReturn(road.getObservable());
    when(f.runtime.register(any(), any())).thenAnswer(call -> {
      var item = call.getArgument(0, ObservationImpl.class);
      item.setId(-123);
      return item;
    });
    doCallRealMethod().when(f.runtime).submitRecorded(any(), any(), any());
    doCallRealMethod().when(f.runtime).replayDataflow(any(), any(), any());
    var current = ServiceContextScope.class.getDeclaredField("currentTransaction");
    current.setAccessible(true);
    current.set(f.scope, null);
    var result = f.runtime.replayDataflow(new DataflowSource().serialize(document), null, f.scope);
    assertEquals(-123, result.get("road").getId());
    assertEquals("test.reconstruction:road", result.get("road").getUrn());
    verify(f.rootTransaction).commit();
    verify(f.scheduler).submit(same(result.get("road")), any());
    verify(f.resolver, never()).resolve(any(), any());
  }

  @Test void missingDestinationMeaningRollsBackBeforeScheduling() throws Exception {
    var f = new SubmissionCancellationTest.Fixture();
    doCallRealMethod().when(f.runtime).replayDataflow(any(), any(), any());
    var road = InstantiationPolicyTest.observation(10, "demo:road", false, InstantiationPolicyTest.FULL);
    var snapshot = new ReconstructionSnapshot("one", List.of(new Entry(road, null, null, List.of(), "a")));
    var source = new DataflowSource().serialize(PortableDataflowExtractor.document(snapshot, REQUEST));
    var failure = assertThrows(IllegalArgumentException.class, () -> f.runtime.replayDataflow(source, null, f.scope));
    assertTrue(failure.getMessage().contains("test:Road"));
    verify(f.rootTransaction).fail(any(Throwable.class));
    verify(f.rootTransaction, never()).commit();
    verify(f.scheduler, never()).submit(any(), any());
  }
}
