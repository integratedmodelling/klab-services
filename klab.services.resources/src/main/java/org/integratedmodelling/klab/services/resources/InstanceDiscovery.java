package org.integratedmodelling.klab.services.resources;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.classgraph.ClassGraph;
import io.github.classgraph.Resource;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.apache.commons.codec.digest.DigestUtils;
import org.integratedmodelling.klab.api.services.runtime.extension.Instance;
import org.springframework.asm.AnnotationVisitor;
import org.springframework.asm.ClassReader;
import org.springframework.asm.ClassVisitor;
import org.springframework.asm.Opcodes;

/** Narrows the normal Resources annotation scan without loading or retaining application classes. */
final class InstanceDiscovery {
  private InstanceDiscovery() {}

  private static final String DESCRIPTOR = Instance.class.descriptorString();
  private static final String FORMAT = "1/" + Runtime.version().feature() + "/"
      + ClassGraph.getVersion() + "/" + DESCRIPTOR;
  private static final ObjectMapper JSON = new ObjectMapper();

  private record Index(String format, String checksum, Map<String, List<String>> artifacts) {}

  record Result(List<String> packages, int artifacts, int reused, int classFilesRead, long bytesHashed) {}

  private record Origin(String key, List<String> packages, int inspected, long bytes) {}

  static Result discover(Path file, ClassGraph classpath) throws IOException {
    var previous = read(file);
    var next = new TreeMap<String, List<String>>();
    var packages = new TreeSet<String>();
    int reused = 0, artifacts = 0, inspected = 0;
    long bytes = 0;
    // Without enableClassInfo ClassGraph lists resources BEFORE masking duplicate class names.
    // Index each origin independently. The final annotation scan still uses live loader order.
    try (var scan = classpath.scan()) {
      var origins = new LinkedHashMap<URI, List<Resource>>();
      for (var entry : scan.getAllResources().classFilesOnly()) {
        origins.computeIfAbsent(entry.getClasspathElementURI(), ignored -> new ArrayList<>()).add(entry);
      }
      // Bound the number of open streams and independent decompressions even on large servers.
      int workers = Math.min(4, Runtime.getRuntime().availableProcessors());
      try (var pool = Executors.newFixedThreadPool(workers)) {
        var pending = new ArrayList<Future<Origin>>();
        for (var origin : origins.entrySet()) {
          pending.add(pool.submit(() -> resolve(origin.getKey(), origin.getValue(), previous)));
        }
        for (var future : pending) {
          var origin = future.get();
          packages.addAll(origin.packages());
          inspected += origin.inspected();
          bytes += origin.bytes();
          if (origin.key() != null) {
            artifacts++;
            if (origin.inspected() == 0) reused++;
            next.put(origin.key(), origin.packages());
          }
        }
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IOException("Interrupted during instance discovery", interrupted);
      } catch (ExecutionException failed) {
        throw new IOException("Cannot inspect classpath entry", failed.getCause());
      }
    }
    if (!next.equals(previous)) save(file, next);
    return new Result(List.copyOf(packages), artifacts, reused, inspected, bytes);
  }

  private static Origin resolve(URI uri, List<Resource> entries, Map<String, List<String>> previous)
      throws IOException {
    if (uri == null || !"file".equals(uri.getScheme())
        || !Files.isRegularFile(Path.of(uri), LinkOption.NOFOLLOW_LINKS)) {
      return new Origin(null, inspect(entries), entries.size(), 0);
    }
    var jar = Path.of(uri);
    long size = Files.size(jar);
    var key = fingerprint(jar, entries);
    var cached = previous.get(key);
    if (cached != null) return new Origin(key, cached, 0, size);
    var packages = inspect(entries);
    if (!key.equals(fingerprint(jar, entries))) throw new IOException("Classpath changed");
    return new Origin(key, packages, entries.size(), 2 * size);
  }

  private static String fingerprint(Path jar, List<Resource> entries) throws IOException {
    var hash = DigestUtils.getSha256Digest();
    try (var bytes = new BufferedInputStream(Files.newInputStream(jar), 128 * 1024)) {
      hash.update(DigestUtils.sha256(bytes));
    }
    // A loader may expose only a subtree of a JAR or a different multi-release view.
    for (var path : entries.stream().map(Resource::getPathRelativeToClasspathElement).sorted().toList()) {
      hash.update(path.getBytes(StandardCharsets.UTF_8));
      hash.update((byte) 0);
    }
    return HexFormat.of().formatHex(hash.digest());
  }

  private static List<String> inspect(List<Resource> entries) throws IOException {
    var packages = new TreeSet<String>();
    for (var entry : entries) {
      byte[] bytes = entry.load();
      // A direct annotation must store its ASCII type descriptor in the class constant
      // pool. A byte-preserving view rules out misses before decoding the class with ASM.
      if (!new String(bytes, StandardCharsets.ISO_8859_1).contains(DESCRIPTOR)) continue;
      var reader = new ClassReader(bytes);
      // Instance is a direct runtime type annotation, without @Inherited. A hit is
      // only a package hint. ClassGraph and Class.getAnnotation still decide admission.
      reader.accept(new ClassVisitor(Opcodes.ASM9) {
        @Override public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
          if (visible && DESCRIPTOR.equals(descriptor)) {
            String name = reader.getClassName();
            int slash = name.lastIndexOf('/');
            packages.add(slash < 0 ? "" : name.substring(0, slash).replace('/', '.'));
          }
          return null;
        }
      }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }
    return List.copyOf(packages);
  }

  private static Map<String, List<String>> read(Path file) {
    try {
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 8 * 1024 * 1024)
        return Map.of();
      var index = JSON.readValue(Files.readAllBytes(file), Index.class);
      if (FORMAT.equals(index.format()) && checksum(index.artifacts()).equals(index.checksum()))
        return index.artifacts();
    } catch (IOException | RuntimeException ignored) {
      // Missing, incomplete or incompatible indexes are rebuilt from the live classpath.
    }
    return Map.of();
  }

  private static String checksum(Map<String, List<String>> artifacts) throws IOException {
    return DigestUtils.sha256Hex(JSON.writeValueAsBytes(new TreeMap<>(artifacts)));
  }

  private static void save(Path file, Map<String, List<String>> artifacts) {
    try {
      var directory = Files.createDirectories(file.toAbsolutePath().getParent());
      var temp = Files.createTempFile(directory, "instances-", ".tmp");
      try {
        JSON.writeValue(temp.toFile(), new Index(FORMAT, checksum(artifacts), artifacts));
        Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } finally {
        Files.deleteIfExists(temp);
      }
    } catch (IOException | RuntimeException ignored) {
      // Storage is optional. The complete result of this scan is still usable.
    }
  }
}
