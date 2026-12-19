package org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler;

import java.io.Serializable;
import java.util.List;
import org.integratedmodelling.klab.api.digitaltwin.OccurrenceSchedule;
import org.integratedmodelling.klab.api.services.runtime.Actuator;

/** Durable registration, stored on its observation in the same transaction as the executable plan. */
public record OccurrenceRegistration(int version, String id, String planRevision,
    Actuator.ExecutionRole role, long bearerId, List<Schedule> schedules, String plan, long activationActivityId)
    implements Serializable {
  public static final String METADATA_KEY = "klab.scheduler.occurrence";
  public record Schedule(int computation, OccurrenceSchedule declaration, OccurrenceSchedule.Bound bound)
      implements Serializable {}

  /** Keep the accepted, possibly clipped, initial periods intact. Only inherited ends roll on. */
  TimeEmitter.Period nextPeriod(long completed, RealtimeGrid grid) {
    var bound = schedules.getFirst().bound();
    if (completed < bound.end()) return TimeEmitter.nextPeriod(bound, completed);
    if (grid == null || role == Actuator.ExecutionRole.SAMPLED_RESOURCE) return null;
    long end = Long.MAX_VALUE;
    for (var entry : schedules) {
      var declaration = entry.declaration();
      if (declaration.source() != OccurrenceSchedule.Source.CONTEXT_GEOMETRY
          && declaration.source() != OccurrenceSchedule.Source.OBSERVER_GEOMETRY
          && !declaration.end().isEmpty()) {
        end = Math.min(end, java.time.Instant.parse(declaration.end()).toEpochMilli());
      }
    }
    if (completed >= end) return null;
    long next = grid.nextModelEnd(bound, completed);
    if (next <= completed) throw new IllegalArgumentException("Non-advancing temporal cadence");
    return new TimeEmitter.Period(completed, Math.min(next, end));
  }
  /** Version-one registrations remain executable after an upgrade. */
  public OccurrenceRegistration(int version, String id, String planRevision,
      Actuator.ExecutionRole role, long bearerId, List<Schedule> schedules, String plan) {
    this(version, id, planRevision, role, bearerId, schedules, plan, 0);
  }
  public OccurrenceRegistration {
    if ((version != 1 && version != 2) || (version == 2 && activationActivityId <= 0)
        || (version == 1 && activationActivityId != 0) || id == null || id.isBlank() || planRevision == null || planRevision.isBlank()
        || role == null || role == Actuator.ExecutionRole.INITIALIZATION || plan == null || plan.isBlank()
        || schedules == null || schedules.isEmpty()) {
      throw new IllegalArgumentException("Incomplete occurrence registration");
    }
    schedules = List.copyOf(schedules);
  }
}
