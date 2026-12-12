package org.integratedmodelling.klab.services.runtime.neo4j;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.*;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.digitaltwin.SchedulerJournal;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.utilities.Utils;

/** Read projection of committed modeled time. The domain also includes quiet transitions. */
public record TwinTimeline(Long start, Long end, List<Entry> events) {
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Entry(String id, long start, long end, String type, String name, int changes,
      String observation, String activity, String revision) {}

  // Storage/shard and commit graph details in the receipt are irrelevant to a browser.
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Receipt(String contextId, List<SchedulerJournal> journals) {
    static Receipt read(String origin, String json) {
      var receipt = Utils.Json.parseObject(json, Receipt.class);
      if (!origin.equals(receipt.contextId())) throw new IllegalStateException("Foreign timeline receipt");
      return receipt;
    }
  }

  static final class Builder {
    private Long start, end;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Map<String, Set<Long>> changes = new HashMap<>();
    private final Map<String, String> endRevisions = new HashMap<>();

    void add(long activity, SchedulerJournal journal) {
      var event = journal.observedEvent();
      boolean observed = journal.kind() == Scheduler.Event.Type.EVENT;
      if (!observed && journal.kind() != Scheduler.Event.Type.TEMPORAL_TRANSITION) return;
      long from = event == null ? journal.start() : event.start();
      long to = event == null ? journal.end() : event.end();
      start = start == null ? from : Math.min(start, from);
      end = end == null ? to : Math.max(end, to);
      if (!observed && journal.changedAssets().isEmpty()) return;

      String id = event == null ? "transition:" + journal.eventId() : "observation:" + event.observationId();
      var affected = changes.computeIfAbsent(id, ignored -> new HashSet<>());
      affected.addAll(journal.changedAssets());
      if (event != null && event.boundary() == Scheduler.Event.Boundary.END)
        endRevisions.put(id, journal.eventId());
      // Start and end are receipts for the same occurrence. Keep its recorded footprint.
      if (entries.containsKey(id)) return;
      boolean spatial = event != null && Geometry.create(event.geometry()).dimension(Geometry.Dimension.Type.SPACE) != null;
      entries.put(id, new Entry(id, from, to, event == null ? (observed ? "Event" : null) : event.type(),
          event == null ? null : event.name(), 0, event == null ? null : Long.toString(event.observationId()),
          spatial ? Long.toString(activity) : null, event == null ? journal.eventId() : null));
    }

    TwinTimeline build() {
      return new TwinTimeline(start, end, entries.values().stream()
          .sorted(Comparator.comparingLong(Entry::start).thenComparingLong(Entry::end).thenComparing(Entry::id))
          .map(e -> new Entry(e.id(), e.start(), e.end(), e.type(), e.name(), changes.get(e.id()).size(),
              e.observation(), e.activity(), endRevisions.getOrDefault(e.id(), e.revision()))).toList());
    }
  }
}
