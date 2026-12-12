package org.integratedmodelling.klab.api.data;

import java.io.Closeable;
import java.net.URL;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.collections.Triple;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.provenance.Agent;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.scope.ServiceScope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.runtime.objects.ContextInfo;

/**
 * A persistent knowledge graph instrumented for k.LAB operation, hosting all the runtime assets
 * managed within a {@link DigitalTwin}. Must be able to store and connect knowledge such as
 * observations, actuators and provenance nodes, all implementing {@link RuntimeAsset}.
 * Implementations must use this interface only, to implement persistent or non-persistent,
 * distributed or local digital twin operation according to configuration.
 *
 * <p>The way this is intended is that a {@link
 * org.integratedmodelling.klab.api.services.RuntimeService} contains a main knowledge graph,
 * initialized at startup, which is contextualized on the {@link ContextScope} to obtain the
 * knowledge graph for that scope. The API depends on this behavior so that persistent sessions and
 * contexts that have not expired can be retrieved for a given {@link UserScope} by the respective
 * service calls.
 */
public interface KnowledgeGraph {
  /** An otherwise valid native snapshot was superseded; no storage corruption is implied. */
  class ConsequenceInputsChangedException
      extends org.integratedmodelling.klab.api.exceptions.KlabStorageException {
    public ConsequenceInputsChangedException() {
      super("Consequence source, support or structure changed");
    }
  }
  /** Atomically bind the root context; reject any existing incompatible commitment. */
  default void bindWorldview(
      org.integratedmodelling.klab.api.knowledge.WorldviewCommitment commitment) {
    throw new UnsupportedOperationException("Root worldview commitment is not supported");
  }

  /**
   * Each transaction produces a commit that details the changes made in the transaction. These are
   * kept in a temporary cache and can be retrieved for a short time after the transaction has
   * produced a committed observation. The commit is intended for clients that want to keep the
   * knowledge graph updated without transferring too much information, and should be queried
   * immediately after the new observation comes out of {@link ContextScope#submit(Observation)}.
   * The client side of the knowledge graph can do this in interactive applications.
   *
   * <p>The commit is a RuntimeAsset that provides a unique identifier and timestamp. This is meant
   * to enable storing in the knowledge graph (currently we don't do that) and presents a uniform
   * interface for treating as part of a RuntimeAsset graph (for example as the root for
   * visualization). Even if not in the KG, the ID must be guaranteed unique within the KG.
   *
   * <p>The commit ID is available as part of the metadata of the committed observation and it can
   * be used to obtain the commit through the digital twin API.
   */
  interface Commit extends RuntimeAsset {

    long getId();

    /**
     * Server-side timestamp can be used to provide sequencing.
     *
     * @return
     */
    long getTimestamp();

    /**
     * IDs of all the assets that were created in the transaction.
     *
     * @return
     */
    Set<Long> getAddedAssets();

    /**
     * Separately list the IDs of all new assets that are observations. These are also included in
     * the result of #getAddedAssets().
     *
     * @return
     */
    Set<Long> getAddedObservations();

    /**
     * Separately list the IDs of all new assets that are cohorts. These are also included in the
     * result of #getAddedAssets().
     *
     * @return
     */
    Set<Long> getAddedCohorts();

    /**
     * IDs of all the links that were created in the transaction, plus durable catalog links that
     * must be asserted to synchronize a client with assets created by an earlier independent
     * transaction. Each link is a triple with the source asset ID, the target asset ID and the
     * relationship type. The IDs may refer to assets previously seen in the graph and not present
     * in {@link #getAddedAssets()}.
     *
     * @return
     */
    Set<Triple<Long, Long, String>> getAddedLinks();

    /**
     * Deleted assets are those agents that become inoperative.
     *
     * @return
     */
    Set<Long> getDeletedAssets();

    /**
     * Immutable modeled-cessation/deactivation beforeimages; portable data never grants authority.
     */
    default java.util.List<ObservationCessation> getObservationCessations() {
      return java.util.List.of();
    }

    default java.util.List<CohortMembershipChange> getCohortMembershipChanges() {
      return java.util.List.of();
    }

    /**
     * Inoperative agents will lose causal links to their processes
     *
     * @return
     */
    Set<Triple<Long, Long, String>> getDeletedLinks();

    Set<Long> getModifiedAssets();

    /**
     * Modified assets whose only writes were automatic child counters or observer perception
     * bookkeeping. They still require client synchronization, but do not alone trigger CHANGE
     * discovery. Explicit payload updates in the same root must not appear here. Older producers
     * conservatively report no exclusions.
     */
    default Set<Long> getBookkeepingOnlyAssets() {
      return Set.of();
    }

    String getOwner();

    /** Non-null for background commits caused by a consequence decision; never implies UI focus. */
    default org.integratedmodelling.klab.api.digitaltwin.Consequence.Cause getConsequenceCause() {
      return null;
    }
  }

  /**
   * A runtime asset representing a relationship. Used when submitting queries whose return value is
   * the link, to inspect the relationships.
   */
  interface Link extends RuntimeAsset {

    GraphModel.Relationship type();

    Parameters<String> properties();

    RuntimeAsset source();

    RuntimeAsset target();

    int sequence();

    Geometry geometry();
  }

  interface LinkInfo {
    GraphModel.Relationship getType();

    Parameters<String> getProperties();

    long getSourceId();

    long getTargetId();
  }

  /**
   * A mutable, typed runtime-graph query. With no anchor, searches the owning context for all
   * assets of the requested type. Results are distinct assets, not paths. Use {@link
   * GraphModel.Fields} constants for properties and {@link GraphModel.Relationship} for edges.
   * Values are bound parameters and retain their JSON scalar types.
   *
   * <p>Example: {@code graph.query(Observation.class, scope).source(parent)
   * .along(GraphModel.Relationship.HAS_CHILD).hops(1, 4) .where(GraphModel.Fields.SIZE,
   * Operator.GE, 10L) .order(Order.descending(GraphModel.Fields.SIZE)).limit(20).run(scope)}.
   *
   * <p>AND, OR and NOT operate within the same context and result type. Apply ordering and
   * pagination to the combined query, not its children. No matches returns an empty list; invalid,
   * unsupported, unavailable or failed queries throw {@link QueryException}. Neo4j bounds traversal
   * at 64 hops and query trees at 128 nodes; pagination is deterministic only while the graph is
   * unchanged. Geometry descriptors, projections and aggregates are not runtime-asset query
   * results.
   *
   * @param <T>
   */
  interface Query<T extends RuntimeAsset> {

    enum SortDirection {
      ASC,
      DESC
    }

    record Order(String field, SortDirection direction) {
      public static Order ascending(String field) {
        return new Order(field, SortDirection.ASC);
      }

      public static Order descending(String field) {
        return new Order(field, SortDirection.DESC);
      }
    }

    /** Typed, JSON-serializable property predicate. Values are parameters, never query source. */
    record Criterion(String field, Operator operator, Object argument) {}

    /**
     * EQUALS accepts null to match property absence. LT/LE/GT/GE compare typed properties; combine
     * comparisons for ranges. LIKE is case-sensitive with SQL-style % and _ wildcards. BEFORE/AFTER
     * compare epoch milliseconds or ISO-8601 instant strings strictly. INTERSECT/COVERS/NEAREST
     * currently throw UNSUPPORTED_QUERY pending a geometry/CRS contract.
     */
    enum Operator {
      EQUALS,
      LT,
      GT,
      LE,
      GE,
      LIKE,
      INTERSECT,
      COVERS,
      NEAREST,
      BEFORE,
      AFTER
    }

    /**
     * Select the object with the passed ID and return it. Because the result is only zero or one
     * objects, the appropriate call after this is peek() and any other condition is ignored. The KG
     * should be optimized to run this kind of query as fast as possible. The query must be able to
     * retrieve observations that are not yet committed to the knowledge graph but are cached in the
     * scope during resolution.
     *
     * @param id
     * @return the query, ready to run
     */
    Query<T> id(long id);

    /** Traverse outgoing edges from an asset, root marker, scope, or typed class wildcard. */
    Query<T> source(Object startingPoint);

    /** Traverse incoming edges toward an anchor; returns the source-side assets. */
    Query<T> target(Object startingPoint);

    /** Select an edge type; optional field/value pairs must match every edge in the path. */
    Query<T> along(GraphModel.Relationship relationship, Object... parameters);

    /**
     * Find directed relationships between the endpoints. Requires {@link Link} results and exactly
     * one hop. Preserves properties and orientation; parallel links remain separate.
     *
     * @param source
     * @param target
     * @return
     */
    Query<T> between(Object source, Object target, GraphModel.Relationship relationship);

    /** Inclusive path lengths 1 through depth; equivalent to hops(1, depth). Default is 1. */
    Query<T> depth(int depth);

    /** Inclusive path length bounds; zero includes the anchor itself. Maximum supported is 64. */
    default Query<T> hops(int minimum, int maximum) {
      throw new UnsupportedOperationException("Hop ranges are not supported");
    }

    /** Maximum returned rows, after ordering and offset. -1 is unlimited; zero returns none. */
    Query<T> limit(long n);

    /** Skip a nonnegative number of sorted results. Not a snapshot across concurrent writes. */
    Query<T> offset(long n);

    /** Pin a federated projection page to the revision returned by the coordinator. */
    default Query<T> atProjectionRevision(long revision) {
      throw new UnsupportedOperationException("This query does not support a projection revision");
    }

    /** Add an AND predicate on a declared GraphModel field. See {@link Operator} for values. */
    Query<T> where(String field, Operator operator, Object argument);

    /** Ordered {@link Order} records or field-name constants (ascending). */
    Query<T> order(Object... criteria);

    List<T> run(Scope scope);

    Optional<T> peek(Scope scope);

    Query<T> or(Query<T> query);

    Query<T> and(Query<T> query);

    /** Complement within the authorized context and this query's result type. */
    default Query<T> not() {
      throw new UnsupportedOperationException("Query negation is not supported");
    }
  }

  /**
   * Query failures are never represented as an empty result list. The HTTP endpoint maps
   * INVALID_QUERY to 400, UNSUPPORTED_QUERY to 422, ACCESS_DENIED to 403, BACKEND_UNAVAILABLE to
   * 503 and EXECUTION_FAILED to 500, with a ProblemDetail code property.
   */
  class QueryException extends RuntimeException {
    public enum Code {
      INVALID_QUERY,
      UNSUPPORTED_QUERY,
      ACCESS_DENIED,
      BACKEND_UNAVAILABLE,
      EXECUTION_FAILED
    }

    private final Code code;

    public QueryException(Code code, String message) {
      super(message);
      this.code = code;
    }

    public QueryException(Code code, String message, Throwable cause) {
      super(message, cause);
      this.code = code;
    }

    public Code getCode() {
      return code;
    }
  }

  /**
   * Immutable raw persisted input read set; private to one live Runtime request, never a cache
   * version.
   */
  record ClassificationMemberSnapshot(
      long id,
      String observable,
      String geometry,
      long semanticRevision,
      java.util.Map<String, Object> properties,
      String perceivedGeometry)
      implements java.io.Serializable {
    public ClassificationMemberSnapshot {
      properties = freezeClassificationProperties(properties);
    }

    public ClassificationMemberSnapshot(
        long id, String observable, String geometry, long revision) {
      this(id, observable, geometry, revision, java.util.Map.of(), null);
    }

    /** Fresh native values for materialization; mutation cannot alter the captured read set. */
    public java.util.Map<String, Object> nativeProperties() {
      var result = new java.util.LinkedHashMap<String, Object>();
      properties.forEach((key, value) -> result.put(key, restoreClassificationValue(value)));
      return result;
    }
  }

  /** Neo4j binary properties need value equality without retaining a mutable byte array. */
  record ClassificationBinaryValue(String base64) implements java.io.Serializable {
    public ClassificationBinaryValue {
      java.util.Objects.requireNonNull(base64);
    }
  }

  private static java.util.Map<String, Object> freezeClassificationProperties(
      java.util.Map<String, Object> values) {
    var result = new java.util.LinkedHashMap<String, Object>();
    values.forEach((key, value) -> result.put(key, freezeClassificationValue(value)));
    return java.util.Collections.unmodifiableMap(result);
  }

  private static Object freezeClassificationValue(Object value) {
    if (value == null
        || value instanceof String
        || value instanceof Number
        || value instanceof Boolean) return value;
    if (value instanceof ClassificationBinaryValue) return value;
    if (value instanceof byte[] bytes)
      return new ClassificationBinaryValue(java.util.Base64.getEncoder().encodeToString(bytes));
    if (value instanceof java.util.List<?> list)
      return list.stream().map(KnowledgeGraph::freezeClassificationValue).toList();
    throw new IllegalArgumentException(
        "Unsupported native observation property " + value.getClass());
  }

  private static Object restoreClassificationValue(Object value) {
    if (value instanceof ClassificationBinaryValue binary)
      return java.util.Base64.getDecoder().decode(binary.base64());
    if (value instanceof java.util.List<?> list)
      return list.stream().map(KnowledgeGraph::restoreClassificationValue).toList();
    return value;
  }

  record ClassificationReadSet(
      String contextId,
      long cohortId,
      String cohortObservable,
      java.util.List<ClassificationMemberSnapshot> members)
      implements java.io.Serializable {
    public ClassificationReadSet {
      members = java.util.List.copyOf(members);
    }

    public ClassificationReadSet(
        String contextId, long cohortId, java.util.List<ClassificationMemberSnapshot> members) {
      this(contextId, cohortId, null, members);
    }
  }

  /** Context-local property-indexed role supports; matching row absence is part of the proof. */
  record RoleSupportCatalogue(
      String contextId,
      java.util.List<Long> sourceIds,
      java.util.List<ConsequenceEdgeSnapshot> matches,
      ConsequenceReadSet inputs)
      implements java.io.Serializable {
    public RoleSupportCatalogue {
      sourceIds = sourceIds.stream().distinct().sorted().toList();
      matches = java.util.List.copyOf(matches);
      if (contextId == null
          || sourceIds.stream().anyMatch(id -> id <= 0)
          || inputs == null
          || !contextId.equals(inputs.contextId())
          || !inputs.assetIds().containsAll(sourceIds))
        throw new IllegalArgumentException("Owned durable role support source catalogue required");
    }
  }

  /** Native current-state marker. Ordinary writes cannot author or clear this lifecycle field. */
  String CURRENT_PROPERTY = "klabCurrent";

  String MEMBERSHIP_REVISION_PROPERTY = "klabMembershipRevision";

  /**
   * Native transaction-owned admission handle; portable receipts cannot implement its authority.
   */
  interface CessationPublication {}

  /** Immutable beforeimage of a modeled cessation; receipt data is not execution authority. */
  record ObservationCessation(
      long observationId,
      long commitId,
      long activityId,
      String support,
      String scientificEvidence,
      ConsequenceReadSet before)
      implements java.io.Serializable {
    public ObservationCessation {
      if (observationId <= 0
          || commitId <= 0
          || activityId <= 0
          || support == null
          || scientificEvidence == null
          || scientificEvidence.isBlank()
          || before == null
          || before.assets().stream()
              .noneMatch(
                  a ->
                      a.id() == observationId
                          && a.labels().contains(GraphModel.Labels.OBSERVATION)))
        throw new IllegalArgumentException(
            "Committed modeled cessation requires a captured durable target and source proof");
    }
  }

  /**
   * Complete current membership transition; raw after-readset also guards retained ceased members.
   */
  record CohortMembershipChange(
      String contextId,
      long cohortId,
      String observable,
      long beforeRevision,
      long afterRevision,
      java.util.List<Long> beforeMembers,
      java.util.List<Long> afterMembers,
      String support,
      ConsequenceReadSet afterReadSet)
      implements java.io.Serializable {
    public CohortMembershipChange {
      if (contextId == null
          || cohortId <= 0
          || observable == null
          || beforeRevision < 0
          || afterRevision <= beforeRevision
          || support == null
          || afterReadSet == null
          || !contextId.equals(afterReadSet.contextId()))
        throw new IllegalArgumentException("Exact committed cohort membership transition required");
      beforeMembers = beforeMembers.stream().distinct().sorted().toList();
      afterMembers = afterMembers.stream().distinct().sorted().toList();
    }
  }

  /**
   * Exact structural neighborhood requested by consequence evidence, never an implicit graph scan.
   */
  record ConsequenceEdgeSelection(
      long assetId,
      GraphModel.Relationship relationship,
      GraphModel.Relationship.Direction direction)
      implements java.io.Serializable {
    public ConsequenceEdgeSelection {
      if (assetId <= 0)
        throw new IllegalArgumentException("Consequence guards require durable asset IDs");
      java.util.Objects.requireNonNull(relationship);
      java.util.Objects.requireNonNull(direction);
      if (!supports(relationship))
        throw new IllegalArgumentException(
            "Not a supported consequence structural edge: " + relationship);
    }

    public static boolean supports(GraphModel.Relationship relationship) {
      return java.util.Set.of(
                  GraphModel.Relationship.HAS_CHILD,
                  GraphModel.Relationship.HAS_MEMBER,
                  GraphModel.Relationship.HAS_RELATIONSHIP_SOURCE,
                  GraphModel.Relationship.HAS_RELATIONSHIP_TARGET,
                  GraphModel.Relationship.HAS_RELATIONSHIP_PARTICIPANT,
                  GraphModel.Relationship.AFFECTS,
                  GraphModel.Relationship.EMERGED_FROM,
                  GraphModel.Relationship.CONTRIBUTED_TO,
                  GraphModel.Relationship.CREATED,
                  GraphModel.Relationship.INSTANTIATED,
                  GraphModel.Relationship.CONNECTED,
                  GraphModel.Relationship.CLASSIFIED,
                  GraphModel.Relationship.CHARACTERIZED)
              .contains(relationship)
          || GraphModel.Relationship.CONTEXTUALIZATION_EFFECTS.contains(relationship);
    }
  }

  /** Native identity distinguishes replacement nodes even when their public IDs/payloads match. */
  record ConsequenceAssetSnapshot(
      long id,
      String elementId,
      java.util.List<String> labels,
      java.util.Map<String, Object> properties,
      String geometry,
      String perceivedGeometry)
      implements java.io.Serializable {
    public ConsequenceAssetSnapshot {
      if (id <= 0)
        throw new IllegalArgumentException("Consequence guards require durable asset IDs");
      java.util.Objects.requireNonNull(elementId);
      labels = labels.stream().sorted().toList();
      properties = freezeConsequenceProperties(properties);
    }

    public java.util.Map<String, Object> nativeProperties() {
      var restored = new java.util.LinkedHashMap<String, Object>();
      properties.forEach((key, value) -> restored.put(key, restoreClassificationValue(value)));
      return restored;
    }
  }

  /** Endpoints include Context's string ID as well as durable numeric Observation/Cohort IDs. */
  record ConsequenceAssetRef(String elementId, Object id, java.util.List<String> labels)
      implements java.io.Serializable {
    public ConsequenceAssetRef {
      java.util.Objects.requireNonNull(elementId);
      if (id instanceof Byte || id instanceof Short || id instanceof Integer || id instanceof Long)
        id = ((Number) id).longValue();
      else if (!(id instanceof String))
        throw new IllegalArgumentException("Consequence edge endpoint requires a native asset ID");
      labels = labels.stream().sorted().toList();
    }
  }

  record ConsequenceEdgeSnapshot(
      String elementId,
      ConsequenceAssetRef source,
      ConsequenceAssetRef target,
      GraphModel.Relationship relationship,
      java.util.Map<String, Object> properties)
      implements java.io.Serializable {
    public ConsequenceEdgeSnapshot {
      java.util.Objects.requireNonNull(elementId);
      java.util.Objects.requireNonNull(source);
      java.util.Objects.requireNonNull(target);
      java.util.Objects.requireNonNull(relationship);
      properties = freezeConsequenceProperties(properties);
    }
  }

  /** Private live-attempt evidence; semantic rule authority/epoch is a separate proof. */
  record ConsequenceReadSet(
      String contextId,
      java.util.List<ConsequenceAssetSnapshot> assets,
      java.util.List<ConsequenceEdgeSelection> selections,
      java.util.List<ConsequenceEdgeSnapshot> edges)
      implements java.io.Serializable {
    public ConsequenceReadSet {
      java.util.Objects.requireNonNull(contextId);
      assets = java.util.List.copyOf(assets);
      selections = java.util.List.copyOf(selections);
      edges = java.util.List.copyOf(edges);
      var ids = assets.stream().map(ConsequenceAssetSnapshot::id).toList();
      if (new java.util.HashSet<>(ids).size() != ids.size())
        throw new IllegalArgumentException("Duplicate consequence input");
      if (selections.stream().anyMatch(selection -> !ids.contains(selection.assetId())))
        throw new IllegalArgumentException("Structural selections must anchor a captured input");
    }

    public java.util.List<Long> assetIds() {
      return assets.stream().map(ConsequenceAssetSnapshot::id).toList();
    }
  }

  /**
   * Exact string-keyed context catalogue, separate from positive-ID observation guards. Cohort
   * snapshots are headers (geometry is not an ingredient support claim).
   */
  record ContextCohortCatalogue(
      String contextId,
      String elementId,
      long revision,
      java.util.List<ConsequenceAssetSnapshot> cohorts,
      java.util.List<ConsequenceEdgeSnapshot> edges)
      implements java.io.Serializable {
    public ContextCohortCatalogue {
      if (contextId == null
          || contextId.isBlank()
          || elementId == null
          || elementId.isBlank()
          || revision < 0)
        throw new IllegalArgumentException("Durable context catalogue identity required");
      cohorts = java.util.List.copyOf(cohorts);
      edges = java.util.List.copyOf(edges);
      var ids = cohorts.stream().map(ConsequenceAssetSnapshot::id).toList();
      if (new java.util.HashSet<>(ids).size() != ids.size()
          || cohorts.stream().anyMatch(c -> !c.labels().contains(GraphModel.Labels.COHORT)))
        throw new IllegalArgumentException("Exact distinct cohort headers required");
      var seen = new java.util.HashSet<Long>();
      for (var edge : edges) {
        if (edge.relationship() != GraphModel.Relationship.HAS_CHILD
            || !contextId.equals(edge.source().id())
            || !elementId.equals(edge.source().elementId())
            || !(edge.target().id() instanceof Number id)
            || cohorts.stream()
                .noneMatch(
                    c ->
                        c.id() == id.longValue()
                            && c.elementId().equals(edge.target().elementId())))
          throw new IllegalArgumentException(
              "Catalogue edge has another native context/cohort identity");
        seen.add(((Number) edge.target().id()).longValue());
      }
      if (!seen.equals(new java.util.HashSet<>(ids)))
        throw new IllegalArgumentException("Catalogue header/edge sets differ");
    }

    public java.util.List<Long> cohortIds() {
      return cohorts.stream().map(ConsequenceAssetSnapshot::id).toList();
    }
  }

  private static java.util.Map<String, Object> freezeConsequenceProperties(
      java.util.Map<String, Object> values) {
    var result = new java.util.LinkedHashMap<String, Object>();
    values.forEach((key, value) -> result.put(key, freezeConsequenceValue(value)));
    return java.util.Collections.unmodifiableMap(result);
  }

  private static Object freezeConsequenceValue(Object value) {
    if (value == null
        || value instanceof String
        || value instanceof Boolean
        || value instanceof Byte
        || value instanceof Short
        || value instanceof Integer
        || value instanceof Long
        || value instanceof Float
        || value instanceof Double
        || value instanceof java.math.BigInteger
        || value instanceof java.math.BigDecimal
        || value instanceof ClassificationBinaryValue) return value;
    if (value instanceof byte[] bytes)
      return new ClassificationBinaryValue(java.util.Base64.getEncoder().encodeToString(bytes));
    if (value instanceof java.util.List<?> list)
      return list.stream().map(KnowledgeGraph::freezeConsequenceValue).toList();
    throw new IllegalArgumentException(
        "Unsupported native consequence property " + value.getClass());
  }

  /**
   * Materialize only the captured native properties; this must not fetch a newer geometry/state.
   */
  default Observation materializeClassificationMember(
      ClassificationMemberSnapshot snapshot, ContextScope scope) {
    throw new UnsupportedOperationException("Captured observation materialization is unavailable");
  }

  /**
   * Decode only captured native values, never refresh observation payload/support from storage. The
   * supplied scope must provide the caller's bound semantic cycle for meaning decoding.
   */
  default Observation materializeConsequenceObservation(
      ConsequenceAssetSnapshot snapshot, ContextScope scope) {
    throw new UnsupportedOperationException(
        "Captured consequence observation materialization is unavailable");
  }

  /**
   * Read-only native type/journal inspection for relevance filtering, outside any context-write
   * transaction. Includes bookkeeping asset kinds; missing or foreign IDs are omitted. This is
   * not a guarded read set and must never authorize semantic evaluation or publication.
   */
  default java.util.List<ConsequenceAssetSnapshot> inspectAssetHeaders(
      java.util.Collection<Long> ids, ContextScope scope) {
    throw new UnsupportedOperationException("Native asset header inspection is unavailable");
  }

  /**
   * One transaction-owned configuration replacement; semantic/source authority remains the server's
   * admission responsibility. Native batches validate all inputs before any mutation.
   */
  /**
   * Immutable committed configuration beforeimages in publication order. No execution authority is
   * granted by these diagnostic JSON values; unsupported remote backends fail explicitly.
   */
  default java.util.List<String> getConfigurationHistory(
      Observation configuration, ContextScope scope) {
    throw new UnsupportedOperationException("Committed configuration history is unavailable");
  }

  record ConfigurationUpdate(
      Observation replacement,
      ConsequenceReadSet expected,
      java.util.List<Long> participants,
      long revision,
      String historyJson) {
    public ConfigurationUpdate {
      java.util.Objects.requireNonNull(replacement);
      java.util.Objects.requireNonNull(expected);
      participants = java.util.List.copyOf(participants);
      java.util.Objects.requireNonNull(historyJson);
    }
  }

  interface Transaction extends Closeable {
    /** Persist the initial execution intent atomically with a newly stored observation. */
    default void bindObservation(long id, String urn, String kind, String revision, String authority) {
      throw new UnsupportedOperationException("Observation behavior persistence is unavailable");
    }

    /** Read from the same locked context header as the native write transaction. */
    default java.util.Set<String> contextEventInterests() { return java.util.Set.of(); }

    /** Observable state inside this native transaction, used to suppress unchanged notifications. */
    default Map<Long, Map<String,Object>> contextObservationState(java.util.Collection<Long> ids) {
      return Map.of();
    }

    default void declareContextHandlers(long observationId, java.util.List<String> handlers, long birthCommit) {
      if (!handlers.isEmpty()) throw new UnsupportedOperationException("Context subscriptions unavailable");
    }

    /** Record the existing cohort placements that become visible at a modeled event's committed start. */
    default void stageStartedEventMemberships(java.util.Collection<Long> observationIds) {
      throw new UnsupportedOperationException("Context membership publication unavailable");
    }

    /** Stores that export occurrence phases must stamp the observed transitions in this transaction. */
    default void publishEventBoundaries(
        java.util.List<org.integratedmodelling.klab.api.digitaltwin.SchedulerJournal> entries) {}

    default boolean appendContextEvents(long commitId,
        java.util.List<org.integratedmodelling.klab.api.digitaltwin.ContextEvent.Fact> facts) {
      if (facts.isEmpty()) return false;
      throw new UnsupportedOperationException("Context event journal unavailable");
    }

    /** Capture only requested authorized durable assets and exact selected structural edge sets. */
    /**
     * Provisional catalogue capture holds only the native owning context lock, not header locks.
     * Final consumers lock the complete positive union once, then validate this proof.
     */
    default ContextCohortCatalogue captureContextCohortCatalogue() {
      throw new UnsupportedOperationException("Native context catalogue capture unavailable");
    }

    default void validateContextCohortCatalogue(ContextCohortCatalogue expected) {
      throw new UnsupportedOperationException("Native context catalogue guard unavailable");
    }

    default ConsequenceReadSet captureConsequenceInputs(
        java.util.Collection<Long> ids, java.util.Collection<ConsequenceEdgeSelection> selections) {
      throw new UnsupportedOperationException("Consequence input snapshots are unavailable");
    }


    /**
     * Lock the union of read/write Observation, Cohort and raw Activity proof IDs in ascending
     * order.
     */
    default void lockConsequenceInputs(java.util.Collection<Long> ids) {
      throw new UnsupportedOperationException("Consequence input locks are unavailable");
    }

    /**
     * Validate the original native read set on the committing transaction before any root writes.
     */
    default void validateConsequenceInputs(ConsequenceReadSet expected) {
      throw new UnsupportedOperationException("Consequence snapshot validation is unavailable");
    }

    /**
     * Same-identity configuration update. Validate the original full input/participant read set,
     * replace current EMERGED_FROM/support links, and append immutable serialized revision history
     * atomically. The original read set must select this configuration's outgoing EMERGED_FROM.
     */
    default void updateConfiguration(
        Observation replacement,
        ConsequenceReadSet expected,
        java.util.List<Long> participants,
        long revision,
        String historyJson) {
      throw new UnsupportedOperationException(
          "Atomic configuration revision publication is unavailable");
    }

    /** Validate all original readsets before this transaction stages any model graph mutations. */
    default CessationPublication prepareCessations(
        java.util.List<ObservationCessation> cessations) {
      throw new UnsupportedOperationException("Modeled cessation preparation is unavailable");
    }

    /**
     * Publish only this native transaction's prepared handle, after its ordinary model mutations.
     */
    default java.util.List<CohortMembershipChange> publishCessations(
        CessationPublication prepared) {
      throw new UnsupportedOperationException("Modeled cessation publication is unavailable");
    }

    /**
     * Provisional capture under the actual context lock; caller later locks complete returned IDs.
     */
    default RoleSupportCatalogue captureRoleSupportCatalogue(java.util.Collection<Long> sourceIds) {
      throw new UnsupportedOperationException("Source role-support catalogue unavailable");
    }

    /**
     * Validate exact row absence and full recipient/source/activity payloads under final union
     * locks.
     */
    default void validateRoleSupportCatalogue(RoleSupportCatalogue expected) {
      throw new UnsupportedOperationException(
          "Source role-support catalogue validation unavailable");
    }

    /**
     * Internal native operation; caller must supply server-admitted modeled execution authority.
     * All beforeimages are validated before any mutation; no nodes, edges or provenance are
     * deleted.
     */
    default java.util.List<CohortMembershipChange> ceaseObservations(
        java.util.List<ObservationCessation> cessations) {
      throw new UnsupportedOperationException("Modeled cessation is unavailable");
    }

    /** Validate every original input before mutating any distinct configuration in one batch. */
    default void updateConfigurations(java.util.List<ConfigurationUpdate> updates) {
      throw new UnsupportedOperationException(
          "Atomic configuration batch publication is unavailable");
    }

    /** Coherent raw membership/input read under native context/member locks. */
    default ClassificationReadSet captureClassificationMembers(long cohortId) {
      throw new UnsupportedOperationException("Classification snapshots are unavailable");
    }

    /**
     * Acquire the union of existing guarded/read and write observation IDs once, in ascending
     * order.
     */
    default void lockClassificationInputs(java.util.Collection<Long> ids) {
      throw new UnsupportedOperationException("Classification read locks are unavailable");
    }

    /**
     * Compare on this same native transaction before root writes, including reused read-only
     * inputs.
     */
    default void validateClassificationMembers(ClassificationReadSet expected) {
      throw new UnsupportedOperationException("Classification snapshot validation is unavailable");
    }

    /**
     * Store the passed asset, return its unique long ID.
     *
     * @param asset
     * @param additionalProperties any pair of properties we want overridden. Pass pairs and do it
     *     right or you'll get an exception.
     * @return
     */
    void store(RuntimeAsset asset, Object... additionalProperties);

    void update(RuntimeAsset asset, Object... properties);

    /** Atomically union a successful observation's geometry into an agent's perceived extent. */
    default Geometry perceive(Observation observer, Geometry geometry) {
      throw new UnsupportedOperationException("Perceived geometry is not supported by this graph");
    }

    /** Compare the persisted perception with expectedGeometry, then replace space only. */
    default void replacePerceivedSpace(
        Observation observer, String expectedGeometry, Geometry space) {
      throw new UnsupportedOperationException("Observer geometry editing is unavailable");
    }

    /** Record that an existing agent has also been explicitly submitted by a user. */
    default void markExplicitAgent(Observation agent) {
      throw new UnsupportedOperationException("Explicit-agent promotion is not supported");
    }

    /**
     * Lock and compare the persisted observable before replacing semantics in this transaction.
     * Implementations must fail the transaction on a stale baseline or missing observation.
     */
    default void updateSemantics(Observation observation, String expectedObservable) {
      throw new UnsupportedOperationException("Atomic semantic updates are not supported");
    }

    /**
     * Semantic update plus exactly this root attempt's nonnegative HAS_CHILD increments. The
     * increment must be atomic with semantic comparison and must not replace other payload. Graphs
     * without this bookkeeping support must fail instead of discarding a nonzero delta.
     */
    default void updateSemantics(
        Observation observation, String expectedObservable, int ownedChildDelta) {
      if (ownedChildDelta != 0)
        throw new UnsupportedOperationException(
            "Atomic semantic child bookkeeping is not supported");
      updateSemantics(observation, expectedObservable);
    }

    /**
     * Link the two passed assets.
     *
     * <p>*
     *
     * @param source
     * @param destination
     * @param additionalProperties any pair of properties we want overridden. Pass pairs and do it
     *     right or you'll get an exception.
     */
    void link(
        RuntimeAsset source,
        RuntimeAsset destination,
        GraphModel.Relationship relationship,
        Object... additionalProperties);

    /**
     * Call this to indicate that the transaction has failed and make the DB roll back at close().
     *
     * @param e
     */
    void fail(Exception e);
  }

  /**
   * Restore the committed scheduler registry for this context. Implementations must preserve
   * observation geometry and event timestamps and must not initialize or execute observations.
   */
  default List<Observation> getScheduledObservations(ContextScope scope) {
    throw new UnsupportedOperationException("Scheduler registry restoration is not supported");
  }

  /**
   * Create a transaction which will make changes in the knowledge graph when closed.
   *
   * @return a new transaction
   */
  Transaction createTransaction(ContextScope scope);

  /**
   * Local cache generation, advanced after committed semantic updates; not a persisted revision.
   */
  default long getSemanticRevision() {
    return 0;
  }

  /**
   * Obtain a query for an object of a specific type, to be specified and then run to obtain the
   * results.
   *
   * @param resultClass
   * @return
   * @param <T>
   */
  <T extends RuntimeAsset> Query<T> query(Class<T> resultClass, Scope scope);

  /**
   * Execute a previously built query. Equivalent to calling run() on the query itself.
   *
   * @param knowledgeGraphQuery
   * @param resultClass
   * @param scope the scope for the query
   * @return
   * @param <T>
   */
  <T extends RuntimeAsset> List<T> query(
      Query<T> knowledgeGraphQuery, Class<T> resultClass, Scope scope);

  /**
   * Remove all data relative to the currently contextualized scope. Graph becomes unusable after
   * this is called, and runtime exceptions will be thrown if the graph is not contextualized or any
   * other method is called.
   */
  void deleteContext();

  /**
   * Returns the user agent asset from the provenance graph, which is created automatically when a
   * KnowledgeGraph is contextualized. If the graph was not contextualized, a {@link
   * org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException} is thrown.
   *
   * @return the user agent
   */
  Agent user();

  /**
   * Returns the k.LAB agent asset from the provenance graph, which is created automatically when a
   * KnowledgeGraph is contextualized. If the graph was not contextualized, a {@link
   * org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException} is thrown.
   *
   * @return the user agent
   */
  Agent klab();

  /**
   * Return a list of context IDs and creation timestamps for each context existing in the graph.
   * This can be called on the main graph or the contextualized graph with the same result.
   *
   * @param scope user to which the contexts belong. May be null, in which case all contexts will be
   *     returned.
   * @return a list of matching IDs and creation timestamps
   */
  List<ContextInfo> getExistingContexts(UserScope scope);

  /**
   * Admin-only: delete the knowledge related to a particular scope. The lifetime of the digital
   * twin is manage through {@link ContextScope#close()} and the persistence configuration: this
   * should only happen at service side and throw an exception if called on the client.
   *
   * @param contextScope
   */
  void deleteContext(ContextInfo contextScope, ServiceScope serviceScope);

  /**
   * Clear the knowledge graph - if contextualized, clear all the assets linked to the context,
   * otherwise delete everything.
   */
  void clear();

  /**
   * The graph node that represents the scope we run under. If the KG is not contextualized to a
   * scope, this will throw an exception.
   *
   * @return
   */
  RuntimeAsset scope();

  /**
   * The graph node that represents the root provenance node within the scope we run under. If the
   * KG is not contextualized to a scope, this will throw an exception.
   *
   * @return
   */
  RuntimeAsset provenance();

  /**
   * The graph node that represents the root dataflow node within the scope we run under. If the KG
   * is not contextualized to a scope, this will throw an exception.
   *
   * @return
   */
  RuntimeAsset dataflow();

  /**
   * Directly retrieve the committed asset that has the specified ID from the graph, ensuring it is
   * of the passed class (pass <code>RuntimeAsset.class</code> if the class isn't known). Expected
   * to be the fastest way to retrieve a node when the ID is known, therefore available besides the
   * more general {@link #query(Class, Scope)}. Implementations should use a properly configured
   * cache to avoid repeated lookups.
   *
   * @param id
   * @param resultClass
   * @param <T>
   * @return the asset or null if not found or not of the passed class
   */
  <T extends RuntimeAsset> T getAsset(long id, Scope scope, Class<T> resultClass);

  /**
   * Authoritative operative-state check, including only a trusted owning transaction's new assets.
   * Missing current status is never supplied by caller-authored metadata.
   */
  default boolean isObservationCurrent(Observation observation, ContextScope scope) {
    throw new UnsupportedOperationException(
        "Authoritative observation lifecycle status is unavailable");
  }

  /** Explicit immutable past access. This never makes an inoperative observation current again. */
  default java.util.List<ObservationCessation> getObservationHistory(long id, ContextScope scope) {
    throw new UnsupportedOperationException("Observation lifecycle history is unavailable");
  }

  /**
   * Directly retrieve a committed asset by its canonical URN. Unlike numeric-ID parsing this also
   * supports named substantial observations, whose URNs are stable catalog identities and do not
   * end in an ID.
   *
   * @param urn canonical graph URN
   * @param scope authorized scope
   * @param resultClass expected asset class
   * @return the asset, or null if it is absent or has a different class
   */
  <T extends RuntimeAsset> T getAsset(String urn, Scope scope, Class<T> resultClass);

  /**
   * Retrieve all links from the graph or the current transaction that match the arguments. This one
   * is the generic way to retrieve anything from the graph when a single link is involved.
   *
   * <p>If the context scope is executing a transaction, the links in the transaction must also be
   * returned.
   *
   * @param asset the source or target asset
   * @param direction if OUTGOING, the <code>asset</code> is the source, otherwise the target.
   * @param relationship choose the relationship; if none is passed, all links are returned.
   * @return
   */
  Collection<KnowledgeGraph.Link> getLinks(
      RuntimeAsset asset,
      GraphModel.Relationship.Direction direction,
      ContextScope scope,
      GraphModel.Relationship... relationship);

  //  /**
  //   * Called to quickly update an object
  //   *
  //   * @param observation
  //   * @param scope
  //   * @param arguments additional parameters to add to the observation or to override existing
  // ones
  //   */
  //  void update(RuntimeAsset observation, Scope scope, Object... arguments);

  /**
   * Find an agent by name. If the agent is not found, create it with the passed name. If the name
   * is null, return a default agent for the implementation.
   *
   * @param agentName
   * @return
   * @deprecated should be non-API
   */
  Agent requireAgent(String agentName);

  /**
   * The graph should only be used in a contextualized form, which will establish any possible
   * long-lived connection so that performance is optimal. This method must return a new instance of
   * the knowledge graph contextualized on the passed configuration. Implementations should throw an
   * exception when contextualization has not happened.
   *
   * <p>The ID in the digitalTwinConfig configuration may not exist in the graph, or exist from
   * previous operations, with the same OR a different user reconnecting to an existing knowledge
   * graph. If the connection is requested, the rights of the passed user to connect have been
   * validated upstream.
   *
   * <p>If the database serves multiple contexts, the contextualization operation should also build
   * or load a main context node, to which all root observations will be linked, and the
   * context-specific dataflow and provenance roots.
   *
   * @param digitalTwinConfig
   * @param userScope
   * @return
   */
  KnowledgeGraph contextualize(DigitalTwin.Configuration digitalTwinConfig, UserScope userScope);

  /**
   * Build a federated graph resulting from merging with the URL pointing to a remote digital twin.
   *
   * @param remoteDigitalTwinURL
   * @return the federated database
   */
  KnowledgeGraph merge(URL remoteDigitalTwinURL);

  /**
   * Checked after initialization.
   *
   * @return true if DB can be used.
   */
  boolean isOnline();

  /** Recover a shared storage publication after losing its commit acknowledgement. */
  default String committedStorageRevision(String operation) {
    throw new UnsupportedOperationException("Storage revision lookup");
  }

  /**
   * Do anything needed to shut down the graph. Should be called at end of VM on the
   * non-contextualized graph; can also clean up temporary info for a single context scope.
   */
  void shutdown();

  /**
   * Retrieve information relative to all contexts that are currently active in this scope.
   * According to the scope type, different info will be retrieved.
   *
   * @param scope
   * @return
   */
  List<ContextInfo> getContextInfo(Scope scope);
}
