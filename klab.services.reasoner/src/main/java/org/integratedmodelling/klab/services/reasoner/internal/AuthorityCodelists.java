package org.integratedmodelling.klab.services.reasoner.internal;

import java.nio.file.*;
import java.nio.channels.FileChannel;
import java.nio.ByteBuffer;
import java.util.*;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.knowledge.Codelist;
import org.integratedmodelling.klab.api.knowledge.impl.CodelistImpl;
import org.integratedmodelling.klab.api.services.reasoner.objects.*;
import org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistResponse.*;

/** Durable review ledger. Publish only after an atomic, forced write; never recover corruption as empty. */
public final class AuthorityCodelists {
  public record State(long revision, List<Proposal> proposals) {}
  private final AuthorityBindings.Binding binding;
  private final Map<String, Codelist> seeds;
  private final Map<String, CodelistPolicy> policies;
  private Map<String, List<SearchCode>> providerSearchCodes;
  private final Path file;
  private State state;
  private RepositoryCodelists repositoryLists;
  private long frozenRevision = -1;
  private Collection<String> advertisedCatalogs = List.of();
  private AuthorityGitRepository.Version version;
  @FunctionalInterface interface Publisher {
    AuthorityGitRepository.Version publish(RepositoryCodelists lists, String message);
  }
  private Publisher publisher;

  public AuthorityCodelists(AuthorityBindings.Binding binding, Path directory) {
    this(binding, directory, null);
  }

  AuthorityCodelists(AuthorityBindings.Binding binding, Path directory, RepositoryCodelists frozen) {
    this.binding = binding;
    this.repositoryLists = frozen;
    var configured = binding.request().parameters().get("codelists");
    var result = new LinkedHashMap<String, Codelist>();
    var configuredPolicies = new LinkedHashMap<String, CodelistPolicy>();
    if (frozen == null && configured != null) {
      if (!(configured instanceof Map<?, ?> names)) throw new IllegalArgumentException("codelists must map provider IDs to local namespaces");
      var advertised = Objects.requireNonNull(binding.provider().getCodelistDefinitions(binding.id()),
          "Provider returned no codelist definitions");
      for (var entry : names.entrySet()) {
        if (!(entry.getKey() instanceof String id) || id.isBlank() || !(entry.getValue() instanceof String namespace)
            || !namespace.matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*"))
          throw new IllegalArgumentException("Invalid codelist namespace binding");
        var definition = advertised.get(id);
        if (advertised.containsKey(id) && definition == null)
          throw new IllegalArgumentException("Provider returned an invalid codelist definition for " + id);
        var seed = definition == null ? new CodelistImpl() : definition.codelist();
        var snapshot = new CodelistImpl();
        snapshot.setName(id);
        for (var keyCode : seed.codes()) {
          if (!(keyCode instanceof String alias) || !(seed.value(keyCode) instanceof String code))
            throw new IllegalArgumentException("Authority codelists require string aliases and authority codes");
          alias(alias);
          snapshot.getEntries().add(new CodelistImpl.Entry(requestAuthority(binding), alias, canonical(code), null, true));
        }
        if (result.putIfAbsent(namespace, snapshot) != null)
          throw new IllegalArgumentException("Duplicate codelist namespace " + namespace);
        configuredPolicies.put(namespace, new CodelistPolicy(id, definition != null,
            definition == null || definition.acceptsProposals()));
      }
    }
    seeds = Map.copyOf(result);
    policies = Map.copyOf(configuredPolicies);
    String key = binding.request().worldview() + "\0" + binding.request().name() + "\0"
        + binding.request().rootIdentity() + "\0" + binding.request().parameters().get("urn");
    file = directory == null ? null : directory.resolve(CachedAuthority.digest(key) + ".json");
    state = new State(0, List.of());
    if (file != null && Files.exists(file)) {
      try { state = Utils.Json.newObjectMapper().readValue(Files.readAllBytes(file), State.class); }
      catch (Exception e) { throw new IllegalStateException("Cannot read authority proposal ledger", e); }
      if (state == null || state.proposals() == null) throw new IllegalStateException("Invalid authority proposal ledger");
    }
    // Validate seed shape before making the bridge available.
    if (frozen == null) published();
  }

  static AuthorityCodelists editing(AuthorityBindings.Binding binding, Path ledger,
      AuthorityGitRepository.Version version, Publisher publisher) {
    return editing(binding, ledger, version, publisher, List.of());
  }

  static AuthorityCodelists editing(AuthorityBindings.Binding binding, Path ledger,
      AuthorityGitRepository.Version version, Publisher publisher, Collection<String> advertisedCatalogs) {
    var lists = new AuthorityCodelists(binding, ledger, version.document());
    lists.advertisedCatalogs = advertisedCatalogs;
    lists.version = version;
    lists.publisher = publisher;
    return lists;
  }

  private static String requestAuthority(AuthorityBindings.Binding binding) { return binding.request().name(); }

  public Set<String> namespaces() { return repositoryLists == null ? seeds.keySet() : repositoryLists.codelists().keySet(); }
  record SearchCode(String alias, String code) {}

  /** Provider catalogs belong to the configured bridge and are rebuilt with a new binding. */
  synchronized Map<String, List<SearchCode>> providerSearchCodes() {
    if (providerSearchCodes == null) {
      var codes = new LinkedHashMap<String, List<SearchCode>>();
      binding.provider().getCodelistDefinitions(binding.id()).forEach((id, definition) -> {
        var entries = new ArrayList<SearchCode>();
        var list = definition.codelist();
        for (var alias : list.codes()) {
          if (alias instanceof String name && list.value(alias) instanceof String code)
            entries.add(new SearchCode(name, code));
        }
        codes.put(id, List.copyOf(entries));
      });
      providerSearchCodes = Map.copyOf(codes);
    }
    return providerSearchCodes;
  }

  synchronized Map<String, String> searchCatalogNames() {
    var providerIds = providerSearchCodes().keySet();
    if (repositoryLists != null) return repositoryLists.catalogs(providerIds);
    var names = new TreeMap<String, String>();
    providerIds.forEach(id -> names.put(id, id));
    policies.values().forEach(policy -> names.putIfAbsent(policy.listId(), policy.listId()));
    return names;
  }

  String searchCatalog(String namespace) {
    return repositoryLists == null ? policies.get(namespace).listId()
        : repositoryLists.codelists().get(namespace).listId();
  }

  String providerCatalog(String name) { return repositoryLists == null ? name : repositoryLists.providerCatalog(name); }
  boolean isInCatalog(String namespace, String name) {
    return repositoryLists != null && repositoryLists.codelists().get(namespace).listId().equals(name);
  }
  public synchronized long revision() {
    // Keep the existing numeric wire contract exactly representable in JavaScript.
    if (version != null) return Long.parseLong(
        CachedAuthority.digest(version.blob() + "/" + state.revision()).substring(0, 13), 16);
    if (repositoryLists == null) return state.revision();
    // IDE validation and proposal feedback subscribe to this binding's accepted codelist revision.
    if (frozenRevision < 0) frozenRevision = publishedRevision(repositoryLists);
    return frozenRevision;
  }

  static long publishedRevision(RepositoryCodelists lists) {
    try {
      var digest = java.security.MessageDigest.getInstance("SHA-256").digest(lists.bytes());
      return java.nio.ByteBuffer.wrap(digest).getLong() >>> 12;
    } catch (java.io.IOException | java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException("Cannot fingerprint the published codelists", e);
    }
  }

  private String canonical(String code) {
    if (code == null || code.isBlank()) throw new IllegalArgumentException("An authority code is required");
    var identity = binding.provider().resolveIdentity(binding.id(), code);
    if (identity == null || identity.getId() == null || identity.getId().isBlank()
        || org.integratedmodelling.klab.api.utils.Utils.Notifications.hasErrors(identity.getNotifications()))
      throw new IllegalArgumentException("Authority code cannot be resolved");
    AuthorityIdentitySyntax.encode(binding.request().name(), identity.getId());
    return identity.getId();
  }

  private void namespace(String namespace) {
    if (namespace == null || !namespaces().contains(namespace)) throw new IllegalArgumentException("Codelist namespace is not configured");
  }
  static void alias(String alias) {
    if (alias == null || !alias.matches("[A-Z][A-Za-z0-9_]*"))
      throw new IllegalArgumentException("Alias must be a concept identifier");
  }

  private Map<String, LinkedHashMap<String, String>> published() {
    var result = new LinkedHashMap<String, LinkedHashMap<String, String>>();
    if (repositoryLists != null) {
      repositoryLists.codelists().forEach((ns, list) -> result.put(ns, new LinkedHashMap<>(list.entries())));
      return result;
    }
    seeds.forEach((namespace, seed) -> {
      var entries = new LinkedHashMap<String, String>();
      for (var key : seed.codes()) {
        if (!(key instanceof String name) || !(seed.value(key) instanceof String code))
          throw new IllegalArgumentException("Authority codelists require string aliases and authority codes");
        alias(name);
        entries.put(name, code);
      }
      result.put(namespace, entries);
    });
    for (var proposal : state.proposals()) {
      var entries = result.get(proposal.namespace());
      if (entries == null) continue;
      if (proposal.status() == Status.ACCEPTED || proposal.status() == Status.REDIRECTED || proposal.status() == Status.MANAGED)
        entries.put(proposal.approvedAlias(), proposal.identity());
      else if (proposal.status() == Status.DELETED) entries.remove(proposal.approvedAlias());
    }
    return result;
  }

  private boolean protectedAlias(String namespace, String alias) {
    return seeds.get(namespace).value(alias) != null || state.proposals().stream().anyMatch(p ->
        p.namespace().equals(namespace) && alias.equals(p.approvedAlias())
        && (p.status() == Status.ACCEPTED || p.status() == Status.REDIRECTED));
  }

  private void requireEditable(String namespace, String alias) {
    if (resolve(namespace, alias) == null) throw new NoSuchElementException("Alias is not published");
    if (protectedAlias(namespace, alias)) throw new IllegalArgumentException("Community and predefined aliases are read-only");
    if (state.proposals().stream().noneMatch(p -> p.namespace().equals(namespace)
        && alias.equals(p.approvedAlias()) && p.status() == Status.MANAGED))
      throw new IllegalArgumentException("Only directly managed aliases can be edited");
  }

  public synchronized String resolve(String namespace, String alias) {
    if (repositoryLists != null) {
      var list = repositoryLists.codelists().get(namespace);
      return list == null ? null : list.entries().get(alias);
    }
    var entries = published().get(namespace);
    return entries == null ? null : entries.get(alias);
  }

  /** Reverse lookup in the published ledger; pending/rejected proposals are never suggestions. */
  public synchronized List<String> aliases(String canonicalCode) {
    return aliases(Set.of(canonicalCode)).getOrDefault(canonicalCode, List.of());
  }

  /** One scan of the accepted lists for all distinct identities in an explorer neighborhood. */
  public synchronized Map<String, List<String>> aliases(Set<String> canonicalCodes) {
    var result = new HashMap<String, List<String>>();
    published().forEach((namespace, entries) -> entries.forEach((alias, code) -> {
      if (canonicalCodes.contains(code))
        result.computeIfAbsent(code, ignored -> new ArrayList<>()).add(namespace + ":" + alias);
    }));
    result.replaceAll((code, names) -> names.stream().sorted().toList());
    return result;
  }

  synchronized Map<String, Codelist> publishedLists() {
    var lists = new LinkedHashMap<String, Codelist>();
    published().forEach((namespace, entries) -> {
      var list = new CodelistImpl();
      list.setName(namespace); list.setUrn(namespace); list.setWorldview(binding.request().worldview());
      list.setAuthorityId(binding.request().name()); list.setRootConceptId(binding.request().rootIdentity());
      entries.forEach((alias, code) -> list.getEntries().add(new CodelistImpl.Entry(
          binding.request().name(), alias, code, null, true)));
      lists.put(namespace, list);
    });
    return Map.copyOf(lists);
  }

  public synchronized AuthorityCodelistResponse snapshot() {
    var effectivePolicies = policies;
    if (repositoryLists != null) {
      effectivePolicies = new TreeMap<>();
      for (var entry : repositoryLists.codelists().entrySet())
        effectivePolicies.put(entry.getKey(), entry.getValue().policy());
    }
    return new AuthorityCodelistResponse(revision(), publishedLists(), publishedProposals(), effectivePolicies,
        version == null ? null : new RepositoryStatus(version.blob(), publisher != null), null,
        repositoryLists == null ? Map.of() : repositoryLists.catalogs(advertisedCatalogs));
  }

  /** Private ledgers on every Reasoner follow the public list's stable key across Git renames. */
  private List<Proposal> publishedProposals() {
    if (repositoryLists == null || state.proposals().isEmpty()) return state.proposals();
    var names = new HashMap<String, String>();
    repositoryLists.codelists().forEach((name, list) -> names.put(list.proposalKey(name), name));
    return state.proposals().stream().map(p -> {
      var name = names.get(p.namespace());
      if (name == null) name = p.namespace().split("#", 2)[0]; // original name of a deleted list
      return name.equals(p.namespace()) ? p : new Proposal(p.id(), name, p.alias(), p.identity(), p.status(),
          p.approvedAlias(), p.message(), p.submittedBy(), p.reviewedBy(), p.revision(), p.sources());
    }).toList();
  }

  private void publish(RepositoryCodelists next, String message) {
    if (next.equals(repositoryLists)) return;
    version = publisher.publish(next, message);
    repositoryLists = version.document();
  }

  private AuthorityCodelistResponse editPublished(AuthorityCodelistRequest request) {
    var name = request.namespace();
    var list = name == null ? null : repositoryLists.codelists().get(name);
    switch (request.operation()) {
      case RENAME_LIST -> {
        namespace(name);
        publish(repositoryLists.renameList(name, request.newName()), "Rename codelist " + name + " to " + request.newName());
      }
      case RENAME_CATALOG -> publish(repositoryLists.renameCatalog(request.catalog(), request.newName(), advertisedCatalogs),
          "Rename catalog " + request.catalog() + " to " + request.newName());
      case UPDATE_DEFINITION -> {
        namespace(name);
        String code = definitionCode(request, list);
        if (request.definition() == null || request.definition().length() > 131072)
          throw new IllegalArgumentException("Missing or oversized entry definition");
        var normalized = binding.provider().validateCodelistEntry(binding.id(), providerCatalog(list.listId()), code, request.definition());
        publish(repositoryLists.replace(name, list.withDefinition(code, normalized)),
            "Update interpretation for " + name + ":" + request.alias());
      }
      case CREATE_LIST -> {
        RepositoryCodelists.requireNewNamespace(name);
        if (list != null) throw new IllegalArgumentException("Codelist already exists");
        String catalog = repositoryLists.catalogNames().getOrDefault(name, name);
        var created = new RepositoryCodelists.Definition(catalog, false, true, Map.of())
            .withProposalKey(name + "#" + UUID.randomUUID());
        publish(repositoryLists.replace(name, created),
            "Create codelist " + name);
      }
      case DELETE_LIST -> {
        namespace(name);
        publish(repositoryLists.replace(name, null), "Delete codelist " + name);
      }
      case CREATE, UPDATE, DELETE -> {
        namespace(name);
        alias(request.alias());
        var entries = new TreeMap<>(list.entries());
        boolean create = request.operation() == AuthorityCodelistRequest.Operation.CREATE;
        if (!create && entries.remove(request.alias()) == null)
          throw new NoSuchElementException("Alias is not published");
        if (request.operation() != AuthorityCodelistRequest.Operation.DELETE) {
          String chosen = create ? request.alias() : request.approvedAlias();
          alias(chosen);
          if (entries.containsKey(chosen)) throw new IllegalArgumentException("Alias already exists");
          entries.put(chosen, canonical(request.identity()));
        }
        publish(repositoryLists.replace(name, list.withEntries(entries)), request.operation() + " " + name + ":" + request.alias());
      }
      default -> throw new IllegalArgumentException("Unsupported codelist operation");
    }
    return snapshot();
  }

  private String definitionCode(AuthorityCodelistRequest request, RepositoryCodelists.Definition list) {
    var code = list.entries().get(request.alias());
    if (code == null) throw new NoSuchElementException("Alias is not published");
    return code;
  }

  public synchronized AuthorityCodelistResponse execute(AuthorityCodelistRequest request, String actor) {
    if (request.operation() == AuthorityCodelistRequest.Operation.LIST) return snapshot();
    if (request.operation() == AuthorityCodelistRequest.Operation.LIST_CATALOGS) {
      var names = new TreeMap<String,String>();
      if (repositoryLists != null) names.putAll(repositoryLists.catalogs(advertisedCatalogs));
      else policies.values().forEach(p -> names.put(p.listId(), p.listId()));
      return new AuthorityCodelistResponse(revision(), Map.of(), List.of(), Map.of(), null, null, names);
    }
    if (request.operation() == AuthorityCodelistRequest.Operation.GET_DEFINITION) {
      if (version == null) throw new UnsupportedOperationException("Configure an authority repository to edit definitions");
      namespace(request.namespace());
      var list = repositoryLists.codelists().get(request.namespace());
      var code = definitionCode(request, list);
      var form = binding.provider().codelistEntryEditor(binding.id(), providerCatalog(list.listId()), code);
      var value = list.definitions().get(code);
      var editor = value == null ? form : new org.integratedmodelling.klab.api.services.Authority.EntryEditor(
          form.title(), form.schema(), value.toString());
      return new AuthorityCodelistResponse(revision(), Map.of(), List.of(), Map.of(),
          new RepositoryStatus(version.blob(), publisher != null), editor);
    }
    if (repositoryLists != null) {
      if (version == null) throw new UnsupportedOperationException("This semantic generation is immutable");
      if (request.operation().requiresAdministrator()) {
        if (publisher == null) throw new SecurityException("The configured repository credential is unavailable");
        if (request.expectedRevision() != revision()) throw new ConcurrentModificationException("Codelists changed. Refresh before saving.");
        if (request.operation() != AuthorityCodelistRequest.Operation.REVIEW) return editPublished(request);
      }
    } else if (request.operation() == AuthorityCodelistRequest.Operation.CREATE_LIST
        || request.operation() == AuthorityCodelistRequest.Operation.RENAME_LIST
        || request.operation() == AuthorityCodelistRequest.Operation.RENAME_CATALOG
        || request.operation() == AuthorityCodelistRequest.Operation.DELETE_LIST
        || request.operation() == AuthorityCodelistRequest.Operation.UPDATE_DEFINITION)
      throw new UnsupportedOperationException("Configure an authority repository to manage codelists");
    namespace(request.namespace());
    String proposalKey = repositoryLists == null ? request.namespace()
        : repositoryLists.codelists().get(request.namespace()).proposalKey(request.namespace());
    var next = new ArrayList<>(state.proposals());
    long revision = state.revision() + 1;
    if (request.operation() == AuthorityCodelistRequest.Operation.SUBMIT) {
      if (!(repositoryLists == null ? policies.get(request.namespace()).acceptsProposals()
          : repositoryLists.codelists().get(request.namespace()).acceptsProposals()))
        throw new IllegalArgumentException("Codelist " + request.namespace() + " does not accept proposals");
      alias(request.alias());
      String identity = canonical(request.identity());
      String id = CachedAuthority.digest(proposalKey + "\0" + request.alias() + "\0" + identity);
      var source = request.source();
      if (source != null && (source.document() == null || source.document().isBlank()
          || source.sourceHash() == null || !source.sourceHash().matches("[a-fA-F0-9]{64}")
          || source.offset() < 0 || source.length() <= 0)) throw new IllegalArgumentException("Invalid proposal source");
      var previous = next.stream().filter(p -> p.id().equals(id)).findFirst().orElse(null);
      if (previous != null) {
        if (source == null || previous.sources().contains(source)) return snapshot();
        var sources = new ArrayList<>(previous.sources()); sources.add(source);
        next.set(next.indexOf(previous), new Proposal(previous.id(), previous.namespace(), previous.alias(),
            previous.identity(), previous.status(), previous.approvedAlias(), previous.message(),
            previous.submittedBy(), previous.reviewedBy(), revision, List.copyOf(sources)));
      } else {
        next.add(new Proposal(id, proposalKey, request.alias(), identity, Status.PENDING,
            null, null, actor, null, revision, source == null ? List.of() : List.of(source)));
      }
    } else {
      if (request.expectedRevision() != revision()) throw new ConcurrentModificationException("Proposal ledger changed");
      if (request.operation() == AuthorityCodelistRequest.Operation.CREATE
          || request.operation() == AuthorityCodelistRequest.Operation.UPDATE) {
        boolean update = request.operation() == AuthorityCodelistRequest.Operation.UPDATE;
        String chosen = update ? request.approvedAlias() : request.alias();
        alias(chosen);
        String identity = canonical(request.identity());
        if (update) requireEditable(request.namespace(), request.alias());
        if (protectedAlias(request.namespace(), chosen))
          throw new IllegalArgumentException("Community and predefined aliases are read-only");
        if ((!update || !chosen.equals(request.alias())) && resolve(request.namespace(), chosen) != null)
          throw new IllegalArgumentException("Alias already exists");
        if (update) {
          next.add(new Proposal(UUID.randomUUID().toString(), request.namespace(), request.alias(),
              resolve(request.namespace(), request.alias()), Status.DELETED, request.alias(),
              request.message(), actor, actor, revision, List.of()));
        }
        next.add(new Proposal(UUID.randomUUID().toString(), request.namespace(), chosen, identity,
            Status.MANAGED, chosen, request.message(), actor, actor, revision, List.of()));
      } else if (request.operation() == AuthorityCodelistRequest.Operation.DELETE) {
        requireEditable(request.namespace(), request.alias());
        alias(request.alias());
        String code = resolve(request.namespace(), request.alias());
        if (code == null) throw new NoSuchElementException("Alias is not published");
        for (int i = 0; i < next.size(); i++) {
          var previous = next.get(i);
          if (previous.namespace().equals(request.namespace()) && request.alias().equals(previous.approvedAlias())
              && (previous.status() == Status.ACCEPTED || previous.status() == Status.REDIRECTED))
            next.set(i, new Proposal(previous.id(), previous.namespace(), previous.alias(), previous.identity(),
                Status.DELETED, previous.approvedAlias(), request.message(), previous.submittedBy(), actor,
                revision, previous.sources()));
        }
        next.add(new Proposal(UUID.randomUUID().toString(), request.namespace(), request.alias(), code,
            Status.DELETED, request.alias(), request.message(), actor, actor, revision, List.of()));
      } else {
        var previous = next.stream().filter(p -> p.id().equals(request.proposalId())).findFirst()
            .orElseThrow(() -> new NoSuchElementException("Unknown proposal"));
        if (!previous.namespace().equals(proposalKey) || previous.status() != Status.PENDING)
          throw new IllegalArgumentException("Proposal is not pending in this namespace");
        if (request.decision() == null) throw new IllegalArgumentException("Decision required");
        String approved = null;
        Status status = Status.REJECTED;
        if (request.decision() == AuthorityCodelistRequest.Decision.ACCEPT) {
          if (!canonical(previous.identity()).equals(previous.identity()))
            throw new IllegalArgumentException("Authority identity changed; submit a new proposal");
          approved = request.approvedAlias() == null ? previous.alias() : request.approvedAlias();
          alias(approved);
          String old = resolve(request.namespace(), approved);
          if (old != null && !old.equals(previous.identity())) throw new IllegalArgumentException("Alias already denotes another identity");
          final String chosen = approved;
          if (next.stream().anyMatch(p -> p.namespace().equals(previous.namespace())
              && chosen.equals(p.approvedAlias()) && (p.status() == Status.ACCEPTED || p.status() == Status.REDIRECTED) && !p.identity().equals(previous.identity())))
            throw new IllegalArgumentException("A historical alias cannot be reassigned");
          status = approved.equals(previous.alias()) ? Status.ACCEPTED : Status.REDIRECTED;
          if (repositoryLists != null) {
            var list = repositoryLists.codelists().get(request.namespace());
            var entries = new TreeMap<>(list.entries());
            entries.put(approved, previous.identity());
            publish(repositoryLists.replace(request.namespace(), list.withEntries(entries)),
                "Accept " + request.namespace() + ":" + approved);
          }
        }
        next.set(next.indexOf(previous), new Proposal(previous.id(), previous.namespace(), previous.alias(),
            previous.identity(), status, approved, request.message(), previous.submittedBy(), actor,
            revision, previous.sources()));
      }
    }
    commit(new State(revision, List.copyOf(next)));
    return snapshot();
  }

  private void commit(State next) {
    if (file != null) {
      Path temporary = null;
      try {
        Files.createDirectories(file.getParent());
        temporary = Files.createTempFile(file.getParent(), "proposals-", ".tmp");
        byte[] bytes = Utils.Json.newObjectMapper().writeValueAsBytes(next);
        try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
          var buffer = ByteBuffer.wrap(bytes);
          while (buffer.hasRemaining()) channel.write(buffer);
          channel.force(true);
        }
        Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (Exception e) { throw new IllegalStateException("Authority proposal was not persisted", e); }
      finally { if (temporary != null) try { Files.deleteIfExists(temporary); } catch (Exception ignored) {} }
    }
    state = next;
  }
}
