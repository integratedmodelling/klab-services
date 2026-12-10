package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.integratedmodelling.common.services.federation.CdsClient;
import org.integratedmodelling.common.services.federation.FederationHttp;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.runtime.storage.StorageManagerImpl;
import org.integratedmodelling.klab.services.runtime.RuntimeService;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.integratedmodelling.klab.support.graphdb.neo4j.SourceExportProcedures;
import org.neo4j.configuration.GraphDatabaseSettings;
import org.neo4j.configuration.connectors.BoltConnector;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.harness.Neo4jBuilders;

/** Combined sink and quorum fixture. Both writers use independent Bolt connections to the authoritative database. */
public final class SharedStoreHandoff {
  private SharedStoreHandoff() {}
  public static void verify(Path temp,CdsClient first,CdsClient second) throws Exception {
    String original = System.setProperty("klab.storage.shared.uri",temp.resolve("revisions").toUri().toString());
    try (var db = Neo4jBuilders.newInProcessBuilder(temp.resolve("graph")).withDisabledServer()
        .withConfig(BoltConnector.enabled,true)
        .withConfig(GraphDatabaseSettings.procedure_unrestricted,List.of("klab.federation.*"))
        .withProcedure(SourceExportProcedures.class).build();
         var originalHost = GraphDatabase.driver(db.boltURI(),AuthTokens.none());
         var replacement = GraphDatabase.driver(db.boltURI(),AuthTokens.none());
         var workers = Executors.newSingleThreadExecutor()) {
      db.defaultDatabaseService().executeTransactionally("""
          UNWIND ['A','B'] AS id CREATE (:Context {id:id,user:'alice',rights:'alice'}),
            (:Observation {ownerContextId:id,id:7,name:id,observable:'water:Area',semantictype:'SUBJECT'})
          """);
      RuntimeAssetSequence.initialize(originalHost);
      var one = new FixedHostCompositions(originalHost,2);
      var two = new FixedHostCompositions(replacement,2);
      var identity = mock(UserIdentity.class);
      when(identity.getUsername()).thenReturn("alice");
      when(identity.getGroups()).thenReturn(Set.of());
      var caller = mock(ServiceUserScope.class);
      when(caller.getUser()).thenReturn(identity);
      when(caller.authenticatedIssuer()).thenReturn("hub");
      String principal = Neo4jSourceExport.principal(caller);
      var releases = new AtomicInteger();
      FixedHostCompositions.Sources sources = (context,grant) -> request -> {
        if (request.operation()==SourceExport.Operation.RELEASE) releases.incrementAndGet();
        return Neo4jSourceExport.exchange(originalHost,request,caller);
      };
      var request = new TwinComposition(2,UUID.randomUUID(),new TwinComposition.Source("a","A",List.of(),null),
          new TwinComposition.Source("source-b","B",List.of(),null));
      String c = one.compose(principal,"session",request,sources).contextId();
      var old = one.outcome(principal,request.requestId());
      var idQuery = "MATCH (o:KlabProjectedObservation {context:$context}) RETURN o.id AS id ORDER BY id";
      var parameters = java.util.Map.<String,Object>of("context",c);
      var originalIds = originalHost.executableQuery(idQuery).withParameters(parameters).execute().records().stream()
          .map(row -> row.get("id").asLong()).toList();
      assertEquals(2,originalIds.size());
      assertThrows(SourceExport.Failure.class,() -> two.onHost("b").delete(principal,request.requestId(),sources));
      assertEquals(0,releases.get());
      var host = mock(RuntimeService.class);
      String witness = StorageManagerImpl.placementWitness(host,c,null);
      var prepared = one.placement().begin(principal,request.requestId(),"a",c,witness);
      assertThrows(TwinComposition.Conflict.class,() -> one.delete(principal,request.requestId(),sources));
      var firstWriter = first.enrollWriter(prepared.twin(),prepared.witness());
      one.placement().activate(firstWriter);
      var stale = one.asWriter(first.writer(prepared.twin().twin()));
      var fetched = new CountDownLatch(1);
      var resume = new CountDownLatch(1);
      db.defaultDatabaseService().executeTransactionally("MATCH (o:Observation {ownerContextId:'B'}) SET o.name='changed'");
      var delayed = workers.submit(() -> stale.refresh(principal,request.requestId(),(context,grant) -> read -> {
        var page = sources.open(context,grant).apply(read);
        if (page.page()!=null && !page.page().records().isEmpty()) {
          fetched.countDown();
          try { if (!resume.await(45,TimeUnit.SECONDS)) throw new IllegalStateException("Writer stayed paused"); }
          catch (InterruptedException stopped) { throw new IllegalStateException(stopped); }
        }
        return page;
      }));
      try {
        assertTrue(fetched.await(20,TimeUnit.SECONDS));
        var move = second.prepare(UUID.randomUUID(),prepared.twin().twin(),1);
        assertEquals(503,assertThrows(FederationHttp.Failure.class,() -> first.writer(prepared.twin().twin())).status);
        String shared = System.setProperty("klab.storage.shared.uri",temp.resolve("different-store").toUri().toString());
        try { assertThrows(RuntimeException.class,() -> StorageManagerImpl.placementWitness(host,c,move.successor().storageWitness())); }
        finally { System.setProperty("klab.storage.shared.uri",shared); }
        StorageManagerImpl.placementWitness(host,c,move.successor().storageWitness());
        two.placement().install(move);
        // A crash between the graph CAS and the quorum acknowledgement can repeat both halves.
        assertEquals(move,second.prepare(move.request(),prepared.twin().twin(),1));
        two.placement().install(move);
        assertEquals(move.successor(),second.confirm(move));
        assertEquals(move.successor(),second.confirm(move));
        assertThrows(TwinComposition.Conflict.class,() -> stale.delete(principal,request.requestId(),sources));
        assertEquals(0,releases.get());
      } finally { resume.countDown(); }
      assertInstanceOf(TwinComposition.Conflict.class,assertThrows(ExecutionException.class,() -> delayed.get(10,TimeUnit.SECONDS)).getCause());
      assertEquals(old,two.outcome(principal,request.requestId()));
      var current = two.asWriter(second.writer(prepared.twin().twin()));
      var updated = current.refresh(principal,request.requestId(),sources);
      assertEquals(c,updated.contextId()); assertEquals(old.projectionRevision()+1,updated.projectionRevision());
      assertEquals(originalIds,replacement.executableQuery(idQuery).withParameters(parameters).execute().records().stream()
          .map(row -> row.get("id").asLong()).toList());
      assertEquals("b",first.placement(prepared.twin().twin()).host());
      assertEquals(2,first.placement(prepared.twin().twin()).epoch());
      current.delete(principal,request.requestId(),sources);
      assertEquals(2,releases.get());
      second.retire(current.writer());
      second.retire(current.writer());
      assertEquals(410,assertThrows(FederationHttp.Failure.class,() -> first.placement(prepared.twin().twin())).status);
      assertEquals(410,assertThrows(FederationHttp.Failure.class,() -> second.writer(prepared.twin().twin())).status);
    } finally {
      if (original==null) System.clearProperty("klab.storage.shared.uri"); else System.setProperty("klab.storage.shared.uri",original);
    }
  }
}
