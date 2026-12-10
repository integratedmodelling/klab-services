package org.integratedmodelling.klab.cds;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.cert.CertificateEncodingException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import org.apache.zookeeper.Watcher;
import org.apache.zookeeper.ZooKeeper;
import org.apache.zookeeper.client.ZKClientConfig;
import org.integratedmodelling.klab.api.services.runtime.objects.Coordination;
import org.integratedmodelling.klab.api.services.runtime.objects.Coordination.*;

/** Mutual-TLS front end for a single discovery domain. Replicas share a private quorum namespace. */
public final class CdsServer implements AutoCloseable {
  private static final ObjectMapper JSON = new ObjectMapper()
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
          DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
      .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
  public record Settings(String domain, String ensemble, String bind, int port, int history,
                         Map<String,CoordinationDirectory.Peer> certificates) {}
  private record Placement(UUID incarnation, Twin twin) {}
  private record Ownership(UUID twin,UUID incarnation) {}
  private final HttpsServer http;
  private final java.util.concurrent.ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
  private final Semaphore slots = new Semaphore(64);
  private final CoordinationDirectory directory;
  private final Map<String,CoordinationDirectory.Peer> peers;

  public CdsServer(InetSocketAddress bind, SSLContext tls, Map<String,CoordinationDirectory.Peer> peers,
                   CoordinationDirectory directory) throws IOException {
    this.directory = directory;
    this.peers = Map.copyOf(peers);
    if (peers.isEmpty() || peers.keySet().stream().anyMatch(key -> !key.matches("[0-9a-f]{64}")))
      throw new IllegalArgumentException("Expected SHA-256 certificate fingerprints");
    http = HttpsServer.create(bind,32);
    http.setHttpsConfigurator(new HttpsConfigurator(tls) {
      @Override public void configure(HttpsParameters parameters) {
        var ssl = tls.getDefaultSSLParameters();
        ssl.setNeedClientAuth(true);
        parameters.setSSLParameters(ssl);
      }
    });
    http.setExecutor(executor);
    http.createContext(Coordination.BASE,exchange -> {
      try (exchange) {
        exchange.getResponseHeaders().set("Cache-Control","no-store");
        if (!slots.tryAcquire()) { exchange.sendResponseHeaders(429,-1); return; }
        try {
          var secure = (HttpsExchange) exchange;
          var cert = secure.getSSLSession().getPeerCertificates()[0];
          var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()));
          var peer = this.peers.get(digest);
          if (peer == null) throw new CoordinationDirectory.Error(403,"Unknown discovery credential");
          var result = dispatch(secure,peer);
          if (result == null) { exchange.sendResponseHeaders(204,-1); return; }
          var bytes = JSON.writeValueAsBytes(result);
          exchange.getResponseHeaders().set("Content-Type","application/json");
          exchange.sendResponseHeaders(200,bytes.length);
          exchange.getResponseBody().write(bytes);
        } catch (CoordinationDirectory.Error failure) {
          exchange.sendResponseHeaders(failure.status,-1);
        } catch (IllegalArgumentException | JsonProcessingException invalid) {
          exchange.sendResponseHeaders(400,-1);
        } catch (javax.net.ssl.SSLPeerUnverifiedException | CertificateEncodingException denied) {
          exchange.sendResponseHeaders(403,-1);
        } catch (java.security.NoSuchAlgorithmException impossible) {
          throw new IllegalStateException(impossible);
        } finally { slots.release(); }
      }
    });
  }

  private Object dispatch(HttpsExchange exchange,CoordinationDirectory.Peer peer) throws IOException {
    var method = exchange.getRequestMethod();
    var path = exchange.getRequestURI().getPath().substring(Coordination.BASE.length());
    if (method.equals("POST")) return switch (path) {
      case "/registration" -> directory.register(peer,body(exchange,Registration.class));
      case "/snapshot" -> directory.snapshot(peer,body(exchange,Scan.class));
      case "/watch" -> directory.watch(peer,body(exchange,Watch.class));
      case "/writers" -> directory.enrollWriter(peer,body(exchange,Writer.class));
      case "/writers/retire" -> directory.retire(peer,body(exchange,Writer.class));
      case "/writers/current" -> {
        var request = body(exchange,Ownership.class);
        if (request.twin() == null || request.incarnation() == null) throw new IllegalArgumentException();
        yield directory.writer(peer,request.twin(),request.incarnation());
      }
      case "/handoffs/prepare" -> directory.prepare(peer,body(exchange,Claim.class));
      case "/handoffs/confirm" -> directory.confirm(peer,body(exchange,Claim.class));
      case "/placements" -> {
        var request = body(exchange,Placement.class);
        if (request.incarnation() == null || request.twin() == null) throw new IllegalArgumentException();
        yield directory.place(peer,request.incarnation(),request.twin());
      }
      default -> throw new CoordinationDirectory.Error(404,"Unknown operation");
    };
    if (method.equals("GET")) {
      if (path.equals("/domain")) return directory.domain();
      if (path.equals("/registration")) return directory.lastIncarnation(peer);
      if (path.startsWith("/services/")) return directory.lookup(peer,path.substring("/services/".length()));
      if (path.startsWith("/placements/")) return directory.twin(peer,UUID.fromString(path.substring("/placements/".length())));
    }
    if (method.equals("DELETE") && path.startsWith("/registration/")) {
      directory.withdraw(peer,UUID.fromString(path.substring("/registration/".length())));
      return null;
    }
    throw new CoordinationDirectory.Error(404,"Unknown operation");
  }

  private static <T> T body(HttpsExchange exchange,Class<T> type) throws IOException {
    byte[] bytes = exchange.getRequestBody().readNBytes(16_385);
    if (bytes.length > 16_384) throw new CoordinationDirectory.Error(413,"Request too large");
    var value = JSON.readValue(bytes,type);
    if (value == null) throw new IllegalArgumentException("Missing request");
    return value;
  }

  public void start() { http.start(); }
  public InetSocketAddress address() { return http.getAddress(); }
  @Override public void close() { http.stop(0); executor.close(); }

  public static void main(String[] args) throws Exception {
    if (args.length != 1) throw new IllegalArgumentException("Pass the CDS settings JSON file");
    var settings = JSON.readValue(Path.of(args[0]).toFile(),Settings.class);
    if (settings.ensemble().split(",").length < 3)
      throw new IllegalArgumentException("Configure the voting ensemble's quorum endpoints");
    var connected = new CountDownLatch(1);
    var config = new ZKClientConfig();
    config.setProperty("zookeeper.client.secure","true");
    config.setProperty("zookeeper.clientCnxnSocket","org.apache.zookeeper.ClientCnxnSocketNetty");
    config.setProperty("zookeeper.request.timeout","7000");
    var done = new CountDownLatch(1);
    Runtime.getRuntime().addShutdownHook(new Thread(done::countDown));
    try (var zk = new ZooKeeper(settings.ensemble(),10000,event -> {
      if (event.getState() == Watcher.Event.KeeperState.SyncConnected) connected.countDown();
    },false,config)) {
      if (!connected.await(15,TimeUnit.SECONDS)) throw new IllegalStateException("Discovery quorum unavailable");
      var directory = new CoordinationDirectory(zk,settings.domain(),Clock.systemUTC(),settings.history());
      try (var service = new CdsServer(new InetSocketAddress(settings.bind(),settings.port()),SSLContext.getDefault(),
          settings.certificates(),directory)) {
        service.start();
        done.await();
      }
    }
  }
}
