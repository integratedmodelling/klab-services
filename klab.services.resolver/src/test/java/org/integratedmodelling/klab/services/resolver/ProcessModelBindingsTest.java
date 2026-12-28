package org.integratedmodelling.klab.services.resolver;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import org.integratedmodelling.common.knowledge.*;
import org.integratedmodelling.common.lang.QuantityImpl;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.klab.api.digitaltwin.ProcessPlan;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.knowledge.observation.scale.Scale;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.ValueResultReuse;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.utilities.Utils;
import org.junit.jupiter.api.*;

class ProcessModelBindingsTest {
  @Test void descriptiveClosureRetainsDirectionWithoutAddingInputsEffectsOrCreation() {
    var f = new Fixture();
    var other = observable("slope", SemanticType.QUALITY);
    var third = observable("wet", SemanticType.QUALITY, SemanticType.PRESENCE);
    var firstLink = new SemanticInfluence(other.getSemantics(), f.elevation.getSemantics(),
        SemanticInfluence.Kind.INCREASES_WITH, "test:slope restriction");
    var secondLink = new SemanticInfluence(other.getSemantics(), third.getSemantics(),
        SemanticInfluence.Kind.MARKS, "test:wet restriction");
    when(f.reasoner.influences(f.elevation.getSemantics())).thenReturn(List.of(firstLink));
    when(f.reasoner.influences(other.getSemantics())).thenReturn(List.of(firstLink, secondLink));
    when(f.reasoner.influences(third.getSemantics())).thenReturn(List.of(secondLink));
    var plan = ProcessModelBindings.analyze(f.model, f.scope);
    assertEquals(3, plan.version());
    assertEquals(List.of(firstLink, secondLink), plan.descriptiveLinks());
    assertEquals(1, plan.bindings().size());
    assertTrue(plan.obligations().isEmpty());
    var restored = Utils.Json.parseObject(Utils.Json.asString(plan), ProcessPlan.class);
    assertEquals(plan, restored);
    assertThrows(IllegalArgumentException.class, () -> new ProcessPlan(1, 100, "legacy",
        List.of(new ProcessPlan.Binding("elevation", f.elevation, ProcessPlan.Effect.AFFECTED,
            true, false, List.of("MARKS"))), List.of()));
    assertDoesNotThrow(() -> new ProcessPlan(1, 100, "legacy-safe", plan.bindings(), plan.obligations()));
  }
  @BeforeAll static void configure() { ServiceConfiguration.injectInstantiators(); }
  static ObservableImpl observable(String name, SemanticType... types) {
    var concept = new ConceptImpl();
    concept.setUrn("test:" + name); concept.setName(name); concept.setNamespace("test");
    concept.getType().addAll(List.of(types));
    var result = ObservableImpl.promote(concept, null);
    result.setStatedName(name);
    return result;
  }
  class Fixture {
    final ContextScope scope;
    final Reasoner reasoner = mock(Reasoner.class);
    final ModelImpl model = new ModelImpl();
    final ObservableImpl process = observable("erosion", SemanticType.PROCESS);
    final ObservableImpl elevation = observable("elevation", SemanticType.QUALITY);
    final ObservationImpl region = new ObservationImpl();
    final Contextualizable expression = mock(Contextualizable.class);
    Fixture() { this(mock(ContextScope.class)); }
    Fixture(ContextScope scope) {
      this.scope = scope;
      region.setId(100); region.setObservable(observable("region", SemanticType.SUBJECT));
      when(scope.getContextObservation()).thenReturn(region);
      when(scope.getService(Reasoner.class)).thenReturn(reasoner);
      model.setUrn("test:processModel"); model.getObservables().add(process);
      model.getDependencies().add(elevation);
      when(reasoner.inherent(elevation)).thenReturn(region.getObservable().getSemantics());
      when(reasoner.is(region.getObservable(), region.getObservable().getSemantics())).thenReturn(true);
      when(reasoner.affectedBy(elevation.getSemantics(), process.getSemantics())).thenReturn(true);
      when(expression.getExpression()).thenReturn(org.integratedmodelling.klab.api.lang.ExpressionCode.of("elevation - 10", "groovy"));
      when(expression.getTargetId()).thenReturn("elevation");
      model.getComputation().add(expression);
      model.getAnnotations().add(Annotation.of("time", "step", QuantityImpl.parse("1.month")));
    }
  }

  @Test void namedDependencyBindsToBearerAndSurvivesPlanTransport() {
    var f = new Fixture();
    f.elevation.setOptional(true);
    var graph = ResolutionGraph.create(f.scope); graph.graph().addVertex(f.model);
    var actuator = new ActuatorImpl();
    new DataflowCompiler(null, graph, f.scope).compileModel(actuator, null, null, null, f.model, null);
    var plan = Utils.Json.parseObject(actuator.getData().get(ProcessPlan.DATA_KEY).toString(), ProcessPlan.class);
    assertEquals(100, plan.bearerId());
    assertTrue(plan.binding("elevation").observable().isOptional());
    assertEquals(ProcessPlan.Effect.AFFECTED, plan.binding("elevation").effect());
    assertEquals("elevation", actuator.getComputation().getFirst().getParameters().get("_targetId"));
    f.region.setId(200);
    assertEquals(200, ProcessModelBindings.analyze(f.model, f.scope).bearerId());
  }

  @Test void proceduresAndRatesRetainTheirOwnScheduledFunctorAndTargetThroughTransport() {
    for (var kind : List.of(Contextualizable.Action.DO, Contextualizable.Action.INTEGRATE)) {
      var fixture = new Fixture();
      fixture.elevation.getSemantics().getType().add(SemanticType.QUANTIFIABLE);
      when(fixture.expression.getAction()).thenReturn(kind);
      if (kind == Contextualizable.Action.DO) when(fixture.expression.getTargetId()).thenReturn(null);
      var graph = ResolutionGraph.create(fixture.scope);
      graph.graph().addVertex(fixture.model);
      var actuator = new ActuatorImpl();
      new DataflowCompiler(null, graph, fixture.scope).compileModel(actuator, null, null, null, fixture.model, null);
      var restored = Utils.Json.parseObject(Utils.Json.asString(actuator), ActuatorImpl.class);
      var call = restored.getComputation().getFirst();
      assertTrue(restored.getOccurrenceSchedules().containsKey(0));
      assertEquals(kind == Contextualizable.Action.DO ? "klab.core.expression.procedure" : "klab.core.expression.integrator",
          call.getUrn());
      assertEquals(kind == Contextualizable.Action.DO ? null : "elevation", call.getParameters().get("_targetId"));
      var source = org.integratedmodelling.common.lang.ContextualizableImpl.of(call);
      assertEquals(kind, source.getAction());
      assertEquals(fixture.expression.getExpression().getCode(), source.getExpression().getCode());
    }
  }

  @Test void creationTakesPrecedenceOverMutationAndPreservesAnObligation() {
    var f = new Fixture();
    when(f.reasoner.createdBy(f.elevation.getSemantics(), f.process.getSemantics())).thenReturn(true);
    when(f.reasoner.affectedBy(f.elevation.getSemantics(), f.process.getSemantics())).thenReturn(true);
    when(f.reasoner.influences(f.process)).thenReturn(List.of(
        new SemanticInfluence(f.elevation.getSemantics(), SemanticInfluence.Kind.CREATES)));
    var plan = ProcessModelBindings.analyze(f.model, f.scope);
    assertEquals(ProcessPlan.Effect.CREATED, plan.binding("elevation").effect());
    assertEquals("CREATES", plan.obligations().getFirst().relation());
  }

  private class ResolutionFixture extends Fixture {
    final Scale scale = GeometryRepository.INSTANCE.scale(Geometry.create(
        "T0(1){tstart=1388534400000,tend=1420070400000,ttype=PHYSICAL}"));
    final ObservationImpl measured = new ObservationImpl();
    final ObservationImpl occurrence = new ObservationImpl();
    final Observation.Builder builder = mock(Observation.Builder.class, RETURNS_SELF);
    ResolutionFixture() {
      super(mock(ServiceContextScope.class));
      when(scope.withResolutionConstraints(any(ResolutionConstraint[].class))).thenReturn(scope);
      when(scope.getResolutionConstraints()).thenReturn(List.of(
          ResolutionConstraint.of(ResolutionConstraint.Type.ResolutionNamespace, "private.elevation")));
      var runtime = mock(RuntimeService.class);
      when(scope.getService(RuntimeService.class)).thenReturn(runtime);
      when(runtime.resolveContextualizables(model.getComputation(), scope)).thenReturn(new ResourceSet());
      model.setCoverage(Geometry.UNIVERSAL);
      measured.setId(51);
      measured.setGeometry(scale);
      measured.setObservable(elevation);
      measured.setResolvedCoverage(1);
      occurrence.setId(-42);
      occurrence.setGeometry(scale);
      occurrence.setObservable(process);
      when(scope.getObservation(any(Observation.class))).thenReturn(measured);
      when(scope.observation(elevation)).thenReturn(builder);
    }

    ServiceContextScope occurrenceScope() {
      var local = mock(ServiceContextScope.class);
      when(scope.within(occurrence)).thenReturn(local);
      when(local.getContextObservation()).thenReturn(occurrence);
      when(local.getService(Reasoner.class)).thenReturn(reasoner);
      when(local.withResolutionConstraints(any(ResolutionConstraint[].class))).thenReturn(local);
      when(reasoner.inherent(elevation)).thenReturn(process.getSemantics());
      return local;
    }

    ResolutionGraph resolve() throws Exception {
      var method = ResolutionCompiler.class.getDeclaredMethod("resolve", Model.class,
          Scale.class, ResolutionGraph.class, ContextScope.class, Observation.class,
          ContextScope.class, Observable.class, ResourceTimePlanner.class);
      method.setAccessible(true);
      return (ResolutionGraph) method.invoke(new ResolutionCompiler(mock(ResolverService.class)),
          model, scale, ResolutionGraph.create(scope), scope, occurrence, scope, process, null);
    }
  }

  @Test void createdDependencyNeverQueriesOrAllocatesAnObservationDuringResolution() throws Exception {
    var f = new ResolutionFixture();
    when(f.reasoner.createdBy(f.elevation.getSemantics(), f.process.getSemantics())).thenReturn(true);
    var result = f.resolve();
    assertFalse(result.isEmpty());
    assertEquals(ProcessPlan.Effect.CREATED, result.processPlan.binding("elevation").effect());
    verify(f.scope, never()).getObservation(any(Observation.class));
    verify(f.scope, never()).observation(any());
  }

  @Test void affectedNativeMeasurementIsReferencedOnlyThroughItsOwner() throws Exception {
    var f = new ResolutionFixture();
    f.measured.getMetadata().put(ValueOperatorPlan.PROTECTED, ValueExpression.VERSION);
    when(f.builder.register()).thenReturn(f.measured);
    var result = f.resolve();
    assertEquals(ProcessPlan.Effect.AFFECTED, result.processPlan.binding("elevation").effect());
    assertEquals(51, result.graph().getEdge(f.model, f.elevation).observationId);
    verify(f.scope).getObservation(any(Observation.class));
    verify(f.scope).observation(f.elevation);
    var registration = inOrder(f.builder);
    registration.verify(f.builder).metadata(ValueOperatorPlan.INPUT_REQUEST, ValueResultReuse.visibility(f.scope));
    registration.verify(f.builder).register();
  }

  @Test void rejectedProtectedMeasurementCannotBeUsedAsAReference() throws Exception {
    var f = new ResolutionFixture();
    f.measured.getMetadata().put(ValueOperatorPlan.PROTECTED, ValueExpression.VERSION);
    when(f.builder.register()).thenReturn(Observation.empty());
    assertTrue(f.resolve().isEmpty());
    verify(f.scope).getObservation(any(Observation.class));
    verify(f.builder).register();
  }

  @Test void completeAffectedMeasurementSkipsRegistration() throws Exception {
    var f = new ResolutionFixture();
    assertEquals(51, f.resolve().graph().getEdge(f.model, f.elevation).observationId);
    verify(f.scope).getObservation(any(Observation.class));
    verify(f.scope, never()).observation(any());
  }

  @Test void passiveDependencyDoesNotRequestAnOwnerReceipt() throws Exception {
    var f = new ResolutionFixture();
    var local = f.occurrenceScope();
    when(f.expression.getAction()).thenReturn(Contextualizable.Action.DO);
    when(f.expression.getTargetId()).thenReturn(null);
    when(f.reasoner.affectedBy(f.elevation.getSemantics(), f.process.getSemantics())).thenReturn(false);
    when(local.observation(f.elevation)).thenReturn(f.builder);
    when(f.builder.register()).thenReturn(Observation.empty());
    assertTrue(f.resolve().isEmpty());
    verify(local).getObservation(any(Observation.class));
    verify(f.builder, never()).metadata(eq(ValueOperatorPlan.INPUT_REQUEST), any());
    verify(f.builder).register();
  }

  @Test void nullContextualizerResponseFailsResolutionWithoutThrowing() throws Exception {
    var f = new Fixture();
    when(f.scope.withResolutionConstraints(
            any(org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint[].class)))
        .thenReturn(f.scope);
    var runtime = mock(org.integratedmodelling.klab.api.services.RuntimeService.class);
    when(f.scope.getService(org.integratedmodelling.klab.api.services.RuntimeService.class))
        .thenReturn(runtime);
    when(runtime.resolveContextualizables(eq(f.model.getComputation()), eq(f.scope)))
        .thenReturn(null);
    f.model.setCoverage(org.integratedmodelling.klab.api.geometry.Geometry.UNIVERSAL);
    var scale =
        GeometryRepository.INSTANCE.scale(
            org.integratedmodelling.klab.api.geometry.Geometry.create(
                "T0(1){tstart=1388534400000,tend=1420070400000,ttype=PHYSICAL}"));
    var method =
        ResolutionCompiler.class.getDeclaredMethod(
            "resolve", Model.class,
            org.integratedmodelling.klab.api.knowledge.observation.scale.Scale.class,
            ResolutionGraph.class, ContextScope.class);
    method.setAccessible(true);

    var result =
        (ResolutionGraph)
            method.invoke(
                new ResolutionCompiler(mock(ResolverService.class)),
                f.model, scale, ResolutionGraph.create(f.scope), f.scope);

    assertTrue(result.isEmpty());
  }

  @Test void subjectEventAndFunctionalRelationshipAreHostsButStructuralRelationshipsAreNot() {
    var f = new Fixture();
    for (var host : List.of(observable("region", SemanticType.SUBJECT),
        observable("event", SemanticType.EVENT),
        observable("relationship", SemanticType.RELATIONSHIP, SemanticType.FUNCTIONAL))) {
      f.region.setObservable(host);
      when(f.reasoner.inherent(f.elevation)).thenReturn(host.getSemantics());
      assertDoesNotThrow(() -> ProcessModelBindings.analyze(f.model, f.scope));
    }
    f.region.setObservable(observable("relationship", SemanticType.RELATIONSHIP, SemanticType.STRUCTURAL));
    assertThrows(KlabValidationException.class, () -> ProcessModelBindings.analyze(f.model, f.scope));
    f.region.setObservable(f.process);
    assertThrows(KlabValidationException.class, () -> ProcessModelBindings.analyze(f.model, f.scope));
  }

  @Test void occurrenceInherencyWinsAndSurvivesTransport() {
    var f = new Fixture();
    when(f.reasoner.inherent(f.elevation)).thenReturn(f.process.getSemantics());
    when(f.reasoner.affectedBy(f.elevation.getSemantics(), f.process.getSemantics())).thenReturn(false);
    var plan = ProcessModelBindings.analyze(f.model, f.scope);
    assertEquals(ProcessPlan.Bearer.OCCURRENT, plan.binding("elevation").bearer());
    assertEquals(plan, Utils.Json.parseObject(Utils.Json.asString(plan), ProcessPlan.class));
    assertThrows(IllegalArgumentException.class,
        () -> new ProcessPlan(2, 100, "old", plan.bindings(), plan.obligations()));
  }

  @Test void occurrenceQualityQueriesTheOccurrenceScopeInsteadOfReusingTheContextQuality() throws Exception {
    var f = new ResolutionFixture();
    var local = f.occurrenceScope();
    var quality = new ObservationImpl(); quality.setId(101); quality.setObservable(f.elevation);
    quality.setGeometry(f.scale);
    when(local.getObservation(any(Observation.class))).thenReturn(quality);
    assertEquals(101, f.resolve().graph().getEdge(f.model, f.elevation).observationId);
    verify(local).getObservation(any(Observation.class));
    verify(f.scope, never()).getObservation(any(Observation.class));
  }

  @Test void contextAssignmentRequiresSemanticEffectAndKnownInherency() {
    var f = new Fixture();
    when(f.reasoner.affectedBy(f.elevation.getSemantics(), f.process.getSemantics())).thenReturn(false);
    assertThrows(KlabValidationException.class, () -> ProcessModelBindings.analyze(f.model, f.scope));
    when(f.reasoner.createdBy(f.elevation.getSemantics(), f.process.getSemantics())).thenReturn(true);
    assertEquals(ProcessPlan.Bearer.CONTEXT,
        ProcessModelBindings.analyze(f.model, f.scope).binding("elevation").bearer());
    when(f.reasoner.inherent(f.elevation)).thenReturn(null);
    assertThrows(KlabValidationException.class, () -> ProcessModelBindings.analyze(f.model, f.scope));
  }

  @Test void individualEventUsesTheSameBearerRule() {
    var f = new Fixture();
    var event = observable("flood", SemanticType.EVENT);
    when(f.reasoner.inherent(f.elevation)).thenReturn(event.getSemantics());
    assertEquals(ProcessPlan.Bearer.OCCURRENT,
        org.integratedmodelling.klab.runtime.language.OccurrentSemantics.bearer(
            f.elevation, event, f.region.getObservable(), f.reasoner));
    when(f.reasoner.inherent(f.elevation)).thenReturn(f.region.getObservable().getSemantics());
    assertThrows(KlabValidationException.class,
        () -> org.integratedmodelling.klab.runtime.language.OccurrentSemantics.bearer(
            f.elevation, event, f.region.getObservable(), f.reasoner));
    when(f.reasoner.affectedBy(f.elevation.getSemantics(), event.getSemantics())).thenReturn(true);
    assertEquals(ProcessPlan.Bearer.CONTEXT,
        org.integratedmodelling.klab.runtime.language.OccurrentSemantics.bearer(
            f.elevation, event, f.region.getObservable(), f.reasoner));
  }

  @Test void implicitUnknownAmbiguousNonqualityAndIncompatibleAssignmentsAreRejected() {
    var f = new Fixture();
    for (String target : new String[] {null, "", "erosion", "missing"}) {
      when(f.expression.getTargetId()).thenReturn(target);
      assertThrows(KlabValidationException.class, () -> ProcessModelBindings.analyze(f.model, f.scope));
    }
    when(f.expression.getTargetId()).thenReturn("elevation");
    f.model.getObservables().add(f.elevation);
    assertThrows(KlabValidationException.class, () -> ProcessModelBindings.analyze(f.model, f.scope));
    f.model.getObservables().removeLast();
    var otherBearer = observable("other", SemanticType.SUBJECT);
    when(f.reasoner.inherent(f.elevation)).thenReturn(otherBearer.getSemantics());
    assertThrows(KlabValidationException.class, () -> ProcessModelBindings.analyze(f.model, f.scope));
    when(f.reasoner.is(f.region.getObservable().getSemantics(), otherBearer.getSemantics())).thenReturn(true);
    assertDoesNotThrow(() -> ProcessModelBindings.analyze(f.model, f.scope));
    f.model.getDependencies().clear();
    f.model.getDependencies().add(observable("elevation", SemanticType.SUBJECT));
    assertThrows(KlabValidationException.class, () -> ProcessModelBindings.analyze(f.model, f.scope));
  }
  @Test void assignmentUsesItsOwnModelLocalAlias() {
    var f = new Fixture();
    for (var alias : List.of("elevation", "height")) {
      f.elevation.setStatedName(alias);
      when(f.expression.getTargetId()).thenReturn(alias);
      var plan = ProcessModelBindings.analyze(f.model, f.scope);
      assertEquals(ProcessPlan.Effect.AFFECTED, plan.binding(alias).effect());
      assertEquals(f.elevation.getSemantics(), plan.binding(alias).observable().getSemantics());
      when(f.expression.getTargetId()).thenReturn("otherModelAlias");
      assertThrows(KlabValidationException.class, () -> ProcessModelBindings.analyze(f.model, f.scope));
    }
  }}


