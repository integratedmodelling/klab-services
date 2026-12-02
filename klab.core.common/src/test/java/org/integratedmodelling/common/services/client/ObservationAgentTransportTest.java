package org.integratedmodelling.common.services.client;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.common.runtime.actors.AgentImpl;
import org.integratedmodelling.common.services.client.engine.EngineImpl;
import org.integratedmodelling.common.services.client.scope.ClientContextScope;
import org.integratedmodelling.common.services.client.scope.ClientSessionScope;
import org.integratedmodelling.common.services.client.scope.ClientUserScope;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.junit.jupiter.api.Test;

class ObservationAgentTransportTest {
  private static ClientContextScope context(RuntimeService runtime) {
    doReturn(Utils.URLs.newURL("http://127.0.0.1")).when(runtime).getUrl();
    var user = mock(UserIdentity.class);
    when(user.getId()).thenReturn("alice");
    when(user.getUsername()).thenReturn("alice");
    when(user.getData()).thenReturn(Parameters.create());
    var session = new ClientSessionScope(new ClientUserScope(user, null), "session", runtime).withId("session");
    var configuration = DigitalTwin.Configuration.builder().id("session.bound").name("Bound").build();
    var root = new ClientContextScope(session, runtime, configuration);
    root.setId(configuration.getId());
    return root;
  }

  private static AgentImpl connectedHandle(String urn) {
    var handle = mock(AgentImpl.class);
    when(handle.getUrn()).thenReturn(urn);
    when(handle.isMessagingConnected()).thenReturn(true);
    when(handle.connect(any())).thenReturn(true);
    return handle;
  }

  @Test void focusedViewsShareOneSubscriptionPerObservationAndCloseItWithTheTwin() {
    var root = context(mock(RuntimeService.class));
    var target = new ObservationImpl();
    target.setId(42L);
    var first = (ClientContextScope) root.within(target);
    var second = (ClientContextScope) root.within(target);
    var before = connectedHandle("actor.before");
    var duplicate = connectedHandle("actor.before");
    var after = connectedHandle("actor.after");
    var other = connectedHandle("actor.other");
    assertSame(before, first.connectObservationAgent(42L, before));
    assertSame(before, second.connectObservationAgent(42L, duplicate));
    verify(duplicate, never()).connect(any());
    assertSame(other, root.connectObservationAgent(43L, other));
    assertSame(after, second.connectObservationAgent(42L, after));
    verify(before).disconnect();
    assertNull(first.connectObservationAgent(43L, null));
    verify(other).disconnect();
    root.closePeer();
    verify(after).disconnect();
    assertNull(first.connectObservationAgent(42L, duplicate));
    verify(duplicate, never()).connect(any());
  }

  @Test void rootLookupUsesItsConfigurationAndNeverLeaksIntoAnUnboundObservation() {
    var runtime = mock(RuntimeService.class);
    var root = context(runtime);
    assertNull(root.getAgent());
    verify(runtime, never()).getContextAgent(any());
    ((org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl) root.getConfiguration())
        .setBehaviorUrn("example.twin");
    var first = connectedHandle("twin.first");
    var resumed = connectedHandle("twin.resumed");
    when(runtime.getContextAgent(root)).thenReturn(first, resumed);
    assertSame(first, root.getAgent());
    assertSame(resumed, root.getAgent());
    var passive = new ObservationImpl();
    passive.setId(42L);
    assertNull(root.within(passive).getAgent());
    verify(runtime, times(2)).getContextAgent(root);
    verify(runtime, never()).getObservationAgent(anyLong(), any());
  }

  @Test void coldReconnectAdvertisesOnceAndRetriesWithTheSameScope() throws Exception {
    var runtime = mock(RuntimeClient.class, CALLS_REAL_METHODS);
    doReturn("test.runtime").when(runtime).serviceId();
    doReturn(true).when(runtime).isLocal();
    doReturn(null).when(runtime).status();
    var root = context(runtime);
    var caller = mock(org.integratedmodelling.klab.api.scope.UserScope.class);
    var identity = root.getUser();
    when(caller.getUser()).thenReturn(identity);
    var engine = mock(EngineImpl.class, RETURNS_DEEP_STUBS);
    when(engine.getSettings().get(Setting.DO_NOT_CREATE_A_DEFAULT_OBSERVER, Boolean.class)).thenReturn(true);
    var session = new ClientSessionScope(new ClientUserScope(identity, engine), "session", runtime).withId("session");
    when(caller.getUserSession(runtime)).thenReturn(session);
    var reasoner = mock(org.integratedmodelling.klab.api.services.Reasoner.class);
    when(reasoner.serviceId()).thenReturn("test.reasoner");
    when(reasoner.getUrl()).thenReturn(Utils.URLs.newURL("http://127.0.0.1/reasoner"));
    when(caller.getServices(org.integratedmodelling.klab.api.services.KlabService.class))
        .thenReturn(List.of(runtime, reasoner));
    var requests = new java.util.concurrent.CopyOnWriteArrayList<String>();
    var advertisement = new AtomicReference<byte[]>();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var mapper = JacksonConfiguration.newObjectMapper();
    var pending = mapper.writeValueAsBytes(DigitalTwin.Configuration.builder().build());
    var ready = mapper.writeValueAsBytes(root.getConfiguration());
    server.createContext(ServicesAPI.RUNTIME.CONNECT, exchange -> {
      requests.add("connect:" + exchange.getRequestHeaders().getFirst(ServicesAPI.SCOPE_ADVERTISEMENT_HEADER));
      if (advertisement.get() == null) exchange.getResponseHeaders().set(ServicesAPI.SCOPE_ADVERTISEMENT_HEADER, "required");
      byte[] body = advertisement.get() == null ? pending : ready;
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(200, body.length);
      try (var out = exchange.getResponseBody()) { out.write(body); }
    });
    server.createContext(ServicesAPI.NOTIFY_USER_SCOPE, exchange -> {
      requests.add("advertise:" + exchange.getRequestHeaders().getFirst(ServicesAPI.USERNAME_HEADER));
      advertisement.set(exchange.getRequestBody().readAllBytes());
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(200, 4);
      try (var out = exchange.getResponseBody()) { out.write(new byte[]{'t','r','u','e'}); }
    });
    server.start();
    try (var http = Utils.Http.getClient("http://127.0.0.1:" + server.getAddress().getPort(), null)) {
      var field = BaseServiceClient.class.getDeclaredField("client");
      field.setAccessible(true);
      field.set(runtime, http);
      // Close each local peer so the second call takes the HTTP path against the now-warm Runtime.
      for (int attempt = 0; attempt < 2; attempt++) {
        var peer = (ClientContextScope) runtime.connectContext(root.getConfiguration(), caller);
        assertNotNull(peer);
        try {
          assertEquals(root.getId(), peer.getId());
        } finally {
          peer.closePeer();
        }
      }
      assertEquals(List.of("connect:check", "advertise:alice", "connect:check", "connect:check"), requests);
      var sent = JacksonConfiguration.newObjectMapper().readTree(advertisement.get());
      assertEquals(2, sent.get("services").size());
      System.out.println("Cold CONNECT advertised two service routes in " + advertisement.get().length + " bytes");
    } finally {
      server.stop(0);
    }
  }

  @Test void focusedLookupSkipsUnboundRequestsAndRetrievesTheCurrentIncarnation() throws Exception {
    var runtime = mock(RuntimeClient.class, CALLS_REAL_METHODS);
    doReturn("test.runtime").when(runtime).serviceId();
    var root = context(runtime);
    var target = new ObservationImpl();
    target.setId(42L);

    var handle = new AtomicReference<AgentImpl>();
    var requests = new ArrayList<String>();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(ServicesAPI.RUNTIME.GET_OBSERVATION_AGENT.replace("{id}", "42"), exchange -> {
      requests.add(exchange.getRequestMethod() + " " + exchange.getRequestHeaders().getFirst(ServicesAPI.SCOPE_HEADER));
      var current = handle.get();
      byte[] body = current == null ? new byte[0] : JacksonConfiguration.newObjectMapper().writeValueAsBytes(current);
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(200, body.length);
      try (var output = exchange.getResponseBody()) { output.write(body); }
    });
    server.start();
    try (var http = Utils.Http.getClient("http://127.0.0.1:" + server.getAddress().getPort(), null)) {
      var field = BaseServiceClient.class.getDeclaredField("client");
      field.setAccessible(true);
      field.set(runtime, http);
      assertNull(root.within(target).getAgent());
      assertTrue(requests.isEmpty());
      target.mergeAnnotations(List.of(Annotation.of("bind", "behavior", "example.monitor")), ObservationImpl.DEFINITION_ANNOTATIONS);
      for (String urn : List.of("actor.before", "actor.after")) {
        var current = new AgentImpl();
        current.setUrn(urn);
        current.setObservationId(42L);
        handle.set(current);
        assertEquals(urn, root.within(target).getAgent().getUrn());
      }
      handle.set(null);
      assertNull(root.within(target).getAgent());
      assertEquals(3, requests.size());
      assertTrue(requests.stream().allMatch(line -> line.startsWith("GET session.bound")), requests.toString());
    } finally {
      server.stop(0);
    }
  }
}
