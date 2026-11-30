package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.integratedmodelling.klab.common.data.impl.ShardImpl;
import org.integratedmodelling.klab.runtime.storage.SharedStorageFixture;
import org.integratedmodelling.klab.runtime.storage.SharedStorageMaintenance;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.neo4j.configuration.GraphDatabaseSettings;
import org.neo4j.dbms.api.DatabaseManagementServiceBuilder;
import org.neo4j.graphdb.GraphDatabaseService;

public class StorageRevisionRecoveryIT {
  @TempDir Path directory;

  private static String head(GraphDatabaseService db) {
    try (var tx = db.beginTx(); var result = tx.execute("MATCH (o:Observation {id:41}) RETURN o.storageRevision AS root")) {
      return result.hasNext() ? (String) result.next().get("root") : null;
    }
  }
  private static org.neo4j.driver.Transaction transaction(GraphDatabaseService db) {
    return ClassificationPersistenceTest.embeddedTransaction(db.beginTx());
  }

  // Each invocation opens exactly the same on-disk Neo4j database. halt() skips every shutdown hook.
  public static void main(String[] args) throws Exception {
    Path dir = Path.of(args[0]);
    String point = args[1];
    var management = new DatabaseManagementServiceBuilder(dir.resolve("graph"))
        .setConfig(GraphDatabaseSettings.pagecache_memory, 32L << 20)
        .setConfig(org.neo4j.configuration.connectors.BoltConnector.enabled,false).build();
    try (var payload = new SharedStorageFixture(dir,"twin")) {
      var db = management.database("neo4j");
      try (var tx = db.beginTx()) {
        tx.execute("MERGE (:Observation {id:41,ownerContextId:'twin'})").close(); tx.commit();
      }
      String previous = head(db);
      if (!point.equals("seed")) {
        assertNotNull(previous);
        boolean committed = point.equals("verify");
        assertEquals(8192f + (committed ? 2 : 1), payload.last(previous));
        try (var tx = transaction(db)) {
          assertEquals(committed ? previous : null, RevisionPublication.committed(tx,"twin","update"));
          assertNull(RevisionPublication.committed(tx,"foreign","seed"));
          assertNotNull(RevisionPublication.committed(tx,"twin","seed"));
        }
      }
      if (point.equals("verify")) return;
      boolean seed = point.equals("seed");
      String receipt = payload.stage(seed ? 1 : 2);
      if (point.equals("pre-manifest")) Runtime.getRuntime().halt(77);
      String root = payload.seal(receipt,seed ? "seed" : "update",previous);
      if (point.equals("post-manifest")) Runtime.getRuntime().halt(77);
      var publication = new RevisionPublication();
      publication.include("twin",41,payload.shard);
      try (var tx = transaction(db)) {
        tx.run("CREATE (:Data {root:$root})",Map.of("root",root)).list();
        publication.publish(tx,"twin",()->false);
        if (point.equals("pre-commit")) Runtime.getRuntime().halt(77);
        tx.commit();
        if (point.equals("post-commit")) Runtime.getRuntime().halt(77);
      }
      assertEquals(root,head(db));
    } finally { management.shutdown(); }
  }

  private void process(Path dir, String point, int expected) throws Exception {
    String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
    Path arguments = dir.resolve("jvm.args");
    Path agent = Path.of(net.bytebuddy.agent.ByteBuddyAgent.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    Files.writeString(arguments,"-Xmx512m\n\"-javaagent:" + agent.toString().replace("\\","/") + "\"\n-cp\n\"" + cp.replace("\\","/") + "\"\n"
        + getClass().getName() + "\n\"" + dir.toString().replace("\\","/") + "\"\n" + point);
    Path log = dir.resolve(point + ".log");
    var proc = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
        "@"+arguments).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    try {
      assertTrue(proc.waitFor(120,TimeUnit.SECONDS), "Timed out at " + point);
      assertEquals(expected, proc.exitValue(), () -> {
        try { return Files.readString(log); } catch (Exception e) { return e.toString(); }
      });
    } finally { if (proc.isAlive()) proc.destroyForcibly(); }
  }

  @Test void hardStopsThenRestoreGraphAndReachableObjectsToANewDirectory() throws Exception {
    process(directory,"seed",0);
    for (String point : List.of("pre-manifest","post-manifest","pre-commit","post-commit")) process(directory,point,77);
    process(directory,"verify",0);
    var management = new DatabaseManagementServiceBuilder(directory.resolve("graph"))
        .setConfig(GraphDatabaseSettings.pagecache_memory, 32L << 20).build();
    var roots = new ArrayList<String>();
    try (var tx = management.database("neo4j").beginTx();
         var result = tx.execute("MATCH (r:StorageRevision) RETURN r.root AS root")) {
      result.forEachRemaining(row -> roots.add((String) row.get("root")));
      try (var data = tx.execute("MATCH (d:Data) RETURN count(d) AS count")) {
        assertEquals(2L,data.next().get("count"));
      }
    } finally { management.shutdown(); }
    assertEquals(2,roots.size());
    Path restored = Files.createDirectory(directory.resolve("restored"));
    try (var paths = Files.walk(directory.resolve("graph"))) {
      for (var path : (Iterable<Path>) paths::iterator) {
        Path dest = restored.resolve(directory.relativize(path));
        if (Files.isDirectory(path)) Files.createDirectories(dest);
        else Files.copy(path,dest);
      }
    }
    SharedStorageMaintenance.copy(directory.resolve("objects").toUri(),restored.resolve("objects").toUri(),"twin",roots);
    process(restored,"verify",0);
  }

  @Test void competingWritersCancellationExpiryAndReplay() throws Exception {
    var management = new DatabaseManagementServiceBuilder(directory.resolve("graph"))
        .setConfig(GraphDatabaseSettings.pagecache_memory, 32L << 20).build();
    try {
      var db = management.database("neo4j");
      try (var tx = db.beginTx()) {
        tx.execute("CREATE (:Observation {id:41,ownerContextId:'twin'})").close(); tx.commit();
      }
      var gate = new CyclicBarrier(2);
      try (var pool = Executors.newFixedThreadPool(2)) {
        var outcomes = new ArrayList<Future<Boolean>>();
        for (String op : List.of("a","b")) outcomes.add(pool.submit(() -> {
          try (var tx = transaction(db)) {
            var publication = proposal(op,null,Long.MAX_VALUE);
            gate.await(20,TimeUnit.SECONDS);
            try { publication.publish(tx,"twin",()->false); }
            catch (IllegalStateException stale) { return false; }
            tx.commit(); return true;
          }
        }));
        assertNotEquals(outcomes.get(0).get(45,TimeUnit.SECONDS), outcomes.get(1).get(45,TimeUnit.SECONDS));
      }
      String winner = head(db);
      try (var tx = transaction(db)) {
        assertThrows(IllegalStateException.class, () -> proposal("expired",winner,0).publish(tx,"twin",()->false));
        assertThrows(IllegalStateException.class, () -> proposal("cancelled",winner,Long.MAX_VALUE).publish(tx,"twin",()->true));
        assertThrows(IllegalStateException.class, () -> proposal(winner,winner,Long.MAX_VALUE).publish(tx,"twin",()->false));
        assertEquals(winner,RevisionPublication.committed(tx,"twin",winner));
      }
      assertEquals(winner,head(db));
    } finally { management.shutdown(); }
  }

  private static RevisionPublication proposal(String op, String parent, long expiry) {
    var shard = new ShardImpl();
    shard.setShardCount(1); shard.setShardIndex(0); shard.setStorageRevision(op);
    shard.acceptReceipt("partition"); shard.preparePublication(new ShardImpl.Publication("twin",parent,op,expiry));
    var publication = new RevisionPublication(); publication.include("twin",41,shard);
    return publication;
  }
}
