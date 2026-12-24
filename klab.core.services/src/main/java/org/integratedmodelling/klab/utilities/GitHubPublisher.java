package org.integratedmodelling.klab.utilities;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.integratedmodelling.klab.api.authentication.ExternalAuthenticationCredentials;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.resources.GitHubShare;
import org.integratedmodelling.klab.services.base.BaseService;

/** GitHub.com only. No user-supplied URLs, redirects, raw response bodies or tokens in results. */
public final class GitHubPublisher {
  private static final String HOST = "https://github.com";
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final HttpClient HTTP = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();

  private final HttpClient http;
  private final ExternalAuthenticationCredentials credentials;
  private final GitHubShare.Request request;

  GitHubPublisher(HttpClient http, ExternalAuthenticationCredentials credentials,
                  GitHubShare.Request request) {
    this.http = http;
    this.credentials = credentials;
    this.request = request;
  }

  public static List<GitHubShare.Credential> choices(BaseService service, UserScope caller) {
    var choices = new ArrayList<GitHubShare.Credential>();
    for (var choice : service.credentialVault().gitChoices(HOST, caller))
      choices.add(new GitHubShare.Credential(choice.id(), choice.name()));
    if (service.isLocal())
      choices.add(new GitHubShare.Credential(Utils.Git.NATIVE_CREDENTIAL, "Installed Git credentials"));
    return choices;
  }

  public static GitHubPublisher connect(BaseService service, UserScope caller,
                                        GitHubShare.Request request) throws IOException {
    var id = request.credentialId();
    if (id == null || id.isBlank()) throw new IOException("Select a GitHub credential.");
    ExternalAuthenticationCredentials credentials;
    if (Utils.Git.NATIVE_CREDENTIAL.equals(id)) {
      if (!service.isLocal()) throw new IOException("Installed Git credentials require a local service.");
      credentials = NativeGitCredentials.resolve(HOST, null);
    } else {
      credentials = service.credentialVault().resolve(id, HOST, caller);
    }
    if (credentials == null || !"basic".equals(credentials.getScheme())
        || credentials.getParameters().getOrDefault("password", "").isBlank())
      throw new IOException("Sign in to Git for github.com or install a Git access token for "
          + HOST + " on the Resources service.");
    return new GitHubPublisher(HTTP, credentials, request);
  }

  private JsonNode api(String path, Map<String, Object> body) throws IOException {
    var builder = HttpRequest.newBuilder(URI.create("https://api.github.com" + path))
        .timeout(Duration.ofSeconds(20))
        .header("Accept", "application/vnd.github+json")
        .header("User-Agent", "kLAB-Resources")
        .header("Authorization", "Bearer " + credentials.getParameters().get("password"));
    if (body != null) builder.header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)));
    HttpResponse<String> response;
    try {
      response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    } catch (IOException failed) {
      throw new IOException(body == null ? "Cannot reach GitHub. Check the service connection."
          : "No confirmation from GitHub. Check the repository before retrying.");
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IOException("GitHub request interrupted.");
    }
    int status = response.statusCode();
    if (status == 404 && body == null && path.startsWith("/repos/")) return null;
    if (status != (body == null ? 200 : 201)) {
      throw new IOException(switch (status) {
        case 401 -> "GitHub rejected the credential. Check the installed access token.";
        case 403 -> "GitHub denied access. Check token permissions, organization policy and rate limits.";
        case 409, 422 -> "GitHub refused creation. Check the repository name and whether it already exists.";
        default -> "GitHub request failed (HTTP " + status + ").";
      });
    }
    try {
      var json = JSON.readTree(response.body());
      if (json == null || json.isMissingNode()) throw new IOException();
      return json;
    } catch (IOException invalid) {
      throw new IOException("Invalid response from GitHub.");
    }
  }

  private String login() throws IOException {
    var login = api("/user", null).path("login").asText();
    if (!validOwner(login)) throw new IOException("GitHub did not identify this account.");
    return login;
  }

  private static boolean validOwner(String name) {
    return name != null && name.matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,99}");
  }

  public GitHubShare.Result owners() throws IOException {
    var login = login();
    var owners = new ArrayList<String>();
    owners.add(login);
    for (int page = 1; ; page++) {
      var orgs = api("/user/orgs?per_page=100&page=" + page, null);
      if (!orgs.isArray()) throw new IOException("Cannot read GitHub organizations.");
      for (var org : orgs) {
        String name = org.path("login").asText();
        if (validOwner(name)) owners.add(name);
      }
      if (orgs.size() < 100) break;
    }
    return new GitHubShare.Result(List.of(), owners, login, null, List.of());
  }

  public static void requireUntracked(Path root, String project) throws IOException {
    if (!project.matches("[a-zA-Z0-9._-]{1,100}") || project.matches("\\.+")
        || project.toLowerCase(java.util.Locale.ROOT).endsWith(".git"))
      throw new IOException("The project name cannot be used as a GitHub repository name.");
    if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
        || !Files.notExists(root.resolve(".git"), LinkOption.NOFOLLOW_LINKS))
      throw new IOException("Project unavailable or already under version control.");
  }

  /** Recheck the account and destination on confirmation. Only a 404 permits a creation attempt. */
  public void check(String project) throws IOException {
    if (!validOwner(request.owner()) || !login().equals(request.login()))
      throw new IOException("GitHub account or owner changed. Select the account again.");
    if (api("/repos/" + request.owner() + "/" + project, null) != null)
      throw new IOException(request.owner() + "/" + project + " already exists on GitHub.");
  }

  public record Created(String origin, String branch) {}

  public Created create(String project) throws IOException {
    if (request.action() != GitHubShare.Action.CREATE || request.privateRepository() == null)
      throw new IOException("Choose repository visibility before sharing.");
    check(project);
    String owner = request.owner();
    String path = owner.equalsIgnoreCase(request.login()) ? "/user/repos" : "/orgs/" + owner + "/repos";
    var repo = api(path, Map.of("name", project, "private", request.privateRepository(), "auto_init", false));
    String branch = repo.path("default_branch").asText("");
    String origin = HOST + "/" + owner + "/" + project + ".git";
    if (!origin.equalsIgnoreCase(repo.path("clone_url").asText())
        || !repo.path("private").isBoolean() || repo.path("private").asBoolean() != request.privateRepository()
        || !Repository.isValidRefName("refs/heads/" + branch))
      throw new IOException("GitHub created a repository with unexpected settings. Check GitHub before retrying.");
    return new Created(origin, branch);
  }

  /** Keep a configured local commit for a normal Publish retry if the first push fails. */
  public void initialize(Path root, Created created) throws Exception {
    Files.createDirectory(root.resolve(".git"));
    try (var git = Git.init().setDirectory(root.toFile()).setInitialBranch(created.branch()).call()) {
      var config = git.getRepository().getConfig();
      config.setString("remote", "origin", "url", created.origin());
      config.setString("remote", "origin", "fetch", "+refs/heads/*:refs/remotes/origin/*");
      config.setString("branch", created.branch(), "remote", "origin");
      config.setString("branch", created.branch(), "merge", "refs/heads/" + created.branch());
      config.setString("klab", null, "credentialId", request.credentialId());
      config.save();
      git.add().addFilepattern(".").call();
      String login = request.login();
      var author = new org.eclipse.jgit.lib.PersonIdent(login, login + "@users.noreply.github.com");
      git.commit().setMessage("Initial commit").setAuthor(author).setCommitter(author).call();
    }
  }

  public void push(Path root, Created created) throws Exception {
    credentials.setEndpoint(created.origin());
    try (var git = Git.open(root.toFile())) {
      push(git, created, Utils.Git.getCredentialsProvider(credentials));
    }
  }

  static void push(Git git, Created created, CredentialsProvider provider) throws Exception {
    String ref = "refs/heads/" + created.branch();
    var results = git.push().setRemote("origin").setRefSpecs(new RefSpec(ref + ":" + ref))
        .setTimeout(60).setCredentialsProvider(provider)
        .setTransportConfigCallback(transport -> {
          if (!created.origin().equals(transport.getURI().toString()))
            throw new SecurityException("The GitHub destination changed.");
          Utils.Git.secureTransport(transport, provider);
        }).call();
    for (var result : results) {
      var update = result.getRemoteUpdate(ref);
      if (update != null && update.getStatus() == RemoteRefUpdate.Status.OK) return;
    }
    throw new IOException("GitHub did not confirm the initial push.");
  }
}
