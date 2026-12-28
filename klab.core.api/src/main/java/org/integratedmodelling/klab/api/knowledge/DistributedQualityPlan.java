package org.integratedmodelling.klab.api.knowledge;

import java.io.Serializable;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;

/** Request-scoped portable continuation for a virtual member result. */
public record DistributedQualityPlan(DistributedQualityBinding binding, String requested,
    String scopeId, String support, Long focus, Long observer, String reasonerId, long revision,
    String fingerprint, String sessionId) implements Serializable {

  public DistributedQualityPlan {
    if (binding == null || binding.contained() || requested == null || requested.equals(binding.quality())
        || scopeId == null || support == null || reasonerId == null || revision < 0)
      throw new IllegalArgumentException("Invalid member measurement continuation");
  }

  public static DistributedQualityPlan capture(DistributedQualityBinding binding, Observation request,
      ContextScope scope, String reasonerId, long revision, String fingerprint, String sessionId) {
    return new DistributedQualityPlan(binding, request.getObservable().getUrn(), scope.getId(),
        Geometry.forTransport(request.getGeometry()).encode(), identity(scope.getContextObservation()),
        identity(scope.getObserver()), reasonerId, revision, fingerprint, sessionId);
  }

  private static Long identity(Observation observation) {
    if (observation == null) return null;
    if (observation.getId() <= 0 || observation.isEmpty())
      throw new IllegalStateException("Member measurements require a committed focus and observer");
    return observation.getId();
  }

  public void require(Observation request, ContextScope scope, String service, long generation,
      String semanticFingerprint, String semanticSession) {
    if (scope.isInterrupted() || !equals(capture(binding, request, scope, service, generation,
        semanticFingerprint, semanticSession)))
      throw new IllegalStateException("Member measurement scope, support or semantic generation changed");
  }
}
