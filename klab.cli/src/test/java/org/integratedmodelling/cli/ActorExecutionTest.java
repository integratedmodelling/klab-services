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
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.cli.CommandLine;
import org.integratedmodelling.klab.api.collections.DomainObject;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.runtime.Message;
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
  private final ActorExecution execution =
      new ActorExecution(new PrintWriter(stdout, true), new PrintWriter(new StringWriter(), true));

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
    verify(resources).parseAsset(file.toUri().toURL(), KActorsBehavior.class, user);
    verify(runtime).createAgent(behavior, null, List.of(RuntimeAgent.CompilationOptions.DO_NOT_START), user);
    verifyNoMoreInteractions(resources, runtime);
    verifyNoInteractions(user);
    assertTrue(agent.disconnected);
  }

  @Test
  void retrievesASynchronizedTestOnceAndReportsAssertionFailure() {
    var urn = "project/tests.example";
    var line = line(urn);
    line.getOptions().put("urn", true);
    var report = DomainObject.create("tests", 1, "testsFinished", 1, "testsFailed", 1, "assertionsFailed", 1);
    var agent = new FiniteAgent(report);
    when(behavior.getBehaviorType()).thenReturn(KActorsBehavior.Type.UNITTEST);
    when(resources.retrieve(urn, KActorsBehavior.class, user)).thenReturn(behavior);
    when(runtime.createAgent(behavior, null, List.of(RuntimeAgent.CompilationOptions.DO_NOT_START), user))
        .thenReturn(agent);

    var error = assertThrows(IllegalStateException.class,
        () -> execution.run(line, true, () -> localServices));
    assertTrue(error.getMessage().contains("1 failed assertions"));
    verify(resources).retrieve(urn, KActorsBehavior.class, user);
    verify(runtime).createAgent(behavior, null, List.of(RuntimeAgent.CompilationOptions.DO_NOT_START), user);
    verifyNoMoreInteractions(resources, runtime);
    verifyNoInteractions(user);
    assertTrue(agent.disconnected);
  }

  private CommandLine line(String source) {
    var line = new CommandLine();
    line.getParameters().add(source);
    line.getOptions().put("timeout", 1);
    line.setScopeSupplier(() -> fail("Finite execution must not use the CLI's selected scope"));
    return line;
  }

  private static final class FiniteAgent extends AgentImpl {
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
      if (report != null) send(RuntimeAgent.TestMessageType.TESTCASE_FINISHED.constant(), report);
      listener.accept(Message.create("agent", Message.MessageClass.AgentCommunication,
          Message.MessageType.AgentStopped));
      return true;
    }

    private void send(org.integratedmodelling.klab.api.collections.Constant type, Serializable payload) {
      listener.accept(Message.create("agent", Message.MessageClass.AgentCommunication,
          Message.MessageType.CustomAgentMessage, new RuntimeAgent.CustomMessage(type, payload)));
    }

    @Override
    public void disconnect() {
      disconnected = true;
    }
  }
}
