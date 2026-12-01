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
  private final software.amazon.awssdk.services.s3.presigner.S3Presigner.Builder signing;
  private software.amazon.awssdk.services.s3.presigner.S3Presigner signer;
  private final String bucket, prefix, attempts;

  S3RevisionObjects(URI location, String scope) {
    this(location,scope,System.getProperty("klab.storage.s3.endpoint",""),System.getProperty("klab.storage.s3.region",""),
        software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider.builder().build());
  }

  S3RevisionObjects(URI location, String scope, String endpoint, String region,
                    software.amazon.awssdk.auth.credentials.AwsCredentialsProvider credentials) {
    bucket = location.getHost();
    if (bucket == null || location.getUserInfo() != null || location.getPort() != -1
        || location.getQuery() != null || location.getFragment() != null)
      throw new IllegalArgumentException("Expected s3://bucket[/prefix]");
    String path = location.getPath().replaceAll("^/+|/+$", "");
    String base = path.isEmpty() ? "" : path + "/";
    prefix = base + scope + "/";
    attempts = base + "attempts/" + scope + "/";
    var builder = S3Client.builder().httpClientBuilder(UrlConnectionHttpClient.builder());
    signing = software.amazon.awssdk.services.s3.presigner.S3Presigner.builder().credentialsProvider(credentials);
    builder.credentialsProvider(credentials);
    if (!region.isBlank()) {
      builder.region(Region.of(region));
      signing.region(Region.of(region));
    }
    if (!endpoint.isBlank()) {
      builder.endpointOverride(URI.create(endpoint)).forcePathStyle(true);
      signing.endpointOverride(URI.create(endpoint)).serviceConfiguration(
          software.amazon.awssdk.services.s3.S3Configuration.builder().pathStyleAccessEnabled(true).build());
    }
    client = builder.build();
  }

  private synchronized software.amazon.awssdk.services.s3.presigner.S3Presigner signer() {
    if (signer == null) signer = signing.build();
    return signer;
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
  String inputGrant(String digest, java.time.Duration ttl) {
    return signer().presignGetObject(r -> r.signatureDuration(ttl).getObjectRequest(
        b -> b.bucket(bucket).key(prefix + checkKey(digest)))).url().toString();
  }

  private String attemptKey(java.util.UUID job, int partition, int page) {
    return attempts + job + "/" + partition + "/" + page;
  }

  String outputGrant(java.util.UUID job, int partition, int page, java.time.Duration ttl) {
    return signer().presignPutObject(r -> r.signatureDuration(ttl).putObjectRequest(
        b -> b.bucket(bucket).key(attemptKey(job,partition,page)))).url().toString();
  }

  byte[] staged(java.util.UUID job, int partition, int page, int length, String digest) throws java.io.IOException {
    try (var stream = client.getObject(b -> b.bucket(bucket).key(attemptKey(job,partition,page)))) {
      byte[] data = stream.readNBytes(length + 1);
      if (data.length != length || !hash(data).equals(checkKey(digest))) throw new java.io.IOException("Spark output receipt failed verification");
      reads.increment();
      bytesRead.add(data.length);
      return data;
    }
  }

  @Override public void close() {
    try { if (signer != null) signer.close(); } finally { client.close(); }
  }
}
