package org.integratedmodelling.cli;

import static org.jline.utils.AttributedStyle.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.actors.RuntimeAgent.TestMessageType;
import org.integratedmodelling.klab.api.collections.DomainObject;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;

/** Render test lifecycle messages as they arrive, then reconcile them against the final report. */
final class TerminalTestFeedback {
  private record TestKey(String action, long start) {}
  private record TestProgress(String name, boolean finished) {}

  private final Consumer<AttributedString> output;
  private final boolean verbose;
  private final Map<TestKey, TestProgress> tests = new LinkedHashMap<>();
  private final long started = System.nanoTime();
  private DomainObject report;
  private boolean closed;

  TerminalTestFeedback(Consumer<AttributedString> output, boolean verbose) {
    this.output = output;
    this.verbose = verbose;
  }

  synchronized void accept(String type, DomainObject payload) {
    if (closed) return;
    if (TestMessageType.TEST_STARTED.messageClass().equals(type)) {
      var name = name(payload);
      if (tests.putIfAbsent(key(payload), new TestProgress(name, false)) == null) {
        print("RUN", CYAN, name);
      }
    } else if (TestMessageType.TEST_FINISHED.messageClass().equals(type)) {
      finished(payload);
    } else if (TestMessageType.TESTCASE_FINISHED.messageClass().equals(type)) {
      report = payload;
    }
  }

  private void finished(DomainObject test) {
    var name = name(test);
    var previous = tests.put(key(test), new TestProgress(name, true));
    if (previous != null && previous.finished()) return;
    boolean passed = test.get("outcome", false);
    if (verbose && previous == null) print("RUN", CYAN, name);
    DomainObject firstFailure = null;
    if (verbose || !passed) {
      for (var child : test.getChildren()) {
        if (!"assertion".equals(child.type())) continue;
        boolean success = child.get("outcome", false);
        if (!success && firstFailure == null) firstFailure = child;
        if (verbose) {
          print(success ? "  PASS" : "  FAIL", success ? GREEN : RED, assertionText(child));
        } else if (!success) {
          break;
        }
      }
    }
    print(passed ? "PASS" : "FAIL", passed ? GREEN : RED,
        name + "  " + duration(test));
    if (passed) return;
    if (firstFailure != null) {
      if (!verbose) print("  Assertion", RED, assertionText(firstFailure));
    } else {
      Objects.toString(test.get("stacktrace"), "").lines()
          .filter(line -> !line.isBlank()).findFirst()
          .ifPresent(line -> print("  Exception", RED, safeText(line)));
    }
  }

  synchronized void complete(Path reportPath) {
    if (report == null) {
      incomplete();
      throw new IllegalStateException("The runtime did not return a test report");
    }
    closed = true;
    for (var test : report.getChildren()) {
      if (test.get("end") != null) {
        finished(test);
      } else {
        tests.putIfAbsent(key(test), new TestProgress(name(test), false));
      }
    }
    printIncompleteTests();
    long total = count(report, "tests");
    long completed = count(report, "testsFinished");
    long failed = count(report, "testsFailed");
    long assertions = count(report, "assertions");
    long failedAssertions = count(report, "assertionsFailed");
    boolean incomplete = completed != total;
    boolean passed = !incomplete && failed == 0 && failedAssertions == 0;
    print(passed ? "PASS" : incomplete ? "INCOMPLETE" : "FAIL",
        passed ? GREEN : incomplete ? YELLOW : RED,
        "%d/%d tests completed, %d passed, %d failed, %d incomplete | "
            .formatted(completed, total, completed - failed, failed, Math.max(0, total - completed))
            + "%d/%d assertions passed, %d failed | %s"
                .formatted(assertions - failedAssertions, assertions, failedAssertions, duration(report)));
    if (reportPath != null) {
      try {
        Files.writeString(reportPath, Utils.Json.asString(report));
      } catch (IOException failure) {
        throw new UncheckedIOException("Cannot write test report to " + reportPath + ": "
            + failure.getMessage(), failure);
      }
    }
    if (!passed) {
      throw new IllegalStateException(incomplete ? "Test case did not complete" : "Test case failed");
    }
  }

  synchronized void incomplete() {
    closed = true;
    printIncompleteTests();
    long complete = tests.values().stream().filter(TestProgress::finished).count();
    var elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    print("INCOMPLETE", YELLOW, "%d/%d reported tests completed | %s"
        .formatted(complete, tests.size(), duration(elapsed)));
  }

  private void printIncompleteTests() {
    for (var test : tests.values()) {
      if (!test.finished()) print("INCOMPLETE", YELLOW, test.name());
    }
  }

  private static TestKey key(DomainObject test) {
    return new TestKey(Objects.toString(test.urn(), name(test)), count(test, "start"));
  }

  private static String name(DomainObject test) {
    return label(test.urn(), test.name(), "Unnamed test");
  }

  private static String assertionText(DomainObject assertion) {
    return label(assertion.urn(), assertion.description(), "Assertion");
  }

  private static String label(String source, String description, String fallback) {
    if (source == null || source.isBlank()) return safeText(Objects.toString(description, fallback));
    return safeText(description == null || description.isBlank() || source.equals(description)
        ? source : source + " (" + description + ")");
  }

  private static String safeText(String text) {
    return text.replaceAll("[\\p{Cntrl}\\u0080-\\u009f]", " ");
  }

  private static long count(DomainObject object, String field) {
    return object.get(field) instanceof Number number ? number.longValue() : 0;
  }

  private static String duration(DomainObject object) {
    long start = count(object, "start");
    long end = count(object, "end");
    return start > 0 && end >= start ? duration(end - start) : "duration unavailable";
  }

  private static String duration(long millis) {
    return String.format(Locale.ROOT, "%dm %02d.%03ds", millis / 60_000, millis / 1000 % 60,
        millis % 1000);
  }

  private void print(String status, int color, String detail) {
    output.accept(new AttributedStringBuilder().append(status, DEFAULT.foreground(color))
        .append("  ").append(detail).toAttributedString());
  }
}
