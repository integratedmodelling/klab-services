package org.integratedmodelling.klab.services.runtime.neo4j;

import org.integratedmodelling.klab.api.exceptions.KlabStorageException;
import org.neo4j.driver.Driver;

/** Database-wide high-water mark shared by all Runtime graph instances. */
final class RuntimeAssetSequence {
  private static final String CONSTRAINT =
      """
      CREATE CONSTRAINT runtime_asset_sequence_name IF NOT EXISTS
      FOR (s:RuntimeAssetSequence) REQUIRE s.name IS UNIQUE
      """;
  private static final String INITIALIZE =
      """
      MERGE (s:RuntimeAssetSequence {name:'runtime'})
      SET s.name = s.name
      WITH s WHERE s.nextId IS NULL
      OPTIONAL MATCH (legacy:Statistics)
      WITH s, max(legacy.nextId) AS legacyHighWater
      OPTIONAL MATCH (asset) WHERE asset.id IS :: INTEGER NOT NULL AND asset.id > 0
      WITH s, legacyHighWater, max(asset.id) AS assetHighWater
      SET s.nextId = reduce(high = 0, id IN [legacyHighWater, assetHighWater] |
        CASE WHEN id > high THEN id ELSE high END)
      """;
  private static final String ALLOCATE =
      """
      MATCH (s:RuntimeAssetSequence {name:'runtime'})
      SET s.nextId = s.nextId + 1
      RETURN s.nextId AS id
      """;

  private RuntimeAssetSequence() {}

  static void initialize(Driver driver) {
    driver.executableQuery(CONSTRAINT).execute();
    driver.executableQuery(INITIALIZE).execute();
  }

  static long allocate(Driver driver) {
    var rows = driver.executableQuery(ALLOCATE).execute().records();
    if (rows.size() != 1 || rows.getFirst().get("id").isNull()) {
      throw new KlabStorageException("Knowledge graph asset sequence is missing or uninitialized");
    }
    return rows.getFirst().get("id").asLong();
  }

  /** Reserve a contiguous block in the same commit as the imported origin mappings. */
  static long reserve(org.neo4j.driver.TransactionContext tx, int count) {
    if (count < 1) throw new IllegalArgumentException("Expected a positive reservation");
    return tx.run("""
        MATCH (s:RuntimeAssetSequence {name:'runtime'})
        SET s.nextId=s.nextId+$count RETURN s.nextId-$count+1 AS first
        """,java.util.Map.of("count",count)).single().get("first").asLong();
  }
}
