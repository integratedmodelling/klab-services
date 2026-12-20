package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import org.integratedmodelling.common.knowledge.ResourceGeometry;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.WorldviewCommitment;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.DataflowExtractor;
import org.integratedmodelling.klab.runtime.language.DataflowSource;
import org.integratedmodelling.klab.services.runtime.PortableDataflowExtractor;
import org.integratedmodelling.klab.utilities.Utils;
import org.junit.jupiter.api.Test;
import org.neo4j.configuration.connectors.BoltConnector;
import org.neo4j.graphdb.GraphDatabaseService;
import org.neo4j.harness.Neo4jBuilders;

class ReconstructionSnapshotTest {
  @Test
  void suppliedScalarsUsePlainLiteralsAndUnsupportedObjectsRequirePayloads() {
    var properties = new java.util.HashMap<String, Object>();
    for (var input : List.of("123", "true", "payload", "quoted \"text\"\n", true,
        new java.math.BigDecimal("123.0000000000000000123"))) {
      AbstractKnowledgeGraph.captureSuppliedValue(properties, input);
      assertEquals(input, ReconstructionSnapshot.suppliedValue(
          (String) properties.get(AbstractKnowledgeGraph.SUPPLIED_VALUE)));
    }
    AbstractKnowledgeGraph.captureSuppliedValue(properties, List.of(1, 2, 3));
    assertThrows(IllegalStateException.class, () -> ReconstructionSnapshot.suppliedValue(
        (String) properties.get(AbstractKnowledgeGraph.SUPPLIED_VALUE)));
  }

  private static final String FIXTURE = """
      CREATE (c:Context {id:'test',user:'original-owner',name:'Terrain',worldviewCommitment:$commitment})-[:HAS_PROVENANCE]->(p:Provenance),
        (p)-[:HAS_CHILD]->(:Activity {ownerContextId:'test', id:101, type:'CONTEXT_INITIALIZATION'}),
        (p)-[:HAS_CHILD]->(:Activity {ownerContextId:'test', id:102, type:'SUBMISSION',outcome:'FAILURE'}),
        (p)-[:HAS_CHILD]->(provision:Activity {ownerContextId:'test',id:112,urn:'observer',
                                             type:'SUBMISSION',start:8,outcome:'SUCCESS'}),
        (p)-[:HAS_CHILD]->(first:Activity {ownerContextId:'test',id:111,urn:'region',
                                         type:'SUBMISSION',start:10,end:15,outcome:'SUCCESS'}),
        (p)-[:HAS_CHILD]->(second:Activity {ownerContextId:'test',id:103,urn:'normalized',
                                          type:'SUBMISSION',start:11,outcome:'SUCCESS'}),
        (second)-[:TRIGGERED]->(resolution:Activity {ownerContextId:'test',id:104,
                                                     type:'RESOLUTION',serviceId:'resolver',start:11,end:13,outcome:'SUCCESS'}),
        (first)-[:CREATED]->(region:Observation {ownerContextId:'test',id:9,urn:'catalog:region',
           observable:'test:Region',name:'region',parentId:-1,childrenCount:3,eventTimestamps:[]}),
        (c)-[:HAS_CHILD]->(region),
        (region)-[:HAS_GEOMETRY]->(g:Geometry {definition:$geometry}),
        (provision)-[:CREATED]->(agent:Observation {ownerContextId:'test',id:11,urn:'user:example',
           observable:'test:Agent',name:'user',parentId:-1,childrenCount:0,eventTimestamps:[],
           `klab.observer.automatic`:true}),
        (c)-[:HAS_CHILD]->(agent), (agent)-[:HAS_GEOMETRY]->(g), (agent)-[:PERCEIVES_GEOMETRY]->(g),
        (region)-[:HAS_CHILD]->(elevation:Observation {ownerContextId:'test',id:7,urn:'test.7',
           observable:'test:Elevation',name:'altitude',parentId:9,childrenCount:0,eventTimestamps:[]}),
        (region)-[:HAS_CHILD]->(base:Observation {ownerContextId:'test',id:1,urn:'test.1',
           observable:'test:Baseline',name:'baseline',parentId:9,childrenCount:0,eventTimestamps:[]}),
        (region)-[:HAS_CHILD]->(normalized:Observation {ownerContextId:'test',id:2,urn:'test.2',
           observable:'test:Normalized',name:'normalized',parentId:9,childrenCount:0,eventTimestamps:[]}),
        (second)-[:CREATED]->(normalized), (resolution)-[:RESOLVED]->(normalized),
        (elevation)-[:HAS_GEOMETRY]->(g), (normalized)-[:HAS_GEOMETRY]->(g),
        (base)-[:HAS_GEOMETRY]->(g),
        (elevation)-[:AFFECTS {position:0,port:'input',rank:4}]->(normalized),
        (base)-[:AFFECTS {position:1,port:'baseline',rank:1}]->(normalized),
        (resolution)-[:HAS_PLAN]->(target:Actuator {ownerContextId:'test',id:40,actuatorSchemaVersion:1,
           actuatorType:'RESOLVE',childrenCount:2,name:'normalized',computationJson:[$call],dataJson:$data}),
        (resolution)-[:HAS_PLAN]->(target),
        (target)-[:HAS_CHILD {position:0}]->(source:Actuator {ownerContextId:'test',id:41,
           actuatorSchemaVersion:1,actuatorType:'RESOLVE',name:'elevation',computationJson:[$call],dataJson:$data}),
        (target)-[:HAS_CHILD {position:1}]->(offset:Actuator {ownerContextId:'test',id:42,
           actuatorSchemaVersion:1,actuatorType:'RESOLVE',name:'baseline',computationJson:[$call],dataJson:$data}),
        (base)-[:CONTEXTUALIZED_BY]->(offset),
        (normalized)-[:CONTEXTUALIZED_BY]->(target), (source)-[:CONTEXTUALIZED_BY]->(elevation),
        (:Observation {ownerContextId:'other', id:55})
      """;

  static class Fixture extends EmbeddedBindingGraph {
    org.neo4j.driver.Transaction lastRead;

    Fixture(GraphDatabaseService database) {
      super(database, "test", "runtime");
    }

    @Override
    protected org.neo4j.driver.Transaction beginTransaction(GraphDatabaseService database) {
      return lastRead = super.beginTransaction(database);
    }
  }

  @Test
  void committedNestedPlansAreBoundOnceInDependencyOrderAndFailClosedOnGaps() {
    try (var db = Neo4jBuilders.newInProcessBuilder().withDisabledServer()
        .withConfig(BoltConnector.enabled, false).build()) {
      var database = db.defaultDatabaseService();
      var data = Parameters.create();
      data.put("replayVersion.0", "1.0.0");
      data.put(Actuator.PRODUCING_MODELS_KEY, List.of("test.source"));
      database.executeTransactionally(FIXTURE, Map.of(
          "geometry", Geometry.UNIVERSAL.encode(),
          "data", Utils.Json.asString(data),
          "call", Utils.Json.asString(new ServiceCallImpl("test.function", "factor", 7)),
          "commitment", Utils.Json.asString(new WorldviewCommitment(1, "wv", Map.of("test", "a".repeat(64))))));
      var graph = new Fixture(database);
      var scope = mock(ContextScope.class);
      var twin = mock(DigitalTwin.class);
      var reasoner = mock(Reasoner.class);
      var service = mock(RuntimeService.class);
      when(reasoner.resolveObservable(anyString())).thenAnswer(call -> {
        var observable = mock(Observable.class);
        when(observable.getUrn()).thenReturn(call.getArgument(0, String.class));
        return observable;
      });
      when(scope.getService(Reasoner.class)).thenReturn(reasoner);
      when(scope.getService(RuntimeService.class)).thenReturn(service);
      when(scope.getId()).thenReturn("test");
      when(scope.getDigitalTwin()).thenReturn(twin);
      assertThrows(SecurityException.class, () -> graph.reconstructionSnapshot(scope));
      when(twin.getKnowledgeGraph()).thenReturn(graph);
      var result = graph.reconstructionSnapshot(scope);
      verify(graph.lastRead, times(5)).run(anyString(), anyMap());
      verify(graph.lastRead).rollback();
      assertEquals("wv", result.worldview());
      assertEquals("catalog:region", result.submission());
      assertEquals("original-owner", result.metadata().get("dc:creator"));
      assertEquals("region", result.metadata().get("reconstruction.submission"));
      assertEquals("5", result.metadata().get("reconstruction.recordedRootDurationMs"));
      assertEquals("4", result.metadata().get("reconstruction.activities"));
      assertEquals("3", result.metadata().get("reconstruction.calls"));
      assertEquals("resolver", result.metadata().get("reconstruction.services"));
      var runtime = mock(org.integratedmodelling.klab.services.runtime.RuntimeService.class);
      doCallRealMethod().when(runtime).exportDataflowSnapshot(scope);
      var exported = runtime.exportDataflowSnapshot(scope);
      verify(graph.lastRead, times(5)).run(anyString(), anyMap());
      assertEquals(result.token(), exported.metadata().get("reconstruction.snapshot"));
      assertFalse(exported.metadata().containsKey("reconstruction.geometry"));
      assertEquals("catalog:region", exported.submission());
      assertEquals(exported, Utils.Json.parseObject(Utils.Json.asString(exported), exported.getClass()));
      assertTrue(exported.source().contains("define observation region"));
      assertEquals(List.of(11L, 9L, 2L, 7L, 1L),
          result.entries().stream().map(entry -> entry.observation().getId()).toList());
      assertNotNull(((ObservationImpl) result.entries().getFirst().observation()).getPerceivedGeometry());
      assertNull(result.entries().get(1).actuator());
      assertEquals("region", result.entries().get(1).rootUrn());
      var target = result.entries().get(2);
      assertEquals(target.dependencies(), target.children());
      assertEquals("normalized", target.rootUrn());
      assertEquals(9L, target.contextId());
      assertEquals(List.of(new ReconstructionSnapshot.Input(7, "input"),
          new ReconstructionSnapshot.Input(1, "baseline")), target.dependencies());
      assertEquals("1.0.0", target.actuator().getData().get("replayVersion.0"));
      assertEquals("test.function", target.actuator().getComputation().getFirst().getUrn());

      var reopened = new Fixture(database);
      when(twin.getKnowledgeGraph()).thenReturn(reopened);
      var request = new DataflowExtractor.Request("demo.reconstruction", "1.0.0",
          DataflowDocument.Mode.REPLAY, List.of("normalized"), result.token(),
          DataflowExtractor.ExternalReferences.INCLUDE_PRODUCERS);
      var draft = new PortableDataflowExtractor().extract(reopened, scope, request);
      assertEquals(result.token(), draft.snapshot());
      assertTrue(draft.diagnostics().isEmpty(), () -> draft.diagnostics().toString());
      String source = new DataflowSource().serialize(draft.document());
      assertTrue(source.contains("define observation region"), source);
      assertTrue(source.contains("input = ref elevation"), source);
      assertTrue(source.contains("\n  @model(\"test.source\")"), source);
      var submitted = (DataflowDocument.ObservationStep) draft.document().declarations().getLast();
      assertEquals(2, submitted.children().size());
      assertEquals("input", submitted.children().getFirst().metadata().get("port"));
      assertEquals(draft.document(), DataflowSource.parse(source));
      database.executeTransactionally("MATCH (a:Activity {id:111}) SET a.start=11");
      var tied = reopened.reconstructionSnapshot(scope);
      assertNotEquals(result.token(), tied.token());
      assertEquals(9L, tied.entries().get(1).observation().getId());
      checkCreationGeometry(database, runtime, reopened, scope);
      database.executeTransactionally("MATCH (a:Activity {id:111}) REMOVE a.outcome");
      failure(reopened, scope, "snapshot_incomplete");
      database.executeTransactionally("""
          MATCH (a:Activity {id:111}), (p:Actuator {id:41}), (q:Actuator {id:40})
          SET a.outcome='SUCCESS' CREATE (p)-[:HAS_CHILD]->(q)
          """);
      failure(reopened, scope, "unsupported_cycle");
      database.executeTransactionally("MATCH (p:Actuator {id:41}) REMOVE p.actuatorSchemaVersion");
      failure(reopened, scope, "legacy_computation");
    }
  }

  private static void checkCreationGeometry(GraphDatabaseService database,
      org.integratedmodelling.klab.services.runtime.RuntimeService runtime, Fixture graph, ContextScope scope) {
    org.integratedmodelling.klab.configuration.ServiceConfiguration.injectInstantiators();
    String perceived = "S2(3,2){bbox=[0 3 0 2],proj=EPSG:4326}";
    database.executeTransactionally("""
        MATCH (c:Context {id:'test'}), (a:Observation {id:11})-[r:PERCEIVES_GEOMETRY]->()
        DELETE r
        CREATE (a)-[:PERCEIVES_GEOMETRY]->(:Geometry {definition:$perceived}),
          (c)-[:HAS_CHILD]->(:Cohort {geometry:'S2(1,1){proj=EPSG:3857,bbox=[0 10 0 10]}'}),
          (c)-[:HAS_CHILD]->(:Cohort {geometry:'S2(1,1){proj=EPSG:3857,bbox=[10 20 0 10]}'}),
          (c)-[:HAS_CHILD]->(:Cohort {geometry:'*'}),
          (c)-[:HAS_CHILD]->(:Cohort),
          (:Context {id:'other'})-[:HAS_CHILD]->(:Cohort {geometry:'S2(1,1){proj=EPSG:3857,bbox=[20 30 0 10]}'})
        """, Map.of("perceived", perceived));
    when(scope.getObserverId()).thenReturn(11L);
    var selected = runtime.exportDataflowSnapshot(scope);
    verify(graph.lastRead, times(5)).run(anyString(), anyMap());
    assertEquals(Geometry.create(perceived).encode(), selected.metadata().get("reconstruction.geometry"));
    when(scope.getObserverId()).thenReturn(null);
    var neutral = runtime.exportDataflowSnapshot(scope);
    verify(graph.lastRead, times(5)).run(anyString(), anyMap());
    var union = Geometry.create(neutral.metadata().get("reconstruction.geometry"));
    assertArrayEquals(new double[] {0, 20, 0, 10},
        ResourceGeometry.encodedBounds(union.dimension(Geometry.Dimension.Type.SPACE)));
    assertEquals(selected.source(), neutral.source());
    assertNotEquals(selected.metadata().get("reconstruction.snapshot"), neutral.metadata().get("reconstruction.snapshot"));
  }

  private static void failure(Fixture graph, ContextScope scope, String code) {
    var error = assertThrows(IllegalStateException.class, () -> graph.reconstructionSnapshot(scope));
    assertTrue(error.getMessage().startsWith(code), error::getMessage);
  }
}
