package org.integratedmodelling.klab.services.resources.storage;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.integratedmodelling.klab.services.resources.storage.RejectedOntologyAuthoringTest.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.Map;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.common.authentication.CredentialVault;
import org.integratedmodelling.common.services.ServiceStartupOptions;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.authentication.ExternalAuthenticationCredentials;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.resources.GitHubShare;
import org.integratedmodelling.klab.services.configuration.ResourcesConfiguration;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;
import org.integratedmodelling.klab.utilities.GitHubPublisher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitHubShareTest {
  @TempDir Path temp;

  @Test void refusesUnscopedPublication() {
    var service = mock(ResourcesProvider.class, CALLS_REAL_METHODS);
    assertThrows(SecurityException.class,
        () -> service.shareOnGitHub("demo", null, mock(UserScope.class)));
  }

  @Test void onlyHostWideGitCredentialsAreOfferedAndNativeRequiresLocalService() throws Exception {
    var service = mock(ResourcesProvider.class);
    var caller = mock(UserScope.class);
    var vault = new CredentialVault(temp, temp.resolve("key"), user -> user == caller);
    when(service.credentialVault()).thenReturn(vault);
    var token = new ExternalAuthenticationCredentials();
    token.setScheme("token");
    token.setName("GitHub");
    token.setParameters(Map.of("username", "ana", "token", "test-secret"));
    var id = vault.save("https://github.com", token, caller).key();
    token.setName("Different origin");
    vault.save("https://github.com/other/project.git", token, caller);
    var choices = GitHubPublisher.choices(service, caller);
    assertEquals(1, choices.size());
    assertEquals(id, choices.getFirst().id());
    var request = new GitHubShare.Request(GitHubShare.Action.OWNERS, id, null, null, null);
    assertNotNull(GitHubPublisher.connect(service, caller, request));
    when(service.isLocal()).thenReturn(true);
    var nativeId = GitHubPublisher.choices(service, caller).getLast().id();
    when(service.isLocal()).thenReturn(false);
    assertThrows(IOException.class, () -> GitHubPublisher.connect(service, caller,
        new GitHubShare.Request(GitHubShare.Action.OWNERS, nativeId, null, null, null)));
  }

  @Test void successfulShareRefreshesTheWorkspace() throws Exception {
    verifyPublication(false);
  }

  @Test void rejectedPushRetainsOriginAndReturnsUsableRepositoryMetadata() throws Exception {
    verifyPublication(true);
  }

  private void verifyPublication(boolean rejectPush) throws Exception {
    org.integratedmodelling.klab.configuration.ServiceConfiguration.injectInstantiators();
    var fixture = new Fixture(temp, false, false, SOURCE);
    var manager = fixture.manager;
    var service = (ResourcesProvider) get(manager, "service");
    var options = mock(ServiceStartupOptions.class);
    when(options.getDataDir()).thenReturn(temp.toFile());
    when(options.getServiceType()).thenReturn(KlabService.Type.RESOURCES);
    set(manager, "startupOptions", options);
    var config = (ResourcesConfiguration) get(manager, "configuration");
    var entry = new ResourcesConfiguration.ProjectConfiguration();
    config.getProjectConfiguration().put("demo", entry);
    var root = temp.resolve("demo");
    var request = new GitHubShare.Request(GitHubShare.Action.CREATE, "selected", "ana", "team", true);
    var repo = new GitHubPublisher.Created("https://github.com/team/demo.git", "main");
    var vault = mock(CredentialVault.class);
    when(service.credentialVault()).thenReturn(vault);
    var credential = new ExternalAuthenticationCredentials();
    credential.setScheme("basic");
    credential.setParameters(Map.of("username", "ana", "password", "test-secret"));
    when(vault.resolve("selected", "https://github.com", fixture.user)).thenReturn(credential);
    var publisher = spy(GitHubPublisher.connect(service, fixture.user, request));
    try (var publishers = mockStatic(GitHubPublisher.class)) {
      publishers.when(() -> GitHubPublisher.requireUntracked(root, "demo")).thenCallRealMethod();
      publishers.when(() -> GitHubPublisher.connect(service, fixture.user, request)).thenReturn(publisher);
      doReturn(repo).when(publisher).create("demo");
      if (rejectPush) doThrow(new IOException("sensitive")).when(publisher).push(root, repo);
      else doNothing().when(publisher).push(root, repo);
      var mapper = JacksonConfiguration.newObjectMapper();
      var json = mapper.writeValueAsString(manager.shareOnGitHub("demo", request, fixture.user));
      assertFalse(json.contains("test-secret"));
      assertFalse(json.contains("sensitive"));
      var result = mapper.readValue(json, GitHubShare.Result.class);
      if (rejectPush) assertTrue(result.error().contains("initial push"), result.error());
      else assertNull(result.error());
      verify(publisher).push(root, repo);
      assertEquals(repo.origin() + "#main", entry.getSourceUrl());
      assertTrue(Files.readString(temp.resolve("services/resources/resources.yaml")).contains(entry.getSourceUrl()));
      var update = result.changes().getFirst().getProjects().getFirst();
      assertEquals(CRUDOperation.UPDATE_METADATA, update.getOperation());
      assertEquals(repo.origin(), update.getRepositoryState().getRepositoryUrl().toString());
      assertEquals("main", update.getRepositoryState().getCurrentBranch());
      assertNotNull(manager.shareOnGitHub("demo", request, fixture.user).error());
      verify(publisher, times(1)).create("demo");
    }
  }
}
