package org.integratedmodelling.klab.services.reasoner.internal;

import java.nio.file.Path;
import java.util.*;
import org.eclipse.jgit.lib.ObjectId;
import org.integratedmodelling.klab.api.knowledge.Worldview;
import org.integratedmodelling.klab.api.lang.kim.KimConceptStatement;
import org.integratedmodelling.klab.api.services.Authority;
import org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistRequest.Operation;

/** Service-owned public mirrors. A publication captures one main commit per distinct URL. */
public final class AuthorityRepositories {
  public static final String REVISION = "authority.repository.revision";
  private static final String DOCUMENT = "authority.repository.document";
  private final Path directory;
  private final Map<String, AuthorityGitRepository> mirrors = new HashMap<>();
  private final Map<Route, AuthorityGitRepository.Version> documents = new HashMap<>();
  private Map<String, Route> lastRoutes = Map.of();

  public AuthorityRepositories(Path directory) { this.directory = directory; }

  record Route(String url, String path) {
    static Route of(Authority.ConfigurationRequest request) {
      if (!(request.parameters().get("repository") instanceof String url)) return null;
      var urn = (String) request.parameters().get("urn");
      for (String segment : List.of(urn, request.worldview(), request.name()))
        if (!segment.matches("[a-zA-Z0-9][a-zA-Z0-9_.@-]*"))
          throw new IllegalArgumentException("Invalid authority repository path segment");
      return new Route(url, "authorities/" + urn + "/" + request.worldview() + "/" + request.name() + "/codelists.json");
    }
  }

  synchronized AuthorityGitRepository mirror(String url) {
    return mirrors.computeIfAbsent(url, u -> new AuthorityGitRepository(directory.resolve(CachedAuthority.digest(u)), u));
  }

  synchronized AuthorityGitRepository.Version read(Route route, ObjectId head) {
    var previous = documents.get(route);
    if (previous != null && previous.head().equals(head)) return previous;
    var next = mirror(route.url()).read(head, route.path());
    documents.put(route, next);
    return next;
  }

  private Map<String, AuthorityGitRepository.Version> versions(Map<String, Route> routes) {
    var heads = new HashMap<String, ObjectId>();
    var result = new TreeMap<String, AuthorityGitRepository.Version>();
    routes.forEach((name, route) -> result.put(name,
        read(route, heads.computeIfAbsent(route.url(), u -> mirror(u).head(false)))));
    return result;
  }

  private static String revision(Map<String, AuthorityGitRepository.Version> versions) {
    if (versions.isEmpty()) return null;
    var proof = new StringBuilder();
    versions.forEach((name, v) -> proof.append(name).append('=').append(v.blob()).append('\n'));
    return CachedAuthority.digest(proof.toString());
  }

  /** Poll only the routes from the previous source capture. Source changes have a separate key. */
  synchronized String currentRevision() { return revision(versions(lastRoutes)); }

  /** Only the owned copy is enriched. Workers and retained cycles never fetch or resolve credentials. */
  synchronized void freeze(Worldview owned) {
    var routes = new TreeMap<String, Route>();
    var declarations = new LinkedHashMap<String, KimConceptStatement>();
    for (var statement : owned.allConceptStatements()) {
      if (statement.getAuthorityRequired() == null) continue;
      statement.getMetadata().remove(DOCUMENT);
      statement.getMetadata().remove(KimConceptStatement.REPOSITORY_CODELIST_NAMESPACES);
      if (!statement.getAuthorityParameters().containsKey("repository")) continue;
      var request = new Authority.ConfigurationRequest(owned.getUrn(), statement.getAuthorityRequired(),
          statement.getNamespace() + ":" + statement.getUrn(), statement.getAuthorityParameters());
      routes.put(request.name(), Route.of(request));
      declarations.put(request.name(), statement);
    }
    var versions = versions(routes);
    versions.forEach((name, version) -> {
      var metadata = declarations.get(name).getMetadata();
      metadata.put(DOCUMENT, version.json() == null ? "{\"format\":1,\"codelists\":{}}" : version.json());
      var namespaces = new TreeMap<String, String>();
      version.document().codelists().keySet().forEach(ns -> namespaces.put(ns, ns));
      metadata.put(KimConceptStatement.REPOSITORY_CODELIST_NAMESPACES, namespaces);
      var overrides = version.document().entryDefinitions();
      var parameters = declarations.get(name).getAuthorityParameters();
      if (parameters.containsKey("repositoryEntryDefinitions"))
        throw new IllegalArgumentException("repositoryEntryDefinitions is supplied by the authority repository");
      if (!overrides.isEmpty()) parameters.put("repositoryEntryDefinitions", overrides);
    });
    owned.getMetadata().remove(REVISION);
    if (!versions.isEmpty()) owned.getMetadata().put(REVISION, revision(versions));
    lastRoutes = Map.copyOf(routes);
  }

  public static RepositoryCodelists frozen(KimConceptStatement statement) {
    if (statement.getMetadata().get(DOCUMENT) instanceof String json) return RepositoryCodelists.parse(json);
    throw new IllegalStateException("Authority repository was not captured for publication");
  }

  public Authority.PreviewData previewData(Authority.ConfigurationRequest request, boolean fresh) {
    var route = Objects.requireNonNull(Route.of(request));
    var version = read(route, mirror(route.url()).head(fresh));
    return new Authority.PreviewData(version.blob(), version.document().entryDefinitions(), version.document().catalogNames());
  }

  public RepositoryCodelists publicLists(Authority.ConfigurationRequest request) {
    var route = Objects.requireNonNull(Route.of(request));
    return read(route, mirror(route.url()).head(false)).document();
  }

  public org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistResponse execute(
      org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistRequest command,
      AuthorityBindings bindings, Worldview worldview, org.integratedmodelling.klab.api.scope.Scope scope,
      org.integratedmodelling.klab.services.base.BaseService host, Path ledger) {
    var binding = bindings.get(command.authority());
    var route = Objects.requireNonNull(Route.of(binding.request()));
    var git = mirror(route.url());
    var head = git.head(command.operation().requiresAdministrator() || command.operation() == Operation.LIST_CATALOGS);
    var version = read(route, head);
    boolean admin = scope instanceof org.integratedmodelling.klab.services.scopes.ServiceUserScope user
        && user.isAuthorized(org.integratedmodelling.klab.api.authentication.CRUDOperation.ADMINISTER);
    if (command.operation().requiresAdministrator() && !admin)
      throw new SecurityException("Codelist changes require an administrator");
    org.eclipse.jgit.transport.CredentialsProvider credentials = null;
    if (admin && binding.request().parameters().get("credentialSet") instanceof String id) {
      try {
        var stored = host.credentialVault().resolveNamed(id, route.url(), scope);
        credentials = org.integratedmodelling.klab.utilities.Utils.Git.getCredentialsProvider(stored);
      } catch (IllegalStateException | IllegalArgumentException | SecurityException unavailable) {
        // A public mirror remains usable when this service cannot use the named credential.
      }
    }
    var credential = credentials;
    try {
      if (command.operation() == Operation.CREATE_LIST || command.operation() == Operation.RENAME_LIST) {
        var name = command.operation() == Operation.RENAME_LIST ? command.newName() : command.namespace();
        if (name == null || name.isBlank()) throw new IllegalArgumentException("A codelist namespace is required");
        if (worldview.getOntologies().stream().anyMatch(o -> o.getUrn().equals(name)))
          throw new IllegalArgumentException("The codelist namespace is already an ontology");
        for (var other : bindings.snapshot()) {
          if (other == binding) continue;
          var otherRoute = Route.of(other.request());
          var names = otherRoute == null ? bindings.codelists(other.request().name()).namespaces()
              : read(otherRoute, otherRoute.url().equals(route.url()) ? head
                  : mirror(otherRoute.url()).head(true)).document().codelists().keySet();
          if (names.contains(name)) throw new IllegalArgumentException("Another authority uses this codelist namespace");
        }
      }
      // The provider descriptor advertises catalog IDs without enumerating records or contacting the provider.
      var catalogs = worldview.getAuthorityBindings().stream().filter(b -> b.localId().equals(command.authority()))
          .map(Worldview.AuthorityBinding::provider).filter(Objects::nonNull).flatMap(p -> p.codelists().stream()).toList();
      // Serialize local ledger read/modify/write with publication on this mirror. Independent
      // hosts use Git's lease, and background worldview discovery never needs the service lock.
      synchronized (git) {
        var lists = AuthorityCodelists.editing(binding, ledger, version, credential == null ? null
            : (document, message) -> git.commit(route.path(), version, document, message, credential), catalogs);
        return lists.execute(command, scope.getIdentity().getId());
      }
    } finally {
      if (credential instanceof org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider password) password.clear();
    }
  }
}
