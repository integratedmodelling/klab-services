package org.integratedmodelling.klab.services.runtime.neo4j;

import java.util.*;
import java.util.function.BooleanSupplier;
import org.integratedmodelling.klab.common.data.impl.ShardImpl;
import org.neo4j.driver.SimpleQueryRunner;

/** Collect HAS_DATA links; advance all heads in the same transaction as the scientific effects. */
final class RevisionPublication {
  private record Slice(ShardImpl.Publication grant, String root, int count, BitSet seen) {}
  private final Map<Long, Slice> outputs = new TreeMap<>();

  Set<Long> owners() { return outputs.keySet(); }

  void include(String context, long owner, ShardImpl shard) {
    var grant = shard.publication();
    if (owner <= 0 || grant == null || !context.equals(grant.context())
        || shard.getStorageRevision() == null || shard.stagedReceipt() == null)
      throw new IllegalStateException("Missing sealed storage publication");
    var slice = outputs.computeIfAbsent(owner, k -> new Slice(grant, shard.getStorageRevision(),
        shard.getShardCount(), new BitSet()));
    int i = shard.getShardIndex();
    if (!slice.grant.equals(grant) || !slice.root.equals(shard.getStorageRevision())
        || slice.count != shard.getShardCount() || i < 0 || i >= slice.count || slice.seen.get(i))
      throw new IllegalStateException("Conflicting storage partition in graph transaction");
    slice.seen.set(i);
  }

  static String committed(SimpleQueryRunner tx, String context, String operation) {
    var records = tx.run("MATCH (:Observation {ownerContextId:$ctx})-[:HAS_STORAGE_REVISION]->"
        + "(r:StorageRevision {ownerContextId:$ctx, operation:$op}) RETURN r.root AS root",
        Map.of("ctx", context, "op", operation)).list();
    if (records.size() > 1) throw new IllegalStateException("Ambiguous storage operation " + operation);
    return records.isEmpty() ? null : records.getFirst().get("root").asString();
  }

  void publish(org.neo4j.driver.Transaction tx, String context, BooleanSupplier cancelled) {
    for (var entry : outputs.entrySet()) {
      var slice = entry.getValue();
      var grant = slice.grant();
      grant.checkActive(cancelled.getAsBoolean());
      if (slice.seen.cardinality() != slice.count) throw new IllegalStateException("Incomplete storage slice");
      // The enclosing graph transaction already holds the context lock. Lock the owner before CAS.
      if (committed(tx, context, grant.operation()) != null)
        throw new IllegalStateException("Storage operation already committed: " + grant.operation());
      var params = new HashMap<String,Object>();
      params.put("ctx", context);
      params.put("id", entry.getKey());
      params.put("parent", grant.parent());
      params.put("root", slice.root);
      params.put("op", grant.operation());
      var rows = tx.run("""
          MATCH (o:Observation {id:$id, ownerContextId:$ctx})
          SET o.id = o.id
          WITH o WHERE o.storageRevision = $parent OR (o.storageRevision IS NULL AND $parent IS NULL)
          SET o.storageRevision = $root
          CREATE (o)-[:HAS_STORAGE_REVISION]->(:StorageRevision {
            ownerContextId:$ctx, operation:$op, root:$root, predecessor:$parent})
          RETURN o.id AS id
          """, params).list();
      if (rows.size() != 1) throw new IllegalStateException("Stale or foreign storage publication " + grant.operation());
    }
    for (var slice : outputs.values()) slice.grant.checkActive(cancelled.getAsBoolean());
  }
}
