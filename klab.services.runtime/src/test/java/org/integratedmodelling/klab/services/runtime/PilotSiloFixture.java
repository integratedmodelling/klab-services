package org.integratedmodelling.klab.services.runtime;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Path-style S3 wire fixture. Its credentials only identify the isolated test. */
final class PilotSiloFixture implements AutoCloseable {
  final AtomicInteger requests = new AtomicInteger(), gets = new AtomicInteger(), puts = new AtomicInteger();
  final AtomicBoolean loseAcknowledgement = new AtomicBoolean();
  volatile boolean corruptWorkerReads;
  final ConcurrentMap<String,byte[]> objects = new ConcurrentHashMap<>();
  final HttpServer server;
  final ExecutorService handlers = Executors.newCachedThreadPool();
  private final String oldId = System.getProperty("aws.accessKeyId");
  private final String oldKey = System.getProperty("aws.secretAccessKey");

  PilotSiloFixture() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
    server.setExecutor(handlers);
    server.createContext("/", exchange -> {
      try (exchange) {
        requests.incrementAndGet();
        var uri = exchange.getRequestURI();
        String path = uri.getPath();
        boolean worker = uri.getRawQuery() != null && uri.getRawQuery().contains("X-Amz-Signature=");
        boolean write = exchange.getRequestMethod().equals("PUT");
        if (!(path.startsWith("/storage-test/pilot/") && (worker
            ? write == path.contains("/attempts/")
            : exchange.getRequestHeaders().getFirst("Authorization") != null))) {
          exchange.sendResponseHeaders(403,-1);
          return;
        }
        if (write) {
          byte[] bytes = exchange.getRequestBody().readAllBytes();
          if ("aws-chunked".equals(exchange.getRequestHeaders().getFirst("Content-Encoding"))) {
            var stream = new DataInputStream(new ByteArrayInputStream(bytes));
            bytes = stream.readNBytes(Integer.parseInt(stream.readLine().split(";")[0],16));
          }
          int status;
          if (worker) {
            puts.incrementAndGet();
            objects.put(path,bytes);
            status = loseAcknowledgement.compareAndSet(true,false) ? 503 : 200;
          } else {
            status = !"*".equals(exchange.getRequestHeaders().getFirst("If-None-Match")) ? 400
                : objects.putIfAbsent(path,bytes) == null ? 200 : 412;
          }
          exchange.sendResponseHeaders(status,-1);
        } else {
          if (worker) gets.incrementAndGet();
          var body = objects.get(path);
          if (worker && corruptWorkerReads && body != null) {
            body = body.clone();
            body[0] ^= 1;
          }
          if (body == null) exchange.sendResponseHeaders(404,-1);
          else {
            exchange.sendResponseHeaders(200,body.length);
            exchange.getResponseBody().write(body);
          }
        }
      }
    });
    System.setProperty("aws.accessKeyId","fixture");
    System.setProperty("aws.secretAccessKey","fixture");
    server.start();
  }

  String endpoint() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
  public void close() {
    server.stop(0);
    handlers.shutdownNow();
    restore("aws.accessKeyId",oldId);
    restore("aws.secretAccessKey",oldKey);
  }

  private static void restore(String key,String value) {
    if (value == null) System.clearProperty(key);
    else System.setProperty(key,value);
  }
}
