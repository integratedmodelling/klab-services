package org.integratedmodelling.cli;

import static org.jline.utils.AttributedStyle.*;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.cli.CommandLine;
import org.integratedmodelling.klab.api.services.logging.LogPage;
import org.integratedmodelling.klab.api.services.logging.LogQuery;
import org.integratedmodelling.klab.api.services.logging.LogRecord;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;

final class TerminalLogs {
  private static final Pattern CLIENT_LEVEL = Pattern.compile(
      "^(?:\\d+\\s+|\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?\\s+)?(?:\\[[^]]*]\\s+)?"
          + "(TRACE|DEBUG|INFO|WARN|ERROR)(?=[:\\s]|$)");
  private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}\\u0080-\\u009f&&[^\\n\\t]]");

  enum Level {
    TRACE(BRIGHT | BLACK), DEBUG(CYAN), INFO(GREEN), WARN(YELLOW), ERROR(RED);

    private final AttributedStyle style;

    Level(int color) {
      this.style = DEFAULT.foreground(color);
    }

    static Level parse(CommandLine line) {
      String value = line.getOptions().get("level", String.class);
      if (value == null) return null;
      try {
        return valueOf(value.toUpperCase(Locale.ROOT));
      } catch (IllegalArgumentException failure) {
        throw TerminalSession.usage(line, "Use TRACE, DEBUG, INFO, WARN, or ERROR for --level");
      }
    }
  }

  private final Consumer<AttributedString> output;

  TerminalLogs(Consumer<AttributedString> output) {
    this.output = output;
  }

  void client(Path file, int lines, Level minimum, boolean follow)
      throws IOException, InterruptedException {
    var recent = new ArrayDeque<AttributedString>();
    var reader = new ClientLogReader(file);
    reader.read(minimum, line -> remember(recent, line, lines));
    recent.forEach(output);
    while (follow) {
      Thread.sleep(500);
      reader.read(minimum, output);
    }
  }

  void service(Function<LogQuery, LogPage> query, int lines, Level minimum, boolean follow)
      throws InterruptedException {
    var recent = new ArrayDeque<AttributedString>();
    String cursor = null;
    boolean caughtUp = false;
    boolean live = false;
    LogRecord previous = null;
    do {
      checkInterrupted();
      LogPage page;
      try {
        page = query.apply(new LogQuery("service", cursor, 200, caughtUp,
            null, null, minimum == null ? null : minimum.name(), null, false, true));
      } catch (Utils.Http.Client.RequestFailure failure) {
        throw switch (failure.getStatus()) {
          case 401, 403 -> new IllegalStateException("Service log access requires an authorized administrator");
          case 404 -> new IllegalStateException("This service does not expose administrative logs");
          case 410 -> new IllegalStateException("The service log rotated or its cursor expired. Run log again.");
          case 429 -> new IllegalStateException("The service log query limit was reached. Try again shortly.");
          default -> failure;
        };
      }
      if (page == null) throw new IllegalStateException("The service returned no log page");
      for (var record : page.records()) {
        // EOF can return the same partial event again, or finalize it without changing its text.
        if (previous != null && Objects.equals(previous.eventId(), record.eventId())
            && Objects.equals(previous.message(), record.message())
            && Objects.equals(previous.stackTrace(), record.stackTrace())) continue;
        var formatted = format(record);
        if (live) output.accept(formatted);
        else remember(recent, formatted, lines);
        previous = record;
      }
      if (!live && page.caughtUp()) {
        recent.forEach(output);
        recent.clear();
        live = true;
      }
      boolean continuing = follow || !page.caughtUp();
      if (!continuing) break;
      cursor = page.nextCursor();
      if (cursor == null) throw new IllegalStateException("The service returned no log continuation");
      caughtUp = page.caughtUp();
      Thread.sleep(caughtUp ? 1000 : 250);
    } while (true);
  }

  private static void checkInterrupted() throws InterruptedException {
    if (Thread.interrupted()) throw new InterruptedException();
  }

  private static <T> void remember(ArrayDeque<T> recent, T line, int limit) {
    if (recent.size() == limit) recent.removeFirst();
    recent.addLast(line);
  }

  private static AttributedString format(LogRecord record) {
    var line = new AttributedStringBuilder();
    var level = Level.valueOf(record.level());
    line.append(clean(record.timestamp())).append("  ").append(level.name(), level.style)
        .append("  ").append(clean(record.logger())).append("  ").append(clean(record.message()));
    if (record.stackTrace() != null && !record.stackTrace().isBlank()) {
      line.append("\n").append(clean(record.stackTrace()));
    }
    return line.toAttributedString();
  }

  private static String clean(String text) {
    return CONTROL.matcher(Objects.toString(text, "")).replaceAll(" ");
  }

  private static final class ClientLogReader {
    private final Path path;
    private Object fileKey;
    private long position;
    private Level level;

    ClientLogReader(Path path) {
      this.path = path;
    }

    void read(Level minimum, Consumer<AttributedString> lines)
        throws IOException, InterruptedException {
      try {
        var attributes = Files.readAttributes(path, BasicFileAttributes.class);
        Object key = attributes.fileKey() == null ? attributes.creationTime() : attributes.fileKey();
        if (!key.equals(fileKey) || attributes.size() < position) {
          fileKey = key;
          position = 0;
          level = null;
        }
        try (var file = new RandomAccessFile(path.toFile(), "r")) {
          file.seek(position);
          while (position < attributes.size()) {
            checkInterrupted();
            var bytes = file.readLine();
            long end = file.getFilePointer();
            if (bytes == null || end > attributes.size()) break;
            if (end == attributes.size()) {
              file.seek(end - 1);
              if (file.read() != '\n') break;
            }
            position = end;
            var text = new String(bytes.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
            var match = CLIENT_LEVEL.matcher(text);
            if (match.find()) level = Level.valueOf(match.group(1));
            else if (!text.isEmpty() && !Character.isWhitespace(text.charAt(0))
                && !text.startsWith("Caused by:")) level = null;
            if (minimum == null || level != null && level.ordinal() >= minimum.ordinal()) {
              lines.accept(new AttributedString(clean(text), level == null ? DEFAULT : level.style));
            }
          }
        }
      } catch (NoSuchFileException missing) {
        // The log can briefly disappear while it is being moved out of the way.
      }
    }
  }
}
