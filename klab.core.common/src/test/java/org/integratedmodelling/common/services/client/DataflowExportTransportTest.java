package org.integratedmodelling.common.services.client;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.DataflowExport;
import org.junit.jupiter.api.Test;

class DataflowExportTransportTest {
  @Test void sourceAndAttributionTravelInOneScopedResponse() throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var requests = new AtomicInteger();
    var header = new AtomicReference<String>();
    var snapshot = new DataflowExport("""
        dataflow relief version 1.0 mode replay;
        define observation basin {
          observable {{ geography:Region }};
          identity "demo:basin";
        };
        """, "demo:basin", Map.of("dc:creator", "René", "reconstruction.activities", "6",
            "reconstruction.geometry", "S2(3,2){bbox=[0 3 0 2],proj=EPSG:4326}"));
    var bytes = JacksonConfiguration.newObjectMapper().writeValueAsBytes(snapshot);
    assertTrue(bytes.length < snapshot.source().getBytes(StandardCharsets.UTF_8).length + 512);
    server.createContext(ServicesAPI.RUNTIME.EXPORT_DATAFLOW_SNAPSHOT, exchange -> {
      requests.incrementAndGet();
      header.set(exchange.getRequestHeaders().getFirst(ServicesAPI.SCOPE_HEADER));
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(200, bytes.length);
      try (var body = exchange.getResponseBody()) { body.write(bytes); }
    });
    server.start();
    try (var http = Utils.Http.getClient("http://127.0.0.1:" + server.getAddress().getPort(), null)) {
      var runtime = mock(RuntimeClient.class, CALLS_REAL_METHODS);
      var field = BaseServiceClient.class.getDeclaredField("client");
      field.setAccessible(true);
      field.set(runtime, http);
      var scope = mock(ContextScope.class);
      when(scope.getId()).thenReturn("session.twin");
      when(scope.getHostServiceId()).thenReturn("local-runtime");
      when(scope.getObserverId()).thenReturn(11L);
      assertEquals(snapshot, runtime.exportDataflowSnapshot(scope));
      assertEquals("session.twin#11", header.get());
      assertEquals(1, requests.get());
    } finally { server.stop(0); }
  }
}
