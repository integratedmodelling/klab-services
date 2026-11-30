package org.integratedmodelling.klab.runtime.storage;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import org.integratedmodelling.klab.api.data.Storage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Opt-in disk scan. Use -Xmx128m and set klab.storage.scanMiB to scale past host RAM. */
class LocalPagedScanIT {
  @TempDir Path directory;

  @Test void scanLargerThanHeap() throws Exception {
    long bytesToScan = Math.multiplyExact(Long.getLong("klab.storage.scanMiB", 256L), 1024L * 1024);
    long blocks = bytesToScan / LocalPages.PAGE_BYTES;
    int valuesPerBlock = LocalPages.PAGE_BYTES / Long.BYTES;
    long count = Math.multiplyExact(blocks, valuesPerBlock);
    assertTrue(count * Long.BYTES > Runtime.getRuntime().maxMemory(), "Run with -Xmx128m");
    var file = directory.resolve("grid.dat");
    try (var out = new java.io.DataOutputStream(new java.io.BufferedOutputStream(
        Files.newOutputStream(file), 1024 * 1024))) {
      out.writeInt(StorageManagerImpl.STORAGE_MAGIC);
      out.writeInt(1);
      out.writeInt(Storage.Type.LONG.ordinal());
      out.writeInt(Long.BYTES);
      out.writeLong(count);
      var bytes = ByteBuffer.allocate(LocalPages.PAGE_BYTES);
      for (long n = 0; n < blocks; n++) {
        bytes.clear();
        for (int j = 0; j < valuesPerBlock; j++) bytes.putLong(n * valuesPerBlock + j - count / 2);
        out.write(bytes.array());
      }
    }
    try (var pages = new LocalPages(4)) {
      var source = pages.new Buffer(file.toFile(), Storage.Type.LONG, count, true);
      try (var reader = new LocalIndexedReader(source, Storage.Type.LONG, valuesPerBlock)) {
        long sum = 0;
        long start = System.nanoTime();
        var values = new long[valuesPerBlock];
        for (long i = 0; i < count; i += values.length) {
          reader.readLongs(i, values, 0, values.length);
          for (long value : values) sum += value;
        }
        assertEquals(-count / 2, sum);
        assertEquals(Files.size(file), pages.durableBytes());
        assertEquals(4L * LocalPages.PAGE_BYTES, pages.peakBytes());
        long hostRam = java.lang.management.ManagementFactory.getPlatformMXBean(
            com.sun.management.OperatingSystemMXBean.class).getTotalMemorySize();
        System.out.printf("LARGE scan values=%d bytes=%d hostRam=%d heapLimit=%d peakPageB=%d sum=%d ms=%.3f%n",
            count, pages.durableBytes(), hostRam, Runtime.getRuntime().maxMemory(), pages.peakBytes(), sum,
            (System.nanoTime() - start) / 1e6);
      }
    }
  }
}
