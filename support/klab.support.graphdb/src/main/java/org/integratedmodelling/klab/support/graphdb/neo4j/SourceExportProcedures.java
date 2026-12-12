package org.integratedmodelling.klab.support.graphdb.neo4j;

import static org.integratedmodelling.klab.support.graphdb.neo4j.SourceJournal.*;

import java.util.*;
import java.util.stream.Stream;
import org.neo4j.graphdb.*;
import org.neo4j.kernel.internal.GraphDatabaseAPI;
import org.neo4j.procedure.*;

/** Bolt entry points for the trusted Runtime. The Runtime verifies the persisted ACL in the
 * guarded transaction before invoking exchange. The public protocol is served over authenticated HTTP. */
public class SourceExportProcedures {
  @Context public Transaction tx;
  @Context public GraphDatabaseAPI database;
  public static class ResultRow {
    public Map<String,Object> value;
    ResultRow(Map<String,Object> value) { this.value = value; }
  }
  static Stream<ResultRow> result(Map<String,Object> map) { return Stream.of(new ResultRow(map)); }

  @Procedure(name = "klab.federation.guard", mode = Mode.WRITE)
  public Stream<ResultRow> guard(@Name("source") String source, @Name("watch") boolean watch) {
    var journal = database.getDependencyResolver().resolveDependency(SourceJournal.class);
    var root = SourceSelection.root(tx,source);
    if (root == null) return result(Map.of("error", "NOT_FOUND"));
    long until = System.currentTimeMillis() + TTL;
    if (watch) journal.watch(database, source, until);
    // Linearize authorization, enrollment, page reads and policy changes on the authoritative root.
    tx.acquireWriteLock(root);
    var fields = new HashMap<>(root.getProperties("user", "rights", "ownerAccount", "deploymentPending", "templateDeadline", TWIN, GENERATION));
    if (root.hasLabel(SourceSelection.COMPOSITION)) {
      var state = root.getProperty("state",null);
      if ("DELETED".equals(state)) return result(Map.of("error","NOT_FOUND"));
      if (root.hasProperty("fence")) return result(Map.of("error","FORBIDDEN"));
      if (!root.hasProperty(GENERATION)) return result(Map.of("error","GENERATION"));
      if (!"ACTIVE".equals(state) || root.hasProperty("historyGap")
          || ((Number)root.getProperty("pendingCount",0L)).longValue()!=0
          || "DEGRADED".equals(root.getProperty("followStatus",null)))
        return result(Map.of("error","UNAVAILABLE"));
      fields.put("composition",true);
      fields.put("ownerAccount",root.getProperty("principal"));
      fields.put("homeHost",root.getProperty("homeHost"));
    }
    if (watch) {
      fields.put("until",until);
      fields.put("observationFilter",true);
    }
    return result(fields);
  }

  @Procedure(name = "klab.federation.exchange", mode = Mode.WRITE)
  public Stream<ResultRow> exchange(@Name("source") String source, @Name("caller") String caller,
      @Name("operation") String operation, @Name("options") Map<String,Object> options) throws Exception {
    var root = SourceSelection.root(tx,source);
    if (root == null) return result(Map.of("error", "NOT_FOUND"));
    long now = System.currentTimeMillis();
    if (operation.equals("describe")) {
      var description = new HashMap<>(profile());
      if (root.hasProperty("worldviewCommitment")) description.put("commitment", root.getProperty("worldviewCommitment"));
      return result(description);
    }
    long until = (long) options.getOrDefault("until", 0L);
    if ((operation.equals("open") || operation.equals("renew")) && until <= now) return result(Map.of("error", "EXPIRED"));
    if (operation.equals("open")) return result(open(root, source, caller, options, now));
    if (!Objects.equals(root.getProperty(GENERATION, null), options.get("generation")))
      return result(Map.of("error", "GENERATION"));
    var lease = tx.findNode(LEASE, "lease", options.get("lease"));
    if (lease == null || !source.equals(lease.getProperty("source"))) {
      return result(operation.equals("release") ? Map.of("released", true) : Map.of("error", "EXPIRED"));
    }
    if (!caller.equals(lease.getProperty("caller"))) return result(Map.of("error", "FORBIDDEN"));
    if (!lease.getProperty("generation").equals(options.get("generation"))) return result(Map.of("error", "GENERATION"));
    if (operation.equals("release") || (long) lease.getProperty("expires") <= now) {
      discard(tx, lease);
      return result(operation.equals("release") ? Map.of("released", true) : Map.of("error", "EXPIRED"));
    }
    if (Boolean.TRUE.equals(lease.getProperty("events",false)) && !Boolean.TRUE.equals(options.get("allowEvents")))
      return result(Map.of("error", "FORBIDDEN"));
    if (Boolean.TRUE.equals(lease.getProperty("ports",false)) && !Boolean.TRUE.equals(options.get("allowPorts")))
      return result(Map.of("error", "FORBIDDEN"));
    if (operation.equals("renew")) {
      long expiry = Math.min(until, (long) lease.getProperty("deadline"));
      lease.setProperty("expires", expiry);
      return result(manifest(root, lease));
    }
    if (operation.equals("check"))
      return result(lease.getProperties("lease","expires","cut","snapshot","changesStart"));
    boolean oneTransaction=operation.equals("transaction");
    if (!oneTransaction && !operation.equals("snapshot") && !operation.equals("changes")) return result(Map.of("error", "INVALID"));
    return result(page(root, lease, oneTransaction ? "changes" : operation, (String) options.get("cursor"), (long) options.get("limit"),oneTransaction));
  }

  private Map<String,Object> open(Node root, String source, String caller, Map<String,Object> opts, long now) {
    boolean events = "observation-events-v1".equals(opts.get("profile"));
    if (events && !Boolean.TRUE.equals(opts.get("allowEvents"))) return Map.of("error", "FORBIDDEN");
    if (!events && !"observation-headers-v1".equals(opts.get("profile"))) return Map.of("error", "PROFILE");
    int active = 0;
    for (var prior : leases(tx, source)) {
      if ((long) prior.getProperty("expires") <= now || !prior.getProperty("generation").equals(root.getProperty(GENERATION,null)))
        discard(tx, prior);
      else active++;
    }
    if (active >= MAX_LEASES) return Map.of("error", "LEASE_LIMIT");
    var focus = ((List<?>) opts.get("focus")).stream().mapToLong(n -> ((Number) n).longValue()).toArray();
    long observer = (long) opts.getOrDefault("observer", 0L);
    Map<String,String> snapshot;
    boolean ports = root.hasLabel(SourceSelection.COMPOSITION) && Boolean.TRUE.equals(opts.get("allowPorts"));
    long[] observations = opts.get("observations") instanceof List<?> ids
        ? ids.stream().mapToLong(id -> ((Number)id).longValue()).sorted().toArray() : null;
    try { snapshot = SourceSelection.snapshot(tx, source, focus, observer, events, ports, observations); }
    catch (SourceSelection.TooLarge limit) { return Map.of("error", "TOO_LARGE"); }
    if (snapshot == null) return Map.of("error", "SELECTION");
    if (!root.hasProperty(TWIN)) root.setProperty(TWIN, UUID.randomUUID().toString());
    if (!root.hasProperty(GENERATION)) root.setProperty(GENERATION, UUID.randomUUID().toString());
    var lease = tx.createNode(LEASE);
    String id = UUID.randomUUID().toString();
    long cut = (long) root.getProperty(SEQ, 0L);
    lease.setProperty("lease", id);
    lease.setProperty("source", source);
    lease.setProperty("generation", root.getProperty(GENERATION));
    lease.setProperty("caller", caller);
    lease.setProperty("focus", focus);
    if (events) lease.setProperty("events", true);
    if (ports) lease.setProperty("ports",true);
    if (observations!=null) lease.setProperty("observations",observations);
    lease.setProperty("observer", observer);
    lease.setProperty("cut", cut);
    lease.setProperty("snapshot", UUID.randomUUID().toString());
    lease.setProperty("changesStart", UUID.randomUUID().toString());
    lease.setProperty("expires", opts.get("until"));
    long deadline=opts.get("historyUntil") instanceof Long authorized
        ? Math.min(authorized,now+java.time.Duration.ofDays(1).toMillis()) : now+MAX_LIFETIME;
    lease.setProperty("deadline",deadline);
    if (opts.containsKey("historyUntil")) lease.setProperty("maxLifetimeMillis",deadline-now);
    if (root.hasProperty("worldviewCommitment")) lease.setProperty("commitment", root.getProperty("worldviewCommitment"));
    long pos = 0;
    for (var entry : snapshot.entrySet())
      writeRow(tx, id, "snapshot", ++pos, cut, entry.getKey(), entry.getValue(), pos == snapshot.size());
    return manifest(root, lease);
  }

  private static Map<String,Object> manifest(Node root, Node lease) {
    var ret = new HashMap<>(lease.getProperties("lease", "expires", "cut", "snapshot", "changesStart", "commitment"));
    ret.put("twin", root.getProperty(TWIN));
    ret.put("generation", root.getProperty(GENERATION));
    ret.putAll(profile((long)lease.getProperty("maxLifetimeMillis",MAX_LIFETIME),
        Boolean.TRUE.equals(lease.getProperty("events",false)), Boolean.TRUE.equals(lease.getProperty("ports",false))));
    return ret;
  }

  private static Map<String,Object> profile() {
    return profile(MAX_LIFETIME,false,false);
  }

  private static Map<String,Object> profile(long maxLifetime, boolean events, boolean ports) {
    var fields = (events ? SourceSelection.EVENT_FIELDS : SourceSelection.NODE_FIELDS).stream();
    if (ports) fields = java.util.stream.Stream.concat(fields,java.util.stream.Stream.of("inputPorts"));
    return Map.of("name", events ? "observation-events-v1" : "observation-headers-v1",
        "nodeTypes", List.of("Observation"),
        "limits", Map.of("pageSize",MAX_PAGE,"pageBytes",PAGE_BYTES,"records",MAX_CHANGES,"headerChars",MAX_HEADER_CHARS,
            "activeLeases",MAX_LEASES,"ttlMillis",TTL,"maxLifetimeMillis",maxLifetime),
        "nodeFields", fields.sorted().toList(),
        "edgeTypes", SourceSelection.EDGES.stream().sorted().toList(),
        "edgeFields", SourceSelection.EDGE_FIELDS.stream().sorted().toList());
  }

  private Map<String,Object> page(Node root, Node lease, String phase, String cursor, long limit,boolean oneTransaction)
      throws com.fasterxml.jackson.core.JsonProcessingException {
    if (limit < 1 || limit > MAX_PAGE || cursor == null) return Map.of("error", "INVALID");
    String id = (String) lease.getProperty("lease");
    long after = 0;
    if (!cursor.equals(lease.getProperty(phase.equals("snapshot") ? "snapshot" : "changesStart"))) {
      var row = tx.findNode(ROW, "token", cursor);
      if (row == null || !id.equals(row.getProperty("lease")) || !phase.equals(row.getProperty("phase")))
        return Map.of("error", "INVALID");
      after = (long) row.getProperty("pos");
    }
    var records = new ArrayList<Map<String,Object>>();
    boolean more = false;
    long watermark=(long)(phase.equals("snapshot") ? lease.getProperty("cut") : root.getProperty(SEQ,0L));
    int bytes = 512; // envelope, origin identity and cursors
    try (var rows = tx.execute("""
        MATCH (r:KlabExportRow {lease:$lease, phase:$phase}) WHERE r.pos > $after
        RETURN r ORDER BY r.pos LIMIT $limit
        """, Map.of("lease",id, "phase",phase, "after",after, "limit",limit+1))) {
      while (rows.hasNext()) {
        var row = (Node) rows.next().get("r");
        var body = (String) row.getProperty("body", null);
        // The allowance covers entry fields, key, and nullable typed-header fields on the wire.
        int cost = 256 + (body == null ? 0 : body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        if (records.size() == limit || bytes + cost > PAGE_BYTES) {
          more = true;
          break;
        }
        bytes += cost;
        var entry = new HashMap<>(row.getProperties("sequence", "key", "last"));
        if (body != null) entry.put("record", SourceSelection.JSON.readValue(body, Map.class));
        records.add(entry);
        cursor = (String) row.getProperty("token");
        if (oneTransaction) {
          watermark=(long)entry.get("sequence");
          if (Boolean.TRUE.equals(entry.get("last"))) break;
        }
      }
    }
    return Map.of("records",records, "next",cursor, "more",more,
        "watermark",watermark);
  }

  /** Run on the maintenance thread even for dormant sources. Recheck expiry under the writer lock. */
  static void reap(GraphDatabaseService database) {
    if (!((GraphDatabaseAPI) database).getDependencyResolver().resolveDependency(SourceJournal.class)
        .maintenanceNeeded(database)) return;
    List<String> candidates;
    try (var tx = database.beginTx(); var rows = tx.execute("""
        MATCH (l:KlabExportLease) WHERE l.expires <= $now RETURN DISTINCT l.source AS source
        """, Map.of("now", System.currentTimeMillis()))) {
      candidates = rows.columnAs("source").stream().map(Object::toString).toList();
    }
    for (String id : candidates) {
      try (var tx = database.beginTx()) {
        var root = SourceSelection.root(tx,id);
        if (root != null) tx.acquireWriteLock(root);
        for (var lease : leases(tx, id))
          if ((long) lease.getProperty("expires") <= System.currentTimeMillis()) discard(tx, lease);
        tx.commit();
      }
    }
  }

  static void installIndexes(GraphDatabaseService database) {
    for (String spec : List.of("KlabExportLease(lease)", "KlabExportLease(source)", "KlabExportLease(expires)",
        "KlabExportRow(token)", "KlabExportRow(lease,phase,pos)", "KlabExportRow(lease)", "KlabExportCurrent(lease,key)",
        "KlabExportRow(lease,key,sequence)", "KlabExportCurrent(lease)", "KlabExportEdge(physical)",
        "Observation(ownerContextId)", "Observation(`im:context-id`)")) {
      int split = spec.indexOf('(');
      String label = spec.substring(0, split);
      String fields = spec.substring(split + 1, spec.length()-1);
      String index = "klabExport" + (label + fields).replaceAll("[^a-zA-Z0-9]", "");
      database.executeTransactionally("CREATE INDEX " + index + " IF NOT EXISTS FOR (n:" + label
          + ") ON (n." + fields.replace(",", ",n.") + ")");
    }
  }
}
