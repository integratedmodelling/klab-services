package org.integratedmodelling.klab.services.runtime.neo4j;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Contextualization;
import org.integratedmodelling.klab.api.knowledge.DefaultObserver;
import org.integratedmodelling.klab.api.knowledge.WorldviewCommitment;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.utilities.Utils;
import org.neo4j.driver.Record;
import org.neo4j.driver.Value;

/**
 * Detached, finite reconstruction inputs. IDs are local to this scan, never source symbols.
 * A committed execution may have multiple links to one plan. Two plans writing the same
 * observation, on the other hand, require invocation history and cannot be collapsed.
 */
public record ReconstructionSnapshot(String token, List<Entry> entries, String worldview,
    String submission, Map<String, String> metadata) {
  public record Input(long observationId, String name) {}

  public record Entry(
      Observation observation, Actuator actuator, Long contextId, List<Input> dependencies,
      String rootUrn, boolean noModel, List<Input> children) {
    public Entry(Observation observation, Actuator actuator, Long contextId,
        List<Input> dependencies, String rootUrn) {
      this(observation, actuator, contextId, dependencies, rootUrn, false, List.of());
    }

    public Entry(Observation observation, Actuator actuator, Long contextId,
        List<Input> dependencies, String rootUrn, boolean noModel) {
      this(observation, actuator, contextId, dependencies, rootUrn, noModel, List.of());
    }

    public Entry {
      dependencies = List.copyOf(dependencies);
      children = List.copyOf(children);
    }
  }

  public ReconstructionSnapshot {
    entries = List.copyOf(entries);
    metadata = Map.copyOf(metadata);
  }

  public ReconstructionSnapshot(String token, List<Entry> entries, String worldview) {
    this(token, entries, worldview, null, Map.of());
  }

  public ReconstructionSnapshot(String token, List<Entry> entries) {
    this(token, entries, null);
  }

  // Fetch each asset and its immediate adjacency once. In particular do not enumerate all
  // possible paths through the actuator DAG or retrieve geometry per observation.
  private static final String HEADER = """
      MATCH (c:Context {id:$id})-[:HAS_PROVENANCE]->(p:Provenance)
      RETURN c.worldviewCommitment AS worldview, c.user AS owner, c.name AS name,
             c.created AS created, c.persistence AS persistence, c.behaviorUrn AS behavior,
             [(p)-[:HAS_CHILD]->(a:Activity) | a.id] AS roots, $observer AS observer
      """;
  private static final String HEADER_WITH_COHORTS = HEADER + """
      , [(c)-[:HAS_CHILD]->(cohort:Cohort)
         WHERE cohort.geometry IS NOT NULL AND coalesce(cohort.klabCurrent,true)
         | cohort.geometry] AS cohortGeometries
      """;
  private static final String ACTIVITIES = """
      MATCH (a:Activity {ownerContextId:$id})
      RETURN a.id AS id, a.type AS kind, a.urn AS urn, a.start AS start, a.outcome AS outcome,
             a.end AS finished, a.serviceId AS service, a.resolutionOutcome AS resolutionOutcome,
             [(a)-[:TRIGGERED]->(b:Activity) | b.id] AS triggers,
             [(a)-[link:HAS_PLAN]->(p:Actuator) WHERE NOT coalesce(link.embedded,false) | p.id] AS plans,
             [(a)-[:CREATED]->(o:Observation) | o.id] AS created,
             [(a)-[:RESOLVED]->(o:Observation) | o.id] AS resolved,
             [(a)-[:INSTANTIATED]->(o:Observation) | o.id] AS instantiated,
             EXISTS { (a)-[:CLASSIFIED|CHARACTERIZED]->() } AS updates
      ORDER BY id
      """;
  private static final String ACTUATORS = """
      MATCH (p:Actuator {ownerContextId:$id})
      RETURN properties(p) AS fields, p.id AS id,
             [(p)-[:CONTEXTUALIZED_BY]-(o:Observation) | o.id] AS observations,
             [(p)-[r:HAS_CHILD]->(c:Actuator) | [c.id, r.position]] AS children
      ORDER BY id
      """;
  private static final String OBSERVATIONS = """
      MATCH (o:Observation {ownerContextId:$id})
      RETURN properties(o) AS fields, o.id AS id,
             [(o)-[:HAS_GEOMETRY]->(g:Geometry) | g.definition] AS geometries,
             [(o)-[:PERCEIVES_GEOMETRY]->(perception:Geometry) | perception.definition] AS perceived,
             [(o)<-[:HAS_CHILD]-(parent:Observation) | parent.id] AS parents,
             [(o)<-[e:AFFECTS]-(input:Observation) WHERE e.position IS NOT NULL |
                 [input.id, e.position, e.port]] AS inputs,
             EXISTS { (o)-[:HAS_DATA]->() } AS stored,
             [(o)-[:HAS_RELATIONSHIP_SOURCE]->(s:Observation) | s.id] AS sources,
             [(o)-[:HAS_RELATIONSHIP_TARGET]->(t:Observation) | t.id] AS targets,
             [(o)-[:HAS_RELATIONSHIP_PARTICIPANT]->(p:Observation) | p.id] AS participants
      ORDER BY id
      """;

  static ReconstructionSnapshot read(KnowledgeGraphNeo4j graph, ContextScope scope) {
    Record header;
    List<Record> activities, actuators, observations;
    var params = Map.<String, Object>of("id", scope.getId());
    var selected = scope.getObserverId();
    long observer = selected == null || selected <= 0 ? Observation.UNASSIGNED_ID : selected;
    try (var session = graph.driver.session(); var tx = session.beginTransaction()) {
      // The same native lock serializes DigitalTwinImpl root commits. Release it before
      // any semantic hydration, including service calls. The no-op lock write rolls back.
      KnowledgeGraphNeo4j.lockContext(tx, scope.getId());
      header = tx.run(observer == Observation.UNASSIGNED_ID ? HEADER_WITH_COHORTS : HEADER,
          Map.of("id", scope.getId(), "observer", observer)).single();
      activities = tx.run(ACTIVITIES, params).list();
      actuators = tx.run(ACTUATORS, params).list();
      observations = tx.run(OBSERVATIONS, params).list();
      tx.rollback();
    }
    var scan = new Scan(graph, scope);
    scan.collect(header, activities, actuators, observations);
    String commitment = header.get("worldview").asString(null);
    String token = token(scope.getId(), List.of(List.of(header), activities, actuators, observations));
    String worldview = commitment == null ? null
        : Utils.Json.parseObject(commitment, WorldviewCommitment.class).worldviewId();
    return scan.snapshot(header, token, worldview);
  }

  /** Row order is fixed by the queries. Only adjacency sets, never embedded call lists, sort. */
  private static String token(String context, List<List<Record>> sets) {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      digest.update(context.getBytes(StandardCharsets.UTF_8));
      for (var rows : sets) {
        digest.update((byte) 0);
        for (var row : rows) {
          var fields = new TreeMap<>(row.asMap());
          fields.replaceAll((key, value) -> switch (value) {
            case Map<?, ?> map -> new TreeMap<>(map);
            case List<?> list -> list.stream().sorted(Comparator.comparing(Object::toString)).toList();
            case null, default -> value;
          });
          digest.update(Utils.Json.asString(fields).getBytes(StandardCharsets.UTF_8));
        }
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static List<Long> ids(Record row, String name) {
    return row.get(name).asList(Value::asLong).stream().distinct().sorted().toList();
  }

  static Object suppliedValue(String literal) {
    if (literal == null) return null;
    return switch (literal) {
      case AbstractKnowledgeGraph.PAYLOAD_REQUIRED ->
          throw new IllegalStateException("unsupported_document_field: supplied input needs a payload");
      case "true", "false" -> Boolean.valueOf(literal);
      default -> literal.startsWith("\"")
          ? Utils.Json.parseObject(literal, Object.class) : new java.math.BigDecimal(literal);
    };
  }

  private static Record require(Map<Long, Record> index, long id) {
    var row = index.get(id);
    if (row == null) throw new IllegalStateException("missing_binding: missing or foreign asset " + id);
    return row;
  }

  private static Map<Long, Record> index(List<Record> rows) {
    var ret = new LinkedHashMap<Long, Record>();
    for (var row : rows)
      if (ret.put(row.get("id").asLong(), row) != null)
        throw new IllegalStateException("missing_binding: ambiguous asset identity");
    return ret;
  }

  private record Root(String urn, long start) {}

  private static final class Scan {
    private final KnowledgeGraphNeo4j graph;
    private final ContextScope scope;
    private Map<Long, Record> activities, plans, observations;
    private final Set<Long> visited = new HashSet<>();
    private final Set<Long> visiting = new HashSet<>();
    private final Map<Long, Root> submissions = new LinkedHashMap<>();
    private final Map<Long, Long> generatedMembers = new HashMap<>();
    private final Set<Long> noModel = new HashSet<>();
    private final Set<Long> planTargets = new HashSet<>();
    private final Map<Long, Root> occurrences = new LinkedHashMap<>();
    private final Map<Long, Long> producers = new HashMap<>();
    private final Map<Long, Long> bindings = new HashMap<>();
    private final Map<Long, Entry> ordered = new LinkedHashMap<>();
    private final Map<String, org.integratedmodelling.klab.api.knowledge.Observable> meanings = new HashMap<>();

    Scan(KnowledgeGraphNeo4j graph, ContextScope scope) {
      this.graph = graph;
      this.scope = scope;
    }

    // Read the selected agent's perception from the same commit as the program.
    // Cohorts already store their merged extents. Combine them after releasing the graph lock.
    private Geometry creationGeometry(Record header) {
      long observer = header.get("observer").asLong();
      if (observer != Observation.UNASSIGNED_ID) {
        var row = observations.get(observer);
        if (row == null || row.get("perceived").isEmpty()) return null;
        return Geometry.create(row.get("perceived").get(0).asString());
      }
      Geometry merged = null;
      for (var definition : header.get("cohortGeometries").asList(Value::asString).stream()
          .distinct().sorted().toList()) {
        merged = KnowledgeGraphNeo4j.mergePerceivedGeometry(merged, Geometry.create(definition));
      }
      return merged;
    }

    // Attribute the source graph independently of the identity creating the new resource.
    // Never copy raw ACLs, credentials, activity payloads or embedded model admissions.
    ReconstructionSnapshot snapshot(Record header, String token, String worldview) {
      var metadata = new TreeMap<String, String>();
      metadata.put(Metadata.DC_SOURCE, scope.getId());
      metadata.put("reconstruction.snapshot", token);
      var geometry = creationGeometry(header);
      if (geometry != null && !geometry.isEmpty() && !geometry.isUniversal())
        metadata.put("reconstruction.geometry", geometry.encode());
      if (worldview != null) metadata.put("reconstruction.worldview", worldview);
      for (var field : List.of("owner", "name", "created", "persistence", "behavior")) {
        var value = header.get(field).asObject();
        if (value != null) metadata.put("reconstruction." + field, value.toString());
      }
      var config = scope.getConfiguration();
      if (config != null) {
        if (config.getOwner() != null) metadata.putIfAbsent("reconstruction.owner", config.getOwner());
        if (config.getServiceId() != null) metadata.put("reconstruction.runtime", config.getServiceId());
        if (config.getGridUrn() != null) metadata.put("reconstruction.grid", config.getGridUrn());
        if (config.getAccessRights() != null)
          metadata.put("reconstruction.public", Boolean.toString(config.getAccessRights().isPublic()));
      }
      var owner = metadata.get("reconstruction.owner");
      if (owner != null) metadata.put(Metadata.DC_CREATOR, owner);
      var stats = new TreeMap<String, Integer>();
      var services = new java.util.TreeSet<String>();
      long elapsed = 0;
      int completed = 0;
      for (long id : visited) {
        var row = activities.get(id);
        stats.merge(row.get("kind").asString(), 1, Integer::sum);
        var service = row.get("service").asString(null);
        if (service != null && !service.isBlank()) services.add(service);
      }
      // Sum submission durations only. Child durations overlap their parents.
      var roots = ids(header, "roots").stream().filter(visited::contains).map(activities::get)
          .sorted(Comparator.comparingLong(row -> row.get("start").asLong())).toList();
      for (var root : roots) {
        var prefix = "reconstruction.root." + completed++ + ".";
        long start = root.get("start").asLong();
        metadata.put(prefix + "activity", root.get("urn").asString());
        metadata.put(prefix + "start", Long.toString(start));
        long end = root.get("finished").asLong(0);
        if (end >= start) {
          elapsed += end - start;
          metadata.put(prefix + "end", Long.toString(end));
        }
      }
      if (!services.isEmpty()) metadata.put("reconstruction.services", String.join(", ", services));
      stats.forEach((kind, count) -> metadata.put("reconstruction.activities." + kind, count.toString()));
      metadata.put("reconstruction.activities", Integer.toString(visited.size()));
      metadata.put("reconstruction.roots", Integer.toString(roots.size()));
      metadata.put("reconstruction.recordedRootDurationMs", Long.toString(elapsed));
      metadata.put("reconstruction.observations", Integer.toString(observations.size()));
      if (!generatedMembers.isEmpty())
        metadata.put("reconstruction.generatedMembers", Integer.toString(generatedMembers.size()));
      metadata.put("reconstruction.calls", Integer.toString(ordered.values().stream()
          .mapToInt(e -> e.actuator() == null ? 0 : e.actuator().getComputation().size()).sum()));

      String submission = null;
      for (long id : submissions.keySet()) {
        if (generatedMembers.containsKey(id)) continue;
        var input = ordered.get(id).observation();
        if (observations.get(id).get("fields").get(DefaultObserver.AUTOMATIC).asBoolean(false)
            || Boolean.TRUE.equals(input.getMetadata().get(DefaultObserver.AUTOMATIC))) continue;
        var identity = ObservationImpl.logicalUrn(input.getUrn());
        if (identity != null && ObservationImpl.idFromUrn(scope.getId(), input.getUrn()).isEmpty())
          submission = identity;
        metadata.put("reconstruction.submission", submissions.get(id).urn());
        if (submission != null) metadata.put("reconstruction.identity", submission);
        if (input.getObservable() != null && input.getObservable().getUrn() != null)
          metadata.put("reconstruction.observable", input.getObservable().getUrn());
        break;
      }
      return new ReconstructionSnapshot(token, List.copyOf(ordered.values()), worldview, submission, metadata);
    }

    void collect(Record header, List<Record> activityRows, List<Record> planRows,
        List<Record> observationRows) {
      activities = index(activityRows);
      plans = index(planRows);
      observations = index(observationRows);
      var roots = ids(header, "roots").stream().map(id -> require(activities, id))
          .filter(row -> !"CONTEXT_INITIALIZATION".equals(row.get("kind").asString()))
          .sorted(Comparator.comparingLong(row -> row.get("start").asLong(0))).toList();
      for (var row : roots) {
        String urn = row.get("urn").asString(null);
        long start = row.get("start").asLong(0);
        if (!successful(row)) continue;
        if (start <= 0 || urn == null)
          throw new IllegalStateException("submission_order_unavailable: missing start or identity");
        activity(row, new Root(urn, start));
      }
      // Acknowledge actual submitted constants. A created dependency without a plan is
      // not a constant and must never be treated as one just because it has no calls.
      var order = new LinkedHashMap<>(submissions);
      // Start only at submitted objects and actual HAS_PLAN roots. Starting DFS at every
      // producer would let an arbitrary observation ID reorder siblings before their consumer.
      for (long target : planTargets) order.put(target, occurrences.get(producers.get(target)));
      for (long member : generatedMembers.keySet()) {
        var plan = producers.get(member);
        if (plan != null && !plans.get(plan).get("fields").get("computationJson").isEmpty())
          throw new IllegalStateException("unsupported_document_field: member-specific computation");
        order.remove(member);
      }
      order.keySet().stream().sorted(Comparator.<Long>comparingLong(id -> order.get(id).start())
          .thenComparingLong(id -> id)).forEach(id -> emit(id, null));
      for (var collective : new HashSet<>(generatedMembers.values())) {
        var producer = ordered.get(collective);
        if (producer == null || producer.actuator() == null || producer.actuator().getComputation().isEmpty()
            || producer.observation().getObservable().getContextualization() != Contextualization.INSTANTIATION)
          throw new IllegalStateException("missing_binding: missing instantiator for " + collective);
      }
      if (ordered.size() + generatedMembers.size() != observations.size())
        throw new IllegalStateException("missing_binding: observations outside committed plan closure");
    }

    private static boolean successful(Record row) {
      return switch (row.get("outcome").asString("")) {
        case "SUCCESS" -> true;
        case "FAILURE", "INTERNAL_FAILURE" -> false;
        default -> throw new IllegalStateException("snapshot_incomplete: unfinished activity");
      };
    }

    private void activity(Record row, Root root) {
      long id = row.get("id").asLong();
      if (visited.contains(id) || !successful(row)) return;
      if (!visiting.add(id)) throw new IllegalStateException("unsupported_cycle: activity tree");
      if (row.get("updates").asBoolean())
        throw new IllegalStateException("unsupported_document_field: committed semantic update");
      if (Set.of("SUBMISSION", "CONSEQUENCE_SUBMISSION").contains(row.get("kind").asString()))
        for (long created : ids(row, "created")) submissions.putIfAbsent(created, root);
      if ("RESOLUTION".equals(row.get("kind").asString())
          && "NO_MODEL".equals(row.get("resolutionOutcome").asString(null)))
        noModel.addAll(ids(row, "created"));
      var resolved = ids(row, "resolved");
      var attached = ids(row, "plans");
      for (long plan : attached) {
        long observation = plan(plan, root, attached.size() == 1 && resolved.size() == 1
            ? resolved.getFirst() : null);
        if (!resolved.isEmpty() && !resolved.contains(observation))
          throw new IllegalStateException("missing_binding: plan differs from resolved observation");
        planTargets.add(observation);
      }
      // A collective can also contain independently submitted objects. Only a submission
      // triggered by its instantiator and registered under that collective is regenerated.
      var instantiated = "INSTANTIATION".equals(row.get("kind").asString())
          ? ids(row, "instantiated") : List.<Long>of();
      for (long child : ids(row, "triggers")) {
        var triggered = require(activities, child);
        activity(triggered, root);
        if (!instantiated.isEmpty() && visited.contains(child)
            && "SUBMISSION".equals(triggered.get("kind").asString())) {
          for (long member : ids(triggered, "created")) {
            var parents = ids(require(observations, member), "parents");
            if (parents.size() == 1 && instantiated.contains(parents.getFirst()))
              generatedMembers.put(member, parents.getFirst());
          }
        }
      }
      visiting.remove(id);
      visited.add(id);
    }

    private long plan(long id, Root root, Long resolved) {
      if (bindings.containsKey(id)) return bindings.get(id);
      if (!visiting.add(id)) throw new IllegalStateException("unsupported_cycle: actuator graph");
      var row = require(plans, id);
      var fields = row.get("fields");
      if (fields.get("actuatorSchemaVersion").asInt(0) != 1 || fields.get("computationJson").isNull())
        throw new IllegalStateException("legacy_computation: no structured computation for " + id);
      if ("UPDATE".equals(fields.get("actuatorType").asString(null)))
        throw new IllegalStateException("unsupported_document_field: semantic update actuator");
      var targets = ids(row, "observations");
      if (targets.isEmpty() && resolved != null) targets = List.of(resolved);
      if (targets.size() != 1)
        throw new IllegalStateException("missing_binding: ambiguous actuator target " + id);
      long target = targets.getFirst();
      for (var child : row.get("children").values()) plan(child.get(0).asLong(), root, null);
      if (producers.put(target, id) != null)
        throw new IllegalStateException("unsupported_document_field: repeated execution on " + target);
      occurrences.put(id, root);
      bindings.put(id, target);
      visiting.remove(id);
      return target;
    }

    private void emit(long id, Root consumer) {
      if (generatedMembers.containsKey(id))
        throw new IllegalStateException("unresolved_reference: fixed reference to generated member " + id);
      var plan = producers.get(id);
      var root = plan == null ? submissions.get(id) : occurrences.get(plan);
      if (root == null) throw new IllegalStateException("unresolved_reference: observation " + id);
      if (consumer != null && consumer.start() < root.start())
        throw new IllegalStateException("submission_order_unavailable: dependency starts later");
      if (ordered.containsKey(id)) return;
      if (!visiting.add(id)) throw new IllegalStateException("unsupported_cycle: observation " + id);

      var row = require(observations, id);
      if (!row.get("fields").get("klabCurrent").asBoolean(true))
        throw new IllegalStateException("unsupported_document_field: cessation");
      var contexts = ids(row, "parents");
      if (contexts.size() > 1)
        throw new IllegalStateException("missing_binding: ambiguous observation context");
      Long context = contexts.isEmpty() ? null : contexts.getFirst();
      if (context != null) emit(context, root);
      var observation = graph.restoreObservationProperties(row.get("fields"), scope, meanings);
      var participants = ids(row, "participants");
      var sources = ids(row, "sources");
      var targets = ids(row, "targets");
      if (!sources.isEmpty() || !targets.isEmpty()) {
        if (sources.size() != 1 || targets.size() != 1 || !participants.isEmpty())
          throw new IllegalStateException("missing_binding: ambiguous relationship endpoints");
        participants = List.of(sources.getFirst(), targets.getFirst());
      }
      if (!participants.isEmpty()) {
        if (participants.size() != 2 || participants.getFirst().equals(participants.getLast()))
          throw new IllegalStateException("missing_binding: invalid participants");
        for (var endpoint : participants) emit(endpoint, root);
        observation.setParticipants(participants.stream().map(p -> ordered.get(p).observation()).toList());
      }
      var geometries = row.get("geometries").asList(Value::asString);
      var perceived = row.get("perceived").asList(Value::asString);
      if (geometries.size() > 1 || perceived.size() > 1)
        throw new IllegalStateException("missing_binding: ambiguous execution geometry");
      if (!geometries.isEmpty()) observation.setGeometry(Geometry.create(geometries.getFirst()));
      if (!perceived.isEmpty()) observation.setPerceivedGeometry(Geometry.create(perceived.getFirst()));
      ActuatorImpl actuator = null;
      List<Input> inputs = List.of();
      List<Input> children = List.of();
      if (plan != null) {
        var node = require(plans, plan);
        actuator = graph.restoreActuatorProperties(node.get("fields"), scope, meanings);
        actuator.setObservation(observation);
        // Only HAS_CHILD owns an actuator. AFFECTS may also describe an earlier
        // submission reused as a reference. Context ownership is independent of both.
        var owned = new HashSet<Long>();
        for (var edge : node.get("children").values()) {
          long target = bindings.get(edge.get(0).asLong());
          if (!submissions.containsKey(target) && !planTargets.contains(target)) owned.add(target);
        }
        inputs = dependencies(node, row, observation);
        children = inputs.stream().filter(input -> owned.remove(input.observationId())).toList();
        var nested = new HashSet<Long>();
        for (var child : children) nested.add(child.observationId());
        for (var input : inputs)
          if (!nested.contains(input.observationId())) emit(input.observationId(), root);
      }
      if (actuator == null || actuator.getComputation().isEmpty()) {
        if (row.get("stored").asBoolean())
          throw new IllegalStateException("unsupported_document_field: supplied storage needs a payload");
        observation.setValue(suppliedValue(
            row.get("fields").get(AbstractKnowledgeGraph.SUPPLIED_VALUE).asString(null)));
      }
      if (actuator == null && (observation.getMetadata().containsKey(Scheduler.PLAN_METADATA_KEY)
          || Boolean.TRUE.equals(observation.getMetadata().get(Scheduler.EXECUTION_METADATA_KEY))))
        throw new IllegalStateException("missing_binding: absent producer for executable observation");
      ordered.put(id, new Entry(observation, actuator, context, inputs, root.urn(), noModel.contains(id), children));
      visiting.remove(id);
      for (var child : children) emit(child.observationId(), root);
    }

    private List<Input> dependencies(Record plan, Record row, Observation observation) {
      var slots = new TreeMap<Integer, Input>();
      var children = new HashSet<Long>();
      boolean missingPosition = false;
      int expected = plan.get("fields").get("childrenCount").asInt(0);
      // AFFECTS is persisted producer -> consumer. Only marked edges are named call
      // dependencies. Other AFFECTS links may be scheduling or bookkeeping evidence.
      for (var edge : row.get("inputs").values()) {
        int position = edge.get(1).asInt();
        var input = new Input(edge.get(0).asLong(), edge.get(2).asString(null));
        if (position < 0 || input.name() == null || slots.put(position, input) != null)
          throw new IllegalStateException("missing_binding: invalid dependency position or port");
      }
      for (var edge : plan.get("children").values()) {
        long child = edge.get(0).asLong();
        long target = bindings.get(child);
        children.add(target);
        int position = edge.get(1).asInt(expected == 1 ? 0 : -1);
        if (position < 0) {
          missingPosition = true;
          continue;
        }
        var name = plans.get(child).get("fields").get("name").asString(null);
        var existing = slots.putIfAbsent(position, new Input(target, name));
        if (existing != null && existing.observationId() != target)
          throw new IllegalStateException("missing_binding: actuator/observation input conflict");
      }
      // Older graphs omitted reference edges. The scheduler persisted ordered child bindings
      // *after* durable IDs were assigned. Never use a scheduler rank as a port position.
      if (missingPosition || slots.size() != expected) {
        var json = observation.getMetadata().get(Scheduler.PLAN_METADATA_KEY);
        if (!(json instanceof String source))
          throw new IllegalStateException("missing_binding: unavailable ordered dependencies");
        var snapshot = Utils.Json.parseObject(source, Actuator.class);
        if (snapshot.getObservation() == null || snapshot.getObservation().getId() != observation.getId()
            || snapshot.getChildren().size() != expected)
          throw new IllegalStateException("missing_binding: inconsistent scheduled plan");
        for (int i = 0; i < expected; i++) {
          var child = snapshot.getChildren().get(i);
          if (child.getObservation() == null)
            throw new IllegalStateException("missing_binding: missing scheduled input");
          var binding = new Input(child.getObservation().getId(), child.getName());
          var previous = slots.putIfAbsent(i, binding);
          if ((previous != null && !previous.equals(binding))
              || (!children.contains(binding.observationId())
                  && child.getActuatorType() != Actuator.Type.REFERENCE))
            throw new IllegalStateException("missing_binding: inconsistent scheduled input");
        }
      }
      for (int i = 0; i < expected; i++) {
        var input = slots.get(i);
        if (input == null || input.name() == null || input.name().isBlank())
          throw new IllegalStateException("missing_binding: missing input port " + i);
        children.remove(input.observationId());
      }
      if (!children.isEmpty() || slots.size() != expected)
        throw new IllegalStateException("missing_binding: incomplete dependency list");
      return List.copyOf(slots.values());
    }
  }
}
