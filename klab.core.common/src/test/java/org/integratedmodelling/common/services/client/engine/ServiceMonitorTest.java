package org.integratedmodelling.common.services.client.engine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.integratedmodelling.common.services.client.BaseServiceClient;
import org.integratedmodelling.common.services.client.ReasonerClient;
import org.integratedmodelling.common.services.client.ResourcesClient;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.configuration.Settings;
import org.integratedmodelling.klab.api.engine.distribution.Distribution;
import org.integratedmodelling.klab.api.engine.distribution.LocalInstance;
import org.integratedmodelling.klab.api.engine.distribution.Stack;
import org.integratedmodelling.klab.api.services.KlabService;
import org.junit.jupiter.api.Test;

class ServiceMonitorTest {
  @Test
  void blockingStatusRefreshDoesNotUseContextualizationCarriers() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var finished = new CountDownLatch(1);
    var worker = new AtomicReference<Thread>();
    var client = mock(BaseServiceClient.class);
    when(client.refreshStatus()).thenAnswer(invocation -> {
      worker.set(Thread.currentThread());
      entered.countDown();
      try {
        release.await();
        return null;
      } finally {
        finished.countDown();
      }
    });
    var monitor = new ServiceMonitor(null, null, false, List.of(), null, null);
    try {
      monitor.refreshClientStatusAsync(client);
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertFalse(worker.get().isVirtual());
      assertTrue(worker.get().isDaemon());
      var dependency = new CountDownLatch(1);
      Thread.startVirtualThread(dependency::countDown);
      assertTrue(dependency.await(5, TimeUnit.SECONDS));
    } finally {
      release.countDown();
    }
    assertTrue(finished.await(5, TimeUnit.SECONDS));
  }

  @Test
  void acknowledgedShutdownLetsResourcesAndReasonerExitWithoutProcessTermination() throws Exception {
    var monitor = shutdownMonitor();
    var stack = mock(Stack.class);
    var resources = localInstance(stack, Distribution.Product.Type.RESOURCES_SERVICE);
    var reasoner = localInstance(stack, Distribution.Product.Type.REASONER_SERVICE);
    var database = localInstance(stack, Distribution.Product.Type.DATABASE_SERVER);
    var resourcesClient = mock(ResourcesClient.class);
    var reasonerClient = mock(ReasonerClient.class);
    addLocalClient(monitor, resourcesClient, true);
    addLocalClient(monitor, reasonerClient, true);
    var alive = new AtomicBoolean(true);
    var checked = new CountDownLatch(1);
    when(resources.isAlive()).thenAnswer(call -> {
      checked.countDown();
      return alive.get();
    });
    when(reasoner.isAlive()).thenAnswer(call -> {
      checked.countDown();
      return alive.get();
    });

    var completed = monitor.stopInstalledServices(stack, Stack.Tag.LATEST_DEVELOP);
    var afterShutdown = new CountDownLatch(1);
    try {
      assertTrue(checked.await(5, TimeUnit.SECONDS));
      assertFalse(completed.isDone());
      verify(resources, never()).stop();
      verify(reasoner, never()).stop();
      assertEquals(2, monitor.stopLocalServices(afterShutdown::countDown));
      verify(database, never()).stop();
      assertEquals(1, afterShutdown.getCount());
    } finally {
      alive.set(false);
    }
    completed.get(5, TimeUnit.SECONDS);
    assertTrue(afterShutdown.await(5, TimeUnit.SECONDS));
    verify(resourcesClient).requestShutdown();
    verify(reasonerClient).requestShutdown();
    verify(resources, never()).stop();
    verify(reasoner, never()).stop();
    verify(database).stop();
  }

  @Test
  void rejectedShutdownStillStopsTheManagedProcess() throws Exception {
    var monitor = shutdownMonitor();
    var stack = mock(Stack.class);
    var resources = localInstance(stack, Distribution.Product.Type.RESOURCES_SERVICE);
    addLocalClient(monitor, mock(ResourcesClient.class), false);

    monitor.stopInstalledServices(stack, Stack.Tag.LATEST_DEVELOP).get(5, TimeUnit.SECONDS);

    verify(resources).stop();
  }

  private static ServiceMonitor shutdownMonitor() {
    var settings = mock(Settings.class);
    when(settings.get(Setting.STOP_AUXILIARY_SERVICES, Boolean.class)).thenReturn(true);
    return new ServiceMonitor(null, settings, false, List.of(), null, null);
  }

  private static LocalInstance localInstance(Stack stack, Distribution.Product.Type type) {
    var product = mock(Distribution.Product.class);
    when(product.getType()).thenReturn(type);
    var instance = mock(LocalInstance.class);
    when(instance.getProduct()).thenReturn(product);
    when(stack.instance(type, Stack.Tag.LATEST_DEVELOP)).thenReturn(instance);
    return instance;
  }

  @SuppressWarnings("unchecked")
  private static void addLocalClient(ServiceMonitor monitor, BaseServiceClient client, boolean accepted)
      throws Exception {
    when(client.isLocal()).thenReturn(true);
    when(client.isAlive()).thenReturn(true);
    when(client.requestShutdown()).thenReturn(accepted);
    var field = ServiceMonitor.class.getDeclaredField("clients");
    field.setAccessible(true);
    ((Map<BaseServiceClient, KlabService.ServiceStatus>) field.get(monitor)).put(client, null);
  }
}
