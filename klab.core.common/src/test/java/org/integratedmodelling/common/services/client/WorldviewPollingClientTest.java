package org.integratedmodelling.common.services.client;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.knowledge.Worldview;
import org.integratedmodelling.klab.api.knowledge.impl.WorldviewImpl;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.junit.jupiter.api.Test;

class WorldviewPollingClientTest {
  @Test void reusesOnlyTheBodyConfirmedByTheProviderAndDecodesFreshBeans() throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var view = new WorldviewImpl();
    view.setUrn("imod");
    byte[] body = Utils.Json.asString(List.of(view)).getBytes(StandardCharsets.UTF_8);
    var count = new AtomicInteger();
    var full = new AtomicInteger();
    var tag = "\"sha256-test\"";
    server.createContext(ServicesAPI.RESOURCES.LIST.replace("{knowledgeClass}", "WORLDVIEW"), exchange -> {
      int n = count.incrementAndGet();
      var previous = exchange.getRequestHeaders().getFirst("If-None-Match");
      try (exchange) {
        if (n == 3) {
          exchange.sendResponseHeaders(403, -1);
        } else if (n == 4) {
          // A different tag cannot authorize reuse, even with a 304.
          exchange.getResponseHeaders().set("ETag", "\"sha256-different\"");
          exchange.sendResponseHeaders(304, -1);
        } else if (tag.equals(previous) && n == 2) {
          exchange.getResponseHeaders().set("ETag", tag);
          exchange.sendResponseHeaders(304, -1);
        } else {
          if (n == 1) exchange.getResponseHeaders().set("ETag", tag);
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          full.incrementAndGet();
        }
      }
    });
    server.start();
    try (var http = Utils.Http.getClient("http://127.0.0.1:" + server.getAddress().getPort(), null)) {
      var monitor = mock(ServiceClientCatalog.ClientMonitor.class);
      when(monitor.getClient()).thenReturn(http);
      when(monitor.getType()).thenReturn(KlabService.Type.RESOURCES);
      when(monitor.getServiceId()).thenReturn("local");
      var scope = mock(UserScope.class);
      var user = mock(org.integratedmodelling.klab.api.identities.UserIdentity.class);
      when(user.getId()).thenReturn("fixture");
      when(user.isAnonymous()).thenReturn(true);
      when(scope.getIdentity()).thenReturn(user);
      when(scope.getUser()).thenReturn(user);
      var client = new ResourcesClient(monitor, scope, null);
      var first = client.list(Worldview.class, null).getFirst();
      first.getMetadata().put("local", "edit");
      var next = client.list(Worldview.class, null).getFirst();
      assertNotSame(first, next);
      assertFalse(next.getMetadata().containsKey("local"));
      assertEquals(1, full.get());
      for (int i = 0; i < 2; i++)
        assertThrows(Utils.Http.Client.RequestFailure.class, () -> client.list(Worldview.class, null));
      // Older providers omit ETags and return full documents every time.
      for (int i = 0; i < 2; i++) assertEquals("imod", client.list(Worldview.class, null).getFirst().getUrn());
      assertEquals(6, count.get());
      assertEquals(3, full.get());
    } finally {
      server.stop(0);
    }
  }
}
