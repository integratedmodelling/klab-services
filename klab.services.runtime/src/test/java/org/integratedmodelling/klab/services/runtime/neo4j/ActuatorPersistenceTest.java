package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.net.URL;
import java.util.List;
import java.util.Map;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.EagerResult;
import org.neo4j.driver.Record;
import org.neo4j.driver.Values;
import org.neo4j.driver.summary.ResultSummary;

class ActuatorPersistenceTest {
  @Test
  void structuredCallsPreserveParametersThatTextEncodingOmits() {
    var actuator = new ActuatorImpl();
    actuator.setId(43);
    actuator.setName("value");
    actuator.setType(Artifact.Type.NUMBER);
    actuator.setActuatorType(Actuator.Type.RESOLVE);
    actuator.setStrategyUrn("strategy.test");
    actuator.setCoverage(Geometry.UNIVERSAL);
    actuator.getData().put("factor", 3);
    var sourceQuality = new org.integratedmodelling.common.knowledge.ConceptImpl();
    sourceQuality.setUrn("test:Numeric"); sourceQuality.setName("Numeric"); sourceQuality.setNamespace("test");
    sourceQuality.getType().add(org.integratedmodelling.klab.api.knowledge.SemanticType.QUALITY);
    var targetQuality = new org.integratedmodelling.common.knowledge.ConceptImpl();
    targetQuality.setUrn("test:Wet"); targetQuality.setName("Wet"); targetQuality.setNamespace("test");
    targetQuality.getType().add(org.integratedmodelling.klab.api.knowledge.SemanticType.QUALITY);
    targetQuality.getType().add(org.integratedmodelling.klab.api.knowledge.SemanticType.PRESENCE);
    var processPlan = new org.integratedmodelling.klab.api.digitaltwin.ProcessPlan(2, 100, "test:model", List.of(), List.of(),
        List.of(new org.integratedmodelling.klab.api.knowledge.SemanticInfluence(sourceQuality, targetQuality,
            org.integratedmodelling.klab.api.knowledge.SemanticInfluence.Kind.MARKS, "test:Numeric marks test:Wet")));
    actuator.getData().put(org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.DATA_KEY,
        org.integratedmodelling.klab.utilities.Utils.Json.asString(processPlan));
    var declaration = org.integratedmodelling.klab.api.digitaltwin.OccurrenceSchedule.fromModel(List.of(
        org.integratedmodelling.klab.api.lang.Annotation.of("time", "step",
            org.integratedmodelling.common.lang.QuantityImpl.parse("1.day"), "minStep",
            org.integratedmodelling.common.lang.QuantityImpl.parse("1.hour"))));
    var negotiation = new org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation(1, "test:model", null,
        List.of(new org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.Declaration("test:model", declaration)), declaration);
    actuator.getData().put(org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.DATA_KEY,
        org.integratedmodelling.klab.utilities.Utils.Json.asString(negotiation));
    actuator.setExecutionRole(Actuator.ExecutionRole.PROCESS);
    actuator.getOccurrenceSchedules().put(0,
        new org.integratedmodelling.klab.api.digitaltwin.OccurrenceSchedule(1, "", "", 1,
            org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time.Resolution.Type.MONTH,
            true, org.integratedmodelling.klab.api.digitaltwin.OccurrenceSchedule.Source.MODEL));
    var observation = new ObservationImpl();
    var concept = new org.integratedmodelling.common.knowledge.ConceptImpl();
    concept.setUrn("test:Value");
    concept.setName("Value");
    concept.setNamespace("test");
    concept.getType().add(org.integratedmodelling.klab.api.knowledge.SemanticType.PROCESS);
    observation.setObservable(org.integratedmodelling.common.knowledge.ObservableImpl.promote(concept, null));
    actuator.setObservation(observation);
    actuator.getComputation().add(new ServiceCallImpl("test.function",
        "value", 7, "label", "quoted \"value\"", "__internal", List.of(1, 2)));

    var graph = new GraphFixture();
    var stored = graph.asParameters(actuator);
    var restored = graph.decode(stored);
    assertEquals(43, restored.getId());
    assertEquals("value", restored.getName());
    assertEquals(Actuator.Type.RESOLVE, restored.getActuatorType());
    assertEquals(Artifact.Type.NUMBER, restored.getType());
    assertEquals("strategy.test", restored.getStrategyUrn());
    assertEquals(Actuator.ExecutionRole.PROCESS, restored.getExecutionRole());
    assertEquals(actuator.getOccurrenceSchedules(), restored.getOccurrenceSchedules());
    assertEquals(3, restored.getData().get("factor", 0));
    assertEquals(processPlan, org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
        restored.getData().get(org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.DATA_KEY).toString(),
        org.integratedmodelling.klab.api.digitaltwin.ProcessPlan.class));
    assertEquals(1, restored.getComputation().size());
    assertEquals(negotiation, org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
        restored.getData().get(org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.DATA_KEY).toString(),
        org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.class));
    var call = restored.getComputation().getFirst();
    assertEquals("test.function", call.getUrn());
    assertEquals(7, call.getParameters().get("value", 0));
    assertEquals("quoted \"value\"", call.getParameters().get("label"));
    assertEquals(List.of(1L, 2L), ((List<?>) call.getParameters().get("__internal"))
        .stream().map(value -> ((Number) value).longValue()).toList());
  }

  @Test
  void legacyTextIsInspectableButNotSilentlyTreatedAsExecutable() {
    var restored = new GraphFixture().decode(Map.of(
        "id", 9L, "parentId", -1L, "computation", List.of("test.function(value = 1)")));
    assertEquals(9, restored.getId());
    assertTrue(restored.getComputation().isEmpty());
  }

  @Test
  void openEOProcessesKeepTheirOwnTopologyAfterReload() {
    var actuator = new ActuatorImpl();
    actuator.setId(44);
    actuator.setName("openEO calculation");
    var observable = new org.integratedmodelling.common.knowledge.ObservableImpl();
    observable.setUrn("test:Elevation");
    actuator.setOperationObservable(observable);
    actuator.setActuatorType(Actuator.Type.RESOLVE);
    actuator.getComputation().add(new ServiceCallImpl("resource.first"));
    actuator.getComputation().add(new ServiceCallImpl("resource.second"));

    var resource = new org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl();
    resource.setAdapterType("openeo");
    resource.setUrn("urn:klab:test:openEO:first#runtime=private");
    resource.getMetadata().put("openeo.definitionSha256", "a".repeat(64));
    resource.getMetadata().put("openeo.processGraph", """
        {"version":1,"graph":{"nodes":[
          {"id":"source","process":"load_collection","result":false,"arguments":{"literal":"secret"}},
          {"id":"output","process":"reduce_dimension","result":true,"callbacks":{"reducer":{
            "nodes":[{"id":"source","process":"mean","result":true}],"edges":[]}}}
        ],"edges":[{"source":"source","target":"output","argument":"data"}]}}
        """);
    org.integratedmodelling.klab.services.runtime.OpenEOActuatorGraph.capture(actuator, 0, resource);

    resource.setUrn("urn:klab:test:openEO:second");
    resource.getMetadata().put("openeo.definitionSha256", "b".repeat(64));
    resource.getMetadata().put("openeo.processGraph", """
        {"version":1,"graph":{"nodes":[{"id":"source","process":"max","result":true}],"edges":[]}}
        """);
    org.integratedmodelling.klab.services.runtime.OpenEOActuatorGraph.capture(actuator, 1, resource);
    org.integratedmodelling.klab.services.runtime.OpenEOActuatorGraph.capture(actuator, 0, resource);

    var graph = new GraphFixture();
    var stored = graph.asParameters(actuator);
    var restored = graph.decode(stored);
    var key = org.integratedmodelling.klab.api.documentation.OpenEOProcessGraph.DATA_KEY;
    org.junit.jupiter.api.Assertions.assertNotNull(actuator.getData().get(key));
    assertEquals(actuator.getData().get(key), restored.getData().get(key));
    String json = (String) stored.get("dataJson");
    assertTrue(!json.contains("secret") && !json.contains("private"));

    var dashboard = KnowledgeGraphNeo4j.openEOChart(json);
    var groups = dashboard.getRoot().getChildren();
    assertEquals(2, groups.size());
    var first = groups.getFirst();
    assertEquals("a".repeat(64), first.getMetadata().get("definitionSha256"));
    assertEquals(List.of(first.getChildren().getFirst().getId()), first.getEdges().getFirst().getSources());
    assertEquals(List.of(first.getChildren().get(1).getId()), first.getEdges().getFirst().getTargets());
    assertEquals("mean (source) · result",
        first.getChildren().get(1).getChildren().getFirst().getChildren().getFirst().getLabels().getFirst().getText());
    assertEquals("max (source) · result",
        groups.get(1).getChildren().getFirst().getLabels().getFirst().getText());
    var calls = new org.integratedmodelling.klab.api.documentation.DataflowFlowChartAdapter()
        .adapt(restored).getRoot().getChildren().getFirst().getChildren();
    assertEquals(true, calls.getFirst().getChildren().getFirst().getMetadata().get("expandable"));
    assertEquals("b".repeat(64), calls.get(1).getChildren().getFirst().getMetadata().get("definitionSha256"));
  }

  private static class GraphFixture extends KnowledgeGraphNeo4j {
    Actuator decode(Map<String, Object> properties) {
      var record = (Record) Proxy.newProxyInstance(Record.class.getClassLoader(),
          new Class<?>[] {Record.class}, (proxy, method, args) -> {
            if (method.getName().equals("values")) return List.of(Values.value(properties));
            throw new AssertionError(method);
          });
      var scope = org.mockito.Mockito.mock(org.integratedmodelling.klab.api.scope.Scope.class);
      var reasoner = org.mockito.Mockito.mock(org.integratedmodelling.klab.api.services.Reasoner.class);
      org.mockito.Mockito.when(scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class)).thenReturn(reasoner);
      org.mockito.Mockito.when(reasoner.resolveObservable(org.mockito.ArgumentMatchers.anyString())).thenAnswer(call -> {
        var concept = new org.integratedmodelling.common.knowledge.ConceptImpl();
        concept.setUrn(call.getArgument(0)); concept.getType().add(org.integratedmodelling.klab.api.knowledge.SemanticType.PROCESS);
        return org.integratedmodelling.common.knowledge.ObservableImpl.promote(concept,null);
      });
      return adapt(new EagerResult() {
        public List<String> keys() { return List.of("n"); }
        public List<Record> records() { return List.of(record); }
        public ResultSummary summary() { throw new AssertionError(); }
      }, Actuator.class, scope).getFirst();
    }

    public KnowledgeGraph contextualize(DigitalTwin.Configuration configuration, UserScope scope) {
      throw new UnsupportedOperationException();
    }
    public KnowledgeGraph merge(URL url) { throw new UnsupportedOperationException(); }
    public boolean isOnline() { return true; }
    public void shutdown() {}
  }
}
