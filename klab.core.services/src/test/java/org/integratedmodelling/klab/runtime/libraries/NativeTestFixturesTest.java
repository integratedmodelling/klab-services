package org.integratedmodelling.klab.runtime.libraries;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.Serializable;
import java.util.List;
import java.util.Map;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.DistributedQualityView;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.Semantics;
import org.integratedmodelling.klab.api.knowledge.Cohort;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollectionImpl;
import org.integratedmodelling.klab.runtime.kactors.TestCaseBase;
import org.integratedmodelling.klab.runtime.lifecycle.ResolutionCycle;
import org.integratedmodelling.klab.runtime.storage.StorageReads;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.junit.jupiter.api.Test;

class NativeTestFixturesTest {
  /** Test-only shape of the already public native method; not a production service interface. */
  public interface NativeCatalogAccess {
    Cohort getCohortFor(Semantics semantics, ContextScope scope, boolean addIfMissing);
  }
  @org.junit.jupiter.api.BeforeAll static void initialize() {
    org.integratedmodelling.klab.configuration.ServiceConfiguration.injectInstantiators();
  }
  static class Fixture {
    final ContextScope context;
    final DigitalTwin twin;
    final RuntimeService runtime = mock(RuntimeService.class, withSettings().extraInterfaces(RuntimeService.Testing.class, NativeCatalogAccess.class));
    final TestCaseBase agent = mock(TestCaseBase.class);
    final TestCaseBase.TestCaseScope owner = new TestCaseBase.TestCaseScope(agent, null, null);
    final Parameters<String> data = Parameters.create();
    Fixture() { this(mock(ContextScope.class), mock(DigitalTwin.class)); }
    Fixture(ContextScope context, DigitalTwin twin) {
      this.context = context;
      this.twin = twin;
      when(context.getId()).thenReturn("native-fixture");when(context.getDigitalTwin()).thenReturn(twin);
      when(context.getData()).thenReturn(data);when(context.getService(RuntimeService.class)).thenReturn(runtime);
      when(agent.status()).thenReturn("running");owner.registerContext(context);
    }
    void grant() { assertTrue(NativeTestFixtures.grant(owner, context)); }
  }

  private static Fixture pendingFixture() {
    return new Fixture(mock(ServiceContextScope.class),
        mock(DigitalTwin.class, withSettings().extraInterfaces(NativeTestFixtures.PendingResolution.class)));
  }

  @Test void awaitCyclesRejectsUnpermittedAndSelfBlockingWaits() {
    var f = pendingFixture();
    var local = (ServiceContextScope) f.context;
    assertThrows(IllegalArgumentException.class, () -> CoreActorLibrary.Inspector.awaitcycles(f.owner, local));
    f.grant();
    doReturn(mock(ResolutionCycle.class)).when(local).getResolutionCycle();
    assertThrows(IllegalArgumentException.class, () -> CoreActorLibrary.Inspector.awaitcycles(f.owner, local));
    doReturn(null).when(local).getResolutionCycle();
    when(local.getCurrentTransaction()).thenReturn(mock(DigitalTwin.Transaction.class));
    assertThrows(IllegalArgumentException.class, () -> CoreActorLibrary.Inspector.awaitcycles(f.owner, local));
    verify((NativeTestFixtures.PendingResolution) f.twin, never()).awaitPendingResolution();
  }

  @Test void awaitCyclesUsesTheOwnedTwinOnceAndPropagatesTimeout() {
    var f = pendingFixture();
    f.grant();
    var barrier = (NativeTestFixtures.PendingResolution) f.twin;
    assertTrue(CoreActorLibrary.Inspector.awaitcycles(f.owner, f.context));
    verify(barrier).awaitPendingResolution();
    var timeout = new IllegalStateException("Context cycle did not drain", new java.util.concurrent.TimeoutException());
    doThrow(timeout).when(barrier).awaitPendingResolution();
    assertSame(timeout, assertThrows(IllegalStateException.class,
        () -> CoreActorLibrary.Inspector.awaitcycles(f.owner, f.context)));
    verify(barrier, times(2)).awaitPendingResolution();
  }

  @Test void eventBoundaryCheckRejectsFailedSubmissionsBeforeEnumeratingMembers() {
    var f = new Fixture();f.grant();
    when(f.agent.sendToConsole(any(RuntimeAgent.Scope.class), any(), anyString())).thenReturn(true);
    // Use the actual owning testcase scope: evidence authorization must run before validation.
    when(f.agent.getName()).thenReturn("event-boundary-test");
    var failed = Observation.empty(org.integratedmodelling.klab.api.services.runtime.Notification.error(
        "Missing klab.generators.random.events"));
    assertFalse(CoreActorLibrary.Inspector.eventboundarycheck(f.owner, f.context, failed));
    assertFalse(CoreActorLibrary.Inspector.eventboundarycheck(f.owner, f.context, null));
    assertFalse(CoreActorLibrary.Inspector.eventboundarycheck(f.owner, f.context,
        new org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl()));
    verify(f.agent).sendToConsole(eq(f.owner), eq(RuntimeAgent.ConsoleMessageType.STDOUT),
        contains("Missing klab.generators.random.events"));
    verify(f.runtime, never()).getMembers(any(), any());
    verify(f.twin, never()).getKnowledgeGraph();
  }

  @Test void eventBoundaryCheckStillEnumeratesOnceAndRequiresBothCommittedCallbacks() {
    var f = new Fixture();f.grant();
    when(f.agent.sendToConsole(any(RuntimeAgent.Scope.class), any(), anyString())).thenReturn(true);
    var events = new org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl();
    events.setId(42);
    var observable = mock(Observable.class);
    var semantics = mock(Concept.class);
    events.setObservable(observable);
    when(observable.getSemantics()).thenReturn(semantics);
    when(observable.is(SemanticType.EVENT)).thenReturn(true);
    when(semantics.isCollective()).thenReturn(true);
    var member = new org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl();
    member.setUrn("random:event/42/1000/2000/0");
    member.setGeometry(Geometry.create("T0(1){tstart=1500,tend=3000,ttype=PHYSICAL}"));
    member.getMetadata().put(NativeTestFixtures.EVENT_START, 1500L);
    member.getMetadata().put(NativeTestFixtures.EVENT_END, 3000L);
    member.getMetadata().put(org.integratedmodelling.klab.api.digitaltwin.ObservedEvent.STARTED, true);
    when(f.runtime.getMembers(events, f.context)).thenReturn(List.of(member));
    assertFalse(CoreActorLibrary.Inspector.eventboundarycheck(f.owner, f.context, events));
    member.getMetadata().put(org.integratedmodelling.klab.api.digitaltwin.ObservedEvent.ENDED, true);
    assertTrue(CoreActorLibrary.Inspector.eventboundarycheck(f.owner, f.context, events));
    verify(f.runtime, times(2)).getMembers(events, f.context);
    verify(f.context, never()).getService(Reasoner.class);
    verify(f.twin, never()).getKnowledgeGraph();
  }

  @Test void nonTestCallersAndMetadataFlagsCannotGrantOrExecuteFixtures() {
    var invalidContext = new Object();
    assertThrows(IllegalArgumentException.class, () -> CoreActorLibrary.Inspector.fixtures(mock(RuntimeAgent.Scope.class), invalidContext));
    var f = new Fixture();
    f.data.put(NativeTestFixtures.class.getName() + ".permit", Map.of("test", true, "owner", "fake"));
    assertThrows(IllegalArgumentException.class, () -> NativeTestFixtures.empty(mock(Data.Builder.class), Geometry.UNIVERSAL, null, f.context));
    assertThrows(IllegalArgumentException.class, () -> NativeTestFixtures.classify(null, f.context, null));
    assertThrows(IllegalArgumentException.class, () -> NativeTestFixtures.measure(null, f.context));
    assertThrows(IllegalArgumentException.class, () -> NativeTestFixtures.projectmax(null, null, null, f.context));
    assertThrows(IllegalArgumentException.class, () -> CoreActorLibrary.Inspector.distributed(f.owner, f.context, null, 0, 0));
    assertThrows(IllegalArgumentException.class, () -> CoreActorLibrary.Inspector.projected(f.owner, f.context, null, 0));
    assertThrows(IllegalArgumentException.class, () -> CoreActorLibrary.Inspector.distributedmember(f.owner, f.context, null, 0));
    assertThrows(IllegalArgumentException.class, () -> CoreActorLibrary.Inspector.distributedquality(f.owner, f.context, null, 0));
    assertThrows(IllegalArgumentException.class, () -> NativeTestFixtures.discoverAfter(null, null, null, f.context, null));
    when(f.context.getService(RuntimeService.class)).thenReturn(mock(RuntimeService.class));
    assertThrows(IllegalArgumentException.class, () -> NativeTestFixtures.grant(f.owner, f.context));
  }

  @Test void emptyFixtureOnlyExecutesThroughLiveOwnedPrivatePermitAndDoesNotFabricateGraphEffects() {
    var f = new Fixture();f.grant();
    var builder = mock(Data.Builder.class);
    NativeTestFixtures.empty(builder, Geometry.UNIVERSAL, null, f.context);
    assertEquals(1, NativeTestFixtures.count(f.owner, f.context, "empty"));
    verifyNoInteractions(builder);verify(f.twin, never()).getKnowledgeGraph();
    assertTrue(f.data.values().stream().noneMatch(value -> value instanceof Serializable));
    assertTrue(NativeTestFixtures.clear(f.owner, f.context));
    assertThrows(IllegalArgumentException.class, () -> NativeTestFixtures.empty(builder, Geometry.UNIVERSAL, null, f.context));
  }

  @Test void aBoundaryCallbackCannotWriteAnotherObservation() {
    var context = mock(ContextScope.class);
    var transaction = mock(DigitalTwin.Transaction.class);
    var builder = mock(Data.Builder.class);
    var transition = mock(Scheduler.Event.class);
    var scheduled = mock(Observation.class);
    var output = mock(Observation.class);
    when(context.getCurrentTransaction()).thenReturn(transaction);
    when(transition.getEvent()).thenReturn(scheduled);
    when(transition.getBoundary()).thenReturn(Scheduler.Event.Boundary.START);
    when(scheduled.getId()).thenReturn(41L);
    when(output.getId()).thenReturn(42L);

    assertThrows(IllegalStateException.class,
        () -> NativeTestFixtures.eventboundary(builder, output, transition, null, context));
    verifyNoInteractions(transaction, builder);
  }

  @Test void copiedPermitsCannotCrossTwinIdentityAndExpireWithTheirTestcase() {
    var f = new Fixture();f.grant();
    var id = f.context.getId();
    var other = mock(ContextScope.class);when(other.getId()).thenReturn(id);
    when(other.getDigitalTwin()).thenReturn(mock(DigitalTwin.class));when(other.getData()).thenReturn(f.data);
    when(other.getService(RuntimeService.class)).thenReturn(f.runtime);
    assertFalse(f.owner.ownsContext(other));
    assertThrows(IllegalArgumentException.class, () -> NativeTestFixtures.empty(null, Geometry.UNIVERSAL, null, other));
    f.owner.done();
    assertTrue(f.data.isEmpty());
    assertThrows(IllegalArgumentException.class, () -> NativeTestFixtures.empty(null, Geometry.UNIVERSAL, null, f.context));
    assertThrows(IllegalArgumentException.class, () -> NativeTestFixtures.grant(f.owner, f.context));
  }

  @Test void failingClassifierRequiresAnActualEarlierFamilyBeforeRecordingItsFailure() {
    var f = new Fixture();f.grant();
    var reasoner = mock(Reasoner.class);when(f.context.getService(Reasoner.class)).thenReturn(reasoner);
    var member = mock(Observation.class);var observable = mock(Observable.class);
    when(member.getObservable()).thenReturn(observable);when(f.context.getContextObservation()).thenReturn(member);
    var family = mock(Concept.class);when(family.getUrn()).thenReturn("test:Prior");when(family.is(SemanticType.PREDICATE)).thenReturn(true);
    when(reasoner.resolveConcept("test:Prior")).thenReturn(family);
    var call = mock(ServiceCall.class);when(call.getParameters()).thenReturn(Parameters.create("after", family));
    when(reasoner.directTraits(observable)).thenReturn(List.of());when(reasoner.directRoles(observable)).thenReturn(List.of());
    assertThrows(IllegalStateException.class, () -> NativeTestFixtures.failClassifier(observable, f.context, call));
    assertEquals(0, NativeTestFixtures.count(f.owner, f.context, "prior"));
    var concrete = mock(Concept.class);when(reasoner.is(concrete, family)).thenReturn(true);
    when(reasoner.directTraits(observable)).thenReturn(List.of(concrete));
    var failure = assertThrows(IllegalStateException.class, () -> NativeTestFixtures.failClassifier(observable, f.context, call));
    assertEquals("DELIBERATE_NATIVE_TEST_CLASSIFIER_FAILURE", failure.getMessage());
    assertEquals(1, NativeTestFixtures.count(f.owner, f.context, "prior"));
    assertEquals(1, NativeTestFixtures.count(f.owner, f.context, "classifier"));
    verify(f.twin, never()).getKnowledgeGraph();
  }

  @Test void failingConsumerMustReadTheActualSelectedInputBeforeFailing() {
    var f = new Fixture();f.grant();var selected = mock(Observation.class);
    when(selected.getId()).thenReturn(Observation.QUERY_ID);
    when(f.runtime.getMembers(selected, f.context)).thenReturn(List.of(mock(Observation.class), mock(Observation.class)));
    var failure = assertThrows(IllegalStateException.class, () -> NativeTestFixtures.failConsumer(null, null, Geometry.UNIVERSAL, f.context, selected));
    assertEquals("DELIBERATE_NATIVE_TEST_CONSUMER_FAILURE", failure.getMessage());
    assertEquals(1, NativeTestFixtures.count(f.owner, f.context, "consumer"));
    assertEquals(2, NativeTestFixtures.count(f.owner, f.context, "consumerMembers"));
    verify(f.runtime).getMembers(selected, f.context);verify(f.twin, never()).getKnowledgeGraph();
  }

  @Test void fixedProducerRequiresLivePermitAndEmitsOneOrdinaryBuilderObject() {
    var f = new Fixture();var builder = mock(Data.Builder.class);
    var geometry = Geometry.create("T0(1){tstart=0,tend=100,ttype=PHYSICAL}");
    var observable = mock(Observable.class);var collective = mock(Concept.class);
    when(observable.getSemantics()).thenReturn(collective);when(collective.isCollective()).thenReturn(true);
    when(observable.getUrn()).thenReturn("each test:Region");
    var individual = mock(Observable.class);when(individual.getSemantics()).thenReturn(mock(Concept.class));
    var mapper = mock(Observable.Builder.class);when(observable.builder(f.context)).thenReturn(mapper);
    when(mapper.collective(false)).thenReturn(mapper);when(mapper.buildObservable()).thenReturn(individual);
    when(builder.object(anyString(), eq(individual), eq(geometry), any())).thenReturn(mock(Data.Builder.class));
    assertThrows(IllegalArgumentException.class, () -> NativeTestFixtures.fixed(builder, geometry, observable, f.context));
    verifyNoInteractions(builder);
    f.grant();NativeTestFixtures.fixed(builder, geometry, observable, f.context);
    verify(builder).object(eq("fixed_member"), eq(individual), eq(geometry), any());
    assertEquals(1, NativeTestFixtures.count(f.owner, f.context, "discovery"));
    verifyNoMoreInteractions(builder);verify(f.twin, never()).getKnowledgeGraph();
    assertTrue(NativeTestFixtures.clear(f.owner, f.context));
    assertThrows(IllegalArgumentException.class, () -> NativeTestFixtures.fixed(builder, geometry, observable, f.context));
    verifyNoMoreInteractions(builder);
  }

  @Test void fixedProducerRejectsUniversalGeometryBeforeObjectEmission() {
    var f = new Fixture();f.grant();var builder = mock(Data.Builder.class);
    assertThrows(IllegalArgumentException.class, () -> NativeTestFixtures.fixed(builder, Geometry.UNIVERSAL, mock(Observable.class), f.context));
    verifyNoInteractions(builder);verify(f.twin, never()).getKnowledgeGraph();
  }

  static class OrderedFixture extends Fixture {
    final Reasoner reasoner = mock(Reasoner.class);
    final Concept family = mock(Concept.class), concrete = mock(Concept.class), targetConcept = mock(Concept.class);
    final Observable nativeObservable = mock(Observable.class), target = mock(Observable.class), individual = mock(Observable.class), memberMeaning = mock(Observable.class);
    final org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl member = new org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl();
    final org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl completed = new org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl();
    final Geometry geometry = Geometry.create("T0(1){tstart=0,tend=100,ttype=PHYSICAL}");
    final ServiceCall classification = mock(ServiceCall.class), discovery = mock(ServiceCall.class);
    final Data.Builder builder = mock(Data.Builder.class);
    OrderedFixture() {
      when(context.getService(Reasoner.class)).thenReturn(reasoner);
      when(family.getUrn()).thenReturn("test:Family");when(family.is(SemanticType.PREDICATE)).thenReturn(true);
      when(concrete.getUrn()).thenReturn("test:Concrete");when(concrete.is(SemanticType.PREDICATE)).thenReturn(true);
      when(reasoner.resolveConcept("test:Family")).thenReturn(family);when(reasoner.resolveConcept("test:Concrete")).thenReturn(concrete);
      when(reasoner.resolveObservable("test:Region")).thenReturn(nativeObservable);
      when(reasoner.satisfiable(concrete)).thenReturn(true);when(reasoner.lexicalRoot(concrete)).thenReturn(family);
      when(reasoner.is(concrete, family)).thenReturn(true);
      when(nativeObservable.getSemantics()).thenReturn(mock(Concept.class));
      when(nativeObservable.getUrn()).thenReturn("each test:Region");
      var nativeBuilder = mock(Observable.Builder.class);when(nativeObservable.builder(context)).thenReturn(nativeBuilder);
      when(nativeBuilder.collective(true)).thenReturn(nativeBuilder);when(nativeBuilder.buildObservable()).thenReturn(nativeObservable);
      when(target.getSemantics()).thenReturn(targetConcept);when(targetConcept.isCollective()).thenReturn(true);
      when(target.getUrn()).thenReturn("each test:Other");
      var outputBuilder = mock(Observable.Builder.class);when(target.builder(context)).thenReturn(outputBuilder);
      when(outputBuilder.collective(false)).thenReturn(outputBuilder);when(outputBuilder.buildObservable()).thenReturn(individual);
      member.setId(20);member.setUrn("test:member");member.setObservable(memberMeaning);member.setGeometry(geometry);
      completed.setId(Observation.QUERY_ID);completed.setObservable(nativeObservable);completed.setGeometry(geometry);completed.setResolvedCoverage(1);
      when(runtime.submit(any(Observation.class), eq(context))).thenReturn(java.util.concurrent.CompletableFuture.completedFuture(completed));
      when(runtime.getMembers(completed, context)).thenReturn(List.of(member));
      when(classification.getParameters()).thenReturn(Parameters.create("result", concrete));
      when(discovery.getParameters()).thenReturn(Parameters.create("members", "test:Region", "family", family));
      when(reasoner.directRoles(memberMeaning)).thenReturn(List.of());when(reasoner.directTraits(memberMeaning)).thenReturn(List.of());
      when(builder.object(anyString(), eq(individual), eq(geometry), any())).thenReturn(mock(Data.Builder.class));
      grant();
    }
    void invoke() {
      when(context.getContextObservation()).thenReturn(member);
      assertSame(concrete, NativeTestFixtures.classify(memberMeaning, context, classification));
      when(context.getContextObservation()).thenReturn(null);
    }
    void stage() { when(reasoner.directTraits(memberMeaning)).thenReturn(List.of(concrete)); }
    void discover() { NativeTestFixtures.discoverAfter(builder, geometry, target, context, discovery); }
  }

  @Test void alternatingClassificationAndMeasurementUseActualMemberIndexAndCountOnlyFirstShard() {
    var f = new OrderedFixture();
    var alternate = mock(Concept.class);
    when(alternate.getUrn()).thenReturn("test:Alternate");
    when(alternate.is(SemanticType.PREDICATE)).thenReturn(true);
    when(f.reasoner.resolveConcept("test:Alternate")).thenReturn(alternate);
    when(f.reasoner.satisfiable(alternate)).thenReturn(true);
    when(f.reasoner.lexicalRoot(alternate)).thenReturn(f.family);
    when(f.classification.getParameters()).thenReturn(Parameters.create("result", f.concrete, "alternate", alternate));
    when(f.context.getContextObservation()).thenReturn(f.member);
    f.member.setName("fixed_member_1");
    assertSame(alternate, NativeTestFixtures.classify(f.memberMeaning, f.context, f.classification));
    f.member.setName("fixed_member_2");
    assertSame(f.concrete, NativeTestFixtures.classify(f.memberMeaning, f.context, f.classification));
    assertEquals(2, NativeTestFixtures.count(f.owner, f.context, "classification"));
    var output = mock(Storage.FloatScanner.class);
    var shard = mock(Storage.Shard.class);
    when(output.shard()).thenReturn(shard);
    when(shard.getShardIndex()).thenReturn(0, 1);
    when(output.hasNext()).thenReturn(true, true, false, true, false);
    NativeTestFixtures.measure(output, f.context);
    NativeTestFixtures.measure(output, f.context);
    verify(output, times(3)).add(30f);
    assertEquals(1, NativeTestFixtures.count(f.owner, f.context, "measured"));
  }

  private static ObservationImpl fixtureObservation(long id, SemanticType type) {
    var observation = new ObservationImpl();
    var observable = mock(Observable.class);
    when(observable.is(type)).thenReturn(true);
    when(observable.getSemantics()).thenReturn(mock(Concept.class));
    when(observable.getUrn()).thenReturn("test:" + type);
    observation.setObservable(observable);
    observation.setId(id);
    observation.setUrn("test:native:" + id);
    observation.setGeometry(Geometry.create("T0(1){tstart=0,tend=100,ttype=PHYSICAL}"));
    observation.setEventTimestamps(List.of(0L));
    observation.setResolvedCoverage(1);
    return observation;
  }

  private static StorageScan.Session<Storage.DoubleScanner> cells(double value) {
    StorageScan.Session<Storage.DoubleScanner> session = mock(StorageScan.Session.class);
    var scanner = mock(Storage.DoubleScanner.class);
    when(session.scanners()).thenReturn(List.of(scanner));
    when(scanner.hasNext()).thenReturn(true, true, false);
    when(scanner.get()).thenReturn(value);
    return session;
  }

  @Test void permittedProjectionConsumesEveryRealMeasurementOnceAndInspectorUsesActualView() {
    var f = new Fixture();
    f.grant();
    var measurements = new MemberQualityCollectionImpl();
    for (int index : List.of(0, 2)) {
      var member = fixtureObservation(11 + index, SemanticType.SUBJECT);
      member.setName("fixed_member_" + index);
      var quality = fixtureObservation(21 + index, SemanticType.QUALITY);
      quality.setParentId(member.getId());
      measurements.getEntries().add(new MemberQualityCollectionImpl.EntryImpl(member, quality));
      when(f.context.getObservation(member.getId())).thenReturn(member);
      when(f.context.getObservation(quality.getId())).thenReturn(quality);
    }
    var target = fixtureObservation(35, SemanticType.QUALITY);
    var result = DistributedQualityView.create(target, measurements, f.context);
    assertEquals(13, CoreActorLibrary.Inspector.distributedmember(f.owner, f.context, result, 1).getId());
    assertEquals(23, CoreActorLibrary.Inspector.distributedquality(f.owner, f.context, result, 1).getId());
    var output = mock(Storage.DoubleScanner.class);
    when(output.shard()).thenReturn(mock(Storage.Shard.class));
    when(output.hasNext()).thenReturn(true, true, false);
    var event = Scheduler.Event.initialization();
    var first = cells(41);
    var second = cells(37);
    var low = cells(10);
    var high = cells(30);
    var projected = cells(41);
    try (var scans = mockStatic(StorageReads.class)) {
      scans.when(() -> StorageReads.open(any(), eq(f.context), any(),
          eq(Data.FillCurve.UNSPECIFIED), eq(Storage.DoubleScanner.class)))
          .thenReturn(first, second, low, high, projected);
      NativeTestFixtures.projectmax(measurements, output, event, f.context);
      verify(output, times(2)).add(41);
      verify(first).close();
      verify(second).close();
      for (var entry : measurements.getEntries()) {
        scans.verify(() -> StorageReads.open(entry.getQuality(), f.context, event,
            Data.FillCurve.UNSPECIFIED, Storage.DoubleScanner.class));
      }
      assertEquals(1, NativeTestFixtures.count(f.owner, f.context, "projected"));
      assertEquals(2, NativeTestFixtures.count(f.owner, f.context, "projectedMembers"));
      assertTrue(CoreActorLibrary.Inspector.distributed(f.owner, f.context, result, 2, 30));
      assertFalse(CoreActorLibrary.Inspector.distributed(f.owner, f.context, result, 3, 30));
      assertTrue(CoreActorLibrary.Inspector.projected(f.owner, f.context, target, 41));
      assertFalse(CoreActorLibrary.Inspector.projected(f.owner, f.context, result, 41));
    }
  }

  @Test void orderedDiscoveryNeedsActualEarlierInvocationAndStagedResultBeforeNormalObjectEmission() {
    var f = new OrderedFixture();f.stage();
    assertThrows(IllegalStateException.class, f::discover);
    verifyNoInteractions(f.builder);
    f.invoke();when(f.reasoner.directTraits(f.memberMeaning)).thenReturn(List.of());
    assertThrows(IllegalStateException.class, f::discover);
    verifyNoInteractions(f.builder);
    f.stage();f.discover();
    verify(f.runtime, atLeastOnce()).submit(any(Observation.class), eq(f.context));
    verify(f.builder).object(eq("ordered_member"), eq(f.individual), eq(f.geometry), any());
    assertEquals(1, NativeTestFixtures.count(f.owner, f.context, "classification"));
    assertEquals(1, NativeTestFixtures.count(f.owner, f.context, "ordered"));
    assertEquals(1, NativeTestFixtures.count(f.owner, f.context, "discovery"));
    verify(f.twin, never()).getKnowledgeGraph();
  }

  @Test void orderedDiscoveryRejectsForeignMembersIncompleteDiscoveryAndMissingGeometry() {
    var f = new OrderedFixture();f.invoke();f.stage();
    f.member.setUrn("test:foreign");assertThrows(IllegalStateException.class, f::discover);
    f.member.setUrn("test:member");f.completed.setResolvedCoverage(0.5);
    assertThrows(IllegalStateException.class, f::discover);
    assertThrows(IllegalArgumentException.class, () -> NativeTestFixtures.discoverAfter(f.builder, Geometry.UNIVERSAL, f.target, f.context, f.discovery));
    verifyNoInteractions(f.builder);
  }

  @Test void orderedDiscoveryCannotReportSuccessWhenTheNormalBuilderFails() {
    var f = new OrderedFixture();f.invoke();f.stage();
    when(f.builder.object(anyString(), any(), any(), any())).thenThrow(new IllegalStateException("deliberate builder failure"));
    assertThrows(IllegalStateException.class, f::discover);
    assertEquals(0, NativeTestFixtures.count(f.owner, f.context, "ordered"));
    assertEquals(0, NativeTestFixtures.count(f.owner, f.context, "discovery"));
    assertEquals(1, NativeTestFixtures.count(f.owner, f.context, "classification"));
  }

  static class CatalogFixture extends Fixture {
    final Reasoner reasoner = mock(Reasoner.class);
    final org.integratedmodelling.klab.api.data.KnowledgeGraph graph = mock(org.integratedmodelling.klab.api.data.KnowledgeGraph.class);
    final Map<Long, Cohort> catalogs = new java.util.TreeMap<>();
    final Map<Long, Observation> observations = new java.util.TreeMap<>();
    final org.integratedmodelling.common.knowledge.ConceptImpl nativeConcept = new org.integratedmodelling.common.knowledge.ConceptImpl();
    final NativeCatalogAccess access = (NativeCatalogAccess) runtime;
    CatalogFixture() {
      nativeConcept.setUrn("test:Region");nativeConcept.setNamespace("test");nativeConcept.setName("region");
      nativeConcept.setType(java.util.EnumSet.of(SemanticType.SUBJECT));
      when(context.getService(Reasoner.class)).thenReturn(reasoner);when(twin.getKnowledgeGraph()).thenReturn(graph);
      when(reasoner.resolveConcept("test:Region")).thenReturn(nativeConcept);
      when(reasoner.satisfiable(nativeConcept)).thenReturn(true);when(reasoner.baseSubstantialType(nativeConcept, context)).thenReturn(nativeConcept);
      when(graph.query(any(Class.class), eq(context))).thenAnswer(call ->
          new org.integratedmodelling.common.services.client.runtime.KnowledgeGraphQuery<>(
              org.integratedmodelling.common.services.client.runtime.KnowledgeGraphQuery.AssetType.classify(call.getArgument(0, Class.class))));
      when(graph.query(any(org.integratedmodelling.klab.api.data.KnowledgeGraph.Query.class), eq(Cohort.class), eq(context))).thenAnswer(call -> {
        var query = call.getArgument(0, org.integratedmodelling.common.services.client.runtime.KnowledgeGraphQuery.class);
        return catalogs.values().stream().filter(catalog -> query.getCriteria().stream().allMatch(raw -> {
          var criterion = (org.integratedmodelling.klab.api.data.KnowledgeGraph.Query.Criterion) raw;
          return !criterion.field().equals(org.integratedmodelling.klab.api.digitaltwin.GraphModel.Cohort.OBSERVABLE_FIELD)
              || criterion.argument().equals(catalog.getObservable().getUrn());
        })).toList();
      });
      when(graph.query(any(org.integratedmodelling.klab.api.data.KnowledgeGraph.Query.class), eq(Observation.class), eq(context))).thenAnswer(call -> {
        var query = call.getArgument(0, org.integratedmodelling.common.services.client.runtime.KnowledgeGraphQuery.class);
        if (query.getSource() != null) return List.of();
        if (query.getTarget() != null) return List.copyOf(observations.values());
        return List.copyOf(observations.values());
      });
      when(graph.query(any(org.integratedmodelling.klab.api.data.KnowledgeGraph.Query.class), eq(org.integratedmodelling.klab.api.provenance.Activity.class), eq(context))).thenReturn(List.of());
      when(graph.getAsset(anyLong(), eq(context), eq(Observation.class))).thenAnswer(call -> observations.get(call.getArgument(0)));
      when(access.getCohortFor(any(Semantics.class), eq(context), eq(true))).thenAnswer(call -> {
        var semantics = call.getArgument(0, Concept.class);
        return catalogs.values().stream().filter(catalog -> catalog.getObservable().getSemantics().equals(semantics)).findFirst()
            .orElseGet(() -> addCatalog(semantics));
      });
      grant();
    }
    Cohort addCatalog(Concept meaning) {
      var observable = new org.integratedmodelling.common.knowledge.ObservableImpl();observable.setSemantics(meaning);observable.setUrn(meaning.getUrn());
      var catalog = mock(Cohort.class);long id = 31L + catalogs.size();
      when(catalog.getId()).thenReturn(id);when(catalog.getUrn()).thenReturn("catalog:" + id);
      when(catalog.getObservable()).thenReturn(observable);when(catalog.getGeometry()).thenReturn(Geometry.UNIVERSAL);
      catalogs.put(id, catalog);return catalog;
    }
    boolean prepare() { return CoreActorLibrary.Inspector.preparecatalog(owner, context, nativeConcept); }
  }

  @Test void catalogSetupInvokesOnlyExactPublicNativeMethodAndVerifiesFreshEmptyGraphState() {
    var f = new CatalogFixture();assertTrue(f.prepare());
    verify(f.access).getCohortFor(eq(f.nativeConcept), eq(f.context), eq(true));
    assertEquals(1, f.catalogs.size());
    var first = ObservationInspector.nativeSnapshot(f.context);
    assertTrue(first.observations().isEmpty());assertTrue(first.contextualizations().isEmpty());
    assertTrue(first.cohorts().values().stream().allMatch(c -> c.members().isEmpty() && c.contributors().isEmpty()));
    assertTrue(f.prepare());assertEquals(first, ObservationInspector.nativeSnapshot(f.context));
    assertEquals(0, NativeTestFixtures.count(f.owner, f.context, "classification"));
    assertEquals(0, NativeTestFixtures.count(f.owner, f.context, "discovery"));
    assertEquals(0, NativeTestFixtures.count(f.owner, f.context, "empty"));
  }

  @Test void catalogSetupRejectsTransactionForeignOwnerRevocationAndQualifiedMeaning() {
    var f = new CatalogFixture();when(f.context.getCurrentTransaction()).thenReturn(mock(DigitalTwin.Transaction.class));
    assertThrows(IllegalStateException.class, f::prepare);verifyNoInteractions(f.access);
    when(f.context.getCurrentTransaction()).thenReturn(null);
    var otherAgent = mock(TestCaseBase.class);when(otherAgent.status()).thenReturn("running");
    var otherOwner = new TestCaseBase.TestCaseScope(otherAgent, null, null);otherOwner.registerContext(f.context);
    assertThrows(IllegalArgumentException.class, () -> CoreActorLibrary.Inspector.preparecatalog(otherOwner, f.context, f.nativeConcept));
    f.nativeConcept.setUrn("test:Qualified test:Region");
    assertThrows(IllegalArgumentException.class, f::prepare);
    f.nativeConcept.setUrn("test:Region");NativeTestFixtures.clear(f.owner, f.context);
    assertThrows(IllegalArgumentException.class, f::prepare);
    assertTrue(f.catalogs.isEmpty());
  }

  @Test void catalogSetupRejectsPopulatedCatalogsAndUnpersistedReturnBeans() {
    var f = new CatalogFixture();f.addCatalog(f.nativeConcept);
    var producer = new org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl();
    var observable = new org.integratedmodelling.common.knowledge.ObservableImpl();observable.setSemantics(f.nativeConcept);observable.setUrn(f.nativeConcept.getUrn());
    producer.setId(10);producer.setUrn("producer:10");producer.setObservable(observable);producer.setGeometry(Geometry.UNIVERSAL);
    f.observations.put(10L, producer);
    assertThrows(IllegalStateException.class, f::prepare);
    verify(f.access, never()).getCohortFor(any(), any(), anyBoolean());
    var missing = new CatalogFixture();var bean = missing.addCatalog(missing.nativeConcept);missing.catalogs.clear();
    when(missing.access.getCohortFor(any(), any(), anyBoolean())).thenReturn(bean);
    assertThrows(IllegalStateException.class, missing::prepare);
    assertTrue(missing.catalogs.isEmpty());
  }

  @Test void catalogSetupLeaseBlocksRevocationUntilSetupFinishes() throws Exception {
    var f = new CatalogFixture();
    var entered = new java.util.concurrent.CountDownLatch(1);var release = new java.util.concurrent.CountDownLatch(1);
    when(f.access.getCohortFor(any(), any(), anyBoolean())).thenAnswer(call -> {
      entered.countDown();
      if (!release.await(3, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("Setup lease timed out");
      return f.addCatalog(f.nativeConcept);
    });
    try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
      var setup = java.util.concurrent.CompletableFuture.supplyAsync(f::prepare, pool);
      assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS));
      var revocation = java.util.concurrent.CompletableFuture.supplyAsync(() -> NativeTestFixtures.clear(f.owner, f.context), pool);
      try { assertThrows(java.util.concurrent.TimeoutException.class, () -> revocation.get(100, java.util.concurrent.TimeUnit.MILLISECONDS)); }
      finally { release.countDown(); }
      assertTrue(setup.get(3, java.util.concurrent.TimeUnit.SECONDS));
      assertTrue(revocation.get(3, java.util.concurrent.TimeUnit.SECONDS));
      assertThrows(IllegalArgumentException.class, f::prepare);
    } finally { release.countDown(); }
  }
  @Test void modeledCessationAcceptsOnlyAnExplicitVisibleIdWithALiveTestcasePermit() {
    var f = new Fixture();
    var builder = mock(Data.Builder.class);
    var call = mock(ServiceCall.class);
    var target = mock(Observation.class);
    var graph = mock(org.integratedmodelling.klab.api.data.KnowledgeGraph.class);
    when(f.twin.getKnowledgeGraph()).thenReturn(graph);
    when(call.getParameters()).thenReturn(Parameters.create("target", 41L));
    assertThrows(IllegalArgumentException.class, () -> NativeTestFixtures.ceaseById(builder, f.context, call));
    verifyNoInteractions(builder, graph);
    f.grant();
    assertThrows(IllegalArgumentException.class, () -> NativeTestFixtures.ceaseById(builder, f.context, call));
    verifyNoInteractions(builder, graph);
    when(f.context.getObservation(41L)).thenReturn(target);
    when(graph.getAsset(41L, f.context, Observation.class)).thenReturn(target);
    NativeTestFixtures.ceaseById(builder, f.context, call);
    verify(builder).cease(same(target));
    assertEquals(1, NativeTestFixtures.count(f.owner, f.context, "cessation"));
  }

  @Test void cessationEmitterNeedsLivePermitAndOnlyForwardsItsDeclaredInput() {
    var f=new Fixture();var builder=mock(Data.Builder.class);var target=mock(Observation.class);
    assertThrows(IllegalArgumentException.class,()->NativeTestFixtures.cease(builder,target,f.context));verifyNoInteractions(builder);
    f.grant();NativeTestFixtures.cease(builder,target,f.context);verify(builder).cease(same(target));
    assertEquals(1,NativeTestFixtures.count(f.owner,f.context,"cessation"));verify(f.twin,never()).getKnowledgeGraph();verify(f.context,never()).getObservation(anyLong());verify(f.context,never()).getService(Reasoner.class);
    assertThrows(IllegalArgumentException.class,()->NativeTestFixtures.cease(builder,null,f.context));
    f.owner.done();assertThrows(IllegalArgumentException.class,()->NativeTestFixtures.cease(builder,target,f.context));
  }
}
