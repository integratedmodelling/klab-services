package org.integratedmodelling.common.services.client;

import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import java.net.URL;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;
import javax.annotation.Nullable;
import org.integratedmodelling.common.data.BaseDataImpl;
import org.integratedmodelling.common.knowledge.ResourceGeometry;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.services.ResourcesCapabilitiesImpl;
import org.integratedmodelling.common.services.client.resources.ProjectRequest;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.documentation.FixtureDocumentation;
import org.integratedmodelling.klab.api.configuration.Settings;
import org.integratedmodelling.klab.api.data.*;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.Worldview;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.kim.*;
import org.integratedmodelling.klab.api.scope.*;
import org.integratedmodelling.klab.api.services.*;
import org.integratedmodelling.klab.api.services.resources.PublicationCoordinates;
import org.integratedmodelling.klab.api.services.resources.GitHubShare;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.TableDraft;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.api.services.resources.workflow.Flow;
import org.integratedmodelling.klab.api.services.resources.workflow.Workflow;
import org.integratedmodelling.klab.api.services.resources.workflow.WorkflowBehavior;
import org.integratedmodelling.klab.api.services.runtime.extension.Extensions;
import org.integratedmodelling.klab.common.data.DataRequest;
import org.integratedmodelling.klab.rest.ResourceContextualizationRequest;

public class ResourcesClient extends BaseServiceClient implements ResourcesService {

  private final Utils.Http.Client.CollectionValidator worldviewPoll =
      new Utils.Http.Client.CollectionValidator();

  @Override
  public <T> T info(String urn, KnowledgeClass assetClass, Class<T> infoClass, UserScope scope) {
    if (infoClass == String.class
        && !FixtureDocumentation.infoKinds(assetClass, urn).isEmpty()) {
      return requestClient(scope).accepting(List.of("text/markdown"))
          .get(ServicesAPI.INFO, infoClass, "urn", urn, "knowledgeClass", assetClass);
    }
    return super.info(urn, assetClass, infoClass, scope);
  }

  @Override
  protected Utils.Http.Client requestClient(Scope scope) { return client.withResourceSupplierScope(scope); }

  @Override
  public <T> List<T> query(
      org.integratedmodelling.klab.api.collections.Parameters<String> query,
      KnowledgeClass assetClass,
      Class<T> infoClass,
      UserScope scope) {
    if (assetClass == KnowledgeClass.MODEL
        && infoClass == ResourceSet.class
        && scope instanceof ContextScope context
        && context.getResolutionCycleBinding() != null) {
      try {
        var request = org.integratedmodelling.klab.api.services.resources.ModelCandidateRequest.from(query);
        var response = org.integratedmodelling.common.knowledge.ModelCandidateSources.freeze(
            serviceId(), request, () -> fetchModelCandidatesWithinDeadline(request, scope));
        try {
          return (List<T>) List.of(org.integratedmodelling.common.knowledge.ModelCandidateSources.expand(response));
        } catch (IllegalArgumentException invalid) {
          throw new Utils.Http.Client.RequestFailure(0, "Candidate supplier returned an invalid snapshot protocol", invalid);
        }
      } catch (Utils.Http.Client.RequestFailure failure) {
        // Empty security-filter responses otherwise hide both the provider and HTTP status
        // when concurrent frozen discovery propagates through ResourcesMerger.
        String provider = "unknown Resources service";
        try {
          provider = "Resources service " + serviceId();
          var url = getUrl();
          if (url != null)
            provider += " at " + new java.net.URI(url.getProtocol(), null, url.getHost(),
                url.getPort(), url.getPath(), null, null);
        } catch (RuntimeException | java.net.URISyntaxException ignored) {
          // Diagnostic lookup must not replace the original transport failure.
        }
        throw new Utils.Http.Client.RequestFailure(failure.getStatus(),
            "Model candidate discovery failed for " + provider
                + (failure.getStatus() > 0 ? " (HTTP " + failure.getStatus() + ")"
                    : " (transport or response failure)")
                + ": " + failure.getMessage(), failure);
      }
    }
    return super.query(query, assetClass, infoClass, scope);
  }

  @Override
  public org.integratedmodelling.klab.api.services.resources.ValueSourceRevision valueSourceRevision(UserScope scope) {
    return client.withResourceSupplierScope(scope).withTimeout(candidateTimeoutSeconds())
        .accepting(List.of("application/json")).get(ServicesAPI.RESOURCES.VALUE_SOURCE_REVISION, org.integratedmodelling.klab.api.services.resources.ValueSourceRevision.class);
  }

  protected int candidateTimeoutSeconds() {
    return Math.max(1, Math.min(300, Integer.getInteger("klab.resources.candidateTimeoutSeconds", 10)));
  }

  private ResourceSet fetchModelCandidatesWithinDeadline(
      org.integratedmodelling.klab.api.services.resources.ModelCandidateRequest request, UserScope scope) {
    var task = new java.util.concurrent.FutureTask<ResourceSet>(() -> fetchModelCandidates(request, scope));
    Thread.startVirtualThread(task);
    try {
      // One budget includes the source request and any legacy fallback.
      return task.get(candidateTimeoutSeconds(), java.util.concurrent.TimeUnit.SECONDS);
    } catch (java.util.concurrent.TimeoutException timeout) {
      throw new Utils.Http.Client.RequestFailure(0, "Candidate supplier deadline exceeded", timeout);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new Utils.Http.Client.RequestFailure(0, "Candidate discovery interrupted", interrupted);
    } catch (ExecutionException failure) {
      if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
      if (failure.getCause() instanceof Error error) throw error;
      throw new Utils.Http.Client.RequestFailure(0, "Candidate discovery failed", failure.getCause());
    } finally {
      task.cancel(true);
    }
  }

  private ResourceSet fetchModelCandidates(
      org.integratedmodelling.klab.api.services.resources.ModelCandidateRequest request, UserScope scope) {
    ResourceSet response;
    var supplier = client.withResourceSupplierScope(scope).withTimeout(candidateTimeoutSeconds());
    // Older implementations can read the v1 request and ignore the v2 response preference.
    supplier.setHeader(ServicesAPI.RESOURCES.MODEL_CANDIDATE_PROTOCOL_HEADER, "2");
    try {
      response = supplier.postResourceSnapshot(
          ServicesAPI.RESOURCES.MODEL_CANDIDATES, request, ResourceSet.class);
    } catch (Utils.Http.Client.RequestFailure unsupported) {
      if (unsupported.getStatus() != 404) throw unsupported;
      // An older supplier can export authorized source without entering the graph workflow.
      response = legacyCandidateSources(request, scope);
    }
    if (response == null) throw new Utils.Http.Client.RequestFailure(0,
        "Candidate supplier returned no source snapshot", null);
    return response;
  }

  private ResourceSet legacyCandidateSources(
      org.integratedmodelling.klab.api.services.resources.ModelCandidateRequest request, UserScope scope) {
    var sources = client.withResourceSupplierScope(scope).withTimeout(candidateTimeoutSeconds()).getCollectionOrThrow(
        ServicesAPI.RESOURCES.LIST, KimNamespace.class, "knowledgeClass", KnowledgeClass.NAMESPACE);
    return org.integratedmodelling.common.knowledge.ModelCandidateSources.capture(
        sources, request, serviceId(), getUrl());
  }

  private Capabilities capabilities;
  boolean useCaches = false;

  @Override
  public Workflow getWorkflow(String workflowId, UserScope scope) {
    return client
        .withScope(scope)
        .get(ServicesAPI.RESOURCES.WORKFLOW, Workflow.class, "workflowId", workflowId);
  }

  @Override
  public Flow createFlow(String workflowId, Flow.State initialState, UserScope scope) {
    return client
        .withScope(scope)
        .post(ServicesAPI.RESOURCES.FLOWS, initialState, Flow.class, "workflowId", workflowId);
  }

  @Override
  public Flow initializeFlow(
      String workflowId, Flow.InitializationRequest request, UserScope scope) {
    return client
        .withScope(scope)
        .postResourceSnapshot(
            ServicesAPI.RESOURCES.FLOW_INITIALIZATION,
            request,
            Flow.class,
            "workflowId",
            workflowId);
  }

  @Override
  public Flow getFlow(String flowId, UserScope scope) {
    return client.withScope(scope).get(ServicesAPI.RESOURCES.FLOW, Flow.class, "flowId", flowId);
  }

  @Override
  public boolean deleteFlow(String flowId, UserScope scope) {
    return client.withScope(scope).deleteBooleanOrThrow(ServicesAPI.RESOURCES.FLOW, "flowId", flowId);
  }

  @Override
  public Flow reopenFlow(String flowId, UserScope scope) {
    return client
        .withScope(scope)
        .post(ServicesAPI.RESOURCES.FLOW_REOPEN, null, Flow.class, "flowId", flowId);
  }

  @Override
  public List<Flow> getFlows(boolean includeClosed, UserScope scope) {
    return client
        .withScope(scope)
        .getCollection(ServicesAPI.RESOURCES.FLOWS, Flow.class, "includeClosed", includeClosed);
  }

  @Override
  public Flow.State createFlowState(String flowId, Flow.State state, UserScope scope) {
    return client
        .withScope(scope)
        .post(ServicesAPI.RESOURCES.FLOW_STATES, state, Flow.State.class, "flowId", flowId);
  }

  @Override
  public Flow.State updateFlowState(
      String flowId, String stateId, Flow.State state, UserScope scope) {
    return client
        .withScope(scope)
        .post(
            ServicesAPI.RESOURCES.FLOW_STATE,
            state,
            Flow.State.class,
            "flowId",
            flowId,
            "stateId",
            stateId);
  }

  @Override
  public Flow updateFlowStateDetails(String flowId, String stateId, Flow.StateDetailsUpdate update, UserScope scope) {
    var result = client.withScope(scope).postResourceSnapshot(ServicesAPI.RESOURCES.FLOW_STATE + "/details", update, Flow.class,
        "flowId", flowId, "stateId", stateId);
    // A missing or stale aggregate cannot confirm a committed save. Never retry or fall back to
    // the unguarded state update: the server may already have persisted this revision.
    if (result == null || !java.util.Objects.equals(flowId, result.getId())
        || result.getStates() == null || result.getStates().get(stateId) == null
        || update == null || result.getRevision() <= update.expectedRevision()) {
      throw new Utils.Http.Client.RequestFailure(0,
          "Stage details response is incomplete; outcome unknown, refresh before retrying", null);
    }
    return result;
  }

  @Override
  public boolean deleteFlowState(String flowId, String stateId, UserScope scope) {
    client
        .withScope(scope)
        .delete(ServicesAPI.RESOURCES.FLOW_STATE, "flowId", flowId, "stateId", stateId);
    return true;
  }

  @Override
  public List<WorkflowBehavior.AvailableAction> getFlowActions(
      String flowId, String stateId, UserScope scope) {
    return client
        .withScope(scope)
        .getCollection(
            ServicesAPI.RESOURCES.FLOW_ACTIONS,
            WorkflowBehavior.AvailableAction.class,
            "flowId",
            flowId,
            "stateId",
            stateId);
  }

  @Override
  public Flow executeFlowAction(
      String flowId,
      String stateId,
      String actionId,
      WorkflowBehavior.ActionRequest request,
      UserScope scope) {
    return client
        .withScope(scope)
        .postRequired(
            ServicesAPI.RESOURCES.FLOW_ACTION,
            request,
            Flow.class,
            "flowId",
            flowId,
            "stateId",
            stateId,
            "actionId",
            actionId);
  }

  @Override
  public org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.View getReviewCycles(String flowId, UserScope scope) {
    return client.withScope(scope).get(ServicesAPI.RESOURCES.FLOW + "/review-cycles",
        org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.View.class, "flowId", flowId);
  }

  @Override
  public org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.View reviewCycle(String flowId,
      org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.Command command, UserScope scope) {
    return client.withScope(scope).postRequired(ServicesAPI.RESOURCES.FLOW + "/review-cycles", command,
        org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.View.class, "flowId", flowId);
  }

  @Override
  public byte[] getReviewArtifact(String flowId, String cycleId, String attachmentId, UserScope scope) {
    String encoded = client.withScope(scope).get(ServicesAPI.RESOURCES.FLOW
        + "/review-cycles/{cycleId}/attachments/{attachmentId}", String.class,
        "flowId", flowId, "cycleId", cycleId, "attachmentId", attachmentId);
    return Base64.getDecoder().decode(encoded);
  }

  @Override
  public Flow transitionFlow(String flowId, Flow.TransitionRequest request, UserScope scope) {
    return client
        .withScope(scope)
        .post(ServicesAPI.RESOURCES.FLOW_TRANSITIONS, request, Flow.class, "flowId", flowId);
  }

  @Override
  public Flow.Attachment addFlowAttachment(
      String flowId, String stateId, Flow.AttachmentUpload upload, UserScope scope) {
    return client
        .withScope(scope)
        .post(
            ServicesAPI.RESOURCES.FLOW_ATTACHMENTS,
            upload,
            Flow.Attachment.class,
            "flowId",
            flowId,
            "stateId",
            stateId);
  }

  @Override
  public byte[] getFlowAttachment(String flowId, String attachmentId, UserScope scope) {
    String encoded =
        client
            .withScope(scope)
            .get(
                ServicesAPI.RESOURCES.FLOW_ATTACHMENT,
                String.class,
                "flowId",
                flowId,
                "attachmentId",
                attachmentId);
    return Base64.getDecoder().decode(encoded);
  }

  /** Caches for concepts and observables. */
  private final LoadingCache<String, KimConcept> concepts =
      CacheBuilder.newBuilder()
          .maximumSize(500)
          // .expireAfterAccess(10, TimeUnit.MINUTES)
          .build(
              new CacheLoader<String, KimConcept>() {
                public KimConcept load(String key) {
                  return resolveConceptInternal(key);
                }
              });

  /** Caches for concepts and observables. */
  private final LoadingCache<String, KimObservable> observables =
      CacheBuilder.newBuilder()
          .maximumSize(500)
          // .expireAfterAccess(10, TimeUnit.MINUTES)
          .build(
              new CacheLoader<>() {
                public KimObservable load(String key) {
                  return resolveObservableInternal(key);
                }
              });

  ResourcesClient(
      ServiceClientCatalog.ClientMonitor monitor,
      Scope userScope,
      Settings settings,
      BiConsumer<ServiceStatus, Boolean>... statusListeners) {
    super(monitor, userScope, settings, statusListeners);
  }

  /** Use a verified destination for a single operation without registering a service or poller. */
  public static <T> T withPublicationClient(
      java.net.URL endpoint, UserScope caller, java.util.function.Function<ResourcesClient, T> operation) {
    var monitor = ServiceClientCatalog.INSTANCE.new ClientMonitor(endpoint, null, null,
        org.integratedmodelling.klab.api.services.KlabService.Type.RESOURCES,
        new java.util.concurrent.atomic.AtomicReference<>(), false);
    try {
      return operation.apply(new ResourcesClient(monitor, caller, null));
    } finally {
      try {
        monitor.getClient().close();
      } catch (Exception failure) {
        org.integratedmodelling.common.logging.Logging.INSTANCE.warn("Could not close the publication client");
      }
    }
  }

  @Override
  public Capabilities capabilities(Scope scope) {
    return capabilities == null
        ? getCapabilities(scope, ResourcesCapabilitiesImpl.class)
        : capabilities;
  }

  @Override
  public List<ResourceSet> delete(String urn, KnowledgeClass knowledgeClass, UserScope scope) {
    var result =
        client
            .withScope(scope)
            .deleteCollectionOrThrow(
                ServicesAPI.RESOURCES.DELETE_QUERY,
                ResourceSet.class,
                "urn",
                urn,
                "knowledgeClass",
                knowledgeClass);
    invalidateCaches();
    return result;
  }

  @Override
  public ResourceSet resolve(String urn, KnowledgeClass assetClass, UserScope scope) {

    Logging.INSTANCE.debug("Resolving " + assetClass + " " + urn + " in service " + serviceName());

    // Media types contain slashes (and may contain parameters), so they cannot be carried in
    // the generic resolver's single URN path segment. Use the existing query-based endpoints.
    if (assetClass == KnowledgeClass.INFORMATION && urn.startsWith("export-schema:")) {
      return client
          .withResourceSupplierScope(scope)
          .get(
              ServicesAPI.RESOURCES.RESOLVE_EXPORT_SCHEMA,
              ResourceSet.class,
              "mediaType",
              urn.substring("export-schema:".length()));
    }
    if (assetClass == KnowledgeClass.INFORMATION && urn.startsWith("import-schema:")) {
      return client
          .withResourceSupplierScope(scope)
          .get(
              ServicesAPI.RESOURCES.RESOLVE_IMPORT_SCHEMA,
              ResourceSet.class,
              "mediaType",
              urn.substring("import-schema:".length()));
    }
    ResourceSet resolution =
        client
            .withResourceSupplierScope(scope)
            .get(
                ServicesAPI.RESOURCES.RESOLVE,
                ResourceSet.class,
                "urn",
                urn,
                "knowledgeClass",
                assetClass);
    if (assetClass == KnowledgeClass.RESOURCE_ADAPTER
        && (resolution == null || resolution.isEmpty())) {
      // Older providers may advertise a component without implementing adapter resolution.
      // Return its dependency coordinates, leaving source prioritization and installation to
      // the merger and the Runtime, just like a normal successful resolution response.
      var advertised = resolveAdvertisedAdapter(urn, scope);
      if (!advertised.isEmpty()) {
        return advertised;
      }
    }
    return resolution;
  }

  private ResourceSet resolveAdvertisedAdapter(String urn, UserScope scope) {
    var requested = Version.splitVersion(urn);
    var capabilities = capabilities(scope);
    if (capabilities == null || capabilities.getComponents() == null) {
      return ResourceSet.empty();
    }
    var results = new ResourceSet();
    for (var component : capabilities.getComponents()) {
      if (Extensions.LOCAL_SERVICE_COMPONENT.equals(component.id())
          || component.adapters() == null
          || component.adapters().stream()
              .noneMatch(
                  adapter ->
                      requested.getFirst().equals(adapter.getName())
                          && adapter.isEmbeddable()
                          && adapter.getVersion() != null
                          && adapter.getVersion().compatible(requested.getSecond()))) {
        continue;
      }
      var resource =
          new ResourceSet.Resource(
              serviceId(),
              component.id(),
              null,
              component.version(),
              KnowledgeClass.COMPONENT,
              component.timestamp(),
              false);
      resource.setLocal(isLocal());
      if (component.mavenCoordinates() != null) {
        resource
            .getMetadata()
            .put(Extensions.COMPONENT_MAVEN_COORDINATES_METADATA_KEY, component.mavenCoordinates());
      }
      results.getResults().add(resource);
    }
    results.setEmpty(results.getResults().isEmpty());
    if (!results.isEmpty()) {
      results.getServices().put(serviceId(), getUrl());
    }
    return results;
  }

  @Override
  public <T extends KlabAsset> List<ResourceSet> submit(
      T asset, SubmissionMode submissionMode, UserScope scope) {
    if (submissionMode == SubmissionMode.PUBLISH && asset instanceof Resource resource
        && !resource.getLocalFiles().isEmpty()) {
      var result = client.withScope(scope).uploadParts(ServicesAPI.RESOURCES.PUBLISH_RESOURCE_FILES,
          Map.of("descriptor", Utils.Json.asString(resource)), "files", resource.getLocalFiles(), ResourceSet.class);
      return List.of(result == null ? ResourceSet.empty(Notification.error("The publication upload failed")) : result);
    }
    return client
        .withScope(scope)
        .putCollectionOrThrow(
            asset instanceof org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial
                ? ServicesAPI.RESOURCES.SUBMIT_QUERY
                : ServicesAPI.RESOURCES.SUBMIT,
            Utils.Json.asString(asset),
            ResourceSet.class,
            "knowledgeClass",
            KlabAsset.classify(asset),
            "submissionMode",
            submissionMode,
            "urn",
            submissionRouteUrn(asset));
  }

  private static String submissionRouteUrn(KlabAsset asset) {
    // Project submissions carry workspace/project coordinates in the body. The controller
    // routes by knowledge class; an encoded slash in its single path segment is rejected by Tomcat.
    if (asset instanceof org.integratedmodelling.klab.api.knowledge.organization.Project) {
      return asset.getUrn().substring(asset.getUrn().lastIndexOf('/') + 1);
    }
    return asset.getUrn();
  }

  @Override
  public TableDraft.Preview previewTable(TableDraft draft, java.io.File attachment, UserScope scope) {
    var result = client.withScope(scope).uploadParts(ServicesAPI.RESOURCES.RESOURCE_CATALOG + "/tables/preview",
        Map.of("draft", Utils.Json.asString(draft)), "file", attachment == null ? List.of() : List.of(attachment),
        TableDraft.Preview.class);
    return result == null ? TableDraft.Preview.error("Could not preview the table. Check access and service version.") : result;
  }

  @Override
  public ResourceSet saveTable(TableDraft.Save edit, java.io.File attachment, UserScope scope) {
    var result = client.withScope(scope).uploadParts(ServicesAPI.RESOURCES.RESOURCE_CATALOG + "/tables",
        Map.of("draft", Utils.Json.asString(edit)), "file", attachment == null ? List.of() : List.of(attachment),
        ResourceSet.class);
    return result == null ? ResourceSet.empty(Notification.error("Could not save the table. Check permissions and version.")) : result;
  }

  @Override
  public ResourceFootprint previewResourceFootprint(Geometry geometry, UserScope scope) {
    var preview = client.withScope(scope).post(
        ServicesAPI.RESOURCES.RESOURCE_CATALOG + ServicesAPI.RESOURCES.RESOURCE_CATALOG_GEOMETRY,
        Map.of("encoding", geometry.encode()), ResourceGeometry.Preview.class);
    return preview == null ? null : preview.space();
  }

  @Override
  public Resource prepareResourcePublication(String resourceUrn, String targetServiceName, UserScope scope) {
    return client.withScope(scope).get(ServicesAPI.RESOURCES.PREPARE_RESOURCE_PUBLICATION,
        Resource.class, "urn", resourceUrn, "targetServiceName", targetServiceName);
  }

  @Override
  public Resource prepareResourcePublication(
      String resourceUrn, String targetServiceName, PublicationCoordinates coordinates, UserScope scope) {
    return client.withScope(scope).post(ServicesAPI.RESOURCES.PREPARE_RESOURCE_PUBLICATION,
        coordinates, Resource.class, "urn", resourceUrn, "targetServiceName", targetServiceName);
  }

  @Override
  public boolean markPublished(
      String resourceUrn,
      String authoritativeServiceId,
      String authoritativeResourceUrn,
      UserScope scope) {
    return Boolean.TRUE.equals(
        client
            .withScope(scope)
            .put(
                ServicesAPI.RESOURCES.MARK_PUBLISHED,
                Map.of("authoritativeResourceUrn", authoritativeResourceUrn),
                Boolean.class,
                "urn",
                resourceUrn,
                "serviceId",
                authoritativeServiceId));
  }

  @Override
  public org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.LocalSource
      twinSource(org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.SourceRequest request,
          UserScope scope) {
    return client.withScope(scope).post(
        org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.LOCAL_SOURCE, request,
        org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.LocalSource.class);
  }

  @Override
  public org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior retrieveProjectApplication(
      String project, String urn, UserScope scope) {
    return client.withScope(scope).get(
        org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.SOURCE_APPLICATION,
        org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior.class, "project", project, "urn", urn);
  }

  @Override
  public org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder.Preview previewTwinProject(
      org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder.Request request, UserScope scope) {
    if (!isLocal()) throw new IllegalArgumentException("Select a local Resources service.");
    return client.withScope(scope).post(
        org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder.PREVIEW, request,
        org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder.Preview.class);
  }

  @Override
  public org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder.Created createTwinProject(
      org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder.Create request, UserScope scope) {
    if (!isLocal()) throw new IllegalArgumentException("Select a local Resources service.");
    return client.withScope(scope).post(
        org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder.CREATE, request,
        org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder.Created.class);
  }

  @Override
  public org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.LocalSource
      localTwinSource(String folder, boolean revisionOnly, UserScope scope) {
    if (!isLocal()) throw new IllegalArgumentException("Select a local Resources service.");
    return twinSource(new org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.SourceRequest(
        folder, revisionOnly), scope);
  }

  @Override
  public <T extends KlabAsset> T retrieve(String urn, Class<T> assetClass, UserScope scope) {

    // ensure caches are used
    if (KimConcept.class.isAssignableFrom(assetClass)) {
      return (T) resolveConceptInternal(urn);
    } else if (KimObservable.class.isAssignableFrom(assetClass)) {
      return (T) resolveObservableInternal(urn);
    }

    return client
        .withResourceSupplierScope(scope)
        .get(
            urn.contains("/")
                ? ServicesAPI.RESOURCES.RETRIEVE_QUERY
                : ServicesAPI.RESOURCES.RETRIEVE,
            assetClass,
            "urn",
            urn,
            "knowledgeClass",
            KnowledgeClass.classify(assetClass));
  }

  @Override
  public org.integratedmodelling.klab.api.knowledge.organization.Project.Manifest retrieveProjectManifest(
      String urn, UserScope scope) {
    // Older providers ignore the projection and return the same project with its documents.
    var project = client.withResourceSupplierScope(scope).get(
        urn.contains("/") ? ServicesAPI.RESOURCES.RETRIEVE_QUERY : ServicesAPI.RESOURCES.RETRIEVE,
        org.integratedmodelling.klab.api.knowledge.organization.Project.class,
        "urn", urn, "knowledgeClass", KnowledgeClass.PROJECT, "manifestOnly", true);
    return project != null && java.util.Objects.equals(urn, project.getUrn()) ? project.getManifest() : null;
  }

  @Override
  public List<Worldview> listWorldviewHeaders(UserScope scope) {
    return client.withResourceSupplierScope(scope).getCollection(ServicesAPI.RESOURCES.LIST,
        Worldview.class, "knowledgeClass", KnowledgeClass.WORLDVIEW, "worldviewHeaders", true);
  }

  @Override
  public <T extends KlabAsset> List<T> list(Class<T> assetClass, UserScope scope) {
    // User requests never share a representation. Legacy providers ignore the
    // opt-in parameter and simply return the full list on every request.
    if (assetClass == Worldview.class && scope == null)
      return client.withResourceSupplierScope(null).revalidateCollection(
          worldviewPoll, ServicesAPI.RESOURCES.LIST, assetClass,
          "knowledgeClass", KnowledgeClass.WORLDVIEW, "worldviewPoll", true);
    return client
        .withResourceSupplierScope(scope)
        .getCollection(
            ServicesAPI.RESOURCES.LIST,
            assetClass,
            "knowledgeClass",
            KnowledgeClass.classify(assetClass));
  }

  @Override
  public org.integratedmodelling.klab.api.services.resources.MappingProjection readMapping(
      org.integratedmodelling.klab.api.services.resources.MappingProjection.Request request, Scope scope) {
    return client.withResourceSupplierScope(scope)
        .post(ServicesAPI.RESOURCES.READ_MAPPING, request, org.integratedmodelling.klab.api.services.resources.MappingProjection.class);
  }

  @Override
  public org.integratedmodelling.klab.api.services.resources.FeatureProjection readFeatures(
      org.integratedmodelling.klab.api.services.resources.FeatureProjection.Request request, Scope scope) {
    return client.withResourceSupplierScope(scope)
        .post(ServicesAPI.RESOURCES.READ_FEATURES, request, org.integratedmodelling.klab.api.services.resources.FeatureProjection.class);
  }

  @Override
  public Resource contextualizeResource(Resource resource, Geometry geometry, Scope scope) {

    var request = new ResourceContextualizationRequest();

    request.setUrn(resource.getUrn());
    request.setGeometry(geometry.encode());

    return client
        .withResourceSupplierScope(scope)
        .post(ServicesAPI.RESOURCES.CONTEXTUALIZE_RESOURCE, request, ResourceImpl.class);
  }

  @Override
  public KimConcept declareConcept(String definition) {
    if (!useCaches) {
      return resolveConceptInternal(removeExcessParentheses(definition));
    }
    try {
      return concepts.get(removeExcessParentheses(definition));
    } catch (ExecutionException e) {
      Logging.INSTANCE.warn("invalid concept definition: " + definition);
    }
    return null;
  }

  @Override
  public KimObservable declareObservable(String definition) {
    if (!useCaches) {
      return resolveObservableInternal(removeExcessParentheses(definition));
    }
    try {
      return observables.get(removeExcessParentheses(definition));
    } catch (ExecutionException e) {
      Logging.INSTANCE.warn("invalid observable definition: " + definition);
    }
    return null;
  }

  private String removeExcessParentheses(String definition) {
    return org.integratedmodelling.common.utils.SemanticSyntax.stripOuterParentheses(definition);
  }

  // TODO CACHE
  public KimObservable resolveObservableInternal(String definition) {
    return client.post(
        ServicesAPI.RESOURCES.PARSE_ASSET,
        definition,
        KimObservable.class,
        "assetClass",
        KlabAsset.KnowledgeClass.OBSERVABLE);
  }

  public KimConcept resolveConceptInternal(String definition) {
    return client.post(
        ServicesAPI.RESOURCES.PARSE_ASSET,
        definition,
        KimConcept.class,
        "assetClass",
        KnowledgeClass.CONCEPT);
  }

  @Override
  public CompletableFuture<Data> contextualize(
      Resource contextualizedResource,
      Observation observation,
      Geometry geometry,
      Scheduler.Event event,
      @Nullable Data data,
      Scope scope) {

    var period = event == null ? null : event.getTime();
    DataRequest request =
        DataRequest.newBuilder()
            .setInputData(data instanceof BaseDataImpl data1 ? data1.asInstance() : null)
            .setObservable(observation.getObservable().getUrn())
            .setGeometry(geometry.encode())
            .setResourceUrns(List.of(contextualizedResource.getUrn()))
            .setStartTime(period == null || period.getStart() == null ? 0 : period.getStart().getMilliseconds())
            .setEndTime(period == null || period.getEnd() == null ? 0 : period.getEnd().getMilliseconds())
            .build();

    var transport = client.withScope(scope);
    var binding = contextualizedResource.getMetadata() == null ? null
        : contextualizedResource.getMetadata().get(org.integratedmodelling.common.knowledge.ResourceTime.BINDING);
    // Keep the scanner shard as the numeric destination. Only linked adapters need the
    // full spatial request to share one auxiliary read across remote partitions.
    String region = null;
    if (contextualizedResource.getMetadata() != null
        && Boolean.TRUE.equals(contextualizedResource.getMetadata().get(org.integratedmodelling.klab.api.services.resources.FeatureProjection.LINKED))
        && observation.getGeometry() != null && geometry != observation.getGeometry()) {
      var space = observation.getGeometry().dimension(Geometry.Dimension.Type.SPACE);
      if (space != null) {
        var encoding = space.encode();
        var shard = geometry.dimension(Geometry.Dimension.Type.SPACE);
        if (shard != null && encoding.length() <= 3000 && !encoding.equals(shard.encode())) {
          var bytes = encoding.getBytes(java.nio.charset.StandardCharsets.UTF_8);
          if (bytes.length <= 3000) region = java.util.Base64.getUrlEncoder().encodeToString(bytes);
        }
      }
    }
    String token = binding instanceof String value ? value : null;
    return region == null ? transport.postData(request, token) : transport.postData(request, token, region);
  }

  @Override
  public Future<ResourceSet> importResource(Resource resource, UserScope scope) {
    if (!isLocal()) {
      return java.util.concurrent.CompletableFuture.completedFuture(
          ResourceSet.empty(Notification.error("Create the first resource version on a local Resources service")));
    }
    return java.util.concurrent.CompletableFuture.supplyAsync(() -> {
      var results = submit(resource, SubmissionMode.CREATE_OR_UPDATE, scope);
      return results.isEmpty() ? ResourceSet.empty(Notification.error("The service did not create a resource"))
          : results.getFirst();
    });
  }

  @Override
  public <T extends KlabAsset> T parseAsset(URL url, Class<T> assetClass, UserScope scope) {
    var content = Utils.URLs.readUrlContents(url);
    return client
        .withScope(scope)
        .post(
            ServicesAPI.RESOURCES.PARSE_ASSET,
            content,
            assetClass,
            "assetClass",
            KlabAsset.KnowledgeClass.classify(assetClass));
  }

  @Override
  public GitHubShare.Result shareOnGitHub(
      String projectName, GitHubShare.Request request, UserScope scope) {
    var result = client.withScope(scope).postRequired(
        ServicesAPI.RESOURCES.SHARE_GITHUB, request, GitHubShare.Result.class, "urn", projectName);
    if (request.action() == GitHubShare.Action.CREATE) invalidateCaches();
    return result;
  }

  @Override
  public List<ResourceSet> manageRepository(
      String projectName, RepositoryState.Operation operation, String... arguments) {
    ProjectRequest request = new ProjectRequest();
    request.setOperation(operation);
    if (arguments != null) {
      for (String argument : arguments) {
        request.getParameters().add(argument);
      }
    }
    var ret =
        client.postCollectionOrThrow(
            ServicesAPI.RESOURCES.MANAGE_PROJECT, request, ResourceSet.class, "urn", projectName);

    invalidateCaches();

    return ret;
  }

  @Override
  public List<ResourceSet> manageRepository(
      String projectName,
      RepositoryState.Operation operation,
      UserScope scope,
      String credentialId,
      String... arguments) {
    var request = new ProjectRequest();
    request.setOperation(operation);
    request.setCredentialId(credentialId);
    request.setParameters(
        arguments == null ? java.util.List.of() : java.util.Arrays.asList(arguments));
    var result =
        client
            .withScope(scope)
            .postCollectionOrThrow(
                ServicesAPI.RESOURCES.MANAGE_PROJECT,
                request,
                ResourceSet.class,
                "urn",
                projectName);
    invalidateCaches();
    return result;
  }

  @Override
  public CompletableFuture<Resource> publishObservation(
      Observation observation, ContextScope scope) {
    return null;
  }

  @Override
  public boolean lockProject(String urn, UserScope scope) {
    return client
        .withScope(scope)
        .get(ServicesAPI.RESOURCES.LOCK_PROJECT, Boolean.class, "urn", urn);
  }

  @Override
  public boolean unlockProject(String urn, UserScope scope) {
    return client
        .withScope(scope)
        .get(ServicesAPI.RESOURCES.UNLOCK_PROJECT, Boolean.class, "urn", urn);
  }

  @Override
  public ProjectEditingLock projectEditingLock(ProjectLockRequest request, UserScope scope) {
    return client.withScope(scope)
        .post(ServicesAPI.RESOURCES.PROJECT_EDIT_LOCK, request, ProjectEditingLock.class);
  }

  private void invalidateCaches() {
    concepts.invalidateAll();
    observables.invalidateAll();
  }
}
