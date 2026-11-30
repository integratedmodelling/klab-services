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
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.EagerResult;
import org.neo4j.driver.ExecutableQuery;
import org.neo4j.driver.Record;
import org.neo4j.driver.Values;
import org.neo4j.harness.Neo4jBuilders;

class DashboardTwinCatalogTest {
  @Test
  void catalogRechecksAccessAndBatchesCommittedParticipation() {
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
      int before = calls.get();
      assertTrue(graph.getTwinParticipation(List.of(), null).isEmpty());
      assertEquals(before, calls.get());
    }
  }

  private static List<String> ids(KnowledgeGraphNeo4j graph, UserScope user) {
    return graph.getDashboardTwins(null, user).stream().map(KnowledgeGraphNeo4j.DashboardTwin::id).toList();
  }

  private static final class Fixture extends KnowledgeGraphNeo4j {
    Fixture(Driver driver) { this.driver = driver; }
    @Override public KnowledgeGraph contextualize(DigitalTwin.Configuration config, UserScope scope) {
      throw new UnsupportedOperationException();
    }
    @Override public KnowledgeGraph merge(java.net.URL url) { throw new UnsupportedOperationException(); }
    @Override public boolean isOnline() { return true; }
    @Override public void shutdown() {}
  }
}
