package org.integratedmodelling.klab.runtime.storage;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.integratedmodelling.klab.api.data.*;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.common.data.impl.ShardImpl;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;

/** Coordinator for a deliberately bounded, deterministic two-input initialization. */
final class SparkGridPilot {
  private static final String KERNEL = "klab-grid-mean-v1";
  private static final int MAX_PAGES = 1024;
  private static final Duration LIFETIME = Duration.ofMinutes(15);
  private final List<StorageScan.Partition> layout;
  private final List<List<Storage.Shard>> inputs;
  private final List<String> roots;
  private final int pages;

  private SparkGridPilot(List<StorageScan.Partition> layout, List<List<Storage.Shard>> inputs, List<String> roots, int pages) {
    this.layout = layout;
    this.inputs = inputs;
    this.roots = roots;
    this.pages = pages;
  }

  static SparkGridPilot admit(StorageImpl output, Scheduler.Event event, List<StorageScan.Partition> layout,
      List<StorageScan.Description> plans, List<Storage> stores) {
    if (event.getType() != Scheduler.Event.Type.INITIALIZATION || !output.allShards().isEmpty()
        || output.getNativeType() != Storage.Type.FLOAT || layout.isEmpty() || layout.size() > 256
        || plans.size() != 2 || stores.size() != 2) return null;
    var space = output.temporalOwner().getGeometry().dimension(org.integratedmodelling.klab.api.geometry.Geometry.Dimension.Type.SPACE);
    if (space == null || space.getDimensionality() != 2) return null;
    String targetGeometry = StorageReads.spatialSupport(output.temporalOwner()).encode();
    var outputUnit = StorageScan.semantics(output.temporalOwner().getObservable()).unit();
    long pageCount = 0;
    for (var part : layout) {
      if (part.size() <= 0) return null;
      pageCount += 1 + (part.size()-1) / (LocalPages.PAGE_BYTES / Float.BYTES);
      if (pageCount > MAX_PAGES) return null;
    }
    var inputs = new ArrayList<List<Storage.Shard>>();
    var roots = new ArrayList<String>();
    for (int i = 0; i < 2; i++) {
      var plan = plans.get(i);
      // The planner may emit INDEX_REMAP for an explicit layout with an inferred primitive type.
      // Compare the actual CRS, support, curve and every native partition before bypassing it.
      var operations = plan.operations();
      boolean rawFloat = operations.equals(List.of(StorageScan.Operation.IDENTITY))
          || operations.equals(List.of(StorageScan.Operation.INDEX_REMAP, StorageScan.Operation.IDENTITY));
      if (!rawFloat || plan.nativeLayout().curve() != plan.requestedLayout().curve()
          || plan.valueType() != Storage.Type.FLOAT || !Objects.equals(outputUnit,plan.targetSemantics().unit())
          || plan.mask() != null || plan.conversion() != null || plan.spatial() != null || !layout.equals(plan.partitions())
          || !(stores.get(i) instanceof StorageImpl source) || !(source.temporalOwner() instanceof ObservationImpl owner)
          || owner.getId() <= 0 || owner.getStorageRevision() == null) return null;
      var support = StorageReads.spatialSupport(owner);
      if (support == null || !targetGeometry.equals(support.encode()))
        return null;
      var shards = source.getNativeShards(event,false);
      if (shards.size() != layout.size() || plan.sources().size() != layout.size()) return null;
      String root = owner.getStorageRevision();
      for (int j = 0; j < shards.size(); j++) {
        if (!(shards.get(j) instanceof ShardImpl d) || d.publication() != null || !root.equals(d.getStorageRevision())
            || d.getShardIndex() != j || !d.getUrn().equals(plan.sources().get(j).urn())
            || !layout.get(j).geometry().equals(plan.sources().get(j).geometry())) return null;
      }
      inputs.add(List.copyOf(shards));
      roots.add(root);
    }
    return new SparkGridPilot(List.copyOf(layout),inputs,roots,(int) pageCount);
  }

  void execute(SparkPilotSettings config, SharedRevisionStore shared, Path workspace,
      StorageImpl output, Scheduler.Event event, ServiceContextScope scope, ShardImpl.Publication grant) throws IOException {
    var objects = (S3RevisionObjects) shared.objects;
    var job = UUID.fromString(grant.operation());
    var tx = scope.getCurrentTransaction();
    var metadata = tx.getActivity().getMetadata();
    var evidence = new LinkedHashMap<String,Object>();
    evidence.put("kernel",KERNEL);
    evidence.put("operation",job.toString());
    evidence.put("master",config.master());
    evidence.put("inputs",List.copyOf(roots));
    evidence.put("partitions",layout.size());
    evidence.put("pages",pages);
    String key = "im:spark-pilot:" + job;
    long deadline = Math.min(grant.expiresAt(),System.currentTimeMillis() + LIFETIME.toMillis());
    BooleanSupplier cancelled = () -> scope.isInterrupted() || Thread.currentThread().isInterrupted();
    var directory = Files.createTempDirectory(workspace,"spark-");
    Path plan = directory.resolve("plan"), receipts = directory.resolve("receipts");
    try {
      record(metadata,key,evidence,"preparing");
      try (var stream = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(plan)))) {
        stream.writeUTF(KERNEL);
        stream.writeUTF(job.toString());
        stream.writeLong(deadline);
        stream.writeInt(layout.size());
        for (int i = 0; i < layout.size(); i++) {
          check(cancelled,deadline);
          var low = shared.inputChunks(roots.get(0),inputs.get(0).get(i));
          var high = shared.inputChunks(roots.get(1),inputs.get(1).get(i));
          long bytes = layout.get(i).size() * Float.BYTES;
          stream.writeInt((int)((bytes + LocalPages.PAGE_BYTES-1)/LocalPages.PAGE_BYTES));
          for (int p = 0; bytes > 0; p++) {
            int length = (int)Math.min(bytes,LocalPages.PAGE_BYTES);
            var ttl = Duration.ofMillis(Math.max(1,deadline - System.currentTimeMillis()));
            stream.writeInt(length);
            for (var cursor : List.of(low,high)) {
              String hash = cursor.at(p);
              stream.writeUTF(hash);
              stream.writeUTF(objects.inputGrant(hash,ttl));
            }
            stream.writeUTF(objects.outputGrant(job,i,p,ttl));
            bytes -= length;
          }
        }
      }
      record(metadata,key,evidence,"running");
      submit(config,plan,receipts,cancelled,deadline);
      var payloads = new ArrayList<String>();
      var histograms = new ArrayList<com.dynatrace.dynahist.Histogram>();
      try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(receipts)))) {
        if (!job.toString().equals(in.readUTF())) throw new IOException("Wrong Spark operation receipt");
        evidence.put("application",in.readUTF());
        if (in.readInt() != layout.size()) throw new IOException("Incomplete Spark output");
        for (int i = 0; i < layout.size(); i++) {
          long bytes = layout.get(i).size() * Float.BYTES;
          if (in.readInt() != i || in.readInt() != (bytes + LocalPages.PAGE_BYTES-1)/LocalPages.PAGE_BYTES)
            throw new IOException("Wrong Spark partition receipt");
          var index = new RevisionIndex(objects);
          var histogram = output.pilotHistogram();
          for (int p = 0; bytes > 0; p++) {
            check(cancelled,deadline);
            int length = (int)Math.min(bytes,LocalPages.PAGE_BYTES);
            byte[] data = objects.staged(job,i,p,length,in.readUTF());
            index.add(objects.put(data));
            if (histogram != null) {
              var floats = ByteBuffer.wrap(data).asFloatBuffer();
              while (floats.hasRemaining()) {
                float value = floats.get();
                if (!Float.isNaN(value)) histogram.addValue(value);
              }
            }
            bytes -= length;
          }
          payloads.add(index.finish());
          histograms.add(histogram);
        }
        if (in.read() != -1) throw new IOException("Trailing Spark receipts");
      }
      check(cancelled,deadline);
      output.installPilotResult(event,grant,payloads,histograms,layout,tx,shared);
      record(metadata,key,evidence,"sealed");
    } catch (IOException | RuntimeException failure) {
      record(metadata,key,evidence,cancelled.getAsBoolean() ? "cancelled" : "failed");
      throw failure;
    } finally {
      Files.deleteIfExists(plan);
      Files.deleteIfExists(receipts);
      Files.deleteIfExists(directory);
    }
  }

  private static void record(Metadata metadata, String key, Map<String,Object> evidence, String state) {
    evidence.put("state", state);
    synchronized (metadata) {
      metadata.put(key, org.integratedmodelling.klab.utilities.Utils.Json.asString(evidence));
    }
  }

  private static void check(BooleanSupplier cancelled, long deadline) {
    if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException("Spark job cancelled");
    if (System.currentTimeMillis() >= deadline) throw new IllegalStateException("Spark publication grant expired");
  }

  private static void submit(SparkPilotSettings config, Path plan, Path result, BooleanSupplier cancelled, long deadline) throws IOException {
    if (config.sparkHome().isBlank() || config.javaHome().isBlank())
      throw new IOException("Set the Spark installation and Java 17 directories in Runtime administration");
    var home = Path.of(config.sparkHome()).toAbsolutePath();
    var jar = home.resolve("klab-spark-pilot.jar");
    if (!Files.isRegularFile(jar)) throw new IOException("Install klab-spark-pilot.jar in the configured Spark directory");
    var args = new ArrayList<String>();
    args.add(Path.of(config.javaHome(),"bin","java").toString());
    // Spark 3.5 launcher JVM module options for Java 17, including direct buffers and serialization.
    for (String module : List.of("java.lang","java.lang.invoke","java.lang.reflect","java.io","java.net","java.nio",
        "java.util","java.util.concurrent","java.util.concurrent.atomic","jdk.internal.ref","sun.nio.ch","sun.nio.cs",
        "sun.security.action","sun.util.calendar")) args.add("--add-opens=java.base/"+module+"=ALL-UNNAMED");
    args.add("--add-opens=java.security.jgss/sun.security.krb5=ALL-UNNAMED");
    args.addAll(List.of("-Dspark.master="+config.master(), "-Dspark.cores.max=2", "-Dspark.executor.cores=1",
        "-Dspark.executor.memory=512m", "-Dspark.ui.enabled=false"));
    if (!config.master().startsWith("local[")) args.add("-Dspark.jars="+jar.toUri());
    if (!config.driverHost().isBlank()) args.add("-Dspark.driver.host="+config.driverHost());
    args.addAll(List.of("-cp",home.resolve("jars") + File.separator + "*" + File.pathSeparator + jar,
        "org.integratedmodelling.klab.spark.GridMean",
        plan.toAbsolutePath().toString(),result.toAbsolutePath().toString()));
    check(cancelled,deadline);
    var builder = new ProcessBuilder(args).redirectErrorStream(true);
    builder.environment().put("SPARK_HOME",home.toString());
    builder.environment().keySet().removeIf(name -> name.startsWith("AWS_"));
    // Spark diagnostics may contain capability URLs. Only expose the exit status to activity metadata.
    builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
    var process = builder.start();
    try {
      while (!process.waitFor(250,TimeUnit.MILLISECONDS)) check(cancelled,deadline);
      if (process.exitValue() != 0) {
        String reason = switch (process.exitValue()) {
          case 20 -> "Spark stage failed during SILO access or execution";
          case 21 -> "Driver could not read the plan or write the receipts";
          case 124 -> "Publication grant expired";
          case 125 -> "Coordinator exited";
          default -> "Check the Spark installation, master and driver connectivity";
        };
        throw new IOException(reason + " (driver status " + process.exitValue() + ")");
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new java.util.concurrent.CancellationException("Spark submission interrupted");
    } finally {
      if (process.isAlive()) process.destroyForcibly().onExit().join();
    }
  }
}
