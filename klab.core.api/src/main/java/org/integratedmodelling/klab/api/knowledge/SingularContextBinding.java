package org.integratedmodelling.klab.api.knowledge;

import java.util.Objects;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.geometry.impl.GeometryImpl;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;

/** Request-local native-context witness, never a discovery, coverage or reuse certificate. */
public record SingularContextBinding(long contextId, String contextUrn, String contextObservable,
    String contextSupport, String childObservable, String reasonerId, long knowledgeRevision, String semanticFingerprint, String semanticSessionId) implements java.io.Serializable {

  public SingularContextBinding(long contextId, String contextUrn, String contextObservable,
      String contextSupport, String childObservable, String reasonerId, long knowledgeRevision,
      String semanticFingerprint) {
    this(contextId, contextUrn, contextObservable, contextSupport, childObservable, reasonerId,
        knowledgeRevision, semanticFingerprint, null);
  }

  public SingularContextBinding {
    if (semanticFingerprint != null && !SemanticContentFingerprint.valid(semanticFingerprint))
      throw new IllegalArgumentException("Invalid singular context semantic fingerprint");
  }

  public SingularContextBinding(long contextId, String contextUrn, String contextObservable,
      String contextSupport, String childObservable, String reasonerId, long knowledgeRevision) {
    this(contextId, contextUrn, contextObservable, contextSupport, childObservable, reasonerId,
        knowledgeRevision, null);
  }

  public static boolean eligible(Observation context) {
    return eligible(context, false);
  }

  /** A timeless acknowledged region has no event ledger. Its identity is verified
   * again in the actual scope before native discovery and before consumption. */
  public static boolean spatialMember(Observation context) {
    return eligible(context, true);
  }

  private static boolean eligible(Observation context, boolean spatial) {
    return identified(context)
        && (context.getEventTimestamps() != null && !context.getEventTimestamps().isEmpty()
            || spatial && context.getGeometry().dimension(Geometry.Dimension.Type.TIME) == null
                && context.getGeometry().dimension(Geometry.Dimension.Type.SPACE) != null);
  }

  /**
   * Only for members of a completed native discovery. A generated individual
   * with no model of its own can have a bounded lifetime and no scheduler
   * events yet. The caller must verify membership and the exact support.
   * This never establishes a standalone request context.
   */
  public static boolean discoveredMember(Observation member) {
    if (!identified(member)) return false;
    if (member.getEventTimestamps() != null && !member.getEventTimestamps().isEmpty()) return true;
    var geometry = member.getGeometry();
    if (geometry.dimension(Geometry.Dimension.Type.SPACE) == null) return false;
    var time = geometry.dimension(Geometry.Dimension.Type.TIME);
    if (time == null) return true;
    if (time instanceof org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time extent)
      return extent.getStart() != null && extent.getEnd() != null
          && extent.getStart().getMilliseconds() < extent.getEnd().getMilliseconds();
    var parameters = time.getParameters();
    var start = parameters.get(GeometryImpl.PARAMETER_TIME_START, Long.class);
    var end = parameters.get(GeometryImpl.PARAMETER_TIME_END, Long.class);
    return start != null && end != null && start < end;
  }

  private static boolean identified(Observation context) {
    return context != null && context.getId() > 0 && !context.isEmpty()
        && context.getUrn() != null && !context.getUrn().isBlank() && context.getObservable() != null
        && context.getObservable().getSemantics() != null
        && !context.getObservable().getSemantics().isCollective()
        && (context.getObservable().is(SemanticType.SUBJECT)
            || context.getObservable().is(SemanticType.AGENT))
        && context.getGeometry() != null && !context.getGeometry().isEmpty();
  }

  /** Fail closed before any lookup, link or execution against a different context/revision. */
  public Observation require(ContextScope scope, Observable target) {
    if (target == null || !target.is(SemanticType.QUALITY)
        || target.getContextualization() != Contextualization.QUANTIFICATION
        || !Objects.equals(childObservable, target.getUrn()))
      throw new IllegalStateException("Incompatible singular child observable");
    return requireContext(scope);
  }

  /** Verify only the stable context/revision witness; callers must prove their own result semantics. */
  public Observation requireContext(ContextScope scope) {
    return requireContext(scope, false);
  }

  public Observation requireMemberContext(ContextScope scope) {
    return requireContext(scope, true);
  }

  private Observation requireContext(ContextScope scope, boolean spatial) {
    var actual = requireIdentity(scope, spatial);
    var reasoner = scope.getService(Reasoner.class);
    var capabilities = reasoner == null ? null : reasoner.capabilities(scope);
    if (!(capabilities instanceof Reasoner.Capabilities semantic)
        || reasonerId == null || !Objects.equals(reasonerId, semantic.getServiceId())
        || knowledgeRevision < 0 || knowledgeRevision != semantic.getKnowledgeRevision()
        || !Objects.equals(semanticFingerprint, semantic.getSemanticContentFingerprint())
        || !Objects.equals(semanticSessionId, semantic.getSemanticSessionId()))
      throw new IllegalStateException("Singular binding semantic revision is unavailable or changed");
    return actual;
  }

  /** For a locally retained cycle only. The caller must establish ownership of
   * the active cycle. A transported scope header alone does not establish it. */
  public Observation requireRetainedMemberContext(ContextScope scope,
      org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding pin) {
    if (pin == null || !Objects.equals(reasonerId, pin.reasonerServiceId())
        || knowledgeRevision != pin.knowledgeRevision()
        || !Objects.equals(semanticFingerprint, pin.semanticFingerprint())
        || !Objects.equals(semanticSessionId, pin.reasonerSessionId()))
      throw new IllegalStateException("Member context semantic revision changed");
    return requireIdentity(scope, true);
  }

  private Observation requireIdentity(ContextScope scope, boolean spatial) {
    if (scope == null || scope.isInterrupted()) throw new IllegalStateException("Interrupted context binding");
    if (scope.getCurrentTransaction() != null && scope.getCurrentTransaction().isFailed())
      throw new IllegalStateException("Failed singular binding attempt");
    var current = scope.getContextObservation();
    if (!eligible(current, spatial) || current.getId() != contextId
        || !Objects.equals(contextUrn, current.getUrn())
        || !Objects.equals(contextObservable, current.getObservable().getUrn())
        || !Objects.equals(contextSupport, Geometry.forTransport(current.getGeometry()).encode()))
      throw new IllegalStateException("Stale or incompatible singular context binding");
    var actual = scope.getObservation(contextId);
    if (!eligible(actual, spatial) || actual.getId() != contextId
        || !Objects.equals(contextUrn, actual.getUrn())
        || !Objects.equals(contextObservable, actual.getObservable().getUrn())
        || !Objects.equals(contextSupport, Geometry.forTransport(actual.getGeometry()).encode()))
      throw new IllegalStateException("Inaccessible singular context binding");
    return actual;
  }
}
