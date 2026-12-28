package org.integratedmodelling.klab.api.knowledge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection;

/**
 * Read-only membership snapshot for a distributed quality query. The virtual observation has
 * no storage of its own. Its metadata carries durable pairs and compact change detectors, never
 * the members' geometries, values or storage handles. Decode once with {@link #from} and request
 * pages in the original context.
 *
 * <p>Each page reads the current, visible observations. It rejects missing, moved, retyped or
 * incomplete results. Changes to values on the same support are visible. Re-submit the query to
 * refresh membership after classification, discovery or worldview changes. This descriptor does
 * not authorize execution or establish current semantic completeness.
 */
public final class DistributedQualityView {
  private record Pair(long member, long quality, String stamp) {}
  private record Entry(Observation member, Observation quality) implements MemberQualityCollection.Entry {
    public Observation getMember() { return member; }
    public Observation getQuality() { return quality; }
  }

  private final String context;
  private final List<Pair> pairs;

  private DistributedQualityView(String context, List<Pair> pairs) {
    this.context = context;
    this.pairs = List.copyOf(pairs);
  }

  /** Format a complete, freshly validated collection without registering a container quality. */
  public static Observation create(Observation request, MemberQualityCollection collection, ContextScope scope) {
    var context = context(scope);
    if (request == null || request.getGeometry() == null || request.getObservable() == null
        || !request.getObservable().is(SemanticType.QUALITY) || request.getObservable().getUrn() == null
        || collection == null || !Objects.equals(collection.getObserverId(),
            scope.getObserver() == null ? null : scope.getObserver().getId()))
      throw new IllegalArgumentException("Invalid distributed quality result");
    var result = new ObservationImpl();
    result.setId(Observation.QUERY_ID);
    result.setObservable(request.getObservable());
    result.setUrn(request.getUrn());
    result.setName(request.getName());
    result.mergeAnnotations(request);
    result.setGeometry(Geometry.forTransport(request.getGeometry()));
    result.setResolvedCoverage(1);
    result.setChildrenCount(collection.getEntries().size());
    var rows = new ArrayList<List<?>>(collection.getEntries().size());
    var seen = new HashSet<Long>();
    var digest = digest();
    for (var entry : collection.getEntries()) {
      var member = entry.getMember();
      var quality = entry.getQuality();
      requirePair(member, quality);
      unique(seen, member.getId(), quality.getId());
      rows.add(List.of(member.getId(), quality.getId(), stamp(digest, member, quality)));
    }
    result.getMetadata().put(Metadata.IM_QUERY_COVERAGE, 1.0);
    result.getMetadata().put(Metadata.IM_QUERY_GEOMETRY, result.getGeometry().encode());
    result.getMetadata().put(DistributedQualityBinding.VIEW_KEY, Map.of(
        "version", 1, "context", context, "requested", request.getObservable().getUrn(),
        "support", result.getGeometry().key(), "pairs", List.copyOf(rows)));
    return result;
  }

  /** Parse and check the portable descriptor. No graph reads or model lookups are needed. */
  public static DistributedQualityView from(Observation result) {
    if (result == null || result.isEmpty() || result.getId() != Observation.QUERY_ID
        || result.getResolvedCoverage() != 1 || result.getGeometry() == null
        || result.getObservable() == null || !result.getObservable().is(SemanticType.QUALITY)
        || !(result.getMetadata().get(DistributedQualityBinding.VIEW_KEY) instanceof Map<?, ?> data)
        || number(data.get("version")) != 1 || !(data.get("context") instanceof String context)
        || !Objects.equals(data.get("requested"), result.getObservable().getUrn())
        || !Objects.equals(data.get("support"), result.getGeometry().key())
        || !(data.get("pairs") instanceof List<?> rows) || rows.size() != result.getChildrenCount())
      throw new IllegalArgumentException("Invalid distributed quality view");
    var seen = new HashSet<Long>();
    var pairs = new ArrayList<Pair>(rows.size());
    for (var value : rows) {
      if (!(value instanceof List<?> row) || row.size() != 3 || !(row.get(2) instanceof String stamp)
          || stamp.length() != 43)
        throw new IllegalArgumentException("Invalid distributed quality pair");
      var member = number(row.get(0));
      var quality = number(row.get(1));
      unique(seen, member, quality);
      pairs.add(new Pair(member, quality, stamp));
    }
    return new DistributedQualityView(context, pairs);
  }

  public int size() { return pairs.size(); }

  /** Return detached entries in discovery order. An offset at or beyond the end is valid. */
  public List<MemberQualityCollection.Entry> page(ContextScope scope, int offset, int limit) {
    if (offset < 0 || limit < 0) throw new IllegalArgumentException("Negative offset or limit");
    if (!context.equals(context(scope)))
      throw new IllegalStateException("Distributed quality context or observer changed");
    if (offset >= size() || limit == 0) return List.of();
    int end = offset + Math.min(limit, size() - offset);
    var entries = new ArrayList<MemberQualityCollection.Entry>(end - offset);
    var digest = digest();
    for (int i = offset; i < end; i++) {
      var pair = pairs.get(i);
      var member = scope.getObservation(pair.member());
      var quality = scope.getObservation(pair.quality());
      requirePair(member, quality);
      if (member.getId() != pair.member() || quality.getId() != pair.quality()
          || !pair.stamp().equals(stamp(digest, member, quality)))
        throw new IllegalStateException("Distributed quality identity or support changed");
      entries.add(new Entry(Observation.forTransport(member), Observation.forTransport(quality)));
    }
    return List.copyOf(entries);
  }

  private static void requirePair(Observation member, Observation quality) {
    if (!SingularContextBinding.discoveredMember(member) || quality == null || quality.isEmpty()
        || quality.getParentId() != member.getId() || quality.getGeometry() == null
        || quality.getObservable() == null || !quality.getObservable().is(SemanticType.QUALITY)
        || !Double.isFinite(quality.getResolvedCoverage()) || quality.getResolvedCoverage() < 1 - 1e-9)
      throw new IllegalStateException("Missing, incomplete or misparented native quality");
  }

  private static void unique(HashSet<Long> seen, long member, long quality) {
    if (member <= 0 || quality <= 0 || !seen.add(member) || !seen.add(quality))
      throw new IllegalArgumentException("Expected distinct durable member and quality IDs");
  }

  private static long number(Object value) {
    if (value instanceof Long id) return id;
    if (value instanceof Integer id) return id;
    throw new IllegalArgumentException("Expected an integral identifier");
  }

  private static String context(ContextScope scope) {
    if (scope == null || scope.getId() == null || scope.isInterrupted()
        || scope.getCurrentTransaction() != null && scope.getCurrentTransaction().isFailed())
      throw new IllegalStateException("Inactive distributed quality context");
    var digest = digest();
    add(digest, scope.getId());
    return stamp(digest, scope.getContextObservation(), scope.getObserver());
  }

  private static MessageDigest digest() {
    try { return MessageDigest.getInstance("SHA-256"); }
    catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
  }

  private static void add(MessageDigest digest, String value) {
    digest.update(String.valueOf(value).getBytes(StandardCharsets.UTF_8));
    digest.update((byte) 0);
  }

  private static String stamp(MessageDigest digest, Observation... observations) {
    for (var observation : observations) {
      if (observation == null) {
        add(digest, "absent");
        continue;
      }
      add(digest, Long.toString(observation.getId()));
      add(digest, observation.getUrn());
      add(digest, observation.getObservable().getUrn());
      add(digest, observation.getGeometry() == null ? null : observation.getGeometry().key());
    }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest());
  }
}
