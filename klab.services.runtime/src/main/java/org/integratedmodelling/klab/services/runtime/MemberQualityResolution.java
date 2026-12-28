package org.integratedmodelling.klab.services.runtime;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.integratedmodelling.klab.runtime.language.MemberPresence;
import org.integratedmodelling.klab.runtime.storage.MemberFootprints;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.runtime.objects.*;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.klab.runtime.scale.space.ShapeImpl;

/** Native member execution coordinator. No input sampling, aggregation or bearer reassignment. */
final class MemberQualityResolution {
  private MemberQualityResolution() {}

  record Admitted(Observable members, Observable quality, boolean requireScalar) {}

  /** Only a distributed plan can produce this invocation. The ordinary typed input still
   * follows its original preflight, including the unitless restriction. */
  static Admitted distributed(DistributedMemberQualityCollection invocation, ContextScope scope) {
    requireScope(invocation, scope);
    var reasoner = Objects.requireNonNull(scope.getService(Reasoner.class));
    var binding = invocation.binding();
    var members = reasoner.resolveObservable(binding.members());
    var quality = reasoner.resolveObservable(binding.quality());
    if (members == null || !binding.members().equals(members.getUrn())
        || !members.getSemantics().isCollective() || members.isAbstract() || members.isGeneric()
        || members.is(SemanticType.NOTHING) || members.getValueExpression() != null
        || !(members.is(SemanticType.SUBJECT) || members.is(SemanticType.AGENT))
        || quality == null || !binding.quality().equals(quality.getUrn())
        || quality.isAbstract() || quality.isGeneric() || quality.is(SemanticType.NOTHING)
        || !quality.is(SemanticType.QUALITY) || quality.getSemantics().isCollective()
        || quality.getValueExpression() != null || quality.getCurrency() != null
        || quality.getContextualization() != Contextualization.QUANTIFICATION
            && quality.getContextualization() != Contextualization.MEASURE)
      throw new IllegalArgumentException("Invalid distributed member or native measurement");
    // Reasoner checks the whole native constraint when producing the binding. Recheck
    // the selected domain once here, before any discovery, never per instance or port.
    var bearer = reasoner.inherent(quality);
    if (bearer == null || bearer.isCollective() || !reasoner.is(members.getSemantics().singular(), bearer))
      throw new IllegalArgumentException("Distributed measurement has no compatible native bearer");
    var observer = scope.getObserver();
    if (observer != null && (observer.getId() <= 0 || observer.getUrn() == null
        || observer.getObservable() == null || !observer.getObservable().is(SemanticType.AGENT)))
      throw new IllegalArgumentException("Distributed quality observer is not a known agent");
    var admitted = new Admitted(members, quality, false);
    invocation.admit(admitted);
    return admitted;
  }

  /** A verified presence plan alone may request a valuation or an unconstrained
   * quality. Ordinary collection ports still require their original inherent bearer. */
  static Admitted requireSelection(MemberQualityRequest request, MemberPresence selection, ContextScope scope) {
    request.validate();
    request.container().requireMemberContext(scope);
    var quality = selection.quality();
    var members = selection.members();
    if (!request.quality().equals(quality.getUrn()) || !request.members().equals(members.getUrn())
        || quality.getValueExpression() != null
        || quality.getContextualization() != Contextualization.QUANTIFICATION
            && quality.getContextualization() != Contextualization.VALUATION
          && quality.getContextualization() != Contextualization.MEASURE)
      throw new IllegalStateException("Member test differs from its declared domain or measured quality");
    var reasoner = scope.getService(Reasoner.class);
    var domain = members.getSemantics().singular();
    var bearer = reasoner.inherent(quality);
    if (bearer != null && !reasoner.is(domain, bearer))
      throw new IllegalArgumentException("The selected members do not prove the quality bearer");
    var applicable = Objects.requireNonNull(reasoner.applicableObservables(quality.getSemantics()));
    if (!applicable.isEmpty() && applicable.stream().noneMatch(bound -> reasoner.is(domain, bound)))
      throw new IllegalArgumentException("The quality is not applicable to this member domain");
    var observer = scope.getObserver();
    if (observer != null && (observer.getId() <= 0 || observer.getUrn() == null
        || observer.getObservable() == null || !observer.getObservable().is(SemanticType.AGENT)))
      throw new IllegalStateException("Member quality observer is not a known agent");
    return new Admitted(members, quality, true);
  }

  /** Pure preflight, shared by the public entry point and continuation; never discovers or allocates. */
  static Admitted preflight(MemberQualityRequest request,ContextScope scope) {
    request.validate();request.container().requireContext(scope);
    var reasoner=Objects.requireNonNull(scope.getService(Reasoner.class));
    var members=reasoner.resolveObservable(request.members());var quality=reasoner.resolveObservable(request.quality());
    if (members==null || quality==null || !members.getSemantics().isCollective() || members.isAbstract()
        || !(members.is(SemanticType.SUBJECT)||members.is(SemanticType.AGENT)) || quality.isAbstract()
        || !quality.is(SemanticType.QUALITY) || quality.getContextualization()!=Contextualization.QUANTIFICATION
        || quality.getUnit()!=null || quality.getCurrency()!=null || quality.getObserverSemantics()!=null)
      throw new IllegalArgumentException("Unsupported closed native member-quality semantics");
    var bearer=reasoner.inherent(quality);
    if (bearer==null || !reasoner.is(members.getSemantics().singular(),bearer))
      throw new IllegalArgumentException("Member type does not prove the quality's native bearer");
    var observer=scope.getObserver();
    if(observer!=null && (observer.getId()<=0 || observer.getUrn()==null || observer.getObservable()==null
        || !observer.getObservable().is(SemanticType.AGENT)))
      throw new IllegalStateException("Member quality observer is not a known agent");
    return new Admitted(members, quality, false);
  }

  static CompletableFuture<MemberQualityCollection> resolve(
      org.integratedmodelling.klab.api.services.RuntimeService runtime, MemberQualityRequest request,
      ContextScope scope, java.util.function.BiFunction<Observable,MemberQualityCollection,Observation> completedDiscovery) {
    var task = new MemberQualityTask<MemberQualityCollection>();
    try {
      return resolve(runtime, request, scope, completedDiscovery, task, preflight(request, scope));
    } catch (RuntimeException failure) {
      task.completeExceptionally(failure);
      return task;
    }
  }

  static CompletableFuture<MemberQualityCollection> resolve(
      org.integratedmodelling.klab.api.services.RuntimeService runtime, MemberQualityRequest request,
      ContextScope scope, java.util.function.BiFunction<Observable,MemberQualityCollection,Observation> completedDiscovery,
      MemberQualityTask<MemberQualityCollection> task, Admitted admitted) {
    return resolve(runtime, request, scope, completedDiscovery, task, admitted, null);
  }

  static CompletableFuture<MemberQualityCollection> resolve(
      org.integratedmodelling.klab.api.services.RuntimeService runtime, MemberQualityRequest request,
      ContextScope scope, java.util.function.BiFunction<Observable,MemberQualityCollection,Observation> completedDiscovery,
      MemberQualityTask<MemberQualityCollection> task, Admitted admitted, DistributedMemberQualityCollection distribution) {
    try {
      task.requireActive();
      if (distribution != null) requireScope(distribution, scope);
      else if (admitted.requireScalar()) request.container().requireMemberContext(scope);
      else request.container().requireContext(scope);
      var members = admitted.members();
      var quality = admitted.quality();
      var result = distribution == null ? view(request, scope) : distribution;
      var query = completedDiscovery.apply(members, result);
      var actualMembers = validateMembers(runtime, query, result, scope, admitted.requireScalar(), task::requireActive);
      boolean spatial = admitted.requireScalar() || distribution != null;
      CompletableFuture<MemberQualityCollection> future=CompletableFuture.completedFuture(result);
      for(var member:actualMembers) {
        future=future.thenCompose(view->{
          task.requireActive();
          if (scope.isInterrupted() || Thread.currentThread().isInterrupted())
            throw new java.util.concurrent.CancellationException("Member selection interrupted");
          requireScope(result,scope);requireMember(member,scope,spatial,distribution != null);
          var nativeScope=scope.within(member);
          var builder=new Observation.NaiveBuilder(quality,nativeScope);builder.geometry(member.getGeometry());
          var submitted=builder.make();
          var child=runtime.submit(submitted,nativeScope);task.active(child);
          return child.thenApply(resolved->{
            task.requireActive();
            requireScope(result,scope);requireMember(member,scope,spatial,distribution != null);
            if (resolved==null || resolved.isEmpty() || resolved.getId()<=0
                || resolved.getParentId()!=member.getId() || !Double.isFinite(resolved.getResolvedCoverage())
                || resolved.getResolvedCoverage()<1.0-1e-9
                || !compatibleQuality(resolved.getObservable(),quality,scope)
                || distribution != null && !sameMeasurement(resolved.getObservable(), quality)
                || !sameSupport(member.getGeometry(),resolved.getGeometry()))
              throw new IllegalStateException("Native quality " + quality.getUrn() + " did not resolve for member "
                  + member.getId() + " with its identity and support");
            result.getEntries().add(new MemberQualityCollectionImpl.EntryImpl(
                Observation.forTransport(member),Observation.forTransport(resolved)));
            return result;
          });
        });
      }
      future.thenApply(view->{task.requireActive();requireScope(result,scope);return view;}).whenComplete(task::finish);
    } catch (Exception failure) { task.completeExceptionally(failure); }
    return task;
  }

  static MemberQualityCollectionImpl view(MemberQualityRequest request, ContextScope scope) {
    var observer=scope.getObserver();
    var result=new MemberQualityCollectionImpl(); result.setRequest(request);
    result.setObserverId(observer==null?null:observer.getId());
    result.setObserverUrn(observer==null?null:observer.getUrn());
    result.setObserverClass(observer==null?null:observer.getObservable().getUrn());
    return result;
  }

  /** Grouping and selection must prove the same complete, visible cohort. Only
   * selection subsequently requests a native quality within each member. */
  static List<Observation> validateMembers(org.integratedmodelling.klab.api.services.RuntimeService runtime,
      Observation query, MemberQualityCollection result, ContextScope scope, boolean spatial, Runnable checkActive) {
    var distribution = result instanceof DistributedMemberQualityCollection d ? d : null;
    var expected = distribution == null ? result.getRequest().members() : distribution.binding().members();
    var reasoner = Objects.requireNonNull(scope.getService(Reasoner.class));
    requireScope(result,scope);
    var support = distribution == null ? scope.getContextObservation().getGeometry() : distribution.support();
    if (query==null || query.isEmpty() || query.getObservable()==null
        || !expected.equals(query.getObservable().getUrn()) || !Double.isFinite(query.getResolvedCoverage())
        || query.getResolvedCoverage()<1.0-1e-9
        || !sameSupport(query.getGeometry(), support)
            && !(distribution != null && spatialRelation(query.getGeometry(), support, true))
            && !(spatial && MemberFootprints.sameDomain(query.getGeometry(), support)))
      throw new IllegalStateException("Member discovery is not complete over the exact container support");
    var actualMembers=List.copyOf(runtime.getMembers(query,scope));
    // getMembers revalidated this selection against the native cohort and current predicate
    // attributions. A classified Region can still have Region as its declared observable.
    // Requiring the inferred qualifiers on that declaration would discard a valid selection.
    boolean classified = distribution != null && query.getMetadata().get(CollectiveSelectionView.DATA_KEY) != null;
    var contributing = distribution != null && distribution.binding().contained()
        ? new ArrayList<Observation>(actualMembers.size()) : null;
    var identities=new HashSet<Long>();
    var domain = query.getObservable().getSemantics().singular();
    var compatibleTypes = new HashMap<String, Boolean>();
    // Validate all members before scheduling any quality computation.
    for(var member:actualMembers) {
      checkActive.run();
      if (!eligible(member, spatial, distribution != null) || !identities.add(member.getId())
          || !classified && !compatibleTypes.computeIfAbsent(member.getObservable().getUrn(),
              ignored -> reasoner.is(member.getObservable(),domain)))
        throw new IllegalStateException("Invalid or duplicate native member identity");
      requireMember(member,scope,spatial,distribution != null);
      if (spatial && member.getGeometry().size() != 1)
        throw new IllegalStateException("A distributed member quality requires an explicit reduction");
      if (contributing != null) {
        if (contributes(member.getGeometry(), support)) contributing.add(member);
      } else if (distribution != null) {
        if (!withinSupport(member.getGeometry(), support))
          throw new IllegalStateException("Partial member support requires an explicit support mapping");
      } else if (!sameSupport(member.getGeometry(),query.getGeometry())
          && !sameSupport(member.getGeometry(),RuntimeService.intersection(member.getGeometry(),query.getGeometry())))
        throw new IllegalStateException("Partial member support requires an explicit support mapping");
    }
    var accepted = contributing == null ? actualMembers : contributing;
    if (distribution != null) distribution.recordDiscovery(query, actualMembers, accepted, scope);
    return accepted;
  }

  /** Prove a requested subset without replacing the actual container witness. */
  static boolean withinSupport(Geometry requested, Geometry container) {
    if (sameSupport(requested, container)) return true;
    if (!RuntimeService.sameSupportDimensions(requested, container)) return false;
    if (requested.dimension(Geometry.Dimension.Type.SPACE) != null)
      return spatialRelation(requested, container, false);
    return sameSupport(requested, RuntimeService.intersection(requested, container));
  }

  /** Discovery can return a polygon for a grid. Verify the actual footprints and each
   * nonspatial dimension before admitting that result or a focused subset. */
  private static boolean spatialRelation(Geometry requested, Geometry container, boolean exact) {
    if (!RuntimeService.sameSupportDimensions(requested, container)
        || requested.dimension(Geometry.Dimension.Type.SPACE) == null) return false;
    if (requested.getDimensions().size() > 1) {
      var first = Geometry.forTransport(requested).without(Geometry.Dimension.Type.SPACE);
      var second = Geometry.forTransport(container).without(Geometry.Dimension.Type.SPACE);
      if (!sameSupport(first, second)
          && (exact || !sameSupport(first, RuntimeService.intersection(first, second)))) return false;
    }
    var child = GeometryRepository.INSTANCE.scale(requested).getSpace();
    var parent = GeometryRepository.INSTANCE.scale(container).getSpace();
    if (child == null || parent == null || !Objects.equals(child.getProjection(), parent.getProjection())
        || !(child.getGeometricShape() instanceof ShapeImpl a)
        || !(parent.getGeometricShape() instanceof ShapeImpl b) || a.isEmpty() || b.isEmpty()) return false;
    return exact ? b.getJTSGeometry().equalsTopo(a.getJTSGeometry())
        : b.getJTSGeometry().covers(a.getJTSGeometry());
  }

  /** A contained plan authorizes partial spatial overlap only. An edge contact contributes
   * no area. Native child computation still receives the full original member geometry. */
  static boolean contributes(Geometry member, Geometry support) {
    if (member == null || support == null || !RuntimeService.sameSupportDimensions(member, support))
      throw new IllegalArgumentException("Projection has incompatible support dimensions");
    var geometry = Geometry.forTransport(member);
    var domain = Geometry.forTransport(support);
    for (var dimension : geometry.getDimensions()) {
      if (dimension.getType() == Geometry.Dimension.Type.SPACE) continue;
      var boundary = domain.dimension(dimension.getType());
      if (boundary == null || !dimension.encode().equals(boundary.encode()))
        throw new IllegalArgumentException("Projection requires matching nonspatial support");
    }
    if (geometry.dimension(Geometry.Dimension.Type.SPACE) == null)
      return sameSupport(member, support);
    var overlap = RuntimeService.intersection(member, support);
    if (!RuntimeService.hasMemberSupport(overlap)) return false;
    var space = GeometryRepository.INSTANCE.scale(overlap).getSpace();
    return space != null && space.getGeometricShape() instanceof ShapeImpl shape
        && shape.getNativeArea() > 0;
  }

  static boolean activityMatches(MemberQualityCollection view, Activity activity,
      boolean current, ServiceContextScope scope) {
    if (view instanceof DistributedMemberQualityCollection distribution) {
      var pin = distribution.generation();
      return SemanticEvidence.matches(activity, pin.reasonerId(), pin.knowledgeRevision(),
          pin.semanticFingerprint(), pin.semanticSessionId(), current, scope);
    }
    var witness = view.getRequest().container();
    return SemanticEvidence.matches(activity, witness.reasonerId(), witness.knowledgeRevision(),
        witness.semanticFingerprint(), witness.semanticSessionId(), current, scope);
  }

  static void requireScope(MemberQualityCollection view,ContextScope scope) {
    if (view instanceof DistributedMemberQualityCollection distribution)
      distribution.requireInvocation(scope);
    if (view.getRequest() != null) requireContainer(view.getRequest().container(), scope);
    else if (!(view instanceof DistributedMemberQualityCollection))
      throw new IllegalArgumentException("Missing container witness");
    var observer=scope.getObserver();
    if (!Objects.equals(view.getObserverId(),observer==null?null:observer.getId())
        || !Objects.equals(view.getObserverUrn(),observer==null?null:observer.getUrn())
        || !Objects.equals(view.getObserverClass(),observer==null?null:observer.getObservable().getUrn()))
      throw new IllegalStateException("Member collection observer changed");
  }

  private static void requireContainer(SingularContextBinding witness, ContextScope scope) {
    // Discovery and both sides of each native submission recheck the container.
    // Use the owning Runtime's retained cycle for revision checks in that loop.
    var cycle = scope instanceof org.integratedmodelling.klab.services.scopes.ServiceContextScope local
        ? local.getResolutionCycle() : null;
    if (cycle != null) {
      var binding = scope.getResolutionCycleBinding();
      if (binding == null || !binding.equals(cycle.semantics())
          || !Objects.equals(binding.contextId(), scope.getId()))
        throw new IllegalStateException("Member collection cycle changed");
      witness.requireRetainedMemberContext(scope, binding.semanticBinding());
    } else {
      witness.requireMemberContext(scope);
    }
  }
  /** A transported collection is a view, not an admission certificate: re-read every identity. */
  static void requireForConsumption(MemberQualityCollection view,ContextScope scope) {
    if (view instanceof DistributedMemberQualityCollection distribution)
      requireDistributedForConsumption(view, scope, distribution.binding().contained());
    else requireForConsumption(view, scope, null);
  }

  static void requireDistributedForConsumption(MemberQualityCollection view, ContextScope scope,
      boolean intersecting) {
    if (!(view instanceof DistributedMemberQualityCollection distribution)
        || distribution.binding().contained() != intersecting || distribution.discovery() == null)
      throw new IllegalStateException("Missing distributed discovery or changed projection");
    var admitted = distribution.admission();
    requireForConsumption(view, scope, admitted.quality(), admitted.members(), true, distribution);
  }

  static void requireForConsumption(MemberQualityCollection view, ContextScope scope, MemberPresence selection) {
    if(view==null)throw new IllegalStateException("Missing typed member-quality input");
    var admitted = selection == null ? preflight(view.getRequest(),scope) : null;
    var quality=selection == null ? admitted.quality() : selection.quality();
    var members=selection == null ? admitted.members() : selection.members();
    requireForConsumption(view, scope, quality, members, selection != null, null);
  }

  private static void requireForConsumption(MemberQualityCollection view, ContextScope scope,
      Observable quality, Observable members, boolean spatial, DistributedMemberQualityCollection distribution) {
    requireScope(view,scope);var seen=new HashSet<Long>();
    var reasoner=scope.getService(Reasoner.class);
    var domain = members.getSemantics().singular();
    var compatibleTypes = new HashMap<String, Boolean>();
    var support = distribution == null ? scope.getContextObservation().getGeometry() : distribution.support();
    if (distribution != null) distribution.requireCandidates(scope);
    for(var entry:view.getEntries()) {
      if(entry==null || entry.getMember()==null || entry.getQuality()==null || entry.getQuality().getObservable()==null
          || !seen.add(entry.getMember().getId()))
        throw new IllegalStateException("Malformed member-quality collection");
      if (distribution == null) requireMember(entry.getMember(),scope,spatial,false);
      var geometry = entry.getMember().getGeometry();
      if(distribution == null && (!compatibleTypes.computeIfAbsent(entry.getMember().getObservable().getUrn(),
          ignored -> reasoner.is(entry.getMember().getObservable(), domain))
          || !sameSupport(geometry, support)
              && !sameSupport(geometry, RuntimeService.intersection(geometry, support))))
        throw new IllegalStateException("Member no longer proves the requested type and container support");
      var nativeQuality=scope.getObservation(entry.getQuality().getId());
      if(nativeQuality==null || nativeQuality.isEmpty()
          || nativeQuality.getId()<=0 || !Double.isFinite(nativeQuality.getResolvedCoverage())
          || nativeQuality.getResolvedCoverage()<1.0-1e-9
          || nativeQuality.getParentId()!=entry.getMember().getId()
          || !Objects.equals(nativeQuality.getUrn(),entry.getQuality().getUrn())
          || !compatibleQuality(nativeQuality.getObservable(),quality,scope)
          || distribution != null && (!sameMeasurement(nativeQuality.getObservable(), quality)
              || !sameMeasurement(entry.getQuality().getObservable(), quality))
          || !Objects.equals(nativeQuality.getObservable().getUrn(),entry.getQuality().getObservable().getUrn())
          || !sameSupport(nativeQuality.getGeometry(),entry.getQuality().getGeometry())
          || !sameSupport(nativeQuality.getGeometry(),entry.getMember().getGeometry()))
        throw new IllegalStateException("Native member result is inaccessible or changed");
    }
  }
  private static boolean sameMeasurement(Observable actual, Observable expected) {
    if (actual == expected) return true;
    if (actual.getContextualization() != expected.getContextualization()
        || actual.getValueExpression() != null) return false;
    var a = StorageScan.semantics(actual);
    var b = StorageScan.semantics(expected);
    return a.unit().equals(b.unit()) && a.contextualDimensions().equals(b.contextualDimensions())
        && a.range().equals(b.range()) && a.currency().equals(b.currency());
  }
  private static boolean eligible(Observation member, boolean selection, boolean distributed) {
    if (distributed) return SingularContextBinding.discoveredMember(member);
    return selection ? SingularContextBinding.spatialMember(member) : SingularContextBinding.eligible(member);
  }

  private static void requireMember(Observation member,ContextScope scope, boolean selection, boolean distributed) {
    var visible=scope.getObservation(member.getId());
    if (!eligible(visible, selection, distributed) || visible.getId() != member.getId()
        || !Objects.equals(visible.getUrn(),member.getUrn())
        || !Objects.equals(visible.getObservable().getUrn(),member.getObservable().getUrn())
        || !sameSupport(visible.getGeometry(),member.getGeometry()))
      throw new IllegalStateException("Member is inaccessible or changed");
  }
  static boolean sameSupport(Geometry a,Geometry b) {
    if(a==null || b==null)return false;
    if(Geometry.forTransport(a).encode().equals(Geometry.forTransport(b).encode()))return true;
    // A singleton physical interval's intersection may make its previously unspecified
    // full-interval resolution explicit. Normalize through self-intersection only when
    // topology, temporal kind and every explicitly declared resolution survive unchanged.
    try {
      var repository=org.integratedmodelling.common.knowledge.GeometryRepository.INSTANCE;
      var left=repository.scale(a);var right=repository.scale(b);
      var lt=left.getTime();var rt=right.getTime();
      if(lt==null || rt==null || lt.getTimeType()!=org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time.Type.PHYSICAL
          || rt.getTimeType()!=lt.getTimeType() || lt.isRegular() || rt.isRegular() || lt.size()!=1 || rt.size()!=1
          || !sameTopology(a,b))return false;
      var lc=repository.getIntersection(a,a,Geometry.class);var rc=repository.getIntersection(b,b,Geometry.class);
      if(!sameTopology(a,lc) || !sameTopology(b,rc))return false;
      var lct=repository.scale(lc).getTime();var rct=repository.scale(rc).getTime();
      if(lct.getTimeType()!=lt.getTimeType() || rct.getTimeType()!=rt.getTimeType()
          || !retainsResolution(lt.getResolution(),lct.getResolution())
          || !retainsResolution(rt.getResolution(),rct.getResolution()))return false;
      return Geometry.forTransport(lc).encode().equals(Geometry.forTransport(rc).encode());
    } catch(RuntimeException invalidSupport) {return false;}
  }
  private static boolean sameTopology(Geometry first,Geometry second) {
    var a=Geometry.forTransport(first).getDimensions();var b=Geometry.forTransport(second).getDimensions();
    if(a.size()!=b.size())return false;
    for(int i=0;i<a.size();i++) {
      var x=a.get(i);var y=b.get(i);
      if(x.getType()!=y.getType() || x.isGeneric()!=y.isGeneric() || x.isRegular()!=y.isRegular()
          || x.getDimensionality()!=y.getDimensionality() || x.size()!=y.size() || !Objects.equals(x.getShape(),y.getShape())
          || x.getType()!=Geometry.Dimension.Type.TIME && !Objects.equals(x.encode(),y.encode()))return false;
      // Time.merge rebuilds physical bounds and can omit coverage or other extra metadata.
      // This fallback only understands the basic interval plus derived resolution; richer
      // supports must remain exactly equal or await an explicit support-mapping contract.
      if(x.getType()==Geometry.Dimension.Type.TIME) {
        var supported=Set.of("tstart","tend","ttype","tscope","tunit");
        if(!supported.containsAll(x.getParameters().keySet()) || !supported.containsAll(y.getParameters().keySet()))return false;
      }
    }
    return true;
  }
  private static boolean retainsResolution(
      org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time.Resolution before,
      org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time.Resolution after) {
    return before==null || after!=null && before.getType()==after.getType()
        && Double.compare(before.getMultiplier(),after.getMultiplier())==0;
  }
  private static boolean compatibleQuality(Observable actual,Observable requested,ContextScope scope) {
    if(actual==null || requested==null)return false;
    String expected=requested.getUrn();
    if(requested.getObserverSemantics()==null && actual.getObserverSemantics()!=null) {
      try {expected=org.integratedmodelling.common.knowledge.ObservableImpl
          .withObserverSemantics(requested,actual.getObserverSemantics()).getUrn();}
      catch(IllegalArgumentException noncanonical) {return false;}
    }
    return Objects.equals(expected,actual.getUrn())
        && org.integratedmodelling.klab.runtime.ObserverResolution.preference(actual,requested,scope)>=0;
  }
}
