package org.integratedmodelling.klab.services.runtime.digitaltwin;

import org.integratedmodelling.klab.api.digitaltwin.ContextEvent;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.observation.scale.Scale;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;

/** The same occupied/perceived extent rules apply at publication, replay and contact. */
public final class AgentPerception {
  private AgentPerception() {}

  public static Scale scale(String definition) {
    if (definition == null || definition.isBlank()) return null;
    return scale(Geometry.create(definition));
  }

  public static Scale scale(Geometry geometry) {
    return geometry == null || geometry.isUniversal() || geometry.isEmpty()
        ? null
        : Scale.create(geometry);
  }

  public static boolean overlaps(Time time, long start, long end) {
    if (time == null || time.getStart() == null || time.getEnd() == null) return false;
    long a = time.getStart().getMilliseconds(), b = time.getEnd().getMilliseconds();
    return a == b
        ? start <= a && (a < end || a == end && start == end)
        : start == end ? a <= start && start < b : start < b && a < end;
  }

  public static boolean sees(Scale perceived, Scale target) {
    if (perceived == null || target == null) return false;
    if (perceived.getTime() != null && target.getTime() != null) {
      var t = target.getTime();
      if (t.getStart() == null
          || t.getEnd() == null
          || !overlaps(
              perceived.getTime(), t.getStart().getMilliseconds(), t.getEnd().getMilliseconds()))
        return false;
    }
    if (perceived.getSpace() == null || target.getSpace() == null)
      return perceived.getSpace() == null
          && target.getSpace() == null
          && perceived.getTime() != null
          && target.getTime() != null;
    return perceived
        .getSpace()
        .getGeometricShape()
        .intersects(target.getSpace().getGeometricShape());
  }

  public static boolean forwardedOccurrence(ContextEvent.Fact fact) {
    return fact.data().containsKey("sourceContextId")
        && (fact.resolvedEvent() || ContextEvent.BOUNDARY.equals(fact.type()));
  }

  /** A projected subject number never establishes local ownership. Intersect the actual
   * event geometry with agent perception or the occupied geometry of a passive task. */
  public static boolean seesOccurrence(Scale domain, ContextEvent.Fact fact, Scale footprint) {
    if (domain == null || footprint == null) return false;
    if (fact.data().containsKey("sourceEventId")
        && (domain.getSpace() == null || footprint.getSpace() == null)) return false;
    Object instant = ContextEvent.BOUNDARY.equals(fact.type())
        ? fact.data().get("instant") : fact.data().get("modelTime");
    if (!(instant instanceof Number time) || fact.data().containsKey("offset"))
      return sees(domain, footprint);
    if (domain.getTime() != null && !overlaps(domain.getTime(), time.longValue(), time.longValue()))
      return false;
    if (domain.getSpace() == null || footprint.getSpace() == null)
      return domain.getSpace() == null && footprint.getSpace() == null && domain.getTime() != null;
    return domain.getSpace().getGeometricShape().intersects(footprint.getSpace().getGeometricShape());
  }

  public static boolean visible(long binding, String kind, Scale domain, ContextEvent.Fact fact) {
    if (binding == 0) return true;
    if (forwardedOccurrence(fact)) return seesOccurrence(domain, fact, scale(fact.geometry()));
    if (ContextEvent.ADVANCED.equals(fact.type()))
      return domain != null
          && overlaps(
              domain.getTime(),
              ((Number) fact.data().get("from")).longValue(),
              ((Number) fact.data().get("to")).longValue());
    boolean own = binding == fact.subject();
    if (ContextEvent.PERCEPTION.equals(fact.type())) return own;
    if (ContextEvent.MEMBERSHIP.equals(fact.type())) {
      if (!own && ("TASK".equals(kind) || !sees(domain, scale(fact.geometry())))) return false;
      // A twin-wide catalogue cohort has no narrower footprint. A bounded cohort must be visible
      // too.
      return fact.cohortGeometry() == null
          || Geometry.create(fact.cohortGeometry()).isUniversal()
          || sees(domain, scale(fact.cohortGeometry()));
    }
    if (own) return true;
    if ("TASK".equals(kind)) return false;
    var target = scale(fact.geometry());
    if (ContextEvent.BOUNDARY.equals(fact.type())) {
      if (domain == null || target == null) return false;
      long instant = ((Number) fact.data().get("instant")).longValue();
      if (domain.getTime() != null && !overlaps(domain.getTime(), instant, instant)) return false;
      if (domain.getSpace() == null || target.getSpace() == null)
        return domain.getSpace() == null && target.getSpace() == null && domain.getTime() != null;
      return domain
          .getSpace()
          .getGeometricShape()
          .intersects(target.getSpace().getGeometricShape());
    }
    return sees(domain, target);
  }
}
