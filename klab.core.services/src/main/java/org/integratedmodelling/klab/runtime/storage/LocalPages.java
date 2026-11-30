package org.integratedmodelling.klab.runtime.storage;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import org.integratedmodelling.klab.api.data.Storage;
import org.ojalgo.structure.Access1D;
import org.ojalgo.structure.Mutate1D;

/** Twin-local page pool shared by all durable readers and mutable scratch shards. */
final class LocalPages implements AutoCloseable {
  static final int PAGE_BYTES = 16 * 1024;
  private static final int MAX_FILES = 32;
  private final int capacity;
  private final Map<Buffer, RandomAccessFile> files = new LinkedHashMap<>(16, .75f, true);
  private final LinkedHashSet<Page> pages = new LinkedHashSet<>();
  private final ArrayDeque<Page> free = new ArrayDeque<>();
  private long durableOpens, durableBytes, peakBytes;
  private boolean closed;

  LocalPages(int slots) {
    if (slots < 1) throw new IllegalArgumentException("Page budget must be positive");
    capacity = slots;
  }

  synchronized long peakBytes() { return peakBytes; }
  synchronized long durableBytes() { return durableBytes; }
  synchronized long durableOpens() { return durableOpens; }

  @FunctionalInterface
  interface Source {
    void read(long page, byte[] target, int size) throws IOException;
  }

  private static final class Page {
    final ByteBuffer bytes = ByteBuffer.allocate(PAGE_BYTES);
    Buffer owner;
    long number;
    boolean dirty;
  }

  /** Contains only descriptor metadata until touched. Positions and file offsets stay 64-bit. */
  final class Buffer implements Access1D<Double>, Mutate1D {
    final File path;
    final long count;
    final long length;
    final Storage.Type type;
    final boolean durable;
    final Source source;
    final Map<Long, Page> resident = new HashMap<>();
    volatile Page last;
    volatile java.util.concurrent.Future<Boolean> pending;
    boolean released;
    int header;
    ByteOrder order = ByteOrder.BIG_ENDIAN;

    Buffer(File path, Storage.Type type, long count, boolean durable) {
      this(path, type, count, durable, null);
    }

    Buffer(File path, Storage.Type type, long count, boolean durable, Source source) {
      this.source = source;
      this.path = path;
      this.type = type;
      if (count < 0) throw new IllegalArgumentException("Negative shard size");
      this.count = count;
      this.length = Math.multiplyExact(count, type.size());
      this.durable = durable;
    }

    @Override public long count() { return count; }

    // A hit needs only the slot lock. Misses take the pool lock before the slot lock.
    private long access(long index, boolean write, long bits) {
      Objects.checkIndex(index, count);
      if (write && durable) throw new IllegalStateException("Immutable durable shard");
      if (write && pending != null) {
        try {
          if (!pending.get()) throw new IllegalStateException("Previous shard persistence failed");
          pending = null;
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("Waiting for shard persistence", e);
        } catch (java.util.concurrent.ExecutionException e) {
          throw new IllegalStateException("Previous shard persistence failed", e.getCause());
        }
      }
      long offset = index * type.size();
      long number = offset / PAGE_BYTES;
      int position = (int) (offset % PAGE_BYTES);
      Page page = last;
      for (;;) {
        if (page != null) {
          synchronized (page) {
            if (page.owner == this && page.number == number) {
              if (write) {
                switch (type) {
                  case BOOLEAN -> page.bytes.put(position, (byte) bits);
                  case INTEGER, FLOAT, KEYED -> page.bytes.putInt(position, (int) bits);
                  case LONG, DOUBLE -> page.bytes.putLong(position, bits);
                }
                page.dirty = true;
                return bits;
              }
              return switch (type) {
                case BOOLEAN -> page.bytes.get(position);
                case INTEGER, FLOAT, KEYED -> page.bytes.getInt(position);
                case LONG, DOUBLE -> page.bytes.getLong(position);
              };
            }
          }
        }
        page = acquire(this, number);
        last = page;
      }
    }

    @Override public double doubleValue(long index) {
      long bits = access(index, false, 0);
      return switch (type) {
        case DOUBLE -> Double.longBitsToDouble(bits);
        case FLOAT -> Float.intBitsToFloat((int) bits);
        default -> bits;
      };
    }

    @Override public double doubleValue(int index) { return doubleValue((long) index); }
    @Override public float floatValue(long index) {
      return type == Storage.Type.FLOAT
          ? Float.intBitsToFloat((int) access(index, false, 0)) : (float) doubleValue(index);
    }
    @Override public long longValue(long index) {
      return type == Storage.Type.DOUBLE || type == Storage.Type.FLOAT
          ? (long) doubleValue(index) : access(index, false, 0);
    }
    @Override public int intValue(long index) { return (int) longValue(index); }
    @Override public byte byteValue(long index) { return (byte) longValue(index); }
    @Override public Double get(long index) { return doubleValue(index); }

    @Override public void set(long index, double value) {
      long bits = switch (type) {
        case DOUBLE -> Double.doubleToLongBits(value);
        case FLOAT -> Float.floatToIntBits((float) value);
        default -> (long) value;
      };
      access(index, true, bits);
    }
    @Override public void set(int index, double value) { set((long) index, value); }
    @Override public void set(long index, float value) { set(index, (double) value); }
    @Override public void set(long index, long value) {
      if (type == Storage.Type.FLOAT || type == Storage.Type.DOUBLE) set(index, (double) value);
      else access(index, true, value);
    }
    @Override public void set(long index, int value) { set(index, (long) value); }
    @Override public void set(long index, byte value) { set(index, (long) value); }
    @Override public void set(long index, Comparable<?> value) {
      var number = (Number) value;
      if (type == Storage.Type.FLOAT || type == Storage.Type.DOUBLE) set(index, number.doubleValue());
      else set(index, number.longValue());
    }

    void close() {
      release(this);
      if (!durable) {
        try { java.nio.file.Files.deleteIfExists(path.toPath()); }
        catch (IOException e) { throw new UncheckedIOException(e); }
      }
    }
  }

  private RandomAccessFile file(Buffer buffer) throws IOException {
    var file = files.get(buffer);
    if (file != null) return file;
    if (files.size() == MAX_FILES) {
      var first = files.entrySet().iterator();
      first.next().getValue().close();
      first.remove();
    }
    file = new RandomAccessFile(buffer.path, buffer.durable ? "r" : "rw");
    try {
      if (buffer.durable) {
        long length = file.length();
        boolean versioned = length >= StorageManagerImpl.STORAGE_HEADER_SIZE
            && file.readInt() == StorageManagerImpl.STORAGE_MAGIC;
        buffer.header = versioned ? StorageManagerImpl.STORAGE_HEADER_SIZE : 0;
        if (versioned) {
          StorageManagerImpl.validateHeader(file, buffer.type, buffer.count, length, buffer.path);
        } else if (length != buffer.length) {
          throw new IOException("Invalid legacy shard length in " + buffer.path);
        }
        buffer.order = versioned ? ByteOrder.BIG_ENDIAN : ByteOrder.nativeOrder();
        durableOpens++;
        if (versioned) durableBytes += buffer.header;
        else if (length >= StorageManagerImpl.STORAGE_HEADER_SIZE) durableBytes += Integer.BYTES;
      }
      files.put(buffer, file);
      return file;
    } catch (Throwable failure) {
      try { file.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
      throw failure;
    }
  }

  private synchronized Page acquire(Buffer buffer, long number) {
    if (closed || buffer.released) throw new IllegalStateException("Shard buffer closed");
    var page = buffer.resident.get(number);
    if (page != null) {
      pages.remove(page);
      pages.add(page);
      return page;
    }
    if (!free.isEmpty()) {
      page = free.removeFirst();
    } else if (pages.size() == capacity) {
      page = pages.getFirst();
    } else {
      page = new Page();
      peakBytes = Math.max(peakBytes, (pages.size() + 1L) * PAGE_BYTES);
    }
    synchronized (page) {
      try {
        flush(page);
        if (page.owner != null) page.owner.resident.remove(page.number);
        page.owner = null;
        pages.remove(page);
        long start = Math.multiplyExact(number, (long) PAGE_BYTES);
        int size = (int) Math.min(PAGE_BYTES, buffer.length - start);
        if (buffer.source != null) {
          buffer.source.read(number, page.bytes.array(), size);
        } else {
          var file = file(buffer);
          long position = Math.addExact(buffer.header, start);
          file.seek(position);
          int available = buffer.durable ? size : (int) Math.clamp(file.length() - position, 0, size);
          file.readFully(page.bytes.array(), 0, available);
          if (buffer.durable) durableBytes += available;
          if (available < size) Arrays.fill(page.bytes.array(), available, size, (byte) 0);
        }
        page.bytes.order(buffer.order);
        page.number = number;
        page.owner = buffer;
        buffer.resident.put(number, page);
        pages.add(page);
        return page;
      } catch (IOException e) {
        if (page.owner == null) free.add(page);
        throw new UncheckedIOException("Reading shard page " + number + (buffer.path == null ? "" : " of " + buffer.path), e);
      } catch (RuntimeException e) {
        if (page.owner == null) free.add(page);
        throw e;
      }
    }
  }

  private void flush(Page page) throws IOException {
    if (!page.dirty) return;
    var owner = page.owner;
    var file = file(owner);
    long offset = page.number * PAGE_BYTES;
    file.seek(offset);
    file.write(page.bytes.array(), 0, (int) Math.min(PAGE_BYTES, owner.length - offset));
    page.dirty = false;
  }

  /** Seal dirty scratch pages before copying the stable big-endian payload to a pending file. */
  synchronized void flushScratch(Buffer buffer) throws IOException {
    if (closed || buffer.released) throw new IOException("Shard buffer closed");
    for (var page : buffer.resident.values()) {
      synchronized (page) { flush(page); }
    }
    file(buffer).setLength(buffer.length);
  }

  private synchronized void release(Buffer buffer) {
    buffer.released = true;
    for (var page : buffer.resident.values()) {
      synchronized (page) {
        page.owner = null;
        page.dirty = false;
        pages.remove(page);
        free.add(page);
      }
    }
    buffer.resident.clear();
    buffer.last = null;
    var file = files.remove(buffer);
    if (file != null) {
      try { file.close(); } catch (IOException e) { throw new UncheckedIOException(e); }
    }
  }

  @Override public synchronized void close() {
    closed = true;
    while (!pages.isEmpty()) release(pages.getFirst().owner);
    for (var buffer : List.copyOf(files.keySet())) release(buffer);
    free.clear();
  }
}
