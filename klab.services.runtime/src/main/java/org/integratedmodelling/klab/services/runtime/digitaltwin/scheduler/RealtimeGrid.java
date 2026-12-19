package org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler;

import java.util.HashMap;
import java.util.Map;
import org.integratedmodelling.klab.api.digitaltwin.OccurrenceSchedule;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.geometry.impl.GeometryImpl;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;

/** Clock and model boundaries for one active deployment, reconstructed from its saved grid. */
final class RealtimeGrid {
  final long initialEnd;
  final long origin;
  private final OccurrenceSchedule.Cadence cadence;
  private final boolean endAtLaunch;
  // Only accessed during synchronized dispatch. A queue rebuild must not replay calendar history.
  private final Map<OccurrenceSchedule.Bound, Long> firstCalendarEnds = new HashMap<>();

  RealtimeGrid(Geometry.Dimension time) {
    var parameters = time.getParameters();
    initialEnd = parameters.get(GeometryImpl.PARAMETER_TIME_END, Long.class);
    endAtLaunch = Boolean.parseBoolean(String.valueOf(parameters.get(GeometryImpl.PARAMETER_TIME_END_AT_LAUNCH)));
    origin = endAtLaunch ? parameters.get(GeometryImpl.PARAMETER_TIME_START, Long.class) : initialEnd;
    cadence = new OccurrenceSchedule.Cadence(
        parameters.get(GeometryImpl.PARAMETER_TIME_SCOPE, Double.class),
        Time.Resolution.Type.parse(parameters.get(GeometryImpl.PARAMETER_TIME_SCOPE_UNIT, String.class)));
  }

  long nextTick(long tick, long now) {
    return nextBoundary(cadence, tick, now);
  }

  long nextModelEnd(OccurrenceSchedule.Bound bound, long completed) {
    var step = new OccurrenceSchedule.Cadence(bound.step(), bound.unit());
    // Only the first live interval can start at a partial step. Keep each model's own phase.
    if (!endAtLaunch || completed != initialEnd || bound.end() != initialEnd)
      return step.advance(completed);
    if (step.unit().isRegular()) return nextBoundary(step, bound.anchor(), completed);
    return firstCalendarEnds.computeIfAbsent(bound,
        key -> nextBoundary(step, key.anchor(), completed));
  }

  /** First boundary strictly after the cursor, including when it falls exactly on the grid. */
  private static long nextBoundary(OccurrenceSchedule.Cadence step, long anchor, long cursor) {
    if (anchor > cursor) return anchor;
    if (step.unit().isRegular()) {
      long width = step.advance(0);
      long offset = Math.floorMod(Math.floorMod(cursor, width) - Math.floorMod(anchor, width), width);
      return Math.addExact(cursor, width - offset);
    }
    // Preserve native month/year recurrence, including clipping at the end of shorter months.
    for (int i = 0; i < 1_000_000; i++) {
      long next = step.advance(anchor);
      if (next <= anchor) throw new IllegalStateException("Non-advancing observer clock");
      if (next > cursor) return next;
      anchor = next;
    }
    throw new IllegalArgumentException("Temporal phase exceeds supported anchor count");
  }
}
