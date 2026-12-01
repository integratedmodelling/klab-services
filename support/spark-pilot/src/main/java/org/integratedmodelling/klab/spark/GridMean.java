package org.integratedmodelling.klab.spark;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import org.apache.spark.SparkConf;
import org.apache.spark.api.java.JavaSparkContext;

/** Standalone Java 17 driver and worker for the version-1 native FLOAT mean protocol. */
public final class GridMean {
  private record Page(int bytes, String lowHash, String lowUrl, String highHash, String highUrl,
                      String outputUrl) implements Serializable {}
  private record Tile(int ordinal, List<Page> pages) implements Serializable {}
  private record Receipt(int ordinal, List<String> hashes) implements Serializable {}

  private static String hash(byte[] bytes) throws NoSuchAlgorithmException {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  private static HttpURLConnection connect(String grant) throws IOException {
    var connection = (HttpURLConnection) URI.create(grant).toURL().openConnection();
    connection.setInstanceFollowRedirects(false);
    connection.setConnectTimeout(15000);
    connection.setReadTimeout(30000);
    return connection;
  }

  private static byte[] read(String url, String digest, int length) throws Exception {
    var connection = connect(url);
    try {
      if (connection.getResponseCode() != 200) throw new IOException("Input GET failed");
      try (var stream = connection.getInputStream()) {
        byte[] bytes = stream.readNBytes(length + 1);
        if (bytes.length != length || !hash(bytes).equals(digest)) throw new IOException("Input checksum mismatch");
        return bytes;
      }
    } finally { connection.disconnect(); }
  }

  private static Receipt compute(Tile tile) throws IOException {
    var hashes = new ArrayList<String>();
    for (var page : tile.pages()) {
      try {
        var low = ByteBuffer.wrap(read(page.lowUrl(),page.lowHash(),page.bytes()));
        var high = ByteBuffer.wrap(read(page.highUrl(),page.highHash(),page.bytes()));
        var result = ByteBuffer.allocate(page.bytes());
        while (low.hasRemaining()) result.putInt(Float.floatToIntBits((low.getFloat() + high.getFloat()) * 0.5f));
        byte[] data = result.array();
        var out = connect(page.outputUrl());
        try {
          out.setRequestMethod("PUT");
          out.setDoOutput(true);
          out.setFixedLengthStreamingMode(data.length);
          try (var body = out.getOutputStream()) { body.write(data); }
          if (out.getResponseCode() / 100 != 2) throw new IOException("Output PUT failed");
        } finally { out.disconnect(); }
        hashes.add(hash(data));
      } catch (Exception failure) {
        // URL exceptions may contain a bearer grant. Report only the failing logical position.
        throw new IOException("SILO transfer or checksum failed at tile " + tile.ordinal() + ", page " + hashes.size());
      }
    }
    return new Receipt(tile.ordinal(),hashes);
  }

  public static void main(String[] args) throws Exception {
    try {
      execute(args);
    } catch (org.apache.spark.SparkException stageFailure) {
      System.exit(20);
    } catch (IOException protocolFailure) {
      System.exit(21);
    }
  }

  private static void execute(String[] args) throws Exception {
    var tiles = new ArrayList<Tile>();
    String job;
    try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(Path.of(args[0]))))) {
      if (!"klab-grid-mean-v1".equals(in.readUTF())) throw new IOException("Unsupported kernel");
      job = UUID.fromString(in.readUTF()).toString();
      // The isolated driver can outlive a crashed coordinator, even while waiting for executors.
      var watchdog = new Timer("pilot-grant-expiry",true);
      watchdog.schedule(new TimerTask() {
        public void run() { Runtime.getRuntime().halt(124); }
      }, Math.max(0,in.readLong() - System.currentTimeMillis()));
      ProcessHandle.current().parent().ifPresent(parent ->
          parent.onExit().thenRun(() -> Runtime.getRuntime().halt(125)));
      int count = in.readInt(), total = 0;
      if (count < 1 || count > 256) throw new IOException("Invalid tile count");
      for (int i = 0; i < count; i++) {
        int n = in.readInt();
        if (n < 1 || n > 1024 - total) throw new IOException("Invalid page count");
        total += n;
        var pages = new ArrayList<Page>();
        for (int p = 0; p < n; p++) {
          int bytes = in.readInt();
          if (bytes <= 0 || bytes > 16384 || bytes % 4 != 0) throw new IOException("Invalid FLOAT page");
          pages.add(new Page(bytes,in.readUTF(),in.readUTF(),in.readUTF(),in.readUTF(),in.readUTF()));
        }
        tiles.add(new Tile(i,pages));
      }
      if (in.read() != -1) throw new IOException("Trailing job data");
    }
    try (var sc = new JavaSparkContext(new SparkConf().setAppName("k.LAB grid mean " + job))) {
      sc.setJobGroup(job,"FLOAT grid mean",true);
      var receipts = sc.parallelize(tiles,tiles.size()).map(GridMean::compute).collect();
      try (var out = new DataOutputStream(Files.newOutputStream(Path.of(args[1]),StandardOpenOption.CREATE_NEW))) {
        out.writeUTF(job);
        out.writeUTF(sc.sc().applicationId());
        out.writeInt(receipts.size());
        for (var receipt : receipts) {
          out.writeInt(receipt.ordinal());
          out.writeInt(receipt.hashes().size());
          for (var digest : receipt.hashes()) out.writeUTF(digest);
        }
      }
    }
  }
}
