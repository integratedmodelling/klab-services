package org.integratedmodelling.klab.services.resolver;

import java.util.*;
import org.integratedmodelling.common.knowledge.ResourceGeometry;
import org.integratedmodelling.common.knowledge.ResourceTime;
import org.integratedmodelling.common.knowledge.ResourceTime.*;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;

/** Per output and resolution attempt. Never store dynamic support in the candidate admission cache. */
final class ResourceTimePlanner {
  record Key(String provider, String invocation, Declaration declaration,
             String target, String transaction, String scopeWitness, Object user) {}
  record Selection(Support support, String failure) {}
  private final Map<Key, Selection> selections;
  private final Geometry target;
  private ResourceGeometry.Timeline request;

  ResourceTimePlanner(Geometry target) { this(target, new HashMap<>()); }

  ResourceTimePlanner(Geometry target, Map<Key, Selection> selections) {
    this.target = target;
    this.selections = selections;
  }

  ResourceGeometry.Timeline request() { return request; }

  Plan plan(Contextualizable computation, ResourceSet requirements, ContextScope scope) {
    var urns = computation.getResourceUrns();
    if (urns == null || urns.isEmpty() || target == null) return null;
    var plans = new ArrayList<Plan>();
    for (var urn : urns) {
      var invocation = urn.toInvocationString();
      var descriptor = requirements.getResults().stream()
          .filter(r -> invocation.equals(r.getResourceUrn()))
          .findFirst().orElse(null);
      if (descriptor == null && !urn.getParameters().isEmpty())
        descriptor = requirements.getResults().stream()
            .filter(r -> urn.getUrn().equals(r.getResourceUrn()) && !r.getMetadata().containsKey(
                org.integratedmodelling.klab.api.services.resources.adapters.Adapter.Binding.PROFILE))
            .findFirst().orElse(null);
      if (descriptor == null || descriptor.getMetadata() == null) continue;
      var encoded = descriptor.getMetadata().get(ResourceTime.DECLARATION);
      if (!(encoded instanceof String json)) continue;
      if (request == null) {
        request = ResourceGeometry.declaration(Geometry.forTransport(target));
        if (request == null) return null;
        if (request.start() == null || request.end() == null)
          throw new IllegalArgumentException("A dated resource needs a bounded observation");
      }
      var declaration = Utils.Json.parseObject(json, Declaration.class);
      Support support;
      if (declaration.dynamic()) {
        var key = new Key(descriptor.getServiceId(), invocation, declaration,
            target.encode(), Objects.toString(scope.getTransactionId(), ""),
            scope.getId() + "|" + ResolutionCompiler.preparationScopeWitness(scope), scope.getUser());
        var result = selections.computeIfAbsent(key, k -> {
          try {
            return new Selection(select(k, scope), null);
          } catch (RuntimeException unavailable) {
            return new Selection(null, Objects.toString(unavailable.getMessage(), "Resource unavailable"));
          }
        });
        if (result.failure() != null) throw new IllegalStateException(result.failure());
        support = result.support();
      } else support = ResourceTime.declared(declaration.time(), request);
      plans.add(new Plan(invocation, declaration, support));
    }
    if (plans.isEmpty()) return null;
    if (plans.size() != urns.size()) throw new IllegalArgumentException("Mixed temporal declarations");
    if (plans.size() == 1) return plans.getFirst();
    // Runtime checks tile alignment within each date and the shared footprint across dates.
    // Keep sample dates in the binding so a restored mosaic selects the same tiles.
    var samples = new TreeMap<Long, Span>();
    for (var plan : plans) {
      if (plan.declaration().dynamic())
        throw new IllegalArgumentException("Dynamic collections must be resolved as separate producers");
      for (var span : plan.selection().spans()) samples.put(span.source(), span);
    }
    if (request.start().equals(request.end())) {
      // Clipping to a point leaves no positive-length range. Keep the latest eligible
      // sample, without borrowing a future state or extending a physical interval.
      var instant = request.start();
      var selected = samples.descendingMap().values().stream()
          .filter(span -> span.contains(instant, instant)).limit(1).toList();
      return new Plan(null, plans.getFirst().declaration(), new Support(selected));
    }
    var ranges = new ArrayList<Span>();
    for (var span : samples.values()) {
      var next = samples.higherKey(span.source());
      long end = next == null ? span.end() : Math.min(next, span.end());
      if (span.start() < end) ranges.add(span.clip(span.start(), end));
    }
    return new Plan(null, plans.getFirst().declaration(), new Support(ranges));
  }

  private Support select(Key key, ContextScope scope) {
    var source = key.declaration.time();
    if (source.start() > request.end() || source.end() != null && source.end() <= request.start()
        && !source.start().equals(source.end()))
      return new Support(List.of());
    var provider = scope.findService(ResourcesService.class, s -> s.serviceId().equals(key.provider))
        .orElseThrow(() -> new IllegalStateException("Missing resource provider"));
    var original = provider.retrieve(key.invocation, Resource.class, scope);
    if (original == null) throw new IllegalStateException("Unavailable resource");
    new Plan(key.invocation, key.declaration, null).verify(original);
    var copy = provider.contextualizeResource(original, Geometry.forTransport(target), scope);
    if (copy == null || !Objects.equals(copy.getUrn(), original.getUrn())
        || !Objects.equals(copy.getAdapterType(), original.getAdapterType())
        || copy.getTimestamp() != original.getTimestamp())
      throw new IllegalArgumentException("Invalid contextualized resource");
    var support = ResourceTime.evidence(copy);
    for (var span : support.spans()) {
      if (span.start() < Math.max(source.start(), request.start()) || span.end() > request.end()
          || source.end() != null && span.end() > source.end()
          || span.source() < source.start() || span.source() > span.start())
        throw new IllegalArgumentException("Adapter returned invalid temporal coverage");
    }
    return ResourceTime.forRequest(copy, support, request);
  }

  /** One mosaic supplies numeric self to a sequence of scalar actions on the same step. */
  static boolean mosaicPipeline(List<Contextualizable> stages) {
    if (stages.size() < 2 || stages.getFirst().getResourceUrns().size() < 2) return false;
    for (int i = 1; i < stages.size(); i++) {
      var step = stages.get(i);
      if (!step.getResourceUrns().isEmpty() || step.getServiceCall() != null
          || step.getAction() == Contextualizable.Action.DO
          || step.getAction() == Contextualizable.Action.INTEGRATE
          || step.getExpression() == null && step.getLiteral() == null
              && step.getClassification() == null && step.getLookupTable() == null
              && step.getAccordingTo() == null && step.getMappingReference() == null)
        return false;
    }
    return true;
  }

  /** A pipeline cannot fill a gap by executing only some of its stages. */
  Map<Integer, Plan> stages(List<Contextualizable> stages, ResourceSet requirements,
                            ContextScope scope, boolean allowPartial) {
    Map<Integer, Plan> plans = null;
    for (int i = 0; i < stages.size(); i++) {
      var plan = plan(stages.get(i), requirements, scope);
      if (plan == null) continue;
      if (stages.size() > 1 && (plans != null
          || plan.selection().spans().size() != 1 && !mosaicPipeline(stages)))
        throw new IllegalArgumentException("A resource pipeline requires a single continuous selection");
      if (!allowPartial || stages.size() != 1) {
        var remaining = new Remaining(request);
        remaining.claim(plan.selection());
        if (!remaining.complete()) throw new IllegalArgumentException(
            "Missing resource coverage at " + java.time.Instant.ofEpochMilli(remaining.firstGap()));
      }
      if (plans == null) plans = new HashMap<>();
      plans.put(i, plan);
    }
    return plans == null ? Map.of() : plans;
  }
}
