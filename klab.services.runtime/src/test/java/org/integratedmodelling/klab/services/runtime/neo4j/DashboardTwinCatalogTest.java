package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.ObservedEvent;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.digitaltwin.SchedulerJournal;
import org.integratedmodelling.klab.utilities.Utils;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.TwinGraphKind;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.TwinGraphNode;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.EagerResult;
import org.neo4j.driver.ExecutableQuery;
import org.neo4j.driver.Record;
import org.neo4j.driver.Values;
import org.neo4j.harness.Neo4jBuilders;

class DashboardTwinCatalogTest {
  @Test
  void catalogRechecksAccessAndBatchesCommittedParticipation() throws Exception {
    try (var database = Neo4jBuilders.newInProcessBuilder().withDisabledServer()
        .withConfig(org.neo4j.configuration.connectors.BoltConnector.enabled, false).build()) {
      var db = database.defaultDatabaseService();
      db.executeTransactionally("""
          CREATE (open:Context {id:'alice.open', name:'Open', user:'alice', rights:'*,!bob', expiration:'EXPLICIT_ACTION', lastUpdate:1000}),
            (:Context {id:'alice.private', name:'Private', user:'alice', rights:'', expiration:'EXPLICIT_ACTION'}),
            (:Context {id:'alice.shared', name:'Shared', user:'alice', rights:'bob', expiration:'SERVICE_SHUTDOWN'}),
            (open)-[:HAS_PROVENANCE]->(p:Provenance),
            (p)-[:HAS_CHILD]->(creation:Activity {type:'CONTEXT_INITIALIZATION', end:1}),
            (creation)-[:BY_AGENT]->(alice:Agent {type:'USER', name:'alice'}),
            (creation)-[:TRIGGERED]->(recent:Activity {outcome:'SUCCESS', end:timestamp()}),
            (recent)-[:BY_AGENT]->(bob:Agent {type:'USER', name:'bob'}),
            (p)-[:HAS_CHILD]->(:Activity {outcome:'SUCCESS', end:timestamp()})-[:BY_AGENT]->(bob),
            (p)-[:HAS_CHILD]->(:Activity {outcome:'SUCCESS', end:timestamp()})-[:BY_AGENT]->(:Agent {type:'AI', name:'k.LAB'})
          """);
      var calls = new AtomicInteger();
      var driver = mock(Driver.class);
      when(driver.executableQuery(anyString())).thenAnswer(call -> {
        String cypher = call.getArgument(0);
        var query = mock(ExecutableQuery.class);
        when(query.withParameters(anyMap())).thenAnswer(bind -> {
          Map<String, Object> params = bind.getArgument(0);
          when(query.execute()).thenAnswer(run -> {
            calls.incrementAndGet();
            List<Record> rows = db.executeTransactionally(cypher, params, result ->
                result.stream().map(row -> {
                  var record = mock(Record.class);
                  when(record.asMap()).thenReturn(row);
                  when(record.get(anyString())).thenAnswer(key -> Values.value(row.get(key.getArgument(0))));
                  return record;
                }).toList());
            var eager = mock(EagerResult.class);
            when(eager.records()).thenReturn(rows);
            return eager;
          });
          return query;
        });
        return query;
      });
      var graph = new Fixture(driver);
      db.executeTransactionally("CREATE (:Context {id:'alice.nested.other', user:'other'})");
      int beforeSessionChecks = calls.get();
      var ownership = graph.getSessionTwinOwners(List.of("alice", "ali"), null);
      assertEquals(Set.of("alice.open", "alice.private", "alice.shared"),
          Set.copyOf(ownership.stream().map(KnowledgeGraphNeo4j.SessionTwinOwner::id).toList()));
      assertEquals(1, calls.get() - beforeSessionChecks, "One ownership query across the requested sessions");
      db.executeTransactionally("MATCH (c:Context {id:'alice.nested.other'}) DELETE c");
      var bob = mock(UserScope.class);
      var identity = mock(UserIdentity.class);
      when(bob.getUser()).thenReturn(identity);
      when(identity.getUsername()).thenReturn("bob");
      when(identity.getGroups()).thenReturn(Set.of());

      assertEquals(List.of("alice.open"), ids(graph, null));
      assertEquals(List.of("alice.shared"), ids(graph, bob));
      assertEquals(1000L, graph.getDashboardTwins("alice.open", null).getFirst().lastUpdate());
      assertNull(graph.getDashboardTwins("alice.shared", bob).getFirst().lastUpdate());
      var requested = List.of("alice.open", "alice.private", "alice.shared");
      int beforeIdleRead = calls.get();
      var previousIdle = graph.getDashboardIdleTimes(requested, null);
      assertEquals(beforeIdleRead + 1, calls.get());
      assertEquals(Set.of("alice.open"), previousIdle.keySet());
      db.executeTransactionally("MATCH (c:Context {id:'alice.open'}) SET c.lastUpdate = timestamp()");
      var currentIdle = graph.getDashboardIdleTimes(requested, null);
      assertTrue(currentIdle.get("alice.open") < previousIdle.get("alice.open"));
      assertEquals(Set.of("alice.shared"), graph.getDashboardIdleTimes(requested, bob).keySet());
      assertTrue(graph.getDashboardTwins("alice.private", null).isEmpty());
      assertTrue(graph.getDashboardTwins("alice.open", bob).isEmpty());
      assertEquals(Set.of("bob"),
          graph.getTwinParticipation(List.of("alice.open"), null).get("alice.open").recentUsers());

      var times = new ArrayList<Long>();
      var metricsTimes = new ArrayList<Long>();
      var ownershipTimes = new ArrayList<Long>();
      for (int run = 0; run < 12; run++) {
        int before = calls.get();
        long start = System.nanoTime();
        var counts = graph.getTwinParticipation(ids(graph, null), null);
        long elapsed = System.nanoTime() - start;
        assertEquals(2, counts.get("alice.open").contributors());
        assertEquals(2, calls.get() - before, "One catalog query and one participation query");
        if (run >= 3) times.add(elapsed);
        before = calls.get();
        start = System.nanoTime();
        assertEquals(3, graph.getSessionTwinOwners(List.of("alice"), null).size());
        elapsed = System.nanoTime() - start;
        assertEquals(1, calls.get() - before);
        if (run >= 3) ownershipTimes.add(elapsed);
        before = calls.get();
        start = System.nanoTime();
        var idle = graph.getDashboardIdleTimes(requested, null);
        var participation = graph.getTwinParticipation(List.copyOf(idle.keySet()), null);
        elapsed = System.nanoTime() - start;
        assertEquals(Set.of("alice.open"), idle.keySet());
        assertEquals(2, participation.get("alice.open").contributors());
        assertEquals(2, calls.get() - before, "One batch for idle times and one for participation");
        if (run >= 3) metricsTimes.add(elapsed);
      }
      Collections.sort(times);
      System.out.printf("Dashboard catalog and counts warm median (3 twins, 4 activities, 9 reads): %.2f ms%n",
          times.get(times.size() / 2) / 1_000_000.0);
      Collections.sort(metricsTimes);
      System.out.printf("Dashboard badge poll warm median (3 requested twins, 9 reads): %.2f ms%n",
          metricsTimes.get(metricsTimes.size() / 2) / 1_000_000.0);
      Collections.sort(ownershipTimes);
      System.out.printf("Session ownership batch warm median (3 twins, 9 reads): %.2f ms%n",
          ownershipTimes.get(ownershipTimes.size() / 2) / 1_000_000.0);
      int before = calls.get();
      assertTrue(graph.getTwinParticipation(List.of(), null).isEmpty());
      assertEquals(before, calls.get());

      db.executeTransactionally("""
          MATCH (root:Context {id:'alice.open'})
          CREATE (root)-[:HAS_CHILD]->(group:Cohort{id:10, name:'Surveyors'}),
            (group)-[:HAS_MEMBER]->(agent:Observation{id:11, name:'Alice', urn:'alice.observer', semantictype:'AGENT'}),
            (agent)-[:PERCEIVES_GEOMETRY]->(:Geometry{definition:'*'}),
            (group)-[:HAS_MEMBER]->(:Observation{id:12, name:'Foreign', ownerContextId:'elsewhere', semantictype:'AGENT'})
          """);
      before = calls.get();
      assertEquals(List.of(new KnowledgeGraphNeo4j.TwinTreeRow("10", null, "Surveyors", "cohort")),
          graph.getTwinTree("alice.open", null, null));
      assertEquals(List.of(new KnowledgeGraphNeo4j.TwinTreeRow("11", "10", "Alice", "observation")),
          graph.getTwinTree("alice.open", 10L, null));
      assertEquals(List.of(new KnowledgeGraphNeo4j.TwinTreeRow("11", null, "Alice", "observation")),
          graph.searchTwinTree("alice.open", "alice", null));
      assertEquals(List.of(new KnowledgeGraphNeo4j.TwinObserver("11", "Alice", "Surveyors", true)),
          graph.getTwinObservers("alice.open", "alice.observer", null));
      assertEquals("*", graph.getTwinObservedGeometry("alice.open", 11, null));
      assertEquals(5, calls.get() - before, "One graph read per projection");
      var stubReads = new ArrayList<Long>();
      var mapReads = new ArrayList<Long>();
      for (int run = 0; run < 12; run++) {
        before = calls.get();
        long start = System.nanoTime();
        assertEquals(1, graph.getDashboardTwins("alice.open", null).size());
        long metadata = System.nanoTime() - start;
        assertEquals(1, calls.get() - before);
        assertEquals(1, graph.getTwinObservers("alice.open", "", null).size());
        assertEquals("*", graph.getTwinObservedGeometry("alice.open", 11, null));
        assertEquals(3, calls.get() - before);
        if (run >= 3) {
          stubReads.add(metadata);
          mapReads.add(System.nanoTime() - start);
        }
      }
      Collections.sort(stubReads);
      Collections.sort(mapReads);
      System.out.printf("Twin metadata / selected-observer map warm medians (9 reads): %.2f / %.2f ms%n",
          stubReads.get(4) / 1_000_000.0, mapReads.get(4) / 1_000_000.0);

      db.executeTransactionally("""
          MATCH (agent:Observation {id:11}), (group:Cohort {id:10})
          CREATE (agent)-[:HAS_GEOMETRY]->(:Geometry {definition:'agent-support'}),
            (agent)-[:HAS_CHILD]->(quality:Observation {id:13, name:'Elevation', semantictype:'LENGTH'}),
            (quality)-[:HAS_GEOMETRY]->(:Geometry {definition:'quality-support'}),
            (group)-[:HAS_MEMBER]->(:Observation {id:14, klabCurrent:false}),
            (:Observation {id:15, ownerContextId:'alice.open'}),
            (group)-[:HAS_MEMBER]->(:Observation {id:16, name:'No geometry'})
          """);
      assertEquals(new KnowledgeGraphNeo4j.TwinObservationFootprint("Alice", "agent-support", false),
          graph.getTwinObservationFootprint("alice.open", 11, null));
      assertEquals(new KnowledgeGraphNeo4j.TwinObservationFootprint("No geometry", null, false),
          graph.getTwinObservationFootprint("alice.open", 16, null));
      for (long hidden : List.of(10L, 12L, 14L, 15L)) {
        assertNull(graph.getTwinObservationFootprint("alice.open", hidden, null));
      }
      assertNull(graph.getTwinObservationFootprint("alice.private", 13, null));
      before = calls.get();
      assertNull(graph.getTwinQualityObservation("alice.open", 13, null), "A footprint alone cannot produce values");
      assertTrue(graph.getTwinQualityShards("alice.private", 13, null).isEmpty());
      assertEquals(2, calls.get() - before, "One targeted graph read per quality projection");
      var footprintReads = new ArrayList<Long>();
      for (int run = 0; run < 12; run++) {
        before = calls.get();
        long start = System.nanoTime();
        assertEquals(1, graph.getDashboardTwins("alice.open", null).size());
        assertEquals(new KnowledgeGraphNeo4j.TwinObservationFootprint("Elevation", "quality-support", true),
            graph.getTwinObservationFootprint("alice.open", 13, null));
        long elapsed = System.nanoTime() - start;
        assertEquals(2, calls.get() - before, "One visibility read and one selected footprint read");
        if (run >= 3) footprintReads.add(elapsed);
      }
      Collections.sort(footprintReads);
      System.out.printf("Selected footprint warm median (9 selections, 2 graph reads each): %.2f ms%n",
          footprintReads.get(4) / 1_000_000.0);

      db.executeTransactionally("""
          MATCH (ctx:Context {id:'alice.open'})-[:HAS_PROVENANCE]->(prov)-[:HAS_CHILD]->
            (:Activity {type:'CONTEXT_INITIALIZATION'})-[:TRIGGERED]->(resolve)
          SET resolve.name='Resolve elevation'
          CREATE (ctx)-[:HAS_DATAFLOW]->(flow:Dataflow {name:'Dataflow'}),
            (flow)-[:HAS_CHILD]->(output:Actuator {name:'Elevation output', ownerContextId:'alice.open'}),
            (output)-[:HAS_CHILD]->(:Actuator {name:'Read elevation', ownerContextId:'alice.open'}),
            (resolve)-[:HAS_PLAN]->(output),
            (output)-[:HAS_CHILD]->(foreign:Actuator {name:'Foreign actuator', ownerContextId:'alice.private'}),
            (foreign)-[:HAS_CHILD]->(:Actuator {name:'Behind foreign actuator'}),
            (resolve)-[:TRIGGERED]->(:Activity {name:'Foreign activity', ownerContextId:'alice.private'}),
            (ctx)-[:HAS_CHILD]->(:Actuator {name:'Outside dataflow'})
          """);
      var actuator = new org.integratedmodelling.common.runtime.ActuatorImpl();
      actuator.setName("Read elevation");
      var observable = new org.integratedmodelling.common.knowledge.ObservableImpl();
      observable.setUrn("test:Elevation");
      actuator.setOperationObservable(observable);
      org.integratedmodelling.klab.api.documentation.OpenEOProcessGraph.capture(
          actuator, 0, "urn:klab:test:openEO:elevation", "a".repeat(64), Map.of("version", 1,
              "graph", Map.of("nodes", List.of(Map.of("id", "load", "process", "load_collection",
                  "result", true)), "edges", List.of())));
      db.executeTransactionally("""
          MATCH (:Context {id:'alice.open'})-[:HAS_DATAFLOW]->(:Dataflow)-[:HAS_CHILD]->(:Actuator)
            -[:HAS_CHILD]->(reader:Actuator {name:'Read elevation'})
          SET reader.dataJson = $data
          """, Map.of("data", graph.actuatorData(actuator)));

      before = calls.get();
      var dataflow = graph.getTwinGraph("alice.open", TwinGraphKind.DATAFLOW, null);
      assertEquals(List.of("Dataflow", "Elevation output", "Read elevation"),
          dataflow.nodes().stream().map(TwinGraphNode::name).toList());
      assertEquals(dataflow.nodes().getFirst().id(), dataflow.root());
      assertEquals(dataflow.nodes().get(1).id(), dataflow.links().stream()
          .filter(link -> link.source().equals(dataflow.root())).findFirst().orElseThrow().target());
      assertEquals(2, dataflow.links().size());
      assertEquals(1, calls.get() - before, "The committed topology shares the bounded graph read");
      assertNull(dataflow.nodes().get(1).openEO());
      var openEO = dataflow.nodes().get(2).openEO();
      assertNotNull(openEO);
      assertEquals("load_collection (load) · result",
          openEO.getRoot().getChildren().getFirst().getChildren().getFirst().getLabels().getFirst().getText());
      var reloaded = graph.getTwinGraph("alice.open", TwinGraphKind.DATAFLOW, null).nodes().get(2);
      assertEquals(Utils.Json.asString(openEO), Utils.Json.asString(reloaded.openEO()));

      var provenance = graph.getTwinGraph("alice.open", TwinGraphKind.PROVENANCE, null);
      assertEquals(10, provenance.nodes().size());
      assertEquals(1, provenance.nodes().stream().filter(node -> node.name().equals("bob")).count());
      assertEquals(Set.of("HAS_CHILD", "TRIGGERED", "BY_AGENT", "HAS_PLAN"),
          Set.copyOf(provenance.links().stream().map(KnowledgeGraphNeo4j.TwinGraphLink::kind).toList()));
      assertFalse(provenance.nodes().stream().anyMatch(node -> node.name().contains("Foreign")));
      assertTrue(graph.getTwinGraph("alice.private", TwinGraphKind.PROVENANCE, null).nodes().isEmpty());

      db.executeTransactionally("""
          CREATE (:Context {id:'alice.large', name:'Large twin', user:'alice', rights:'*', expiration:'EXPLICIT_ACTION'})
            -[:HAS_DATAFLOW]->(flow:Dataflow {name:'Dataflow'})
          WITH flow
          UNWIND range(1,180) AS number
          CREATE (flow)-[:HAS_CHILD]->(:Actuator {name:'Actuator ' + toString(number), ownerContextId:'alice.large'})
          """);
      var graphReads = new ArrayList<Long>();
      var limited = graph.getTwinGraph("alice.large", TwinGraphKind.DATAFLOW, null);
      for (int run = 0; run < 12; run++) {
        before = calls.get();
        long start = System.nanoTime();
        assertEquals(1, graph.getDashboardTwins("alice.large", null).size());
        assertEquals(limited, graph.getTwinGraph("alice.large", TwinGraphKind.DATAFLOW, null));
        if (run >= 3) graphReads.add(System.nanoTime() - start);
        assertEquals(2, calls.get() - before, "One visibility read and one bounded graph read");
      }
      assertTrue(limited.truncated());
      assertEquals(150, limited.nodes().size());
      assertEquals(149, limited.links().size());
      assertTrue(limited.links().stream().allMatch(link -> link.source().equals(limited.root())));
      Collections.sort(graphReads);
      System.out.printf("Twin graph warm median (180 actuators, 9 selections): %.2f ms, %d JSON bytes%n",
          graphReads.get(4) / 1_000_000.0,
          new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(limited).length);

      String space = "S2(1,1){bbox=[-3 -2 43 44],proj=EPSG:4326}";
      var ticks = new ArrayList<Map<String, Object>>();
      for (int n = 0; n < 180; n++) {
        var changed = n % 6 == 0 ? List.of(32L) : List.<Long>of();
        var journal = new SchedulerJournal(1, "step-" + n, null, Scheduler.Event.Type.TEMPORAL_TRANSITION,
            n, n + 1, "r", "p", "*", 1000 + n, changed, !changed.isEmpty());
        ticks.add(Map.of("id", 1000 + n, "receipt",
            Utils.Json.asString(Map.of("contextId", "alice.open", "journals", List.of(journal)))));
      }
      var occurrence = new ArrayList<SchedulerJournal>();
      for (var boundary : List.of(Scheduler.Event.Boundary.START, Scheduler.Event.Boundary.END)) {
        long at = boundary == Scheduler.Event.Boundary.START ? 3 : 7;
        occurrence.add(new SchedulerJournal(2, "flood-" + boundary, null, Scheduler.Event.Type.EVENT,
            at, at, "r", "p", space, 420, List.of(32L), true,
            new ObservedEvent(31, "water:Flood", "Flood", 3, 7, space, boundary)));
      }
      db.executeTransactionally("""
          MATCH (c:Context {id:'alice.open'})-[:HAS_PROVENANCE]->(p:Provenance)
          CREATE (c)-[:INHERITS]->(:TemplateBase {id:'base'})-[:HAS_PROVENANCE]->(:Provenance)
              -[:HAS_CHILD]->(:Activity {id:421,`klab.transition.commit`:$occurrence})
          WITH p UNWIND $ticks AS tick
          CREATE (p)-[:HAS_CHILD]->(:Activity {id:tick.id,`klab.transition.commit`:tick.receipt})
          """, Map.of("ticks", ticks,
              "occurrence", Utils.Json.asString(Map.of("contextId", "base", "journals", occurrence))));
      var historyTimes = new ArrayList<Long>();
      TwinTimeline timeline = null;
      for (int run = 0; run < 10; run++) {
        before = calls.get();
        long start = System.nanoTime();
        assertEquals(1, graph.getDashboardTwins("alice.open", null).size());
        timeline = graph.getTwinTimeline("alice.open", null);
        if (run > 0) historyTimes.add(System.nanoTime() - start);
        assertEquals(2, calls.get() - before, "One authorization and one projection for the whole history");
        assertEquals(31, timeline.events().size());
        assertEquals(0L, timeline.start());
        assertEquals(180L, timeline.end());
      }
      var flood = timeline.events().stream().filter(e -> e.type() != null).findFirst().orElseThrow();
      assertEquals("water:Flood", flood.type());
      assertEquals(1, flood.changes());
      assertEquals(3L, flood.start());
      assertEquals(7L, flood.end());
      assertEquals("flood-END", flood.revision());
      assertEquals(space, graph.getTwinEventGeometry("alice.open", 421, 31, null));
      assertNull(graph.getTwinEventGeometry("alice.private", 421, 31, null));
      Collections.sort(historyTimes);
      System.out.printf("Twin timeline warm median (182 journal entries, 31 marks, 9 reads): %.2f ms, %d JSON bytes%n",
          historyTimes.get(4) / 1_000_000.0, Utils.Json.asString(timeline).getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
    }
  }

  private static List<String> ids(KnowledgeGraphNeo4j graph, UserScope user) {
    return graph.getDashboardTwins(null, user).stream().map(KnowledgeGraphNeo4j.DashboardTwin::id).toList();
  }

  private static final class Fixture extends KnowledgeGraphNeo4j {
    Fixture(Driver driver) { this.driver = driver; }
    Object actuatorData(org.integratedmodelling.klab.api.services.runtime.Actuator actuator) {
      return asParameters(actuator).get("dataJson");
    }
    @Override public KnowledgeGraph contextualize(DigitalTwin.Configuration config, UserScope scope) {
      throw new UnsupportedOperationException();
    }
    @Override public KnowledgeGraph merge(java.net.URL url) { throw new UnsupportedOperationException(); }
    @Override public boolean isOnline() { return true; }
    @Override public void shutdown() {}
  }
}
