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
  @Test void reopenedVaultResolvesKeysOnlyForTheConfiguredDestination(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) {
    var service = org.mockito.Mockito.mock(org.integratedmodelling.klab.services.base.BaseService.class,
        org.mockito.Mockito.RETURNS_DEEP_STUBS);
    var admin = service.serviceScope();
    var keyFile = root.resolve("credentials.key");
    var vault = new org.integratedmodelling.common.authentication.CredentialVault(root,keyFile,scope -> scope == admin);
    var keys = new org.integratedmodelling.klab.api.authentication.ExternalAuthenticationCredentials();
    keys.setName("pilot");
    keys.setScheme("s3");
    keys.setParameters(Map.of("accessKey","fixture","secretKey","fixture-secret","sessionToken","fixture-token"));
    String endpoint = "https://silo.example.test/";
    vault.save(endpoint,keys,admin);
    var reopened = new org.integratedmodelling.common.authentication.CredentialVault(root,keyFile,scope -> scope == admin);
    org.mockito.Mockito.when(service.credentialVault()).thenReturn(reopened);
    var config = vaultSettings(endpoint);
    var resolved = (software.amazon.awssdk.auth.credentials.AwsSessionCredentials) config.credentials(service).resolveCredentials();
    assertEquals("fixture-token",resolved.sessionToken());
    assertFalse(reopened.list(admin).toString().contains("fixture-secret"));
    assertThrows(SecurityException.class, () -> vaultSettings("https://other.example.test/").credentials(service));
  }

  private static SparkPilotSettings vaultSettings(String endpoint) {
    return new SparkPilotSettings(false,false,URI.create("s3://storage-test/pilot"),endpoint,
        "us-east-1","pilot","spark://im-spark-1:7077","","","");
  }

  @Test void workersNeedOnlyAnObjectUrlAndItsHttpMethod() throws Exception {
    var credentials = software.amazon.awssdk.auth.credentials.StaticCredentialsProvider.create(
        software.amazon.awssdk.auth.credentials.AwsBasicCredentials.create("fixture","fixture"));
    try (var objects = new S3RevisionObjects(URI.create("s3://storage-test/pilot"),"twin",
        "https://silo.example.test","us-east-1",credentials)) {
      var job = UUID.randomUUID();
      String digest = RevisionObjects.hash(new byte[]{1,2});
      var ttl = java.time.Duration.ofMinutes(5);
      var get = URI.create(objects.inputGrant(digest,ttl));
      var put = URI.create(objects.outputGrant(job,2,7,ttl));
      assertEquals("/storage-test/pilot/twin/"+digest,get.getPath());
      assertEquals("/storage-test/pilot/attempts/twin/"+job+"/2/7",put.getPath());
      for (var url : List.of(get,put)) {
        assertEquals("silo.example.test",url.getHost());
        var query = List.of(url.getRawQuery().split("&"));
        assertTrue(query.contains("X-Amz-SignedHeaders=host"));
        assertTrue(query.contains("X-Amz-Expires=300"));
      }
      assertThrows(IllegalArgumentException.class, () -> objects.inputGrant("../other-twin",ttl));
    }
  }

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
