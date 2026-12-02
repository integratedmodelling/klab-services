package org.integratedmodelling.klab.services.runtime.digitaltwin;

import java.util.*;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.digitaltwin.*;
import org.integratedmodelling.klab.api.knowledge.Contextualization;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;

/** Produce event envelopes only for types requested by the locked twin header. */
final class ContextEventFacts {
  static List<ContextEvent.Fact> collect(
      Set<String> interest,
      Collection<RuntimeAsset> added,
      Collection<RuntimeAsset> changed,
      List<KnowledgeGraph.ObservationCessation> cessations,
      List<SchedulerJournal> journals,
      long commit,
      Map<Long, Map<String, Object>> before,
      Map<Long, Map<String, Object>> after) {
    boolean commits = interest.contains(ContextEvent.COMMITTED);
    boolean semantic = interest.stream().anyMatch(k -> k.startsWith(ContextEvent.EVENT_LITERAL));
    boolean ceased = interest.contains(ContextEvent.CEASED) && !cessations.isEmpty();
    boolean boundaries = interest.contains(ContextEvent.BOUNDARY) && !journals.isEmpty();
    if (!commits && !semantic && !ceased && !boundaries) return List.of();
    var facts = new TreeMap<Long, List<ContextEvent.Fact>>();
    var starts = new HashSet<Long>();
    var revisions = new HashSet<Long>();
    for (var journal : journals) {
      revisions.addAll(journal.changedAssets());
      if (journal.observedEvent() != null
          && journal.observedEvent().boundary() == Scheduler.Event.Boundary.START)
        starts.add(journal.observedEvent().observationId());
    }
    var timers =
        semantic
            ? interest.stream()
                .filter(k -> k.startsWith(ContextEvent.EVENT_LITERAL))
                .map(ContextEvent.Selector::parse)
                .filter(ContextEvent.Selector::scheduled)
                .map(s -> new Timer(s.phase(), s.offset()))
                .distinct()
                .sorted(Comparator.comparing(Timer::phase).thenComparingLong(Timer::offset))
                .toList()
            : List.<Timer>of();
    var candidates = new TreeMap<Long, Observation>();
    var created = new HashSet<Long>();
    if (commits || semantic)
      for (var asset : added)
        if (asset instanceof Observation o) {
          candidates.put(o.getId(), o);
          created.add(o.getId());
        }
    if (commits)
      for (var asset : changed)
        if (asset instanceof Observation o) candidates.putIfAbsent(o.getId(), o);
    for (var o : candidates.values()) {
      if (o.isEmpty() || o.getObservable() == null) continue;
      boolean born = created.contains(o.getId());
      boolean event =
          semantic
              && born
              && o.getObservable().is(SemanticType.EVENT)
              && !o.getObservable().getSemantics().isCollective()
              && o.getObservable().getContextualization() != Contextualization.INSTANTIATION;
      if (!event && (!commits || ObservedEvent.pending(o))) continue;
      String observable = o.getObservable().getUrn();
      String geometry = o.getGeometry() == null ? null : o.getGeometry().encode();
      var list = facts.computeIfAbsent(o.getId(), unused -> new ArrayList<>());
      if (commits && !ObservedEvent.pending(o)) {
        var data = new LinkedHashMap<String, Object>();
        data.put("observationId", o.getId());
        data.put("observableUrn", observable);
        data.put("operation", born || starts.contains(o.getId()) ? "CREATED" : "UPDATED");
        boolean values = revisions.contains(o.getId());
        var changedFields = new TreeSet<String>();
        var prior = before.get(o.getId());
        var current = after.get(o.getId());
        if (born || starts.contains(o.getId())) changedFields.add("observation");
        if (prior != null && current != null) {
          var fields = new TreeSet<>(prior.keySet());
          fields.addAll(current.keySet());
          for (var field : fields)
            if (!Objects.equals(prior.get(field), current.get(field))) changedFields.add(field);
        }
        if (values) changedFields.add("data");
        if (changedFields.contains("data")) {
          data.put("revisionCommitId", commit);
          if (current != null && current.get("data") != null)
            data.put("storageRevision", current.get("data"));
        }
        if (!changedFields.isEmpty()) {
          data.put("changed", List.copyOf(changedFields));
          list.add(
              new ContextEvent.Fact(
                  ContextEvent.COMMITTED, o.getId(), observable, geometry, false, data));
        }
      }
      if (event) {
        list.add(phase(o.getId(), observable, geometry, ContextEvent.Phase.REGISTERED, 0, null));

        if (!timers.isEmpty()) {
          var scale = AgentPerception.scale(o.getGeometry());
          var time = scale == null ? null : scale.getTime();
          if (time != null && time.getStart() != null && time.getEnd() != null) {
            for (var timer : timers) {
              long instant =
                  timer.phase() == ContextEvent.Phase.BEFORE_START
                      ? Math.subtractExact(time.getStart().getMilliseconds(), timer.offset())
                      : Math.addExact(time.getEnd().getMilliseconds(), timer.offset());
              list.add(
                  phase(o.getId(), observable, geometry, timer.phase(), timer.offset(), instant));
            }
          }
        }
      }
    }
    if (semantic)
      for (var entry : journals) {
        var boundary = entry.observedEvent();
        if (boundary == null) continue;
        var when = ContextEvent.Phase.valueOf(boundary.boundary().name());
        facts
            .computeIfAbsent(boundary.observationId(), unused -> new ArrayList<>())
            .add(
                phase(
                    boundary.observationId(),
                    boundary.type(),
                    boundary.geometry(),
                    when,
                    0,
                    entry.start()));
      }
    for (var cessation : cessations) {
      long id = cessation.observationId();
      facts.remove(id);
      if (!interest.contains(ContextEvent.CEASED)) continue;
      var priorAsset =
          cessation.before().assets().stream().filter(a -> a.id() == id).findFirst().orElseThrow();
      var urn = Objects.toString(priorAsset.properties().get(GraphModel.Fields.OBSERVABLE));
      var data = new LinkedHashMap<String, Object>();
      data.put("observationId", id);
      data.put("observableUrn", urn);
      data.put("activityId", cessation.activityId());
      var support = AgentPerception.scale(cessation.support());
      if (support != null && support.getTime() != null && support.getTime().getStart() != null)
        data.put("modelTime", support.getTime().getStart().getMilliseconds());
      facts.put(
          id,
          List.of(
              new ContextEvent.Fact(
                  ContextEvent.CEASED, id, urn, priorAsset.geometry(), false, data)));
    }
    var result = new ArrayList<ContextEvent.Fact>();
    facts.values().forEach(result::addAll);
    if (boundaries) {
      for (var entry : journals) {
        var occurrence = entry.observedEvent();
        if (occurrence == null) continue;
        result.add(
            new ContextEvent.Fact(
                ContextEvent.BOUNDARY,
                occurrence.observationId(),
                occurrence.type(),
                occurrence.geometry(),
                false,
                Map.of(
                    "observationId",
                    occurrence.observationId(),
                    "observableUrn",
                    occurrence.type(),
                    "boundary",
                    occurrence.boundary().name(),
                    "instant",
                    entry.start(),
                    "boundaryId",
                    entry.eventId())));
      }
    }
    return result;
  }

  private record Timer(ContextEvent.Phase phase, long offset) {}

  private static ContextEvent.Fact phase(
      long id, String urn, String geometry, ContextEvent.Phase phase, long offset, Long at) {
    var data = new LinkedHashMap<String, Object>();
    data.put("observationId", id);
    data.put("observableUrn", urn);
    data.put("operation", "REGISTERED".equals(phase.name()) ? "REGISTERED" : "PHASE");
    data.put("phase", phase.name());
    if (at != null) data.put("modelTime", at);
    if (offset > 0) data.put("offset", offset);
    return new ContextEvent.Fact(ContextEvent.REGISTERED, id, urn, geometry, true, data);
  }
}
