package org.integratedmodelling.common.services.client.engine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.sun.net.httpserver.HttpServer;
import java.net.ServerSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.integratedmodelling.common.distribution.StackImpl;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.configuration.*;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.engine.distribution.Stack;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CertificateAuthenticationTest {
  @TempDir Path directory;

  static void field(Object target, String name, Object value) throws Exception {
    var f = EngineImpl.class.getDeclaredField(name); f.setAccessible(true); f.set(target, value);
  }

  UserScope user() {
    var scope = mock(UserScope.class);
    var identity = mock(UserIdentity.class);
    when(identity.getData()).thenReturn(Parameters.create());
    when(scope.getIdentity()).thenReturn(identity);
    when(scope.getUser()).thenReturn(identity);
    return scope;
  }

  EngineImpl engine(UserScope old, ServiceMonitor monitor) throws Exception {
    var engine = spy(new EngineImpl(null, null) {
      @Override protected Path certificateDirectory() { return directory; }
    });
    var settings = mock(Settings.class, invocation ->
        invocation.getMethod().getName().equals("get") && invocation.getArgument(0) instanceof Setting setting
            ? setting.defaultValue : RETURNS_DEFAULTS.answer(invocation));
    when(settings.get(Setting.LOGIN_ANONYMOUSLY, Boolean.class)).thenReturn(false);
    when(settings.set(eq(Setting.LOGIN_ANONYMOUSLY), anyBoolean())).thenReturn(CompletableFuture.completedFuture(false));
    field(engine, "settings", settings);
    field(engine, "defaultUser", old);
    field(engine, "serviceMonitor", monitor);
    engine.getUsers().add(old);
    return engine;
  }

  Path download() throws Exception {
    return Files.writeString(directory.resolve("klab.cert (1)"), "klab.certificate.type=ENGINE\nklab.certificate=opaque-hub-data\n");
  }

  @Test void localServicesRejectReplacementBeforeTouchingFileOrUser() throws Exception {
    var old = user(); var monitor = mock(ServiceMonitor.class);
    when(monitor.hasActiveLocalServices()).thenReturn(true);
    var engine = engine(old, monitor);
    var target = Files.writeString(directory.resolve("klab.cert"), "original");
    try {
      assertThrows(IllegalStateException.class, () -> engine.installCertificate(download().toFile()));
      assertThrows(IllegalStateException.class, () -> engine.importCertificate(download().toFile()));
      assertThrows(IllegalStateException.class, () -> engine.switchCertificateUser("other"));
      assertFalse(engine.canChangeCertificate());
      assertEquals("original", Files.readString(target));
      verify(old, never()).close();
      assertSame(old, engine.authenticate());
    } finally { engine.shutdown(); }
  }

  @Test void cliStartupUsesInstalledCertificateUnlessExplicitlySkipped() throws Exception {
    var requests = new AtomicInteger();
    var hub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    hub.createContext(ServicesAPI.HUB.AUTHENTICATE_ENGINE, exchange -> {
      requests.incrementAndGet();
      try (exchange) {
        exchange.getRequestBody().readAllBytes();
        var body = """
            {"userData":{"identity":{"id":"fixture-user","email":"fixture@example.test"},
              "token":"fixture-token","expiry":"2099-01-01T00:00:00Z"}}
            """.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
      }
    });
    hub.start();
    try (var monitors = mockConstruction(ServiceMonitor.class)) {
      var installed = certificate("klab.cert", "fixture-user",
          "http://127.0.0.1:" + hub.getAddress().getPort());
      var original = Files.readString(installed);
      for (boolean skip : List.of(true, false)) {
        var client = engine(null, mock(ServiceMonitor.class));
        client.getUsers().clear();
        var settings = client.getSettings();
        when(settings.get(Setting.LOGIN_ANONYMOUSLY, Boolean.class)).thenReturn(true);
        try {
          client.bootCli(skip);
          assertEquals(skip, client.getUser().getUser().isAnonymous());
          assertEquals(skip ? 0 : 1, requests.get());
          verify(settings, never()).set(eq(Setting.LOGIN_ANONYMOUSLY), anyBoolean());
        } finally {
          client.shutdown();
        }
      }
      assertEquals(original, Files.readString(installed));
    } finally {
      hub.stop(0);
    }
  }

  @Test void cliCanStartAnInstalledStackWithNoCertificateOrAnUnreachableHub() throws Exception {
    int closedPort;
    try (var socket = new ServerSocket(0)) {
      closedPort = socket.getLocalPort();
    }
    var stack = mock(Stack.class);
    var installed = Stack.Tag.of(Version.create("1.2.3"), "develop", "installed", true, false);
    when(stack.tags()).thenReturn(List.of(installed));
    try (var monitors = mockConstruction(ServiceMonitor.class);
        var stacks = mockStatic(StackImpl.class)) {
      for (boolean hasCertificate : List.of(false, true)) {
        if (hasCertificate) {
          certificate("klab.cert", "fixture-user", "http://127.0.0.1:" + closedPort);
        }
        var client = engine(null, mock(ServiceMonitor.class));
        client.getUsers().clear();
        var settings = client.getSettings();
        stacks.when(() -> StackImpl.installed("klab", settings)).thenReturn(stack);
        try {
          client.bootCli(false);
          assertTrue(client.getUser().getUser().isAnonymous());
          client.startLocalServices(true);
          verify(monitors.constructed().getLast()).startLocalServices(
              stack, installed, client.getUser(), true);
        } finally {
          client.shutdown();
        }
      }
    }
  }

  @Test void importsAndSwitchesBetweenTwoCertificates() throws Exception {
    var requests = new AtomicInteger();
    var hub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    hub.createContext(ServicesAPI.HUB.AUTHENTICATE_ENGINE, exchange -> {
      requests.incrementAndGet();
      try (exchange) {
        var request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        var username = request.contains("second-user") ? "second-user" : "first-user";
        var response = ("""
            {"userData":{"identity":{"id":"%s","email":"user@example.test"},
              "token":"token-%s","expiry":"2099-01-01T00:00:00Z"}}
            """).formatted(username, username).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, response.length);
        exchange.getResponseBody().write(response);
      }
    });
    hub.start();
    var address = "http://127.0.0.1:" + hub.getAddress().getPort();
    var old = user();
    var monitor = mock(ServiceMonitor.class);
    var engine = engine(old, monitor);
    // Exercise real Hub authentication without probing services on the developer's local stack.
    try (var monitors = mockConstruction(ServiceMonitor.class)) {
      var first = certificate("klab.cert", "first-user", address);
      var second = certificate("klab.cert (2)", "second-user", address);
      assertEquals("second-user", engine.importCertificate(second.toFile()));
      assertEquals(0, requests.get());
      assertSame(old, engine.getOwner());
      Files.delete(second);
      var switched = engine.switchCertificateUser("second-user");
      assertEquals("second-user", switched.getUser().getUsername());
      assertSame(switched, engine.getOwner());
      verify(old).close();
      verify(monitor).disconnect();
      assertTrue(Files.readString(first).contains("klab.username=second-user"));
      assertEquals(List.of("first-user", "second-user"), engine.getCertificateUsers());
      assertEquals("first-user", engine.switchCertificateUser("first-user").getUser().getUsername());
      assertTrue(Files.readString(first).contains("klab.username=first-user"));
      assertEquals(2, requests.get());
      assertEquals(2, monitors.constructed().size());
      verify(monitors.constructed().getFirst()).setLocalAuthenticationResponse(argThat(
          response -> response.getUserData().getIdentity().getId().equals("second-user")));
    } finally {
      engine.shutdown();
      hub.stop(0);
    }
  }

  @Test void rejectedAuthenticationKeepsThePreviousScopeAndCertificate() throws Exception {
    var old = user();
    var monitor = mock(ServiceMonitor.class);
    var engine = engine(old, monitor);
    try {
      var target = certificate("klab.cert", "first-user", "");
      var original = Files.readString(target);
      var rejected = certificate("klab.cert (2)", "other", "");
      assertEquals("other", engine.importCertificate(rejected.toFile()));
      assertThrows(IllegalStateException.class, () -> engine.switchCertificateUser("other"));
      assertEquals(original, Files.readString(target));
      assertSame(old, engine.getOwner());
      verify(old, never()).close();
      verify(monitor, never()).disconnect();
      assertTrue(engine.canChangeCertificate());
    } finally {
      engine.shutdown();
    }
  }

  private Path certificate(String filename, String username, String hub) throws Exception {
    var properties = "klab.certificate.type=ENGINE\nklab.certificate=opaque-test-data\n"
        + "klab.username=" + username + "\n";
    if (!hub.isBlank()) properties += "klab.partner.hub=" + hub + "\n";
    return Files.writeString(directory.resolve(filename), properties);
  }

  @Test void replacementClosesOldIdentityAndRejectsReentryAndLocalStartup() throws Exception {
    var old = user(); var next = user(); var monitor = mock(ServiceMonitor.class);
    var engine = engine(old, monitor);
    var target = Files.writeString(directory.resolve("klab.cert"), "original");
    var download = download();
    var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
    doAnswer(call -> {
      verify(old).close(); verify(monitor).disconnect();
      entered.countDown(); assertTrue(release.await(5, TimeUnit.SECONDS));
      field(engine, "defaultUser", next); engine.getUsers().add(next); return next;
    }).when(engine).authenticate();
    var installation = CompletableFuture.supplyAsync(() -> engine.installCertificate(download.toFile()));
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertThrows(IllegalStateException.class, () -> engine.installCertificate(download.toFile()));
      assertThrows(IllegalStateException.class, engine::startLocalServices);
      assertThrows(IllegalStateException.class, () -> engine.startAuxiliaryServices());
      release.countDown();
      assertSame(next, installation.get(5, TimeUnit.SECONDS));
      assertEquals(1, engine.getUsers().size());
      assertSame(next, engine.getOwner());
      assertEquals(Files.readString(download), Files.readString(target));
      try (var files = Files.list(directory)) {
        var backup = files.filter(p -> p.getFileName().toString().startsWith("klab.cert.backup-")).findFirst().orElseThrow();
        assertEquals("original", Files.readString(backup));
      }
    } finally { release.countDown(); engine.shutdown(); }
  }

  @Test void authenticationExceptionRestoresPreviousCertificateAndReleasesGuard() throws Exception {
    var old = user(); var recovered = user(); var monitor = mock(ServiceMonitor.class);
    var engine = engine(old, monitor);
    var target = Files.writeString(directory.resolve("klab.cert"), "original");
    var calls = new AtomicInteger();
    doAnswer(call -> {
      if (calls.getAndIncrement() == 0) throw new IllegalStateException("Hub rejected certificate");
      field(engine, "defaultUser", recovered); engine.getUsers().add(recovered); return recovered;
    }).when(engine).authenticate();
    try {
      assertThrows(IllegalStateException.class, () -> engine.installCertificate(download().toFile()));
      assertEquals("original", Files.readString(target));
      assertSame(recovered, engine.getOwner());
      // Validation now runs again instead of reporting an installation in progress.
      assertThrows(IllegalArgumentException.class, () -> engine.installCertificate(directory.resolve("missing").toFile()));
    } finally { engine.shutdown(); }
  }
}
