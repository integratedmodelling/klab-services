package org.integratedmodelling.klab.runtime.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.table.ObservationTableProcessor;
import org.junit.jupiter.api.Test;

/** Direct scalar reference for the numeric table workload. Run explicitly with -Dtest. */
class ObservationTableBenchmarkIT {
  private static final int SIDE = 256;
  private static final int STRIDE = 800;
  private static final int BANDS = 32;

  record Reference(long[] counts, long values, long comparisons) {}

  static Reference reference(Storage storage) {
    var request = StorageScan.Request.nativeRead(
        Scheduler.Event.initialization(), storage.getNativeShardingStrategy(), Storage.DoubleScanner.class);
    long[] counts = new long[BANDS];
    long values = 0;
    long comparisons = 0;
    try (var session = storage.open(storage.plan(request))) {
      for (var scanner : session.scanners()) {
        while (scanner.hasNext()) {
          double value = scanner.get();
          int band = 0;
          while (band < BANDS - 1) {
            comparisons++;
            if (value < (band + 1) * STRIDE) break;
            band++;
          }
          counts[band]++;
          values++;
        }
      }
    }
    return new Reference(counts, values, comparisons);
  }

  @Test void compareScalarAndCompiledSnapshotOnIdenticalFreshStorage() throws Exception {
    ServiceConfiguration.injectInstantiators();
    String cuts = IntStream.range(1, BANDS).mapToObj(i -> Integer.toString(i * STRIDE))
        .collect(Collectors.joining(","));
    var definition = ObservationTableExecutionTest.definition("""
        namespace reports.benchmark;
        define table histogram as {
          version: 1 inputs: { height: {{ geography:Elevation in m }} }
          dimensions: { band: { bins: "height", cuts: (%s) } }
          measures: { n: { op: "count", source: "height" } }
          columns: ("band") cells: ({id: "n", value: "n"})
        };
        """.formatted(cuts));
    for (int trial = 0; trial < 6; trial++) {
      long[] expected = null, actual = null;
      for (int turn = 0; turn < 2; turn++) {
        try (var f = new ConformantScanTest.Fixture(1, Storage.Type.DOUBLE, Data.FillCurve.D2_XY,
            ConformantScanTest.grid(SIDE, SIDE, 0, 4, 0, 4))) {
          var source = ObservationTableExecutionTest.bind(f, definition, f.storage);
          if ((trial + turn) % 2 == 0) {
            long start = System.nanoTime();
            var result = reference(f.storage);
            long elapsed = System.nanoTime() - start;
            assertEquals((long) SIDE * SIDE, result.values);
            assertEquals(1_085_656, result.comparisons);
            expected = result.counts;
            System.out.printf("table reference trial=%d values=%d comparisons=%d ms=%.3f%n",
                trial, result.values, result.comparisons, elapsed / 1e6);
          } else {
            var processor = ObservationTableProcessor.prepare(definition.getUrn(), f.scope);
            long start = System.nanoTime();
            var result = processor.compute(source, f.scope, () -> false);
            long elapsed = System.nanoTime() - start;
            actual = result.root().cells().stream().mapToLong(c -> c.scalar().integerValue()).toArray();
            assertEquals((long) SIDE * SIDE, result.validLocations());
            System.out.printf("table processor trial=%d values=%d classifications=%d countsHash=%d ms=%.3f%n",
                trial, result.locations(), result.validLocations(), Arrays.hashCode(actual), elapsed / 1e6);
          }
        }
      }
      org.junit.jupiter.api.Assertions.assertArrayEquals(expected, actual);
      assertEquals(2012403753, Arrays.hashCode(actual));
    }
  }
}
