package org.integratedmodelling.klab.services.resources.persistence;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.resources.ResourceDatabase;
import org.integratedmodelling.klab.services.configuration.ResourcesConfiguration;

/** Service-owned file data paired with the database records in a recovery archive. */
final class ResourcesBackupFiles {
  private static final List<String> TREES = List.of("workspaces", "data/resource-files", "components");
  private static final List<String> FILES = List.of("resources.yaml", "credentials.vault",
      "credentials.key", "credential-schemas.json", "private/review-notifications/review-notifications.bin",
      "private/review-archives/review-archives.bin");
  private static final int CHUNK = 4 * 1024 * 1024;
  private final Path root;
  private final Path control;
  private final Path vaultKey;

  ResourcesBackupFiles(Path root, Path control) {
    this.root = root;
    this.control = control;
    var configuredKey = System.getProperty("klab.credentials.keyFile");
    this.vaultKey = configuredKey == null ? root.resolve("credentials.key")
        : Path.of(configuredKey).toAbsolutePath().normalize();
  }

  static boolean isFileRecord(String record) { return record.startsWith("file:"); }

  void snapshot(ResourceDatabase.SnapshotWriter writer) throws IOException {
    for (var tree : TREES) {
      var directory = root.resolve(tree);
      writer.write("file:dir:" + tree, new byte[0]);
      if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) continue;
      try (var paths = Files.walk(directory)) {
        var iterator = paths.iterator();
        while (iterator.hasNext()) {
          var path = iterator.next();
          if (path.equals(directory)) continue;
          var relative = directoryName(path);
          if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            writer.write("file:dir:" + relative, new byte[0]);
          } else {
            writeFile(path, relative, writer);
          }
        }
      }
    }
    for (var name : FILES) {
      var path = name.equals("credentials.key") ? vaultKey : root.resolve(name);
      if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) writeFile(path, name, writer);
      else writer.write("file:absent:" + name, new byte[0]);
    }
  }

  private void writeFile(Path path, String name, ResourceDatabase.SnapshotWriter writer) throws IOException {
    var before = attributes(path);
    if (!before.isRegularFile()) {
      throw new IOException("Cannot back up a linked or special Resources file");
    }
    try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
      writer.write("file:start:" + name, new byte[0]);
      for (var bytes = input.readNBytes(CHUNK); bytes.length != 0; bytes = input.readNBytes(CHUNK)) {
        try {
          writer.write("file:data:" + name, bytes);
        } finally {
          Arrays.fill(bytes, (byte) 0);
        }
      }
    }
    var after = attributes(path);
    if (before.size() != after.size() || !before.lastModifiedTime().equals(after.lastModifiedTime())
        || !java.util.Objects.equals(before.fileKey(), after.fileKey())) {
      throw new IOException("Resources file changed during backup");
    }
  }

  private static java.nio.file.attribute.BasicFileAttributes attributes(Path path) throws IOException {
    return Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class,
        LinkOption.NOFOLLOW_LINKS);
  }

  private String directoryName(Path path) {
    return root.relativize(path).toString().replace(java.io.File.separatorChar, '/');
  }

  private Path staging(String generation) {
    return control.resolve("restore-" + java.util.UUID.fromString(generation));
  }

  void stage(String generation, String record, byte[] payload) throws IOException {
    var tokens = record.split(":", 3);
    if (tokens.length != 3) throw new IOException("Invalid backup file record");
    String action = tokens[1];
    String name = tokens[2];
    var path = checkedPath(staging(generation).resolve("new"), name);
    if (!action.equals("data") && payload.length != 0) throw new IOException("Invalid backup file marker");
    switch (action) {
      case "dir" -> {
        if (FILES.contains(name)) throw new IOException("Invalid recovery directory");
        Files.createDirectories(path);
      }
      case "start" -> {
        Files.createDirectories(path.getParent());
        Files.createFile(path, privateAttributes(path.getParent()));
      }
      case "data" -> {
        if (payload.length > CHUNK) throw new IOException("Invalid backup file chunk");
        Files.write(path, payload, StandardOpenOption.APPEND);
      }
      case "absent" -> {
        if (!FILES.contains(name)) throw new IOException("Invalid missing backup file");
        var marker = checkedPath(staging(generation).resolve("absent"), name);
        Files.createDirectories(marker.getParent());
        Files.createFile(marker);
      }
      default -> throw new IOException("Unknown backup file record");
    }
  }

  void validate(String generation) throws IOException {
    var staging = staging(generation);
    for (var tree : TREES) {
      if (!Files.isDirectory(staging.resolve("new").resolve(tree))) throw new IOException("Incomplete backup trees");
    }
    for (var name : FILES) {
      if (Files.exists(staging.resolve("new").resolve(name))
          == Files.exists(staging.resolve("absent").resolve(name))) throw new IOException("Incomplete backup files");
    }
    var configuration = staging.resolve("new/resources.yaml");
    if (Files.exists(configuration)) {
      try {
        if (Utils.YAML.load(configuration.toFile(), ResourcesConfiguration.class) == null) {
          throw new IOException("Empty Resources project configuration");
        }
      } catch (RuntimeException failure) {
        throw new IOException("Invalid Resources project configuration");
      }
    }
    var key = staging.resolve("new/credentials.key");
    var vault = staging.resolve("new/credentials.vault");
    if (Files.exists(vault) && (!Files.isRegularFile(key) || Files.size(key) != 32)) {
      throw new IOException("Backup credential vault has no recovery key");
    }
    if (!vaultKey.equals(root.resolve("credentials.key")) && Files.exists(vault)
        && (!Files.isRegularFile(vaultKey) || Files.mismatch(key, vaultKey) != -1)) {
      throw new IOException("The configured external credential key differs from the backup key");
    }
    for (var name : TREES) checkedPath(root, name);
    for (var name : FILES) checkedPath(root, name);
  }

  void install(String generation) throws IOException {
    var staging = staging(generation);
    for (var tree : TREES) {
      var replacement = staging.resolve("new").resolve(tree);
      var destination = checkedPath(root, tree);
      if (!Files.exists(replacement)) continue;
      var previous = staging.resolve("previous").resolve(tree);
      Files.createDirectories(previous.getParent());
      Files.createDirectories(destination.getParent());
      if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS) && !Files.exists(previous)) {
        ResourcesDatabaseManager.move(destination, previous);
      }
      ResourcesDatabaseManager.move(replacement, destination);
    }
    for (var name : FILES) {
      var replacement = staging.resolve("new").resolve(name);
      var destination = checkedPath(root, name);
      if (name.equals("credentials.key") && !vaultKey.equals(destination)) {
        Files.deleteIfExists(replacement);
        continue;
      }
      // Keep later delivery/commit receipts on an existing installation. Restoring an older
      // receipt ledger would turn an already dispatched event into a new send.
      if (name.startsWith("private/") && Files.exists(destination)) {
        Files.deleteIfExists(replacement);
        continue;
      }
      if (Files.exists(replacement)) {
        Files.createDirectories(destination.getParent());
        ResourcesDatabaseManager.move(replacement, destination);
      } else if (Files.exists(staging.resolve("absent").resolve(name))) {
        Files.deleteIfExists(destination);
      }
    }
  }

  void discard(String generation) throws IOException {
    deleteTree(staging(generation));
  }

  void complete(String generation) throws IOException {
    deleteTree(staging(generation).resolve("new"));
    deleteTree(staging(generation).resolve("absent"));
  }

  private static void deleteTree(Path directory) throws IOException {
    if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return;
    try (var paths = Files.walk(directory)) {
      for (var path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
    }
  }

  private static Path checkedPath(Path base, String name) throws IOException {
    if (!FILES.contains(name) && TREES.stream().noneMatch(tree -> name.equals(tree) || name.startsWith(tree + "/"))) {
      throw new IOException("Path is outside the Resources recovery inventory");
    }
    var target = base;
    for (var segment : name.split("/", -1)) {
      if (segment.isBlank() || segment.equals(".") || segment.equals("..") || segment.contains("\\")
          || segment.contains(":") || segment.endsWith(".") || segment.endsWith(" ")) {
        throw new IOException("Invalid recovery path");
      }
      target = target.resolve(segment);
      if (Files.isSymbolicLink(target)) throw new IOException("Linked Resources recovery path");
    }
    return target;
  }

  static void writePrivate(Path destination, byte[] bytes) throws IOException {
    var temporary = Files.createTempFile(destination.getParent(), ".database-", ".tmp",
        privateAttributes(destination.getParent()));
    try {
      Files.write(temporary, bytes, StandardOpenOption.TRUNCATE_EXISTING);
      try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
        channel.force(true);
      }
      ResourcesDatabaseManager.move(temporary, destination);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  private static FileAttribute<?>[] privateAttributes(Path parent) throws IOException {
    var store = Files.getFileStore(parent);
    if (store.supportsFileAttributeView("posix")) {
      return new FileAttribute<?>[] {
          PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))};
    }
    if (store.supportsFileAttributeView("acl")) {
      var permissions = List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW)
          .setPrincipal(Files.getOwner(parent)).setPermissions(EnumSet.allOf(AclEntryPermission.class)).build());
      return new FileAttribute<?>[] {new FileAttribute<List<AclEntry>>() {
        @Override public String name() { return "acl:acl"; }
        @Override public List<AclEntry> value() { return permissions; }
      }};
    }
    throw new IOException("Owner-only permissions are unavailable for Resources data");
  }
}
