package org.integratedmodelling.common.services.client;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.concurrent.atomic.AtomicInteger;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.identities.Identity;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.ObservableBuildStrategy;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleResult;
import org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding;
import org.junit.jupiter.api.Test;

class ObservableConstructionTransportTest {
  @Test
  void memberBuildsKeepTheAuthenticatedCycleAndDoNotRequestGraphLookups() {
    var cycle = new SemanticCycleRequest(
        "runtime", "session.context", "cycle", SemanticCycleFacadeTest.request("cycle").binding());
    var binding = new ResolutionCycleBinding(
        1, cycle.cycleId(), cycle.contextId(), cycle.runtimeServiceId(), true, cycle.binding());
    var scope = SemanticCycleFacadeTest.scope();
    when(scope.getId()).thenReturn(cycle.contextId());
    when(scope.getResolutionCycleBinding()).thenReturn(binding);
    var identity = mock(Identity.class);
    when(identity.getId()).thenReturn("owner");
    when(scope.getIdentity()).thenReturn(identity);
    var member = mock(Observation.class);
    when(scope.getContextObservation()).thenReturn(member);
    when(scope.getObserverId()).thenReturn(7L);
    when(scope.getTransactionId()).thenReturn("transaction");
    var predicate = new ObservableImpl();
    predicate.setUrn("test:Freshwater");
    predicate.setSemantics(SemanticCycleFacadeTest.concept(predicate.getUrn()));
    var bearer = SemanticCycleFacadeTest.concept("test:Region");
    var observer = SemanticCycleFacadeTest.concept("test:Observer");
    var builds = new AtomicInteger();
    var focusLookups = new AtomicInteger();
    var observerLookups = new AtomicInteger();
    var facade = SemanticCycleFacade.create(mock(Reasoner.class), cycle, scope, (call, caller) -> {
      builds.incrementAndGet();
      assertEquals("buildObservable", call.method());
      assertEquals(cycle, call.cycle());
      var sent = (ContextScope) SemanticCycleFacade.transportScope(call, caller);
      assertSame(identity, sent.getIdentity());
      assertSame(binding, sent.getResolutionCycleBinding());
      assertEquals("runtime", sent.getHostServiceId());
      var token = ContextScope.parseScopeId(ContextScope.getScopeId(sent));
      assertEquals(cycle.contextId(), token.scopeId());
      if (token.observationPath() != null) focusLookups.addAndGet(token.observationPath().length);
      if (token.observerId() != Observation.UNASSIGNED_ID) observerLookups.incrementAndGet();
      var request = (ObservableBuildStrategy) SemanticCycleCodec.decode(
          call.arguments().getFirst(), ObservableBuildStrategy.class);
      assertEquals(bearer.getUrn(), request.getOperations().getFirst().getConcepts().getFirst().getUrn());
      assertEquals(observer.getUrn(), request.getOperations().getLast().getConcepts().getFirst().getUrn());
      return new SemanticCycleResult(
          SemanticCycleCodec.encode(request.getBaseObservable(), Observable.class), call.arguments());
    });
    when(scope.getService(Reasoner.class)).thenReturn(facade);
    for (int i = 0; i < 55; i++) {
      long id = 1 + i % 13;
      when(member.getId()).thenReturn(id);
      assertEquals("session.context." + id + "#7", ContextScope.getScopeId(scope));
      var result = predicate.builder(scope).of(bearer).withObserverSemantics(observer).buildObservable();
      assertEquals(predicate.getUrn(), result.getUrn());
      assertNotSame(predicate, result);
    }
    assertEquals(55, builds.get());
    assertAll(
        () -> assertEquals(0, focusLookups.get(), "focus lookups"),
        () -> assertEquals(0, observerLookups.get(), "observer lookups"));
  }

  @Test
  void mismatchedCallerOrCycleIsRejectedBeforeTransport() {
    var scope = SemanticCycleFacadeTest.scope();
    var request = SemanticCycleFacadeTest.request("first");
    var pinned = SemanticCycleFacade.create(mock(Reasoner.class), request, scope, (call, caller) -> {
      throw new AssertionError("Unexpected transport");
    });
    var owner = mock(Identity.class);
    when(owner.getId()).thenReturn("alice");
    when(scope.getIdentity()).thenReturn(owner);
    var other = SemanticCycleFacadeTest.scope();
    var otherIdentity = mock(Identity.class);
    when(otherIdentity.getId()).thenReturn("bob");
    when(other.getIdentity()).thenReturn(otherIdentity);
    var builder = new ObservableBuildStrategy(new ObservableImpl(), other);
    assertThrows(SecurityException.class, () -> pinned.buildObservable(builder, other));
    when(other.getIdentity()).thenReturn(owner);
    when(other.getResolutionCycleBinding()).thenReturn(
        new ResolutionCycleBinding(1, "other", "context", "runtime", true, request.binding()));
    assertThrows(SecurityException.class, () -> pinned.buildObservable(builder, other));
  }
}
