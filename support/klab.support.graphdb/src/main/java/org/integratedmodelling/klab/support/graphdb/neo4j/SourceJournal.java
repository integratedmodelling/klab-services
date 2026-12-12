package org.integratedmodelling.klab.support.graphdb.neo4j;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.StampedLock;
import org.neo4j.graphdb.*;
import org.neo4j.graphdb.event.*;

/** Before-commit outbox for all database writers, including native storage publication. */
final class SourceJournal implements TransactionEventListener<Long> {
  static final Label LEASE = Label.label("KlabExportLease"), ROW = Label.label("KlabExportRow"),
      CURRENT = Label.label("KlabExportCurrent");
  static final long TTL = 600_000, MAX_LIFETIME = 3_600_000, MAX_CHANGES = 65_536;
  static final int MAX_PAGE = 128, MAX_LEASES = 16, MAX_HEADER_CHARS = 8192;
  static final int PAGE_BYTES = 512 * 1024;
  static final String GENERATION = "klabExportGeneration", TWIN = "klabExportTwin", SEQ = "klabExportSequence";
  private static final Set<String> POLICY = Set.of("user", "rights", "deploymentPending", "templateDeadline");
  private static final Set<String> STRUCTURAL = Set.of("ownerContextId", "im:context-id", "id", "klabCurrent", "semantictype");
  private final ConcurrentHashMap<String,Long> interest = new ConcurrentHashMap<>();
  private final StampedLock enrollment = new StampedLock();
  private volatile boolean restored;
  private volatile boolean hasEdgeIdentities;

  private void restore(GraphDatabaseService database) {
    if (restored) return;
    synchronized (interest) {
      if (restored) return;
      // The first caller after restart may itself be rolling back a lease deletion. Read committed
      // grants in an independent transaction before allowing any writer to bypass capture.
      try (var committed = database.beginTx(); var it = committed.findNodes(LEASE);
          var edges = committed.findNodes(SourceSelection.EDGE_ID)) {
        hasEdgeIdentities = edges.hasNext() || it.hasNext();
        while (it.hasNext()) {
          var lease = it.next();
          long expires = (long) lease.getProperty("expires");
          if (expires > System.currentTimeMillis())
            interest.merge((String) lease.getProperty("source"), expires, Math::max);
        }
      }
      restored = true;
    }
  }

  /** Drain commits that already took the disabled path before the source snapshot starts.
   * Called before acquiring the source node lock. Hints contain no authorization or cursors. */
  void watch(GraphDatabaseService database, String source, long expires) {
    restore(database);
    long stamp = enrollment.writeLock();
    try {
      interest.merge(source, expires, Math::max);
      hasEdgeIdentities = true;
    } finally {
      enrollment.unlockWrite(stamp);
    }
  }

  boolean maintenanceNeeded(GraphDatabaseService database) {
    restore(database);
    long now = System.currentTimeMillis();
    interest.entrySet().removeIf(entry -> entry.getValue() <= now);
    return hasEdgeIdentities;
  }

  private static final class Touch {
    boolean rescan, revoke;
    final Map<String, Entity> headers = new TreeMap<>();
    final Set<Relationship> edges = new HashSet<>();
    final Set<String> retiredEdges = new HashSet<>();
  }

  @Override public Long beforeCommit(TransactionData data, Transaction tx, GraphDatabaseService db) {
    long stamp = enrollment.readLock();
    try {
      restore(db);
      if (interest.isEmpty() && (!hasEdgeIdentities || !data.deletedRelationships().iterator().hasNext())) return stamp;
      long now = System.currentTimeMillis();
      var touched = new TreeMap<String, Touch>();
      var owners = new HashMap<Node,String>();
      var deletedContexts = new HashSet<String>();
      var deletedRoots = new HashSet<Node>();
      for (var label : data.removedLabels())
        if (label.label().equals(SourceSelection.ROOT) && data.isDeleted(label.node())) deletedRoots.add(label.node());
      // Deleted entities no longer expose labels or properties. Neo4j supplies their before-images.
      for (var p : data.removedNodeProperties()) {
        var key = p.key();
        if (key.equals("ownerContextId") || key.equals("im:context-id")) {
          String old = Objects.toString(p.previouslyCommittedValue(), null);
          if (data.isDeleted(p.entity())) owners.put(p.entity(), old);
          if (interested(old, now)) {
            var touch = touched.computeIfAbsent(old, k -> new Touch());
            touch.rescan = true;
            if (!data.isDeleted(p.entity()) && !old.equals(SourceSelection.owner(p.entity()))
                && SourceSelection.contributes(p.entity())) touch.revoke = true;
          }
        }
        if (key.equals("id") && deletedRoots.contains(p.entity()) && p.previouslyCommittedValue() instanceof String id
            && interested(id, now)) deletedContexts.add(id);
      }
      java.util.function.Function<Node,String> owner = n -> owners.computeIfAbsent(n,
          key -> data.isDeleted(key) ? null : SourceSelection.owner(key));
      for (var p : data.assignedNodeProperties()) nodeChange(data, p, owner, touched, now);
      for (var p : data.removedNodeProperties()) nodeChange(data, p, owner, touched, now);
      for (var label : data.assignedLabels()) labelChange(label, owner, touched, now);
      for (var label : data.removedLabels()) labelChange(label, owner, touched, now);
      for (var r : data.createdRelationships()) edgeChange(r, true, owner, touched, now);
      for (var r : data.deletedRelationships()) {
        edgeChange(r, true, owner, touched, now);
        if (hasEdgeIdentities && SourceSelection.EDGES.contains(r.getType().name())) {
          // Retire under the same root lock as a concurrent first enrollment. The mapping might
          // be committed by that enrollment after this callback has started.
          var physical = r.getElementId();
          var prior = tx.findNode(SourceSelection.EDGE_ID, "physical", physical);
          if (prior != null) touched.computeIfAbsent((String) prior.getProperty("source"), k -> new Touch())
              .retiredEdges.add(physical);
          for (var endpoint : r.getNodes()) {
            var id = owner.apply(endpoint);
            if (id != null) touched.computeIfAbsent(id, k -> new Touch()).retiredEdges.add(physical);
          }
        }
      }
      for (var p : data.assignedRelationshipProperties())
        if (SourceSelection.EDGE_FIELDS.contains(p.key()) && !data.isDeleted(p.entity()))
          edgeChange(p.entity(), false, owner, touched, now);
      for (var p : data.removedRelationshipProperties())
        if (SourceSelection.EDGE_FIELDS.contains(p.key()) && !data.isDeleted(p.entity()))
          edgeChange(p.entity(), false, owner, touched, now);

      for (String id : deletedContexts) leases(tx, id).forEach(l -> discard(tx, l));
      for (var entry : touched.entrySet()) {
        String id = entry.getKey();
        var root = SourceSelection.root(tx,id);
        if (root != null) tx.acquireWriteLock(root);
        var touch = entry.getValue();
        for (var physical : touch.retiredEdges) {
          var identity = tx.findNode(SourceSelection.EDGE_ID, "physical", physical);
          if (identity != null && id.equals(identity.getProperty("source"))) identity.delete();
        }
        if (root == null || !interested(id, now)) continue;
        if (!touch.rescan) for (var edge : touch.edges) {
          String key = SourceSelection.edgeKey(tx, edge, id, false);
          if (key != null) touch.headers.put(key, edge);
        }
        long sequence = (long) root.getProperty(SEQ, 0L) + 1;
        boolean changed = false;
        for (var lease : leases(tx, id)) {
          if (entry.getValue().revoke || (long) lease.getProperty("expires") <= now) discard(tx, lease);
          else {
            try {
              if (refresh(tx, lease, touch, sequence)) changed = true;
            } catch (SourceSelection.TooLarge exceeded) {
              discard(tx, lease);
            }
          }
        }
        if (changed) root.setProperty(SEQ, sequence);
      }
      return stamp;
    } catch (RuntimeException | Error failure) {
      enrollment.unlockRead(stamp);
      throw failure;
    }
  }

  private boolean interested(String source, long now) {
    if (source == null) return false;
    var until = interest.get(source);
    if (until == null || until > now) return until != null;
    interest.remove(source, until);
    return false;
  }

  private void nodeChange(TransactionData data, PropertyEntry<Node> p,
      java.util.function.Function<Node,String> owner, Map<String,Touch> touched, long now) {
    var n = p.entity();
    if (data.isDeleted(n)) return;
    String key = p.key();
    if (!SourceSelection.EVENT_FIELDS.contains(key) && !STRUCTURAL.contains(key) && !POLICY.contains(key)) return;
    if (Objects.deepEquals(p.previouslyCommittedValue(), n.getProperty(key, null))) return;
    if (POLICY.contains(key) && n.hasLabel(SourceSelection.ROOT)) {
      if (n.getProperty("id",null) instanceof String id && interested(id, now))
        touched.computeIfAbsent(id, k -> new Touch()).revoke = true;
      return;
    }
    if (!SourceSelection.contributes(n)) return;
    if (key.equals("ownerContextId") || key.equals("im:context-id")) {
      String old = Objects.toString(p.previouslyCommittedValue(), null);
      if (interested(old, now) && !old.equals(SourceSelection.owner(n)))
        touched.computeIfAbsent(old, k -> new Touch()).revoke = true;
    }
    String id = owner.apply(n);
    if (!interested(id, now)) return;
    var touch = touched.computeIfAbsent(id, k -> new Touch());
    if (STRUCTURAL.contains(key)) touch.rescan = true;
    else if (n.hasLabel(SourceSelection.OBS)) {
      var asset = SourceSelection.assetId(n);
      if (asset != null) touch.headers.put("o:" + asset, n);
    }
  }

  private void labelChange(LabelEntry label, java.util.function.Function<Node,String> owner,
      Map<String,Touch> touched, long now) {
    if (!Set.of("Observation", "Activity", "Cohort").contains(label.label().name())) return;
    String id = owner.apply(label.node());
    if (interested(id, now)) touched.computeIfAbsent(id, k -> new Touch()).rescan = true;
  }

  private void edgeChange(Relationship r, boolean structural, java.util.function.Function<Node,String> owner,
      Map<String,Touch> touched, long now) {
    String type = r.getType().name();
    if (!SourceSelection.EDGES.contains(type) && !SourceSelection.SELECTORS.contains(type)) return;
    for (var endpoint : r.getNodes()) {
      var id = owner.apply(endpoint);
      if (!interested(id, now)) continue;
      var touch = touched.computeIfAbsent(id, k -> new Touch());
      if (structural) touch.rescan = true;
      else touch.edges.add(r);
    }
  }

  static List<Node> leases(Transaction tx, String source) {
    try (var it = tx.findNodes(LEASE, "source", source)) { return it.stream().toList(); }
  }

  private boolean refresh(Transaction tx, Node lease, Touch touch, long seq) {
    String id = (String) lease.getProperty("lease");
    boolean events = Boolean.TRUE.equals(lease.getProperty("events",false));
    boolean ports = Boolean.TRUE.equals(lease.getProperty("ports",false));
    var previous = new TreeMap<String, Node>();
    Map<String,String> next;
    if (touch.rescan) {
      next = SourceSelection.snapshot(tx, (String) lease.getProperty("source"),
          (long[]) lease.getProperty("focus"), (long) lease.getProperty("observer"), events, ports,
          (long[])lease.getProperty("observations",null));
      if (next == null) { discard(tx, lease); return false; }
      try (var it = tx.findNodes(CURRENT, "lease", id)) {
        it.forEachRemaining(n -> previous.put((String) n.getProperty("key"), n));
      }
    } else {
      next = new TreeMap<>();
      for (var entry : touch.headers.entrySet()) {
        try (var it = tx.findNodes(CURRENT, "lease", id, "key", entry.getKey())) {
          if (!it.hasNext()) continue;
          previous.put(entry.getKey(), it.next());
          next.put(entry.getKey(), SourceSelection.header(entry.getValue(), events, ports));
        }
      }
    }
    var keys = new TreeSet<>(previous.keySet());
    keys.addAll(next.keySet());
    keys.removeIf(k -> Objects.equals(next.get(k), previous.containsKey(k) ? previous.get(k).getProperty("body") : null));
    if (keys.isEmpty()) return false;
    long pos = (long) lease.getProperty("changes", 0L);
    if (pos + keys.size() > MAX_CHANGES) { discard(tx, lease); return false; }
    for (var k : keys) {
      if (previous.containsKey(k)) previous.get(k).removeLabel(CURRENT);
      writeRow(tx, id, "changes", ++pos, seq, k, next.get(k), k.equals(keys.last()));
    }
    lease.setProperty("changes", pos);
    return true;
  }

  static void writeRow(Transaction tx, String lease, String phase, long position, long seq,
      String key, String body, boolean last) {
    var row = tx.createNode(ROW);
    row.setProperty("lease", lease);
    row.setProperty("phase", phase);
    row.setProperty("pos", position);
    row.setProperty("sequence", seq);
    row.setProperty("key", key);
    row.setProperty("last", last);
    row.setProperty("token", UUID.randomUUID().toString());
    if (body != null) {
      row.setProperty("body", body);
      row.addLabel(CURRENT);
    }
  }

  static void discard(Transaction tx, Node lease) {
    try (var rows = tx.findNodes(ROW, "lease", lease.getProperty("lease"))) {
      rows.forEachRemaining(Node::delete);
    }
    lease.delete();
  }

  @Override public void afterCommit(TransactionData data, Long stamp, GraphDatabaseService db) {
    if (stamp != null) enrollment.unlockRead(stamp);
  }
  @Override public void afterRollback(TransactionData data, Long stamp, GraphDatabaseService db) {
    if (stamp != null) enrollment.unlockRead(stamp);
  }
}
