package org.integratedmodelling.klab.services.runtime.neo4j;

import java.util.*;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.neo4j.driver.TransactionContext;

/** Project only negotiated fields. A remote header must never choose a local label, ID or owner. */
final class ProjectionRecords {
  static final Set<String> EDGES = Set.of("HAS_CHILD","HAS_MEMBER","AFFECTS","HAS_OBSERVER",
      "HAS_RELATIONSHIP_SOURCE","HAS_RELATIONSHIP_TARGET","HAS_RELATIONSHIP_PARTICIPANT");
  static final Set<String> NODE_FIELDS = Set.of("name","urn","observable","semantictype",
      "type","resolved","resolvedCoverage","storageRevision","semanticRevision","perceptionRevision");
  static final Set<String> EDGE_FIELDS = Set.of("role","rank","sequence","weight","type");
  private static final String RECORD = "(r:KlabProjectionRecord {context:$context,origin:$origin,key:row.key}) ";
  private ProjectionRecords() {}

  /** Return whether publication must rebuild membership, participant or synthetic links. */
  static boolean apply(TransactionContext tx,String context,String origin,List<SourceExport.Entry> entries) {
    var changed = new LinkedHashMap<String,SourceExport.Header>();
    for (var entry : entries) {
      if (entry.key() == null) throw new IllegalStateException("Missing source asset key");
      changed.put(entry.key(),entry.record());
    }
    var nodes = new ArrayList<Map<String,Object>>();
    var edges = new ArrayList<Map<String,Object>>();
    var removed = new ArrayList<Map<String,Object>>();
    changed.forEach((key,header) -> {
      if (header == null) { removed.add(Map.of("key",key)); return; }
      if (header.type() == null || header.properties() == null) throw invalid();
      boolean node = "Observation".equals(header.type());
      var fields = new HashMap<String,Object>();
      var allowed = node ? NODE_FIELDS : EDGE_FIELDS;
      if (!allowed.containsAll(header.properties().keySet())) throw invalid();
      for (String field : allowed) {
        Object value = header.properties().get(field);
        if (value != null && !(value instanceof String || value instanceof Boolean || value instanceof Number)) throw invalid();
        fields.put(field.equals("urn") ? "originUrn" : field,value);
      }
      if (node) {
        if (header.id() == null || header.id() <= 0 || !key.equals("o:" + header.id())
            || header.source() != null || header.target() != null) throw invalid();
        nodes.add(Map.of("key",key,"fields",fields,"sourceId",header.id()));
      } else {
        if (!EDGES.contains(header.type()) || !key.startsWith("e:") || header.id() != null
            || header.source() == null || header.target() == null) throw invalid();
        edges.add(Map.of("key",key,"fields",fields,"kind",header.type(),"start",header.source(),"end",header.target()));
      }
    });
    var args = new HashMap<String,Object>();
    args.put("context",context); args.put("origin",origin);
    boolean topologyChanged = !edges.isEmpty() || !removed.isEmpty();
    if (!nodes.isEmpty()) {
      args.put("rows",nodes);
      var added = tx.run("UNWIND $rows AS row MERGE " + RECORD
          + "WITH r WHERE NOT r:KlabProjectedObservation RETURN r.key AS key,r.localId IS NULL AS allocate ORDER BY key",args).list();
      topologyChanged |= !added.isEmpty();
      var missing = added.stream().filter(row -> row.get("allocate").asBoolean()).map(row -> row.get("key").asString()).toList();
      if (!missing.isEmpty()) {
        long first = RuntimeAssetSequence.reserve(tx,missing.size());
        var mappings = new ArrayList<Map<String,Object>>();
        for (String key : missing) mappings.add(Map.of("key",key,"id",first++));
        args.put("mappings",mappings);
        tx.run("UNWIND $mappings AS row MATCH " + RECORD + "SET r.localId=row.id",args).consume();
      }
      tx.run("UNWIND $rows AS row MATCH " + RECORD + """
          SET r:KlabProjectedObservation,r += row.fields,r.ownerContextId=$context,r.id=r.localId,
              r.urn=$context+'.'+toString(r.localId),r.originId=row.sourceId
          """,args).consume();
    }
    if (!edges.isEmpty()) {
      args.put("rows",edges);
      tx.run("UNWIND $rows AS row MERGE " + RECORD + """
          SET r:KlabProjectedEdge,r += row.fields,r.kind=row.kind,r.start=row.start,r.end=row.end
          """,args).consume();
    }
    if (!removed.isEmpty()) {
      args.put("rows",removed);
      tx.run("UNWIND $rows AS row MATCH " + RECORD
          + "REMOVE r:KlabProjectedObservation:KlabProjectedEdge",args).consume();
    }
    return topologyChanged;
  }

  private static IllegalStateException invalid() { return new IllegalStateException("Invalid observation-headers-v1 record"); }

  static void publish(TransactionContext tx,String context) {
    var args = Map.<String,Object>of("context",context);
    // Rebuild private topology from the two complete cuts, including edges received before endpoints.
    tx.run("""
        MATCH (n:KlabProjectionRecord|KlabProjectionRoot {context:$context})-[r]->() DELETE r
        """,args).consume();
    var row = tx.run("""
        MATCH (e:KlabProjectedEdge {context:$context})
        OPTIONAL MATCH (s:KlabProjectionRecord:KlabProjectedObservation {context:$context,origin:e.origin,key:e.start})
        OPTIONAL MATCH (t:KlabProjectionRecord:KlabProjectedObservation {context:$context,origin:e.origin,key:e.end})
        WITH e,s,t WHERE s IS NULL OR t IS NULL RETURN count(e) AS missing
        """,args).single();
    if (row.get("missing").asLong() != 0) throw new IllegalStateException("A projected edge has an unexported endpoint");
    tx.run("""
        MATCH (e:KlabProjectedEdge {context:$context}),
              (s:KlabProjectionRecord {context:$context,origin:e.origin,key:e.start}),
              (t:KlabProjectionRecord {context:$context,origin:e.origin,key:e.end})
        CREATE (s)-[r:$(e.kind)]->(t)
        SET r = e{.role,.rank,.sequence,.weight,.type},r.originKey=e.key
        """,args).consume();
    tx.run("""
        MERGE (root:KlabProjectionRoot {context:$context})
        SET root.id=$context,root.ownerContextId=$context
        MERGE (prov:KlabProjectionProvenance {context:$context})
        SET prov.id=$context+'.PROVENANCE',prov.ownerContextId=$context
        MERGE (flow:KlabProjectionDataflow {context:$context})
        SET flow.id=$context+'.DATAFLOW',flow.ownerContextId=$context
        CREATE (root)-[:HAS_PROVENANCE]->(prov),(root)-[:HAS_DATAFLOW]->(flow)
        WITH root MATCH (o:KlabProjectedObservation {context:$context})
        WHERE NOT EXISTS { MATCH (:KlabProjectedObservation)-[:HAS_CHILD|HAS_MEMBER]->(o) }
        CREATE (root)-[:HAS_CHILD]->(o)
        """,args).consume();
    tx.run("""
        MATCH (o:KlabProjectedObservation {context:$context})
        OPTIONAL MATCH (p:KlabProjectedObservation)-[:HAS_CHILD|HAS_MEMBER]->(o)
        WITH o,min(p.id) AS parent
        SET o.parentId=coalesce(parent,-1000),o.childrenCount=COUNT { (o)-[:HAS_CHILD]->() }
        """,args).consume();
  }

  static void reset(TransactionContext tx, Map<String,Object> args) {
    // Keep mappings so the same logical generation and origin key retain their local ID.
    tx.run("""
        MATCH (r:KlabProjectionRecord {context:$context,origin:$origin})
        REMOVE r:KlabProjectedObservation:KlabProjectedEdge
        """,args).consume();
  }

  static void delete(TransactionContext tx, Map<String,Object> args) {
    tx.run("MATCH (h:KlabCompositionCut {context:$context}) DELETE h",args).consume();
    tx.run("MATCH (r:KlabProjectionRecord {context:$context}) DETACH DELETE r",args).consume();
    tx.run("MATCH (r:KlabProjectionRoot {context:$context}) DETACH DELETE r",args).consume();
    tx.run("""
        MATCH (r:KlabProjectionProvenance|KlabProjectionDataflow {context:$context}) DETACH DELETE r
        """,args).consume();
  }
}
