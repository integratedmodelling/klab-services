package org.integratedmodelling.klab.support.graphdb.neo4j;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.neo4j.configuration.GraphDatabaseSettings;
import org.neo4j.configuration.connectors.BoltConnector;
import org.neo4j.graphdb.GraphDatabaseService;
import org.neo4j.harness.Neo4jBuilders;
import org.neo4j.kernel.internal.GraphDatabaseAPI;

class SourceWriteCostTest {
  @Test void countAndTimeWritesWithAndWithoutEnrollment() {
    try (var neo = Neo4jBuilders.newInProcessBuilder().withDisabledServer()
        .withConfig(GraphDatabaseSettings.procedure_unrestricted, java.util.List.of("klab.federation.*"))
        .withProcedure(SourceExportProcedures.class)
        .withConfig(BoltConnector.enabled, false).build()) {
      var db = neo.defaultDatabaseService();
      var journal = ((GraphDatabaseAPI) db).getDependencyResolver().resolveDependency(SourceJournal.class);
      var manager = neo.databaseManagementService();
      // Same process, query plans, workload and store. Compare the earlier writer with the
      // production listener, then repeat the reference to expose environmental variation.
      manager.unregisterTransactionEventListener(db.databaseName(),journal);
      try {
        measure(db, "reference", false);
      } finally { manager.registerTransactionEventListener(db.databaseName(),journal); }
      SourceExportProcedures.installIndexes(db);
      db.executeTransactionally("CALL db.awaitIndexes(30)");
      measure(db, "candidate", false);
      manager.unregisterTransactionEventListener(db.databaseName(),journal);
      try {
        measure(db, "reference with indexes", false);
      } finally { manager.registerTransactionEventListener(db.databaseName(),journal); }
      measure(db, "enrolled", true);
    }
  }

  private static void measure(GraphDatabaseService db, String variant, boolean enroll) {
    var samples = new double[3];
    for (int trial = -1; trial < samples.length; trial++) {
      var source = variant + "-" + trial;
      var params = Map.<String, Object>of("source", source);
      db.executeTransactionally("""
          CREATE (:Context {id:$source})
          WITH 1 AS ignored UNWIND range(1,32) AS id
          CREATE (:Observation {id:id,ownerContextId:$source, name:'before'})
          """, params);
      if (enroll) {
        db.executeTransactionally("""
            CALL klab.federation.guard($source,true) YIELD value AS guard
            CALL klab.federation.exchange($source,'reader','open',
              {profile:'observation-headers-v1',focus:[],until:guard.until}) YIELD value RETURN value
            """, params);
      }
      long start = System.nanoTime();
      for (int write = 0; write < 8; write++) {
        db.executeTransactionally("""
            MATCH (o:Observation {ownerContextId:$source}) SET o.name=$name
            """, Map.of("source", source, "name", "write-" + write));
      }
      if (trial >= 0) samples[trial] = (System.nanoTime() - start) / 1e6;
      db.executeTransactionally("MATCH (o:Observation {ownerContextId:$source}) SET o.name=o.name", params);
      long rows = db.executeTransactionally("""
          MATCH (l:KlabExportLease {source:$source}), (r:KlabExportRow {phase:'changes'})
          WHERE r.lease=l.lease RETURN count(r) AS n
          """, params, result -> (Long) result.next().get("n"));
      assertEquals(enroll ? 256 : 0, rows);
    }
    Arrays.sort(samples);
    System.out.printf("%s, 8 x 32 header updates, replay rows=%d, warm ms %.3f [%.3f, %.3f]%n",
        variant, enroll ? 256 : 0, samples[1], samples[0], samples[2]);
  }
}
