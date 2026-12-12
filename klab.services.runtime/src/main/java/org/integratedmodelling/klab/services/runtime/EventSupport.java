package org.integratedmodelling.klab.services.runtime;

import java.util.IdentityHashMap;
import java.util.List;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.ObservedEvent;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;

/** Validation shared by event instantiation and durable lifecycle registration. */
public final class EventSupport {
  private EventSupport() {}
  public static boolean individual(Observation observation) {
    return observation.getObservable().is(SemanticType.EVENT)
        && !observation.getObservable().getSemantics().isCollective();
  }
  public static Time validate(Observation observation, Scheduler.Event invocation) {
    if (!individual(observation)) throw new IllegalArgumentException("Expected an individual event");
    var time = GeometryRepository.INSTANCE.scale(observation.getGeometry()).getTime();
    if (time == null || time.getStart() == null || time.getEnd() == null
        || time.getStart().getMilliseconds() >= time.getEnd().getMilliseconds()
        || time.size() != 1 || time.getTimeType() == Time.Type.INITIALIZATION
        || time.getTimeType() == Time.Type.GRID || time.getStep() != null)
      throw new IllegalArgumentException("An event requires one bounded atomic period of positive duration");
    if (invocation != null && !Boolean.TRUE.equals(observation.getMetadata().get(ObservedEvent.SOURCE_REPORTED))) {
      if (invocation.getType() == Scheduler.Event.Type.INITIALIZATION)
        throw new IllegalArgumentException("Events cannot be instantiated at INIT");
      long now = invocation.getBoundary() == Scheduler.Event.Boundary.NONE
          ? invocation.getTime().getStart().getMilliseconds() : invocation.getInstant().getMilliseconds();
      if (time.getStart().getMilliseconds() < now)
        throw new IllegalArgumentException("An event cannot start before its instantiation time");
    }
    return time;
  }

  /** Repeated source reports may resolve to an event whose START has already committed. */
  static void markPending(List<Observation> events, DigitalTwin.Transaction transaction) {
    var changed = transaction == null ? null : new IdentityHashMap<Observation, Object>();
    for (var event : events) {
      var metadata = event.getMetadata();
      if (Boolean.TRUE.equals(metadata.get(ObservedEvent.STARTED)) || ObservedEvent.pending(event)) continue;
      var previous = metadata.put(ObservedEvent.PENDING, true);
      if (changed != null) changed.put(event, previous);
    }
    if (changed != null && !changed.isEmpty()) transaction.afterRollback(() -> changed.forEach((event, previous) -> {
      if (previous == null) event.getMetadata().remove(ObservedEvent.PENDING);
      else event.getMetadata().put(ObservedEvent.PENDING, previous);
    }));
  }
}
