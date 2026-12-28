package org.integratedmodelling.klab.services.runtime.digitaltwin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.common.services.client.SemanticCycleCodec;
import org.integratedmodelling.common.services.client.SemanticCycleFacade;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.ObservableBuildStrategy;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleResult;
import org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding;
import org.integratedmodelling.klab.services.runtime.MemberClassifierExecutor.PendingAttribution;
import org.junit.jupiter.api.Test;

class AttributionBatchTest {
  private static Concept concept(String urn, SemanticType type) {
    var c = new ConceptImpl();
    c.setType(EnumSet.of(type));
    c.setUrn(urn);
    return c;
  }

  private static Observable observable(String urn) {
    var o = new ObservableImpl();
    o.setUrn(urn);
    o.setSemantics(concept(urn, SemanticType.SUBJECT));
    return o;
  }

  private static PendingAttribution request(ObservationImpl member, int i) {
    return new PendingAttribution(
        member, member.getObservable(), concept("test:Family" + i, SemanticType.PREDICATE),
        concept("test:Trait" + i, SemanticType.PREDICATE),
        member.getGeometry(), Scheduler.Event.initialization());
  }

  private static ObservationImpl member(int id) {
    var result = new ObservationImpl();
    result.setId(id);
    result.setUrn("member:" + id);
    result.setName("Region " + id);
    result.setObservable(observable("test:Region" + id));
    result.setGeometry(Geometry.create("S2"));
    return result;
  }

  private static final class Run {
    final ClassificationTransactionTest fixture = new ClassificationTransactionTest();
    final Reasoner actor = mock(Reasoner.class);
    final AtomicInteger calls = new AtomicInteger();
    long bytes;

    Run(boolean advertised) throws Exception {
      fixture.setup();
      var status = mock(KlabService.ServiceStatus.class);
      when(status.getMetadata()).thenReturn(Metadata.create(Reasoner.ATTRIBUTION_BATCH_METADATA, advertised));
      when(fixture.reasoner.status()).thenReturn(status);
      var binding = new SemanticCycleBinding(
          SemanticCycleBinding.VERSION, "reasoner", "session", 1, "worldview", "lease");
      var cycle = new ResolutionCycleBinding(1, "cycle", "context", "runtime", false, binding);
      when(fixture.scope.getResolutionCycleBinding()).thenReturn(cycle);
      var perspective = mock(ContextScope.class);
      when(perspective.getService(Reasoner.class)).thenReturn(actor);
      when(actor.satisfiable(any())).thenReturn(true);
      when(actor.prepareAttributions(anyList(), same(perspective))).thenCallRealMethod();
      when(actor.directTraits(any())).thenAnswer(call -> {
        String urn = call.getArgument(0, Observable.class).getUrn();
        var result = new ArrayList<Concept>();
        for (String token : urn.split(" ")) {
          if (token.startsWith("test:Trait")) result.add(concept(token, SemanticType.PREDICATE));
        }
        return result;
      });
      when(actor.buildObservable(any(), same(perspective))).thenAnswer(call -> {
        var builder = call.getArgument(0, ObservableBuildStrategy.class);
        var predicate = builder.getOperations().getFirst().getConcepts().getFirst();
        return observable(builder.getBaseObservable().getUrn() + " " + predicate.getUrn());
      });
      var facade = SemanticCycleFacade.create(
          fixture.reasoner,
          new SemanticCycleRequest("runtime", "context", "cycle", binding),
          fixture.scope,
          (invocation, scope) -> {
            calls.incrementAndGet();
            assertSame(fixture.scope, scope);
            var method = SemanticCycleCodec.method(invocation.method(), invocation.parameterTypes());
            var types = method.getGenericParameterTypes();
            var arguments = new Object[types.length];
            for (int i = 0; i < arguments.length; i++) {
              String text = invocation.arguments().get(i);
              bytes += text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
              arguments[i] = org.integratedmodelling.klab.api.scope.Scope.class
                      .isAssignableFrom(method.getParameterTypes()[i])
                  ? perspective : SemanticCycleCodec.decode(text, types[i]);
            }
            try {
              String result = SemanticCycleCodec.encode(
                  method.invoke(actor, arguments), method.getGenericReturnType());
              bytes += result.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
              return new SemanticCycleResult(result, java.util.Collections.nCopies(types.length, "null"));
            } catch (ReflectiveOperationException e) {
              throw new AssertionError(e);
            }
          });
      when(fixture.scope.getService(Reasoner.class)).thenReturn(facade);
    }

    void classify() {
      var members = java.util.stream.IntStream.range(41, 54).mapToObj(AttributionBatchTest::member).toList();
      for (int i = 0; i < 4; i++) {
        int family = i;
        fixture.child.stageAttributions(members.stream().map(m -> request(m, family)).toList(), fixture.scope);
      }
      for (var member : members) {
        assertEquals("test:Region" + member.getId() + " test:Trait0 test:Trait1 test:Trait2 test:Trait3",
            fixture.root.readObservation(member).getObservable().getUrn());
      }
      assertEquals(52, ((List<?>) fixture.activity.getMetadata().get(Metadata.IM_ATTRIBUTIONS)).size());
      verify(actor, times(52)).buildObservable(any(), any());
      verify(actor, times(52)).satisfiable(any());
      verify(actor, times(312)).is(any(), any());
    }
  }

  @Test void eachFamilyUsesOneCallWithAllOriginalChecks() throws Exception {
    var scalar = new Run(false);
    scalar.classify();
    assertEquals(520, scalar.calls.get());
    var batched = new Run(true);
    batched.classify();
    assertEquals(4, batched.calls.get());
    assertTrue(batched.bytes < scalar.bytes);
    verify(batched.fixture.reasoner, times(4)).status();
  }
  @Test void boundedChunksRetainOrderAndLateFailureDiscardsTheFirstChunk() throws Exception {
    var run = new Run(true);
    var requests = java.util.stream.IntStream.range(41, 74)
        .mapToObj(i -> request(member(i), 0)).toList();
    doAnswer(call -> {
      List<Reasoner.AttributionInput> tasks = call.getArgument(0);
      if (run.calls.get() == 1) {
        assertEquals(32, tasks.size());
        return call.callRealMethod();
      }
      assertEquals(1, tasks.size());
      assertEquals("test:Region73", tasks.getFirst().before().getUrn());
      return List.of(); // Simulate a truncated response.
    }).when(run.actor).prepareAttributions(anyList(), any());
    var f = run.fixture;
    assertThrows(IllegalStateException.class, () -> f.child.stageAttributions(requests, f.scope));
    assertEquals(2, run.calls.get());
    assertTrue(f.root.isFailed());
    assertNull(f.activity.getMetadata().get(Metadata.IM_ATTRIBUTIONS));
    assertEquals(-1, f.root.commit());
    verifyNoInteractions(f.storage);
  }

  @Test void duplicateMemberComposesThroughScalarPath() throws Exception {
    var run = new Run(true);
    var member = member(41);
    var f = run.fixture;
    f.child.stageAttributions(List.of(request(member, 0), request(member, 1)), f.scope);
    assertEquals("test:Region41 test:Trait0 test:Trait1",
        f.root.readObservation(member).getObservable().getUrn());
    verify(run.actor, never()).prepareAttributions(anyList(), any());
    assertEquals(12, run.calls.get());
  }

  @Test void originalMemberMutationDuringBatchStillRejectsEveryAttribution() throws Exception {
    var run = new Run(true);
    var changed = member(42);
    var requests = List.of(request(member(41), 0), request(changed, 0));
    doAnswer(call -> {
      var answers = call.callRealMethod();
      changed.getMetadata().put("changed", true);
      return answers;
    }).when(run.actor).prepareAttributions(anyList(), any());
    var f = run.fixture;
    assertThrows(IllegalStateException.class, () -> f.child.stageAttributions(requests, f.scope));
    assertEquals(1, run.calls.get());
    assertTrue(f.root.isFailed());
    assertNull(f.activity.getMetadata().get(Metadata.IM_ATTRIBUTIONS));
    assertEquals(-1, f.root.commit());
    verifyNoInteractions(f.storage);
  }
}
