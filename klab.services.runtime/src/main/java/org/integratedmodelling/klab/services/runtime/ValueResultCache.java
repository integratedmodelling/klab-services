package org.integratedmodelling.klab.services.runtime;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.DistributedQualityBinding;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest;
import org.integratedmodelling.klab.runtime.ValueResultReuse;
import org.integratedmodelling.klab.api.services.resources.ValueSourceRevision;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;

/**
 * Owned by one live twin. A durable marker can require revalidation, but only a successful
 * transaction in this Runtime can issue the receipt. An eviction or restart is a safe miss.
 */
public final class ValueResultCache {
  static final String PLAN_REVISION = "klab.value.source-revision";

  private record Caller(String name, String identity) {}
  private record Cycle(ResolutionCycleBinding binding, Caller caller) {}
  private record Source(ValueSourceRevision catalog, Caller caller, String runtime,
      String reasoner, String session, long revision, String worldview, String unverifiedCycle) {}
  private record Domain(Source source, String context, long bearer, Long observer,
      String visibility) {}
  private record Receipt(Domain domain, StorageScan.Semantics field, ValueExpression expression,
      String geometry, Object rate, List<Long> events, long semanticRevision, long generation,
      boolean nativeInput) {}

  private final Cache<Cycle, Source> sources =
      Caffeine.newBuilder().maximumSize(16).build();
  private final Cache<Long, Receipt> results = Caffeine.newBuilder().maximumSize(4096).build();
  private final AtomicLong generation = new AtomicLong();

  public static void prepare(ServiceContextScope scope) {
    if (scope.getDigitalTwin() instanceof DigitalTwinImpl twin) twin.valueResults().source(scope);
  }

  private Source source(ServiceContextScope scope) {
    var binding = scope.getResolutionCycleBinding();
    var cycle = scope.getResolutionCycle();
    var user = scope.getUser();
    if (cycle == null || binding == null || !binding.equals(cycle.semantics())
        || binding.semanticBinding() == null || !binding.contextId().equals(scope.getId())
        || user == null || user.isAnonymous() || user.getId() == null || user.getUsername() == null)
      return null;
    var caller = new Caller(user.getUsername(), SemanticValidationRequest.sourceHash(user.getId()));
    return sources.get(new Cycle(binding, caller), key -> {
      var semantic = binding.semanticBinding();
      ValueSourceRevision revision = null;
      try {
        var resources = scope.getService(ResourcesService.class);
        if (resources != null) revision = resources.valueSourceRevision(scope);
      } catch (RuntimeException unavailable) {
        // Old or disconnected suppliers cannot attest an answer across cycles.
      }
      // A freshly committed discovery must still be consumable by its issuing cycle.
      return new Source(revision, caller, binding.runtimeServiceId(),
          semantic.reasonerServiceId(), semantic.reasonerSessionId(), semantic.knowledgeRevision(),
          semantic.semanticFingerprint(), revision == null ? binding.cycleId() : null);
    });
  }

  private Domain domain(ServiceContextScope scope) {
    // Remote registration carries the transaction ID. Derive the cycle and the visibility
    // constraints from that exact live native transaction, never from a caller's bare handle.
    if (scope.getResolutionCycle() == null) {
      if (!(scope.getCurrentTransaction() instanceof DigitalTwinImpl.TransactionImpl tx)
          || tx.isFailed()) return null;
      var owner = tx.executionScope();
      if (owner == null || scope.getDigitalTwin() != owner.getDigitalTwin()
          || !Objects.equals(scope.getId(), owner.getId())
          || !Objects.equals(scope.getObserverId(), owner.getObserverId())
          || scope.getUser() == null || owner.getUser() == null
          || !Objects.equals(scope.getUser().getId(), owner.getUser().getId())
          || !Objects.equals(scope.getUser().getUsername(), owner.getUser().getUsername())
          || !Objects.equals(scope.getResolutionCycleBinding(), owner.getResolutionCycleBinding())
          || bearerId(scope) != bearerId(owner)) return null;
      scope = owner;
    }
    var source = source(scope);
    if (source == null) return null;
    var visibility = ValueResultReuse.visibility(scope);
    return visibility.isEmpty() ? null
        : new Domain(source, scope.getId(), bearerId(scope), scope.getObserverId(), visibility);
  }

  private static long bearerId(ServiceContextScope scope) {
    var bearer = scope.getContextObservation();
    return bearer != null ? bearer.getId()
        : scope.isValueMemberRequest() && scope.getValueMemberContainerId() != null
            ? scope.getValueMemberContainerId() : 0;
  }

  /** A sibling value map only adds immutable outputs and updates its parent's child count.
   * Neither invalidates an earlier map. Changes to existing data, cohorts or time still do. */
  public void published(KnowledgeGraph.Commit commit, Collection<? extends RuntimeAsset> added,
      boolean lifecycleChange) {
    if (!lifecycleChange && commit.getAddedCohorts().isEmpty()
        && !commit.getAddedObservations().isEmpty()
        && commit.getModifiedAssets().stream().allMatch(id ->
            commit.getAddedAssets().contains(id) || commit.getBookkeepingOnlyAssets().contains(id))
        && added.stream().allMatch(asset -> !(asset instanceof Observation o)
            || o.getObservable() != null && o.getObservable().is(SemanticType.QUALITY)
                && o.getMetadata() != null && o.getMetadata().containsKey(ValueOperatorPlan.PROTECTED))) return;
    changed(commit.getModifiedAssets());
  }

  /** Invalidate dependent answers when the committed member set or underlying data may change. */
  public void changed(Collection<Long> modified) {
    generation.incrementAndGet();
    results.invalidateAll(modified);
  }

  private static String geometry(Geometry geometry) {
    return geometry == null ? null : Geometry.forTransport(geometry).encode();
  }

  public boolean current(Observation request, Observation candidate, ServiceContextScope scope) {
    if (candidate == null || candidate.getId() <= 0 || scope.isInterrupted()
        || !ValueOperatorPlan.compatible(request.getObservable(), candidate.getObservable())) return false;
    var proof = results.getIfPresent(candidate.getId());
    if (proof == null || !proof.nativeInput() && (generation.get() != proof.generation()
        || scope.getTransactionId() != null)) return false;
    var selection = request.getMetadata().get(ValueOperatorPlan.INPUT_REQUEST);
    if (selection != null && !proof.domain().visibility().equals(selection)) return false;
    for (var tx = scope.getCurrentTransaction(); tx != null; tx = tx.getParent())
      if (tx.isFailed()) return false;
    var requested = request.getGeometry();
    if (requested == null && scope.getContextObservation() != null)
      requested = scope.getContextObservation().getGeometry();
    if (requested == null || !Objects.equals(proof.geometry(), geometry(requested))
        || !Objects.equals(proof.geometry(), geometry(candidate.getGeometry()))
        || !proof.events().equals(candidate.getEventTimestamps())
        || !Objects.equals(proof.rate(), request.getMetadata().get(ValueOperatorPlan.RATE_KEY))
        || !Objects.equals(proof.rate(), candidate.getMetadata().get(ValueOperatorPlan.RATE_KEY))
        || !Objects.equals(proof.expression(), request.getObservable().getValueExpression())
        || !proof.field().equals(StorageScan.semantics(request.getObservable()))
        || !proof.field().equals(StorageScan.semantics(candidate.getObservable()))) return false;
    var graph = scope.getDigitalTwin().getKnowledgeGraph();
    return graph.getSemanticRevision() == proof.semanticRevision()
        && graph.isObservationCurrent(candidate, scope) && proof.domain().equals(domain(scope));
  }

  void stage(Observation output, boolean nativeInput, ServiceContextScope scope,
      DigitalTwin.Transaction tx) {
    var previous = output.getMetadata().put(ValueOperatorPlan.PROTECTED, ValueExpression.VERSION);
    tx.afterRollback(() -> {
      if (previous == null) output.getMetadata().remove(ValueOperatorPlan.PROTECTED);
      else output.getMetadata().put(ValueOperatorPlan.PROTECTED, previous);
    });
    var domain = domain(scope);
    if (domain == null || scope.isInterrupted() || tx.isFailed()) return;
    var field = StorageScan.semantics(output.getObservable());
    var expression = output.getObservable().getValueExpression();
    var rate = output.getMetadata().get(ValueOperatorPlan.RATE_KEY);
    tx.afterCommit(() -> {
      if (output.getId() <= 0 || output.getGeometry() == null || output.isEmpty()) return;
      results.put(output.getId(), new Receipt(domain, field, expression, geometry(output.getGeometry()),
          rate, List.copyOf(output.getEventTimestamps()),
          scope.getDigitalTwin().getKnowledgeGraph().getSemanticRevision(), generation.get(), nativeInput));
    });
  }

  /**
   * Portable plans carry only a negative guard, never a reusable transaction receipt.
   * Check once for the restored tree, including nested operands and native producers.
   */
  static final class Replay {
    private final ServiceContextScope scope;
    private ValueSourceRevision revision;

    Replay(ServiceContextScope scope) { this.scope = scope; }

    void check(Actuator actuator) {
      var observation = actuator.getObservation();
      var key = actuator.getData().get(PLAN_REVISION);
      if (key == null && !actuator.getData().containsKey(ValueOperatorPlan.DATA_KEY)
          && (observation == null || (observation.getObservable() == null
              || observation.getObservable().getValueExpression() == null)
              && (observation.getMetadata() == null
                  || !observation.getMetadata().containsKey(ValueOperatorPlan.PROTECTED)))) return;
      if (key != null && revision == null) {
        var resources = scope.getService(ResourcesService.class);
        if (resources != null) revision = resources.valueSourceRevision(scope);
      }
      if (revision == null || !revision.digest().equals(key))
        throw new IllegalStateException(
            "VALUE_OPERATOR_REPLAN: Resolve the value plan again from current model sources");
    }
  }

  /** Preserve the original protected input's catalog fence without staging a new output.
   * Never certify a detached reference by copying the current catalog revision onto it. */
  static void bindAffectedReference(Actuator reference, Observation quality, ServiceContextScope scope) {
    if (!(scope.getDigitalTwin() instanceof DigitalTwinImpl twin))
      throw new IllegalStateException("Missing native owner of a protected process target");
    var cache = twin.valueResults();
    var receipt = cache.results.getIfPresent(quality.getId());
    if (receipt == null || !receipt.nativeInput() || receipt.domain().source().catalog() == null
        || !receipt.domain().source().equals(cache.source(scope)))
      throw new IllegalStateException("VALUE_OPERATOR_REPLAN: Missing or stale native process input");
    reference.getData().put(PLAN_REVISION, receipt.domain().source().catalog().digest());
  }

  /** Cover both the native inputs and plain model outputs whose computations consume a value. */
  static void bind(Map<Actuator, Observation> outputs, ServiceContextScope scope, DigitalTwin.Transaction tx) {
    if (!(scope.getDigitalTwin() instanceof DigitalTwinImpl twin)) return;
    var cache = twin.valueResults();
    var source = cache.source(scope);
    for (var entry : outputs.entrySet()) {
      var plan = entry.getKey();
      var output = entry.getValue();
      if (source != null && source.catalog() != null)
        plan.getData().put(PLAN_REVISION, source.catalog().digest());
      else plan.getData().remove(PLAN_REVISION);
      if (output == null || output.getObservable() == null
          || plan.getActuatorType() == Actuator.Type.REFERENCE || output.getId() == Observation.QUERY_ID)
        continue;
      // A projection's inputs are discovered at execution, not listed as static child actuators.
      // Unlike native leaves it must expire when cohort membership or any contributing input changes.
      boolean nativeInput = output.getObservable().getValueExpression() == null
          && plan.getChildren().isEmpty() && !plan.getData().containsKey(DistributedQualityBinding.DATA_KEY);
      cache.stage(output, nativeInput, scope, tx);
    }
  }
}
