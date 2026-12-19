package org.integratedmodelling.cli;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.integratedmodelling.common.commandline.KlabCommandLine;
import org.integratedmodelling.common.configuration.CommonConfiguration;
import org.integratedmodelling.common.distribution.LocalInstanceImpl;
import org.integratedmodelling.common.distribution.StackImpl;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.services.client.BaseServiceClient;
import org.integratedmodelling.common.services.client.RuntimeClient;
import org.integratedmodelling.common.services.client.engine.EngineImpl;
import org.integratedmodelling.common.services.client.engine.ServiceMonitor;
import org.integratedmodelling.common.services.client.engine.SettingsImpl;
import org.integratedmodelling.common.services.client.scope.ClientScopeManager;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.cli.Command;
import org.integratedmodelling.klab.api.cli.CommandLine;
import org.integratedmodelling.klab.api.collections.Constant;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.configuration.Settings;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.engine.distribution.Distribution;
import org.integratedmodelling.klab.api.engine.distribution.LocalInstance;
import org.integratedmodelling.klab.api.engine.distribution.Stack;
import org.integratedmodelling.klab.api.exceptions.KlabCommandLineError;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.jline.terminal.Terminal;
import org.jline.utils.AttributedString;

final class TerminalSession implements AutoCloseable {
  private static final long STACK_CATALOG_MAX_AGE = TimeUnit.MINUTES.toNanos(1);
  private final PrintWriter out;
  private final PrintWriter err;
  private final boolean skipAuthentication;
  private final boolean color;
  private EngineImpl engine;
  private Terminal terminal;
  private ContextScope context;
  private CompletableFuture<Stack> stackCatalog;
  private long stackCatalogLoadedAt;

  TerminalSession(PrintWriter out, PrintWriter err, boolean skipAuthentication, boolean color) {
    this.out = out;
    this.err = err;
    this.skipAuthentication = skipAuthentication;
    this.color = color;
  }

  PrintWriter out() {
    return out;
  }

  PrintWriter err() {
    return err;
  }

  private EngineImpl engine() {
    return engine(skipAuthentication);
  }

  private EngineImpl engine(boolean skip) {
    if (engine == null) {
      // Read-only commands should not implicitly launch local infrastructure.
      initializeConfiguration();
      engine = new EngineImpl(null, null, false);
    }
    if (engine.getUser() == null) engine.bootCli(skip);
    return engine;
  }

  private static void initializeConfiguration() {
    if (Klab.INSTANCE.getConfiguration() == null) {
      Klab.INSTANCE.setConfiguration(new CommonConfiguration());
    }
  }

  private Settings stackSettings() {
    initializeConfiguration();
    return SettingsImpl.forEngine();
  }

  private void changeStack(Settings settings, Runnable operation) {
    var runDirectory = settings.get(Setting.RUN_DIRECTORY, File.class);
    withLifecycleLock(runDirectory.toPath(), System.nanoTime() + TimeUnit.SECONDS.toNanos(60), () -> {
      try {
        var running = LocalInstanceImpl.runningServices(runDirectory);
        if (!running.isEmpty()) {
          boolean languageServer = running.contains(Distribution.Product.Type.LANGUAGE_SERVER);
          var guidance = languageServer
              ? "Close Modeler before changing the distribution."
              : "Run services stop before changing the distribution.";
          if (languageServer && running.size() > 1) {
            guidance += " Run services stop for the remaining services.";
          }
          throw new IllegalStateException(guidance + " Still running: " + processNames(running) + ".");
        }
        if (engine != null && !engine.areLocalServicesStopped()) {
          throw new IllegalStateException("Stop local stack services before changing the distribution");
        }
      } catch (IOException failure) {
        throw new UncheckedIOException("Cannot check local service processes", failure);
      }
      try {
        operation.run();
      } finally {
        stackCatalog = null;
        if (engine != null) {
          engine.invalidateCliStack();
        }
      }
    });
  }

  UserScope scope() {
    return context == null ? engine().getUser() : context;
  }

  void startInteractive() {
    showStackNotice(initializeForStatus());
  }

  void attachTerminal(Terminal terminal) {
    this.terminal = terminal;
  }

  void print(AttributedString line) {
    boolean useColor = terminal == null ? color : System.getenv("NO_COLOR") == null;
    out.println(!useColor ? line.toString() : terminal == null ? line.toAnsi() : line.toAnsi(terminal));
  }

  private EngineImpl initializeForStatus() {
    try {
      return engine();
    } catch (RuntimeException failure) {
      Logging.INSTANCE.error("CLI engine startup failed", failure);
      return engine;
    }
  }

  private Object status(CommandLine line) {
    arguments(line, 0, "?");
    var client = initializeForStatus();
    var monitor = client == null ? null : client.getServiceMonitor();
    return TerminalStatus.render(client == null ? null : client.getUser(),
        client == null ? null : client.getFederation(),
        client == null ? List.of() : ClientScopeManager.INSTANCE.registeredScopes(client),
        context,
        monitor == null ? List.of() : monitor.getAllServices(KlabService.class),
        stackStatus(client), localProcessStatus());
  }

  private String localProcessStatus() {
    try {
      var runDirectory = stackSettings().get(Setting.RUN_DIRECTORY, File.class);
      var running = LocalInstanceImpl.runningServices(runDirectory);
      return running.isEmpty() ? "none" : processNames(running);
    } catch (IOException | RuntimeException failure) {
      Logging.INSTANCE.warn("Could not check local stack processes", failure);
      return "unavailable";
    }
  }

  private static String processNames(Set<Distribution.Product.Type> running) {
    return running.stream().map(Distribution.Product.Type::getName).collect(Collectors.joining(", "));
  }

  private TerminalStackStatus stackStatus(EngineImpl client) {
    try {
      var settings = stackSettings();
      var user = client == null ? null : client.getUser();
      var catalog = user == null || user.getUser().isAnonymous()
          ? StackImpl.installed("klab", settings)
          : stackCatalogWithUpdates(settings);
      var monitor = client == null ? null : client.getServiceMonitor();
      var running = monitor == null ? null : ServiceMonitor.PRIMARY_TYPES.stream()
          .map(monitor::getServiceInstance)
          .filter(instance -> instance != null && instance.isAlive())
          .map(LocalInstance::getTag)
          .filter(tag -> tag != null)
          .findFirst().orElse(null);
      var selected = EngineImpl.selectInstalledDistributionTag(catalog, settings,
          settings.get(Setting.CURRENT_DISTRIBUTION_TAG, String.class),
          () -> user != null && client.hasDeveloperGroup());
      return TerminalStackStatus.inspect(catalog, selected, running);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return TerminalStackStatus.unavailable();
    } catch (RuntimeException failure) {
      Logging.INSTANCE.warn("Could not check the local k.LAB stack", failure);
      return TerminalStackStatus.unavailable();
    }
  }

  private Stack stackCatalogWithUpdates(Settings settings) throws InterruptedException {
    if (stackCatalog == null || (stackCatalog.isDone()
        && System.nanoTime() - stackCatalogLoadedAt >= STACK_CATALOG_MAX_AGE)) {
      stackCatalog = CompletableFuture.supplyAsync(
          () -> Stack.of("klab", settings), Thread::startVirtualThread);
      stackCatalogLoadedAt = System.nanoTime();
    }
    try {
      return stackCatalog.get(5, TimeUnit.SECONDS);
    } catch (ExecutionException | TimeoutException failure) {
      return StackImpl.installed("klab", settings);
    }
  }

  private void showStackNotice(EngineImpl client) {
    var status = stackStatus(client);
    if (status.notice()) {
      print(status.line());
    }
  }

  private List<BaseServiceClient> serviceClients() {
    var monitor = engine().getServiceMonitor();
    if (monitor == null) throw new IllegalStateException("Service discovery is unavailable");
    return monitor.getAllServices(BaseServiceClient.class);
  }

  private BaseServiceClient logService(String selection, boolean local, CommandLine line) {
    var available = TerminalServiceDirectory.available(serviceClients(), service -> service.isLocal() == local);
    var matches = available.stream().filter(entry -> selection.equals(entry.name())).toList();
    if (matches.isEmpty()) {
      // Preserve the category shorthand when it identifies a single service.
      matches = available.stream().filter(entry ->
          TerminalServiceDirectory.type(entry.client()).equalsIgnoreCase(selection)).toList();
    }
    if (matches.size() == 1) return (BaseServiceClient) matches.getFirst().client();
    if (matches.isEmpty()) {
      return (BaseServiceClient) TerminalServiceCommands.named(available, selection, line).client();
    }
    throw usage(line, "More than one service matches. Select an advertised service name from ?");
  }

  private Object logs(CommandLine line) {
    arguments(line, 0, "log [--local SERVICE_NAME | --remote SERVICE_NAME] [--level LEVEL] [--lines N] [--follow]");
    String local = line.getOptions().get("local", String.class);
    String remote = line.getOptions().get("remote", String.class);
    if (local != null && remote != null) throw usage(line, "Choose either --local or --remote");
    int lines = line.getOptions().get("lines", Integer.class);
    if (lines < 1 || lines > 1000) throw usage(line, "--lines must be between 1 and 1000");
    var level = TerminalLogs.Level.parse(line);
    boolean follow = line.getOptions().containsKey("follow");
    var logs = new TerminalLogs(this::print);
    var thread = Thread.currentThread();
    var previous = follow && terminal != null
        ? terminal.handle(Terminal.Signal.INT, ignored -> thread.interrupt()) : null;
    try {
      if (local == null && remote == null) {
        logs.client(KlabCLI.logFile(), lines, level, follow);
      } else {
        var service = logService(local == null ? remote : local, local != null, line);
        logs.service(service::queryLogs, lines, level, follow);
      }
    } catch (InterruptedException cancelled) {
      // Ctrl+C ends the log command and returns to the shell.
    } catch (RuntimeException failure) {
      if (!Thread.interrupted()) throw failure;
    } catch (IOException failure) {
      throw new UncheckedIOException("Cannot read the CLI diagnostic log", failure);
    } finally {
      if (previous != null) terminal.handle(Terminal.Signal.INT, previous);
    }
    return null;
  }

  String prompt() {
    return context == null ? "k.LAB> " : context.getName() + "> ";
  }

  void register(KlabCommandLine cli) {
    TerminalStatistics.register(cli);
    new TerminalServiceCommands(this::serviceClients, TerminalServiceCommands::openBrowser).register(cli);
    cli.command("project", "Projects", "Create a project in Resources")
        .subCommand("create", "Create project", "Generate a standard digital twin project")
        .option("digital-twin", null, "Run the digital twin project builder", "Digital twin project")
        .option("service", null, "Select a local Resources service by name", "Resources name", String.class, null)
        .handler(line -> {
          arguments(line, 0, "project create --digital-twin [--service NAME]");
          if (!line.getOptions().containsKey("digital-twin") || !line.isInteractive())
            throw usage(line, "Use project create --digital-twin in an interactive terminal.");
          var engine = engine();
          var user = engine.getUser();
          var suppliers = TerminalServiceDirectory.available(serviceClients(),
              service -> service instanceof ResourcesService && service.isLocal());
          var name = line.getOptions().get("service", String.class);
          if (name == null && suppliers.size() != 1)
            throw usage(line, "Select a local Resources service with --service. Available: "
                + suppliers.stream().map(TerminalServiceDirectory.Entry::name).toList());
          var resources = (BaseServiceClient) (name == null ? suppliers.getFirst().client()
              : TerminalServiceCommands.named(suppliers, name, line).client());
          var topology = BaseServiceClient.scopeNotification(user,
              engine.getServiceMonitor().getAllServices(KlabService.class));
          if (!resources.notifyScope(topology, user))
            throw new IllegalStateException("Resources could not establish service routing.");
          return TerminalTwinProjectBuilder.create((ResourcesService) resources, user, line::ask, out::println);
        }).parent()
        .build();
    new TerminalStackCommands(this::stackSettings, this::changeStack,
        () -> engine().hasDeveloperGroup(), out::println).register(cli);
    cli.command("?", "Current status", "Show authentication, scopes, observation focus and services")
        .handler(this::status).build();
    cli.command("log", "Show diagnostics", "Show or follow the client log or an administrative service log")
        .option("local", null, "Select a local service by name or type", "Local service", String.class, null)
        .option("remote", null, "Select a remote service by name or type", "Remote service", String.class, null)
        .option("level", "l", "Minimum level (TRACE, DEBUG, INFO, WARN, or ERROR)", "Minimum level", String.class, null)
        .option("lines", "n", "Number of recent lines or service records", "History size", Integer.class, 50)
        .option("follow", "f", "Continue printing new records until interrupted", "Follow")
        .handler(this::logs).build();
    cli.command("services", "Local services", "Start, stop or report on local services")
        .handler(this::serviceStatus)
        .subCommand("status", "Service status", "Report availability of local service endpoints")
        .handler(this::serviceStatus).parent()
        .subCommand("start", "Start services", "Start the installed stack and wait for operational endpoints")
        .option("timeout", "t", "Maximum wait in seconds", "Timeout", Integer.class, 120)
        .handler(this::startServices).parent()
        .subCommand("stop", "Stop services", "Stop local services and wait for shutdown")
        .option("timeout", "t", "Maximum wait in seconds", "Timeout", Integer.class, 60)
        .handler(this::stopServices).parent()
        .build();

    cli.command("auth", "Authentication", "Authenticate with the active certificate or manage installed certificates")
        .subCommand("login", "Certificate login", "Authenticate with the active certificate")
        .handler(line -> identity(line, true)).parent()
        .subCommand("who", "Current user", "Show the current user")
        .handler(line -> identity(line, false)).parent()
        .subCommand("list", "Installed identities", "List identities in the certificate catalog")
        .handler(line -> {
          arguments(line, 0, "auth list");
          return engine().getCertificateUsers();
        }).parent()
        .subCommand("install", "Install a certificate", "Install and authenticate with a certificate file")
        .option("confirm", null, "Ask before installing the certificate", "Confirm installation")
        .handler(this::installCertificate).parent()
        .subCommand("use", "Switch identity", "Switch to an installed certificate by username")
        .handler(line -> {
          arguments(line, 1, "auth use USERNAME");
          return changeIdentity(client -> client.switchCertificateUser(line.getParameters().getFirst()));
        }).parent()
        .build();

    cli.command("state", "Shell state", "Read or change values held for the life of this shell")
        .subCommand("list", "List shell values", "Show all shell values")
        .handler(line -> {
          arguments(line, 0, "state list");
          return new TreeMap<>(line.getState());
        }).parent()
        .subCommand("set", "Set a shell value", "Set NAME VALUE, or prompt for VALUE with --prompt NAME")
        .option("prompt", "p", "Read the value interactively", "Prompt for the value")
        .handler(line -> {
          boolean prompt = line.getOptions().containsKey("prompt");
          arguments(line, prompt ? 1 : 2, "state set NAME VALUE | state set --prompt NAME");
          var name = line.getParameters().getFirst();
          var value = prompt ? line.ask(name + "> ") : line.getParameters().get(1);
          line.getState().put(name, value);
          return null;
        }).parent()
        .subCommand("get", "Get a shell value", "Print the value of NAME")
        .handler(line -> {
          arguments(line, 1, "state get NAME");
          var name = line.getParameters().getFirst();
          if (!line.getState().containsKey(name)) throw usage(line, "Unknown shell value: " + name);
          return line.getState().get(name);
        }).parent()
        .subCommand("unset", "Remove a shell value", "Remove NAME from the shell state")
        .handler(line -> {
          arguments(line, 1, "state unset NAME");
          line.getState().remove(line.getParameters().getFirst());
          return null;
        }).parent()
        .build();

    cli.command("scope", "Execution scope", "Select, inspect or communicate with a digital twin")
        .handler(this::scopeStatus)
        .subCommand("show", "Current scope", "Show the user, twin and observation selected in this shell")
        .handler(this::scopeStatus).parent()
        .subCommand("list", "List contexts", "List contexts visible on the selected runtime")
        .handler(line -> {
          arguments(line, 0, "scope list");
          var current = scope();
          return current.getService(RuntimeService.class).getContextInfo(current).stream()
              .map(info -> info.getConfiguration().getName() + " [" + info.getConfiguration().getId() + "]")
              .toList();
        }).parent()
        .subCommand("connect", "Connect to a twin", "Select a digital twin by URL for subsequent commands")
        .handler(line -> {
          arguments(line, 1, "scope connect URL");
          try {
            var url = URI.create(line.getParameters().getFirst()).toURL();
            return select(engine().getUser().connect(url));
          } catch (java.net.MalformedURLException failure) {
            throw usage(line, "A digital twin URL is required");
          }
        }).parent()
        .subCommand("create", "Create a twin", "Create a digital twin on the selected runtime")
        .handler(line -> {
          arguments(line, 1, "scope create NAME");
          var user = engine().getUser();
          var runtime = user.getService(RuntimeService.class);
          var configuration = DigitalTwin.Configuration.builder()
              .name(line.getParameters().getFirst())
              .serverUrl(runtime.getUrl())
              .serviceId(runtime.serviceId())
              .accessRights(ResourcePrivileges.create(user))
              .persistence(Persistence.IDLE_TIMEOUT)
              .build();
          return select(user.getUserSession(runtime).createContext(configuration));
        }).parent()
        .subCommand("deploy", "Deploy a twin", "Initialize a twin from a project folder, project URN, or Git URL")
        .option("service", null, "Select a Runtime by its advertised name", "Runtime name", String.class, null)
        .option("credential", null, "Use a credential saved by the Resources supplier for Git", "Credential ID",
            String.class, null)
        .option("dependencies", null, "Replace configured dependencies with comma-separated project URNs",
            "Project URNs", String.class, null)
        .option("no-dependencies", null, "Deploy without the project's configured dependencies", "No dependencies")
        .option("extent", null, "Select west,south,east,north in WGS84 when the observer has no extent",
            "Spatial extent", String.class, null)
        .option("no-open", null, "Print the twin URL without opening the browser", "Print only")
        .handler(line -> {
          arguments(line, 1,
              "scope deploy [--service NAME] [--dependencies URN,... | --no-dependencies] [--extent W,S,E,N] [--no-open] SOURCE");
          var dependencies = line.getOptions().get("dependencies", String.class);
          boolean noDependencies = line.getOptions().containsKey("no-dependencies");
          if (dependencies != null && noDependencies)
            throw usage(line, "Choose either --dependencies or --no-dependencies.");
          var engine = engine();
          var user = engine.getUser();
          var clients = serviceClients();
          var source = line.getParameters().getFirst();
          boolean localOnly = TerminalTwinDeployment.sourceKind(source)
              == org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.SourceKind.FOLDER;
          var runtimes = TerminalServiceDirectory.available(clients,
              service -> service instanceof RuntimeClient && (!localOnly || service.isLocal()));
          var name = line.getOptions().get("service", String.class);
          if (name == null && runtimes.size() != 1)
            throw usage(line, "Select a Runtime with --service. Available: "
                + runtimes.stream().map(TerminalServiceDirectory.Entry::name).toList());
          var runtime = (RuntimeClient) (name == null ? runtimes.getFirst().client()
              : TerminalServiceCommands.named(runtimes, name, line).client());
          var topology = BaseServiceClient.scopeNotification(user,
              engine.getServiceMonitor().getAllServices(KlabService.class));
          if (!runtime.notifyScope(topology, user))
            throw new IllegalStateException("The selected Runtime could not establish service routing.");
          return TerminalTwinDeployment.deploy(runtime, user, source,
              line.getOptions().get("extent", String.class), line.getOptions().containsKey("no-open"),
              TerminalServiceCommands::openBrowser, terminal == null ? null : line::ask,
              line.getOptions().get("credential", String.class),
              noDependencies ? List.of() : dependencies == null ? null : List.of(dependencies.split(",", -1)));
        }).parent()
        .subCommand("focus", "Focus an observation", "Select an observation by ID within the current twin")
        .handler(line -> {
          arguments(line, 1, "scope focus OBSERVATION_ID");
          var current = requireContext();
          long id;
          try {
            id = Long.parseLong(line.getParameters().getFirst());
          } catch (NumberFormatException failure) {
            throw usage(line, "An integer observation ID is required");
          }
          var observation = current.getObservation(id);
          if (observation == null) throw usage(line, "Unknown observation: " + id);
          return select(current.within(observation));
        }).parent()
        .subCommand("up", "Move up a scope", "Move from an observation to its parent, or return to the user")
        .handler(line -> {
          arguments(line, 0, "scope up");
          context = context != null && context.getParentScope() instanceof ContextScope parent
              ? parent : null;
          return scopeStatus(line);
        }).parent()
        .subCommand("reset", "Select user scope", "Clear the current selection")
        .handler(line -> {
          arguments(line, 0, "scope reset");
          context = null;
          return scopeStatus(line);
        }).parent()
        .subCommand("send", "Send an agent message", "Send TYPE TEXT to the agent in the current scope")
        .handler(line -> {
          arguments(line, 2, "scope send TYPE TEXT");
          var agent = requireContext().getAgent();
          if (agent == null || !agent.isAlive()) throw new IllegalStateException("No live agent in this scope");
          agent.tell(new RuntimeAgent.CustomMessage(
              Constant.create(line.getParameters().getFirst()), line.getParameters().get(1)));
          return null;
        }).parent()
        .build();

    for (var testCase : new boolean[] {false, true}) {
      String name = testCase ? "test" : "run";
      Command.Builder command = cli.command(name,
          testCase ? "Run a k.Actors test case" : "Run a k.Actors script",
          "Execute a local .kactors file, or retrieve a synchronized behavior by URN");
      if (testCase) {
        command.option("output", "o", "Write the final JSON test report to PATH",
            "Report path", String.class, null)
            .option("verbose", "v", "Show each assertion and its outcome", "Verbose");
      }
      command.option("file", "f", "Treat SOURCE as a local file", "Local file")
          .option("urn", "u", "Treat SOURCE as a synchronized behavior URN", "Behavior URN")
          .option("timeout", "t", "Maximum execution time in seconds (unlimited if omitted)",
              "Timeout", Integer.class, null)
          .option("startup-timeout", null, "Maximum local service startup wait in seconds",
              "Startup timeout", Integer.class, 120)
          .handler(line -> {
            arguments(line, 1, name + (testCase ? " [--verbose | -v] [--output PATH]" : "")
                + " [--file | --urn] SOURCE");
            int startupTimeout = positiveTime(line, "startup-timeout");
            return new ActorExecution(out, err, this::print).run(line, testCase,
                () -> localActorServices(startupTimeout));
          }).build();
    }
  }

  private Object identity(CommandLine line, boolean login) {
    arguments(line, 0, login ? "auth login" : "auth who");
    boolean started = engine != null;
    var user = engine(login ? false : skipAuthentication).getUser();
    if (!login) return user.getUser().getUsername();
    if (started && user.getUser().isAnonymous()) {
      return changeIdentity(EngineImpl::loginWithInstalledCertificate);
    }
    return authenticated(user);
  }

  private Object installCertificate(CommandLine line) {
    arguments(line, 1, "auth install [--confirm] CERTIFICATE");
    if (line.getOptions().containsKey("confirm")
        && !"yes".equalsIgnoreCase(line.ask("Install certificate? Type yes to continue: ").strip())) {
      return "Certificate installation cancelled";
    }
    var file = Path.of(line.getParameters().getFirst()).toFile();
    return changeIdentity(client -> client.installCertificate(file));
  }

  private String changeIdentity(java.util.function.Function<EngineImpl, UserScope> change) {
    var client = engine();
    var previous = client.getOwner();
    try {
      var result = authenticated(change.apply(client));
      if (terminal != null) {
        showStackNotice(client);
      }
      return result;
    } finally {
      if (client.getOwner() != previous) context = null;
    }
  }

  private String authenticated(UserScope scope) {
    if (scope == null || scope.getUser().isAnonymous() || !scope.getUser().isAuthenticated()) {
      throw new IllegalStateException("Certificate authentication failed");
    }
    return "Authenticated as " + scope.getUser().getUsername();
  }

  private Object serviceStatus(CommandLine line) {
    arguments(line, 0, "services status");
    var monitor = engine().getServiceMonitor();
    return monitor.localStatuses().entrySet().stream().map(entry -> {
      var status = entry.getValue();
      var type = entry.getKey();
      var client = monitor.localService(type, KlabService.class);
      var name = client == null ? null : TerminalServiceDirectory.describe(client, status).name();
      return type + (name == null ? "" : " " + TerminalServiceDirectory.safe(name))
          + " " + type.localServiceUrl() + " "
          + (status == null || !status.isAvailable() ? "offline"
              : status.isOperational() ? "operational" : "available");
    }).toList();
  }

  private Object startServices(CommandLine line) {
    arguments(line, 0, "services start [--timeout SECONDS]");
    long deadline = deadline(line);
    ensureLocalServices(deadline, false);
    return "Local services are operational";
  }

  private void ensureLocalServices(long deadline, boolean automatic) {
    if (!localServicesOperational()) {
      withLifecycleLock(deadline, () -> {
        if (!localServicesOperational()) {
          if (automatic) {
            err.println("Starting local k.LAB services...");
            err.flush();
          }
          engine().startLocalServices(true);
          waitUntil(deadline, this::localServicesOperational, "Local services did not become operational");
        }
      });
    }
  }

  private void withLifecycleLock(long deadline, Runnable action) {
    var directory = engine().getSettings().get(Setting.RUN_DIRECTORY, File.class).toPath();
    withLifecycleLock(directory, deadline, action);
  }

  private static void withLifecycleLock(Path directory, long deadline, Runnable action) {
    try {
      Files.createDirectories(directory);
      try (var channel = FileChannel.open(directory.resolve("cli-services.lock"),
          StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
        while (System.nanoTime() < deadline) {
          try (var lock = channel.tryLock()) {
            if (lock != null) {
              action.run();
              return;
            }
          }
          TimeUnit.MILLISECONDS.sleep(100);
        }
        throw new IllegalStateException("Another process is changing local services");
      }
    } catch (IOException failure) {
      throw new UncheckedIOException("Cannot lock local service lifecycle", failure);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while waiting for local services", interrupted);
    }
  }

  private boolean localServicesOperational() {
    return localStatuses().values().stream().allMatch(status -> status != null && status.isOperational());
  }

  private ActorExecution.LocalServices localActorServices(int seconds) {
    ensureLocalServices(System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds), true);
    var client = engine();
    var monitor = client.getServiceMonitor();
    var resources = monitor.localService(KlabService.Type.RESOURCES, ResourcesService.class);
    var runtime = monitor.localService(KlabService.Type.RUNTIME, RuntimeClient.class);
    if (resources == null || runtime == null) {
      throw new IllegalStateException("Local Resources and Runtime services are required");
    }
    var user = client.getUser();
    // An operational endpoint can accept requests before the engine's background advertisement
    // arrives. The Runtime must register the caller's peers before it constructs the agent scope.
    var topology = BaseServiceClient.scopeNotification(user, monitor.getAllServices(KlabService.class));
    if (!runtime.notifyScope(topology, user)) {
      throw new IllegalStateException("The local Runtime did not acknowledge the CLI service scope");
    }
    return new ActorExecution.LocalServices(user, resources, runtime);
  }

  private Object stopServices(CommandLine line) {
    arguments(line, 0, "services stop [--timeout SECONDS]");
    long deadline = deadline(line);
    withLifecycleLock(deadline, () -> stopLocalServices(deadline));
    context = null;
    return "Local services are stopped";
  }

  private void stopLocalServices(long deadline) {
    var client = engine();
    var monitor = client.getServiceMonitor();
    try {
      client.stopInstalledLocalServices()
          .get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
    } catch (TimeoutException failure) {
      throw new IllegalStateException("Local service shutdown timed out", failure);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Local service shutdown interrupted", failure);
    } catch (java.util.concurrent.ExecutionException failure) {
      throw new IllegalStateException("Local service shutdown failed", failure.getCause());
    }
    waitUntil(deadline, () -> monitor.arePrimaryProcessesStopped()
        && localStatuses().values().stream().noneMatch(status -> status != null && status.isAvailable()),
        "Local services did not stop");
  }

  private Map<KlabService.Type, KlabService.ServiceStatus> localStatuses() {
    return engine().getServiceMonitor().localStatuses();
  }

  private Object scopeStatus(CommandLine line) {
    arguments(line, 0, "scope show");
    if (context == null) return "User " + engine().getUser().getUser().getUsername();
    var observation = context.getContextObservation();
    return describe(context) + (observation == null ? "" : " / observation " + observation.getId());
  }

  private Object select(ContextScope selected) {
    if (selected == null) throw new IllegalStateException("The runtime did not return a context");
    context = selected;
    return describe(selected);
  }

  private String describe(ContextScope selected) {
    return selected.getName() + " [" + selected.getId() + "]";
  }

  private ContextScope requireContext() {
    if (context == null) throw new IllegalStateException("Select a twin with scope connect or scope create");
    return context;
  }

  static int timeout(CommandLine line) {
    return positiveTime(line, "timeout");
  }

  private static int positiveTime(CommandLine line, String optionName) {
    int timeout = (Integer) line.getOptions().get(optionName);
    if (timeout <= 0) throw usage(line, "--" + optionName + " must be positive");
    return timeout;
  }

  private static long deadline(CommandLine line) {
    return System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout(line));
  }

  private static void waitUntil(long deadline, java.util.function.BooleanSupplier ready, String message) {
    while (!ready.getAsBoolean()) {
      long remaining = deadline - System.nanoTime();
      if (remaining <= 0) throw new IllegalStateException(message);
      try {
        TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.SECONDS.toNanos(1)));
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Interrupted while waiting for local services", failure);
      }
    }
  }

  static void arguments(CommandLine line, int count, String usage) {
    if (line.getParameters().size() != count) throw usage(line, "Usage: " + usage);
  }

  static KlabCommandLineError usage(CommandLine line, String message) {
    return new KlabCommandLineError(message, line.getCommandLine());
  }

  @Override
  public void close() {
    if (engine != null) {
      engine.shutdown();
      if (engine.getServiceMonitor() != null) engine.getServiceMonitor().disconnect();
    }
  }
}
