package org.integratedmodelling.klab.utilities;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Map;
import org.eclipse.jgit.transport.*;
import org.integratedmodelling.klab.api.authentication.ExternalAuthenticationCredentials;
import org.junit.jupiter.api.Test;

class GitCredentialProviderTest {
  @Test void remembersAutomaticAndExplicitVaultSelectionButRechecksCallerGrants(
      @org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
    var caller = org.mockito.Mockito.mock(org.integratedmodelling.klab.api.scope.Scope.class);
    var other = org.mockito.Mockito.mock(org.integratedmodelling.klab.api.scope.Scope.class);
    var service = org.mockito.Mockito.mock(org.integratedmodelling.klab.services.base.BaseService.class);
    var vault = new org.integratedmodelling.common.authentication.CredentialVault(
        root.resolve("vault"), root.resolve("vault/key"), user -> user == caller);
    org.mockito.Mockito.when(service.credentialVault()).thenReturn(vault);
    var credential = new ExternalAuthenticationCredentials(); credential.setName("First");
    credential.setScheme("basic"); credential.setParameters(Map.of("username", "first", "password", "token"));
    var first = vault.save("https://example.invalid/org", credential, caller).key();
    try (var git = org.eclipse.jgit.api.Git.init().setDirectory(root.resolve("repo").toFile()).call()) {
      var config = git.getRepository().getConfig();
      config.setString("remote", "origin", "url", "https://example.invalid/org/repo.git"); config.save();
      assertNotNull(Utils.Git.withCredentials(service, caller, null,
          () -> Utils.Git.getCredentialsProvider(git, caller)));
      assertEquals(first, config.getString("klab", null, "credentialId"));
      credential.setId(null); credential.setName("Second");
      var second = vault.save("https://example.invalid/org", credential, caller).key();
      assertNotNull(Utils.Git.withCredentials(service, caller, null,
          () -> Utils.Git.getCredentialsProvider(git, caller)));
      assertEquals(first, config.getString("klab", null, "credentialId"));
      assertNotNull(Utils.Git.withCredentials(service, caller, second,
          () -> Utils.Git.getCredentialsProvider(git, caller)));
      assertEquals(second, config.getString("klab", null, "credentialId"));
      assertThrows(SecurityException.class, () -> Utils.Git.withCredentials(service, other, null,
          () -> Utils.Git.getCredentialsProvider(git, other)));
      assertFalse(java.nio.file.Files.readString(root.resolve("repo/.git/config")).contains("token"));
    }
  }

  @Test void preservesDottedRepositoryNamesAndBranchCoordinates() {
    assertEquals("im.examples", Utils.Git.repositoryName("https://example.org/im.examples.git#feature/work"));
    assertEquals("im.examples", Utils.Git.repositoryName("https://example.org/im.examples"));
  }
  @Test void refusesCrossHostPushUrlsRedirectsAndProtocolDowngrades() throws Exception {
    var credentials = new ExternalAuthenticationCredentials();
    credentials.setEndpoint("https://github.com/org");
    credentials.setParameters(Map.of("username", "git", "password", "private-token"));
    var provider = Utils.Git.getCredentialsProvider(credentials);
    var username = new CredentialItem.Username(); var password = new CredentialItem.Password();
    assertTrue(provider.get(new URIish("https://github.com/org/repo.git"), username, password));
    assertEquals("git", username.getValue());
    for (String endpoint : new String[]{ "https://evil.example/org/repo.git", "http://github.com/org/repo.git", "https://github.com/other/repo.git" }) {
      var rejected = new CredentialItem.Password();
      assertThrows(SecurityException.class, () -> provider.get(new URIish(endpoint), rejected));
      assertNull(rejected.getValue());
    }
  }
  @Test void blocksAnActualRedirectAfterHttpAuthentication(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
    var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
    String expectedAuthorization = "Basic " + java.util.Base64.getEncoder().encodeToString(
        "git:private-token".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    var challenges = new java.util.concurrent.atomic.AtomicInteger();
    var authorizedRequests = new java.util.concurrent.atomic.AtomicInteger();
    var escapedRequests = new java.util.concurrent.atomic.AtomicInteger();
    server.createContext("/org/", exchange -> {
      String authorization = exchange.getRequestHeaders().getFirst("Authorization");
      if (authorization == null) {
        challenges.incrementAndGet();
        exchange.getResponseHeaders().set("WWW-Authenticate", "Basic realm=repository");
        exchange.sendResponseHeaders(401, -1);
      } else if (expectedAuthorization.equals(authorization)) {
        authorizedRequests.incrementAndGet();
        exchange.getResponseHeaders().set("Location", "/other/repo.git/info/refs?service=git-upload-pack");
        exchange.sendResponseHeaders(302, -1);
      } else {
        exchange.sendResponseHeaders(403, -1);
      }
      exchange.close();
    });
    server.createContext("/other/", exchange -> {
      escapedRequests.incrementAndGet(); exchange.sendResponseHeaders(404, -1); exchange.close();
    });
    server.start();
    try {
      var caller = org.mockito.Mockito.mock(org.integratedmodelling.klab.api.scope.Scope.class);
      var service = org.mockito.Mockito.mock(org.integratedmodelling.klab.services.base.BaseService.class);
      var vault = new org.integratedmodelling.common.authentication.CredentialVault(root, root.resolve("key"), scope -> scope == caller);
      org.mockito.Mockito.when(service.credentialVault()).thenReturn(vault);
      var c = new ExternalAuthenticationCredentials(); c.setName("Redirect fixture"); c.setScheme("token");
      c.setParameters(Map.of("username", "git", "token", "private-token"));
      String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/org";
      String id = vault.save(endpoint, c, caller).key();
      assertThrows(RuntimeException.class, () -> Utils.Git.withCredentials(service, caller, id,
          () -> Utils.Git.clone(endpoint + "/repo.git", root.resolve("checkout").toFile(), false, caller)));
      assertEquals(1, challenges.get());
      assertEquals(1, authorizedRequests.get(), "Git must send the username and access token");
      assertEquals(0, escapedRequests.get(), "No request may escape the credential endpoint");
    } finally { server.stop(0); }
  }

}
