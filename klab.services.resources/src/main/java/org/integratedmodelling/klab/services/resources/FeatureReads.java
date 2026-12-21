package org.integratedmodelling.klab.services.resources;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.resources.FeatureProjection;
import org.integratedmodelling.klab.api.services.resources.FeatureProjection.*;

/** One owner-local bounded snapshot per authorized transaction, never a shared access decision. */
final class FeatureReads {
  private record Key(String caller, String context, String transaction, Reader reader, String revision,
                     String version, long timestamp, Request request) {}
  private record Entry(FeatureProjection result, int bytes) {}

  private final Cache<Key, Entry> cache = Caffeine.newBuilder()
      .expireAfterWrite(Duration.ofMinutes(2)).maximumWeight(64L << 20)
      .weigher((Key key, Entry entry) -> 1024 + entry.bytes * 3 + entry.result.features().size() * 256
          + key.request.geometry().length() * 2).build();

  FeatureProjection read(Resource resource, Reader reader, Request request, Scope scope) {
    check(scope);
    reader.validateFields(resource, request, scope);
    var version = String.valueOf(resource.getVersion());
    var coverage = resource.getGeometry() == null ? "1" : resource.getGeometry().encode();
    if (request.geometry() == null)
      return new FeatureProjection(request.invocation(), version, resource.getTimestamp(), coverage,
          request.fields(), null, "descriptor", false, List.of());
    if (scope instanceof Bindings bindings) {
      var bound = bindings.boundFeatures(request);
      if (bound != null && request.invocation().equals(bound.invocation())
          && request.geometry().equals(bound.context()) && request.fields().equals(bound.fields())
          && version.equals(bound.version()) && resource.getTimestamp() == bound.timestamp()
          && (!request.requireAllKeys() || bound.allKeys())) return bound;
    }
    if (scope instanceof ContextScope context && context.getTransactionId() != null
        && !context.getTransactionId().isBlank() && context.getId() != null) {
      var revision = reader.featureRevision(resource, request, scope);
      if (revision != null) {
        var key = new Key(context.getUser().getUsername(), context.getId(), context.getTransactionId(),
            reader, revision, version, resource.getTimestamp(), request);
        var entry = cache.get(key, ignored -> load(resource, reader, request, scope, coverage, version));
        check(scope);
        return entry.result;
      }
    }
    return load(resource, reader, request, scope, coverage, version).result;
  }

  private static void check(Scope scope) {
    if (scope.isInterrupted() || Thread.currentThread().isInterrupted())
      throw new java.util.concurrent.CancellationException("Feature read interrupted");
  }

  private Entry load(Resource resource, Reader reader, Request request, Scope scope,
                     String coverage, String version) {
    var collector = new Collector(request, scope);
    try {
      reader.readFeatures(resource, request, scope, collector);
    } catch (RuntimeException e) {
      throw e;
    } catch (Exception e) {
      if (e instanceof InterruptedException) Thread.currentThread().interrupt();
      throw new IllegalStateException("Cannot complete feature projection for " + request.invocation(), e);
    }
    check(scope);
    if (request.requireAllKeys() && !collector.complete)
      throw new IllegalArgumentException("The producer cannot establish complete key coverage");
    var projection = new FeatureProjection(request.invocation(), version, resource.getTimestamp(),
        coverage, request.fields(), request.geometry(), UUID.randomUUID().toString(),
        collector.complete, collector.features);
    return new Entry(projection, collector.bytes);
  }

  private static final class Collector implements Sink {
    final Request request;
    final Scope scope;
    final Set<String> ids = new HashSet<>();
    final List<Feature> features = new ArrayList<>();
    int bytes;
    boolean complete;

    Collector(Request request, Scope scope) {
      this.request = request;
      this.scope = scope;
    }

    @Override public void completeKeyDomain() { complete = true; }

    @Override public void add(String identity, String geometry, Map<String, ?> properties) {
      check(scope);
      if (!ids.add(identity)) throw new IllegalArgumentException("Repeated source feature identity");
      var values = new LinkedHashMap<String,Object>();
      for (String field : request.fields()) {
        var value = properties.get(field);
        if (value == null) throw new IllegalArgumentException("Missing feature property " + field);
        values.put(field, value);
      }
      var feature = new Feature(identity, geometry, values);
      bytes = Math.addExact(bytes, Utils.Json.asString(feature).getBytes(StandardCharsets.UTF_8).length + 1);
      if (bytes > 16 * 1024 * 1024 || features.size() >= 50_000)
        throw new IllegalArgumentException("Feature projection exceeds resource limits");
      features.add(feature);
    }
  }
}
