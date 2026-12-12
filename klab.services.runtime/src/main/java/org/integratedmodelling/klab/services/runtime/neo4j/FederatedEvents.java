package org.integratedmodelling.klab.services.runtime.neo4j;

import java.util.*;
import org.integratedmodelling.klab.api.digitaltwin.ContextEvent;
import org.integratedmodelling.klab.api.digitaltwin.ContextEvent.Phase;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.digitaltwin.SchedulerJournal;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.neo4j.driver.TransactionContext;

/** Source scheduler evidence and recipient delivery share their respective publication transactions. */
final class FederatedEvents {
  private FederatedEvents() {}

  static final Set<String> EVIDENCE = Set.of("eventGeometry", "eventStartedAt", "eventEndedAt");

  /** A time bound in a geometry is a forecast. Only an executed transition stamps the native node. */
  static void recordBoundaries(org.neo4j.driver.Transaction tx, String context, List<SchedulerJournal> entries) {
    List<Map<String,Object>> rows = null;
    for (var entry : entries) {
      var event = entry.observedEvent();
      if (event == null) continue;
      boolean start = event.boundary() == Scheduler.Event.Boundary.START;
      long instant = start ? event.start() : event.end();
      if (instant != entry.start() || entry.start() != entry.end())
        throw new IllegalStateException("Inconsistent observed event boundary");
      if (rows == null) rows = new ArrayList<>();
      rows.add(Map.of("id", event.observationId(), "stamp",
          Map.of(start ? "eventStartedAt" : "eventEndedAt", instant)));
    }
    if (rows == null) return;
    long count = tx.run("""
        UNWIND $rows AS row
        MATCH (o:Observation {ownerContextId:$context,id:row.id,semantictype:'EVENT'})
        SET o += row.stamp, o.individualEvent = true
        RETURN count(o) AS n
        """, Map.of("context", context, "rows", rows)).single().get("n").asLong();
    if (count != rows.size()) throw new IllegalStateException("Missing native event for scheduler transition");
  }

  private record Occurrence(String key, Phase phase) {}

  /** Inspect individual records before a page can collapse changes or remove the event. */
  static void stage(TransactionContext tx, String context, String origin,
                    List<SourceExport.Entry> entries, boolean snapshot, boolean eventProfile) {
    Map<Occurrence,Map<String,Object>> events = null;
    for (var entry : entries) {
      var header = entry.record();
      if (header == null || !"Observation".equals(header.type())) continue;
      var fields = header.properties();
      if (!Boolean.TRUE.equals(fields.get("individualEvent")) || !"EVENT".equals(fields.get("semantictype"))
          || !"EVENT".equals(fields.get("type")) || !(fields.get("observable") instanceof String urn)
          || urn.isBlank()) continue;
      if (header.id() == null || header.id() <= 0 || !("o:" + header.id()).equals(entry.key()))
        throw new IllegalStateException("Malformed observed event identity");
      String geometry = null;
      if (eventProfile && fields.get("eventGeometry") != null) {
        if (!(fields.get("eventGeometry") instanceof String path) || path.isBlank())
          throw new IllegalStateException("Invalid event geometry");
        geometry = path;
      }
      if (events == null) events = new LinkedHashMap<>();
      stagePhase(events, entry, urn, geometry, Phase.REGISTERED, null, "registeredEvent");
      if (eventProfile) {
        var start = instant(fields.get("eventStartedAt"));
        var end = instant(fields.get("eventEndedAt"));
        if (start != null && end != null && end <= start)
          throw new IllegalStateException("Inconsistent event times");
        if (start != null) stagePhase(events, entry, urn, geometry, Phase.START, start, "startedEvent");
        if (end != null) stagePhase(events, entry, urn, geometry, Phase.END, end, "endedEvent");
      }
    }
    if (events == null) return;
    // Keep the existing registration flag for persisted imports and in-flight registration rows.
    // Once seen, each phase survives a tombstone, a new baseline or a restart.
    tx.run("""
        MATCH (c:KlabComposition {context:$context})
        UNWIND $events AS event
        MERGE (r:KlabProjectionRecord {context:$context, origin:$origin, key:event.key})
        WITH c,event,r, coalesce(r[event.flag],false) OR
          (event.phase='REGISTERED' AND r:KlabProjectedObservation AND r.semantictype='EVENT'
            AND r.type='EVENT' AND coalesce(r.individualEvent,false)) AS seen
        SET r += event.marker
        WITH c,event,r WHERE NOT coalesce(seen,false) AND NOT $snapshot AND c.watched AND c.revision>0
        CREATE (c)-[:QUEUED_REGISTRATION {urn:event.urn,sequence:event.sequence,originId:event.originId,
            phase:event.phase,instant:event.instant,geometry:event.geometry}]->(r)
        """, Map.of("context", context, "origin", origin, "events", List.copyOf(events.values()),
            "snapshot", snapshot)).consume();
  }

  private static Long instant(Object value) {
    if (value == null) return null;
    if (value instanceof Integer || value instanceof Long) return ((Number)value).longValue();
    throw new IllegalStateException("Expected a modeled instant in milliseconds");
  }

  private static void stagePhase(Map<Occurrence,Map<String,Object>> events, SourceExport.Entry entry,
                                 String urn, String geometry, Phase phase, Long instant, String flag) {
    var key = new Occurrence(entry.key(), phase);
    if (events.containsKey(key)) return;
    var event = new HashMap<String,Object>();
    event.put("key", entry.key());
    event.put("urn", urn);
    event.put("originId", entry.record().id());
    event.put("sequence", entry.sequence());
    event.put("phase", phase.name());
    event.put("instant", instant);
    event.put("geometry", geometry);
    event.put("flag", flag);
    event.put("marker", Map.of(flag, true));
    events.put(key, event);
  }

  static void discard(TransactionContext tx, String context) {
    tx.run("MATCH (:KlabComposition {context:$context})-[q:QUEUED_REGISTRATION]->() DELETE q",
        Map.of("context",context)).consume();
  }

  /** Consume each staging row in the same commit as the durable recipient journal. */
  static List<String> publish(TransactionContext tx, String context, long revision) {
    var args = Map.<String,Object>of("context",context,"revision",revision);
    var events = tx.run("""
        MATCH (c:KlabComposition {context:$context})-[q:QUEUED_REGISTRATION]->(r:KlabProjectionRecord)
        WITH q,r.origin AS origin,r.key AS key,r.localId AS localId,q.urn AS urn,
             q.sequence AS sequence,q.originId AS originId,coalesce(q.phase,'REGISTERED') AS phase,
             q.geometry AS geometry,q.instant AS instant
        DELETE q RETURN origin,key,localId,urn,sequence,originId,phase,geometry,instant
        """, args).list(row -> {
          var event = new HashMap<>(row.asMap());
          var phase = Phase.valueOf(row.get("phase").asString());
          String occurrence = row.get("origin").asString()+"/"+row.get("key").asString();
          event.put("occurrence", occurrence);
          event.put("identity", phase == Phase.REGISTERED ? occurrence : occurrence + "/" + phase);
          event.put("position", phase.ordinal());
          return event;
        });
    var recipients = tx.run("""
        MATCH (n:Context)-[:INHERITS*0..1]->(d:Context)-[w:WATCHES_COMPOSITION]->(c:KlabComposition {context:$context})
        WHERE d.ownerAccount=c.principal AND n.ownerAccount=c.principal AND coalesce(w.since,0)<$revision
          AND NOT coalesce(n.deploymentPending,false) AND NOT coalesce(d.deploymentPending,false)
          AND (n.templateDeadline IS NULL OR n.templateDeadline>timestamp())
          AND (d.templateDeadline IS NULL OR d.templateDeadline>timestamp())
        RETURN n.id AS id,n.agentEventTypes AS types,max(CASE WHEN n=d THEN 1 ELSE 0 END) AS direct ORDER BY id
        """,args).list();
    var destinations = new ArrayList<String>();
    for (var recipient : recipients) {
      var id = recipient.get("id").asString();
      var handlers = recipient.get("types").asList(org.neo4j.driver.Value::asString,List.of());
      boolean direct = recipient.get("direct").asInt()==1;
      var batch = new ArrayList<ContextEvent.Fact>();
      if (!events.isEmpty()) {
        var phases = EnumSet.noneOf(Phase.class);
        for (String key : handlers) {
          if (!key.startsWith(ContextEvent.EVENT_LITERAL)) continue;
          var phase = ContextEvent.Selector.parse(key).phase();
          if (phase == Phase.BOTH) {
            phases.add(Phase.START);
            phases.add(Phase.END);
          } else phases.add(phase);
        }
        boolean boundaries = handlers.contains(ContextEvent.BOUNDARY);
        var selected = events.stream().filter(event -> {
          var phase = Phase.valueOf((String)event.get("phase"));
          return phases.contains(phase) || boundaries && phase != Phase.REGISTERED;
        }).toList();
        if (!selected.isEmpty()) {
          // A diamond can have different projection IDs, cut numbers and remote clocks.
          // Deduplicate by native twin, generation, occurrence and phase for this destination.
          tx.run("""
              UNWIND $events AS event
              MERGE (receipt:KlabEventReceipt {ownerContextId:$id,identity:event.identity})
              ON CREATE SET receipt.claim=$claim
              WITH receipt,event WHERE receipt.claim=$claim REMOVE receipt.claim
              RETURN event ORDER BY event.origin,event.sequence,event.originId,event.position
              """, Map.of("id",id,"events",selected,"claim",UUID.randomUUID().toString())).list().forEach(row -> {
                var event = row.get("event");
                var phase = Phase.valueOf(event.get("phase").asString());
                long local = event.get("localId").asLong(0);
                String urn = event.get("urn").asString();
                String geometry = event.get("geometry").asString(null);
                var details = new LinkedHashMap<String,Object>();
                details.put("sourceEventId", event.get("occurrence").asString());
                details.put("sourcePhaseId", event.get("identity").asString());
                details.put("sourceSequence", event.get("sequence").asLong());
                details.put("originId", event.get("originId").asLong());
                details.put("observableUrn", urn);
                if (local > 0) details.put("observationId", local);
                if (phase != Phase.REGISTERED) details.put("modelTime", event.get("instant").asLong());
                if (phases.contains(phase)) {
                  var semantic = new LinkedHashMap<>(details);
                  semantic.put("phase", phase.name());
                  semantic.put("operation", phase == Phase.REGISTERED ? "REGISTERED" : "PHASE");
                  batch.add(new ContextEvent.Fact(ContextEvent.REGISTERED, local, urn, geometry, true, semantic)
                      .fromSource(context,revision));
                }
                if (boundaries && phase != Phase.REGISTERED) {
                  details.put("instant", event.get("instant").asLong());
                  details.put("boundary", phase.name());
                  details.put("boundaryId", event.get("identity").asString());
                  batch.add(new ContextEvent.Fact(ContextEvent.BOUNDARY, local, urn, geometry, false, details)
                      .fromSource(context,revision));
                }
              });
        }
      }
      if (direct && handlers.contains(ContextEvent.FEDERATION))
        batch.add(new ContextEvent.Fact(ContextEvent.FEDERATION,0,null,null,false,Map.of()).fromSource(context,revision));
      if (!batch.isEmpty()) ContextEventJournal.append(tx,id,revision,batch);
      if (direct || !batch.isEmpty()) destinations.add(id);
    }
    return destinations;
  }
}
