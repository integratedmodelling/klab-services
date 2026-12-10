package org.integratedmodelling.klab.services.runtime.neo4j;

import java.util.*;
import java.util.function.BooleanSupplier;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.knowledge.SemanticEvidenceBinding;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyRequest;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceValues;
import org.integratedmodelling.klab.common.data.impl.ShardImpl;
import org.neo4j.driver.SimpleQueryRunner;

/** Collect HAS_DATA links; advance all heads in the same transaction as the scientific effects. */
final class RevisionPublication {
  private record Slice(ShardImpl.Publication grant, String root, int count, BitSet seen) {}
  private final Map<Long, Slice> outputs = new TreeMap<>();
  private record Producer(Activity activity, Observation output, GraphModel.Relationship effect) {}
  private static final Producer AMBIGUOUS = new Producer(null,null,null);
  private Map<Long,Producer> producers;

  /** Called for scientific effect edges written in this transaction on an opted-in source. */
  void produced(Activity activity, Observation output, GraphModel.Relationship effect) {
    if (activity.getId() <= 0 || output.getId() <= 0 || activity.getType() == null
        || activity.getType().getContextualization() == null
        || activity.getType().getContextualization() == org.integratedmodelling.klab.api.knowledge.Contextualization.VOID
        || GraphModel.Relationship.forContextualization(activity.getType().getContextualization()) != effect) return;
    if (producers == null) producers = new HashMap<>();
    var producer = new Producer(activity,output,effect);
    producers.merge(output.getId(),producer,(one,two) -> one != AMBIGUOUS && one.activity().getId() == two.activity().getId()
        && one.effect() == two.effect() ? one : AMBIGUOUS);
  }

  private SourceValues.Production production(long id) {
    var producer = producers == null ? null : producers.get(id);
    if (producer == null || producer == AMBIGUOUS) return null;
    var activity = producer.activity();
    var output = producer.output();
    if (activity.getOutcome() != Activity.Outcome.SUCCESS || activity.getUrn() == null || output.getObservable() == null
        || output.getGeometry() == null || activity.getMetadata() == null) return null;
    var encoded = activity.getMetadata().get(SemanticEvidenceBinding.DATA_KEY);
    if (!(encoded instanceof String json) || json.length() > 32768) return null;
    SemanticEvidenceBinding proof;
    try { proof = Utils.Json.parseObject(json,SemanticEvidenceBinding.class); }
    catch (RuntimeException invalid) { return null; }
    if (proof == null || !proof.complete() || proof.witness() == null || !proof.witness().completeAt(System.currentTimeMillis())
        || !proof.witness().inputHash().equals(new SemanticDependencyRequest(null,-1,null,proof.obligations()).inputHash())) return null;
    var selected = activity.getMetadata().get(Metadata.IM_OBSERVER_SELECTION_ID);
    Long observer = selected instanceof Long persisted && persisted >= 0 ? persisted : null;
    var unit = output.getObservable().getUnit();
    String definition = unit instanceof org.integratedmodelling.klab.api.data.mediation.impl.UnitImpl nativeUnit
        ? nativeUnit.getDefinition() : null;
    return new SourceValues.Production(activity.getId(),activity.getUrn(),producer.effect().name(),output.getObservable().getUrn(),
        definition,output.getGeometry().encode(),output.getResolvedCoverage(),output.getParentId()>0 ? output.getParentId() : null,
        observer,proof);
  }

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

  void publish(SimpleQueryRunner tx, String context, BooleanSupplier cancelled) {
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
      var provenance = production(entry.getKey());
      String recordProducer = "";
      if (provenance != null) {
        var json = Utils.Json.asString(provenance);
        if (json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 65536) {
          params.put("production",json);
          params.put("activity",provenance.activityId());
          params.put("effect",provenance.effect());
          params.put("parentId",provenance.parentId());
          params.put("observerId",provenance.observerId());
          recordProducer = """
              WITH o,receipt
              OPTIONAL MATCH (a:Activity {id:$activity})-[effect]->(o)
              WHERE coalesce(a.ownerContextId,a.`im:context-id`)=$ctx AND type(effect)=$effect
              WITH o,receipt,collect(DISTINCT a) AS producers
              CALL (o) {
                MATCH (b:Observation)-[:HAS_CHILD]->(o)
                WHERE coalesce(b.ownerContextId,b.`im:context-id`)=$ctx
                WITH DISTINCT b LIMIT 2 RETURN collect(b) AS bearers
              }
              CALL (producers) {
                UNWIND producers AS producer MATCH (producer)-[:HAS_OBSERVER]->(s:Observation)
                WHERE coalesce(s.ownerContextId,s.`im:context-id`)=$ctx
                WITH DISTINCT s LIMIT 2 RETURN collect(s) AS observers
              }
              WITH o,receipt,producers,
                CASE WHEN size(bearers)=1 AND ($parentId IS NULL OR bearers[0].id=$parentId)
                  AND size(bearers[0].urn)<=8192 AND size(bearers[0].observable)<=8192 THEN bearers[0] END AS b,
                CASE WHEN size(observers)=1 AND observers[0].id=$observerId
                  AND size(observers[0].urn)<=8192 AND size(observers[0].observable)<=8192 THEN observers[0] END AS s
              FOREACH (producer IN producers |
                SET receipt.production=$production,
                    receipt.bearerId=b.id,receipt.bearerUrn=b.urn,receipt.bearerObservable=b.observable,
                    receipt.observerId=s.id,receipt.observerUrn=s.urn,receipt.observerObservable=s.observable
                CREATE (producer)-[:PRODUCED_REVISION]->(receipt))
              """;
        }
      }
      var rows = tx.run("""
          MATCH (o:Observation {id:$id, ownerContextId:$ctx})
          SET o.id = o.id
          WITH o WHERE o.storageRevision = $parent OR (o.storageRevision IS NULL AND $parent IS NULL)
          SET o.storageRevision = $root
          CREATE (o)-[:HAS_STORAGE_REVISION]->(receipt:StorageRevision {
            ownerContextId:$ctx, operation:$op, root:$root, predecessor:$parent})
          """ + recordProducer + " RETURN o.id AS id", params).list();
      if (rows.size() != 1) throw new IllegalStateException("Stale or foreign storage publication " + grant.operation());
    }
    for (var slice : outputs.values()) slice.grant.checkActive(cancelled.getAsBoolean());
  }
}
