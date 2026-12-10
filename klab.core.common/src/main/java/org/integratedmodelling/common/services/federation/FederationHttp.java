package org.integratedmodelling.common.services.federation;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.integratedmodelling.common.utils.Utils;

/** Transport for configured federation authorities. TLS client credentials come from the caller's SSL context. */
public final class FederationHttp implements AutoCloseable {
  private final String base;
  private final HttpClient http;

  public static final class Failure extends RuntimeException {
    public final int status;
    Failure(int status) { this(status,null); }
    Failure(int status,Throwable cause) { super("Federation authority returned " + status,cause); this.status = status; }
  }

  public FederationHttp(URI endpoint) {
    this(endpoint,null);
  }

  public FederationHttp(URI endpoint, javax.net.ssl.SSLContext identity) {
    if (!"https".equals(endpoint.getScheme()) || endpoint.getHost() == null || endpoint.getRawUserInfo() != null
        || endpoint.getRawQuery() != null || endpoint.getRawFragment() != null)
      throw new IllegalArgumentException("Expected a configured HTTPS federation endpoint");
    base = endpoint.toASCIIString().replaceFirst("/$","");
    var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER);
    if (identity != null) client.sslContext(identity);
    http = client.build();
  }

  public <T> T call(String method,String path,Object payload,Class<T> type) {
    return call(method,path,payload,type,null);
  }

  <T> T call(String method,String path,Object payload,Class<T> type,String authorization) {
    var builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10))
        .header("Accept","application/json");
    if (authorization != null) builder.header("Authorization",authorization);
    if (payload == null) builder.method(method,HttpRequest.BodyPublishers.noBody());
    else builder.header("Content-Type","application/json").method(method,HttpRequest.BodyPublishers.ofString(Utils.Json.asString(payload)));
    try {
      var response = http.send(builder.build(),HttpResponse.BodyHandlers.ofInputStream());
      try (var body = response.body()) {
        if (response.statusCode() < 200 || response.statusCode() >= 300) throw new Failure(response.statusCode());
        if (response.statusCode() == 204 || type == Void.class) return null;
        var bytes = body.readNBytes(524289);
        if (bytes.length > 524288) throw new IllegalStateException("Oversized federation response");
        return Utils.Json.parseObject(new String(bytes,java.nio.charset.StandardCharsets.UTF_8),type);
      }
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
      throw new Failure(503,stopped);
    } catch (IOException unavailable) { throw new Failure(503,unavailable); }
  }
  @Override public void close() { http.close(); }
}
