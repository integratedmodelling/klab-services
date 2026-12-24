package org.integratedmodelling.klab.utilities;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.net.http.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.BranchTrackingStatus;
import org.integratedmodelling.klab.api.authentication.ExternalAuthenticationCredentials;
import org.integratedmodelling.klab.api.services.resources.GitHubShare;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitHubPublisherTest {
  @TempDir Path temp;
  private final List<String> calls = new ArrayList<>();
  private final HttpClient http = mock(HttpClient.class);

  private GitHubPublisher publisher(String owner) {
    var credentials = new ExternalAuthenticationCredentials();
    credentials.setScheme("basic");
    credentials.setParameters(Map.of("username", "ana", "password", "test-token"));
    var request = new GitHubShare.Request(GitHubShare.Action.CREATE, "selected", "ana", owner, true);
    return new GitHubPublisher(http, credentials, request);
  }

  @SuppressWarnings("unchecked")
  private HttpResponse<String> reply(int status, String body) {
    var response = (HttpResponse<String>) mock(HttpResponse.class);
    when(response.statusCode()).thenReturn(status);
    when(response.body()).thenReturn(body);
    return response;
  }

  @SafeVarargs
  private void responses(HttpResponse<String>... responses) throws Exception {
    var queue = new java.util.ArrayDeque<>(List.of(responses));
    when(http.send(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
        .thenAnswer(call -> {
          HttpRequest request = call.getArgument(0);
          assertEquals("https://api.github.com", request.uri().resolve("/").toString().replaceAll("/$", ""));
          assertEquals("Bearer test-token", request.headers().firstValue("Authorization").orElseThrow());
          calls.add(request.method() + " " + request.uri().getPath());
          return queue.remove();
        });
  }

  @Test void discoveryAndConflictNeverCreate() throws Exception {
    var user = reply(200, "{\"login\":\"ana\"}");
    responses(user, reply(200, "[{\"login\":\"team\"}]"), user, reply(200, "{}"),
        user, reply(403, "test-token"), user, reply(404, "{}"), reply(422, "{}"));
    var publisher = publisher("team");
    assertEquals(List.of("ana", "team"), publisher.owners().owners());
    assertTrue(assertThrows(IOException.class, () -> publisher.create("im.demo"))
        .getMessage().contains("already exists"));
    assertFalse(assertThrows(IOException.class, () -> publisher.create("im.demo"))
        .getMessage().contains("test-token"));
    assertFalse(calls.stream().anyMatch(path -> path.startsWith("POST")));
    assertThrows(IOException.class, () -> publisher.create("im.demo"));
    assertEquals("POST /orgs/team/repos", calls.getLast());
  }

  @Test void personalAndOrganizationCreationVerifyIdentityAndVisibility() throws Exception {
    var user = reply(200, "{\"login\":\"ana\"}");
    var missing = reply(404, "{}");
    var repo = "{\"clone_url\":\"https://github.com/ana/im.demo.git\","
        + "\"default_branch\":\"main\",\"private\":true}";
    responses(user, missing, reply(201, repo), user, missing, reply(201, repo.replace("ana/", "team/")),
        user, missing, reply(201, repo.replace("true", "false")), reply(200, "{\"login\":\"other\"}"));
    assertEquals("main", publisher("ana").create("im.demo").branch());
    assertEquals("POST /user/repos", calls.getLast());
    assertEquals("https://github.com/team/im.demo.git", publisher("team").create("im.demo").origin());
    assertEquals("POST /orgs/team/repos", calls.getLast());
    assertThrows(IOException.class, () -> publisher("ana").create("im.demo"));
    assertThrows(IOException.class, () -> publisher("ana").create("im.demo"));
    assertEquals("GET /user", calls.getLast());
    assertThrows(IOException.class, () -> publisher("../other").create("im.demo"));
  }

  @Test void initialCommitPushAndTrackingRespectIgnoresAndRefuseExistingRepositories()
      throws Exception {
    var root = Files.createDirectory(temp.resolve("im.demo"));
    Files.writeString(root.resolve(".gitignore"), "private.txt\n");
    Files.writeString(root.resolve("private.txt"), "ignored");
    Files.writeString(root.resolve("readme"), "project");
    var publisher = publisher("team");
    try (var remote = Git.init().setBare(true).setDirectory(temp.resolve("remote.git").toFile()).call()) {
      var created = new GitHubPublisher.Created(remote.getRepository().getDirectory().getAbsolutePath()
          .replace('\\', '/'), "main");
      GitHubPublisher.requireUntracked(root, "im.demo");
      publisher.initialize(root, created);
      assertThrows(IOException.class, () -> GitHubPublisher.requireUntracked(root, "im.demo"));
      assertThrows(IOException.class, () -> publisher.initialize(root, created));
      try (var git = Git.open(root.toFile())) {
        GitHubPublisher.push(git, created, null);
        var repo = git.getRepository();
        assertEquals(repo.resolve("HEAD"), remote.getRepository().resolve("refs/heads/main"));
        assertEquals(0, BranchTrackingStatus.of(repo, "main").getAheadCount());
        assertTrue(git.status().call().isClean());
        assertNotNull(repo.readDirCache().getEntry("readme"));
        assertNull(repo.readDirCache().getEntry("private.txt"));
        assertEquals("selected", repo.getConfig().getString("klab", null, "credentialId"));
        assertFalse(Files.readString(root.resolve(".git/config")).contains("test-token"));
      }
    }
  }
}
