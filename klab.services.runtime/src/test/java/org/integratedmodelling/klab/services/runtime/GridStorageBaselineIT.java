package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.data.*;
import org.integratedmodelling.klab.api.data.mediation.impl.UnitImpl;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.common.data.impl.ShardImpl;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.storage.GridBenchmarkStorage;
import org.integratedmodelling.klab.runtime.storage.StorageReads;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.utilities.Utils;
import org.junit.jupiter.api.Test;

/** Opt-in observation-storage workload. Uses the installed Runtime code with an isolated descriptor catalog. */
class GridStorageBaselineIT {
  private static final Scheduler.Event INIT = Scheduler.Event.initialization();
  private static final Data.FillCurve CURVE = Data.FillCurve.D2_YX;
  private static final int SPLITS = 4;
  private static final int WINDOW = 32;
  private static final int[] SIZES = {64, 512, 2048};

  private ServiceContextScope scope;

  @Test
  void baseline() throws Exception {
    ServiceConfiguration.injectInstantiators();
    var reopen = System.getProperty("klab.grid.reopen");
    if (reopen != null) {
      Path directory = Path.of(reopen);
      newScope(directory);
      int side = Integer.parseInt(Files.readString(directory.resolve("side")).trim());
      var output = quality(3, side);
      bindCatalog(output, readCatalog(directory, output));
      readOutput(directory, side, "restart", output);
      return;
    }

    Path root = Files.createTempDirectory(Path.of("target"), "grid-baseline-").toAbsolutePath();
    System.out.println("GRID directory=" + root);
    int[] sizes = System.getProperty("klab.grid.side") == null ? SIZES : new int[]{Integer.getInteger("klab.grid.side")};
    for (int side : sizes) {
      for (int round = 0; round <= 4; round++) {
        Path directory = Files.createDirectory(root.resolve(side + "-" + round));
        trial(directory, side, round);
      }
    }
  }

  private void newScope(Path directory) {
    // Separate trials and benchmark runs even when they share a long-lived S3 prefix.
    String contextId = directory.getParent().getFileName() + "-" + directory.getFileName();
    scope = mock(ServiceContextScope.class, RETURNS_DEEP_STUBS);
    when(scope.getId()).thenReturn(contextId);
    when(scope.getConfiguration()).thenReturn(DigitalTwin.Configuration.builder()
        .id(contextId).persistence(Persistence.EXPLICIT_ACTION).build());
    doReturn(mock(org.integratedmodelling.klab.api.services.RuntimeService.class, RETURNS_DEEP_STUBS))
        .when(scope).getService(org.integratedmodelling.klab.api.services.RuntimeService.class);
  }

  private ObservationImpl quality(int id, int side) {
    var concept = new ConceptImpl();
    var name = List.of("minimum", "maximum", "mean").get(id - 1);
    concept.setUrn("grid:" + name);
    concept.setName(name);
    concept.getType().add(SemanticType.QUALITY);
    var observable = ObservableImpl.promote(concept, null);
    observable.setUnit(new UnitImpl("K"));
    var observation = new ObservationImpl();
    observation.setId(id);
    observation.setUrn("grid:" + id);
    observation.setObservable(observable);
    observation.setGeometry(Geometry.create(
        ("T0(1){ttype=PHYSICAL,tstart=1000,tend=10000}S2(%1$d,%1$d){proj=EPSG:3857,"
            + "shape=EPSG:3857 POLYGON ((0 0&comma;0 %1$d&comma;%1$d %1$d&comma;%1$d 0&comma;0 0))}")
            .formatted(side)));
    var cd = new ObservationImpl.ContextualizationDataImpl();
    cd.setNativeShardingStrategy(new Data.ShardingStrategy(CURVE, SPLITS, 0, 0, Storage.Type.FLOAT));
    observation.setContextualizationData(cd);
    when(scope.getObservation((long) id)).thenReturn(observation);
    return observation;
  }

  private void bindCatalog(Observation source, List<Storage.Shard> descriptors) {
    when(scope.getDigitalTwin().getKnowledgeGraph().query(Storage.Shard.class, scope)
        .source(source).along(GraphModel.Relationship.HAS_DATA).run(scope)).thenReturn(descriptors);
  }

  private GridBenchmarkStorage open(Path directory, String scratch) {
    var manager = new GridBenchmarkStorage(scope, directory, scratch);
    when(scope.getDigitalTwin().getStorageManager()).thenReturn(manager);
    return manager;
  }

  private static float minimum(int x, int y) {
    return 260 + (x % 64) * 0.125f + (y % 32) * 0.25f;
  }

  private static float maximum(int x, int y) {
    if ((x + 3 * y) % 257 == 0) return Float.NaN;
    return minimum(x, y) + 8 + (y % 8) * 0.5f;
  }

  private static float mean(int x, int y) {
    return (minimum(x, y) + maximum(x, y)) * 0.5f;
  }

  // This fixture persists descriptors independently of Neo4j. Neo4j publication has separate tests.
  private static void seal(GridBenchmarkStorage manager, Storage store) {
    if (!manager.sharedWritesEnabled()) return;
    manager.flushPendingPersistence();
    var callbacks = new ArrayList<Runnable>();
    var tx = mock(DigitalTwin.Transaction.class);
    doAnswer(call -> { callbacks.add(call.getArgument(0)); return null; }).when(tx).afterCommit(any());
    ((org.integratedmodelling.klab.runtime.storage.StorageImpl) store).sealInitialization(INIT, tx);
    callbacks.forEach(Runnable::run);
  }

  private static List<Storage.Shard> seed(GridBenchmarkStorage manager, Observation source, boolean high) {
    var store = manager.createStorage(source);
    for (var scan : store.scan(INIT, store.getNativeShardingStrategy(), Storage.FloatScanner.class, false)) {
      var space = scan.shard().getGeometry().dimension(Geometry.Dimension.Type.SPACE);
      String[] bounds = space.getParameters().get("bbox").toString()
          .replace("[", "").replace("]", "").trim().split("[\\s,]+");
      int west = (int) Double.parseDouble(bounds[0]);
      int south = (int) Double.parseDouble(bounds[2]);
      int width = Math.toIntExact(space.getShape().getFirst());
      for (int i = 0; i < scan.size(); i++) {
        int x = west + i % width;
        int y = south + i / width;
        scan.add(high ? maximum(x, y) : minimum(x, y));
      }
      store.finalizeRun(scan);
    }
    seal(manager, store);
    return List.copyOf(store.getNativeShards(INIT));
  }

  private void trial(Path directory, int side, int round) throws Exception {
    newScope(directory);
    var low = quality(1, side);
    var high = quality(2, side);
    var output = quality(3, side);
    for (var observation : List.of(low, high, output)) bindCatalog(observation, List.of());
    List<Storage.Shard> lows;
    List<Storage.Shard> highs;
    try (var manager = open(directory, "seed")) {
      lows = seed(manager, low, false);
      highs = seed(manager, high, true);
      manager.flushPendingPersistence();
      assertEquals(lows.size() + highs.size(), manager.writes.sum());
    }
    bindCatalog(low, lows);
    bindCatalog(high, highs);
    var metadata = Metadata.create();
    when(scope.getCurrentTransaction().getActivity().getMetadata()).thenReturn(metadata);
    try (var manager = open(directory, "compute"); var admission = new ShardExecution(() -> 2)) {
      var store = manager.createStorage(output);
      var executor = new AbstractExecutor(null, output, scope, Map.of("low", low, "high", high), admission) {
        @Override public boolean validate() { return true; }

        @Override protected boolean run(Scheduler.Event event, Map<String, Storage.Scanner> scanners,
            ContextScope context, org.integratedmodelling.klab.api.services.RuntimeService.ContextualizationScope result) {
          var a = (Storage.FloatScanner) scanners.get("low");
          var b = (Storage.FloatScanner) scanners.get("high");
          var out = (Storage.FloatScanner) scanners.get("self");
          while (out.hasNext()) out.add((a.get() + b.get()) * 0.5f);
          return true;
        }
      };
      long start = System.nanoTime();
      boolean ok = executor.execute(INIT, scope, null);
      long executed = System.nanoTime();
      manager.flushPendingPersistence();
      seal(manager, store);
      long persisted = System.nanoTime();
      assertTrue(ok, () -> String.valueOf(executor.getCause()));
      var shards = store.getNativeShards(INIT);
      if (!manager.sharedWritesEnabled()) assertEquals(lows.size() + highs.size(), manager.readCount());
      assertEquals(shards.size(), manager.writes.sum());
      long layerBytes = 4L * side * side + 24L * shards.size();
      if (!manager.sharedWritesEnabled()) assertEquals(layerBytes * 2, manager.bytesRead());
      assertEquals(layerBytes, manager.writtenBytes.sum());
      assertTrue(manager.peakPageBytes() <= 16_384L * Integer.getInteger("klab.storage.pageSlots", 256));
      var evidence = metadata.entrySet().stream().filter(e -> e.getKey().startsWith("im:shard-execution:"))
          .map(e -> Utils.Json.parseObject(e.getValue().toString(), ShardExecution.Evidence.class))
          .findFirst().orElseThrow();
      assertEquals(shards.size(), evidence.succeeded());
      long scratchBytes = 0;
      try (var files = Files.list(directory.resolve("compute"))) {
        for (var file : files.filter(p -> p.toString().endsWith(".bin")).toList()) {
          scratchBytes += Files.size(file);
        }
      }
      System.out.printf(Locale.ROOT,
          "GRID exec %d %d tasks=%d opens=%d readB=%d writeB=%d scratchB=%d pagePeakB=%d execMs=%.3f flushMs=%.3f wallMs=%.3f writerMs=%.3f queueMs=%.3f taskMs=%.3f%n",
          side, round, shards.size(), manager.readCount(), manager.bytesRead(), manager.writtenBytes.sum(), scratchBytes, manager.peakPageBytes(),
          ms(executed - start), ms(persisted - executed), ms(persisted - start), ms(manager.writeNanos.sum()),
          ms(evidence.queueNanos()), ms(evidence.executionNanos()));
      // Persist the descriptor subset needed for an independent test JVM to reopen this FLOAT layer.
      var lines = new ArrayList<String>();
      for (var shard : shards) {
        var root = ((ShardImpl) shard).getStorageRevision();
        lines.add(shard.getShardIndex() + "\t" + shard.getUrn() + "\t" + shard.getGeometry().encode()
            + (root == null ? "" : "\t" + root));
      }
      Files.write(directory.resolve("output.tsv"), lines, StandardCharsets.UTF_8);
      Files.writeString(directory.resolve("side"), Integer.toString(side));
    }
    bindCatalog(output, readCatalog(directory, output));
    readOutput(directory, side, Integer.toString(round), output);
  }

  private static List<Storage.Shard> readCatalog(Path directory, Observation output) throws Exception {
    var lines = Files.readAllLines(directory.resolve("output.tsv"));
    var shards = new ArrayList<Storage.Shard>();
    for (var line : lines) {
      var fields = line.split("\t", 4);
      var shard = new ShardImpl(Geometry.create(fields[2]), output, output.getContextualizationData()
          .getNativeShardingStrategy(), Integer.parseInt(fields[0]), lines.size(), 0,
          Persistence.EXPLICIT_ACTION, Storage.Type.FLOAT);
      shard.setUrn(fields[1]);
      if (fields.length == 4) shard.setStorageRevision(fields[3]);
      shards.add(shard);
    }
    return shards;
  }

  private void readOutput(Path directory, int side, String round, Observation output) throws Exception {
    var point = new StorageScan.Point(output.getId(), StorageScan.Slice.of(INIT), CURVE, null, null,
        (long) (side / 2) * side + side / 2);
    for (String operation : List.of("point", "window", "scan")) {
      try (var manager = open(directory, operation + "-" + round)) {
        for (int pass = 0; pass < 2; pass++) {
          long reads = manager.readCount();
          long bytes = manager.bytesRead();
          long start = System.nanoTime();
          double sum;
          if (operation.equals("point")) {
            sum = Float.parseFloat(StorageReads.text(point, scope));
          } else {
            int width = operation.equals("window") ? WINDOW : side;
            sum = sumWindow(output, side, width);
          }
          long elapsed = System.nanoTime() - start;
          double expected = operation.equals("point") ? mean(side / 2, side / 2)
              : referenceSum(side, operation.equals("window") ? WINDOW : side);
          assertEquals(expected, sum);
          long loaded = manager.bytesRead() - bytes;
          if (!operation.equals("scan")) assertTrue(loaded <= 1024 * 1024, "selective read budget");
          if (operation.equals("point") && pass == 0 && manager.sharedReads() == 0)
            assertEquals(1, manager.readCount() - reads);
          if (operation.equals("point") && pass == 1) assertEquals(0, manager.readCount() - reads);
          System.out.printf(Locale.ROOT, "GRID read %d %s %s %d ms=%.3f opens=%d bytes=%d sum=%.3f%n",
              side, round, operation, pass, ms(elapsed), manager.readCount() - reads, loaded, sum);
        }
        if (operation.equals("scan")) verifyGrid(output, side, round);
      }
    }
  }

  private double sumWindow(Observation output, int side, int width) {
    int origin = (side - width) / 2;
    double sum = 0;
    try (var session = StorageReads.open(output, scope, INIT, CURVE, Storage.FloatScanner.class)) {
      var scanner = session.scanners().getFirst();
      for (int y = origin; y < origin + width; y++) {
        if (width < side) scanner.seek((long) y * side + origin);
        for (int x = 0; x < width; x++) {
          float value = scanner.get();
          if (!Float.isNaN(value)) sum += value;
        }
      }
    }
    return sum;
  }

  private static double referenceSum(int side, int width) {
    int origin = (side - width) / 2;
    double sum = 0;
    for (int y = origin; y < origin + width; y++) {
      for (int x = origin; x < origin + width; x++) {
        float value = mean(x, y);
        if (!Float.isNaN(value)) sum += value;
      }
    }
    return sum;
  }

  private void verifyGrid(Observation output, int side, String round) throws Exception {
    var digest = MessageDigest.getInstance("SHA-256");
    int missing = 0;
    try (var session = StorageReads.open(output, scope, INIT, CURVE, Storage.FloatScanner.class)) {
      var scanner = session.scanners().getFirst();
      for (int y = 0; y < side; y++) {
        for (int x = 0; x < side; x++) {
          int bits = Float.floatToIntBits(scanner.get());
          assertEquals(Float.floatToIntBits(mean(x, y)), bits);
          if (bits == Float.floatToIntBits(Float.NaN)) missing++;
          for (int shift = 24; shift >= 0; shift -= 8) digest.update((byte) (bits >>> shift));
        }
      }
      assertFalse(scanner.hasNext());
    }
    System.out.printf("GRID oracle %d %s missing=%d sha256=%s%n",
        side, round, missing, HexFormat.of().formatHex(digest.digest()));
  }

  private static double ms(long nanos) { return nanos / 1_000_000.0; }
}
