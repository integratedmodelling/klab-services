package org.integratedmodelling.klab.services.runtime;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.CollectiveSelectionView;
import org.integratedmodelling.klab.api.knowledge.DistributedQualityBinding;
import org.integratedmodelling.klab.api.knowledge.SingularContextBinding;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollectionImpl;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityRequest;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.utilities.Utils;

/**
 * Local result of a Reasoner-admitted distribution. Keep the actual completed query for
 * provenance and membership replay. Geometry-only invocations have no container observation
 * and consequently no ordinary typed port request.
 */
final class DistributedMemberQualityCollection extends MemberQualityCollectionImpl {
  record Generation(String reasonerId, long knowledgeRevision, String semanticFingerprint,
                    String semanticSessionId) {
    static Generation capture(ContextScope scope) {
      if (scope instanceof ServiceContextScope local && local.getResolutionCycle() != null) {
        var cycle = local.getResolutionCycleBinding();
        if (cycle == null || !cycle.equals(local.getResolutionCycle().semantics())
            || !Objects.equals(cycle.contextId(), scope.getId()) || cycle.semanticBinding() == null)
          throw new IllegalStateException("Member collection cycle changed");
        var pin = cycle.semanticBinding();
        return new Generation(pin.reasonerServiceId(), pin.knowledgeRevision(),
            pin.semanticFingerprint(), pin.reasonerSessionId());
      }
      var reasoner = scope.getService(Reasoner.class);
      if (reasoner == null || !(reasoner.capabilities(scope) instanceof Reasoner.Capabilities caps)
          || caps.getServiceId() == null || caps.getKnowledgeRevision() < 0)
        throw new IllegalStateException("Distributed quality generation unavailable");
      return new Generation(caps.getServiceId(), caps.getKnowledgeRevision(),
          caps.getSemanticContentFingerprint(), caps.getSemanticSessionId());
    }
  }

  private final DistributedQualityBinding binding;
  private final Geometry support;
  private final String scopeId;
  private final Generation generation;
  private Observation discovery;
  private List<Observation> candidates;
  private MemberQualityResolution.Admitted admission;
  private List<Member> witnesses;
  private List<Member> contributors;

  private record Member(long id, String urn, String observable, String geometry) {
    static Member of(Observation member) {
      return new Member(member.getId(), member.getUrn(), member.getObservable().getUrn(),
          Geometry.forTransport(member.getGeometry()).encode());
    }

    void require(Observation current) {
      if (!SingularContextBinding.discoveredMember(current) || !equals(of(current)))
        throw new IllegalStateException("Distributed member changed after discovery");
    }
  }

  DistributedMemberQualityCollection(DistributedQualityBinding binding, Geometry support,
      ContextScope scope, MemberQualityRequest request) {
    this.binding = Objects.requireNonNull(binding);
    this.support = Objects.requireNonNull(support);
    this.scopeId = Objects.requireNonNull(scope.getId());
    this.generation = Generation.capture(scope);
    var focus = scope.getContextObservation();
    if (focus == null) {
      if (binding.contained() || request != null)
        throw new IllegalArgumentException("Projection requires a visible container");
    } else {
      if (!MemberQualityResolution.withinSupport(support, focus.getGeometry()))
        throw new IllegalArgumentException("Distributed quality support exceeds its container");
      if (request == null) {
        var witness = new SingularContextBinding(focus.getId(), focus.getUrn(),
            focus.getObservable().getUrn(), Geometry.forTransport(focus.getGeometry()).encode(),
            binding.quality(), generation.reasonerId(), generation.knowledgeRevision(),
            generation.semanticFingerprint(), generation.semanticSessionId());
        request = new MemberQualityRequest(witness, binding.members(), binding.quality());
      }
      setRequest(request);
    }
    var observer = scope.getObserver();
    setObserverId(observer == null ? null : observer.getId());
    setObserverUrn(observer == null ? null : observer.getUrn());
    setObserverClass(observer == null ? null : observer.getObservable().getUrn());
    MemberQualityResolution.requireScope(this, scope);
  }

  DistributedQualityBinding binding() { return binding; }
  Geometry support() { return support; }
  Observation discovery() { return discovery; }
  List<Observation> candidates() { return candidates; }
  Generation generation() { return generation; }
  MemberQualityResolution.Admitted admission() { return Objects.requireNonNull(admission); }

  void admit(MemberQualityResolution.Admitted admitted) {
    if (admission != null) throw new IllegalStateException("Already admitted distributed collection");
    admission = admitted;
  }

  void requireInvocation(ContextScope scope) {
    if (!scopeId.equals(scope.getId()) || scope.isInterrupted()
        || scope.getCurrentTransaction() != null && scope.getCurrentTransaction().isFailed())
      throw new IllegalStateException("Inactive distributed quality invocation");
    // Focused requests perform the equivalent generation check on the actual container witness.
    if (getRequest() == null && (scope.getContextObservation() != null
        || !generation.equals(Generation.capture(scope))))
      throw new IllegalStateException("Geometry-only discovery scope or generation changed");
  }

  /** Called after getMembers revalidates the issued query. Include excluded individuals in
   * the dependency set, since a future reclassification may add them to the selection. */
  void recordDiscovery(Observation query, List<Observation> selected,
      List<Observation> contributing, ContextScope scope) {
    discovery = query;
    candidates = allCandidates(query, selected, scope);
    witnesses = candidates.stream().map(Member::of).toList();
    contributors = contributing == candidates ? witnesses : contributing.stream().map(Member::of).toList();
  }

  void requireCandidates(ContextScope scope) {
    if (getEntries().size() != contributors.size())
      throw new IllegalStateException("Distributed member set changed before consumption");
    for (var member : witnesses) member.require(scope.getObservation(member.id()));
    for (int i = 0; i < contributors.size(); i++)
      contributors.get(i).require(getEntries().get(i).getMember());
  }

  private List<Observation> allCandidates(Observation query, List<Observation> selected, ContextScope scope) {
    var encoded = query.getMetadata().get(CollectiveSelectionView.DATA_KEY);
    if (encoded == null) return selected;
    var receipt = Utils.Json.parseObject(encoded.toString(), CollectiveSelectionView.class);
    var byId = new HashMap<Long, Observation>();
    for (var member : selected) byId.put(member.getId(), member);
    if (receipt.selectedIds().size() != byId.size() || !byId.keySet().containsAll(receipt.selectedIds()))
      throw new IllegalStateException("Selection changed while resolving member qualities");
    var all = new ArrayList<Observation>(receipt.members().size());
    for (var candidate : receipt.members()) {
      var member = byId.get(candidate.id());
      if (member == null) member = scope.getObservation(candidate.id());
      if (member == null || member.isEmpty() || member.getId() != candidate.id()
          || !candidate.observable().equals(member.getObservable().getUrn())
          || !candidate.geometry().equals(member.getGeometry().encode()))
        throw new IllegalStateException("A classification candidate changed during selection");
      all.add(member);
    }
    return List.copyOf(all);
  }
}
