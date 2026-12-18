package org.integratedmodelling.klab.resources;

import java.util.List;
import org.integratedmodelling.klab.api.services.resources.workflow.Flow;
import org.integratedmodelling.klab.api.services.resources.workflow.Workflow;
import org.integratedmodelling.klab.api.services.resources.ResourceInfo;

/**
 * Storage port for workflow aggregates and attachment payloads.
 *
 * <p>The bundled implementation is {@link ResourcesKBox}; production deployments may bind an
 * implementation backed by MongoDB without changing workflow or transport code.
 */
public interface WorkflowStore {
  boolean putWorkflow(Workflow workflow);

  Workflow getWorkflow(String id);

  Workflow getWorkflow(String id, String version);

  List<Workflow> listWorkflows();

  boolean putFlow(Flow flow);

  /**
   * Atomically replace an existing aggregate only when its stored revision is expectedRevision.
   * The replacement must carry expectedRevision + 1. Never implement as an unlocked read + put;
   * shared/remote backends must enforce the predicate at the database write boundary.
   */
  boolean compareAndSetFlow(Flow flow, long expectedRevision);

  /** Remove an aggregate when an atomic initialization cannot complete. */
  boolean deleteFlow(String id);

  Flow getFlow(String id);

  List<Flow> listFlows();

  default void visitActiveFlows(java.util.function.Consumer<Flow> visitor) {
    for (var flow : listFlows()) if (flow.getStatus() == Flow.Status.ACTIVE) visitor.accept(flow);
  }

  /** Check workspace targets in the same pass as the resource catalog inventory. */
  default List<Flow> orphanedFlows(java.util.function.Predicate<Flow> missingWorkspaceTarget) {
    return listFlows().stream().filter(flow -> flow.getStatus() == Flow.Status.ACTIVE)
        .filter(missingWorkspaceTarget).toList();
  }

  default List<Flow> listFlowsForAssets(java.util.Set<String> urns) {
    return listFlows().stream().filter(flow -> flow.getAssetUrn() != null && urns.contains(flow.getAssetUrn())).toList();
  }

  boolean putWorkflowAttachment(String id, String flowId, String stateId, byte[] content);

  byte[] getWorkflowAttachment(String id);

  boolean deleteWorkflowAttachment(String id);

  /** Create/update the asset's ResourceInfo flow catalog without changing its permissions. */
  boolean updateResourceInfoForFlow(Flow flow, ResourceInfo.Stage stage, int reviewStatus);

  /** Remove a deleted flow from its target asset's compact flow catalog. */
  boolean removeResourceInfoForFlow(Flow flow);
}
