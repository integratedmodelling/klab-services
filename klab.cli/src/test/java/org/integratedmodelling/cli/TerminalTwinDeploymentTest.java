package org.integratedmodelling.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.integratedmodelling.common.services.client.RuntimeClient;
import org.integratedmodelling.common.services.client.ServiceClientCatalog;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment;
import org.integratedmodelling.klab.api.settings.DigitalTwinInitialization;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TerminalTwinDeploymentTest {
  @TempDir Path project;

  @Test void parsesRuntimeSelectionAndQuotedProjectFolder() {
    var output = new java.io.PrintWriter(java.io.Writer.nullWriter());
    try (var session = new TerminalSession(output, output, true, false)) {
      var command = new org.integratedmodelling.common.commandline.KlabCommandLine();
      session.register(command);
      var line = command.parse("scope deploy --service runtime-local --extent=-3,1,-2,2 --no-open \"water project\"");
      assertEquals("runtime-local", line.getOptions().get("service", String.class));
      assertEquals("-3,1,-2,2", line.getOptions().get("extent", String.class));
      org.junit.jupiter.api.Assertions.assertTrue(line.getOptions().containsKey("no-open"));
      assertEquals(List.of("water project"), line.getParameters());
    }
  }

  @Test void deploysThroughTheSelectedRuntimeAndOpensItsCanonicalUrl() throws Exception {
    var selected = mock(RuntimeClient.class);
    var user = mock(UserScope.class);
    var url = "http://localhost:8094/runtime/dt/alice.basin";
    when(selected.prepareDeployment(project.toRealPath().toString(), user)).thenReturn(
        new TwinDeployment.Preview("plan", "example.water.basin", "revision", "Basin", null, true,
            new DigitalTwinInitialization.Plan("water.basin", true, List.of(), List.of()),
            org.integratedmodelling.klab.api.scope.Persistence.EXPLICIT_ACTION, null, null));
    when(selected.confirmDeployment(argThat(confirmation -> "plan".equals(confirmation.plan())
        && confirmation.key() != null && confirmation.bounds().length == 4), eq(user))).thenReturn(
        new TwinDeployment.Status("job", TwinDeployment.State.INITIALIZING, List.of(), null, null));
    when(selected.deploymentStatus("job", user)).thenReturn(
        new TwinDeployment.Status("job", TwinDeployment.State.READY, List.of("water.basin:observer"), url, null));
    var opened = new AtomicReference<URI>();
    assertEquals(url, TerminalTwinDeployment.deploy(selected, user, project.toString(), "1,2,3,4",
        false, uri -> { opened.set(uri); return true; }, null));
    assertEquals(URI.create(url), opened.get());
  }

  @Test void reservesTemplateWithoutSelectingTheExtentAndOpensManagement() {
    var selected = mock(RuntimeClient.class);
    var user = mock(UserScope.class);
    var source = "project:example.basin";
    var url = "http://localhost:8094/runtime/dt-templates/template";
    when(selected.prepareDeployment(new TwinDeployment.Prepare(source, TwinDeployment.SourceKind.PROJECT, null), user))
        .thenReturn(new TwinDeployment.Preview("plan", "example.basin", "revision", "Basin", null, true,
            new DigitalTwinInitialization.Plan("basin", true, List.of(), List.of()),
            org.integratedmodelling.klab.api.scope.Persistence.IDLE_TIMEOUT, 1, null, true));
    when(selected.confirmDeployment(argThat(confirmation -> "plan".equals(confirmation.plan())
        && confirmation.bounds() == null), eq(user))).thenReturn(
        new TwinDeployment.Status("job", TwinDeployment.State.READY, List.of(), url, null));
    var opened = new CopyOnWriteArrayList<URI>();
    assertEquals(url, TerminalTwinDeployment.deploy(selected, user, source, null, false, opened::add, null));
    assertEquals(List.of(URI.create(url + "?manage=1")), opened);
  }

  @Test void publishesHierarchicalTemplateWithThePublishersExtent() {
    var selected = mock(RuntimeClient.class);
    var user = mock(UserScope.class);
    var source = "project:example.basin";
    var url = "http://localhost:8094/runtime/dt-templates/template";
    when(selected.prepareDeployment(new TwinDeployment.Prepare(source, TwinDeployment.SourceKind.PROJECT, null), user))
        .thenReturn(new TwinDeployment.Preview("plan", "example.basin", "revision", "Basin", null, true,
            new DigitalTwinInitialization.Plan("basin", true, List.of(), List.of()),
            org.integratedmodelling.klab.api.scope.Persistence.IDLE_TIMEOUT, 60, null, true, true));
    when(selected.confirmDeployment(argThat(confirmation -> "plan".equals(confirmation.plan())
        && java.util.Arrays.equals(new double[]{1, 2, 3, 4}, confirmation.bounds())), eq(user))).thenReturn(
        new TwinDeployment.Status("job", TwinDeployment.State.READY, List.of(), url, null));
    var opened = new CopyOnWriteArrayList<URI>();
    assertEquals(url, TerminalTwinDeployment.deploy(selected, user, source, "1,2,3,4", false, opened::add, null));
    assertEquals(List.of(URI.create(url + "?manage=1")), opened);
  }

  @Test void sendsPrepareAndConfirmToTheRuntimeHttpEndpoint() throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var mapper = JacksonConfiguration.newObjectMapper();
    var requests = new CopyOnWriteArrayList<String>();
    var base = "http://127.0.0.1:" + server.getAddress().getPort() + "/runtime";
    var root = project.toRealPath().toString();
    var browser = new CopyOnWriteArrayList<URI>();
    server.createContext("/runtime" + TwinDeployment.PREPARE, exchange -> {
      try (exchange) {
        var source = mapper.readValue(exchange.getRequestBody(), TwinDeployment.Prepare.class);
        requests.add(source.folder());
        requests.add(source.dependencies().toString());
        var response = mapper.writeValueAsBytes(new TwinDeployment.Preview("plan", "example.water.basin",
            "revision", "Basin", null, true, new DigitalTwinInitialization.Plan("water.basin", true,
                List.of(), List.of()), org.integratedmodelling.klab.api.scope.Persistence.EXPLICIT_ACTION, null, null));
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, response.length);
        exchange.getResponseBody().write(response);
      }
    });
    server.createContext("/runtime" + TwinDeployment.CONFIRM, exchange -> {
      try (exchange) {
        var confirmation = mapper.readValue(exchange.getRequestBody(), TwinDeployment.Confirm.class);
        requests.add(confirmation.plan());
        requests.add(java.util.Arrays.toString(confirmation.bounds()));
        var response = mapper.writeValueAsBytes(new TwinDeployment.Status("job", TwinDeployment.State.READY,
            List.of("water.basin:observer"), base + "/dt/alice.basin", null));
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, response.length);
        exchange.getResponseBody().write(response);
      }
    });
    server.start();
    var user = mock(UserScope.class);
    var identity = new org.integratedmodelling.common.authentication.UserIdentityImpl();
    identity.setUsername("alice");
    when(user.getIdentity()).thenReturn(identity);
    when(user.getUser()).thenReturn(identity);
    try {
      var runtime = ServiceClientCatalog.INSTANCE.getService(URI.create(base).toURL(), null, user, RuntimeClient.class);
      try {
        assertEquals(base + "/dt/alice.basin", TerminalTwinDeployment.deploy(
            runtime, user, root, null, false, browser::add, prompt -> "1,2,3,4", null,
            List.of("project:example.shared")));
        assertEquals(List.of(root, "[example.shared]", "plan", "[1.0, 2.0, 3.0, 4.0]"), requests);
        assertEquals(List.of(URI.create(base + "/deployment-extent"), URI.create(base + "/dt/alice.basin")), browser);
      } finally {
        runtime.disconnect();
      }
    } finally {
      server.stop(0);
    }
  }
}
