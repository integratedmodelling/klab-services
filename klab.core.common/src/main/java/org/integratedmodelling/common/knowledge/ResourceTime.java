package org.integratedmodelling.common.knowledge;

import java.util.*;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.digitaltwin.OccurrenceSchedule;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;

/** Temporal evidence is scoped to one resource invocation. No changes to the catalog descriptor. */
public final class ResourceTime {
  private ResourceTime() {}

  public static final String DECLARATION = "klab.resource.time.v1";
  public static final String SUPPORT = "klab.resource.support.v1";
  private static final String SAMPLES = "klab.resource.instantSamples.v1";
  public static final String PLAN = "resourceTimePlan.";
  public static final String BINDING = "klab.resource.binding.v1";
  public static final String HEADER = "X-Klab-Resource-Binding";

  public record Declaration(ResourceGeometry.Timeline time, boolean dynamic, long revision,
                            String version, String adapter) {}

  /** Half-open interval. A zero-length interval is evidence for one instant only. */
  public record Span(long start, long end, long source, String token) {
    public Span {
      if (end < start) throw new IllegalArgumentException("Invalid resource interval");
    }
    public boolean contains(long from, long to) {
      return from >= start && to <= end && (from < end || start == end);
    }
    public Span clip(long from, long to) {
      if (!contains(from, to)) throw new IllegalArgumentException("Outside resource support");
      return new Span(from, to, source, token);
    }
  }

  public record Support(List<Span> spans) {
    public Support {
      spans = List.copyOf(spans);
      long previous = Long.MIN_VALUE;
      for (var span : spans) {
        if (span.start < previous) throw new IllegalArgumentException("Overlapping resource selection");
        previous = span.end;
      }
    }
    public Span at(long instant) {
      int low = 0, high = spans.size();
      while (low < high) {
        int mid = (low + high) >>> 1;
        if (spans.get(mid).start <= instant) low = mid + 1;
        else high = mid;
      }
      var found = low == 0 ? null : spans.get(low - 1);
      return found != null && found.contains(instant, instant) ? found : null;
    }
  }

  public record Plan(String invocation, Declaration declaration, Support selection) {
    public void verify(Resource resource) {
      if (resource.getTimestamp() != declaration.revision
          || !Objects.equals(Objects.toString(resource.getVersion(), ""), declaration.version)
          || !Objects.equals(resource.getAdapterType(), declaration.adapter)
          || !Objects.equals(ResourceGeometry.declaration(resource.getGeometry()), declaration.time)
          || !Objects.equals(org.integratedmodelling.klab.api.knowledge.Urn.of(invocation).toInvocationString(),
              org.integratedmodelling.klab.api.knowledge.Urn.of(resource.getUrn()).toInvocationString()))
        throw new IllegalStateException("Resource changed since temporal selection. Resolve again.");
    }
  }

  public static ResourceImpl detached(Resource source) {
    var copy = Utils.Json.parseObject(Utils.Json.asString(source), ResourceImpl.class);
    copy.getMetadata().remove(SUPPORT);
    copy.getMetadata().remove(SAMPLES);
    copy.getMetadata().remove(BINDING);
    return copy;
  }

  public static void describe(Resource resource, boolean dynamic, Map<String, Object> metadata) {
    var geometry = resource.getGeometry();
    if (geometry == null || geometry.dimension(Geometry.Dimension.Type.TIME) == null) return;
    var time = ResourceGeometry.declaration(geometry);
    if (time == null || time.start() == null || time.type() == Time.Type.REAL) return;
    metadata.put(DECLARATION, Utils.Json.asString(new Declaration(time, dynamic,
        resource.getTimestamp(), Objects.toString(resource.getVersion(), ""), resource.getAdapterType())));
  }

  public static void publish(Resource copy, List<Span> spans) {
    copy.getMetadata().remove(SAMPLES);
    copy.getMetadata().put(SUPPORT, Utils.Json.asString(new Support(spans)));
  }

  /** Opt in only when the encoder selects all samples in the requested half-open step.
   * Other point evidence still describes a single instant. */
  public static void publishSamples(Resource copy, List<Span> samples) {
    publish(copy, samples);
    copy.getMetadata().put(SAMPLES, Boolean.TRUE);
  }

  /** After checking native evidence against the source, assign only occupied request steps.
   * A step aggregate is bound at its start and has no per-sample execution token. */
  public static Support forRequest(Resource copy, Support verified, ResourceGeometry.Timeline request) {
    if (!Boolean.TRUE.equals(copy.getMetadata().get(SAMPLES))) return verified;
    var steps = new Remaining(request);
    long anchor = request.start(), end = request.end();
    var occupied = new ArrayList<Span>();
    for (var point : verified.spans()) {
      long at = point.start();
      if (point.end() != at || point.source() != at || point.token() != null
          || at < request.start() || at > end)
        throw new IllegalArgumentException("Expected unbound instant samples in the requested time range");
      if (at == end && !request.start().equals(request.end())) continue;
      if (!occupied.isEmpty() && occupied.getLast().contains(at, at)) continue;
      if (steps.cadence != null) anchor = steps.boundary(anchor, at, false);
      long until = steps.cadence == null ? end : Math.min(end, steps.cadence.advance(anchor));
      if (until <= anchor && !request.start().equals(request.end()))
        throw new IllegalArgumentException("Invalid sample cadence");
      occupied.add(new Span(anchor, until, anchor, null));
    }
    return new Support(occupied);
  }

  public static Support evidence(Resource copy) {
    if (copy == null) throw new IllegalArgumentException("Missing contextualized resource");
    var value = copy.getMetadata().get(SUPPORT);
    if (value instanceof String text) return Utils.Json.parseObject(text, Support.class);
    // An ordinary contextualizer may simply narrow the descriptor to a bounded extent.
    var time = ResourceGeometry.timeline(copy.getGeometry());
    if (time == null || time.start() == null || time.end() == null)
      throw new IllegalArgumentException("Adapter did not establish temporal coverage");
    return new Support(List.of(new Span(time.start(), time.end(), time.start(), null)));
  }

  /** A static Logical state is usable after its observation date. Physical evidence needs an end. */
  public static Support declared(ResourceGeometry.Timeline source, ResourceGeometry.Timeline request) {
    long from = Math.max(source.start(), request.start());
    if (source.start().equals(source.end()))
      return new Support(List.of(new Span(source.start(), source.start(), source.start(), null)));
    boolean carry = source.logical() && !request.requiresPhysical();
    if (source.end() == null && !carry) {
      if (request.start().equals(request.end()) && source.start().equals(request.start()) && source.logical())
        return new Support(List.of(new Span(from, from, from, null)));
      return new Support(List.of());
    }
    long to = source.end() == null ? request.end() : Math.min(source.end(), request.end());
    if (to < from || to == from && (!request.start().equals(request.end())
        || source.end() != null && from == source.end())) return new Support(List.of());
    return new Support(List.of(new Span(from, to, source.start(), null)));
  }

  /** Assign entire output steps once, in model priority order. Never round a gap away. */
  public static final class Remaining {
    // Store only unassigned ranges, even for very fine grids. Each endpoint is a step boundary.
    private final NavigableMap<Long, Long> gaps = new TreeMap<>();
    private final OccurrenceSchedule.Cadence cadence;

    public Remaining(ResourceGeometry.Timeline request) {
      long start = request.start(), end = request.end();
      if (end < start) throw new IllegalArgumentException("Reversed request");
      gaps.put(start, end);
      cadence = request.type() == Time.Type.GRID && start < end
          ? new OccurrenceSchedule.Cadence(request.step() == null ? 1 : request.step(), request.unit())
          : null;
    }

    private long boundary(long anchor, long value, boolean roundUp) {
      if (anchor == value) return anchor;
      if (cadence.unit().isRegular()) {
        long step = (long) (cadence.step() * cadence.unit().getMilliseconds());
        long remainder = Math.floorMod(Math.floorMod(value, step) - Math.floorMod(anchor, step), step);
        if (remainder == 0) return value;
        return roundUp ? Math.addExact(value, step - remainder) : value - remainder;
      }
      while (anchor < value) {
        long next = cadence.advance(anchor);
        if (next <= anchor) throw new IllegalArgumentException("Invalid calendar cadence");
        if (next > value) return roundUp ? next : anchor;
        anchor = next;
      }
      return anchor;
    }

    public Support claim(Support available) {
      var claimed = new ArrayList<Span>();
      for (var span : available.spans) {
        var key = gaps.floorKey(span.start);
        if (key == null) key = gaps.ceilingKey(span.start);
        while (key != null && key <= span.end) {
          long start = key, end = gaps.get(key);
          key = gaps.higherKey(key);
          long from = start, to = end;
          if (!span.contains(start, end)) {
            if (cadence == null || span.start >= end || span.end <= start) continue;
            if (span.start > start) from = boundary(start, span.start, true);
            if (from >= end || from >= span.end) continue;
            if (span.end < end) to = boundary(from, span.end, false);
            if (from >= to) continue;
          }
          claimed.add(span.clip(from, to));
          gaps.remove(start);
          if (start < from) gaps.put(start, from);
          if (to < end) gaps.put(to, end);
        }
      }
      return new Support(claimed);
    }

    public boolean complete() { return gaps.isEmpty(); }
    public Long firstGap() { return gaps.isEmpty() ? null : gaps.firstKey(); }
  }
}
