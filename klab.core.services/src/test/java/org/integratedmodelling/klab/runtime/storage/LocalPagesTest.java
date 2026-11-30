package org.integratedmodelling.klab.runtime.storage;

import static org.junit.jupiter.api.Assertions.*;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.concurrent.*;
import org.integratedmodelling.klab.api.data.Storage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalPagesTest {
  @TempDir Path directory;

  @Test void dirtyEvictionAndReorderedReadsPreserveWideIntegersAndSparseZeros() throws Exception {
    try (var pages = new LocalPages(1)) {
      int stride = LocalPages.PAGE_BYTES / Long.BYTES;
      var path = directory.resolve("scratch");
      var buffer = pages.new Buffer(path.toFile(), Storage.Type.LONG, 3L * stride, false);
      assertFalse(Files.exists(path));
      long[] values = {Long.MIN_VALUE + 1, 9007199254740993L, Long.MAX_VALUE};
      for (int n : new int[] {2, 0, 1}) buffer.set((long) n * stride, values[n]);
      for (int n : new int[] {0, 2, 1}) {
        assertEquals(values[n], buffer.longValue((long) n * stride));
        assertEquals(0, buffer.longValue((long) n * stride + 1));
      }
      pages.flushScratch(buffer);
      try (var input = new RandomAccessFile(path.toFile(), "r")) {
        for (int n = 0; n < 3; n++) {
          input.seek((long) n * LocalPages.PAGE_BYTES);
          assertEquals(values[n], input.readLong());
        }
      }
      assertEquals(LocalPages.PAGE_BYTES, pages.peakBytes());
      buffer.close();
      assertFalse(Files.exists(path));
      assertThrows(IllegalStateException.class, () -> buffer.longValue(0L));
    }
  }

  @Test void morePartitionsThanHandlesShareTheSameTwoPages() throws Exception {
    try (var pages = new LocalPages(2)) {
      var buffers = new java.util.ArrayList<LocalPages.Buffer>();
      for (int i = 0; i < 64; i++)
        buffers.add(pages.new Buffer(directory.resolve("part-" + i).toFile(), Storage.Type.INTEGER, 1, false));
      assertEquals(0, pages.peakBytes());
      for (int i = 0; i < buffers.size(); i++) buffers.get(i).set(0L, 1000 + i);
      for (int i = buffers.size() - 1; i >= 0; i--) {
        assertEquals(1000 + i, buffers.get(i).intValue(0L));
        buffers.get(i).close();
      }
      assertEquals(2L * LocalPages.PAGE_BYTES, pages.peakBytes());
    }
  }

  @Test void failedReadsCanBeRetriedWithOneSlot() throws Exception {
    var path = directory.resolve("durable");
    try (var pages = new LocalPages(1)) {
      var buffer = pages.new Buffer(path.toFile(), Storage.Type.INTEGER, 8, true);
      assertEquals(0, pages.durableOpens());
      assertThrows(UncheckedIOException.class, () -> buffer.intValue(0L));
      try (var output = new DataOutputStream(Files.newOutputStream(path))) {
        output.writeInt(StorageManagerImpl.STORAGE_MAGIC);
        output.write(new byte[28]); // Wrong version, same length as a legacy payload.
      }
      assertThrows(UncheckedIOException.class, () -> buffer.intValue(0L));
      Files.write(path, new byte[2]);
      assertThrows(UncheckedIOException.class, () -> buffer.intValue(0L));
      var legacy = ByteBuffer.allocate(32).order(ByteOrder.nativeOrder());
      legacy.putInt(28, 0x10203040);
      Files.write(path, legacy.array());
      assertEquals(0x10203040, buffer.intValue(7L));
      assertEquals(LocalPages.PAGE_BYTES, pages.peakBytes());
    }
  }

  @Test void aDelayedPartitionDoesNotBlockAnIndependentReader() throws Exception {
    try (var pages = new LocalPages(1); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      var first = pages.new Buffer(directory.resolve("first").toFile(), Storage.Type.LONG, 1, false);
      var second = pages.new Buffer(directory.resolve("second").toFile(), Storage.Type.LONG, 1, false);
      first.set(0L, 11L);
      second.set(0L, 29L);
      var waiting = new CountDownLatch(1);
      var release = new CompletableFuture<Void>();
      try (var delayed = new LocalIndexedReader(1, () -> {
        waiting.countDown();
        release.join();
        return first;
      }, Storage.Type.LONG, 1, null);
           var ready = new LocalIndexedReader(second, Storage.Type.LONG, 1)) {
        var task = workers.submit(() -> delayed.readLong(0));
        try {
          assertTrue(waiting.await(5, TimeUnit.SECONDS));
          assertEquals(29L, workers.submit(() -> ready.readLong(0)).get(5, TimeUnit.SECONDS));
        } finally {
          release.complete(null);
        }
        assertEquals(11L, task.get(5, TimeUnit.SECONDS));
      } finally {
        first.close();
        second.close();
      }
    }
  }

  @Test void delayedSealDoesNotExposeSubsequentWrites() throws Exception {
    try (var pages = new LocalPages(1); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      var buffer = pages.new Buffer(directory.resolve("scratch").toFile(), Storage.Type.INTEGER, 1, false);
      buffer.set(0L, 17);
      var seal = new CompletableFuture<Boolean>();
      buffer.pending = seal;
      var entered = new CountDownLatch(1);
      var next = workers.submit(() -> { entered.countDown(); buffer.set(0L, 23); });
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      try {
        assertThrows(TimeoutException.class, () -> next.get(50, TimeUnit.MILLISECONDS));
        assertEquals(17, buffer.intValue(0L));
      } finally {
        seal.complete(true);
      }
      next.get(5, TimeUnit.SECONDS);
      assertEquals(23, buffer.intValue(0L));
      buffer.close();
    }
  }

  @Test void filePositionsCrossTheSignedIntBoundary() throws Exception {
    long index = (long) Integer.MAX_VALUE + 19;
    var path = directory.resolve("sparse-legacy");
    try (var channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW,
        StandardOpenOption.WRITE, StandardOpenOption.SPARSE)) {
      channel.write(ByteBuffer.wrap(new byte[]{1}), index);
    }
    try (var pages = new LocalPages(1)) {
      var source = pages.new Buffer(path.toFile(), Storage.Type.BOOLEAN, index + 1, true);
      try (var reader = new LocalIndexedReader(source, Storage.Type.BOOLEAN, 64)) {
        assertTrue(reader.readBoolean(index));
        assertFalse(reader.readBoolean(index - 1));
        assertThrows(IndexOutOfBoundsException.class, () -> reader.readBoolean(index + 1));
        assertTrue(pages.durableBytes() < LocalPages.PAGE_BYTES);
      }
    }
  }
}
