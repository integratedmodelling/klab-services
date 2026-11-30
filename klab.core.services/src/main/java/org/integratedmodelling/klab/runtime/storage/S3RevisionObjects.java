package org.integratedmodelling.klab.runtime.storage;

import java.io.InputStream;
import java.net.URI;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

/** Service-owned S3 client. Only the configured bucket and twin prefix can be addressed. */
final class S3RevisionObjects extends RevisionObjects {
  private final S3Client client;
  private final String bucket, prefix;

  S3RevisionObjects(URI location, String scope) {
    bucket = location.getHost();
    if (bucket == null || location.getUserInfo() != null || location.getPort() != -1
        || location.getQuery() != null || location.getFragment() != null)
      throw new IllegalArgumentException("Expected s3://bucket[/prefix]");
    String path = location.getPath().replaceAll("^/+|/+$", "");
    prefix = (path.isEmpty() ? "" : path + "/") + scope + "/";
    var builder = S3Client.builder().httpClientBuilder(UrlConnectionHttpClient.builder());
    String region = System.getProperty("klab.storage.s3.region");
    if (region != null) builder.region(Region.of(region));
    String endpoint = System.getProperty("klab.storage.s3.endpoint");
    if (endpoint != null) builder.endpointOverride(URI.create(endpoint)).forcePathStyle(true);
    client = builder.build();
  }

  @Override boolean create(String key, byte[] bytes) {
    try {
      client.putObject(r -> r.bucket(bucket).key(prefix + key).ifNoneMatch("*"), RequestBody.fromBytes(bytes));
      return true;
    } catch (S3Exception e) {
      if (e.statusCode() == 412) return false;
      throw e;
    }
  }

  @Override InputStream read(String key) {
    return client.getObject(r -> r.bucket(bucket).key(prefix + key));
  }
  @Override int sweep(java.nio.file.Path marks, java.time.Instant cutoff, int limit) {
    int removed = 0;
    var pages = client.listObjectsV2Paginator(r -> r.bucket(bucket).prefix(prefix).maxKeys(256));
    for (var page : pages) {
      for (var object : page.contents()) {
        String key = object.key().substring(prefix.length());
        if (key.matches("[0-9a-f]{64}") && object.lastModified().isBefore(cutoff)
            && java.nio.file.Files.notExists(marks.resolve(key))) {
          client.deleteObject(r -> r.bucket(bucket).key(object.key()));
          if (++removed == limit) return removed;
        }
      }
    }
    return removed;
  }
  @Override public void close() { client.close(); }
}
