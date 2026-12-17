package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class RuntimeStatisticsTest {
  @TempDir Path home;
  private static final String BASE = "https://example.test/runtime";
  private EmbeddedBindingGraph graph;
  private Map<String,String> env;

  @BeforeAll static void start() {
    org.integratedmodelling.klab.configuration.ServiceConfiguration.injectInstantiators();
    ClassificationPersistenceTest.start();
  }

  @AfterAll static void stop() { ClassificationPersistenceTest.stop(); }

  private RuntimeStatistics open() throws Exception {
    return new RuntimeStatistics(graph.driver,"runtime",BASE,home,env);
  }

  private static long count(String state) {
    return (long) ClassificationPersistenceTest.rows(
        "MATCH (r:UsageReceipt {state:$state}) RETURN count(r) AS n", Map.of("state",state))
        .getFirst().get("n");
  }

  @Test void journalRecoversForcedFilesAndIsolatesTornWritesWithoutGraphAccess() throws Exception {
    var journal = new IncidentJournal(home, "build");
    journal.record(new Twin(BASE+"/dt/a",null,null,null,null),"commit","FAILED",
        new IllegalStateException("SECRET"),null);
    var event = journal.read("pending").getFirst();
    Files.move(home.resolve("pending/"+event.id()+".json"),home.resolve(event.id()+".tmp"));
    var torn = UUID.randomUUID().toString();
    Files.writeString(home.resolve(torn+".tmp"),"{");
    var recovered = new IncidentJournal(home,"build");
    assertEquals(List.of(event),recovered.read("pending"));
    assertTrue(Files.exists(home.resolve("quarantine/"+torn+".json")));
  }

  @BeforeEach void clearFixture() {
    ClassificationPersistenceTest.rows("MATCH (n) DETACH DELETE n", Map.of());
  }

  @Test void freezesCallerGroupsAndRestoresInitiatorForAutomaticWork() throws Exception {
    env = Map.of("KLAB_STATS_URL","http://127.0.0.1:1",
        "KLAB_STATS_TOKEN","private-token","KLAB_STATS_ISSUER","hub");
    ClassificationPersistenceTest.rows("CREATE (:Context {id:'child'})", Map.of());
    graph = new EmbeddedBindingGraph(
        ClassificationPersistenceTest.database.defaultDatabaseService(),"child","runtime");
    RuntimeAssetSequence.initialize(graph.driver);
    var scope = mock(org.integratedmodelling.klab.services.scopes.ServiceContextScope.class);
    var user = mock(UserIdentity.class);
    when(scope.getUser()).thenReturn(user);
    when(user.getUsername()).thenReturn("analyst");
    when(scope.authenticatedIssuer()).thenReturn("institution");
    var a = mock(org.integratedmodelling.klab.api.identities.Group.class);
    var b = mock(org.integratedmodelling.klab.api.identities.Group.class);
    when(a.getId()).thenReturn("A");
    when(b.getId()).thenReturn("B");
    when(scope.authenticatedGroups()).thenReturn(List.of(b,a,b));
    try (var collector = open()) {
      graph.statistics = collector;
      graph.bindStatistics(null);
      var root = graph.newUsage(scope);
      when(scope.authenticatedGroups()).thenReturn(List.of());
      when(user.getUsername()).thenReturn("owner");
      assertEquals(List.of("A","B"),root.authority().groups());
      assertNotEquals(graph.newUsage(scope).authority().account(),root.authority().account());
      var activation = Activity.of(Activity.Type.INITIALIZATION);
      try (var tx = graph.createTransaction(scope)) {
        var nativeTx = (KnowledgeGraphNeo4j.TransactionImpl)tx;
        nativeTx.usageRoot(1,activation);
        nativeTx.bindUsage(root);
        tx.store(activation);
      }
      var automatic = graph.newUsage(scope);
      automatic.continuation(activation.getId());
      try (var tx = graph.createTransaction(scope)) {
        var nativeTx = (KnowledgeGraphNeo4j.TransactionImpl)tx;
        nativeTx.usageRoot(2,Activity.of(Activity.Type.SIMULATION));
        nativeTx.bindUsage(automatic);
      }
      var events = collector.outbox.claim("pending",System.currentTimeMillis()).events();
      assertEquals(2,events.size());
      for (var event : events) {
        assertEquals(root.authority().account(),event.subject());
        assertEquals(List.of("A","B"),event.measurement().authority().groups());
        assertEquals(event.id().equals("2"),event.measurement().authority().automatic());
      }
      verify(user,never()).getId();
    }
  }

  @Test void twelveRootsHaveNoExtraWorkWhenDisabledAndOneAppendEachWhenEnabled() throws Exception {
    env = Map.of("KLAB_STATS_URL","http://127.0.0.1:1",
        "KLAB_STATS_TOKEN","private-token","KLAB_STATS_ISSUER","hub");
    ClassificationPersistenceTest.rows("CREATE (:Context {id:'child'})", Map.of());
    graph = new EmbeddedBindingGraph(
        ClassificationPersistenceTest.database.defaultDatabaseService(),"child","runtime");
    var scope = mock(ContextScope.class);
    var user = mock(UserIdentity.class);
    when(scope.getUser()).thenReturn(user);
    when(user.isAnonymous()).thenReturn(true);
    try (var collector = open()) {
      for (boolean enabled : List.of(false,true)) {
        graph.statistics = enabled ? collector : null;
        graph.bindStatistics(null);
        for (long id = 1; id <= 12; id++) {
          try (var tx = graph.createTransaction(scope)) {
            ((KnowledgeGraphNeo4j.TransactionImpl)tx).usageRoot(id, Activity.of(Activity.Type.SIMULATION));
          }
        }
        assertEquals(enabled ? 12 : 0, count("pending"));
      }
      var batch = collector.outbox.claim("pending",System.currentTimeMillis());
      assertEquals(12,batch.events().size());
      assertTrue(batch.events().stream().allMatch(event -> event.subject().startsWith("anonymous:")
          && event.operation().equals("SIMULATION") && event.twin().project() == null));
      var payload = UsageOutbox.JSON.writeValueAsBytes(new Batch(VERSION,collector.outbox.producer,batch.events()));
      var compressed = new java.io.ByteArrayOutputStream();
      try (var gzip = new java.util.zip.GZIPOutputStream(compressed)) { gzip.write(payload); }
      System.out.printf("USAGE_OUTBOX roots=12 bytes=%d gzip=%d%n",payload.length,compressed.size());
      collector.outbox.finish(batch, Collections.nCopies(12, Status.CONFLICT), System.currentTimeMillis());
      assertEquals(12,count("quarantine"));
      verify(user,never()).getId();
    }
  }

  @Test void transactionRestartDeliveryAndRestore() throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
    var requests = new AtomicInteger();
    var seen = new java.util.concurrent.ConcurrentHashMap<Item, Event>();
    var loseAck = new java.util.concurrent.atomic.AtomicBoolean(true);
    server.createContext("/", exchange -> {
      try (exchange; var body = new GZIPInputStream(exchange.getRequestBody())) {
        requests.incrementAndGet();
        if (!"Bearer private-token".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
          exchange.sendResponseHeaders(401,-1);
          return;
        }
        var acks = new ArrayList<Ack>();
        Producer source;
        if (exchange.getRequestURI().getPath().equals(BATCHES)) {
          var batch = UsageOutbox.JSON.readValue(body, Batch.class);
          source = batch.source();
          for (var event : batch.events()) {
            var item = event.item(source);
            var prior = seen.putIfAbsent(item,event);
            acks.add(new Ack(item,prior == null ? Status.ACCEPTED : Status.DUPLICATE));
          }
          if (loseAck.getAndSet(false)) {
            exchange.sendResponseHeaders(503,-1);
            return;
          }
        } else {
          var manifest = UsageOutbox.JSON.readValue(body, Manifest.class);
          source = manifest.source();
          for (var item : manifest.items())
            acks.add(new Ack(item,seen.containsKey(item) ? Status.DUPLICATE : Status.MISSING));
        }
        var bytes = UsageOutbox.JSON.writeValueAsBytes(new Reply(VERSION,source,acks));
        exchange.sendResponseHeaders(200,bytes.length);
        exchange.getResponseBody().write(bytes);
      }
    });
    server.start();
    try {
      env = Map.of("KLAB_STATS_URL","http://127.0.0.1:"+server.getAddress().getPort(),
          "KLAB_STATS_TOKEN","private-token","KLAB_STATS_ISSUER","hub","KLAB_STATS_BUILD","test");
      ClassificationPersistenceTest.rows("CREATE (:Context {id:'child'})", Map.of());
      graph = new EmbeddedBindingGraph(
          ClassificationPersistenceTest.database.defaultDatabaseService(),"child","runtime");
      var scope = mock(ContextScope.class);
      var user = mock(UserIdentity.class);
      when(scope.getUser()).thenReturn(user);
      when(user.getUsername()).thenReturn("tester");
      var source = new TwinDeployment.Source("im.water","revision","resources",null,"1",null,
          false,null,null,"template","base");
      Producer original;
      try (var first = open()) {
        original = first.outbox.producer;
        graph.statistics = first;
        graph.bindStatistics(source);
        // No domain work, so opening a native read transaction must never create a receipt.
        try (var ignored = graph.createTransaction(scope)) {}
        try (var tx = graph.createTransaction(scope)) {
          var root = (KnowledgeGraphNeo4j.TransactionImpl)tx;
          root.usageRoot(1, Activity.of(Activity.Type.SUBMISSION));
          tx.fail(new IllegalStateException("rollback"));
        }
        assertEquals(0,count("pending"));
        try (var tx = graph.createTransaction(scope)) {
          ((KnowledgeGraphNeo4j.TransactionImpl)tx).usageRoot(2, Activity.of(Activity.Type.SUBMISSION));
        }
        assertEquals(1,count("pending"));
        graph.recordIncident("commit","GRAPH_WRITE_FAILED",
            new IllegalStateException("SECRET",new IllegalArgumentException("SECRET")),0);
        graph.recordIncident("postCommit","ACTIVATION_FAILED",new RuntimeException("SECRET"),2);
        graph.recordIncident("commit","FAILED",new java.util.concurrent.CancellationException(),0);
        assertEquals(2, first.incidents.read("pending").size());
        assertEquals(0,requests.get());
        // Kill the first sender after a claim. The lease must expire, even after context disposal.
        var lease = first.outbox.claim("pending",1);
        assertEquals(1,lease.events().size());
        assertTrue(first.outbox.claim("pending",2).events().isEmpty());
        ClassificationPersistenceTest.rows("MATCH (c:Context {id:'child'}) DETACH DELETE c",Map.of());
      }
      try (var second = open()) {
        assertEquals(original,second.outbox.producer);
        assertThrows(java.io.IOException.class, () -> second.sendReceipts("pending"));
        assertEquals(1, count("pending"));
        assertEquals(1,seen.size());
        ClassificationPersistenceTest.rows("MATCH (r:UsageReceipt) SET r.due=0",Map.of());
        second.sendReceipts("pending");
        assertEquals(1,count("retained"));
        second.sendIncidents();
        assertEquals(3,seen.size());
        for (var event : seen.values()) {
          assertEquals(BASE+"/dt/child",event.twin().url());
          assertEquals(BASE+"/dt/base",event.twin().parentUrl());
          assertEquals("im.water",event.twin().project());
          assertEquals("revision",event.twin().revision());
          assertEquals("template",event.twin().template());
          assertFalse(event.toString().contains("SECRET"));
          assertFalse(event.toString().contains("tester"));
        }
        assertEquals(1,seen.values().stream().filter(e -> e.fault()!=null
            && "2".equals(e.fault().commit())).count());
        seen.clear();
        ClassificationPersistenceTest.rows("MATCH (r:UsageReceipt) SET r.due=0",Map.of());
        second.sendReceipts("retained");
        assertEquals(1,count("pending"));
        second.sendReceipts("pending");
        assertEquals(1,seen.size());
        try (var files = Files.walk(home)) {
          for (var path : files.filter(Files::isRegularFile).toList())
            assertFalse(Files.readString(path).contains("SECRET"));
        }
      }
    } finally {
      server.stop(0);
    }
  }
}
