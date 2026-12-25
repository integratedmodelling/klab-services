package org.integratedmodelling.common.services.client;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import org.integratedmodelling.common.authentication.scope.MessagingChannelImpl;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.runtime.actors.AgentImpl;
import org.integratedmodelling.common.services.RuntimeCapabilitiesImpl;
import org.integratedmodelling.common.services.client.digitaltwin.ClientDigitalTwin;
import org.integratedmodelling.common.services.client.runtime.KnowledgeGraphQuery;
import org.integratedmodelling.common.services.client.scope.ClientContextScope;
import org.integratedmodelling.common.services.client.scope.ClientScopeManager;
import org.integratedmodelling.common.services.client.scope.ClientSessionScope;
import org.integratedmodelling.common.services.client.scope.ClientUserScope;
import org.integratedmodelling.common.utils.Utils.Http.Client.RequestFailure;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.actors.Agent;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.configuration.Settings;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.lang.ServiceInfo;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.provenance.Provenance;
import org.integratedmodelling.klab.api.scope.*;
import org.integratedmodelling.klab.api.services.*;
import org.integratedmodelling.klab.api.services.resolver.objects.ResolutionRequest;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.runtime.MessagingChannel;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.objects.ContextInfo;
import org.integratedmodelling.klab.api.services.runtime.objects.ObservationExportRequest;
import org.integratedmodelling.klab.api.services.runtime.objects.ScopeRequest;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinLinkPolicy;
import org.integratedmodelling.klab.api.services.runtime.objects.Coordination;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceValues;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment;
import org.integratedmodelling.klab.api.utils.Utils;
import org.integratedmodelling.klab.rest.AgentInstantiationRequest;

public class RuntimeClient extends BaseServiceClient
    implements RuntimeService, RuntimeService.Admin {

  private Capabilities capabilities = null;

  RuntimeClient(
      ServiceClientCatalog.ClientMonitor monitor,
      Scope userScope,
      Settings settings,
      BiConsumer<KlabService.ServiceStatus, Boolean>... statusListeners) {
    super(monitor, userScope, settings, statusListeners);
  }

  /** Bind a fresh client to the same monitored endpoint. */
  public RuntimeClient forScope(Scope scope) {
    return new RuntimeClient(serviceMonitor(), scope, null);
  }

  public TwinDeployment.Preview prepareDeployment(String folder, UserScope user) {
    return prepareDeployment(new TwinDeployment.Prepare(folder), user);
  }

  public TwinDeployment.Preview prepareDeployment(TwinDeployment.Prepare request, UserScope user) {
    if (request.kind() == TwinDeployment.SourceKind.FOLDER && !isLocal())
      throw new IllegalArgumentException("Select a local Runtime for a project folder.");
    return client.withScope(user).post(TwinDeployment.PREPARE, request, TwinDeployment.Preview.class);
  }

  public TwinDeployment.Status confirmDeployment(TwinDeployment.Confirm confirmation, UserScope user) {
    return client.withScope(user).post(TwinDeployment.CONFIRM, confirmation, TwinDeployment.Status.class);
  }

  public TwinDeployment.Status deploymentStatus(String id, UserScope user) {
    return client.withScope(user).get(TwinDeployment.STATUS, TwinDeployment.Status.class, "id", id);
  }

  @Override
  public InputStream exportObservation(
      Observation observation, String mediaType,
      Parameters<String> parameters,
      ContextScope scope) {
    if (observation == null || observation.isEmpty()
        || observation.getId() < Observation.QUERY_ID)
      throw new IllegalArgumentException("An existing observation or query result is required");
    if (observation.getId() > 0)
      return RuntimeService.super.exportObservation(observation, mediaType, parameters, scope);
    var request = new ObservationExportRequest();
    request.setObservation(Observation.forTransport(observation));
    request.setParameters(parameters);
    byte[] bytes = client.withScope(scope).accepting(List.of(mediaType))
        .postRequired(ServicesAPI.EXPORT_OBSERVATION, request, byte[].class);
    return new ByteArrayInputStream(bytes);
  }

  @Override
  public List<Observation> getMembers(Observation collective, ContextScope scope) {
    return client.withScope(scope).postCollectionOrThrow(ServicesAPI.OBSERVATION_MEMBERS,
        Observation.forTransport(collective), Observation.class);
  }

  @Override
  public CompletableFuture<org.integratedmodelling.klab.api.data.table.ObservationTableResult>
      readTable(long observationId, ContextScope scope) {
    return client.withScope(scope).postAsync(ServicesAPI.RUNTIME.READ_TABLE, observationId,
        org.integratedmodelling.klab.api.data.table.ObservationTableResult.class);
  }

  @Override
  public String readValue(org.integratedmodelling.klab.api.data.StorageScan.Point point, ContextScope scope) {
    return client.withScope(scope).post(ServicesAPI.RUNTIME.READ_VALUE, point, String.class);
  }

  @Override
  public Data.ShardingStrategy getDefaultShardingStrategy(
      Observation observation, ContextScope scope) {
    return client
        .withScope(scope)
        .post(
            ServicesAPI.RUNTIME.GET_SHARDING_STRATEGY,
            Observation.forTransport(observation),
            Data.ShardingStrategy.class);
  }

  @Override
  public CompletableFuture<Observation> submit(Observation observation, ContextScope requestedScope) {
    if (observation != null) org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard.requireExecutable(observation.getObservable());

    if (observation.getId() > 0) {
      return CompletableFuture.completedFuture(observation);
    }

    var scope = org.integratedmodelling.common.runtime.ObserverSubmissionPolicy.apply(
        requestedScope,
        requestedScope instanceof ClientContextScope clientScope && clientScope.getEngine() != null
            ? clientScope.getEngine().getSettings() : null);

    ResolutionRequest resolutionRequest = new ResolutionRequest();
    resolutionRequest.setObservation(Observation.forTransport(observation));
    if (TwinComposition.isProjection(scope.getId())) {
      if (observation.getMetadata()==null || !(observation.getMetadata().get(SourceValues.CALCULATION) instanceof String))
        return CompletableFuture.failedFuture(new UnsupportedOperationException("The composed twin requires a named scientific output"));
      resolutionRequest.setResolutionConstraints(scope.getResolutionConstraints().stream()
          .filter(c -> c.getType()!=ResolutionConstraint.Type.Provenance).map(ResolverClient::forTransport).toList());
      // The response contains a protected publication. Deliver it directly under the authenticated C scope.
      return CompletableFuture.supplyAsync(() -> {
        var result=client.withScope(scope).postWithStatus(ServicesAPI.RUNTIME.COMPOSITION_OBSERVATION,resolutionRequest,
            org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl.class);
        if (result==null || result.getId()<=0 || !(scope.getId()+"."+result.getId()).equals(result.getUrn())
            || result.getObservable()==null || !observation.getObservable().getUrn().equals(result.getObservable().getUrn())
            || result.getStorageRevision()==null || !result.getStorageRevision().matches("[0-9a-f]{64}"))
          throw new IllegalStateException("The Runtime did not return the submitted composition observation");
        return result;
      }, Thread::startVirtualThread);
    }
    if (observation.getId() != Observation.QUERY_ID)
      resolutionRequest.setAgentName(Objects.requireNonNull(Provenance.getAgent(scope)).getName());
    resolutionRequest.setResolutionConstraints(
        scope.getResolutionConstraints().stream().map(ResolverClient::forTransport).toList());
    var submission =
        client
        .withScope(scope)
        .postAsync(ServicesAPI.RUNTIME.SUBMIT_OBSERVATION, resolutionRequest, Observation.class);
    return receiveSubmission(submission, resolutionRequest.getObservation(), scope);
  }

  private CompletableFuture<Observation> receiveSubmission(CompletableFuture<Observation> submission,
      Observation requested, ContextScope scope) {
    if (submission
        instanceof org.integratedmodelling.common.utils.Utils.Http.PollingFuture<Observation>
            pollingFuture) {
      submission.whenComplete((resolved, failure) -> {
        org.integratedmodelling.common.runtime.SubmissionDiagnostics.result(
            failure == null ? "client.received" : "client.exception", scope, requested, resolved,
            pollingFuture.getJobId(), failure);
      });
      return pollingFuture.transformResult(resolved -> synchronizeSubmission(resolved, scope));
    }
    submission.whenComplete((resolved, failure) -> {
      org.integratedmodelling.common.runtime.SubmissionDiagnostics.result(
          failure == null ? "client.received" : "client.exception", scope, requested, resolved, null, failure);
    });
    return submission.thenApply(resolved -> synchronizeSubmission(resolved, scope));
  }

  @Override
  public Observation updateObserverGeometry(
      org.integratedmodelling.klab.api.services.runtime.objects.ObserverGeometryUpdate update,
      ContextScope scope) {
    update.validate();
    var observation = client.withScope(scope).post(
        ServicesAPI.RUNTIME.UPDATE_OBSERVER_GEOMETRY, update, Observation.class);
    if (observation != null && scope.getDigitalTwin() instanceof ClientDigitalTwin twin) {
      twin.ingest(org.integratedmodelling.klab.api.services.runtime.Message.create(scope,
          org.integratedmodelling.klab.api.services.runtime.Message.MessageClass.DigitalTwin,
          org.integratedmodelling.klab.api.services.runtime.Message.MessageType.ObserverGeometryChanged,
          observation));
    }
    return observation;
  }

  @Override
  public CompletableFuture<org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection>
      resolveMemberQualities(org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityRequest request,
          ContextScope scope) {
    request.validate();
    var transported=new org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityRequest(
        request.container(),request.members(),request.quality(),
        Objects.requireNonNull(Provenance.getAgent(scope)).getName(),
        scope.getResolutionConstraints().stream().map(ResolverClient::forTransport).toList());
    return client.withScope(scope).postAsync(ServicesAPI.RUNTIME.MEMBER_QUALITIES, transported,
        org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection.class);
  }

  @Override public boolean supportsMemberQualityInput(org.integratedmodelling.klab.api.lang.ServiceCall call,
      String port,ContextScope scope) {
    return Boolean.TRUE.equals(client.withScope(scope).post(ServicesAPI.RUNTIME.MEMBER_QUALITY_CONSUMER,
        new org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityConsumerRequest(call,port),Boolean.class));
  }

  @Override public org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityConsumerInspection
      inspectMemberQualityInputs(org.integratedmodelling.klab.api.lang.ServiceCall call,Scope scope) {
    var result=client.withScope(scope).post(ServicesAPI.RUNTIME.MEMBER_QUALITY_INPUTS,call,
        org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityConsumerInspection.class);
    return result==null ? org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityConsumerInspection.unavailable() : result;
  }

  @Override
  public org.integratedmodelling.klab.api.services.runtime.objects.ObserverGeometryView getObserverGeometry(
      long observerId, ContextScope scope) {
    return client.withScope(scope).get(ServicesAPI.RUNTIME.GET_OBSERVER_GEOMETRY,
        org.integratedmodelling.klab.api.services.runtime.objects.ObserverGeometryView.class, "id", observerId);
  }

  private Observation synchronizeSubmission(Observation resolved, ContextScope scope) {
    // Query responses and provisional observations have no persisted commit to ingest.
    if (resolved == null || resolved.getId() <= 0) {
      return resolved;
    }
    /*
     * The HTTP completion and the ObservationSubmissionFinished event race each other. Ingest the
     * returned observation before exposing it to callers so its Commit is attached regardless of
     * which transport wins. Event ingestion is idempotent by commit ID and will either do the work
     * first or become a no-op.
     */
    try {
      if (scope.getDigitalTwin() instanceof ClientDigitalTwin clientDigitalTwin) {
        clientDigitalTwin.getKnowledgeGraph().ingest(resolved);
      }
    } catch (Throwable failure) {
      // Commit synchronization is auxiliary: never turn a successful observation submission into
      // a failed future because its visualization delta was unavailable.
      scope.warn("Cannot synchronize the submission commit", failure);
    }
    return resolved;
  }

  @Override
  public org.integratedmodelling.klab.api.digitaltwin.GridAlignment configureGrid(String definitionUrn, ContextScope scope) {
    var alignment = client.withScope(scope).post(ServicesAPI.RUNTIME.CONFIGURE_GRID,
        java.util.Map.of("definitionUrn", definitionUrn), org.integratedmodelling.klab.api.digitaltwin.GridAlignment.class);
    if (alignment == null) throw new IllegalStateException("Runtime did not return a grid alignment");
    scope.getData().put(org.integratedmodelling.klab.api.digitaltwin.GridAlignment.SCOPE_KEY, alignment);
    if (scope.getConfiguration() instanceof org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl configuration)
      configuration.setGridAlignment(alignment);
    return alignment;
  }

  @Override
  public Observation register(Observation observation, ContextScope scope) {

    if (observation.getId() > 0 || observation.getId() < Observation.UNASSIGNED_ID) {
      return observation;
    }
    return client
        .withScope(scope)
        .post(
            ServicesAPI.RUNTIME.REGISTER_OBSERVATION,
            Observation.forTransport(observation),
            Observation.class);
  }

  @Override
  public String exportDataflow(ContextScope scope) {
    return client.withScope(scope).get(ServicesAPI.RUNTIME.EXPORT_DATAFLOW, String.class);
  }

  @Override
  public org.integratedmodelling.klab.api.services.runtime.DataflowExport exportDataflowSnapshot(
      ContextScope scope) {
    return client.withScope(scope).get(ServicesAPI.RUNTIME.EXPORT_DATAFLOW_SNAPSHOT,
        org.integratedmodelling.klab.api.services.runtime.DataflowExport.class);
  }

  @Override
  public Agent getContextAgent(ContextScope scope) {
    var current = client.withScope(scope).get(ServicesAPI.RUNTIME.GET_CONTEXT_AGENT, AgentImpl.class);
    return connectBoundAgent(0, current, scope);
  }

  @Override
  public Agent getObservationAgent(long observationId, ContextScope scope) {
    var current = client.withScope(scope).get(ServicesAPI.RUNTIME.GET_OBSERVATION_AGENT,
        AgentImpl.class, "id", observationId);
    return connectBoundAgent(observationId, current, scope);
  }

  private Agent connectBoundAgent(long observationId, AgentImpl current, ContextScope scope) {
    if (scope instanceof ClientContextScope context) return context.connectObservationAgent(observationId, current);
    if (current != null && current.isMessagingConnected()) current.connect(scope);
    return current;
  }

  @Override
  public Agent createAgent(
      KActorsBehavior behavior,
      String suggestedAgentName,
      Collection<RuntimeAgent.CompilationOptions> options,
      UserScope scope) {
    var requestedOptions =
        options == null
            ? java.util.Set.<RuntimeAgent.CompilationOptions>of()
            : java.util.Set.copyOf(options);
    var request = new AgentInstantiationRequest();
    request.setBehavior(behavior);
    request.setCompileOnly(
        requestedOptions.contains(RuntimeAgent.CompilationOptions.DO_NOT_COMPILE_JAVA));
    request.setReportJavaCode(
        requestedOptions.contains(RuntimeAgent.CompilationOptions.INCLUDE_JAVA_CODE));
    request.setDoNotStart(requestedOptions.contains(RuntimeAgent.CompilationOptions.DO_NOT_START));
    request.setDoNotBindObservation(
        requestedOptions.contains(RuntimeAgent.CompilationOptions.DO_NOT_BIND_OBSERVATION));
    request.setDoNotBindSession(
        requestedOptions.contains(RuntimeAgent.CompilationOptions.DO_NOT_BIND_SESSION));
    request.setSuggestedName(suggestedAgentName);
    if (!request.isDoNotBindObservation() && scope instanceof ContextScope contextScope
        && (behavior.getBehaviorType() == KActorsBehavior.Type.TASK || behavior.getBehaviorType() == KActorsBehavior.Type.BEHAVIOR)) {
      var focused = contextScope.getContextObservation();
      if (focused != null && focused.getId() > 0) request.setObservationId(focused.getId());
    }

    var agent =
        client
            .withScope(scope)
            .withHeader(
                ServicesAPI.MESSAGING_QUEUES_HEADER,
                Utils.Strings.join(scope.defaultQueues(), ", "))
            .post(ServicesAPI.RUNTIME.INSTANTIATE_AGENT, request, AgentImpl.class);
    boolean usesAgentSession =
        !requestedOptions.contains(RuntimeAgent.CompilationOptions.DO_NOT_COMPILE_JAVA)
            && (behavior.getBehaviorType() == KActorsBehavior.Type.SCRIPT
                || behavior.getBehaviorType() == KActorsBehavior.Type.APP
                || behavior.getBehaviorType() == KActorsBehavior.Type.UNITTEST);
    if (agent != null && agent.getUrn() != null && usesAgentSession) {
      if (agent.isMessagingConnected() && agent.getScopeId() != null) {
        connectAgentSession(agent, scope);
      } else {
        agent
            .getNotifications()
            .add(
                Notification.info(
                    "Agent messaging is disabled because its dedicated session is not connected"));
      }
    } else if (agent != null
        && agent.getUrn() != null
        && scope instanceof MessagingChannel channel) {
      agent.connect(channel);
    } else if (agent != null && agent.getUrn() != null) {
      agent
          .getNotifications()
          .add(
              Notification.info(
                  "Agent messaging is disabled because its creating scope is not connected"));
    }
    return agent;
  }

  private void connectAgentSession(AgentImpl agent, UserScope requestScope) {
    ClientUserScope userScope =
        requestScope.getType() == Scope.Type.USER
                && requestScope instanceof ClientUserScope clientUser
            ? clientUser
            : requestScope.getParentScope(Scope.Type.USER, ClientUserScope.class);
    var federation = Klab.INSTANCE.getFederationData(requestScope.getUser());
    if (userScope == null || federation == null) {
      agent
          .getNotifications()
          .add(
              Notification.info(
                  "Agent messaging is disabled because no client federation is available"));
      return;
    }

    var agentSession =
        new ClientSessionScope(userScope, agent.getName(), this).withId(agent.getScopeId());
    var queues =
        getQueuesFromHeader(
            agentSession, client.getResponseHeader(ServicesAPI.MESSAGING_QUEUES_HEADER));
    agentSession.setupMessaging(federation, agent.getScopeId(), queues);
    ClientScopeManager.INSTANCE.register(agentSession);
    agent.connectOwned(agentSession, agentSession::closePeer);
  }

  @Override
  public Capabilities capabilities(Scope scope) {
    return capabilities == null
        ? getCapabilities(scope, RuntimeCapabilitiesImpl.class)
        : capabilities;
  }

  @Override
  public List<ContextInfo> getContextInfo(Scope scope) {
    return client
        .withScope(scope)
        .getCollectionOrThrow(ServicesAPI.RUNTIME.GET_CONTEXT_INFO, ContextInfo.class);
  }

  @Override
  public SourceExport.Reply exportSource(SourceExport.Request request, UserScope caller) {
    if (caller == null || caller.getType() != Scope.Type.USER || caller.getUser() == null
        || request == null || !request.source().runtimeId().equals(serviceId()))
      throw new IllegalArgumentException("Submit the export to the source Runtime as the requesting user");
    var reply = client.withScope(caller).postWithStatus(
        ServicesAPI.RUNTIME.SOURCE_EXPORT, request, SourceExport.Reply.class);
    if (reply == null || reply.version() != request.version()
        || !request.source().identifies(reply.runtimeId(), reply.contextId())
        || request.generation() != null && !request.generation().equals(reply.generation()))
      throw new IllegalStateException("The response belongs to a different source or generation");
    return reply;
  }

  @Override
  public TwinComposition.Activated composeContexts(TwinComposition request, UserScope caller) {
    if (request == null || caller == null || caller.getType() != Scope.Type.USER
        || caller.getUser() == null || !request.hostId().equals(serviceId()))
      throw new IllegalArgumentException("Submit composition to the selected coordinator as the requesting user");
    try {
      return client.withScope(caller).postWithStatus(
          ServicesAPI.RUNTIME.COMPOSE_CONTEXTS, request, TwinComposition.Activated.class);
    } catch (RequestFailure failure) {
      if (failure.getStatus() == 501)
        throw new UnsupportedOperationException("The hosting Runtime does not support federated twin activation", failure);
      var detail = failure.getStatus() == 0 ? " during transport" : " with HTTP " + failure.getStatus();
      throw new RequestFailure(failure.getStatus(),
          "Twin composition request " + request.requestId() + " failed" + detail, failure);
    }
  }

  @Override public TwinLinkPolicy twinLinks(String id, UserScope owner) {
    var policy = client.withScope(owner).get(ServicesAPI.RUNTIME.TWIN_LINKS,TwinLinkPolicy.class,"id",id);
    if (policy==null) throw new IllegalStateException("Cannot verify twin link policy");
    return policy;
  }

  @Override public TwinLinkPolicy setTwinLinks(String id,TwinLinkPolicy policy,UserScope owner) {
    var installed = client.withScope(owner).postWithStatus(
        ServicesAPI.RUNTIME.TWIN_LINKS,policy,TwinLinkPolicy.class,"id",id);
    if (installed==null || !installed.rules().equals(policy.rules()) || installed.revision()==0
        || installed.revision()<policy.revision() || installed.revision()>policy.revision()+1)
      throw new IllegalStateException("Cannot verify updated twin link policy");
    return installed;
  }

  @Override public TwinComposition.Outcome compositionOutcome(java.util.UUID requestId, UserScope caller) {
    var outcome = client.withScope(caller).get(ServicesAPI.RUNTIME.COMPOSITION_OUTCOME,
        TwinComposition.Outcome.class, "id", requestId.toString());
    if (outcome == null || !requestId.equals(outcome.requestId()))
      throw new IllegalStateException("Could not verify the composition outcome");
    return outcome;
  }

  @Override public org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.Window readSourceValues(
      org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.Request request, UserScope caller) {
    if (caller == null || caller.getType() != Scope.Type.USER || !serviceId().equals(request.source().runtimeId()))
      throw new IllegalArgumentException("Submit the value window to its source host as the authenticated user");
    var window = client.withScope(caller).postWithStatus(ServicesAPI.RUNTIME.SOURCE_VALUES,request,
        org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.Window.class);
    return window.verify(request);
  }

  @Override public TwinComposition.Outcome refreshComposition(java.util.UUID requestId, UserScope caller) {
    var outcome = client.withScope(caller).postWithStatus(ServicesAPI.RUNTIME.COMPOSITION_REFRESH,
        Map.of(), TwinComposition.Outcome.class, "id", requestId.toString());
    if (outcome == null || !requestId.equals(outcome.requestId()) || outcome.state() != TwinComposition.State.ACTIVE)
      throw new IllegalStateException("Could not verify the refreshed composition cut");
    return outcome;
  }
  @Override public TwinComposition.Outcome bindCompositionDelegation(java.util.UUID requestId,java.util.UUID grant,UserScope caller) {
    var outcome = client.withScope(caller).postWithStatus(ServicesAPI.RUNTIME.COMPOSITION_DELEGATION,Map.of("grant",grant),
        TwinComposition.Outcome.class,"id",requestId.toString());
    if (outcome == null || !requestId.equals(outcome.requestId()) || outcome.state() != TwinComposition.State.ACTIVE)
      throw new IllegalStateException("Could not verify the delegated composition cut");
    return outcome;
  }
  @Override public Coordination.Twin enrollCompositionPlacement(java.util.UUID requestId, UserScope caller) {
    var placement = client.withScope(caller).postWithStatus(ServicesAPI.RUNTIME.COMPOSITION_PLACEMENT,
        Map.of(),Coordination.Twin.class,"id",requestId.toString());
    if (placement == null || placement.epoch()!=1 || !serviceId().equals(placement.host())
        || !placement.context().endsWith(TwinComposition.PROJECTION_PREFIX+placement.twin()))
      throw new IllegalStateException("Could not verify the initial placement");
    return placement;
  }
  @Override public TwinComposition.Outcome bindCompositionDependencies(java.util.UUID requestId,TwinDelegation.Binding binding,UserScope caller) {
    var outcome = client.withScope(caller).postWithStatus(ServicesAPI.RUNTIME.COMPOSITION_DELEGATION,
        binding,TwinComposition.Outcome.class,"id",requestId.toString());
    if (outcome==null || !requestId.equals(outcome.requestId()) || outcome.state()!=TwinComposition.State.ACTIVE)
      throw new IllegalStateException("Could not verify the composition dependency manifest");
    return outcome;
  }

  @Override public Coordination.Twin acceptCompositionHandoff(Coordination.Transfer transfer, UserScope caller) {
    var placement = client.withScope(caller).postWithStatus(ServicesAPI.RUNTIME.COMPOSITION_HANDOFF,
        transfer,Coordination.Twin.class);
    if (placement == null || !transfer.twin().equals(placement.twin()) || !serviceId().equals(placement.host())
        || placement.epoch()!=transfer.expectedEpoch()+1
        || !placement.context().endsWith(TwinComposition.PROJECTION_PREFIX+transfer.twin()))
      throw new IllegalStateException("Could not verify the replacement placement");
    return placement;
  }

  @Override public SourceValues.VerifiedInputs verifyCompositionInputs(java.util.UUID requestId, SourceValues.Inputs inputs, UserScope caller) {
    var reply = client.withScope(caller).postWithStatus(ServicesAPI.RUNTIME.COMPOSITION_INPUTS,inputs,
        SourceValues.VerifiedInputs.class,"id",requestId.toString());
    if (reply == null) throw new IllegalStateException("Missing verification reply");
    return reply.verify(inputs);
  }

  @Override public SourceValues.CalculatedWindow calculateCompositionWindow(java.util.UUID request,SourceValues.Calculation calculation,UserScope caller) {
    var result = client.withScope(caller).postWithStatus(ServicesAPI.RUNTIME.COMPOSITION_CALCULATE,calculation,
        SourceValues.CalculatedWindow.class,"id",request.toString());
    if (result==null) throw new IllegalStateException("Missing calculated window");
    return result.verify(calculation);
  }

  @Override public SourceValues.ResultVersion publishCompositionResult(java.util.UUID request,SourceValues.Output output,UserScope caller) {
    var reply=client.withScope(caller).postWithStatus(ServicesAPI.RUNTIME.COMPOSITION_RESULTS,output,SourceValues.ResultVersion.class,
        "id",request.toString());
    if (reply==null || !output.key().equals(reply.key()) || reply.observationId()<=0 || reply.activityId()<=0 || reply.revision()==null)
      throw new IllegalStateException("Missing derived publication");
    return reply;
  }

  @Override public SourceValues.RetainedResult readCompositionResult(java.util.UUID request,SourceValues.ResultLookup lookup,UserScope caller) {
    var reply=client.withScope(caller).postWithStatus(ServicesAPI.RUNTIME.COMPOSITION_READ_RESULT,lookup,SourceValues.RetainedResult.class,
        "id",request.toString());
    if (reply==null) throw new IllegalStateException("Missing derived revision");
    return reply.verify(lookup);
  }

  @Override public org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.Window readCompositionValues(
      java.util.UUID requestId,org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.InProjection window,UserScope caller) {
    return client.withScope(caller).postWithStatus(ServicesAPI.RUNTIME.COMPOSITION_VALUES,window,
        org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.Window.class,"id",requestId.toString()).verify(window);
  }

  @Override public SourceValues.Window readCompositionHistoricalValues(java.util.UUID request,SourceValues.InProjection window,UserScope caller) {
    return client.withScope(caller).postWithStatus(ServicesAPI.RUNTIME.COMPOSITION_PAST_VALUES,window,SourceValues.Window.class,
        "id",request.toString()).verify(window);
  }

  @Override public SourceValues.Evidence readCompositionHistoricalEvidence(java.util.UUID request,SourceValues.ProjectedRevision input,UserScope caller) {
    var receipt = client.withScope(caller).postWithStatus(ServicesAPI.RUNTIME.COMPOSITION_PAST_PROVENANCE,input,SourceValues.Evidence.class,
        "id",request.toString());
    if (receipt==null || receipt.twin()==null || receipt.generation()==null || receipt.observationId()<=0
        || receipt.production()==null || !input.revision().equals(receipt.revision()))
      throw new IllegalStateException("The response belongs to a different historical publication");
    return receipt;
  }
  @Override public org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.Evidence readCompositionEvidence(
      java.util.UUID requestId,org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.ProjectedRevision revision,UserScope caller) {
    var reply = client.withScope(caller).postWithStatus(ServicesAPI.RUNTIME.COMPOSITION_PROVENANCE,revision,
        org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.Evidence.class,"id",requestId.toString());
    if (reply == null || reply.twin() == null || reply.generation() == null || reply.production() == null
        || !revision.revision().equals(reply.revision())) throw new IllegalStateException("Could not verify the source publication");
    return reply;
  }

  @Override
  public void watchComposition(String destination, String source, boolean subscribe, UserScope caller) {
    var request = client.withScope(caller);
    Object[] path = {"id", destination, "composition", source};
    boolean changed = subscribe ? request.put(TwinDeployment.FEDERATED_EVENTS, path)
        : request.delete(TwinDeployment.FEDERATED_EVENTS, path);
    if (!changed) throw new IllegalStateException("Could not confirm composition subscription change");
  }

  @Override public void deleteComposition(java.util.UUID requestId, UserScope caller) {
    if (!client.withScope(caller).delete(ServicesAPI.RUNTIME.COMPOSITION_OUTCOME,"id",requestId.toString()))
      throw new IllegalStateException("Could not confirm composition deletion");
  }

  @Override
  public synchronized ContextScope connectContext(DigitalTwin.Configuration configuration, UserScope userScope) {

    var ret = ClientScopeManager.INSTANCE.getScope(serviceId(), configuration.getId(), userScope.getUser().getUsername(), ClientContextScope.class);
    if (ret != null) {
      if (TwinComposition.isProjection(configuration.getId()) && getConfiguration(configuration.getId(),userScope) == null)
        throw new IllegalStateException("The composed twin is no longer accessible");
      return ret;
    }

    ScopeRequest request = new ScopeRequest();
    request.setConfiguration(configuration);
    var peers = userScope.getServices(KlabService.class);
    boolean local = isLocal();
    for (var peer : peers) {
      if (peer.serviceId() != null && (local || peer.getUrl() != null && !Utils.URLs.isLocalHost(peer.getUrl())))
        request.getServiceIds().add(peer.serviceId());
    }
    var connection = client.withScope(userScope).withHeader(ServicesAPI.SCOPE_ADVERTISEMENT_HEADER, "check");
    var descriptor = connection.post(ServicesAPI.RUNTIME.CONNECT, request, DigitalTwin.Configuration.class);
    if ("required".equals(connection.getResponseHeader(ServicesAPI.SCOPE_ADVERTISEMENT_HEADER))
        && notifyScope(scopeNotification(userScope, peers), userScope)) {
      descriptor = connection.post(ServicesAPI.RUNTIME.CONNECT, request, DigitalTwin.Configuration.class);
    }

    if (descriptor != null) descriptor.getNotifications().forEach(userScope::send);
    if (descriptor != null && !descriptor.isEmpty() && descriptor.getId() != null
        && !descriptor.getId().isBlank()
        && !Utils.Notifications.hasErrors(descriptor.getNotifications())) {

      if (!configuration.getId().equals(descriptor.getId())
          || descriptor.getServiceId() != null && !descriptor.getServiceId().equals(serviceId()))
        throw new IllegalStateException("Runtime returned a descriptor for a different twin");

      var sessionId = Utils.Paths.getLeading(configuration.getId(), '.');
      var sessionScope = ClientScopeManager.INSTANCE.getScope(serviceId(), sessionId, userScope.getUser().getUsername(), ClientSessionScope.class);
      if (sessionScope == null) {
        sessionScope = (ClientSessionScope) userScope.getUserSession(this);
      }

      // Reconnect adopts the same authoritative descriptor as creation.
      ret = new ClientContextScope(sessionScope, this, descriptor);
      ret.setFromConfiguration(descriptor);
      var federation = Klab.INSTANCE.getFederationData(userScope.getUser());
      if (federation != null && ret instanceof MessagingChannelImpl messagingChannel) {
        var queues =
            getQueuesFromHeader(ret, connection.getResponseHeader(ServicesAPI.MESSAGING_QUEUES_HEADER));
        if (queues == null) {
          // TODO error recovery
          Logging.INSTANCE.error("no queues found in messaging header");
        }
        messagingChannel.setupMessaging(federation, ret.getId(), queues);
        Logging.INSTANCE.info("Connected to queue for context scope " + ret.getId());
      }
      try {
        ClientScopeManager.INSTANCE.register(ret);
      } catch (RuntimeException failure) {
        ret.closePeer();
        throw failure;
      }
      return ret;
    }

    return null;
  }

  @Override
  public DigitalTwin.Configuration getConfiguration(String scopeId, UserScope scope) {
    return getConfiguration(scopeId, scope, null);
  }

  public DigitalTwin.Configuration getConfiguration(String scopeId, UserScope scope, String deploymentAccess) {
    var request = client.withScope(scope);
    if (deploymentAccess != null) request = request.withHeader(ServicesAPI.DEPLOYMENT_ACCESS_HEADER, deploymentAccess);
    return request.get(
            ServicesAPI.RUNTIME.GET_DIGITAL_TWIN_CONFIGURATION,
            DigitalTwin.Configuration.class,
            "id",
            scopeId);
  }

  @Override
  public boolean releaseSession(SessionScope scope) {
    try {
      return client.withScope(scope).get(ServicesAPI.RELEASE_SESSION, Boolean.class);
    } catch (Throwable t) {
      // just return false
    }
    return false;
  }

  @Override
  public boolean releaseContext(ContextScope scope) {
    try {
      return client.withScope(scope).get(ServicesAPI.RELEASE_CONTEXT, Boolean.class);
    } catch (Throwable t) {
      // just return false
    }
    return false;
  }

  //  @Override
  //  public GraphModel.KnowledgeGraph retrieveSubgraph(
  //      long focalNodeId,
  //      int depth,
  //      Collection<Long> requiredNodes,
  //      Collection<RuntimeAsset.Type> acceptedTypes,
  //      Collection<GraphModel.Relationship> acceptedRelationships,
  //      GraphModel.KnowledgeGraph.Detail detail,
  //      ContextScope scope) {
  //    return client
  //        .withScope(scope)
  //        .get(
  //            ServicesAPI.RUNTIME.RETRIEVE_SUBGRAPH,
  //            GraphModel.KnowledgeGraph.class,
  //            "focus",
  //            focalNodeId,
  //            "depth",
  //            depth,
  //            "detail",
  //            detail,
  //            "links",
  //            (acceptedRelationships == null || acceptedRelationships.isEmpty()
  //                ? "all"
  //                : Utils.Strings.join(acceptedRelationships, ",")),
  //            "types",
  //            (acceptedTypes == null || acceptedTypes.isEmpty()
  //                ? "all"
  //                : Utils.Strings.join(acceptedTypes, ",")),
  //            "include",
  //            (requiredNodes == null || requiredNodes.isEmpty()
  //                ? "none"
  //                : Utils.Strings.join(requiredNodes, ",")));
  //  }

  @SuppressWarnings("unchecked")
  @Override
  public <T extends RuntimeAsset> List<T> queryKnowledgeGraph(
      KnowledgeGraph.Query<T> knowledgeGraphQuery, Scope scope) {
    if (knowledgeGraphQuery instanceof KnowledgeGraphQuery<T> knowledgeGraphQuery1) {
      if (knowledgeGraphQuery1.getResultType() == null) {
        throw new KnowledgeGraph.QueryException(KnowledgeGraph.QueryException.Code.INVALID_QUERY,
            "Missing query result type");
      }
      try {
      return (List<T>)
          client
              .withScope(scope)
              .postCollectionOrThrow(
                  ServicesAPI.RUNTIME.QUERY,
                  knowledgeGraphQuery,
                  knowledgeGraphQuery1.getResultType().getAssetClass());
      } catch (org.integratedmodelling.common.utils.Utils.Http.Client.RequestFailure failure) {
        var code = switch (failure.getStatus()) {
          case 400 -> KnowledgeGraph.QueryException.Code.INVALID_QUERY;
          case 422 -> KnowledgeGraph.QueryException.Code.UNSUPPORTED_QUERY;
          case 401, 403 -> KnowledgeGraph.QueryException.Code.ACCESS_DENIED;
          case 0, 502, 503, 504 -> KnowledgeGraph.QueryException.Code.BACKEND_UNAVAILABLE;
          default -> KnowledgeGraph.QueryException.Code.EXECUTION_FAILED;
        };
        throw new KnowledgeGraph.QueryException(code,
            "Knowledge graph request failed (HTTP " + failure.getStatus() + "): " + failure.getMessage(), failure);
      }
    }
    throw new KlabIllegalStateException("Knowledge graph query using unexpected implementation");
  }

  @Override
  public ResourceSet resolveContextualizables(
      List<Contextualizable> contextualizables, ContextScope scope) {

    if (contextualizables.isEmpty()) {
      return new ResourceSet();
    }

    /**
     * Only send over those that will need resolution at the runtime side. No need to send a lookup
     * table or classification asset.
     */
    List<Contextualizable> request =
        contextualizables.stream()
            .filter(
                contextualizable ->
                    !contextualizable.getResourceUrns().isEmpty()
                        || contextualizable.getServiceCall() != null)
            .toList();

    var ret =
        client
            .withScope(scope)
            .post(ServicesAPI.RUNTIME.RESOLVE_CONTEXTUALIZERS, request, ResourceSet.class);
    if (ret == null) {
      var message =
          "Runtime service "
              + serviceName()
              + " returned no contextualizer resolution; its API may be out of date";
      scope.error(message);
      return ResourceSet.empty(Notification.error(message));
    }
    return ret;
  }

  @Override
  public void submitContextualizationResult(
      ContextualizationScope scope, ContextScope contextScope, Activity.Outcome outcome) {
    throw new KlabIllegalStateException(
        "Submission of contextualization results should never be called on a client");
  }

  @Override
  public Map<String, String> getExceptionTestcases(Scope scope, boolean deleteExisting) {
    return Map.of();
  }

  @Override
  public KnowledgeGraph.Commit getCommit(long commitId, ContextScope scope) {
    return client
        .withScope(scope)
        .get(ServicesAPI.RUNTIME.GET_COMMIT_INFO, KnowledgeGraph.Commit.class, "id", commitId);
  }

  @Override
  public ServiceInfo getServiceInfo(String urn, Scope scope) {
    return client
        .withScope(scope)
        .get(ServicesAPI.RUNTIME.GET_SERVICE_INFO, ServiceInfo.class, "urn", urn);
  }

  public Observation getObservationForAdmission(long id, ContextScope scope) {
    return client.withScope(scope).get(
        ServicesAPI.RUNTIME.RETRIEVE_OBSERVATION_FOR_ADMISSION, Observation.class, "id", id);
  }

  public <T extends RuntimeAsset> T getAsset(long id, Class<T> assetClass, Scope scope) {
    return client
        .withScope(scope)
        .get(ServicesAPI.RUNTIME.RETRIEVE_KNOWLEDGE_GRAPH_ASSET, assetClass, "id", id);
  }

  public <T extends RuntimeAsset> T getAsset(String urn, Class<T> assetClass, Scope scope) {
    return client
        .withScope(scope)
        .get(
            ServicesAPI.RUNTIME.RETRIEVE_KNOWLEDGE_GRAPH_ASSET_BY_URN,
            assetClass,
            "urn",
            urn);
  }

  @Override
  public <T extends java.io.Serializable> T retrieveAsset(
      String urn, Scheduler.Event locator, Class<T> assetClass, Scope scope) {
    if (RuntimeAsset.class.isAssignableFrom(assetClass)) {
      return assetClass.cast(getAsset(urn, assetClass.asSubclass(RuntimeAsset.class), scope));
    }
    return null;
  }

  public Collection<KnowledgeGraph.LinkInfo> getLinkInfo(
      RuntimeAsset asset,
      GraphModel.Relationship.Direction direction,
      ContextScope scope,
      GraphModel.Relationship[] relationship) {
    return client
        .withScope(scope)
        .getCollectionOrThrow(
            ServicesAPI.RUNTIME.RETRIEVE_KNOWLEDGE_GRAPH_LINKS,
            KnowledgeGraph.LinkInfo.class,
            "sourceId",
            asset.getId(),
            "direction",
            direction,
            "types",
            relationship == null || relationship.length == 0
                ? null
                : org.integratedmodelling.common.utils.Utils.Strings.join(
                    Arrays.asList(relationship), ","));
  }

  //  public GraphQLClient graphClient() {
  //    return graphClient;
  //  }
}
