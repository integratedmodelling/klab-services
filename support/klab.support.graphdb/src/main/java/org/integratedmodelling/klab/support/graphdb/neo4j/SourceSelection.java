package org.integratedmodelling.klab.support.graphdb.neo4j;

import static org.neo4j.graphdb.Direction.*;
import static org.neo4j.graphdb.RelationshipType.withName;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.neo4j.graphdb.*;

/** The negotiated observation-headers-v1 projection. No flattened metadata or local storage paths. */
final class SourceSelection {
  static final Label OBS = Label.label("Observation");
  static final Label ROOT = Label.label("Context");
  static final Label EDGE_ID = Label.label("KlabExportEdge");
  static final Set<String> NODE_FIELDS = Set.of("name", "urn", "observable", "semantictype", "type",
      "resolved", "resolvedCoverage", "storageRevision", "semanticRevision", "perceptionRevision");
  static final Set<String> EDGE_FIELDS = Set.of("role", "rank", "sequence", "weight", "type");
  static final Set<String> EDGES = Set.of("HAS_CHILD", "HAS_MEMBER", "AFFECTS", "HAS_OBSERVER",
      "HAS_RELATIONSHIP_SOURCE", "HAS_RELATIONSHIP_TARGET", "HAS_RELATIONSHIP_PARTICIPANT");
  static final Set<String> SELECTORS = Set.of("HAS_CHILD", "HAS_MEMBER", "HAS_OBSERVER", "CREATED");
  static final ObjectMapper JSON = new ObjectMapper();
  private static final Label COHORT = Label.label("Cohort");
  private static final Label ACTIVITY = Label.label("Activity");
  static final class TooLarge extends RuntimeException {}

  static boolean contributes(Node n) {
    return n.hasLabel(OBS) || n.hasLabel(ACTIVITY) || n.hasLabel(COHORT);
  }

  static String owner(Node n) {
    var value = n.getProperty("ownerContextId", null);
    if (value == null) value = n.getProperty("im:context-id", null);
    return value instanceof String context ? context : null;
  }

  static Long assetId(Node n) {
    var value = n.getProperty("id", null);
    if (!(value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte)) return null;
    long id = ((Number) value).longValue();
    return id > 0 ? id : null;
  }

  static String nodeKey(Node n) {
    return "o:" + assetId(n);
  }

  static String header(Entity entity) {
    var fields = entity instanceof Node ? NODE_FIELDS : EDGE_FIELDS;
    var properties = new TreeMap<String, Object>();
    for (String field : fields) {
      var value = entity.getProperty(field, null);
      if (value instanceof String || value instanceof Number || value instanceof Boolean)
        properties.put(field, value);
    }
    var record = new TreeMap<String, Object>();
    record.put("properties", properties);
    if (entity instanceof Relationship edge) {
      record.put("type", edge.getType().name());
      record.put("source", nodeKey(edge.getStartNode()));
      record.put("target", nodeKey(edge.getEndNode()));
    } else {
      record.put("type", "Observation");
      record.put("id", entity.getProperty("id"));
    }
    try {
      var encoded = JSON.writeValueAsString(record);
      if (encoded.length() > SourceJournal.MAX_HEADER_CHARS) throw new TooLarge();
      return encoded;
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Cannot encode a source header", e);
    }
  }

  private static boolean current(Node node, String context) {
    return context.equals(owner(node)) && Boolean.TRUE.equals(node.getProperty("klabCurrent", true));
  }

  /** Return null if a named selector has ceased to be valid. */
  static Map<String,String> snapshot(Transaction tx, String context, long[] focus, long observerId) {
    var owned = new HashMap<Long, Node>();
    for (String field : List.of("ownerContextId", "im:context-id")) {
      try (var it = tx.findNodes(OBS, field, context)) {
        while (it.hasNext()) {
          var n = it.next();
          var id = assetId(n);
          if (id == null || !current(n, context)) continue;
          var prior = owned.put(id, n);
          if (prior != null && !prior.equals(n)) return null;
          if (owned.size() > SourceJournal.MAX_CHANGES) throw new TooLarge();
        }
      }
    }
    Set<Node> visible = new HashSet<>(owned.values());
    for (long id : focus) {
      var root = owned.get(id);
      if (root == null || !visible.contains(root)) return null;
      visible.clear();
      var pending = new ArrayDeque<Node>();
      pending.add(root);
      visible.add(root);
      while (!pending.isEmpty()) {
        var n = pending.remove();
        try (var links = n.getRelationships(OUTGOING, withName("HAS_CHILD"), withName("HAS_MEMBER"))) {
          for (var link : links) {
            var child = link.getEndNode();
            if (current(child, context) && (child.hasLabel(OBS) || child.hasLabel(COHORT)) && visible.add(child)) {
              if (visible.size() > SourceJournal.MAX_CHANGES) throw new TooLarge();
              pending.add(child);
            }
          }
        }
      }
    }
    visible.removeIf(n -> !n.hasLabel(OBS) || !owned.containsKey(assetId(n)));
    if (observerId != 0) {
      var observer = owned.get(observerId);
      if (observer == null || !"AGENT".equals(observer.getProperty("semantictype", ""))) return null;
      var observed = new HashSet<Node>();
      observed.add(observer);
      try (var observers = observer.getRelationships(INCOMING, withName("HAS_OBSERVER"))) {
        for (var r : observers) {
          var actor = r.getStartNode();
          if (!current(actor, context)) continue;
          if (actor.hasLabel(OBS)) observed.add(actor);
          if (actor.hasLabel(ACTIVITY)) {
            try (var created = actor.getRelationships(OUTGOING, withName("CREATED"))) {
              for (var effect : created) observed.add(effect.getEndNode());
            }
          }
        }
      }
      visible.retainAll(observed);
    }
    var result = new TreeMap<String,String>();
    for (var n : visible) {
      result.put(nodeKey(n), header(n));
      if (result.size() > SourceJournal.MAX_CHANGES) throw new TooLarge();
      try (var outgoing = n.getRelationships(OUTGOING)) {
        for (var r : outgoing) {
          if (!EDGES.contains(r.getType().name()) || !visible.contains(r.getEndNode())) continue;
          result.put(edgeKey(tx, r, context, true), header(r));
          if (result.size() > SourceJournal.MAX_CHANGES) throw new TooLarge();
        }
      }
    }
    return result;
  }

  /** Keep origin identities off scientific edges. Deletion retires this mapping in the same commit
   * even between enrollments, before Neo4j can recycle the physical relationship ID. */
  static String edgeKey(Transaction tx, Relationship edge, String context, boolean create) {
    var physical = edge.getElementId();
    var identity = tx.findNode(EDGE_ID, "physical", physical);
    if (identity == null) {
      if (!create) return null;
      identity = tx.createNode(EDGE_ID);
      identity.setProperty("physical", physical);
      identity.setProperty("source", context);
      identity.setProperty("key", "e:" + UUID.randomUUID());
    }
    return (String) identity.getProperty("key");
  }
}
