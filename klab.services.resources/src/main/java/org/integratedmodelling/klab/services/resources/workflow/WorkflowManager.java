package org.integratedmodelling.klab.services.resources.workflow;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.integratedmodelling.klab.api.services.resources.workflow.WorkflowBehavior;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.klab.api.services.resources.workflow.impl.FlowImpl;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.ResourcesService.SubmissionMode;
import org.integratedmodelling.klab.api.services.resources.ResourceInfo;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.AuthoringSource;
import org.integratedmodelling.klab.api.services.resources.workflow.Flow;
import org.integratedmodelling.klab.api.services.resources.workflow.Workflow;
import org.integratedmodelling.klab.api.services.resources.workflow.WorkflowParticipant;
import org.integratedmodelling.klab.api.services.resources.workflow.WorkflowRole;
import org.integratedmodelling.klab.api.services.resources.workflow.WorkflowUrns;
import org.integratedmodelling.klab.api.services.resources.workflow.ProposalReview;
import org.integratedmodelling.klab.resources.WorkflowStore;

/**
 * Authorization, validation and aggregate transaction layer for workflows.
 *
 * <p>All mutating methods are synchronized so a read/validate/write cycle is atomic within one
 * resources-service process. The expected revision on transition requests prevents lost updates
 * across clients. Nitrite persists each resulting aggregate in one repository operation.
 */
public class WorkflowManager {
  public static final String RESOURCE_REVIEW = "resource-review";

  public static class ActiveWorkflowException extends KlabIllegalStateException {
    public ActiveWorkflowException() {
      super("This asset already has an active workflow.");
    }
  }

  private static final String WORKFLOW_INDEX = "workflows/index.txt";
  private final WorkflowStore kbox;
  private final WorkflowChanges changes = new WorkflowChanges();

  public WorkflowChanges.Subscription subscribe(String urn, KlabAsset.KnowledgeClass type) {
    return changes.subscribe(urn, type);
  }

  public void resourcePublished(String urn) {
    changes.changed(urn, KlabAsset.KnowledgeClass.RESOURCE);
  }

  private void workflowChanged(Flow flow) {
    changes.changed(flow.getAssetUrn(), flow.getAssetType());
  }

  private WorkflowBehaviorBridge behaviorBridge = new WorkflowBehaviorBridge();

  public void setBehaviorBridge(WorkflowBehaviorBridge bridge) { this.behaviorBridge = Objects.requireNonNull(bridge); }
  private final ProposalReviewProtocol proposalReviewProtocol;
  private final WorkflowStageLifecycleHandler stageLifecycleHandler;

  /** Create a manager without service-specific stage actions. */
  private boolean resourceReviewEnabled = true;

  public WorkflowManager(WorkflowStore kbox, boolean resourceReviewEnabled) {
    this(kbox);
    this.resourceReviewEnabled = resourceReviewEnabled;
  }

  public WorkflowManager(WorkflowStore kbox) {
    this(kbox, WorkflowStageLifecycleHandler.NO_OP);
  }

  /** Create a manager with the service callback responsible for stage lifecycle actions. */
  public WorkflowManager(WorkflowStore kbox, WorkflowStageLifecycleHandler stageLifecycleHandler) {
    this(kbox, stageLifecycleHandler, new IsolatedProposalCandidateValidator());
  }

  public WorkflowManager(WorkflowStore kbox, WorkflowStageLifecycleHandler stageLifecycleHandler,
      ProposalCandidateValidator candidateValidator) {
    this.kbox = kbox;
    this.proposalReviewProtocol = new ProposalReviewProtocol(candidateValidator);
    this.stageLifecycleHandler =
        Objects.requireNonNull(stageLifecycleHandler, "stageLifecycleHandler");
    loadBundledWorkflows();
  }

  private void loadBundledWorkflows() {
    try (var stream = getClass().getClassLoader().getResourceAsStream(WORKFLOW_INDEX)) {
      if (stream == null) return;
      try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
        for (String line :
            reader
                .lines()
                .map(String::trim)
                .filter(s -> !s.isEmpty() && !s.startsWith("#"))
                .toList()) {
          try (var definition =
              getClass().getClassLoader().getResourceAsStream("workflows/" + line)) {
            if (definition == null)
              throw new KlabIllegalStateException("Missing bundled workflow " + line);
            Workflow workflow = Utils.YAML.load(definition, Workflow.class);
            var errors = workflow.validate();
            if (!errors.isEmpty())
              throw new KlabIllegalStateException(
                  "Invalid bundled workflow " + line + ": " + String.join("; ", errors));
            var existing = kbox.getWorkflow(workflow.getId());
            if (existing == null || !Objects.equals(existing.getVersion(), workflow.getVersion()))
              kbox.putWorkflow(workflow);
          }
        }
      }
    } catch (KlabIllegalStateException e) {
      throw e;
    } catch (Exception e) {
      throw new KlabIllegalStateException(e);
    }
  }

  public Workflow getWorkflow(String id) {
    if (id != null && id.startsWith("urn:klab:workflow:")) {
      var coordinates = WorkflowUrns.parse(id, KlabAsset.KnowledgeClass.WORKFLOW);
      return getWorkflow(coordinates.ownerId(), coordinates.version());
    }
    var workflow = kbox.getWorkflow(id);
    if (workflow == null) throw new KlabIllegalArgumentException("Unknown workflow " + id);
    workflow.validate();
    return workflow;
  }

  public Workflow getWorkflow(String id, String version) {
    var workflow = kbox.getWorkflow(id, version);
    if (workflow == null)
      throw new KlabIllegalArgumentException("Unknown workflow " + id + "@" + version);
    workflow.validate();
    return workflow;
  }

  /**
   * Retrieve a workflow schema only when group policy admits it or a visible public flow needs it.
   */
  public Workflow getWorkflow(String id, UserScope scope) {
    var workflow = getWorkflow(id);
    if (!canInspectWorkflow(workflow, WorkflowParticipant.from(scope))) throw access(id);
    return workflow;
  }

  /** Retrieve any persistent workflow artifact through its generic Resources CRUD URN. */
  public KlabAsset retrieve(String urn, KlabAsset.KnowledgeClass type, UserScope scope) {
    var coordinates = WorkflowUrns.parse(urn, type);
    return switch (type) {
      case WORKFLOW -> {
        var workflow = getWorkflow(coordinates.ownerId(), coordinates.version());
        if (!canInspectWorkflow(workflow, WorkflowParticipant.from(scope))) throw access(urn);
        yield workflow;
      }
      case WORKFLOW_STATE -> {
        var workflow = getWorkflow(coordinates.ownerId(), coordinates.version());
        if (!canInspectWorkflow(workflow, WorkflowParticipant.from(scope))) throw access(urn);
        var state = workflow.getStates().get(coordinates.artifactId());
        if (state == null) throw new KlabIllegalArgumentException("Unknown workflow state " + urn);
        yield state;
      }
      case WORKFLOW_TRANSITION -> {
        var workflow = getWorkflow(coordinates.ownerId(), coordinates.version());
        if (!canInspectWorkflow(workflow, WorkflowParticipant.from(scope))) throw access(urn);
        var transition = workflow.getTransitions().get(coordinates.artifactId());
        if (transition == null)
          throw new KlabIllegalArgumentException("Unknown workflow transition " + urn);
        yield transition;
      }
      case FLOW -> getFlow(coordinates.ownerId(), scope);
      case FLOW_STATE -> {
        var flow = getFlow(coordinates.ownerId(), scope);
        var state = flow.getStates().get(coordinates.artifactId());
        if (state == null)
          throw new KlabResourceAccessException("Unknown or inaccessible flow state " + urn);
        yield state;
      }
      case FLOW_TRANSITION ->
          getFlow(coordinates.ownerId(), scope).getHistory().stream()
              .filter(transaction -> coordinates.artifactId().equals(transaction.getId()))
              .findFirst()
              .orElseThrow(
                  () ->
                      new KlabResourceAccessException(
                          "Unknown or inaccessible flow transition " + urn));
      case FLOW_ATTACHMENT ->
          getFlow(coordinates.ownerId(), scope).getStates().values().stream()
              .flatMap(state -> state.getAttachments().stream())
              .filter(attachment -> coordinates.artifactId().equals(attachment.getId()))
              .findFirst()
              .orElseThrow(
                  () ->
                      new KlabResourceAccessException(
                          "Unknown or inaccessible flow attachment " + urn));
      default -> throw new KlabIllegalArgumentException(type + " is not a workflow asset class");
    };
  }

  private List<Workflow> latestWorkflows() {
    var latest = new java.util.LinkedHashMap<String, Workflow>();
    for (var workflow : kbox.listWorkflows()) latest.merge(workflow.getId(), workflow, (left, right) ->
        org.integratedmodelling.klab.api.services.resources.workflow.WorkflowVersions.compare(
            left.getVersion(), right.getVersion()) >= 0 ? left : right);
    return List.copyOf(latest.values());
  }

  private Workflow creationWorkflow(String identifier) {
    var workflow = getWorkflow(identifier);
    var latest = kbox.getWorkflow(workflow.getId());
    if (latest == null || !Objects.equals(workflow.getVersion(), latest.getVersion()))
      throw new KlabIllegalStateException("This workflow version is retired; refresh available workflows before creating a flow");
    return workflow;
  }

  public List<? extends KlabAsset> list(KlabAsset.KnowledgeClass type, UserScope scope) {
    var participant = WorkflowParticipant.from(scope);
    return switch (type) {
      case WORKFLOW ->
          latestWorkflows().stream()
              .peek(Workflow::validate)
              .filter(workflow -> canInspectWorkflow(workflow, participant))
              .toList();
      case WORKFLOW_STATE ->
          kbox.listWorkflows().stream()
              .peek(Workflow::validate)
              .filter(workflow -> canInspectWorkflow(workflow, participant))
              .flatMap(workflow -> workflow.getStates().values().stream())
              .toList();
      case WORKFLOW_TRANSITION ->
          kbox.listWorkflows().stream()
              .peek(Workflow::validate)
              .filter(workflow -> canInspectWorkflow(workflow, participant))
              .flatMap(workflow -> workflow.getTransitions().values().stream())
              .toList();
      case FLOW -> listFlows(true, scope);
      case FLOW_STATE ->
          listFlows(true, scope).stream()
              .flatMap(flow -> flow.getStates().values().stream())
              .toList();
      case FLOW_TRANSITION ->
          listFlows(true, scope).stream().flatMap(flow -> flow.getHistory().stream()).toList();
      case FLOW_ATTACHMENT ->
          listFlows(true, scope).stream()
              .flatMap(flow -> flow.getStates().values().stream())
              .flatMap(state -> state.getAttachments().stream())
              .toList();
      default -> throw new KlabIllegalArgumentException(type + " is not a workflow asset class");
    };
  }

  public synchronized Workflow submitWorkflow(
      Workflow workflow, SubmissionMode mode, UserScope scope) {
    requireAdmin(WorkflowParticipant.from(scope));
    if (workflow == null)
      throw new KlabIllegalArgumentException("A workflow definition is required");
    var errors = workflow.validate();
    if (!errors.isEmpty()) throw new KlabIllegalArgumentException(String.join("; ", errors));
    var existing = kbox.getWorkflow(workflow.getId(), workflow.getVersion());
    if (existing != null) {
      if (mode == SubmissionMode.ADD || mode == SubmissionMode.CREATE_OR_UPDATE) return existing;
      throw new KlabIllegalStateException(
          "Workflow versions are immutable; submit a new version instead of " + mode);
    }
    if (mode == SubmissionMode.UPDATE
        || mode == SubmissionMode.REPLACE
        || mode == SubmissionMode.MERGE)
      throw new KlabIllegalStateException(
          mode + " requires an existing workflow, whose version is immutable");
    if (!kbox.putWorkflow(workflow))
      throw new KlabIllegalStateException("Cannot persist " + workflow.getUrn());
    return workflow;
  }

  public Flow submitFlow(Flow submitted, SubmissionMode mode, UserScope scope) {
    if (submitted == null || submitted.getWorkflowId() == null)
      throw new KlabIllegalArgumentException("A submitted flow needs a workflowId");
    if (mode == SubmissionMode.UPDATE
        || mode == SubmissionMode.REPLACE
        || mode == SubmissionMode.MERGE)
      throw new KlabIllegalArgumentException(
          "Flows are changed by submitting states, transitions and attachments");
    if (submitted.getStates().size() != 1)
      throw new KlabIllegalArgumentException("A new flow must contain exactly one initial state");
    var initial = submitted.getStates().values().iterator().next();
    if (initial.getAssetUrn() != null
        && submitted.getAssetUrn() != null
        && !initial.getAssetUrn().equals(submitted.getAssetUrn()))
      throw new KlabIllegalArgumentException(
          "Flow and initial state identify different target assets");
    if (initial.getAssetType() != null
        && submitted.getAssetType() != null
        && initial.getAssetType() != submitted.getAssetType())
      throw new KlabIllegalArgumentException(
          "Flow and initial state identify different target asset types");
    if (initial.getPermissionsOwnerUrn() != null
        && submitted.getPermissionsOwnerUrn() != null
        && !initial.getPermissionsOwnerUrn().equals(submitted.getPermissionsOwnerUrn()))
      throw new KlabIllegalArgumentException(
          "Flow and initial state identify different permissions owners");
    initial.setAssetUrn(
        submitted.getAssetUrn() == null ? initial.getAssetUrn() : submitted.getAssetUrn());
    initial.setAssetType(
        submitted.getAssetType() == null ? initial.getAssetType() : submitted.getAssetType());
    initial.setPermissionsOwnerUrn(
        submitted.getPermissionsOwnerUrn() == null
            ? initial.getPermissionsOwnerUrn()
            : submitted.getPermissionsOwnerUrn());
    return createFlow(submitted.getWorkflowId(), initial, submitted.isPublicRead(), scope);
  }

  public Flow.State submitState(Flow.State state, SubmissionMode mode, UserScope scope) {
    if (state == null || state.getFlowId() == null)
      throw new KlabIllegalArgumentException("A submitted state needs a flowId");
    var flow = requiredFlow(state.getFlowId());
    boolean exists = state.getId() != null && flow.getStates().containsKey(state.getId());
    if (mode == SubmissionMode.ADD) {
      return exists
          ? getFlow(state.getFlowId(), scope).getStates().get(state.getId())
          : createState(state.getFlowId(), state, scope);
    }
    if (mode == SubmissionMode.UPDATE && !exists)
      throw new KlabIllegalStateException("Flow state does not exist: " + state.getUrn());
    if (mode == SubmissionMode.MERGE)
      throw new KlabIllegalArgumentException("Flow state merge is not supported");
    return exists
        ? updateState(state.getFlowId(), state.getId(), state, scope)
        : createState(state.getFlowId(), state, scope);
  }

  public synchronized Flow createFlow(String workflowId, Flow.State initial, UserScope scope) {
    return createFlow(workflowId, initial, false, scope);
  }

  public synchronized Flow createFlow(
      String workflowId, Flow.State initial, boolean publicRead, UserScope scope) {
    var participant = WorkflowParticipant.from(scope);
    var workflow = creationWorkflow(workflowId);
    var flow = prepareFlow(workflow, initial, publicRead, participant);
    try (var behaviorAttachments = new BehaviorAttachments(flow, workflow, participant)) {
      instrumentCreation(workflow, flow, initial, scope, behaviorAttachments);
      behaviorAttachments.write();
      if (!kbox.putFlow(flow))
        throw new KlabIllegalStateException("Cannot persist flow " + flow.getId());
      behaviorAttachments.committed();
      synchronizeResourceInfo(flow, workflow);
      workflowChanged(flow);
      notifyStageCreated(
          flow,
          initial,
          workflow,
          requiredStateSchema(workflow, initial.getSchemaId()),
          scope);
      return project(flow, workflow, participant);
    }
  }

  /**
   * Submit the provisional first stage and its first real transition as one persistence unit.
   * Validation is deliberately completed before any aggregate or payload reaches the store.
   */
  public synchronized Flow initializeFlow(
      String workflowId, Flow.InitializationRequest request, UserScope scope) {
    if (request == null || request.getInitialState() == null)
      throw new KlabIllegalArgumentException("An initial state is required");
    var participant = WorkflowParticipant.from(scope);
    var workflow = creationWorkflow(workflowId);
    if (request.getTransition() == null && !ReviewStageProtocol.enabled(workflow))
      throw new KlabIllegalArgumentException("A first-stage transition is required");
    var initial = request.getInitialState();
    var flow = prepareFlow(workflow, initial, request.isPublicRead(), participant);
    try (var behaviorAttachments = new BehaviorAttachments(flow, workflow, participant)) {
      var initialSchema = requiredStateSchema(workflow, initial.getSchemaId());
      var uploads = request.getAttachments() == null ? List.<Flow.AttachmentUpload>of() : request.getAttachments();

      for (var upload : uploads) {
        attachInMemory(flow, initial, initialSchema, upload, participant);
      }
      var initialUploads = new ArrayList<>(initial.getAttachments());
      if (workflow.getBehavior() == null) validateRequiredAttachments(initialSchema, initial);
      if (request.getTransition() != null && (request.getTransition().getSourceStateId() == null
          || request.getTransition().getSourceStateId().isBlank()))
        request.getTransition().setSourceStateId(initial.getId());
      var initialPayloads = new java.util.HashMap<String, byte[]>();
      for (int i = 0; i < initialUploads.size(); i++)
        initialPayloads.put(initialUploads.get(i).getId(), uploads.get(i).getContent());
      behaviorAttachments.supplied.putAll(initialPayloads);
      instrumentCreation(workflow, flow, initial, scope, behaviorAttachments);
      if (request.getTransition() != null)
        applyTransitionInMemory(flow, workflow, request.getTransition(), participant, behaviorAttachments::payload, scope, behaviorAttachments);

      var persistedAttachmentIds = new ArrayList<String>();
      boolean flowPersisted = false;
      try {
        for (int i = 0; i < initialUploads.size(); i++) {
          var attachment = initialUploads.get(i);
          var upload = uploads.get(i);
          // A store may write bytes and then report failure. Reclaim every attempted new ID.
          persistedAttachmentIds.add(attachment.getId());
          if (!kbox.putWorkflowAttachment(
              attachment.getId(), flow.getId(), initial.getId(), upload.getContent())) {
            throw new KlabIllegalStateException(
                "Cannot persist attachment " + attachment.getFileName());
          }
        }
        behaviorAttachments.write();
        if (!kbox.putFlow(flow))
          throw new KlabIllegalStateException("Cannot persist flow " + flow.getId());
        flowPersisted = true;
        synchronizeResourceInfo(flow, workflow);
      } catch (RuntimeException failure) {
        if (flowPersisted) kbox.deleteFlow(flow.getId());
        persistedAttachmentIds.forEach(kbox::deleteWorkflowAttachment);
        throw failure;
      }

      behaviorAttachments.committed();
      workflowChanged(flow);
      notifyStageCreated(flow, initial, workflow, initialSchema, scope);
      if (request.getTransition() != null) {
        var targetId = request.getTransition().getTargetState().getId();
        var target = flow.getStates().get(targetId);
        notifyStageCreated(
            flow, target, workflow, requiredStateSchema(workflow, target.getSchemaId()), scope);
      }
      return project(flow, workflow, participant);
    }
  }

  private Flow prepareFlow(
      Workflow workflow,
      Flow.State initial,
      boolean publicRead,
      WorkflowParticipant participant) {
    if (!participant.isWorkflowPermitted(workflow)) throw access(workflow.getId());
    if (ReviewStageProtocol.enabled(workflow) && !participant.isAuthenticated()) throw access(workflow.getId());
    if (initial == null || initial.getSchemaId() == null)
      throw new KlabIllegalArgumentException("An initial state schema is required");
    requireResourceReview(initial.getAssetType());
    var init =
        workflow.getTransitions().values().stream()
            .filter(
                t ->
                    t.getSourceStates().contains(Workflow.INIT)
                        && initial.getSchemaId().equals(t.getTargetState()))
            .filter(
                t ->
                    participant.hasAnyRole(t.getRoles())
                        && !participant.getDisallowedTransitions().contains(t.getId()))
            .findFirst()
            .orElseThrow(
                () ->
                    new KlabResourceAccessException(
                        "No authorized INIT transition enters " + initial.getSchemaId()));
    var schema = requiredStateSchema(workflow, initial.getSchemaId());
    if (!workflow.canAccess(schema, participant)) throw access(initial.getSchemaId());
    if (initial.getAssetUrn() == null
        || initial.getAssetUrn().isBlank()
        || initial.getAssetType() == null)
      throw new KlabIllegalArgumentException(
          "A flow must identify its target asset URN and knowledge class");
    if (!workflow.admitsAsset(initial.getAssetType()))
      throw new KlabIllegalArgumentException(
          "Workflow "
              + workflow.getId()
              + " does not admit "
              + initial.getAssetType()
              + " assets");
    if (!schema.getAssetTypes().isEmpty()
        && !schema.getAssetTypes().contains(initial.getAssetType()))
      throw new KlabIllegalArgumentException(
          "State " + schema.getId() + " does not admit " + initial.getAssetType() + " assets");
    requireNoActiveWorkflow(initial.getAssetUrn(), initial.getAssetType());
    var now = Instant.now();
    var flow = new FlowImpl();
    flow.setId(UUID.randomUUID().toString());
    if (ReviewStageProtocol.enabled(workflow)) {
      initial.setOwner(participant.getIdentity());
      initial.setAssignees(new java.util.LinkedHashSet<>());
      initial.setMetadata(org.integratedmodelling.klab.api.data.Metadata.create());
    }
    if (initial.getOwner() == null || initial.getOwner().isBlank()) {
      initial.setOwner(participant.getIdentity());
    }
    normalizeNewState(initial, flow.getId(), workflow, init.getTargetState(), now);
    flow.setWorkflowId(workflow.getId());
    flow.setWorkflowVersion(workflow.getVersion());
    flow.setAssetUrn(initial.getAssetUrn());
    flow.setAssetType(initial.getAssetType());
    flow.setPermissionsOwnerUrn(initial.getPermissionsOwnerUrn());
    flow.setOwner(participant.getIdentity());
    flow.setPublicRead(publicRead);
    flow.setCreatedAt(now);
    flow.setUpdatedAt(now);
    flow.setRevision(1);
    flow.getStates().put(initial.getId(), initial);
    if (schema.isOpen()) flow.getCurrentStateIds().add(initial.getId());
    else flow.setStatus(Flow.Status.CLOSED);
    flow.getHistory()
        .add(
            transaction(
                flow.getId(),
                null,
                init.getId(),
                null,
                initial.getId(),
                participant,
                now,
                MapCopy.empty()));
    return flow;
  }

  /** Reopen the latest actionable stage. Only workflow administrators may do this. */
  public Flow reopenFlow(String flowId, UserScope scope) {
    return reopenFlow(flowId, scope, flow -> true);
  }

  public synchronized Flow reopenFlow(String flowId, UserScope scope, Predicate<Flow> targetExists) {
    var participant = WorkflowParticipant.from(scope);
    requireAdmin(participant);
    var flow = Utils.Json.parseObject(Utils.Json.asString(requiredFlow(flowId)), Flow.class);
    if (ReviewStageProtocol.enabled(requiredWorkflowVersion(flow)))
      throw new KlabIllegalStateException("Staged review flows cannot be reopened");
    if (flow.getStatus() == Flow.Status.ACTIVE) {
      return project(flow, requiredWorkflowVersion(flow), participant);
    }
    var workflow = requiredWorkflowVersion(flow);
    if (ProposalReviewProtocol.enabled(workflow) || ReviewStageProtocol.enabled(workflow))
      throw new KlabIllegalStateException("Proposal review stages and evidence use the transition lifecycle; direct create/delete/reopen is blocked");
    if (!targetExists.test(flow))
      throw new KlabIllegalStateException("Cannot reopen a review of a deleted asset");
    requireNoActiveWorkflow(flow.getAssetUrn(), flow.getAssetType());
    var latest =
        flow.getHistory().stream()
            .max(
                java.util.Comparator.comparing(
                    Flow.Transaction::getTimestamp,
                    java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder())))
            .orElseThrow(() -> new KlabIllegalStateException("Flow has no stage to reopen"));
    var target = requiredState(flow, latest.getTargetStateId());
    var targetSchema = requiredStateSchema(workflow, target.getSchemaId());
    boolean targetActionable =
        targetSchema.isOpen()
            && workflow.getTransitions().values().stream()
                .anyMatch(
                    transition -> transition.getSourceStates().contains(target.getSchemaId()));
    var stateId =
        targetActionable || latest.getSourceStateId() == null
            ? target.getId()
            : latest.getSourceStateId();
    var state = requiredState(flow, stateId);
    state.setStatus(Flow.StateStatus.OPEN);
    state.setUpdatedAt(Instant.now());
    flow.getCurrentStateIds().add(stateId);
    flow.setStatus(Flow.Status.ACTIVE);
    persistMutation(flow, workflow);
    workflowChanged(flow);
    return project(flow, workflow, participant);
  }

  public Flow getFlow(String id, UserScope scope) {
    var participant = WorkflowParticipant.from(scope);
    var flow = requiredFlow(id);
    var workflow = requiredWorkflowVersion(flow);
    if (!canSee(flow, workflow, participant)) throw access(id);
    return project(flow, workflow, participant);
  }

  /** Narrow review projection: community access never grants access to unrelated workflow stages. */
  public org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.View getReviewCycles(
      String id, UserScope scope) {
    var actor = WorkflowParticipant.from(scope);
    if (!actor.isAuthenticated()) throw access(id);
    var flow = requiredFlow(id);
    var workflow = requiredWorkflowVersion(flow);
    var visible = ReviewCycleProtocol.visible(flow, workflow, actor);
    if (!ReviewCycleProtocol.editor(flow, workflow, actor) && visible.isEmpty()) throw access(id);
    return ReviewStageProtocol.view(flow, workflow, actor);
  }

  /** Only the exact proposal/source bound to an admitted cycle can cross this narrow endpoint. */
  public byte[] getReviewArtifact(String flowId, String cycleId, String attachmentId, UserScope scope) {
    var actor = WorkflowParticipant.from(scope);
    if (!actor.isAuthenticated()) throw access(flowId);
    var flow = requiredFlow(flowId);
    var cycle = ReviewCycleProtocol.visible(flow, requiredWorkflowVersion(flow), actor).stream()
        .filter(c -> Objects.equals(c.id(), cycleId)).findFirst().orElseThrow(() -> access(cycleId));
    var candidate = cycle.candidate();
    var artifact = Objects.equals(candidate.proposal().attachmentId(), attachmentId) ? candidate.proposal()
        : candidate.ontology() != null && Objects.equals(candidate.ontology().attachmentId(), attachmentId) ? candidate.ontology() : null;
    if (artifact == null) throw access(attachmentId);
    ReviewCycleProtocol.artifact(flow, artifact, artifact.equals(candidate.proposal())
        ? "application/vnd.klab.proposal+yaml" : "application/vnd.klab.ontology", kbox::getWorkflowAttachment);
    return kbox.getWorkflowAttachment(attachmentId).clone();
  }

  /** Store-conditional aggregate mutation; every command names the observed flow revision. */
  public synchronized org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.View reviewCycle(
      String id, org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.Command command,
      UserScope scope) {
    var actor = WorkflowParticipant.from(scope);
    if (!actor.isAuthenticated()) throw access(id);
    var flow = Utils.Json.parseObject(Utils.Json.asString(requiredFlow(id)), Flow.class);
    var workflow = requiredWorkflowVersion(flow);
    if (!ProposalReviewProtocol.enabled(workflow) && !Boolean.TRUE.equals(workflow.getMetadata().get("reviewCycles")))
      throw new KlabIllegalStateException("Review cycles require a proposal-review workflow");
    if (command == null || command.operation() == null)
      throw new KlabIllegalArgumentException("A review command and operation are required");
    if (command.operation() == org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.Operation.SAVE_CONTRIBUTION) {
      boolean admitted = ReviewCycleProtocol.visible(flow, workflow, actor).stream()
          .filter(c -> Objects.equals(c.id(), command.cycleId())).flatMap(c -> c.rounds().stream())
          .anyMatch(r -> Objects.equals(r.id(), command.roundId()) && ReviewCycleProtocol.admitted(workflow, actor, r.audience()));
      if (!admitted) throw access(id);
    } else ReviewCycleProtocol.requireEditor(flow, workflow, actor);
    if (command.expectedRevision() != flow.getRevision())
      throw new KlabIllegalStateException("Review command requires the current flow revision");
    switch (command.operation()) {
      case OPEN_CYCLE -> ReviewCycleProtocol.openCycle(flow, workflow, actor, command.sourceStateId(),
          command.proposalAttachmentId(), command.ontologyAttachmentId(), kbox::getWorkflowAttachment, command.audience());
      case OPEN_ROUND -> ReviewCycleProtocol.openRound(flow, workflow, actor, command.cycleId(), command.audience());
      case SAVE_CONTRIBUTION -> ReviewCycleProtocol.contribute(flow, workflow, actor, command.cycleId(),
          command.roundId(), command.contributionId(), command.text(), command.submit(), command.proposal());
      case CLOSE_ROUND -> {
        if (command.roundId() == null) throw new KlabIllegalArgumentException("A round ID is required");
        ReviewCycleProtocol.close(flow, workflow, actor, command.cycleId(), command.roundId());
      }
      case CLOSE_CYCLE -> {
        if (ReviewStageProtocol.enabled(workflow))
          throw new KlabIllegalStateException("Move to coalescing to close this review cycle");
        ReviewCycleProtocol.close(flow, workflow, actor, command.cycleId(), null);
      }
      case ENTER_COALESCING -> ReviewStageProtocol.enterCoalescing(flow, workflow, actor);
      case TERMINATE -> ReviewStageProtocol.terminate(flow, workflow, actor);
    }
    ReviewWorkflowNotifications.stage(flow, command);
    ReviewWorkflowArchives.stage(flow, command);
    persistMutation(flow, workflow);
    var visible = ReviewCycleProtocol.visible(flow, workflow, actor);
    return ReviewStageProtocol.view(flow, workflow, actor);
  }

  /** Exact private archive fact for a fresh authorized editor operation. A digest link alone
   * never supplies this authority. This read does not mutate the closed cycle/revision. */
  public org.integratedmodelling.klab.resources.ReviewArchiveOutbox.Intent requireReviewArchiveIntent(
      String flowId, String cycleId, UserScope scope) {
    var flow = requiredFlow(flowId);
    ReviewCycleProtocol.requireEditor(flow, requiredWorkflowVersion(flow), WorkflowParticipant.from(scope));
    return ReviewWorkflowArchives.committedIntent(flow, cycleId);
  }

  /**
   * Permanently remove a complete flow as an administrator. This explicit aggregate operation
   * is distinct from editing/deleting frozen review stages, which remain immutable.
   * Project source and already exported archives are not removed.
   */
  public synchronized boolean deleteFlow(String id, UserScope scope) {
    var participant = WorkflowParticipant.from(scope);
    requireAdmin(participant);
    var flow = requiredFlow(id);
    checkFlowDeletion(flow, scope);
    removeFlow(flow);
    return true;
  }

  /** Startup maintenance, before notification and archive replay. No user visibility filter. */
  public synchronized int removeOrphanedFlows(Predicate<Flow> missingWorkspaceTarget) {
    int removed = 0;
    for (var flow : kbox.orphanedFlows(missingWorkspaceTarget)) {
      try {
        if (stageLifecycleHandler != WorkflowStageLifecycleHandler.NO_OP) {
          hydrateCoordinates(flow);
          checkFlowDeletion(flow, null);
        }
        removeFlow(flow);
        removed++;
      } catch (RuntimeException failure) {
        Logging.INSTANCE.warn("Could not complete orphan review cleanup for flow " + flow.getId(), failure);
      }
    }
    return removed;
  }

  private void removeFlow(Flow flow) {
    deleteAggregate(flow);
    boolean payloadCleanup = deletePayloads(flow);
    boolean catalogCleanup = kbox.removeResourceInfoForFlow(flow);
    workflowChanged(flow);
    if (!payloadCleanup || !catalogCleanup)
      throw new KlabIllegalStateException(
          "Flow was deleted, but attachment or resource catalog cleanup did not complete");
  }

  /**
   * The provider has authorized and revision-checked the resource deletion. Use the same
   * lock as workflow creation and transitions, including for reviews hidden from the caller.
   * The catalog operation removes the entire status record, so there is no summary to rewrite.
   */
  public synchronized boolean deleteCatalogResource(
      String urn, UserScope scope, BooleanSupplier removeResource) {
    var active = activeFlows(urn, KlabAsset.KnowledgeClass.RESOURCE).toList();
    return deleteWithReviews(urn, active, scope, removeResource, true);
  }

  /** Include documents no longer listed in the project (e.g. sources that failed to load). */
  public synchronized boolean deleteProject(String project, UserScope scope, BooleanSupplier removeProject) {
    var active = new ArrayList<Flow>();
    kbox.visitActiveFlows(flow -> {
      var target = WorkspaceReviewTarget.of(flow);
      if (target != null && project.equals(target.project())) active.add(flow);
    });
    return deleteWithReviews(project, active, scope, removeProject, false);
  }

  /** Apply only confirmed deletes, including repository changes reported in multiple workspaces. */
  public synchronized void removeDeletedDocumentFlows(
      String project, String workspace, List<ResourceSet> changes, UserScope scope, Predicate<Flow> missing) {
    var deleted = new java.util.HashSet<WorkspaceReviewTarget>();
    var urns = new java.util.HashSet<String>();
    for (var set : changes) {
      for (var change : Utils.Resources.collectChanges(set)) {
        if (change.getOperation() != CRUDOperation.DELETE || !project.equals(change.getProjectUrn())
            || !WorkspaceReviewTarget.isDocument(change.getKnowledgeClass())) continue;
        var urn = change.getResourceUrn();
        deleted.add(new WorkspaceReviewTarget(project, change.getKnowledgeClass(), urn, null));
        urns.add(urn);
        urns.add(project + "/" + urn);
        if (workspace != null) urns.add(workspace + "/" + project + "/" + urn);
        if (AuthoringSource.id(change) != null) {
          deleted.add(new WorkspaceReviewTarget(project, change.getKnowledgeClass(), urn, AuthoringSource.id(change)));
          urns.add(AuthoringSource.selector(change));
        }
      }
    }
    if (urns.isEmpty()) return;
    for (var flow : kbox.listFlowsForAssets(urns)) {
      if (flow.getStatus() != Flow.Status.ACTIVE || !deleted.contains(WorkspaceReviewTarget.of(flow))
          || !missing.test(flow)) continue;
      if (stageLifecycleHandler != WorkflowStageLifecycleHandler.NO_OP) {
        hydrateCoordinates(flow);
        checkFlowDeletion(flow, scope);
      }
      removeFlow(flow);
    }
  }

  private boolean deleteWithReviews(String urn, List<Flow> active, UserScope scope,
      BooleanSupplier removeAsset, boolean removesStatus) {
    if (active.isEmpty()) return removeAsset.getAsBoolean();
    if (stageLifecycleHandler != WorkflowStageLifecycleHandler.NO_OP) {
      for (var flow : active) {
        hydrateCoordinates(flow);
        checkFlowDeletion(flow, scope);
      }
    }

    // Keep payloads intact until both the aggregates and the asset have been removed.
    var removed = new ArrayList<Flow>();
    boolean committed = false;
    try {
      for (var flow : active) {
        deleteAggregate(flow);
        removed.add(flow);
      }
      committed = removeAsset.getAsBoolean();
    } finally {
      if (!committed) {
        boolean restored = true;
        for (var flow : removed) restored &= kbox.putFlow(flow);
        if (!restored)
          throw new KlabIllegalStateException("Could not restore all reviews for " + urn);
      }
    }
    if (!committed) return false;
    boolean cleaned = true;
    for (var flow : removed) {
      cleaned &= deletePayloads(flow);
      if (!removesStatus) cleaned &= kbox.removeResourceInfoForFlow(flow);
      workflowChanged(flow);
    }
    if (!cleaned)
      throw new KlabIllegalStateException("Asset and reviews were deleted, but cleanup did not complete");
    return true;
  }

  private void checkFlowDeletion(Flow flow, UserScope scope) {
    var workflow = requiredWorkflowVersion(flow);

    // Run every veto-capable lifecycle callback before removing any persistent data.
    for (var state : flow.getStates().values()) {
      notifyStageDeleting(
          flow, state, workflow, requiredStateSchema(workflow, state.getSchemaId()), scope);
    }
  }

  private void deleteAggregate(Flow flow) {
    if (!kbox.deleteFlow(flow.getId()))
      throw new KlabIllegalStateException("Cannot delete flow " + flow.getId());
  }

  private boolean deletePayloads(Flow flow) {
    var attachmentIds = new java.util.LinkedHashSet<String>();
    for (var state : flow.getStates().values())
      for (var attachment : state.getAttachments()) attachmentIds.add(attachment.getId());
    for (var cycle : flow.getReviewCycles()) {
      if (cycle.candidate() != null && cycle.candidate().proposal() != null)
        attachmentIds.add(cycle.candidate().proposal().attachmentId());
      if (cycle.candidate() != null && cycle.candidate().ontology() != null)
        attachmentIds.add(cycle.candidate().ontology().attachmentId());
    }
    boolean payloadCleanup = true;
    for (var attachmentId : attachmentIds) {
      if (attachmentId != null && kbox.getWorkflowAttachment(attachmentId) != null
          && !kbox.deleteWorkflowAttachment(attachmentId)) payloadCleanup = false;
    }
    return payloadCleanup;
  }

  public List<Flow> listFlows(boolean includeClosed, UserScope scope) {
    var participant = WorkflowParticipant.from(scope);
    return visibleFlows(includeClosed, participant, (flow, workflow) -> project(flow, workflow, participant));
  }

  public record CatalogEntry(String id, String name, String assetUrn, KlabAsset.KnowledgeClass assetType, String title,
                             String stage, boolean editing, Instant updatedAt, String assetLabel) {
    public CatalogEntry withAssetLabel(String label) {
      return new CatalogEntry(id, name, assetUrn, assetType, title, stage, editing, updatedAt, label);
    }
  }

  public List<CatalogEntry> catalog(UserScope scope) {
    var actor = WorkflowParticipant.from(scope);
    if (!actor.isAuthenticated()) return List.of();
    return visibleFlows(false, actor, (flow, workflow) -> {
      boolean review = ReviewStageProtocol.enabled(workflow);
      var current = flow.getCurrentStateIds().stream().map(flow.getStates()::get)
          .filter(Objects::nonNull).filter(stage -> stage.getStatus() == Flow.StateStatus.OPEN)
          .filter(stage -> review ? ReviewStageProtocol.canSeeStage(flow, workflow, stage, actor)
              : workflow.canAccess(workflow.getStates().get(stage.getSchemaId()), actor)).toList();
      boolean editing = review ? ReviewCycleProtocol.editor(flow, workflow, actor)
          : Objects.equals(flow.getOwner(), actor.getIdentity())
              || current.stream().anyMatch(stage -> canActOnStage(flow, workflow, stage, actor));
      boolean reviewing = review ? !current.isEmpty() : actor.getRoles().contains(WorkflowRole.REVIEWER)
          && current.stream().anyMatch(stage -> workflow.getStates().get(stage.getSchemaId())
              .getContributorRoles().contains(WorkflowRole.REVIEWER) && actor.canRespondTo(stage));
      if (!editing && !reviewing) return null;
      var stage = current.isEmpty() ? null : current.getFirst();
      return new CatalogEntry(flow.getId(), workflow.getName(), flow.getAssetUrn(), flow.getAssetType(),
          stage == null ? null : stage.getTitle(), stage == null ? null : stage.getSchemaId(),
          editing, flow.getUpdatedAt(), null);
    }).stream().filter(Objects::nonNull).toList();
  }

  public record StartStage(String id, String description) {}
  public record StartOption(String urn, String name, String description, List<StartStage> stages,
                            boolean recommended) {}

  public List<StartOption> startOptions(String assetUrn, KlabAsset.KnowledgeClass type, UserScope scope) {
    var actor = WorkflowParticipant.from(scope);
    if (!actor.isAuthenticated() || type == KlabAsset.KnowledgeClass.RESOURCE && !resourceReviewEnabled)
      return List.of();
    requireNoActiveWorkflow(assetUrn, type);
    return latestWorkflows().stream().filter(workflow -> workflow.admitsAsset(type))
        .filter(actor::isWorkflowPermitted).map(workflow -> {
          var stages = workflow.getTransitions().values().stream()
              .filter(t -> t.getSourceStates().contains(Workflow.INIT) && actor.hasAnyRole(t.getRoles())
                  && !actor.getDisallowedTransitions().contains(t.getId()))
              .map(Workflow.TransitionSchema::getTargetState).distinct().map(workflow.getStates()::get)
              .filter(stage -> workflow.canAccess(stage, actor))
              .filter(stage -> stage.getAssetTypes().isEmpty() || stage.getAssetTypes().contains(type))
              .map(stage -> new StartStage(stage.getId(), stage.getDescription())).toList();
          return new StartOption(workflow.getUrn(), workflow.getName(), workflow.getDescription(), stages,
              RESOURCE_REVIEW.equals(workflow.getId()));
        }).filter(option -> !option.stages().isEmpty()).toList();
  }

  private void requireNoActiveWorkflow(String assetUrn, KlabAsset.KnowledgeClass type) {
    if (activeFlows(assetUrn, type).findAny().isPresent()) throw new ActiveWorkflowException();
  }

  private Stream<Flow> activeFlows(String assetUrn, KlabAsset.KnowledgeClass type) {
    return kbox.listFlowsForAssets(Set.of(assetUrn)).stream()
        .filter(flow -> flow.getAssetType() == type && flow.getStatus() == Flow.Status.ACTIVE);
  }

  public record TransitionOption(String id, String target, String label, String blocked,
                                 String proposalOperation, boolean commentRequired) {}
  public record StageControls(boolean canEdit, boolean canDelete, List<TransitionOption> transitions) {}
  public record Workbench(Flow flow, Workflow workflow, boolean reviewCycles, boolean canDelete, String preferredStageId,
                          java.util.Map<String, StageControls> controls) {}

  public Workbench workbench(String id, UserScope scope) {
    var actor = WorkflowParticipant.from(scope);
    var flow = requiredFlow(id);
    var workflow = requiredWorkflowVersion(flow);
    if (!canSee(flow, workflow, actor)) throw access(id);
    var visible = project(flow, workflow, actor);
    var controls = new java.util.LinkedHashMap<String, StageControls>();
    boolean review = ReviewStageProtocol.enabled(workflow);
    if (!review && flow.getStatus() == Flow.Status.ACTIVE) {
      for (var stage : visible.getStates().values()) {
        var schema = workflow.getStates().get(stage.getSchemaId());
        var storedStage = flow.getStates().get(stage.getId());
        boolean current = flow.getCurrentStateIds().contains(stage.getId());
        boolean editable = canActOnStage(flow, workflow, storedStage, actor);
        boolean deletable = !current && !ProposalReviewProtocol.enabled(workflow)
            && workflow.canAccess(schema, actor) && actor.hasAnyRole(schema.getManagerRoles())
            && stageEditor(storedStage, actor)
            && flow.getHistory().stream().noneMatch(t -> stage.getId().equals(t.getSourceStateId())
                || stage.getId().equals(t.getTargetStateId()));
        var options = new ArrayList<TransitionOption>();
        if (current && stage.getStatus() == Flow.StateStatus.OPEN && actor.canRespondTo(stage)
            && workflow.canAccess(schema, actor)) {
          for (var transition : workflow.getTransitions().values()) {
            if (!transition.getSourceStates().contains(stage.getSchemaId())
                || !actor.hasAnyRole(transition.getRoles())
                || actor.getDisallowedTransitions().contains(transition.getId())
                || !canTransitionAs(flow, workflow, transition, storedStage, actor)) continue;
            String blocked = null;
            try {
              if (workflow.getBehavior() == null) validateTransitionInputs(workflow, transition, storedStage);
            } catch (KlabIllegalStateException unavailable) {
              blocked = unavailable.getMessage();
            }
            options.add(new TransitionOption(transition.getId(), transition.getTargetState(),
                transition.getDescription(), blocked,
                Objects.toString(transition.getMetadata().get(ProposalReviewProtocol.OPERATION), null),
                commentRequired(transition)));
          }
        }
        controls.put(stage.getId(), new StageControls(editable, deletable, options));
      }
    }
    var preferred = review ? ReviewStageProtocol.editableStageId(flow)
        : controls.entrySet().stream().filter(entry -> entry.getValue().canEdit())
            .map(java.util.Map.Entry::getKey).findFirst().orElse(null);
    return new Workbench(visible, workflow, review, actor.getRoles().contains(WorkflowRole.ADMIN),
        preferred != null && visible.getStates().containsKey(preferred) ? preferred : null, controls);
  }

  private boolean canActOnStage(Flow flow, Workflow workflow, Flow.State state, WorkflowParticipant actor) {
    return state.getStatus() == Flow.StateStatus.OPEN && flow.getCurrentStateIds().contains(state.getId())
        && actor.canRespondTo(state) && workflow.canAccess(workflow.getStates().get(state.getSchemaId()), actor)
        && stageEditor(state, actor);
  }

  public ProposalReview.Candidate submissionCandidate(String flowId, String stageId,
      String proposalId, String ontologyId, long revision, UserScope scope) {
    var flow = requiredFlow(flowId);
    var workflow = requiredWorkflowVersion(flow);
    if (flow.getRevision() != revision) throw new KlabIllegalStateException("Flow revision conflict");
    var stage = requireActionStage(flow, workflow, stageId, scope);
    var proposal = candidateAttachment(stage, proposalId, "application/vnd.klab.proposal+yaml");
    var ontology = ontologyId == null ? null : candidateAttachment(stage, ontologyId, "application/vnd.klab.ontology");
    return ProposalReviewProtocol.readCandidate(proposal, ontology, kbox::getWorkflowAttachment);
  }

  private ProposalReview.Artifact candidateAttachment(Flow.State stage, String id, String mediaType) {
    return stage.getAttachments().stream().filter(a -> a.getId().equals(id) && mediaType.equals(a.getMediaType()))
        .map(a -> new ProposalReview.Artifact(a.getId(), a.getChecksum()))
        .findFirst().orElseThrow(() -> access(id));
  }

  public record FlowReference(String id, String assetUrn, KlabAsset.KnowledgeClass assetType) {}

  public record DiscussionAccess(boolean contributor, boolean editor, boolean workflowActive, List<String> workflows) {}

  public DiscussionAccess discussionAccess(String project, String document, KlabAsset.KnowledgeClass type, UserScope scope) {
    var actor = WorkflowParticipant.from(scope);
    var ids = new java.util.TreeSet<String>();
    boolean contributor = false;
    boolean editor = false;
    boolean workflowActive = false;
    var targets = document == null || project.equals(document) ? Set.of(project) : Set.of(project, document);
    for (var flow : kbox.listFlowsForAssets(targets)) {
      boolean projectFlow = flow.getAssetType() == KlabAsset.KnowledgeClass.PROJECT && project.equals(flow.getAssetUrn());
      boolean documentFlow = type != null && flow.getAssetType() == type && Objects.equals(document, flow.getAssetUrn());
      if (!projectFlow && !documentFlow) continue;
      // Creation is blocked even by a private flow, but only on the selected asset.
      if ((document == null ? projectFlow : documentFlow) && flow.getStatus() == Flow.Status.ACTIVE)
        workflowActive = true;
      var workflow = requiredWorkflowVersion(flow);
      if (!canSee(flow, workflow, actor)) continue;
      ids.add(flow.getId());
      if (!actor.isWorkflowPermitted(workflow) || flow.getStatus() == Flow.Status.CLOSED) continue;
      boolean eligible = flow.getCurrentStateIds().stream().map(flow.getStates()::get).filter(Objects::nonNull)
          .anyMatch(stage -> stage.getStatus() == Flow.StateStatus.OPEN && actor.canRespondTo(stage)
              && (ReviewStageProtocol.enabled(workflow) ? ReviewStageProtocol.canSeeStage(flow, workflow, stage, actor)
                  : workflow.canAccess(workflow.getStates().get(stage.getSchemaId()), actor)));
      if (eligible && actor.getRoles().contains(WorkflowRole.EDITOR)) editor = true;
      if (eligible && actor.hasAnyRole(Set.of(WorkflowRole.EDITOR, WorkflowRole.REVIEWER))) contributor = true;
    }
    return new DiscussionAccess(contributor, editor, workflowActive, List.copyOf(ids));
  }

  public List<FlowReference> listFlowReferences(UserScope scope) {
    return visibleFlows(true, WorkflowParticipant.from(scope),
        (flow, workflow) -> new FlowReference(flow.getId(), flow.getAssetUrn(), flow.getAssetType()));
  }

  private <T> List<T> visibleFlows(boolean includeClosed, WorkflowParticipant participant,
      java.util.function.BiFunction<Flow, Workflow, T> projection) {
    var ret = new ArrayList<T>();
    for (var flow : kbox.listFlows()) {
      if (!resourceReviewEnabled && flow.getAssetType() == KlabAsset.KnowledgeClass.RESOURCE) continue;
      hydrateCoordinates(flow);
      if (!includeClosed && flow.getStatus() == Flow.Status.CLOSED) continue;
      var workflow = requiredWorkflowVersion(flow);
      if (canSee(flow, workflow, participant)) ret.add(projection.apply(flow, workflow));
    }
    return ret;
  }

  public synchronized Flow.State createState(String flowId, Flow.State state, UserScope scope) {
    var participant = WorkflowParticipant.from(scope);
    var flow = requiredActiveFlow(flowId);
    var workflow = requiredWorkflowVersion(flow);
    try (var behaviorAttachments = new BehaviorAttachments(flow, workflow, participant)) {
      if (ProposalReviewProtocol.enabled(workflow) || Boolean.TRUE.equals(workflow.getMetadata().get("reviewCycles")))
        throw new KlabIllegalStateException("Proposal review stages and evidence use the transition lifecycle; direct create/delete/reopen is blocked");
      var schema = requiredStateSchema(workflow, state == null ? null : state.getSchemaId());
      requireManager(workflow, schema, participant);
      if (state.getOwner() == null || state.getOwner().isBlank()) {
        state.setOwner(participant.getIdentity());
      }
      normalizeNewState(state, flowId, workflow, schema.getId(), Instant.now());
      if (flow.getStates().containsKey(state.getId()))
        throw new KlabIllegalArgumentException("Duplicate state id " + state.getId());
      flow.getStates().put(state.getId(), state);
      if (schema.isOpen()) flow.getCurrentStateIds().add(state.getId());
      instrumentStart(workflow, flow, state, scope, behaviorAttachments);
      persistMutation(flow, workflow, behaviorAttachments);
      notifyStageCreated(flow, state, workflow, schema, scope);
      return project(flow, workflow, participant).getStates().get(state.getId());
    }
  }
  /** Never round-trip protected stage bindings through an editing form. */
  public synchronized Flow updateStateDetails(String flowId, String stateId, Flow.StateDetailsUpdate update, UserScope scope) {
    var participant = WorkflowParticipant.from(scope);
    var flow = requiredActiveFlow(flowId);
    var workflow = requiredWorkflowVersion(flow);
    var state = requireActionStage(flow, workflow, stateId, scope);
    if (update == null || update.expectedRevision() < 0 || update.expectedRevision() != flow.getRevision())
      throw new KlabIllegalStateException("Flow revision conflict");
    if (update.title() != null && update.title().length() > 512
        || update.description() != null && update.description().length() > 65536)
      throw new KlabIllegalArgumentException("Stage title or description is too long");
    state.setTitle(update.title());
    state.setDescription(update.description());
    state.setUpdatedAt(Instant.now());
    persistMutation(flow, workflow);
    return project(flow, workflow, participant);
  }

  public synchronized Flow.State updateState(
      String flowId, String stateId, Flow.State update, UserScope scope) {
    var participant = WorkflowParticipant.from(scope);
    var flow = requiredActiveFlow(flowId);
    var current = requiredState(flow, stateId);
    var workflow = requiredWorkflowVersion(flow);
    var schema = requiredStateSchema(workflow, current.getSchemaId());
    if (ReviewStageProtocol.enabled(workflow)) ReviewStageProtocol.requireEditable(flow, workflow, current, participant);
    requireContributor(workflow, schema, participant);
    requireStageEditor(current, participant);
    if (current.getStatus() == Flow.StateStatus.CLOSED)
      throw new KlabIllegalStateException("Closed states cannot be updated");
    if (update == null
        || (update.getSchemaId() != null && !current.getSchemaId().equals(update.getSchemaId())))
      throw new KlabIllegalArgumentException("A state's schema cannot be changed");
    if ((ProposalReviewProtocol.enabled(workflow) || ReviewStageProtocol.enabled(workflow))
        && ((update.getProposalReview() != null && !Objects.equals(update.getProposalReview(), current.getProposalReview()))
            || (update.getStatus() != null && update.getStatus() != current.getStatus())))
      throw new KlabIllegalStateException("Proposal review results and stage status are controlled by transitions");
    if (ReviewStageProtocol.enabled(workflow)
        && ((update.getOwner() != null && !Objects.equals(update.getOwner(), current.getOwner()))
            || !Objects.equals(update.getAssignees(), current.getAssignees())
            || !Objects.equals(update.getMetadata(), current.getMetadata())))
      throw new KlabIllegalStateException("Review stage ownership, assignments and bindings are server-controlled");
    current.setTitle(update.getTitle());
    current.setDescription(update.getDescription());
    current.setStatus(update.getStatus() == null ? current.getStatus() : update.getStatus());
    current.setAssignees(update.getAssignees());
    if (update.getOwner() != null
        && (participant.getRoles().contains(WorkflowRole.ADMIN)
            || participant.getRoles().contains(WorkflowRole.EDITOR))) {
      current.setOwner(update.getOwner());
    }
    ReviewWorkflowNotifications.requirePublicMetadata(update.getMetadata());
    current.setMetadata(update.getMetadata());
    current.setUpdatedAt(Instant.now());
    if (current.getStatus() == Flow.StateStatus.CLOSED)
      flow.getCurrentStateIds().remove(current.getId());
    else flow.getCurrentStateIds().add(current.getId());
    if (flow.getCurrentStateIds().isEmpty()) flow.setStatus(Flow.Status.CLOSED);
    persistMutation(flow, workflow);
    return project(flow, workflow, participant).getStates().get(current.getId());
  }

  public synchronized boolean deleteState(String flowId, String stateId, UserScope scope) {
    var participant = WorkflowParticipant.from(scope);
    var flow = requiredActiveFlow(flowId);
    var state = requiredState(flow, stateId);
    var workflow = requiredWorkflowVersion(flow);
    if (flow.getReviewCycles().stream().anyMatch(c -> Objects.equals(c.sourceStateId(), stateId)))
      throw new KlabIllegalStateException("A review cycle's source stage is immutable provenance");
    if (ProposalReviewProtocol.enabled(workflow) || ReviewStageProtocol.enabled(workflow))
      throw new KlabIllegalStateException("Proposal review stages and evidence use the transition lifecycle; direct create/delete/reopen is blocked");
    requireManager(workflow, requiredStateSchema(workflow, state.getSchemaId()), participant);
    requireStageEditor(state, participant);
    if (flow.getCurrentStateIds().contains(stateId)
        || flow.getHistory().stream()
            .anyMatch(
                t -> stateId.equals(t.getSourceStateId()) || stateId.equals(t.getTargetStateId())))
      throw new KlabIllegalStateException(
          "Current or historically referenced states cannot be deleted");
    notifyStageDeleting(
        flow, state, workflow, requiredStateSchema(workflow, state.getSchemaId()), scope);
    for (var attachment : state.getAttachments()) kbox.deleteWorkflowAttachment(attachment.getId());
    flow.getStates().remove(stateId);
    persistMutation(flow, workflow);
    return true;
  }

  public synchronized Flow transition(
      String flowId, Flow.TransitionRequest request, UserScope scope) {
    var participant = WorkflowParticipant.from(scope);
    var flow = requiredActiveFlow(flowId);
    if (request == null) throw new KlabIllegalArgumentException("A transition request is required");
    if (request.getExpectedRevision() >= 0 && request.getExpectedRevision() != flow.getRevision())
      throw new KlabIllegalStateException(
          "Flow revision conflict: expected "
              + request.getExpectedRevision()
              + " but found "
              + flow.getRevision());
    var source = requiredState(flow, request.getSourceStateId());
    if (!flow.getCurrentStateIds().contains(source.getId()))
      throw new KlabIllegalStateException("Transitions must start at a current state");
    var workflow = requiredWorkflowVersion(flow);
    if (ReviewStageProtocol.enabled(workflow))
      throw new KlabIllegalStateException("Use the review stage commands for this workflow");
    try (var behaviorAttachments = new BehaviorAttachments(flow, workflow, participant)) {
      var transition = workflow.getTransitions().get(request.getTransitionId());
      if (transition == null || !transition.getSourceStates().contains(source.getSchemaId()))
        throw new KlabIllegalArgumentException(
            "Transition "
                + request.getTransitionId()
                + " is not admitted from "
                + source.getSchemaId());
      if (!participant.hasAnyRole(transition.getRoles())
          || participant.getDisallowedTransitions().contains(transition.getId()))
        throw access(transition.getId());
      if (!participant.canRespondTo(source))
        throw new KlabResourceAccessException("The group response deadline has elapsed");
      requireContributor(workflow, requiredStateSchema(workflow, source.getSchemaId()), participant);
      requireTransitionActor(flow, workflow, transition, source, participant);
      requireTransitionComment(transition, request);
      if (workflow.getBehavior() == null) validateTransitionInputs(workflow, transition, source);
      var now = Instant.now();
      var transactionId =
          request.getTransactionId() == null || request.getTransactionId().isBlank()
              ? UUID.randomUUID().toString()
              : request.getTransactionId();
      WorkflowUrns.flowTransition(flowId, transactionId);
      if (flow.getHistory().stream()
          .anyMatch(transaction -> transactionId.equals(transaction.getId())))
        throw new KlabIllegalArgumentException("Duplicate transaction id " + transactionId);
      var target =
          request.getTargetState() == null ? new FlowImpl.StateImpl() : request.getTargetState();
      if (target.getOwner() == null || target.getOwner().isBlank()) {
        target.setOwner(returnsToEditor(flow, transition)
            ? flow.getOwner() : participant.getIdentity());
      }
      normalizeNewState(target, flowId, workflow, transition.getTargetState(), now);
      if (flow.getStates().containsKey(target.getId()))
        throw new KlabIllegalArgumentException("Duplicate target state id " + target.getId());
      if (workflow.getBehavior() != null && flow.getBehaviorCheckpoint() == null)
        instrumentCreation(workflow, flow, source, scope, behaviorAttachments);
      var targetSchema = requiredStateSchema(workflow, transition.getTargetState());
      instrumentTransition(workflow, flow, source, target, transition, scope, behaviorAttachments, () -> {
        proposalReviewProtocol.prepare(flow, transition, source, target, request, participant.getIdentity(),
            behaviorAttachments::payload, false);
        source.setStatus(Flow.StateStatus.CLOSED);
        source.setUpdatedAt(now);
        flow.getCurrentStateIds().remove(source.getId());
        flow.getStates().put(target.getId(), target);
        if (targetSchema.isOpen()) flow.getCurrentStateIds().add(target.getId());
        else target.setStatus(Flow.StateStatus.CLOSED);
        flow.getHistory()
            .add(
                transaction(
                    flowId,
                    transactionId,
                    transition.getId(),
                    source.getId(),
                    target.getId(),
                    participant,
                    now,
                    request.getMetadata()));
        if (flow.getCurrentStateIds().isEmpty()) flow.setStatus(Flow.Status.CLOSED);
      });
      persistMutation(flow, workflow, behaviorAttachments);
      notifyStageCreated(flow, target, workflow, targetSchema, scope);
      return project(flow, workflow, participant);
    }
  }
  public synchronized Flow.Attachment addAttachment(
      String flowId, String stateId, Flow.AttachmentUpload upload, UserScope scope) {
    var participant = WorkflowParticipant.from(scope);
    var flow = requiredActiveFlow(flowId);
    var state = requiredState(flow, stateId);
    var workflow = requiredWorkflowVersion(flow);
    var schema = requiredStateSchema(workflow, state.getSchemaId());
    if (ReviewStageProtocol.enabled(workflow)) ReviewStageProtocol.requireEditable(flow, workflow, state, participant);
    requireContributor(workflow, schema, participant);
    requireStageEditor(state, participant);
    if (state.getStatus() == Flow.StateStatus.CLOSED)
      throw new KlabIllegalStateException("Attachments cannot be added to a closed state");
    if (upload == null || upload.getContent() == null)
      throw new KlabIllegalArgumentException("Attachment content is required");
    if (upload.getExpectedRevision() >= 0 && upload.getExpectedRevision() != flow.getRevision())
      throw new KlabIllegalStateException("Flow revision conflict");
    if (state.getProposalReview() != null
        && state.getProposalReview().status() == org.integratedmodelling.klab.api.services.resources.workflow.ProposalReview.Status.IN_REVIEW
        && ("application/vnd.klab.proposal+yaml".equals(upload.getMediaType())
            || "application/vnd.klab.ontology".equals(upload.getMediaType())))
      throw new KlabIllegalStateException("Request changes before uploading a revised review candidate");
    try (var staged = new BehaviorAttachments(flow, workflow, participant)) {
      var descriptor = staged.add(state, upload);
      persistMutation(flow, workflow, staged);
      return descriptor;
    }
  }

  public byte[] getAttachment(String flowId, String attachmentId, UserScope scope) {
    var participant = WorkflowParticipant.from(scope);
    var flow = requiredFlow(flowId);
    var workflow = requiredWorkflowVersion(flow);
    var state =
        flow.getStates().values().stream()
            .filter(s -> s.getAttachments().stream().anyMatch(a -> attachmentId.equals(a.getId())))
            .filter(s -> ReviewStageProtocol.enabled(workflow)
                ? ReviewStageProtocol.canSeeStage(flow, workflow, s, participant)
                : flow.isPublicRead() || workflow.canAccess(requiredStateSchema(workflow, s.getSchemaId()), participant))
            .findFirst()
            .orElseThrow(
                () -> ReviewStageProtocol.enabled(workflow) ? access(attachmentId)
                    : new KlabIllegalArgumentException("Unknown attachment " + attachmentId));
    if (!ReviewStageProtocol.enabled(workflow) && !flow.isPublicRead()) {
      requireContributor(workflow, requiredStateSchema(workflow, state.getSchemaId()), participant);
    }
    var bytes = kbox.getWorkflowAttachment(attachmentId);
    if (bytes == null) throw new KlabIllegalStateException("Attachment payload is missing");
    return bytes;
  }

  public synchronized boolean deleteAttachment(
      String flowId, String attachmentId, UserScope scope) {
    var participant = WorkflowParticipant.from(scope);
    var flow = requiredActiveFlow(flowId);
    var workflow = requiredWorkflowVersion(flow);
    if (ReviewCycleProtocol.references(flow, attachmentId))
      throw new KlabIllegalStateException("An artifact bound to a review cycle is immutable");
    if (flow.getStates().values().stream().anyMatch(s -> s.getProposalReview() != null
        && (attachmentId.equals(s.getProposalReview().candidate().proposal().attachmentId())
            || (s.getProposalReview().candidate().ontology() != null
                && attachmentId.equals(s.getProposalReview().candidate().ontology().attachmentId())))))
      throw new KlabIllegalStateException("An artifact bound to proposal review is immutable");
    for (var state : flow.getStates().values()) {
      var attachment =
          state.getAttachments().stream()
              .filter(candidate -> attachmentId.equals(candidate.getId()))
              .findFirst()
              .orElse(null);
      if (attachment == null) continue;
      if (ReviewStageProtocol.enabled(workflow)) ReviewStageProtocol.requireEditable(flow, workflow, state, participant);
      requireContributor(workflow, requiredStateSchema(workflow, state.getSchemaId()), participant);
      requireStageEditor(state, participant);
      if (state.getStatus() == Flow.StateStatus.CLOSED)
        throw new KlabIllegalStateException("Attachments cannot be deleted from a closed state");
      state.getAttachments().remove(attachment);
      state.setUpdatedAt(Instant.now());
      persistMutation(flow, workflow);
      // Removal is committed first. Failed writes retain both descriptor and payload. Shared
      // descriptors keep the blob alive; unsuccessful GC is safe and can be retried separately.
      boolean referenced = kbox.listFlows().stream().flatMap(f -> f.getStates().values().stream())
          .flatMap(st -> st.getAttachments().stream()).anyMatch(a -> attachmentId.equals(a.getId()));
      if (!referenced && !kbox.deleteWorkflowAttachment(attachmentId))
        Logging.INSTANCE.warn("Unreferenced workflow attachment could not be garbage-collected: " + attachmentId);
      return true;
    }
    throw new KlabIllegalArgumentException("Unknown attachment " + attachmentId);
  }

  private void validateTransitionInputs(
      Workflow workflow, Workflow.TransitionSchema transition, Flow.State source) {
    validateRequiredAttachments(requiredStateSchema(workflow, source.getSchemaId()), source);
    if (!source.getAttachments().isEmpty()
        && !transition.getSourceAssetTypes().isEmpty()
        && source.getAttachments().stream()
            .filter(attachment -> attachment.getAssetType() != null)
            .noneMatch(attachment -> transition.getSourceAssetTypes().contains(attachment.getAssetType())))
      throw new KlabIllegalStateException(
          "Attached k.LAB assets are not admitted by transition " + transition.getId());
    if (!source.getAttachments().isEmpty()
        && !transition.getSourceMediaTypes().isEmpty()
        && source.getAttachments().stream()
            .noneMatch(attachment -> mediaMatches(transition.getSourceMediaTypes(), attachment.getMediaType())))
      throw new KlabIllegalStateException(
          "Attached media are not admitted by transition " + transition.getId());
  }

  private void validateRequiredAttachments(
      Workflow.StateSchema schema, Flow.State state) {
    for (var rule : schema.getAttachments()) {
      if (rule.isRequired()
          && state.getAttachments().stream()
              .noneMatch(attachment -> Objects.equals(rule.getType(), attachment.getType()))) {
        throw new KlabIllegalStateException(
            "Stage requires an attachment of type '" + rule.getType() + "'");
      }
    }
  }

  private void attachInMemory(
      Flow flow,
      Flow.State state,
      Workflow.StateSchema schema,
      Flow.AttachmentUpload upload,
      WorkflowParticipant participant) {
    if (upload == null || upload.getContent() == null || upload.getFileName() == null || upload.getFileName().isBlank()
        || upload.getMediaType() == null || upload.getMediaType().isBlank())
      throw new KlabIllegalArgumentException("Attachment content, filename and media type are required");
    validateUploadBounds(upload, state);
    var rule =
        schema.getAttachments().stream()
            .filter(candidate -> Objects.equals(candidate.getType(), upload.getType()))
            .findFirst()
            .orElseThrow(
                () ->
                    new KlabIllegalArgumentException(
                        "Attachment type " + upload.getType() + " is not admitted"));
    if (upload.getAssetType() == null) upload.setAssetType(rule.getAssetType());
    validateAttachmentRule(rule, upload, state);
    var descriptor = new FlowImpl.AttachmentImpl();
    descriptor.setId(UUID.randomUUID().toString());
    descriptor.setFlowId(flow.getId());
    descriptor.setStateId(state.getId());
    descriptor.setType(upload.getType());
    descriptor.setFileName(upload.getFileName());
    descriptor.setMediaType(upload.getMediaType());
    descriptor.setAssetType(upload.getAssetType());
    descriptor.setSize(upload.getContent().length);
    descriptor.setCreatedAt(Instant.now());
    descriptor.setCreatedBy(participant.getIdentity());
    try {
      descriptor.setChecksum(
          HexFormat.of()
              .formatHex(MessageDigest.getInstance("SHA-256").digest(upload.getContent())));
    } catch (Exception e) {
      throw new KlabIllegalStateException(e);
    }
    state.getAttachments().add(descriptor);
  }

  private void applyTransitionInMemory(
      Flow flow,
      Workflow workflow,
      Flow.TransitionRequest request,
      WorkflowParticipant participant, java.util.function.Function<String, byte[]> payload, UserScope scope, BehaviorAttachments behaviorAttachments) {
    if (ReviewStageProtocol.enabled(workflow))
      throw new KlabIllegalStateException("Create the bootstrap flow first, then use review stage commands");
    var source = requiredState(flow, request.getSourceStateId());
    if (!flow.getCurrentStateIds().contains(source.getId()))
      throw new KlabIllegalStateException("Transitions must start at the initial current state");
    var transition = workflow.getTransitions().get(request.getTransitionId());
    if (transition == null || !transition.getSourceStates().contains(source.getSchemaId()))
      throw new KlabIllegalArgumentException(
          "Transition " + request.getTransitionId() + " is not admitted from " + source.getSchemaId());
    if (!participant.hasAnyRole(transition.getRoles())
        || participant.getDisallowedTransitions().contains(transition.getId()))
      throw access(transition.getId());
    if (!participant.canRespondTo(source))
      throw new KlabResourceAccessException("The group response deadline has elapsed");
    requireContributor(workflow, requiredStateSchema(workflow, source.getSchemaId()), participant);
    requireTransitionActor(flow, workflow, transition, source, participant);
    requireTransitionComment(transition, request);
    if (workflow.getBehavior() == null) validateTransitionInputs(workflow, transition, source);
    var now = Instant.now();
    var target = request.getTargetState() == null ? new FlowImpl.StateImpl() : request.getTargetState();
    request.setTargetState(target);
    if (target.getOwner() == null || target.getOwner().isBlank())
      target.setOwner(returnsToEditor(flow, transition)
          ? flow.getOwner() : participant.getIdentity());
    normalizeNewState(target, flow.getId(), workflow, transition.getTargetState(), now);
    if (flow.getStates().containsKey(target.getId()))
      throw new KlabIllegalArgumentException("Duplicate target state id " + target.getId());
    if (workflow.getBehavior() != null && flow.getBehaviorCheckpoint() == null)
      instrumentCreation(workflow, flow, source, scope, behaviorAttachments);
    instrumentTransition(workflow, flow, source, target, transition, scope, behaviorAttachments, () -> {
      proposalReviewProtocol.prepare(flow, transition, source, target, request, participant.getIdentity(), payload, true);
      source.setStatus(Flow.StateStatus.CLOSED);
      source.setUpdatedAt(now);
      flow.getCurrentStateIds().remove(source.getId());
      flow.getStates().put(target.getId(), target);
      if (requiredStateSchema(workflow, target.getSchemaId()).isOpen())
        flow.getCurrentStateIds().add(target.getId());
      else target.setStatus(Flow.StateStatus.CLOSED);
      var transactionId =
          request.getTransactionId() == null || request.getTransactionId().isBlank()
              ? UUID.randomUUID().toString()
              : request.getTransactionId();
      flow.getHistory()
          .add(
              transaction(
                  flow.getId(),
                  transactionId,
                  transition.getId(),
                  source.getId(),
                  target.getId(),
                  participant,
                  now,
                  request.getMetadata()));
      if (flow.getCurrentStateIds().isEmpty()) flow.setStatus(Flow.Status.CLOSED);
    });
    flow.setRevision(2);
    flow.setUpdatedAt(now);
  }

  private void validateAttachmentRule(
      Workflow.AttachmentRule rule, Flow.AttachmentUpload upload, Flow.State state) {
    if (rule.getAssetType() != null && rule.getAssetType() != upload.getAssetType())
      throw new KlabIllegalArgumentException("Wrong k.LAB asset type for " + rule.getType());
    if (rule.getMediaType() != null
        && !mediaMatches(java.util.Set.of(rule.getMediaType()), upload.getMediaType()))
      throw new KlabIllegalArgumentException("Wrong media type for " + rule.getType());
    long count =
        state.getAttachments().stream()
            .filter(a -> Objects.equals(a.getType(), rule.getType()))
            .count();
    if (rule.getArity() >= 0 && count >= rule.getArity())
      throw new KlabIllegalStateException("Attachment arity exceeded for " + rule.getType());
  }

  private boolean mediaMatches(java.util.Set<String> admitted, String actual) {
    if (actual == null) return false;
    return admitted.stream()
        .anyMatch(
            m ->
                "*/*".equals(m)
                    || m.equals(actual)
                    || (m.endsWith("/*") && actual.startsWith(m.substring(0, m.length() - 1))));
  }

  private Flow project(Flow stored, Workflow workflow, WorkflowParticipant participant) {
    Flow copy = Utils.Json.parseObject(Utils.Json.asString(stored), Flow.class);
    ReviewWorkflowNotifications.strip(copy);
    copy.setBehaviorCheckpoint(null);
    copy.getStates().values().forEach(state -> state.setBehaviorCheckpoint(null));
    // Apply privacy even to public flows and owners: another author's drafts never leave the server.
    copy.setReviewCycles(ReviewCycleProtocol.visible(stored, workflow, participant));
    if (ReviewStageProtocol.enabled(workflow)) {
      copy.getStates().entrySet().removeIf(e -> !ReviewStageProtocol.canSeeStage(stored, workflow, e.getValue(), participant));
      copy.getCurrentStateIds().removeIf(id -> !copy.getStates().containsKey(id));
      copy.getHistory().removeIf(t -> (t.getSourceStateId() != null && !copy.getStates().containsKey(t.getSourceStateId()))
          || !copy.getStates().containsKey(t.getTargetStateId()));
      return copy;
    }
    if (stored.isPublicRead()) return copy;
    boolean adminOrOwner =
        participant.getRoles().contains(WorkflowRole.ADMIN)
            || Objects.equals(stored.getOwner(), participant.getIdentity());
    if (!adminOrOwner)
      copy.getStates()
          .entrySet()
          .removeIf(
              e ->
                  !workflow.canAccess(
                      workflow.getStates().get(e.getValue().getSchemaId()), participant));
    copy.getCurrentStateIds()
        .removeIf(
            id -> {
              var state = copy.getStates().get(id);
              boolean admin = participant.getRoles().contains(WorkflowRole.ADMIN);
              return state == null
                  || (!admin
                      && !workflow.canAccess(
                          workflow.getStates().get(state.getSchemaId()), participant))
                  || (!state.getAssignees().isEmpty()
                      && !state.getAssignees().contains(participant.getIdentity())
                      && !admin);
            });
    copy.getHistory()
        .removeIf(
            t ->
                (t.getSourceStateId() != null
                        && !copy.getStates().containsKey(t.getSourceStateId()))
                    || !copy.getStates().containsKey(t.getTargetStateId()));
    return copy;
  }

  private boolean canSee(Flow flow, Workflow workflow, WorkflowParticipant participant) {
    if (ReviewStageProtocol.enabled(workflow))
      return participant.isAuthenticated() && flow.getStates().values().stream()
          .anyMatch(s -> ReviewStageProtocol.canSeeStage(flow, workflow, s, participant));
    return flow.isPublicRead()
        || participant.getRoles().contains(WorkflowRole.ADMIN)
        || Objects.equals(flow.getOwner(), participant.getIdentity())
        || flow.getStates().values().stream()
            .anyMatch(
                s -> workflow.canAccess(workflow.getStates().get(s.getSchemaId()), participant));
  }

  private boolean canInspectWorkflow(Workflow workflow, WorkflowParticipant participant) {
    return participant.isWorkflowPermitted(workflow)
        || workflow.getStates().values().stream()
            .anyMatch(state -> workflow.canAccess(state, participant))
        || kbox.listFlows().stream()
            .anyMatch(
                flow ->
                    flow.isPublicRead() && Objects.equals(flow.getWorkflowId(), workflow.getId()));
  }

  private void requireManager(
      Workflow workflow, Workflow.StateSchema schema, WorkflowParticipant participant) {
    if (!workflow.canAccess(schema, participant)
        || !participant.hasAnyRole(schema.getManagerRoles())) throw access(schema.getId());
  }

  private void requireContributor(
      Workflow workflow, Workflow.StateSchema schema, WorkflowParticipant participant) {
    if (!workflow.canAccess(schema, participant)) throw access(schema.getId());
  }

  private void validateUploadBounds(Flow.AttachmentUpload upload, Flow.State state) {
    int limit = "application/vnd.klab.proposal+yaml".equals(upload.getMediaType())
        ? ProposalReview.MAX_PROPOSAL_BYTES : "application/vnd.klab.ontology".equals(upload.getMediaType())
            ? ProposalReview.MAX_ONTOLOGY_BYTES : ProposalReview.MAX_UPLOAD_BYTES;
    if (upload.getContent().length > limit || state.getAttachments().size() >= ProposalReview.MAX_STAGE_ATTACHMENTS
        || state.getAttachments().stream().mapToLong(Flow.Attachment::getSize).sum()
            + upload.getContent().length > ProposalReview.MAX_STAGE_BYTES)
      throw new KlabIllegalArgumentException("Workflow attachment byte/count limit exceeded");
  }

  private void requireTransitionActor(Flow flow, Workflow workflow, Workflow.TransitionSchema transition,
      Flow.State state, WorkflowParticipant participant) {
    if (!canTransitionAs(flow, workflow, transition, state, participant)) throw access(state.getId());
  }

  private static boolean commentRequired(Workflow.TransitionSchema transition) {
    return Boolean.TRUE.equals(transition.getMetadata().get("commentRequired"));
  }

  private static void requireTransitionComment(Workflow.TransitionSchema transition, Flow.TransitionRequest request) {
    if (!commentRequired(transition)) return;
    var comment = request.getMetadata() == null ? null : request.getMetadata().get("comment");
    if (!(comment instanceof String text) || text.isBlank() || text.length() > 16000)
      throw new KlabIllegalStateException("A decision comment of up to 16000 characters is required.");
  }

  private boolean canTransitionAs(Flow flow, Workflow workflow, Workflow.TransitionSchema transition,
      Flow.State state, WorkflowParticipant participant) {
    var operation = transition.getMetadata().get(ProposalReviewProtocol.OPERATION);
    boolean assignedReviewer = participant.getRoles().contains(WorkflowRole.REVIEWER)
        && state.getAssignees().contains(participant.getIdentity())
        && transition.getRoles().contains(WorkflowRole.REVIEWER)
        && requiredStateSchema(workflow, state.getSchemaId()).getContributorRoles().contains(WorkflowRole.REVIEWER)
        && (operation != null && !"SUBMIT".equals(operation.toString())
            || flow.getAssetType() == KlabAsset.KnowledgeClass.RESOURCE
            || "asset-review".equals(workflow.getId()));
    return assignedReviewer || stageEditor(state, participant);
  }

  private static boolean returnsToEditor(Flow flow, Workflow.TransitionSchema transition) {
    return "REQUEST_CHANGES".equals(transition.getMetadata().get(ProposalReviewProtocol.OPERATION))
        || flow.getAssetType() == KlabAsset.KnowledgeClass.RESOURCE
            && "request-changes".equals(transition.getId());
  }

  private void requireStageEditor(Flow.State state, WorkflowParticipant participant) {
    if (!stageEditor(state, participant)) throw access(state.getId());
  }

  private boolean stageEditor(Flow.State state, WorkflowParticipant participant) {
    boolean admin = participant.getRoles().contains(WorkflowRole.ADMIN);
    boolean owner = Objects.equals(state.getOwner(), participant.getIdentity());
    boolean assignedEditor =
        participant.getRoles().contains(WorkflowRole.EDITOR)
            && state.getAssignees().contains(participant.getIdentity());
    return admin || owner || assignedEditor;
  }

  private void normalizeNewState(Flow.State state, String flowId, Workflow workflow, String schemaId, Instant now) {
    ReviewWorkflowNotifications.requirePublicMetadata(state.getMetadata());
    if (RESOURCE_REVIEW.equals(workflow.getId())) {
      if (state.getTitle() == null || state.getTitle().isBlank()) {
        var title = schemaId.replace('-', ' ').replace('_', ' ');
        state.setTitle(title.substring(0, 1).toUpperCase(java.util.Locale.ROOT) + title.substring(1));
      }
      if (state.getDescription() == null || state.getDescription().isBlank()) {
        state.setDescription(requiredStateSchema(workflow, schemaId).getDescription());
      }
    }
    state.setId(
        state.getId() == null || state.getId().isBlank()
            ? UUID.randomUUID().toString()
            : state.getId());
    state.setFlowId(flowId);
    state.setSchemaId(schemaId);
    state.setStatus(Flow.StateStatus.OPEN);
    if (state.getAttachments() != null && !state.getAttachments().isEmpty())
      throw new KlabIllegalArgumentException("Upload payloads through the attachment API; supplied descriptors are not trusted");
    state.setAttachments(new ArrayList<>());
    state.setProposalReview(null);
    state.setBehaviorCheckpoint(null);
    state.setCreatedAt(now);
    state.setUpdatedAt(now);
  }

  private Flow.Transaction transaction(
      String flowId,
      String transactionId,
      String transition,
      String source,
      String target,
      WorkflowParticipant participant,
      Instant now,
      java.util.Map<String, Object> metadata) {
    var ret = new FlowImpl.TransactionImpl();
    ret.setId(transactionId == null ? UUID.randomUUID().toString() : transactionId);
    ret.setFlowId(flowId);
    ret.setTransitionId(transition);
    ret.setSourceStateId(source);
    ret.setTargetStateId(target);
    ret.setActor(participant.getIdentity());
    ret.setTimestamp(now);
    ReviewWorkflowNotifications.requirePublicMetadata(metadata);
    ret.setMetadata(metadata == null ? Metadata.create() : Metadata.create(metadata));
    return ret;
  }

  private void notifyStageCreated(
      Flow flow,
      Flow.State stage,
      Workflow workflow,
      Workflow.StateSchema stageSchema,
      UserScope scope) {
    try {
      stageLifecycleHandler.afterStageCreated(
          lifecycleContext(flow, stage, workflow, stageSchema, scope));
    } catch (Exception e) {
      Logging.INSTANCE.error(
          "Workflow stage "
              + stage.getId()
              + " was created, but its post-creation action failed",
          e);
    }
  }

  private void notifyStageDeleting(
      Flow flow,
      Flow.State stage,
      Workflow workflow,
      Workflow.StateSchema stageSchema,
      UserScope scope) {
    try {
      stageLifecycleHandler.beforeStageDeleted(
          lifecycleContext(flow, stage, workflow, stageSchema, scope));
    } catch (Exception e) {
      throw new KlabIllegalStateException(
          new Exception(
              "Pre-deletion action failed for workflow stage " + stage.getId(), e));
    }
  }

  private WorkflowStageLifecycleHandler.Context lifecycleContext(
      Flow flow,
      Flow.State stage,
      Workflow workflow,
      Workflow.StateSchema stageSchema,
      UserScope scope) {
    var flowSnapshot = Utils.Json.parseObject(Utils.Json.asString(flow), Flow.class);
    var workflowSnapshot = Utils.Json.parseObject(Utils.Json.asString(workflow), Workflow.class);
    return new WorkflowStageLifecycleHandler.Context(
        flowSnapshot,
        flowSnapshot.getStates().get(stage.getId()),
        workflowSnapshot,
        workflowSnapshot.getStates().get(stageSchema.getId()),
        scope);
  }

  private void persistMutation(Flow flow, Workflow workflow) {
    persistMutation(flow, workflow, null);
  }

  private void persistMutation(Flow flow, Workflow workflow, BehaviorAttachments attachments) {
    if (attachments != null) attachments.write();
    long expectedRevision = flow.getRevision();
    if (expectedRevision == Long.MAX_VALUE) throw new KlabIllegalStateException("Workflow revision exhausted");
    flow.setRevision(expectedRevision + 1);
    flow.setUpdatedAt(Instant.now());
    if (!kbox.compareAndSetFlow(flow, expectedRevision))
      throw new KlabIllegalStateException("Workflow revision conflict or conditional persistence failed");
    if (attachments != null) attachments.committed();
    synchronizeResourceInfo(flow, workflow);
    if (flow.getStatus() == Flow.Status.CLOSED) workflowChanged(flow);
  }

  private void synchronizeResourceInfo(Flow flow, Workflow workflow) {
    // The shared asset catalog is not a private workflow projection. Do not advertise the
    // creator-only bootstrap, its stage coordinates or creator through that separate surface.
    if (ReviewStageProtocol.enabled(workflow)
        && ReviewStageProtocol.phase(flow) == org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.Phase.BOOTSTRAP) return;
    var summary = reviewSummary(flow, workflow);
    if (!kbox.updateResourceInfoForFlow(flow, summary.stage(), summary.reviewStatus()))
      throw new KlabIllegalStateException(
          "Cannot update workflow catalog for target asset " + flow.getAssetUrn());
  }

  /**
   * Read an optional review result from state-schema metadata; active flows default to REVIEWING.
   */
  private ReviewSummary reviewSummary(Flow flow, Workflow workflow) {
    var summary = new ReviewSummary(ResourceInfo.Stage.REVIEWING, 1);
    Flow.State relevant = null;
    if (!flow.getCurrentStateIds().isEmpty()) {
      relevant =
          flow.getCurrentStateIds().stream()
              .map(flow.getStates()::get)
              .filter(Objects::nonNull)
              .max(
                  java.util.Comparator.comparing(
                      Flow.State::getUpdatedAt,
                      java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder())))
              .orElse(null);
    } else if (!flow.getHistory().isEmpty()) {
      relevant =
          flow.getStates()
              .get(flow.getHistory().get(flow.getHistory().size() - 1).getTargetStateId());
    }
    if (relevant == null) return summary;
    var schema = workflow.getStates().get(relevant.getSchemaId());
    if (schema == null) return summary;
    var stageValue = schema.getMetadata().get("resourceStage");
    var statusValue = schema.getMetadata().get("reviewStatus");
    ResourceInfo.Stage stage = summary.stage();
    int status = summary.reviewStatus();
    if (stageValue != null) {
      try {
        stage = ResourceInfo.Stage.valueOf(stageValue.toString().trim().toUpperCase());
      } catch (IllegalArgumentException ignored) {
        throw new KlabIllegalStateException(
            "Invalid resourceStage metadata in workflow state " + schema.getId());
      }
    }
    if (statusValue instanceof Number number) status = number.intValue();
    else if (statusValue != null) {
      try {
        status = Integer.parseInt(statusValue.toString());
      } catch (NumberFormatException ignored) {
        throw new KlabIllegalStateException(
            "Invalid reviewStatus metadata in workflow state " + schema.getId());
      }
    } else if (stageValue != null) status = stage.status;
    return new ReviewSummary(stage, status);
  }

  private record ReviewSummary(ResourceInfo.Stage stage, int reviewStatus) {}

  private void instrumentCreation(Workflow workflow, Flow flow, Flow.State initial, UserScope scope, BehaviorAttachments behaviorAttachments) {
    if (workflow.getBehavior() == null) return;
    var init = workflow.getTransitions().get(flow.getHistory().getFirst().getTransitionId());
    try (var session = behaviorBridge.open(workflow, flow, initial, scope, behaviorAttachments)) {
      session.invoke(init.getActions(), initial, init);
      session.invoke(workflow.getStates().get(initial.getSchemaId()).getOnStart(), initial, init);
      session.checkpoint(initial);
    }
  }

  private void instrumentStart(Workflow workflow, Flow flow, Flow.State state, UserScope scope, BehaviorAttachments behaviorAttachments) {
    if (workflow.getBehavior() == null) return;
    try (var session = behaviorBridge.open(workflow, flow, state, scope, behaviorAttachments)) {
      session.invoke(workflow.getStates().get(state.getSchemaId()).getOnStart(), state, null);
      session.checkpoint(state);
    }
  }

  private void instrumentTransition(Workflow workflow, Flow flow, Flow.State source, Flow.State target,
      Workflow.TransitionSchema transition, UserScope scope, BehaviorAttachments behaviorAttachments, Runnable advance) {
    if (workflow.getBehavior() == null) {
      advance.run();
      if (!workflow.getStates().get(target.getSchemaId()).isOpen())
        validateRequiredAttachments(workflow.getStates().get(target.getSchemaId()), target);
      return;
    }
    try (var session = behaviorBridge.open(workflow, flow, source, scope, behaviorAttachments)) {
      session.invoke(workflow.getStates().get(source.getSchemaId()).getOnCommit(), source, transition);
      session.invoke(transition.getActions(), source, transition);
      validateTransitionInputs(workflow, transition, source);
      session.checkpoint(source);
      advance.run();
      session.invoke(workflow.getStates().get(target.getSchemaId()).getOnStart(), target, transition);
      if (!workflow.getStates().get(target.getSchemaId()).isOpen())
        validateRequiredAttachments(workflow.getStates().get(target.getSchemaId()), target);
      session.checkpoint(target);
    }
  }

  public synchronized List<WorkflowBehavior.AvailableAction> getActions(String flowId,
      String stateId, UserScope scope) {
    var flow = requiredActiveFlow(flowId);
    var workflow = requiredWorkflowVersion(flow);
    var state = requireActionStage(flow, workflow, stateId, scope);
    var actions = new ArrayList<WorkflowBehavior.AvailableAction>();
    if (workflow.getBehavior() != null) {
      try (var session = behaviorBridge.open(workflow, flow, state, scope)) {
        actions.addAll(session.available(state));
      }
    }
    if (canDeclareCommunityReview(flow, workflow, WorkflowParticipant.from(scope))) {
      actions.add(new WorkflowBehavior.AvailableAction("community-review", flow.isCommunityReview()
          ? "Close community review" : "Open community review", "community-review", List.of(), flow.getRevision()));
    }
    return actions;
  }

  public synchronized Flow executeAction(String flowId, String stateId, String actionId,
      WorkflowBehavior.ActionRequest request, UserScope scope) {
    var participant = WorkflowParticipant.from(scope);
    var flow = requiredActiveFlow(flowId);
    var workflow = requiredWorkflowVersion(flow);
    try (var behaviorAttachments = new BehaviorAttachments(flow, workflow, participant)) {
      var state = requireActionStage(flow, workflow, stateId, scope);
      if (request == null || request.expectedRevision() != flow.getRevision())
        throw new KlabIllegalStateException("Flow revision conflict");
      if ("community-review".equals(actionId)) {
        if (!canDeclareCommunityReview(flow, workflow, participant)) throw access(actionId);
        flow.setCommunityReview(!flow.isCommunityReview());
        state.setUpdatedAt(Instant.now());
        persistMutation(flow, workflow);
        return project(flow, workflow, participant);
      }
      var binding = workflow.getStates().get(state.getSchemaId()).getActions().stream()
          .filter(action -> Objects.equals(action.id(), actionId)).findFirst()
          .orElseThrow(() -> new KlabIllegalArgumentException("Unknown stage action " + actionId));
      try (var session = behaviorBridge.open(workflow, flow, state, scope, behaviorAttachments)) {
        session.execute(binding, state, request.parameters());
      }
      state.setUpdatedAt(Instant.now());
      persistMutation(flow, workflow, behaviorAttachments);
      return project(flow, workflow, WorkflowParticipant.from(scope));
    }
  }

  private static boolean canDeclareCommunityReview(Flow flow, Workflow workflow, WorkflowParticipant actor) {
    if (!actor.isAuthenticated() || !actor.hasAnyRole(Set.of(WorkflowRole.EDITOR)) || flow.getAssetType() == null
        || ReviewStageProtocol.enabled(workflow) && ReviewStageProtocol.phase(flow)
            == org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.Phase.BOOTSTRAP) return false;
    return switch (flow.getAssetType()) {
      case PROJECT, ONTOLOGY, NAMESPACE, BEHAVIOR, APPLICATION, SCRIPT, TESTCASE, OBSERVATION_STRATEGY_DOCUMENT -> true;
      default -> false;
    };
  }

  private Flow.State requireActionStage(Flow flow, Workflow workflow, String stateId, UserScope scope) {
    var state = requiredState(flow, stateId);
    var participant = WorkflowParticipant.from(scope);
    if (ReviewStageProtocol.enabled(workflow)) ReviewStageProtocol.requireEditable(flow, workflow, state, participant);
    requireContributor(workflow, requiredStateSchema(workflow, state.getSchemaId()), participant);
    requireStageEditor(state, participant);
    if (state.getStatus() != Flow.StateStatus.OPEN || !flow.getCurrentStateIds().contains(stateId)
        || !participant.canRespondTo(state)) throw access(stateId);
    return state;
  }

  /** New blobs precede aggregate publication; failed mutations reclaim only their own blobs. */
  private final class BehaviorAttachments implements WorkflowBehaviorBridge.Attachments, AutoCloseable {
    private final Flow flow;
    private final Workflow workflow;
    private final WorkflowParticipant participant;
    private final java.util.Map<String, byte[]> supplied = new java.util.LinkedHashMap<>();
    private final java.util.Map<String, byte[]> pending = new java.util.LinkedHashMap<>();
    private final java.util.Map<String, String> stages = new java.util.LinkedHashMap<>();
    private final java.util.Set<String> written = new java.util.LinkedHashSet<>();
    private final java.util.Set<String> removed = new java.util.LinkedHashSet<>();
    private boolean committed;

    private BehaviorAttachments(Flow flow, Workflow workflow, WorkflowParticipant participant) {
      this.flow = flow; this.workflow = workflow; this.participant = participant;
    }

    public Flow.Attachment add(Flow.State stage, Flow.AttachmentUpload upload) {
      if (ReviewStageProtocol.enabled(workflow)) ReviewStageProtocol.requireEditable(flow, workflow, stage, participant);
      if (upload == null || upload.getFileName() == null || upload.getFileName().isBlank()
          || upload.getMediaType() == null || upload.getMediaType().isBlank())
        throw new KlabIllegalArgumentException("Attachment filename and media type are required");
      if (stage.getStatus() == Flow.StateStatus.CLOSED)
        throw new KlabIllegalStateException("Attachments cannot be added to a closed stage");
      if (stage.getProposalReview() != null
          && stage.getProposalReview().status() == ProposalReview.Status.IN_REVIEW
          && ("application/vnd.klab.proposal+yaml".equals(upload.getMediaType())
              || "application/vnd.klab.ontology".equals(upload.getMediaType())))
        throw new KlabIllegalStateException("Request changes before replacing a review candidate");
      var schema = requiredStateSchema(workflow, stage.getSchemaId());
      if (upload.getAssetType() == null) schema.getAttachments().stream()
          .filter(rule -> Objects.equals(rule.getType(), upload.getType())).findFirst()
          .ifPresent(rule -> upload.setAssetType(rule.getAssetType()));
      attachInMemory(flow, stage, schema, upload, participant);
      var descriptor = stage.getAttachments().getLast();
      pending.put(descriptor.getId(), upload.getContent().clone());
      stages.put(descriptor.getId(), stage.getId());
      stage.setUpdatedAt(Instant.now());
      return descriptor;
    }

    private byte[] payload(String id) {
      byte[] value = pending.get(id);
      if (value == null) value = supplied.get(id);
      if (value == null) value = kbox.getWorkflowAttachment(id);
      return value == null ? null : value.clone();
    }

    public byte[] read(Flow.State stage, String id) {
      if (ReviewStageProtocol.enabled(workflow) && !ReviewStageProtocol.canSeeStage(flow, workflow, stage, participant)) throw access(stage.getId());
      if (stage.getAttachments().stream().noneMatch(attachment -> Objects.equals(id, attachment.getId())))
        throw new KlabIllegalArgumentException("Attachment does not belong to this stage");
      var value = payload(id);
      if (value == null) throw new KlabIllegalStateException("Attachment payload is missing");
      return value;
    }

    public boolean remove(Flow.State stage, String id) {
      if (ReviewStageProtocol.enabled(workflow)) ReviewStageProtocol.requireEditable(flow, workflow, stage, participant);
      if (stage.getStatus() == Flow.StateStatus.CLOSED)
        throw new KlabIllegalStateException("Attachments cannot be removed from a closed stage");
      if (ReviewCycleProtocol.references(flow, id))
        throw new KlabIllegalStateException("An artifact bound to a review cycle is immutable");
      if (flow.getStates().values().stream().anyMatch(state -> state.getProposalReview() != null
          && (Objects.equals(id, state.getProposalReview().candidate().proposal().attachmentId())
              || (state.getProposalReview().candidate().ontology() != null
                  && Objects.equals(id, state.getProposalReview().candidate().ontology().attachmentId())))))
        throw new KlabIllegalStateException("An artifact bound to proposal review is immutable");
      boolean found = stage.getAttachments().removeIf(attachment -> Objects.equals(id, attachment.getId()));
      if (found) {
        boolean referenced = flow.getStates().values().stream().flatMap(value -> value.getAttachments().stream())
            .anyMatch(attachment -> Objects.equals(id, attachment.getId()));
        if (!referenced && pending.remove(id) != null) stages.remove(id);
        else removed.add(id);
        stage.setUpdatedAt(Instant.now());
      }
      return found;
    }

    private void write() {
      for (var entry : pending.entrySet()) {
        // Track attempted writes too, since a storage exception can follow a successful write.
        written.add(entry.getKey());
        if (!kbox.putWorkflowAttachment(entry.getKey(), flow.getId(), stages.get(entry.getKey()), entry.getValue()))
          throw new KlabIllegalStateException("Cannot persist behavior attachment " + entry.getKey());
      }
    }

    private void committed() {
      committed = true;
      for (var id : removed) {
        boolean referenced = kbox.listFlows().stream().flatMap(value -> value.getStates().values().stream())
            .flatMap(state -> state.getAttachments().stream()).anyMatch(attachment -> id.equals(attachment.getId()));
        if (!referenced && kbox.getWorkflowAttachment(id) != null && !kbox.deleteWorkflowAttachment(id))
          Logging.INSTANCE.warn("Unreferenced behavior attachment could not be garbage-collected: " + id);
      }
    }

    @Override public void close() {
      if (!committed && !written.isEmpty()) {
        java.util.Set<String> referenced;
        try {
          // A backend exception may follow a successful conditional write. Never delete a
          // payload that a committed aggregate references, including after an uncertain result.
          referenced = kbox.listFlows().stream().flatMap(f -> f.getStates().values().stream())
              .flatMap(s -> s.getAttachments().stream()).map(Flow.Attachment::getId)
              .collect(java.util.stream.Collectors.toSet());
        } catch (RuntimeException unavailable) {
          Logging.INSTANCE.warn("Attachment outcome cannot be checked; retaining payloads for safe recovery");
          return;
        }
        for (var id : written) if (!referenced.contains(id) && !kbox.deleteWorkflowAttachment(id))
          Logging.INSTANCE.warn("Uncommitted behavior attachment cleanup failed: " + id);
      }
    }
  }

  private Flow requiredFlow(String id) {
    var ret = kbox.getFlow(id);
    if (ret == null) throw new KlabIllegalArgumentException("Unknown flow " + id);
    requireResourceReview(ret.getAssetType());
    hydrateCoordinates(ret);
    return ret;
  }

  private void requireResourceReview(KlabAsset.KnowledgeClass assetType) {
    if (assetType == KlabAsset.KnowledgeClass.RESOURCE && !resourceReviewEnabled)
      throw new KlabResourceAccessException("Resource review requires a remote Resources service with a service certificate");
  }

  private void hydrateCoordinates(Flow flow) {
    flow.getStates()
        .values()
        .forEach(
            state -> {
              state.setFlowId(flow.getId());
              state.getAttachments().forEach(attachment -> attachment.setFlowId(flow.getId()));
            });
    flow.getHistory().forEach(transaction -> transaction.setFlowId(flow.getId()));
  }

  private void requireAdmin(WorkflowParticipant participant) {
    if (!participant.getRoles().contains(WorkflowRole.ADMIN))
      throw access("workflow administration");
  }

  private Flow requiredActiveFlow(String id) {
    var ret = Utils.Json.parseObject(Utils.Json.asString(requiredFlow(id)), Flow.class);
    if (ret.getStatus() != Flow.Status.ACTIVE)
      throw new KlabIllegalStateException("Flow " + id + " is closed");
    return ret;
  }

  private Flow.State requiredState(Flow flow, String id) {
    var ret = flow.getStates().get(id);
    if (ret == null) throw new KlabIllegalArgumentException("Unknown state " + id);
    return ret;
  }

  private Workflow.StateSchema requiredStateSchema(Workflow workflow, String id) {
    var ret = workflow.getStates().get(id);
    if (ret == null) throw new KlabIllegalArgumentException("Unknown state schema " + id);
    return ret;
  }

  private Workflow requiredWorkflowVersion(Flow flow) {
    var ret = kbox.getWorkflow(flow.getWorkflowId(), flow.getWorkflowVersion());
    if (ret == null)
      throw new KlabIllegalStateException(
          "Missing workflow schema " + flow.getWorkflowId() + "@" + flow.getWorkflowVersion());
    return ret;
  }

  private KlabResourceAccessException access(String object) {
    return new KlabResourceAccessException("Workflow access denied for " + object);
  }

  /** Avoid allocating a mutable map for the common INIT transaction. */
  private static final class MapCopy {
    private static java.util.Map<String, Object> empty() {
      return java.util.Map.of();
    }
  }
}
