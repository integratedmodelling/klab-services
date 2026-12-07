package org.integratedmodelling.resources.server.controllers;

import org.integratedmodelling.klab.api.documentation.FlowChart;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.security.Principal;
import java.util.Base64;
import java.util.List;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.resources.workflow.Flow;
import org.integratedmodelling.klab.api.services.resources.workflow.Workflow;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.resources.workflow.WorkflowManager;
import org.integratedmodelling.resources.server.ResourcesServer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/** Minimal authenticated REST surface for workflow schemas, flow tasks, transitions and blobs. */
@RestController
@Tag(
    name = "Workflows",
    description = "Workflow definitions, flows, states, transitions, and attachments")
@Secured(Role.USER)
public class WorkflowController {

  @Autowired private ResourcesServer resourcesServer;

  @GetMapping(ServicesAPI.RESOURCES.FLOW_ACTIONS)
  public List<org.integratedmodelling.klab.api.services.resources.workflow.WorkflowBehavior.AvailableAction> actions(
      @PathVariable String flowId, @PathVariable String stateId, Principal principal) {
    return resourcesServer.klabService().getFlowActions(flowId, stateId, userScope(principal));
  }

  @PostMapping(ServicesAPI.RESOURCES.FLOW_ACTION)
  public Flow executeAction(@PathVariable String flowId, @PathVariable String stateId,
      @PathVariable String actionId,
      @RequestBody org.integratedmodelling.klab.api.services.resources.workflow.WorkflowBehavior.ActionRequest request,
      Principal principal) {
    return resourcesServer.klabService().executeFlowAction(flowId, stateId, actionId, request, userScope(principal));
  }

  @Operation(summary = "List known workflows", description = "List workflow schemas visible to the caller")
  @GetMapping(ServicesAPI.RESOURCES.WORKFLOWS)
  public List<Workflow> listWorkflows(Principal principal) {
    return resourcesServer.klabService().list(Workflow.class, userScope(principal));
  }

  @Operation(summary = "Get a workflow diagram", description = "Return an ELK-layout FlowChart")
  @GetMapping(value = ServicesAPI.RESOURCES.WORKFLOW + "/flowchart", produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<FlowChart> flowchart(@PathVariable String workflowId, Principal principal) {
    var workflow = getWorkflow(workflowId, principal);
    return workflow == null ? ResponseEntity.notFound().build()
        : ResponseEntity.ok().header("Cache-Control", "private, no-store")
            .body(resourcesServer.klabService().flowCharts().layout(workflow));
  }

  @Operation(summary = "Render a workflow diagram", description = "Return an ELK-layout PNG")
  @GetMapping(value = ServicesAPI.RESOURCES.WORKFLOW + "/flowchart.png", produces = MediaType.IMAGE_PNG_VALUE)
  public ResponseEntity<byte[]> flowchartImage(@PathVariable String workflowId, Principal principal) {
    var workflow = getWorkflow(workflowId, principal);
    return workflow == null ? ResponseEntity.notFound().build()
        : ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).header("Cache-Control", "private, no-store")
            .body(resourcesServer.klabService().flowCharts().png(workflow));
  }

  @Operation(summary = "Get a workflow", description = "Return a workflow definition by identifier")
  @GetMapping(ServicesAPI.RESOURCES.WORKFLOW)
  public Workflow getWorkflow(@PathVariable String workflowId, Principal principal) {
    return resourcesServer.klabService().getWorkflow(workflowId, userScope(principal));
  }

  /** A read-only admission hint. Creation rechecks all policy and target-asset access. */
  public record CreationOptions(boolean canCreate, List<String> initialStateIds, String version) {}

  @GetMapping(ServicesAPI.RESOURCES.WORKFLOW + "/creation")
  public ResponseEntity<CreationOptions> creationOptions(@PathVariable String workflowId, Principal principal) {
    var scope = userScope(principal);
    var workflow = resourcesServer.klabService().getWorkflow(workflowId, scope);
    var actor = org.integratedmodelling.klab.api.services.resources.workflow.WorkflowParticipant.from(scope);
    var initialStates = actor.isAuthenticated() && actor.isWorkflowPermitted(workflow)
        ? workflow.getTransitions().values().stream()
            .filter(t -> t.getSourceStates().contains(Workflow.INIT)
                && actor.hasAnyRole(t.getRoles()) && !actor.getDisallowedTransitions().contains(t.getId()))
            .map(Workflow.TransitionSchema::getTargetState)
            .filter(id -> workflow.canAccess(workflow.getStates().get(id), actor)).distinct().toList()
        : List.<String>of();
    return ResponseEntity.ok().header("Cache-Control", "private, no-store")
        .body(new CreationOptions(!initialStates.isEmpty(), initialStates, workflow.getVersion()));
  }
  @Operation(
      summary = "Create a flow",
      description = "Start a flow from a workflow and its initial state")
  @PostMapping(ServicesAPI.RESOURCES.FLOWS)
  public Flow createFlow(
      @RequestParam String workflowId, @RequestBody Flow.State initialState, Principal principal) {
    return resourcesServer.klabService().createFlow(workflowId, initialState, userScope(principal));
  }

  @Operation(
      summary = "Initialize a flow atomically",
      description =
          "Validate the initial stage, attachments, and first transition before persisting anything")
  @PostMapping(ServicesAPI.RESOURCES.FLOW_INITIALIZATION)
  public Flow initializeFlow(
      @RequestParam String workflowId,
      @RequestBody Flow.InitializationRequest request,
      Principal principal) {
    return resourcesServer.klabService().initializeFlow(workflowId, request, userScope(principal));
  }

  @Operation(
      summary = "List flows",
      description = "List flows visible to the caller, optionally including closed flows")
  @GetMapping(ServicesAPI.RESOURCES.FLOWS)
  public List<Flow> listFlows(
      @RequestParam(defaultValue = "false") boolean includeClosed, Principal principal) {
    return resourcesServer.klabService().getFlows(includeClosed, userScope(principal));
  }

  @GetMapping(ServicesAPI.RESOURCES.FLOWS + "/catalog")
  public ResponseEntity<List<WorkflowManager.CatalogEntry>> catalog(Principal principal) {
    return ResponseEntity.ok().header("Cache-Control", "private, no-store")
        .body(resourcesServer.klabService().workflowCatalog(userScope(principal)));
  }

  @GetMapping(ServicesAPI.RESOURCES.FLOW + "/workbench")
  public ResponseEntity<WorkflowManager.Workbench> workbench(@PathVariable String flowId, Principal principal) {
    return ResponseEntity.ok().header("Cache-Control", "private, no-store")
        .body(resourcesServer.klabService().workflowWorkbench(flowId, userScope(principal)));
  }

  @GetMapping(ServicesAPI.RESOURCES.FLOW_STATE + "/candidate")
  public ResponseEntity<org.integratedmodelling.klab.api.services.resources.workflow.ProposalReview.Candidate>
      submissionCandidate(@PathVariable String flowId, @PathVariable String stateId, @RequestParam String proposal,
          @RequestParam(required = false) String ontology, @RequestParam long revision, Principal principal) {
    return ResponseEntity.ok().header("Cache-Control", "private, no-store")
        .body(resourcesServer.klabService()
            .workflowSubmissionCandidate(flowId, stateId, proposal, ontology, revision, userScope(principal)));
  }

  @Operation(summary = "Get a flow", description = "Return a flow by identifier")
  @GetMapping(ServicesAPI.RESOURCES.FLOW)
  public Flow getFlow(@PathVariable String flowId, Principal principal) {
    return resourcesServer.klabService().getFlow(flowId, userScope(principal));
  }

  @GetMapping(ServicesAPI.RESOURCES.FLOW + "/review-cycles")
  public ResponseEntity<org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.View> reviewCycles(
      @PathVariable String flowId, Principal principal) {
    return ResponseEntity.ok().header("Cache-Control", "private, no-store")
        .body(resourcesServer.klabService().getReviewCycles(flowId, userScope(principal)));
  }

  @PostMapping(ServicesAPI.RESOURCES.FLOW + "/review-cycles")
  public ResponseEntity<org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.View> reviewCycle(
      @PathVariable String flowId,
      @RequestBody org.integratedmodelling.klab.api.services.resources.workflow.ReviewCycles.Command command,
      Principal principal) {
    return ResponseEntity.ok().header("Cache-Control", "private, no-store")
        .body(resourcesServer.klabService().reviewCycle(flowId, command, userScope(principal)));
  }

  @GetMapping(ServicesAPI.RESOURCES.FLOW + "/review-cycles/{cycleId}/attachments/{attachmentId}")
  public ResponseEntity<String> reviewArtifact(@PathVariable String flowId, @PathVariable String cycleId,
      @PathVariable String attachmentId, Principal principal) {
    return ResponseEntity.ok().header("Cache-Control", "private, no-store")
        .body(Base64.getEncoder().encodeToString(resourcesServer.klabService()
            .getReviewArtifact(flowId, cycleId, attachmentId, userScope(principal))));
  }

  @GetMapping(ServicesAPI.RESOURCES.FLOW + "/review-cycles/{cycleId}/archive")
  public ResponseEntity<org.integratedmodelling.klab.services.resources.workflow.ReviewArchiveWorker.Status> archiveStatus(
      @PathVariable String flowId, @PathVariable String cycleId, Principal principal) {
    return ResponseEntity.ok().header("Cache-Control", "private, no-store")
        .body(resourcesServer.klabService().reviewArchiveStatus(flowId, cycleId, userScope(principal)));
  }

  @PostMapping(ServicesAPI.RESOURCES.FLOW + "/review-cycles/{cycleId}/archive")
  public ResponseEntity<org.integratedmodelling.klab.services.resources.workflow.ReviewArchiveWorker.Status> archiveCycle(
      @PathVariable String flowId, @PathVariable String cycleId, Principal principal) {
    return ResponseEntity.ok().header("Cache-Control", "private, no-store")
        .body(resourcesServer.klabService().archiveReviewCycle(flowId, cycleId, userScope(principal)));
  }

  @Operation(
      summary = "Delete a flow",
      description = "Permanently delete a complete flow and its attachments as an administrator")
  @DeleteMapping(ServicesAPI.RESOURCES.FLOW)
  public boolean deleteFlow(@PathVariable String flowId, Principal principal) {
    return resourcesServer.klabService().deleteFlow(flowId, userScope(principal));
  }

  @Operation(summary = "Reopen a flow", description = "Reopen a closed flow as an administrator")
  @PostMapping(ServicesAPI.RESOURCES.FLOW_REOPEN)
  public Flow reopenFlow(@PathVariable String flowId, Principal principal) {
    return resourcesServer.klabService().reopenFlow(flowId, userScope(principal));
  }

  @Operation(summary = "Create a flow state", description = "Add a state to an existing flow")
  @PostMapping(ServicesAPI.RESOURCES.FLOW_STATES)
  public Flow.State createState(
      @PathVariable String flowId, @RequestBody Flow.State state, Principal principal) {
    return resourcesServer.klabService().createFlowState(flowId, state, userScope(principal));
  }

  @Operation(
      summary = "Update a flow state",
      description = "Replace an existing state using POST or PUT")
  @RequestMapping(
      path = ServicesAPI.RESOURCES.FLOW_STATE,
      method = {RequestMethod.POST, RequestMethod.PUT})
  public Flow.State updateState(
      @PathVariable String flowId,
      @PathVariable String stateId,
      @RequestBody Flow.State state,
      Principal principal) {
    return resourcesServer
        .klabService()
        .updateFlowState(flowId, stateId, state, userScope(principal));
  }

  @org.springframework.web.bind.annotation.PatchMapping(ServicesAPI.RESOURCES.FLOW_STATE)
  public Flow updateStateDetails(@PathVariable String flowId, @PathVariable String stateId,
      @RequestBody Flow.StateDetailsUpdate update, Principal principal) {
    return resourcesServer.klabService().updateFlowStateDetails(flowId, stateId, update, userScope(principal));
  }

  @PostMapping(ServicesAPI.RESOURCES.FLOW_STATE + "/details")
  public Flow postStateDetails(@PathVariable String flowId, @PathVariable String stateId,
      @RequestBody Flow.StateDetailsUpdate update, Principal principal) {
    return updateStateDetails(flowId, stateId, update, principal);
  }

  @Operation(summary = "Delete a flow state", description = "Remove a state from an existing flow")
  @DeleteMapping(ServicesAPI.RESOURCES.FLOW_STATE)
  public boolean deleteState(
      @PathVariable String flowId, @PathVariable String stateId, Principal principal) {
    return resourcesServer.klabService().deleteFlowState(flowId, stateId, userScope(principal));
  }

  @Operation(
      summary = "Transition a flow",
      description = "Apply a workflow transition and return the updated flow")
  @PostMapping(ServicesAPI.RESOURCES.FLOW_TRANSITIONS)
  public Flow transition(
      @PathVariable String flowId,
      @RequestBody Flow.TransitionRequest request,
      Principal principal) {
    return resourcesServer.klabService().transitionFlow(flowId, request, userScope(principal));
  }

  @Operation(
      summary = "Add a flow attachment",
      description = "Attach uploaded content to a flow state")
  @PostMapping(ServicesAPI.RESOURCES.FLOW_ATTACHMENTS)
  public Flow.Attachment addAttachment(
      @PathVariable String flowId,
      @PathVariable String stateId,
      @RequestBody Flow.AttachmentUpload upload,
      Principal principal) {
    return resourcesServer
        .klabService()
        .addFlowAttachment(flowId, stateId, upload, userScope(principal));
  }

  /** JSON-safe Base64 avoids exposing the storage layout and works with every client transport. */
  @Operation(
      summary = "Get a flow attachment",
      description = "Return attachment content encoded as Base64")
  @GetMapping(ServicesAPI.RESOURCES.FLOW_ATTACHMENT)
  public String getAttachment(
      @PathVariable String flowId, @PathVariable String attachmentId, Principal principal) {
    return Base64.getEncoder()
        .encodeToString(
            resourcesServer
                .klabService()
                .getFlowAttachment(flowId, attachmentId, userScope(principal)));
  }

  private UserScope userScope(Principal principal) {
    if (principal instanceof EngineAuthorization authorization && authorization.isAuthenticated()
        && authorization.getScope() instanceof UserScope scope) return scope;
    throw new KlabAuthorizationException("A valid user scope is required for workflow operations");
  }

  @org.springframework.web.bind.annotation.ExceptionHandler(
      org.integratedmodelling.klab.services.resources.workflow.OntologyReviewBootstrap.InvalidOption.class)
  public ResponseEntity<java.util.Map<String, Object>> invalidPreparationInput(
      org.integratedmodelling.klab.services.resources.workflow.OntologyReviewBootstrap.InvalidOption invalid) {
    // This dedicated exception can only contain fixed field-validation messages. Do not expose
    // arbitrary IllegalArgumentException messages or unwrap runtime/actor exception chains.
    // Explicit RFC 9457 fields keep extensions top-level with the service's custom ObjectMapper,
    // which does not install Spring's ProblemDetail properties-flattening mixin.
    return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_PROBLEM_JSON).body(java.util.Map.of(
        "type", "about:blank", "title", "Bad Request", "status", 400,
        "detail", invalid.getMessage(), "code", "INVALID_REVIEW_PREPARATION_INPUT", "field", invalid.field()));
  }

  @org.springframework.web.bind.annotation.ExceptionHandler(org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException.class)
  public ResponseEntity<org.springframework.http.ProblemDetail> deniedWorkflowAccess() {
    return ResponseEntity.status(403).contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(org.springframework.http.ProblemDetail.forStatusAndDetail(org.springframework.http.HttpStatus.FORBIDDEN, "Access denied"));
  }

  @org.springframework.web.bind.annotation.ExceptionHandler(org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException.class)
  public ResponseEntity<org.springframework.http.ProblemDetail> invalidWorkflowState() {
    return ResponseEntity.status(409).contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(org.springframework.http.ProblemDetail.forStatusAndDetail(org.springframework.http.HttpStatus.CONFLICT,
            "Workflow state changed or this operation is no longer valid; refresh before retrying"));
  }
}
