package org.integratedmodelling.klab.runtime.storage;

import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.time.Instant;

/** Offline operations over the roots exported from a consistent, retained graph snapshot. */
public final class SharedStorageMaintenance {
  private SharedStorageMaintenance() {}

  public static void copy(URI source, URI destination, String context, Iterable<String> roots)
      throws IOException {
    try (var store = new SharedRevisionStore(RevisionObjects.open(source, context), context);
         var target = RevisionObjects.open(destination, context)) {
      for (String root : roots) store.copyRevision(RevisionObjects.checkKey(root), target);
    }
  }

  /**
   * Collect unreferenced objects while all writers are stopped. Include roots of active readers
   * and retained backups. A failed verification aborts before the first delete. Marks use disk.
   */
  public static int collectOffline(URI location, String context, Iterable<String> roots, Instant cutoff,
                                   int maxDeletes) throws IOException {
    if (maxDeletes <= 0 || cutoff.isAfter(Instant.now())) throw new IllegalArgumentException("Invalid cleanup bounds");
    Path marks = Files.createTempDirectory("klab-storage-marks-");
    try (var store = new SharedRevisionStore(RevisionObjects.open(location, context), context)) {
      var marker = new RevisionObjects() {
        @Override boolean create(String key, byte[] bytes) throws IOException {
          try { Files.createFile(marks.resolve(key)); }
          catch (FileAlreadyExistsException marked) { /* Already marked by another path. */ }
          return true;
        }
        @Override InputStream read(String key) { throw new UnsupportedOperationException(); }
      };
      boolean any = false;
      for (String root : roots) {
        store.copyRevision(RevisionObjects.checkKey(root), marker);
        any = true;
      }
      if (!any) throw new IllegalArgumentException("An explicit retained root is required for collection");
      return store.objects.sweep(marks, cutoff, maxDeletes);
    } finally {
      try (var entries = Files.newDirectoryStream(marks)) {
        for (Path mark : entries) Files.delete(mark);
      }
      Files.delete(marks);
    }
  }

  /** One lowercase root digest per line. Run with the Runtime classpath and service credentials. */
  public static void main(String[] args) throws IOException {
    if (args.length < 4) throw new IllegalArgumentException(
        "copy SOURCE_URI CONTEXT ROOTS_FILE DEST_URI | collect-offline URI CONTEXT ROOTS_FILE CUTOFF_ISO MAX_DELETES");
    var location = URI.create(args[1]);
    try (var lines = Files.lines(Path.of(args[3]))) {
      Iterable<String> roots = lines::iterator;
      if ("copy".equals(args[0]) && args.length == 5) copy(location, URI.create(args[4]), args[2], roots);
      else if ("collect-offline".equals(args[0]) && args.length == 6)
        System.out.println(collectOffline(location, args[2], roots, Instant.parse(args[4]), Integer.parseInt(args[5])));
      else throw new IllegalArgumentException("Invalid storage maintenance arguments");
    }
  }
}
