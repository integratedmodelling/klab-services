package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.integratedmodelling.common.knowledge.*;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.runtime.objects.*;
import org.junit.jupiter.api.*;

class MemberQualityResolutionTest {
  @BeforeAll static void configure() { org.integratedmodelling.klab.configuration.ServiceConfiguration.injectInstantiators(); }
  org.integratedmodelling.klab.services.scopes.ServiceContextScope scope; Reasoner reasoner; Reasoner.Capabilities caps;
  org.integratedmodelling.klab.api.services.RuntimeService runtime;
  ObservationImpl region,one,two,query; Observable quality,members; MemberQualityRequest request;
  Geometry support;
  @BeforeEach void setup() {
    support=Geometry.create("t0(1){tstart=0,tend=10,ttype=PHYSICAL}");
    scope=mock(org.integratedmodelling.klab.services.scopes.ServiceContextScope.class);reasoner=mock(Reasoner.class);caps=mock(Reasoner.Capabilities.class);
    runtime=mock(org.integratedmodelling.klab.api.services.RuntimeService.class);
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);when(reasoner.capabilities(scope)).thenReturn(caps);
    when(caps.getServiceId()).thenReturn("reasoner");when(caps.getKnowledgeRevision()).thenReturn(7L);
    region=observation(10,"test:Region",SemanticType.SUBJECT);one=observation(11,"test:Stream",SemanticType.SUBJECT);
    two=observation(12,"test:Stream",SemanticType.SUBJECT);query=observation(0,"each test:Stream",SemanticType.SUBJECT);
    members=query.getObservable();((ConceptImpl)members.getSemantics()).setCollective(true);
    quality=observation(30,"test:Gradient",SemanticType.QUALITY).getObservable();
    ((ConceptImpl)quality.getSemantics()).setDescriptionType(Contextualization.QUANTIFICATION);
    ((ObservableImpl)quality).setDescriptionType(Contextualization.QUANTIFICATION);
    when(scope.getContextObservation()).thenReturn(region);
    for(var o:List.of(region,one,two))when(scope.getObservation(o.getId())).thenReturn(o);
    when(reasoner.resolveObservable(members.getUrn())).thenReturn(members);
    when(reasoner.resolveObservable(quality.getUrn())).thenReturn(quality);
    when(reasoner.inherent(quality)).thenReturn(one.getObservable().getSemantics());
    when(reasoner.is(any(),any())).thenReturn(true);
    when(runtime.getMembers(query,scope)).thenReturn(List.of(one,two));
    for(var member:List.of(one,two)) {
      var child=mock(org.integratedmodelling.klab.services.scopes.ServiceContextScope.class);when(scope.within(member)).thenReturn(child);
      when(child.getContextObservation()).thenReturn(member);
      when(runtime.submit(any(),eq(child))).thenAnswer(call->{
        var result=observation(member.getId()+100,"test:Gradient",SemanticType.QUALITY);
        result.setObservable(quality);result.setParentId(member.getId());
        return CompletableFuture.completedFuture(result);
      });
    }
    request=new MemberQualityRequest(new SingularContextBinding(10,region.getUrn(),region.getObservable().getUrn(),
        Geometry.forTransport(support).encode(),quality.getUrn(),"reasoner",7),members.getUrn(),quality.getUrn());
  }
  ObservationImpl observation(long id,String name,SemanticType type) {
    var concept=new ConceptImpl();concept.setUrn(name);concept.setName(name);concept.setReferenceName(name.replace(':','_').replace(' ','_'));concept.setType(EnumSet.of(type));
    var observable=new ObservableImpl();observable.setUrn(name);observable.setSemantics(concept);
    var value=new ObservationImpl();value.setId(id);value.setUrn("observation:"+id);value.setObservable(observable);
    value.setGeometry(support);value.setEventTimestamps(List.of(0L));value.setResolvedCoverage(1);return value;
  }
  CompletableFuture<MemberQualityCollection> resolve() {
    return MemberQualityResolution.resolve(runtime,request,scope,(observable,view)->query);
  }
  @Test void nativeResultsRemainSeparateAndKeyedByActualMember() {
    var view=resolve().join();assertEquals(2,view.getEntries().size());
    assertEquals(List.of(11L,12L),view.getEntries().stream().map(e->e.getMember().getId()).toList());
    for(var entry:view.getEntries())assertEquals(entry.getMember().getId(),entry.getQuality().getParentId());
    var firstScope=scope.within(one);var secondScope=scope.within(two);
    verify(runtime).submit(any(),eq(firstScope));verify(runtime).submit(any(),eq(secondScope));
    assertEquals(10,scope.getContextObservation().getId());
  }
  @Test void completeEmptyDiscoveryYieldsEmptyView() {
    when(runtime.getMembers(query,scope)).thenReturn(List.of());assertTrue(resolve().join().getEntries().isEmpty());
    verify(runtime,never()).submit(any(),any());
  }
  @Test void failedDiscoveryIsNotEmptySuccess() {
    query.setEmpty(true);assertThrows(Exception.class,()->resolve().join());verify(runtime,never()).submit(any(),any());
  }
  @Test void partialDiscoveryRejectedBeforeNativeComputation() {
    query.setResolvedCoverage(.5);assertThrows(Exception.class,()->resolve().join());verify(runtime,never()).submit(any(),any());
  }
  @Test void inaccessibleMemberRejectedBeforeAnyComputation() {
    when(scope.getObservation(12)).thenReturn(null);assertThrows(Exception.class,()->resolve().join());
    verify(runtime,never()).submit(any(),any());
  }
  @Test void changedRevisionRejectedBeforeDiscovery() {
    when(caps.getKnowledgeRevision()).thenReturn(8L);assertThrows(Exception.class,()->resolve().join());verifyNoInteractions(runtime);
  }
  @Test void wrongNativeResultParentRejected() {
    var childScope=scope.within(one);
    when(runtime.submit(any(),eq(childScope))).thenReturn(CompletableFuture.completedFuture(
        observation(111,"test:Gradient",SemanticType.QUALITY)));
    assertThrows(Exception.class,()->resolve().join());
  }
  @Test void unrelatedNativeBearerRejected() {
    when(reasoner.is(any(),any())).thenReturn(false);assertThrows(Exception.class,()->resolve().join());verifyNoInteractions(runtime);
  }
  @Test void cancellingPendingMemberCancelsChildAndNeverSchedulesNextMember() {
    var childScope=scope.within(one);var pending=new CompletableFuture<Observation>();
    when(runtime.submit(any(),eq(childScope))).thenReturn(pending);
    var task=resolve();assertFalse(task.isDone());task.cancel(true);
    assertTrue(pending.isCancelled());assertTrue(task.isCancelled());
    var secondScope=scope.within(two);verify(runtime,never()).submit(any(),eq(secondScope));
  }
  @Test void valuationAdmissionIsScopedToSelectionAndEachMemberUsesItsOwnNativeContext() {
    ((ConceptImpl)quality.getSemantics()).getType().add(SemanticType.MONEY);
    ((ObservableImpl)quality).setDescriptionType(Contextualization.MEASURE);
    ((ObservableImpl)quality).setCurrency(new org.integratedmodelling.klab.api.data.mediation.impl.CurrencyImpl("EUR@2015"));
    when(reasoner.inherent(quality)).thenReturn(null);
    var selection = new org.integratedmodelling.klab.runtime.language.MemberPresence(members, quality);
    assertThrows(IllegalArgumentException.class, () -> MemberQualityResolution.preflight(request, scope));
    var admitted = MemberQualityResolution.requireSelection(request, selection, scope);
    var task = new MemberQualityTask<MemberQualityCollection>();
    var view = MemberQualityResolution.resolve(runtime, request, scope, (m,v) -> query, task, admitted).join();
    assertEquals(2, view.getEntries().size());
    verify(reasoner).applicableObservables(quality.getSemantics());
    verify(reasoner).is(any(), any()); // One shared native type across two distinct members.
    var first = scope.within(one);
    var second = scope.within(two);
    verify(runtime).submit(any(), eq(first));
    verify(runtime).submit(any(), eq(second));
  }

  @Test void memberSelectionRequiresApplicabilityAndScalarSupportBeforeStartingChildren() {
    var selection = new org.integratedmodelling.klab.runtime.language.MemberPresence(members, quality);
    when(reasoner.inherent(quality)).thenReturn(null);
    when(reasoner.applicableObservables(quality.getSemantics())).thenReturn(List.of(region.getObservable().getSemantics()));
    when(reasoner.is(any(),any())).thenReturn(false);
    assertThrows(IllegalArgumentException.class, () ->
        MemberQualityResolution.requireSelection(request, selection, scope));
    when(reasoner.is(any(),any())).thenReturn(true);
    var admitted = MemberQualityResolution.requireSelection(request, selection, scope);
    one.setGeometry(Geometry.create(StorageConsumerExecutionTest.GRID));
    var task = new MemberQualityTask<MemberQualityCollection>();
    var failure = assertThrows(java.util.concurrent.CompletionException.class, () ->
        MemberQualityResolution.resolve(runtime, request, scope, (m,v) -> query, task, admitted).join());
    assertTrue(failure.getCause().getMessage().contains("reduction"));
    verify(runtime,never()).submit(any(), any());
  }

  @Test void retainedCycleDoesNotQueryCapabilitiesForEachPrice() {
    var hash = "semantic-content-v2:" + "a".repeat(64);
    var pin = new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding(
        "semantic-cycle-v1", "reasoner", "session", 7, hash, "lease");
    var binding = new ResolutionCycleBinding(1, "cycle", "context", "runtime", false, pin);
    var cycle = new org.integratedmodelling.klab.runtime.lifecycle.ResolutionCycle<>(
        "cycle", "context", false, binding, () -> {});
    doReturn(cycle).when(scope).getResolutionCycle();
    when(scope.getResolutionCycleBinding()).thenReturn(binding);
    when(scope.getId()).thenReturn("context");
    when(caps.getSemanticContentFingerprint()).thenReturn(hash);
    when(caps.getSemanticSessionId()).thenReturn("session");
    var witness = new SingularContextBinding(region.getId(), region.getUrn(), region.getObservable().getUrn(),
        Geometry.forTransport(support).encode(), quality.getUrn(), "reasoner", 7, hash, "session");
    request = new MemberQualityRequest(witness, members.getUrn(), quality.getUrn());
    var selection = new org.integratedmodelling.klab.runtime.language.MemberPresence(members, quality);
    var admitted = MemberQualityResolution.requireSelection(request, selection, scope);
    var task = new MemberQualityTask<MemberQualityCollection>();
    var view = MemberQualityResolution.resolve(runtime, request, scope, (m,v) -> query, task, admitted).join();
    assertEquals(2, view.getEntries().size());
    verify(reasoner, times(2)).capabilities(scope);
    when(scope.getResolutionCycleBinding()).thenReturn(null);
    assertThrows(IllegalStateException.class, () -> MemberQualityResolution.requireScope(view, scope));
  }

  @Test void timelessAcknowledgementRequiresTheSameVisibleSpatialContainer() {
    var grid = StorageConsumerExecutionTest.GRID;
    region.setEventTimestamps(List.of());
    // An ordinary temporal request must still prove an active time slice.
    assertFalse(SingularContextBinding.spatialMember(region));
    region.setGeometry(Geometry.create(grid.substring(grid.indexOf("S2"))));
    var binding = new SingularContextBinding(region.getId(), region.getUrn(), region.getObservable().getUrn(),
        Geometry.forTransport(region.getGeometry()).encode(), quality.getUrn(), "reasoner", 7);
    assertTrue(SingularContextBinding.spatialMember(region));
    assertFalse(SingularContextBinding.eligible(region));
    assertSame(region, binding.requireMemberContext(scope));
    assertThrows(IllegalStateException.class, () -> binding.requireContext(scope));
    when(scope.getObservation(region.getId())).thenReturn(null);
    assertThrows(IllegalStateException.class, () -> binding.requireMemberContext(scope));
    region.setId(-3);
    assertFalse(SingularContextBinding.spatialMember(region));
  }

  @Test void cancellingSelectionAfterOnePricePreventsNextSubmission() {
    var third = observation(13, "test:Stream", SemanticType.SUBJECT);
    when(scope.getObservation(13)).thenReturn(third);
    when(runtime.getMembers(query,scope)).thenReturn(List.of(one,two,third));
    var pending = new CompletableFuture<Observation>();
    var second = scope.within(two);
    var first = scope.within(one);
    when(runtime.submit(any(),eq(second))).thenReturn(pending);
    var selection = new org.integratedmodelling.klab.runtime.language.MemberPresence(members, quality);
    var admitted = MemberQualityResolution.requireSelection(request, selection, scope);
    var task = new MemberQualityTask<MemberQualityCollection>();
    MemberQualityResolution.resolve(runtime, request, scope, (m,v) -> query, task, admitted);
    verify(runtime).submit(any(),eq(first));
    assertTrue(task.cancel(true));
    assertTrue(pending.isCancelled());
    verify(scope,never()).within(third);
    assertTrue(task.isCancelled());
  }

  @Test void publicWrapperKeepsInvocationRegionWhileDiscoveryUsesOrdinarySubmit() {
    var service=mock(RuntimeService.class,CALLS_REAL_METHODS);
    doReturn(CompletableFuture.completedFuture(query)).when(service).submit(any(),eq(scope));
    doReturn(query).when(service).queryCollective(any(),eq(scope),isNull(),any(MemberQualityCollection.class));
    doReturn(List.of()).when(service).getMembers(any(),eq(scope));
    var view=service.resolveMemberQualities(request,scope).join();
    assertTrue(view.getEntries().isEmpty());assertEquals(10,view.getRequest().container().contextId());
    verify(scope,never()).within(isNull());
    verify(service).submit(any(),eq(scope));
  }

  private RuntimeService distributedRuntime() {
    var service = mock(RuntimeService.class, CALLS_REAL_METHODS);
    when(scope.getId()).thenReturn("region-test");
    when(scope.forMemberSelection(anyString())).thenReturn(scope);
    doReturn(CompletableFuture.completedFuture(query)).when(service).submit(any(), eq(scope));
    doReturn(query).when(service).queryCollective(any(), eq(scope), isNull(), any(MemberQualityCollection.class));
    doReturn(List.of(one, two)).when(service).getMembers(query, scope);
    for (var member : List.of(one, two)) {
      var child = scope.within(member);
      doAnswer(call -> {
        var target = call.getArgument(0, Observation.class);
        assertTrue(MemberQualityResolution.sameSupport(member.getGeometry(), target.getGeometry()));
        var result = observation(member.getId() + 100, quality.getUrn(), SemanticType.QUALITY);
        result.setGeometry(member.getGeometry());
        result.setObservable(quality);
        result.setParentId(member.getId());
        when(scope.getObservation(result.getId())).thenReturn(result);
        return CompletableFuture.completedFuture(result);
      }).when(service).submit(any(), eq(child));
    }
    return service;
  }

  private DistributedQualityBinding measured(boolean contained) {
    ((ObservableImpl)quality).setDescriptionType(Contextualization.MEASURE);
    ((ObservableImpl)quality).setUnit(new org.integratedmodelling.klab.api.data.mediation.impl.UnitImpl("m"));
    return new DistributedQualityBinding(members.getUrn(), quality.getUrn(), contained);
  }

  @Test void measuredNativeDistributionDoesNotWidenOrdinaryTypedPortsOrRepeatTypeChecks() {
    var service = distributedRuntime();
    var binding = measured(false);
    assertThrows(IllegalArgumentException.class, () -> MemberQualityResolution.preflight(request, scope));
    var view = (DistributedMemberQualityCollection)
        service.resolveDistributedQualities(binding, support, scope).join();
    assertEquals(2, view.getEntries().size());
    assertEquals(List.of(one, two), view.candidates());
    assertSame(query, view.discovery());
    assertEquals(10, view.getRequest().container().contextId());
    MemberQualityResolution.requireForConsumption(view, scope);
    MemberQualityResolution.requireForConsumption(view, scope);
    verify(service).submit(any(), eq(scope));
    var first = scope.within(one);
    var second = scope.within(two);
    verify(service).submit(any(), eq(first));
    verify(service).submit(any(), eq(second));
    verify(reasoner).inherent(quality);
    // One domain proof plus one shared concrete type for both members, including consumption.
    verify(reasoner, times(2)).is(any(), any());
    when(scope.getObservation(two.getId())).thenReturn(null);
    assertThrows(IllegalStateException.class, () -> MemberQualityResolution.requireForConsumption(view, scope));
  }

  @Test void submittedPlanReturnsAPagedViewAndRejectsChangedBearersBeforeDiscovery() {
    var service = distributedRuntime();
    var requested = observation(-99, "test:Gradient of each test:Stream", SemanticType.QUALITY);
    when(scope.getContextObservation()).thenReturn(null);
    when(reasoner.directInherent(requested.getObservable())).thenReturn(members.asConcept());
    var bearer = DistributedQualityBinding.collectiveBearer(requested.getObservable(), scope);
    var plan = DistributedQualityPlan.capture(measured(false), requested, scope, "reasoner", 7, null, null);
    assertThrows(IllegalStateException.class, () ->
        service.executeMemberResult(plan, region.getObservable().asConcept(), requested, scope));
    verify(service, never()).submit(any(), any());
    var result = service.executeMemberResult(plan, bearer, requested, scope);
    assertEquals(Observation.QUERY_ID, result.getId());
    var view = DistributedQualityView.from(result);
    assertEquals(2, view.size());
    assertEquals(List.of(11L, 12L), view.page(scope, 0, 64).stream()
        .map(row -> row.getQuality().getParentId()).toList());
    verify(service).submit(any(), eq(scope));
  }

  @Test void selectedViewIsRevalidatedDirectlyAndOnlySelectedMemberGetsAQuality() {
    var service = distributedRuntime();
    var binding = measured(false);
    var receipt = new CollectiveSelectionView(1, members.getUrn(), "each test:NativeStream",
        List.of("test:Freshwater"), List.of("test:Environment"), "reasoner", 7, 0,
        null, support.encode(), 60, List.of(80L),
        List.of(new CollectiveSelectionView.Member(11, one.getObservable().getUrn(), support.encode()),
            new CollectiveSelectionView.Member(12, two.getObservable().getUrn(), support.encode())),
        List.of(12L), scope.getId(), null, null);
    query.getMetadata().put(CollectiveSelectionView.DATA_KEY,
        org.integratedmodelling.klab.utilities.Utils.Json.asString(receipt));
    // getMembers is the real receipt validation boundary, exercised separately by selection tests.
    doReturn(List.of(two)).when(service).getMembers(query, scope);
    var view = (DistributedMemberQualityCollection)
        service.resolveDistributedQualities(binding, support, scope).join();
    assertSame(query, view.discovery());
    assertEquals(List.of(one, two), view.candidates());
    assertEquals(List.of(12L), view.getEntries().stream().map(e -> e.getMember().getId()).toList());
    verify(service).getMembers(same(query), eq(scope));
    verify(service, never()).queryCollective(any(), any(), any(), any());
    // The classified membership proof is dynamic. Only the domain-to-bearer check is static.
    verify(reasoner).is(any(), any());
    var first = scope.within(one);
    var second = scope.within(two);
    verify(service, never()).submit(any(), eq(first));
    verify(service).submit(any(), eq(second));
    when(scope.getObservation(one.getId())).thenReturn(null);
    assertThrows(IllegalStateException.class, () -> MemberQualityResolution.requireForConsumption(view, scope));
  }

  @Test void retainedDistributionBindsOneSharedMeaningForThirteenNativeSubmissions() {
    var service = distributedRuntime();
    var hash = "semantic-content-v2:" + "a".repeat(64);
    var pin = new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding(
        "semantic-cycle-v1", "reasoner", "session", 7, hash, "lease");
    var binding = new ResolutionCycleBinding(1, "cycle", "region-test", "runtime", false, pin);
    var cycle = new org.integratedmodelling.klab.runtime.lifecycle.ResolutionCycle<>(
        "cycle", "region-test", false, binding, () -> {});
    doReturn(cycle).when(scope).getResolutionCycle();
    when(scope.getResolutionCycleBinding()).thenReturn(binding);
    var cohort = new ArrayList<Observation>(List.of(one, two));
    for (long id = 13; id <= 23; id++) {
      var member = observation(id, "test:Stream", SemanticType.SUBJECT);
      cohort.add(member);
      when(scope.getObservation(id)).thenReturn(member);
      var child = mock(org.integratedmodelling.klab.services.scopes.ServiceContextScope.class);
      when(scope.within(member)).thenReturn(child);
      when(child.getContextObservation()).thenReturn(member);
      var measurement = observation(id + 100, quality.getUrn(), SemanticType.QUALITY);
      measurement.setObservable(quality);
      measurement.setParentId(id);
      when(scope.getObservation(id + 100)).thenReturn(measurement);
      doReturn(CompletableFuture.completedFuture(measurement)).when(service).submit(any(), eq(child));
    }
    doReturn(cohort).when(service).getMembers(query, scope);
    var view = service.resolveDistributedQualities(measured(false), support, scope).join();
    assertEquals(13, view.getEntries().size());
    MemberQualityResolution.requireForConsumption(view, scope);
    verify(service, times(14)).submit(any(), any()); // One discovery and thirteen native children.
    verify(service).getMembers(query, scope);
    verify(reasoner, never()).capabilities(any());
    verify(reasoner, times(2)).resolveObservable(anyString());
    verify(reasoner, times(2)).is(any(), any());
    verify(reasoner).inherent(quality);
  }

  @Test void geometryAloneAllowsDistributionButCannotSupplyAContainerProjection() {
    var service = distributedRuntime();
    when(scope.getContextObservation()).thenReturn(null);
    var view = (DistributedMemberQualityCollection)
        service.resolveDistributedQualities(measured(false), support, scope).join();
    assertNull(view.getRequest());
    assertEquals(2, view.getEntries().size());
    MemberQualityResolution.requireForConsumption(view, scope);
    assertThrows(Exception.class, () -> service.resolveDistributedQualities(measured(true), support, scope).join());
    verify(service).submit(any(), eq(scope));
    when(caps.getKnowledgeRevision()).thenReturn(8L);
    assertThrows(IllegalStateException.class, () -> MemberQualityResolution.requireForConsumption(view, scope));
  }

  private static Geometry footprint(int start, int end) {
    var wkt = "EPSG:4326 POLYGON ((" + start + " 0," + start + " 4," + end + " 4,"
        + end + " 0," + start + " 0))";
    return Geometry.create("s2(1,1){proj=EPSG:4326,shape=" + wkt.replace(",", "&comma;") + "}");
  }

  private void generatedMembers() {
    support = Geometry.create("T0(1){tstart=1000,tend=11000,ttype=PHYSICAL}" + footprint(0, 4).encode());
    for (var observation : List.of(region, query, one, two)) observation.setGeometry(support);
    for (var member : List.of(one, two)) member.setEventTimestamps(List.of());
  }

  @Test void boundedGeneratedMembersCanInitializeQualitiesOnlyAfterDiscovery() {
    generatedMembers();
    assertTrue(SingularContextBinding.discoveredMember(one));
    assertFalse(SingularContextBinding.eligible(one));
    assertFalse(SingularContextBinding.spatialMember(one));
    var witness = new SingularContextBinding(one.getId(), one.getUrn(), one.getObservable().getUrn(),
        Geometry.forTransport(support).encode(), quality.getUrn(), "reasoner", 7);
    when(scope.getContextObservation()).thenReturn(one);
    assertThrows(IllegalStateException.class, () -> witness.requireContext(scope));
    assertThrows(IllegalStateException.class, () -> witness.requireMemberContext(scope));

    when(scope.getContextObservation()).thenReturn(region);
    request = new MemberQualityRequest(new SingularContextBinding(region.getId(), region.getUrn(),
        region.getObservable().getUrn(), Geometry.forTransport(support).encode(), quality.getUrn(),
        "reasoner", 7), members.getUrn(), quality.getUrn());
    assertThrows(java.util.concurrent.CompletionException.class, () -> resolve().join());
    verify(runtime).getMembers(query, scope);
    verify(runtime, never()).submit(any(), any());

    var service = distributedRuntime();
    var view = service.resolveDistributedQualities(measured(false), support, scope).join();
    assertEquals(List.of(one.getId(), two.getId()), view.getEntries().stream()
        .map(entry -> entry.getQuality().getParentId()).toList());
    MemberQualityResolution.requireForConsumption(view, scope);
    for (var member : List.of(one, two)) {
      var child = scope.within(member);
      verify(service).submit(any(), eq(child));
      assertTrue(member.getEventTimestamps().isEmpty());
    }
    when(scope.getId()).thenReturn("different-context");
    assertThrows(IllegalStateException.class, () -> MemberQualityResolution.requireForConsumption(view, scope));
  }

  @Test void scopeMustReturnTheDiscoveredMemberIdBeforeAnyNativeInitialization() {
    generatedMembers();
    var service = distributedRuntime();
    var replacement = observation(13, two.getObservable().getUrn(), SemanticType.SUBJECT);
    replacement.setUrn(two.getUrn());
    replacement.setEventTimestamps(List.of());
    when(scope.getObservation(two.getId())).thenReturn(replacement);
    assertThrows(java.util.concurrent.CompletionException.class, () ->
        service.resolveDistributedQualities(measured(false), support, scope).join());
    var first = scope.within(one);
    var second = scope.within(two);
    verify(service, never()).submit(any(), eq(first));
    verify(service, never()).submit(any(), eq(second));
  }

  @Test void focusedDiscoveryUsesOnlyTheRequestedSubsetAndPreservesTheOuterWitness() {
    var service = distributedRuntime();
    region.setGeometry(footprint(0, 6));
    query.setGeometry(footprint(1, 5));
    one.setGeometry(footprint(1, 3));
    two.setGeometry(footprint(3, 5));
    var view = (DistributedMemberQualityCollection)
        service.resolveDistributedQualities(measured(false), query.getGeometry(), scope).join();
    assertEquals(2, view.getEntries().size());
    assertEquals(Geometry.forTransport(region.getGeometry()).encode(), view.getRequest().container().contextSupport());
    assertTrue(MemberQualityResolution.sameSupport(query.getGeometry(), view.support()));
    assertThrows(Exception.class, () -> service.resolveDistributedQualities(measured(false), footprint(1, 7), scope).join());
    verify(service).submit(argThat((Observation o) -> MemberQualityResolution.sameSupport(query.getGeometry(), o.getGeometry())),
        eq(scope));
  }

  @Test void onlyExplicitProjectionAcceptsCrossingMembersAndKeepsTheirNativeFootprint() {
    var service = distributedRuntime();
    support = footprint(0, 4);
    region.setGeometry(support);
    query.setGeometry(support);
    one.setGeometry(footprint(2, 6));
    two.setGeometry(footprint(4, 6)); // common edge
    for (var member : List.of(one, two, region)) member.setEventTimestamps(List.of());
    assertThrows(Exception.class, () -> service.resolveDistributedQualities(measured(false), support, scope).join());
    var view = (DistributedMemberQualityCollection)
        service.resolveDistributedQualities(measured(true), support, scope).join();
    assertEquals(1, view.getEntries().size());
    assertEquals(one.getId(), view.getEntries().getFirst().getMember().getId());
    assertTrue(MemberQualityResolution.sameSupport(
        one.getGeometry(), view.getEntries().getFirst().getQuality().getGeometry()));
    var first = scope.within(one);
    var second = scope.within(two);
    verify(service).submit(any(), eq(first));
    verify(service, never()).submit(any(), eq(second));
    MemberQualityResolution.requireForConsumption(view, scope);
    assertThrows(IllegalStateException.class, () ->
        MemberQualityResolution.requireDistributedForConsumption(view, scope, false));
  }
  @Test void invalidPublicRequestCannotStartDiscovery() {
    var service=mock(RuntimeService.class,CALLS_REAL_METHODS);
    when(reasoner.is(any(),any())).thenReturn(false);
    assertThrows(Exception.class,()->service.resolveMemberQualities(request,scope).join());
    verify(service,never()).submit(any(),any());
  }
  @Test void publicCancellationCancelsDiscoveryAndNeverStartsMembers() {
    var service=mock(RuntimeService.class,CALLS_REAL_METHODS);var pending=new CompletableFuture<Observation>();
    doReturn(pending).when(service).submit(any(),eq(scope));
    var task=service.resolveMemberQualities(request,scope);assertFalse(task.isDone());task.cancel(true);
    assertTrue(pending.isCancelled());verify(service,never()).getMembers(any(),any());
  }
  @Test void implicitNativeRequestRetainsCompatibleSpecificResultsAndAbsoluteFallback() {
    var observer=observation(50,"test:Observer",SemanticType.AGENT);when(scope.getObserver()).thenReturn(observer);
    when(reasoner.semanticDistance(any(),any(),isNull(),eq(7L))).thenReturn(0);
    var specific=ObservableImpl.withObserverSemantics(quality,observer.getObservable().asConcept());
    var firstScope=scope.within(one);
    var result=observation(111,"test:Gradient",SemanticType.QUALITY);result.setObservable(specific);result.setParentId(one.getId());
    when(runtime.submit(any(),eq(firstScope))).thenReturn(CompletableFuture.completedFuture(result));
    var view=resolve().join();
    assertEquals(specific.getUrn(),view.getEntries().getFirst().getQuality().getObservable().getUrn());
    assertEquals(quality.getUrn(),view.getEntries().get(1).getQuality().getObservable().getUrn());
    assertEquals(50L,view.getObserverId());
    for(var entry:view.getEntries())when(scope.getObservation(entry.getQuality().getId())).thenReturn(entry.getQuality());
    assertDoesNotThrow(()->MemberQualityResolution.requireForConsumption(view,scope));
    when(reasoner.semanticDistance(any(),any(),isNull(),eq(7L))).thenReturn(-1);
    assertThrows(IllegalStateException.class,()->MemberQualityResolution.requireForConsumption(view,scope));
    assertThrows(Exception.class,()->resolve().join());
  }
  @Test void consumedNativeResultMustStillBeCompleteAndMemberTypeMustStillMatch() {
    var view=resolve().join();
    for(var entry:view.getEntries())when(scope.getObservation(entry.getQuality().getId())).thenReturn(entry.getQuality());
    var first=(ObservationImpl)view.getEntries().getFirst().getQuality();first.setResolvedCoverage(Double.NaN);
    assertThrows(IllegalStateException.class,()->MemberQualityResolution.requireForConsumption(view,scope));
    first.setResolvedCoverage(1);when(reasoner.is(one.getObservable(),members.getSemantics().singular())).thenReturn(false);
    assertThrows(IllegalStateException.class,()->MemberQualityResolution.requireForConsumption(view,scope));
  }
  @Test void canonicalSupportComparisonPreservesActualBoundsAndDistribution() {
    var subset=Geometry.create("T0(1){ttype=PHYSICAL,tstart=1000,tend=4000}");
    var container=Geometry.create("T0(1){ttype=PHYSICAL,tstart=1000,tend=10000}");
    assertTrue(MemberQualityResolution.sameSupport(subset,RuntimeService.intersection(subset,container)));
    assertFalse(MemberQualityResolution.sameSupport(subset,container));
    assertFalse(MemberQualityResolution.sameSupport(subset,Geometry.create("T1(3){ttype=GRID,tstart=1000,tend=4000}")));
    assertTrue(MemberQualityResolution.sameSupport(subset,Geometry.create("T0(1){ttype=PHYSICAL,tstart=1000,tend=4000,tscope=3,tunit=SECOND}")));
    assertFalse(MemberQualityResolution.sameSupport(subset,Geometry.create("T0(1){ttype=PHYSICAL,tstart=1000,tend=4000,tscope=1,tunit=SECOND}")));
  }
  @Test void supportNormalizationCannotEraseExplicitCoverageOrOtherTemporalMetadata() {
    var plain=Geometry.create("T0(1){ttype=PHYSICAL,tstart=1000,tend=4000}");
    var covered=Geometry.create("T0(1){ttype=PHYSICAL,tstart=1000,tend=4000,coverageunit=SECOND,coveragestart=1,coverageend=4}");
    var other=Geometry.create("T0(1){ttype=PHYSICAL,tstart=1000,tend=4000,coverageunit=SECOND,coveragestart=2,coverageend=4}");
    assertTrue(MemberQualityResolution.sameSupport(covered,covered));
    assertFalse(MemberQualityResolution.sameSupport(covered,plain));
    assertFalse(MemberQualityResolution.sameSupport(plain,covered));
    assertFalse(MemberQualityResolution.sameSupport(covered,other));
  }
}
