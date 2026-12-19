package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.integratedmodelling.common.services.client.runtime.KnowledgeGraphQuery;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.junit.jupiter.api.Test;
import org.neo4j.harness.Neo4jBuilders;

/** Execute the generated query, rather than only checking its syntax. */
class Neo4jQueryExecutionTest {
  @Test void configurationCandidatesRetainIdentityAndRespectNativeVisibility() {
    try (var database = Neo4jBuilders.newInProcessBuilder().withDisabledServer()
        .withConfig(org.neo4j.configuration.connectors.BoltConnector.enabled, false).build()) {
      var db = database.defaultDatabaseService();
      db.executeTransactionally("""
          CREATE (root:Context {id:'owner'}), (foreign:Context {id:'foreign'}),
                 (a:Observation {id:1}), (old:Observation {id:2, klabCurrent:false}),
                 (other:Observation {id:3}), (activity:Activity {id:4}),
                 (data:Data {id:5}), (geometry:Geometry {id:6}),
                 (duplicate:Observation {id:1}), (unrequested:Observation {id:7}),
                 (template:Context:TemplateBase {id:'parent'}), (inherited:Observation {id:8}),
                 (focus:SandboxFocus {id:9}),
                 (root)-[:HAS_CHILD]->(a), (root)-[:HAS_CHILD]->(old),
                 (root)-[:HAS_CHILD]->(duplicate), (root)-[:HAS_CHILD]->(unrequested),
                 (foreign)-[:HAS_CHILD]->(other), (root)-[:HAS_ACTIVITY]->(activity),
                 (activity)-[:RESOLVED]->(a), (a)-[:HAS_GEOMETRY]->(geometry),
                 (a)-[:HAS_DATA]->(data), (root)-[:INHERITS]->(template),
                 (template)-[:HAS_CHILD]->(inherited), (root)-[:HAS_FOCUS]->(focus)
          """);
      for (boolean sandbox : List.of(false, true)) {
        var statement = Neo4jQueryCompiler.configurationCandidates(
            List.of(1L, 2L, 3L, 4L, 5L, 6L, 8L, 9L), "owner", sandbox ? "parent" : null);
        var ids = db.executeTransactionally(statement.cypher(), statement.parameters(),
            rows -> rows.stream().map(row -> (Long) row.get("id")).sorted().toList());
        assertEquals(sandbox ? List.of(1L, 1L, 4L, 5L, 8L) : List.of(1L, 1L, 4L, 5L), ids);
      }
      var graph = new EmbeddedBindingGraph(db, "owner", "runtime");
      var scope = org.mockito.Mockito.mock(org.integratedmodelling.klab.api.scope.ContextScope.class);
      org.mockito.Mockito.when(scope.getId()).thenReturn("owner");
      assertEquals(java.util.Map.of(4L, RuntimeAsset.Type.ACTIVITY, 5L, RuntimeAsset.Type.DATA,
              7L, RuntimeAsset.Type.OBSERVATION),
          graph.configurationCandidateTypes(java.util.Set.of(2L, 3L, 4L, 5L, 6L, 7L, 8L), scope));
      assertThrows(org.integratedmodelling.klab.api.data.KnowledgeGraph.ConsequenceInputsChangedException.class,
          () -> graph.configurationCandidateTypes(java.util.Set.of(1L), scope));
      org.mockito.Mockito.when(scope.getId()).thenReturn("foreign");
      assertThrows(org.integratedmodelling.klab.api.data.KnowledgeGraph.QueryException.class,
          () -> graph.configurationCandidateTypes(java.util.Set.of(3L), scope));
    }
  }

  @Test void classificationActivityBatchIncludesBothEffectsOnceAndHonorsScopeAndCurrentMembers() {
    try (var database = Neo4jBuilders.newInProcessBuilder().withDisabledServer()
        .withConfig(org.neo4j.configuration.connectors.BoltConnector.enabled, false).build()) {
      database.defaultDatabaseService().executeTransactionally("""
          CREATE (root:Context {id:'owner'}), (foreign:Context {id:'foreign'}),
                 (a:Observation {id:1}), (b:Observation {id:2}),
                 (old:Observation {id:3, klabCurrent:false}), (other:Observation {id:4}),
                 (classifier:Activity {id:11}), (characterizer:Activity {id:12}),
                 (unrelated:Activity {id:13}), (historical:Activity {id:14}),
                 (external:Activity {id:15}), (transient:Activity {id:-1}),
                 (root)-[:HAS_CHILD]->(a), (root)-[:HAS_CHILD]->(b),
                 (root)-[:HAS_CHILD]->(old), (foreign)-[:HAS_CHILD]->(other),
                 (root)-[:HAS_ACTIVITY]->(classifier), (root)-[:HAS_ACTIVITY]->(characterizer),
                 (root)-[:HAS_ACTIVITY]->(unrelated), (root)-[:HAS_ACTIVITY]->(historical),
                 (root)-[:HAS_ACTIVITY]->(transient), (foreign)-[:HAS_ACTIVITY]->(external),
                 (classifier)-[:CLASSIFIED]->(a), (classifier)-[:CLASSIFIED]->(b),
                 (characterizer)-[:CHARACTERIZED]->(b), (unrelated)-[:RESOLVED]->(a),
                 (historical)-[:CLASSIFIED]->(old), (external)-[:CLASSIFIED]->(other),
                 (external)-[:CHARACTERIZED]->(a), (transient)-[:CLASSIFIED]->(a)
          """);
      var statement = Neo4jQueryCompiler.classificationActivities(List.of(1L, 2L, 3L, 4L), "owner");
      var ids = database.defaultDatabaseService().executeTransactionally(
          statement.cypher(), statement.parameters(), rows -> rows.stream()
              .map(row -> (org.neo4j.graphdb.Node) row.get("n"))
              .map(node -> (Long) node.getProperty("id")).toList());
      assertEquals(2, ids.size());
      assertEquals(java.util.Set.of(11L, 12L), java.util.Set.copyOf(ids));
    }
  }

  @Test void collectiveCompletionQueryReadsTypedActivityOnlyInsideOwnedContext() {
    try(var database=Neo4jBuilders.newInProcessBuilder().withDisabledServer()
        .withConfig(org.neo4j.configuration.connectors.BoltConnector.enabled,false).build()) {
      database.defaultDatabaseService().executeTransactionally("""
          CREATE (context:Context {id:'completion.context'}), (producer:Observation {id:10}),
                 (successful:Activity {id:11,type:'INSTANTIATION',outcome:'SUCCESS'}),
                 (resolution:Activity {id:12,type:'RESOLUTION',outcome:'SUCCESS'}),
                 (foreign:Context {id:'foreign.context'}),
                 (other:Activity {id:13,type:'INSTANTIATION',outcome:'SUCCESS'}),
                 (context)-[:HAS_CHILD]->(producer),
                 (context)-[:HAS_ACTIVITY]->(successful),
                 (context)-[:HAS_ACTIVITY]->(resolution),
                 (foreign)-[:HAS_ACTIVITY]->(other),
                 (successful)-[:INSTANTIATED]->(producer),
                 (resolution)-[:TRIGGERED]->(successful),
                 (resolution)-[:RESOLVED]->(producer),
                 (other)-[:INSTANTIATED]->(producer)
          """);
      var producer=new ObservationImpl(); producer.setId(10);
      var query=new KnowledgeGraphQuery<org.integratedmodelling.klab.api.provenance.Activity>(KnowledgeGraphQuery.AssetType.ACTIVITY);
      query.target(producer).along(GraphModel.Relationship.INSTANTIATED);
      var compiled=Neo4jQueryCompiler.compile(query,"completion.context");
      assertTrue(compiled.cypher().contains("WITH DISTINCT n WHERE n:Activity"));
      var ids=database.defaultDatabaseService().executeTransactionally(compiled.cypher(),compiled.parameters(),result->{
        var found=new ArrayList<Long>();
        while(result.hasNext()) found.add((Long)((org.neo4j.graphdb.Node)result.next().get("n")).getProperty("id"));
        return found;
      });
      assertEquals(List.of(11L),ids);
    }
  }
  @Test
  void childrenOfCollectiveRemainVisibleAndOtherContextsStayExcluded() {
    assertChildren("(root)-[:HAS_CHILD]->(parent)");
  }

  @Test
  void childrenOfCollectiveCreatedByNestedActivityRemainVisible() {
    assertChildren("(root)-[:HAS_PROVENANCE]->(:Provenance)-[:HAS_CHILD]->(:Activity)"
        + "-[:TRIGGERED]->(:Activity)-[:CREATED]->(parent)");
  }

  @Test
  void childrenOfInstantiatedCollectiveRemainVisible() {
    assertChildren("(root)-[:HAS_PROVENANCE]->(:Provenance)-[:HAS_CHILD]->(:Activity)"
        + "-[:INSTANTIATED]->(parent)");
  }

  @Test
  void contextDeletionPreservesSharedAndForeignAssets() {
    try (var database = Neo4jBuilders.newInProcessBuilder().withDisabledServer()
        .withConfig(org.neo4j.configuration.connectors.BoltConnector.enabled, false).build()) {
      var db = database.defaultDatabaseService();
      db.executeTransactionally("""
          CREATE (ctx:Context {id:'delete-me'})-[:HAS_PROVENANCE]->(:Provenance),
                 (other:Context {id:'keep-me'})-[:HAS_CHILD]->(foreign:Observation),
                 (ctx)-[:AFFECTS]->(foreign),
                 (ctx)-[:HAS_CHILD]->(shared:Observation), (other)-[:HAS_CHILD]->(shared),
                 (ctx)-[:HAS_AGENT]->(agent:Agent), (other)-[:HAS_AGENT]->(agent),
                 (ctx)-[:HAS_GEOMETRY]->(geometry:Geometry),
                 (other)-[:HAS_GEOMETRY]->(geometry)
          """);
      db.executeTransactionally(KnowledgeGraphNeo4j.Queries.REMOVE_CONTEXT,
          java.util.Map.of("contextId", "delete-me"));
      long remaining = db.executeTransactionally("MATCH (n) RETURN count(n) AS n",
          java.util.Map.of(), result -> (Long) result.next().get("n"));
      assertEquals(5, remaining);
      // An empty context must also be deleted (the old variable-length MATCH skipped it).
      db.executeTransactionally("CREATE (:Context {id:'empty'})");
      db.executeTransactionally(KnowledgeGraphNeo4j.Queries.REMOVE_CONTEXT,
          java.util.Map.of("contextId", "empty"));
      long empty = db.executeTransactionally("MATCH (c:Context {id:'empty'}) RETURN count(c) AS n",
          java.util.Map.of(), result -> (Long) result.next().get("n"));
      assertEquals(0, empty);
    }
  }

  private void assertChildren(String ownership) {
    try (var database = Neo4jBuilders.newInProcessBuilder().withDisabledServer()
        .withConfig(org.neo4j.configuration.connectors.BoltConnector.enabled, false).build()) {
      database.defaultDatabaseService().executeTransactionally("""
          CREATE (root:Context {id:'owner.context'}),
                 (parent:Observation {id:10}), (child:Observation {id:11}),
                 (foreign:Context {id:'other.context'}), (other:Observation {id:12}),
                 %s, (parent)-[:HAS_CHILD]->(child),
                 (foreign)-[:HAS_CHILD]->(other), (parent)-[:AFFECTS]->(other)
          """.formatted(ownership));
      var parent = new ObservationImpl();
      parent.setId(10);
      var query = new KnowledgeGraphQuery<RuntimeAsset>(KnowledgeGraphQuery.AssetType.ANY);
      query.source(parent).along(GraphModel.Relationship.HAS_CHILD);
      var compiled = Neo4jQueryCompiler.compile(query, "owner.context");
      var ids = database.defaultDatabaseService().executeTransactionally(
          compiled.cypher(), compiled.parameters(), result -> {
            var values = new ArrayList<Long>();
            while (result.hasNext()) {
              var node = (org.neo4j.graphdb.Node) result.next().get("n");
              values.add((Long) node.getProperty(GraphModel.Fields.ID));
            }
            return values;
          });
      assertEquals(List.of(11L), ids);
      // A causal edge to a foreign observation must not authorize that observation.
      var foreignQuery = new KnowledgeGraphQuery<RuntimeAsset>(KnowledgeGraphQuery.AssetType.ANY);
      foreignQuery.source(parent).along(GraphModel.Relationship.AFFECTS);
      var foreignCompiled = Neo4jQueryCompiler.compile(foreignQuery, "owner.context");
      long foreignCount = database.defaultDatabaseService().executeTransactionally(
          foreignCompiled.cypher(), foreignCompiled.parameters(), result -> result.stream().count());
      assertEquals(0L, foreignCount);
      var absentName = new KnowledgeGraphQuery<RuntimeAsset>(KnowledgeGraphQuery.AssetType.OBSERVATION);
      absentName.where(GraphModel.Fields.NAME,
          org.integratedmodelling.klab.api.data.KnowledgeGraph.Query.Operator.EQUALS, "absent");
      var complement = Neo4jQueryCompiler.compile((KnowledgeGraphQuery<?>) absentName.not(), "owner.context");
      long complementCount = database.defaultDatabaseService().executeTransactionally(
          complement.cypher(), complement.parameters(), result -> result.stream().count());
      assertEquals(2L, complementCount);
    }
  }
}
