package org.integratedmodelling.klab.services.resources.workflow;

import org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass;
import org.integratedmodelling.klab.api.services.resources.AuthoringSource;
import org.integratedmodelling.klab.api.services.resources.workflow.Flow;

/** Project ownership disambiguates documents with the same semantic URN in different projects. */
public record WorkspaceReviewTarget(String project, KnowledgeClass type, String urn, String source) {

  public static WorkspaceReviewTarget of(Flow flow) {
    var type = flow.getAssetType();
    var urn = flow.getAssetUrn();
    if (type == null || urn == null || urn.isBlank()) return null;
    if (type == KnowledgeClass.PROJECT) return new WorkspaceReviewTarget(urn, type, urn, null);
    if (!isDocument(type)) return null;
    var owner = flow.getPermissionsOwnerUrn();
    // Installed components are first-class assets, independent of project behavior documents.
    if (type == KnowledgeClass.COMPONENT && (owner == null || owner.equals(urn))) return null;
    var selector = AuthoringSource.decode(urn);
    if (selector != null) {
      if (owner != null && !owner.equals(selector.project())) return null;
      return new WorkspaceReviewTarget(selector.project(), type, selector.urn(), selector.id());
    }
    if (urn.contains("/")) {
      var parts = urn.split("/", -1);
      var project = parts[parts.length - 2];
      if (owner != null && !owner.equals(project)) return null;
      owner = project;
      urn = parts[parts.length - 1];
    }
    if (owner == null || owner.isBlank() || urn.isBlank()) return null;
    return new WorkspaceReviewTarget(owner, type, urn, null);
  }

  public static boolean isDocument(KnowledgeClass type) {
    return switch (type) {
      case ONTOLOGY, NAMESPACE, OBSERVATION_STRATEGY_DOCUMENT, BEHAVIOR, APPLICATION, SCRIPT,
          TESTCASE, COMPONENT -> true;
      default -> false;
    };
  }
}
