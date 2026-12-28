package org.integratedmodelling.klab.services.resolver;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.EnumSet;
import java.util.List;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ModelCandidateSources;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.knowledge.CollectiveSelectionBinding;
import org.integratedmodelling.klab.api.knowledge.DistributedQualityBinding;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.resolver.objects.ObservationStrategyImpl;
import org.integratedmodelling.klab.api.knowledge.ObservationStrategy;
import org.integratedmodelling.klab.api.knowledge.Model;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.utilities.Utils;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ResolutionCompilerQueryTest {
  @Test void onlyMemberDiscoveryForTheActiveNativeSelectionSendsVisibility() throws Exception {
    var scope = mock(ContextScope.class);
    var scale = GeometryRepository.INSTANCE.scale(Geometry.create("T0(1){tend=10,tstart=0,ttype=PHYSICAL}"));
    var members = new ConceptImpl();
    members.setType(EnumSet.of(SemanticType.SUBJECT, SemanticType.COUNTABLE, SemanticType.OBSERVABLE));
    members.setCollective(true);
    members.setUrn("each test:Stream");
    var nativeMembers = ObservableImpl.promote(members, null);
    var selection = new CollectiveSelectionBinding("each test:Freshwater test:Stream",
        nativeMembers.getUrn(), List.of("test:Freshwater"), List.of("test:Salinity"),
        List.of("test:Salinity of each test:Stream"), "reasoner", 1, scale.encode(),
        null, null, "selection", null, null);
    var root = observation(nativeMembers, -12, scale);
    var builder = mock(Observation.Builder.class, org.mockito.Mockito.RETURNS_SELF);
    when(scope.observation(nativeMembers)).thenReturn(builder);
    when(builder.submit()).thenReturn(java.util.concurrent.CompletableFuture.completedFuture(null));
    var compiler = new ResolutionCompiler(mock(ResolverService.class));
    var request = ResolutionCompiler.class.getDeclaredField("rootRequest");
    request.setAccessible(true);
    request.set(compiler, root);
    var active = ResolutionCompiler.class.getDeclaredField("activeSelectionQuery");
    active.setAccessible(true);
    active.set(compiler, selection);
    compiler.query(nativeMembers, scale, scope);
    verify(builder).metadata(eq(CollectiveSelectionBinding.DATA_KEY), any());
    verify(builder, never()).metadata(eq(ValueOperatorPlan.INPUT_REQUEST), any());
    verify(scope, never()).getResolutionConstraints();

    root.getMetadata().put(ValueOperatorPlan.INPUT_REQUEST, true);
    active.set(compiler, null);
    compiler.query(nativeMembers, scale, scope);
    verify(scope, never()).getResolutionConstraints();

    active.set(compiler, selection);
    var invocation = mock(ContextScope.class);
    var visibility = List.of(
        ResolutionConstraint.of(ResolutionConstraint.Type.ResolutionNamespace, "staging.native"),
        ResolutionConstraint.of(ResolutionConstraint.Type.ResolutionProject, "staging"));
    when(scope.getResolutionConstraints()).thenReturn(visibility);
    when(invocation.getResolutionConstraints()).thenReturn(visibility);
    compiler.query(nativeMembers, scale, scope);
    verify(scope).getResolutionConstraints();
    verify(builder).metadata(ValueOperatorPlan.INPUT_REQUEST,
        org.integratedmodelling.klab.runtime.ValueResultReuse.visibility(invocation));
    verify(builder, times(3)).submit();
  }

  private static ObservableImpl height(int factor) {
    var concept = new ConceptImpl();
    concept.setName("Height");
    concept.setUrn("test:Height");
    concept.setReferenceName("test_height");
    concept.getType().add(SemanticType.QUALITY);
    var result = ObservableImpl.promote(concept, null);
    if (factor != 0) {
      String literal = Integer.toString(factor);
      result.applyValueExpression(new ValueExpression(ValueExpression.VERSION, "test:Height times " + literal,
          List.of(new ValueExpression.Operation("semantics", 0, ValueOperator.TIMES,
              new ValueExpression.Operand(ValueExpression.Kind.NUMBER, literal, literal, null, null),
              -1, 0))));
    }
    return result;
  }

  private static ObservationImpl observation(Observable observable, long id, Geometry support) {
    var result = new ObservationImpl();
    result.setObservable(observable);
    result.setId(id);
    result.setUrn("test:observation" + id);
    result.setGeometry(support);
    result.setResolvedCoverage(id > 0 ? 1 : 0);
    return result;
  }

  @Test void plainAndDerivedResultsDoNotAliasInEitherDirection() {
    var scope = mock(ContextScope.class);
    var scale = GeometryRepository.INSTANCE.scale(Geometry.create("T0(1){tend=10,tstart=0,ttype=PHYSICAL}"));
    var compiler = new ResolutionCompiler(mock(ResolverService.class));
    var requested = height(2);
    var plain = height(0);
    var exact = observation(requested, 52, scale);
    when(scope.getObservation(any(Observation.class))).thenReturn(
        observation(plain, 51, scale), observation(height(3), 53, scale), exact, exact);
    assertNull(compiler.query(requested, scale, scope).reference());
    assertNull(compiler.query(requested, scale, scope).reference());
    assertNull(compiler.query(plain, scale, scope).reference());
    // Equal syntax without a committed source receipt is insufficient outside the owning twin.
    assertNull(compiler.query(requested, scale, scope).reference());
    exact.getMetadata().put(ValueOperatorPlan.RATE_KEY, "different valuation");
    assertNull(compiler.query(requested, scale, scope).reference());
  }

  private enum Supplier { STORED_BASE, BASE_MODEL, EXACT_MODEL }

  @Test void namedDependencyFallsBackToOneReadOnlySource() { resolveHeight(Supplier.STORED_BASE); }
  @Test void exactModelIsPreferredAndSkipsTheBase() { resolveHeight(Supplier.EXACT_MODEL); }
  @Test void unresolvedBaseIsSuppliedByItsOwnModel() { resolveHeight(Supplier.BASE_MODEL); }

  private static ObservationStrategy directProvider(Observable requested) {
    var direct = new ObservationStrategyImpl();
    direct.setUrn("test:provider:" + requested.getUrn());
    var operation = new ObservationStrategyImpl.OperationImpl();
    operation.setType(ObservationStrategy.Operation.Type.OBSERVE);
    operation.setObservable(requested);
    direct.getOperations().add(operation);
    return direct;
  }

  private void resolveHeight(Supplier provider) {
    var scope = mock(ContextScope.class);
    when(scope.withResolutionConstraints(any(
        org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint[].class))).thenReturn(scope);
    var reasoner = mock(Reasoner.class);
    semanticSnapshot(scope, reasoner);
    var state = org.integratedmodelling.klab.api.collections.Parameters.<String>create();
    state.put("__RESOLUTION_GRAPH__", ResolutionGraph.create(scope));
    when(scope.getData()).thenReturn(state);
    var scale = GeometryRepository.INSTANCE.scale(Geometry.create("T0(1){tend=10,tstart=0,ttype=PHYSICAL}"));
    var requested = height(2);
    requested.setStatedName("doubled");
    var target = observation(requested, -12, scale);
    var base = height(0);
    when(reasoner.computeObservationStrategies(target, scope)).thenReturn(List.of(directProvider(requested)));
    if (provider == Supplier.BASE_MODEL) {
      var pending = observation(base, -13, scale);
      var builder = mock(Observation.Builder.class);
      when(scope.observation(base)).thenReturn(builder);
      when(builder.geometry(any())).thenReturn(builder);
      when(builder.register()).thenReturn(pending);
      when(reasoner.computeObservationStrategies(pending, scope)).thenReturn(List.of(directProvider(base)));
    } else {
      when(scope.getObservation(any(Observation.class))).thenReturn(observation(base, 51, scale));
    }
    var compiler = org.mockito.Mockito.spy(new ResolutionCompiler(mock(ResolverService.class)));
    var model = mock(Model.class);
    when(model.getUrn()).thenReturn("test:doubled");
    when(model.getNamespace()).thenReturn("test");
    when(model.getCoverage()).thenReturn(scale);
    when(model.getObservables()).thenReturn(List.of(provider == Supplier.BASE_MODEL ? base : requested));
    when(model.getComputation()).thenReturn(List.of(mock(
        org.integratedmodelling.klab.api.lang.Contextualizable.class)));
    org.mockito.Mockito.doReturn(List.of(model)).when(compiler).queryModels(base, null, scope, scale);
    org.mockito.Mockito.doReturn(provider == Supplier.EXACT_MODEL ? List.of(model) : List.of()).when(compiler)
        .queryModels(requested, null, scope, scale);
    org.mockito.Mockito.doReturn(admission(model)).when(compiler).admissionReceipt(model);
    var runtime = mock(org.integratedmodelling.klab.api.services.RuntimeService.class);
    when(scope.getService(org.integratedmodelling.klab.api.services.RuntimeService.class)).thenReturn(runtime);
    when(runtime.resolveContextualizables(model.getComputation(), scope))
        .thenReturn(new org.integratedmodelling.klab.api.services.resources.ResourceSet());
    var graph = compiler.resolve(target, scope);
    assertTrue(graph.getCoverage().isComplete());
    if (provider == Supplier.BASE_MODEL) {
      verify(scope).observation(base);
      verify(compiler).queryModels(base, null, scope, scale);
      assertTrue(graph.graph().containsVertex(model));
      assertEquals(1, graph.graph().edgeSet().stream().filter(edge -> edge.valuePlan != null).count());
      return;
    }
    verify(scope, never()).observation(any());
    if (provider == Supplier.EXACT_MODEL) {
      assertTrue(graph.graph().containsVertex(model));
      assertTrue(graph.graph().edgeSet().stream().noneMatch(edge -> edge.valuePlan != null));
      verify(scope).getObservation(any(Observation.class));
    } else {
      verify(scope, org.mockito.Mockito.times(2)).getObservation(any(Observation.class));
      var actuators = new DataflowCompiler(target, graph, scope)
          .compileObservation(target, scale, null, requested.getStatedName());
      assertEquals(1, actuators.size());
      var transform = actuators.getFirst();
      assertEquals("doubled", transform.getName());
      var plan = Utils.Json.parseObject(transform.getData().get(ValueOperatorPlan.DATA_KEY).toString(),
          ValueOperatorPlan.class);
      assertEquals(requested.getValueExpression(), plan.expression());
      assertEquals("test:Height", plan.input().observable());
      assertEquals(1, transform.getChildren().size());
      var child = transform.getChildren().getFirst();
      assertEquals(ValueOperatorPlan.INPUT, child.getName());
      assertEquals(Actuator.Type.REFERENCE, child.getActuatorType());
      assertEquals(51, child.getId());
    }
  }

  private static final String BUILDING = "presence of infrastructure:Building";
  private static final String FLOOD = "probability of earth:Flood";
  private static final String GRID = "T0(1){tstart=0,tend=10,ttype=PHYSICAL}"
      + "S2(5,4){proj=EPSG:4326,shape=EPSG:4326 POLYGON ((0 0&comma;0 4&comma;5 4&comma;5 0&comma;0 0))}";

  private static ObservableImpl quality(String name, SemanticType type) {
    var concept = new ConceptImpl();
    concept.setName(name);
    concept.setUrn(name);
    concept.setReferenceName(name.replace(' ', '_'));
    concept.getType().addAll(List.of(SemanticType.QUALITY, type));
    return ObservableImpl.promote(concept, null);
  }

  private static final String AREA = "hydrology:CatchmentArea";
  private static final String CATCHMENT = "hydrology:SurfaceCatchment";
  private static final String DISTRIBUTED = AREA + " of each earth:Freshwater " + CATCHMENT;

  private static ConceptImpl bearer(String urn) {
    var result = new ConceptImpl();
    result.setUrn(urn);
    result.setType(EnumSet.of(SemanticType.SUBJECT, SemanticType.COUNTABLE));
    return result;
  }

  private static Model measurement(Observable... outputs) {
    var model = mock(Model.class);
    var metadata = Metadata.create();
    metadata.put(ModelCandidateSources.SOURCE, "source");
    when(model.getMetadata()).thenReturn(metadata);
    when(model.getNamespace()).thenReturn("measurements");
    when(model.getObservables()).thenReturn(List.of(outputs));
    return model;
  }

  /** Exercise real catalog filtering and stop at admission, before preparing any prerequisites. */
  private static ResolutionCompiler measurementCandidates(ContextScope scope, List<Model> candidates) {
    var resources = mock(ResourcesService.class);
    when(scope.getService(ResourcesService.class)).thenReturn(resources);
    when(resources.query(any(), eq(KlabAsset.KnowledgeClass.MODEL), eq(ResourceSet.class), same(scope)))
        .thenReturn(List.of(ResourceSet.empty()));
    var resolver = mock(ResolverService.class);
    when(resolver.ingestResources(any(), same(scope), eq(Model.class), eq(true))).thenReturn(candidates);
    var compiler = org.mockito.Mockito.spy(new ResolutionCompiler(resolver, true, true));
    doReturn(false).when(compiler).prepareCandidate(any(), any(), same(scope));
    return compiler;
  }

  @Test void directDistributionChecksOnlyTheWholeDeclarationBeforeAdmission() {
    var scope = mock(ContextScope.class);
    when(scope.withResolutionConstraints(any(ResolutionConstraint[].class))).thenReturn(scope);
    var reasoner = mock(Reasoner.class);
    semanticSnapshot(scope, reasoner);
    var state = org.integratedmodelling.klab.api.collections.Parameters.<String>create();
    state.put("__RESOLUTION_GRAPH__", ResolutionGraph.create(scope));
    when(scope.getData()).thenReturn(state);
    var scale = GeometryRepository.INSTANCE.scale(Geometry.create("T0(1){tend=10,tstart=0,ttype=PHYSICAL}"));
    var requested = quality(DISTRIBUTED, SemanticType.AREA);
    var target = observation(requested, -12, scale);
    var direct = (ObservationStrategyImpl) directProvider(requested);
    direct.setUrn(DistributedQualityBinding.DIRECT_PROVIDER);
    when(reasoner.computeObservationStrategies(target, scope)).thenReturn(List.of(direct));
    var exact = measurement(quality(DISTRIBUTED, SemanticType.AREA));
    var plain = measurement(quality(AREA, SemanticType.AREA));
    var unqualified = measurement(quality(AREA + " of each " + CATCHMENT, SemanticType.AREA));
    var subjective = measurement(quality(DISTRIBUTED, SemanticType.SUBJECTIVE));
    var learned = measurement(quality(DISTRIBUTED, SemanticType.AREA));
    when(learned.isLearningModel()).thenReturn(true);
    var compiler = measurementCandidates(scope, List.of(plain, unqualified, exact, subjective, learned));

    assertTrue(compiler.resolve(target, scope).isEmpty());
    verify(compiler).prepareCandidate(exact, requested, scope);
    verify(compiler).prepareCandidate(any(), any(), same(scope));
    verify(reasoner, never()).matchingCandidateOutputs(any(), any());
    verify(reasoner, never()).matchingResolutionHeads(any(), any());
    verify(reasoner, never()).coreObservable(any());
    verify(reasoner, never()).inherent(any());
    verify(reasoner, never()).is(any(), any());
  }

  @Test void explicitMeasurementOnlyReachesAdmissionInItsOwnSingularBearer() {
    var scope = mock(ContextScope.class);
    var reasoner = mock(Reasoner.class);
    semanticSnapshot(scope, reasoner);
    var scale = GeometryRepository.INSTANCE.scale(Geometry.create("T0(1){tend=10,tstart=0,ttype=PHYSICAL}"));
    var requested = quality(AREA, SemanticType.AREA);
    var nativeOutput = quality(AREA + " of " + CATCHMENT, SemanticType.AREA);
    var nativeModel = measurement(nativeOutput);
    var compiler = measurementCandidates(scope, List.of(nativeModel));
    var catchment = bearer(CATCHMENT);
    var region = bearer("earth:Region");
    // The ordinary head index has no match for the explicit declaration.
    when(reasoner.matchingCandidateOutputs(any(), any())).thenReturn(java.util.Set.of());
    for (var context : List.of(region, catchment.collective(), catchment)) {
      when(scope.getContextObservation()).thenReturn(observation(ObservableImpl.promote(context, null), 50, scale));
      assertTrue(compiler.queryModels(requested, context, scope, scale).isEmpty());
      verify(compiler, times(context == catchment ? 1 : 0))
          .prepareCandidate(nativeModel, requested, scope);
    }
    verify(reasoner, times(3)).matchingCandidateOutputs(
        requested.asConcept(), List.of(List.of(nativeOutput.asConcept())));
    verify(reasoner, never()).inherent(any());
    verify(reasoner, never()).is(any(), any());
  }

  @Test void classifiedBearerRequiresOneNativeProofAcrossAllModelsAndPorts() {
    var requested = quality(AREA, SemanticType.AREA);
    var nativeOutput = quality(AREA + " of " + CATCHMENT, SemanticType.AREA);
    var other = quality(AREA + " of earth:Region", SemanticType.AREA);
    var nativeBearer = bearer(CATCHMENT);
    var classified = bearer("earth:Freshwater " + CATCHMENT);
    var region = bearer("earth:Freshwater earth:Region");
    var scale = GeometryRepository.INSTANCE.scale(Geometry.create("T0(1){tend=10,tstart=0,ttype=PHYSICAL}"));
    for (var context : List.of(classified, region)) {
      var scope = mock(ContextScope.class);
      var reasoner = mock(Reasoner.class);
      semanticSnapshot(scope, reasoner);
      when(scope.getContextObservation()).thenReturn(observation(ObservableImpl.promote(context, null), 50, scale));
      when(reasoner.matchingCandidateOutputs(any(), any())).thenReturn(java.util.Set.of());
      when(reasoner.inherent(requested)).thenReturn(nativeBearer);
      when(reasoner.is(classified, nativeBearer)).thenReturn(true);
      var first = measurement(other, nativeOutput);
      var second = measurement(nativeOutput, other);
      var unrelated = measurement(other);
      var compiler = measurementCandidates(scope, List.of(first, unrelated, second));

      assertTrue(compiler.queryModels(requested, context, scope, scale).isEmpty());
      verify(reasoner).matchingCandidateOutputs(any(), any());
      verify(reasoner).inherent(requested);
      verify(reasoner).inherent(any());
      verify(reasoner).is(context, nativeBearer);
      verify(reasoner).is(any(), any());
      verify(compiler, never()).prepareCandidate(unrelated, requested, scope);
      verify(compiler, times(context == classified ? 1 : 0)).prepareCandidate(first, requested, scope);
      verify(compiler, times(context == classified ? 1 : 0)).prepareCandidate(second, requested, scope);
    }
  }

  @Test void classifiedContextAloneDoesNotTriggerNativeProof() {
    var scope = mock(ContextScope.class);
    var reasoner = mock(Reasoner.class);
    semanticSnapshot(scope, reasoner);
    var context = bearer("earth:Freshwater " + CATCHMENT);
    var scale = GeometryRepository.INSTANCE.scale(Geometry.create("T0(1){tend=10,tstart=0,ttype=PHYSICAL}"));
    when(scope.getContextObservation()).thenReturn(observation(ObservableImpl.promote(context, null), 50, scale));
    when(reasoner.matchingCandidateOutputs(any(), any())).thenReturn(java.util.Set.of());
    var plain = quality(AREA, SemanticType.AREA);
    var other = quality("geography:Elevation of " + CATCHMENT, SemanticType.LENGTH);
    var compiler = measurementCandidates(scope, List.of(measurement(plain, other)));
    for (var requested : List.of(plain, quality(DISTRIBUTED, SemanticType.AREA), height(2))) {
      assertTrue(compiler.queryModels(requested, context, scope, scale).isEmpty());
    }
    verify(compiler, never()).prepareCandidate(any(), any(), same(scope));
    verify(reasoner, never()).inherent(any());
    verify(reasoner, never()).is(any(), any());
  }

  private static ValueExpression.Operation threshold(String owner) {
    return new ValueExpression.Operation(owner, 0, ValueOperator.GREATER,
        new ValueExpression.Operand(ValueExpression.Kind.NUMBER, "0.7", "0.7", null, null), -1, 0);
  }

  private static ObservableImpl conditional(ObservableImpl observable, ValueOperator operator) {
    var test = new ValueExpression.Operation("semantics", 0, operator,
        new ValueExpression.Operand(ValueExpression.Kind.OBSERVABLE, FLOOD + " > 0.7", null, null, null), -1, 0);
    observable.applyValueExpression(new ValueExpression(ValueExpression.VERSION,
        observable.getUrn() + " " + operator.declaration + " " + test.operand().source(),
        List.of(test, threshold(test.operandOwner()))));
    return observable;
  }

  private static class FloodFixture {
    final ContextScope scope = mock(ContextScope.class);
    final Reasoner reasoner = mock(Reasoner.class);
    final ResolutionCompiler compiler = org.mockito.Mockito.spy(new ResolutionCompiler(mock(ResolverService.class)));
    final org.integratedmodelling.klab.api.knowledge.observation.scale.Scale scale =
        GeometryRepository.INSTANCE.scale(Geometry.create(GRID));
    final ObservableImpl requested = conditional(quality(BUILDING, SemanticType.PRESENCE), ValueOperator.WHERE);
    final ObservationImpl target = observation(requested, -12, scale);
    final ObservationImpl presence = observation(quality(BUILDING, SemanticType.PRESENCE), 50, scale);
    final ObservationImpl flood = observation(quality(FLOOD, SemanticType.PROBABILITY), 51, scale);
    final ObservableImpl condition = quality(FLOOD, SemanticType.PROBABILITY);

    FloodFixture() {
      condition.applyValueExpression(new ValueExpression(ValueExpression.VERSION, FLOOD + " > 0.7", List.of(threshold("semantics"))));
      when(scope.withResolutionConstraints(any(
          org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint[].class))).thenReturn(scope);
      semanticSnapshot(scope, reasoner);
      var state = org.integratedmodelling.klab.api.collections.Parameters.<String>create();
      state.put("__RESOLUTION_GRAPH__", ResolutionGraph.create(scope));
      when(scope.getData()).thenReturn(state);
      when(reasoner.resolveObservable(condition.getUrn())).thenReturn(condition);
      when(reasoner.computeObservationStrategies(target, scope)).thenReturn(List.of(directProvider(requested)));
      org.mockito.Mockito.doReturn(List.of()).when(compiler).queryModels(requested, null, scope, scale);
      when(scope.getObservation(any(Observation.class))).thenAnswer(call -> {
        var query = call.getArgument(0, Observation.class).getObservable();
        return switch (query.getUrn()) {
          case BUILDING -> presence;
          case FLOOD -> flood;
          default -> null;
        };
      });
    }
  }

  @Test void buildingWhereFloodResolvesTwoNamedReadOnlyFieldsOnTheSameSupport() {
    var f = new FloodFixture();
    var graph = f.compiler.resolve(f.target, f.scope);
    assertTrue(graph.getCoverage().isComplete());
    var actuator = new DataflowCompiler(f.target, graph, f.scope)
        .compileObservation(f.target, f.scale, null, "exposed").getFirst();
    var plan = Utils.Json.parseObject(actuator.getData().get(ValueOperatorPlan.DATA_KEY).toString(),
        ValueOperatorPlan.class);
    assertEquals(f.requested.getValueExpression(), plan.expression());
    assertEquals(2, actuator.getChildren().size());
    assertEquals(BUILDING, plan.input().observable());
    assertEquals(FLOOD, plan.operands().getFirst().input().observable());
    assertEquals("semantics.valueOperators[0].operand.semantics", plan.operands().getFirst().owner());
    for (var child : actuator.getChildren()) {
      assertEquals(Actuator.Type.REFERENCE, child.getActuatorType());
      assertEquals(ValueOperatorPlan.INPUT.equals(child.getName()) ? 50 : 51, child.getId());
    }
    verify(f.reasoner).resolveObservable(FLOOD + " > 0.7");
    verify(f.scope, org.mockito.Mockito.times(3)).getObservation(any(Observation.class));
  }

  private static ObservableImpl groupedFlood(String key) {
    var requested = quality(FLOOD, SemanticType.PROBABILITY);
    requested.applyValueExpression(new ValueExpression(ValueExpression.VERSION, "(" + FLOOD + " by " + key + ") averaged",
        List.of(new ValueExpression.Operation("semantics", 0, ValueOperator.BY,
            new ValueExpression.Operand(ValueExpression.Kind.OBSERVABLE, key, null, null, null), -1, 0),
            new ValueExpression.Operation("semantics", 1, ValueOperator.AVERAGED,
            new ValueExpression.Operand(ValueExpression.Kind.NONE, null, null, null, null), -1, 0))));
    return requested;
  }

  @Test void groupedProbabilityUsesOneFieldAndOneBoundGroupingDomain() {
    for (boolean nativeMembers : List.of(false, true)) {
      var f = new FloodFixture();
      var region = observation(quality("earth:Region", SemanticType.SUBJECT), 11, f.scale);
      region.setEventTimestamps(List.of(0L));
      when(f.scope.getContextObservation()).thenReturn(region);
      String key = nativeMembers ? "infrastructure:Building" : "test:Class";
      var group = quality(key, nativeMembers ? SemanticType.SUBJECT : SemanticType.CLASS);
      when(f.reasoner.resolveObservable(key)).thenReturn(group);
      var requested = groupedFlood(key);
      var target = observation(requested, -19, f.scale);
      var transform = ResolutionGraph.create(f.scope).createChild(directProvider(requested), f.scale);
      var calls = new java.util.ArrayList<String>();
      var plan = new ValueOperandPlanner().plan(target, ObservableImpl.valueInput(requested), f.scale,
          transform, f.scope, false, field -> {
            calls.add(field.getUrn());
            return transform.createReference(field, observation(field, 40 + calls.size(), f.scale));
          });
      assertEquals(nativeMembers ? List.of(FLOOD) : List.of(FLOOD, key), calls);
      assertEquals(plan, Utils.Json.parseObject(Utils.Json.asString(plan), ValueOperatorPlan.class));
      verify(f.reasoner).resolveObservable(key);
      if (nativeMembers) {
        assertEquals("each " + key, plan.memberGroup().members());
        assertEquals(11, plan.memberGroup().container().contextId());
      } else {
        assertNull(plan.memberGroup());
        assertEquals(org.integratedmodelling.klab.api.knowledge.Artifact.Type.CONCEPT,
            plan.operands().getFirst().type());
      }
    }
  }

  @Test void groupingClassifierReadsOnePendingMeasurementThroughAReference() {
    var f = new FloodFixture();
    var group = quality("test:RiskClass", SemanticType.CLASS);
    var requested = groupedFlood(group.getUrn());
    var target = observation(requested, -19, f.scale);
    var classes = observation(group, -18, f.scale);
    var raw = observation(ObservableImpl.valueInput(requested), -17, f.scale);
    var named = quality(FLOOD, SemanticType.PROBABILITY);
    named.setStatedName("amount");
    when(f.reasoner.resolveObservable(group.getUrn())).thenReturn(group);
    var runtime = mock(org.integratedmodelling.klab.api.services.RuntimeService.class);
    when(f.scope.getService(org.integratedmodelling.klab.api.services.RuntimeService.class)).thenReturn(runtime);
    org.mockito.Mockito.doReturn(null).when(f.scope).getObservation(any(Observation.class));
    for (var field : List.of(target, raw, classes)) {
      var observable = field.getObservable();
      var builder = mock(Observation.Builder.class);
      when(f.scope.observation(observable)).thenReturn(builder);
      when(builder.geometry(any())).thenReturn(builder);
      when(builder.register()).thenReturn(field);
      when(f.reasoner.computeObservationStrategies(field, f.scope)).thenReturn(List.of(directProvider(observable)));
      if (field == target) {
        org.mockito.Mockito.doReturn(List.of()).when(f.compiler).queryModels(observable, null, f.scope, f.scale);
        continue;
      }
      var model = mock(Model.class);
      when(model.getUrn()).thenReturn(field == raw ? "test:risk" : "test:classifier");
      when(model.getNamespace()).thenReturn("test");
      when(model.getCoverage()).thenReturn(f.scale);
      when(model.getObservables()).thenReturn(List.of(observable));
      if (field == classes) when(model.getDependencies()).thenReturn(List.of(named));
      var literal = new org.integratedmodelling.common.lang.ContextualizableImpl();
      literal.setLiteral(0.71);
      when(model.getComputation()).thenReturn(List.of(literal));
      org.mockito.Mockito.doReturn(List.of(model)).when(f.compiler).queryModels(observable, null, f.scope, f.scale);
      org.mockito.Mockito.doReturn(admission(model)).when(f.compiler).admissionReceipt(model);
      when(runtime.resolveContextualizables(model.getComputation(), f.scope))
          .thenReturn(new org.integratedmodelling.klab.api.services.resources.ResourceSet());
    }
    var graph = f.compiler.resolve(target, f.scope);
    assertTrue(graph.getCoverage().isComplete(), () -> graph.getNotifications().toString());
    verify(f.scope).observation(raw.getObservable());
    verify(f.reasoner).computeObservationStrategies(raw, f.scope);
    assertEquals(2, graph.graph().incomingEdgesOf(raw).size());
    var children = new DataflowCompiler(target, graph, f.scope)
        .compileObservation(target, f.scale, null, null).getFirst().getChildren();
    var input = children.stream().filter(a -> ValueOperatorPlan.INPUT.equals(a.getName())).findFirst().orElseThrow();
    var reference = children.stream().filter(a -> "value_operand_0".equals(a.getName())).findFirst()
        .orElseThrow().getChildren().getFirst();
    assertEquals(Actuator.Type.OBSERVE, input.getActuatorType());
    assertEquals(Actuator.Type.REFERENCE, reference.getActuatorType());
    assertEquals("amount", reference.getName());
    assertEquals(input.getId(), reference.getId());
  }

  @Test void classifierCanOnlyShareItsOwnMeasurementOnTheOriginalSupport() {
    var f = new FloodFixture();
    var group = quality("test:RiskClass", SemanticType.CLASS);
    when(f.reasoner.resolveObservable(group.getUrn())).thenReturn(group);
    var requested = groupedFlood(group.getUrn());
    var input = ObservableImpl.valueInput(requested);
    var planner = new ValueOperandPlanner();
    var transform = ResolutionGraph.create(f.scope).createChild(directProvider(requested), f.scale);
    var producer = transform.createReference(input, f.flood);
    var namespace = ResolutionConstraint.Type.ResolutionNamespace;
    when(f.scope.getObserverId()).thenReturn(3L);
    var tx = mock(org.integratedmodelling.klab.api.digitaltwin.DigitalTwin.Transaction.class);
    when(f.scope.getCurrentTransaction()).thenReturn(tx);
    when(f.scope.getResolutionConstraints()).thenReturn(List.of(ResolutionConstraint.of(namespace, "test")));
    planner.plan(observation(requested, -19, f.scale), input, f.scale, transform, f.scope, false, field -> {
      if (field == input) return producer;
      when(f.scope.getResolutionConstraints()).thenReturn(List.of(ResolutionConstraint.of(namespace, "test")));
      assertEquals(producer, planner.groupingInput(input, f.scale, transform, f.scope));
      assertNull(planner.groupingInput(group, f.scale, transform, f.scope));
      var shorter = GeometryRepository.INSTANCE.scale(Geometry.create(GRID.replace("tend=10", "tend=5")));
      assertNull(planner.groupingInput(input, shorter, transform, f.scope));
      when(f.scope.getObserverId()).thenReturn(7L);
      assertNull(planner.groupingInput(input, f.scale, transform, f.scope));
      when(f.scope.getObserverId()).thenReturn(3L);
      when(f.scope.getCurrentTransaction()).thenReturn(null);
      assertNull(planner.groupingInput(input, f.scale, transform, f.scope));
      when(f.scope.getCurrentTransaction()).thenReturn(tx);
      when(tx.isFailed()).thenReturn(true);
      assertNull(planner.groupingInput(input, f.scale, transform, f.scope));
      when(tx.isFailed()).thenReturn(false);
      when(f.scope.getResolutionConstraints()).thenReturn(List.of(ResolutionConstraint.of(namespace, "other")));
      assertNull(planner.groupingInput(input, f.scale, transform, f.scope));
      when(f.scope.getResolutionConstraints()).thenReturn(List.of(ResolutionConstraint.of(namespace, "test")));
      assertEquals(producer, planner.groupingInput(input, f.scale, transform, f.scope));
      return transform.createReference(group, observation(group, 52, f.scale));
    });
    assertNull(planner.groupingInput(input, f.scale, transform, f.scope));
  }

  @Test void expensiveBuildingsResolveAMemberRequestAndOnlyFloodOnTheGrid() {
    var f = new FloodFixture();
    var region = observation(quality("earth:Region", SemanticType.SUBJECT), 11, f.scale);
    region.setEventTimestamps(List.of(0L));
    when(f.scope.getContextObservation()).thenReturn(region);
    var subject = quality("infrastructure:Building", SemanticType.SUBJECT).getSemantics();
    var members = ObservableImpl.promote(subject.collective(), null);
    when(f.reasoner.describedType(any())).thenReturn(subject);
    when(f.reasoner.resolveObservable("each infrastructure:Building")).thenReturn(members);
    String price = "economics:MarketValue";
    String amount = "2000000.EUR@2015";
    String comparison = price + " > " + amount;
    var whose = new ValueExpression.Operation("semantics.observable.observable", 0, ValueOperator.WHOSE,
        new ValueExpression.Operand(ValueExpression.Kind.OBSERVABLE, comparison, null, null, null), -1, 0);
    var money = new ValueExpression.Operand(ValueExpression.Kind.QUANTITY, amount, "2000000", null, "EUR@2015");
    var predicate = quality(price, SemanticType.MONETARY_VALUE);
    predicate.applyValueExpression(new ValueExpression(ValueExpression.VERSION, comparison, List.of(
        new ValueExpression.Operation("semantics", 0, ValueOperator.GREATER, money, -1, 0))));
    when(f.reasoner.resolveObservable(comparison)).thenReturn(predicate);
    var measured = quality(price, SemanticType.MONETARY_VALUE);
    measured.setCurrency(new org.integratedmodelling.klab.api.data.mediation.impl.CurrencyImpl("EUR@2015"));
    measured.setUrn(price + " in EUR@2015");
    when(f.reasoner.resolveObservable(measured.getUrn())).thenReturn(measured);
    var operations = new java.util.ArrayList<>(f.requested.getValueExpression().operations());
    operations.add(whose);
    operations.add(new ValueExpression.Operation(whose.operandOwner(), 0, ValueOperator.GREATER, money, -1, 0));
    var requested = quality(BUILDING, SemanticType.PRESENCE);
    requested.applyValueExpression(new ValueExpression(ValueExpression.VERSION,
        "presence of (infrastructure:Building whose " + comparison + ") where " + FLOOD + " > 0.7", operations));
    var target = observation(requested, -19, f.scale);
    when(f.reasoner.computeObservationStrategies(target, f.scope)).thenReturn(List.of(directProvider(requested)));
    org.mockito.Mockito.doReturn(List.of()).when(f.compiler).queryModels(
        requested, region.getObservable().getSemantics(), f.scope, f.scale);
    var graph = f.compiler.resolve(target, f.scope);
    assertTrue(graph.getCoverage().isComplete());
    var actuator = new DataflowCompiler(target, graph, f.scope)
        .compileObservation(target, f.scale, null, "exposed").getFirst();
    var plan = Utils.Json.parseObject(actuator.getData().get(ValueOperatorPlan.DATA_KEY).toString(),
        ValueOperatorPlan.class);
    assertEquals("each infrastructure:Building", plan.selection().members());
    assertEquals(measured.getUrn(), plan.selection().quality());
    assertEquals(11, plan.selection().container().contextId());
    assertEquals(money, plan.expression().memberTest().operand());
    assertEquals(1, actuator.getChildren().size());
    assertEquals(51, actuator.getChildren().getFirst().getId());
    assertEquals(FLOOD, plan.inputs().get("value_operand_0").observable());
    org.junit.jupiter.api.Assertions.assertFalse(ValueOperatorPlan.reusable(target, target));
    verify(f.reasoner).resolveObservable(measured.getUrn());
    verify(f.reasoner).resolveObservable(comparison);
    verify(f.reasoner).resolveObservable(FLOOD + " > 0.7");
  }

  @Test void maskResolutionIsSharedOnlyForTheSameModelSupportAndObserver() {
    var f = new FloodFixture();
    var planner = new ValueOperandPlanner();
    var model = ResolutionGraph.create(f.scope).createChild(mock(Model.class), f.scale);
    var calls = new java.util.HashMap<String, Integer>();
    var later = GeometryRepository.INSTANCE.scale(Geometry.create(GRID.replace("tend=10", "tend=20")));
    for (int attempt = 0; attempt < 4; attempt++) {
      var scale = attempt == 3 ? later : f.scale;
      when(f.scope.getObserverId()).thenReturn(attempt >= 2 ? 2L : 1L);
      var output = attempt == 1 ? conditional(height(0), ValueOperator.WHERE) : f.requested;
      var target = observation(output, -10 - attempt, scale);
      var parent = model.withScheduleRequest(null).createChild(target, scale);
      var transform = parent.createChild(directProvider(output), scale);
      var plan = planner.plan(target, ObservableImpl.valueInput(output), scale, transform, f.scope,
          false, field -> {
            calls.merge(field.getUrn(), 1, Integer::sum);
            return transform.createReference(field, observation(field, 40 + calls.size(), scale));
          });
      assertEquals(2, plan.inputs().size());
      assertEquals(attempt == 0 ? 1 : attempt, calls.get(FLOOD));
      assertEquals(2, transform.graph().outgoingEdgesOf(transform.target()).size());
    }
    verify(f.reasoner, org.mockito.Mockito.times(3)).resolveObservable(FLOOD + " > 0.7");
    assertEquals(3, calls.get(BUILDING));
    assertEquals(1, calls.get("test:Height"));
  }

  @Test void partialMissingAndMisalignedFloodCannotYieldUnmaskedPresence() {
    for (String issue : List.of("partial", "missing", "grid", "wrong operand")) {
      var f = new FloodFixture();
      var planner = new ValueOperandPlanner();
      var strategy = ResolutionGraph.create(f.scope).createChild(directProvider(f.requested), f.scale);
      if ("partial".equals(issue)) f.flood.setResolvedCoverage(.6);
      if ("grid".equals(issue)) f.flood.setGeometry(Geometry.create(GRID.replace("5,4", "10,8")));
      if ("wrong operand".equals(issue))
        when(f.reasoner.resolveObservable(f.condition.getUrn())).thenReturn(height(2));
      var error = org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class, () ->
          planner.plan(f.target, f.presence.getObservable(), f.scale, strategy, f.scope, false, field -> {
            if (BUILDING.equals(field.getUrn())) return strategy.createReference(field, f.presence);
            return "missing".equals(issue) ? ResolutionGraph.empty() : strategy.createReference(field, f.flood);
          }), issue);
      assertTrue(error.getMessage().contains("semantics.valueOperators[0]"), issue + " " + error);
    }
  }

  @Test void spatialAndTemporalConditionsRequireTheirOwnSupportAndAnActualTest() {
    var where = conditional(height(0), ValueOperator.WHERE).getValueExpression();
    var when = conditional(height(0), ValueOperator.WHEN).getValueExpression();
    var space = Geometry.create(GRID.substring(GRID.indexOf("S2")));
    var time = Geometry.create(GRID.substring(0, GRID.indexOf("S2")));
    org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () ->
        org.integratedmodelling.klab.runtime.storage.StorageReads.requireValueSupport(when, space));
    org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () ->
        org.integratedmodelling.klab.runtime.storage.StorageReads.requireValueSupport(where, time));
    var untested = new ValueExpression(ValueExpression.VERSION, "test:Height where " + FLOOD, List.of(
        new ValueExpression.Operation("semantics", 0, ValueOperator.WHERE,
            new ValueExpression.Operand(ValueExpression.Kind.OBSERVABLE, FLOOD, null, null, null), -1, 0)));
    org.junit.jupiter.api.Assertions.assertThrows(
        org.integratedmodelling.klab.api.exceptions.KlabValidationException.class, () ->
        org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard.requireOperand(untested,
            untested.operations().getFirst(), org.integratedmodelling.klab.api.knowledge.Artifact.Type.NUMBER));
  }

  @Test void cancelledResolutionStartsNoFurtherInputsAndBudgetIsBounded() {
    var f = new FloodFixture();
    var planner = new ValueOperandPlanner();
    var strategy = ResolutionGraph.create(f.scope).createChild(directProvider(f.requested), f.scale);
    var reads = new java.util.ArrayList<String>();
    org.junit.jupiter.api.Assertions.assertThrows(java.util.concurrent.CancellationException.class, () ->
        planner.plan(f.target, f.presence.getObservable(), f.scale, strategy, f.scope, false, field -> {
          reads.add(field.getUrn());
          when(f.scope.isInterrupted()).thenReturn(true);
          return strategy.createReference(field, f.presence);
        }));
    assertEquals(List.of(BUILDING), reads);
    when(f.scope.isInterrupted()).thenReturn(false);
    for (int i = 0; i < 256; i++) planner.enter(f.scope, FLOOD);
    org.junit.jupiter.api.Assertions.assertThrows(
        org.integratedmodelling.klab.api.exceptions.KlabValidationException.class,
        () -> planner.enter(f.scope, FLOOD));
  }

  @Test void floodModelDependingOnItsMaskedParentFailsWithTheDependencyPath() {
    var f = new FloodFixture();
    var pending = observation(f.flood.getObservable(), -13, f.scale);
    var builder = mock(Observation.Builder.class);
    when(f.scope.observation(pending.getObservable())).thenReturn(builder);
    when(builder.geometry(any())).thenReturn(builder);
    when(builder.register()).thenReturn(pending);
    org.mockito.Mockito.doAnswer(call -> BUILDING.equals(
        call.getArgument(0, Observation.class).getObservable().getUrn()) ? f.presence : null)
        .when(f.scope).getObservation(any(Observation.class));
    when(f.reasoner.computeObservationStrategies(pending, f.scope)).thenReturn(
        List.of(directProvider(pending.getObservable())));
    var model = mock(Model.class);
    when(model.getUrn()).thenReturn("test:flood");
    when(model.getNamespace()).thenReturn("test");
    when(model.getCoverage()).thenReturn(f.scale);
    when(model.getObservables()).thenReturn(List.of(pending.getObservable()));
    when(model.getDependencies()).thenReturn(List.of(f.requested));
    when(model.getComputation()).thenReturn(List.of(mock(
        org.integratedmodelling.klab.api.lang.Contextualizable.class)));
    org.mockito.Mockito.doReturn(List.of(model)).when(f.compiler)
        .queryModels(pending.getObservable(), null, f.scope, f.scale);
    org.mockito.Mockito.doReturn(admission(model)).when(f.compiler).admissionReceipt(model);
    var runtime = mock(org.integratedmodelling.klab.api.services.RuntimeService.class);
    when(f.scope.getService(org.integratedmodelling.klab.api.services.RuntimeService.class)).thenReturn(runtime);
    when(runtime.resolveContextualizables(model.getComputation(), f.scope))
        .thenReturn(new org.integratedmodelling.klab.api.services.resources.ResourceSet());
    var graph = f.compiler.resolve(f.target, f.scope);
    assertTrue(graph.isEmpty());
    assertTrue(graph.getNotifications().stream().anyMatch(n -> n.getMessage().toString()
        .contains("Cyclic value dependency")), () -> graph.getNotifications().toString());
    verify(f.scope, never()).observation(f.requested);
  }

  @Test void siblingsInOneModelCompileOneFloodProducerAndAReference() {
    var f = new FloodFixture();
    f.requested.setStatedName("affected");
    var other = conditional(height(0), ValueOperator.WHERE);
    other.setStatedName("height");
    var first = f.target;
    var second = observation(other, -13, f.scale);
    var rawRisk = observation(f.flood.getObservable(), -14, f.scale);
    var plainHeight = observation(height(0), 55, f.scale);
    var top = observation(quality("test:Exposure", SemanticType.PROBABILITY), -11, f.scale);
    var runtime = mock(org.integratedmodelling.klab.api.services.RuntimeService.class);
    when(f.scope.getService(org.integratedmodelling.klab.api.services.RuntimeService.class)).thenReturn(runtime);
    org.mockito.Mockito.doAnswer(call -> switch (call.getArgument(0, Observation.class).getObservable().getUrn()) {
      case BUILDING -> f.presence;
      case "test:Height" -> plainHeight;
      default -> null;
    }).when(f.scope).getObservation(any(Observation.class));
    for (var field : List.of(first, second, rawRisk, top)) {
      var observable = field.getObservable();
      var builder = mock(Observation.Builder.class);
      when(f.scope.observation(observable)).thenReturn(builder);
      when(builder.geometry(any())).thenReturn(builder);
      when(builder.register()).thenReturn(field);
      when(f.reasoner.computeObservationStrategies(field, f.scope)).thenReturn(List.of(directProvider(observable)));
      if (field == first || field == second) {
        org.mockito.Mockito.doReturn(List.of()).when(f.compiler).queryModels(observable, null, f.scope, f.scale);
        continue;
      }
      var model = mock(Model.class);
      when(model.getUrn()).thenReturn(field == top ? "test:parent" : "test:probability");
      when(model.getNamespace()).thenReturn("test");
      when(model.getCoverage()).thenReturn(f.scale);
      when(model.getObservables()).thenReturn(List.of(observable));
      if (field == top) when(model.getDependencies()).thenReturn(List.of(f.requested, other));
      var literal = new org.integratedmodelling.common.lang.ContextualizableImpl();
      literal.setLiteral(0.71);
      when(model.getComputation()).thenReturn(List.of(literal));
      org.mockito.Mockito.doReturn(List.of(model)).when(f.compiler).queryModels(observable, null, f.scope, f.scale);
      org.mockito.Mockito.doReturn(admission(model)).when(f.compiler).admissionReceipt(model);
      when(runtime.resolveContextualizables(model.getComputation(), f.scope))
          .thenReturn(new org.integratedmodelling.klab.api.services.resources.ResourceSet());
    }
    var graph = f.compiler.resolve(top, f.scope);
    assertTrue(graph.getCoverage().isComplete(), () -> graph.getNotifications().toString());
    verify(f.reasoner).resolveObservable(f.condition.getUrn());
    verify(f.scope).observation(rawRisk.getObservable());
    verify(f.reasoner).computeObservationStrategies(rawRisk, f.scope);
    assertEquals(2, graph.graph().incomingEdgesOf(rawRisk).size());
    var dataflow = new DataflowCompiler(top, graph, f.scope);
    var producer = dataflow.compileObservation(first, f.scale, null, "affected").getFirst().getChildren()
        .stream().filter(a -> "value_operand_0".equals(a.getName())).findFirst().orElseThrow();
    var reference = dataflow.compileObservation(second, f.scale, null, "height").getFirst().getChildren()
        .stream().filter(a -> "value_operand_0".equals(a.getName())).findFirst().orElseThrow();
    assertEquals(Actuator.Type.OBSERVE, producer.getActuatorType());
    assertEquals(Actuator.Type.REFERENCE, reference.getActuatorType());
    assertEquals(producer.getId(), reference.getId());
  }

  @Test void untypedConditionsCannotReachBaseCandidateLookup() {
    var service = mock(ResolverService.class);
    var scope = mock(ContextScope.class);
    var request = mock(Observation.class);
    var observable = mock(Observable.class);
    var condition = new ValueExpression.Operand(ValueExpression.Kind.OBSERVABLE,
        "probability of earth:Flood > 0.7", null, null, null);
    var threshold = new ValueExpression.Operand(ValueExpression.Kind.NUMBER, "0.7", "0.7", null, null);
    var expression = new ValueExpression(ValueExpression.VERSION, "presence of infrastructure:Building where " + condition.source(),
        java.util.List.of(new ValueExpression.Operation("semantics", 0, ValueOperator.WHERE, condition, 0, 0),
            new ValueExpression.Operation("semantics.valueOperators[0].operand.semantics",
                0, ValueOperator.GREATER, threshold, 0, 0)));
    when(request.getObservable()).thenReturn(observable);
    when(observable.getValueExpression()).thenReturn(expression);
    when(observable.getUrn()).thenReturn(expression.declaration());
    var compiler = new ResolutionCompiler(service);
    var error = org.junit.jupiter.api.Assertions.assertThrows(
        org.integratedmodelling.klab.api.exceptions.KlabValidationException.class,
        () -> compiler.resolve(request, scope));
    assertTrue(error.getMessage().contains("VALUE_OPERATOR_UNSUPPORTED"));
    org.mockito.Mockito.verifyNoInteractions(service, scope);
  }

  private static void semanticSnapshot(ContextScope scope, org.integratedmodelling.klab.api.services.Reasoner reasoner) {
    var capabilities=mock(org.integratedmodelling.klab.api.services.Reasoner.Capabilities.class);
    when(scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class)).thenReturn(reasoner);
    when(reasoner.capabilities(scope)).thenReturn(capabilities);
    when(capabilities.getServiceId()).thenReturn("query-fixture");
    when(capabilities.getKnowledgeRevision()).thenReturn(3L);
  }

  /** Catalog admission is a fixture boundary here; query selection and lowering remain real. */
  private static org.integratedmodelling.klab.runtime.language.ModelValidationGate.AdmissionReceipt
      admission(org.integratedmodelling.klab.api.knowledge.Model model) {
    return new org.integratedmodelling.klab.runtime.language.ModelValidationGate.AdmissionReceipt(
        model.getUrn(),model.getNamespace(),"fixture-version","fixture-source",
        org.integratedmodelling.klab.runtime.language.ModelValidationGate.executableHash(model),"query-fixture",3L);
  }

  @Test
  void completeTierZeroPrecomputedDataSkipsEarlierRecursiveCandidate() {
    tierZeroSkipsRecursiveCandidate(false);
  }

  @Test
  void completeTierZeroModelSkipsEarlierRecursiveCandidate() {
    tierZeroSkipsRecursiveCandidate(true);
  }

  private void tierZeroSkipsRecursiveCandidate(boolean useModel) {
    var scope=mock(ContextScope.class);
    when(scope.withResolutionConstraints(any(org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint[].class)))
        .thenReturn(scope);
    var scale=GeometryRepository.INSTANCE.scale(Geometry.create("T0(1){tend=10,tstart=0,ttype=PHYSICAL}"));
    var requested=mock(Observable.class); var data=mock(Observable.class); var domains=mock(Observable.class);
    for (var observable : java.util.List.of(requested,data,domains)) {
      var semantics=mock(Concept.class); when(semantics.getType()).thenReturn(EnumSet.of(SemanticType.QUALITY));
      when(observable.getSemantics()).thenReturn(semantics);
      when(observable.is(SemanticType.QUALITY)).thenReturn(true);
    }
    when(requested.getUrn()).thenReturn("test:FlowDirection"); when(data.getUrn()).thenReturn("test:FlowDirection");
    // A precomputed model supplies the same requested native semantics, not a cross-bearer cast.
    var nativeSemantics=requested.getSemantics();
    when(data.getSemantics()).thenReturn(nativeSemantics);
    when(domains.is(SemanticType.QUALITY)).thenReturn(false);
    when(domains.getSemantics().getType()).thenReturn(EnumSet.of(SemanticType.SUBJECT,SemanticType.COUNTABLE));
    when(domains.getSemantics().isCollective()).thenReturn(true);
    when(domains.getUrn()).thenReturn("each test:RiverBasin");
    var request=mock(Observation.class); when(request.getObservable()).thenReturn(requested); when(request.getGeometry()).thenReturn(scale);
    var context=mock(Observation.class); when(context.getGeometry()).thenReturn(scale); when(scope.getContextObservation()).thenReturn(context);
    var contextObservable=mock(Observable.class); when(context.getObservable()).thenReturn(contextObservable);
    var contextSemantics=mock(Concept.class); when(contextObservable.getSemantics()).thenReturn(contextSemantics);
    var existing=mock(Observation.class); when(existing.getObservable()).thenReturn(data);
    when(existing.getGeometry()).thenReturn(scale); when(existing.getId()).thenReturn(42L);
    when(existing.getMetadata()).thenReturn(org.integratedmodelling.klab.api.data.Metadata.create());
    var direct=mock(org.integratedmodelling.klab.api.knowledge.ObservationStrategy.class);
    var recursive=mock(org.integratedmodelling.klab.api.knowledge.ObservationStrategy.class);
    when(direct.getRank()).thenReturn(0); when(recursive.getRank()).thenReturn(1);
    for (var strategy : java.util.List.of(direct,recursive)) {
      var operation=mock(org.integratedmodelling.klab.api.knowledge.ObservationStrategy.Operation.class);
      when(operation.getType()).thenReturn(strategy==direct && useModel
          ? org.integratedmodelling.klab.api.knowledge.ObservationStrategy.Operation.Type.OBSERVE
          : org.integratedmodelling.klab.api.knowledge.ObservationStrategy.Operation.Type.RESOLVE);
      when(operation.getObservable()).thenReturn(strategy==direct?data:domains);
      when(strategy.getOperations()).thenReturn(java.util.List.of(operation));
    }
    var reasoner=mock(org.integratedmodelling.klab.api.services.Reasoner.class);
    semanticSnapshot(scope, reasoner);
    when(scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class)).thenReturn(reasoner);
    when(reasoner.computeObservationStrategies(request,scope)).thenReturn(java.util.List.of(recursive,direct));
    var state=org.integratedmodelling.klab.api.collections.Parameters.<String>create();
    state.put("__RESOLUTION_GRAPH__",ResolutionGraph.create(scope)); when(scope.getData()).thenReturn(state);
    var compiler=org.mockito.Mockito.spy(new ResolutionCompiler(mock(ResolverService.class)));
    org.mockito.Mockito.doReturn(new ResolutionCompiler.QueryMatch(null,null,scale,null,
        org.integratedmodelling.klab.api.services.resolver.Coverage.create(scale,0))).when(compiler).query(requested,scale,scope);
    org.mockito.Mockito.doReturn(new ResolutionCompiler.QueryMatch(existing,existing,scale,scale,
        org.integratedmodelling.klab.api.services.resolver.Coverage.create(scale,1))).when(compiler).query(data,scale,scope);
    if (useModel) {
      var model=mock(org.integratedmodelling.klab.api.knowledge.Model.class);
      when(model.getUrn()).thenReturn("test:precomputed"); when(model.getNamespace()).thenReturn("test");
      when(model.getCoverage()).thenReturn(scale); when(model.getObservables()).thenReturn(java.util.List.of(data));
      var computation=mock(org.integratedmodelling.klab.api.lang.Contextualizable.class);
      when(model.getComputation()).thenReturn(java.util.List.of(computation));
      org.mockito.Mockito.doReturn(java.util.List.of(model)).when(compiler).queryModels(data,contextSemantics,scope,scale);
      org.mockito.Mockito.doReturn(admission(model)).when(compiler).admissionReceipt(model);
      var runtime=mock(org.integratedmodelling.klab.api.services.RuntimeService.class);
      when(scope.getService(org.integratedmodelling.klab.api.services.RuntimeService.class)).thenReturn(runtime);
      when(runtime.resolveContextualizables(model.getComputation(),scope))
          .thenReturn(new org.integratedmodelling.klab.api.services.resources.ResourceSet());
    }
    var result=compiler.resolve(request,scope);
    assertTrue(result.getCoverage().isComplete());
    verify(compiler,never()).query(domains,scale,scope);
    verify(scope,never()).observation(any());
    verify(recursive,never()).getOperations();
    verify(recursive,never()).getContextBinding();
    verify(scope,never()).getObservation(org.mockito.ArgumentMatchers.anyLong());
  }

  @Test
  void identicalCollectivePortsResolveOnlyOnceWithinAStrategy() {
    var scope = mock(ContextScope.class);
    when(scope.withResolutionConstraints(any())).thenReturn(scope);
    var scale = GeometryRepository.INSTANCE.scale(Geometry.create("T0(1){tend=10,tstart=0,ttype=PHYSICAL}"));
    var semantics = mock(Concept.class);
    when(semantics.isCollective()).thenReturn(true);
    when(semantics.getType()).thenReturn(EnumSet.of(SemanticType.SUBJECT));
    var observable = mock(Observable.class);
    when(observable.getSemantics()).thenReturn(semantics);
    when(observable.getUrn()).thenReturn("each test:Junction");
    var existing = mock(Observation.class);
    when(existing.getMetadata()).thenReturn(org.integratedmodelling.klab.api.data.Metadata.create());
    when(existing.getId()).thenReturn(42L);
    when(existing.getGeometry()).thenReturn(scale);
    var compiler = org.mockito.Mockito.spy(new ResolutionCompiler(mock(ResolverService.class)));
    org.mockito.Mockito.doReturn(new ResolutionCompiler.QueryMatch(existing, existing, scale, scale,
        org.integratedmodelling.klab.api.services.resolver.Coverage.create(scale, 1)))
        .when(compiler).query(observable, scale, scope);
    var strategy = mock(org.integratedmodelling.klab.api.knowledge.ObservationStrategy.class);
    var source = mock(org.integratedmodelling.klab.api.knowledge.ObservationStrategy.Operation.class);
    var target = mock(org.integratedmodelling.klab.api.knowledge.ObservationStrategy.Operation.class);
    when(source.getId()).thenReturn("sources"); when(target.getId()).thenReturn("targets");
    for (var operation : java.util.List.of(source, target)) {
      when(operation.getObservable()).thenReturn(observable);
      when(operation.getType()).thenReturn(org.integratedmodelling.klab.api.knowledge.ObservationStrategy.Operation.Type.RESOLVE);
    }
    when(strategy.getOperations()).thenReturn(java.util.List.of(source, target));
    compiler.resolve(strategy, scale, ResolutionGraph.create(scope), scope);
    verify(compiler, org.mockito.Mockito.times(1)).query(observable, scale, scope);
  }

  @BeforeAll
  static void configureKlab() {
    ServiceConfiguration.injectInstantiators();
  }

  @Test
  void existingContextualQualityIsACompleteReferenceWithoutAnIdZeroQuery() {
    var observable = mock(Observable.class);
    var semantics = mock(Concept.class);
    var scope = mock(ContextScope.class);
    var existing = mock(Observation.class);
    var requested =
        GeometryRepository.INSTANCE.scale(
            Geometry.create("T0(1){tend=10,tstart=0,ttype=PHYSICAL}"));

    when(observable.is(SemanticType.QUALITY)).thenReturn(true);
    when(observable.getSemantics()).thenReturn(semantics);
    when(semantics.getType()).thenReturn(EnumSet.of(SemanticType.QUALITY));
    when(scope.getObservation(any(Observation.class))).thenReturn(existing);
    when(existing.getMetadata()).thenReturn(org.integratedmodelling.klab.api.data.Metadata.create());
    when(existing.getId()).thenReturn(42L);

    when(existing.getGeometry()).thenReturn(requested);
    when(existing.getObservable()).thenReturn(observable);
    var result = new ResolutionCompiler(mock(ResolverService.class)).query(observable, requested, scope);

    assertSame(existing, result.result());
    assertSame(existing, result.reference());
    assertSame(requested, result.coveredScale());
    assertTrue(result.coverage().isComplete());
    verify(scope, never()).observation(any());
  }

  @Test
  void qualityExtentMismatchHonorsRuntimeGateDuringResolution() {
    var scope=mock(ContextScope.class,org.mockito.Mockito.RETURNS_DEEP_STUBS);
    var observable=mock(Observable.class);
    var semantics=mock(Concept.class);
    when(observable.is(SemanticType.QUALITY)).thenReturn(true);
    when(observable.getSemantics()).thenReturn(semantics);
    when(semantics.getType()).thenReturn(EnumSet.of(SemanticType.QUALITY));
    var existing=mock(Observation.class);
    when(existing.getMetadata()).thenReturn(org.integratedmodelling.klab.api.data.Metadata.create());
    when(existing.getId()).thenReturn(42L);when(existing.getObservable()).thenReturn(observable);
    when(existing.getGeometry()).thenReturn(Geometry.create("S2(4,4){proj=EPSG:4326,shape=EPSG:4326 POLYGON ((0 0&comma;0 4&comma;4 4&comma;4 0&comma;0 0))}"));
    when(scope.getObservation(any(Observation.class))).thenReturn(existing);
    var requested=GeometryRepository.INSTANCE.scale(Geometry.create("S2(2,2){proj=EPSG:4326,shape=EPSG:4326 POLYGON ((0 0&comma;0 4&comma;4 4&comma;4 0&comma;0 0))}"));
    org.mockito.Mockito.doReturn(mock(org.integratedmodelling.klab.api.services.RuntimeService.class,org.mockito.Mockito.RETURNS_DEEP_STUBS)).when(scope).getService(org.integratedmodelling.klab.api.services.RuntimeService.class);
    var settings=scope.getService(org.integratedmodelling.klab.api.services.RuntimeService.class).settings();
    when(settings.get(org.integratedmodelling.klab.api.configuration.Setting.ACCEPT_LOSSY_MEDIATIONS,Boolean.class)).thenReturn(false);
    var compiler=new ResolutionCompiler(mock(ResolverService.class));
    var failure=org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class,
        ()->compiler.query(observable,requested,scope));
    assertTrue(failure.getMessage().startsWith(
        "ACCEPT_LOSSY_MEDIATIONS is false: spatial extents do not match: "));
    assertTrue(failure.getMessage().contains("cell resolution differs"));
    when(settings.get(org.integratedmodelling.klab.api.configuration.Setting.ACCEPT_LOSSY_MEDIATIONS,Boolean.class)).thenReturn(true);
    assertSame(existing,compiler.query(observable,requested,scope).reference());
    org.junit.jupiter.api.Assertions.assertEquals(Boolean.TRUE,
        org.integratedmodelling.klab.api.configuration.Setting.ACCEPT_LOSSY_MEDIATIONS.defaultValue);
  }

  @Test
  void provisionalQualityIsNotTreatedAsPersistedKnowledge() {
    var observable = mock(Observable.class);
    var semantics = mock(Concept.class);
    var scope = mock(ContextScope.class);
    var provisional = mock(Observation.class);
    var requested =
        GeometryRepository.INSTANCE.scale(
            Geometry.create("T0(1){tend=10,tstart=0,ttype=PHYSICAL}"));

    when(observable.is(SemanticType.QUALITY)).thenReturn(true);
    when(observable.getSemantics()).thenReturn(semantics);
    when(semantics.getType()).thenReturn(EnumSet.of(SemanticType.QUALITY));
    when(scope.getObservation(any(Observation.class))).thenReturn(provisional);
    when(provisional.getId()).thenReturn(-2L);

    var result =
        new ResolutionCompiler(mock(ResolverService.class)).query(observable, requested, scope);

    assertSame(provisional, result.result());
    assertNull(result.reference());
    assertTrue(result.coverage().isEmpty());
    verify(scope, never()).observation(any());
  }
  @Test void loweringRetainsOrderedModelIdentityEvenWithoutComputations() {
    var scope=mock(ContextScope.class);
    semanticSnapshot(scope,mock(org.integratedmodelling.klab.api.services.Reasoner.class));
    var graph=ResolutionGraph.create(scope);var actuator=new org.integratedmodelling.common.runtime.ActuatorImpl();
    var observable=mock(Observable.class);var first=mock(org.integratedmodelling.klab.api.knowledge.Model.class);var second=mock(org.integratedmodelling.klab.api.knowledge.Model.class);
    when(observable.getSemantics()).thenReturn(mock(org.integratedmodelling.klab.api.knowledge.Concept.class));
    when(first.getUrn()).thenReturn("same.namespace.producerA");when(second.getUrn()).thenReturn("same.namespace.producerB");
    for(var model:java.util.List.of(first,second)){
      when(model.getNamespace()).thenReturn("same.namespace");
      when(model.getObservables()).thenReturn(java.util.List.of(observable));when(model.getComputation()).thenReturn(java.util.List.of());
      graph.graph().addVertex(model);graph.admitModel(model,admission(model));
    }
    var compiler=new DataflowCompiler(null,graph,scope);
    for(var model:java.util.List.of(first,first,second))compiler.compileModel(actuator,null,Geometry.create("*"),mock(org.integratedmodelling.klab.api.knowledge.ObservationStrategy.class),model,null);
    org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of("same.namespace.producerA","same.namespace.producerA","same.namespace.producerB"),actuator.getData().get(org.integratedmodelling.klab.api.services.runtime.Actuator.PRODUCING_MODELS_KEY));assertTrue(actuator.getComputation().isEmpty());
    var unnamed=mock(org.integratedmodelling.klab.api.knowledge.Model.class);when(unnamed.getObservables()).thenReturn(java.util.List.of(observable));when(unnamed.getComputation()).thenReturn(java.util.List.of());graph.graph().addVertex(unnamed);
    compiler.compileModel(actuator,null,Geometry.create("*"),mock(org.integratedmodelling.klab.api.knowledge.ObservationStrategy.class),unnamed,null);
    org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of("same.namespace.producerA","same.namespace.producerA","same.namespace.producerB",""),actuator.getData().get(org.integratedmodelling.klab.api.services.runtime.Actuator.PRODUCING_MODELS_KEY));

  }

}
