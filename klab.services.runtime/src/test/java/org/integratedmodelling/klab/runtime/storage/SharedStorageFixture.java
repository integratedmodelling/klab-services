package org.integratedmodelling.klab.runtime.storage;

import static org.mockito.Mockito.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.List;
import org.integratedmodelling.klab.api.data.*;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.common.data.impl.ShardImpl;

/** Shared numeric payload for the provider and graph crash/restart tests. */
public class SharedStorageFixture implements AutoCloseable {
  final SharedRevisionStore store;
  final Observation observation = mock(Observation.class, RETURNS_DEEP_STUBS);
  public final ShardImpl shard;
  final Path directory;
  final int cells;
  public SharedStorageFixture(Path directory, String context) {
    this(directory,context,"test:temperature",8193);
  }
  public SharedStorageFixture(Path directory,String context,String observable,int cells) {
    this(directory,context,observable,cells,"S1("+cells+")");
  }
  public SharedStorageFixture(Path directory,String context,String observable,int cells,String support) {
    this.directory = directory;
    this.cells = cells;
    var geometry = mock(Geometry.class);
    when(geometry.size()).thenReturn((long)cells);
    when(geometry.encode()).thenReturn(support);
    when(observation.getGeometry()).thenReturn(geometry);
    when(observation.getObservable().getUrn()).thenReturn(observable);
    shard = new ShardImpl(geometry, observation, new Data.ShardingStrategy(Data.FillCurve.D1_LINEAR,1,0,0,Storage.Type.FLOAT),
        0,1,0,Persistence.EXPLICIT_ACTION,Storage.Type.FLOAT);
    shard.setUrn("tile");
    store = new SharedRevisionStore(RevisionObjects.open(directory.resolve("objects").toUri(), context), context);
  }

  public String stage(int seed) throws IOException {
    return stage(i -> seed+i);
  }
  public String stage(float[] values) throws IOException {
    if (values.length != cells) throw new IllegalArgumentException("Expected one value for every cell");
    return stage(i -> values[i]);
  }
  private String stage(java.util.function.IntToDoubleFunction value) throws IOException {
    Path file = directory.resolve("payload.dat");
    try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(file)))) {
      out.writeInt(StorageManagerImpl.STORAGE_MAGIC);
      out.writeInt(1);
      out.writeInt(Storage.Type.FLOAT.ordinal());
      out.writeInt(4);
      out.writeLong(cells);
      for (int i = 0; i < cells; i++) out.writeFloat((float)value.applyAsDouble(i));
    }
    return store.stage(shard, file.toFile());
  }

  public String seal(String receipt, String operation, String parent) throws IOException {
    String root = store.seal(observation,"init",operation,parent,List.of(shard),List.of(receipt));
    shard.preparePublication(new ShardImpl.Publication(store.context,parent,operation,System.currentTimeMillis()+60_000));
    shard.acceptReceipt(receipt);
    shard.setStorageRevision(root);
    return root;
  }

  public float last(String root) throws IOException {
    var bytes = new byte[4];
    store.source(root, shard).read(2,bytes,4);
    return ByteBuffer.wrap(bytes).getFloat();
  }
  public void close() { store.close(); }
}
