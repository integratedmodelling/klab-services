package org.integratedmodelling.common.services.client;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.common.services.ReasonerCapabilitiesImpl;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.scope.*;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.reasoner.objects.*;
import org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding;
import org.junit.jupiter.api.Test;

class SemanticCycleFacadeTest {
  @Test void objectQualificationUsesOneScopedCallAndReturnsTypedPredicates() {
    var context = scope();
    var base = new ObservableImpl();
    base.setUrn("test:Tree");
    base.setSemantics(concept(base.getUrn()));
    var actor = mock(Reasoner.class);
    var predicates = List.of("test:Mature", "test:Host");
    when(actor.qualifyObject(any(), eq(predicates), isNull())).thenReturn(
        new Reasoner.QualifiedObject(base, predicates.stream().map(SemanticCycleFacadeTest::concept).toList()));
    var count = new AtomicInteger();
    var facade = SemanticCycleFacade.create(mock(Reasoner.class), request("one"), context, (q, s) -> {
      count.incrementAndGet();
      assertSame(context, SemanticCycleFacade.transportScope(q, s));
      return invoke(q, actor);
    });
    var qualified = facade.qualifyObject(base, predicates, context);
    assertEquals(1, count.get());
    assertEquals(base.getUrn(), qualified.observable().getUrn());
    assertEquals(predicates, qualified.added().stream().map(Concept::getUrn).toList());
  }

  @Test void pureCallsTransportIdentityAndLeaseWithoutNativePerspective() {
    var scope=scope();var focus=mock(org.integratedmodelling.klab.api.knowledge.observation.Observation.class);
    when(focus.getId()).thenReturn(42L);when(scope.getContextObservation()).thenReturn(focus);
    when(scope.getSourceObservation()).thenReturn(focus);when(scope.getTargetObservation()).thenReturn(focus);
    when(scope.getObserverId()).thenReturn(7L);when(scope.getTransactionId()).thenReturn("transaction");
    var binding=new org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding(
        1,"cycle","context","runtime",true,request("cycle").binding());
    when(scope.getResolutionCycleBinding()).thenReturn(binding);
    var call=new SemanticCycleInvocation(request("cycle"),"resolveConcept",List.of(String.class.getName()),List.of("\"test:Tree\""));
    var lean=(ContextScope)SemanticCycleFacade.transportScope(call,scope);
    assertEquals("context",ContextScope.getScopeId(lean));assertEquals("runtime",lean.getHostServiceId());
    assertSame(binding,lean.getResolutionCycleBinding());
    assertNull(lean.getSourceObservation());assertNull(lean.getTargetObservation());assertNull(lean.getTransactionId());
    assertEquals("context.42#7",ContextScope.getScopeId(scope));
    var scoped=new SemanticCycleInvocation(request("cycle"),"buildConcept",
        List.of(ObservableBuildStrategy.class.getName(),Scope.class.getName()),List.of("null","null"));
    assertSame(scope,SemanticCycleFacade.transportScope(scoped,scope));
    var capabilities=new SemanticCycleInvocation(request("cycle"),"capabilities",List.of(Scope.class.getName()),List.of("null"));
    assertNull(((ContextScope)SemanticCycleFacade.transportScope(capabilities,scope)).getObserverId());
    var validation=new SemanticCycleInvocation(request("cycle"),"validateDocument",
        List.of(SemanticValidationRequest.class.getName(),Scope.class.getName()),List.of("null","null"));
    assertSame(scope,SemanticCycleFacade.transportScope(validation,scope));
  }

  @Test void concurrentCodecReadersKeepResultsDetached() throws Exception {
    var type=Reasoner.class.getMethod("resolving",Semantics.class).getGenericReturnType();
    var json=SemanticCycleCodec.encode(List.of(concept("test:Tree")),type);
    try(var pool=java.util.concurrent.Executors.newFixedThreadPool(4)) {
      var work=new ArrayList<java.util.concurrent.Future<Concept>>();
      for(int i=0;i<32;i++)work.add(pool.submit(()->{
        var values=(List<Concept>)SemanticCycleCodec.decode(json,type);
        assertEquals("test:Tree",values.getFirst().getUrn());return values.getFirst();
      }));
      var values=new java.util.IdentityHashMap<Concept,Boolean>();
      for(var task:work)values.put(task.get(5,java.util.concurrent.TimeUnit.SECONDS),true);
      assertEquals(32,values.size());
    }
  }
  static Concept concept(String urn) {
    var c=new ConceptImpl();c.setUrn(urn);c.setType(EnumSet.of(SemanticType.SUBJECT));return c;
  }
  static SemanticCycleRequest request(String id) {
    return new SemanticCycleRequest("runtime","context",id,new SemanticCycleBinding(
        SemanticCycleBinding.VERSION,"reasoner","session",3,"fingerprint",id));
  }
  static ContextScope scope() {
    var scope=mock(ContextScope.class);when(scope.getId()).thenReturn("context");
    when(scope.getHostServiceId()).thenReturn("runtime");return scope;
  }
  static SemanticCycleResult invoke(SemanticCycleInvocation invocation,Reasoner actor) {
    try {
      var method=SemanticCycleCodec.method(invocation.method(),invocation.parameterTypes());
      var types=method.getGenericParameterTypes();var arguments=new Object[types.length];
      for(int i=0;i<types.length;i++)arguments[i]=Scope.class.isAssignableFrom(method.getParameterTypes()[i])
          ?null:SemanticCycleCodec.decode(invocation.arguments().get(i),types[i]);
      var result=method.invoke(actor,arguments);
      var outputs=SemanticCycleCodec.outputArguments(method, arguments);
      return new SemanticCycleResult(SemanticCycleCodec.encode(result,method.getGenericReturnType()),outputs);
    }catch(ReflectiveOperationException failure){throw new AssertionError(failure);}
  }
  @Test void onlyTheMatchBindingMapTravelsBackToTheCaller() throws Exception {
    var method = Reasoner.class.getMethod("match", Semantics.class, Semantics.class, Map.class);
    var key = concept("test:Abstract");
    var value = concept("test:Concrete");
    var inputs = new Object[] {value, key, Map.of(key, value)};
    var encoded = SemanticCycleCodec.outputArguments(method, inputs);
    assertEquals(List.of("null", "null"), encoded.subList(0, 2));
    var bindings = (Map<?, ?>) SemanticCycleCodec.decode(encoded.get(2), method.getGenericParameterTypes()[2]);
    assertEquals(key.getUrn(), ((Concept) bindings.keySet().iterator().next()).getUrn());
    assertEquals(value.getUrn(), ((Concept) bindings.values().iterator().next()).getUrn());
    var pure = Reasoner.class.getMethod("is", Semantics.class, Semantics.class);
    assertEquals(List.of("null", "null"),
        SemanticCycleCodec.outputArguments(pure, new Object[] {value, key}));
  }

  @Test void oneRetainedCallPerMemberPreservesFamilyCompletenessAndSelection() {
    var actor = mock(Reasoner.class);
    var member = new ObservableImpl();
    member.setUrn("test:Region");
    member.setSemantics(concept("test:Region"));
    var family = concept("test:Realm");
    var wanted = concept("test:Land");
    var value = new ConceptImpl();
    value.setUrn("test:Freshwater");
    value.setType(EnumSet.of(SemanticType.ATTRIBUTE, SemanticType.PREDICATE));
    when(actor.classificationMatch(any(), anyList(), anyList())).thenCallRealMethod();
    when(actor.classifiedPredicates(any(), any())).thenCallRealMethod();
    when(actor.satisfiableSpecialization(any(), any())).thenCallRealMethod();
    when(actor.directTraits(any())).thenReturn(List.of(value));
    when(actor.satisfiable(value)).thenReturn(true);
    when(actor.is(eq(value), any())).thenAnswer(call ->
        ((Semantics)call.getArgument(1)).getUrn().equals(family.getUrn()));
    var count = new AtomicInteger();
    var facade = SemanticCycleFacade.create(mock(Reasoner.class), request("one"), scope(), (q, s) -> {
      count.incrementAndGet();
      var response = invoke(q, actor);
      assertEquals(Collections.nCopies(q.arguments().size(), "null"), response.arguments());
      return response;
    });
    for (int i = 0; i < 13; i++) {
      assertEquals(MemberClassification.EXCLUDED,
          facade.classificationMatch(member, List.of(family), List.of(wanted)));
    }
    assertEquals(13, count.get());
    verify(actor, times(13)).satisfiable(value);
    assertEquals(MemberClassification.INCLUDED,
        facade.classificationMatch(member, List.of(family), List.of(family)));
    assertEquals(List.of(value.getUrn()), facade.classifiedPredicates(member, family).stream()
        .map(Concept::getUrn).toList());
    when(actor.directTraits(any())).thenReturn(List.of());
    assertEquals(MemberClassification.INCOMPLETE,
        facade.classificationMatch(member, List.of(family), List.of(wanted)));
    when(actor.directRoles(any())).thenReturn(List.of(value));
    when(actor.satisfiable(value)).thenReturn(false);
    assertFalse(facade.satisfiableSpecialization(value, family));
    assertThrows(IllegalStateException.class, () ->
        MemberClassification.evaluate(actor, member, List.of(family), List.of(wanted)));
    assertThrows(IllegalArgumentException.class, () ->
        MemberClassification.existing(actor, member, family));
  }

  @Test void concreteConceptAndObservableSurviveGenericSemanticsRoundTrip() throws Exception {
    var method=Reasoner.class.getMethod("concretize",Semantics.class,Map.class);
    var observable=new ObservableImpl();observable.setUrn("test:Tree");observable.setSemantics(concept("test:Tree"));
    for(var meaning:List.of(concept("test:Tree"),observable)) {
      var result=SemanticCycleCodec.decode(SemanticCycleCodec.encode(meaning,method.getGenericReturnType()),method.getGenericReturnType());
      assertEquals(meaning.getUrn(),((Semantics)result).getUrn());
      assertEquals(meaning instanceof Observable,result instanceof Observable);
    }
    var mapping=Map.of(concept("test:Abstract"),concept("test:Concrete"));
    var decoded=(Map<?,?>)SemanticCycleCodec.decode(SemanticCycleCodec.encode(mapping,method.getGenericParameterTypes()[1]),method.getGenericParameterTypes()[1]);
    assertEquals("test:Abstract",((Concept)decoded.keySet().iterator().next()).getUrn());
    assertEquals("test:Concrete",((Concept)decoded.values().iterator().next()).getUrn());
  }
  @Test void authorityMatchesRoundTripWithOnlyTheCallingUsersPermissions() {
    var match = SemanticCycleCodec.method("matchAuthorityIdentities", List.of(AuthorityMatchRequest.class.getName(), Scope.class.getName()));
    assertFalse(SemanticCycleCodec.usesPerspective(match));
    var batch = new AuthorityMatchRequest("TAXA", "klab.authority.taxa", null,
        List.of(new AuthorityMatchRequest.Input(null, Map.of("scientificName", "Corvus corax"))));
    assertEquals(batch, SemanticCycleCodec.decode(SemanticCycleCodec.encode(batch, AuthorityMatchRequest.class), AuthorityMatchRequest.class));
    var matchResult = new AuthorityMatchRequest.Result("TAXA", "release",
        List.of(new AuthorityMatchRequest.Match("XYZ", "Corvus corax", "https://example.org/taxon/XYZ")));
    assertEquals(matchResult, SemanticCycleCodec.decode(SemanticCycleCodec.encode(matchResult, match.getGenericReturnType()),
        match.getGenericReturnType()));
  }

  @Test void observableBatchKeepsRowOrderAndDetachesRepeatedWireResults() {
    var cycle = request("restore");
    var context = scope();
    var binding = new ResolutionCycleBinding(1, "restore", "context", "runtime", false, cycle.binding());
    when(context.getResolutionCycleBinding()).thenReturn(binding);
    when(context.getObserverId()).thenReturn(7L);
    var actor = mock(Reasoner.class);
    when(actor.resolveObservables(anyList())).thenCallRealMethod();
    var first = observable("test:Region");
    var second = observable("test:Catchment");
    var nothing = observable("owl:Nothing");
    ((ConceptImpl) nothing.getSemantics()).setType(EnumSet.of(SemanticType.NOTHING));
    when(actor.resolveObservable(first.getUrn())).thenReturn(first);
    when(actor.resolveObservable(second.getUrn())).thenReturn(null, nothing, second);
    var calls = new AtomicInteger();
    var pinned = SemanticCycleFacade.create(mock(Reasoner.class), cycle, context, (q, s) -> {
      calls.incrementAndGet();
      assertEquals("resolveObservables", q.method());
      assertEquals(cycle, q.cycle());
      var authorized = (ContextScope) SemanticCycleFacade.transportScope(q, s);
      assertSame(binding, authorized.getResolutionCycleBinding());
      assertNull(authorized.getObserverId());
      var response = invoke(q, actor);
      assertEquals(List.of("null"), response.arguments());
      return response;
    });

    var rows = pinned.resolveObservables(List.of(
        first.getUrn(), second.getUrn(), second.getUrn(), first.getUrn(), second.getUrn()));
    assertEquals(1, calls.get());
    assertEquals(5, rows.size());
    assertEquals(first.getUrn(), rows.get(0).getUrn());
    assertNull(rows.get(1));
    assertTrue(rows.get(2).is(SemanticType.NOTHING));
    assertEquals(first.getUrn(), rows.get(3).getUrn());
    assertEquals(second.getUrn(), rows.get(4).getUrn());
    verify(actor, times(2)).resolveObservable(first.getUrn());
    verify(actor, times(3)).resolveObservable(second.getUrn());
    assertNotSame(rows.get(0), rows.get(3));
    rows.get(0).getSemantics().getMetadata().put("row", "changed");
    assertFalse(rows.get(3).getSemantics().getMetadata().containsKey("row"));
    assertFalse(first.getSemantics().getMetadata().containsKey("row"));
  }

  private static ObservableImpl observable(String urn) {
    var result = new ObservableImpl();
    result.setUrn(urn);
    result.setSemantics(concept(urn));
    return result;
  }

  @Test void generationCheckUsesOneLiveRequestAndNegotiatesTheSmallerResponse() {
    var cycle = request("one");
    var context = scope();
    var binding = new ResolutionCycleBinding(1, "one", "context", "runtime", true, cycle.binding());
    when(context.getResolutionCycleBinding()).thenReturn(binding);
    when(context.getObserverId()).thenReturn(7L);
    var base = mock(Reasoner.class);
    var status = mock(KlabService.ServiceStatus.class);
    when(base.status()).thenReturn(status);
    when(status.getMetadata()).thenReturn(Metadata.create());
    var caps = new ReasonerCapabilitiesImpl();
    caps.setServiceId("reasoner");
    caps.setKnowledgeRevision(3);
    caps.setSemanticContentFingerprint("fingerprint");
    caps.setSemanticSessionId("session");
    caps.setMatchingResolutionHeadsSupported(true);
    caps.setWorldviewId("worldview-for-discovery");
    var actor = mock(Reasoner.class);
    when(actor.capabilities(isNull())).thenReturn(caps);
    when(actor.semanticGeneration(isNull())).thenCallRealMethod();
    var operations = new ArrayList<String>();
    var bytes = new ArrayList<Integer>();
    var pinned = SemanticCycleFacade.create(base, cycle, context, (q, s) -> {
      operations.add(q.method());
      assertEquals(cycle, q.cycle());
      var authorized = (ContextScope) SemanticCycleFacade.transportScope(q, s);
      assertSame(binding, authorized.getResolutionCycleBinding());
      assertNull(authorized.getObserverId());
      var result = invoke(q, actor);
      assertEquals(List.of("null"), result.arguments());
      bytes.add(result.result().getBytes(StandardCharsets.UTF_8).length);
      return result;
    });

    var expected = new Reasoner.SemanticGeneration("reasoner", 3, "fingerprint", "session", true);
    assertEquals(expected, Reasoner.SemanticGeneration.read(pinned, context));
    when(status.getMetadata()).thenReturn(Metadata.create(Reasoner.SEMANTIC_GENERATION_METADATA, true));
    assertEquals(expected, Reasoner.SemanticGeneration.read(pinned, context));
    assertTrue(bytes.get(1) < bytes.get(0), bytes.toString());
    caps.setSemanticContentFingerprint(null);
    assertNull(Reasoner.SemanticGeneration.read(pinned, context).semanticContentFingerprint());
    assertEquals(List.of("capabilities", "semanticGeneration", "semanticGeneration"), operations);
    verify(base, never()).capabilities(any());
    verify(base, never()).semanticGeneration(any());
  }

  @Test void unboundGenerationChecksStillRefreshTheOrdinaryClient() {
    var context = scope();
    var reasoner = mock(Reasoner.class);
    var capabilities = new ReasonerCapabilitiesImpl();
    capabilities.setKnowledgeRevision(17);
    when(reasoner.capabilities(context)).thenReturn(capabilities);
    assertEquals(17, Reasoner.SemanticGeneration.read(reasoner, context).knowledgeRevision());
    capabilities.setKnowledgeRevision(18);
    assertEquals(18, Reasoner.SemanticGeneration.read(reasoner, context).knowledgeRevision());
    verify(reasoner, times(2)).capabilities(context);
    verify(reasoner, never()).semanticGeneration(any());
  }

  @Test void capabilitiesRetainPortableRevisionSessionAndIdentity() {
    assertEquals(Reasoner.Capabilities.class,SemanticCycleCodec.method("capabilities",List.of(Scope.class.getName())).getReturnType());
    var caps=new org.integratedmodelling.common.services.ReasonerCapabilitiesImpl();
    caps.setKnowledgeRevision(17);caps.setServiceId("reasoner");caps.setSemanticSessionId("session");
    var json=SemanticCycleCodec.encode(caps,Reasoner.Capabilities.class);
    var result=(Reasoner.Capabilities)SemanticCycleCodec.decode(json,Reasoner.Capabilities.class);
    assertEquals(17,result.getKnowledgeRevision(),json);assertEquals("session",result.getSemanticSessionId());
    assertEquals("reasoner",result.getServiceId());
  }
  @Test void outputMatchesAndOverloadedGenericConcretizeAreNotLost() {
    var actor=mock(Reasoner.class);var context=scope();
    when(actor.match(any(),any(),any())).thenAnswer(i->{((Map<Concept,Concept>)i.getArgument(2)).put(concept("test:A"),concept("test:B"));return true;});
    when(actor.concretize(any(Semantics.class),anyMap())).thenAnswer(i->i.getArgument(0));
    when(actor.concretize(any(Semantics.class),anyList())).thenAnswer(i->i.getArgument(0));
    var facade=SemanticCycleFacade.create(mock(Reasoner.class),request("one"),context,(q,s)->invoke(q,actor));
    var output=new LinkedHashMap<Concept,Concept>();
    assertTrue(facade.match(concept("test:A"),concept("test:B"),output));
    assertEquals("test:B",output.values().iterator().next().getUrn());
    assertEquals("test:A",facade.concretize(concept("test:A"),output).getUrn());
    var observable=new ObservableImpl();observable.setUrn("test:Tree");observable.setSemantics(concept("test:Tree"));
    assertInstanceOf(Observable.class,facade.concretize(observable,new ArrayList<>(output.values())));
  }
  @Test void noScopeCallsUseTheirFixedBindingWithoutSharedClientCaches() {
    var base=mock(Reasoner.class);var seen=new ArrayList<SemanticCycleBinding>();var calls=new AtomicInteger();
    java.util.function.BiFunction<SemanticCycleInvocation,Scope,SemanticCycleResult> transport=(q,s)->{
      seen.add(q.cycle().binding());calls.incrementAndGet();
      return new SemanticCycleResult(SemanticCycleCodec.encode(concept("test:"+q.cycle().cycleId()),Concept.class),q.arguments());
    };
    var first=SemanticCycleFacade.create(base,request("one"),scope(),transport);
    var second=SemanticCycleFacade.create(base,request("two"),scope(),transport);
    assertEquals("test:one",first.resolveConcept("same").getUrn());
    assertEquals("test:two",second.resolveConcept("same").getUrn());
    first.resolveConcept("same");assertEquals(3,calls.get());
    assertEquals(List.of(request("one").binding(),request("two").binding(),request("one").binding()),seen);
    verifyNoInteractions(base);
  }
  @Test void explicitUserScopeCannotErasePinAndOtherContextCannotBorrowIt() {
    var original=scope();var user=mock(UserScope.class);var seen=new ArrayList<Scope>();
    var facade=SemanticCycleFacade.create(mock(Reasoner.class),request("one"),original,(q,s)->{
      seen.add(s);return new SemanticCycleResult("null",q.arguments());
    });
    facade.baseSubstantialType(concept("test:Tree"),user);assertSame(original,seen.getFirst());
    var other=mock(ContextScope.class);when(other.getId()).thenReturn("other");
    assertThrows(SecurityException.class,()->facade.baseSubstantialType(concept("test:Tree"),other));
  }
  @Test void administrativeAndSessionOperationsCannotEscapeThePin() {
    var facade=SemanticCycleFacade.create(mock(Reasoner.class),request("one"),scope(),(q,s)->{throw new AssertionError();});
    assertThrows(UnsupportedOperationException.class,()->facade.configureAuthority(null,scope()));
    assertThrows(UnsupportedOperationException.class,()->facade.semanticSearch(null));
    assertThrows(SecurityException.class,()->SemanticCycleCodec.method("configureAuthority",List.of()));
    assertThrows(SecurityException.class,()->SemanticCycleCodec.decode("{}",Scope.class));
  }
  @Test void serviceMetadataNestedScopesAndAllReasonerSelectorsStayBound() {
    var base=mock(Reasoner.class);var metadata=mock(ServiceScope.class);var nested=scope();
    when(base.serviceScope()).thenReturn(metadata);when(metadata.getParentScope()).thenReturn(nested);
    when(metadata.getService(Reasoner.class)).thenReturn(base);
    when(metadata.getServices(org.integratedmodelling.klab.api.services.KlabService.class)).thenReturn(List.of(base));
    var bound=SemanticCycleFacade.create(base,request("one"),scope(),(q,s)->{throw new AssertionError();});
    var wrapped=bound.serviceScope();assertInstanceOf(ServiceScope.class,wrapped);
    assertSame(bound,wrapped.getService(Reasoner.class));
    assertEquals(List.of(bound),wrapped.getServices(Reasoner.class));
    assertSame(bound,wrapped.findService(Reasoner.class,candidate->candidate==bound).orElseThrow());
    assertTrue(wrapped.findService(Reasoner.class,candidate->candidate==base).isEmpty());
    assertEquals(List.of(bound),wrapped.getServices(org.integratedmodelling.klab.api.services.KlabService.class));
    assertSame(bound,wrapped.findService(org.integratedmodelling.klab.api.services.KlabService.class,candidate->candidate==bound).orElseThrow());
    assertSame(bound,wrapped.getParentScope().getService(Reasoner.class));
    assertThrows(UnsupportedOperationException.class,()->wrapped.getService(ReasonerClient.class));
    var concrete=mock(ReasonerClient.class);
    when(metadata.getServices(BaseServiceClient.class)).thenReturn(List.of(concrete));
    assertThrows(UnsupportedOperationException.class,()->wrapped.findService(BaseServiceClient.class,candidate->{throw new AssertionError("Unbound selector was called");}));
    assertEquals(wrapped,wrapped);verify(metadata,never()).getService(Reasoner.class);
  }
  @Test void advertisedActiveSessionAndContextCollectionsKeepTheirScopeTypesAndBoundDiscovery() {
    var base=mock(Reasoner.class);var metadata=mock(UserScope.class);var session=mock(SessionScope.class);var context=scope();
    when(base.serviceScope()).thenReturn(metadata);when(metadata.getActiveSessions()).thenReturn(List.of(session));
    when(session.getActiveContexts()).thenReturn(List.of(context));when(context.getService(Reasoner.class)).thenReturn(base);
    var bound=SemanticCycleFacade.create(base,request("one"),scope(),(q,s)->{throw new AssertionError();});
    var sessions=((UserScope)bound.serviceScope()).getActiveSessions();assertInstanceOf(List.class,sessions);
    var contexts=sessions.getFirst().getActiveContexts();assertInstanceOf(List.class,contexts);
    assertInstanceOf(ContextScope.class,contexts.getFirst());
    assertSame(bound,contexts.getFirst().getService(Reasoner.class));
    assertSame(bound,sessions.getFirst().getService(Reasoner.class));
    verify(context,never()).getService(Reasoner.class);
  }
  @Test void everySemanticInterfaceOperationIsExplicitlyClassified() {
    var excluded=Set.of("configureAuthority","semanticSearch","beginSemanticCycle","beginSemanticCycleResult","releaseSemanticCycle","bindSemanticCycle");
    for(Method method:Reasoner.class.getDeclaredMethods())
      if(java.lang.reflect.Modifier.isPublic(method.getModifiers()) && !method.isSynthetic())
        assertEquals(!excluded.contains(method.getName()),SemanticCycleCodec.allowed(method),method.toString());
  }
}
