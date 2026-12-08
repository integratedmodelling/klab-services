package org.integratedmodelling.cli;

import static org.jline.utils.AttributedStyle.*;

import java.util.Collection;
import java.util.Comparator;
import java.util.Objects;
import org.integratedmodelling.klab.api.identities.Federation;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.SessionScope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;

final class TerminalStatus {
  private TerminalStatus() {}

  static AttributedString render(UserScope user, Federation federation,
      Collection<SessionScope> scopes, ContextScope context, Collection<KlabService> services) {
    var output = new AttributedStringBuilder();
    output.append("Authentication  ", BOLD);
    if (user == null || user.getUser() == null) {
      output.append("unavailable", DEFAULT.foreground(RED));
    } else {
      var identity = user.getUser();
      boolean authenticated = identity.isAuthenticated() && !identity.isAnonymous();
      output.append(authenticated ? "authenticated" : identity.isAnonymous() ? "anonymous" : "unauthenticated",
          DEFAULT.foreground(authenticated ? GREEN : YELLOW));
      output.append("  ").append(safe(identity.getUsername()));
      if (federation != null && !Federation.LOCAL_FEDERATION_ID.equals(federation.getId())) {
        output.append("  federation ").append(safe(federation.getId()));
      }
    }
    output.append("\nCurrent scope   ", BOLD);
    output.append(context == null ? (user == null ? "none" : "user") : scopeName(context));
    output.append("\nFocus           ", BOLD);
    output.append(context == null ? "none" : observation(context.getContextObservation()));
    if (context != null) {
      output.append("\nObserver        ", BOLD).append(observation(context.getObserver()));
    }
    output.append("\nConnected scopes", BOLD);
    if (scopes.isEmpty()) output.append("\n  none");
    scopes.stream().sorted(Comparator.comparing(TerminalStatus::scopeName)
            .thenComparing(scope -> safe(scope.getHostServiceId())))
        .forEach(scope -> {
          boolean connected = scope.isConnected();
          output.append("\n  ").append(scope.getType().name().toLowerCase(java.util.Locale.ROOT))
              .append("  ").append(scopeName(scope));
          if (scope.getHostServiceId() != null) {
            output.append("  runtime ").append(safe(scope.getHostServiceId()));
          }
          output.append("  ").append(connected ? "messaging connected" : "messaging disconnected",
              DEFAULT.foreground(connected ? GREEN : YELLOW));
        });
    output.append("\nServices", BOLD);
    if (services.isEmpty()) output.append("\n  none discovered");
    for (var service : services.stream().sorted(Comparator
        .comparing((KlabService item) -> !item.isLocal())
        .thenComparing(TerminalStatus::serviceType)
        .thenComparing(TerminalStatus::endpoint)).toList()) {
      var health = service.status();
      boolean operational = health != null && health.isOperational();
      boolean available = health != null && health.isAvailable();
      String state = operational ? "operational" : available ? "available" : health == null ? "unknown" : "offline";
      output.append("\n  ").append(serviceType(service))
          .append(service.isLocal() ? "  local  " : "  remote  ")
          .append(state, DEFAULT.foreground(operational ? GREEN : available || health == null ? YELLOW : RED))
          .append("  ").append(endpoint(service));
      if (service.serviceId() != null) output.append("  [").append(safe(service.serviceId())).append("]");
    }
    return output.toAttributedString();
  }

  private static String scopeName(SessionScope scope) {
    return safe(scope.getName()) + " [" + safe(scope.getId()) + "]";
  }

  private static String observation(Observation observation) {
    return observation == null ? "none" : safe(observation.getName()) + " [" + observation.getId() + "]";
  }

  static String serviceType(KlabService service) {
    return Objects.toString(KlabService.Type.classify(service), "UNKNOWN");
  }

  private static String endpoint(KlabService service) {
    var url = service.getUrl();
    return url == null ? "" : safe(url.getHost()) + (url.getPort() < 0 ? "" : ":" + url.getPort());
  }

  private static String safe(String value) {
    return Objects.toString(value, "").replaceAll("[\\p{Cntrl}\\u0080-\\u009f]", " ");
  }
}
