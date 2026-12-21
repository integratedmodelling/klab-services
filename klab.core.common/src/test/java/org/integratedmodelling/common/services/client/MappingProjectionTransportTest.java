package org.integratedmodelling.common.services.client;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.services.resources.MappingProjection;
import org.integratedmodelling.klab.api.services.resources.MappingProjection.*;
import org.junit.jupiter.api.Test;

class MappingProjectionTransportTest {
  private ResourcesClient client(Utils.Http.Client http) throws Exception {
    var client = mock(ResourcesClient.class, CALLS_REAL_METHODS);
    var field = BaseServiceClient.class.getDeclaredField("client");
    field.setAccessible(true);
    field.set(client,http);
    return client;
  }

  @Test void onlyThePublishingServiceReceivesTheMappingRequest() {
    var scope = mock(org.integratedmodelling.klab.api.scope.Scope.class);
    var local = mock(org.integratedmodelling.klab.api.services.ResourcesService.class);
    var remote = mock(org.integratedmodelling.klab.api.services.ResourcesService.class);
    when(scope.getServices(org.integratedmodelling.klab.api.services.ResourcesService.class))
        .thenReturn(List.of(local,remote));
    when(local.serviceId()).thenReturn("primary");
    when(remote.serviceId()).thenReturn("secondary");
    when(local.serviceName()).thenReturn("local");
    when(remote.serviceName()).thenReturn("Atlas");
    var merger = new ResourcesMerger(scope);
    var request = new Request("atlas:stats:lab:legend#profile=forest",Role.CODES,"r1");
    var denied = new IllegalArgumentException("denied");
    when(remote.readMapping(request,scope)).thenThrow(denied);
    assertSame(denied,assertThrows(IllegalArgumentException.class,() -> merger.readMapping(request,scope)));
    when(local.serviceName()).thenReturn("atlas");
    assertThrows(RuntimeException.class,() -> merger.readMapping(request,scope));
    verify(local,never()).readMapping(any(),any());
    verify(remote).readMapping(request,scope);
  }

  @Test void mappingRequestRoundTrip() throws Exception {
    var request = new Request("atlas:stats:lab:legend@1.0.0#profile=forest", Role.CODES,null);
    var response = new MappingProjection(1,request.invocation(),request.role(),"r1","cover:CoverType",
        List.of(new Column("code",Kind.INTEGER),new Column("concept",Kind.TEXT)),
        List.of(List.of(new Cell(Long.toString(Long.MAX_VALUE),false),new Cell("cover:Forest",false))),
        Map.of("dictionary","v1"));
    roundTrip(request,response);
  }

  @Test void extendedLookupRequiresV2AndCrossesHttp() throws Exception {
    var request = new Request("atlas:stats:lab:bands",Role.LOOKUP,null);
    var columns = List.of(new Column("cover",Kind.CONCEPT),new Column("age",Kind.INTERVAL),
        new Column("score",Kind.INTEGER));
    var rows = List.of(List.of(new Cell("cover:Forest",false),new Cell("[1,4)",false),new Cell("2",false)));
    var response = new MappingProjection(2,request.invocation(),Role.LOOKUP,"r1",null,columns,rows,Map.of());
    roundTrip(request,response);
    for (int version : List.of(0,1,3))
      assertThrows(IllegalArgumentException.class, () ->
          new MappingProjection(version,request.invocation(),Role.LOOKUP,"r1",null,columns,rows,Map.of()));
    assertThrows(IllegalArgumentException.class, () ->
        new MappingProjection(2,request.invocation(),Role.CODES,"r1",null,columns,rows,Map.of()));
  }

  private void roundTrip(Request request, MappingProjection response) throws Exception {
    var received = new AtomicReference<String>();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
    server.createContext(ServicesAPI.RESOURCES.READ_MAPPING, exchange -> {
      try (exchange) {
        received.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
        byte[] body = Utils.Json.asString(response).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type","application/json");
        exchange.sendResponseHeaders(200,body.length);
        exchange.getResponseBody().write(body);
      }
    });
    server.start();
    try (var http = Utils.Http.getClient("http://127.0.0.1:" + server.getAddress().getPort(),null)) {
      assertEquals(response,client(http).readMapping(request,null));
      assertEquals(request,Utils.Json.parseObject(received.get(), Request.class));
    } finally { server.stop(0); }
  }
}
