package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.integratedmodelling.common.lang.ContextualizableImpl;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.junit.jupiter.api.*;

/** The public submission boundary must preserve selection scope before resolution starts. */
class CollectiveSelectionSubmissionScopeTest {
  @BeforeAll static void configure() { SelectedModelClassifierSubmissionTest.configure(); }

  private ObservationImpl selection(SelectedModelClassifierSubmissionTest.Fixture f, boolean explicitGeometry) {
    f.remember(f.observable(f.semantic.bearer("Concrete")));
    var meaning=f.semantic.bearer("Concrete");meaning.setCollective(true);meaning.resetDefinition();f.semantic.register(meaning);
    var syntax=f.observable(meaning);f.remember(syntax);
    var request=new ObservationImpl();request.setObservable(f.reasoner.declareObservable(syntax));
    if(explicitGeometry)request.setGeometry(f.geometry);
    return request;
  }

  private ServiceContextScope observed(SelectedModelClassifierSubmissionTest.Fixture f, ServiceContextScope base) {
    var observerSyntax=f.semantic.observerVocabulary();f.remember(observerSyntax);
    var observer=new ObservationImpl();observer.setId(73);observer.setUrn("observer:73");
    observer.setObservable(f.reasoner.declareObservable(observerSyntax));
    observer.setGeometry(f.geometry);observer.setPerceivedGeometry(f.geometry);f.durable.put(73L,observer);
    var lookup=mock(KnowledgeGraph.Query.class,RETURNS_SELF);
    when(f.graph.query(eq(Observation.class),any())).thenReturn(lookup);
    when(lookup.run(any())).thenReturn(List.of(observer));
    return base.withObserver(observer);
  }

  private org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j nativeEmptyCatalogue(
      SelectedModelClassifierSubmissionTest.Fixture f,
      org.integratedmodelling.klab.services.runtime.neo4j.NativeFamilyRecovery backend) throws Exception {
    f.remember(f.observable(f.semantic.register(f.semantic.named("Region"))));
    var graph=backend.initializeRoot(f.scope);
    when(f.twin.getKnowledgeGraph()).thenReturn(graph);
    SelectedModelClassifierSubmissionTest.field(f.twin,
        org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl.class,"knowledgeGraph",graph);
    f.cohort.setId(-1);f.region.setId(-1);
    try(var tx=graph.createTransaction(f.scope)) {
      tx.store(f.cohort);tx.store(f.region);
      tx.link(org.integratedmodelling.klab.api.data.RuntimeAsset.CONTEXT_ASSET,f.cohort,GraphModel.Relationship.HAS_CHILD);
      // The context has no authored discovery provenance and is independent of this catalogue.
    }
    return graph;
  }

  @Test void explicitSelectionGeometryRetainsOriginalNativeFocus() throws Exception {
    try(var f=new SelectedModelClassifierSubmissionTest.Fixture()) {
      var request=selection(f,true);
      assertSame(f.scope,RuntimeService.submissionScope(request,f.scope));
      assertSame(f.region,f.scope.getContextObservation());assertSame(f.geometry,request.getGeometry());
    }
  }

  @Test void inheritedFocusGeometryIsProbedWithoutMutatingTheCaller() throws Exception {
    try(var f=new SelectedModelClassifierSubmissionTest.Fixture()) {
      var request=selection(f,false);
      assertSame(f.geometry,ContextScope.getResolutionGeometry(f.scope));
      assertSame(f.scope,RuntimeService.submissionScope(request,f.scope));
      assertNull(request.getGeometry(),"The eligibility probe is detached from the caller");
      assertSame(f.region,f.scope.getContextObservation());
    }
  }

  @Test void unfocusedObserverGeometryAndSelectionRemainAvailableToNormalSubmission() throws Exception {
    try(var f=new SelectedModelClassifierSubmissionTest.Fixture()) {
      var scope=observed(f,f.scope.within(null));
      var request=selection(f,false);
      assertSame(f.geometry,ContextScope.getResolutionGeometry(scope));
      assertSame(scope,RuntimeService.submissionScope(request,scope));
      assertNull(request.getGeometry());assertEquals(73,scope.getObserver().getId());
    }
  }

  @Test void ordinaryUnqualifiedCollectiveStillResetsIndependentRootFocus() throws Exception {
    try(var f=new SelectedModelClassifierSubmissionTest.Fixture()) {
      var meaning=f.semantic.named("Region");meaning.setCollective(true);f.semantic.register(meaning);
      var syntax=f.observable(meaning);f.remember(syntax);
      var request=new ObservationImpl();request.setObservable(f.reasoner.declareObservable(syntax));
      var scope=RuntimeService.submissionScope(request,f.scope);
      assertNotSame(f.scope,scope);assertNull(scope.getContextObservation());
      assertSame(f.region,f.scope.getContextObservation());assertNull(request.getGeometry());
      request.setId(Observation.QUERY_ID);
      assertSame(f.scope,RuntimeService.submissionScope(request,f.scope),
          "A read-only native query must retain focus rather than enter another root scope");
    }
  }

  @Test void publicSubmitReturnsVirtualReceiptBoundToItsActualFocusedContext() throws Exception {
    try(var f=new SelectedModelClassifierSubmissionTest.Fixture();var permit=f.useGatedEmptyProducer()) {
      var request=selection(f,true);
      var result=f.runtime.submit(request,f.scope).get(45,TimeUnit.SECONDS);
      assertFalse(result.isEmpty(),result.getNotifications()+" "+f.failures());
      assertEquals(Observation.QUERY_ID,result.getId());assertTrue(result.getObservable().getSemantics().isCollective());
      var encoded=result.getMetadata().get(CollectiveSelectionView.DATA_KEY);
      assertInstanceOf(String.class,encoded);
      var proof=Utils.Json.parseObject(encoded.toString(),CollectiveSelectionView.class);
      assertNotNull(proof.context(),"The public boundary must not erase the native focus");
      assertEquals(CollectiveSelectionBinding.context(f.scope),proof.context());
      assertTrue(proof.selectedIds().contains(f.region.getId()));assertTrue(f.rootCommits.get()>0);
    }
  }

  private void installNativeClassifier(SelectedModelClassifierSubmissionTest.Fixture f) throws Exception {
    // Classification evidence requires an audited implementation. Use the same permitted
    // core fixture as a native test case, including its actual member invocation counter.
    var model = (org.integratedmodelling.klab.api.lang.kim.KimModel) f.sources.values().stream()
        .filter(ns -> "classifier".equals(ns.getSourceCode())).findFirst().orElseThrow()
        .getStatements().getFirst();
    var call = new ContextualizableImpl();
    call.setServiceCall(new ServiceCallImpl("klab.tests.fixtures.classify", "result", "audit:Concrete"));
    model.getContextualization().clear();
    model.getContextualization().add(call);
    var registry = f.runtime.getComponentRegistry();
    var descriptor = new org.integratedmodelling.klab.api.services.runtime.extension.Extensions.FunctionDescriptor();
    descriptor.staticMethod = true;
    descriptor.serviceInfo = new org.integratedmodelling.common.lang.ServiceInfoImpl();
    var implementation = new org.integratedmodelling.klab.components.ComponentRegistry.ServiceImplementation();
    implementation.method = org.integratedmodelling.klab.runtime.libraries.NativeTestFixtures.class
        .getMethod("classify", Observable.class, ContextScope.class, org.integratedmodelling.klab.api.lang.ServiceCall.class);
    when(registry.implementation(descriptor)).thenReturn(implementation);
    when(registry.getFunctionDescriptor(argThat(c -> c != null && "klab.tests.fixtures.classify".equals(c.getUrn())),
        any(org.integratedmodelling.klab.api.scope.Scope.class))).thenReturn(List.of(descriptor));
  }

  @Test void geometryOnlyQualitySubmissionUsesTheQualifiedRegionAsNativeParent() throws Exception {
    try (var f = new SelectedModelClassifierSubmissionTest.Fixture();
         var permit = f.useGatedEmptyProducer();
         var backend = new org.integratedmodelling.klab.services.runtime.neo4j.NativeFamilyRecovery()) {
      // Re-reading the selection in the native measurement cycle needs durable provenance.
      installNativeClassifier(f);
      f.remember(f.observable(f.semantic.register(f.semantic.named("Concrete"))));
      f.region.setObservable(f.reasoner.declareObservable(f.observable(f.semantic.named("Region"))));
      f.region.setEventTimestamps(List.of(1000L));
      f.region.setResolvedCoverage(1);
      var graph = nativeEmptyCatalogue(f, backend);
      try (var tx = graph.createTransaction(f.scope)) {
        tx.link(f.cohort, f.region, GraphModel.Relationship.HAS_MEMBER);
      }
      when(f.scope.getUser().getId()).thenReturn("fixture-principal");
      when(f.scope.getUser().getData()).thenReturn(org.integratedmodelling.klab.api.collections.Parameters.create());
      SelectedModelClassifierSubmissionTest.field(f.resolver,
          org.integratedmodelling.klab.services.resolver.ResolverService.class,
          "candidateCatalogs", new org.integratedmodelling.common.knowledge.ModelCandidateSources.SharedCatalogs());
      when(f.twin.valueResults()).thenCallRealMethod();
      when(f.twin.currentValue(any(), any(), any())).thenCallRealMethod();
      var selected = selection(f, true);
      var syntax = f.semantic.request("Input",
          f.observables.get(selected.getObservable().getUrn()).getSemantics());
      f.remember(syntax);
      var nativeInput = f.observable(f.semantic.register(f.semantic.named("Input")));
      f.remember(nativeInput);
      f.model("native_input", nativeInput, List.of(), f.expression("3"));
      var request = new ObservationImpl();
      request.setObservable(f.reasoner.declareObservable(syntax));
      request.setGeometry(f.geometry);
      var scope = f.scope.within(null);
      // The shared fixture ordinarily stubs the service with only its rank-zero matcher.
      // Exercise the real Reasoner decomposition as well as native discovery here.
      var matcher = new org.integratedmodelling.klab.services.reasoner.ObservationReasoner(
          f.reasoner, f.reasoner::declareObservable);
      var document = SelectedModelClassifierSubmissionTest.strategies();
      document.getStatements().stream()
          .filter(strategy -> strategy.getRank() == 0).forEach(matcher::registerStrategy);
      matcher.initializeStrategies();
      SelectedModelClassifierSubmissionTest.field(f.reasoner,
          org.integratedmodelling.klab.services.reasoner.ReasonerService.class,
          "observationReasoner", matcher);
      doCallRealMethod().when(f.reasoner).computeObservationStrategies(any(), any());
      var result = f.runtime.submit(request, scope).get(60, TimeUnit.SECONDS);
      assertFalse(result.isEmpty(), () -> result.getNotifications() + " " + f.failures() + " models=" + f.modelQueries);
      var view = DistributedQualityView.from(result);
      assertEquals(1, org.integratedmodelling.klab.runtime.libraries.CoreActorLibrary.Inspector
          .fixturecount(f.gatedOwner, scope, "classification"));
      assertEquals(1, java.util.Collections.frequency(f.modelQueries, syntax.getUrn()),
          "A missing direct provider must be queried once before fallback");
      assertEquals(1, view.size());
      var entry = view.page(scope, 0, 1).getFirst();
      assertEquals(f.region.getId(), entry.getMember().getId());
      assertEquals(f.region.getId(), entry.getQuality().getParentId());
      assertEquals(nativeInput.getUrn(), entry.getQuality().getObservable().getUrn());
    }
  }

  @Test void publicConsumerExecutesItsSelectedAliasAcrossResolutionAndInitializationTransactions() throws Exception {
    try(var f=new SelectedModelClassifierSubmissionTest.Fixture();var permit=f.useGatedEmptyProducer();
        var backend=new org.integratedmodelling.klab.services.runtime.neo4j.NativeFamilyRecovery()) {
      nativeEmptyCatalogue(f,backend);
      var requested=selection(f,true);
      var selected=f.observables.get(requested.getObservable().getUrn());
      var parsed=(org.integratedmodelling.klab.api.lang.kim.impl.KimObservableImpl)selected;
      parsed.setFormalName("selected");parsed.setUrn(parsed.getUrn()+" named selected");
      f.remember(parsed);
      var parent=(org.integratedmodelling.klab.api.lang.kim.KimModel)f.sources.values().stream()
          .filter(namespace->namespace.getSourceCode().equals("parent"))
          .findFirst().orElseThrow().getStatements().getFirst();
      parent.getDependencies().clear();parent.getDependencies().add(selected);
      parent.getContextualization().clear();parent.getContextualization().add(f.expression("selected.childrenCount + 7"));
      var path=java.nio.file.Files.createTempDirectory("klab-selected-consumer-");
      var storage=SelectedModelClassifierSubmissionTest.diskStorage(f.scope,path,"live");
      when(f.twin.getStorageManager()).thenReturn(storage);
      try {
        var result=f.submit().get(45,TimeUnit.SECONDS);
        assertFalse(result.isEmpty(),result.getNotifications()+" "+f.failures());
        assertTrue(result.getId()>0);
        var input=org.integratedmodelling.klab.runtime.libraries.ObservationInspector.selectionInput(f.scope,result,"selected");
        assertNotNull(input);
        try(var read=org.integratedmodelling.klab.runtime.storage.StorageReads.open(result,f.scope,null,
            org.integratedmodelling.klab.api.data.Data.FillCurve.D1_LINEAR,
            org.integratedmodelling.klab.api.data.Storage.DoubleScanner.class)) {
          assertEquals(input.getChildrenCount()+7,read.scanners().getFirst().get(),1e-9);
        }
      } finally {storage.close();}
    }
  }

  @Test void publicSelectionCompletesPartialNativeDiscoveryWithoutConsumingItsQueryAsAProducerInput() throws Exception {
    try(var f=new SelectedModelClassifierSubmissionTest.Fixture();var permit=f.useGatedEmptyProducer();
        var backend=new org.integratedmodelling.klab.services.runtime.neo4j.NativeFamilyRecovery()) {
      // Two submissions need actual persisted activities, links and member snapshots. The
      // single-attempt fixture deliberately does not retain historical provenance.
      var graph=nativeEmptyCatalogue(f,backend);
      try(var tx=graph.createTransaction(f.scope)) {
        assertEquals(f.cohort.getObservable().getUrn(),
            tx.captureClassificationMembers(f.cohort.getId()).cohortObservable());
      }
      var first=selection(f,true);
      first.setGeometry(Geometry.create("T1(1){ttype=PHYSICAL,tstart=1000,tend=5000,tscope=4.0,tunit=SECOND}"));
      var partial=f.runtime.submit(first,f.scope).get(45,TimeUnit.SECONDS);
      assertFalse(partial.isEmpty(),partial.getNotifications()+" "+f.failures());
      var before=Utils.Json.parseObject(partial.getMetadata().get(CollectiveSelectionView.DATA_KEY).toString(),CollectiveSelectionView.class).sourceIds();
      var full=f.runtime.submit(selection(f,true),f.scope).get(45,TimeUnit.SECONDS);
      assertFalse(full.isEmpty(),full.getNotifications()+" "+f.failures());
      assertEquals(Observation.QUERY_ID,full.getId());
      assertEquals(1,full.getResolvedCoverage(),1e-9);
      assertFalse(before.isEmpty());
      for(var id:before)assertNotNull(graph.getAsset(id,f.scope,Observation.class),
          "Completion must preserve earlier discovery identities");
    }
  }

  @Test void invalidSelectionFocusCannotBecomeAnUnrestrictedRootEvenWithExplicitSupport() throws Exception {
    for(int invalid=0;invalid<4;invalid++)try(var f=new SelectedModelClassifierSubmissionTest.Fixture()) {
      var focus=(ObservationImpl)Observation.forTransport(f.region);
      if(invalid==0)focus.setId(Observation.QUERY_ID);
      if(invalid==1)focus.setId(Observation.UNASSIGNED_ID);
      if(invalid==2)focus.setGeometry(null);
      Observation targetFocus=invalid==3?Observation.empty():focus;
      var scope=f.scope.within(targetFocus);var request=selection(f,true);
      assertInstanceOf(IllegalArgumentException.class, assertThrows(java.util.concurrent.ExecutionException.class,
          ()->f.runtime.submit(request,scope).get(30,TimeUnit.SECONDS)).getCause());
      assertTrue(f.modelQueries.isEmpty());assertEquals(0,f.rootCommits.get());
      assertEquals(0,f.classifier.discoveries.get());assertSame(f.geometry,request.getGeometry());
    }
  }

  @Test void invalidFocusCannotBeErasedWhenObserverSuppliesTheRequestGeometry() throws Exception {
    try(var f=new SelectedModelClassifierSubmissionTest.Fixture()) {
      var focus=(ObservationImpl)Observation.forTransport(f.region);focus.setGeometry(null);
      var scope=observed(f,f.scope.within(focus));var request=selection(f,false);
      assertSame(f.geometry,ContextScope.getResolutionGeometry(scope));
      assertInstanceOf(IllegalArgumentException.class, assertThrows(java.util.concurrent.ExecutionException.class,
          ()->f.runtime.submit(request,scope).get(30,TimeUnit.SECONDS)).getCause());
      assertNull(request.getGeometry());assertTrue(f.modelQueries.isEmpty());assertEquals(0,f.rootCommits.get());
    }
  }

  @Test void missingFocusAndRequestSupportFailsBeforeAnyProviderCanExpandCoverage() throws Exception {
    try(var f=new SelectedModelClassifierSubmissionTest.Fixture()) {
      var focus=(ObservationImpl)Observation.forTransport(f.region);focus.setGeometry(null);
      var scope=f.scope.within(focus);var request=selection(f,false);
      assertNull(ContextScope.getResolutionGeometry(scope));
      assertInstanceOf(IllegalArgumentException.class, assertThrows(java.util.concurrent.ExecutionException.class,
          ()->f.runtime.submit(request,scope).get(30,TimeUnit.SECONDS)).getCause());
      assertNull(request.getGeometry());assertTrue(f.modelQueries.isEmpty());assertEquals(0,f.rootCommits.get());
      assertEquals(0,f.classifier.discoveries.get());
    }
  }

  @Test void publicFullObservableTierZeroProducerRetainsPriorityAndRealOwnership() throws Exception {
    try(var f=new SelectedModelClassifierSubmissionTest.Fixture()) {
      var request=selection(f,true);
      var syntax=f.observables.get(request.getObservable().getUrn());
      assertNotNull(syntax);
      var discovery=new ContextualizableImpl();discovery.setServiceCall(new ServiceCallImpl("fixture.discover"));
      f.model("fullyQualified",syntax,List.of(),discovery);
      var result=f.runtime.submit(request,f.scope).get(45,TimeUnit.SECONDS);
      assertFalse(result.isEmpty(),result.getNotifications()+" "+f.failures());
      assertTrue(result.getId()>0,"The exact full-observable producer remains a committed observation");
      assertEquals(request.getObservable().getSemantics(),result.getObservable().getSemantics());
      assertNull(result.getMetadata().get(CollectiveSelectionView.DATA_KEY));
      assertEquals(1,f.classifier.discoveries.get());assertEquals(0,f.classifier.calls.get());
      assertEquals(f.region.getId(),result.getParentId());
      verify(f.nativeTx,atLeastOnce()).link(any(Observation.class),eq(f.cohort),eq(GraphModel.Relationship.CONTRIBUTED_TO),any(Object[].class));
    }
  }
}
