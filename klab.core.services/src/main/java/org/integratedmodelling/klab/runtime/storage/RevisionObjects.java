package org.integratedmodelling.klab.runtime.storage;

import java.io.*;
import java.net.URI;
import java.util.concurrent.atomic.LongAdder;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;

/** One context's immutable namespace. Object keys are generated from the bytes being stored. */
abstract class RevisionObjects implements AutoCloseable {
  final LongAdder reads = new LongAdder();
  final LongAdder bytesRead = new LongAdder();
  static final int MAX_BYTES = 1 << 20;
  static String hash(byte[] bytes) {
    try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
    catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
  }

  static RevisionObjects open(URI location, String context) {
    String scope = hash(context.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    return switch (location.getScheme()) {
      case "file" -> new Directory(Path.of(location).resolve(scope));
      case "s3" -> new S3RevisionObjects(location, scope);
      default -> throw new IllegalArgumentException("Shared storage requires a file: or s3: URI");
    };
  }

  static String checkKey(String key) {
    if (key == null || key.length() != 64 || !key.chars().allMatch(
        c -> c >= '0' && c <= '9' || c >= 'a' && c <= 'f'))
      throw new IllegalArgumentException("Invalid revision object digest");
    return key;
  }

  final String put(byte[] bytes) throws IOException {
    if (bytes.length > MAX_BYTES) throw new IOException("Revision object exceeds size limit");
    String key = hash(bytes);
    if (!create(key, bytes) && !Arrays.equals(bytes, get(key)))
      throw new IOException("Conflicting immutable object " + key);
    return key;
  }

  final byte[] get(String key) throws IOException {
    checkKey(key);
    try (var input = read(key)) {
      byte[] bytes = input.readNBytes(MAX_BYTES + 1);
      if (bytes.length > MAX_BYTES || !hash(bytes).equals(key))
        throw new IOException("Integrity check failed for revision object " + key);
      reads.increment();
      bytesRead.add(bytes.length);
      return bytes;
    }
  }

  abstract boolean create(String key, byte[] bytes) throws IOException;
  abstract InputStream read(String key) throws IOException;
  /** Offline maintenance. Caller has fenced writers and supplied every retained graph root. */
  int sweep(Path marks, java.time.Instant cutoff, int limit) throws IOException {
    throw new UnsupportedOperationException();
  }
  @Override public void close() {}

  static final class Directory extends RevisionObjects {
    // JVM locks also serialize overlapping FileChannel locks within this process.
    private static final Object[] locks = java.util.stream.IntStream.range(0, 256)
        .mapToObj(i -> new Object()).toArray();
    private final Path root;
    Directory(Path root) { this.root = root; }
    private Path path(String key) { return root.resolve(key.substring(0, 2)).resolve(key); }
    @Override InputStream read(String key) throws IOException { return Files.newInputStream(path(key)); }

    @Override int sweep(Path marks, java.time.Instant cutoff, int limit) throws IOException {
      if (!Files.exists(root)) return 0;
      int removed = 0;
      try (var paths = Files.walk(root, 2)) {
        var entries = paths.iterator();
        while (removed < limit && entries.hasNext()) {
          Path file = entries.next();
          if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
          String key = file.getFileName().toString();
          boolean orphan = key.matches("[0-9a-f]{64}") && file.equals(path(key)) && Files.notExists(marks.resolve(key));
          boolean partial = key.startsWith("upload-") && key.endsWith(".pending");
          if ((orphan || partial) && Files.getLastModifiedTime(file).toInstant().isBefore(cutoff)
              && Files.deleteIfExists(file)) removed++;
        }
      }
      return removed;
    }
    @Override boolean create(String key, byte[] bytes) throws IOException {
      Path target = path(key);
      Files.createDirectories(target.getParent());
      if (Files.exists(target)) return false;
      Path temporary = Files.createTempFile(target.getParent(), "upload-", ".pending");
      try {
        try (var out = new FileOutputStream(temporary.toFile())) {
          out.write(bytes);
          out.getFD().sync();
        }
        synchronized (locks[Integer.parseInt(key.substring(0, 2), 16)]) {
          try (var channel = java.nio.channels.FileChannel.open(target.getParent().resolve(".publication-lock"),
                   StandardOpenOption.CREATE, StandardOpenOption.WRITE);
               var lock = channel.lock()) {
            if (Files.exists(target)) return false;
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            return true;
          }
        }
      } finally {
        Files.deleteIfExists(temporary);
      }
    }
  }
}
