package org.integratedmodelling.cli;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.integratedmodelling.common.runtime.actors.AgentImpl;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.cli.CommandLine;
import org.integratedmodelling.klab.api.collections.DomainObject;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.runtime.Message;
import org.integratedmodelling.klab.api.services.runtime.Notification;

final class ActorExecution {

  record LocalServices(UserScope scope, ResourcesService resources, RuntimeService runtime) {}

  private final PrintWriter out;
  private final PrintWriter err;

  ActorExecution(PrintWriter out, PrintWriter err) {
    this.out = out;
    this.err = err;
  }

  Object run(CommandLine line, boolean testCase, Supplier<LocalServices> connect) {
    int timeout = TerminalSession.timeout(line);
    var source = line.getParameters().getFirst();
    boolean file = line.getOptions().containsKey("file");
    boolean urn = line.getOptions().containsKey("urn");
    if (file && urn) throw TerminalSession.usage(line, "Choose either --file or --urn");
    file |= !urn && (source.endsWith(".kactors") || source.contains("/") || source.contains("\\"));
    var path = file ? Path.of(source) : null;
    if (path != null && !Files.isRegularFile(path)) {
      throw TerminalSession.usage(line, "Behavior file not found: " + path);
    }

    var services = connect.get();
    var scope = services.scope();
    KActorsBehavior behavior;
    try {
      behavior = file
          ? services.resources().parseAsset(path.toUri().toURL(), KActorsBehavior.class, scope)
          : services.resources().retrieve(source, KActorsBehavior.class, scope);
    } catch (IOException failure) {
      throw new UncheckedIOException("Cannot read " + path, failure);
    }
    if (behavior == null) throw new IllegalStateException("Behavior unavailable: " + source);
    var expected = testCase ? KActorsBehavior.Type.UNITTEST : KActorsBehavior.Type.SCRIPT;
    if (behavior.getBehaviorType() != expected) {
      throw TerminalSession.usage(line, source + " has type " + behavior.getBehaviorType()
          + ", expected " + expected);
    }
    if (reportNotifications(behavior.getNotifications())) {
      throw new IllegalStateException("Behavior has source errors: " + source);
    }

    var created = services.runtime().createAgent(behavior, null,
        List.of(RuntimeAgent.CompilationOptions.DO_NOT_START), scope);
    if (created == null) throw new IllegalStateException("The runtime did not return an agent");
    boolean errors = reportNotifications(created.getNotifications());
    if (!(created instanceof AgentImpl agent)) {
      throw new IllegalStateException("The runtime did not return a message-capable agent");
    }

    var finished = new CompletableFuture<Void>();
    var report = new AtomicReference<DomainObject>();
    boolean completed = false;
    try {
      if (errors || !agent.isViable()) throw new IllegalStateException("Agent compilation failed");
      if (!agent.isMessagingConnected() || !agent.isStartDeferred()) {
        throw new IllegalStateException("The runtime did not establish deferred agent execution");
      }

      try (var listener = agent.addMessageListener(message -> receive(message, finished, report))) {
        agent.tell(new RuntimeAgent.CustomMessage(
            RuntimeAgent.ConsoleMessageType.CONSOLE_ATTACH.constant(), null));
        if (!agent.start()) throw new IllegalStateException("The runtime did not accept the agent start");
        finished.get(timeout, TimeUnit.SECONDS);
        completed = true;
      }
    } catch (TimeoutException failure) {
      throw new IllegalStateException("Behavior did not complete within " + timeout + " seconds", failure);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Behavior execution interrupted", failure);
    } catch (ExecutionException failure) {
      throw new IllegalStateException(failure.getCause().getMessage(), failure.getCause());
    } catch (Exception failure) {
      throw new IllegalStateException(failure.getMessage(), failure);
    } finally {
      try {
        if (!completed && agent.isMessagingConnected()) agent.stop();
      } finally {
        agent.disconnect();
      }
    }
    return testCase ? reviewReport(report.get()) : "Completed " + behavior.getUrn();
  }

  private boolean reportNotifications(java.util.Collection<Notification> notifications) {
    boolean errors = false;
    for (var notification : notifications) {
      if (notification.getLevel().severity >= Notification.Level.Error.severity) {
        err.println(notification);
        errors = true;
      } else {
        out.println(notification);
      }
    }
    return errors;
  }

  private void receive(Message message, CompletableFuture<Void> finished,
      AtomicReference<DomainObject> report) {
    switch (message.getMessageType()) {
      case AgentFailed -> {
        var status = message.getPayload(RuntimeAgent.Status.class);
        finished.completeExceptionally(new IllegalStateException(
            status == null || status.detail() == null ? "Agent execution failed" : status.detail()));
      }
      case AgentStopped -> finished.complete(null);
      case CustomAgentMessage -> {
        var custom = message.getPayload(RuntimeAgent.CustomMessage.class);
        if (custom == null || custom.type() == null) return;
        var type = custom.type().getValue();
        if (RuntimeAgent.ConsoleMessageType.STDOUT.name().equals(type)) {
          out.print(custom.payload());
          out.flush();
        } else if (RuntimeAgent.ConsoleMessageType.STDERR.name().equals(type)) {
          err.print(custom.payload());
          err.flush();
        } else if (RuntimeAgent.TestMessageType.TESTCASE_FINISHED.messageClass().equals(type)
            && custom.payload() instanceof DomainObject result) {
          report.set(result);
        }
      }
      default -> { }
    }
  }

  private String reviewReport(DomainObject result) {
    if (result == null) throw new IllegalStateException("The runtime did not return a test report");
    int tests = result.get("tests", 0);
    int completed = result.get("testsFinished", 0);
    int failed = result.get("testsFailed", 0);
    int failedAssertions = result.get("assertionsFailed", 0);
    String summary = "%d/%d tests completed, %d failed, %d failed assertions"
        .formatted(completed, tests, failed, failedAssertions);
    if (completed != tests || failed != 0 || failedAssertions != 0) {
      for (var test : result.getChildren()) {
        if (!test.get("outcome", false)) err.println(test);
      }
      throw new IllegalStateException(summary);
    }
    return summary;
  }
}
