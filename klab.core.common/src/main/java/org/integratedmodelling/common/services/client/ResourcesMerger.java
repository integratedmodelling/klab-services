package org.integratedmodelling.common.services.client;

import java.io.InputStream;
import java.io.Serializable;
import java.net.URL;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.function.Function;
import org.integratedmodelling.klab.api.collections.DomainObject;
import org.integratedmodelling.klab.api.documentation.FixtureDocumentation;
import org.integratedmodelling.klab.api.authentication.ExternalAuthenticationCredentials;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.configuration.Settings;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.RepositoryState;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.exceptions.KlabServiceAccessException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.lang.kim.*;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.scope.SessionScope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resources.PublicationCoordinates;
import org.integratedmodelling.klab.api.services.resources.GitHubShare;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.ResourceTransport;
import org.integratedmodelling.klab.api.services.resources.workflow.Flow;
import org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles;
import org.integratedmodelling.klab.api.services.resources.workflow.Workflow;
import org.integratedmodelling.klab.api.services.resources.workflow.WorkflowBehavior;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.utils.Utils;

/**
 * A service that merges and prioritizes resource queries from all available services under a scope
 * into a single {@link ResourceSet} whenever the operation requires merging results from different
 * services. It is the default implementation of the {@link ResourcesService} when retrieved through
 * a client scope using {@link Scope#getService(Class)} whenever more than one service is available.
 *
 * <p>Operations that cannot be meaningfully aggregated, including writes and service-management
 * calls, are forwarded to the first service exposed by the scope. Client scopes order these with
 * the local service first. Callers that need another specific service should select it directly
 * from {@link Scope#getServices(Class)}.
 */
public class ResourcesMerger implements ResourcesService {

  private final Scope owningScope;
  private static final java.util.concurrent.Executor CANDIDATE_QUERIES = Thread::startVirtualThread;

  public ResourcesMerger(Scope owningScope) {
    this.owningScope = Objects.requireNonNull(owningScope);
  }

  private List<ResourcesService> services() {
    return services(false);
  }

  private List<ResourcesService> services(boolean requireComplete) {
    /*
     * A service-side scope retains every service advertised by the client but its typed view is a
     * live, status-filtered projection. In particular, a merger may have been created while two
     * Resources services were usable and later see only one of them through that projection. Do
     * not let this transient view silently turn a federated query into a local-only query: include
     * advertised Resources clients as well and let the failure-isolated query machinery below
     * decide which responses are usable.
     */
    var ret = new LinkedHashMap<String, ResourcesService>();
    addServices(ret, owningScope.getServices(ResourcesService.class));
    try {
      var advertised = owningScope.getServices(KlabService.class);
      if (advertised != null) {
        addServices(
            ret,
            advertised.stream()
                .filter(ResourcesService.class::isInstance)
                .map(ResourcesService.class::cast)
                .toList());
      }
    } catch (RuntimeException ignored) {
      if (requireComplete) throw ignored;
      // Some delegating scopes expose only typed service views. The typed snapshot above remains
      // authoritative for those scopes.
    }
    return List.copyOf(ret.values());
  }

  private void addServices(
      Map<String, ResourcesService> destination, Collection<? extends ResourcesService> services) {
    if (services == null) {
      return;
    }
    for (var service : services) {
      if (service == null || service == this) {
        continue;
      }
      var key = service.serviceId();
      if (key == null && service.getUrl() != null) {
        key = service.getUrl().toExternalForm();
      }
      if (key == null) {
        key = service.getClass().getName() + "@" + System.identityHashCode(service);
      }
      destination.putIfAbsent(key, service);
    }
  }

  @Override
  public org.integratedmodelling.klab.api.services.resources.ValueSourceRevision valueSourceRevision(UserScope scope) {
    return org.integratedmodelling.klab.api.services.resources.ValueSourceRevision.merge(
        services(true).stream().map(service -> service.valueSourceRevision(scope)).toList());
  }

  private ResourcesService primary() {
    return services().stream()
        .findFirst()
        .orElseThrow(
            () ->
                new KlabServiceAccessException(
                    "No resources service is available in the owning scope"));
  }

  /**
   * Run a ResourceSet query against a stable snapshot of all available services. Each invocation is
   * isolated from failures in the others and all successful responses are prioritized by the
   * canonical ResourceSet merge utility.
   */
  private ResourceSet query(Function<ResourcesService, ResourceSet> operation) {
    var services = services();
    var responses = new ArrayList<CompletableFuture<ResourceSet>>(services.size());
    for (var service : services) {
      responses.add(
          CompletableFuture.supplyAsync(
                  () -> {
                    var result = operation.apply(service);
                    return result == null
                        ? ResourceSet.empty(
                            Notification.warning(
                                "Resource query returned no result from "
                                    + service.serviceName()
                                    + "; its API may be out of date"))
                        : result;
                  })
              .exceptionally(
                  failure ->
                      ResourceSet.empty(
                          Notification.warning(
                              "Resource query failed on "
                                  + service.getClass().getSimpleName()
                                  + ": "
                                  + failureMessage(failure)))));
    }
    CompletableFuture.allOf(responses.toArray(CompletableFuture[]::new)).join();
    var resourceSets = responses.stream().map(CompletableFuture::join).toList();
    var resolved = resourceSets.stream().filter(result -> !result.isEmpty()).toList();
    if (resolved.isEmpty()) {
      return Utils.Resources.merge(resourceSets.toArray(ResourceSet[]::new));
    }
    var merged = Utils.Resources.merge(resolved.toArray(ResourceSet[]::new));
    // A miss is normally reported as an error by an individual Resources service. Once another
    // service resolves the request it is not an error, but transport warnings remain useful.
    resourceSets.stream()
        .filter(ResourceSet::isEmpty)
        .flatMap(result -> result.getNotifications().stream())
        .filter(notification -> notification.getLevel() != Notification.Level.Error)
        .forEach(merged.getNotifications()::add);
    return merged;
  }

  private static String failureMessage(Throwable failure) {
    var cause = failure;
    while (cause.getCause() != null) {
      cause = cause.getCause();
    }
    return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
  }

  private <T> List<T> collect(Function<ResourcesService, List<T>> operation) {
    return collect(operation, false);
  }

  private <T> List<T> collect(
      Function<ResourcesService, List<T>> operation, boolean requireComplete) {
    var snapshot = services(requireComplete);
    if (requireComplete && snapshot.isEmpty())
      throw new KlabServiceAccessException(
          "No resources service is available for frozen model discovery");
    var responses =
        snapshot.stream()
            .map(
                service -> {
                  var response = CompletableFuture.supplyAsync(() -> operation.apply(service));
                  return requireComplete ? response : response.exceptionally(failure -> List.of());
                })
            .toList();
    CompletableFuture.allOf(responses.toArray(CompletableFuture[]::new)).join();
    var merged = new LinkedHashSet<T>();

    responses.stream().map(CompletableFuture::join).forEach(merged::addAll);
    if (!merged.isEmpty() && merged.stream().allMatch(a -> a instanceof KlabAsset)) {
      var urns = new HashSet<String>();
      return merged.stream().filter(asset -> urns.add(((KlabAsset) asset).getUrn())).toList();
    }
    return List.copyOf(merged);
  }

  /** Return the first non-null read result, preserving the local-first service ordering. */
  private <T> T first(Function<ResourcesService, T> operation) {
    for (var service : services()) {
      try {
        var result = operation.apply(service);
        if (result != null) {
          return result;
        }
      } catch (Throwable ignored) {
        // A federated read must remain usable when one service is temporarily unavailable.
      }
    }
    return null;
  }

  @Override
  public Capabilities capabilities(Scope scope) {
    return primary().capabilities(scope);
  }

  @Override
  public Workflow getWorkflow(String workflowId, UserScope scope) {
    return primary().getWorkflow(workflowId, scope);
  }

  @Override
  public Flow createFlow(String workflowId, Flow.State initialState, UserScope scope) {
    return primary().createFlow(workflowId, initialState, scope);
  }

  @Override
  public Flow initializeFlow(
      String workflowId, Flow.InitializationRequest request, UserScope scope) {
    return primary().initializeFlow(workflowId, request, scope);
  }

  @Override
  public Flow getFlow(String flowId, UserScope scope) {
    return primary().getFlow(flowId, scope);
  }

  @Override
  public boolean deleteFlow(String flowId, UserScope scope) {
    return primary().deleteFlow(flowId, scope);
  }

  @Override
  public Flow reopenFlow(String flowId, UserScope scope) {
    return primary().reopenFlow(flowId, scope);
  }

  @Override
  public List<Flow> getFlows(boolean includeClosed, UserScope scope) {
    return primary().getFlows(includeClosed, scope);
  }

  @Override
  public Flow.State createFlowState(String flowId, Flow.State state, UserScope scope) {
    return primary().createFlowState(flowId, state, scope);
  }

  @Override
  public Flow.State updateFlowState(
      String flowId, String stateId, Flow.State state, UserScope scope) {
    return primary().updateFlowState(flowId, stateId, state, scope);
  }

  @Override
  public Flow updateFlowStateDetails(String flowId, String stateId, Flow.StateDetailsUpdate update, UserScope scope) {
    return primary().updateFlowStateDetails(flowId, stateId, update, scope);
  }

  @Override
  public List<WorkflowBehavior.AvailableAction> getFlowActions(
      String flowId, String stateId, UserScope scope) {
    return primary().getFlowActions(flowId, stateId, scope);
  }

  @Override
  public Flow executeFlowAction(String flowId, String stateId, String actionId,
      WorkflowBehavior.ActionRequest request, UserScope scope) {
    return primary().executeFlowAction(flowId, stateId, actionId, request, scope);
  }

  @Override
  public ReviewCycles.View getReviewCycles(String flowId, UserScope scope) {
    return primary().getReviewCycles(flowId, scope);
  }

  @Override
  public ReviewCycles.View reviewCycle(String flowId, ReviewCycles.Command command, UserScope scope) {
    return primary().reviewCycle(flowId, command, scope);
  }

  @Override
  public byte[] getReviewArtifact(String flowId, String cycleId, String attachmentId, UserScope scope) {
    return primary().getReviewArtifact(flowId, cycleId, attachmentId, scope);
  }

  @Override
  public boolean deleteFlowState(String flowId, String stateId, UserScope scope) {
    return primary().deleteFlowState(flowId, stateId, scope);
  }

  @Override
  public Flow transitionFlow(String flowId, Flow.TransitionRequest request, UserScope scope) {
    return primary().transitionFlow(flowId, request, scope);
  }

  @Override
  public Flow.Attachment addFlowAttachment(
      String flowId, String stateId, Flow.AttachmentUpload upload, UserScope scope) {
    return primary().addFlowAttachment(flowId, stateId, upload, scope);
  }

  @Override
  public byte[] getFlowAttachment(String flowId, String attachmentId, UserScope scope) {
    return primary().getFlowAttachment(flowId, attachmentId, scope);
  }

  @Override
  public ServiceStatus status() {
    return primary().status();
  }

  @Override
  public URL getUrl() {
    return primary().getUrl();
  }

  @Override
  public String serviceName() {
    return primary().serviceName();
  }

  @Override
  public String serviceId() {
    return primary().serviceId();
  }

  @Override
  public Settings settings() {
    return primary().settings();
  }

  @Override
  public Scope serviceScope() {
    return primary().serviceScope();
  }

  @Override
  public boolean shutdown() {
    return primary().shutdown();
  }

  @Override
  public String declareSessionScope(
      SessionScope sessionScope, UserScope userScope, KActorsBehavior behavior) {
    return primary().declareSessionScope(sessionScope, userScope, behavior);
  }

  @Override
  public DigitalTwin.Configuration declareContextScope(
      ContextScope contextScope, SessionScope sessionScope, UserScope userScope) {
    return primary().declareContextScope(contextScope, sessionScope, userScope);
  }

  @Override
  public ResourcePrivileges getRights(String resourceUrn, Scope scope) {
    return primary().getRights(resourceUrn, scope);
  }

  @Override
  public boolean setRights(String resourceUrn, ResourcePrivileges resourcePrivileges, Scope scope) {
    return primary().setRights(resourceUrn, resourcePrivileges, scope);
  }

  @Override
  public ResourceFootprint previewResourceFootprint(Geometry geometry, UserScope scope) {
    return primary().previewResourceFootprint(geometry, scope);
  }

  @Override
  public Resource prepareResourcePublication(String resourceUrn, String targetServiceName, UserScope scope) {
    return primary().prepareResourcePublication(resourceUrn, targetServiceName, scope);
  }

  @Override
  public Resource prepareResourcePublication(
      String resourceUrn, String targetServiceName, PublicationCoordinates coordinates, UserScope scope) {
    return primary().prepareResourcePublication(resourceUrn, targetServiceName, coordinates, scope);
  }

  @Override
  public boolean markPublished(
      String resourceUrn,
      String authoritativeServiceId,
      String authoritativeResourceUrn,
      UserScope scope) {
    return primary()
        .markPublished(resourceUrn, authoritativeServiceId, authoritativeResourceUrn, scope);
  }

  @Override
  public List<ExternalAuthenticationCredentials.CredentialInfo> getCredentialInfo(Scope scope) {
    return primary().getCredentialInfo(scope);
  }

  @Override
  public ExternalAuthenticationCredentials.CredentialInfo addCredentials(
      String host, ExternalAuthenticationCredentials credentials, Scope scope) {
    return primary().addCredentials(host, credentials, scope);
  }

  @Override
  public java.util.List<org.integratedmodelling.klab.api.authentication.CredentialSchema>
      getCredentialSchemas(Scope scope) {
    return primary().getCredentialSchemas(scope);
  }

  @Override
  public boolean removeCredentials(String id, Scope scope) {
    return primary().removeCredentials(id, scope);
  }

  @Override
  public <T extends Serializable> T retrieveAsset(
      String urn, Scheduler.Event locator, Class<T> assetClass, Scope scope) {
    return first(service -> service.retrieveAsset(urn, locator, assetClass, scope));
  }

  @Override
  public boolean loadResources(ResourceSet resourceSet, Scope scope) {
    return primary().loadResources(resourceSet, scope);
  }

  @Override
  public InputStream exportAsset(
      String urn,
      KlabAsset.KnowledgeClass knowledgeClass,
      String mediaType,
      Parameters<String> parameters,
      Scope scope) {
    return primary().exportAsset(urn, knowledgeClass, mediaType, parameters, scope);
  }

  @Override
  public CompletableFuture<ResourceSet> importAsset(
      ResourceTransport.Schema schema,
      ResourceTransport.Schema.Asset assetCoordinates,
      String suggestedUrn,
      Scope scope) {
    return primary().importAsset(schema, assetCoordinates, suggestedUrn, scope);
  }

  @Override
  public <T extends KlabAsset> T retrieve(String urn, Class<T> assetClass, UserScope scope) {
    return first(service -> service.retrieve(urn, assetClass, scope));
  }

  @Override
  public List<ResourceSet> delete(
      String urn, KlabAsset.KnowledgeClass knowledgeClass, UserScope scope) {
    return primary().delete(urn, knowledgeClass, scope);
  }

  @Override
  public <T extends KlabAsset> List<T> list(Class<T> assetClass, UserScope scope) {
    return collect(service -> service.list(assetClass, scope));
  }

  @Override
  public ResourceSet resolve(String urn, KlabAsset.KnowledgeClass assetClass, UserScope scope) {
    return query(service -> service.resolve(urn, assetClass, scope));
  }

  @Override
  public <T extends KlabAsset> List<ResourceSet> submit(
      T asset, SubmissionMode submissionMode, UserScope scope) {
    return primary().submit(asset, submissionMode, scope);
  }

  @Override
  public byte[] adapt(
      String source, String mediaType, KlabAsset.KnowledgeClass assetClass, UserScope scope) {
    return primary().adapt(source, mediaType, assetClass, scope);
  }

  @Override
  public <T> T info(
      String urn, KlabAsset.KnowledgeClass assetClass, Class<T> infoClass, UserScope scope) {
    return first(service -> service.info(urn, assetClass, infoClass, scope));
  }

  @Override
  public DomainObject documentation(
      Set<FixtureDocumentation.Kind> kinds, Set<String> targets, UserScope scope) {
    if (kinds.isEmpty()) {
      return FixtureDocumentation.catalog();
    }
    var requestedKinds = Set.copyOf(kinds);
    var requestedTargets = Set.copyOf(targets);
    var responses = services().stream()
        .map(service -> CompletableFuture.supplyAsync(
            () -> service.documentation(requestedKinds, requestedTargets, scope), CANDIDATE_QUERIES)
            .exceptionally(failure -> null))
        .toList();
    return FixtureDocumentation.merge(
        responses.stream().map(CompletableFuture::join).filter(Objects::nonNull).toList());
  }

  @Override
  public <T> List<T> query(
      Parameters<String> query,
      KlabAsset.KnowledgeClass assetClass,
      Class<T> infoClass,
      UserScope scope) {
    boolean frozenModels =
        assetClass == KlabAsset.KnowledgeClass.MODEL
            && infoClass == ResourceSet.class
            && scope instanceof ContextScope context
            && context.getResolutionCycleBinding() != null;
    if (frozenModels) return (List<T>) candidateQueries(query, assetClass, infoClass, scope);
    return collect(service -> service.query(query, assetClass, infoClass, scope), false);
  }

  private List<ResourceSet> candidateQueries(Parameters<String> query,
      KlabAsset.KnowledgeClass assetClass, Class<?> infoClass, UserScope scope) {
    var diagnostics = new ArrayList<Notification>();
    List<ResourcesService> suppliers;
    try { suppliers = services(true); }
    catch (RuntimeException unavailable) {
      suppliers = services(false);
      diagnostics.add(candidateUnavailable("advertised supplier list"));
    }
    if (suppliers.isEmpty()) diagnostics.add(candidateUnavailable("no Resources supplier"));
    var session = org.integratedmodelling.common.knowledge.ModelCandidateSources.currentSession();
    var responses = suppliers.stream().map(service -> CompletableFuture.supplyAsync(() ->
        org.integratedmodelling.common.knowledge.ModelCandidateSources.inSession(session, () -> {
      try {
        var supplied = service.query(query, assetClass, ResourceSet.class, scope);
        if (supplied == null) throw new IllegalStateException("Missing supplier response");
        var captured = new ArrayList<ResourceSet>();
        for (var result : supplied) {
          if (result == null || org.integratedmodelling.common.utils.Utils.Notifications.hasErrors(result.getNotifications()))
            throw new IllegalStateException("Supplier catalog is unavailable");
          // Detach response state before any admission, ranking or concurrent provider updates.
          captured.add(org.integratedmodelling.common.utils.Utils.Json.parseObject(
              org.integratedmodelling.common.utils.Utils.Json.asString(result), ResourceSet.class));
        }
        return List.copyOf(captured);
      } catch (RuntimeException unavailable) {
        String identity;
        try { identity = service.serviceId(); } catch (RuntimeException ignored) { identity = "unknown supplier"; }
        if (unavailable instanceof org.integratedmodelling.common.utils.Utils.Http.Client.RequestFailure transport)
          identity += transport.getStatus() > 0 ? " (HTTP " + transport.getStatus() + ")" : " (transport failure)";
        return List.of(ResourceSet.empty(candidateUnavailable(identity)));
      }
    }), CANDIDATE_QUERIES)).toList();
    CompletableFuture.allOf(responses.toArray(CompletableFuture[]::new)).join();
    var result = new ArrayList<ResourceSet>();
    responses.forEach(response -> result.addAll(response.join()));
    for (var diagnostic : diagnostics) result.add(ResourceSet.empty(diagnostic));
    return List.copyOf(result);
  }

  private static Notification candidateUnavailable(String provider) {
    return Notification.warning(org.integratedmodelling.common.knowledge.ModelCandidateSources.INCOMPLETE
        + ": " + provider + "; candidate discovery is incomplete");
  }

  @Override
  public org.integratedmodelling.klab.api.services.resources.MappingProjection readMapping(
      org.integratedmodelling.klab.api.services.resources.MappingProjection.Request request, Scope scope) {
    var node = org.integratedmodelling.klab.api.knowledge.Urn.of(request.invocation()).getNodeName();
    // Publication derives the first URN token from the owner's service name. Never
    // broadcast rows or retry a denied request against another catalog.
    if ("local".equals(node)) return primary().readMapping(request, scope);
    var candidates = services();
    if (candidates.size() == 1) return candidates.getFirst().readMapping(request, scope);
    ResourcesService owner = null;
    for (var candidate : candidates) {
      var name = candidate.serviceName();
      if (name == null || !node.equals(Utils.Urns.sanitizeUrnComponent(name))) continue;
      if (owner != null) throw new KlabServiceAccessException("Ambiguous mapping owner " + node);
      owner = candidate;
    }
    if (owner == null) throw new KlabServiceAccessException("Unavailable mapping owner " + node);
    return owner.readMapping(request, scope);
  }

  @Override
  public org.integratedmodelling.klab.api.services.resources.FeatureProjection readFeatures(
      org.integratedmodelling.klab.api.services.resources.FeatureProjection.Request request, Scope scope) {
    return primary().readFeatures(request, scope);
  }

  @Override
  public Resource contextualizeResource(Resource resource, Geometry geometry, Scope scope) {
    return primary().contextualizeResource(resource, geometry, scope);
  }

  @Override
  public KimObservable declareObservable(String definition) {
    return primary().declareObservable(definition);
  }

  @Override
  public KimConcept declareConcept(String definition) {
    return primary().declareConcept(definition);
  }

  @Override
  public CompletableFuture<Data> contextualize(
      Resource contextualizedResource,
      Observation observation,
      Geometry geometry,
      Scheduler.Event event,
      Data input,
      Scope scope) {
    return primary()
        .contextualize(contextualizedResource, observation, geometry, event, input, scope);
  }

  @Override
  public Future<ResourceSet> importResource(Resource resource, UserScope scope) {
    return primary().importResource(resource, scope);
  }

  @Override
  public <T extends KlabAsset> T parseAsset(URL url, Class<T> assetClass, UserScope scope) {
    return primary().parseAsset(url, assetClass, scope);
  }

  @Override
  public GitHubShare.Result shareOnGitHub(
      String projectName, GitHubShare.Request request, UserScope scope) {
    return primary().shareOnGitHub(projectName, request, scope);
  }

  @Override
  public List<ResourceSet> manageRepository(
      String projectName, RepositoryState.Operation operation, String... arguments) {
    return primary().manageRepository(projectName, operation, arguments);
  }

  @Override
  public List<ResourceSet> manageRepository(
      String projectName,
      RepositoryState.Operation operation,
      UserScope scope,
      String credentialId,
      String... arguments) {
    return primary().manageRepository(projectName, operation, scope, credentialId, arguments);
  }

  @Override
  public CompletableFuture<Resource> publishObservation(
      Observation observation, ContextScope scope) {
    return primary().publishObservation(observation, scope);
  }

  @Override
  public boolean lockProject(String urn, UserScope scope) {
    return primary().lockProject(urn, scope);
  }

  @Override
  public boolean unlockProject(String urn, UserScope scope) {
    return primary().unlockProject(urn, scope);
  }
}
