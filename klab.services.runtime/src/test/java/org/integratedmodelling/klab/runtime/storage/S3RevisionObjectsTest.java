package org.integratedmodelling.klab.runtime.storage;

import static org.junit.jupiter.api.Assertions.*;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.model.S3Exception;

/** Verify the SDK wire contract at a selectable endpoint, including reuse and denied reads. */
class S3RevisionObjectsTest {
  @Test void endpointIsOptInAndUsesSignedConditionalRequestsInTheTwinPrefix() throws Exception {
    var data = new ConcurrentHashMap<String,byte[]>();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
    var putHeaders = new ArrayList<String>();
    server.createContext("/", exchange -> {
      try (exchange) {
        String path = exchange.getRequestURI().getPath();
        if (exchange.getRequestHeaders().getFirst("Authorization") == null) {
          exchange.sendResponseHeaders(403,-1); return;
        }
        if (exchange.getRequestMethod().equals("PUT")) {
          putHeaders.add(exchange.getRequestHeaders().getFirst("If-None-Match"));
          byte[] body = exchange.getRequestBody().readAllBytes();
          if ("aws-chunked".equals(exchange.getRequestHeaders().getFirst("Content-Encoding"))) {
            var in = new DataInputStream(new ByteArrayInputStream(body));
            int length = Integer.parseInt(in.readLine().split(";")[0],16);
            body = in.readNBytes(length);
          }
          int code = data.putIfAbsent(path,body) == null ? 200 : 412;
          exchange.sendResponseHeaders(code,-1); return;
        }
        byte[] body = data.get(path);
        if (body == null) { exchange.sendResponseHeaders(403,-1); return; }
        exchange.sendResponseHeaders(200,body.length); exchange.getResponseBody().write(body);
      }
    });
    var settings = Map.of("klab.storage.s3.endpoint","http://127.0.0.1:"+server.getAddress().getPort(),
        "klab.storage.s3.region","us-east-1","aws.accessKeyId","fixture","aws.secretAccessKey","fixture");
    var previous = new HashMap<String,String>();
    settings.forEach((k,v)->previous.put(k,System.setProperty(k,v)));
    server.start();
    try (var objects = RevisionObjects.open(URI.create("s3://storage-test/pilot"),"one");
         var other = RevisionObjects.open(URI.create("s3://storage-test/pilot"),"two")) {
      byte[] bytes = {42,17};
      String key = objects.put(bytes);
      assertArrayEquals(bytes,objects.get(key)); assertEquals(key,objects.put(bytes));
      assertEquals(List.of("*","*"),putHeaders);
      assertEquals(Set.of("/storage-test/pilot/"+RevisionObjects.hash("one".getBytes())+"/"+key),data.keySet());
      assertEquals(403,assertThrows(S3Exception.class,()->other.get(key)).statusCode());
      data.replaceAll((path,b)->new byte[]{0,0});
      assertThrows(IOException.class,()->objects.get(key));
    } finally {
      server.stop(0);
      previous.forEach((k,v)->{ if (v == null) System.clearProperty(k); else System.setProperty(k,v); });
    }
  }
}
