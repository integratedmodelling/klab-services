package org.integratedmodelling.klab.api.services;

import java.io.File;
import java.net.URL;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.integratedmodelling.klab.api.collections.DomainObject;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.documentation.FixtureDocumentation;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.data.*;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass;
import org.integratedmodelling.klab.api.knowledge.impl.WorldviewImpl;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.organization.Project;
import org.integratedmodelling.klab.api.knowledge.organization.ProjectStorage;
import org.integratedmodelling.klab.api.knowledge.organization.Workspace;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.lang.kim.*;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.resolver.Coverage;
import org.integratedmodelling.klab.api.services.resources.ResourceInfo;
import org.integratedmodelling.klab.api.services.resources.PublicationCoordinates;
import org.integratedmodelling.klab.api.services.resources.GitHubShare;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.TableDraft;
import org.integratedmodelling.klab.api.services.resources.FeatureProjection;
import org.integratedmodelling.klab.api.services.resources.ResourceTransport;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.resources.workflow.Flow;
import org.integratedmodelling.klab.api.services.resources.workflow.WorkflowBehavior;
import org.integratedmodelling.klab.api.services.resources.workflow.Workflow;
import org.integratedmodelling.klab.api.services.runtime.extension.AdapterDescriptor;
import org.integratedmodelling.klab.api.utils.Utils;

/**
 * Management of all {@link KlabAsset}s, collectively called "resources" (although this conflicts
 * with {@link Resource}, which is a specific type of KlabAsset). Assets handled include projects
 * with all their contents (namespaces with {@link KimConceptStatement}, {@link KimModel} and other
 * definitions, {@link KActorsBehavior} behaviors, and local {@link Resource}s), plus any published,
 * independently managed {@link Resource}s, and any component plug-ins, managed directly as
 * jar/zips. All assets are versioned and history is maintained. Projects are always assigned to
 * {@link Workspace}s, which constitute the root-level assets along with {@link Resource}s and
 * components.
 *
 * <p>Permissions and review-driven rankings are enabled for projects, components and published
 * resources. Assets that come as content of projects get their permissions and ranks from the
 * project they are part of.
 *
 * <p>The resource manager holds all language parsers and through the {@link #parseAsset(URL, Class,
 * UserScope)} endpoint it can turn a specification in any supported k.LAB language into its
 * corresponding semantic beans, adding lexically annotated notifications, independent of their
 * management.
 *
 * <p>Endpoints are part of three main families:
 *
 * <dl>
 *   <dt>resolve
 *   <dd>retrieves lightweight {@link ResourceSet}s that contain all the information needed to
 *       operationalize the asset requested at the requesting end, including any dependent assets
 *       and their sources. Can be merged with results from other services to obtain the best
 *       resolution strategy.
 *   <dt>{retrieve|submit|delete|list}..()
 *   <dd>inquiry and CRUD operations
 *   <dt>other endpoints()
 *   <dd>language parsing and validation, management, publishing, review, permission handling
 * </dl>
 *
 * @author Ferd
 */
public interface ResourcesService extends KlabService {

  default org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder.Preview
      previewTwinProject(org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder.Request request,
                         UserScope scope) {
    throw new UnsupportedOperationException("The selected Resources service has no twin project builder.");
  }

  default org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder.Created
      createTwinProject(org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder.Create request,
                        UserScope scope) {
    throw new UnsupportedOperationException("The selected Resources service has no twin project builder.");
  }

  default org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.LocalSource
      twinSource(org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.SourceRequest request,
                 UserScope scope) {
    if (request.kind() == org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.SourceKind.FOLDER)
      return localTwinSource(request.folder(), request.revisionOnly(), scope);
    throw new UnsupportedOperationException("This Resources service cannot acquire network twin projects.");
  }

  /** Resolve one application from its owning project, including when another project uses its URN. */
  default KActorsBehavior retrieveProjectApplication(String project, String urn, UserScope scope) {
    var owner = retrieve(project, Project.class, scope);
    if (owner == null) return null;
    var apps = owner.getApps().stream().filter(app -> urn.equals(app.getUrn())).toList();
    return apps.size() == 1 ? apps.getFirst() : null;
  }

  default org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.LocalSource
      localTwinSource(String folder, boolean revisionOnly, UserScope scope) {
    throw new UnsupportedOperationException("This Resources service cannot acquire local twin projects.");
  }

  /**
   * Read a documentation catalog from this service. An empty set of kinds requests an empty
   * catalog. An empty set of targets selects all visible fixtures of the requested kinds.
   * Targets are exact fixture identifiers, optionally suffixed with a version using '@'.
   * Agent entries contain their verbs when both kinds are requested.
   */
  default DomainObject documentation(
      Set<FixtureDocumentation.Kind> kinds, Set<String> targets, UserScope scope) {
    if (kinds.isEmpty()) {
      return FixtureDocumentation.catalog();
    }
    var result = query(
        Parameters.create(
            FixtureDocumentation.KINDS,
            kinds.stream().sorted().map(Enum::name).toList(),
            FixtureDocumentation.TARGETS,
            targets.stream().sorted().toList()),
        KnowledgeClass.INFORMATION,
        DomainObject.class,
        scope);
    return result == null || result.isEmpty()
        ? FixtureDocumentation.catalog()
        : result.getFirst();
  }

  /** Retrieve a versioned workflow schema. */
  Workflow getWorkflow(String workflowId, UserScope scope);

  /** Instantiate a workflow through its mandatory INIT transition. */
  Flow createFlow(String workflowId, Flow.State initialState, UserScope scope);

  /** Validate and persist a new flow together with its first successful stage transition. */
  Flow initializeFlow(String workflowId, Flow.InitializationRequest request, UserScope scope);

  /** Retrieve the caller-specific projection of a flow. */
  Flow getFlow(String flowId, UserScope scope);

  /** Permanently delete a complete flow and its attachments; requires administrator authority. */
  boolean deleteFlow(String flowId, UserScope scope);

  /** Reopen a closed flow. This operation is restricted to workflow administrators. */
  default Flow reopenFlow(String flowId, UserScope scope) {
    throw new UnsupportedOperationException(
        "This Resources service does not support reopening flows");
  }

  /** List caller-accessible active and, optionally, closed flows. */
  List<Flow> getFlows(boolean includeClosed, UserScope scope);

  /**
   * Add a state without moving a current task; intended for branching workflows and administrators.
   */
  Flow.State createFlowState(String flowId, Flow.State state, UserScope scope);

  /**
   * Update mutable task data. Schema identity and attachment descriptors cannot be changed here.
   */
  Flow.State updateFlowState(String flowId, String stateId, Flow.State state, UserScope scope);

  /** Update stage details without accepting server-owned metadata or bindings. */
  default Flow updateFlowStateDetails(String flowId, String stateId, Flow.StateDetailsUpdate update, UserScope scope) {
    throw new UnsupportedOperationException("Revision-checked stage details are not supported");
  }

  /** Remove an unreferenced, non-current state. */
  boolean deleteFlowState(String flowId, String stateId, UserScope scope);

  /** Validate, authorize, persist, and append a transition to a flow. */
  Flow transitionFlow(String flowId, Flow.TransitionRequest request, UserScope scope);

  /** Discover configured stage buttons and unresolved parameters without executing behavior code. */
  default List<WorkflowBehavior.AvailableAction> getFlowActions(String flowId, String stateId, UserScope scope) {
    throw new UnsupportedOperationException("Workflow actions are not supported");
  }

  /** Execute one configured button against exactly the advertised aggregate revision. */
  default Flow executeFlowAction(String flowId, String stateId, String actionId,
      WorkflowBehavior.ActionRequest request, UserScope scope) {
    throw new UnsupportedOperationException("Workflow actions are not supported");
  }

  /** Read only the review rounds and submitted feedback admitted for this caller. */
  default org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.View getReviewCycles(
      String flowId, UserScope scope) {
    throw new UnsupportedOperationException("Review cycles are not supported");
  }

  default org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.View reviewCycle(
      String flowId, org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.Command command,
      UserScope scope) {
    throw new UnsupportedOperationException("Review cycles are not supported");
  }

  default byte[] getReviewArtifact(String flowId, String cycleId, String attachmentId, UserScope scope) {
    throw new UnsupportedOperationException("Review artifacts are not supported");
  }

  /** Store an attachment payload in the workflow persistence backend. */
  Flow.Attachment addFlowAttachment(
      String flowId, String stateId, Flow.AttachmentUpload upload, UserScope scope);

  /** Retrieve attachment bytes after checking access to their state. */
  byte[] getFlowAttachment(String flowId, String attachmentId, UserScope scope);

  /** For the SUBMIT endpoint, specifying the modality of submission of an asset. */
  enum SubmissionMode {
    /**
     * Override any asset of the same type with the same URN already present. Must have override
     * permissions.
     */
    REPLACE,
    /**
     * Update any asset of the same type with the same URN already present, creating a new version
     * of the asset and storing the previous. Must have update permissions.
     */
    UPDATE,
    /** Save an existing ontology/namespace without publishing dependent semantic changes. */
    UPDATE_DEFERRED,
    /** Validate the caller's deferred documents in the submitted workspace. */
    VALIDATE,
    /**
     * Merge the contents of the submitted asset into the existing one, creating a new version of
     * the asset and storing the previous. Must have update permissions and the adapter must support
     * merging.
     */
    MERGE,
    /**
     * Just add the asset if it's not already present, ignoring the request if the asset URN is
     * already known.
     */
    ADD,
    /**
     * Publish a locally managed {@link Resource} to a remote service. The target must not already
     * contain the URN, the caller must have create permission, and successful submissions enter
     * tier 1 under review.
     */
    PUBLISH,
    /**
     * Add the asset if it's not already present, update it otherwise. Must have create and update
     * permissions.
     */
    CREATE_OR_UPDATE
  }

  /** True on a saved document whose dependency/semantic validation has been deferred. */
  String VALIDATION_DEFERRED_METADATA = "klab.validation.deferred";
  /** Resources-owned publication receipt, attached to detached saved namespace responses only. */
  String NAMESPACE_ADMISSION_METADATA = "klab.validation.namespaceAdmission";

  /** Metadata key used to nominate an editor when a non-editor publishes a resource. */
  String INTENDED_EDITOR_METADATA = "klab.publication.intendedEditor";

  /** Explicit editor actions only. The optional attachment is uploaded as a separate part. */
  default TableDraft.Preview previewTable(TableDraft draft, File attachment, UserScope scope) {
    throw new UnsupportedOperationException("Table preview is unavailable");
  }

  default ResourceSet saveTable(TableDraft.Save edit, File attachment, UserScope scope) {
    throw new UnsupportedOperationException("Table editing is unavailable");
  }

  /** A drawable longitude/latitude extent and its optional grid dimensions. */
  record ResourceFootprint(double west, double south, double east, double north,
      boolean grid, Long columns, Long rows) {}

  /** Resolve the geographic footprint of a literal resource geometry when supported. */
  default ResourceFootprint previewResourceFootprint(Geometry geometry, UserScope scope) {
    return null;
  }

  /** Validate and return an exact saved local descriptor for publication by an IDE. */
  default Resource prepareResourcePublication(String resourceUrn, String targetServiceName, UserScope scope) {
    throw new UnsupportedOperationException("This service cannot prepare a resource for publication");
  }

  /** Validate the saved resource against an explicit destination and prepare its outgoing descriptor. */
  default Resource prepareResourcePublication(
      String resourceUrn, String targetServiceName, PublicationCoordinates coordinates, UserScope scope) {
    throw new UnsupportedOperationException("This service cannot prepare a resource with a destination URN");
  }

  /** Use the authoritative host and assign a default catalog to legacy staging submissions. */
  static String publicationUrn(String resourceUrn, String hostServiceName) {
    int separator = resourceUrn == null ? -1 : resourceUrn.indexOf(':');
    if (separator < 1) {
      throw new IllegalArgumentException("A publishable resource must have a valid URN");
    }
    var suffix = resourceUrn.substring(separator).replaceFirst("^:staging:", ":default:");
    return Utils.Urns.sanitizeUrnComponent(hostServiceName) + suffix;
  }

  /**
   * Record a successful remote publication in the source service's {@link ResourceInfo}. This is
   * deliberately separate from {@link #submit} because it changes only the local catalog record.
   */
  boolean markPublished(
      String resourceUrn,
      String authoritativeServiceId,
      String authoritativeResourceUrn,
      UserScope scope);

  /**
   * All services publish capabilities and have a call to obtain them.
   *
   * @author Ferd
   */
  interface Capabilities extends ServiceCapabilities {

    default boolean isResourceReviewEnabled() { return false; }

    default boolean isResourcePublicationAllowed() { return false; }

    /** Zero on older servers; version 1 supplies graph-independent candidate source snapshots. */
    default int getModelCandidateProtocol() { return 0; }

    boolean isWorldviewProvider();

    /**
     * If true, the service is connected to an operational reasoner and can support semantically
     * aware calls.
     *
     * @return true if semantic search is supported, false otherwise
     */
    boolean isSemanticSearchCapable();

    String getAdoptedWorldview();

    /**
     * Return the workspace IDs handled by this service and accessible to the requesting scope. All
     * workspaces should be editable according to the permissions.
     *
     * @return list of workspace names accessible to the requesting scope
     */
    List<String> getWorkspaceNames();
  }

  /**
   * Scope CAN be null for generic public capabilities.
   *
   * @param scope the requesting scope for permission validation, can be null for public
   *     capabilities
   * @return the capabilities available to the requesting scope
   */
  Capabilities capabilities(Scope scope);

  /**
   * Main retrieve endpoint.
   *
   * @param urn the urn of the asset. When appropriate and in some instances mandatorily, the urn
   *     can be prefixed with workspaceId and projectId, separated by forward slashes.
   * @param assetClass
   * @param scope
   * @return
   * @param <T>
   */
  <T extends KlabAsset> T retrieve(String urn, Class<T> assetClass, UserScope scope);

  /** A digest of readable sources only. Older providers cannot attest existing value results. */
  default org.integratedmodelling.klab.api.services.resources.ValueSourceRevision valueSourceRevision(UserScope scope) {
    return null;
  }

  /** Read the current manifest with the same project READ permission as normal retrieval. */
  default Project.Manifest retrieveProjectManifest(String urn, UserScope scope) {
    var project = retrieve(urn, Project.class, scope);
    return project != null && java.util.Objects.equals(urn, project.getUrn()) ? project.getManifest() : null;
  }

  /**
   * Main delete endpoint.
   *
   * @param urn the urn of the asset. When appropriate and in some instances mandatorily, the urn
   *     can be prefixed with workspaceId and projectId, separated by forward slashes.
   * @param knowledgeClass
   * @param scope
   * @return Changesets for all affected workspaces.
   */
  List<ResourceSet> delete(String urn, KnowledgeClass knowledgeClass, UserScope scope);

  /**
   * Main list endpoint.
   *
   * @param assetClass
   * @param scope
   * @return
   * @param <T>
   */
  <T extends KlabAsset> List<T> list(Class<T> assetClass, UserScope scope);

  /** Caller-visible worldview headers for project routing. Candidate construction requires full worldviews. */
  default List<Worldview> listWorldviewHeaders(UserScope scope) {
    return list(Worldview.class, scope).stream().map(WorldviewImpl::routingHeader).toList();
  }

  /**
   * Main resolve endpoint.
   *
   * @param urn the urn of the asset. When appropriate and in some instances mandatorily, the urn
   *     can be prefixed with workspaceId and projectId, separated by forward slashes.
   * @param assetClass
   * @param scope
   * @return
   */
  ResourceSet resolve(String urn, KnowledgeClass assetClass, UserScope scope);

  /**
   * Submit an asset for the operations specified in #SubmissionMode.
   *
   * @param asset the asset to submit. Use Project.create(), Workspace.create(), etc. to create new
   *     empty containers and documents. Document assets must have their source code set or
   *     exceptions will be thrown.
   * @param submissionMode
   * @param scope
   * @return resource sets for all workspaces affected by the change.
   * @param <T> an asset compatible with the submission mode
   */
  <T extends KlabAsset> List<ResourceSet> submit(
      T asset, SubmissionMode submissionMode, UserScope scope);

  /*
   * Resource management is intentionally limited to the seven generic methods above. Operations
   * below this point are runtime facilities exposed by the resources service, not asset-specific
   * CRUD shortcuts. Keep asset creation, lookup, update and removal in submit/retrieve/list/query/
   * info/resolve/delete so every asset kind follows the same authorization and transport contract.
   */

  /**
   * Return a version of the passed resource that is primed to be used in the given geometry. Not
   * all adapters require this step before use; in this case the {@link Adapter#hasContextualizer()}
   * relative to the adapter will return true.
   *
   * @param resource
   * @param geometry
   * @param scope
   * @return
   */
  Resource contextualizeResource(Resource resource, Geometry geometry, Scope scope);

  /** Return ordered mapping rows, or reauthorize an existing revision without resending rows. */
  default org.integratedmodelling.klab.api.services.resources.MappingProjection readMapping(
      org.integratedmodelling.klab.api.services.resources.MappingProjection.Request request, Scope scope) {
    throw new UnsupportedOperationException("This service does not support mapping reads");
  }

  /** Read an authorized object projection without creating observations. */
  default FeatureProjection readFeatures(FeatureProjection.Request request, Scope scope) {
    throw new UnsupportedOperationException("This service does not support feature reads");
  }

  /**
   * Provided as a shortcut for parseAsset
   *
   * @param definition the observable definition string to parse
   * @return the parsed KimObservable object, or null if definition is invalid
   */
  KimObservable declareObservable(String definition);

  /**
   * Provided as a shortcut for parseAsset
   *
   * @param definition the concept definition string to parse
   * @return the parsed KimConcept object, or null if definition is invalid
   */
  KimConcept declareConcept(String definition);

  /**
   * Extract data from the passed resource to contextualize the passed observation, whose semantics
   * must be compatible with the type of data extracted.
   *
   * @param contextualizedResource the resource that needs to be contextualized
   * @param observation provides semantics and metadata for the contextualization. The geometry is
   *     ignored, using the explicit parameter instead.
   * @param geometry the geometry of the contextualization. Not necessarily equal to the
   *     observation's, because of possible upstream sharding strategies.
   * @param event the scheduler event that triggered this contextualization
   * @param input data that contains the state relevant to the contextualization. This is null
   *     unless the resource requires inputs.
   * @param scope the scope under which contextualization happens. Normally a ContextScope but it
   *     may be a UserScope in testing situations.
   * @return a completable future for the contextualized data object
   */
  CompletableFuture<Data> contextualize(
      Resource contextualizedResource,
      Observation observation,
      Geometry geometry,
      Scheduler.Event event,
      Data input,
      Scope scope);

  /**
   * Import a new resource, honoring any URN settings (and creating a suitable URN in case the
   * {@link Urn#UNDEFINED_URN} URN is in the submitted resource). If the resource already exists,
   * evaluate if the submission is suitable to represent a newer version. If data are associated
   * with the resource, the submitted resource should contain the full local temporary paths where
   * they are found.
   *
   * <p>Resource validation and ingestion may take time, so the service returns a Future
   *
   * @param resource
   * @param scope
   * @return the {@link ResourceSet} resulting from the submission. May include error notifications
   *     from the import process (not from rights issues, which should throw an exception).
   * @throw KlabResourceAccessException if the scope doesn't have the right to create or modify a
   *     resource.
   */
  Future<ResourceSet> importResource(Resource resource, UserScope scope);

  /**
   * Parse a standalone language asset into k.LAB semantic beans without mutating any managed
   * workspace. The currently supported document classes are {@link KActorsBehavior}, {@link
   * KimOntology}, {@link KimNamespace}, and {@link KimObservationStrategyDocument}. It also needs
   * to support a service call so that we can reconstruct contextualizers dynamically, and k.IM
   * models for inline definition.
   */
  <T extends KlabAsset> T parseAsset(URL url, Class<T> assetClass, UserScope scope);

  /**
   * Apply the passed operation to the repository associated with a project and return
   * whatever has changed. If nothing has changed, the resulting {@link ResourceSet} will be {@link
   * ResourceSet#isEmpty() empty}. If that happened because of errors, the errors will be in the
   * associated {@link ResourceSet#getNotifications() notifications}.
   *
   * <p>The repository operations are (for now) limited to Git repositories and result in 1+ atomic
   * Git operations, treating the various steps safely.
   * {@link RepositoryState.Operation#STAGE_DOCUMENTS} and
   * {@link RepositoryState.Operation#UNSTAGE_DOCUMENTS} take one slash-separated,
   * project-relative path per document and return updated repository metadata.
   *
   * @param projectName
   * @param operation
   * @param arguments
   * @return a descriptor of what happened and what needs to be reloaded.
   */
  List<ResourceSet> manageRepository(
      String projectName, RepositoryState.Operation operation, String... arguments);

  /** Discover destinations, check availability or publish a new project on its hosting service. */
  default GitHubShare.Result shareOnGitHub(
      String projectName, GitHubShare.Request request, UserScope scope) {
    throw new UnsupportedOperationException("GitHub sharing is unavailable on this service");
  }

  /** Execute using the caller's credential grants and an optional explicit credential set ID. */
  default List<ResourceSet> manageRepository(String projectName, RepositoryState.Operation operation,
      UserScope scope, String credentialId, String... arguments) {
    throw new UnsupportedOperationException("Scoped repository operations are unavailable");
  }


  /**
   * Publish an observation from the passed context scope into a persistent resource. The resource
   * will be published at tier 0 with rights restricted to the published.
   *
   * @deprecated use SUBMIT
   * @param observation
   * @param scope
   * @return a future for the completed resource
   */
  CompletableFuture<Resource> publishObservation(Observation observation, ContextScope scope);

  /**
   * Lock a project so that changes to it can be made exclusively through the explicit CRUD calls on
   * its contents. User must be a privileged administrator.
   *
   * @param urn the URN of the project to lock
   * @throws org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException if the project
   *     is already locked or isn't accessible for any other reason
   * @return true if lock was successful
   */
  boolean lockProject(String urn, UserScope scope);

  /**
   * Unlock a previously locked project.
   *
   * @param urn the URN of the project to lock
   * @param scope the scope that originally locked it
   * @return false if the project wasn't locked or wasn't locked by the same scope
   */
  boolean unlockProject(String urn, UserScope scope);

  enum ProjectLockAction { STATUS, ACQUIRE, RENEW, RELEASE }

  record ProjectLockRequest(String workspace, String project, ProjectLockAction action) {}

  record ProjectEditingLock(boolean editable, boolean canLock, boolean locked, boolean owned,
                            Long idleTimeoutMillis, Long remainingMillis) {}

  /** Inspect or change the shared project editing lease. Null denotes an unsupported service. */
  default ProjectEditingLock projectEditingLock(ProjectLockRequest request, UserScope scope) {
    return null;
  }
}
