package org.integratedmodelling.klab.services.resources.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.bson.Document;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.klab.indexing.ResourceIndexer;
import org.integratedmodelling.klab.resources.NitriteResourceDatabase;
import org.integratedmodelling.klab.resources.ResourceDatabase;
import org.integratedmodelling.klab.resources.ResourcesKBox;

/** Owns the active Resources database and applies offline changes before dependent services open. */
public final class ResourcesDatabaseManager implements AutoCloseable {
  public record Settings(String backend, String mongoUri, String mongoDatabase, String backupDirectory,
                         int intervalMinutes, int backupsToKeep) {}
  public record Status(String activeBackend, String configuredBackend, String mongoDatabase,
                       String backupDirectory, int intervalMinutes, int backupsToKeep,
                       boolean backupKeyAvailable, boolean restartRequired, String pendingRestore,
                       String maintenanceError, String backupError, List<Backup> backups) {}
  public record Backup(String name, long size, long modifiedAt) {}
  record Backend(String uri, String database) {
    String name() { return uri == null ? "nitrite" : "mongo"; }
  }
  record Generation(String id, Backend backend) {}
  record State(String instance, Generation active, Backend configured, String directory, int interval,
               int keep, String restore, String installing, Backend rememberedMongo) {}

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Backend EMBEDDED = new Backend(null, null);
  private static final String MONGO_CONNECTION = "configuration:mongo";
  private static final java.util.regex.Pattern ARCHIVE = java.util.regex.Pattern.compile(
      "resources-(?:manual|auto)-[0-9a-f-]{36}-([0-9]{13})-[0-9a-f-]{36}\\.klabbackup");
  private final Path root;
  private final Path control;
  private final Path stateFile;
  private final Path queuedArchive;
  private final boolean local;
  private final Supplier<ResourceIndexer> legacyIndex;
  private final SecretKey backupKey;
  private final ResourcesBackupFiles files;
  private final FileChannel lease;
  private final java.util.concurrent.ScheduledExecutorService executor =
      Executors.newSingleThreadScheduledExecutor(task -> {
        var thread = new Thread(task, "resources-database-backup");
        thread.setDaemon(true);
        return thread;
      });

  private State state;
  private OpenDatabase active;
  private ScheduledFuture<?> schedule;
  private String maintenanceError;
  private String backupError;
  private Object workspaceMonitor = this;

  public ResourcesDatabaseManager(Path root, boolean local, Supplier<ResourceIndexer> legacyIndex)
      throws IOException {
    this(root, local, legacyIndex, keyFromEnvironment());
  }

  ResourcesDatabaseManager(Path root, boolean local, Supplier<ResourceIndexer> legacyIndex,
                           SecretKey backupKey) throws IOException {
    this.root = root.toRealPath();
    this.local = local;
    this.legacyIndex = legacyIndex;
    this.backupKey = backupKey;
    this.control = this.root.resolve("private/database");
    Files.createDirectories(control);
    this.files = new ResourcesBackupFiles(this.root, control);
    this.stateFile = control.resolve("database.json");
    this.queuedArchive = control.resolve("restore.klabbackup");
    this.lease = FileChannel.open(control.resolve("owner.lock"),
        StandardOpenOption.CREATE, StandardOpenOption.WRITE);
    try {
      if (lease.tryLock() == null) throw new IOException("Resources database is already open");
      this.state = Files.exists(stateFile) ? JSON.readValue(stateFile.toFile(), State.class)
          : new State(UUID.randomUUID().toString(), new Generation("legacy", EMBEDDED),
              EMBEDDED, this.root.resolve("backups").toString(), 0, 7, null, null, null);
      if (!Files.exists(stateFile)) save(state);
      if (state.installing() != null) finishFileRestore();
      applyPending();
      if (active == null) active = open(state.active(), true);
    } catch (IOException | RuntimeException e) {
      if (active != null) active.close();
      lease.close();
      executor.shutdownNow();
      throw e;
    }
  }

  public ResourcesKBox kbox() { return active.kbox(); }

  public synchronized void setWorkspaceMonitor(Object monitor) {
    workspaceMonitor = Objects.requireNonNull(monitor);
  }

  public synchronized void start() {
    if (schedule != null) schedule.cancel(false);
    schedule = state.interval() == 0 ? null : executor.scheduleWithFixedDelay(() -> {
      try {
        backup(false);
      } catch (IOException | RuntimeException failure) {
        // The dashboard reports the failed run. Schedule another attempt at the normal interval.
      }
    }, state.interval(), state.interval(), TimeUnit.MINUTES);
  }

  public synchronized Status status() throws IOException {
    var remembered = rememberedMongo();
    return new Status(state.active().backend().name(), state.configured().name(),
        remembered == null ? null : remembered.database(),
        state.directory(), state.interval(), state.keep(), backupKey != null, pending(),
        state.restore(), maintenanceError, backupError, listBackups());
  }

  public synchronized Status configure(Settings settings) throws IOException {
    Objects.requireNonNull(settings, "Database settings are required");
    var backend = switch (Objects.toString(settings.backend(), "")) {
      case "nitrite" -> EMBEDDED;
      case "mongo" -> {
        var uri = settings.mongoUri();
        if ((uri == null || uri.isBlank()) && rememberedMongo() != null) uri = rememberedMongo().uri();
        if (uri == null || uri.isBlank() || settings.mongoDatabase() == null
            || !settings.mongoDatabase().matches("[A-Za-z0-9_-]{1,63}")) {
          throw new IllegalArgumentException("Enter a MongoDB URI and database name");
        }
        var target = new Backend(uri, settings.mongoDatabase());
        if (!target.equals(state.configured())) {
          try (var client = mongo(target)) {
            client.getDatabase(target.database()).runCommand(new Document("ping", 1));
          } catch (RuntimeException e) {
            throw new IllegalArgumentException("MongoDB connection failed");
          }
        }
        yield target;
      }
      default -> throw new IllegalArgumentException("Choose Nitrite or MongoDB");
    };
    if (settings.intervalMinutes() < 0 || settings.backupsToKeep() < 1
        || settings.backupsToKeep() > 10000) {
      throw new IllegalArgumentException("Enter a nonnegative interval and retention between 1 and 10000");
    }
    if (settings.intervalMinutes() > 0) requireKey();
    var directory = backupDirectory(settings.backupDirectory());
    save(new State(state.instance(), state.active(), backend, directory.toString(),
        settings.intervalMinutes(), settings.backupsToKeep(), state.restore(), null,
        backend.uri() == null ? rememberedMongo() : backend));
    maintenanceError = null;
    start();
    return status();
  }

  public synchronized Backup backup(boolean manual) throws IOException {
    try {
      var key = requireKey();
      var directory = backupDirectory(state.directory());
      var destination = directory.resolve("resources-" + (manual ? "manual" : "auto") + "-"
          + state.instance() + "-" + Instant.now().toEpochMilli() + "-" + UUID.randomUUID() + ".klabbackup");
      ResourcesDatabaseBackup.write(destination, key, writer -> {
        synchronized (workspaceMonitor) {
          kbox().snapshot(writer);
          files.snapshot(writer);
          if (rememberedMongo() != null) {
            byte[] connection = JSON.writeValueAsBytes(rememberedMongo());
            try {
              writer.write(MONGO_CONNECTION, connection);
            } finally {
              java.util.Arrays.fill(connection, (byte) 0);
            }
          }
        }
      });
      if (!manual) {
        for (var item : listBackups().stream()
            .filter(backup -> backup.name().startsWith("resources-auto-" + state.instance() + "-"))
            .skip(state.keep()).toList()) {
          Files.delete(directory.resolve(item.name()));
        }
      }
      backupError = null;
      return describe(destination);
    } catch (IOException | RuntimeException failure) {
      backupError = "Backup failed. Check the recovery key and the server backup directory.";
      throw failure;
    }
  }

  public synchronized Status queueRestore(String name) throws IOException {
    if (state.restore() != null) throw new IllegalArgumentException("A restore is already queued");
    if (name == null || !ARCHIVE.matcher(name).matches()) {
      throw new IllegalArgumentException("Choose a backup file");
    }
    var source = backupDirectory(state.directory()).resolve(name);
    if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
      throw new IllegalArgumentException("The selected backup is unavailable");
    }
    var key = requireKey();
    var temporary = Files.createTempFile(control, ".restore-", ".tmp");
    try {
      Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING, LinkOption.NOFOLLOW_LINKS);
      if (!Files.isRegularFile(temporary, LinkOption.NOFOLLOW_LINKS)) {
        throw new IOException("The backup file was replaced while being copied");
      }
      ResourcesDatabaseBackup.read(temporary, key, (repository, payload) -> {});
      move(temporary, queuedArchive);
      save(new State(state.instance(), state.active(), state.configured(), state.directory(),
          state.interval(), state.keep(), name, null, rememberedMongo()));
      maintenanceError = null;
      return status();
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  public synchronized Status cancelRestore() throws IOException {
    save(new State(state.instance(), state.active(), state.configured(), state.directory(),
        state.interval(), state.keep(), null, null, rememberedMongo()));
    Files.deleteIfExists(queuedArchive);
    maintenanceError = null;
    return status();
  }

  private boolean pending() {
    return state.restore() != null || !state.active().backend().equals(state.configured());
  }

  private void applyPending() throws IOException {
    if (!pending()) return;
    var target = new Generation(UUID.randomUUID().toString(), state.configured());
    var previous = state.active();
    boolean restoring = state.restore() != null;
    OpenDatabase candidate = null;
    var connection = new Backend[] {rememberedMongo()};
    try {
      try (var writer = open(target, false)) {
        if (restoring) {
          ResourcesDatabaseBackup.read(queuedArchive, requireKey(), (repository, payload) -> {
            if (repository.equals(MONGO_CONNECTION)) {
              if (connection[0] == null) connection[0] = JSON.readValue(payload, Backend.class);
            } else if (ResourcesBackupFiles.isFileRecord(repository)) files.stage(target.id(), repository, payload);
            else writer.kbox().load(repository, payload);
          });
          files.validate(target.id());
        } else {
          try (var source = open(previous, false)) {
            source.kbox().snapshot(writer.kbox()::load);
          }
        }
      }
      candidate = open(target, true);
      save(new State(state.instance(), target, state.configured(), state.directory(),
          state.interval(), state.keep(), null, restoring ? target.id() : null, connection[0]));
      active = candidate;
    } catch (IOException | RuntimeException failure) {
      if (candidate != null) candidate.close();
      if (restoring) try {
        files.discard(target.id());
      } catch (IOException cleanupFailure) {
        Logging.INSTANCE.warn("Could not remove incomplete Resources restore staging files");
      }
      maintenanceError = "The pending database change failed. The previous database is active.";
      return;
    }
    if (restoring) finishFileRestore();
  }

  private void finishFileRestore() throws IOException {
    var generation = state.installing();
    files.install(generation);
    save(new State(state.instance(), state.active(), state.configured(), state.directory(),
        state.interval(), state.keep(), null, null, rememberedMongo()));
    try {
      Files.deleteIfExists(queuedArchive);
      files.complete(generation);
    } catch (IOException cleanupFailure) {
      Logging.INSTANCE.warn("Could not remove completed Resources restore staging files");
    }
  }

  private OpenDatabase open(Generation generation, boolean indexed) throws IOException {
    var directory = generation.id().equals("legacy") ? root.resolve("data")
        : control.resolve("generations").resolve(UUID.fromString(generation.id()).toString());
    Files.createDirectories(directory);
    MongoClient client = null;
    ResourceDatabase database = null;
    try {
      if (generation.backend().uri() == null) {
        database = new NitriteResourceDatabase(directory.resolve("resources.db"));
      } else {
        client = mongo(generation.backend());
        database = new MongoResourceDatabase(client.getDatabase(generation.backend().database()),
            "resources_" + generation.id().replace("-", "") + "_");
      }
      Supplier<ResourceIndexer> index = !indexed ? null
          : generation.id().equals("legacy") ? legacyIndex
              : () -> ResourceIndexer.create(directory.resolve("index").toFile());
      return new OpenDatabase(new ResourcesKBox(database, local, index), client);
    } catch (RuntimeException failure) {
      if (database != null) database.close();
      if (client != null) client.close();
      throw new IOException("Cannot open the Resources database");
    }
  }

  private static MongoClient mongo(Backend backend) {
    return MongoClients.create(MongoClientSettings.builder()
        .applyConnectionString(new ConnectionString(backend.uri()))
        .applyToClusterSettings(builder -> builder.serverSelectionTimeout(5, TimeUnit.SECONDS))
        .build());
  }

  private Backend rememberedMongo() {
    return state.configured().uri() == null ? state.rememberedMongo() : state.configured();
  }

  private List<Backup> listBackups() throws IOException {
    var directory = Path.of(state.directory());
    if (!Files.isDirectory(directory)) return List.of();
    try (var listing = Files.list(directory)) {
      return listing.filter(file -> ARCHIVE.matcher(file.getFileName().toString()).matches()
              && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
          .sorted(Comparator.comparingLong(ResourcesDatabaseManager::timeInName).reversed())
          .map(ResourcesDatabaseManager::describe).toList();
    }
  }

  private static long timeInName(Path path) {
    var match = ARCHIVE.matcher(path.getFileName().toString());
    if (!match.matches()) throw new IllegalArgumentException("Invalid backup filename");
    return Long.parseLong(match.group(1));
  }

  private static Backup describe(Path path) {
    try {
      var attributes = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class,
          LinkOption.NOFOLLOW_LINKS);
      return new Backup(path.getFileName().toString(), attributes.size(), attributes.lastModifiedTime().toMillis());
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  private Path backupDirectory(String value) throws IOException {
    var path = value == null || value.isBlank() ? root.resolve("backups") : Path.of(value);
    if (!path.isAbsolute()) throw new IllegalArgumentException("Enter an absolute server directory");
    var normalized = path.normalize();
    verifyBackupDirectory(normalized);
    var ancestor = normalized;
    while (ancestor != null && !Files.exists(ancestor, LinkOption.NOFOLLOW_LINKS)) {
      ancestor = ancestor.getParent();
    }
    if (ancestor == null) throw new IllegalArgumentException("The backup directory volume is unavailable");
    verifyBackupDirectory(ancestor.toRealPath().resolve(ancestor.relativize(normalized)));
    Files.createDirectories(normalized);
    var real = normalized.toRealPath();
    verifyBackupDirectory(real);
    return real;
  }

  private void verifyBackupDirectory(Path directory) {
    if (root.startsWith(directory) || directory.startsWith(root) && !directory.startsWith(root.resolve("backups"))) {
      throw new IllegalArgumentException("Choose a directory outside service data, or use its backups directory");
    }
  }

  private SecretKey requireKey() {
    if (backupKey == null) throw new IllegalArgumentException("Configure the Resources backup recovery key");
    return backupKey;
  }

  private static SecretKey keyFromEnvironment() {
    var value = System.getenv("KLAB_RESOURCES_BACKUP_KEY");
    if (value == null || value.isBlank()) return null;
    try {
      var bytes = Base64.getDecoder().decode(value);
      try {
        if (bytes.length == 32) return new SecretKeySpec(bytes, "AES");
      } finally {
        java.util.Arrays.fill(bytes, (byte) 0);
      }
    } catch (IllegalArgumentException ignored) {
      // Do not include key material in diagnostics.
    }
    return null;
  }

  private void save(State next) throws IOException {
    ResourcesBackupFiles.writePrivate(stateFile, JSON.writeValueAsBytes(next));
    state = next;
  }

  static void move(Path source, Path target) throws IOException {
    Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
  }

  private record OpenDatabase(ResourcesKBox kbox, MongoClient client) implements AutoCloseable {
    @Override public void close() {
      try { kbox.close(); } finally { if (client != null) client.close(); }
    }
  }

  @Override public synchronized void close() throws IOException {
    executor.shutdownNow();
    try { active.close(); } finally { lease.close(); }
  }
}
