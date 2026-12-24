package org.integratedmodelling.klab.services.runtime;

import org.integratedmodelling.common.knowledge.ResourceGeometry;
import org.integratedmodelling.common.knowledge.ResourceTime;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.digitaltwin.OccurrenceSchedule;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.integratedmodelling.klab.api.services.runtime.Actuator;

/** One immutable selection per computation. Event routing happens before acquiring writable shards. */
final class ResourceExecution {
  private final ResourceTime.Plan plan;
  private final long initial;
  private final long firstEnd;
  private Resource cached;
  private String binding;

  ResourceExecution(ResourceTime.Plan plan, Geometry target, Resource source) {
    this(plan, target, source, true);
  }

  ResourceExecution(ResourceTime.Plan plan, Geometry target, Resource source, boolean sampled) {
    this.plan = plan;
    if (plan.invocation() != null) plan.verify(source);
    var time = ResourceGeometry.declaration(Geometry.forTransport(target));
    initial = time.start();
    firstEnd = sampled && time.type() == Time.Type.GRID
        ? Math.min(time.end(), new OccurrenceSchedule.Cadence(
            time.step() == null ? 1 : time.step(), time.unit()).advance(initial))
        : time.end();
  }

  static ResourceTime.Plan read(Actuator actuator, int index) {
    var value = actuator.getData().get(ResourceTime.PLAN + index);
    return value == null ? null : Utils.Json.parseObject(value.toString(), ResourceTime.Plan.class);
  }

  private static boolean scheduled(Scheduler.Event event) {
    return event != null && event.hasTime() && event.getType() != Scheduler.Event.Type.INITIALIZATION;
  }

  /** Reopen exactly one writer on a scheduled restore, before fetching any catalog members. */
  static int writer(Actuator actuator, long from, long to) {
    int writer = -1;
    int writers = SampledResource.writerCount(actuator);
    for (int i = 0; i < writers; i++) {
      var span = read(actuator, i).selection().at(from);
      if (span == null || !span.contains(from, to)) continue;
      if (writer != -1) throw new IllegalStateException("Competing resource writers");
      writer = i;
    }
    if (writer == -1) throw new IllegalStateException("Missing resource writer");
    return writer;
  }

  ResourceTime.Span selected(Scheduler.Event event) {
    long from = scheduled(event) ? event.getTime().getStart().getMilliseconds() : initial;
    long to = scheduled(event) ? event.getTime().getEnd().getMilliseconds() : firstEnd;
    var span = plan.selection().at(from);
    return span != null && span.contains(from, to) ? span.clip(from, to) : null;
  }

  boolean contextualized() { return plan.declaration().dynamic(); }

  synchronized Resource bind(Resource original, Scheduler.Event event) {
    var token = selected(event).token();
    if (token == null) return original;
    if (!token.equals(binding)) {
      cached = ResourceTime.detached(original);
      cached.getMetadata().put(ResourceTime.BINDING, token);
      binding = token;
    }
    return cached;
  }

  Geometry geometry(Geometry shard, Scheduler.Event event) {
    var span = selected(event);
    if (span.start() == span.end()) return shard;
    return ResourceGeometry.updateTime(Geometry.forTransport(shard),
        new ResourceGeometry.Timeline(span.start(), span.end(), Time.Type.PHYSICAL, null, null));
  }
}
