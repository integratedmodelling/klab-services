package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.avro.io.DecoderFactory;
import org.apache.avro.specific.SpecificDatumReader;
import org.integratedmodelling.common.data.BaseDataImpl;
import org.integratedmodelling.common.data.SerializingDataBuilder;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.runtime.*;
import org.integratedmodelling.klab.common.data.Instance;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.data.*;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class InstantiatedPredicatesTest {
  @BeforeAll static void configure() { ServiceConfiguration.injectInstantiators(); }

  private static final String TRAIT = "test:Wet";
  private static final String ROLE = "test:Recipient";

  record Request(String observable, String focus, boolean direct) {}

  @Test void localSubjectsAndTransportedAgentsFollowTheSameMemberLifecycle() throws Exception {
    for (boolean remote : List.of(false, true)) {
      var f = new InstantiationSubmissionPolicyTest().fixture();
      var base = observable(remote ? "test:Agent" : "test:Subject",
          remote ? SemanticType.AGENT : SemanticType.SUBJECT, Contextualization.ACKNOWLEDGEMENT);
      var target = InstantiationPolicyTest.observation(-20, "collection", true, InstantiationPolicyTest.FULL);
      var event = Scheduler.Event.initialization();
      var outputs = new ContextualizationScopeImpl(target, event);
      semanticFixture(f, base);
      var resource = mock(Resource.class);
      when(resource.getUrn()).thenReturn("local:test:objects:rows");
      AbstractResourceContextualizer adapter;
      if (remote) {
        var wire = new SerializingDataBuilder("objects", target.getObservable(), null, target.getGeometry(), null);
        emitRows(wire, base, target.getGeometry());
        var buffer = new ByteArrayOutputStream();
        ((BaseDataImpl) wire.build()).copyTo(buffer);
        var instance = new SpecificDatumReader<>(Instance.class)
            .read(null, DecoderFactory.get().binaryDecoder(buffer.toByteArray(), null));
        var data = BaseDataImpl.create(instance, List.of());
        assertEquals(List.of(List.of(), List.of(TRAIT), List.of(ROLE, TRAIT)),
            data.children().stream().map(Data::objectPredicates).toList());
        assertEquals("source metadata", data.children().getLast().metadata().get("im:avro-metadata-types-v1"));
        var service = mock(ResourcesService.class);
        when(service.contextualize(resource, target, target.getGeometry(), event, null, f.scope))
            .thenReturn(CompletableFuture.completedFuture(data));
        adapter = new RemoteResourceContextualizer(service, resource, target, Map.of());
      } else {
        var encoder = mock(Adapter.class);
        when(encoder.encode(same(resource), any(), same(event), any(), isNull(), same(target),
            same(target.getObservable()), any(), any(), same(f.scope))).thenAnswer(call -> {
          emitRows(call.getArgument(3), base, call.getArgument(1));
          return true;
        });
        adapter = new LocalResourceContextualizer(encoder, resource, target, Map.of());
      }
      assertTrue(adapter.contextualize(null, event, f.scope, outputs));
      var requests = new ArrayList<Request>();
      when(f.resolver.resolve(any(), any())).thenAnswer(call -> {
        Observation member = call.getArgument(0);
        ContextScope scope = call.getArgument(1);
        var focus = scope.getContextObservation();
        var probe = scope.getConstraint(ResolutionConstraint.Type.InstantiationTierZero, Number.class);
        boolean tierZero = probe != null && probe.longValue() == member.getId();
        var urn = member.getObservable().getUrn();
        requests.add(new Request(urn, focus == null ? null : focus.getUrn(), tierZero));
        Dataflow plan = Dataflow.noModel(List.of());
        if (tierZero && member.getUrn().equals("rows:one")
            || !tierZero && urn.equals(base.getUrn())) {
          plan = InstantiationPlanning.acknowledgment(member);
        } else if (urn.equals(TRAIT + " of " + base.getUrn())) {
          plan = new org.integratedmodelling.common.runtime.DataflowImpl();
          plan.getComputation().add(new org.integratedmodelling.common.runtime.ActuatorImpl());
        }
        return CompletableFuture.completedFuture(plan);
      });
      f.runtime.submitContextualizationResult(outputs, f.scope, Activity.Outcome.SUCCESS);
      String one = TRAIT + " " + base.getUrn();
      String two = ROLE + " " + one;
      assertEquals(List.of(base.getUrn(), one, two), outputs.getOutcomes().stream()
          .map(member -> member.getObservable().getUrn()).toList());
      assertEquals(2, outputs.getOutcomes().getLast().getMetadata().get("row"));
      assertEquals(List.of(new Request(base.getUrn(), null, false),
          new Request(one, null, true), new Request(two, null, true),
          new Request(base.getUrn(), null, false), new Request(ROLE + " of " + base.getUrn(), "rows:two", false),
          new Request(TRAIT + " of " + base.getUrn(), "rows:two", false)), requests);
      verify(f.runtime).executeCharacterization(any(), same(outputs.getOutcomes().getLast()), same(event), any());
      verify(f.scheduler, times(3)).submit(any(), any());
      verify(f.reasoner, times(2)).qualifyObject(eq(base), anyList(), any());
    }
  }

  private static void emitRows(Data.Builder builder, Observable base, Geometry shape) {
    var declarations = new ArrayList<>(List.of(TRAIT, ROLE, TRAIT));
    builder.object("plain", base, shape, Urn.of("rows:plain"));
    builder.object("one", base, shape, Urn.of("rows:one"), List.of(TRAIT));
    builder.object("two", base, shape, Urn.of("rows:two"), declarations)
        .metadata("im:avro-metadata-types-v1", "source metadata").metadata("row", 2);
    declarations.clear();
  }

  @Test void invalidLastDeclarationStopsTheWholeBatchBeforeSubmission() throws Exception {
    var f = new InstantiationSubmissionPolicyTest().fixture();
    var base = observable("test:Subject", SemanticType.SUBJECT, Contextualization.ACKNOWLEDGEMENT);
    semanticFixture(f, base);
    var target = InstantiationPolicyTest.observation(-20, "collection", true, InstantiationPolicyTest.FULL);
    var outputs = new ContextualizationScopeImpl(target, Scheduler.Event.initialization());
    var builder = new DirectDataBuilder("objects", null, target, f.scope, null);
    outputs.addObject(builder.object("valid", base, target.getGeometry(), Urn.of("rows:valid"), List.of(TRAIT)));
    outputs.addObject(builder.object("invalid", base, target.getGeometry(), Urn.of("rows:invalid"), List.of("unknown")));
    assertThrows(IllegalArgumentException.class,
        () -> f.runtime.submitContextualizationResult(outputs, f.scope, Activity.Outcome.SUCCESS));
    assertSame(base, outputs.getOutcomes().getFirst().getObservable());
    verify(f.resolver, never()).resolve(any(), any());
    verify(f.scheduler, never()).submit(any(), any());
  }

  @Test void collectiveSharesOnlyTheBaseExplanationAndNoneAcknowledgesQualifiedMembers() throws Exception {
    for (var mode : List.of("collective", "none")) {
      var f = new InstantiationSubmissionPolicyTest().fixture();
      var base = observable("test:Subject", SemanticType.SUBJECT, Contextualization.ACKNOWLEDGEMENT);
      semanticFixture(f, base);
      var target = InstantiationPolicyTest.observation(-20, "collection", true, InstantiationPolicyTest.FULL);
      var outputs = new ContextualizationScopeImpl(target, Scheduler.Event.initialization());
      var builder = new DirectDataBuilder("objects", null, target, f.scope, null);
      outputs.addObject(builder.object("a", base, target.getGeometry(), Urn.of("rows:a"), List.of(TRAIT)));
      outputs.addObject(builder.object("b", base, target.getGeometry(), Urn.of("rows:b"), List.of(ROLE)));
      outputs.bindResolution(0, 0, InstantiationPolicyTest.declaration("test:source", mode));
      var requests = new ArrayList<String>();
      when(f.resolver.resolve(any(), any())).thenAnswer(call -> {
        Observation member = call.getArgument(0);
        requests.add(member.getObservable().getUrn());
        return CompletableFuture.completedFuture(Dataflow.noModel(List.of()));
      });
      f.runtime.submitContextualizationResult(outputs, f.scope, Activity.Outcome.SUCCESS);
      assertEquals(List.of(TRAIT + " " + base.getUrn(), ROLE + " " + base.getUrn()),
          outputs.getOutcomes().stream().map(child -> child.getObservable().getUrn()).toList());
      assertEquals(mode.equals("none") ? List.of() : List.of(TRAIT + " " + base.getUrn(), base.getUrn(),
          TRAIT + " of " + base.getUrn(), ROLE + " " + base.getUrn(), ROLE + " of " + base.getUrn()), requests);
      verify(f.scheduler, times(2)).submit(any(), any());
      verify(f.runtime, never()).executeCharacterization(any(), any(), any(), any());
    }
  }

  @Test void incompleteProbeCannotFallBackAndRollbackRestoresTheBase() throws Exception {
    var f = new InstantiationSubmissionPolicyTest().fixture();
    var base = observable("test:Subject", SemanticType.SUBJECT, Contextualization.ACKNOWLEDGEMENT);
    semanticFixture(f, base);
    var target = InstantiationPolicyTest.observation(-20, "collection", true, InstantiationPolicyTest.FULL);
    var outputs = new ContextualizationScopeImpl(target, Scheduler.Event.initialization());
    var builder = new DirectDataBuilder("objects", null, target, f.scope, null);
    outputs.addObject(builder.object("one", base, target.getGeometry(), Urn.of("rows:one"), List.of(TRAIT)));
    var deferred = new org.integratedmodelling.common.runtime.DataflowImpl();
    deferred.setResolutionOutcome(Dataflow.ResolutionOutcome.DEFERRED);
    deferred.getComputation().add(new org.integratedmodelling.common.runtime.ActuatorImpl());
    when(f.resolver.resolve(any(), any())).thenReturn(CompletableFuture.completedFuture(deferred));
    assertThrows(RuntimeException.class,
        () -> f.runtime.submitContextualizationResult(outputs, f.scope, Activity.Outcome.SUCCESS));
    verify(f.resolver).resolve(any(), any());
    verify(f.scheduler, never()).submit(any(), any());
    var rollback = org.mockito.ArgumentCaptor.forClass(Runnable.class);
    verify(f.rootTransaction, atLeastOnce()).afterRollback(rollback.capture());
    rollback.getAllValues().forEach(Runnable::run);
    assertSame(base, outputs.getOutcomes().getFirst().getObservable());
  }

  @Test void retryRequiresCompatibleMeaningAndGeometryAndLeavesExistingMembersIntact() throws Exception {
    var f = new InstantiationSubmissionPolicyTest().fixture();
    var base = observable("test:Subject", SemanticType.SUBJECT, Contextualization.ACKNOWLEDGEMENT);
    semanticFixture(f, base);
    var source = InstantiatedPredicates.prepare(base, List.of(TRAIT), Scheduler.Event.initialization(), f.scope, null);
    var member = InstantiationPolicyTest.observation(42, "rows:one", false, InstantiationPolicyTest.FULL);
    var request = InstantiationPolicyTest.observation(-3, "rows:one", false, InstantiationPolicyTest.FULL);
    request.setObservable(source.qualified());
    member.setObservable(base);
    assertThrows(IllegalStateException.class, () -> source.checkExisting(request, member, f.scope));
    assertSame(base, member.getObservable());
    member.setObservable(source.qualified());
    assertSame(member, source.checkExisting(request, member, f.scope));
    member.setGeometry(InstantiationPolicyTest.time(0, 2000));
    assertThrows(IllegalArgumentException.class, () -> source.checkExisting(request, member, f.scope));
    verify(f.resolver, never()).resolve(any(), any());
  }

  @Test void validatesPredicateKindAndRetainsAllRequestedPredicates() throws Exception {
    var f = new InstantiationSubmissionPolicyTest().fixture();
    var base = observable("test:Subject", SemanticType.SUBJECT, Contextualization.ACKNOWLEDGEMENT);
    semanticFixture(f, base);
    var abstractRole = concept("test:AbstractRole", SemanticType.ROLE);
    abstractRole.setAbstract(true);
    when(f.reasoner.resolveConcept(abstractRole.getUrn())).thenReturn(abstractRole);
    when(f.reasoner.resolveConcept(base.getUrn())).thenReturn(base.asConcept());
    for (var invalid : List.of(abstractRole.getUrn(), base.getUrn()))
      assertThrows(IllegalArgumentException.class, () -> f.reasoner.qualifyObject(base, List.of(invalid), f.scope));
    doReturn(observable(ROLE + " " + base.getUrn(), SemanticType.SUBJECT, Contextualization.ACKNOWLEDGEMENT))
        .when(f.reasoner).buildObservable(any(), any());
    assertThrows(IllegalArgumentException.class,
        () -> f.reasoner.qualifyObject(base, List.of(ROLE, TRAIT), f.scope));
    var alreadyQualified = observable(TRAIT + " " + base.getUrn(), SemanticType.SUBJECT, Contextualization.ACKNOWLEDGEMENT);
    var retry = f.reasoner.qualifyObject(alreadyQualified, List.of(TRAIT), f.scope);
    assertTrue(retry.added().isEmpty());
    assertSame(alreadyQualified, retry.observable());
    verify(f.resolver, never()).resolve(any(), any());
  }

  private static void semanticFixture(SubmissionCancellationTest.Fixture f, Observable base) {
    var ids = new AtomicLong(-30);
    when(f.runtime.register(any(), any())).thenAnswer(call -> {
      ObservationImpl member = call.getArgument(0);
      if (member.getId() == Observation.UNASSIGNED_ID) member.setId(ids.decrementAndGet());
      return member;
    });
    when(f.reasoner.qualifyObject(any(), anyList(), any())).thenCallRealMethod();
    var trait = concept(TRAIT, SemanticType.ATTRIBUTE);
    var role = concept(ROLE, SemanticType.ROLE);
    when(f.reasoner.resolveConcept(TRAIT)).thenReturn(trait);
    when(f.reasoner.resolveConcept(ROLE)).thenReturn(role);
    when(f.reasoner.resolveObservable(base.getUrn())).thenReturn(base);
    when(f.reasoner.satisfiable(any())).thenReturn(true);
    when(f.reasoner.is(any(), eq(base))).thenReturn(true);
    when(f.reasoner.hasTrait(any(), eq(trait))).thenAnswer(call ->
        call.getArgument(0, Semantics.class).getUrn().contains(TRAIT));
    when(f.reasoner.hasRole(any(), eq(role))).thenAnswer(call ->
        call.getArgument(0, Semantics.class).getUrn().contains(ROLE));
    when(f.reasoner.buildObservable(any(), any())).thenAnswer(call -> {
      ObservableBuildStrategy builder = call.getArgument(0);
      var first = builder.getOperations().getFirst();
      if (first.getType() == ObservableBuildStrategy.OperationType.OF) {
        assertEquals(base.getUrn(), first.getConcepts().getFirst().getUrn());
        return observable(builder.getBaseObservable().getUrn() + " of " + base.getUrn(),
            SemanticType.PREDICATE, Contextualization.CHARACTERIZATION);
      }
      var terms = new ArrayList<String>();
      for (var operation : builder.getOperations()) {
        var predicate = operation.getConcepts().getFirst();
        assertEquals(predicate.is(SemanticType.ROLE) ? ObservableBuildStrategy.OperationType.WITH_ROLE
            : ObservableBuildStrategy.OperationType.WITH_TRAITS, operation.getType());
        terms.add(predicate.getUrn());
      }
      terms.add(base.getUrn());
      return observable(String.join(" ", terms), base.is(SemanticType.AGENT) ? SemanticType.AGENT
          : SemanticType.SUBJECT, Contextualization.ACKNOWLEDGEMENT);
    });
  }

  private static ConceptImpl concept(String urn, SemanticType type) {
    var value = new ConceptImpl();
    value.setUrn(urn);
    value.setName(urn.substring(urn.indexOf(':') + 1));
    value.setReferenceName(value.getName());
    value.setType(EnumSet.of(type, type.isPredicate() ? SemanticType.PREDICATE : SemanticType.OBSERVABLE));
    return value;
  }

  private static Observable observable(String urn, SemanticType type, Contextualization activity) {
    var semantics = concept(urn, type);
    if (type == SemanticType.SUBJECT || type == SemanticType.AGENT) semantics.getType().add(SemanticType.COUNTABLE);
    var value = ObservableImpl.promote(semantics, null);
    value.setDescriptionType(activity);
    return value;
  }
}
