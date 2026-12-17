package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/** Independent of the transaction being diagnosed. Never serialize Throwable or its message. */
final class IncidentJournal {
  private final Path directory;
  private final String build;
  private final AtomicLong dropped = new AtomicLong();
  private static final long RESERVE = 64L * 1024 * 1024;

  IncidentJournal(Path directory, String build) throws IOException {
    this.directory = directory;
    this.build = symbol(build) ? build : "unknown";
    for (var state : List.of("pending","retained","quarantine"))
      Files.createDirectories(directory.resolve(state));
    // A crash between force() and the atomic rename can leave a complete file.
    // The usual pending reader validates the contents and isolates torn writes.
    try (var files = Files.newDirectoryStream(directory, "*.tmp")) {
      for (Path path : files) {
        var name = path.getFileName().toString();
        if (name.matches("[0-9a-f-]{36}\\.tmp"))
          Files.move(path, directory.resolve("pending").resolve(name.substring(0, 36) + ".json"),
              StandardCopyOption.ATOMIC_MOVE);
      }
    }
  }

  void record(Twin twin, String phase, String code, Throwable exception, String commit) {
    try {
      var failure = exception;
      for (int i = 0; i < 8 && failure.getCause() != null; i++) failure = failure.getCause();
      String type = failure.getClass().getName();
      if (!symbol(type)) type = "Throwable";
      var frames = Arrays.stream(failure.getStackTrace())
          .filter(f -> f.getClassName().startsWith("org.integratedmodelling."))
          .map(f -> f.getClassName() + "." + f.getMethodName())
          .filter(org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol::symbol)
          .limit(8).toList();
      var fault = new Fault(build, phase, code, type, frames,
          Fault.signature(phase, code, type, frames), commit);
      var event = new Event(Kind.INCIDENT, UUID.randomUUID().toString(), System.currentTimeMillis(),
          twin, null, phase, fault);
      append(event);
    } catch (Exception unavailable) {
      lost();
    }
  }

  void append(Event event) {
    try {
      if (Files.getFileStore(directory).getUsableSpace() < RESERVE)
        throw new IOException("Journal disk reserve reached");
      if (!event.valid()) throw new IOException("Invalid incident metadata");
      var staging = directory.resolve(event.id() + ".tmp");
      try (var file = FileChannel.open(staging, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
        var buffer = ByteBuffer.wrap(UsageOutbox.JSON.writeValueAsBytes(event));
        while (buffer.hasRemaining()) file.write(buffer);
        file.force(true);
      }
      Files.move(staging, path("pending",event), StandardCopyOption.ATOMIC_MOVE);
    } catch (Exception unavailable) {
      lost();
    }
  }

  private void lost() {
      long count = dropped.incrementAndGet();
      if ((count & (count - 1)) == 0)
        System.getLogger(getClass().getName()).log(System.Logger.Level.ERROR,
            "Statistics diagnostic journal unavailable. Lost occurrences: " + count);
  }

  private Path path(String state, Event event) {
    return directory.resolve(state).resolve(event.id() + ".json");
  }

  @FunctionalInterface interface Review { void accept(List<Event> batch) throws Exception; }

  void review(Review review) throws Exception {
    try (var files = Files.newDirectoryStream(directory.resolve("retained"), "*.json")) {
      var iterator = files.iterator();
      while (iterator.hasNext()) {
        var batch = read("retained", iterator);
        if (!batch.isEmpty()) review.accept(batch);
      }
    }
  }

  List<Event> read(String state) throws IOException {
    try (var files = Files.newDirectoryStream(directory.resolve(state), "*.json")) {
      return read(state, files.iterator());
    }
  }

  private List<Event> read(String state, java.util.Iterator<Path> files) throws IOException {
    var events = new ArrayList<Event>();
    while (files.hasNext()) {
      var file = files.next();
      try {
        var event = UsageOutbox.JSON.readValue(file.toFile(), Event.class);
        if (!event.valid() || event.kind() == Kind.COMMIT || !file.equals(path(state,event)))
          throw new IOException("Invalid incident file");
        events.add(event);
      } catch (IOException | RuntimeException malformed) {
        Files.move(file, directory.resolve("quarantine").resolve(file.getFileName()),
            StandardCopyOption.ATOMIC_MOVE);
        System.getLogger(getClass().getName()).log(System.Logger.Level.ERROR,
            "Quarantined unreadable Statistics incident");
      }
      if (events.size() == MAX_EVENTS) break;
    }
    return events;
  }

  void finish(String state, List<Event> events, List<Status> results) throws IOException {
    for (int i = 0; i < events.size(); i++) {
      var event = events.get(i);
      String next = switch (results.get(i)) {
        case ACCEPTED, DUPLICATE -> "retained";
        case MISSING -> "pending";
        case INVALID, CONFLICT -> "quarantine";
        case RETRY -> state;
      };
      if (!state.equals(next))
        Files.move(path(state,event), path(next,event), StandardCopyOption.ATOMIC_MOVE);
      else if ("retained".equals(state) && results.get(i) == Status.DUPLICATE
          && event.at() < System.currentTimeMillis() - java.time.Duration.ofDays(30).toMillis())
        Files.delete(path(state,event));
    }
  }
}
