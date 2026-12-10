package org.integratedmodelling.klab.services.reasoner.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.*;
import org.integratedmodelling.klab.api.knowledge.Codelist;
import org.integratedmodelling.klab.api.services.Authority;
import org.integratedmodelling.klab.api.services.runtime.Notification;

/** Reasoner-owned persistence around any provider. Provider configuration handles stay transient. */
public final class CachedAuthority implements Authority {
  private static final ObjectMapper JSON = new ObjectMapper()
      .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
  private final Authority source;
  private final Path root;
  private final Clock clock;
  private final String revision;
  private ConfigurationRequest request;
  private String stableId, providerId;
  private AuthorityCache cache;
  private CachePolicy policy;
  private boolean durableIdentities;
  private boolean bridgeLocalResponses;

  public CachedAuthority(Authority source, Path root) { this(source, root, Clock.systemUTC()); }
  CachedAuthority(Authority source, Path root, boolean durableIdentities) {
    this(source, root, Clock.systemUTC(), durableIdentities);
  }
  CachedAuthority(Authority source, Path root, boolean durableIdentities, boolean ownedCapture) {
    this(source, root, durableIdentities);
    // The configuration fingerprint predates the provider's frozen vocabulary. Another capture
    // can use the same parameters and archive but assign different identifiers.
    bridgeLocalResponses = ownedCapture && CapturedAuthorityCatalog.replayableConfiguration(source);
  }
  boolean persistsResponses() { return !bridgeLocalResponses; }
  CachedAuthority(Authority source, Path root, Clock clock, boolean durableIdentities) {
    this(source, root, clock);
    this.durableIdentities = durableIdentities;
  }
  CachedAuthority(Authority source, Path root, Clock clock) {
    this(source, root, clock, implementationRevision(source));
  }
  /** Owned in-memory archives already have a verified implementation digest. */
  CachedAuthority(Authority source, Path root, Clock clock, String revision) {
    this.source = Objects.requireNonNull(source);
    this.root = Objects.requireNonNull(root);
    this.clock = clock;
    this.revision = Objects.requireNonNull(revision);
  }
  public boolean wraps(Authority provider) { return source == provider; }
  @Override public String getUrn() { return source.getUrn(); }
  @Override public Capabilities getCapabilities() { return source.getCapabilities(); }
  @Override public CachePolicy getCachePolicy() { return source.getCachePolicy(); }
  @Override public Set<String> getSemanticBoundaries() { return source.getSemanticBoundaries(); }
  @Override public Map<String, Codelist> getCodelists() { return source.getCodelists(); }
  @Override public synchronized Map<String, Codelist> getCodelists(String id) { check(id); return source.getCodelists(providerId); }
  @Override public synchronized Map<String, CodelistDefinition> getCodelistDefinitions(String id) {
    check(id); return source.getCodelistDefinitions(providerId);
  }
  @Override public synchronized EntryEditor codelistEntryEditor(String id, String list, String code) {
    check(id); return source.codelistEntryEditor(providerId, list, code);
  }
  @Override public String preview(String id, String page, String json, org.integratedmodelling.klab.api.services.Reasoner reasoner, PreviewData published) {
    String configured;
    synchronized (this) { check(id); configured = providerId; }
    return source.preview(configured, page, json, reasoner, published);
  }
  @Override public synchronized String validateCodelistEntry(String id, String list, String code, String json) {
    check(id); return source.validateCodelistEntry(providerId, list, code, json);
  }

  /** Export the exact live configured bridge without changing response-cache lifetimes. */
  synchronized org.integratedmodelling.klab.api.services.ConfiguredAuthoritySnapshot configuredSnapshot(String id) {
    check(id);
    return source instanceof org.integratedmodelling.klab.api.services.SnapshottingAuthority snapshotting
        ? snapshotting.captureConfiguration(providerId) : null;
  }

  @Override public synchronized String configure(ConfigurationRequest request) {
    return configure(request, null);
  }

  synchronized String configure(ConfigurationRequest request,
      org.integratedmodelling.klab.api.services.ConfiguredAuthoritySnapshot snapshot) {
    if (this.request != null) {
      if (this.request.equals(request)) return stableId;
      throw new IllegalArgumentException("A cached authority wrapper owns one bridge");
    }
    policy = Objects.requireNonNull(source.getCachePolicy(), "Authority cache policy is required");
    String fingerprint = digest(canonical(List.of("authority-cache-v2", request.worldview(), request.name(),
        request.rootIdentity(), request.parameters(), getUrn(), revision, policy)));
    var providerRequest = AuthorityBindings.providerRequest(request);
    String configured;
    if (snapshot == null) {
      configured = org.integratedmodelling.klab.api.services.WorldviewBoundAuthority.prepare(source, providerRequest);
    } else if (source instanceof org.integratedmodelling.klab.api.services.SnapshottingAuthority restoring
        && getUrn().equals(snapshot.providerUrn()) && providerRequest.equals(snapshot.request())) {
      configured = restoring.restoreConfiguration(providerRequest, snapshot);
    } else {
      throw new IllegalArgumentException("Authority snapshot does not match the provider configuration");
    }
    if (configured == null || configured.isBlank()) return configured;
    this.request = request;
    providerId = configured;
    stableId = "authority:" + request.worldview() + ":" + request.name() + ":" + fingerprint;
    cache = new AuthorityCache(bridgeLocalResponses ? null : root.resolve(segment("wv", request.worldview()))
        .resolve(segment("configuration", request.name())).resolve(fingerprint), clock);
    return stableId;
  }

  synchronized void validateWorldview(String id, org.integratedmodelling.klab.api.services.Reasoner reasoner) {
    check(id);
    org.integratedmodelling.klab.api.services.WorldviewBoundAuthority.validate(source, providerId, reasoner);
  }

  @Override public synchronized void releaseConfiguration(String id) {
    check(id);
    String transientId = providerId;
    providerId = null;
    try { source.releaseConfiguration(transientId); }
    finally {
      // Persisted data deliberately outlives the live bridge. configure() can rehydrate it later.
      request = null;
      stableId = null;
    }
  }

  @Override public synchronized Subsumption subsumption(String id, String target, String candidate) {
    check(id);
    return source.subsumption(providerId, target, candidate);
  }

  @Override public synchronized SemanticDistance semanticDistance(String id, String target, String candidate) {
    check(id);
    return source.semanticDistance(providerId, target, candidate);
  }

  @Override public synchronized Identity resolveIdentity(String id, String identity) {
    check(id);
    return resolve(source, "", identity, ResolutionMode.CONFIGURED);
  }

  @Override public synchronized Identity resolveIdentity(String id, String identity, ResolutionMode mode) {
    check(id);
    return resolve(source, "", identity, mode);
  }

  @Override public synchronized List<Identity> search(String query, String subAuthority, String id) {
    check(id);
    return search(source, "", query, subAuthority);
  }

  @Override public synchronized Identity reconcile(String id, Map<String, String> fields) {
    check(id);
    return reconcile(source, "", fields);
  }

  @Override public Authority subAuthority(String catalog) {
    var delegate = source.subAuthority(catalog);
    return delegate == null ? null : new View(delegate, catalog);
  }

  private Identity resolve(Authority provider, String view, String identity, ResolutionMode mode) {
    String operation = mode == ResolutionMode.FULL_HIERARCHY ? "identity-full" : "identity";
    String key = canonical(Arrays.asList(operation, view, identity));
    long lifetime = durableIdentities ? Long.MAX_VALUE : policy.identitySeconds();
    var cached = readIdentity(key, lifetime);
    if (cached != null) return cached;
    var result = mode == ResolutionMode.CONFIGURED ? provider.resolveIdentity(providerId, identity)
        : provider.resolveIdentity(providerId, identity, mode);
    if (mode == ResolutionMode.FULL_HIERARCHY && result != null && result.getHierarchyStatus() == HierarchyStatus.DEFERRED)
      throw new IllegalStateException("Authority returned deferred ancestry for a full lookup");
    if (clean(result)) {
      cache.put(key, JSON.valueToTree(StoredIdentity.of(result)), lifetime);
      // A canonical synonym ID must not force a second lookup after a restart.
      if (!Objects.equals(identity, result.getId())) cache.put(canonical(Arrays.asList(operation, view, result.getId())),
          JSON.valueToTree(StoredIdentity.of(result)), lifetime);
      // Complete ancestry answers are valid in both resolution modes. Persist both aliases so
      // a later hierarchy traversal does not repeat a configured lookup (or vice versa).
      if (durableIdentities && result.getHierarchyStatus() == HierarchyStatus.COMPLETE)
        for (var code : Set.copyOf(Arrays.asList(identity, result.getId())))
          for (var op : List.of("identity", "identity-full"))
            cache.put(canonical(Arrays.asList(op, view, code)), JSON.valueToTree(StoredIdentity.of(result)), lifetime);
    }
    return result;
  }

  private List<Identity> search(Authority provider, String view, String query, String subAuthority) {
    String key = canonical(Arrays.asList("search", view, query, subAuthority));
    if (policy.searchSeconds() > 0) {
      var hit = cache.get(key);
      if (hit != null && hit.isArray()) {
        try {
          var result = new ArrayList<Identity>();
          for (var node : hit) result.add(readStoredIdentity(node));
          if (result.stream().allMatch(i -> clean(i) && documentationAvailable(i))) return List.copyOf(result);
        } catch (Exception ignored) { /* Corruption is a cache miss. */ }
      }
    }
    var result = provider.search(query, subAuthority, providerId);
    if (result != null && result.stream().allMatch(CachedAuthority::clean)) {
      cache.put(key, JSON.valueToTree(result.stream().map(StoredIdentity::of).toList()), policy.searchSeconds());
    }
    // Search candidates do not seed the identity cache: full lookup may validate more constraints.
    return result;
  }

  private Identity reconcile(Authority provider, String view, Map<String, String> fields) {
    String key = canonical(Arrays.asList("reconcile", view, fields));
    var cached = readIdentity(key, policy.reconciliationSeconds());
    if (cached != null) return cached;
    var result = provider.reconcile(providerId, fields);
    if (clean(result)) cache.put(key, JSON.valueToTree(StoredIdentity.of(result)), policy.reconciliationSeconds());
    return result;
  }

  private Identity readIdentity(String key, long seconds) {
    if (seconds == 0) return null;
    var hit = cache.get(key);
    if (hit != null) try {
      var result = readStoredIdentity(hit);
      if (clean(result) && documentationAvailable(result)) return result;
    } catch (Exception ignored) { /* Corruption is a cache miss. */ }
    return null;
  }

  private static StoredIdentity readStoredIdentity(JsonNode source) throws Exception {
    var documentation = source.path("documentation");
    if (documentation instanceof ObjectNode documents && documents.hasNonNull("image/gif")) {
      var uri = URI.create(documents.get("image/gif").asText());
      if (CapturedDocumentation.isPubChemGif(uri) && !Files.isRegularFile(Path.of(uri))) {
        // Preserve the reference in the cache so a later capture can collect regenerated bytes.
        source = source.deepCopy();
        ((ObjectNode) source.get("documentation")).remove("image/gif");
      }
    }
    return JSON.treeToValue(source, StoredIdentity.class);
  }

  private void check(String id) {
    if (providerId == null || !Objects.equals(id, stableId)) throw new IllegalArgumentException("Unknown or released authority bridge");
  }
  /** Temporary provider files do not survive every restart, even when the identity cache does.
   * Let the live provider recreate them instead of returning a dangling cached URL. */
  private static boolean documentationAvailable(Identity identity) {
    if (identity.getDocumentation() == null) return true;
    try {
      for (var url : identity.getDocumentation().values())
        if ("file".equals(url.getProtocol()) && !Files.isRegularFile(Path.of(url.toURI()))) return false;
      return true;
    } catch (Exception unavailable) { return false; }
  }
  private static boolean clean(Identity identity) {
    return identity != null && identity.getId() != null && !identity.getId().isBlank()
        && AuthorityIdentityResolver.validConceptName(identity.getConceptName())
        && (identity.getNotifications() == null || identity.getNotifications().stream()
            .noneMatch(notification -> notification.getLevel() == Notification.Level.Error));
  }
  private static String canonical(Object value) {
    try { return JSON.writeValueAsString(value); }
    catch (Exception e) { throw new IllegalArgumentException("Authority cache parameters must be JSON serializable", e); }
  }
  static String digest(String value) {
    try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
    catch (Exception e) { throw new IllegalStateException(e); }
  }
  private static String segment(String prefix, String value) {
    String readable = value.replaceAll("[^A-Za-z0-9_.-]", "_");
    if (readable.length() > 48) readable = readable.substring(0, 48);
    return prefix + "_" + readable + "_" + digest(value).substring(0, 16);
  }
  private static String implementationRevision(Authority authority) {
    var captured = CapturedAuthorityCatalog.implementationRevision(authority);
    if (captured != null) return captured;
    var type = authority.getClass();
    var annotation = type.getAnnotation(org.integratedmodelling.klab.api.services.reasoner.Authority.class);
    String version = annotation == null ? "unannotated" : annotation.version();
    try {
      var hash = MessageDigest.getInstance("SHA-256");
      var location = type.getProtectionDomain().getCodeSource();
      Path artifact = location != null && "file".equals(location.getLocation().getProtocol())
          ? Path.of(location.getLocation().toURI()) : null;
      try (InputStream input = artifact != null && Files.isRegularFile(artifact)
          ? Files.newInputStream(artifact) : type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class")) {
        if (input == null) throw new IllegalStateException("Cannot fingerprint authority implementation");
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) >= 0) hash.update(buffer, 0, read);
      }
      return type.getName() + ":" + version + ":" + HexFormat.of().formatHex(hash.digest());
    } catch (Exception e) { throw new IllegalStateException("Cannot fingerprint authority implementation", e); }
  }

  /** Cache DTO independent of plug-in classes and classloaders. Diagnostics are never persisted. */
  public record StoredIdentity(String id, String conceptName, String authorityName, String baseIdentity,
      List<String> parentIds, List<String> parentRelationship, String description, String label,
      float score, String locator, Map<String, java.net.URL> documentation,
      Set<String> semanticBoundaries, HierarchyStatus hierarchyStatus) implements Identity {
    public StoredIdentity(String id, String conceptName, String authorityName, String baseIdentity,
        List<String> parentIds, List<String> parentRelationship, String description, String label,
        float score, String locator, Map<String, java.net.URL> documentation) {
      this(id, conceptName, authorityName, baseIdentity, parentIds, parentRelationship, description,
          label, score, locator, documentation, Set.of(), HierarchyStatus.COMPLETE);
    }
    public StoredIdentity {
      parentIds = parentIds == null ? List.of() : List.copyOf(parentIds);
      parentRelationship = parentRelationship == null ? List.of() : List.copyOf(parentRelationship);
      documentation = documentation == null ? Map.of() : Map.copyOf(documentation);
      semanticBoundaries = semanticBoundaries == null ? Set.of() : Set.copyOf(semanticBoundaries);
      hierarchyStatus = hierarchyStatus == null ? HierarchyStatus.COMPLETE : hierarchyStatus;
    }
    static StoredIdentity of(Identity i) { return new StoredIdentity(i.getId(), i.getConceptName(),
        i.getAuthorityName(), i.getBaseIdentity(), i.getParentIds(), i.getParentRelationship(),
        i.getDescription(), i.getLabel(), i.getScore(), i.getLocator(), i.getDocumentation(),
        i.getSemanticBoundaries(), i.getHierarchyStatus()); }
    @Override public Set<String> getSemanticBoundaries() { return semanticBoundaries; }
    @Override public HierarchyStatus getHierarchyStatus() { return hierarchyStatus; }
    @Override public String getId() { return id; }
    @Override public String getConceptName() { return conceptName; }
    @Override public String getAuthorityName() { return authorityName; }
    @Override public String getBaseIdentity() { return baseIdentity; }
    @Override public List<String> getParentIds() { return parentIds; }
    @Override public List<String> getParentRelationship() { return parentRelationship; }
    @Override public String getDescription() { return description; }
    @Override public Map<String, java.net.URL> getDocumentation() { return documentation; }
    @Override public String getLabel() { return label; }
    @Override public float getScore() { return score; }
    @Override public String getLocator() { return locator; }
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Override public List<Notification> getNotifications() { return List.of(); }
  }

  private final class View implements Authority {
    private final Authority delegate;
    private final String path;
    View(Authority delegate, String path) { this.delegate = delegate; this.path = path; }
    @Override public String getUrn() { return delegate.getUrn(); }
    @Override public Capabilities getCapabilities() { return delegate.getCapabilities(); }
    @Override public CachePolicy getCachePolicy() { return delegate.getCachePolicy(); }
    @Override public Set<String> getSemanticBoundaries() { return delegate.getSemanticBoundaries(); }
    @Override public Map<String, Codelist> getCodelists() { return delegate.getCodelists(); }
    @Override public Map<String, Codelist> getCodelists(String id) { check(id); return delegate.getCodelists(providerId); }
    @Override public Map<String, CodelistDefinition> getCodelistDefinitions(String id) {
      check(id); return delegate.getCodelistDefinitions(providerId);
    }
    @Override public String configure(ConfigurationRequest request) { return CachedAuthority.this.configure(request); }
    @Override public void releaseConfiguration(String id) { CachedAuthority.this.releaseConfiguration(id); }
    @Override public Subsumption subsumption(String id, String target, String candidate) {
      synchronized (CachedAuthority.this) { check(id); return delegate.subsumption(providerId,target,candidate); }
    }
    @Override public SemanticDistance semanticDistance(String id, String target, String candidate) {
      synchronized (CachedAuthority.this) { check(id); return delegate.semanticDistance(providerId,target,candidate); }
    }
    @Override public Identity resolveIdentity(String id, String identity) {
      synchronized (CachedAuthority.this) { check(id); return resolve(delegate, path, identity, ResolutionMode.CONFIGURED); }
    }
    @Override public Identity resolveIdentity(String id, String identity, ResolutionMode mode) {
      synchronized (CachedAuthority.this) { check(id); return resolve(delegate, path, identity, mode); }
    }
    @Override public List<Identity> search(String query, String subAuthority, String id) {
      synchronized (CachedAuthority.this) { check(id); return CachedAuthority.this.search(delegate, path, query, subAuthority); }
    }
    @Override public Identity reconcile(String id, Map<String, String> fields) {
      synchronized (CachedAuthority.this) { check(id); return CachedAuthority.this.reconcile(delegate, path, fields); }
    }
    @Override public Authority subAuthority(String catalog) {
      var child = delegate.subAuthority(catalog);
      return child == null ? null : new View(child, path + "/" + catalog);
    }
  }
}
