package org.integratedmodelling.klab.api.knowledge;

import java.io.Serializable;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;

/**
 * Reasoner decomposition of a quality request. Members names the collective to discover,
 * quality the native child request. Only an explicitly admitted mapper can consume a
 * contained binding. This is a strategy, never a membership or coverage certificate.
 */
public record DistributedQualityBinding(String members, String quality, boolean contained)
    implements Serializable {
  public static final String DATA_KEY = "im:distributed-quality";
  public static final String VIEW_KEY = "im:member-quality-view";
  public static final String DIRECT_PROVIDER = "klab:distributed-provider";

  public DistributedQualityBinding {
    if (members == null || members.isBlank() || quality == null || quality.isBlank())
      throw new IllegalArgumentException("A distributed quality needs member and child semantics");
  }

  /** Cheap negative filter only. The semantic role, never its spelling, authorizes distribution. */
  public static boolean hasCollectiveBearer(Observable target, ContextScope scope) {
    return collectiveBearer(target, scope) != null;
  }

  public static Concept collectiveBearer(Observable target, ContextScope scope) {
    if (target == null || !target.is(SemanticType.QUALITY) || target.getUrn() == null
        || !target.getUrn().contains("each ") || target.getValueExpression() != null) return null;
    var inherent = scope.getService(Reasoner.class).directInherent(target);
    return inherent != null && inherent.isCollective()
        && (inherent.is(SemanticType.SUBJECT) || inherent.is(SemanticType.AGENT)) ? inherent : null;
  }
}
