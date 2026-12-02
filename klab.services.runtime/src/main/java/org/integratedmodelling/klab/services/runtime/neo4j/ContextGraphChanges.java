package org.integratedmodelling.klab.services.runtime.neo4j;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.integratedmodelling.klab.api.digitaltwin.ContextEvent;
import org.integratedmodelling.klab.api.geometry.Geometry;

/**
 * Before- and after-images for actual membership and perception writes in one native transaction.
 */
final class ContextGraphChanges {
  private record Membership(long cohort, long member) {}

  private record Perception(
      String observable, String before, Long previousRevision, String after, long revision) {}

  private final Map<Membership, ContextEvent.Fact> membership = new LinkedHashMap<>();
  private final Map<Long, Perception> perception = new LinkedHashMap<>();

  void membership(
      long cohort,
      long member,
      String observable,
      String occupied,
      String cohortGeometry,
      String operation) {
    var pair = new Membership(cohort, member);
    var old = membership.get(pair);
    if (old != null && !operation.equals(old.data().get("operation"))) {
      membership.remove(pair);
    } else {
      membership.put(
          pair,
          new ContextEvent.Fact(
              ContextEvent.MEMBERSHIP,
              member,
              observable,
              occupied,
              false,
              Map.of("cohortId", cohort, "memberId", member, "operation", operation),
              cohortGeometry));
    }
  }

  void perception(
      long id,
      String observable,
      String before,
      Long previousRevision,
      String after,
      long revision) {
    var prior = perception.get(id);
    perception.put(
        id,
        new Perception(
            observable,
            prior == null ? before : prior.before,
            prior == null ? previousRevision : prior.previousRevision,
            after,
            revision));
  }

  List<ContextEvent.Fact> drain() {
    if (membership.isEmpty() && perception.isEmpty()) return List.of();
    var result = new ArrayList<>(membership.values());
    membership.clear();
    perception.forEach(
        (id, change) -> {
          if (Objects.equals(change.before, change.after)) return;
          var before = change.before == null ? null : Geometry.create(change.before);
          var after = Geometry.create(change.after);
          var dimensions = new ArrayList<String>();
          for (var type : Geometry.Dimension.Type.values()) {
            var old = before == null ? null : before.dimension(type);
            var current = after.dimension(type);
            if (!Objects.equals(
                old == null ? null : old.encode(), current == null ? null : current.encode()))
              dimensions.add(type.name());
          }
          if (dimensions.isEmpty()) return;
          var data = new LinkedHashMap<String, Object>();
          data.put("observerId", id);
          data.put("previousRevision", change.previousRevision);
          data.put("revision", change.revision);
          data.put("dimensions", List.copyOf(dimensions));
          result.add(
              new ContextEvent.Fact(
                  ContextEvent.PERCEPTION, id, change.observable, change.after, false, data));
        });
    perception.clear();
    return result;
  }
}
