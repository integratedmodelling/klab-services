package org.integratedmodelling.klab.cds;

import static org.junit.jupiter.api.Assertions.*;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.apache.zookeeper.KeeperException;
import org.apache.zookeeper.Watcher;
import org.apache.zookeeper.ZooKeeper;
import org.apache.zookeeper.client.ZKClientConfig;
import org.apache.zookeeper.server.quorum.QuorumPeerConfig;
import org.apache.zookeeper.server.quorum.QuorumPeerMain;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.runtime.objects.Coordination.*;
import org.integratedmodelling.common.services.federation.CdsClient;
import org.integratedmodelling.common.services.federation.FederationHttp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class CoordinationDirectoryTest {
  @TempDir Path temp;
  final List<QuorumPeerMain> servers = new ArrayList<>();
  final List<Thread> threads = new ArrayList<>();
  final List<Throwable> errors = new java.util.concurrent.CopyOnWriteArrayList<>();
  final CoordinationDirectory.Peer a = peer("a",Set.of("b")), b =
      new CoordinationDirectory.Peer("b",URI.create("https://b.example.org"),KlabService.Type.RUNTIME,Set.of(),Set.of("a"));
  static CoordinationDirectory.Peer peer(String id,Set<String> visible) {
    return new CoordinationDirectory.Peer(id, URI.create("https://" + id + ".example.org"),
        KlabService.Type.RUNTIME,visible);
  }

  record Time(java.util.concurrent.atomic.AtomicLong millisNow) {
    Clock clock() {
      return new Clock() {
        public Instant instant() { return Instant.ofEpochMilli(millisNow.get()); }
        public ZoneId getZone() { return ZoneId.of("UTC"); }
        public Clock withZone(ZoneId zone) { return this; }
      };
    }
  }

  private int[] ports(int count) throws Exception {
    var sockets = new ArrayList<ServerSocket>();
    try {
      for (int i = 0; i < count; i++) sockets.add(new ServerSocket(0,1,InetAddress.getLoopbackAddress()));
      return sockets.stream().mapToInt(ServerSocket::getLocalPort).toArray();
    } finally { for (var socket : sockets) socket.close(); }
  }

  private void start(int id, int[] ports) throws Exception {
    Path home = temp.resolve("server-" + id);
    Files.createDirectories(home);
    Files.writeString(home.resolve("myid"),Integer.toString(id+1));
    var properties = new java.util.Properties();
    properties.setProperty("dataDir",home.toString());
    properties.setProperty("clientPort",Integer.toString(ports[id*3]));
    properties.setProperty("clientPortAddress","127.0.0.1");
    properties.setProperty("tickTime","300");
    properties.setProperty("initLimit","20");
    properties.setProperty("syncLimit","10");
    properties.setProperty("admin.enableServer","false");
    for (int i = 0; i < 3; i++)
      properties.setProperty("server."+(i+1),"127.0.0.1:"+ports[i*3+1]+":"+ports[i*3+2]);
    var config = new QuorumPeerConfig();
    config.parseProperties(properties);
    var server = new QuorumPeerMain();
    var thread = Thread.ofPlatform().daemon().start(() -> {
      try { server.runFromConfig(config); } catch (Exception failure) { errors.add(failure); }
    });
    servers.add(server);
    threads.add(thread);
  }

  private ZooKeeper connect(String addresses,boolean privateStore) throws Exception {
    var connected = new CountDownLatch(1);
    var config = new ZKClientConfig();
    config.setProperty("zookeeper.request.timeout","3000");
    var zk = new ZooKeeper(addresses,4000,event -> {
      if (event.getState() == Watcher.Event.KeeperState.SyncConnected) connected.countDown();
    },false,config);
    if (privateStore) zk.addAuthInfo("digest","test-cds:test-secret".getBytes(StandardCharsets.UTF_8));
    if (!connected.await(15,TimeUnit.SECONDS)) { zk.close(); fail("Quorum startup failed: "+errors); }
    return zk;
  }

  private KeyStore keyPair(String id) throws Exception {
    Path file = temp.resolve(id+".p12");
    var command = Path.of(System.getProperty("java.home"),"bin","keytool").toString();
    var process = new ProcessBuilder(command,"-genkeypair","-alias",id,"-keyalg","EC","-groupname","secp256r1",
        "-dname","CN="+id,"-ext","SAN=DNS:localhost,IP:127.0.0.1","-validity","1","-keystore",file.toString(),
        "-storetype","PKCS12","-storepass","testpass").redirectErrorStream(true).start();
    assertTrue(process.waitFor(20,TimeUnit.SECONDS));
    assertEquals(0,process.exitValue(),new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8));
    return KeyStore.getInstance(file.toFile(),"testpass".toCharArray());
  }

  private SSLContext tls(KeyStore identity,KeyStore trusted) throws Exception {
    var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    keys.init(identity,"testpass".toCharArray());
    var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    trust.init(trusted);
    var tls = SSLContext.getInstance("TLS");
    tls.init(keys.getKeyManagers(),trust.getTrustManagers(),null);
    return tls;
  }

  /** Per-peer TLS keys, the real CdsClient and two front ends sharing the same quorum directory. */
  private void checkTransport(ZooKeeper one,ZooKeeper two) throws Exception {
    var keys = Map.of("a",keyPair("a"),"b",keyPair("b"),"cds",keyPair("cds"));
    var trusted = KeyStore.getInstance("PKCS12");
    trusted.load(null,null);
    for (var entry : keys.entrySet()) trusted.setCertificateEntry(entry.getKey(),entry.getValue().getCertificate(entry.getKey()));
    var sha = MessageDigest.getInstance("SHA-256");
    var roster = Map.of(HexFormat.of().formatHex(sha.digest(trusted.getCertificate("a").getEncoded())),a,
        HexFormat.of().formatHex(sha.digest(trusted.getCertificate("b").getEncoded())),b);
    var serverTls = tls(keys.get("cds"),trusted);
    var loopback = new InetSocketAddress("127.0.0.1",0);
    try (var first = new CdsServer(loopback,serverTls,roster,new CoordinationDirectory(one,"wire",Clock.systemUTC(),12));
         var second = new CdsServer(loopback,serverTls,roster,new CoordinationDirectory(two,"wire",Clock.systemUTC(),12))) {
      first.start(); second.start();
      var firstUrl = URI.create("https://localhost:"+first.address().getPort());
      var secondUrl = URI.create("https://localhost:"+second.address().getPort());
      checkHubBootstrap(loopback,serverTls,tls(keys.get("a"),trusted),trusted.getCertificate("a"),firstUrl);
      try (var clientA = new CdsClient(firstUrl,tls(keys.get("a"),trusted));
           var clientB = new CdsClient(secondUrl,tls(keys.get("b"),trusted));
           var unrouted = new CdsClient(secondUrl,serverTls)) {
        clientA.renew("a",Set.of("headers"),true,90);
        var catalog = clientA.snapshot(new Scan(null,0,null,8));
        assertEquals(1,catalog.services().size());
        var published = clientB.renew("b",Set.of("headers"),true,90);
        assertEquals(published,clientA.service("b"));
        assertEquals(published,clientA.watch(new Watch(null,catalog.revision(),1)).changes().getFirst().service());
        assertEquals(404,assertThrows(FederationHttp.Failure.class,() -> clientB.service("a")).status);
        assertEquals(403,assertThrows(FederationHttp.Failure.class,() -> unrouted.snapshot(new Scan(null,0,null,1))).status);
        var twin = new Twin(UUID.randomUUID(),UUID.randomUUID(),"session.B","b",1,1);
        assertEquals(twin,clientB.place(twin));
        org.integratedmodelling.klab.services.runtime.neo4j.SharedStoreHandoff.verify(temp,clientA,clientB);
        clientB.withdraw();
        assertEquals(404,assertThrows(FederationHttp.Failure.class,() -> clientA.service("b")).status);
        assertEquals(twin,clientA.placement(twin.twin()));
      }
    }
  }

  private void checkHubBootstrap(InetSocketAddress bind,SSLContext hubIdentity,SSLContext publisher,
                                 java.security.cert.Certificate trustedRuntime,URI directory) throws Exception {
    var hub=com.sun.net.httpserver.HttpsServer.create(bind,0);
    hub.setHttpsConfigurator(new com.sun.net.httpserver.HttpsConfigurator(hubIdentity) {
      @Override public void configure(com.sun.net.httpserver.HttpsParameters connection) {
        var tls=hubIdentity.getDefaultSSLParameters(); tls.setNeedClientAuth(true); connection.setSSLParameters(tls);
      }
    });
    var reads=new java.util.concurrent.atomic.AtomicInteger();
    var domain=new java.util.concurrent.atomic.AtomicReference<>("wire");
    hub.createContext(org.integratedmodelling.klab.api.services.runtime.objects.Coordination.HUB_DIRECTORY,call -> {
      try (call) {
        var peer=((com.sun.net.httpserver.HttpsExchange)call).getSSLSession().getPeerCertificates()[0];
        if (!trustedRuntime.equals(peer)) { call.sendResponseHeaders(403,-1); return; }
        if (reads.incrementAndGet()==1) { call.sendResponseHeaders(503,-1); return; }
        var route=new Bootstrap(1,"issuer",domain.get(),directory);
        var bytes=org.integratedmodelling.common.utils.Utils.Json.asString(route).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        call.getResponseHeaders().set("Content-Type","application/json");
        call.sendResponseHeaders(200,bytes.length); call.getResponseBody().write(bytes);
      }
    });
    hub.start();
    String endpoint="https://localhost:"+hub.getAddress().getPort();
    try (var viaHub=CdsClient.configured(null,endpoint,"issuer","wire",publisher);
         var wrongIssuer=CdsClient.configured(null,endpoint,"different","wire",publisher);
         var wrongQuorum=CdsClient.configured(null,endpoint,"issuer","unrelated",publisher);
         var unknown=CdsClient.configured(null,endpoint,"issuer","wire",hubIdentity)) {
      var firstPage=new Scan(null,0,null,1);
      assertEquals(0,reads.get());
      assertEquals(503,assertThrows(FederationHttp.Failure.class,() -> viaHub.snapshot(firstPage)).status);
      assertEquals(viaHub.snapshot(firstPage),viaHub.snapshot(firstPage));
      assertEquals(2,reads.get());
      assertThrows(IllegalStateException.class,() -> wrongIssuer.snapshot(firstPage));
      assertEquals(403,assertThrows(FederationHttp.Failure.class,() -> unknown.snapshot(firstPage)).status);
      domain.set("unrelated");
      assertThrows(IllegalStateException.class,() -> wrongQuorum.snapshot(firstPage));
    } finally { hub.stop(0); }
  }

  @Test @Timeout(150)
  void lateJoinWithdrawalCompactionExpiryAndLostQuorum() throws Exception {
    int[] ports = ports(9);
    var addresses = List.of(ports[0],ports[3],ports[6]).stream().map(p -> "127.0.0.1:"+p)
        .collect(java.util.stream.Collectors.joining(","));
    var time = new Time(new java.util.concurrent.atomic.AtomicLong(1_000_000));
    try {
      for (int i = 0; i < 3; i++) start(i,ports);
      try (var one = connect(addresses,true); var two = connect(addresses,true); var guest = connect(addresses,false)) {
        checkTransport(one,two);
        var first = new CoordinationDirectory(one,"test",time.clock(),3);
        var replica = new CoordinationDirectory(two,"test",time.clock(),3);
        assertThrows(KeeperException.NoAuthException.class,() -> guest.getData("/klab-cds-test",false,null));
        var aid = UUID.randomUUID(); var bid = UUID.randomUUID();
        first.register(a,new Registration(aid,null,Set.of("headers"),true,90));
        var current = first.snapshot(a,new Scan(null,0,null,1));
        assertEquals(List.of("a"),current.services().stream().map(Service::id).toList());
        var added = replica.register(b,new Registration(bid,null,Set.of("headers"),true,30));
        var update = first.watch(a,new Watch(null,current.revision(),1));
        assertEquals(added,update.changes().getFirst().service());
        assertEquals(List.of("b"),first.snapshot(b,new Scan(null,0,null,4)).services().stream().map(Service::id).toList());
        var page = first.snapshot(a,new Scan(null,0,null,1));
        assertEquals("b",first.snapshot(a,new Scan(null,page.revision(),page.nextAfterId(),1)).services().getFirst().id());
        var placed = new Twin(UUID.randomUUID(),UUID.randomUUID(),"session.twin","b",1,1);
        assertEquals(placed,replica.place(b,bid,placed));
        replica.withdraw(b,bid);
        assertEquals(409,assertThrows(CoordinationDirectory.Error.class,() -> first.snapshot(a,new Scan(null,page.revision(),"a",1))).status);
        assertNull(first.watch(a,new Watch(null,update.next(),1)).changes().getFirst().service());
        assertEquals(404,assertThrows(CoordinationDirectory.Error.class,() -> first.lookup(a,"b")).status);
        assertEquals(placed,first.twin(a,placed.twin()));
        var replacement = UUID.randomUUID();
        replica.register(b,new Registration(replacement,bid,Set.of("headers"),true,5));
        assertEquals(409,assertThrows(CoordinationDirectory.Error.class,() -> first.place(b,bid,placed)).status);
        time.millisNow().addAndGet(6000);
        assertEquals(404,assertThrows(CoordinationDirectory.Error.class,() -> first.lookup(a,"b")).status);
        assertEquals(410,assertThrows(CoordinationDirectory.Error.class,() -> first.watch(a,new Watch(null,current.revision(),2))).status);
        var recovered = first.snapshot(a,new Scan(null,0,null,10));
        assertEquals(List.of("a"),recovered.services().stream().map(Service::id).toList());
        var newProcess = UUID.randomUUID();
        replica.register(b,new Registration(newProcess,replacement,Set.of("headers"),true,90));
        var id = UUID.randomUUID();
        var managed = new Twin(id,UUID.randomUUID(),"session.federated-"+id,"a",1,1);
        first.enrollWriter(a,new Writer(managed,aid,"a".repeat(64)));
        var claim = new Claim(UUID.randomUUID(),id,1,newProcess);
        var pending = replica.prepare(b,claim);
        servers.get(1).close(); servers.get(2).close();
        threads.get(1).join(5000); threads.get(2).join(5000);
        assertEquals(503,assertThrows(CoordinationDirectory.Error.class,() ->
            first.register(a,new Registration(aid,null,Set.of("headers"),false,5))).status);
        assertEquals(503,assertThrows(CoordinationDirectory.Error.class,() -> replica.confirm(b,claim)).status);
        start(1,ports); start(2,ports);
        try (var reopened = connect(addresses,true)) {
          var resumed = new CoordinationDirectory(reopened,"test",time.clock(),3);
          assertEquals(pending,resumed.prepare(b,claim));
          assertEquals(pending.successor(),resumed.confirm(b,claim));
          assertEquals(pending.successor(),resumed.writer(b,id,newProcess));
          assertEquals(409,assertThrows(CoordinationDirectory.Error.class,() -> resumed.writer(a,id,aid)).status);
        }
      }
    } finally {
      for (var server : servers) server.close();
      for (var thread : threads) thread.join(5000);
    }
  }
}
