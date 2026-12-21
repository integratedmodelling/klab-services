package org.integratedmodelling.resources.server.controllers;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.integratedmodelling.common.data.BaseDataImpl;
import org.integratedmodelling.common.data.SerializingDataBuilder;
import org.integratedmodelling.common.knowledge.ResourceTime;
import org.integratedmodelling.common.services.client.ResourcesClient;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.data.*;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.extension.AdapterDescriptor;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.data.WrappingDataBuilder;
import org.integratedmodelling.klab.runtime.storage.NumericResourceBuffer;
import org.integratedmodelling.klab.services.JobManager;
import org.integratedmodelling.klab.services.application.controllers.KlabJobController;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.resources.server.ResourcesServer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class RemoteNumericResourceTest {
  private final Geometry grid = Geometry.create("S2(3,2){bbox=[10 13 20 22],proj=EPSG:4326}");
  private final Observable observable = mock(Observable.class);

  @BeforeAll static void configure() { ServiceConfiguration.injectInstantiators(); }

  public static void encode(Storage.DoubleScanner output) {
    var xy = new long[2];
    double[][] values = {{8, -2}, {3, -3}, {0, Double.NaN}};
    while (output.hasNext()) {
      output.spatialCoordinates(xy);
      output.add(values[(int) xy[0]][(int) xy[1]]);
    }
  }

  private SerializingDataBuilder builder() {
    when(observable.getUrn()).thenReturn("geography:Elevation");
    return new SerializingDataBuilder("elevation", observable, null, grid, null);
  }

  @Test void avroJobRoundTripWritesTheRequestedShardInTheDestinationCurve() throws Exception {
    var resource = new ResourceImpl();
    resource.setUrn("local:test:rasters:elevation#bandMixer=max_value");
    resource.setAdapterType("raster");
    resource.setType(Artifact.Type.NUMBER);
    var scope = mock(ServiceContextScope.class);
    when(scope.getJobManager()).thenReturn(new JobManager());
    var reasoner = mock(Reasoner.class);
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    when(reasoner.resolveObservable("geography:Elevation")).thenReturn(observable);
    when(observable.getUrn()).thenReturn("geography:Elevation");
    var target = mock(Observation.class);
    when(target.getObservable()).thenReturn(observable);
    when(target.getGeometry()).thenReturn(Geometry.create("S2(30,20)"));

    var provider = mock(ResourcesProvider.class);
    var registry = mock(ComponentRegistry.class);
    when(provider.getComponentRegistry()).thenReturn(registry);
    var adapter = mock(Adapter.class);
    var descriptor = new AdapterDescriptor();
    descriptor.setFillCurve(Data.FillCurve.D2_XY);
    when(adapter.getAdapterInfo()).thenReturn(descriptor);
    var implementation = new ComponentRegistry.ServiceImplementation();
    implementation.method = getClass().getMethod("encode", Storage.DoubleScanner.class);
    when(registry.implementation(adapter.getEncoder())).thenReturn(implementation);
    when(registry.getAdapter(eq("raster"), any(), same(scope))).thenReturn(adapter);
    when(provider.retrieveResource(eq(List.of(resource.getUrn())), same(scope))).thenReturn(resource);
    when(adapter.validate(any(), same(scope), any())).thenReturn(true);
    when(adapter.encode(any(), any(), isNull(), any(), any(), any(), same(observable), any(), any(), same(scope)))
        .thenAnswer(call -> {
          assertEquals("date.digest", call.getArgument(0, ResourceImpl.class).getMetadata().get(ResourceTime.BINDING));
          assertEquals(grid.encode(), call.getArgument(1, Geometry.class).encode());
          var urn = call.getArgument(7, org.integratedmodelling.klab.api.knowledge.Urn.class);
          assertEquals("max_value", urn.getParameters().get("bandMixer"));
          encode(call.getArgument(4, Storage.DoubleScanner.class));
          return true;
        });
    when(provider.contextualize(any(), any(), any(), isNull(), isNull(), same(scope))).thenCallRealMethod();
    when(provider.contextualizeSynchronous(any(), any(), any(), isNull(), isNull(), same(scope))).thenCallRealMethod();

    var invocation = ResourceTime.detached(resource);
    invocation.getMetadata().put(ResourceTime.BINDING, "date.digest");
    var transfer = remoteJob(invocation, target, scope, provider);
    assertFalse(resource.getMetadata().containsKey(ResourceTime.BINDING));
    var dest = NumericResourceBuffer.create(grid, Data.FillCurve.D2_YX, Storage.FloatScanner.class);
    new WrappingDataBuilder(transfer.data(), target, null, dest, "raster", scope).fillShards();
    var reencoded = (BaseDataImpl) builder().build(dest::finish);
    assertEquals(List.of(8f, 3f, 0f, -2f, -3f, Float.NaN), reencoded.asInstance().getFloatData());
    assertEquals(6, transfer.data().size());
    System.out.println("Remote job NUMBER bytes " + transfer.bytes());
    assertTrue(transfer.bytes() >= 6 * Double.BYTES && transfer.bytes() < 512);
    verify(scope, never()).observation(any(Observable.class));
  }

  public static void encodeTyped(Storage.Scanner output) {}

  @Test void booleanAndConceptJobsPreserveMissingValuesAndRemapTheCurve() throws Exception {
    typedJob(Artifact.Type.BOOLEAN);
    typedJob(Artifact.Type.CONCEPT);
  }

  @SuppressWarnings("unchecked")
  private void typedJob(Artifact.Type type) throws Exception {
    var observable = mock(Observable.class);
    when(observable.getArtifactType()).thenReturn(type);
    var resource = new ResourceImpl();
    resource.setUrn("local:test:rasters:elevation#bandMixer=max_value");
    resource.setAdapterType("raster");
    resource.setType(type);
    var scope = mock(ServiceContextScope.class);
    when(scope.getJobManager()).thenReturn(new JobManager());
    var reasoner = mock(Reasoner.class);
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    when(reasoner.resolveObservable("geography:Elevation")).thenReturn(observable);
    when(observable.getUrn()).thenReturn("geography:Elevation");
    var target = mock(Observation.class);
    when(target.getObservable()).thenReturn(observable);
    when(target.getGeometry()).thenReturn(Geometry.create("S2(30,20)"));

    var root = mock(org.integratedmodelling.klab.api.knowledge.Concept.class);
    var forest = mock(org.integratedmodelling.klab.api.knowledge.Concept.class);
    when(forest.getUrn()).thenReturn("land:Forest");
    when(observable.is(org.integratedmodelling.klab.api.knowledge.SemanticType.CLASS)).thenReturn(true);
    when(reasoner.describedType(observable)).thenReturn(root);
    when(reasoner.resolveConcept("land:Forest")).thenReturn(forest);
    when(reasoner.is(forest,root)).thenReturn(true);
    var provider = mock(ResourcesProvider.class);
    var registry = mock(ComponentRegistry.class);
    when(provider.getComponentRegistry()).thenReturn(registry);
    var adapter = mock(Adapter.class);
    var descriptor = new AdapterDescriptor();
    descriptor.setFillCurve(Data.FillCurve.D2_XY);
    when(adapter.getAdapterInfo()).thenReturn(descriptor);
    var implementation = new ComponentRegistry.ServiceImplementation();
    implementation.method = getClass().getMethod("encodeTyped", Storage.Scanner.class);
    when(registry.implementation(adapter.getEncoder())).thenReturn(implementation);
    when(registry.getAdapter(eq("raster"), any(), same(scope))).thenReturn(adapter);
    when(provider.retrieveResource(eq(List.of(resource.getUrn())), same(scope))).thenReturn(resource);
    when(adapter.validate(any(), same(scope), any())).thenReturn(true);
    when(adapter.encode(any(), any(), isNull(), any(), any(), any(), same(observable), any(), any(), same(scope)))
        .thenAnswer(call -> {
          Storage.Scanner writer = call.getArgument(4);
          var xy = new long[2];
          while (writer.hasNext()) {
            writer.spatialCoordinates(xy);
            if (writer instanceof Storage.BooleanScanner b) {
              if (xy[0]==1) b.addMissing(); else b.add(xy[0]==0);
            } else {
              ((Storage.KeyScanner<org.integratedmodelling.klab.api.knowledge.Concept>)writer)
                  .add(xy[0]==1 ? null : forest);
            }
          }
          return true;
        });
    when(provider.contextualize(any(), any(), any(), isNull(), isNull(), same(scope))).thenCallRealMethod();
    when(provider.contextualizeSynchronous(any(), any(), any(), isNull(), isNull(), same(scope))).thenCallRealMethod();
    var transfer = remoteJob(resource,target,scope,provider);
    var received = assertInstanceOf(org.integratedmodelling.common.data.QualityData.class,transfer.data());
    assertEquals(type,received.type());
    var wrong = NumericResourceBuffer.create(grid,Data.FillCurve.D2_XY,Storage.IntScanner.class);
    assertThrows(IllegalArgumentException.class, () -> NumericResourceBuffer.copyTo(received,wrong));
    assertEquals(0,wrong.position());
    var dest = NumericResourceBuffer.create(grid,Data.FillCurve.D2_YX,
        type == Artifact.Type.BOOLEAN ? Storage.BooleanScanner.class : Storage.KeyScanner.class);
    new WrappingDataBuilder(received,target,null,dest,"raster",scope).fillShards();
    var result = (BaseDataImpl) new SerializingDataBuilder("test",observable,null,grid,null).build(dest::finish);
    if (type == Artifact.Type.BOOLEAN) {
      assertEquals(List.of(1,2,0,1,2,0),result.asInstance().getIntData());
      verify(reasoner,never()).resolveConcept(anyString());
    } else {
      assertEquals(List.of(1,0,1,1,0,1),result.asInstance().getIntData());
      assertEquals("land:Forest",result.dataKey().get(1));
      verify(reasoner).resolveConcept("land:Forest");
      verify(reasoner).is(forest,root);
      when(reasoner.is(forest,root)).thenReturn(false);
      var rejected = NumericResourceBuffer.create(grid,Data.FillCurve.D2_YX,Storage.KeyScanner.class);
      assertThrows(IllegalArgumentException.class, () -> NumericResourceBuffer.copyTo(received,rejected,observable,scope));
      assertEquals(0,rejected.position());
    }
    assertTrue(transfer.bytes()<512);
    System.out.println("Remote job " + type + " bytes " + transfer.bytes());
    verify(scope,never()).observation(any(Observable.class));
    var invalid = received.asInstance();
    invalid.setIntData(List.of(0,0,0,0,0,3));
    assertThrows(IllegalArgumentException.class, () -> BaseDataImpl.create(invalid,List.of()));
    invalid.setDataKey(java.util.Map.of("@klab","unknown/2"));
    assertThrows(IllegalArgumentException.class, () -> BaseDataImpl.create(invalid,List.of()));
  }

  @Test void availabilityPostKeepsTheInvocationAndTargetGeometry() throws Exception {
    var source = new ResourceImpl();
    source.setUrn("local:test:rasters:elevation#band=1");
    source.setAdapterType("raster");
    var scope = mock(ServiceContextScope.class);
    var principal = mock(EngineAuthorization.class);
    when(principal.getScope()).thenReturn(scope);
    var provider = mock(ResourcesProvider.class);
    var resources = mock(ResourcesServer.class);
    when(resources.klabService()).thenReturn(provider);
    var controller = new ResourcesProviderController();
    ReflectionTestUtils.setField(controller, "resourcesServer", resources);
    when(provider.retrieveResource(List.of(source.getUrn()), scope)).thenReturn(source);
    var target = Geometry.create("T1(3){ttype=grid,tstart=1000,tend=3000,tunit=second,tscope=1,tpolicy=physical}");
    when(provider.contextualizeResource(same(source), any(), same(scope))).thenAnswer(call -> {
      var selected = ResourceTime.detached(source);
      ResourceTime.publish(selected, List.of(new ResourceTime.Span(1000, 2000, 1000, "chosen")));
      return selected;
    });
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(ServicesAPI.RESOURCES.CONTEXTUALIZE_RESOURCE, exchange -> {
      try (exchange) {
        var json = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        var request = Utils.Json.parseObject(json,
            org.integratedmodelling.klab.rest.ResourceContextualizationRequest.class);
        var reply = Utils.Json.asString(controller.contextualizeResource(request, principal))
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, reply.length);
        exchange.getResponseBody().write(reply);
      }
    });
    server.start();
    try (var http = Utils.Http.getClient("http://127.0.0.1:" + server.getAddress().getPort(), null)) {
      var client = mock(ResourcesClient.class, CALLS_REAL_METHODS);
      ReflectionTestUtils.setField(client, "client", http);
      var selected = client.contextualizeResource(source, target, null);
      assertEquals("chosen", ResourceTime.evidence(selected).at(1000L).token());
      verify(provider).contextualizeResource(same(source), argThat(g -> g.encode().equals(target.encode())), same(scope));
    } finally { server.stop(0); }
  }

  @Test void objectAdapterReceivesItsUrnRulesAndReturnsSeparatePredicatesInOneDownload() throws Exception {
    var scope = mock(ServiceContextScope.class);
    when(scope.getJobManager()).thenReturn(new JobManager());
    var reasoner = mock(Reasoner.class);
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    when(observable.getUrn()).thenReturn("each test:Site");
    when(reasoner.resolveObservable("each test:Site")).thenReturn(observable);
    var individual = mock(Observable.class);
    when(individual.getUrn()).thenReturn("test:Site");
    var target = mock(Observation.class);
    when(target.getObservable()).thenReturn(observable);
    when(target.getGeometry()).thenReturn(grid);
    var targetBuilder = mock(Observation.Builder.class, RETURNS_SELF);
    when(scope.observation(observable)).thenReturn(targetBuilder);
    when(targetBuilder.register()).thenReturn(target);
    var resource = new ResourceImpl();
    resource.setUrn("local:test:objects:sites#wet=test:Wet&protected=test:Protected");
    resource.setAdapterType("sites");
    resource.setType(Artifact.Type.OBJECT);
    var provider = mock(ResourcesProvider.class);
    var registry = mock(ComponentRegistry.class);
    when(provider.getComponentRegistry()).thenReturn(registry);
    var adapter = mock(Adapter.class);
    when(registry.getAdapter(eq("sites"), any(), same(scope))).thenReturn(adapter);
    when(provider.retrieveResource(eq(List.of(resource.getUrn())), same(scope))).thenReturn(resource);
    when(adapter.validate(eq(resource), same(scope), any())).thenReturn(true);
    when(adapter.encode(eq(resource), any(), isNull(), any(), isNull(), any(), same(observable), any(), any(), same(scope)))
        .thenAnswer(call -> {
          var settings = call.getArgument(7, org.integratedmodelling.klab.api.knowledge.Urn.class).getParameters();
          var output = call.getArgument(3, Data.Builder.class);
          for (int i = 0; i < 3; i++) {
            var predicates = new java.util.ArrayList<String>();
            if (i > 0) predicates.add(settings.get("wet"));
            if (i == 2) predicates.add(settings.get("protected"));
            output.object("site" + i, individual, grid,
                org.integratedmodelling.klab.api.knowledge.Urn.of("test:site" + i), predicates).metadata("row", i);
          }
          return true;
        });
    when(provider.contextualize(any(), any(), any(), isNull(), isNull(), same(scope))).thenCallRealMethod();
    when(provider.contextualizeSynchronous(any(), any(), any(), isNull(), isNull(), same(scope))).thenCallRealMethod();
    var data = remoteJob(resource, target, scope, provider).data();
    assertEquals(List.of(List.of(), List.of("test:Wet"), List.of("test:Protected", "test:Wet")),
        data.children().stream().map(Data::objectPredicates).toList());
    assertEquals(List.of(0, 1, 2), data.children().stream().map(child -> child.metadata().get("row")).toList());
    verify(reasoner, never()).resolveConcept(anyString());
  }

  private record Transfer(Data data, int bytes) {}

  private Transfer remoteJob(ResourceImpl resource, Observation target, ServiceContextScope scope,
      ResourcesProvider provider) throws Exception {
    var resources = mock(ResourcesServer.class);
    when(resources.klabService()).thenReturn(provider);
    var controller = new ResourcesProviderController();
    ReflectionTestUtils.setField(controller, "resourcesServer", resources);
    var principal = mock(EngineAuthorization.class);
    when(principal.getScope()).thenReturn(scope);
    var mvc = MockMvcBuilders.standaloneSetup(controller, new KlabJobController()).build();
    var submissions = new AtomicInteger();
    var downloads = new AtomicInteger();
    var bytes = new AtomicInteger();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      try {
        var path = exchange.getRequestURI().getPath();
        var request = request(HttpMethod.valueOf(exchange.getRequestMethod()), path).principal(principal);
        if (path.equals(ServicesAPI.RESOURCES.CONTEXTUALIZE)) {
          submissions.incrementAndGet();
          var binding = exchange.getRequestHeaders().getFirst(ResourceTime.HEADER);
          if (binding != null) request.header(ResourceTime.HEADER, binding);
          request.contentType("application/octet-stream").content(exchange.getRequestBody().readAllBytes());
        }
        var result = mvc.perform(request).andReturn().getResponse();
        var body = result.getContentAsByteArray();
        if (path.startsWith("/jobs/retrieveData/")) {
          downloads.incrementAndGet();
          bytes.set(body.length);
        }
        if (result.getContentType() != null) exchange.getResponseHeaders().set("Content-Type", result.getContentType());
        exchange.sendResponseHeaders(result.getStatus(), body.length);
        exchange.getResponseBody().write(body);
      } catch (Exception e) {
        exchange.sendResponseHeaders(500, -1);
        throw new java.io.IOException(e);
      } finally {
        exchange.close();
      }
    });
    server.start();
    try (var http = Utils.Http.getClient("http://127.0.0.1:" + server.getAddress().getPort(), null)) {
      var client = mock(ResourcesClient.class, CALLS_REAL_METHODS);
      ReflectionTestUtils.setField(client, "client", http);
      var data = client.contextualize(resource, target, grid, null, null, null).get(15, TimeUnit.SECONDS);
      assertEquals(1, submissions.get());
      assertEquals(1, downloads.get());
      return new Transfer(data, bytes.get());
    } finally { server.stop(0); }
  }

  @Test void missingIncompleteAndIncompatiblePayloadsCannotWriteAPartialShard() {
    var destination = NumericResourceBuffer.create(grid, Data.FillCurve.D2_XY, Storage.DoubleScanner.class);
    var shortBuffer = NumericResourceBuffer.create(grid, Data.FillCurve.D2_XY, Storage.DoubleScanner.class);
    ((Storage.DoubleScanner) shortBuffer).add(42);
    assertThrows(IllegalStateException.class, () -> builder().build(shortBuffer::finish));
    assertThrows(IllegalArgumentException.class, () -> NumericResourceBuffer.copyTo(builder().build(), destination));

    var error = builder();
    error.notification(Notification.error("Fixture encoder failed"));
    var record = ((BaseDataImpl) error.build()).asInstance();
    var received = BaseDataImpl.create(record, List.of());
    var wrapped = new WrappingDataBuilder(received, null, null, destination, "raster", null).fillShards();
    assertTrue(received.empty());
    assertEquals("Fixture encoder failed", wrapped.getNotifications().iterator().next().getMessage());

    encode((Storage.DoubleScanner) destination);
    var data = (BaseDataImpl) builder().build(destination::finish);
    var dest = NumericResourceBuffer.create(grid, Data.FillCurve.D2_XY, Storage.LongScanner.class);
    assertThrows(IllegalArgumentException.class, () -> NumericResourceBuffer.copyTo(data, dest));
    data.asInstance().setDoubleData(List.of(1d));
    assertThrows(IllegalArgumentException.class, () -> NumericResourceBuffer.copyTo(
        BaseDataImpl.create(data.asInstance(), List.of()), dest));
    assertEquals(0, dest.position());
  }

  @Test void integralResourcePreservesLongsAboveDoublePrecision() {
    var buffer = NumericResourceBuffer.create(grid, Data.FillCurve.D2_XY, Storage.LongScanner.class);
    long high = (1L << 54) + 1;
    while (buffer.hasNext()) ((Storage.LongScanner) buffer).add(high + buffer.position());
    var received = builder().build(buffer::finish);
    var dest = NumericResourceBuffer.create(grid, Data.FillCurve.D2_XY, Storage.LongScanner.class);
    NumericResourceBuffer.copyTo(received, dest);
    var iterator = (java.util.PrimitiveIterator.OfLong) builder().build(dest::finish);
    for (int i = 0; i < 6; i++) assertEquals(high + i, iterator.nextLong());
    assertFalse(iterator.hasNext());
  }
}
