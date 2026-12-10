package org.integratedmodelling.klab.services.application.controllers;

import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.services.federation.CdsClient;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation;
import org.integratedmodelling.klab.services.application.ServiceNetworkedInstance;
import org.integratedmodelling.klab.services.federation.DependencyProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Other services publish their own leases. A Runtime shares its incarnation with its placement writer. */
@Component
public final class FederationServiceRegistration implements AutoCloseable {
  private final ServiceNetworkedInstance<?> server;
  private final CdsClient directory;
  private final boolean exportsDependencies;
  private ScheduledExecutorService heartbeat;

  public FederationServiceRegistration(ServiceNetworkedInstance<?> server,
      @Value("${klab.federation.cds.url:}") String direct, @Value("${klab.federation.cds.hub:}") String hub,
      @Value("${klab.federation.delegations.issuer:}") String issuer, @Value("${klab.federation.cds.domain:}") String domain,
      @Value("${klab.federation.delegations.dependency-policy:}") String policy) {
    this.server=server;
    this.directory=CdsClient.configured(direct,hub,issuer,domain,null);
    this.exportsDependencies=!policy.isBlank();
  }

  @EventListener(ApplicationReadyEvent.class)
  public synchronized void start() {
    if (directory==null || heartbeat!=null || server.klabService() instanceof RuntimeService) return;
    heartbeat=Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("klab-service-registration").factory());
    heartbeat.scheduleWithFixedDelay(this::publish,0,20,TimeUnit.SECONDS);
  }

  private void publish() {
    try {
      var service=server.klabService();
      if (service==null || service instanceof RuntimeService) return;
      Set<String> protocols=exportsDependencies && service instanceof DependencyProvider ? Set.of(TwinDelegation.DEPENDENCY_PROTOCOL) : Set.of();
      directory.renew(service.serviceId(),protocols,service.status().isOperational(),60);
    } catch (RuntimeException unavailable) {
      Logging.INSTANCE.warn("Could not renew service discovery registration",unavailable);
    }
  }

  @Override public synchronized void close() {
    if (heartbeat!=null) heartbeat.shutdownNow();
    if (directory!=null) {
      try { if (heartbeat!=null) directory.withdraw(); }
      finally { directory.close(); }
    }
  }
}
