package org.integratedmodelling.klab.runtime.storage;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.utilities.Utils;

/** Immutable numeric observation slices. Visibility belongs to the graph transaction. */
final class SharedRevisionStore implements AutoCloseable {
  record Part(String urn, int ordinal, String geometry, String curve, String type, long count,
              long timestamp, String payload) {}
  record Manifest(int version, String context, String operation, String parent, String observable,
                  String geometry, String slice, int partitions, String index) {}

  final RevisionObjects objects;
  final String context;
  SharedRevisionStore(RevisionObjects objects, String context) {
    this.objects = objects;
    this.context = context;
  }

  private static byte[] json(Object value) {
    return Utils.Json.asString(value).getBytes(StandardCharsets.UTF_8);
  }
  private <T> T read(String key, Class<T> type) throws IOException {
    return Utils.Json.parseObject(new String(objects.get(key), StandardCharsets.UTF_8), type);
  }

  private static Part describe(Storage.Shard shard, String payload) {
    return new Part(shard.getUrn(), shard.getShardIndex(), shard.getGeometry().encode(),
        shard.getShardingStrategy().getCurve().name(), shard.getNativeType().name(),
        shard.getGeometry().size(), shard.getTimestamp(), payload);
  }

  RevisionIndex.Cursor inputChunks(String revision, Storage.Shard shard) throws IOException {
    var root = readRoot(revision);
    if (root.partitions() != shard.getShardCount()) throw new IOException("Wrong revision partition count");
    var parts = new RevisionIndex.Cursor(objects, root.index(), root.partitions());
    var part = read(parts.at(shard.getShardIndex()), Part.class);
    if (!part.equals(describe(shard, part.payload()))) throw new IOException("Revision descriptor mismatch " + revision);
    return new RevisionIndex.Cursor(objects, part.payload(), chunkCount(Math.multiplyExact(part.count(), shard.getNativeType().size())));
  }

  String finishPartition(Storage.Shard shard, String payload) throws IOException {
    return objects.put(json(describe(shard, payload)));
  }

  String stage(Storage.Shard shard, File nativeFile) throws IOException {
    if (shard.getNativeType() == Storage.Type.KEYED)
      throw new IOException("Shared format v1 requires a numeric or boolean shard");
    var chunks = new RevisionIndex(objects);
    try (var input = new DataInputStream(new BufferedInputStream(new FileInputStream(nativeFile)))) {
      if (input.readInt() != StorageManagerImpl.STORAGE_MAGIC) throw new IOException("Invalid staged shard");
      StorageManagerImpl.validateHeader(input, shard.getNativeType(), shard.getGeometry().size(),
          nativeFile.length(), nativeFile);
      long remaining = nativeFile.length() - StorageManagerImpl.STORAGE_HEADER_SIZE;
      while (remaining > 0) {
        int size = (int) Math.min(LocalPages.PAGE_BYTES, remaining);
        byte[] chunk = new byte[size];
        input.readFully(chunk);
        chunks.add(objects.put(chunk));
        remaining -= size;
      }
    }
    return finishPartition(shard,chunks.finish());
  }

  String seal(Observation observation, String slice, String operation, String parent,
              List<Storage.Shard> shards, List<String> receipts) throws IOException {
    if (receipts.isEmpty() || receipts.size() != shards.size()) throw new IOException("Incomplete slice");
    var parts = new RevisionIndex(objects);
    for (int i = 0; i < shards.size(); i++) {
      var shard = shards.get(i);
      var part = read(receipts.get(i), Part.class);
      if (shard.getShardCount() != shards.size() || shard.getShardIndex() != i
          || !part.equals(describe(shard, part.payload()))) throw new IOException("Mismatched shard receipt " + i);
      parts.add(receipts.get(i));
    }
    var manifest = new Manifest(1, context, operation, parent, observation.getObservable().getUrn(),
        observation.getGeometry().encode(), slice, shards.size(), parts.finish());
    return objects.put(json(manifest));
  }

  LocalPages.Source source(String revision, Storage.Shard shard) {
    return new LocalPages.Source() {
      private RevisionIndex.Cursor chunks;
      @Override public void read(long page, byte[] target, int size) throws IOException {
        try { readVerified(page, target, size); }
        catch (IOException | RuntimeException failure) {
          throw new IOException("Reading revision " + revision + ", shard " + shard.getUrn() + ", page " + page, failure);
        }
      }

      private void readVerified(long page, byte[] target, int size) throws IOException {
        if (chunks == null) chunks = inputChunks(revision, shard);
        byte[] data = objects.get(chunks.at(page));
        if (data.length != size) throw new IOException("Invalid revision chunk length in " + revision);
        System.arraycopy(data, 0, target, 0, size);
      }
    };
  }

  private Manifest readRoot(String key) throws IOException {
    var root = read(key, Manifest.class);
    if (root.version() != 1 || !context.equals(root.context()) || root.partitions() <= 0)
      throw new IOException("Invalid or foreign revision " + key);
    return root;
  }

  private static long chunkCount(long bytes) { return bytes == 0 ? 0 : 1 + (bytes - 1) / LocalPages.PAGE_BYTES; }

  /** Copy exactly the objects reachable from a graph snapshot, checking each digest on both sides. */
  void copyRevision(String revision, RevisionObjects destination) throws IOException {
    var root = readRoot(revision);
    // Mirror verified reads as the bounded cursors traverse the trees. Publish the root last.
    var mirror = new RevisionObjects() {
      @Override InputStream read(String key) throws IOException {
        byte[] bytes = objects.get(key);
        destination.put(bytes);
        return new ByteArrayInputStream(bytes);
      }
      @Override boolean create(String key, byte[] bytes) { throw new UnsupportedOperationException(); }
    };
    var parts = new RevisionIndex.Cursor(mirror, root.index(), root.partitions());
    for (int i = 0; i < root.partitions(); i++) {
      String receipt = parts.at(i);
      var part = read(receipt, Part.class);
      long count = chunkCount(Math.multiplyExact(part.count(), Storage.Type.valueOf(part.type()).size()));
      var chunks = new RevisionIndex.Cursor(mirror, part.payload(), count);
      for (long j = 0; j < count; j++) destination.put(objects.get(chunks.at(j)));
      destination.put(objects.get(receipt));
    }
    destination.put(objects.get(revision));
  }

  @Override public void close() { objects.close(); }
}
