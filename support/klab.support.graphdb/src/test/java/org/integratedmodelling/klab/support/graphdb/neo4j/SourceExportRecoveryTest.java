package org.integratedmodelling.klab.support.graphdb.neo4j;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.neo4j.configuration.GraphDatabaseSettings;
import org.neo4j.configuration.connectors.BoltConnector;
import org.neo4j.graphdb.GraphDatabaseService;
import org.neo4j.harness.*;

class SourceExportRecoveryTest {
  @TempDir Path store;
  String user = "alice";
  int pages, bytes;

  private Neo4j start() {
    return Neo4jBuilders.newInProcessBuilder(store.resolve("harness")).withDisabledServer()
        .withConfig(BoltConnector.enabled, false)
        .withConfig(GraphDatabaseSettings.data_directory, store.toAbsolutePath())
        .withConfig(GraphDatabaseSettings.procedure_unrestricted, List.of("klab.federation.*"))
        .withProcedure(SourceExportProcedures.class).build();
  }

  @SuppressWarnings("unchecked")
  Map<String,Object> exchange(GraphDatabaseService db, String op, Map<String,Object> options) {
    try (var tx = db.beginTx()) {
      var guarded = new HashMap<>(options);
      try (var guard = tx.execute("CALL klab.federation.guard('a',$watch)",
          Map.of("watch", op.equals("open") || op.equals("renew")))) {
        var policy = (Map<?,?>)guard.next().get("value");
        assertEquals("alice", policy.get("user"));
        if (policy.containsKey("until")) guarded.put("until", policy.get("until"));
      }
      try (var rows = tx.execute("CALL klab.federation.exchange('a',$caller,$op,$options)",
          Map.of("caller",user,"op",op,"options",guarded))) {
        var value = (Map<String,Object>) rows.next().get("value");
        tx.commit();
        return value;
      }
    }
  }

  Map<String,Object> open(GraphDatabaseService db, List<Long> focus, long observer) {
    return exchange(db, "open", Map.of("focus",focus, "observer",observer, "profile","observation-headers-v1"));
  }

  Map<String,Object> page(GraphDatabaseService db, Map<String,Object> lease, String phase, Object cursor) {
    var value = exchange(db, phase, Map.of("lease",lease.get("lease"),"generation",lease.get("generation"),
        "cursor",cursor,"limit",2L));
    if (!value.containsKey("error")) {
      pages++;
      try { bytes += SourceSelection.JSON.writeValueAsBytes(value).length; }
      catch (Exception e) { throw new AssertionError(e); }
    }
    return value;
  }

  @SuppressWarnings("unchecked")
  static List<Map<String,Object>> apply(Map<String,Object> view, Map<String,Object> page) {
    var records = (List<Map<String,Object>>) page.get("records");
    for (var entry : records) {
      var key = (String) entry.get("key");
      if (entry.get("record") == null) view.remove(key);
      else view.put(key,entry.get("record"));
    }
    return records;
  }

  Object drain(GraphDatabaseService db, Map<String,Object> grant, String phase,
      Object cursor, Map<String,Object> view) {
    Map<String,Object> p;
    do {
      p = page(db, grant, phase, cursor);
      apply(view, p);
      cursor = p.get("next");
    } while (Boolean.TRUE.equals(p.get("more")));
    return cursor;
  }

  void seed(GraphDatabaseService db) {
    db.executeTransactionally("""
        CREATE (:Context {id:'a',user:'alice',rights:'bob'}), (:Context {id:'b',user:'bob'}),
          (x:Observation {id:1,ownerContextId:'a',name:'parent'}),
          (y:Observation {id:2,ownerContextId:'a',name:'old',storageRevision:'r1'}),
          (z:Observation {id:3,ownerContextId:'a',name:'removed'}),
          (f:Observation {id:4,ownerContextId:'b',name:'foreign'}),
          (:Observation {id:5,name:'unstamped'}),
          (x)-[:HAS_CHILD]->(y), (x)-[:AFFECTS {weight:1}]->(y),
          (x)-[:AFFECTS {weight:2,privateToken:'private'}]->(y), (x)-[:AFFECTS]->(f)
        """);
    SourceExportProcedures.installIndexes(db);
    db.executeTransactionally("CALL db.awaitIndexes(30)");
  }

  @Test void onlyAnAuthorizedEventLeaseReplaysTheStormFootprintAndPhases() throws Exception {
    Map<String,Object> headers,events;
    String shape="S2(1,1){proj=EPSG:4326,shape=EPSG:4326 POLYGON ((0 0&comma;0 4&comma;4 0&comma;0 0))}";
    try (var neo=start()) {
      var db=neo.defaultDatabaseService();
      seed(db);
      headers=open(db,List.of(),0);
      var request=new HashMap<String,Object>(Map.of("focus",List.of(),"observer",0L,"profile","observation-events-v1"));
      assertEquals("FORBIDDEN",exchange(db,"open",request).get("error"));
      request.put("allowEvents",true);
      events=exchange(db,"open",request);
      assertEquals("observation-events-v1",events.get("name"));
      db.executeTransactionally("""
          CREATE (:Observation {ownerContextId:'a',id:10,type:'EVENT',semantictype:'EVENT',
            individualEvent:true,observable:'weather:Storm',privateValue:'secret'})-[:HAS_GEOMETRY]->
            (:Geometry {definition:$path})
          """,Map.of("path",shape));
      db.executeTransactionally("MATCH (o:Observation {id:10}) SET o.eventStartedAt=1000");
    }
    try (var neo=start()) {
      var db=neo.defaultDatabaseService();
      db.executeTransactionally("MATCH (o:Observation {id:10}) SET o.eventEndedAt=2000");
      var plain=page(db,headers,"changes",headers.get("changesStart"));
      assertEquals(1,apply(new HashMap<>(),plain).size());
      assertFalse(plain.toString().contains("eventGeometry"));
      assertFalse(plain.toString().contains("eventStartedAt"));
      assertFalse(plain.toString().contains("eventEndedAt"));
      assertEquals("FORBIDDEN",page(db,events,"changes",events.get("changesStart")).get("error"));
      var opts=new HashMap<String,Object>(Map.of("allowEvents",true,"lease",events.get("lease"),
          "generation",events.get("generation"),"cursor",events.get("changesStart"),"limit",16L));
      var replay=exchange(db,"changes",opts);
      var facts=apply(new HashMap<>(),replay);
      assertEquals(3,facts.size());
      var evidence=facts.stream().map(row -> (Map<?,?>)((Map<?,?>)row.get("record")).get("properties")).toList();
      assertNull(evidence.getFirst().get("eventStartedAt"));
      assertEquals(1000L,((Number)evidence.get(1).get("eventStartedAt")).longValue());
      assertNull(evidence.get(1).get("eventEndedAt"));
      assertEquals(2000L,((Number)evidence.getLast().get("eventEndedAt")).longValue());
      for (var fields:evidence) {
        assertEquals(shape,fields.get("eventGeometry"));
        assertFalse(fields.containsKey("privateValue"));
      }
      opts.put("cursor",replay.get("next"));
      assertEquals(List.of(),exchange(db,"changes",opts).get("records"));
      System.out.printf("Storm lease comparison: headers %d B, authorized events %d B, one page each%n",
          SourceSelection.JSON.writeValueAsBytes(plain).length,SourceSelection.JSON.writeValueAsBytes(replay).length);
    }
  }

  @Test void resumesPinnedSnapshotAndPartialCommitAfterRestart() throws Exception {
    Map<String,Object> grant;
    var view = new HashMap<String,Object>();
    Object snapshotCursor, replayCursor;
    try (var neo = start()) {
      var db = neo.defaultDatabaseService();
      seed(db);
      var pending = new CountDownLatch(1);
      var allowCommit = new CountDownLatch(1);
      // The writer's transaction starts before enrollment, then commits between snapshot pages.
      try (var writers = Executors.newSingleThreadExecutor()) {
        var writer = writers.submit(() -> {
          try (var tx = db.beginTx()) {
            tx.execute("""
                MATCH (o:Observation {id:2}) SET o.name='new',o.storageRevision='r2'
                """).close();
            pending.countDown();
            if (!allowCommit.await(20, TimeUnit.SECONDS)) throw new IllegalStateException("Writer timed out");
            tx.execute("""
                MATCH (x:Observation {id:1})-[r:AFFECTS {weight:2}]->(y:Observation {id:2}),
                      (z:Observation {id:3})
                SET r.weight=7 CREATE (:Observation {id:6,ownerContextId:'a',name:'added'})
                DETACH DELETE z
                """).close();
            tx.commit();
          }
          return null;
        });
        try {
          assertTrue(pending.await(20, TimeUnit.SECONDS));
          grant = open(db, List.of(), 0);
          var first = page(db,grant,"snapshot",grant.get("snapshot"));
          apply(view,first);
          assertEquals(true,first.get("more"));
          snapshotCursor = first.get("next");
        } finally { allowCommit.countDown(); }
        writer.get(30, TimeUnit.SECONDS);
      }
      try (var tx = db.beginTx()) {
        tx.execute("MATCH (o:Observation {id:2}) SET o.name='rolled back'").close();
        tx.rollback();
      }
      db.executeTransactionally("MATCH (o:Observation {id:2}) SET o.name='new'");
    }
    try (var neo = start()) {
      var db = neo.defaultDatabaseService();
      // First operation after restart is a writer, before any consumer has reconnected.
      db.executeTransactionally("MATCH (o:Observation {id:6}) SET o.name='after restart'");
      drain(db,grant,"snapshot",snapshotCursor,view);
      assertEquals(6,view.size());
      assertTrue(view.toString().contains("old"));
      assertFalse(view.toString().contains("new"));
      assertFalse(view.toString().contains("private"));
      assertFalse(view.containsKey("o:4"));
      assertFalse(view.containsKey("o:5"));
      var first = page(db,grant,"changes",grant.get("changesStart"));
      var events = apply(view,first);
      assertEquals(2,events.size());
      assertEquals(1L,events.getFirst().get("sequence"));
      assertEquals(false,events.getLast().get("last"));
      replayCursor = first.get("next");
    }
    try (var neo = start()) {
      var db = neo.defaultDatabaseService();
      var next = page(db,grant,"changes",replayCursor);
      var tail = apply(view,next);
      assertEquals(true,tail.getLast().get("last"));
      assertEquals(1L,tail.getLast().get("sequence"));
      var finalPage = page(db,grant,"changes",next.get("next"));
      assertEquals(1,apply(view,finalPage).size());
      assertEquals(2L,finalPage.get("watermark"));
      var empty = page(db,grant,"changes",finalPage.get("next"));
      assertEquals(List.of(),empty.get("records"));
      assertEquals(finalPage.get("next"),empty.get("next"));
      assertFalse(view.containsKey("o:3"));
      assertTrue(view.toString().contains("after restart"));
      assertTrue(view.toString().contains("storageRevision=r2"));
      assertTrue(view.toString().contains("weight=7"));
      var fresh = open(db,List.of(),0);
      assertEquals(grant.get("twin"),fresh.get("twin"));
      assertEquals(grant.get("generation"),fresh.get("generation"));
      assertEquals(2L,fresh.get("cut"));
      var expected = new HashMap<String,Object>();
      drain(db,fresh,"snapshot",fresh.get("snapshot"),expected);
      assertEquals(expected,view);
      System.out.printf("Recovery: 6 baseline records, 5 replay records, %d pages, %d JSON bytes including comparison%n", pages, bytes);
    }
  }

  @Test void selectionsPublishVisibilityChangesAndKeepIndependentCursors() {
    try (var neo = start()) {
      var db = neo.defaultDatabaseService();
      seed(db);
      db.executeTransactionally("""
          MATCH (y:Observation {id:2})
          CREATE (agent:Observation {id:7,semantictype:'AGENT',ownerContextId:'a'}),
                 (a:Activity {id:8,ownerContextId:'a'})-[:HAS_OBSERVER]->(agent),
                 (a)-[:CREATED]->(y)
          """);
      var root = open(db,List.of(),0);
      var narrow = open(db,List.of(1L,2L),7);
      var tree = open(db,List.of(1L),0);
      assertEquals("SELECTION",open(db,List.of(1L,3L),0).get("error"));
      assertEquals("SELECTION",open(db,List.of(),4).get("error"));
      assertEquals("PROFILE",exchange(db,"open",Map.of("profile","unknown","focus",List.of())).get("error"));
      var view = new HashMap<String,Object>();
      drain(db,narrow,"snapshot",narrow.get("snapshot"),view);
      assertEquals(Set.of("o:2"),view.keySet());
      assertEquals("INVALID",page(db,root,"snapshot",narrow.get("snapshot")).get("error"));
      assertEquals("INVALID",page(db,root,"changes",root.get("snapshot")).get("error"));
      assertEquals("INVALID",page(db,root,"changes",UUID.randomUUID().toString()).get("error"));
      db.executeTransactionally("MATCH (o:Observation {id:3}) SET o.name='hidden change'");
      var empty = page(db,narrow,"changes",narrow.get("changesStart"));
      assertEquals(List.of(),empty.get("records"));
      assertEquals(1L,empty.get("watermark"));
      db.executeTransactionally("MATCH (:Activity {id:8})-[r:CREATED]->(:Observation {id:2}) DELETE r");
      var removal = page(db,narrow,"changes",empty.get("next"));
      apply(view,removal);
      assertTrue(view.isEmpty());
      var treeView = new HashMap<String,Object>();
      drain(db,tree,"snapshot",tree.get("snapshot"),treeView);
      db.executeTransactionally("MATCH (:Observation {id:1})-[r:HAS_CHILD]->(:Observation {id:2}) DELETE r");
      drain(db,tree,"changes",tree.get("changesStart"),treeView);
      assertEquals(Set.of("o:1"),treeView.keySet()); // remove child and both now-invisible parallel edges
      assertEquals("EXPIRED",page(db,narrow,"snapshot",narrow.get("snapshot")).get("error"));
    }
  }

  @Test void leaseOwnerPolicyExpiryGenerationAndReleaseAreEnforced() {
    try (var neo = start()) {
      var db = neo.defaultDatabaseService();
      seed(db);
      var grant = open(db,List.of(),0);
      var handle = Map.of("generation",grant.get("generation"),"lease",grant.get("lease"));
      user = "bob";
      assertEquals("FORBIDDEN",page(db,grant,"snapshot",grant.get("snapshot")).get("error"));
      assertEquals("FORBIDDEN",exchange(db,"release",handle).get("error"));
      user = "alice";
      assertEquals("GENERATION",exchange(db,"renew",Map.of("generation",UUID.randomUUID().toString(),
          "lease",grant.get("lease"))).get("error"));
      assertEquals(grant.get("snapshot"),exchange(db,"renew",handle).get("snapshot"));
      db.executeTransactionally("MATCH (c:Context {id:'a'}) SET c.rights='alice'");
      db.executeTransactionally("MATCH (c:Context {id:'a'}) SET c.rights='bob'");
      assertEquals("EXPIRED",page(db,grant,"changes",grant.get("changesStart")).get("error"));
      var fresh = open(db,List.of(),0);
      var newer = Map.of("generation",fresh.get("generation"),"lease",fresh.get("lease"));
      db.executeTransactionally("MATCH (l:KlabExportLease {lease:$id}) SET l.expires=0",
          Map.of("id",fresh.get("lease")));
      assertEquals("EXPIRED",exchange(db,"renew",newer).get("error"));
      assertEquals(true,exchange(db,"release",newer).get("released"));
      var last = open(db,List.of(),0);
      var active = Map.of("generation",last.get("generation"),"lease",last.get("lease"));
      assertEquals(true,exchange(db,"release",active).get("released"));
      assertEquals(true,exchange(db,"release",active).get("released"));
      long remaining = db.executeTransactionally("MATCH (r:KlabExportRow) RETURN count(r) AS n",
          Map.of(), res -> (long)res.next().get("n"));
      assertEquals(0,remaining);
    }
  }

  @Test void anEdgePropertyOnlyCommitAndItsReversalBothSurviveAStalledConsumer() {
    try (var neo = start()) {
      var db = neo.defaultDatabaseService();
      seed(db);
      var grant = open(db,List.of(),0);
      db.executeTransactionally("MATCH ()-[r:AFFECTS {weight:2}]->() SET r.weight=7");
      db.executeTransactionally("MATCH ()-[r:AFFECTS {weight:7}]->() SET r.weight=2");
      var history = page(db,grant,"changes",grant.get("changesStart"));
      var entries = apply(new HashMap<>(),history);
      assertEquals(2,entries.size());
      assertEquals(entries.getFirst().get("key"),entries.getLast().get("key"));
      assertTrue(entries.getFirst().toString().contains("weight=7"));
      assertTrue(entries.getLast().toString().contains("weight=2"));
      assertEquals(List.of(1L,2L),entries.stream().map(e -> e.get("sequence")).toList());
      db.executeTransactionally("MATCH ()-[r:AFFECTS {weight:2}]->() DELETE r");
      db.executeTransactionally("MATCH (a:Observation {id:1}),(b:Observation {id:2}) CREATE (a)-[:AFFECTS {weight:2}]->(b)");
      var replacement = apply(new HashMap<>(),page(db,grant,"changes",history.get("next")));
      assertEquals(entries.getFirst().get("key"),replacement.getFirst().get("key"));
      assertNull(replacement.getFirst().get("record"));
      assertNotEquals(replacement.getFirst().get("key"),replacement.getLast().get("key"));
    }
  }

  @Test void exhaustedOrTransferredGrantsCannotServeRetainedHeaders() {
    try (var neo = start()) {
      var db = neo.defaultDatabaseService();
      seed(db);
      var full = open(db,List.of(),0);
      db.executeTransactionally("MATCH (l:KlabExportLease {lease:$id}) SET l.changes=$maximum",
          Map.of("id",full.get("lease"),"maximum",SourceJournal.MAX_CHANGES));
      db.executeTransactionally("MATCH (n:Observation {id:2}) SET n.name='still committed'");
      assertEquals("EXPIRED",page(db,full,"changes",full.get("changesStart")).get("error"));
      var beforeTransfer = open(db,List.of(),0);
      db.executeTransactionally("MATCH (n:Observation {id:2}) SET n.ownerContextId='b'");
      assertEquals("EXPIRED",page(db,beforeTransfer,"snapshot",beforeTransfer.get("snapshot")).get("error"));
      var current = open(db,List.of(),0);
      var view = new HashMap<String,Object>();
      drain(db,current,"snapshot",current.get("snapshot"),view);
      assertFalse(view.containsKey("o:2"));
      db.executeTransactionally("MATCH (l:KlabExportLease) SET l.expires=0");
      SourceExportProcedures.reap(db);
      long remaining = db.executeTransactionally("MATCH (r:KlabExportRow) RETURN count(r) AS n",
          Map.of(), res -> (long)res.next().get("n"));
      assertEquals(0,remaining);
    }
  }

  @Test void managedProceduresServeTheSameManifestAndPageOverBolt() {
    try (var neo = Neo4jBuilders.newInProcessBuilder(store.resolve("bolt")).withDisabledServer()
        .withConfig(BoltConnector.enabled,true).withProcedure(SourceExportProcedures.class)
        .withConfig(GraphDatabaseSettings.procedure_unrestricted,List.of("klab.federation.*")).build();
        var driver = org.neo4j.driver.GraphDatabase.driver(neo.boltURI(),org.neo4j.driver.AuthTokens.none());
        var session = driver.session()) {
      seed(neo.defaultDatabaseService());
      var opened = session.executeWrite(tx -> {
        var policy = tx.run("CALL klab.federation.guard('a', true)").single().get("value").asMap();
        assertEquals("alice",policy.get("user"));
        return tx.run("CALL klab.federation.exchange('a','alice','open',$options)",Map.of("options",
            Map.of("until",policy.get("until"),"focus",List.of(),"profile","observation-headers-v1")))
            .single().get("value").asMap();
      });
      var page = session.executeWrite(tx -> {
        tx.run("CALL klab.federation.guard('a', false)").consume();
        return tx.run("CALL klab.federation.exchange('a','alice','snapshot',$options)",Map.of("options",
            Map.of("lease",opened.get("lease"),"generation",opened.get("generation"),"cursor",opened.get("snapshot"),"limit",2)))
            .single().get("value").asMap();
      });
      assertEquals(2,((List<?>) page.get("records")).size());
      assertEquals(true,page.get("more"));
    }
  }

  @Test void utf8PageBudgetPreservesTheFirstRecordOfTheFollowingPage() throws Exception {
    try (var neo = start()) {
      var db = neo.defaultDatabaseService();
      db.executeTransactionally("""
          CREATE (:Context {id:'a',user:'alice'}) WITH 1 AS ignored
          UNWIND range(1,40) AS id CREATE (:Observation {id:id,ownerContextId:'a',name:$name})
          """,Map.of("name","雨".repeat(7800)));
      var grant = open(db,List.of(),0);
      var view = new HashMap<String,Object>();
      int count = 0;
      var cursor = grant.get("snapshot");
      boolean more;
      do {
        var page = exchange(db,"snapshot",Map.of("generation",grant.get("generation"),"lease",grant.get("lease"),
            "cursor",cursor,"limit",128L));
        assertTrue(SourceSelection.JSON.writeValueAsBytes(page).length <= SourceJournal.PAGE_BYTES);
        count += apply(view,page).size();
        cursor = page.get("next");
        more = (boolean)page.get("more");
        if (count < 40) assertTrue(more);
      } while (more);
      assertEquals(40,count);
      assertEquals(40,view.size());
    }
  }

  /** Isolated writer for the crash-recovery fixture. Halt without closing Neo4j or its open transaction. */
  public static class CrashWriter {
    public static void main(String[] args) throws Exception {
      var fixture = new SourceExportRecoveryTest();
      fixture.store = Path.of(args[0]);
      var db = fixture.start().defaultDatabaseService();
      fixture.seed(db);
      var grant = fixture.open(db,List.of(),0);
      var first = fixture.page(db,grant,"snapshot",grant.get("snapshot"));
      SourceSelection.JSON.writeValue(fixture.store.resolve("consumer.json").toFile(),Map.of("grant",grant,"first",first));
      db.executeTransactionally("MATCH (o:Observation {id:2}) SET o.name='committed before crash'");
      var tx = db.beginTx();
      tx.execute("MATCH (o:Observation {id:2}) SET o.name='uncommitted at crash'").close();
      Runtime.getRuntime().halt(29);
    }
  }

  @Test @SuppressWarnings("unchecked") void recoversTheOutboxAfterAbruptProcessTermination() throws Exception {
    var launcher = store.resolve("java.args");
    // Surefire's manifest-only classpath also works on Windows without a long command line.
    String cp = System.getProperty("java.class.path").replace('\\','/');
    Files.writeString(launcher,"-classpath\n\"" + cp + "\"\n" + CrashWriter.class.getName());
    var log = store.resolve("writer.log");
    var writer = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
        "@" + launcher,store.toString()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    try {
      assertTrue(writer.waitFor(50,TimeUnit.SECONDS),"Crash fixture timed out");
      assertEquals(29,writer.exitValue(),() -> {
        try { return Files.readString(log); } catch (Exception e) { return e.toString(); }
      });
    } finally { if (writer.isAlive()) writer.destroyForcibly().waitFor(); }
    var disk = SourceSelection.JSON.readValue(store.resolve("consumer.json").toFile(),Map.class);
    var grant = (Map<String,Object>)disk.get("grant");
    var first = (Map<String,Object>)disk.get("first");
    try (var neo = start()) {
      var db = neo.defaultDatabaseService();
      var view = new HashMap<String,Object>();
      apply(view,first);
      drain(db,grant,"snapshot",first.get("next"),view);
      assertTrue(view.toString().contains("old"));
      var logPage = page(db,grant,"changes",grant.get("changesStart"));
      assertEquals(1,apply(view,logPage).size());
      assertTrue(view.toString().contains("committed before crash"));
      assertFalse(view.toString().contains("uncommitted at crash"));
      assertEquals(1L,logPage.get("watermark"));
    }
  }
}
