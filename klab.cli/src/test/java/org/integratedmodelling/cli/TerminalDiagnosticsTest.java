package org.integratedmodelling.cli;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.integratedmodelling.klab.api.identities.Federation;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.engine.distribution.Stack;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.logging.LogPage;
import org.integratedmodelling.klab.api.services.logging.LogQuery;
import org.integratedmodelling.klab.api.services.logging.LogRecord;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStyle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TerminalDiagnosticsTest {

  @TempDir Path temp;

  @Test
  void statusUsesTheRegisteredScopeAndCachedServiceState() {
    var user = mock(UserScope.class);
    var identity = mock(UserIdentity.class);
    when(user.getUser()).thenReturn(identity);
    when(identity.getUsername()).thenReturn("operator");
    when(identity.isAuthenticated()).thenReturn(true);
    var context = mock(ContextScope.class);
    when(context.getType()).thenReturn(Scope.Type.CONTEXT);
    when(context.getName()).thenReturn("Test twin");
    when(context.getId()).thenReturn("twin-id");
    when(context.getHostServiceId()).thenReturn("runtime-id");
    when(context.isConnected()).thenReturn(true);
    var focus = mock(Observation.class);
    when(focus.getName()).thenReturn("Focus");
    when(focus.getId()).thenReturn(21L);
    when(context.getContextObservation()).thenReturn(focus);
    var service = mock(ResourcesService.class);
    var health = mock(KlabService.ServiceStatus.class);
    when(service.status()).thenReturn(health);
    when(health.isOperational()).thenReturn(true);
    when(service.isLocal()).thenReturn(true);
    when(service.serviceId()).thenReturn("resource-id");
    when(service.serviceName()).thenReturn("Research Resources");

    var view = TerminalStatus.render(user, new Federation("fixture", null),
        List.of(context), context, List.of(service), TerminalStackStatus.unavailable(),
        "k.LAB LSP language server");
    var text = view.toString();
    assertTrue(text.contains("authenticated  operator  federation fixture"));
    assertTrue(text.contains("Test twin [twin-id]"));
    assertTrue(text.contains("Focus [21]"));
    assertTrue(text.contains("messaging connected"));
    assertTrue(text.contains("RESOURCES  local  operational"));
    assertTrue(text.contains("Local processes k.LAB LSP language server"));
    assertFalse(text.contains("\u001b"));
    assertTrue(view.toAnsi().contains("\u001b["));
    verify(service).status();
    assertTrue(text.contains("Research Resources"));
    assertFalse(text.contains("resource-id"));
    assertFalse(text.contains("runtime-id"));
    verify(service).serviceName();
    verify(user, never()).getActiveSessions();
  }

  @Test
  void reportsMissingStackInRedAndUsesTheRunningBuildForUpdateChecks() {
    var stack = mock(Stack.class);
    when(stack.tags()).thenReturn(List.of());
    var missing = TerminalStackStatus.inspect(stack, null, null);
    assertTrue(missing.notice());
    assertTrue(missing.line().toString().contains("No local k.LAB stack installed"));
    assertEquals(AttributedStyle.DEFAULT.foreground(AttributedStyle.RED), missing.line().styleAt(0));

    var version = Version.create("1.2.3");
    var running = Stack.Tag.of(version, "master", "100", true, false);
    var selected = Stack.Tag.of(version, "master", "200", true, false);
    var otherRelease = Stack.Tag.of(version, "develop", "300", false, false);
    var orphan = Stack.Tag.of(version, "master", "400", true, true);
    when(stack.tags()).thenReturn(List.of(orphan, selected, running, otherRelease));
    var outdated = TerminalStackStatus.inspect(stack, selected, running);
    assertTrue(outdated.notice());
    assertEquals("1.2.3/master/100 (running)  Update available: 1.2.3/master/200",
        outdated.line().toString());
    assertEquals(AttributedStyle.DEFAULT.foreground(AttributedStyle.YELLOW), outdated.line().styleAt(0));

    var current = TerminalStackStatus.inspect(stack, selected, null);
    assertFalse(current.notice());
    assertEquals("1.2.3/master/200 (selected)", current.line().toString());
  }

  @Test
  void clientHistoryFiltersSeverityAndLimitsOutputWithUtf8() throws Exception {
    var path = Files.writeString(temp.resolve("cli.log"), """
        [main] DEBUG library - ignored
        [main] WARN library - first
        ERROR: café
          at frame
        INFO: ignored
        """);
    var output = new ArrayList<AttributedString>();
    new TerminalLogs(output::add).client(path, 2, TerminalLogs.Level.WARN, false);
    assertEquals(List.of("ERROR: café", "  at frame"), output.stream().map(Object::toString).toList());
    assertTrue(output.getFirst().toAnsi().contains("\u001b["));
  }

  @Test
  void serviceHistoryUsesStableFiltersAndOnlyPrintsRecentRecords() throws Exception {
    var output = new ArrayList<AttributedString>();
    var requests = new ArrayList<LogQuery>();
    new TerminalLogs(output::add).service(query -> {
      requests.add(query);
      return query.cursor() == null
          ? page("next", false, record("1", "older"))
          : page("finished", true, record("2", "latest"));
    }, 1, TerminalLogs.Level.WARN, false);
    assertEquals(List.of("latest"), output.stream()
        .map(line -> line.toString().substring(line.toString().lastIndexOf(' ') + 1)).toList());
    assertEquals(List.of("WARN", "WARN"), requests.stream().map(LogQuery::minLevel).toList());
    assertEquals("next", requests.getLast().cursor());
    assertTrue(requests.stream().noneMatch(LogQuery::follow));
  }

  @Test
  void serviceFollowAdvancesOnlyAtSnapshotBoundaryAndDeduplicatesPartials() {
    var output = new ArrayList<AttributedString>();
    var requests = new ArrayList<LogQuery>();
    var first = record("1", "first");
    var second = record("2", "second");
    assertThrows(InterruptedException.class, () -> new TerminalLogs(output::add).service(query -> {
      requests.add(query);
      return switch (requests.size()) {
        case 1 -> page("next", true, first);
        case 2 -> page("next-batch", false, first, second);
        default -> {
          Thread.currentThread().interrupt();
          yield page("done", true, second);
        }
      };
    }, 5, null, true));
    assertEquals(2, output.size());
    assertEquals(List.of(false, true, false), requests.stream().map(LogQuery::follow).toList());
  }

  private static LogPage page(String cursor, boolean caughtUp, LogRecord... records) {
    return new LogPage("fixture", "UTC", List.of(records), cursor, caughtUp, 256, 0, "redacted");
  }

  private static LogRecord record(String id, String message) {
    return new LogRecord(id, "2026-01-01T00:00:00Z", "WARN", "fixture", message, "", Map.of(), true, false);
  }
}
