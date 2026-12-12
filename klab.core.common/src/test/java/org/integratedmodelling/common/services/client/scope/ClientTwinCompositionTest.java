package org.integratedmodelling.common.services.client.scope;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.integratedmodelling.common.services.client.BaseServiceClient;
import org.integratedmodelling.common.services.client.RuntimeClient;
import org.integratedmodelling.common.services.client.engine.EngineImpl;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.WorldviewCommitment;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinLinkPolicy;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ClientTwinCompositionTest {
  private static final UUID KEY = UUID.fromString("6c082c73-4df7-4430-acc3-ad74e46c4ee1");
  private ClientUserScope caller;
  private RuntimeClient a, b;
  private ClientContextScope left, right;

  @Test void compositionWatchUsesAuthenticatedBodylessRequests() throws Exception {
    var calls = new CopyOnWriteArrayList<String>();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      calls.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
          + exchange.getRequestHeaders().getFirst("Authorization") + " " + exchange.getRequestBody().readAllBytes().length);
      exchange.sendResponseHeaders(204, -1);
      exchange.close();
    });
    server.start();
    try (var http = Utils.Http.getClient("http://127.0.0.1:" + server.getAddress().getPort(), null)) {
      var field = BaseServiceClient.class.getDeclaredField("client");
      field.setAccessible(true);
      field.set(a, http);
      doCallRealMethod().when(a).watchComposition(anyString(), anyString(), anyBoolean(), any());
      a.watchComposition("session.child", "session.composed", true, caller);
      a.watchComposition("session.child", "session.composed", false, caller);
      var expected = " /api/v1/twin-deployments/session.child/federated-events/session.composed caller-credential 0";
      assertEquals(List.of("PUT" + expected, "DELETE" + expected), calls);
    } finally {
      server.stop(0);
    }
  }

  private ClientUserScope caller() {
    var identity = mock(UserIdentity.class);
    when(identity.getId()).thenReturn("caller-credential");
    when(identity.getUsername()).thenReturn("caller");
    when(identity.getData()).thenReturn(Parameters.create());
    var engine = mock(EngineImpl.class, RETURNS_DEEP_STUBS);
    when(engine.getSettings().get(Setting.DO_NOT_CREATE_A_DEFAULT_OBSERVER, Boolean.class)).thenReturn(true);
    var caller = spy(new ClientUserScope(identity, engine));
    doReturn(List.of()).when(caller).getServices(KlabService.class);
    return caller;
  }

  private RuntimeClient runtime(String id) throws Exception {
    var host = mock(RuntimeClient.class);
    when(host.serviceId()).thenReturn(id);
    when(host.getUrl()).thenReturn(URI.create("http://127.0.0.1/runtime").toURL());
    return host;
  }

  private ClientContextScope source(ClientUserScope caller, RuntimeClient host, String id) {
    var session = new ClientSessionScope(caller, "session", host).withId("session");
    var config = DigitalTwin.Configuration.builder().id(id).serviceId(host.serviceId()).build();
    var scope = new ClientContextScope(session, host, config);
    scope.setFromConfiguration(config);
    scope.createDigitalTwin(id);
    return scope;
  }

  @BeforeEach void openSources() throws Exception {
    caller = caller();
    a = runtime("runtime-a");
    b = runtime("runtime-b");
    left = source(caller, a, "session.source");
    right = source(caller, b, "session.source");
    doReturn(left.getParentScope()).when(caller).getUserSession(a);
  }

  @AfterEach void closeSources() {
    left.closePeer();
    right.closePeer();
  }

  private Observation observation(long id) {
    var observation = new ObservationImpl();
    observation.setId(id);
    return observation;
  }

  @Test void linkManagementSendsOwnerCredentialsAndPreservesAnExplicitEmptyList() throws Exception {
    var calls=new CopyOnWriteArrayList<String>();
    var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
    var initial=new TwinLinkPolicy(0,List.of());
    var installed=new TwinLinkPolicy(1,List.of());
    server.createContext(ServicesAPI.RUNTIME.TWIN_LINKS.replace("{id}",left.getId()),exchange -> {
      var method=exchange.getRequestMethod();
      calls.add(method+" "+exchange.getRequestHeaders().getFirst("Authorization"));
      if (method.equals("POST")) calls.add(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
      var body=Utils.Json.asString(method.equals("POST") ? installed : initial).getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type","application/json");
      exchange.sendResponseHeaders(200,body.length);
      try (var out=exchange.getResponseBody()) { out.write(body); }
    });
    server.start();
    try (var http=Utils.Http.getClient("http://127.0.0.1:"+server.getAddress().getPort(),null)) {
      var field=BaseServiceClient.class.getDeclaredField("client");
      field.setAccessible(true);
      field.set(a,http);
      doCallRealMethod().when(a).twinLinks(any(),any());
      doCallRealMethod().when(a).setTwinLinks(any(),any(),any());
      assertEquals(initial,a.twinLinks(left.getId(),caller));
      assertEquals(installed,a.setTwinLinks(left.getId(),initial,caller));
      assertEquals(List.of("GET caller-credential","POST caller-credential"),calls.subList(0,2));
      assertEquals(initial,new com.fasterxml.jackson.databind.ObjectMapper()
          .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
          .readValue(calls.get(2),TwinLinkPolicy.class));
    } finally { server.stop(0); }
  }

  @Test void sourceExportUsesTheAuthenticatedUserAndPreservesAnExpiredCursor() throws Exception {
    var open = SourceExport.Request.open(left.prepareComposition(right,KEY).left());
    var grant = new SourceExport.Grant(KEY,100,0,UUID.randomUUID(),UUID.randomUUID(),null);
    var reply = new SourceExport.Reply(1,"runtime-a",left.getId(),UUID.randomUUID(),KEY,null,grant,null,false);
    var requests = new CopyOnWriteArrayList<SourceExport.Request>();
    var auth = new CopyOnWriteArrayList<String>();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
    server.createContext(ServicesAPI.RUNTIME.SOURCE_EXPORT,exchange -> {
      var r = Utils.Json.parseObject(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8),
          SourceExport.Request.class);
      requests.add(r);
      auth.add(exchange.getRequestHeaders().getFirst("Authorization"));
      var body = Utils.Json.asString(reply).getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type","application/json");
      exchange.sendResponseHeaders(r.operation() == SourceExport.Operation.OPEN ? 200 : 410,body.length);
      try (var out = exchange.getResponseBody()) { out.write(body); }
    });
    server.start();
    try (var http = Utils.Http.getClient("http://127.0.0.1:" + server.getAddress().getPort(),null)) {
      var field = BaseServiceClient.class.getDeclaredField("client");
      field.setAccessible(true);
      field.set(a,http);
      doCallRealMethod().when(a).exportSource(any(),any());
      assertEquals(reply,a.exportSource(open,caller));
      var next = reply.resume(SourceExport.Operation.CHANGES,grant.changesStart(),2);
      assertEquals(410,assertThrows(Utils.Http.Client.RequestFailure.class, () -> a.exportSource(next,caller)).getStatus());
      assertEquals(List.of(open,next),requests);
      assertEquals(List.of("caller-credential","caller-credential"),auth);
    } finally { server.stop(0); }
  }

  @Test void preparesOrderedFocusedSelectionsWithoutResolvingThem() {
    var nested = left.within(observation(11)).within(observation(22)).within(observation(22));
    var observed = spy(right);
    doReturn(33L).when(observed).getObserverId();
    var request = ((ClientContextScope) nested).prepareComposition(observed, KEY);
    assertEquals(new TwinComposition.Source("runtime-a", "session.source", List.of(11L, 22L), null), request.left());
    assertEquals(new TwinComposition.Source("runtime-b", "session.source", List.of(), 33L), request.right());
    assertEquals(request, Utils.Json.parseObject(Utils.Json.asString(request), TwinComposition.class));
    verify(observed, never()).getObserver();
    verify(a, never()).composeContexts(any(), any());
    verify(b, never()).composeContexts(any(), any());
  }

  @Test void scientificBuilderPostsOnceToItsBoundHostWithTheComposedScope() throws Exception {
    var composition=source(caller,a,"session"+TwinComposition.PROJECTION_PREFIX+KEY);
    var concept=new org.integratedmodelling.common.knowledge.ConceptImpl();
    concept.setUrn("hydrology:Runoff");
    concept.setType(java.util.EnumSet.of(org.integratedmodelling.klab.api.knowledge.SemanticType.QUALITY));
    var observable=new org.integratedmodelling.common.knowledge.ObservableImpl();
    observable.setUrn(concept.getUrn()); observable.setSemantics(concept);
    var captures=new CopyOnWriteArrayList<String>();
    var httpServer=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
    httpServer.createContext(ServicesAPI.RUNTIME.COMPOSITION_OBSERVATION,call -> {
      try (call) {
        var wire=Utils.Json.parseObject(new String(call.getRequestBody().readAllBytes(),StandardCharsets.UTF_8),
            org.integratedmodelling.klab.api.services.resolver.objects.ResolutionRequest.class);
        captures.add(call.getRequestHeaders().getFirst(ServicesAPI.SCOPE_HEADER));
        captures.add(call.getRequestHeaders().getFirst("Authorization"));
        var result=(ObservationImpl)wire.getObservation();
        captures.add(result.getMetadata().get(org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.CALCULATION).toString());
        result.setId(41); result.setUrn(composition.getId()+".41"); result.setStorageRevision("b".repeat(64));
        var bytes=Utils.Json.asString(result).getBytes(StandardCharsets.UTF_8);
        call.getResponseHeaders().set("Content-Type","application/json");
        call.sendResponseHeaders(200,bytes.length); call.getResponseBody().write(bytes);
      }
    });
    httpServer.start();
    try (var http=Utils.Http.getClient("http://127.0.0.1:"+httpServer.getAddress().getPort(),null)) {
      var field=BaseServiceClient.class.getDeclaredField("client"); field.setAccessible(true); field.set(a,http);
      doCallRealMethod().when(a).submit(any(),any());
      var result=composition.observation(observable).metadata(org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.CALCULATION,"selected")
          .submit().get(15,java.util.concurrent.TimeUnit.SECONDS);
      assertEquals(41,result.getId());
      assertEquals(List.of(composition.getId(),"caller-credential","selected"),captures);
      verify(b,never()).submit(any(),any());
    } finally { httpServer.stop(0); composition.closePeer(); }
  }

  @Test void rejectsUnrepresentableAndDetachedSourcesBeforeDispatch() {
    assertThrows(IllegalArgumentException.class, () -> left.connect((ContextScope) null));
    assertThrows(IllegalArgumentException.class, () -> left.connect(left.within(null)));
    assertThrows(IllegalArgumentException.class, () -> left.connect(right.within(observation(-5))));
    assertThrows(UnsupportedOperationException.class, () -> left.connect(right.between(observation(1), observation(2))));
    var constrained = right.withResolutionConstraints(ResolutionConstraint.of(ResolutionConstraint.Type.Scenarios, "dry"));
    assertThrows(UnsupportedOperationException.class, () -> left.connect(constrained));
    var inTransaction = spy(right);
    doReturn("in-flight").when(inTransaction).getTransactionId();
    assertThrows(IllegalStateException.class, () -> left.connect(inTransaction));
    var aCommitment = new WorldviewCommitment(1, "wv", Map.of("root", "1".repeat(64)));
    var bCommitment = new WorldviewCommitment(1, "wv", Map.of("root", "2".repeat(64)));
    ((ConfigurationImpl) left.getConfiguration()).setWorldviewCommitment(aCommitment);
    ((ConfigurationImpl) right.getConfiguration()).setWorldviewCommitment(bCommitment);
    assertThrows(IllegalArgumentException.class, () -> left.connect(right));
    ((ConfigurationImpl) right.getConfiguration()).setWorldviewCommitment(
        new WorldviewCommitment(1, "other-loaded-instance", aCommitment.ontologies()));
    assertDoesNotThrow(() -> left.prepareComposition(right, KEY));
    var child = right.within(null);
    right.closePeer();
    assertThrows(IllegalStateException.class, () -> left.connect(child));
    verify(a, never()).composeContexts(any(), any());
    verify(b, never()).composeContexts(any(), any());
  }

  @Test void refusesNullForeignMismatchedAndSourceReceiptsBeforeAttaching() {
    var request = left.prepareComposition(right, KEY);
    when(a.composeContexts(request, caller)).thenReturn(
        null, new TwinComposition.Activated(KEY, "runtime-b", "session.c"),
        new TwinComposition.Activated(UUID.randomUUID(), "runtime-a", "session.c"),
        new TwinComposition.Activated(KEY, "runtime-a", "session.source"));
    for (int attempt = 0; attempt < 4; attempt++)
      assertThrows(IllegalStateException.class, () -> left.connect(right, KEY));
    verify(a, never()).connectContext(any(), any());
  }

  @Test void ordinaryConnectStartsANewIntentAndReturnsTheHostsNewScope() {
    var first = source(caller, a, "session.first");
    var second = source(caller, a, "session.second");
    try {
      var keys = new java.util.LinkedHashSet<UUID>();
      var results = List.of(first, second).iterator();
      when(a.composeContexts(any(), same(caller))).thenAnswer(call -> {
        var request = call.getArgument(0, TwinComposition.class);
        assertTrue(keys.add(request.requestId()));
        return new TwinComposition.Activated(request.requestId(), "runtime-a", results.next().getId());
      });
      when(a.connectContext(any(), same(caller))).thenReturn(first, second);
      clearInvocations(a);
      assertSame(first, left.connect(right));
      assertSame(second, left.connect(right));
      assertEquals(2, keys.size());
      verify(a,never()).serviceId(); // Already captured by the attached source handle.
    } finally {
      first.closePeer();
      second.closePeer();
    }
  }

  @Test void composedHandlesKeepTheirOwnRoutesWhenJoinedOnAThirdHost() throws Exception {
    var coordinator=runtime("runtime-c");
    var west=source(caller,a,"west"+TwinComposition.PROJECTION_PREFIX+UUID.randomUUID());
    var east=source(caller,b,"east"+TwinComposition.PROJECTION_PREFIX+UUID.randomUUID());
    var joint=source(caller,coordinator,"joint"+TwinComposition.PROJECTION_PREFIX+UUID.randomUUID());
    try {
      var request=new TwinComposition(TwinComposition.READ_ONLY_VERSION,KEY,
          new TwinComposition.Source("runtime-a",west.getId(),List.of(),null),
          new TwinComposition.Source("runtime-b",east.getId(),List.of(),null)).onHost("runtime-c");
      when(coordinator.composeContexts(request,caller)).thenReturn(
          new TwinComposition.Activated(KEY,"runtime-c",joint.getId()));
      when(coordinator.connectContext(any(),same(caller))).thenReturn(joint);
      assertSame(joint,west.connectReadOnlyOn(coordinator,east,KEY));
      assertSame(joint,request.connect(coordinator,caller));
      verify(a,never()).connectContext(any(),any());
      verify(b,never()).connectContext(any(),any());
      verify(a,never()).composeContexts(any(),any());
      verify(b,never()).composeContexts(any(),any());
    } finally {
      west.closePeer();
      east.closePeer();
      joint.closePeer();
    }
  }

  @Test void explicitCoordinatorReceivesAndAttachesWithoutOwningAnInput() throws Exception {
    var coordinator = runtime("runtime-c");
    var composed = source(caller,coordinator,"session.composed");
    var extra = source(caller,b,"session.more");
    try {
      var pair = left.prepareComposition(right, KEY);
      assertFalse(Utils.Json.asString(pair).contains("coordinatorId"));
      assertEquals(pair, pair.onHost("runtime-a"));
      var selected = pair.onHost("runtime-c");
      assertEquals(selected,Utils.Json.parseObject(Utils.Json.asString(selected),TwinComposition.class));
      var activated = new TwinComposition.Activated(KEY,"runtime-c",composed.getId());
      when(coordinator.composeContexts(selected,caller)).thenReturn(
          new TwinComposition.Activated(KEY,"runtime-a",composed.getId()), activated);
      when(coordinator.connectContext(any(),same(caller))).thenReturn(composed);
      assertThrows(IllegalStateException.class, () -> left.connectOn(coordinator,right,KEY));
      verify(coordinator,never()).connectContext(any(),any());
      assertSame(composed,left.connectOn(coordinator,right,KEY));
      var multi = new TwinComposition(4, UUID.randomUUID(), pair.left(),pair.right(),
          List.of(left.prepareComposition(extra,KEY).right()),"runtime-c");
      when(coordinator.composeContexts(multi,caller)).thenReturn(
          new TwinComposition.Activated(multi.requestId(),"runtime-c",composed.getId()));
      assertSame(composed,left.connectOn(coordinator,List.of(right,extra),TwinComposition.Mode.READ_ONLY,multi.requestId()));
      verify(coordinator,times(2)).connectContext(argThat(c -> "runtime-c".equals(c.getServiceId())),same(caller));
      verify(a,never()).composeContexts(any(),any());
      verify(b,never()).composeContexts(any(),any());
    } finally {
      composed.closePeer();
      extra.closePeer();
    }
  }

  @Test void multiSourceIntentKeepsOrderAndPairWireFormat() {
    var third=source(caller,b,"session.third");
    var composed=source(caller,a,"session.composed");
    try {
      var pair=left.prepareComposition(right,KEY);
      var wire=Utils.Json.asString(pair);
      assertFalse(wire.contains("additional"));
      assertEquals(pair,Utils.Json.parseObject(wire,TwinComposition.class));
      var request=new TwinComposition(3,KEY,pair.left(),pair.right(),
          List.of(left.prepareComposition(third,KEY).right()));
      assertEquals(request,Utils.Json.parseObject(Utils.Json.asString(request),TwinComposition.class));
      assertThrows(IllegalArgumentException.class,() -> left.connectAll(List.of(right,right),KEY));
      assertThrows(IllegalArgumentException.class,() -> left.connectAll(java.util.Collections.nCopies(16,third),KEY));
      assertThrows(IllegalArgumentException.class,() -> new TwinComposition(2,KEY,pair.left(),pair.right(),request.additional()));
      verify(a,never()).composeContexts(any(),any());
      var activation=new TwinComposition.Activated(KEY,a.serviceId(),composed.getId());
      when(a.composeContexts(request,caller)).thenReturn(activation);
      when(a.connectContext(any(),same(caller))).thenReturn(composed);
      assertSame(composed,left.connectAll(List.of(right,third),KEY));
      verify(a).composeContexts(request,caller);
    } finally { third.closePeer(); composed.closePeer(); }
  }

  @Test void explicitlyRequestsReadOnlyAndRechecksCachedProjectionReads() {
    var c = source(caller,a,"session"+TwinComposition.PROJECTION_PREFIX+KEY);
    try {
      var command = new TwinComposition(2,KEY,left.prepareComposition(right,KEY).left(),left.prepareComposition(right,KEY).right());
      var activation = new TwinComposition.Activated(KEY,a.serviceId(),c.getId());
      when(a.composeContexts(command,caller)).thenReturn(activation);
      when(a.connectContext(any(),same(caller))).thenReturn(c);
      assertSame(c,left.connectReadOnly(right,KEY));
      var imported = observation(17);
      doReturn(List.of(imported)).doThrow(new IllegalStateException("Origin permission revoked"))
          .when(a).queryKnowledgeGraph(any(),same(c));
      assertEquals(17,c.getObservation(17).getId());
      assertThrows(IllegalStateException.class,() -> c.getObservation(17));
      verify(a,times(2)).queryKnowledgeGraph(any(),same(c));
    } finally { c.closePeer(); }
  }

  @ParameterizedTest
  @CsvSource({"200,session.composed", "200,session.other", "501,unused", "403,unused", "404,unused"})
  void usesCallerAuthorityAndOnlyAttachesTheActivatedTwin(int status, String descriptorId) throws Exception {
    var descriptor = DigitalTwin.Configuration.builder().id(descriptorId).name("C")
        .serviceId(a.serviceId()).build();
    var paths = new CopyOnWriteArrayList<String>();
    var requests = new CopyOnWriteArrayList<String>();
    var auth = new CopyOnWriteArrayList<String>();
    var scopeHeaders = new CopyOnWriteArrayList<String>();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      var path = exchange.getRequestURI().getPath();
      var payload = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      paths.add(path);
      auth.add(exchange.getRequestHeaders().getFirst("Authorization"));
      var composing = ServicesAPI.RUNTIME.COMPOSE_CONTEXTS.equals(path);
      if (composing) {
        requests.add(payload);
        scopeHeaders.add(exchange.getRequestHeaders().getFirst(ServicesAPI.SCOPE_HEADER));
      }
      var receipt = new TwinComposition.Activated(KEY, "runtime-a", "session.composed");
      var body = (composing && status != 200 ? "{}" : Utils.Json.asString(composing ? receipt : descriptor))
          .getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(composing ? status : 200, body.length);
      try (var out = exchange.getResponseBody()) { out.write(body); }
    });
    server.start();
    ClientContextScope composed = null;
    try (var http = Utils.Http.getClient("http://127.0.0.1:" + server.getAddress().getPort(), null)) {
      var field = BaseServiceClient.class.getDeclaredField("client");
      field.setAccessible(true);
      field.set(a, http);
      doCallRealMethod().when(a).composeContexts(any(), any());
      doCallRealMethod().when(a).connectContext(any(), any());
      if (status == 200) {
        if ("session.composed".equals(descriptorId)) {
          composed = (ClientContextScope) left.connect(right, KEY);
          assertEquals(descriptorId, composed.getDigitalTwin().getContextId());
          assertSame(composed, ClientScopeManager.INSTANCE.getScope("runtime-a", descriptorId, "caller", ClientContextScope.class));
        } else {
          assertThrows(IllegalStateException.class, () -> left.connect(right, KEY));
          assertNull(ClientScopeManager.INSTANCE.getScope("runtime-a", descriptorId, "caller", ClientContextScope.class));
        }
        assertEquals(List.of(ServicesAPI.RUNTIME.COMPOSE_CONTEXTS, ServicesAPI.RUNTIME.CONNECT), paths);
      } else {
        if (status == 501) assertThrows(UnsupportedOperationException.class, () -> left.connect(right, KEY));
        else assertEquals(status, assertThrows(Utils.Http.Client.RequestFailure.class, () -> left.connect(right, KEY)).getStatus());
        assertEquals(List.of(ServicesAPI.RUNTIME.COMPOSE_CONTEXTS), paths);
      }
      assertEquals(List.of(Utils.Json.asString(left.prepareComposition(right, KEY))), requests);
      assertFalse(requests.getFirst().contains("credential"));
      assertNull(scopeHeaders.getFirst());
      assertTrue(auth.stream().allMatch("caller-credential"::equals));
      verify(b, never()).composeContexts(any(), any());
      verify(b, never()).connectContext(any(), any());
      if (status == 501) {
        // The first request warms the transport. Retry the identical intent from fresh handles.
        var warmNanos = new long[3];
        for (int i = 0; i < warmNanos.length; i++) {
          var trialLeft = source(caller, a, "session.source");
          var trialRight = source(caller, b, "session.source");
          try {
            long start = System.nanoTime();
            assertThrows(UnsupportedOperationException.class, () -> trialLeft.connect(trialRight, KEY));
            warmNanos[i] = System.nanoTime() - start;
          } finally {
            trialLeft.closePeer();
            trialRight.closePeer();
          }
        }
        assertEquals(Collections.nCopies(4, requests.getFirst()), requests);
        assertEquals(Collections.nCopies(4, ServicesAPI.RUNTIME.COMPOSE_CONTEXTS), paths);
        Arrays.sort(warmNanos);
        System.out.printf("Composition HTTP 501: %d bytes/request, warm median %.3f ms (%.3f-%.3f)%n",
            requests.getFirst().getBytes(StandardCharsets.UTF_8).length,
            warmNanos[1] / 1e6, warmNanos[0] / 1e6, warmNanos[2] / 1e6);
      }
    } finally {
      if (composed != null) composed.closePeer();
      server.stop(0);
    }
    assertFalse(left.getDigitalTwin().isDisposed());
    assertFalse(right.getDigitalTwin().isDisposed());
  }
}
