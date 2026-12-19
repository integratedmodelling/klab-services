package org.integratedmodelling.cli;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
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
import org.jline.utils.AttributedString;

final class ActorExecution {

  record LocalServices(UserScope scope, ResourcesService resources, RuntimeService runtime) {}

  private final PrintWriter out;
  private final PrintWriter err;
  private final Consumer<AttributedString> progress;

  ActorExecution(PrintWriter out, PrintWriter err, Consumer<AttributedString> progress) {
    this.out = out;
    this.err = err;
    this.progress = progress;
  }

  Object run(CommandLine line, boolean testCase, Supplier<LocalServices> connect) {
    Integer timeout = line.getOptions().containsKey("timeout") ? TerminalSession.timeout(line) : null;
    var source = line.getParameters().getFirst();
    boolean file = line.getOptions().containsKey("file");
    boolean urn = line.getOptions().containsKey("urn");
    if (file && urn) throw TerminalSession.usage(line, "Choose either --file or --urn");
    file |= !urn && (source.endsWith(".kactors") || source.contains("/") || source.contains("\\"));
    var path = file ? Path.of(source) : null;
    if (path != null && !Files.isRegularFile(path)) {
      throw TerminalSession.usage(line, "Behavior file not found: " + path);
    }
    var reportPath = testCase ? reportPath(line) : null;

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
    var feedback = testCase
        ? new TerminalTestFeedback(progress, line.getOptions().containsKey("verbose")) : null;
    boolean completed = false;
    try {
      if (errors || !agent.isViable()) throw new IllegalStateException("Agent compilation failed");
      if (!agent.isMessagingConnected() || !agent.isStartDeferred()) {
        throw new IllegalStateException("The runtime did not establish deferred agent execution");
      }

      try (var listener = agent.addMessageListener(message -> receive(message, finished, feedback))) {
        agent.tell(new RuntimeAgent.CustomMessage(
            RuntimeAgent.ConsoleMessageType.CONSOLE_ATTACH.constant(), null));
        if (!agent.start()) throw new IllegalStateException("The runtime did not accept the agent start");
        if (timeout == null) {
          finished.get();
        } else {
          finished.get(timeout, TimeUnit.SECONDS);
        }
        completed = true;
      }
    } catch (TimeoutException failure) {
      if (feedback != null) feedback.incomplete();
      throw new IllegalStateException(
          "Behavior did not complete within " + timeout + (timeout == 1 ? " second" : " seconds"),
          failure);
    } catch (InterruptedException failure) {
      if (feedback != null) feedback.incomplete();
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Behavior execution interrupted", failure);
    } catch (ExecutionException failure) {
      if (feedback != null) feedback.incomplete();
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
    if (feedback != null) {
      feedback.complete(reportPath);
      return null;
    }
    return "Completed " + behavior.getUrn();
  }

  private static Path reportPath(CommandLine line) {
    var output = line.getOptions().get("output", String.class);
    if (output == null) return null;
    if (output.isEmpty()) throw TerminalSession.usage(line, "--output requires a file path");
    try {
      return Path.of(output);
    } catch (InvalidPathException failure) {
      throw TerminalSession.usage(line, "Invalid --output path: " + failure.getMessage());
    }
  }

  private boolean reportNotifications(java.util.Collection<Notification> notifications) {
    boolean errors = false;
    for (var notification : notifications) {
      if (notification.getLevel().severity >= Notification.Level.Error.severity) {
        err.println(TerminalRendering.render(notification));
        errors = true;
      } else {
        out.println(TerminalRendering.render(notification));
      }
    }
    return errors;
  }

  private void receive(Message message, CompletableFuture<Void> finished,
      TerminalTestFeedback feedback) {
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
        } else if (feedback != null && custom.payload() instanceof DomainObject result) {
          feedback.accept(type, result);
        }
      }
      default -> { }
    }
  }
}
