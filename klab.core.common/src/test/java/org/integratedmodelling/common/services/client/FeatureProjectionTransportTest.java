package org.integratedmodelling.common.services.client;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.services.resources.FeatureProjection;
import org.integratedmodelling.klab.common.data.DataRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class FeatureProjectionTransportTest {
  private ResourcesClient client(Utils.Http.Client http) throws Exception {
    var client = mock(ResourcesClient.class, CALLS_REAL_METHODS);
    var field = BaseServiceClient.class.getDeclaredField("client");
    field.setAccessible(true);
    field.set(client,http);
    return client;
  }

  @Test void featureRequestRoundTrip() throws Exception {
    var request = new FeatureProjection.Request("local:demo:network:sites#profile=stations",
        "1",List.of("id"),List.of("local:demo:network:rates"),false);
    var response = new FeatureProjection(request.invocation(),"1",1,"1",request.fields(),"1","snapshot",
        false,List.of(new FeatureProjection.Feature("station","t1(1){tstart=0,tend=10}", Map.of("id","001"))));
    var received = new AtomicReference<String>();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
    server.createContext(ServicesAPI.RESOURCES.READ_FEATURES, exchange -> {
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
      assertEquals(response,client(http).readFeatures(request,null));
      assertEquals(request,Utils.Json.parseObject(received.get(), FeatureProjection.Request.class));
    } finally { server.stop(0); }
  }

  @Test void onlyLinkedShardsSendTheFullRegionAndKeepTheScannerDestination() throws Exception {
    var http = mock(Utils.Http.Client.class);
    when(http.withScope((org.integratedmodelling.klab.api.scope.Scope)null)).thenReturn(http);
    var client = client(http);
    var resource = mock(Resource.class);
    var metadata = Metadata.create();
    when(resource.getMetadata()).thenReturn(metadata);
    when(resource.getUrn()).thenReturn("local:demo:network:rates");
    var observation = mock(Observation.class,RETURNS_DEEP_STUBS);
    when(observation.getObservable().getUrn()).thenReturn("demo:Rate");
    var grid = Geometry.create("S2(10,10){proj=EPSG:4326,bbox=[0 2 0 2]}");
    var shard = Geometry.create("S2(5,5){proj=EPSG:4326,bbox=[0 1 0 1]}");
    when(observation.getGeometry()).thenReturn(grid);
    client.contextualize(resource,observation,shard,null,null,null);
    metadata.put(FeatureProjection.LINKED,true);
    client.contextualize(resource,observation,grid,null,null,null);
    client.contextualize(resource,observation,shard,null,null,null);
    verify(http,times(2)).postData(any(),isNull());
    var request = ArgumentCaptor.forClass(DataRequest.class);
    var original = grid.dimension(Geometry.Dimension.Type.SPACE).encode().getBytes(StandardCharsets.UTF_8);
    verify(http).postData(request.capture(),isNull(),eq(Base64.getUrlEncoder().encodeToString(original)));
    assertEquals(shard.encode(),request.getValue().getGeometry().toString());
  }
}
