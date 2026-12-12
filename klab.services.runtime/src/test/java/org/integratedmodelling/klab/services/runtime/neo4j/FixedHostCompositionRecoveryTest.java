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
      close();
      database=start(store);
      current=host(database,"A",request -> {});
      return current;
    }
    GraphDatabaseService defaultDatabaseService() { return database.defaultDatabaseService(); }
    @Override public void close() {
      if (database!=null) database.close();
      database=null;
    }
  }

  Host host(Neo4j db,String id,Hook hook) throws Exception {
    var graph = new EmbeddedBindingGraph(db.defaultDatabaseService(),context,id);
    RuntimeAssetSequence.initialize(graph.driver);
    var field = KnowledgeGraphNeo4j.class.getDeclaredField("compositions");
    field.setAccessible(true);
    field.set(graph,new FixedHostCompositions(graph.driver,2));
    var runtime = mock(RuntimeService.class);
    var batch = RuntimeService.class.getDeclaredField("federationReplayBatch");
    batch.setAccessible(true);
    batch.setInt(runtime,8);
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
    doCallRealMethod().when(runtime).watchComposition(anyString(),anyString(),anyBoolean(),any());
    doCallRealMethod().when(runtime).deleteComposition(any(),any());
    doCallRealMethod().when(runtime).getConfiguration(anyString(),any());
    doCallRealMethod().when(runtime).queryKnowledgeGraph(any(),any());
    doCallRealMethod().when(runtime).getMembers(any(),any());
    doCallRealMethod().when(runtime).register(any(),any());
    doCallRealMethod().when(runtime).readSourceValues(any(),any());
    doCallRealMethod().when(runtime).setSourcePolicy(anyString(),any(),any(),any());
    doCallRealMethod().when(runtime).twinLinks(anyString(),any());
    doCallRealMethod().when(runtime).setTwinLinks(anyString(),any(),any());
    doCallRealMethod().when(runtime).checkPublicationPolicy(any(),any());
    doCallRealMethod().when(runtime).readDelegatedValues(any(),any());
    doCallRealMethod().when(runtime).exportDelegated(any(),any());
    doCallRealMethod().when(runtime).readDelegatedEvidence(any(),any());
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
    var home=a.runtime().serviceId();
    destination.setHostServiceId(home);
    destination.getData().put(ScopeManager.PERSISTED_SESSION_OWNER,username);
    doReturn(destination).when(caller).getUserSession(a.runtime());
    doReturn(destination).when(a.scopes()).getOrCreateSessionScope(username,null,caller,home);
    return caller;
  }

  private static Set<org.integratedmodelling.klab.api.identities.Group> groups(List<String> names) {
    return names.stream().map(name -> {
      var group=new org.integratedmodelling.klab.rest.GroupImpl(name);
      group.setName(name);
      return (org.integratedmodelling.klab.api.identities.Group)group;
    }).collect(java.util.stream.Collectors.toSet());
  }

  private static ServiceUserScope credential(ServiceUserScope cached,String issuer,String... names) {
    var auth=new org.integratedmodelling.klab.services.application.security.EngineAuthorization(
        issuer,cached.getUser().getUsername(),"verified",Map.of(),groups(List.of(names)),List.of());
    auth.setAuthenticated(true);
    return cached.forAuthorization(auth);
  }

  /** Real HTTP peer and RuntimeClient. The fixture authenticates one test credential on B. */
  private class SourcePeer implements AutoCloseable {
    final Host host;
    final RuntimeClient client = mock(RuntimeClient.class);
    final com.sun.net.httpserver.HttpServer server;
    final Utils.Http.Client transport;
    SourcePeer(Host host) throws Exception { this(host,"issuer","alice"); }
    SourcePeer(Host host,String issuer,String username) throws Exception { this(host,issuer,username,List.of()); }
    SourcePeer(Host host,String issuer,String username,List<String> memberships) throws Exception {
      this.host=host;
      var identity = mock(UserIdentity.class);
      when(identity.getUsername()).thenReturn(username);
      when(identity.getId()).thenReturn(username);
      when(identity.getGroups()).thenReturn(groups(memberships));
      when(identity.getData()).thenReturn(Parameters.create());
      var requester = new ServiceUserScope(identity,host.runtime(),issuer);
      server = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
      server.createContext(ServicesAPI.RUNTIME.SOURCE_EXPORT,exchange -> {
        try (exchange) {
          if (!username.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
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
      var delegated = a.graph().delegatedExport(SourceExport.Request.openEvents(selection),permit.apply(TwinDelegation.Permission.HEADERS));
      assertEquals(SourceExport.PROFILE,delegated.profile().name(),"Value access alone cannot export an event path");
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
    return sourceDecisions(() -> a,b,policies,grant,null);
  }

  private DelegatedSources sourceDecisions(java.util.function.Supplier<Host> leftHost, Host b,
                                          Map<String,TwinDelegation.Policy> policies,UUID grant,Host d) throws Exception {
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
      (host.equals("A") ? leftHost.get() : host.equals("B") ? b : d).runtime().checkPublicationPolicy(decision,check.recipient());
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
    retainedCalculation(false);
  }

  @Test void elevationUpdatesWaterDepthAcrossThreeSourcesAndRestarts() throws Exception {
    retainedCalculation(true);
  }

  @Test void computedDepthFeedsAnotherFederationThroughTwoUpstreamRestarts() throws Exception {
    retainedCalculation(true,true);
  }

  private void retainedCalculation(boolean terrain) throws Exception {
    retainedCalculation(terrain,false);
  }

  private static final TwinLinkPolicy.Account PARTNER = new TwinLinkPolicy.Account("partner-hub","regional");
  private static final TwinLinkPolicy.Account MAPPING = new TwinLinkPolicy.Account("partner-hub","mapping");

  private static final TwinLinkPolicy.Account REGIONAL=TwinLinkPolicy.Account.group(PARTNER.issuer(),"REGIONAL");
  private static final TwinLinkPolicy.Account DEPTH=TwinLinkPolicy.Account.group(PARTNER.issuer(),"DEPTH");
  private static final TwinLinkPolicy.Account MAPS=TwinLinkPolicy.Account.group(MAPPING.issuer(),"MAPS");

  // The Hub issues one grant to regional. Its current groups can change between inspections.
  private final AtomicReference<List<String>> memberships=new AtomicReference<>(List.of());

  @Test void groupConsentFollowsTheFinalRecipientAcrossTwoPublishersAndRestarts() throws Exception {
    memberships.set(List.of("REGIONAL","DEPTH"));
    retainedCalculation(true,true,true);
  }

  @Test void partnerRecomputesAcrossRestartsWithoutPrivateElevationAccess() throws Exception {
    retainedCalculation(true,true,true);
  }

  private void retainedCalculation(boolean terrain,boolean chained) throws Exception {
    retainedCalculation(terrain,chained,false);
  }

  private void retainedCalculation(boolean terrain,boolean chained,boolean external) throws Exception {
    boolean byGroup=!memberships.get().isEmpty();
    var depthReader=byGroup ? DEPTH : PARTNER;
    var finalReader=byGroup ? MAPS : MAPPING;
    org.integratedmodelling.klab.configuration.ServiceConfiguration.injectInstantiators();
    var scientific=System.setProperty("klab.federation.science.enabled","true");
    var provider=System.setProperty("klab.storage.provider","shared");
    var extra=new TwinComposition.Source("D",context,List.of(),null);
    var request=terrain ? new TwinComposition(TwinComposition.MULTI_SOURCE_VERSION,UUID.randomUUID(),left,right,List.of(extra))
        : new TwinComposition(TwinComposition.VERSION,UUID.randomUUID(),left,right);
    var objects = Files.createDirectories(temp.resolve("shared"));
    var original = System.setProperty("klab.storage.shared.uri",objects.resolve("objects").toUri().toString());
    try (var first = new RestartableHost(temp.resolve("A")); var second = start(temp.resolve("B"));
         var thirdHost = terrain ? start(temp.resolve("D")) : null) {
      var a = first.current; var b = host(second,"B",r -> {});
      var policies = new HashMap<String,TwinDelegation.Policy>();
      UUID grant = UUID.randomUUID();
      var d = terrain ? host(thirdHost,"D",r -> {}) : null;
      var client = sourceDecisions(() -> first.current,b,policies,grant,d);
      var sourceOwner = caller(a,b.runtime(),"issuer","provider");
      if (terrain) thirdHost.defaultDatabaseService().executeTransactionally("""
          CREATE (:Context {id:$context,user:'provider',rights:'alice',ownerAccount:$owner}),
            (:Observation {id:9,ownerContextId:$context,urn:'sites:station-1',observable:'water:Catchment',semantictype:'SUBJECT'})
          """,Map.of("context",context,"owner",Neo4jSourceExport.principal(sourceOwner)));
      String leftPort=terrain ? "surface" : "rainfall";
      String rightPort=terrain ? "elevation" : "imperviousFraction";
      String[] meanings = terrain ? new String[]{"hydrology:WaterLevel","terrain:Elevation"}
          : new String[]{"hydrology:Rainfall","land:ImperviousFraction"};
      String[] units = terrain ? new String[]{"m","m"} : new String[]{"mm","1"};
      float[][] values = terrain ? new float[][]{{102,100},{100,90}} : new float[][]{{10,20},{0.2f,0.5f}};
      float[] revised = terrain ? new float[]{100,95} : new float[]{0.2f,0.25f};
      float[] latest = terrain ? new float[]{100,97.5f} : new float[]{0.2f,0.125f};
      String support = org.integratedmodelling.klab.api.geometry.Geometry.create(
          "T0(1){ttype=PHYSICAL,tstart=86400000,tend=172800000}S2(2,1){proj=EPSG:4326,bbox=[0 2 0 1]}").encode();
      var heads = new ArrayList<String>();
      for (int i = 0; i < 2; i++) {
        var db = i == 0 ? first.defaultDatabaseService() : second.defaultDatabaseService();
        db.executeTransactionally("""
            CREATE (:Context {id:$context,user:'provider',rights:$rights,ownerAccount:$owner}),
                   (q:Observation {id:7,ownerContextId:$context,name:$name,observable:$meaning,semantictype:'QUALITY',type:'NUMBER'}),
                   (site:Observation {id:9,ownerContextId:$context,urn:'sites:station-1',observable:'water:Catchment',semantictype:'SUBJECT'}),
                   (:Observation {id:11,ownerContextId:$context,urn:'stations:gauge',observable:'water:Gauge',semantictype:'AGENT'}),
                   (site)-[:HAS_CHILD]->(q)
            """,Map.of("context",context,"owner",Neo4jSourceExport.principal(sourceOwner),"meaning",meanings[i],"name","port"+i,
                "rights",external && i==0 ? (byGroup ? "alice,REGIONAL" : "alice,regional") : "alice"));
        if (i==1) db.executeTransactionally("""
            MATCH (s:Observation {id:9,ownerContextId:$context}) CREATE (s)-[:HAS_CHILD]->(:Observation
                {id:8,ownerContextId:$context,name:'port1-spare',observable:$meaning,semantictype:'QUALITY',type:'NUMBER'})
            """,Map.of("context",context,"meaning",meanings[i]));
        try (var data = new org.integratedmodelling.klab.runtime.storage.SharedStorageFixture(objects,context,meanings[i],2,support)) {
          heads.add(data.seal(data.stage(values[i]),"initial-"+i,null));
          publishWithProducer((i == 0 ? a : b).graph(),data.shard,44,meanings[i],units[i],2);
        }
      }
      try (var enrollment = new SourcePeer(b); var peer=terrain ? new SourcePeer(d) : null) {
        var viewer = caller(a,enrollment.client,"issuer");
        if (terrain) viewer.addService(peer.client);
        String contextId = a.runtime().composeContexts(request,viewer).contextId();
        var cut = a.runtime().compositionOutcome(request.requestId(),viewer);
        var ids = rows(first.defaultDatabaseService(),"MATCH (o:KlabProjectedObservation {semantictype:'QUALITY'}) RETURN o.id AS id ORDER BY o.name");
        assertNotEquals(ids.getFirst().get("id"),ids.getLast().get("id"));
        var authority = new TwinDelegation.Dependency(TwinDelegation.Kind.AUTHORITY,"reasoner","SITES","c".repeat(64));
        var model = new TwinDelegation.Dependency(TwinDelegation.Kind.MODEL,"resources",terrain ? "hydrology.depth" : "hydrology.runoff","a".repeat(64));
        var site = new SourceValues.AuthorityIdentity(authority,"station-1");
        var bearer = new TwinDelegation.BearerDeclaration(new SourceValues.Participant(9,"sites:station-1","water:Catchment"),site);
        assertEquals(request.sources().size(),cut.sources().size());
        for (int i = 0; i < request.sources().size(); i++) {
          var branch = request.sources().get(i);
          var origin = cut.sources().get(i);
          var selection = new TwinDelegation.Selection(branch,origin.twin(),origin.generation(),
              Set.of(TwinDelegation.Permission.HEADERS,TwinDelegation.Permission.VALUES,TwinDelegation.Permission.PROVENANCE,
                  TwinDelegation.Permission.DERIVE,TwinDelegation.Permission.RETAIN,TwinDelegation.Permission.HISTORY));
          var policy = new TwinDelegation.Policy(grant,"issuer","alice","A",contextId,System.currentTimeMillis()+7_200_000,
              selection,List.of(bearer),external && i<2 ? List.of(depthReader) : List.of());
          (i == 0 ? a : i == 1 ? b : d).runtime().setSourcePolicy(context,grant,policy,sourceOwner);
          policies.put(branch.runtimeId(),policy);
        }
        var fixture=installModel(a,client,contextId,model,site,
            terrain ? "hydrology:Depth" : "hydrology:Runoff",
            terrain ? "surface - elevation" : "rainfall * imperviousFraction",leftPort,rightPort,meanings,units);
        var denyPublication=fixture.denyPublication();
        doAnswer(call -> follower(first.current,b,policies,contextId,grant,new AtomicInteger(),d).open(contextId,grant))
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
        var reasoner=fixture.reasoner();
        var binding=fixture.binding();
        var localServices=fixture.services();
        var fingerprintNow=fixture.fingerprint();
        String fingerprint=fingerprintNow.get();
        var saved=fixture.saved();
        var publication=fixture.publication();
        var outputMeaning=fixture.output();
        when(a.runtime().settings()).thenReturn(mock(org.integratedmodelling.klab.api.configuration.Settings.class));
        viewer.addService(reasoner);
        long firstInput = (long)ids.get(0).get("id");
        long secondInput = (long)ids.get(1).get("id");
        var inputs = new SourceValues.Inputs(accepted.projectionRevision(),List.of(
            new SourceValues.Port(leftPort,firstInput,heads.get(0)),new SourceValues.Port(rightPort,secondInput,heads.get(1)),
            new SourceValues.Port(leftPort+"Check",firstInput,heads.get(0))));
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
        verify(client,times(2)).dependency(argThat(item -> item.use()==TwinDelegation.Use.READ));
        verify(client,times(2)).dependency(argThat(item -> item.use()==TwinDelegation.Use.CHECK));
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
        assertEquals(outputMeaning.getUrn(),prepared.admission().observable());
        assertEquals(publication.get().executableHash(),prepared.admission().executableHash());
        assertEquals(fixture.strategy(),prepared.admission().strategy());
        assertEquals(Map.of(leftPort,firstInput,rightPort,secondInput),prepared.admission().references());
        verify(reasoner).validateDocument(any(),any());
        var resultWindow = new SourceValues.Calculation(forModel,0,0,2);
        var initialResult = a.runtime().calculateCompositionWindow(request.requestId(),resultWindow,viewer).verify(resultWindow);
        var numbers = java.nio.ByteBuffer.wrap(initialResult.doubles());
        assertEquals(2,numbers.getDouble(),1e-6);
        assertEquals(10,numbers.getDouble(),1e-6);
        assertEquals(units[0],initialResult.unit());
        assertEquals(4,reads.get());
        var output=new SourceValues.Output(UUID.randomUUID(),resultWindow);
        var composed=a.runtime().connectContext(a.runtime().getConfiguration(contextId,viewer),viewer);
        var nativeResult=composed.observation(outputMeaning).geometry(org.integratedmodelling.klab.api.geometry.Geometry.create(support))
            .metadata(SourceValues.CALCULATION,Utils.Json.asString(output)).submit().join();
        var published=a.runtime().readCompositionResult(request.requestId(),new SourceValues.ResultLookup(output.key(),null),viewer).version();
        assertEquals(published.observationId(),nativeResult.getId());
        var wrongUnit=meaning(outputMeaning.getUrn(),org.integratedmodelling.klab.api.knowledge.SemanticType.QUALITY);
        wrongUnit.setUnit(new org.integratedmodelling.klab.api.data.mediation.impl.UnitImpl(terrain ? "mm" : "m"));
        assertInstanceOf(TwinComposition.Conflict.class,assertThrows(java.util.concurrent.CompletionException.class,
            () -> composed.observation(wrongUnit).metadata(SourceValues.CALCULATION,Utils.Json.asString(output)).submit().join()).getCause());
        var viaGraph=composed.getObservation(nativeResult.getId());
        assertEquals(nativeResult.getUrn(),viaGraph.getUrn());
        assertEquals(published.revision(),((org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl)viaGraph).getStorageRevision());
        var incoming=composed.getDigitalTwin().getKnowledgeGraph().getLinks(viaGraph,
            GraphModel.Relationship.Direction.INCOMING,composed,GraphModel.Relationship.AFFECTS);
        assertEquals(Map.of(leftPort,firstInput,rightPort,secondInput),incoming.stream().collect(
            java.util.stream.Collectors.toMap(l -> l.properties().get("port").toString(),l -> l.source().getId())));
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
        var localDb=first.defaultDatabaseService();
        localDb.executeTransactionally("""
            MATCH (c:KlabComposition{context:$id})
            CREATE (n:Context {id:'forecast',ownerAccount:c.principal,deploymentSource:'{}',
              agentEventTypes:['CONTEXT_FEDERATION_ADVANCED']}),
              (:ContextBehavior {ownerContextId:'forecast',kind:'BEHAVIOR',authority:c.principal,state:'SUSPENDED',
                activeHandlers:['CONTEXT_FEDERATION_ADVANCED']})
            """,Map.of("id",contextId));
        a.runtime().watchComposition("forecast",contextId,true,viewer);
        var consumer=chained ? downstream(first,b,d,thirdHost.defaultDatabaseService(),contextId,published,site,sourceOwner,viewer,external) : null;
        String notices="MATCH (:ContextBehavior)-[:PENDING_EVENT]->(e:ContextEvent {ownerContextId:'forecast'}) RETURN e.data AS data";
        String updated;
        try (var data = new org.integratedmodelling.klab.runtime.storage.SharedStorageFixture(objects,context,meanings[1],2,support)) {
          updated = data.seal(data.stage(revised),"second-input",heads.get(1));
          publishWithProducer(b.graph(),data.shard,45,meanings[1],units[1],2);
        }
        var next = a.runtime().refreshComposition(request.requestId(),viewer);
        assertTrue(next.projectionRevision()>accepted.projectionRevision());
        var changedInputs = new SourceValues.Inputs(next.projectionRevision(),List.of(forModel.ports().getFirst(),
            new SourceValues.Port(rightPort,secondInput,updated)),site,model);
        var changed = a.runtime().calculateCompositionWindow(request.requestId(),new SourceValues.Calculation(changedInputs,0,0,2),viewer);
        var updatedNumbers = java.nio.ByteBuffer.wrap(changed.doubles());
        assertEquals(2,updatedNumbers.getDouble(),1e-6);
        assertEquals(5,updatedNumbers.getDouble(),1e-6);
        assertEquals(45,changed.evidence().ports().get(1).evidence().production().activityId());
        var independent=new FixedHostCompositions(a.graph().driver,2).onHost("A");
        var work=independent.subscriptions("",8).getFirst();
        assertEquals(1,work.pending());
        assertTrue(rows(localDb,notices).isEmpty(),"Wait for the retained result before waking subscribers");
        assertThrows(TwinComposition.Pending.class,() -> a.runtime().readCompositionResult(request.requestId(),new SourceValues.ResultLookup(output.key(),null),viewer));
        assertEquals(changedInputs,independent.calculations().pending(work).getFirst().calculation().inputs());
        // A second native commit arrives before the worker gets the first job. Initial vectors remain readable.
        String third;
        try (var data=new org.integratedmodelling.klab.runtime.storage.SharedStorageFixture(objects,context,meanings[1],2,support)) {
          third=data.seal(data.stage(latest),"third-input",updated);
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
        assertEquals(1,rows(first.defaultDatabaseService(),notices).size());
        verify(afterImport.runtime()).notifyDownstream(contextId,List.of("forecast"),next.projectionRevision());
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
        assertEquals(2,rows(first.defaultDatabaseService(),notices).size());
        var restoredTwin=afterPublication.runtime().connectContext(afterPublication.runtime().getConfiguration(contextId,visitorAfter),visitorAfter);
        var outgoing=restoredTwin.getDigitalTwin().getKnowledgeGraph().getLinks(restoredTwin.getObservation(secondInput),
            GraphModel.Relationship.Direction.OUTGOING,restoredTwin,GraphModel.Relationship.AFFECTS);
        assertEquals(List.of(published.observationId()),outgoing.stream().map(l -> l.target().getId()).toList());
        assertEquals(3L,rows(first.defaultDatabaseService(),"MATCH (:KlabOwnedCalculation)<-[:MEASURED]-(a:Activity) RETURN count(a) AS n").getFirst().get("n"));
        for (var version : List.of(published,successor)) {
          var lookup=new SourceValues.ResultLookup(output.key(),version.revision());
          var reopened=afterPublication.runtime().readCompositionResult(request.requestId(),lookup,visitorAfter).verify(lookup);
          assertEquals(version,reopened.version());
          var state=java.nio.ByteBuffer.wrap(reopened.window().doubles());
          assertEquals(2,state.getDouble(),1e-6);
          assertEquals(version.equals(published)?10:5,state.getDouble(),1e-6);
        }
        var earlier = new SourceValues.InProjection(secondInput,accepted.projectionRevision(),heads.get(1),0,1,1);
        var later = new SourceValues.InProjection(secondInput,next.projectionRevision(),updated,0,1,1);
        for (var range : List.of(earlier,later)) {
          var result = afterPublication.runtime().readCompositionHistoricalValues(request.requestId(),range,visitorAfter);
          assertEquals(range==earlier ? values[1][1] : revised[1],java.nio.ByteBuffer.wrap(result.data()).getFloat());
          assertEquals(range==earlier ? 44 : 45,afterPublication.runtime().readCompositionHistoricalEvidence(request.requestId(),range.publication(),visitorAfter).production().activityId());
        }
        var retry = afterPublication.graph().compositions().historicalRevision(Neo4jSourceExport.principal(visitorAfter),request.requestId(),earlier.publication());
        assertEquals(7,retry.input().revision().observationId());
        assertEquals(accepted.sources().get(1).sequence(),retry.sequence());
        var reattached=afterPublication.runtime().connectContext(afterPublication.runtime().getConfiguration(contextId,visitorAfter),visitorAfter);
        assertEquals(last.version().revision(),((org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl)
            reattached.getObservation(nativeResult.getId())).getStorageRevision());
        if (consumer!=null) consumer.catchUp(sweep,successor,last.version(),external);
        if (external) {
          comparePublicationAccess(afterPublication,contextId,client,visitorAfter,consumer.viewer());
          if (byGroup) {
            var approved=memberships.get();
            memberships.set(List.of("REGIONAL"));
            assertThrows(SourceExport.Failure.class,consumer::read,"A link alone cannot release a result");
            memberships.set(List.of("DEPTH"));
            assertThrows(SourceExport.Failure.class,consumer::read,"Onward consent alone cannot open a link");
            memberships.set(approved);
            assertNotNull(consumer.read());
          }

          // A third organization requests D's output. D and both direct providers agree.
          // The depth producer's original providers must still approve this recipient.
          var destination=consumer.read().version();
          var destinationId=destination.evidence().context();
          var route=new TwinComposition.Source("D",destinationId,List.of(),null);
          var mapping=caller(d,afterPublication.runtime(),MAPPING.issuer(),MAPPING.subject());
          if (byGroup) when(mapping.getUser().getGroups()).thenReturn(groups(List.of("MAPS")));
          var rule=new TwinLinkPolicy.Rule(finalReader,System.currentTimeMillis()+3_600_000,
              TwinLinkPolicy.Exposure.PUBLISHED,Set.of(TwinDelegation.Permission.HEADERS),
              List.of(destination.observationId()));
          d.runtime().setTwinLinks(destinationId,new TwinLinkPolicy(0,List.of(rule)),consumer.viewer());
          var discover=SourceExport.Request.lineage(route);
          var elevationPolicy=policies.get("B");
          afterPublication.runtime().setSourcePolicy(context,grant,
              policies.get("A").withPublishTo(List.of(depthReader,finalReader)),sourceOwner);
          assertThrows(SourceExport.Failure.class,()->d.runtime().exportSource(discover,mapping));
          b.runtime().setSourcePolicy(context,grant,elevationPolicy.withPublishTo(List.of(depthReader,finalReader)),sourceOwner);
          assertTrue(d.runtime().exportSource(discover,mapping).lineage().isEmpty());
          if (byGroup) {
            var another=caller(d,afterPublication.runtime(),MAPPING.issuer(),"second-cartographer");
            when(another.getUser().getGroups()).thenReturn(groups(List.of("MAPS")));
            assertTrue(d.runtime().exportSource(discover,another).lineage().isEmpty());
            assertThrows(SourceExport.Failure.class,()->d.runtime().exportSource(discover,credential(another,MAPPING.issuer())));
          }
          b.runtime().setSourcePolicy(context,grant,elevationPolicy,sourceOwner);
          assertThrows(SourceExport.Failure.class,()->d.runtime().exportSource(discover,mapping));
          assertEquals(destination,consumer.read().version());

          // Withdraw only this onward permission. No grant or cursor reset at the producer.
          b.runtime().setSourcePolicy(context,grant,elevationPolicy.withPublishTo(List.of()),sourceOwner);
          assertThrows(SourceExport.Failure.class,consumer::read);
          assertEquals(last.version(),afterPublication.runtime().readCompositionResult(request.requestId(),
              new SourceValues.ResultLookup(output.key(),null),visitorAfter).version());
          b.runtime().setSourcePolicy(context,grant,elevationPolicy,sourceOwner);
          var current=afterPublication.runtime().twinLinks(contextId,visitorAfter);
          assertEquals(1,current.revision());
          assertEquals(current,afterPublication.runtime().setTwinLinks(contextId,current,visitorAfter));
          assertEquals(last.version().revision(),consumer.read().version().evidence().ports().getLast().port().revision());
          var closed=afterPublication.runtime().setTwinLinks(contextId,new TwinLinkPolicy(1,List.of()),visitorAfter);
          assertThrows(SourceExport.Failure.class,consumer::read);
          afterPublication.runtime().setTwinLinks(contextId,new TwinLinkPolicy(closed.revision(),current.rules()),visitorAfter);
          assertThrows(SourceExport.Failure.class,consumer::read,"Re-granting access cannot revive the old policy and cursor");
        }
        b.runtime().setSourcePolicy(context,grant,null,sourceOwner);
        if (consumer!=null) {
          assertThrows(SourceExport.Failure.class,consumer::read,"Downstream consent cannot override a revoked producer");
          assertThrows(SourceExport.Failure.class,() -> consumer.host().runtime().compositionOutcome(
              consumer.request(),consumer.viewer()),"The graph must also close before the producer's next sweep");
        }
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

  private record TestModel(Reasoner reasoner,org.integratedmodelling.klab.api.scope.ServiceScope services,
      org.integratedmodelling.klab.api.lang.kim.impl.KimModelImpl saved,
      org.integratedmodelling.common.knowledge.ObservableImpl output,
      SemanticCycleBinding binding,AtomicReference<String> fingerprint,AtomicBoolean denyPublication,
      AtomicReference<TwinDelegation.ModelPublication> publication,String strategy) {}

  private TestModel installModel(Host a,DelegatedSources client,String contextId,
      TwinDelegation.Dependency model,SourceValues.AuthorityIdentity site,String resultUrn,String formula,
      String leftPort,String rightPort,String[] meanings,String[] units) throws Exception {
    var authority=site.authority();
    var saved = new org.integratedmodelling.klab.api.lang.kim.impl.KimModelImpl();
    saved.setUrn(model.name());
    saved.setNamespace("hydrology");
    saved.setProjectName("private");
    var target = new org.integratedmodelling.klab.api.lang.kim.impl.KimObservableImpl();
    target.setUrn(resultUrn);
    var targetConcept = new org.integratedmodelling.klab.api.lang.kim.impl.KimConceptImpl();
    targetConcept.setUrn(target.getUrn());
    target.setSemantics(targetConcept);
    saved.getObservables().add(target);
    var expression = new org.integratedmodelling.common.lang.ContextualizableImpl();
    expression.setExpression(org.integratedmodelling.klab.api.lang.ExpressionCode.of(formula,"groovy"));
    saved.getContextualization().add(expression);
    for (String name : List.of(leftPort,rightPort)) {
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
    var outputMeaning = meaning(target.getUrn(),org.integratedmodelling.klab.api.knowledge.SemanticType.QUALITY);
    outputMeaning.setUnit(new org.integratedmodelling.klab.api.data.mediation.impl.UnitImpl(units[0]));
    var strategy = new org.integratedmodelling.klab.api.services.resolver.objects.ObservationStrategyImpl();
    strategy.setUrn("hydrology.measure");
    var operation = new org.integratedmodelling.klab.api.services.resolver.objects.ObservationStrategyImpl.OperationImpl();
    operation.setType(org.integratedmodelling.klab.api.knowledge.ObservationStrategy.Operation.Type.OBSERVE);
    operation.setObservable(outputMeaning);
    strategy.getOperations().add(operation);
    when(reasoner.computeObservationStrategies(any(),any())).thenReturn(List.of(strategy));
    var siteType = meaning("water:Catchment",org.integratedmodelling.klab.api.knowledge.SemanticType.SUBJECT);
    when(reasoner.resolveObservable("water:Catchment")).thenReturn(siteType);
    when(reasoner.resolveObservable(target.getUrn())).thenReturn(outputMeaning);
    var allPorts = new ArrayList<>(saved.getObservables());
    allPorts.addAll(saved.getDependencies());
    when(reasoner.resolveModelPorts(eq(allPorts),eq(false))).thenReturn(new Reasoner.ModelPorts(List.of(outputMeaning,ports.get(0),ports.get(1)),Set.of()));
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
    return new TestModel(reasoner,localServices,saved,outputMeaning,binding,fingerprintNow,denyPublication,
        publication,strategy.getUrn());
  }

  /** A separate coordinator D owns a model that uses A's calculated depth as an ordinary port.
   * Neither the grant, the local observation number nor the computation is shared with A. */
  private static void comparePublicationAccess(Host host,String context,DelegatedSources transport,
                                               ServiceUserScope producer,ServiceUserScope partner) {
    var request=SourceExport.Request.lineage(new TwinComposition.Source("A",context,List.of(),null));
    for (var reader : List.of(producer,partner)) {
      var expected=host.runtime().exportSource(request,reader);
      assertEquals(reader==producer ? 3 : 0,expected.lineage().size());
      java.util.function.LongSupplier checks=()->mockingDetails(transport).getInvocations().stream()
          .filter(i -> i.getMethod().getName().equals("check") && i.getArgument(1) instanceof TwinDelegation.Authorization)
          .count();
      long before=checks.getAsLong();
      var timings=new long[5];
      for (int i=0;i<timings.length;i++) {
        long start=System.nanoTime();
        var reply=host.runtime().exportSource(request,reader);
        timings[i]=System.nanoTime()-start;
        assertEquals(expected,reply);
      }
      assertEquals(3L*timings.length,checks.getAsLong()-before,"One approval per origin, including the header-only source");
      Arrays.sort(timings);
      System.out.printf("Publication discovery %s: 3 provider checks, %d JSON bytes, warm median %.2f ms (%.2f-%.2f)%n",
          reader==producer ? "owner" : (reader.authenticatedGroupNames().isEmpty() ? "partner" : "group"),Utils.Json.asString(expected).getBytes(java.nio.charset.StandardCharsets.UTF_8).length,
          timings[2]/1e6,timings[0]/1e6,timings[4]/1e6);
    }
  }

  private record Downstream(Host host, ServiceUserScope viewer,UUID request,UUID output,AtomicInteger reads,
                            GraphDatabaseService database) {
    SourceValues.RetainedResult read() {
      return host.runtime().readCompositionResult(request,new SourceValues.ResultLookup(output,null),viewer);
    }

    void catchUp(java.lang.reflect.Method sweep,SourceValues.ResultVersion middle,SourceValues.ResultVersion last,
                 boolean external) throws Exception {
      var original=read();
      assertEquals(90,java.nio.ByteBuffer.wrap(original.window().doubles()).getDouble(8),1e-6);
      // Both the original elevation and A's results have advanced while this follower was offline.
      for (int i=0;i<5;i++) sweep.invoke(host.runtime());
      var revisions=rows(database,"MATCH (r:KlabCalculationRevision) RETURN r.federationResult AS body").stream()
          .map(row -> Utils.Json.parseObject((String)row.get("body"),RetainedCalculations.Stored.class).version()).toList();
      assertEquals(3,revisions.size(),"The intermediate result must not collapse into the latest head");
      var updated=read();
      var predecessor=revisions.stream().filter(r -> r.revision().equals(updated.version().predecessor())).findFirst().orElseThrow();
      assertEquals(middle.revision(),predecessor.evidence().ports().getLast().port().revision());
      assertEquals(last.revision(),updated.version().evidence().ports().getLast().port().revision());
      assertEquals(original.version().observationId(),updated.version().observationId());
      assertEquals(original.version().revision(),predecessor.predecessor());
      var previous=host.runtime().readCompositionResult(request,new SourceValues.ResultLookup(output,predecessor.revision()),viewer);
      assertEquals(95,java.nio.ByteBuffer.wrap(previous.window().doubles()).getDouble(8),1e-6);
      assertEquals(97.5,java.nio.ByteBuffer.wrap(updated.window().doubles()).getDouble(8),1e-6);
      var id=updated.version().evidence().context();
      var twin=host.runtime().connectContext(host.runtime().getConfiguration(id,viewer),viewer);
      var depth=twin.getObservation(updated.version().evidence().ports().getLast().port().observationId());
      var graph=twin.getDigitalTwin().getKnowledgeGraph();
      var inputs=graph.getLinks(depth,GraphModel.Relationship.Direction.INCOMING,twin,GraphModel.Relationship.AFFECTS);
      assertEquals(external ? Set.of() : Set.of("surface","elevation"),
          inputs.stream().map(l -> l.properties().get("port")).collect(java.util.stream.Collectors.toSet()));
      var outputLinks=graph.getLinks(depth,GraphModel.Relationship.Direction.OUTGOING,twin,GraphModel.Relationship.AFFECTS);
      assertEquals(List.of(updated.version().observationId()),outputLinks.stream().map(l -> l.target().getId()).toList());
      assertEquals(6,reads.get(),"Two pinned windows per published downstream version");
      sweep.invoke(host.runtime());
      assertEquals(6,reads.get(),"No numerical work on unchanged input");
      System.out.println("Two scientific hosts: upstream depth 10/5/2.5, downstream 90/95/97.5, 6 pinned windows, 0 idle");
    }
  }

  private Downstream downstream(RestartableHost upstream,Host b,Host d,GraphDatabaseService db,
      String parent,SourceValues.ResultVersion initial,SourceValues.AuthorityIdentity site,ServiceUserScope sourceOwner,
      ServiceUserScope compositionOwner,boolean external) throws Exception {
    var account=external ? PARTNER : new TwinLinkPolicy.Account("issuer","alice");
    try (var sourceA=new SourcePeer(upstream.current,account.issuer(),account.subject(),memberships.get()); var sourceB=new SourcePeer(b)) {
      var viewer=caller(d,sourceA.client,account.issuer(),account.subject());
      when(viewer.getUser().getGroups()).thenReturn(groups(memberships.get()));
      if (!external) viewer.addService(sourceB.client);
      else {
        var runtime=upstream.current.runtime();
        var route=new TwinComposition.Source("A",parent,List.of(),null);
        assertThrows(SourceExport.Failure.class,() -> runtime.exportSource(SourceExport.Request.lineage(route),viewer));
        var all=EnumSet.complementOf(EnumSet.of(TwinDelegation.Permission.EVENTS));
        var partner=new TwinLinkPolicy.Rule(memberships.get().isEmpty() ? PARTNER : REGIONAL,System.currentTimeMillis()+9_000_000,
            TwinLinkPolicy.Exposure.PUBLISHED,all,List.of(initial.observationId(),initial.evidence().admission().focus()));
        var other=new TwinLinkPolicy.Rule(new TwinLinkPolicy.Account("issuer","other"),partner.expires(),
            TwinLinkPolicy.Exposure.PUBLISHED,all,List.of());
        runtime.setTwinLinks(parent,new TwinLinkPolicy(0,List.of(partner,other)),compositionOwner);
        assertThrows(SourceExport.Failure.class,() -> runtime.exportSource(SourceExport.Request.lineage(route),
            caller(d,sourceA.client,"issuer","other")),"The contributing providers have only authorized regional");
        assertThrows(SourceExport.Failure.class,() -> b.runtime().exportSource(SourceExport.Request.open(right),viewer));
        assertNull(runtime.getConfiguration(parent,viewer));
        assertTrue(runtime.exportSource(SourceExport.Request.lineage(route),viewer).lineage().isEmpty());
      }
      return enrollDownstream(upstream,b,d,db,parent,initial,site,sourceOwner,compositionOwner,viewer);
    }
  }

  private TwinDelegation.Decision downstreamDecision(TwinDelegation.Policy policy,TwinDelegation.Permission permission) {
    if (policy.group()==null) return decision(policy,permission);
    return new TwinDelegation.Decision(policy.grant(),policy.issuer(),PARTNER.subject(),policy.host(),policy.context(),
        policy.expires(),policy.selection(),permission,memberships.get());
  }

  private Downstream enrollDownstream(RestartableHost upstream,Host b,Host d,GraphDatabaseService db,
      String parent,SourceValues.ResultVersion initial,SourceValues.AuthorityIdentity site,ServiceUserScope sourceOwner,
      ServiceUserScope compositionOwner,ServiceUserScope viewer) throws Exception {
    var transport=mock(DelegatedSources.class);
    bindTransport(d,transport);
    when(d.runtime().settings()).thenReturn(mock(org.integratedmodelling.klab.api.configuration.Settings.class));
    var boot=RuntimeService.class.getDeclaredField("federationBoot");
    boot.setAccessible(true); boot.set(d.runtime(),UUID.randomUUID().toString());
    var cursor=RuntimeService.class.getDeclaredField("lastSubscription");
    cursor.setAccessible(true); cursor.set(d.runtime(),"");
    var composed=new TwinComposition.Source("A",parent,List.of(),null);
    var request=new TwinComposition(1,UUID.randomUUID(),composed,left).onHost("D");
    var id=d.runtime().composeContexts(request,viewer).contextId();
    var cut=d.runtime().compositionOutcome(request.requestId(),viewer);
    var origins=d.graph().compositions().origins(Neo4jSourceExport.principal(viewer),request.requestId());
    boolean external=PARTNER.principal().equals(Neo4jSourceExport.principal(viewer));
    assertEquals(external ? List.of(composed,left) :
        List.of(left,right,new TwinComposition.Source("D",context,List.of(),null),composed),origins);
    if (external) assertTrue(rows(db,"MATCH (n:KlabProjectedObservation {observable:'terrain:Elevation'}) RETURN n").isEmpty());
    var grant=UUID.randomUUID();
    var policies=new HashMap<List<String>,TwinDelegation.Policy>();
    java.util.function.Function<String,Host> provider=host -> switch(host) {
      case "A" -> upstream.current;
      case "B" -> b;
      case "D" -> d;
      default -> throw new AssertionError(host);
    };
    for (int i=0;i<origins.size();i++) {
      var source=origins.get(i);
      var pin=cut.sources().get(i);
      var permissions=source.equals(left) || source.equals(composed) ?
          Set.of(TwinDelegation.Permission.HEADERS,TwinDelegation.Permission.VALUES,TwinDelegation.Permission.HISTORY,
              TwinDelegation.Permission.PROVENANCE,TwinDelegation.Permission.RETAIN,TwinDelegation.Permission.DERIVE)
          : Set.of(TwinDelegation.Permission.HEADERS);
      var selection=new TwinDelegation.Selection(source,pin.twin(),pin.generation(),permissions);
      long focus=initial.evidence().admission().focus();
      var participant=source.equals(composed) ? new SourceValues.Participant(focus,parent+"."+focus,"water:Catchment")
          : new SourceValues.Participant(9,"sites:station-1","water:Catchment");
      var policy=new TwinDelegation.Policy(grant,viewer.authenticatedIssuer(),viewer.getUser().getUsername(),"D",id,
          System.currentTimeMillis()+7_200_000,selection,
          permissions.size()>1 ? List.of(new TwinDelegation.BearerDeclaration(participant,site)) : List.of());
      // D's two providers consent to publishing D's calculation to the mapping service.
      // This cannot substitute for consent further upstream, on the depth producer's grant.
      if (!memberships.get().isEmpty())
        policy=new TwinDelegation.Policy(grant,REGIONAL,"D",id,policy.expires(),selection,policy.bearers(),List.of(MAPS));
      else if (external) policy=policy.withPublishTo(List.of(MAPPING));
      provider.apply(source.runtimeId()).runtime().setSourcePolicy(source.contextId(),grant,policy,
          source.equals(composed) ? compositionOwner : sourceOwner);
      policies.put(List.of(source.runtimeId(),source.contextId()),policy);
    }
    doAnswer(call -> {
      String host=call.getArgument(0);
      TwinDelegation.Authorization check=call.getArgument(1);
      assertEquals(grant,check.grant());
      assertEquals(id,check.context());
      var proof=downstreamDecision(policies.get(List.of(host,check.sourceContext())),check.permission());
      provider.apply(host).runtime().checkPublicationPolicy(proof,check.recipient());
      return proof;
    }).when(transport).check(anyString(),any());
    java.util.function.Function<SourceExport.Request,SourceExport.Reply> follow=operation -> {
      var source=operation.source();
      var proof=downstreamDecision(policies.get(List.of(source.runtimeId(),source.contextId())),TwinDelegation.Permission.HEADERS);
      return provider.apply(source.runtimeId()).runtime().exportDelegated(operation,proof);
    };
    doReturn(follow).when(transport).exchange(id,grant);
    var reads=new AtomicInteger();
    doAnswer(call -> {
      SourceValues.Request part=call.getArgument(2);
      var source=part.source();
      reads.incrementAndGet();
      return provider.apply(source.runtimeId()).runtime().readDelegatedValues(part,call.getArgument(3),() ->
          transport.check(source.runtimeId(),new TwinDelegation.Authorization(grant,id,source.contextId(),TwinDelegation.Permission.VALUES)));
    }).when(transport).values(eq(id),eq(grant),any(),anyLong());
    doAnswer(call -> {
      SourceValues.Revision part=call.getArgument(2);
      var source=part.source();
      var evidence=new TwinDelegation.Provenance(grant,id,part,call.getArgument(3),call.getArgument(4));
      return provider.apply(source.runtimeId()).runtime().readDelegatedEvidence(evidence,
          transport.check(source.runtimeId(),new TwinDelegation.Authorization(grant,id,source.contextId(),TwinDelegation.Permission.PROVENANCE)));
    }).when(transport).evidence(eq(id),eq(grant),any(),nullable(SourceValues.AuthorityIdentity.class),anyLong());
    var model=new TwinDelegation.Dependency(TwinDelegation.Kind.MODEL,"resources","hydrology.bed","b".repeat(64));
    var science=installModel(d,transport,id,model,site,"hydrology:BedHeight","surface - depth","surface","depth",
        new String[]{"hydrology:WaterLevel","hydrology:Depth"},new String[]{"m","m"});
    viewer.addService(science.reasoner());
    var active=d.runtime().bindCompositionDependencies(request.requestId(),new TwinDelegation.Binding(grant,List.of(model,site.authority())),viewer);
    var projected=rows(db,"""
        MATCH (o:KlabProjectedObservation) WHERE o.observable IN ['hydrology:WaterLevel','hydrology:Depth']
        RETURN o.id AS id,o.observable AS meaning,o.storageRevision AS head ORDER BY meaning DESC
        """);
    assertEquals(2,projected.size());
    var surface=projected.getFirst();
    var depth=projected.getLast();
    assertEquals(initial.revision(),depth.get("head"));
    var inputs=new SourceValues.Inputs(active.projectionRevision(),List.of(
        new SourceValues.Port("surface",(long)surface.get("id"),(String)surface.get("head")),
        new SourceValues.Port("depth",(long)depth.get("id"),(String)depth.get("head"))),site,model);
    var output=new SourceValues.Output(UUID.randomUUID(),new SourceValues.Calculation(inputs,0,0,2));
    d.runtime().publishCompositionResult(request.requestId(),output,viewer);
    assertEquals(2,reads.get());
    return new Downstream(d,viewer,request.requestId(),output.key(),reads,db);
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
    return follower(a,b,policies,contextId,grant,polls,null);
  }

  private FixedHostCompositions.Sources follower(Host a,Host b,Map<String,TwinDelegation.Policy> policies,
                                                String contextId,UUID grant,AtomicInteger polls,Host d) {
    return (composition,storedGrant) -> {
      assertEquals(contextId,composition);
      assertEquals(grant,storedGrant);
      return req -> {
        String host = req.source().runtimeId();
        var policy = policies.get(host);
        var decision = new TwinDelegation.Decision(grant,policy.issuer(),policy.subject(),policy.host(),composition,
            policy.expires(),policy.selection(),TwinDelegation.Permission.HEADERS,List.of());
        if (req.operation() == SourceExport.Operation.CHANGES) polls.incrementAndGet();
        return (host.equals("A") ? a : host.equals("B") ? b : d).graph().delegatedExport(req,decision);
      };
    };
  }

  private static Map<String,Object> stormHeader(EmbeddedBindingGraph graph, boolean collective) {
    var concept = new org.integratedmodelling.common.knowledge.ConceptImpl();
    concept.setName("Storm");
    concept.setUrn("weather:Storm");
    concept.getType().add(org.integratedmodelling.klab.api.knowledge.SemanticType.EVENT);
    concept.setCollective(collective);
    var observable = (org.integratedmodelling.common.knowledge.ObservableImpl)
        org.integratedmodelling.common.knowledge.ObservableImpl.promote(concept,null);
    observable.setDescriptionType(org.integratedmodelling.klab.api.knowledge.Contextualization.ACKNOWLEDGEMENT);
    var storm = new org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl();
    storm.setName("Storm");
    storm.setObservable(observable);
    storm.setResolvedCoverage(1.0);
    var fields = graph.asParameters(storm);
    fields.keySet().retainAll(ProjectionRecords.NODE_FIELDS);
    assertEquals(!collective, fields.get("individualEvent"));
    return fields;
  }

  private static void transition(Host host, String path, Scheduler.Event.Boundary phase, boolean rollback) throws java.io.IOException {
    var storm = new ObservedEvent(10,"weather:Storm","Storm",1000,2000,path,phase);
    long at = phase == Scheduler.Event.Boundary.START ? storm.start() : storm.end();
    var journal = new SchedulerJournal(2,"observed:10:" + phase,null,Scheduler.Event.Type.EVENT,
        at,at,"observed:10","modeled-storm",path,at,List.of(),false,storm);
    try (var tx=host.graph().createTransaction(mock(ContextScope.class))) {
      tx.publishEventBoundaries(List.of(journal));
      if (rollback) tx.fail(new IllegalStateException("rolled back storm"));
    }
  }

  @Test void stormPhasesFollowItsPathAcrossRemoteLeavesNestedViewsAndRestart() throws Exception {
    org.integratedmodelling.klab.configuration.ServiceConfiguration.injectInstantiators();
    String shape="S2(1,1){proj=EPSG:4326,shape=EPSG:4326 POLYGON ((";
    String path="T0(1){ttype=PHYSICAL,tstart=1000,tend=2000}"+shape+"0 0&comma;0 4&comma;4 0&comma;0 0))}";
    String inside=shape+"1 1&comma;1 2&comma;2 1&comma;1 1))}";
    // Inside the envelope, outside the actual storm.
    String outside=shape+"3 3&comma;3 4&comma;4 3&comma;3 3))}";
    String both="@event:[BOTH,0]weather:Storm";
    String begin="@event:[START,0]weather:Storm", end="@event:[END,0]weather:Storm";
    var keys=List.of(both,begin,end,ContextEvent.BOUNDARY);
    String pending="""
        MATCH (b:ObservationBehavior)-[r:PENDING_EVENT]->(e:ContextEvent)
        RETURN b.observationId AS site,e.data AS data,e.geometry AS path,e.type AS type,[k IN r.keys | k] AS keys,
          e.subject AS subject ORDER BY e.sequence,site
        """;
    try (var first=new RestartableHost(temp.resolve("A")); var second=start(temp.resolve("B"));
         var third=start(temp.resolve("D")); var b=new SourcePeer(host(second,"B",r -> {}));
         var d=new SourcePeer(host(third,"D",r -> {}))) {
      var db=first.defaultDatabaseService();
      var remote=second.defaultDatabaseService();
      seed(remote,"B"); seed(third.defaultDatabaseService(),"D");
      var a=first.current;
      var viewer=caller(a,b.client,"issuer");
      viewer.addService(d.client);
      var extra=new TwinComposition.Source("D",context,List.of(),null);
      var inputs=new TwinComposition(2,UUID.randomUUID(),right,extra).onHost("A");
      var pair=a.runtime().composeContexts(inputs,viewer);
      assertEquals("A",pair.runtimeId());
      var nested=new TwinComposition(4,UUID.randomUUID(),right,
          new TwinComposition.Source("A",pair.contextId(),List.of(),null),List.of(extra)).onHost("A");
      var deep=a.runtime().composeContexts(nested,viewer);
      db.executeTransactionally("""
          MATCH (c:KlabComposition {context:$source})
          CREATE (p:Context:TemplateBase {id:'weather',ownerAccount:c.principal,deploymentSource:'{}',templateLive:true}),
            (:Context {id:'private',ownerAccount:c.principal,agentEventTypes:$keys,templateParentId:'weather'})-[:INHERITS]->(p)
          WITH c UNWIND [101,102,103,104] AS id
          CREATE (o:Observation {id:id,ownerContextId:'private'})-[:PERCEIVES_GEOMETRY]->
              (:Geometry {definition:CASE WHEN id IN [102,104] THEN $outside ELSE $inside END}),
            (o)-[:HAS_GEOMETRY]->(:Geometry {definition:$inside}),
            (:ObservationBehavior {ownerContextId:'private',observationId:id,state:'SUSPENDED',
              kind:CASE WHEN id=104 THEN 'TASK' ELSE 'BEHAVIOR' END,activeHandlers:$keys,monitorHandlers:[$both]})
          """,Map.of("source",deep.contextId(),"inside",inside,"outside",outside,"keys",keys,"both",both));
      for (var destination:List.of(pair,deep))
        a.runtime().watchComposition("weather",destination.contextId(),true,viewer);

      remote.executeTransactionally("""
          CREATE (s:Observation {ownerContextId:$ctx,id:10,privateData:'secret'})-[:HAS_GEOMETRY]->(:Geometry {definition:$path})
          SET s += $storm
          """, Map.of("ctx",context,"path",path,"storm",stormHeader(b.host.graph(),false)));
      transition(b.host,path,Scheduler.Event.Boundary.START,true);
      a.runtime().refreshComposition(nested.requestId(),viewer);
      assertTrue(rows(db,pending).isEmpty(),"Neither forecast bounds nor rolled back starts fire");
      pages.set(0); bytes.set(0);
      transition(b.host,path,Scheduler.Event.Boundary.START,false);
      a.runtime().refreshComposition(nested.requestId(),viewer);
      var started=rows(db,pending);
      assertEquals(List.of(101L,103L,104L,101L,103L,104L),started.stream().map(r->r.get("site")).toList());
      assertEquals(List.of(both,begin),started.getFirst().get("keys"));
      assertEquals(List.of(ContextEvent.BOUNDARY),started.getLast().get("keys"));
      assertEquals(path,started.getFirst().get("path"));
      var start=ContextEventJournal.fields((String)started.getFirst().get("data"));
      assertEquals("START",start.get("phase"));
      assertEquals(1000,((Number)start.get("modelTime")).longValue());
      assertFalse(start.toString().contains("secret"));
      assertEquals(start.get("sourcePhaseId"),
          ContextEventJournal.fields((String)started.getLast().get("data")).get("boundaryId"));
      System.out.printf("Remote storm start: %d pages, %d JSON bytes, %d pending deliveries%n",
          pages.get(),bytes.get(),started.size());

      db.executeTransactionally("""
          MATCH (:Observation {id:103})-[:PERCEIVES_GEOMETRY]->(g) SET g.definition=$outside
          """,Map.of("outside",outside));
      first.close();
      transition(b.host,path,Scheduler.Event.Boundary.END,false);
      var reopened=first.reopen();
      var active=caller(reopened,b.client,"issuer");
      active.addService(d.client);
      db=first.defaultDatabaseService();
      assertEquals(started,rows(db,pending),"Pending phases survive disk restart");
      assertEquals(pair,reopened.runtime().composeContexts(inputs,active));
      assertEquals(deep,reopened.runtime().composeContexts(nested,active));
      reopened.runtime().refreshComposition(nested.requestId(),active);
      reopened.runtime().refreshComposition(inputs.requestId(),active);
      var delivered=rows(db,pending);
      assertEquals(10,delivered.size(),"END reaches two recipients through exactly one route each");
      assertEquals(List.of(101L,104L,101L,104L),delivered.subList(6,10).stream().map(r->r.get("site")).toList());
      var last=delivered.get(6);
      assertEquals(List.of(both,end),last.get("keys"));
      var finish=ContextEventJournal.fields((String)last.get("data"));
      assertEquals("END",finish.get("phase"));
      assertEquals(2000,((Number)finish.get("modelTime")).longValue());
      assertEquals(start.get("sourceEventId"),finish.get("sourceEventId"));
      assertNotEquals(start.get("sourcePhaseId"),finish.get("sourcePhaseId"));
      assertEquals(started.getFirst().get("subject"),last.get("subject"));
      assertEquals(2,rows(db,"MATCH (r:KlabEventReceipt) RETURN r").size());
      pages.set(0); bytes.set(0);
      reopened.runtime().refreshComposition(nested.requestId(),active);
      assertEquals(delivered,rows(db,pending));
      assertEquals(2,pages.get(),"One quiet check per distinct leaf");
      System.out.printf("Remote storm idle: %d pages, %d JSON bytes, no new deliveries%n",pages.get(),bytes.get());
    }
  }

  @Test void observedStormCrossesNestedCutsAndSandboxOnceDespiteRestartAndDiamond() throws Exception {
    var disconnect=new AtomicBoolean();
    var pages=new AtomicInteger();
    try (var first=new RestartableHost(temp.resolve("A")); var second=start(temp.resolve("B"));
         var third=start(temp.resolve("D")); var b=new SourcePeer(host(second,"B",r -> {
           if (disconnect.get() && r.operation()==SourceExport.Operation.CHANGES && pages.incrementAndGet()==2)
             throw new InterruptedImport();
         })); var d=new SourcePeer(host(third,"D",r -> {}))) {
      var db=first.defaultDatabaseService();
      var remote=second.defaultDatabaseService();
      seed(db,"A"); seed(remote,"B"); seed(third.defaultDatabaseService(),"D");
      var owner=caller(first.current,b.host.runtime(),"issuer","provider");
      for (var database:List.of(db,remote,third.defaultDatabaseService()))
        database.executeTransactionally("MATCH (c:Context) SET c.ownerAccount=$owner",
            Map.of("owner",Neo4jSourceExport.principal(owner)));
      String observed="""
          CREATE (:Observation {ownerContextId:$ctx,id:$id,semantictype:'EVENT',type:'EVENT',
            observable:'weather:Storm',individualEvent:true,resolvedCoverage:1.0,privateData:'secret'})
          """;
      remote.executeTransactionally(observed,Map.of("ctx",context,"id",6));
      var a=first.current;
      var viewer=caller(a,b.client,"issuer");
      viewer.addService(d.client);
      var pair=a.runtime().composeContexts(request,viewer);
      var nested=new TwinComposition(2,UUID.randomUUID(),new TwinComposition.Source("A",pair.contextId(),List.of(),null),
          new TwinComposition.Source("D",context,List.of(),null));
      var deep=a.runtime().composeContexts(nested,viewer);
      db.executeTransactionally("""
          MATCH (c:KlabComposition {context:$source})
          CREATE (p:Context:TemplateBase {id:'weather',ownerAccount:c.principal,deploymentSource:'{}',templateLive:true})
          WITH c,p UNWIND ['private','other'] AS child
          CREATE (n:Context {id:child,ownerAccount:CASE child WHEN 'private' THEN c.principal ELSE 'another' END,
              agentEventTypes:['@event:weather:Storm'],templateParentId:'weather'})-[:INHERITS]->(p),
            (:ContextBehavior {ownerContextId:child,kind:'BEHAVIOR',authority:n.ownerAccount,state:'SUSPENDED',
              activeHandlers:['@event:weather:Storm']})
          """,Map.of("source",deep.contextId()));
      for (var destination:List.of(pair,deep))
        a.runtime().watchComposition("weather",destination.contextId(),true,viewer);
      String delivered="""
          MATCH (:ContextBehavior)-[:PENDING_EVENT]->(e:ContextEvent)
          RETURN e.ownerContextId AS owner,e.data AS data,e.type AS type,e.eventId AS id
          """;
      assertTrue(rows(db,delivered).isEmpty());
      remote.executeTransactionally("""
          CREATE (s:Observation {ownerContextId:$ctx,id:10,privateData:'secret'}),
                 (:Observation {ownerContextId:$ctx,id:11,semantictype:'SUBJECT',type:'OBJECT',observable:'weather:Gauge'}),
                 (g:Observation {ownerContextId:$ctx,id:12})
          SET s += $storm, g += $collection
          """,Map.of("ctx",context,"storm",stormHeader(b.host.graph(),false),"collection",stormHeader(b.host.graph(),true)));
      disconnect.set(true);
      assertThrows(Utils.Http.Client.RequestFailure.class,() -> a.runtime().refreshComposition(nested.requestId(),viewer));
      assertEquals(2,pages.get());
      assertTrue(rows(db,delivered).isEmpty(),"Do not expose a partial transaction");
      disconnect.set(false);
      var reopened=first.reopen();
      var active=caller(reopened,b.client,"issuer");
      active.addService(d.client);
      var next=reopened.runtime().refreshComposition(nested.requestId(),active);
      var result=rows(first.defaultDatabaseService(),delivered);
      assertEquals(1,result.size());
      assertEquals("private",result.getFirst().get("owner"));
      assertEquals("RESOLVED_EVENT",result.getFirst().get("type"));
      var payload=ContextEventJournal.fields((String)result.getFirst().get("data"));
      assertEquals("weather:Storm",payload.get("observableUrn"));
      assertEquals("REGISTERED",payload.get("phase"));
      assertEquals(deep.contextId(),payload.get("sourceContextId"));
      assertEquals(next.projectionRevision(),((Number)payload.get("sourceRevision")).longValue());
      assertEquals(10,((Number)payload.get("originId")).longValue());
      assertFalse(payload.toString().contains("secret"));
      remote.executeTransactionally("MATCH (o:Observation) WHERE o.id IN [6,10] SET o.name='revised'");
      reopened.runtime().refreshComposition(request.requestId(),active);
      reopened.runtime().refreshComposition(nested.requestId(),active);
      assertEquals(result,rows(first.defaultDatabaseService(),delivered),"One registration per origin and recipient");
      assertEquals(1,rows(first.defaultDatabaseService(),"MATCH (r:KlabEventReceipt) RETURN r").size());
      // Re-enroll the flattened route for autonomous replay. The intermediate pair grants nothing.
      var grant=UUID.randomUUID();
      var policies=new HashMap<String,TwinDelegation.Policy>();
      var coordinator=reopened.graph().compositions().onHost("A");
      var principal=Neo4jSourceExport.principal(active);
      var selected=coordinator.nativeSources(principal,nested.requestId());
      assertEquals(List.of(left,right,nested.right()),selected);
      var hosts=List.of(reopened,b.host,d.host);
      var cut=coordinator.outcome(principal,nested.requestId());
      for (int i=0;i<selected.size();i++) {
        var source=selected.get(i);
        var origin=cut.sources().get(i);
        var selection=new TwinDelegation.Selection(source,origin.twin(),origin.generation(),
            source.equals(right) ? Set.of(TwinDelegation.Permission.HEADERS,TwinDelegation.Permission.EVENTS)
                : Set.of(TwinDelegation.Permission.HEADERS));
        var policy=new TwinDelegation.Policy(grant,"issuer","alice","A",deep.contextId(),
            System.currentTimeMillis()+300_000,selection);
        hosts.get(i).graph().setSourcePolicy(context,grant,policy,owner);
        policies.put(source.runtimeId(),policy);
      }
      // Both independent decisions are required. The source binds its selection to the open lease.
      for (var peer:List.of(b,d)) {
        var policy=policies.get(peer.host.runtime().serviceId());
        var base=policy.selection();
        var withEvents=new TwinDelegation.Selection(base.source(),base.twin(),base.generation(),
            Set.of(TwinDelegation.Permission.HEADERS,TwinDelegation.Permission.EVENTS));
        var allowed=new TwinDelegation.Decision(grant,policy.issuer(),policy.subject(),policy.host(),policy.context(),
            policy.expires(),withEvents,TwinDelegation.Permission.HEADERS,List.of());
        var lease=peer.host.graph().delegatedExport(SourceExport.Request.openEvents(base.source()),allowed);
        assertEquals(peer==b ? SourceExport.EVENT_PROFILE : SourceExport.PROFILE,lease.profile().name());
        if (peer==b) {
          var narrower=new TwinDelegation.Decision(grant,policy.issuer(),policy.subject(),policy.host(),policy.context(),
              policy.expires(),new TwinDelegation.Selection(base.source(),base.twin(),base.generation(),
                  Set.of(TwinDelegation.Permission.HEADERS)),TwinDelegation.Permission.HEADERS,List.of());
          var read=lease.resume(SourceExport.Operation.SNAPSHOT,lease.grant().snapshot(),2);
          assertEquals(SourceExport.Reason.FORBIDDEN,
              assertThrows(SourceExport.Failure.class,()->peer.host.graph().delegatedExport(read,narrower)).reason);
        }
        peer.host.graph().delegatedExport(lease.resume(SourceExport.Operation.RELEASE,null,0),allowed);
      }
      var client=sourceDecisions(() -> reopened,b.host,policies,grant,d.host);
      var polls=new AtomicInteger();
      var sources=follower(reopened,b.host,policies,deep.contextId(),grant,polls,d.host);
      doReturn(sources.open(deep.contextId(),grant)).when(client).exchange(deep.contextId(),grant);
      reopened.runtime().bindCompositionDependencies(nested.requestId(),new TwinDelegation.Binding(grant,List.of()),active);
      assertEquals(result,rows(first.defaultDatabaseService(),delivered),"Reenrollment baselines stay quiet");
      remote.executeTransactionally(observed,Map.of("ctx",context,"id",13));
      polls.set(0);
      coordinator.follow("",8,sources);
      assertEquals(3,polls.get(),"One replay cursor per native leaf");
      assertEquals(2,rows(first.defaultDatabaseService(),delivered).size());
      // A slow follower can receive both transitions for the same key on a single page.
      first.defaultDatabaseService().executeTransactionally("""
          MATCH (c:Context {id:'private'}),(b:ContextBehavior {ownerContextId:'private'})
          SET c.agentEventTypes=$keys,b.activeHandlers=$keys
          """,Map.of("keys",List.of("@event:weather:Storm","@event:[BOTH,0]weather:Storm")));
      transition(b.host,"1",Scheduler.Event.Boundary.START,false);
      transition(b.host,"1",Scheduler.Event.Boundary.END,false);
      polls.set(0);
      coordinator.follow("",8,sources);
      assertEquals(3,polls.get(),"Both boundaries share one replay page");
      var caughtUp=rows(first.defaultDatabaseService(),delivered+" ORDER BY e.sequence");
      assertEquals(List.of("REGISTERED","REGISTERED","START","END"),caughtUp.stream()
          .map(row -> ContextEventJournal.fields((String)row.get("data")).get("phase")).toList());
      assertEquals(payload.get("sourceEventId"),
          ContextEventJournal.fields((String)caughtUp.getLast().get("data")).get("sourceEventId"));
      // An expired cursor cannot be repaired with a quiet baseline for a semantic watcher.
      var expired=assertThrows(SourceExport.Failure.class, () -> coordinator.refresh(principal,
          request.requestId(), (id,key) -> operation -> { throw new SourceExport.Failure(SourceExport.Reason.EXPIRED); }));
      assertEquals(SourceExport.Reason.EXPIRED,expired.reason);
      assertEquals(1,rows(first.defaultDatabaseService(),
          "MATCH (c:KlabComposition {followStatus:'DEGRADED'}) WHERE c.historyGap IS NOT NULL RETURN c.context").size());
      reopened.runtime().deleteComposition(request.requestId(),active);
      remote.executeTransactionally(observed,Map.of("ctx",context,"id",14));
      coordinator.follow("",8,sources);
      assertEquals(caughtUp,rows(first.defaultDatabaseService(),delivered+" ORDER BY e.sequence"),"A withdrawn ancestor stops delivery");
    }
  }

  @Test void linkRulesFilterSnapshotAndReplayAndRotateOnlyTheAffectedReadersLease() throws Exception {
    try (var first=new RestartableHost(temp.resolve("A"))) {
      var a=first.current;
      var db=first.defaultDatabaseService();
      seed(db,"A");
      var owner=caller(a,a.runtime(),"issuer","provider");
      var viewer=caller(a,a.runtime(),"issuer");
      var other=caller(a,a.runtime(),"untrusted");
      db.executeTransactionally("MATCH (c:Context) SET c.ownerAccount=$owner,c.rights='alice,regional'",
          Map.of("owner",Neo4jSourceExport.principal(owner)));
      assertEquals(new TwinLinkPolicy(0,List.of()),a.runtime().twinLinks(context,owner));
      var old=a.runtime().exportSource(SourceExport.Request.open(left),viewer);
      var reader=new TwinLinkPolicy.Account("issuer","alice");
      long expiry=System.currentTimeMillis()+3_600_000;
      var headers=Set.of(TwinDelegation.Permission.HEADERS);
      var rule=new TwinLinkPolicy.Rule(reader,expiry,TwinLinkPolicy.Exposure.PUBLISHED,headers,List.of(2L));
      var policy=new TwinLinkPolicy(0,List.of(rule));
      assertThrows(SourceExport.Failure.class,()->a.runtime().setTwinLinks(context,policy,viewer));
      assertThrows(SourceExport.Failure.class,()->a.runtime().twinLinks(context,other));
      var installed=a.runtime().setTwinLinks(context,policy,owner);
      assertEquals(1,installed.revision());
      assertThrows(TwinComposition.Conflict.class,()->a.runtime().setTwinLinks(context,policy,owner));
      assertThrows(SourceExport.Failure.class,()->a.runtime().exportSource(old.resume(SourceExport.Operation.CHECK,null,0),viewer));
      assertThrows(SourceExport.Failure.class,()->a.runtime().exportSource(SourceExport.Request.open(left),other));
      var lease=a.runtime().exportSource(SourceExport.Request.openEvents(left),viewer);
      assertEquals(SourceExport.PROFILE,lease.profile().name());
      var snapshot=a.runtime().exportSource(lease.resume(SourceExport.Operation.SNAPSHOT,lease.grant().snapshot(),64),viewer);
      assertEquals(List.of("o:2"),snapshot.page().records().stream().map(SourceExport.Entry::key).toList());
      var request=new TwinDelegation.Selection(left,lease.twin(),lease.generation(),
          Set.of(TwinDelegation.Permission.HEADERS,TwinDelegation.Permission.VALUES));
      var excessive=new TwinDelegation.Policy(UUID.randomUUID(),"issuer","alice","other","downstream",expiry-1,request);
      assertThrows(SourceExport.Failure.class,()->a.runtime().setSourcePolicy(context,excessive.grant(),excessive,owner));
      db.executeTransactionally("""
          MATCH (q:Observation) SET q.name=q.name+' changed'
          CREATE (:Observation {id:100+q.id,ownerContextId:$ctx,name:'secret'})
          """,Map.of("ctx",context));
      var reopened=first.reopen();
      var again=caller(reopened,reopened.runtime(),"issuer");
      var admin=caller(reopened,reopened.runtime(),"issuer","provider");
      assertEquals(installed,reopened.runtime().twinLinks(context,admin));
      var next=reopened.runtime().exportSource(lease.resume(SourceExport.Operation.CHANGES,lease.grant().changesStart(),64),again);
      assertEquals(List.of("o:2"),next.page().records().stream().map(SourceExport.Entry::key).toList());
      assertEquals("A2 changed",next.page().records().getFirst().record().properties().get("name"));
      var partner=new TwinLinkPolicy.Rule(PARTNER,expiry,TwinLinkPolicy.Exposure.PUBLISHED,headers,List.of(1L));
      var both=reopened.runtime().setTwinLinks(context,new TwinLinkPolicy(1,List.of(partner,rule)),admin);
      var check=lease.resume(SourceExport.Operation.CHECK,null,0);
      assertEquals(lease.grant().lease(),reopened.runtime().exportSource(check,again).grant().lease());
      assertEquals(both,reopened.runtime().setTwinLinks(context,both,admin));
      reopened.runtime().setTwinLinks(context,new TwinLinkPolicy(both.revision(),List.of()),admin);
      assertThrows(SourceExport.Failure.class,()->reopened.runtime().exportSource(check,again));
      assertThrows(SourceExport.Failure.class,()->reopened.runtime().exportSource(SourceExport.Request.open(left),again));
      assertNotNull(reopened.runtime().exportSource(SourceExport.Request.open(left),admin).grant());
    }
  }

  @Test void groupLinksUseFreshIssuerClaimsAndKeepEachMembersCursorPrivate() throws Exception {
    try (var first=new RestartableHost(temp.resolve("A"))) {
      var a=first.current;
      var db=first.defaultDatabaseService();
      seed(db,"A");
      var admin=caller(a,a.runtime(),"issuer","provider");
      db.executeTransactionally("MATCH (c:Context) SET c.ownerAccount=$owner,c.rights='REGIONAL,alice,bob'",
          Map.of("owner",Neo4jSourceExport.principal(admin)));
      var alice=caller(a,a.runtime(),PARTNER.issuer());
      when(alice.getUser().getGroups()).thenReturn(groups(List.of("REGIONAL")));
      var bob=caller(a,a.runtime(),PARTNER.issuer(),"bob");
      var ttl=System.currentTimeMillis()+3_600_000;
      var headers=Set.of(TwinDelegation.Permission.HEADERS);
      var group=new TwinLinkPolicy.Rule(REGIONAL,ttl,TwinLinkPolicy.Exposure.PUBLISHED,headers,List.of(2L));
      var overlap=new TwinLinkPolicy.Rule(DEPTH,ttl,TwinLinkPolicy.Exposure.PUBLISHED,headers,List.of(1L));
      var rules=a.runtime().setTwinLinks(context,new TwinLinkPolicy(0,List.of(group,overlap)),admin);
      var open=SourceExport.Request.open(left);
      assertThrows(SourceExport.Failure.class,()->a.runtime().exportSource(open,credential(alice,PARTNER.issuer())));
      assertThrows(SourceExport.Failure.class,()->a.runtime().exportSource(open,credential(bob,"another","REGIONAL")));
      assertThrows(SourceExport.Failure.class,()->a.runtime().exportSource(open,credential(bob,PARTNER.issuer(),"regional")));
      var one=credential(alice,PARTNER.issuer(),"REGIONAL");
      var two=credential(bob,PARTNER.issuer(),"REGIONAL");
      var lease=a.runtime().exportSource(open,one);
      var next=lease.resume(SourceExport.Operation.SNAPSHOT,lease.grant().snapshot(),64);
      assertThrows(SourceExport.Failure.class,()->a.runtime().exportSource(next,two));
      assertNotNull(a.runtime().exportSource(open,two).grant());
      var ambiguous=credential(bob,PARTNER.issuer(),"DEPTH","REGIONAL");
      assertThrows(SourceExport.Failure.class,()->a.runtime().exportSource(open,ambiguous));
      var personal=new TwinLinkPolicy.Rule(new TwinLinkPolicy.Account(PARTNER.issuer(),"bob"),ttl,
          TwinLinkPolicy.Exposure.PUBLISHED,headers,List.of(1L));
      a.runtime().setTwinLinks(context,new TwinLinkPolicy(rules.revision(),List.of(personal,overlap,group)),admin);
      var exception=a.runtime().exportSource(open,ambiguous);
      var selected=a.runtime().exportSource(exception.resume(SourceExport.Operation.SNAPSHOT,exception.grant().snapshot(),64),ambiguous);
      assertEquals(List.of("o:1"),selected.page().records().stream().map(SourceExport.Entry::key).toList());
      var reopened=first.reopen();
      var cached=caller(reopened,reopened.runtime(),PARTNER.issuer());
      when(cached.getUser().getGroups()).thenReturn(groups(List.of("REGIONAL")));
      var removed=credential(cached,PARTNER.issuer());
      assertThrows(SourceExport.Failure.class,()->reopened.runtime().exportSource(next,removed));
      var renewed=credential(cached,PARTNER.issuer(),"REGIONAL");
      var snapshot=reopened.runtime().exportSource(next,renewed);
      assertEquals(List.of("o:2"),snapshot.page().records().stream().map(SourceExport.Entry::key).toList());
      first.defaultDatabaseService().executeTransactionally("MATCH (c:Context) SET c.rights='REGIONAL'");
      // A cached group cannot satisfy the ordinary ACL even when a personal link rule exists.
      var existing=caller(reopened,reopened.runtime(),PARTNER.issuer(),"bob");
      when(existing.getUser().getGroups()).thenReturn(groups(List.of("REGIONAL")));
      assertThrows(SourceExport.Failure.class,()->reopened.runtime().exportSource(open,credential(existing,PARTNER.issuer())));
      assertNotNull(reopened.runtime().exportSource(open,credential(existing,PARTNER.issuer(),"REGIONAL")).grant());
    }
  }

  @Test void partnerFollowsOnlyApprovedOriginalEventsThroughALocalOrRemoteParent() throws Exception {
    followPartnerEvents(false);
  }

  @Test void groupMemberFollowsAStormThroughLocalAndRemotePublishersAcrossRestart() throws Exception {
    followPartnerEvents(true);
  }

  private void followPartnerEvents(boolean byGroup) throws Exception {
    org.integratedmodelling.klab.configuration.ServiceConfiguration.injectInstantiators();
    var member=byGroup ? REGIONAL : PARTNER;
    var claims=byGroup ? List.of("REGIONAL") : List.<String>of();
    try (var first=new RestartableHost(temp.resolve("A")); var second=start(temp.resolve("B"));
         var third=start(temp.resolve("D")); var b=new SourcePeer(host(second,"B",r -> {}),PARTNER.issuer(),PARTNER.subject(),claims);
         var d=new SourcePeer(host(third,"D",r -> {}),PARTNER.issuer(),PARTNER.subject()); var localPeer=new SourcePeer(d.host)) {
      var weather=second.defaultDatabaseService();
      seed(weather,"B"); seed(third.defaultDatabaseService(),"D");
      var admin=caller(b.host,localPeer.client,"issuer","provider");
      weather.executeTransactionally("MATCH (c:Context) SET c.ownerAccount=$owner,c.rights='alice,regional'",
          Map.of("owner",Neo4jSourceExport.principal(admin)));
      third.defaultDatabaseService().executeTransactionally("MATCH (c:Context) SET c.rights='alice,regional'");
      var gauges=new TwinComposition.Source("D",context,List.of(),null);
      var creator=caller(b.host,localPeer.client,"issuer");
      var header=Set.of(TwinDelegation.Permission.HEADERS);
      long expiry=System.currentTimeMillis()+3_600_000;
      var alice=new TwinLinkPolicy.Rule(new TwinLinkPolicy.Account("issuer","alice"),expiry,
          TwinLinkPolicy.Exposure.PUBLISHED,header,List.of());
      b.host.runtime().setTwinLinks(context,new TwinLinkPolicy(0,List.of(alice)),admin);
      var west=b.host.runtime().composeContexts(new TwinComposition(2,UUID.randomUUID(),right,gauges),creator);
      var parent=new TwinComposition.Source("B",west.contextId(),List.of(),null);
      var route=new TwinLinkPolicy.Rule(member,expiry,TwinLinkPolicy.Exposure.WITH_INPUTS,header,List.of());
      b.host.runtime().setTwinLinks(west.contextId(),new TwinLinkPolicy(0,List.of(route)),creator);
      var viewer=caller(first.current,b.client,PARTNER.issuer(),PARTNER.subject());
      when(viewer.getUser().getGroups()).thenReturn(groups(claims));
      viewer.addService(d.client);
      var combined=new TwinComposition(2,UUID.randomUUID(),parent,gauges).onHost("A");
      // Permission to see the route gives no entitlement to read the feeds.
      assertEquals(2,b.host.runtime().exportSource(SourceExport.Request.lineage(parent),viewer).lineage().size());
      assertThrows(SourceExport.Failure.class,()->first.current.runtime().composeContexts(combined,viewer));
      var storms=new TwinLinkPolicy.Rule(member,expiry,TwinLinkPolicy.Exposure.PUBLISHED,
          Set.of(TwinDelegation.Permission.HEADERS,TwinDelegation.Permission.EVENTS),List.of(10L));
      b.host.runtime().setTwinLinks(context,new TwinLinkPolicy(1,List.of(alice,storms)),admin);
      var root=first.current.runtime().composeContexts(combined,viewer);
      var local=caller(b.host,d.client,PARTNER.issuer(),PARTNER.subject());
      when(local.getUser().getGroups()).thenReturn(groups(claims));
      var nearby=new TwinComposition(2,UUID.randomUUID(),parent,gauges);
      b.host.runtime().composeContexts(nearby,local);
      assertEquals(3,b.host.runtime().compositionOutcome(nearby.requestId(),local).sources().size());
      var db=first.defaultDatabaseService();
      db.executeTransactionally("""
          CREATE (:Context {id:'partner-alarm',ownerAccount:$owner,deploymentSource:'{}',
              agentEventTypes:['@event:[BOTH,0]weather:Storm']}),
            (:ContextBehavior {ownerContextId:'partner-alarm',kind:'BEHAVIOR',authority:$owner,
              state:'SUSPENDED',activeHandlers:['@event:[BOTH,0]weather:Storm']})
          """,Map.of("owner",PARTNER.principal()));
      first.current.runtime().watchComposition("partner-alarm",root.contextId(),true,viewer);
      String events="MATCH (:ContextBehavior)-[:PENDING_EVENT]->(e:ContextEvent) RETURN e.data AS data ORDER BY e.sequence";
      String path="S2(1,1){proj=EPSG:4326,shape=EPSG:4326 POLYGON ((0 0&comma;0 4&comma;4 0&comma;0 0))}";
      weather.executeTransactionally("""
          UNWIND [10,11] AS id
          CREATE (s:Observation {ownerContextId:$ctx,id:id})-[:HAS_GEOMETRY]->(:Geometry {definition:$path})
          SET s += $storm
          """,Map.of("ctx",context,"path",path,"storm",stormHeader(b.host.graph(),false)));
      transition(b.host,path,Scheduler.Event.Boundary.START,false);
      first.current.runtime().refreshComposition(combined.requestId(),viewer);
      assertEquals(1,rows(db,events).size());
      assertTrue(rows(db,"MATCH (n:KlabProjectedObservation {originId:11}) RETURN n.id").isEmpty());
      first.close();
      transition(b.host,path,Scheduler.Event.Boundary.END,false);
      var reopened=first.reopen();
      var after=caller(reopened,b.client,PARTNER.issuer(),PARTNER.subject());
      when(after.getUser().getGroups()).thenReturn(groups(claims));
      after.addService(d.client);
      reopened.runtime().refreshComposition(combined.requestId(),after);
      assertEquals(List.of("START","END"),rows(first.defaultDatabaseService(),events).stream()
          .map(row -> ContextEventJournal.fields((String)row.get("data")).get("phase")).toList());
      if (byGroup) {
        var removed=credential(local,PARTNER.issuer());
        assertThrows(SourceExport.Failure.class,()->b.host.runtime().compositionOutcome(nearby.requestId(),removed));
      }
      b.host.runtime().setTwinLinks(west.contextId(),new TwinLinkPolicy(1,List.of()),creator);
      assertThrows(SourceExport.Failure.class,()->reopened.runtime().compositionOutcome(combined.requestId(),after));
      assertThrows(SourceExport.Failure.class,()->b.host.runtime().compositionOutcome(nearby.requestId(),local));
    }
  }

  @Test void independentlyHostedFederationsShareOriginsAndReplayOneStormAcrossRestart() throws Exception {
    org.integratedmodelling.klab.configuration.ServiceConfiguration.injectInstantiators();
    var lookups = new AtomicInteger();
    Hook count = r -> { if (r.operation()==SourceExport.Operation.LINEAGE) lookups.incrementAndGet(); };
    try (var first=new RestartableHost(temp.resolve("A")); var second=start(temp.resolve("B"));
         var third=start(temp.resolve("D")); var b=new SourcePeer(host(second,"B",count));
         var d=new SourcePeer(host(third,"D",count))) {
      var weather=second.defaultDatabaseService();
      seed(weather,"B"); seed(third.defaultDatabaseService(),"D");
      var gauges=new TwinComposition.Source("D",context,List.of(),null);
      var west=new TwinComposition(2,UUID.randomUUID(),right,gauges);
      var east=new TwinComposition(2,UUID.randomUUID(),gauges,right);
      var ownerB=caller(b.host,d.client,"issuer");
      var ownerD=caller(d.host,b.client,"issuer");
      var bView=b.host.runtime().composeContexts(west,ownerB);
      var dView=d.host.runtime().composeContexts(east,ownerD);
      var combined=new TwinComposition(2,UUID.randomUUID(),
          new TwinComposition.Source("B",bView.contextId(),List.of(),null),
          new TwinComposition.Source("D",dView.contextId(),List.of(),null)).onHost("A");
      var other=caller(b.host,d.client,"other");
      assertThrows(SourceExport.Failure.class,()->b.host.runtime().exportSource(
          SourceExport.Request.lineage(combined.left()),other));
      var viewer=caller(first.current,b.client,"issuer");
      viewer.addService(d.client);
      lookups.set(0); opens.set(0);
      var root=first.current.runtime().composeContexts(combined,viewer);
      assertEquals(2,lookups.get());
      assertEquals(4,opens.get(),"Two native feeds and one publication stream on each independent host");
      var local=first.defaultDatabaseService();
      var leaves=first.current.graph().compositions().origins(Neo4jSourceExport.principal(viewer),combined.requestId());
      assertEquals(List.of(right,gauges,combined.left(),combined.right()),leaves);
      assertEquals(4,rows(local,"MATCH (n:KlabProjectedObservation) RETURN n.id").size());
      local.executeTransactionally("""
          MATCH (c:KlabComposition {context:$id})
          CREATE (n:Context {id:'alarm',ownerAccount:c.principal,deploymentSource:'{}',
              agentEventTypes:['@event:[BOTH,0]weather:Storm']}),
            (:ContextBehavior {ownerContextId:n.id,kind:'BEHAVIOR',authority:n.ownerAccount,
              state:'SUSPENDED',activeHandlers:n.agentEventTypes})
          """,Map.of("id",root.contextId()));
      first.current.runtime().watchComposition("alarm",root.contextId(),true,viewer);
      String events="""
          MATCH (:ContextBehavior {ownerContextId:'alarm'})-[:PENDING_EVENT]->(e:ContextEvent)
          RETURN e.data AS data,e.geometry AS path,e.subject AS id ORDER BY e.sequence
          """;
      String path="S2(1,1){proj=EPSG:4326,shape=EPSG:4326 POLYGON ((0 0&comma;0 4&comma;4 0&comma;0 0))}";
      weather.executeTransactionally("""
          CREATE (s:Observation {ownerContextId:$ctx,id:10})-[:HAS_GEOMETRY]->(:Geometry {definition:$path})
          SET s += $storm
          """,Map.of("ctx",context,"path",path,"storm",stormHeader(b.host.graph(),false)));
      transition(b.host,path,Scheduler.Event.Boundary.START,false);
      first.current.runtime().refreshComposition(combined.requestId(),viewer);
      var before=rows(local,events);
      assertEquals(1,before.size());
      first.close();
      transition(b.host,path,Scheduler.Event.Boundary.END,false);
      var reopened=first.reopen();
      var next=caller(reopened,b.client,"issuer");
      next.addService(d.client);
      assertEquals(root,reopened.runtime().composeContexts(combined,next));
      local=first.defaultDatabaseService();
      assertEquals(before,rows(local,events));
      reopened.runtime().refreshComposition(combined.requestId(),next);
      var both=rows(local,events);
      assertEquals(List.of("START","END"),both.stream()
          .map(row -> ContextEventJournal.fields((String)row.get("data")).get("phase")).toList());
      assertEquals(before.getFirst().get("id"),both.getLast().get("id"));
      assertEquals(path,both.getLast().get("path"));
      var elapsed=new long[3];
      for (int i=-1;i<elapsed.length;i++) {
        pages.set(0); bytes.set(0);
        long start=System.nanoTime();
        reopened.runtime().refreshComposition(combined.requestId(),next);
        if (i>=0) elapsed[i]=System.nanoTime()-start;
        assertEquals(4,pages.get());
      }
      Arrays.sort(elapsed);
      assertEquals(both,rows(local,events));
      assertEquals(2,lookups.get(),"Do not rediscover a saved route on retry or on each poll");
      System.out.printf("Independent diamond: 2 lineage reads, 4 distinct streams, idle %d pages, %d bytes, warm median %.2f ms (%.2f-%.2f)%n",
          pages.get(),bytes.get(),elapsed[1]/1e6,elapsed[0]/1e6,elapsed[2]/1e6);
      var placement=d.host.graph().compositions().placement();
      String principal=Neo4jSourceExport.principal(ownerD);
      assertThrows(TwinComposition.Conflict.class,() -> placement.begin(principal,east.requestId(),"D",dView.contextId(),"a".repeat(64)));

      // Join this already nested federation on yet another host, with a shortcut to
      // the original weather source. None of the three intermediate views has to poll.
      try (var upper=new SourcePeer(reopened)) {
        ownerD.addService(upper.client);
        var parent=new TwinComposition.Source("A",root.contextId(),List.of(),null);
        var chain=new TwinComposition(2,UUID.randomUUID(),parent,right).onHost("D");
        var receiver=d.host.runtime().composeContexts(chain,ownerD);
        assertEquals(List.of(right,gauges,combined.left(),combined.right(),parent),
            d.host.graph().compositions().origins(principal,chain.requestId()));
        var db=third.defaultDatabaseService();
        db.executeTransactionally("""
            CREATE (:Context {id:'warning',ownerAccount:$owner,deploymentSource:'{}',agentEventTypes:['@event:weather:Storm']}),
                  (:ContextBehavior {ownerContextId:'warning',kind:'BEHAVIOR',authority:$owner,state:'SUSPENDED',
                    activeHandlers:['@event:weather:Storm']})
            """,Map.of("owner",principal));
        d.host.runtime().watchComposition("warning",receiver.contextId(),true,ownerD);
        weather.executeTransactionally("CREATE (s:Observation {ownerContextId:$ctx,id:11}) SET s += $storm",
            Map.of("ctx",context,"storm",stormHeader(b.host.graph(),false)));
        for (int i=0;i<2;i++) d.host.runtime().refreshComposition(chain.requestId(),ownerD);
        assertEquals(1,rows(db,events.replace("'alarm'","'warning'")).size());
        d.host.runtime().deleteComposition(chain.requestId(),ownerD);
      }
      b.host.runtime().deleteComposition(west.requestId(),ownerB);
      assertThrows(SourceExport.Failure.class,()->reopened.runtime().refreshComposition(combined.requestId(),next));
      assertThrows(SourceExport.Failure.class,()->reopened.runtime().compositionOutcome(combined.requestId(),next));
      assertEquals(both,rows(local,events));
      reopened.runtime().deleteComposition(combined.requestId(),next);
      // Inspection alone does not permanently disqualify an otherwise flat view from handoff.
      assertNotNull(placement.begin(principal,east.requestId(),"D",dView.contextId(),"a".repeat(64)));
    }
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
        db.executeTransactionally("""
            MATCH (c:KlabComposition{context:$source})
            CREATE (n:Context {id:'consumer',ownerAccount:c.principal,deploymentSource:'{}',
              agentEventTypes:['CONTEXT_FEDERATION_ADVANCED']}),
              (:ContextBehavior {ownerContextId:'consumer',kind:'BEHAVIOR',authority:c.principal,state:'SUSPENDED',
                activeHandlers:['CONTEXT_FEDERATION_ADVANCED']}),
              (:Context {id:'foreign',ownerAccount:'another',deploymentSource:'{}'})
            """,Map.of("source",composed));
        assertThrows(SourceExport.Failure.class, () -> a.runtime().watchComposition("foreign",composed,true,caller));
        a.runtime().watchComposition("consumer",composed,true,caller);
        a.runtime().watchComposition("consumer",composed,true,caller);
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
        assertTrue(rows(db,"MATCH (e:ContextEvent) RETURN e.data").isEmpty());
      }
      disconnect.set(false);
      try (var reopened = start(home)) {
        var db = reopened.defaultDatabaseService();
        var a = host(reopened,"A",r -> {});
        var caller = caller(a,peer.client,"issuer");
        var now = a.runtime().refreshComposition(request.requestId(),caller);
        assertEquals(composed,now.contextId());
        assertEquals(baseline.projectionRevision()+1,now.projectionRevision());
        var events = rows(db,"MATCH (:ContextBehavior)-[:PENDING_EVENT]->(e:ContextEvent {ownerContextId:'consumer'}) RETURN e.data AS data");
        assertEquals(1, events.size());
        var payload = ContextEventJournal.fields((String) events.getFirst().get("data"));
        assertEquals(composed, payload.get("sourceContextId"));
        assertEquals(now.projectionRevision(), ((Number) payload.get("sourceRevision")).longValue());
        assertEquals(2, payload.size());
        verify(a.runtime()).notifyDownstream(eq(composed),eq(List.of("consumer")),eq(now.projectionRevision()));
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
        assertEquals(2, rows(db,"MATCH (e:ContextEvent) RETURN e.data").size());
        a.runtime().watchComposition("consumer",composed,false,caller);
        assertTrue(rows(db,"MATCH ()-[r:WATCHES_COMPOSITION]->() RETURN r").isEmpty());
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
