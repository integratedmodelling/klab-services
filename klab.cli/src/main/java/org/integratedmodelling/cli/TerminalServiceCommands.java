package org.integratedmodelling.cli;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.integratedmodelling.common.commandline.KlabCommandLine;
import org.integratedmodelling.klab.api.cli.Command;
import org.integratedmodelling.klab.api.cli.CommandLine;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.KlabService.Type;

/** Common command definition and service selection for every primary service group. */
final class TerminalServiceCommands {
  @FunctionalInterface
  interface Browser {
    boolean browse(URI uri) throws IOException;
  }

  private final Supplier<List<? extends KlabService>> clients;
  private final Browser browser;

  TerminalServiceCommands(Supplier<List<? extends KlabService>> clients, Browser browser) {
    this.clients = clients;
    this.browser = browser;
  }

  void register(KlabCommandLine cli) {
    for (var type : List.of(Type.REASONER, Type.RESOURCES, Type.RUNTIME, Type.RESOLVER)) {
      group(cli, type).build();
    }
  }

  /** Extend this builder with service-specific subcommands that call {@link #select} for their target. */
  Command.Builder group(KlabCommandLine cli, Type type) {
    var name = type.name().toLowerCase(Locale.ROOT);
    return cli.command(name, name + " service", "Open the " + name + " service dashboard")
        .inheritedOption("id", "id", "Select an available service by its advertised name",
            "Service name", String.class)
        .handler(line -> {
          TerminalSession.arguments(line, 0, name + " [-id SERVICE_NAME]");
          return open(select(type, line));
        })
        .subCommand("list", "List services", "List available " + name + " service names")
        .handler(line -> {
          TerminalSession.arguments(line, 0, name + " list [-id SERVICE_NAME]");
          var available = available(clients.get(), type, service -> true);
          if (serviceName(line) != null) {
            return named(available, serviceName(line), line).display();
          }
          return available.isEmpty() ? "No available " + name + " services"
              : available.stream().map(TerminalServiceDirectory.Entry::display).toList();
        }).parent();
  }

  KlabService select(Type type, CommandLine line) {
    var snapshot = clients.get();
    var name = serviceName(line);
    if (name != null) {
      return named(available(snapshot, type, service -> true), name, line).client();
    }

    var local = available(snapshot, type, KlabService::isLocal);
    if (local.size() == 1) return local.getFirst().client();
    if (local.size() > 1) {
      var standard = local.stream().filter(entry -> entry.client().getUrl() != null
          && entry.client().getUrl().toExternalForm().equals(type.localServiceUrl().toExternalForm()))
          .findFirst();
      if (standard.isPresent()) return standard.get().client();
      throw choose("Multiple local services are available", local, line);
    }

    var remote = available(snapshot, type, service -> !service.isLocal());
    if (remote.isEmpty()) {
      throw new IllegalStateException("No available " + type.name().toLowerCase(Locale.ROOT) + " service");
    }
    if (remote.size() > 1) throw choose("Multiple remote services are available", remote, line);
    return remote.getFirst().client();
  }

  private static List<TerminalServiceDirectory.Entry> available(List<? extends KlabService> clients,
      Type type, Predicate<KlabService> filter) {
    return TerminalServiceDirectory.available(clients,
        service -> Type.classify(service) == type && filter.test(service));
  }

  static TerminalServiceDirectory.Entry named(List<TerminalServiceDirectory.Entry> services,
      String name, CommandLine line) {
    var matches = services.stream().filter(entry -> name.equals(entry.name())).toList();
    if (matches.size() == 1) return matches.getFirst();
    if (matches.isEmpty()) {
      throw choose("No available service named " + TerminalServiceDirectory.safe(name), services, line);
    }
    throw choose("More than one service advertises the name " + TerminalServiceDirectory.safe(name),
        matches, line);
  }

  private static RuntimeException choose(String message, List<TerminalServiceDirectory.Entry> entries,
      CommandLine line) {
    if (entries.isEmpty()) return TerminalSession.usage(line, message);
    return TerminalSession.usage(line, message + ". Available services:\n  "
        + String.join("\n  ", entries.stream().map(TerminalServiceDirectory.Entry::display).toList()));
  }

  private static String serviceName(CommandLine line) {
    return line.getOptions().get("id", String.class);
  }

  private String open(KlabService service) {
    var url = service.getUrl();
    if (url == null || !List.of("http", "https").contains(url.getProtocol())) {
      throw new IllegalStateException("The selected service has no HTTP dashboard URL");
    }
    try {
      var base = url.toURI();
      String path = base.getPath();
      var dashboard = new URI(base.getScheme(), null, base.getHost(), base.getPort(),
          path.endsWith("/") ? path : path + "/", null, null);
      return (browser.browse(dashboard) ? "Opened " : "Open in a browser: ") + dashboard;
    } catch (URISyntaxException failure) {
      throw new IllegalStateException("Invalid service dashboard URL", failure);
    } catch (IOException failure) {
      throw new IllegalStateException("Could not open the service dashboard: " + url.getHost(), failure);
    }
  }

  static boolean openBrowser(URI uri) throws IOException {
    if (!Desktop.isDesktopSupported()) return false;
    var desktop = Desktop.getDesktop();
    if (!desktop.isSupported(Desktop.Action.BROWSE)) return false;
    desktop.browse(uri);
    return true;
  }
}
