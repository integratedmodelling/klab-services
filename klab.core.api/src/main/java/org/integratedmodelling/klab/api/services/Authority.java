package org.integratedmodelling.klab.api.services;

import java.net.URL;
import java.util.List;
import java.util.Map;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.knowledge.Codelist;
import org.integratedmodelling.klab.api.services.runtime.Notification;

public interface Authority {

  /** Directional resolution result: can candidate supply target? UNKNOWN is not disjointness.
   * UNSUPPORTED alone permits fallback to ordinary asserted hierarchy matching. */
  record SemanticDistance(DistanceStatus status, int distance, List<String> explanations) {
    public SemanticDistance {
      java.util.Objects.requireNonNull(status);
      explanations = List.copyOf(explanations);
      if (status == DistanceStatus.COMPATIBLE ? distance < 0 || distance > 100 : distance != -1)
        throw new IllegalArgumentException("Compatible distance must be 0..100; other statuses use -1");
    }
    public static SemanticDistance unsupported() {
      return new SemanticDistance(DistanceStatus.UNSUPPORTED, -1, List.of());
    }
    public static SemanticDistance unknown(String reason) {
      return new SemanticDistance(DistanceStatus.UNKNOWN, -1, List.of(reason));
    }
  }
  enum DistanceStatus { COMPATIBLE, INCOMPATIBLE, UNKNOWN, UNSUPPORTED }

  /** Compare canonical IDs within this exact live bridge. Zero is equivalence; positive values
   * rank admitted candidate specializations. Do not return compatibility for mere overlap.
   * Providers own their comparison policy in ConfigurationRequest parameters. Results are not cached
   * by the host: mutable policy/evidence must not reuse identity/search cache lifetimes.
   * Default preserves existing providers' asserted-hierarchy behavior. */
  default SemanticDistance semanticDistance(String configurationId, String targetId, String candidateId) {
    return SemanticDistance.unsupported();
  }

  /** Read-only calculation for a provider dashboard page on this binding. Both documents are JSON.
   * Overrides are request-local. Never publish configuration, identities or codelist edits here.
   * The Reasoner argument supplies semantic access to the same admitted worldview. */
  default String preview(String configurationId, String page, String json, Reasoner reasoner, PreviewData published) {
    throw new UnsupportedOperationException("No preview for this authority page");
  }

  /** Current public entry definitions from the binding's repository, or null for a service-local binding. */
  record PreviewData(String revision, Map<String,Map<String,String>> entryDefinitions, Map<String,String> catalogNames) {
    public PreviewData(String revision, Map<String,Map<String,String>> entryDefinitions) {
      this(revision, entryDefinitions, Map.of());
    }
    public PreviewData {
      catalogNames = catalogNames == null ? Map.of() : Map.copyOf(catalogNames);
    }
    /** Provider identifiers remain the keys for entry definitions and source provenance. */
    public String catalogName(String providerId) { return catalogNames.getOrDefault(providerId, providerId); }
  }

  /** A provider validation message suitable for display to the requesting user. */
  class PreviewInputException extends IllegalArgumentException {
    public PreviewInputException(String message) { super(message); }
  }

  /** Strict directional proof, separate from policy-admitted semantic distance.
   * UNKNOWN is absence of proof, INCOMPATIBLE is a provider-proven exclusion.
   * Only UNSUPPORTED permits the host's existing asserted-hierarchy fallback. */
  enum Subsumption { SUBSUMES, INCOMPATIBLE, UNKNOWN, UNSUPPORTED }

  /** Does target strictly include or equal candidate within this admitted live bridge?
   * Approximate/fuzzy acceptance is never sufficient. Default leaves existing providers unchanged. */
  default Subsumption subsumption(String configurationId, String targetId, String candidateId) {
    return Subsumption.UNSUPPORTED;
  }

  enum HierarchyStatus { COMPLETE, DEFERRED }
  enum ResolutionMode { CONFIGURED, FULL_HIERARCHY }

  /** Immutable provider helper. Deferral suppresses ancestry, never reconciliation or diagnostics. */
  final class ClassifiedIdentity implements Identity {
    private final Identity delegate;
    private final java.util.Set<String> semanticBoundaries;
    private final HierarchyStatus hierarchyStatus;
    public ClassifiedIdentity(Identity delegate, java.util.Set<String> semanticBoundaries,
        HierarchyStatus hierarchyStatus) {
      this.delegate = java.util.Objects.requireNonNull(delegate);
      this.semanticBoundaries = java.util.Set.copyOf(semanticBoundaries);
      this.hierarchyStatus = java.util.Objects.requireNonNull(hierarchyStatus);
    }
    @Override public String getId() { return delegate.getId(); }
    @Override public String getConceptName() { return delegate.getConceptName(); }
    @Override public String getAuthorityName() { return delegate.getAuthorityName(); }
    @Override public String getBaseIdentity() { return hierarchyStatus == HierarchyStatus.DEFERRED ? null : delegate.getBaseIdentity(); }
    @Override public List<String> getParentIds() { return hierarchyStatus == HierarchyStatus.DEFERRED ? List.of() : delegate.getParentIds(); }
    @Override public List<String> getParentRelationship() { return hierarchyStatus == HierarchyStatus.DEFERRED ? List.of() : delegate.getParentRelationship(); }
    @Override public Map<String, URL> getDocumentation() { return delegate.getDocumentation(); }
    @Override public String getDescription() { return delegate.getDescription(); }
    @Override public String getLabel() { return delegate.getLabel(); }
    @Override public float getScore() { return delegate.getScore(); }
    @Override public String getLocator() { return delegate.getLocator(); }
    @Override public List<Notification> getNotifications() { return delegate.getNotifications(); }
    @Override public java.util.Set<String> getSemanticBoundaries() { return semanticBoundaries; }
    @Override public HierarchyStatus getHierarchyStatus() { return hierarchyStatus; }
  }

  /** Stable metadata key on materialized concepts; DEFERRED is not an empty hierarchy. */
  String HIERARCHY_STATUS = "authorityHierarchyStatus";

  /** Context for one independent worldview bridge. Parameters include the provider urn. */
  record ConfigurationRequest(
      String worldview, String name, String rootIdentity, Map<String, Object> parameters) {
    public ConfigurationRequest {
      if (worldview == null || worldview.isBlank())
        throw new IllegalArgumentException("A worldview is required");
      if (name == null || !name.matches("[A-Z][A-Z0-9_]*(\\.[A-Z][A-Z0-9_]*)*"))
        throw new IllegalArgumentException("An uppercase local authority name is required");
      if (rootIdentity == null || rootIdentity.isBlank())
        throw new IllegalArgumentException("A root identity concept URN is required");
      if (parameters == null || !(parameters.get("urn") instanceof String urn) || urn.isBlank())
        throw new IllegalArgumentException("A nonblank string urn parameter is required");
      var copy = new java.util.LinkedHashMap<>(parameters);
      if (copy.containsKey("repository")) {
        if (!(copy.get("repository") instanceof String url))
          throw new IllegalArgumentException("Authority repository must be a public HTTPS Git URL");
        var uri = java.net.URI.create(url);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
            || uri.getQuery() != null || uri.getFragment() != null || uri.getPath().length() < 2
            || !uri.normalize().equals(uri) || uri.getRawPath().contains("%"))
          throw new IllegalArgumentException("Authority repository must be a public HTTPS Git URL");
      }
      if (copy.containsKey("credentialSet") && (!copy.containsKey("repository")
          || !(copy.get("credentialSet") instanceof String id) || id.isBlank()))
        throw new IllegalArgumentException("A credentialSet must name a credential for an authority repository");
      if (copy.get("codelists") instanceof Map<?, ?> lists) copy.put("codelists", Map.copyOf(lists));
      if (copy.containsKey("semanticBoundaries")) {
        if (!(copy.get("semanticBoundaries") instanceof Map<?, ?> boundaries))
          throw new IllegalArgumentException("semanticBoundaries must map provider boundary IDs to identity URNs");
        var validated = new java.util.TreeMap<String, String>();
        for (var entry : boundaries.entrySet()) {
          if (!(entry.getKey() instanceof String id) || id.isBlank()
              || !(entry.getValue() instanceof String target)
              || !target.matches("[a-z][a-z0-9_.]*:[A-Z][A-Za-z0-9_]*"))
            throw new IllegalArgumentException("Invalid semantic boundary binding");
          validated.put(id, target);
        }
        copy.put("semanticBoundaries", Map.copyOf(validated));
      }
      parameters = java.util.Collections.unmodifiableMap(copy);
    }

    @SuppressWarnings("unchecked")
    public Map<String, String> semanticBoundaries() {
      return (Map<String, String>) parameters.getOrDefault("semanticBoundaries", Map.of());
    }

    /** Providers opt in explicitly, including authoritative codelist boundary IDs if supported. */
    public void requireSupportedBoundaries(java.util.Set<String> supported) {
      if (!supported.containsAll(semanticBoundaries().keySet()))
        throw new IllegalArgumentException("Unsupported semantic boundary in " + semanticBoundaries().keySet());
    }
  }

  /**
   * Create an independent bridge and return its opaque provider-held configuration ID. The provider
   * must retain configuration state separately for each bridge, and throw a validation exception on
   * failure. The root identity is supplied by the worldview, not by the provider.
   * The Reasoner retains the reserved {@code codelists} namespace mappings and removes them before
   * calling a provider; all provider parameters, including {@code urn}, are passed unchanged.
   */
  String configure(ConfigurationRequest request);

  /** Release provider-held state when a bridge is removed or its worldview is reloaded. */
  default void releaseConfiguration(String configurationId) {}

  /** Provider-defined categories whose membership can be established without reconstructing ancestry.
   * These may be sub-authorities or authoritative codelists; search filters and community aliases
   * alone do not establish membership. The empty default preserves legacy behavior. */
  default java.util.Set<String> getSemanticBoundaries() { return java.util.Set.of(); }

  /**
   * Lifetimes in seconds for successful Reasoner-side cached results. Zero disables caching for an
   * operation; Long.MAX_VALUE means immutable data without expiry. Providers with mutable
   * vocabularies should choose conservative lifetimes. Diagnostics and failures are never cached.
   * Revision must change whenever the provider changes the meaning/format of its cached results.
   */
  record CachePolicy(
      String revision, long identitySeconds, long searchSeconds, long reconciliationSeconds) {
    public CachePolicy {
      if (revision == null
          || revision.isBlank()
          || identitySeconds < 0
          || searchSeconds < 0
          || reconciliationSeconds < 0)
        throw new IllegalArgumentException("Invalid authority cache policy");
    }
  }

  /** Default retention: one day for identities, five minutes for query results. */
  default CachePolicy getCachePolicy() {
    return new CachePolicy("1", 86400, 300, 300);
  }

  interface Identity {

    /** Boundaries established by reconciliation of the canonical identity, never by the search UI. */
    default java.util.Set<String> getSemanticBoundaries() { return java.util.Set.of(); }

    /** COMPLETE means the supplied ancestry is authoritative. DEFERRED requires a mapped boundary
     * and carries no external parent/base edges; explicit full resolution must remain available. */
    default HierarchyStatus getHierarchyStatus() { return HierarchyStatus.COMPLETE; }

    /**
     * The official authority ID, which may be different from what the user provided.
     *
     * @return
     */
    String getId();

    /**
     * Stable and consistent ID suitable for naming the correspondent concept.
     *
     * @return
     */
    String getConceptName();

    /**
     * The name of the authority, which must be capable of resolving any parents as well. The first
     * term will be used to name the ontology.
     *
     * @return
     */
    String getAuthorityName();

    /**
     * Optional ID of the vocabulary's base identity. The Reasoner recursively resolves this and the
     * parent IDs until known concepts are reached. It may be the configured worldview root URN,
     * which is already known. Provider top-level identities inherit from that root; other
     * identities inherit through the supplied hierarchy. The authority owns hierarchy validity.
     *
     * @return
     */
    String getBaseIdentity();

    /**
     * If the concept is expected to have a broader term from the same vocabulary, return its ID
     * here. This will be resolved recursively and used to build the superclass, unless the
     * authority capabilities require a different type.
     */
    List<String> getParentIds();

    /**
     * This may be given to define which property should constrain the parents (in order). If empty
     * and parents are given, they will be superclasses.
     *
     * @return
     */
    List<String> getParentRelationship();

    /**
     * Documentation resources keyed by media type. Providers should supply at least {@code
     * text/markdown}, and may include images, PDF or other media. UIs must tolerate its absence.
     * Each URL must retrieve a resource in the associated media type.
     */
    default Map<String, URL> getDocumentation() {
      return Map.of();
    }

    /**
     * Description in text or markdown.
     *
     * @return
     */
    String getDescription();

    /**
     * Label to use to build the local concept label and display.
     *
     * @return
     */
    String getLabel();

    /**
     * This should be 1 for a resolved identity, or 0-1 for a search candidate. Search scores
     * describe provider-specific relevance, not necessarily a probability of correctness.
     *
     * @return
     */
    float getScore();

    /**
     * The original declaration, including the authority namespace, to set into the declaration
     * metadata for the concept.
     *
     * @return
     */
    String getLocator();

    /**
     * Any notifications from the authority. If any of these has level = error, no concepts must be
     * created.
     *
     * @return
     */
    List<Notification> getNotifications();
  }

  interface Capabilities {
    /** Advertises provider-defined distance for captured/accepted execution environments. */
    default boolean isSemanticDistanceSupported() { return false; }


    /**
     * @return
     */
    String getDescription();

    /**
     * If true, users can use the search API.
     *
     * @return
     */
    boolean isSearchable();

    /**
     * If true, the authority is capable of accepting unambiguous but different identifiers for the
     * same concept, such as water and h2o, which are resolved through a search. If false, the
     * authority can only deal with correct identifiers or formulas. The main consequence is that if
     * this is true, resolution may accept aliases. Search may return multiple candidates regardless
     * of this flag; candidates must be selected explicitly when ambiguous.
     *
     * @return
     */
    boolean isFuzzy();

    /** Whether explicit, provider-defined name reconciliation is available. */
    default boolean isReconciliationSupported() {
      return false;
    }

    /**
     * If true, declared sub-authorities only filter searches: NAME.RANK:id resolves through NAME's
     * bridge, with identical codes, parents and canonical concepts. Otherwise a dotted name must
     * have its own configured binding; the Reasoner must not guess its semantics.
     */
    default boolean areSubAuthoritiesSearchFilters() {
      return false;
    }

    /**
     * If the authority admits sub-authorities (e.g. GBIF/SPECIES), these should be listed along
     * with their description. For now the rest of the capabilities must apply unaltered to each. If
     * the authority also admits use without subauthorities, the first element should contain an
     * empty string for the authority ID.
     */
    List<Pair<String, String>> getSubAuthorities();

    /**
     * Return the media type names for any documentation that this authority is capable of
     * generating given a valid identifier. If not empty, the client will set up the interface for
     * documenting stated or retrieved identities and send requests accordingly.
     *
     * @return
     */
    List<String> getDocumentationFormats();

    /**
     * If not null, the authority won't be loaded unless the certificate commits the engine or node
     * to the returned worldview.
     *
     * @return
     */
    String getWorldview();
  }

  /**
   * Unique URN of this authority. Worldviews bind this to a local name when binding the root
   * concept with a <code>requires authority</code> clause.
   *
   * @return
   */
  String getUrn();

  /**
   * Create the concept corresponding to the identity. It must be an identity semantically, and may
   * or may not have structure to locate it in a hierarchy if appropriate. The client may pass a
   * path to the catalog if the authority has multiple layers.
   *
   * @param identityId
   * @return
   */
  Identity resolveIdentity(String configurationId, String identityId);

  /** Resolve external ancestry on demand without changing canonical identity or configured boundaries.
   * Providers supporting deferral must override this overload; legacy providers need no changes. */
  default Identity resolveIdentity(String configurationId, String identityId, ResolutionMode mode) {
    var identity = resolveIdentity(configurationId, identityId);
    if (mode == ResolutionMode.FULL_HIERARCHY && identity != null
        && identity.getHierarchyStatus() == HierarchyStatus.DEFERRED)
      throw new UnsupportedOperationException("This authority cannot expand deferred ancestry");
    return identity;
  }

  /**
   * Explicitly reconcile a name or external identifier with optional disambiguating fields. Field
   * names and accepted match policies belong to the provider. Return a canonical identity only when
   * the match is unambiguous; report failed/ambiguous matches with error notifications. This
   * operation must not silently replace code lookup or select the first search candidate.
   */
  default Identity reconcile(String configurationId, Map<String, String> fields) {
    throw new UnsupportedOperationException("This authority does not support reconciliation");
  }

  /**
   * Get the authority service's capabilities.
   *
   * @return
   */
  Capabilities getCapabilities();

  /**
   * Non-empty iif the authority provides codelists. Codelists can be bound to worldview-local
   * namespaces and be used as a vocabulary for identities that bridges transparently to the
   * authority.
   *
   * <p>Codes can be proposed by users by inserting proposal annotations in namespace code, to help
   * construct shared, recognizable terminology without compromising on authority-specific
   * semantics.
   *
   * @return
   */
  default Map<String, Codelist> getCodelists() { return Map.of(); }

  /** Provider-local list IDs and seed data for one configured bridge. Never a mutable service store. */
  default Map<String, Codelist> getCodelists(String configurationId) { return getCodelists(); }

  /** Data-only form supplied by a provider. The schema and value are JSON documents. */
  record EntryEditor(String title, String schema, String value) {}

  default EntryEditor codelistEntryEditor(String configurationId, String listId, String code) {
    throw new UnsupportedOperationException("This authority does not provide an entry editor");
  }

  /** Validate and normalize a proposed entry definition before publication. */
  default String validateCodelistEntry(String configurationId, String listId, String code, String json) {
    throw new UnsupportedOperationException("This authority does not support entry definitions");
  }

  /** Provider-owned seed data and proposal policy for a local list. */
  record CodelistDefinition(Codelist codelist, boolean acceptsProposals) {
    public CodelistDefinition {
      java.util.Objects.requireNonNull(codelist, "Codelist seed data is required");
    }
  }

  /**
   * Declare provider lists with an explicit proposal policy. Legacy lists accept proposals for
   * compatibility. A worldview may also bind IDs absent from this map: those become empty community
   * lists accepting proposals. A declaration's policy cannot be overridden by the worldview.
   */
  default Map<String, CodelistDefinition> getCodelistDefinitions(String configurationId) {
    var result = new java.util.LinkedHashMap<String, CodelistDefinition>();
    getCodelists(configurationId).forEach((id, list) ->
        result.put(id, new CodelistDefinition(list, true)));
    return Map.copyOf(result);
  }

  /**
   * If the authority has lower-level subcatalogs, return the singleton that will handle the catalog
   * below us. Asking for a path that's not declared in the capabilities is an internal error and
   * should never happen. The subauthority must be completely initialized and get stored for any
   * successive request.
   *
   * @return
   */
  Authority subAuthority(String catalog);

  /**
   * Can be called only if {@link Capabilities#isSearchable()} returns true. Each candidate's {@link
   * Identity#getId()} must resolve through {@link #resolveIdentity(String, String)} in the same
   * configuration. Remaining fields support the user in choosing an identity. An empty list means
   * no matches, not a transport failure; failures must be reported explicitly.
   *
   * @param query
   * @param subAuthority may be null
   * @param configurationId the active provider-held bridge ID
   * @return
   */
  List<Identity> search(String query, String subAuthority, String configurationId);
}
