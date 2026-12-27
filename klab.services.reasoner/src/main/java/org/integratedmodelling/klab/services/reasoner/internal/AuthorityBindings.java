package org.integratedmodelling.klab.services.reasoner.internal;

import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.services.Authority;
import org.integratedmodelling.klab.api.services.AuthorityConfigurationException;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.WorldviewBoundAuthority;
import org.integratedmodelling.klab.api.knowledge.Worldview;
import org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse;
import org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityMatchRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityMatchRequest.Input;
import org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityMatchRequest.Match;
import org.integratedmodelling.klab.api.services.runtime.Notification;

/** Configured bridges owned by one Reasoner's loaded worldview. Provider state stays in the provider. */
public final class AuthorityBindings {
  public record Binding(Authority.ConfigurationRequest request, Authority provider, String id) {}

  /** The selected provider explicitly rejected the binding during configuration or validation. */
  static final class Rejected extends IllegalArgumentException {
    final String binding;

    Rejected(String binding, String diagnostic, RuntimeException cause) {
      super(diagnostic, cause);
      this.binding = binding;
    }

    static RuntimeException classify(Authority.ConfigurationRequest request, Authority provider,
        String phase, RuntimeException failure) {
      if (!(failure instanceof IllegalArgumentException || failure instanceof KlabValidationException))
        return failure;
      var name = org.integratedmodelling.klab.components.OwnedBootstrapDiagnostics.identifier(request.name());
      var urn = org.integratedmodelling.klab.components.OwnedBootstrapDiagnostics.identifier(provider.getUrn());
      var diagnostic = "AUTHORITY_BINDING_REJECTED: " + name + " (" + urn + ") during " + phase;
      if (failure instanceof AuthorityConfigurationException configuration) {
        diagnostic += ". " + configuration.getMessage();
        if (configuration.remedy() != null) diagnostic += ". Fix: " + configuration.remedy();
      }
      var rejected = new Rejected(request.name(), diagnostic, failure);
      for (var suppressed : failure.getSuppressed()) rejected.addSuppressed(suppressed);
      return rejected;
    }
  }

  private final Map<String, Binding> bindings = new LinkedHashMap<>();
  private final java.nio.file.Path cacheRoot;
  private final Map<String, AuthorityCodelists> codelists = new LinkedHashMap<>();

  /** Without a cache root, use providers directly (e.g. isolated unit tests). */
  public AuthorityBindings() { this.cacheRoot = null; }

  /** Production bridges persist successful provider results beneath the Reasoner's data directory. */
  public AuthorityBindings(java.nio.file.Path cacheRoot) {
    this.cacheRoot = java.util.Objects.requireNonNull(cacheRoot);
  }

  /** Accept the loaded instance ID for compatibility, but persist the stable worldview name. */
  public static Authority.ConfigurationRequest forWorldview(
      Authority.ConfigurationRequest request, Worldview worldview) {
    if (worldview == null || worldview.getUrn() == null || worldview.getUrn().isBlank()
        || (!request.worldview().equals(worldview.getUrn())
            && !request.worldview().equals(worldview.getWorldviewId()))) {
      throw new KlabValidationException("Authority bridge must use the loaded worldview");
    }
    return new Authority.ConfigurationRequest(worldview.getUrn(), request.name(),
        request.rootIdentity(), request.parameters());
  }

  public synchronized String configure(Authority.ConfigurationRequest request, Authority provider) {
    return configure(request, provider, null);
  }

  public synchronized String configure(Authority.ConfigurationRequest request, Authority provider,
                                       RepositoryCodelists frozen) {
    return configure(request, provider, frozen, false);
  }

  public synchronized String configure(Authority.ConfigurationRequest request, Authority provider,
                                       RepositoryCodelists frozen, boolean ownedCapture) {
    return configure(request, provider, frozen, ownedCapture, null);
  }

  public synchronized String configure(Authority.ConfigurationRequest request, Authority provider,
      RepositoryCodelists frozen, boolean ownedCapture,
      org.integratedmodelling.klab.api.services.ConfiguredAuthoritySnapshot snapshot) {
    if (!request.semanticBoundaries().isEmpty()) request.requireSupportedBoundaries(provider.getSemanticBoundaries());
    var previous = bindings.get(request.name());
    if (previous != null) {
      if ((previous.provider() == provider || (previous.provider() instanceof CachedAuthority cached && cached.wraps(provider)))
          && previous.request().equals(request)) return previous.id();
      throw new KlabValidationException("Duplicate local authority name: " + request.name());
    }
    var capabilities = provider.getCapabilities();
    if (capabilities != null && capabilities.getWorldview() != null
        && !request.worldview().equals(capabilities.getWorldview()))
      throw new KlabValidationException("Authority is incompatible with worldview " + request.worldview());
    Authority hosted = cacheRoot == null ? provider : new CachedAuthority(provider, cacheRoot, true, ownedCapture);
    String id;
    try {
      id = snapshot == null
          ? WorldviewBoundAuthority.prepare(hosted, cacheRoot == null ? providerRequest(request) : request)
          : ((CachedAuthority) hosted).configure(request, snapshot);
    } catch (RuntimeException failure) {
      throw Rejected.classify(request, provider, "configuration", failure);
    }
    if (id == null || id.isBlank())
      throw new KlabValidationException("Authority returned an empty configuration ID: " + request.name());
    var binding = new Binding(request, hosted, id);
    try {
      var lists = new AuthorityCodelists(binding, cacheRoot == null || frozen != null ? null
          : cacheRoot.resolveSibling("authority-codelists"), frozen);
      for (var existing : codelists.values())
        for (var namespace : lists.namespaces())
          if (existing.namespaces().contains(namespace)) throw new KlabValidationException("Duplicate codelist namespace " + namespace);
      codelists.put(request.name(), lists);
      bindings.put(request.name(), binding);
    } catch (RuntimeException failure) { hosted.releaseConfiguration(id); throw failure; }
    return id;
  }

  public synchronized void validateWorldview(Reasoner reasoner) {
    for (var binding : bindings.values()) validateWorldview(binding, reasoner);
  }

  public synchronized void validateWorldview(Binding binding, Reasoner reasoner) {
    try (var phase = CandidateTrace.phase(CandidateTrace.Phase.AUTHORITY_VALIDATION,
        CandidateTrace.enabled() ? CandidateTrace.digest(binding.request().name()) : null)) {
      if (binding.provider() instanceof CachedAuthority cached)
        cached.validateWorldview(binding.id(), reasoner);
      else WorldviewBoundAuthority.validate(binding.provider(), binding.id(), reasoner);
    } catch (RuntimeException failure) {
      codelists.remove(binding.request().name());
      bindings.remove(binding.request().name());
      try { binding.provider().releaseConfiguration(binding.id()); }
      catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
      throw Rejected.classify(binding.request(), binding.provider(), "validation", failure);
    }
  }

  public synchronized Map<String, org.integratedmodelling.klab.api.services.ConfiguredAuthoritySnapshot> configuredSnapshots() {
    var result = new java.util.TreeMap<String, org.integratedmodelling.klab.api.services.ConfiguredAuthoritySnapshot>();
    long total = 0;
    for (var binding : bindings.values()) {
      var snapshot = binding.provider() instanceof CachedAuthority cached ? cached.configuredSnapshot(binding.id())
          : binding.provider() instanceof org.integratedmodelling.klab.api.services.SnapshottingAuthority snapshotting
              ? snapshotting.captureConfiguration(binding.id()) : null;
      if (snapshot == null) continue;
      if (!snapshot.providerUrn().equals(binding.provider().getUrn()) || !snapshot.request().equals(providerRequest(binding.request())))
        throw new KlabValidationException("Configured snapshot differs from its successful bridge");
      total += snapshot.state().length;
      if (total > 256L * 1024 * 1024) throw new KlabValidationException("Configured snapshots exceed total bound");
      result.put(binding.request().name(), snapshot);
    }
    return Map.copyOf(result);
  }

  /** Published semantic mappings only, excluding proposal/audit/revision bookkeeping. */
  public synchronized Object semanticCodelists() {
    var result = new java.util.TreeMap<String,Object>();
    codelists.forEach((name, lists) -> {
      var namespaces = new java.util.TreeMap<String,Object>();
      lists.publishedLists().forEach((namespace, list) -> {
        var entries = new java.util.ArrayList<Object>();
        for (var code : list.codes()) entries.add(java.util.Arrays.asList(code, list.value(code)));
        namespaces.put(namespace, java.util.Arrays.asList(list.getAuthorityId(), list.getRootConceptId(), entries));
      });
      result.put(name, namespaces);
    });
    return result;
  }

  /** Namespace bindings belong to the Reasoner, not to the provider's parameter schema. */
  public static Authority.ConfigurationRequest providerRequest(Authority.ConfigurationRequest request) {
    var parameters = new LinkedHashMap<>(request.parameters());
    parameters.remove("codelists");
    parameters.remove("repository");
    parameters.remove("credentialSet");
    return new Authority.ConfigurationRequest(request.worldview(), request.name(),
        request.rootIdentity(), parameters);
  }

  // Keep the accepted-runtime fast path limited to catalog discovery. Filters may
  // require live identities and must follow normal semantic evaluation.
  static boolean catalogDiscovery(
      org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchRequest request) {
    return request.query().isBlank() && request.filter() == null && request.catalog() == null;
  }

  /** Search only exact bindings. Dotted filter aliases must be supplied as explicit filters. */
  public synchronized org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse search(
      org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchRequest request) {
    var binding = get(request.authority());
    var status = org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse.Status.UNAVAILABLE;
    if (binding == null) return org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse
        .failure(status, "Authority is not configured");
    try {
      var lists = codelists.get(request.authority());
      var catalogNames = request.includeCodelists() ? lists.searchCatalogNames() : Map.<String, String>of();
      var listNames = request.includeCodelists() ? lists.namespaces().stream().sorted().toList() : List.<String>of();
      boolean browse = request.query().isBlank();
      boolean catalogFilter = request.catalog() != null;
      if (catalogDiscovery(request))
        return new AuthoritySearchResponse(AuthoritySearchResponse.Status.OK, List.of(), 0, -1,
            List.of(), catalogNames, listNames, Map.of());
      if (catalogFilter && !catalogNames.containsKey(request.catalog()))
        return AuthoritySearchResponse.failure(AuthoritySearchResponse.Status.UNSUPPORTED,
            "The catalog is unavailable in this authority binding");
      var capabilities = binding.provider().getCapabilities();
      boolean searchable = capabilities != null && capabilities.isSearchable();
      if (!searchable && catalogNames.isEmpty() && (lists == null || lists.namespaces().isEmpty()))
        return org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse.failure(
            org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse.Status.UNSUPPORTED,
            "This authority does not support search");
      boolean listFilter = lists != null && request.filter() != null && lists.namespaces().contains(request.filter());
      if (browse && !catalogFilter && !listFilter)
        return AuthoritySearchResponse.failure(AuthoritySearchResponse.Status.UNSUPPORTED,
            "Choose a codelist to browse");
      if (request.filter() != null && !listFilter && (capabilities == null || !capabilities.areSubAuthoritiesSearchFilters()
          || capabilities.getSubAuthorities() == null || capabilities.getSubAuthorities().stream()
              .noneMatch(pair -> request.filter().equals(pair.getFirst()))))
        return org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse.failure(
            org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse.Status.UNSUPPORTED,
            "The authority does not advertise this search filter");
      var found = (listFilter || catalogFilter || !searchable) ? List.<Authority.Identity>of()
          : binding.provider().search(request.query(), request.filter(), binding.id());
      if (found == null) throw new IllegalStateException("Provider returned no search response");
      var unique = new java.util.LinkedHashMap<String, Authority.Identity>();
      for (var identity : found) {
        if (identity == null || identity.getId() == null || identity.getId().isBlank())
          throw new IllegalStateException("Provider returned an invalid candidate");
        unique.putIfAbsent(identity.getId(), identity);
      }
      if (request.filter() == null && !catalogFilter) {
        try {
          var exact = binding.provider().resolveIdentity(binding.id(), request.query());
          if (exact != null && exact.getId() != null
              && !org.integratedmodelling.klab.api.utils.Utils.Notifications.hasErrors(exact.getNotifications()))
            unique.putIfAbsent(exact.getId(), exact);
        } catch (RuntimeException ignored) { /* A free-text query need not be a valid authority code. */ }
      }
      var providerCodes = request.includeCodelists() ? lists.providerSearchCodes()
          : Map.<String, List<AuthorityCodelists.SearchCode>>of();
      var resolved = new HashMap<String, Authority.Identity>();
      if (request.includeCodelists()) resolved.putAll(unique);
      String query = request.query().toLowerCase(Locale.ROOT);
      if (request.filter() == null) {
        for (var catalog : providerCodes.entrySet()) {
          if (catalogFilter && !catalog.getKey().equals(request.catalog())) continue;
          for (var entry : catalog.getValue()) {
            boolean textMatch = browse || contains(entry.alias(), query) || contains(entry.code(), query);
            if (!catalogFilter && !textMatch) continue;
            var identity = resolveSearchCode(binding, resolved, entry.code());
            if (identity != null && (textMatch || contains(identity.getLabel(), query)))
              unique.putIfAbsent(identity.getId(), identity);
          }
        }
      }
      var aliases = new java.util.LinkedHashMap<String, java.util.List<String>>();
      if (lists != null) {
        for (var entry : lists.publishedLists().entrySet()) {
          boolean catalogMatch = !catalogFilter && request.filter() == null && lists.isInCatalog(entry.getKey(), request.query());
          for (var alias : entry.getValue().codes()) {
            String code = (String) entry.getValue().value(alias);
            aliases.computeIfAbsent(code, key -> new java.util.ArrayList<>()).add(entry.getKey() + ":" + alias);
            if (catalogFilter && !lists.searchCatalog(entry.getKey()).equals(catalogNames.get(request.catalog()))) continue;
            if (listFilter && !entry.getKey().equals(request.filter())) continue;
            if (request.filter() != null && !listFilter) continue;
            var identity = resolveSearchCode(binding, resolved, code);
            if (identity == null) continue;
            if (browse || catalogMatch || contains(entry.getKey() + ":" + alias, query)
                || contains(code, query) || contains(identity.getLabel(), query))
              unique.putIfAbsent(identity.getId(), identity);
          }
        }
      }
      var candidates = new java.util.ArrayList<>(unique.values());
      int from = Math.min(request.offset(), candidates.size());
      int end = Math.min(from + request.limit(), candidates.size());
      var matches = new java.util.ArrayList<org.integratedmodelling.klab.api.services.resources.objects.AuthorityIdentity>();
      for (var identity : candidates.subList(from, end)) {
        var copy = new org.integratedmodelling.klab.api.services.resources.objects.AuthorityIdentity();
        copy.setAliases(aliases.getOrDefault(identity.getId(), java.util.List.of()));
        copy.setId(identity.getId()); copy.setAuthorityName(binding.request().name());
        copy.setSemanticBoundaries(identity.getSemanticBoundaries());
        copy.setHierarchyStatus(identity.getHierarchyStatus());
        copy.setLocator(org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityIdentitySyntax
            .encode(binding.request().name(), identity.getId()));
        copy.setLabel(identity.getLabel()); copy.setDescription(identity.getDescription());
        copy.setScore(identity.getScore()); copy.setConceptName(identity.getConceptName());
        copy.setNotifications(identity.getNotifications() == null ? java.util.List.of()
            : new java.util.ArrayList<>(identity.getNotifications()));
        // Provider-local files and configuration details do not belong in discovery results.
        matches.add(copy);
      }
      var memberships = new TreeMap<String, List<String>>();
      if (request.includeCodelists()) {
        var pageMemberships = new HashMap<String, Set<String>>();
        for (var match : matches) pageMemberships.put(match.getId(), new TreeSet<>());
        for (var catalog : providerCodes.entrySet()) {
          for (var entry : catalog.getValue()) {
            var identity = resolved.get(entry.code());
            var member = pageMemberships.get(identity == null ? entry.code() : identity.getId());
            if (member != null) member.add(catalogNames.get(catalog.getKey()));
          }
        }
        for (var match : matches) {
          var member = pageMemberships.get(match.getId());
          for (var alias : match.getAliases()) member.add(alias.substring(0, alias.indexOf(':')));
          if (!member.isEmpty()) memberships.put(match.getId(), List.copyOf(member));
        }
      }
      return new AuthoritySearchResponse(AuthoritySearchResponse.Status.OK,
          matches, candidates.size(), end < candidates.size() && end <= 10000 ? end : -1,
          List.of(), catalogNames, listNames, memberships);
    } catch (UnsupportedOperationException e) {
      return org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse.failure(
          org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse.Status.UNSUPPORTED,
          "This authority does not support search");
    } catch (RuntimeException e) {
      return org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse.failure(
          org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse.Status.FAILED,
          "Authority provider search failed");
    }
  }

  private static boolean contains(String text, String query) {
    return text != null && text.toLowerCase(Locale.ROOT).contains(query);
  }

  private static Authority.Identity resolveSearchCode(Binding binding,
      Map<String, Authority.Identity> resolved, String code) {
    if (!resolved.containsKey(code)) {
      var identity = binding.provider().resolveIdentity(binding.id(), code);
      if (identity == null || identity.getId() == null
          || org.integratedmodelling.klab.api.utils.Utils.Notifications.hasErrors(identity.getNotifications()))
        identity = null;
      resolved.put(code, identity);
    }
    return resolved.get(code);
  }

  public synchronized AuthorityCodelists codelists(String authority) {
    var ret = codelists.get(authority);
    if (ret == null) throw new java.util.NoSuchElementException("Authority is not configured");
    return ret;
  }

  public synchronized Map<String, Long> codelistRevisions() {
    var ret = new LinkedHashMap<String, Long>();
    codelists.forEach((name, lists) -> ret.put(name, lists.revision()));
    return Map.copyOf(ret);
  }

  public synchronized Set<String> persistentCacheFingerprints() {
    return bindings.values().stream()
        .filter(b -> b.provider() instanceof CachedAuthority cached && cached.persistsResponses())
        .map(b -> b.id().substring(b.id().lastIndexOf(':') + 1))
        .collect(Collectors.toUnmodifiableSet());
  }

  public synchronized String[] alias(String namespace, String code) {
    for (var entry : codelists.entrySet()) {
      if (entry.getValue().namespaces().contains(namespace)) {
        String canonical = entry.getValue().resolve(namespace, code);
        if (canonical == null) throw new KlabValidationException("Unknown or unapproved codelist alias " + namespace + ":" + code);
        return new String[] {entry.getKey(), canonical};
      }
    }
    return null;
  }

  public synchronized Binding get(String name) { return bindings.get(name); }

  public synchronized AuthorityMatchRequest.Result match(AuthorityMatchRequest request) {
    var binding = find(request.authority());
    if (binding == null) throw new java.util.NoSuchElementException("Authority is not configured");
    if (!request.providerUrn().equals(binding.provider().getUrn()))
      throw new IllegalArgumentException("The selected authority is backed by a different provider");
    // The production cache ID includes the binding and provider fingerprint. A direct provider
    // can reuse its handle for other configurations, so include its declaration in that case.
    String bindingKey = binding.provider() instanceof CachedAuthority ? binding.id()
        : CachedAuthority.canonical(List.of(binding.id(), binding.request()));
    String revision = CachedAuthority.digest(bindingKey);
    if (request.revision() != null && !revision.equals(request.revision()))
      throw new IllegalStateException("The authority binding changed during the query");
    var unique = new HashMap<Input, Match>();
    var matches = new ArrayList<Match>(request.inputs().size());
    for (var input : request.inputs())
      matches.add(unique.computeIfAbsent(input, key -> matchInput(binding, key)));
    return new AuthorityMatchRequest.Result(binding.request().name(), revision, matches);
  }

  private static Match matchInput(Binding binding, Input input) {
    var identity = input.code() == null ? binding.provider().reconcile(binding.id(), input.fields())
        : binding.provider().resolveIdentity(binding.id(), input.code());
    if (identity == null) throw new IllegalStateException("Authority returned no response");
    var notifications = identity.getNotifications();
    var errors = notifications == null ? List.<Notification>of()
        : notifications.stream().filter(n -> n.getLevel().severity >= Notification.Level.Error.severity).toList();
    if (!errors.isEmpty()) {
      if (input.code() == null && errors.stream().allMatch(n -> n.getOutcome() == Notification.Outcome.Ignored))
        return new Match(null, null, null);
      throw new IllegalStateException("Authority lookup or reconciliation failed for " + binding.request().name());
    }
    if (identity.getId() == null || identity.getId().isBlank() || identity.getConceptName() == null)
      throw new IllegalStateException("Authority returned an incomplete identity");
    var docs = identity.getDocumentation();
    var page = docs == null ? null : docs.get("text/html");
    String reference = page != null && Set.of("http", "https").contains(page.getProtocol()) && page.getUserInfo() == null
        ? page.toExternalForm() : null;
    return new Match(identity.getId(), identity.getLabel(), reference);
  }

  /** Exact dotted bindings take precedence over advertised search-only rank aliases. */
  public synchronized Binding find(String name) {
    if (name == null) return null;
    var exact = bindings.get(name);
    if (exact != null) return exact;
    int separator = name.lastIndexOf('.');
    if (separator <= 0) return null;
    var base = bindings.get(name.substring(0, separator));
    if (base == null) return null;
    var capabilities = base.provider().getCapabilities();
    String suffix = name.substring(separator + 1);
    if (capabilities != null && capabilities.areSubAuthoritiesSearchFilters()
        && capabilities.getSubAuthorities() != null
        && capabilities.getSubAuthorities().stream().anyMatch(pair -> suffix.equals(pair.getFirst()))) {
      return base;
    }
    return null;
  }

  /** Resolve provider data without creating semantic concepts or exposing configuration IDs. */
  public synchronized Map<String, java.net.URL> documentation(String name, String id) {
    if (name == null || name.isBlank() || id == null || id.isBlank())
      throw new IllegalArgumentException("Authority name and identity ID are required");
    var alias = alias(name, id);
    if (alias != null) { name = alias[0]; id = alias[1]; }
    var binding = find(name);
    if (binding == null) throw new java.util.NoSuchElementException("Authority is not configured");
    var identity = binding.provider().resolveIdentity(binding.id(), id);
    if (identity == null || (identity.getNotifications() != null && identity.getNotifications().stream()
        .anyMatch(n -> n.getLevel() == org.integratedmodelling.klab.api.services.runtime.Notification.Level.Error))) {
      throw new java.util.NoSuchElementException("Authority identity is unavailable");
    }
    return identity.getDocumentation() == null ? Map.of() : Map.copyOf(identity.getDocumentation());
  }

  public synchronized java.util.List<Binding> snapshot() { return java.util.List.copyOf(bindings.values()); }

  /** Internal ontology names isolate worldview-local namespaces and avoid punctuation collisions. */
  public static String ontologyId(Binding binding) {
    return "auth_" + java.util.UUID.nameUUIDFromBytes(
        (binding.request().worldview() + "\u0000" + binding.request().name())
            .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString().replace("-", "");
  }

  public synchronized void releaseNamespace(String namespace) {
    var iterator = bindings.values().iterator();
    while (iterator.hasNext()) {
      var binding = iterator.next();
      if (binding.request().rootIdentity().startsWith(namespace + ":")) {
        codelists.remove(binding.request().name());
        iterator.remove();
        binding.provider().releaseConfiguration(binding.id());
      }
    }
  }

  public synchronized void clear() {
    var previous = new java.util.ArrayList<>(bindings.values());
    bindings.clear();
    codelists.clear();
    RuntimeException failure = null;
    for (var binding : previous) {
      try { binding.provider().releaseConfiguration(binding.id()); }
      catch (RuntimeException e) {
        if (failure == null) failure = e; else failure.addSuppressed(e);
      }
    }
    if (failure != null) throw failure;
  }
}
