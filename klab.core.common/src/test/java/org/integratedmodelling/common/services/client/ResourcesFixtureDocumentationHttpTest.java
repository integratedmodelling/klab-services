package org.integratedmodelling.common.services.client;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.collections.DomainObject;
import org.integratedmodelling.klab.api.documentation.FixtureDocumentation;
import org.integratedmodelling.klab.api.documentation.FixtureDocumentation.Kind;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.junit.jupiter.api.Test;

class ResourcesFixtureDocumentationHttpTest {

  @Test
  void batchesTargetsAndMergesRemoteDocumentationOverTheExistingQueryEndpoint() throws Exception {
    var scope = mock(UserScope.class);
    var user = mock(UserIdentity.class);
    when(user.getId()).thenReturn("fixture-user");
    when(user.isAnonymous()).thenReturn(true);
    when(scope.getIdentity()).thenReturn(user);
    when(scope.getUser()).thenReturn(user);
    var kinds = Set.of(Kind.AGENT, Kind.VERB, Kind.FUNCTION);
    var targets = Set.of("fixture.agent", "remote.contextualize");
    var unsupported = mock(ResourcesService.class);
    when(unsupported.serviceId()).thenReturn("unsupported");
    when(unsupported.documentation(kinds, targets, scope)).thenThrow(new IllegalStateException());
    try (var local = new Supplier("local", scope, "start");
        var remote = new Supplier("remote", scope, "read")) {
      doReturn(List.of(local.client)).when(scope).getServices(ResourcesService.class);
      doReturn(List.of(local.client, remote.client, unsupported))
          .when(scope).getServices(KlabService.class);
      var merger = new ResourcesMerger(scope);
      assertTrue(merger.documentation(Set.of(), targets, scope).getChildren().isEmpty());
      assertEquals(0, local.calls.get() + remote.calls.get());

      var elapsed = new ArrayList<Long>();
      for (int request = 0; request < 6; request++) {
        long start = System.nanoTime();
        var entries = merger.documentation(kinds, targets, scope).getChildren();
        if (request > 0) elapsed.add(System.nanoTime() - start);
        assertEquals(2, entries.size());
        var agent = entries.getFirst();
        assertEquals("fixture.agent", agent.urn());
        assertEquals(List.of("local", "remote"),
            agent.getList(FixtureDocumentation.SERVICE_IDS, String.class));
        assertEquals(List.of("fixture.agent.start", "fixture.agent.read"),
            agent.getChildren().stream().map(DomainObject::urn).toList());
        assertEquals("remote.contextualize", entries.getLast().urn());
      }

      assertEquals(6, local.calls.get());
      assertEquals(6, remote.calls.get());
      verify(unsupported, times(6)).documentation(kinds, targets, scope);
      var mapper = JacksonConfiguration.newObjectMapper();
      var request = mapper.readTree(remote.request.get());
      assertEquals(List.of("FUNCTION", "AGENT", "VERB"),
          List.of(mapper.convertValue(request.findValue(FixtureDocumentation.KINDS), String[].class)));
      assertEquals(List.of("fixture.agent", "remote.contextualize"),
          List.of(mapper.convertValue(request.findValue(FixtureDocumentation.TARGETS), String[].class)));
      elapsed.sort(Long::compare);
      System.out.printf("Fixture documentation: 2 HTTP requests per catalog, %d request bytes, "
              + "%d combined response bytes, warm median %.2f ms%n",
          remote.request.get().getBytes(StandardCharsets.UTF_8).length,
          local.body.length + remote.body.length, elapsed.get(2) / 1_000_000.0);
      assertEquals("## Universal adapter", remote.client.info(
          "klab:fixture:catalog:item#mode=text", KnowledgeClass.RESOURCE, String.class, scope));
      assertEquals("text/markdown", remote.markdownAccept.get());
      assertTrue(remote.markdownPath.get().endsWith("item#mode=text"));
    }
  }

  private static final class Supplier implements AutoCloseable {
    private final HttpServer server;
    private final Utils.Http.Client http;
    private final ResourcesClient client;
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<String> request = new AtomicReference<>();
    private final AtomicReference<String> markdownAccept = new AtomicReference<>();
    private final AtomicReference<String> markdownPath = new AtomicReference<>();
    private final byte[] body;

    private Supplier(String id, UserScope scope, String verb) throws Exception {
      var actor = entry(Kind.AGENT, "fixture.agent", id);
      actor.getChildren().add(entry(Kind.VERB, "fixture.agent." + verb, id));
      var catalog = FixtureDocumentation.catalog();
      catalog.getChildren().add(actor);
      if ("remote".equals(id)) catalog.getChildren().add(entry(Kind.FUNCTION, "remote.contextualize", id));
      body = Utils.Json.asString(List.of(catalog)).getBytes(StandardCharsets.UTF_8);
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(ServicesAPI.QUERY.replace("{knowledgeClass}", "INFORMATION"), exchange -> {
        calls.incrementAndGet();
        request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        try (var output = exchange.getResponseBody()) {
          output.write(body);
        }
      });
      server.createContext(ServicesAPI.INFO.replace("{knowledgeClass}/{urn}", "RESOURCE/"), exchange -> {
        markdownPath.set(exchange.getRequestURI().getPath());
        markdownAccept.set(exchange.getRequestHeaders().getFirst("Accept"));
        var markdown = "## Universal adapter".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/markdown;charset=UTF-8");
        exchange.sendResponseHeaders(200, markdown.length);
        try (var output = exchange.getResponseBody()) {
          output.write(markdown);
        }
      });
      server.start();
      http = Utils.Http.getClient("http://127.0.0.1:" + server.getAddress().getPort(), null)
          .withTimeout(3);
      var monitor = mock(ServiceClientCatalog.ClientMonitor.class);
      when(monitor.getClient()).thenReturn(http);
      when(monitor.getType()).thenReturn(KlabService.Type.RESOURCES);
      when(monitor.getServiceId()).thenReturn(id);
      client = new ResourcesClient(monitor, scope, null);
    }

    private static DomainObject entry(Kind kind, String urn, String id) {
      return DomainObject.create(DomainObject.TYPE, kind.type(), DomainObject.URN, urn,
          FixtureDocumentation.MARKDOWN, "Documentation for " + urn,
          FixtureDocumentation.SERVICE_IDS, List.of(id));
    }

    @Override public void close() throws Exception {
      server.stop(0);
      http.close();
    }
  }
}
