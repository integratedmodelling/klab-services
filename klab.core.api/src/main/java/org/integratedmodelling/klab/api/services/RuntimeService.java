package org.integratedmodelling.klab.api.services;

import java.io.InputStream;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.integratedmodelling.klab.api.actors.Agent;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.lang.ServiceInfo;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.scope.SessionScope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.runtime.objects.ContextInfo;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinLinkPolicy;
import org.integratedmodelling.klab.api.services.runtime.objects.Coordination;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceValues;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;

/**
 * The runtime service holds the actual digital twins referred to by context scopes. Client scopes
 * will register themselves at creation to obtain the scope header ({@link
 * org.integratedmodelling.klab.api.ServicesAPI#SCOPE_HEADER} that enables communication. Scopes
 * should unregister themselves after use.
 *
 * <p>All other main functions of the runtime service are exposed through the GraphQL endpoint that
 * gives access to each context.
 *
 * @author Ferd
 */
public interface RuntimeService extends KlabService {

  /** Read a resolved table observation from the owning twin, using its committed model input bindings. */
  default CompletableFuture<org.integratedmodelling.klab.api.data.table.ObservationTableResult>
      readTable(long observationId, ContextScope scope) {
    throw new UnsupportedOperationException("Table reads are unavailable");
  }

  /** Native test harness capability. Deliberately absent from clients and HTTP endpoints. */
  interface Testing {
    CompletableFuture<OperationReceipt> applyForTesting(
        org.integratedmodelling.klab.api.knowledge.Observable directive,
        org.integratedmodelling.klab.api.geometry.Geometry support,
        ContextScope scope,
        RuntimeAgent.Scope caller);
  }

  /** A committed semantic operation, never an observation or a detached observation view. */
  record OperationReceipt(String contextId, long commitId, long activityId, String directive)
      implements java.io.Serializable {
    public OperationReceipt {
      if (contextId == null
          || contextId.isBlank()
          || directive == null
          || directive.isBlank()
          || commitId <= 0
          || activityId <= 0)
        throw new IllegalArgumentException(
            "A semantic operation receipt requires a committed activity");
    }
  }

  /**
   * Export an observation, retaining detached query geometry, observable and annotations. Query
   * views have no catalog identity: implementations must validate them in the supplied context.
   */
  default InputStream exportObservation(
      Observation observation,
      String mediaType,
      Parameters<String> parameters,
      ContextScope scope) {
    if (observation == null || observation.isEmpty() || observation.getId() <= 0)
      throw new IllegalArgumentException("This runtime cannot export a detached observation view");
    return exportAsset(
        observation.getUrn(), KlabAsset.KnowledgeClass.OBSERVATION, mediaType, parameters, scope);
  }

  /**
   * Read one exact cell as locale-independent text ("null" for missing), without a dataset scan.
   */
  default String readValue(
      org.integratedmodelling.klab.api.data.StorageScan.Point point, ContextScope scope) {
    throw new UnsupportedOperationException("Point value access is not supported by this runtime");
  }

  Data.ShardingStrategy getDefaultShardingStrategy(Observation observation, ContextScope scope);

  /**
   * The core functors for k.LAB dataflow supporting the primary k.IM constructs such as inline
   * expressions, lookup tables and the like. The runtime must support all of these.
   *
   * <p>Calls to these functions are created directly by the resolver when {@link Contextualizable}s
   * of different k.IM types and/or {@link
   * org.integratedmodelling.klab.api.knowledge.ObservationStrategy}es from the reasoner are
   * translated into dataflow actuators. Implementations are free to choose whether to implement
   * actual service calls or implement a more efficient compilation strategy for these functors.
   *
   * <p>They all share the common parameters <code>_target</code> and <code>_targetId</code> for the
   * target of the computation (main if not present). TODO parameterize the enums with their stated
   * parameters.
   *
   * @author Ferd
   */
  enum CoreFunctor {

    // TODO store parameters and arguments for validation. At the moment it's just convention and
    //  documentation.
    /**
     * Resolve one or more URNs. Comes with a 'urns' parameter carrying a list of URNs for multiple
     * resource sets.
     */
    URN_RESOLVER("klab.core.urn.resolver"),
    /**
     * Contextualize a scalar or vector expression. Comes with an 'expression' parameter carrying
     * the k.IM KimExpression syntactic object for compilation and analysis.
     */
    EXPRESSION_RESOLVER("klab.core.expression.resolver"),
    /**
     * Contextualize a lookup table (or classification) within a scalar wrapper. Comes with variable
     * parameters pointing to a classification, a lookup table, the URN of the lookup table or an
     * "according to" external resource to be resolved. TODO formalize parameters and check usages.
     */
    LUT_RESOLVER("klab.core.lut.resolver"),
    /**
     * Contextualize a constant value. Comes with a 'value' parameter in case of POD values or with
     * a 'urn' parameter for complex values to be resolved through resources.
     */
    CONSTANT_RESOLVER("klab.core.constant.resolver"),
    /**
     * Contextualize directly from {@link
     * org.integratedmodelling.klab.api.knowledge.observation.Observation.ContextualizationData}
     * containing the valid ID and parameters of an embeddable adapter, creating a temporary
     * resource on the fly in the runtime. Reserved for submissions from federated clients that have
     * computed storage independently.
     */
    ADAPTER_RESOLVER("klab.core.adapter.resolver"),
    /** Evaluate one procedure against the whole observation for this invocation. */
    PROCEDURE("klab.core.expression.procedure"),
    /** Accumulate a numeric rate at each state of a named process output. */
    RATE_INTEGRATOR("klab.core.expression.integrator");

    private final String serviceCallUrn;
    private Map<String, Artifact.Type> arguments;

    CoreFunctor(String serviceCall) {
      this.serviceCallUrn = serviceCall;
    }

    public String getServiceCallName() {
      return serviceCallUrn;
    }

    public static CoreFunctor classify(ServiceCall serviceCall) {
      if (serviceCall.getUrn().startsWith("klab.core.")) {
        var filtered =
            Arrays.stream(values())
                .filter(v -> serviceCall.getUrn().equals(v.serviceCallUrn))
                .toList();
        return filtered.isEmpty() ? null : filtered.getFirst();
      }
      return null;
    }
  }

  /**
   * A contextualization scope is built per each observation being contextualized. It is passed to
   * dataflow executors to collect an new observations built, run statistics and provenance data,
   * then passed to the runtime service for processing upon success or failure..
   */
  interface ContextualizationScope {

    /**
     * The observation that was contextualized.
     *
     * @return
     */
    Observation getTarget();

    /**
     * Some operations such as change resolution are only done at initialization, others at every
     * resolution.
     *
     * @return
     */
    Scheduler.Event getEvent();

    /**
     * Any observations that were created or modified during the contextualization, based on the
     * contextualization type of the resolved observation.
     *
     * @return
     */
    List<Observation> getOutcomes();

    /** Collect an emitted child and its own source predicate declarations. */
    default void addObject(org.integratedmodelling.klab.api.data.Data.Builder child) {
      if (!child.getObjectPredicates().isEmpty())
        throw new UnsupportedOperationException("This Runtime cannot specialize instantiated objects");
      getOutcomes().add(child.getObservation());
    }

    /**
     * Modeled cessation requests. The Runtime admits these only from its actual successful,
     * source-backed compiled invocation; this method alone grants no graph mutation authority.
     */
    default List<Observation> getCessations() {
      return java.util.List.of();
    }

    /**
     * Accept an atomic batch of component output intents through the actual local execution.
     * Implementations must reject unsupported requests, never interpret metadata as authority.
     */
    default void reportCessations(List<Observation> requests, ContextScope execution) {
      if (!requests.isEmpty())
        throw new UnsupportedOperationException("Modeled cessation output is unavailable");
    }

    /** Producing computation's lexical constraints for a newly instantiated member. */
    default List<org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint>
        getResolutionConstraints(Observation outcome) {
      return List.of();
    }

    default org.integratedmodelling.klab.api.knowledge.InstantiationResolution.Contribution
        getInstantiationResolution(Observation outcome) { return null; }
  }

  /**
   * Submit an unresolved observation to the digital twin for inclusion in the knowledge graph in
   * the given scope and start its resolution. The return value is a future for the resolved
   * observation, whose contextualization may cause other observations to be made. If the resolution
   * fails, the future completes with an empty observation. If resolution succeeds, the finished
   * observation will have its {@link Observation#getId()} set to a valid ID (>0) and a valid URN.
   *
   * <p>If the observation submitted is resolved (its ID is valid when submitted), the submission is
   * ignored and the completed future for the submitted observation is returned. If its ID is {@link
   * Observation#QUERY_ID}, no resolution or contextualization is performed and the current
   * knowledge graph is queried instead. Queries are accepted for qualities in the context specified
   * by the scope and for collective substantials. Successful explicit query results retain ID 0;
   * quality views retain the requested geometry, observable and annotations while identifying their
   * durable storage source in metadata. Use {@link #exportObservation} to export such views. An
   * observation of a substantial (endurant subject or agent) must have a valid URN specifying its
   * unique identity, including a namespace and an identifier separated by a colon, which will be
   * prefixed with the scope ID and a predefined catalog name to form the final URN when resolved.
   * An observation of a dependent is normally not given a URN upon submission; it will contain one
   * after it's resolved.
   *
   * <p>The submit operation is transactional, i.e., a failed submission will leave the knowledge
   * graph unaltered. Note that observations of individual substantials, i.e., non-collective
   * subjects and agents, will complete successfully even if they cannot be "explained" by the
   * resolver, i.e., the ID/URN will be valid and the knowledge graph will contain the observation.
   * All other observations return an empty observation with explanatory notifications if no
   * dataflow can be built for them, and the knowledge graph will not contain the observation
   * submitted after completion.
   *
   * <p>During submission, all activities generated will be sent to the scope and can be intercepted
   * for monitoring. Upon successful completion, all activities, plans, and observations will also
   * be committed to the knowledge graph.
   *
   * @param observation the observation to submit. If a resolved observation (or one that resolves
   *     to one) is submitted, the result will be a completed future containing it.
   * @param scope the context scope in which to submit the observation. Must be compatible with the
   *     observation's semantics.
   * @return a future that completes with the resolved observation when resolution is complete. The
   *     observation returned in the future may be empty if resolution failed, or may be an existing
   *     observation/query view when the requested geometry is already covered.
   */
  CompletableFuture<Observation> submit(Observation observation, ContextScope scope);

  /**
   * Resolve native qualities per actual member, returning a typed view rather than a container
   * field.
   */
  default CompletableFuture<
          org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection>
      resolveMemberQualities(
          org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityRequest request,
          ContextScope scope) {
    return CompletableFuture.failedFuture(
        new UnsupportedOperationException("Native member-quality views are unavailable"));
  }

  /**
   * Pure installed-implementation capability, not permission to reinterpret an ordinary dependency.
   */
  default boolean supportsMemberQualityInput(
      org.integratedmodelling.klab.api.lang.ServiceCall call, String port, ContextScope scope) {
    return false;
  }

  /** Pure installed-method inspection; unavailable must never be treated as an empty contract. */
  default org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityConsumerInspection
      inspectMemberQualityInputs(
          org.integratedmodelling.klab.api.lang.ServiceCall call, Scope scope) {
    return org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityConsumerInspection
        .unavailable();
  }

  /** Execute the restricted existing MemberPlan form through the typed collection result path. */
  default CompletableFuture<
          org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection>
      resolveMemberPlan(
          org.integratedmodelling.klab.api.lang.kim.KimObservationStrategy strategy,
          ContextScope scope) {
    try {
      return resolveMemberQualities(
          org.integratedmodelling.klab.api.services.runtime.MemberQualityPlan.lower(
              strategy, scope),
          scope);
    } catch (RuntimeException failure) {
      return CompletableFuture.failedFuture(failure);
    }
  }

  /** Canonical observation-language source for the complete committed twin, or fail on gaps. */
  default String exportDataflow(ContextScope scope) {
    throw new UnsupportedOperationException("This Runtime does not support dataflow export");
  }

  /** Export one committed reconstruction with the provenance needed for a local resource. */
  default org.integratedmodelling.klab.api.services.runtime.DataflowExport exportDataflowSnapshot(
      ContextScope scope) {
    throw new UnsupportedOperationException("This Runtime does not support dataflow snapshots");
  }

  /** Current handle of the configured twin behavior for its original principal, or null. */
  default Agent getContextAgent(ContextScope scope) { return null; }

  /** Current handle of an observation binding visible to its original principal, or null. */
  default Agent getObservationAgent(long observationId, ContextScope scope) {
    return null;
  }

  /** Audit an agent in this twin, returning its snapshot and separate WGS84 spatial geometries. */
  default org.integratedmodelling.klab.api.services.runtime.objects.ObserverGeometryView
      getObserverGeometry(long observerId, ContextScope scope) {
    throw new UnsupportedOperationException("Observer geometry auditing is unavailable");
  }

  /** Replace an agent's perceived space; reject stale edits and preserve perceived time. */
  default Observation updateObserverGeometry(
      org.integratedmodelling.klab.api.services.runtime.objects.ObserverGeometryUpdate update,
      ContextScope scope) {
    throw new UnsupportedOperationException("Observer geometry editing is unavailable");
  }

  /**
   * Return an unresolved observation after checking the validity w.r.t. the scope and assigning a
   * negative ID that is unique within the scope. The observation will be empty if the scope is
   * invalid or if the observation is not compatible with it. Identity matches for individual
   * substantials may return the corresponding resolved observation with its positive ID; coverage
   * matches for qualities and collectives are handled by {@link #submit(Observation, ContextScope)}
   * and the resolver through ID-0 queries.
   *
   * <p>The observation must mandatorily have id {@link Observation#UNASSIGNED_ID}. If the scope has
   * resolved contextual observations, the position will be checked against the resolved ones. If
   * the observation is a substantial, the identity will be checked against the corresponding cohort
   * in the knowledge graph.
   *
   * @param observation
   * @param scope
   * @throws org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException if the
   *     observation is resolved or already registered.
   * @return the requirements for the contextualizables, or an empty set with diagnostics when they
   *     cannot be resolved; never {@code null}
   */
  Observation register(Observation observation, ContextScope scope);

  /** Install the context's single grid definition before registering observations. */
  default org.integratedmodelling.klab.api.digitaltwin.GridAlignment configureGrid(
      String definitionUrn, ContextScope scope) {
    throw new UnsupportedOperationException("Grid configuration is unavailable");
  }

  /**
   * Enumerate a completed collective input within its observed support, including uncommitted
   * members for local runtime calls. Detached query views use their covered support and are never
   * treated as a graph node with ID 0. Local results may be in-process {@link
   * org.integratedmodelling.klab.api.data.LocalView} instances; use {@link
   * Observation#forTransport(Observation)} before serializing them. Remote calls return portable
   * member observations.
   */
  default List<Observation> getMembers(Observation collective, ContextScope scope) {
    throw new UnsupportedOperationException("Collective member enumeration is unavailable");
  }

  /**
   * Create an agent with the given behavior in the given scope. The k.Actors behavior must be valid
   * and appropriate to the scope. Based on the scope passed, the agent will be associated with the
   * correct host; if the scope is a {@link ContextScope} and the scope if focused on an agent
   * observation as the contextObservation, the observation will become the host rather than the
   * full ContextScope. Applications, scripts, and test cases always run in a dedicated session
   * traced from the requesting scope's root user scope; the runtime closes and unregisters that
   * session when the agent terminates. Tasks and behaviors retain the supplied user, session, or
   * context scope, while user behaviors run in the root user scope owning the request. Components
   * and traits cannot be created independently. Normal usage in a scoped context requires using
   * {@link UserScope#run(KActorsBehavior, RuntimeService)} for the session-hosted agents and using
   * binding in k.IM models to associate behaviors to hosts. Direct use of runAgent should only be
   * used for testing and debugging.
   *
   * @param behavior the behavior to run
   * @param suggestedAgentName the agent name to retain when nonblank; when absent, the runtime
   *     derives one from the represented observation or behavior
   * @param options affect the compilation of the agent; may determine the viability of the returned
   *     agent
   * @param scope the scope in which to run the agent. Must be compatible with the behavior.
   * @return an agent whose state and notifications must be checked before use. Any error is
   *     notified through the returned agent's state and notifications.
   */
  Agent createAgent(
      KActorsBehavior behavior,
      String suggestedAgentName,
      Collection<RuntimeAgent.CompilationOptions> options,
      UserScope scope);

  /** Server-side preview of a twin's browser interface under the viewer's own authority. */
  default org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.Source
      twinWebSource(String twinId, UserScope viewer) {
    throw new UnsupportedOperationException();
  }

  /** Instantiate the admitted web app against an existing twin without owning its lifecycle. */
  default Agent createTwinApplication(String twinId, KActorsBehavior behavior, UserScope viewer) {
    throw new UnsupportedOperationException();
  }

  /**
   * Use the resources service and the plug-in system to handle a model proposal from the resolver.
   * The incoming request will propose to use resources, functions and the like; the runtime may
   * provide some of those natively or use the resources services to locate them and load them. If
   * the empty resource set is returned, it should contain informative notifications and the
   * resolver will look for a different strategy.
   *
   * <p>FIXME this should be internal and use a non-existing, generic ingest(ResourceSet)
   *
   * @param contextualizables
   * @param scope
   * @return
   */
  ResourceSet resolveContextualizables(
      List<Contextualizable> contextualizables, ContextScope scope);

  /**
   * Called after each observation has been contextualized with a summary of the results. If the
   * contextualization is of a collective observable, this method is in charge of submitting the
   * corresponding individual observations for resolution.
   *
   * @param scope
   * @param contextScope
   * @param outcome
   */
  void submitContextualizationResult(
      ContextualizationScope scope, ContextScope contextScope, Activity.Outcome outcome);

  /**
   * All services publish capabilities and have a call to obtain them. Must list all the available
   * contextualizers and verbs, with associated costs, so that they can be checked before sending a
   * dataflow.
   *
   * @author Ferd
   */
  interface Capabilities extends ServiceCapabilities {
    Storage.Type getDefaultStorageType();

    Set<CRUDOperation> getPermissions();
  }

  /**
   * Scope CAN be null for generic public capabilities.
   *
   * @param scope
   * @return
   */
  Capabilities capabilities(Scope scope);

  /**
   * Retrieve information for all the active sessions accessible to the passed scope. The info is
   * enough to recreate the same scopes at client side.
   *
   * @param scope any scope, which will define visibility. User scopes with admin role will obtain
   *     everything.
   * @return the list of sessions with their contexts
   */
  List<ContextInfo> getContextInfo(Scope scope);

  /**
   * Establishes a connection to a specific context within the designated session scope. The call
   * passes a configuration and gets back a context, which may have been reconstructed at the
   * service side from existing storage. The scope will later be registered with the services.
   *
   * @return the context scope that represents the connected context, or null
   */
  ContextScope connectContext(DigitalTwin.Configuration configuration, UserScope userScope);

  /**
   * Coordinate a new twin on its selected host (left by default). Implementations must authorize all
   * selections as the caller, bind retries to the caller, request ID and payload, and return a
   * receipt only after the new root is ready for ordinary {@link #connectContext} attachment.
   */
  default TwinComposition.Activated composeContexts(TwinComposition request, UserScope caller) {
    throw new UnsupportedOperationException("This Runtime does not support federated twin activation");
  }

  /** Read the export allowlist as the source owner. */
  default TwinLinkPolicy twinLinks(String id, UserScope owner) {
    throw new UnsupportedOperationException("Twin link policies are unavailable");
  }

  /** Replace the allowlist if its revision is still current. */
  default TwinLinkPolicy setTwinLinks(String id, TwinLinkPolicy policy, UserScope owner) {
    throw new UnsupportedOperationException("Twin link policies are unavailable");
  }

  default TwinComposition.Outcome compositionOutcome(java.util.UUID requestId, UserScope caller) {
    throw new UnsupportedOperationException("This Runtime does not provide composition outcomes");
  }

  /** Follow each authorized source to a complete transaction and publish the resulting header cut. */
  default TwinComposition.Outcome refreshComposition(java.util.UUID requestId, UserScope caller) {
    throw new UnsupportedOperationException("This Runtime does not provide composition refresh");
  }
  default TwinComposition.Outcome bindCompositionDelegation(UUID requestId,UUID grant,UserScope caller) {
    throw new UnsupportedOperationException("This Runtime does not support delegated replay");
  }
  /** Persist the exact model and authority revisions alongside the coordinator's Hub grant. */
  default TwinComposition.Outcome bindCompositionDependencies(UUID requestId,TwinDelegation.Binding binding,UserScope caller) {
    throw new UnsupportedOperationException("Delegated dependency reads are unavailable");
  }
  /** Enroll the creator's read-only composition in shared-store placement. */
  default Coordination.Twin enrollCompositionPlacement(UUID requestId, UserScope caller) {
    throw new UnsupportedOperationException("Shared-store placement is unavailable");
  }

  /** A deployment administrator calls the destination Runtime with a retryable transfer ID. */
  default Coordination.Twin acceptCompositionHandoff(Coordination.Transfer transfer, UserScope caller) {
    throw new UnsupportedOperationException("Shared-store placement is unavailable");
  }
  /** Revalidate a group of selected source publications in a single semantic cycle on C. */
  default SourceValues.VerifiedInputs verifyCompositionInputs(UUID requestId, SourceValues.Inputs inputs, UserScope caller) {
    throw new UnsupportedOperationException("Federated semantic evidence verification is unavailable");
  }
  /** Evaluate a bounded numeric window using C's selected native actuator and the two authorized source revisions. */
  default SourceValues.CalculatedWindow calculateCompositionWindow(UUID request,SourceValues.Calculation calculation,UserScope caller) {
    throw new UnsupportedOperationException("Federated model windows are unavailable");
  }
  default SourceValues.ResultVersion publishCompositionResult(UUID request,SourceValues.Output output,UserScope caller) {
    throw new UnsupportedOperationException("Retained federated results are unavailable");
  }
  default SourceValues.RetainedResult readCompositionResult(UUID request,SourceValues.ResultLookup lookup,UserScope caller) {
    throw new UnsupportedOperationException("Retained federated results are unavailable");
  }
  /** Reopen a known, retained C cut under current source and HISTORY consent. */
  default SourceValues.Window readCompositionHistoricalValues(UUID request,SourceValues.InProjection window,UserScope caller) {
    throw new UnsupportedOperationException("Historical composition windows are unavailable");
  }

  default SourceValues.Evidence readCompositionHistoricalEvidence(UUID request,SourceValues.ProjectedRevision input,UserScope caller) {
    throw new UnsupportedOperationException("Historical composition provenance is unavailable");
  }

  /** Source-qualified producer and recorded semantic evidence for one published C-local observation. */
  default org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.Evidence readCompositionEvidence(
      UUID requestId,org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.ProjectedRevision revision,UserScope caller) {
    throw new UnsupportedOperationException("This Runtime does not provide production evidence");
  }
  default org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.Window readCompositionValues(UUID requestId,
      org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.InProjection window,UserScope caller) {
    throw new UnsupportedOperationException("This Runtime does not provide projected value windows");
  }

  /** Subscribe an owned deployment to future revisions of an owned, local composition. */
  default void watchComposition(String destination, String source, boolean subscribe, UserScope caller) {
    throw new UnsupportedOperationException("This Runtime does not provide composition notifications");
  }

  /** Cancel a staged import or delete a composed twin. The source twins have independent lifetimes. */
  default void deleteComposition(java.util.UUID requestId, UserScope caller) {
    throw new UnsupportedOperationException("This Runtime does not manage compositions");
  }

  /** Inspect, enroll or resume a committed source view under the current authenticated caller. */
  default SourceExport.Reply exportSource(SourceExport.Request request, UserScope caller) {
    throw new UnsupportedOperationException("This Runtime does not support source export");
  }

  default org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.Window readSourceValues(
      org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.Request request, UserScope caller) {
    throw new UnsupportedOperationException("This Runtime does not provide pinned source values");
  }

  /**
   * Retrieve the configuration of the DT identified by scopeId and hosted within a specified
   * session scope.
   *
   * @param scopeId
   * @param scope
   * @return
   */
  DigitalTwin.Configuration getConfiguration(String scopeId, UserScope scope);

  /**
   * Release the passed session, releasing any context scopes created in it.
   *
   * @param scope
   * @return
   */
  boolean releaseSession(SessionScope scope);

  /**
   * Release the passed scope, deleting all data. Should
   *
   * @param scope
   * @return
   */
  boolean releaseContext(ContextScope scope);

  /**
   * Send a query to the knowledge graph identified by the passed scope and return the result.
   *
   * @param knowledgeGraphQuery
   * @param scope
   * @return
   * @param <T>
   */
  <T extends RuntimeAsset> List<T> queryKnowledgeGraph(
      KnowledgeGraph.Query<T> knowledgeGraphQuery, Scope scope);

  /**
   * TODO this could simply be a KG query now that a Commit is a RuntimeAsset
   *
   * @param commitId
   * @param scope
   * @return
   */
  KnowledgeGraph.Commit getCommit(long commitId, ContextScope scope);

  /**
   * Return the prototype of a callable service available in the runtime, or null if not found. User
   * during resolution to match parameters to service calls in dataflows. Should only be called
   * after the service has been notified as available after a {@link #resolveContextualizables(List,
   * ContextScope)} call.
   *
   * @param urn
   * @param scope
   * @return
   */
  ServiceInfo getServiceInfo(String urn, Scope scope);

  interface Admin {

    /**
     * If runtime exceptions have caused the building of test cases, retrieve them as a map of case
     * class->source code, with the option of deleting them after responding.
     *
     * <p>FIXME this is probably overkill and in general we deprecate the Admin interfaces, so it
     * should be removed or implemented differently (e.g. through messaging).
     *
     * @param scope if service scope, send all; otherwise send those pertaining to the scope
     * @param deleteExisting delete after sending
     * @return
     */
    Map<String, String> getExceptionTestcases(Scope scope, boolean deleteExisting);
  }
}
