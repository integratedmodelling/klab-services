package org.integratedmodelling.klab.services.runtime.neo4j;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.integratedmodelling.klab.api.digitaltwin.ContextEvent;
import org.integratedmodelling.klab.services.runtime.digitaltwin.AgentPerception;
import org.neo4j.driver.Driver;
import org.neo4j.driver.SimpleQueryRunner;
import org.neo4j.driver.TransactionContext;
import org.neo4j.driver.Value;

/**
 * Native transactional outbox. Each interested binding owns a pending edge until it checkpoints.
 */
public final class ContextEventJournal {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final long MAX_BYTES = Long.getLong("klab.context.events.maxBytes", 32L << 20);
  private static final long MAX_AGE =
      Duration.ofHours(Long.getLong("klab.context.events.hours", 168L)).toMillis();
  private static final String BINDINGS =
      """
      CALL {
        MATCH (b:ObservationBehavior {ownerContextId:$ctx}) RETURN b
        UNION ALL
        MATCH (b:ContextBehavior {ownerContextId:$ctx}) RETURN b
      }
      """;
  private final Driver driver;
  private final String context;

  public ContextEventJournal(Driver driver, String context) {
    this.driver = driver;
    this.context = context;
  }

  private static String binding(long id) {
    return id == 0
        ? "MATCH (b:ContextBehavior {ownerContextId:$ctx}) "
        : "MATCH (b:ObservationBehavior {ownerContextId:$ctx, observationId:$id}) ";
  }

  private static String json(Object value) {
    try {
      return JSON.writeValueAsString(value);
    } catch (java.io.IOException e) {
      throw new IllegalArgumentException("Invalid context event data", e);
    }
  }

  public static Map<String, Object> fields(String value) {
    try {
      return JSON.readValue(value, new TypeReference<Map<String, Object>>() {});
    } catch (java.io.IOException e) {
      throw new IllegalStateException("Unreadable context event data", e);
    }
  }

  public static void declare(
      SimpleQueryRunner tx, String context, long id, List<String> keys, long birth) {
    if (keys.isEmpty()) return;
    tx.run(
            binding(id)
                + """
                MATCH (c:Context {id:$ctx})
                SET b.declaredHandlers=$keys, b.activeHandlers=$keys, b.eventBirth=$birth,
                    b.eventCursor=coalesce(c.eventSequence,0),
                    c.agentEventTypes=reduce(types=coalesce(c.agentEventTypes,[]), k IN $keys |
                        CASE WHEN k IN types THEN types ELSE types+k END)
                RETURN b.eventCursor
                """,
            Map.of("ctx", context, "id", id, "keys", keys, "birth", birth))
        .single();
  }

  private record Audience(
      String node,
      long id,
      String kind,
      List<String> keys,
      List<String> monitoring,
      String filters,
      org.integratedmodelling.klab.api.knowledge.observation.scale.Scale domain) {}

  /** Called once under the source context lock. The writer persists the proposed revision
   * with the graph or clock update. A read-only capture never needs the child list. */
  static Downstream pendingParent(SimpleQueryRunner tx, String context) {
    var result = tx.run("""
        MATCH (p:Context{id:$ctx})
        OPTIONAL MATCH (child:Context)-[:INHERITS]->(p)
        WHERE NOT coalesce(child.deploymentPending,false)
          AND (child.templateDeadline IS NULL OR child.templateDeadline>timestamp())
        RETURN coalesce(p.inheritanceRevision,0)+1 AS revision,p.agentEventTypes AS local,
               collect(child{.id,.agentEventTypes}) AS children
        """, Map.of("ctx", context)).single();
    var local = Set.copyOf(result.get("local").asList(Value::asString, List.of()));
    var interests = new LinkedHashSet<>(local);
    var children = new ArrayList<String>();
    var subscribers = new ArrayList<String>();
    for (var child : result.get("children").values()) {
      var id = child.get("id").asString();
      children.add(id);
      var keys = child.get("agentEventTypes").asList(Value::asString, List.of());
      if (!keys.isEmpty()) {
        subscribers.add(id);
        interests.addAll(keys);
      }
    }
    return new Downstream(result.get("revision").asLong(), local, interests, children, subscribers);
  }

  record Downstream(long revision, Set<String> local, Set<String> interests,
                    List<String> children, List<String> subscribers) {
    void append(SimpleQueryRunner tx, String parent, long commit, List<ContextEvent.Fact> facts) {
      if (facts.isEmpty() || subscribers.isEmpty()) return;
      var forwarded = facts.stream().map(f -> f.fromSource(parent, revision)).toList();
      for (String id : subscribers) ContextEventJournal.append(tx, id, commit, forwarded);
    }
  }

  public static boolean append(
      SimpleQueryRunner tx, String ctx, long commit, List<ContextEvent.Fact> facts) {
    if (facts.isEmpty()) return false;
    var audiences =
        tx.run(
                BINDINGS
                    + """
                    WITH b WHERE size(b.activeHandlers)>0 AND ($forwarded OR coalesce(b.eventBirth,-1) <> $commit)
                      AND b.state IN ['PENDING','RUNNING','SUSPENDED','WAITING_AUTHORITY']
                    OPTIONAL MATCH (o:Observation {id:b.observationId,ownerContextId:$ctx})
                    OPTIONAL MATCH (o)-[:PERCEIVES_GEOMETRY]->(p:Geometry)
                    OPTIONAL MATCH (o)-[:HAS_GEOMETRY]->(g:Geometry)
                    RETURN elementId(b) AS node, coalesce(b.observationId,0) AS id,b.kind AS kind,
                      b.activeHandlers AS keys,b.monitorHandlers AS monitoring,b.eventFilters AS filters,
                      CASE WHEN b.kind='TASK' THEN g.definition ELSE p.definition END AS domain
                    """,
                Map.of("ctx", ctx, "commit", commit, "forwarded", facts.getFirst().data().containsKey("sourceContextId")))
            .list(
                r ->
                    new Audience(
                        r.get("node").asString(),
                        r.get("id").asLong(),
                        r.get("kind").asString(),
                        r.get("keys").asList(Value::asString),
                        r.get("monitoring").asList(Value::asString, List.of()),
                        r.get("filters").asString("{}"),
                        AgentPerception.scale(r.get("domain").asString(null))));
    var rows = new ArrayList<Map<String, Object>>();
    var alarms = new ArrayList<Map<String, Object>>();
    long now = System.currentTimeMillis();
    for (var fact : facts) {
      var recipients = new ArrayList<Map<String, Object>>();
      var forwarded = AgentPerception.forwardedOccurrence(fact);
      org.integratedmodelling.klab.api.knowledge.observation.scale.Scale footprint = null;
      boolean decoded = false;
      for (var a : audiences) {
        var keys =
            a.keys.stream()
                .filter(
                    k ->
                        k.equals(fact.type())
                            || fact.resolvedEvent()
                                && k.startsWith(ContextEvent.EVENT_LITERAL)
                                && ContextEvent.Selector.parse(k)
                                    .matches(
                                        (String) fact.data().getOrDefault("phase", "REGISTERED"),
                                        ((Number) fact.data().getOrDefault("offset", 0))
                                            .longValue()))
                .toList();
        if (keys.isEmpty()) continue;
        if (forwarded && a.id != 0) {
          if (!decoded) {
            footprint = AgentPerception.scale(fact.geometry());
            decoded = true;
          }
          if (!AgentPerception.seesOccurrence(a.domain, fact, footprint)) continue;
        } else if (!AgentPerception.visible(a.id, a.kind, a.domain, fact))
          keys = keys.stream().filter(a.monitoring::contains).toList();
        if (!keys.isEmpty())
          recipients.add(Map.of("node", a.node, "keys", keys, "filters", a.filters));
      }
      if (recipients.isEmpty()) continue;
      var event = fact.envelope(ctx, commit, now);
      String payload = json(event.data());
      String geometry = Objects.toString(fact.geometry(), "");
      boolean scheduled = fact.data().containsKey("offset");
      var group = scheduled ? alarms : rows;
      var row = new LinkedHashMap<String, Object>();
      row.put("ordinal", group.size() + 1);
      row.put("type", event.type());
      row.put("due", fact.data().getOrDefault("modelTime", 0));
      if (scheduled) row.put("timeline", fact.data().getOrDefault("sourceContextId", ctx));
      row.put("eventId", event.eventId());
      row.put("subject", fact.subject());
      row.put("data", payload);
      row.put("observable", Objects.toString(fact.observable(), ""));
      row.put("geometry", geometry);
      if (fact.cohortGeometry() != null) row.put("cohortGeometry", fact.cohortGeometry());
      row.put("recorded", event.recordedAt());
      row.put("recipients", recipients);
      row.put(
          "bytes",
          (long)
              (payload + geometry + Objects.toString(fact.cohortGeometry(), "") + json(recipients))
                  .getBytes(StandardCharsets.UTF_8)
                  .length);
      group.add(row);
    }
    if (!alarms.isEmpty())
      tx.run(
              """
              MATCH(c:Context{id:$ctx}) UNWIND $alarms AS row
              MATCH(clock:Context{id:row.timeline})
              WITH c,row,clock WHERE clock.modeledFrontier IS NULL OR clock.modeledFrontier < row.due
              MERGE(a:ContextAlarm {ownerContextId:$ctx,eventId:row.eventId})
              ON CREATE SET a.due=row.due,a.data=row.data,a.geometry=row.geometry,a.subject=row.subject,
                  a.observable=row.observable,a.type=row.type,a.commit=$commit,a.bytes=row.bytes,a.timeline=row.timeline
              WITH a,row UNWIND row.recipients AS dest MATCH(b) WHERE elementId(b)=dest.node
              MERGE(b)-[r:SCHEDULED_EVENT]->(a) ON CREATE SET r.keys=dest.keys,r.filters=dest.filters
              """,
              Map.of("ctx", ctx, "alarms", alarms, "commit", commit))
          .consume();
    if (rows.isEmpty()) return false;
    var header =
        tx.run(
                """
                MATCH (c:Context {id:$ctx}) SET c.eventSequence=coalesce(c.eventSequence,0)+size($rows)
                WITH c,c.eventSequence-size($rows) AS base
                UNWIND $rows AS row
                MERGE (e:ContextEvent {ownerContextId:$ctx,eventId:row.eventId})
                ON CREATE SET e.sequence=base+row.ordinal,e.type=row.type,e.subject=row.subject,
                   e.data=row.data,e.geometry=row.geometry,e.cohortGeometry=row.cohortGeometry,
                   e.observable=row.observable,e.recorded=row.recorded,
                  e.commit=$commit,e.created=$now,e.bytes=row.bytes,
                  c.eventBytes=coalesce(c.eventBytes,0)+row.bytes
                WITH c,e,row UNWIND row.recipients AS dest
                MATCH (b) WHERE elementId(b)=dest.node AND coalesce(b.eventCursor,0)<e.sequence
                MERGE (b)-[r:PENDING_EVENT]->(e) ON CREATE SET r.keys=dest.keys,r.filters=dest.filters
                RETURN DISTINCT c.eventBytes AS bytes,c.lastEventTrim AS trimmed
                """,
                Map.of("ctx", ctx, "rows", rows, "commit", commit, "now", now))
            .list();
    if (!header.isEmpty()
        && (header.getFirst().get("bytes").asLong(0) > MAX_BYTES
            || now - header.getFirst().get("trimmed").asLong(0) > Math.min(MAX_AGE, 3_600_000L)))
      trim(tx, ctx, now);
    return true;
  }

  private static void trim(SimpleQueryRunner tx, String ctx, long now) {
    var rows =
        tx.run(
                """
                MATCH (e:ContextEvent {ownerContextId:$ctx})
                RETURN e.sequence AS seq,e.bytes AS bytes,e.created AS created ORDER BY seq DESC
                """,
                Map.of("ctx", ctx))
            .list();
    long bytes = 0, cutoff = 0;
    for (var row : rows) {
      bytes += row.get("bytes").asLong();
      if (bytes > MAX_BYTES || row.get("created").asLong() < now - MAX_AGE) {
        cutoff = row.get("seq").asLong();
        break;
      }
    }
    if (cutoff > 0)
      tx.run(
              """
              MATCH (c:Context {id:$ctx}), (e:ContextEvent {ownerContextId:$ctx}) WHERE e.sequence <= $cutoff
              OPTIONAL MATCH (b)-[:PENDING_EVENT]->(e)
              FOREACH (n IN CASE WHEN b IS NULL THEN [] ELSE [b] END | SET n.eventGap=$cutoff)
              WITH DISTINCT c,e SET c.eventBytes=c.eventBytes-e.bytes DETACH DELETE e
              """,
              Map.of("ctx", ctx, "cutoff", cutoff))
          .consume();
    tx.run("MATCH (c:Context {id:$ctx}) SET c.lastEventTrim=$now", Map.of("ctx", ctx, "now", now))
        .consume();
  }

  public record Delivery(
      long position,
      ContextEvent event,
      long subject,
      String observable,
      String geometry,
      String cohortGeometry,
      List<String> keys,
      Map<String, Object> filters,
      List<String> monitoring) {}

  public Delivery next(ObservationBindingStore.Binding binding) {
    try (var session = driver.session()) {
      return session.executeRead(
          tx -> {
            var result =
                tx.run(
                        binding(binding.id())
                            + """
                            WITH b WHERE b.generation=$generation AND b.state='RUNNING'
                            OPTIONAL MATCH (b)-[r:PENDING_EVENT]->(e:ContextEvent)
                            RETURN b.eventGap AS gap,properties(e) AS e,r.keys AS keys,r.filters AS filters,b.monitorHandlers AS monitoring
                            ORDER BY e.sequence LIMIT 1
                            """,
                        args(binding))
                    .list();
            if (result.isEmpty()) return null;
            var row = result.getFirst();
            if (!row.get("gap").isNull())
              throw new IllegalStateException("REPLAY_GAP at " + row.get("gap").asLong());
            var e = row.get("e");
            if (e.isNull()) return null;
            if (e.get("created").asLong() < System.currentTimeMillis() - MAX_AGE)
              throw new IllegalStateException("REPLAY_GAP before " + e.get("sequence").asLong());
            var event =
                new ContextEvent(
                    e.get("type").asString(),
                    1,
                    e.get("eventId").asString(),
                    context,
                    e.get("commit").asLong(),
                    e.get("recorded").asString(),
                    fields(e.get("data").asString()));
            return new Delivery(
                e.get("sequence").asLong(),
                event,
                e.get("subject").asLong(),
                e.get("observable").asString(),
                e.get("geometry").asString(),
                e.get("cohortGeometry").asString(null),
                row.get("keys").asList(Value::asString),
                fields(row.get("filters").asString("{}")),
                row.get("monitoring").asList(Value::asString, List.of()));
          });
    }
  }

  private Map<String, Object> args(ObservationBindingStore.Binding b) {
    return new HashMap<>(Map.of("ctx", context, "id", b.id(), "generation", b.generation()));
  }

  public boolean acknowledge(ObservationBindingStore.Binding b, long position, String checkpoint) {
    var args = args(b);
    args.put("position", position);
    args.put("checkpoint", checkpoint);
    try (var session = driver.session()) {
      return session.executeWrite(
          tx -> {
            lock(tx);
            return !tx.run(
                    binding(b.id())
                        + """
                        MATCH (b)-[r:PENDING_EVENT]->(e:ContextEvent {ownerContextId:$ctx,sequence:$position})
                        SET b.generation=b.generation+0 WITH b,r,e WHERE b.generation=$generation AND b.state='RUNNING'
                        SET b.eventCursor=$position,b.checkpoint=$checkpoint DELETE r
                        WITH e MATCH (c:Context {id:$ctx})
                        FOREACH (n IN CASE WHEN EXISTS { ()-[:PENDING_EVENT]->(e) } THEN [] ELSE [e] END |
                          SET c.eventBytes=c.eventBytes-n.bytes DELETE n)
                        RETURN true
                        """,
                    args)
                .list()
                .isEmpty();
          });
    }
  }

  private void lock(TransactionContext tx) {
    tx.run("MATCH (c:Context {id:$ctx}) SET c.id=c.id RETURN c.id", Map.of("ctx", context))
        .single();
  }

  public void configure(
      ObservationBindingStore.Binding b, String key, Map<String, Object> filter, boolean enabled) {
    var args = args(b);
    args.put("key", key);
    try (var session = driver.session()) {
      session.executeWrite(
          tx -> {
            lock(tx);
            var row =
                tx.run(
                        binding(b.id())
                            + """
                            WHERE b.generation=$generation AND b.state='RUNNING' AND $key IN b.declaredHandlers
                            RETURN b.activeHandlers AS active,b.eventFilters AS filters
                            """,
                        args)
                    .single();
            var active = new TreeSet<>(row.get("active").asList(Value::asString));
            var filters = fields(row.get("filters").asString("{}"));
            if (enabled) {
              active.add(key);
              filters.put(key, filter);
            } else {
              active.remove(key);
              filters.remove(key);
            }
            args.put("active", List.copyOf(active));
            args.put("filters", json(filters));
            tx.run(binding(b.id()) + "SET b.activeHandlers=$active,b.eventFilters=$filters", args)
                .consume();
            if (!enabled)
              tx.run(
                      binding(b.id())
                          + """
                          MATCH (b)-[r:PENDING_EVENT|SCHEDULED_EVENT]->() WHERE $key IN r.keys
                          SET r.keys=[k IN r.keys WHERE k<>$key]
                          """,
                      args)
                  .consume();
            refreshTypes(tx, context);
            return null;
          });
    }
  }

  static Map<String, List<String>> contacts(String value) {
    if (value == null) return Map.of();
    try {
      return JSON.readValue(value, new TypeReference<Map<String, List<String>>>() {});
    } catch (java.io.IOException error) {
      throw new IllegalStateException("Unreadable contact policy", error);
    }
  }

  public Map<String, List<String>> grant(
      ObservationBindingStore.Binding receiver, String principal, List<String> allowed) {
    var args = args(receiver);
    try (var session = driver.session()) {
      return session.executeWrite(
          tx -> {
            lock(tx);
            String running =
                binding(receiver.id()) + " WHERE b.generation=$generation AND b.state='RUNNING' ";
            var current = tx.run(running + "RETURN b.contactPolicy AS policy", args).single();
            var grants = new TreeMap<>(contacts(current.get("policy").asString(null)));
            if (allowed.isEmpty()) grants.remove(principal);
            else grants.put(principal, allowed);
            args.put("policy", json(grants));
            tx.run(running + "SET b.contactPolicy=$policy", args).consume();
            return Map.copyOf(grants);
          });
    }
  }

  public void monitor(
      ObservationBindingStore.Binding owner, long target, String key, boolean enable) {
    var args = args(owner);
    args.put("id", target);
    args.put("key", key);
    args.put("enable", enable);
    try (var session = driver.session()) {
      session.executeWrite(
          tx -> {
            lock(tx);
            tx.run(
                    "MATCH(root:ContextBehavior{ownerContextId:$ctx}) WHERE root.state='RUNNING'"
                        + " AND root.generation=$generation "
                        + binding(target)
                        + """
                        WHERE $key IN b.declaredHandlers
                        WITH b,[k IN coalesce(b.monitorHandlers,[]) WHERE k<>$key] AS remaining
                        SET b.monitorHandlers=CASE WHEN $enable THEN remaining+[$key] ELSE remaining END
                        RETURN b.monitorHandlers
                        """,
                    args)
                .single();
            return null;
          });
    }
  }

  public static void refreshTypes(SimpleQueryRunner tx, String ctx) {
    tx.run(
            "MATCH (c:Context {id:$ctx}) CALL { "
                + BINDINGS
                + """
                WITH b WHERE b.state IN ['PENDING','RUNNING','SUSPENDED','WAITING_AUTHORITY']
                UNWIND b.activeHandlers AS k RETURN collect(DISTINCT k) AS types
                } SET c.agentEventTypes=types
                """,
            Map.of("ctx", ctx))
        .consume();
  }

  /** Read committed headers without the ordinary query path's observer-perception side effect. */
  public record Host(
      long id, String observable, String occupied, String perceived, long revision) {}

  public Map<Long, Host> hosts(Collection<Long> ids, Long within) {
    return hosts(ids, within, true, true);
  }

  public Map<Long, Host> hosts(
      Collection<Long> ids, Long within, boolean occupied, boolean perceived) {
    if (ids.isEmpty()) return Map.of();
    var args = new HashMap<String, Object>();
    args.put("ctx", context);
    args.put("ids", List.copyOf(ids));
    args.put("within", within);
    try (var session = driver.session()) {
      var rows =
          session.executeRead(
              tx ->
                  tx.run(
                          """
                          UNWIND $ids AS id MATCH (o:Observation {ownerContextId:$ctx,id:id})
                          WHERE coalesce(o.klabCurrent,true) AND NOT coalesce(o.`klab.event.pending`,false)
                          """
                              + (within == null
                                  ? ""
                                  : """
                                  AND EXISTS { MATCH (:Observation {ownerContextId:$ctx,id:$within})-[:HAS_CHILD|HAS_MEMBER*0..]->(o) }
                                  """)
                              + (occupied
                                  ? " OPTIONAL MATCH(o)-[:HAS_GEOMETRY]->(g:Geometry) "
                                  : "")
                              + (perceived
                                  ? " OPTIONAL MATCH(o)-[:PERCEIVES_GEOMETRY]->(p:Geometry) "
                                  : "")
                              + " RETURN o.id AS id,o.observable AS observable,"
                              + (occupied ? "g.definition" : "null")
                              + " AS occupied,"
                              + (perceived ? "p.definition" : "null")
                              + " AS perceived,coalesce(o.semanticRevision,0) AS revision",
                          args)
                      .list(
                          r ->
                              new Host(
                                  r.get("id").asLong(),
                                  r.get("observable").asString(),
                                  r.get("occupied").asString(null),
                                  r.get("perceived").asString(null),
                                  r.get("revision").asLong())));
      var result = new TreeMap<Long, Host>();
      rows.forEach(host -> result.put(host.id(), host));
      return result;
    }
  }

  public record Link(long peer, String observable, String occupied) {}

  public List<Link> related(long anchor, String direction) {
    try (var session = driver.session()) {
      return session.executeRead(
          tx ->
              tx.run(
                      """
                      MATCH (a:Observation {ownerContextId:$ctx,id:$anchor})<-[first:HAS_RELATIONSHIP_SOURCE|HAS_RELATIONSHIP_TARGET|HAS_RELATIONSHIP_PARTICIPANT]-
                        (r:Observation {ownerContextId:$ctx})-[second:HAS_RELATIONSHIP_SOURCE|HAS_RELATIONSHIP_TARGET|HAS_RELATIONSHIP_PARTICIPANT]->(p:Observation {ownerContextId:$ctx})
                      WHERE p<>a AND coalesce(r.klabCurrent,true) AND coalesce(a.klabCurrent,true) AND coalesce(p.klabCurrent,true)
                        AND (type(first)='HAS_RELATIONSHIP_SOURCE' AND type(second)='HAS_RELATIONSHIP_TARGET' AND $direction IN ['OUTGOING','EITHER']
                          OR type(first)='HAS_RELATIONSHIP_TARGET' AND type(second)='HAS_RELATIONSHIP_SOURCE' AND $direction IN ['INCOMING','EITHER']
                          OR type(first)='HAS_RELATIONSHIP_PARTICIPANT' AND type(second)=type(first) AND $direction IN ['BOND','EITHER'])
                      OPTIONAL MATCH (r)-[:HAS_GEOMETRY]->(g:Geometry)
                      RETURN DISTINCT p.id AS peer,r.observable AS observable,g.definition AS occupied
                      """,
                      Map.of("ctx", context, "anchor", anchor, "direction", direction))
                  .list(
                      r ->
                          new Link(
                              r.get("peer").asLong(),
                              r.get("observable").asString(),
                              r.get("occupied").asString(null))));
    }
  }

  /** Promote due semantic notifications before the scheduler executes its next later boundary. */
  public boolean releaseDue(long through) {
    return releaseDue(through, null);
  }

  public boolean releaseDue(long through,
      java.util.function.BiConsumer<Collection<String>,Long> notifyChildren) {
    record Released(boolean local, List<String> children, long revision) {}
    Released result;
    try (var session = driver.session()) {
      result = session.executeWrite(tx -> {
        lock(tx);
        boolean local = promote(tx, context, context, through);
        if (notifyChildren == null) return new Released(local, List.of(), 0);
        // Only a parent's clock can fire an alarm scheduled from that parent's occurrence.
        var targets = tx.run("""
            MATCH (c:Context)-[:INHERITS]->(:Context{id:$ctx})
            WHERE (c.templateDeadline IS NULL OR c.templateDeadline>timestamp())
              AND EXISTS { MATCH (a:ContextAlarm{ownerContextId:c.id,timeline:$ctx}) WHERE a.due <= $through }
            RETURN c.id AS id ORDER BY id
            """, Map.of("ctx", context, "through", through)).list(row -> row.get("id").asString());
        if (targets.isEmpty()) return new Released(local, List.of(), 0);
        for (String id : targets) {
          KnowledgeGraphNeo4j.lockContext(tx, id);
          promote(tx, id, context, through);
        }
        long revision = tx.run("MATCH(c:Context{id:$ctx}) SET c.inheritanceRevision=c.inheritanceRevision+1 "
            + "RETURN c.inheritanceRevision AS revision", Map.of("ctx", context)).single().get("revision").asLong();
        return new Released(local, targets, revision);
      });
    }
    if (!result.children().isEmpty()) notifyChildren.accept(result.children(), result.revision());
    return result.local();
  }

  private static boolean promote(SimpleQueryRunner tx, String context, String timeline, long through) {
    var due =
        tx.run(
                """
                MATCH(a:ContextAlarm{ownerContextId:$ctx}) WHERE a.due <= $through
                  AND coalesce(a.timeline,$ctx)=$timeline
                RETURN a.eventId AS id ORDER BY a.due,a.eventId
                """,
                Map.of("ctx", context, "through", through, "timeline", timeline))
            .list(r -> r.get("id").asString());
    long now = System.currentTimeMillis();
    for (String id : due) {
      var args =
          Map.<String, Object>of(
              "ctx",
              context,
              "id",
              id,
              "now",
              now,
              "recorded",
              java.time.Instant.ofEpochMilli(now).toString());
      tx.run(
              """
              MATCH(c:Context{id:$ctx}),(a:ContextAlarm{ownerContextId:$ctx,eventId:$id})
              MATCH(o:Observation{id:a.subject}) WHERE coalesce(o.klabCurrent,true)
                AND (o.ownerContextId=$ctx OR o.ownerContextId=c.templateParentId)
              MATCH(b)-[r:SCHEDULED_EVENT]->(a)
              WHERE b.state IN ['PENDING','RUNNING','SUSPENDED','WAITING_AUTHORITY'] AND size(r.keys)>0
              WITH c,a,collect({b:b,keys:r.keys,filters:r.filters}) AS recipients
              SET c.eventSequence=coalesce(c.eventSequence,0)+1,c.eventBytes=coalesce(c.eventBytes,0)+a.bytes
              CREATE(e:ContextEvent) SET e=properties(a),e.sequence=c.eventSequence,e.created=$now,e.recorded=$recorded
              WITH e,recipients UNWIND recipients AS dest WITH e,dest.b AS b,dest.keys AS keys,dest.filters AS filters
              CREATE(b)-[:PENDING_EVENT{keys:keys,filters:filters}]->(e)
              """,
              args)
          .consume();
      tx.run("MATCH(a:ContextAlarm{ownerContextId:$ctx,eventId:$id}) DETACH DELETE a", args)
          .consume();
    }
    if (!due.isEmpty()) trim(tx, context, now);
    return !due.isEmpty();
  }

  /**
   * Persist the monotonic modeled frontier after the scheduler has drained through this instant.
   */
  public boolean advance(long commit, long from, long to) {
    return advance(commit, from, to, null);
  }

  public boolean advance(long commit, long from, long to,
      java.util.function.BiConsumer<Collection<String>,Long> notifyChildren) {
    record Advance(boolean wake, Downstream children) {}
    Advance result;
    try (var session = driver.session()) {
      result = session.executeWrite(tx -> {
        lock(tx);
        var row = tx.run("MATCH(c:Context {id:$ctx}) RETURN c.modeledFrontier AS frontier,"
            + " c.agentEventTypes AS types", Map.of("ctx", context)).single();
        long prior = row.get("frontier").asLong(from);
        if (!row.get("frontier").isNull() && to <= prior) return new Advance(false, null);
        var downstream = notifyChildren == null || to <= prior ? null : pendingParent(tx, context);
        var updates = new HashMap<String, Object>();
        updates.put("modeledFrontier", to);
        if (downstream != null) updates.put("inheritanceRevision", downstream.revision());
        tx.run("MATCH(c:Context {id:$ctx}) SET c+=$updates",
            Map.of("ctx", context, "updates", updates)).consume();
        if (to <= prior) return new Advance(false, null);
        boolean local = row.get("types").asList(Value::asString, List.of()).contains(ContextEvent.ADVANCED);
        if (!local && (downstream == null || !downstream.interests().contains(ContextEvent.ADVANCED)))
          return new Advance(false, downstream);
        var facts = List.of(new ContextEvent.Fact(ContextEvent.ADVANCED, 0, null, null, false,
            Map.of("from", prior, "to", to, "timeline", context)));
        if (downstream != null) downstream.append(tx, context, commit, facts);
        return new Advance(local && append(tx, context, commit, facts), downstream);
      });
    }
    if (result.children() != null) {
      var children = result.children();
      notifyChildren.accept(children.children(), children.revision());
    }
    return result.wake();
  }

  public Long frontier() {
    try (var session = driver.session()) {
      var value =
          session.executeRead(
              tx ->
                  tx.run(
                          "MATCH(c:Context {id:$ctx}) RETURN c.modeledFrontier AS f",
                          Map.of("ctx", context))
                      .single()
                      .get("f"));
      return value.isNull() ? null : value.asLong();
    }
  }
}
