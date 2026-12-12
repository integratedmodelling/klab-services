package org.integratedmodelling.klab.common.data.impl;

import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Histogram;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.exceptions.KlabUnimplementedException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.Persistence;

/**
 * Base buffer provides the histogram and the geometry indexing/merging.
 *
 * <p>This is the serializable knowledge-graph descriptor. The storage manager owns the live data
 * buffer and dynamic histogram; this class only keeps their durable URN and a fixed {@link
 * Histogram} snapshot.
 */
public class ShardImpl implements Storage.Shard {

  // Local storage routing only. The graph supplies this after checking the sandbox's ownership.
  private transient String templateOrigin;

  public String templateOrigin() { return templateOrigin; }

  public void templateOrigin(String origin) { this.templateOrigin = origin; }

  private Persistence persistence;
  private Data.ShardingStrategy shardingStrategy;
  private int shardIndex;
  private long timestamp;
  private Geometry geometry; // TODO must be a real Geometry, not a scale
  private long id = Observation.UNASSIGNED_ID; // for reference in the knowledge graph
  private String urn; // for persistent reference in the storage manager
  private long transientId = Klab.getNextId();
  private long parentTransientId; // manage
  private long parentId = -1; // TODO manage
  private Histogram histogram;
  private Storage.Type nativeType;
  private int shardCount;
  private String storageRevision;
  private transient Publication publication;
  private transient volatile String stagedReceipt;

  /** Only the immutable root is transported. A restored descriptor carries no publication authority. */
  public String getStorageRevision() { return storageRevision; }
  public void setStorageRevision(String revision) { storageRevision = revision; }
  public record Publication(String context, String parent, String operation, long expiresAt) {
    public void checkActive(boolean cancelled) {
      if (cancelled || System.currentTimeMillis() >= expiresAt)
        throw new IllegalStateException("Cancelled or expired storage publication " + operation);
    }
  }
  public Publication publication() { return publication; }
  public void preparePublication(Publication grant) { publication = grant; }
  public String stagedReceipt() { return stagedReceipt; }
  public synchronized void acceptReceipt(String digest) {
    if (stagedReceipt != null && !stagedReceipt.equals(digest))
      throw new IllegalStateException("Conflicting receipt for shard " + urn);
    stagedReceipt = digest;
  }
  private String keyDictionaryHash;
  private org.integratedmodelling.klab.api.data.mediation.classification.KeyedData.CategoryHistogram categoryHistogram;
  public String getKeyDictionaryHash() { return keyDictionaryHash; }
  public void setKeyDictionaryHash(String value) { keyDictionaryHash = value; }
  public org.integratedmodelling.klab.api.data.mediation.classification.KeyedData.CategoryHistogram getCategoryHistogram() { return categoryHistogram; }
  public void setCategoryHistogram(org.integratedmodelling.klab.api.data.mediation.classification.KeyedData.CategoryHistogram value) { categoryHistogram = value; }

  public ShardImpl() {
    geometry = null;
    shardingStrategy = null;
    shardIndex = -1;
    timestamp = -1;
    urn = null;
    shardCount = 0;
    persistence = null;
  }

  /**
   * @param geometry MUST be an actual Geometry, not a Scale.
   * @param observation
   * @param shardingStrategy
   * @param shardIndex
   * @param timestamp
   * @param persistence
   */
  public ShardImpl(
      Geometry geometry,
      Observation observation,
      Data.ShardingStrategy shardingStrategy,
      int shardIndex,
      int shardCount,
      long timestamp,
      Persistence persistence,
      Storage.Type dataType) {
    this.geometry = geometry;
    this.shardingStrategy = shardingStrategy == null ? null : shardingStrategy.copy();
    this.shardIndex = shardIndex;
    this.timestamp = timestamp;
    this.urn = Utils.Names.fastName();
    this.shardCount = shardCount;
    this.persistence = persistence;
    this.nativeType = dataType;
  }

  public static ShardImpl trivial(Storage.Type dataType) {
    // TODO should have shardCount = 0, plus a literal to convert
    throw new KlabUnimplementedException("trivial shards are not yet supported");
  }

  @Override
  public long getId() {
    return id;
  }

  public void setId(long id) {
    this.id = id;
  }

  @Override
  public int getShardCount() {
    return shardCount;
  }

  public void setShardCount(int shardCount) {
    this.shardCount = shardCount;
  }

  @Override
  public long getTransientId() {
    return transientId;
  }

  @Override
  public int getChildrenCount() {
    return 0;
  }

  @Override
  public Type classify() {
    return Type.DATA;
  }

  public void setPersistence(Persistence persistence) {
    this.persistence = persistence;
  }

  public void setShardingStrategy(Data.ShardingStrategy shardingStrategy) {
    this.shardingStrategy = shardingStrategy == null ? null : shardingStrategy.copy();
  }

  public void setTimestamp(long timestamp) {
    this.timestamp = timestamp;
  }

  public void setGeometry(Geometry geometry) {
    this.geometry = geometry;
  }

  public void setParentId(long parentId) {
    this.parentId = parentId;
  }

  public void setTransientId(long transientId) {
    this.transientId = transientId;
  }

  public void setShardIndex(int shardIndex) {
    this.shardIndex = shardIndex;
  }

  public Persistence getPersistence() {
    return persistence;
  }

  @Override
  public Geometry getGeometry() {
    return geometry;
  }

  @Override
  public Data.ShardingStrategy getShardingStrategy() {
    return shardingStrategy == null ? null : shardingStrategy.copy();
  }

  @Override
  public int getShardIndex() {
    return shardIndex;
  }

  @Override
  public Histogram getHistogram() {
    return this.histogram;
  }

  @Override
  public long getParentTransientId() {
    return parentTransientId;
  }

  public void setParentTransientId(long parentTransientId) {
    this.parentTransientId = parentTransientId;
  }

  public String getUrn() {
    return urn;
  }

  public void setUrn(String urn) {
    this.urn = urn;
  }

  @Override
  public Storage.Type getNativeType() {
    return nativeType;
  }

  public void setNativeType(Storage.Type nativeType) {
    this.nativeType = nativeType;
  }

  @Override
  public long getTimestamp() {
    return timestamp;
  }

  @Override
  public long getParentId() {
    return parentId;
  }

  public void setHistogram(Histogram histogram) {
    this.histogram = histogram;
  }
}
