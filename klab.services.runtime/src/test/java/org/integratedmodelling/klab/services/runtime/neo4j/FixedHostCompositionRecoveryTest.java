package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.net.URI;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.integratedmodelling.common.services.client.runtime.KnowledgeGraphQuery;
import org.integratedmodelling.common.services.client.RuntimeClient;
import org.integratedmodelling.common.services.client.BaseServiceClient;
import org.integratedmodelling.common.services.federation.DelegatedSources;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.digitaltwin.*;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.*;
import org.integratedmodelling.klab.api.services.runtime.objects.*;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBeginResult;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness;
import org.integratedmodelling.klab.services.runtime.RuntimeService;
import org.integratedmodelling.klab.services.scopes.*;
import org.integratedmodelling.klab.support.graphdb.neo4j.SourceExportProcedures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.neo4j.configuration.GraphDatabaseSettings;
import org.neo4j.configuration.connectors.BoltConnector;
import org.neo4j.graphdb.GraphDatabaseService;
import org.neo4j.harness.*;

class FixedHostCompositionRecoveryTest {
  @TempDir Path temp;
  final String context = "shared.same";
  final TwinComposition.Source left = new TwinComposition.Source("A",context,List.of(),null);
  final TwinComposition.Source right = new TwinComposition.Source("B",context,List.of(),null);
  final TwinComposition request = new TwinComposition(2,UUID.randomUUID(),left,right);
  final AtomicInteger opens = new AtomicInteger(), pages = new AtomicInteger(), bytes = new AtomicInteger();
  final AtomicInteger checks = new AtomicInteger();

  Neo4j start(Path store) {
    return Neo4jBuilders.newInProcessBuilder(store.resolve("harness")).withDisabledServer()
        .withConfig(BoltConnector.enabled,false).withConfig(GraphDatabaseSettings.data_directory,store.toAbsolutePath())
        .withConfig(GraphDatabaseSettings.procedure_unrestricted,List.of("klab.federation.*"))
        .withProcedure(SourceExportProcedures.class).build();
  }
  void seed(GraphDatabaseService db, String host) {
    db.executeTransactionally("""
        CREATE (:Context {id:$context,user:'provider',rights:'alice'}),
        (a:Observation {id:1,ownerContextId:$context,name:$a,observable:'water:Area',semantictype:'SUBJECT',type:'OBJECT'}),
        (b:Observation {id:2,ownerContextId:$context,name:$b,observable:'water:Depth',semantictype:'QUALITY',type:'NUMBER'}),
        (a)-[:HAS_MEMBER {rank:1}]->(b)
        """,Map.of("context",context,"a",host+"1","b",host+"2"));
  }
  private static List<Map<String,Object>> rows(GraphDatabaseService db, String query) {
    return db.executeTransactionally(query,Map.of(),r -> r.stream().toList());
  }
  private static class InterruptedImport extends RuntimeException {}
  interface Hook { void before(SourceExport.Request request); }
  record Host(RuntimeService runtime,EmbeddedBindingGraph graph,ScopeManager scopes) {}

  /** Reconstruct the native store, graph driver, Runtime and scope registry from the same directory. */
  private final class RestartableHost implements AutoCloseable {
    final Path store;
    Neo4j database;
    Host current;
    RestartableHost(Path store) throws Exception { this.store=store; reopen(); }
    Host reopen() throws Exception {
      if (database!=null) database.close();
      database=start(store);
      current=host(database,"A",request -> {});
      return current;
    }
    GraphDatabaseService defaultDatabaseService() { return database.defaultDatabaseService(); }
    @Override public void close() { database.close(); }
  }

  Host host(Neo4j db,String id,Hook hook) throws Exception {
    var graph = new EmbeddedBindingGraph(db.defaultDatabaseService(),context,id);
    RuntimeAssetSequence.initialize(graph.driver);
    var field = KnowledgeGraphNeo4j.class.getDeclaredField("compositions");
    field.setAccessible(true);
    field.set(graph,new FixedHostCompositions(graph.driver,2));
    var runtime = mock(RuntimeService.class);
    var persisted = RuntimeService.class.getDeclaredField("knowledgeGraph");
    persisted.setAccessible(true);
    persisted.set(runtime,graph);
    when(runtime.serviceId()).thenReturn(id);
    when(runtime.getUrl()).thenReturn(URI.create("http://localhost/"+id).toURL());
    var scopes = mock(ScopeManager.class);
    var registered = new ConcurrentHashMap<String,ServiceContextScope>();
    when(runtime.getScopeManager()).thenReturn(scopes);
    doAnswer(call -> { ServiceContextScope c = call.getArgument(0); registered.put(c.getId(),c); return null; })
        .when(scopes).registerScope(any(ServiceContextScope.class));
    doAnswer(call -> registered.get(call.getArgument(0))).when(scopes).getScope(anyString(),eq(ServiceContextScope.class));
    doAnswer(call -> registered.remove(call.getArgument(0)) != null).when(scopes).releaseScope(anyString());
    doAnswer(call -> {
      SourceExport.Request req = call.getArgument(0);
      hook.before(req);
      SourceExport.Reply reply = (SourceExport.Reply) call.callRealMethod();
      if (req.operation() == SourceExport.Operation.OPEN) opens.incrementAndGet();
      if (req.operation() == SourceExport.Operation.CHECK) checks.incrementAndGet();
      if (reply.page() != null) {
        pages.incrementAndGet();
        bytes.addAndGet(Utils.Json.asString(reply).getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
      }
      return reply;
    }).when(runtime).exportSource(any(),any());
    doCallRealMethod().when(runtime).composeContexts(any(),any());
    doCallRealMethod().when(runtime).connectContext(any(),any());
    doCallRealMethod().when(runtime).compositionOutcome(any(),any());
    doCallRealMethod().when(runtime).refreshComposition(any(),any());
    doCallRealMethod().when(runtime).deleteComposition(any(),any());
    doCallRealMethod().when(runtime).getConfiguration(anyString(),any());
    doCallRealMethod().when(runtime).queryKnowledgeGraph(any(),any());
    doCallRealMethod().when(runtime).getMembers(any(),any());
    doCallRealMethod().when(runtime).register(any(),any());
    doCallRealMethod().when(runtime).readSourceValues(any(),any());
    doCallRealMethod().when(runtime).setSourcePolicy(anyString(),any(),any(),any());
    doCallRealMethod().when(runtime).readDelegatedValues(any(),any());
    doCallRealMethod().when(runtime).readDelegatedValues(any(),nullable(Long.class),any());
    doCallRealMethod().when(runtime).bindCompositionDelegation(any(),any(),any());
    doCallRealMethod().when(runtime).bindCompositionDependencies(any(),any(),any());
    doCallRealMethod().when(runtime).readCompositionValues(any(),any(),any());
    doCallRealMethod().when(runtime).readCompositionEvidence(any(),any(),any());
    doCallRealMethod().when(runtime).readCompositionHistoricalValues(any(),any(),any());
    doCallRealMethod().when(runtime).readCompositionHistoricalEvidence(any(),any(),any());
    doCallRealMethod().when(runtime).verifyCompositionInputs(any(),any(),any());
    doCallRealMethod().when(runtime).calculateCompositionWindow(any(),any(),any());
    doCallRealMethod().when(runtime).publishCompositionResult(any(),any(),any());
    doCallRealMethod().when(runtime).readCompositionResult(any(),any(),any());
    doCallRealMethod().when(runtime).submit(any(),any());
    return new Host(runtime,graph,scopes);
  }
  ServiceUserScope caller(Host a,org.integratedmodelling.klab.api.services.RuntimeService b,String issuer) {
    return caller(a,b,issuer,"alice");
  }
  ServiceUserScope caller(Host a,org.integratedmodelling.klab.api.services.RuntimeService b,String issuer,String username) {
    var identity = mock(UserIdentity.class);
    when(identity.getUsername()).thenReturn(username);
    when(identity.getId()).thenReturn(username);
    when(identity.getGroups()).thenReturn(Set.of());
    when(identity.getData()).thenReturn(Parameters.create());
    var caller = spy(new ServiceUserScope(identity,a.runtime(),issuer));
    caller.addService(b);
    var destination = new ServiceSessionScope(caller);
    destination.setId(username);
    destination.setHostServiceId("A");
    destination.getData().put(ScopeManager.PERSISTED_SESSION_OWNER,username);
    doReturn(destination).when(caller).getUserSession(a.runtime());
    doReturn(destination).when(a.scopes()).getOrCreateSessionScope(username,null,caller,"A");
    return caller;
  }

  /** Real HTTP peer and RuntimeClient. The fixture authenticates one test credential on B. */
  private class SourcePeer implements AutoCloseable {
    final RuntimeClient client = mock(RuntimeClient.class);
    final com.sun.net.httpserver.HttpServer server;
    final Utils.Http.Client transport;
    SourcePeer(Host host) throws Exception {
      var identity = mock(UserIdentity.class);
      when(identity.getUsername()).thenReturn("alice");
      when(identity.getId()).thenReturn("alice");
      when(identity.getData()).thenReturn(Parameters.create());
      var requester = new ServiceUserScope(identity,host.runtime(),"issuer");
      server = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
      server.createContext(ServicesAPI.RUNTIME.SOURCE_EXPORT,exchange -> {
        try (exchange) {
          if (!"alice".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            exchange.sendResponseHeaders(403,-1); return;
          }
          var req = Utils.Json.parseObject(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8),SourceExport.Request.class);
          try {
            var reply = host.runtime().exportSource(req,requester);
            byte[] body = Utils.Json.asString(reply).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,body.length);
            exchange.getResponseBody().write(body);
          } catch (SourceExport.Failure failure) {
            exchange.sendResponseHeaders(failure.reason == SourceExport.Reason.EXPIRED ? 410 : 403,-1);
          } catch (InterruptedImport unavailable) {
            exchange.sendResponseHeaders(503,-1);
          }
        }
      });
      server.start();
      var url = URI.create("http://127.0.0.1:"+server.getAddress().getPort()).toURL();
      transport = Utils.Http.getClient(url.toString(),null);
      var field = BaseServiceClient.class.getDeclaredField("client");
      field.setAccessible(true);
      field.set(client,transport);
      String sourceId = host.runtime().serviceId();
      when(client.serviceId()).thenReturn(sourceId);
      when(client.getUrl()).thenReturn(url);
      var status = mock(org.integratedmodelling.klab.api.services.KlabService.ServiceStatus.class);
      when(status.isOperational()).thenReturn(true);
      when(client.status()).thenReturn(status);
      doCallRealMethod().when(client).exportSource(any(),any());
    }
    @Override public void close() throws Exception { server.stop(0); transport.close(); }
  }
  private static List<Map<String,Object>> projection(GraphDatabaseService db) {
    return rows(db,"""
        MATCH (n:KlabProjectedObservation) RETURN n.origin AS origin,n.key AS key,n.id AS id,
            n.name AS name,n.urn AS urn,n.storageRevision AS revision ORDER BY id
        """);
  }

  /** Copy only a closed test database, so both executions start at exactly the same durable intent. */
  void fork(Path source,Path copy) throws Exception {
    try (var files = Files.walk(source)) {
      for (Path from : files.toList()) {
        Path to = copy.resolve(source.relativize(from));
        if (Files.isDirectory(from)) Files.createDirectories(to); else Files.copy(from,to);
      }
    }
  }

  @Test void ownerReadsOnlyTheSelectedImmutableRevisionAcrossAChunkBoundary() throws Exception {
    var objects = Files.createDirectories(temp.resolve("silo"));
    String previous = System.setProperty("klab.storage.shared.uri",objects.resolve("objects").toUri().toString());
    try (var source = start(temp.resolve("source"));
         var data = new org.integratedmodelling.klab.runtime.storage.SharedStorageFixture(objects,context,"water:Depth",8193)) {
      var a = host(source,"A",r -> {});
      var caller = caller(a,a.runtime(),"issuer");
      String principal = Neo4jSourceExport.principal(caller);
      var db = source.defaultDatabaseService();
      db.executeTransactionally("""
          CREATE (:Context {id:$id,user:'alice',rights:'guest',ownerAccount:$owner}),
            (rain:Observation {ownerContextId:$id,id:7,name:'rain'}),(:Observation {ownerContextId:$id,id:8,name:'other'}),
            (:Observation {ownerContextId:$id,id:9,urn:'sites:private',observable:'water:Catchment'})-[:HAS_CHILD]->(rain),
            (:Observation {ownerContextId:$id,id:11,urn:'stations:private',observable:'water:Gauge'})
          """,Map.of("id",context,"owner",principal));
      String revision = data.seal(data.stage(1),"first",null);
      publish(a.graph(),data.shard);
      var selection = new TwinComposition.Source("A",context,List.of(7L),null);
      var grant = a.runtime().exportSource(SourceExport.Request.open(selection),caller);
      var range = new SourceValues.Request(1,left,grant.twin(),grant.generation(),grant.grant().lease(),7,revision,0,4095,3);
      var window = a.runtime().readSourceValues(range,caller).verify(range);
      var values = java.nio.ByteBuffer.wrap(window.data());
      assertEquals(4096f,values.getFloat()); assertEquals(4097f,values.getFloat()); assertEquals(4098f,values.getFloat());
      assertEquals("S1(8193)",window.partitionGeometry());
      assertEquals(12,window.data().length);
      var hidden = new SourceValues.Request(1,left,grant.twin(),grant.generation(),grant.grant().lease(),8,revision,0,0,1);
      assertEquals(SourceExport.Reason.FORBIDDEN,assertThrows(SourceExport.Failure.class,() -> a.runtime().readSourceValues(hidden,caller)).reason);
      var alias = caller(a,a.runtime(),"another-issuer");
      assertEquals(SourceExport.Reason.FORBIDDEN,assertThrows(SourceExport.Failure.class,() -> a.runtime().readSourceValues(range,alias)).reason);
      String newer;
      try (var updated = new org.integratedmodelling.klab.runtime.storage.SharedStorageFixture(objects,context,"water:Depth",8193)) {
        newer = updated.seal(updated.stage(2),"next",revision);
        publishWithProducer(a.graph(),updated.shard,44,"water:Depth","mm",8193);
      }
      assertThrows(TwinComposition.Conflict.class,() -> a.runtime().readSourceValues(range,caller));
      assertEquals(4096f,java.nio.ByteBuffer.wrap(window.data()).getFloat());
      var next = new SourceValues.Request(1,left,grant.twin(),grant.generation(),grant.grant().lease(),7,newer,0,4095,3);
      assertEquals(4097f,java.nio.ByteBuffer.wrap(a.runtime().readSourceValues(next,caller).data()).getFloat());
      var outside = new SourceValues.Request(1,left,grant.twin(),grant.generation(),grant.grant().lease(),7,newer,0,8192,2);
      assertThrows(IllegalArgumentException.class,() -> a.runtime().readSourceValues(outside,caller));
      var selected = new TwinDelegation.Selection(selection,grant.twin(),grant.generation(),
          Set.of(TwinDelegation.Permission.HEADERS,TwinDelegation.Permission.VALUES,TwinDelegation.Permission.PROVENANCE));
      var consent = new TwinDelegation.Policy(UUID.randomUUID(),"issuer","guest","coordinator","user.composed",
          System.currentTimeMillis()+60_000,selected);
      java.util.function.Function<TwinDelegation.Permission,TwinDelegation.Decision> permit = permission ->
          new TwinDelegation.Decision(consent.grant(),"issuer","guest","coordinator","user.composed",
              consent.expires(),selected,permission,List.of());
      assertThrows(SourceExport.Failure.class,() -> a.graph().delegatedExport(SourceExport.Request.open(selection),permit.apply(TwinDelegation.Permission.HEADERS)));
      a.runtime().setSourcePolicy(context,consent.grant(),consent,caller);
      assertThrows(SourceExport.Failure.class,() -> a.graph().delegatedExport(SourceExport.Request.open(left),permit.apply(TwinDelegation.Permission.HEADERS)));
      var delegated = a.graph().delegatedExport(SourceExport.Request.open(selection),permit.apply(TwinDelegation.Permission.HEADERS));
      var cells = new SourceValues.Request(1,left,grant.twin(),grant.generation(),delegated.grant().lease(),7,newer,0,4095,3);
      a.runtime().setSourcePolicy(context,consent.grant(),consent,caller);
      assertEquals(4097f,java.nio.ByteBuffer.wrap(a.runtime().readDelegatedValues(cells,() -> permit.apply(TwinDelegation.Permission.VALUES)).data()).getFloat());
      assertThrows(SourceExport.Failure.class,() -> a.graph().productionEvidence(cells.publication(),permit.apply(TwinDelegation.Permission.VALUES)));
      var provenance = a.graph().productionEvidence(cells.publication(),permit.apply(TwinDelegation.Permission.PROVENANCE)).verify(cells.publication());
      assertEquals(44,provenance.production().activityId());
      assertEquals("mm",provenance.production().unit());
      assertNull(provenance.bearer());
      assertNull(provenance.observer());
      assertNull(provenance.production().parentId());
      assertNull(provenance.production().observerId());
      assertEquals(1.0,provenance.production().coverage());
      assertEquals(List.of("water:Depth"),provenance.production().semantics().obligations());
      db.executeTransactionally("MATCH (a:Activity {id:44}) SET a.name='later update',a.metadata='{}'");
      assertEquals(provenance,a.graph().productionEvidence(cells.publication(),permit.apply(TwinDelegation.Permission.PROVENANCE)));
      assertThrows(SourceExport.Failure.class,() -> a.graph().checkSourcePolicy(permit.apply(TwinDelegation.Permission.RETAIN)));
      var validations = new AtomicInteger();
      assertThrows(SourceExport.Failure.class,() -> a.runtime().readDelegatedValues(cells,() -> {
        if (validations.incrementAndGet() == 2) a.graph().setSourcePolicy(context,consent.grant(),null,caller);
        return permit.apply(TwinDelegation.Permission.VALUES);
      }));
      assertEquals(2,validations.get());
      db.executeTransactionally("MATCH (c:Context) REMOVE c.ownerAccount");
      assertEquals(SourceExport.Reason.FORBIDDEN,assertThrows(SourceExport.Failure.class,() -> a.runtime().readSourceValues(next,caller)).reason);
    } finally {
      if (previous == null) System.clearProperty("klab.storage.shared.uri"); else System.setProperty("klab.storage.shared.uri",previous);
    }
  }

  void publish(EmbeddedBindingGraph graph,org.integratedmodelling.klab.common.data.impl.ShardImpl shard) {
    var publication = new RevisionPublication();
    publication.include(context,7,shard);
    try (var session = graph.driver.session();var tx = session.beginTransaction()) {
      KnowledgeGraphNeo4j.lockContext(tx,context);
      publication.publish(tx,context,() -> false);
      tx.commit();
    }
  }

  private void publishWithProducer(EmbeddedBindingGraph graph,org.integratedmodelling.klab.common.data.impl.ShardImpl shard,
                                   long producerId,String meaning,String unit,int cells) {
    var activity = org.integratedmodelling.klab.api.provenance.Activity.of(
        org.integratedmodelling.klab.api.provenance.Activity.Type.MEASURE,org.integratedmodelling.klab.api.provenance.Activity.Outcome.SUCCESS);
    activity.setId(producerId); activity.setUrn(context+"."+producerId);
    var fingerprint = "semantic-content-v2:"+"a".repeat(64);
    var request = new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyRequest(
        "reasoner",1,fingerprint,List.of(meaning));
    var witness = new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness(
        "semantic-dependency-v1",org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness.Status.COMPLETE,
        "reasoner",1,fingerprint,request.inputHash(),List.of(),null);
    var proof = new org.integratedmodelling.klab.api.knowledge.SemanticEvidenceBinding(
        org.integratedmodelling.klab.api.knowledge.SemanticEvidenceBinding.VERSION,true,request.obligations(),witness);
    activity.getMetadata().put(org.integratedmodelling.klab.api.knowledge.SemanticEvidenceBinding.DATA_KEY,Utils.Json.asString(proof));
    activity.getMetadata().put(org.integratedmodelling.klab.api.data.Metadata.IM_OBSERVER_SELECTION_ID,11L);
    var observed = new org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl();
    var observable = new org.integratedmodelling.common.knowledge.ObservableImpl();
    observable.setUrn(meaning); observable.setUnit(new org.integratedmodelling.klab.api.data.mediation.impl.UnitImpl(unit));
    observed.setId(7); observed.setObservable(observable); observed.setResolvedCoverage(1.0);
    observed.setGeometry(org.integratedmodelling.klab.api.geometry.Geometry.create(shard.getGeometry().encode()));
    var publication = new RevisionPublication();
    publication.produced(activity,observed,GraphModel.Relationship.MEASURED);
    publication.include(context,7,shard);
    try (var session = graph.driver.session();var tx = session.beginTransaction()) {
      KnowledgeGraphNeo4j.lockContext(tx,context);
      tx.run("""
          MATCH (o:Observation {id:7,ownerContextId:$ctx}), (agent:Observation {id:11,ownerContextId:$ctx})
          CREATE (a:Activity {id:$id,ownerContextId:$ctx})-[:MEASURED]->(o),(a)-[:HAS_OBSERVER]->(agent)
          """,
          Map.of("ctx",context,"id",producerId)).consume();
      publication.publish(tx,context,() -> false);
      tx.commit();
    }
  }

  @Test void historicalInputsSurviveRestartAtEveryRetainedSourceCut() throws Exception {
    Path home = temp.resolve("source");
    Path objects = Files.createDirectories(temp.resolve("historical-storage"));
    String previous = System.setProperty("klab.storage.shared.uri",objects.resolve("objects").toUri().toString());
    UUID grant = UUID.randomUUID();
    SourceExport.Reply manifest;
    TwinDelegation.Policy policy;
    var roots = new ArrayList<String>();
    var cuts = new ArrayList<Long>();
    try {
      try (var source = start(home)) {
        var host = host(source,"A",r -> {});
        var owner = caller(host,host.runtime(),"issuer");
        source.defaultDatabaseService().executeTransactionally("""
            CREATE (:Context {id:$id,user:'alice',rights:'guest',ownerAccount:$owner}),
                   (rain:Observation {id:7,ownerContextId:$id,observable:'water:Depth'}),
                   (site:Observation {id:9,ownerContextId:$id,urn:'sites:s1',observable:'water:Catchment'})-[:HAS_CHILD]->(rain),
                   (:Observation {id:11,ownerContextId:$id,urn:'stations:g1',observable:'water:Gauge'})
            """,Map.of("id",context,"owner",Neo4jSourceExport.principal(owner)));
        try (var data = new org.integratedmodelling.klab.runtime.storage.SharedStorageFixture(objects,context,"water:Depth",2)) {
          roots.add(data.seal(data.stage(10),"baseline",null));
          publishWithProducer(host.graph(),data.shard,41,"water:Depth","mm",2);
        }
        var enrolled = host.runtime().exportSource(SourceExport.Request.open(left),owner);
        var selection = new TwinDelegation.Selection(left,enrolled.twin(),enrolled.generation(),Set.of(
            TwinDelegation.Permission.HEADERS,TwinDelegation.Permission.VALUES,TwinDelegation.Permission.PROVENANCE,TwinDelegation.Permission.HISTORY));
        policy = new TwinDelegation.Policy(grant,"issuer","guest","coordinator","guest.C",System.currentTimeMillis()+300_000,selection);
        host.runtime().setSourcePolicy(context,grant,policy,owner);
        manifest = host.graph().delegatedExport(SourceExport.Request.open(left),decision(policy,TwinDelegation.Permission.HEADERS));
        cuts.add(manifest.grant().cut());
        for (int i=1;i<=2;i++) {
          try (var data = new org.integratedmodelling.klab.runtime.storage.SharedStorageFixture(objects,context,"water:Depth",2)) {
            roots.add(data.seal(data.stage((i+1)*10),"update-"+i,roots.getLast()));
            publishWithProducer(host.graph(),data.shard,41+i,"water:Depth","mm",2);
          }
        }
      }
      try (var recovered = start(home)) {
        var host = host(recovered,"A",r -> {});
        var replay = host.graph().delegatedExport(manifest.resume(SourceExport.Operation.CHANGES,manifest.grant().changesStart(),64),
            decision(policy,TwinDelegation.Permission.HEADERS));
        for (var entry : replay.page().records()) if ("o:7".equals(entry.key())) cuts.add(entry.sequence());
        assertEquals(3,cuts.size());
        for (int i=0;i<roots.size();i++) {
          var selected = new SourceValues.Request(1,left,manifest.twin(),manifest.generation(),manifest.grant().lease(),7,roots.get(i),0,0,2);
          var window = host.runtime().readDelegatedValues(selected,cuts.get(i),() -> decision(policy,TwinDelegation.Permission.VALUES));
          assertEquals((i+1)*10f,java.nio.ByteBuffer.wrap(window.data()).getFloat());
          var history = new TwinDelegation.Provenance(grant,policy.context(),selected.publication(),null,cuts.get(i));
          var proof = host.graph().productionEvidence(history,decision(policy,TwinDelegation.Permission.PROVENANCE)).verify(selected.publication());
          assertEquals(41+i,proof.production().activityId());
          assertEquals(9,proof.bearer().id());
          assertEquals(11,proof.observer().id());
        }
        var old = new SourceValues.Request(1,left,manifest.twin(),manifest.generation(),manifest.grant().lease(),7,roots.getFirst(),0,0,1);
        assertThrows(TwinComposition.Conflict.class,() -> host.runtime().readDelegatedValues(old,() -> decision(policy,TwinDelegation.Permission.VALUES)));
        assertThrows(TwinComposition.Conflict.class,() -> host.runtime().readDelegatedValues(old,cuts.getLast(),() -> decision(policy,TwinDelegation.Permission.VALUES)));
        assertThrows(SourceExport.Failure.class,() -> host.runtime().readDelegatedValues(old,cuts.getLast()+1,() -> decision(policy,TwinDelegation.Permission.VALUES)));
        var with = policy.selection();
        var limited = new TwinDelegation.Selection(left,with.twin(),with.generation(),Set.of(TwinDelegation.Permission.VALUES));
        var current = new TwinDelegation.Decision(grant,policy.issuer(),policy.subject(),policy.host(),policy.context(),policy.expires(),
            limited,TwinDelegation.Permission.VALUES,List.of());
        assertEquals(SourceExport.Reason.FORBIDDEN,assertThrows(SourceExport.Failure.class,() ->
            host.runtime().readDelegatedValues(old,cuts.getFirst(),() -> current)).reason);
        var owner = caller(host,host.runtime(),"issuer");
        host.runtime().setSourcePolicy(context,grant,null,owner);
        assertEquals(SourceExport.Reason.FORBIDDEN,assertThrows(SourceExport.Failure.class,() ->
            host.runtime().readDelegatedValues(old,cuts.getFirst(),() -> decision(policy,TwinDelegation.Permission.VALUES))).reason);
      }
    } finally {
      if (previous==null) System.clearProperty("klab.storage.shared.uri"); else System.setProperty("klab.storage.shared.uri",previous);
    }
  }

  private static TwinDelegation.Decision decision(TwinDelegation.Policy consent,TwinDelegation.Permission operation) {
    return new TwinDelegation.Decision(consent.grant(),consent.issuer(),consent.subject(),consent.host(),consent.context(),
        consent.expires(),consent.selection(),operation,List.of());
  }

  /** Source-side Hub decisions stand in for mTLS introspection. Both sources enforce real Neo4j policies. */
  @Test void disconnectedFollowerReopensItsGrantAndStopsOnSourceRevocation() throws Exception {
    Path home = temp.resolve("A");
    UUID grant = UUID.randomUUID();
    var permissions = Set.of(TwinDelegation.Permission.HEADERS);
    var policies = new HashMap<String,TwinDelegation.Policy>();
    var polls = new AtomicInteger();
    var binding = new TwinDelegation.Binding(grant,List.of(
        new TwinDelegation.Dependency(TwinDelegation.Kind.AUTHORITY,"reasoner","UN.M49","b".repeat(64)),
        new TwinDelegation.Dependency(TwinDelegation.Kind.MODEL,"resources","hydrology.runoff","a".repeat(64))));
    try (var remote = start(temp.resolve("B"))) {
      var b = host(remote,"B",r -> {});
      seed(remote.defaultDatabaseService(),"B");
      String principal;
      String contextId;
      List<Map<String,Object>> before;
      ServiceUserScope sourceOwner = caller(b,b.runtime(),"issuer","provider");
      try (var local = start(home); var enrollmentPeer = new SourcePeer(b)) {
        var a = host(local,"A",r -> {});
        seed(local.defaultDatabaseService(),"A");
        var viewer = caller(a,enrollmentPeer.client,"issuer");
        principal = Neo4jSourceExport.principal(viewer);
        for (var db : List.of(local,remote))
          db.defaultDatabaseService().executeTransactionally("MATCH (c:Context) SET c.ownerAccount=$owner",
              Map.of("owner",Neo4jSourceExport.principal(sourceOwner)));
        contextId = a.runtime().composeContexts(request,viewer).contextId();
        before = projection(local.defaultDatabaseService());
        var cut = a.runtime().compositionOutcome(request.requestId(),viewer);
        for (int i = 0; i < 2; i++) {
          var origin = cut.sources().get(i);
          var selected = i == 0 ? left : right;
          var selection = new TwinDelegation.Selection(selected,origin.twin(),origin.generation(),permissions);
          var policy = new TwinDelegation.Policy(grant,"issuer","alice","A",contextId,
              System.currentTimeMillis()+300_000,selection);
          (i == 0 ? a : b).graph().setSourcePolicy(context,grant,policy,sourceOwner);
          policies.put(selected.runtimeId(),policy);
        }
        var coordinator = a.graph().compositions();
        var client = sourceDecisions(a,b,policies,grant);
        doAnswer(call -> {
          TwinDelegation.DependencyRead req = call.getArgument(0);
          assertEquals(TwinDelegation.Use.CHECK,req.use());
          assertTrue(binding.dependencies().contains(req.dependency()));
          return new TwinDelegation.DependencyReply(req.dependency(),null,null,null);
        }).when(client).dependency(any());
        doReturn((java.util.function.Function<SourceExport.Request,SourceExport.Reply>) req -> { throw new InterruptedImport(); })
            .when(client).exchange(contextId,grant);
        assertThrows(InterruptedImport.class,() -> a.runtime().bindCompositionDependencies(request.requestId(),binding,viewer));
        verify(client,times(2)).dependency(any());
        assertEquals(TwinComposition.State.PREPARING,coordinator.outcome(principal,request.requestId()).state());
      }
      var db = remote.defaultDatabaseService();
      db.executeTransactionally("CREATE (:Observation {ownerContextId:$id,id:3,name:'B3',observable:'water:Area',semantictype:'SUBJECT'})",
          Map.of("id",context));
      try (var restarted = start(home)) {
        var a = host(restarted,"A",r -> fail("Offline worker used an interactive credential"));
        var coordinator = a.graph().compositions();
        var sources = follower(a,b,policies,contextId,grant,polls);
        var stored = coordinator.subscriptions("",8).getFirst();
        assertEquals(grant,stored.grant());
        assertEquals(binding.dependencies(),stored.dependencies());
        assertTrue(coordinator.onHost("other-host").subscriptions("",8).isEmpty());
        coordinator.onHost("other-host").follow("",8,(id,key) -> { throw new AssertionError("A standby opened source grants"); });
        var client = sourceDecisions(a,b,policies,grant);
        doReturn(sources.open(contextId,grant)).when(client).exchange(contextId,grant);
        var providerConsent = new AtomicBoolean(true);
        doAnswer(call -> {
          TwinDelegation.DependencyRead req = call.getArgument(0);
          assertEquals(TwinDelegation.Use.CHECK,req.use());
          assertEquals(grant,req.grant());
          assertEquals(contextId,req.context());
          if (!providerConsent.get()) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
          return new TwinDelegation.DependencyReply(req.dependency(),null,null,null);
        }).when(client).dependency(any());
        var boot = RuntimeService.class.getDeclaredField("federationBoot");
        boot.setAccessible(true);
        boot.set(a.runtime(),"first-restart");
        var cursor = RuntimeService.class.getDeclaredField("lastSubscription");
        cursor.setAccessible(true);
        cursor.set(a.runtime(),"");
        var sweep = RuntimeService.class.getDeclaredMethod("followCompositions");
        sweep.setAccessible(true);
        sweep.invoke(a.runtime());
        verify(client,times(2)).dependency(any());
        var cut = coordinator.outcome(principal,request.requestId());
        assertEquals(TwinComposition.FollowStatus.CURRENT,cut.followStatus());
        assertEquals(contextId,cut.contextId());
        var projection = projection(restarted.defaultDatabaseService());
        assertEquals(5,projection.size());
        assertTrue(projection.containsAll(before));
        int was = polls.get();
        sweep.invoke(a.runtime());
        verify(client,times(2)).dependency(any());
        assertEquals(2,polls.get()-was);
        assertEquals(cut,coordinator.outcome(principal,request.requestId()));
        providerConsent.set(false);
        boot.set(a.runtime(),"second-restart");
        sweep.invoke(a.runtime());
        assertEquals(TwinComposition.FollowStatus.DEGRADED,coordinator.outcome(principal,request.requestId()).followStatus());
        providerConsent.set(true);
        sweep.invoke(a.runtime());
        assertEquals(TwinComposition.FollowStatus.CURRENT,coordinator.outcome(principal,request.requestId()).followStatus());
        b.graph().setSourcePolicy(context,grant,null,sourceOwner);
        sweep.invoke(a.runtime());
        assertEquals(TwinComposition.FollowStatus.DEGRADED,coordinator.outcome(principal,request.requestId()).followStatus());
        assertEquals(SourceExport.Reason.FORBIDDEN,
            assertThrows(SourceExport.Failure.class,() -> coordinator.authorize(contextId,principal,sources)).reason);
      }
    }
  }

  private DelegatedSources sourceDecisions(Host a, Host b, Map<String,TwinDelegation.Policy> policies,UUID grant) throws Exception {
    return sourceDecisions(() -> a,b,policies,grant);
  }

  private DelegatedSources sourceDecisions(java.util.function.Supplier<Host> leftHost, Host b,
                                          Map<String,TwinDelegation.Policy> policies,UUID grant) throws Exception {
    var client = mock(DelegatedSources.class);
    doAnswer(call -> {
      String host = call.getArgument(0);
      TwinDelegation.Authorization check = call.getArgument(1);
      var policy = policies.get(host);
      assertEquals(grant,check.grant());
      assertEquals(policy.context(),check.context());
      assertEquals(policy.selection().source().contextId(),check.sourceContext());
      var decision = new TwinDelegation.Decision(grant,policy.issuer(),policy.subject(),policy.host(),policy.context(),
          policy.expires(),policy.selection(),check.permission(),List.of());
      (host.equals("A") ? leftHost.get() : b).graph().checkSourcePolicy(decision);
      return decision;
    }).when(client).check(anyString(),any());
    bindTransport(leftHost.get(),client);
    return client;
  }

  private static void bindTransport(Host a,DelegatedSources client) throws Exception {
    var transport = RuntimeService.class.getDeclaredField("delegatedSources");
    transport.setAccessible(true);
    transport.set(a.runtime(),client);
  }

  private Host recoveredScientificHost(RestartableHost store,DelegatedSources transport,
                                      org.integratedmodelling.klab.api.scope.ServiceScope services) throws Exception {
    var recovered=store.reopen();
    bindTransport(recovered,transport);
    doReturn(services).when(recovered.runtime()).serviceScope();
    when(recovered.runtime().settings()).thenReturn(mock(org.integratedmodelling.klab.api.configuration.Settings.class));
    var boot = RuntimeService.class.getDeclaredField("federationBoot");
    boot.setAccessible(true); boot.set(recovered.runtime(),UUID.randomUUID().toString());
    var cursor = RuntimeService.class.getDeclaredField("lastSubscription");
    cursor.setAccessible(true); cursor.set(recovered.runtime(),"");
    return recovered;
  }

  @Test void eachProjectedPortReadsItsOwnRevisionAndProductionReceipt() throws Exception {
    org.integratedmodelling.klab.configuration.ServiceConfiguration.injectInstantiators();
    var scientific=System.setProperty("klab.federation.science.enabled","true");
    var provider=System.setProperty("klab.storage.provider","shared");
    var request=new TwinComposition(TwinComposition.VERSION,UUID.randomUUID(),left,right);
    var objects = Files.createDirectories(temp.resolve("shared"));
    var original = System.setProperty("klab.storage.shared.uri",objects.resolve("objects").toUri().toString());
    try (var first = new RestartableHost(temp.resolve("A")); var second = start(temp.resolve("B"))) {
      var a = first.current; var b = host(second,"B",r -> {});
      var policies = new HashMap<String,TwinDelegation.Policy>();
      UUID grant = UUID.randomUUID();
      var client = sourceDecisions(() -> first.current,b,policies,grant);
      var sourceOwner = caller(a,b.runtime(),"issuer","provider");
      String[] meanings = {"hydrology:Rainfall","land:ImperviousFraction"};
      String[] units = {"mm","1"};
      float[][] values = {{10,20},{0.2f,0.5f}};
      String support = org.integratedmodelling.klab.api.geometry.Geometry.create(
          "T0(1){ttype=PHYSICAL,tstart=86400000,tend=172800000}S2(2,1){proj=EPSG:4326,bbox=[0 2 0 1]}").encode();
      var heads = new ArrayList<String>();
      for (int i = 0; i < 2; i++) {
        var db = i == 0 ? first.defaultDatabaseService() : second.defaultDatabaseService();
        db.executeTransactionally("""
            CREATE (:Context {id:$context,user:'provider',rights:'alice',ownerAccount:$owner}),
                   (q:Observation {id:7,ownerContextId:$context,name:$name,observable:$meaning,semantictype:'QUALITY',type:'NUMBER'}),
                   (site:Observation {id:9,ownerContextId:$context,urn:'sites:station-1',observable:'water:Catchment',semantictype:'SUBJECT'}),
                   (:Observation {id:11,ownerContextId:$context,urn:'stations:gauge',observable:'water:Gauge',semantictype:'AGENT'}),
                   (site)-[:HAS_CHILD]->(q)
            """,Map.of("context",context,"owner",Neo4jSourceExport.principal(sourceOwner),"meaning",meanings[i],"name","port"+i));
        if (i==1) db.executeTransactionally("""
            MATCH (s:Observation {id:9,ownerContextId:$context}) CREATE (s)-[:HAS_CHILD]->(:Observation
                {id:8,ownerContextId:$context,name:'port1-spare',observable:$meaning,semantictype:'QUALITY',type:'NUMBER'})
            """,Map.of("context",context,"meaning",meanings[i]));
        try (var data = new org.integratedmodelling.klab.runtime.storage.SharedStorageFixture(objects,context,meanings[i],2,support)) {
          heads.add(data.seal(data.stage(values[i]),"initial-"+i,null));
          publishWithProducer((i == 0 ? a : b).graph(),data.shard,44,meanings[i],units[i],2);
        }
      }
      try (var enrollment = new SourcePeer(b)) {
        var viewer = caller(a,enrollment.client,"issuer");
        String contextId = a.runtime().composeContexts(request,viewer).contextId();
        var cut = a.runtime().compositionOutcome(request.requestId(),viewer);
        var ids = rows(first.defaultDatabaseService(),"MATCH (o:KlabProjectedObservation {semantictype:'QUALITY'}) RETURN o.id AS id ORDER BY o.name");
        assertNotEquals(ids.getFirst().get("id"),ids.getLast().get("id"));
        var authority = new TwinDelegation.Dependency(TwinDelegation.Kind.AUTHORITY,"reasoner","SITES","c".repeat(64));
        var model = new TwinDelegation.Dependency(TwinDelegation.Kind.MODEL,"resources","hydrology.runoff","a".repeat(64));
        var site = new SourceValues.AuthorityIdentity(authority,"station-1");
        var bearer = new TwinDelegation.BearerDeclaration(new SourceValues.Participant(9,"sites:station-1","water:Catchment"),site);
        for (int i = 0; i < 2; i++) {
          var branch = i == 0 ? left : right;
          var origin = cut.sources().get(i);
          var selection = new TwinDelegation.Selection(branch,origin.twin(),origin.generation(),
              Set.of(TwinDelegation.Permission.HEADERS,TwinDelegation.Permission.VALUES,TwinDelegation.Permission.PROVENANCE,
                  TwinDelegation.Permission.DERIVE,TwinDelegation.Permission.RETAIN,TwinDelegation.Permission.HISTORY));
          var policy = new TwinDelegation.Policy(grant,"issuer","alice","A",contextId,System.currentTimeMillis()+7_200_000,selection,List.of(bearer));
          (i == 0 ? a : b).runtime().setSourcePolicy(context,grant,policy,sourceOwner);
          policies.put(branch.runtimeId(),policy);
        }
        var saved = new org.integratedmodelling.klab.api.lang.kim.impl.KimModelImpl();
        saved.setUrn(model.name());
        saved.setNamespace("hydrology");
        saved.setProjectName("private");
        var target = new org.integratedmodelling.klab.api.lang.kim.impl.KimObservableImpl();
        target.setUrn("hydrology:Runoff");
        var targetConcept = new org.integratedmodelling.klab.api.lang.kim.impl.KimConceptImpl();
        targetConcept.setUrn(target.getUrn());
        target.setSemantics(targetConcept);
        saved.getObservables().add(target);
        var expression = new org.integratedmodelling.common.lang.ContextualizableImpl();
        expression.setExpression(org.integratedmodelling.klab.api.lang.ExpressionCode.of("rainfall * imperviousFraction","groovy"));
        saved.getContextualization().add(expression);
        for (String name : List.of("rainfall","imperviousFraction")) {
          var port = new org.integratedmodelling.klab.api.lang.kim.impl.KimObservableImpl();
          port.setUrn(meanings[saved.getDependencies().size()]);
          port.setFormalName(name);
          saved.getDependencies().add(port);
        }
        var publication = new AtomicReference<TwinDelegation.ModelPublication>();
        var denyPublication = new java.util.concurrent.atomic.AtomicBoolean();
        doAnswer(call -> {
          TwinDelegation.DependencyRead req = call.getArgument(0);
          if (req.use()==TwinDelegation.Use.CHECK && req.dependency().equals(model) && denyPublication.compareAndSet(true,false))
            throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
          var declaration = req.use()!=TwinDelegation.Use.CHECK && req.dependency().equals(model) ? saved : null;
          var term = req.code()==null ? null : new TwinDelegation.AuthorityTerm(site.declaration(),"sites:Station1");
          return new TwinDelegation.DependencyReply(req.dependency(),declaration,req.code(),term,
              req.use()==TwinDelegation.Use.PREPARE ? publication.get() : null);
        }).when(client).dependency(any());
        doAnswer(call -> follower(first.current,b,policies,contextId,grant,new AtomicInteger()).open(contextId,grant))
            .when(client).exchange(contextId,grant);
        var accepted = a.runtime().bindCompositionDependencies(request.requestId(),new TwinDelegation.Binding(grant,List.of(model,authority)),viewer);
        assertEquals(policies.get("B").expires(),rows(second.defaultDatabaseService(),"MATCH (l:KlabExportLease) RETURN l.deadline AS deadline").getFirst().get("deadline"));
        second.defaultDatabaseService().executeTransactionally("MATCH (l:KlabExportLease) SET l.expires=timestamp()+30000");
        first.defaultDatabaseService().executeTransactionally("MATCH (b:KlabImport {side:1}) SET b.renewAt=0");
        assertEquals(accepted.projectionRevision(),a.runtime().refreshComposition(request.requestId(),viewer).projectionRevision());
        assertTrue((long)rows(second.defaultDatabaseService(),"MATCH (l:KlabExportLease) RETURN l.expires AS expiry").getFirst().get("expiry")>System.currentTimeMillis()+60_000);
        var reads = new AtomicInteger();
        doAnswer(call -> {
          SourceValues.Request part = call.getArgument(2);
          var source = part.source();
          reads.incrementAndGet();
          var host = source.runtimeId().equals("A") ? first.current : b;
          return host.runtime().readDelegatedValues(part,() -> client.check(source.runtimeId(),
              new TwinDelegation.Authorization(grant,contextId,context,TwinDelegation.Permission.VALUES)));
        }).when(client).values(eq(contextId),eq(grant),any());
        doAnswer(call -> {
          SourceValues.Revision part = call.getArgument(2);
          var source = part.source();
          var host = source.runtimeId().equals("A") ? first.current : b;
          return host.graph().productionEvidence(part,client.check(source.runtimeId(),
              new TwinDelegation.Authorization(grant,contextId,context,TwinDelegation.Permission.PROVENANCE)));
        }).when(client).evidence(eq(contextId),eq(grant),any());
        doAnswer(call -> {
          SourceValues.Revision part = call.getArgument(2);
          var route = part.source().runtimeId();
          return (route.equals("A") ? first.current : b).graph().productionEvidence(part,client.check(route,
              new TwinDelegation.Authorization(grant,contextId,context,TwinDelegation.Permission.PROVENANCE)),call.getArgument(3));
        }).when(client).evidence(eq(contextId),eq(grant),any(),any());
        doAnswer(call -> {
          SourceValues.Request part = call.getArgument(2);
          Long sequence = call.getArgument(3);
          reads.incrementAndGet();
          var route = part.source().runtimeId();
          return (route.equals("A") ? first.current : b).runtime().readDelegatedValues(part,sequence,
              () -> client.check(route,new TwinDelegation.Authorization(grant,contextId,context,TwinDelegation.Permission.VALUES)));
        }).when(client).values(eq(contextId),eq(grant),any(),anyLong());
        doAnswer(call -> {
          SourceValues.Revision part = call.getArgument(2);
          var route = part.source().runtimeId();
          var query = new TwinDelegation.Provenance(grant,contextId,part,call.getArgument(3),call.getArgument(4));
          return (route.equals("A") ? first.current : b).graph().productionEvidence(query,
              client.check(route,new TwinDelegation.Authorization(grant,contextId,context,TwinDelegation.Permission.PROVENANCE)));
        }).when(client).evidence(eq(contextId),eq(grant),any(),nullable(SourceValues.AuthorityIdentity.class),anyLong());
        for (int i = 0; i < 2; i++) {
          long local = (long)ids.get(i).get("id");
          var range = new SourceValues.InProjection(local,accepted.projectionRevision(),heads.get(i),0,0,2);
          var data = a.runtime().readCompositionValues(request.requestId(),range,viewer);
          var bytes = java.nio.ByteBuffer.wrap(data.data());
          assertEquals(values[i][0],bytes.getFloat()); assertEquals(values[i][1],bytes.getFloat());
          var proof = a.runtime().readCompositionEvidence(request.requestId(),range.publication(),viewer);
          assertEquals(cut.sources().get(i).twin(),proof.twin());
          assertEquals(data.observable(),proof.production().observable());
          assertEquals(data.geometry(),proof.production().support());
          assertEquals(units[i],proof.production().unit());
          assertEquals(7,proof.observationId());
          assertEquals(44,proof.production().activityId());
          assertEquals(new SourceValues.Participant(9,"sites:station-1","water:Catchment"),proof.bearer());
          assertEquals(new SourceValues.Participant(11,"stations:gauge","water:Gauge"),proof.observer());
        }
        assertEquals(2,reads.get());
        Reasoner reasoner = mock(org.integratedmodelling.klab.services.reasoner.ReasonerService.class);
        when(reasoner.serviceId()).thenReturn("reasoner");
        var localServices=mock(org.integratedmodelling.klab.api.scope.ServiceScope.class);
        when(localServices.getServices(Reasoner.class)).thenReturn(List.of(reasoner));
        doReturn(localServices).when(a.runtime()).serviceScope();
        when(reasoner.getUrl()).thenReturn(java.net.URI.create("https://reasoner.test").toURL());
        var status = mock(KlabService.ServiceStatus.class);
        when(status.isOperational()).thenReturn(true);
        when(reasoner.status()).thenReturn(status);
        String fingerprint = "semantic-content-v2:"+"a".repeat(64);
        var binding = new SemanticCycleBinding(SemanticCycleBinding.VERSION,"reasoner","session",2,fingerprint,"test-lease");
        when(reasoner.beginSemanticCycleResult(anyString(),eq(contextId),anyString(),any()))
            .thenReturn(new SemanticCycleBeginResult(SemanticCycleBeginResult.Status.BOUND,binding,null));
        when(reasoner.bindSemanticCycle(eq(binding),anyString(),eq(contextId),anyString(),any())).thenReturn(reasoner);
        var fingerprintNow = new java.util.concurrent.atomic.AtomicReference<>(fingerprint);
        var ports = new ArrayList<org.integratedmodelling.klab.api.knowledge.Observable>();
        for (int i=0;i<meanings.length;i++) {
          var input = meaning(meanings[i],org.integratedmodelling.klab.api.knowledge.SemanticType.QUALITY);
          input.setStatedName(saved.getDependencies().get(i).getFormalName());
          input.setUnit(new org.integratedmodelling.klab.api.data.mediation.impl.UnitImpl(units[i]));
          ports.add(input);
        }
        when(reasoner.resolveModelPorts(eq(saved.getDependencies()),eq(false))).thenReturn(new Reasoner.ModelPorts(ports,Set.of()));
        var runoff = meaning(target.getUrn(),org.integratedmodelling.klab.api.knowledge.SemanticType.QUALITY);
        runoff.setUnit(new org.integratedmodelling.klab.api.data.mediation.impl.UnitImpl("mm"));
        var strategy = new org.integratedmodelling.klab.api.services.resolver.objects.ObservationStrategyImpl();
        strategy.setUrn("hydrology.measure");
        var operation = new org.integratedmodelling.klab.api.services.resolver.objects.ObservationStrategyImpl.OperationImpl();
        operation.setType(org.integratedmodelling.klab.api.knowledge.ObservationStrategy.Operation.Type.OBSERVE);
        operation.setObservable(runoff);
        strategy.getOperations().add(operation);
        when(reasoner.computeObservationStrategies(any(),any())).thenReturn(List.of(strategy));
        var siteType = meaning("water:Catchment",org.integratedmodelling.klab.api.knowledge.SemanticType.SUBJECT);
        when(reasoner.resolveObservable("water:Catchment")).thenReturn(siteType);
        when(reasoner.resolveObservable(target.getUrn())).thenReturn(runoff);
        var allPorts = new ArrayList<>(saved.getObservables());
        allPorts.addAll(saved.getDependencies());
        when(reasoner.resolveModelPorts(eq(allPorts),eq(false))).thenReturn(new Reasoner.ModelPorts(List.of(runoff,ports.get(0),ports.get(1)),Set.of()));
        var publishing = mock(ContextScope.class);
        when(publishing.getService(Reasoner.class)).thenReturn(reasoner);
        var ns = new org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl();
        ns.setUrn(saved.getNamespace());
        var executable = org.integratedmodelling.klab.runtime.language.SourceModelMapper.load(saved,ns,publishing,null,true);
        publication.set(new TwinDelegation.ModelPublication("1","e".repeat(64),"reasoner",fingerprint,
            org.integratedmodelling.klab.runtime.language.ModelValidationGate.executableHash(executable),false,Map.of()));
        var capabilities = mock(Reasoner.Capabilities.class);
        when(capabilities.getServiceId()).thenReturn("reasoner");
        when(capabilities.getKnowledgeRevision()).thenReturn(2L);
        when(capabilities.getSemanticContentFingerprint()).thenReturn(fingerprint);
        when(capabilities.getSemanticSessionId()).thenReturn(binding.reasonerSessionId());
        when(reasoner.capabilities(any())).thenReturn(capabilities);
        when(reasoner.validateDocument(any(),any())).thenAnswer(call -> {
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest req = call.getArgument(0);
          ContextScope attempt = call.getArgument(1);
          assertTrue(req.isExecutableModels());
          assertEquals("water:Catchment",req.getExecutionContext());
          assertTrue(attempt.getContextObservation().getId()>0);
          assertEquals(binding,attempt.getResolutionCycleBinding().semanticBinding());
          var response = org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse.forRequest(req);
          response.setStatus(org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse.Status.COMPLETE);
          response.setKnowledgeRevision(2);
          response.setSemanticSessionId(binding.reasonerSessionId());
          response.setSemanticContentFingerprint(fingerprint);
          response.setSemanticObligations(List.of(target.getUrn()));
          response.setSemanticObligationsComplete(true);
          response.setSemanticWitness(new SemanticDependencyWitness(SemanticDependencyWitness.VERSION,SemanticDependencyWitness.Status.COMPLETE,"reasoner",2,
              fingerprint,new SemanticDependencyRequest(null,-1,null,response.getSemanticObligations()).inputHash(),List.of(),null));
          return response;
        });
        when(reasoner.semanticDependencies(any(),any())).thenAnswer(call -> {
          SemanticDependencyRequest obligations = call.getArgument(0);
          ServiceContextScope scoped = call.getArgument(1);
          assertEquals(binding,scoped.getResolutionCycleBinding().semanticBinding());
          var use = new SemanticDependencyWitness.AuthorityUse(authority.name(),SemanticDependencyWitness.Kind.SNAPSHOT,authority.revision(),Long.MAX_VALUE);
          return new SemanticDependencyWitness(SemanticDependencyWitness.VERSION,SemanticDependencyWitness.Status.COMPLETE,
              "reasoner",2,fingerprintNow.get(),obligations.inputHash(),obligations.obligations().contains("sites:Station1") ? List.of(use) : List.of(),null);
        });
        when(a.runtime().settings()).thenReturn(mock(org.integratedmodelling.klab.api.configuration.Settings.class));
        viewer.addService(reasoner);
        long rain = (long)ids.get(0).get("id");
        long fraction = (long)ids.get(1).get("id");
        var inputs = new SourceValues.Inputs(accepted.projectionRevision(),List.of(
            new SourceValues.Port("rainfall",rain,heads.get(0)),new SourceValues.Port("imperviousFraction",fraction,heads.get(1)),
            new SourceValues.Port("rainfallCheck",rain,heads.get(0))));
        clearInvocations(client);
        int opensBefore = opens.get();
        var verified = a.runtime().verifyCompositionInputs(request.requestId(),inputs,viewer).verify(inputs);
        assertEquals(contextId,verified.context());
        assertEquals(fingerprint,verified.semanticFingerprint());
        assertEquals(verified.ports().getFirst().evidence(),verified.ports().getLast().evidence());
        assertNotEquals(verified.ports().getFirst().evidence().twin(),verified.ports().get(1).evidence().twin());
        verify(client,times(2)).evidence(eq(contextId),eq(grant),any());
        verify(reasoner,times(2)).semanticDependencies(any(),any());
        verify(reasoner).releaseSemanticCycle(eq(binding),anyString(),eq(contextId),anyString(),any());
        assertEquals(opensBefore,opens.get());
        assertEquals(2,reads.get());
        var sameSite = new SourceValues.Inputs(inputs.projectionRevision(),inputs.ports(),site);
        clearInvocations(client,reasoner);
        var joined = a.runtime().verifyCompositionInputs(request.requestId(),sameSite,viewer).verify(sameSite);
        assertEquals(site.declaration(),joined.commonBearer().canonical());
        verify(client,times(2)).evidence(eq(contextId),eq(grant),any(),eq(site));
        verify(client,times(2)).dependency(argThat(d -> d.use()==TwinDelegation.Use.READ));
        verify(client,times(2)).dependency(argThat(d -> d.use()==TwinDelegation.Use.CHECK));
        verify(reasoner,times(3)).semanticDependencies(any(),any());
        verify(reasoner).resolveModelPorts(eq(saved.getDependencies()),eq(false));
        long[] elapsed = new long[3];
        for (int trial=0;trial<elapsed.length;trial++) {
          long start = System.nanoTime();
          assertEquals(joined,a.runtime().verifyCompositionInputs(request.requestId(),sameSite,viewer));
          elapsed[trial]=System.nanoTime()-start;
        }
        Arrays.sort(elapsed);
        System.out.printf("Three ports, two source revisions, one declared bearer: 2 receipts, 2 provider reads, 2 release checks, "
            +"3 semantic proofs, 1 model-port batch, 0 window reads; warm median %.2f ms (%.2f-%.2f)%n",
            elapsed[1]/1e6,elapsed[0]/1e6,elapsed[2]/1e6);
        var otherSite = new SourceValues.Inputs(inputs.projectionRevision(),inputs.ports(),new SourceValues.AuthorityIdentity(authority,"station-2"));
        assertThrows(TwinComposition.Conflict.class,() -> a.runtime().verifyCompositionInputs(request.requestId(),otherSite,viewer));
        var forModel = new SourceValues.Inputs(inputs.projectionRevision(),inputs.ports().subList(0,2),site,model);
        var prepared = a.runtime().verifyCompositionInputs(request.requestId(),forModel,viewer).verify(forModel);
        assertEquals(runoff.getUrn(),prepared.admission().observable());
        assertEquals(publication.get().executableHash(),prepared.admission().executableHash());
        assertEquals(strategy.getUrn(),prepared.admission().strategy());
        assertEquals(Map.of("rainfall",rain,"imperviousFraction",fraction),prepared.admission().references());
        verify(reasoner).validateDocument(any(),any());
        var resultWindow = new SourceValues.Calculation(forModel,0,0,2);
        var initialResult = a.runtime().calculateCompositionWindow(request.requestId(),resultWindow,viewer).verify(resultWindow);
        var numbers = java.nio.ByteBuffer.wrap(initialResult.doubles());
        assertEquals(2,numbers.getDouble(),1e-6);
        assertEquals(10,numbers.getDouble(),1e-6);
        assertEquals("mm",initialResult.unit());
        assertEquals(4,reads.get());
        var output=new SourceValues.Output(UUID.randomUUID(),resultWindow);
        var composed=a.runtime().connectContext(a.runtime().getConfiguration(contextId,viewer),viewer);
        var nativeResult=composed.observation(runoff).geometry(org.integratedmodelling.klab.api.geometry.Geometry.create(support))
            .metadata(SourceValues.CALCULATION,Utils.Json.asString(output)).submit().join();
        var published=a.runtime().readCompositionResult(request.requestId(),new SourceValues.ResultLookup(output.key(),null),viewer).version();
        assertEquals(published.observationId(),nativeResult.getId());
        var wrongUnit=meaning(runoff.getUrn(),org.integratedmodelling.klab.api.knowledge.SemanticType.QUALITY);
        wrongUnit.setUnit(new org.integratedmodelling.klab.api.data.mediation.impl.UnitImpl("m"));
        assertInstanceOf(TwinComposition.Conflict.class,assertThrows(java.util.concurrent.CompletionException.class,
            () -> composed.observation(wrongUnit).metadata(SourceValues.CALCULATION,Utils.Json.asString(output)).submit().join()).getCause());
        var viaGraph=composed.getObservation(nativeResult.getId());
        assertEquals(nativeResult.getUrn(),viaGraph.getUrn());
        assertEquals(published.revision(),((org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl)viaGraph).getStorageRevision());
        assertEquals(published,a.runtime().publishCompositionResult(request.requestId(),output,viewer));
        assertEquals(6,reads.get());
        var interrupted = new SourceValues.Output(UUID.randomUUID(),resultWindow);
        denyPublication.set(true);
        assertThrows(SourceExport.Failure.class,() -> a.runtime().publishCompositionResult(request.requestId(),interrupted,viewer));
        assertEquals(8,reads.get());
        assertEquals(1L,rows(first.defaultDatabaseService(),"MATCH (o:KlabOwnedCalculation) RETURN count(o) AS n").getFirst().get("n"));
        assertNotEquals(prepared.admission().focus(),published.evidence().admission().focus());
        assertEquals(1L,rows(first.defaultDatabaseService(),"MATCH (:KlabStudyArea)-[:HAS_CHILD]->(:KlabOwnedCalculation)<-[:MEASURED]-(:Activity) RETURN count(*) AS n").getFirst().get("n"));
        fingerprintNow.set("semantic-content-v2:"+"b".repeat(64));
        assertThrows(TwinComposition.Conflict.class,() -> a.runtime().verifyCompositionInputs(request.requestId(),inputs,viewer));
        fingerprintNow.set(fingerprint);
        second.defaultDatabaseService().executeTransactionally("MATCH (o:Observation {id:8}) SET o.name='port1-spare-renamed'");
        var unrelated=a.runtime().refreshComposition(request.requestId(),viewer);
        assertTrue(unrelated.projectionRevision()>accepted.projectionRevision());
        assertEquals(0,a.graph().compositions().onHost("A").subscriptions("",8).getFirst().pending());
        assertEquals(published,a.runtime().publishCompositionResult(request.requestId(),output,viewer));
        assertEquals(8,reads.get());
        String updated;
        try (var data = new org.integratedmodelling.klab.runtime.storage.SharedStorageFixture(objects,context,meanings[1],2,support)) {
          updated = data.seal(data.stage(new float[]{0.2f,0.25f}),"second-fraction",heads.get(1));
          publishWithProducer(b.graph(),data.shard,45,meanings[1],units[1],2);
        }
        var next = a.runtime().refreshComposition(request.requestId(),viewer);
        assertTrue(next.projectionRevision()>accepted.projectionRevision());
        var changedInputs = new SourceValues.Inputs(next.projectionRevision(),List.of(forModel.ports().getFirst(),
            new SourceValues.Port("imperviousFraction",fraction,updated)),site,model);
        var changed = a.runtime().calculateCompositionWindow(request.requestId(),new SourceValues.Calculation(changedInputs,0,0,2),viewer);
        var updatedNumbers = java.nio.ByteBuffer.wrap(changed.doubles());
        assertEquals(2,updatedNumbers.getDouble(),1e-6);
        assertEquals(5,updatedNumbers.getDouble(),1e-6);
        assertEquals(45,changed.evidence().ports().get(1).evidence().production().activityId());
        var independent=new FixedHostCompositions(a.graph().driver,2).onHost("A");
        var work=independent.subscriptions("",8).getFirst();
        assertEquals(1,work.pending());
        assertThrows(TwinComposition.Pending.class,() -> a.runtime().readCompositionResult(request.requestId(),new SourceValues.ResultLookup(output.key(),null),viewer));
        assertEquals(changedInputs,independent.calculations().pending(work).getFirst().calculation().inputs());
        // A second native commit arrives before the worker gets the first job. Initial vectors remain readable.
        String third;
        try (var data=new org.integratedmodelling.klab.runtime.storage.SharedStorageFixture(objects,context,meanings[1],2,support)) {
          third=data.seal(data.stage(new float[]{0.2f,0.125f}),"third-fraction",updated);
          publishWithProducer(b.graph(),data.shard,46,meanings[1],units[1],2);
        }
        assertEquals(next.projectionRevision(),a.runtime().refreshComposition(request.requestId(),viewer).projectionRevision());
        long restarting=System.nanoTime();
        var afterImport=recoveredScientificHost(first,client,localServices);
        var sweep = RuntimeService.class.getDeclaredMethod("followCompositions"); sweep.setAccessible(true);
        int beforeRecovery=reads.get();
        sweep.invoke(afterImport.runtime());
        double beforeCommitMs=(System.nanoTime()-restarting)/1e6;
        assertEquals(beforeRecovery+2,reads.get());
        var restartedStore=afterImport.graph().compositions().onHost("A");
        assertEquals(TwinComposition.FollowStatus.CURRENT,restartedStore.outcome(work.principal(),work.request()).followStatus());
        var visitor=caller(afterImport,b.runtime(),"issuer");
        var successor=afterImport.runtime().readCompositionResult(request.requestId(),new SourceValues.ResultLookup(output.key(),null),visitor).version();
        assertEquals(updated,successor.evidence().ports().get(1).port().revision());
        assertEquals(published.observationId(),successor.observationId());
        assertNotEquals(published.activityId(),successor.activityId());
        assertEquals(published.revision(),successor.predecessor());
        restarting=System.nanoTime();
        var afterPublication=recoveredScientificHost(first,client,localServices);
        sweep.invoke(afterPublication.runtime());
        System.out.printf("Scientific cold recovery, two cells: pending result %.1f ms; next source transaction %.1f ms; 2 pinned windows per result%n",
            beforeCommitMs,(System.nanoTime()-restarting)/1e6);
        assertEquals(beforeRecovery+4,reads.get());
        var visitorAfter=caller(afterPublication,b.runtime(),"issuer");
        var last=afterPublication.runtime().readCompositionResult(request.requestId(),new SourceValues.ResultLookup(output.key(),null),visitorAfter);
        assertEquals(third,last.version().evidence().ports().get(1).port().revision());
        assertEquals(successor.revision(),last.version().predecessor());
        assertEquals(2.5,java.nio.ByteBuffer.wrap(last.window().doubles()).getDouble(8),1e-6);
        int afterRecovery=reads.get();
        sweep.invoke(afterPublication.runtime());
        assertEquals(afterRecovery,reads.get());
        assertEquals(3L,rows(first.defaultDatabaseService(),"MATCH (:KlabOwnedCalculation)<-[:MEASURED]-(a:Activity) RETURN count(a) AS n").getFirst().get("n"));
        for (var version : List.of(published,successor)) {
          var lookup=new SourceValues.ResultLookup(output.key(),version.revision());
          var reopened=afterPublication.runtime().readCompositionResult(request.requestId(),lookup,visitorAfter).verify(lookup);
          assertEquals(version,reopened.version());
          var state=java.nio.ByteBuffer.wrap(reopened.window().doubles());
          assertEquals(2,state.getDouble(),1e-6);
          assertEquals(version.equals(published)?10:5,state.getDouble(),1e-6);
        }
        var earlier = new SourceValues.InProjection(fraction,accepted.projectionRevision(),heads.get(1),0,1,1);
        var later = new SourceValues.InProjection(fraction,next.projectionRevision(),updated,0,1,1);
        for (var range : List.of(earlier,later)) {
          var result = afterPublication.runtime().readCompositionHistoricalValues(request.requestId(),range,visitorAfter);
          assertEquals(range==earlier ? 0.5f : 0.25f,java.nio.ByteBuffer.wrap(result.data()).getFloat());
          assertEquals(range==earlier ? 44 : 45,afterPublication.runtime().readCompositionHistoricalEvidence(request.requestId(),range.publication(),visitorAfter).production().activityId());
        }
        var retry = afterPublication.graph().compositions().historicalRevision(Neo4jSourceExport.principal(visitorAfter),request.requestId(),earlier.publication());
        assertEquals(7,retry.input().revision().observationId());
        assertEquals(accepted.sources().get(1).sequence(),retry.sequence());
        var reattached=afterPublication.runtime().connectContext(afterPublication.runtime().getConfiguration(contextId,visitorAfter),visitorAfter);
        assertEquals(last.version().revision(),((org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl)
            reattached.getObservation(nativeResult.getId())).getStorageRevision());
        b.runtime().setSourcePolicy(context,grant,null,sourceOwner);
        assertThrows(SourceExport.Failure.class,() -> reattached.getObservation(nativeResult.getId()));
        assertThrows(SourceExport.Failure.class,() -> afterPublication.runtime().readCompositionHistoricalValues(request.requestId(),earlier,visitorAfter));
        var denied = new SourceValues.InProjection((long)ids.getFirst().get("id"),accepted.projectionRevision(),heads.getFirst(),0,0,2);
        assertThrows(SourceExport.Failure.class,() -> afterPublication.runtime().readCompositionValues(request.requestId(),denied,visitorAfter));
        assertThrows(SourceExport.Failure.class,() -> afterPublication.runtime().readCompositionResult(request.requestId(),new SourceValues.ResultLookup(output.key(),published.revision()),visitorAfter));
        assertEquals(afterRecovery+2,reads.get());
        b.runtime().setSourcePolicy(context,grant,policies.get("B"),sourceOwner);
        second.defaultDatabaseService().executeTransactionally("MATCH (l:KlabExportLease) SET l.expires=0");
        var fresh=b.runtime().exportSource(SourceExport.Request.open(right),sourceOwner);
        b.runtime().exportSource(fresh.resume(SourceExport.Operation.RELEASE,null,0),sourceOwner);
        sweep.invoke(afterPublication.runtime());
        var gap=rows(first.defaultDatabaseService(),"MATCH (c:KlabComposition) RETURN c.followStatus AS status,c.historyGap AS origin,c.gapSequence AS last");
        assertEquals("DEGRADED",gap.getFirst().get("status"));
        assertEquals(cut.sources().get(1).twin()+"/"+cut.sources().get(1).generation(),gap.getFirst().get("origin"));
        assertTrue((long)gap.getFirst().get("last")>=next.sources().get(1).sequence());
      }
    } finally {
      if (original == null) System.clearProperty("klab.storage.shared.uri"); else System.setProperty("klab.storage.shared.uri",original);
      if (scientific==null) System.clearProperty("klab.federation.science.enabled"); else System.setProperty("klab.federation.science.enabled",scientific);
      if (provider==null) System.clearProperty("klab.storage.provider"); else System.setProperty("klab.storage.provider",provider);
    }
  }

  private static org.integratedmodelling.common.knowledge.ObservableImpl meaning(String urn,org.integratedmodelling.klab.api.knowledge.SemanticType kind) {
    var concept = new org.integratedmodelling.common.knowledge.ConceptImpl();
    concept.setUrn(urn);
    concept.setType(EnumSet.of(kind));
    var observable = new org.integratedmodelling.common.knowledge.ObservableImpl();
    observable.setUrn(urn);
    observable.setSemantics(concept);
    observable.setName(urn.substring(urn.indexOf(':')+1));
    if (kind==org.integratedmodelling.klab.api.knowledge.SemanticType.QUALITY) {
      observable.setArtifactType(org.integratedmodelling.klab.api.knowledge.Artifact.Type.NUMBER);
      observable.setDescriptionType(org.integratedmodelling.klab.api.knowledge.Contextualization.MEASURE);
    }
    return observable;
  }

  private FixedHostCompositions.Sources follower(Host a,Host b,Map<String,TwinDelegation.Policy> policies,
                                                String contextId,UUID grant,AtomicInteger polls) {
    return (composition,storedGrant) -> {
      assertEquals(contextId,composition);
      assertEquals(grant,storedGrant);
      return req -> {
        String host = req.source().runtimeId();
        var policy = policies.get(host);
        var decision = new TwinDelegation.Decision(grant,policy.issuer(),policy.subject(),policy.host(),composition,
            policy.expires(),policy.selection(),TwinDelegation.Permission.HEADERS,List.of());
        if (req.operation() == SourceExport.Operation.CHANGES) polls.incrementAndGet();
        return (host.equals("A") ? a : b).graph().delegatedExport(req,decision);
      };
    };
  }

  @Test void nestedRootsDeduplicateLeavesAndRetainAncestorAccess() throws Exception {
    try (var first = start(temp.resolve("A")); var second = start(temp.resolve("B")); var third = start(temp.resolve("D"))) {
      var a = host(first,"A",r -> {});
      seed(first.defaultDatabaseService(),"A"); seed(second.defaultDatabaseService(),"B"); seed(third.defaultDatabaseService(),"D");
      try (var b = new SourcePeer(host(second,"B",r -> {})); var d = new SourcePeer(host(third,"D",r -> {}))) {
        var caller = caller(a,b.client,"issuer");
        caller.addService(d.client);
        var c = a.runtime().composeContexts(request,caller);
        var parent = new TwinComposition.Source("A",c.contextId(),List.of(),null);
        var extra = new TwinComposition.Source("D",context,List.of(),null);
        int before = opens.get();
        var deep = new TwinComposition(2,UUID.randomUUID(),parent,extra);
        var created = a.runtime().composeContexts(deep,caller);
        assertEquals(3,opens.get()-before);
        var cut = a.runtime().compositionOutcome(deep.requestId(),caller);
        assertEquals(3,cut.sources().size());
        var attached = a.runtime().connectContext(DigitalTwin.Configuration.builder().id(created.contextId()).build(),caller);
        var query = new KnowledgeGraphQuery<Observation>(KnowledgeGraphQuery.AssetType.OBSERVATION);
        var observations = a.runtime().queryKnowledgeGraph(query.order("name"),attached);
        assertEquals(List.of("A1","A2","B1","B2","D1","D2"),observations.stream().map(Observation::getName).toList());
        before = opens.get();
        var overlap = new TwinComposition(2,UUID.randomUUID(),new TwinComposition.Source("A",created.contextId(),List.of(),null),right);
        var sameLeaves = a.runtime().composeContexts(overlap,caller);
        assertEquals(3,opens.get()-before);
        assertEquals(cut.sources(),a.runtime().compositionOutcome(overlap.requestId(),caller).sources());
        assertEquals(sameLeaves,a.runtime().composeContexts(overlap,caller));
        var ambiguous = new TwinComposition(2,UUID.randomUUID(),parent,new TwinComposition.Source("B",context,List.of(1L),null));
        before = opens.get();
        assertThrows(TwinComposition.Conflict.class,() -> a.runtime().composeContexts(ambiguous,caller));
        assertEquals(before,opens.get());
        // A corrupt restored lineage that refers back to itself cannot enroll another subscription.
        first.defaultDatabaseService().executeTransactionally("MATCH (c:KlabComposition {context:$id}) SET c.parents=[$id]",Map.of("id",c.contextId()));
        assertThrows(TwinComposition.Conflict.class,() -> a.runtime().composeContexts(new TwinComposition(2,UUID.randomUUID(),parent,extra),caller));
        first.defaultDatabaseService().executeTransactionally("MATCH (c:KlabComposition {context:$id}) REMOVE c.parents",Map.of("id",c.contextId()));
        assertEquals(before,opens.get());
        first.defaultDatabaseService().executeTransactionally("MATCH (c:KlabComposition {context:$id}) SET c.fence='enrolling'",Map.of("id",c.contextId()));
        assertThrows(SourceExport.Failure.class,() -> a.runtime().queryKnowledgeGraph(query,attached));
        assertThrows(SourceExport.Failure.class,() -> a.runtime().composeContexts(new TwinComposition(2,UUID.randomUUID(),parent,extra),caller));
        assertEquals(before,opens.get());
        first.defaultDatabaseService().executeTransactionally("MATCH (c:KlabComposition {context:$id}) REMOVE c.fence",Map.of("id",c.contextId()));
        a.runtime().deleteComposition(request.requestId(),caller);
        assertThrows(SourceExport.Failure.class,() -> a.runtime().queryKnowledgeGraph(query,attached));
        assertThrows(SourceExport.Failure.class,() -> a.runtime().refreshComposition(overlap.requestId(),caller));
        a.runtime().deleteComposition(overlap.requestId(),caller);
        a.runtime().deleteComposition(deep.requestId(),caller);
      }
    }
  }

  @Test void refreshRestartsInsideOneSourceTransactionAndDuplicatePollsPreserveTheCut() throws Exception {
    Path home = temp.resolve("A");
    var fetched = new AtomicInteger();
    var disconnect = new AtomicBoolean();
    try (var remote = start(temp.resolve("B"));
         var peer = new SourcePeer(host(remote,"B",r -> {
           if (disconnect.get() && r.operation() == SourceExport.Operation.CHANGES && fetched.incrementAndGet() == 2)
             throw new InterruptedImport();
         }))) {
      var b = remote.defaultDatabaseService();
      seed(b,"B");
      String composed;
      TwinComposition.Outcome baseline;
      List<Map<String,Object>> initial, partial;
      try (var local = start(home)) {
        var db = local.defaultDatabaseService();
        seed(db,"A");
        var a = host(local,"A",r -> {});
        var caller = caller(a,peer.client,"issuer");
        composed = a.runtime().composeContexts(request,caller).contextId();
        initial = projection(db);
        baseline = a.runtime().compositionOutcome(request.requestId(),caller);
        assertEquals(2,baseline.sources().size());
        var viewer = a.runtime().connectContext(DigitalTwin.Configuration.builder().id(composed).build(),caller);
        b.executeTransactionally("""
            UNWIND range(3,8) AS id
            CREATE (:Observation {ownerContextId:$context,id:id,name:'B'+toString(id),observable:'water:Area',semantictype:'SUBJECT'})
            """,Map.of("context",context));
        disconnect.set(true);
        var failure = assertThrows(Utils.Http.Client.RequestFailure.class,() -> a.runtime().refreshComposition(request.requestId(),caller));
        assertEquals(503,failure.getStatus());
        assertEquals(TwinComposition.State.PREPARING,a.runtime().compositionOutcome(request.requestId(),caller).state());
        assertThrows(SourceExport.Failure.class,() -> viewer.getObservation((long) initial.getFirst().get("id")));
        partial = projection(db);
        assertEquals(6,partial.size());
      }
      disconnect.set(false);
      try (var reopened = start(home)) {
        var db = reopened.defaultDatabaseService();
        var a = host(reopened,"A",r -> {});
        var caller = caller(a,peer.client,"issuer");
        var now = a.runtime().refreshComposition(request.requestId(),caller);
        assertEquals(composed,now.contextId());
        assertEquals(baseline.projectionRevision()+1,now.projectionRevision());
        assertEquals(baseline.sources().getFirst(),now.sources().getFirst());
        assertTrue(now.sources().getLast().sequence()>baseline.sources().getLast().sequence());
        assertEquals(10,projection(db).size());
        assertTrue(projection(db).containsAll(initial));
        assertTrue(projection(db).containsAll(partial));
        var memberships = rows(db,"MATCH (:KlabProjectedObservation)-[r:HAS_MEMBER]->() RETURN elementId(r) AS edge ORDER BY edge");
        b.executeTransactionally("MATCH (o:Observation {id:8}) SET o.name='revised'");
        var latest = a.runtime().refreshComposition(request.requestId(),caller);
        assertEquals(now.projectionRevision()+1,latest.projectionRevision());
        assertEquals(memberships,rows(db,"MATCH (:KlabProjectedObservation)-[r:HAS_MEMBER]->() RETURN elementId(r) AS edge ORDER BY edge"));
        int previous = pages.get();
        assertEquals(latest,a.runtime().refreshComposition(request.requestId(),caller));
        assertEquals(2,pages.get()-previous);
        assertEquals(2,opens.get());
        a.runtime().deleteComposition(request.requestId(),caller);
      }
    }
  }

  @Test void interruptedImportAndLostActivationReplyRecoverOneAuthorizedProjection() throws Exception {
    Path home = temp.resolve("A"), control = temp.resolve("control");
    try (var remote = start(temp.resolve("B"))) {
      var bdb = remote.defaultDatabaseService();
      seed(bdb,"B");
      try (var peer = new SourcePeer(host(remote,"B",r -> {}))) {
      var b = peer.client;
      String reserved;
      try (var local = start(home)) {
        var db = local.defaultDatabaseService();
        seed(db,"A");
        var a = host(local,"A",r -> {
          if (r.operation() == SourceExport.Operation.SNAPSHOT) throw new InterruptedImport();
        });
        var caller = caller(a,b,"issuer");
        assertThrows(InterruptedImport.class,() -> a.runtime().composeContexts(request,caller));
        assertEquals(2,opens.get());
        var pending = a.runtime().compositionOutcome(request.requestId(),caller);
        assertEquals(TwinComposition.State.PREPARING,pending.state());
        assertNull(pending.contextId());
        reserved = (String) rows(db,"MATCH (c:KlabComposition) RETURN c.context AS id").getFirst().get("id");
        assertNull(a.runtime().getConfiguration(reserved,caller));
        assertTrue(projection(db).isEmpty());
      }
      fork(home,control);
      // One source commit between enrollment and either import, including a new observation.
      bdb.executeTransactionally("""
          MATCH (n:Observation {id:2}) SET n.name='B2 updated',n.storageRevision='rev-2'
          CREATE (:Observation {id:3,ownerContextId:$id,name:'B3',observable:'water:Area',semantictype:'SUBJECT'})
          """,Map.of("id",context));
      List<Map<String,Object>> expected;
      try (var uninterrupted = start(control)) {
        var a = host(uninterrupted,"A",r -> {});
        var caller = caller(a,b,"issuer");
        assertEquals(reserved,a.runtime().composeContexts(request,caller).contextId());
        expected = projection(uninterrupted.defaultDatabaseService());
        assertEquals(5,expected.size());
      }
      List<Map<String,Object>> staged;
      var snapshots = new AtomicInteger();
      try (var interrupted = start(home)) {
        var a = host(interrupted,"A",r -> {
          if (r.operation() == SourceExport.Operation.SNAPSHOT && snapshots.incrementAndGet() == 2)
            throw new InterruptedImport();
        });
        var caller = caller(a,b,"issuer");
        assertThrows(InterruptedImport.class,() -> a.runtime().composeContexts(request,caller));
        staged = projection(interrupted.defaultDatabaseService());
        assertFalse(staged.isEmpty());
        assertTrue(expected.containsAll(staged));
        assertNull(a.runtime().getConfiguration(reserved,caller));
      }
      try (var restarted = start(home)) {
        var a = host(restarted,"A",r -> {});
        var caller = caller(a,b,"issuer");
        var db = restarted.defaultDatabaseService();
        // Two callers race to finish the same intent. A retry also covers a lost activation reply.
        try (var pool = Executors.newFixedThreadPool(2)) {
          var start = new CountDownLatch(1);
          Callable<TwinComposition.Activated> retry = () -> { start.await(); return a.runtime().composeContexts(request,caller); };
          var one = pool.submit(retry); var two = pool.submit(retry); start.countDown();
          assertEquals(reserved,one.get(90,TimeUnit.SECONDS).contextId());
          assertEquals(reserved,two.get(90,TimeUnit.SECONDS).contextId());
        }
        assertEquals(expected,projection(db));
        assertEquals(2,opens.get());
        int importedPages = pages.get();
        assertEquals(reserved,a.runtime().composeContexts(request,caller).contextId());
        assertEquals(importedPages,pages.get());
        assertThrows(TwinComposition.Conflict.class,() -> a.runtime().composeContexts(new TwinComposition(2,
            request.requestId(),left,new TwinComposition.Source("B",context,List.of(1L),null)),caller));
        var receipt = a.runtime().compositionOutcome(request.requestId(),caller);
        var attached = a.runtime().connectContext(DigitalTwin.Configuration.builder().id(reserved).build(),caller);
        assertEquals(reserved,attached.getId());
        var q = new KnowledgeGraphQuery<Observation>(KnowledgeGraphQuery.AssetType.OBSERVATION);
        q.order("name").limit(2);
        int checksBefore = checks.get();
        var first = a.runtime().queryKnowledgeGraph(q,attached);
        assertEquals(2,checks.get()-checksBefore);
        assertEquals(List.of("A1","A2"),first.stream().map(Observation::getName).toList());
        var wire = Utils.Json.parseObject(Utils.Json.asString(Observation.forTransport(first.getFirst())),
            org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl.class);
        assertEquals(first.getFirst().getId(),wire.getId());
        assertEquals("water:Area",wire.getObservable().getUrn());
        q.offset(2).atProjectionRevision(receipt.projectionRevision());
        var second = a.runtime().queryKnowledgeGraph(q,attached);
        assertEquals(4,checks.get()-checksBefore);
        assertEquals(List.of("B1","B2 updated"),second.stream().map(Observation::getName).toList());
        assertNotEquals(first.getFirst().getId(),second.getFirst().getId());
        assertEquals("rev-2",((org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl)
            attached.getObservation(second.getLast().getId())).getStorageRevision());
        assertEquals(List.of(first.getLast().getId()),a.runtime().getMembers(first.getFirst(),attached)
            .stream().map(Observation::getId).toList());
        assertThrows(UnsupportedOperationException.class,() -> a.runtime().register(first.getFirst(),attached));
        assertThrows(UnsupportedOperationException.class,() -> attached.getDigitalTwin().transaction(null,attached));
        assertNull(a.runtime().getConfiguration(reserved,caller(a,b,"different-issuer")));
        attached.getDigitalTwin().dispose();
        assertEquals(reserved,a.runtime().compositionOutcome(request.requestId(),caller).contextId());
        int recoveryBytes = bytes.get();
        int recoveryPages = pages.get();
        var raced = new TwinComposition(2,UUID.randomUUID(),left,right);
        try (var pool = Executors.newFixedThreadPool(2)) {
          var start = new CountDownLatch(1);
          Callable<TwinComposition.Activated> create = () -> { start.await(); return a.runtime().composeContexts(raced,caller); };
          var one = pool.submit(create); var two = pool.submit(create); start.countDown();
          assertEquals(one.get(90,TimeUnit.SECONDS),two.get(90,TimeUnit.SECONDS));
        }
        a.runtime().deleteComposition(raced.requestId(),caller);
        // Warm the transport, query plans and both stores, then create three fresh compositions.
        var elapsed = new long[3];
        for (int i = -1; i < elapsed.length; i++) {
          int wasOpen = opens.get(), wasPaged = pages.get();
          var trial = new TwinComposition(2,UUID.randomUUID(),left,right);
          long start = System.nanoTime();
          a.runtime().composeContexts(trial,caller);
          if (i >= 0) elapsed[i] = System.nanoTime()-start;
          assertEquals(2,opens.get()-wasOpen);
          assertEquals(6,pages.get()-wasPaged);
          a.runtime().deleteComposition(trial.requestId(),caller);
        }
        Arrays.sort(elapsed);
        bdb.executeTransactionally("MATCH (c:Context) SET c.rights='provider'");
        assertThrows(SourceExport.Failure.class,() -> a.runtime().queryKnowledgeGraph(q,attached));
        assertThrows(SourceExport.Failure.class,() -> attached.getObservation(first.getFirst().getId()));
        bdb.executeTransactionally("MATCH (c:Context) SET c.rights='alice'");
        bdb.executeTransactionally("MATCH (o:Observation {id:3}) SET o.klabCurrent=false");
        assertThrows(TwinComposition.Pending.class,() -> a.runtime().composeContexts(request,caller));
        assertEquals(reserved,a.runtime().composeContexts(request,caller).contextId());
        assertThrows(TwinComposition.Conflict.class,() -> a.runtime().queryKnowledgeGraph(q,attached));
        assertEquals("B1",attached.getObservation(second.getFirst().getId()).getName());
        assertEquals(4,projection(db).size());
        bdb.executeTransactionally("MATCH (c:Context) SET c.rights='provider'");
        a.runtime().deleteComposition(request.requestId(),caller);
        assertTrue(projection(db).isEmpty());
        assertNull(a.runtime().getConfiguration(reserved,caller));
        assertEquals(2L,rows(db,"MATCH (o:Observation) RETURN count(o) AS n").getFirst().get("n"));
        assertEquals(3L,rows(bdb,"MATCH (o:Observation) RETURN count(o) AS n").getFirst().get("n"));
        assertThrows(TwinComposition.Conflict.class,() -> a.runtime().composeContexts(request,caller));
        System.out.printf("Two-source control and recovery: 2 opens, %d pages, %d reply bytes. Fresh import: 2 opens, 6 pages, warm median %.2f ms (%.2f-%.2f)%n",
            recoveryPages,recoveryBytes,elapsed[1]/1e6,elapsed[0]/1e6,elapsed[2]/1e6);
      }
      }
    }
  }
}
