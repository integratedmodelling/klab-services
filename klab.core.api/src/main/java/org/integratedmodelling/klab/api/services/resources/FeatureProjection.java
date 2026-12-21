package org.integratedmodelling.klab.api.services.resources;

import java.util.*;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.scope.Scope;

/** A complete, read-only projection of an object resource. No observation or twin is involved. */
public record FeatureProjection(
    String invocation, String version, long timestamp, String coverage, List<String> fields,
    String context, String snapshot, boolean allKeys, List<Feature> features) {

  // The catalog treats dots in persisted metadata keys as nested document paths.
  public static final String LINKED = "im:linkedFeaturesV1";
  public static final String REGION = "im:featureRegionV1";
  public static final String HEADER = "X-Klab-Feature-Region";

  public FeatureProjection {
    fields = List.copyOf(fields);
    features = List.copyOf(features);
    if (features.size() > 50_000 || snapshot == null || snapshot.isBlank())
      throw new IllegalArgumentException("Invalid feature projection");
  }

  /** Null geometry requests only the descriptor. Path is ordered, with the consumer first. */
  public record Request(String invocation, String geometry, List<String> fields, List<String> path,
                        boolean requireAllKeys) {
    public Request {
      if (invocation == null || invocation.isBlank() || invocation.length() > 4096
          || geometry != null && (geometry.isBlank() || geometry.length() > 262144)
          || fields.isEmpty() || fields.size() > 64 || path.size() >= 12)
        throw new IllegalArgumentException("Invalid or oversized feature request");
      fields = List.copyOf(new TreeSet<>(fields));
      for (String field : fields)
        if (field.isBlank() || field.length() > 256) throw new IllegalArgumentException("Invalid metadata key");
      path = List.copyOf(path);
      var visited = new HashSet<String>();
      for (String item : path) {
        if (item.length() > 4096 || !visited.add(Urn.of(item).getUrn()))
          throw new IllegalArgumentException("Invalid or cyclic feature dependency");
      }
      var urn = Urn.of(invocation);
      if (visited.contains(urn.getUrn())) throw new IllegalArgumentException("Cyclic feature dependency");
      invocation = urn.toInvocationString();
    }

    public List<String> nextPath() {
      var result = new ArrayList<>(path);
      result.add(invocation);
      return List.copyOf(result);
    }

    public Geometry target() { return geometry == null ? null : Geometry.create(geometry); }
  }

  /** Geometry contains native support only, without synthetic contextual time or clipping. */
  public record Feature(String id, String geometry, Map<String, Object> metadata) {
    public Feature {
      if (id == null || id.isBlank() || id.length() > 4096 || geometry == null || geometry.isBlank())
        throw new IllegalArgumentException("Feature identity and geometry are required");
      metadata = Map.copyOf(metadata);
      for (Object value : metadata.values()) {
        if (!(value instanceof String || value instanceof Boolean
            || value instanceof Number number && Double.isFinite(number.doubleValue())))
          throw new IllegalArgumentException("Expected scalar feature metadata");
      }
    }
  }

  /** Optional interface on a thread-safe resource adapter. All pages must succeed or throw. */
  public interface Reader {
    default void validateFields(Resource resource, Request request, Scope scope) {}
    /** Non-null only for leaf sources safe to snapshot within an authorized transaction. */
    default String featureRevision(Resource resource, Request request, Scope scope) { return null; }
    void readFeatures(Resource resource, Request request, Scope scope, Sink sink) throws Exception;
  }

  public interface Sink {
    void add(String identity, String geometry, Map<String, ?> properties);
    /** Only for a read covering the full key domain, before context filtering. */
    void completeKeyDomain();
  }

  /** Optional in-process scope binding. Only use the exact authorized invocation and context. */
  public interface Bindings {
    FeatureProjection boundFeatures(Request request);
  }
}
