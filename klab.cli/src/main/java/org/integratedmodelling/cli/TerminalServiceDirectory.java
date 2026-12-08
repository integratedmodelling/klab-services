package org.integratedmodelling.cli;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.services.client.BaseServiceClient;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.KlabService.ServiceStatus;

/** Descriptions used by terminal status, selection and log commands. */
final class TerminalServiceDirectory {
  record Entry(KlabService client, ServiceStatus status, String name) {
    boolean available() {
      return TerminalServiceDirectory.available(status);
    }

    String label() {
      return name == null ? "Name unavailable" : safe(name);
    }

    String location() {
      return (client.isLocal() ? "local" : "remote") + ", " + endpoint(client);
    }

    String display() {
      return label() + " (" + location() + ")";
    }
  }

  private static final Comparator<Entry> BY_NAME =
      Comparator.comparing(Entry::label).thenComparing(entry -> endpoint(entry.client()));

  private TerminalServiceDirectory() {}

  static List<Entry> available(List<? extends KlabService> clients, Predicate<KlabService> filter) {
    var available = new ArrayList<Entry>();
    for (var client : clients) {
      if (!filter.test(client)) continue;
      var status = client instanceof BaseServiceClient monitored
          ? monitored.refreshStatus() : client.status();
      if (available(status)) available.add(describe(client, status));
    }
    available.sort(BY_NAME);
    return available;
  }

  static Entry describe(KlabService client, ServiceStatus status) {
    String name = null;
    if (available(status)) {
      try {
        name = client.serviceName();
      } catch (RuntimeException failure) {
        // Capabilities can become unavailable between the status poll and the name lookup.
        Logging.INSTANCE.debug("Could not read the advertised name for " + endpoint(client));
      }
    }
    return new Entry(client, status, name == null || name.isBlank() ? null : name);
  }

  private static boolean available(ServiceStatus status) {
    return status != null && !status.isShutdown() && (status.isAvailable() || status.isOperational());
  }

  static String type(KlabService service) {
    return Objects.toString(KlabService.Type.classify(service), "UNKNOWN");
  }

  static String endpoint(KlabService service) {
    var url = service.getUrl();
    return url == null ? "endpoint unavailable"
        : safe(url.getHost()) + (url.getPort() < 0 ? "" : ":" + url.getPort()) + safe(url.getPath());
  }

  static String safe(String value) {
    return Objects.toString(value, "").replaceAll("[\\p{Cntrl}\\u0080-\\u009f]", " ");
  }
}
