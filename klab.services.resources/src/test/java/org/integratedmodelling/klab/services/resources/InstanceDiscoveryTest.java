package org.integratedmodelling.klab.services.resources;

import static org.junit.jupiter.api.Assertions.*;

import io.github.classgraph.ClassGraph;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import org.integratedmodelling.klab.api.services.runtime.extension.Instance;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.asm.ClassWriter;
import org.springframework.asm.Opcodes;

class InstanceDiscoveryTest {
  @TempDir Path home;

  private Path index() {
    return home.resolve("cache/instance-packages.json");
  }

  private static byte[] type(String name, boolean annotated) {
    var writer = new ClassWriter(0);
    writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
    String marker = Instance.class.descriptorString();
    var annotation = writer.visitAnnotation(annotated ? marker : marker.replace("Instance;", "InstancX;"), true);
    annotation.visit("value", "example.shared");
    annotation.visit("description", "Fixture");
    annotation.visitEnd();
    writer.visitEnd();
    return writer.toByteArray();
  }

  // Stored entries let us replace the annotation while preserving file size and timestamp.
  private Path artifact(String file, String name, boolean annotated) throws IOException {
    Path jar = home.resolve(file);
    byte[] bytes = type(name, annotated);
    var crc = new CRC32();
    crc.update(bytes);
    var entry = new JarEntry(name + ".class");
    entry.setMethod(ZipEntry.STORED);
    entry.setSize(bytes.length);
    entry.setCrc(crc.getValue());
    try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
      // ClassGraph 4.8.162 can hold one of two equal-length JARs open on Windows.
      // Distinguish the two shadowing archives but preserve length on in-place edits.
      out.setComment(file);
      out.putNextEntry(entry);
      out.write(bytes);
      out.closeEntry();
    }
    return jar;
  }

  private static ClassGraph graph(Path... roots) {
    return new ClassGraph().overrideClasspath(List.of(roots));
  }

  private static List<String> annotated(ClassGraph graph, String... packages) {
    try (var scan = graph.enableAnnotationInfo().acceptPackages(packages).scan()) {
      return scan.getClassesWithAnnotation(Instance.class).getNames();
    }
  }

  private InstanceDiscovery.Result verify(Path... roots) throws IOException {
    var result = InstanceDiscovery.discover(index(), graph(roots));
    var indexed = result.packages().isEmpty() ? List.of()
        : annotated(graph(roots), result.packages().toArray(String[]::new));
    assertEquals(annotated(graph(roots)), indexed);
    return result;
  }

  @Test void noOpReusesPositiveAndNegativeEntriesAndOnlyReindexesChangedBytes() throws Exception {
    var first = artifact("a.jar", "one/First", true);
    var second = artifact("b.jar", "two/Second", false);
    assertEquals(2, verify(first, second).classFilesRead());
    var observed = Files.getLastModifiedTime(second);
    var size = Files.size(second);
    Files.setLastModifiedTime(index(), FileTime.fromMillis(1680000000000L));
    var written = Files.getLastModifiedTime(index());
    Files.setLastModifiedTime(first, FileTime.fromMillis(1690000000000L));
    var warm = verify(second, first);
    assertEquals(List.of("one"), warm.packages());
    assertEquals(2, warm.reused());
    assertEquals(0, warm.classFilesRead());
    assertEquals(written, Files.getLastModifiedTime(index()));

    artifact("b.jar", "two/Second", true);
    Files.setLastModifiedTime(second, observed);
    assertEquals(size, Files.size(second));
    var changed = verify(first, second);
    assertEquals(1, changed.reused());
    assertEquals(1, changed.classFilesRead());
    // Both classes declare the same instance key. The registration handler must see both.
    assertEquals(List.of("one.First", "two.Second"), annotated(graph(first, second)));
    assertEquals(List.of("one", "two"), changed.packages());
    try (var loader = new URLClassLoader(new URL[] {first.toUri().toURL(), second.toUri().toURL()},
        Instance.class.getClassLoader())) {
      for (String name : annotated(graph(first, second), changed.packages().toArray(String[]::new))) {
        assertEquals("example.shared", loader.loadClass(name).getAnnotation(Instance.class).value());
      }
    }
    assertEquals(List.of("two"), verify(second).packages());
    assertEquals(0, verify(second).classFilesRead());
  }

  @Test void shadowingIsResolvedFromTheCurrentOrderEvenOnCacheHits() throws Exception {
    var without = artifact("without.jar", "same/Type", false);
    var with = artifact("with.jar", "same/Type", true);
    verify(without, with);
    assertTrue(annotated(graph(without, with)).isEmpty());
    assertEquals(2, verify(with, without).reused());
    assertEquals(List.of("same.Type"), annotated(graph(with, without)));
    assertEquals(1, verify(with).reused());
  }

  @Test void explodedClassesAreReadEachTimeAndRemovedInputsDisappear() throws Exception {
    var plain = artifact("no-extensions.jar", "ordinary/Type", false);
    var dir = Files.createDirectories(home.resolve("classes"));
    Path target = Files.createDirectories(dir.resolve("other")).resolve("Type.class");
    Files.write(target, type("other/Type", false));
    assertTrue(verify(plain, dir).packages().isEmpty());
    Files.write(target, type("other/Type", true));
    var changed = verify(plain, dir);
    assertEquals(1, changed.reused());
    assertEquals(1, changed.classFilesRead());
    assertEquals(List.of("other"), changed.packages());
    Files.delete(target);
    assertTrue(verify(plain, dir).packages().isEmpty());
  }

  @Test void corruptOrUnwritableStorageCannotHideAnImplementation() throws Exception {
    var jar = artifact("provider.jar", "old/Type", true);
    verify(jar);
    var original = Files.readString(index());
    assertTrue(original.contains("\"old\""));
    Files.writeString(index(), original.replace("\"old\"", "\"wrong\""));
    assertEquals(1, verify(jar).classFilesRead());
    Files.writeString(index(), "{");
    assertEquals(List.of("old"), verify(jar).packages());
    var blocker = Files.writeString(home.resolve("no-directory"), "block");
    var uncached = InstanceDiscovery.discover(blocker.resolve("cache"), graph(jar));
    assertEquals(List.of("old"), uncached.packages());
    assertEquals(0, uncached.reused());
  }

  @Test void multiReleaseJarUsesTheDefinitionSelectedForThisRuntime() throws Exception {
    var file = home.resolve("multi.jar");
    var manifest = new Manifest();
    manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
    manifest.getMainAttributes().putValue("Multi-Release", "true");
    try (var out = new JarOutputStream(Files.newOutputStream(file), manifest)) {
      for (var prefix : List.of("", "META-INF/versions/17/")) {
        out.putNextEntry(new JarEntry(prefix + "versioned/Example.class"));
        out.write(type("versioned/Example", !prefix.isEmpty()));
        out.closeEntry();
      }
    }
    assertEquals(List.of("versioned.Example"), annotated(graph(file)));
    assertEquals(List.of("versioned"), verify(file).packages());
    assertEquals(1, verify(file).reused());
  }
}
