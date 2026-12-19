package org.integratedmodelling.cli;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.PrintWriter;
import java.io.Serializable;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import org.integratedmodelling.common.runtime.actors.AgentImpl;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.cli.CommandLine;
import org.integratedmodelling.klab.api.collections.DomainObject;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.runtime.Message;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.jline.utils.AttributedString;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ActorExecutionTest {

  @TempDir Path temp;

  private final UserScope user = mock(UserScope.class);
  private final ResourcesService resources = mock(ResourcesService.class);
  private final RuntimeService runtime = mock(RuntimeService.class);
  private final KActorsBehavior behavior = mock(KActorsBehavior.class);
  private final ActorExecution.LocalServices localServices =
      new ActorExecution.LocalServices(user, resources, runtime);
  private final StringWriter stdout = new StringWriter();
  private final StringWriter stderr = new StringWriter();
  private final java.util.List<AttributedString> progress = new java.util.ArrayList<>();
  private final ActorExecution execution =
      new ActorExecution(new PrintWriter(stdout, true), new PrintWriter(stderr, true), progress::add);

  @Test
  void parsesAFileOnceAndSubscribesBeforeStarting() throws Exception {
    var file = Files.writeString(temp.resolve("my script.kactors"), "script demo");
    when(behavior.getBehaviorType()).thenReturn(KActorsBehavior.Type.SCRIPT);
    when(behavior.getUrn()).thenReturn("demo");
    when(resources.parseAsset(file.toUri().toURL(), KActorsBehavior.class, user)).thenReturn(behavior);
    var agent = new FiniteAgent(null);
    when(runtime.createAgent(behavior, null, List.of(RuntimeAgent.CompilationOptions.DO_NOT_START), user))
        .thenReturn(agent);

    assertEquals("Completed demo", execution.run(line(file.toString()), false, () -> localServices));
    assertEquals("console\n", stdout.toString());
    assertTrue(progress.isEmpty());
    verify(resources).parseAsset(file.toUri().toURL(), KActorsBehavior.class, user);
    verify(runtime).createAgent(behavior, null, List.of(RuntimeAgent.CompilationOptions.DO_NOT_START), user);
    verifyNoMoreInteractions(resources, runtime);
    verifyNoInteractions(user);
    assertTrue(agent.disconnected);
  }

  @Test
  void retrievesASynchronizedTestOnceAndWritesTheFailedReport() throws Exception {
    var urn = "project/tests.example";
    var line = line(urn);
    line.getOptions().put("urn", true);
    var reportPath = temp.resolve("test report.json");
    line.getOptions().put("output", reportPath.toString());
    var running = DomainObject.create("urn", "verify", "name", "Verify region", "start", 1000L);
    var done = DomainObject.create("urn", "verify", "name", "Verify region", "start", 1000L,
        "end", 1015L, "outcome", false,
        DomainObject.create("type", "assertion", "description", "Expected two regions", "outcome", false));
    var second = DomainObject.create("urn", "count", "name", "Count cells", "start", 1005L,
        "end", 1020L, "outcome", true);
    var report = DomainObject.create("start", 995L, "end", 1025L,
        "tests", 2, "testsFinished", 2L, "testsFailed", 1L, "assertions", 2L,
        "assertionsFailed", 1L, done, second);
    FiniteAgent agent = new FiniteAgent(report) {
      @Override
      void sendProgress() {
        send(RuntimeAgent.TestMessageType.TEST_STARTED.constant(), running);
        assertEquals("RUN  verify (Verify region)", progress.getFirst().toString());
        send(RuntimeAgent.TestMessageType.TEST_FINISHED.constant(), done);
        assertEquals("FAIL  verify (Verify region)  0m 00.015s", progress.get(1).toString());
        assertTrue(progress.get(1).toAnsi().contains("\u001b["));
      }
    };
    when(behavior.getBehaviorType()).thenReturn(KActorsBehavior.Type.UNITTEST);
    when(resources.retrieve(urn, KActorsBehavior.class, user)).thenReturn(behavior);
    when(runtime.createAgent(behavior, null, List.of(RuntimeAgent.CompilationOptions.DO_NOT_START), user))
        .thenReturn(agent);

    var error = assertThrows(IllegalStateException.class,
        () -> execution.run(line, true, () -> localServices));
    assertEquals("Test case failed", error.getMessage());
    var saved = Utils.Json.parseObject(Files.readString(reportPath), DomainObject.class);
    assertEquals(2, saved.get("tests", 0));
    assertEquals(1, saved.get("testsFailed", 0));
    assertEquals(1, saved.get("assertionsFailed", 0));
    assertEquals(2, saved.getChildren().size());
    assertEquals("Expected two regions",
        saved.getChildren().getFirst().getChildren().getFirst().description());
    assertEquals(List.of(
        "RUN  verify (Verify region)",
        "FAIL  verify (Verify region)  0m 00.015s",
        "  Assertion  Expected two regions",
        "PASS  count (Count cells)  0m 00.015s",
        "FAIL  2/2 tests completed, 1 passed, 1 failed, 0 incomplete | 1/2 assertions passed, 1 failed | 0m 00.030s"),
        progress.stream().map(AttributedString::toString).toList());
    verify(resources).retrieve(urn, KActorsBehavior.class, user);
    verify(runtime).createAgent(behavior, null, List.of(RuntimeAgent.CompilationOptions.DO_NOT_START), user);
    verifyNoMoreInteractions(resources, runtime);
    verifyNoInteractions(user);
    assertTrue(agent.disconnected);
  }

  @Test
  void verboseShowsAssertionsOnceInReportOrderBeforeEachOutcome() {
    var line = line("project.tests");
    line.getOptions().put("verbose", true);
    var test = DomainObject.create("urn", "verify", "name", "Verify region", "start", 1000L,
        "end", 63456L, "outcome", false,
        DomainObject.create("type", "assertion", "urn", "inspector.viable(region)", "outcome", true),
        DomainObject.create("type", "console", "text", "already printed"),
        DomainObject.create("type", "assertion", "urn", "count == 2",
            "description", "Expected\ntwo regions", "outcome", false));
    var recovered = DomainObject.create("urn", "second", "name", "second", "start", 64000L,
        "end", 124000L, "outcome", true,
        DomainObject.create("type", "assertion", "description", "Complete", "outcome", true));
    var report = DomainObject.create("start", 1000L, "end", 391000L, "tests", 2,
        "testsFinished", 2, "testsFailed", 1, "assertions", 3, "assertionsFailed", 1, test, recovered);
    var agent = new FiniteAgent(report) {
      @Override void sendProgress() {
        send(RuntimeAgent.TestMessageType.TEST_STARTED.constant(), test);
        send(RuntimeAgent.TestMessageType.TEST_FINISHED.constant(), test);
        send(RuntimeAgent.TestMessageType.TEST_FINISHED.constant(), test);
      }
    };
    when(behavior.getBehaviorType()).thenReturn(KActorsBehavior.Type.UNITTEST);
    when(resources.retrieve("project.tests", KActorsBehavior.class, user)).thenReturn(behavior);
    when(runtime.createAgent(behavior, null, List.of(RuntimeAgent.CompilationOptions.DO_NOT_START), user))
        .thenReturn(agent);
    assertThrows(IllegalStateException.class, () -> execution.run(line, true, () -> localServices));
    assertEquals(List.of(
        "RUN  verify (Verify region)",
        "  PASS  inspector.viable(region)",
        "  FAIL  count == 2 (Expected two regions)",
        "FAIL  verify (Verify region)  1m 02.456s",
        "RUN  second",
        "  PASS  Complete",
        "PASS  second  1m 00.000s",
        "FAIL  2/2 tests completed, 1 passed, 1 failed, 0 incomplete | 2/3 assertions passed, 1 failed | 6m 30.000s"),
        progress.stream().map(AttributedString::toString).toList());
  }

  @Test
  void explicitExecutionTimeoutStopsAnUnfinishedTest() {
    var urn = "project.longTest";
    var line = line(urn);
    line.getOptions().put("timeout", 1);
    when(behavior.getBehaviorType()).thenReturn(KActorsBehavior.Type.UNITTEST);
    when(resources.retrieve(urn, KActorsBehavior.class, user)).thenReturn(behavior);
    var stopped = new java.util.concurrent.atomic.AtomicBoolean();
    var agent = new FiniteAgent(null) {
      @Override
      public boolean start(Object... arguments) {
        return true;
      }

      @Override
      public boolean stop() {
        stopped.set(true);
        return true;
      }
    };
    when(runtime.createAgent(behavior, null, List.of(RuntimeAgent.CompilationOptions.DO_NOT_START), user))
        .thenReturn(agent);

    var error = assertThrows(IllegalStateException.class,
        () -> execution.run(line, true, () -> localServices));
    assertTrue(error.getMessage().contains("did not complete within 1 second"));
    assertTrue(stopped.get());
  }

  @Test
  void rendersAgentDiagnosticsWithoutExposingTheNotificationObject() {
    var urn = "project.tests";
    when(behavior.getBehaviorType()).thenReturn(KActorsBehavior.Type.UNITTEST);
    when(resources.retrieve(urn, KActorsBehavior.class, user)).thenReturn(behavior);
    var agent = new AgentImpl();
    agent.getNotifications().add(Notification.warning("Compilation used the default profile"));
    agent.getNotifications().add(Notification.error("No suitable service for request of RuntimeService"));
    when(runtime.createAgent(behavior, null, List.of(RuntimeAgent.CompilationOptions.DO_NOT_START), user))
        .thenReturn(agent);

    var failure = assertThrows(IllegalStateException.class,
        () -> execution.run(line(urn), true, () -> localServices));
    assertEquals("Agent compilation failed", failure.getMessage());
    assertEquals(List.of("Warning: Compilation used the default profile"), stdout.toString().lines().toList());
    assertEquals(List.of("Error: No suitable service for request of RuntimeService"), stderr.toString().lines().toList());
  }

  @Test
  void failedCleanupReportsTheExceptionEvenWhenAllAssertionsPassed() {
    var feedback = new TerminalTestFeedback(progress::add, false);
    var test = DomainObject.create("urn", "verify", "start", 100L, "end", 150L,
        "outcome", false, "stacktrace", "IllegalStateException: could not close\r\n\tat test",
        DomainObject.create("type", "assertion", "outcome", true));
    feedback.accept(RuntimeAgent.TestMessageType.TEST_FINISHED.messageClass(), test);
    assertEquals(List.of("FAIL  verify  0m 00.050s", "  Exception  IllegalStateException: could not close"),
        progress.stream().map(Object::toString).toList());
  }

  @Test
  void successfulTestCaseReportsElapsedTimeAndKeepsPlainTextAvailable() {
    var feedback = new TerminalTestFeedback(progress::add, false);
    var test = DomainObject.create("urn", "verify", "start", 100L, "end", 150L, "outcome", true);
    feedback.accept(RuntimeAgent.TestMessageType.TEST_FINISHED.messageClass(), test);
    feedback.accept(RuntimeAgent.TestMessageType.TEST_FINISHED.messageClass(), test);
    var report = DomainObject.create("start", 90L, "end", 160L, "tests", 1,
        "testsFinished", 1L, "testsFailed", 0L, "assertions", 1L, "assertionsFailed", 0L, test);
    feedback.accept(RuntimeAgent.TestMessageType.TESTCASE_FINISHED.messageClass(), report);
    assertDoesNotThrow(() -> feedback.complete(null));
    assertEquals(2, progress.size());
    assertEquals("PASS  verify  0m 00.050s", progress.getFirst().toString());
    assertEquals("PASS  1/1 tests completed, 1 passed, 0 failed, 0 incomplete | "
        + "1/1 assertions passed, 0 failed | 0m 00.070s", progress.getLast().toString());
  }

  @Test
  void missingFinalReportMarksTheRunningTestIncomplete() {
    var feedback = new TerminalTestFeedback(progress::add, false);
    feedback.accept(RuntimeAgent.TestMessageType.TEST_STARTED.messageClass(),
        DomainObject.create("urn", "verify", "name", "Verify region", "start", 1000));
    var reportPath = temp.resolve("missing.json");
    var error = assertThrows(IllegalStateException.class, () -> feedback.complete(reportPath));
    assertEquals("The runtime did not return a test report", error.getMessage());
    assertFalse(Files.exists(reportPath));
    assertEquals("INCOMPLETE  verify (Verify region)", progress.get(1).toString());
    assertTrue(progress.getLast().toString().matches(
        "INCOMPLETE  0/1 reported tests completed \\| [0-9]+m [0-9]{2}\\.[0-9]{3}s"));
  }

  private CommandLine line(String source) {
    var line = new CommandLine();
    line.getParameters().add(source);
    line.setScopeSupplier(() -> fail("Finite execution must not use the CLI's selected scope"));
    return line;
  }

  private static class FiniteAgent extends AgentImpl {
    private final DomainObject report;
    private Consumer<Message> listener;
    private boolean disconnected;

    FiniteAgent(DomainObject report) {
      this.report = report;
      setViable(true);
      setMessagingConnected(true);
      setStartDeferred(true);
    }

    @Override
    public AutoCloseable addMessageListener(Consumer<Message> listener) {
      this.listener = listener;
      return () -> this.listener = null;
    }

    @Override
    public boolean start(Object... arguments) {
      assertNotNull(listener);
      send(RuntimeAgent.ConsoleMessageType.STDOUT.constant(), "console\n");
      sendProgress();
      if (report != null) send(RuntimeAgent.TestMessageType.TESTCASE_FINISHED.constant(), report);
      listener.accept(Message.create("agent", Message.MessageClass.AgentCommunication,
          Message.MessageType.AgentStopped));
      return true;
    }

    void sendProgress() {}

    void send(org.integratedmodelling.klab.api.collections.Constant type, Serializable payload) {
      listener.accept(Message.create("agent", Message.MessageClass.AgentCommunication,
          Message.MessageType.CustomAgentMessage, new RuntimeAgent.CustomMessage(type, payload)));
    }

    @Override
    public void disconnect() {
      disconnected = true;
    }
  }
}
