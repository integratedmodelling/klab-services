package org.integratedmodelling.klab.runtime.storage;

import org.integratedmodelling.klab.api.data.Storage;
import org.ojalgo.structure.Access1D;

/**
 * Storage owns the buffer; the session owns this handle. Reader-local locking coordinates
 * cancellation without serializing independent shards.
 */
final class LocalIndexedReader implements IndexedStorageReader {
  private final Object monitor = new Object();
  private Access1D<?> buffer;
  private java.util.function.Supplier<Access1D<?>> loader;
  private final long count;
  private final Storage.Type type;
  private final int blockValues;
  private boolean closed;
  private final org.integratedmodelling.klab.api.data.mediation.classification.DataKey key;

  public org.integratedmodelling.klab.api.data.mediation.classification.DataKey key() {
    return key;
  }

  LocalIndexedReader(Access1D<?> buffer, Storage.Type type, int blockValues) {
    this(buffer, type, blockValues, null);
  }

  LocalIndexedReader(
      Access1D<?> buffer,
      Storage.Type type,
      int blockValues,
      org.integratedmodelling.klab.api.data.mediation.classification.DataKey key) {
    this(buffer.count(), null, type, blockValues, key);
    this.buffer = buffer;
  }

  LocalIndexedReader(long count, java.util.function.Supplier<Access1D<?>> loader, Storage.Type type,
      int blockValues, org.integratedmodelling.klab.api.data.mediation.classification.DataKey key) {
    this.count = count;
    this.loader = loader;
    if (type == Storage.Type.KEYED && key == null)
      throw new IllegalArgumentException("KEYED reader requires a dictionary");
    this.key = key;
    this.type = type;
    this.blockValues = blockValues;
  }

  private Access1D<?> values() {
    if (buffer == null) {
      buffer = loader.get();
      loader = null;
    }
    return buffer;
  }

  public Storage.Type type() {
    return type;
  }

  public long size() {
    synchronized (monitor) {
      checkOpen();
      return count;
    }
  }

  public int blockValues() {
    return blockValues;
  }

  private void checkOpen() {
    if (closed) throw new IllegalStateException("Source reader closed");
  }

  private void check(long index, Storage.Type expected) {
    checkOpen();
    if (type != expected)
      throw new IllegalArgumentException("Expected " + expected + ", got " + type);
    if (index < 0 || index >= count)
      throw new IndexOutOfBoundsException("Source offset: " + index);
  }

  public boolean isValid(long index) {
    synchronized (monitor) {
      check(index, type);
      if (type == Storage.Type.BOOLEAN) return values().byteValue(index) != 2;
      if (type == Storage.Type.DOUBLE) return !Double.isNaN(values().doubleValue(index));
      if (type == Storage.Type.FLOAT) return !Float.isNaN(values().floatValue(index));
      if (type == Storage.Type.KEYED) {
        int code = values().intValue(index);
        if (code < 0 || code >= key.size())
          throw new IllegalStateException("Unknown keyed code " + code);
        return code != 0;
      }
      return true;
    }
  }

  public double readDouble(long index) {
    synchronized (monitor) {
      check(index, Storage.Type.DOUBLE);
      return values().doubleValue(index);
    }
  }

  public float readFloat(long index) {
    synchronized (monitor) {
      check(index, Storage.Type.FLOAT);
      return values().floatValue(index);
    }
  }

  public int readInt(long index) {
    synchronized (monitor) {
      check(index, type == Storage.Type.KEYED ? Storage.Type.KEYED : Storage.Type.INTEGER);
      return values().intValue(index);
    }
  }

  public long readLong(long index) {
    synchronized (monitor) {
      check(index, Storage.Type.LONG);
      return values().longValue(index);
    }
  }

  public boolean readBoolean(long index) {
    synchronized (monitor) {
      check(index, Storage.Type.BOOLEAN);
      return values().byteValue(index) == 1;
    }
  }

  private void checkBlock(long start, int length, int offset, int count, Storage.Type expected) {
    checkOpen();
    if (type != expected) throw new IllegalArgumentException("Wrong primitive block type");
    if (count < 0
        || count > blockValues
        || start < 0
        || start > this.count - count
        || offset < 0
        || offset > length - count) throw new IndexOutOfBoundsException("Invalid read block");
  }

  @Override
  public void readDoubles(long start, double[] target, int offset, int count) {
    synchronized (monitor) {
      checkBlock(start, target.length, offset, count, Storage.Type.DOUBLE);
      for (int i = 0; i < count; i++) target[offset + i] = values().doubleValue(start + i);
    }
  }

  @Override
  public void readFloats(long start, float[] target, int offset, int count) {
    synchronized (monitor) {
      checkBlock(start, target.length, offset, count, Storage.Type.FLOAT);
      for (int i = 0; i < count; i++) target[offset + i] = values().floatValue(start + i);
    }
  }

  @Override
  public void readInts(long start, int[] target, int offset, int count) {
    synchronized (monitor) {
      checkBlock(start, target.length, offset, count, Storage.Type.INTEGER);
      for (int i = 0; i < count; i++) target[offset + i] = values().intValue(start + i);
    }
  }

  @Override
  public void readLongs(long start, long[] target, int offset, int count) {
    synchronized (monitor) {
      checkBlock(start, target.length, offset, count, Storage.Type.LONG);
      for (int i = 0; i < count; i++) target[offset + i] = values().longValue(start + i);
    }
  }

  @Override
  public void readBooleans(long start, boolean[] target, int offset, int count) {
    synchronized (monitor) {
      checkBlock(start, target.length, offset, count, Storage.Type.BOOLEAN);
      for (int i = 0; i < count; i++) target[offset + i] = values().byteValue(start + i) == 1;
    }
  }

  public void close() {
    synchronized (monitor) {
      closed = true;
    }
  }
}
