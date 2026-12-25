package org.integratedmodelling.klab.services.resolver;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.*;
import org.integratedmodelling.common.knowledge.*;
import org.integratedmodelling.common.lang.ContextualizableImpl;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.resolver.Coverage;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.runtime.language.ModelValidationGate;
import org.junit.jupiter.api.*;

class ResourceTimePlannerTest {
  @BeforeAll static void configure() { CollectiveReductionPlanningTest.configure(); }

  @Test void selectedProfileControlsModelCompatibilityAndTemporalSupport() {
    var urn = Urn.of("local:owner:demo:network#profile=capacity");
    var stage = new ContextualizableImpl();
    stage.setResourceUrns(List.of(urn));
    var descriptor = new ResourceSet.Resource("provider", urn.toInvocationString(), null, null,
        KlabAsset.KnowledgeClass.RESOURCE, 0, false);
    var source = new ResourceImpl();
    source.setAdapterType("table.csv");
    source.setGeometry(Geometry.create("t1(1){ttype=physical,tstart=1000,tend=6000}"));
    var binding = new org.integratedmodelling.klab.api.services.resources.adapters.Adapter.Binding(
        "capacity", Artifact.Type.NUMBER, source.getGeometry(), "m", List.of(), List.of());
    binding.describe(descriptor.getMetadata());
    ResourceTime.describe(source, false, descriptor.getMetadata());
    var requirements = ResourceSet.of(descriptor);
    var port = mock(org.integratedmodelling.klab.api.knowledge.Observable.class);
    when(port.getArtifactType()).thenReturn(Artifact.Type.OBJECT);
    assertThrows(IllegalArgumentException.class, () -> ResolutionCompiler.checkResourceProfiles(requirements, port));
    when(port.getArtifactType()).thenReturn(Artifact.Type.NUMBER);
    assertThrows(IllegalArgumentException.class, () -> ResolutionCompiler.checkResourceProfiles(requirements, port));
    descriptor.getMetadata().remove("im:resourceProfileUnit");
    ResolutionCompiler.checkResourceProfiles(requirements, port);
    assertNotNull(new ResourceTimePlanner(grid).plan(stage, requirements, f.scope));
    stage.setResourceUrns(List.of(Urn.of(urn.getUrn() + "#profile=stations")));
    assertNull(new ResourceTimePlanner(grid).plan(stage, requirements, f.scope));
  }
  final CollectiveReductionPlanningTest f = new CollectiveReductionPlanningTest();
  final ResourcesService provider = mock(ResourcesService.class);
  final Map<String, ResourceSet> descriptors = new HashMap<>();
  final Geometry grid = Geometry.create("T1(6){ttype=GRID,tstart=1000,tend=6000,tunit=second,tscope=1}");

  @BeforeEach void setup() {
    var scale = GeometryRepository.INSTANCE.scale(grid);
    f.request.setGeometry(grid);
    f.context.setGeometry(grid);
    doReturn(List.of(CollectiveReductionPlanningTest.flat(f.target)))
        .when(f.reasoner).computeObservationStrategies(f.request, f.scope);
    doReturn(new ResolutionCompiler.QueryMatch(null, null, scale, null, Coverage.create(scale, 0)))
        .when(f.compiler).query(eq(f.target), any(), eq(f.scope));
    when(f.scope.findService(eq(ResourcesService.class), any())).thenReturn(Optional.of(provider));
    var runtime = f.scope.getService(RuntimeService.class);
    when(runtime.resolveContextualizables(anyList(), eq(f.scope))).thenAnswer(call -> {
      var stage = (ContextualizableImpl) ((List<?>) call.getArgument(0)).getFirst();
      return descriptors.get(stage.getResourceUrns().getFirst().getUrn());
    });
  }

  Model producer(String name, String time, boolean dynamic, ResourceTime.Span... spans) {
    return producer(name, time, dynamic, false, spans);
  }

  Model producer(String name, String time, boolean dynamic, boolean samples, ResourceTime.Span... spans) {
    var source = new ResourceImpl();
    source.setUrn("test:reader:data:" + name);
    source.setAdapterType("raster");
    source.setType(Artifact.Type.NUMBER);
    source.setGeometry(Geometry.create(time));
    var result = new ResourceSet.Resource("provider", source.getUrn(), null, null,
        KlabAsset.KnowledgeClass.RESOURCE, 0, false);
    ResourceTime.describe(source, dynamic, result.getMetadata());
    descriptors.put(source.getUrn(), ResourceSet.of(result));
    when(provider.retrieve(source.getUrn(), Resource.class, f.scope)).thenReturn(source);
    when(provider.contextualizeResource(same(source), any(), eq(f.scope))).thenAnswer(call -> {
      var copy = ResourceTime.detached(source);
      if (samples) ResourceTime.publishSamples(copy, List.of(spans));
      else ResourceTime.publish(copy, List.of(spans));
      return copy;
    });
    var code = new ContextualizableImpl();
    code.setResourceUrns(List.of(Urn.of(source.getUrn())));
    var model = mock(Model.class);
    when(model.getUrn()).thenReturn("test:" + name);
    when(model.getNamespace()).thenReturn("test");
    when(model.getCoverage()).thenReturn(Geometry.UNIVERSAL);
    when(model.getObservables()).thenReturn(List.of(f.target));
    when(model.getComputation()).thenReturn(List.of(code));
    doAnswer(call -> new ModelValidationGate.AdmissionReceipt(model.getUrn(), "test", "v", "hash",
        ModelValidationGate.executableHash(model), "reasoner", 3L)).when(f.compiler).admissionReceipt(model);
    return model;
  }

  ResolutionGraph resolve(Model... models) {
    doReturn(List.of(models)).when(f.compiler).queryModels(eq(f.target), any(), eq(f.scope), any());
    return f.compiler.resolve(f.request, f.scope);
  }

  static final String OPEN = "T1{ttype=grid,tstart=1000,tunit=second,tscope=1,tpolicy=physical}";

  @Test void fourLogicalMapsCompileAsOneOrderedCallAndSelectByDate() {
    var model = producer("cover", "t1{ttype=logical,tstart=1000}", false);
    var stage = (ContextualizableImpl) model.getComputation().getFirst();
    var members = new ArrayList<Urn>();
    var requirements = new ResourceSet();
    for (long start : List.of(4000L, 1000L, 5000L, 3000L)) {
      var source = new ResourceImpl();
      source.setUrn("im.resources-main:eu.land:im.data.global:land-cover.clc" + start);
      source.setAdapterType("raster");
      source.setGeometry(Geometry.create("t1{ttype=logical,tstart=" + start + "}"));
      members.add(Urn.of(source.getUrn()));
      var descriptor = new ResourceSet.Resource("provider", source.getUrn(), null, null,
          KlabAsset.KnowledgeClass.RESOURCE, 0, false);
      ResourceTime.describe(source, false, descriptor.getMetadata());
      requirements.getResults().add(descriptor);
    }
    stage.setResourceUrns(members);
    descriptors.put(members.getFirst().getUrn(), requirements);
    var graph = resolve(model);
    assertFalse(graph.isEmpty());
    var root = new DataflowCompiler(f.request, graph, f.scope).compile().getComputation().getFirst();
    assertEquals(1, root.getComputation().size());
    var call = root.getComputation().getFirst();
    assertEquals(members.stream().map(Urn::toInvocationString).toList(),
        call.getParameters().getList("urns", Urn.class).stream().map(Urn::toInvocationString).toList());
    var plan = Utils.Json.parseObject((String) root.getData().get(ResourceTime.PLAN + 0),
        ResourceTime.Plan.class);
    assertEquals(List.of(1000L, 1000L, 3000L, 4000L, 5000L),
        List.of(1000L, 2000L, 3000L, 4000L, 5000L).stream()
            .map(t -> plan.selection().at(t).source()).toList());
    var point = new ResourceTimePlanner(Geometry.create("t1{time=3000}"));
    assertEquals(3000L, point.plan(stage, requirements, f.scope).selection().at(3000).source());
    var before = new ResourceTimePlanner(Geometry.create("t1{time=500}"));
    assertTrue(before.plan(stage, requirements, f.scope).selection().spans().isEmpty());
    verify(provider, never()).contextualizeResource(any(), any(), any());
  }

  @Test void classifiedMosaicRetainsAllSamplesAndRequiresCompleteCoverage() {
    var model = producer("west", "t1{ttype=logical,tstart=1000,tend=3000}", false);
    var later = producer("east", "t1{ttype=logical,tstart=3000,tend=6000}", false);
    var stage = (ContextualizableImpl) model.getComputation().getFirst();
    var first = stage.getResourceUrns().getFirst();
    var second = later.getComputation().getFirst().getResourceUrns().getFirst();
    stage.setResourceUrns(List.of(first, second));
    var requirements = descriptors.get(first.getUrn());
    requirements.getResults().addAll(descriptors.get(second.getUrn()).getResults());
    var action = new ContextualizableImpl();
    action.setClassification(new org.integratedmodelling.klab.api.lang.kim.impl.KimClassificationImpl());
    when(model.getComputation()).thenReturn(List.of(stage, action));
    var graph = resolve(model);
    assertFalse(graph.isEmpty());
    var root = new DataflowCompiler(f.request, graph, f.scope).compile().getComputation().getFirst();
    assertEquals(List.of("klab.core.urn.resolver", "klab.core.lut.resolver"),
        root.getComputation().stream().map(c -> c.getUrn()).toList());
    var plan = Utils.Json.parseObject((String) root.getData().get(ResourceTime.PLAN + 0), ResourceTime.Plan.class);
    assertEquals(1000L, plan.selection().at(2000L).source());
    assertEquals(3000L, plan.selection().at(5000L).source());
    assertNull(root.getData().get(ResourceTime.PLAN + 1));
    verify(provider, never()).contextualizeResource(any(), any(), any());
    var gap = new ResourceTimePlanner(Geometry.create(
        "T1(7){ttype=GRID,tstart=0,tend=6000,tunit=second,tscope=1}"));
    assertThrows(IllegalArgumentException.class, () -> gap.stages(model.getComputation(), requirements, f.scope, true));
    var expired = new ResourceTimePlanner(Geometry.create(
        "T1(1){ttype=GRID,tstart=6000,tend=7000,tunit=second,tscope=1}"));
    var missing = assertThrows(IllegalArgumentException.class,
        () -> expired.stages(model.getComputation(), requirements, f.scope, true));
    assertTrue(missing.getMessage().contains("1970-01-01T00:00:06Z"));
  }

  @Test void onlyOptedInSamplesOccupyTheirContainingStepAndReuseTheSelection() {
    var points = new ResourceTime.Span[] {
        new ResourceTime.Span(1500, 1500, 1500, null),
        new ResourceTime.Span(1900, 1900, 1900, null),
        new ResourceTime.Span(3000, 3000, 3000, null),
        new ResourceTime.Span(6000, 6000, 6000, null)};
    var source = "t1(1){ttype=physical,tstart=1500,tend=6001}";
    var model = producer("samples", source, true, true, points);
    var stage = model.getComputation().getFirst();
    var requirements = descriptors.get("test:reader:data:samples");
    var planner = new ResourceTimePlanner(grid);
    var support = planner.plan(stage, requirements, f.scope).selection();
    assertEquals(List.of(new ResourceTime.Span(1000, 2000, 1000, null),
        new ResourceTime.Span(3000, 4000, 3000, null)), support.spans());
    assertNull(support.at(2000));
    assertEquals(support, planner.plan(stage, requirements, f.scope).selection());
    verify(provider, times(1)).retrieve("test:reader:data:samples", Resource.class, f.scope);
    verify(provider, times(1)).contextualizeResource(any(), any(), eq(f.scope));
    var ordinary = producer("points", source, true, points);
    assertEquals(List.of(points), planner.plan(ordinary.getComputation().getFirst(),
        descriptors.get("test:reader:data:points"), f.scope).selection().spans());
  }
  @Test void physicalHolesAndTailAreAssignedOnceBeforeDataflowCompilation() {
    var first = producer("a", OPEN, true, new ResourceTime.Span(1000, 3000, 1000, "a12"),
        new ResourceTime.Span(4000, 5000, 4000, "a4"));
    var second = producer("b", OPEN, true, new ResourceTime.Span(3000, 6000, 3000, "b"));
    var third = producer("c", OPEN, true);
    var graph = resolve(first, second, third);
    assertFalse(graph.isEmpty());
    var flow = new DataflowCompiler(f.request, graph, f.scope).compile();
    var root = flow.getComputation().getFirst();
    assertEquals(2, root.getComputation().size());
    var values = new ArrayList<String>();
    for (long instant = 1000; instant < 6000; instant += 1000) {
      for (int i = 0; i < 2; i++) {
        var plan = Utils.Json.parseObject((String) root.getData().get(ResourceTime.PLAN + i), ResourceTime.Plan.class);
        var chosen = plan.selection().at(instant);
        if (chosen != null) values.add(chosen.token());
      }
    }
    assertEquals(List.of("a12", "a12", "b", "a4", "b"), values);
    verify(provider, times(2)).contextualizeResource(any(), any(), any());
  }

  @Test void logicalSeedNeedsNoProbeAndCannotBeTakenFromTheFuture() {
    var seed = producer("seed", "t1{ttype=logical,tstart=500}", false);
    assertFalse(resolve(seed).isEmpty());
    verify(provider, never()).contextualizeResource(any(), any(), any());
  }

  @Test void missingFirstStateCannotBeBackfilled() {
    assertTrue(resolve(producer("future", "t1{ttype=logical,tstart=2000}", false)).isEmpty());
  }

  @Test void directApplyRetainsTheBindingAndRequiresAllSteps() {
    var strategy = CollectiveReductionPlanningTest.flat(f.target);
    var operation = (org.integratedmodelling.klab.api.services.resolver.objects.ObservationStrategyImpl.OperationImpl)
        strategy.getOperations().getFirst();
    operation.setType(ObservationStrategy.Operation.Type.APPLY);
    doReturn(List.of(strategy)).when(f.reasoner).computeObservationStrategies(f.request, f.scope);
    operation.setContextualizables(producer("partial", OPEN, true,
        new ResourceTime.Span(1000, 5000, 1000, "partial")).getComputation());
    assertTrue(resolve().isEmpty());
    operation.setContextualizables(producer("full", OPEN, true,
        new ResourceTime.Span(1000, 6000, 1000, "full")).getComputation());
    var graph = resolve();
    assertFalse(graph.isEmpty());
    var root = new DataflowCompiler(f.request, graph, f.scope).compile().getComputation().getFirst();
    assertEquals(1, root.getComputation().size());
    assertTrue(root.getData().get(ResourceTime.PLAN + 0).toString().contains("full"));
  }

  @Test void explicitPhysicalRequestNeverCarriesAnEarlierLogicalState() {
    var request = ResourceGeometry.timeline(Geometry.create(
        "T1(3){ttype=grid,tstart=1000,tend=3000,tunit=second,tpolicy=physical}"));
    var seed = ResourceGeometry.timeline(Geometry.create("t1{ttype=logical,tstart=500}"));
    assertTrue(ResourceTime.declared(seed, request).spans().isEmpty());
    var point = ResourceGeometry.declaration(Geometry.create("t1{time=1000}"));
    assertEquals(1000L, point.end());
    var remaining = new ResourceTime.Remaining(request);
    remaining.claim(ResourceTime.declared(point, request));
    assertEquals(1000L, remaining.firstGap());
  }

  @Test void failedProbeIsNotRepeatedWithinAnAttempt() {
    var source = producer("offline", OPEN, true);
    var fallback = producer("static", "t1{ttype=physical,tstart=1000,tend=6000}", false);
    doThrow(new IllegalStateException("Fixture unavailable")).when(provider)
        .contextualizeResource(any(), any(), any());
    assertTrue(resolve(source).isEmpty());
    verify(provider).contextualizeResource(any(), any(), any());
    assertFalse(resolve(source, fallback).isEmpty());
    verify(provider, times(2)).contextualizeResource(any(), any(), any());
  }

  @Test void unverifiedOrPartialPhysicalSourceCannotComplete() {
    assertTrue(resolve(producer("open", OPEN, false),
        producer("partial", OPEN, true, new ResourceTime.Span(1000, 5000, 1000, "partial"))).isEmpty());
    verify(provider).contextualizeResource(any(), any(), any());
  }

  @Test void lastOnePercentStillNeedsAProducer() {
    var request = ResourceGeometry.timeline(Geometry.create(
        "T1(101){ttype=grid,tstart=0,tend=100000,tunit=second,tscope=1}"));
    var remaining = new ResourceTime.Remaining(request);
    remaining.claim(new ResourceTime.Support(List.of(new ResourceTime.Span(0, 99000, 0, null))));
    assertEquals(99000L, remaining.firstGap());
    remaining.claim(new ResourceTime.Support(List.of(new ResourceTime.Span(99000, 100000, 99000, null))));
    assertTrue(remaining.complete());
  }

  @Test void noRoundingOrEnumerationOfLongGrids() {
    var request = ResourceGeometry.timeline(Geometry.create(
        "T1{ttype=grid,tstart=0,tend=1000000000000,tunit=second,tscope=1}"));
    var remaining = new ResourceTime.Remaining(request);
    var selected = remaining.claim(new ResourceTime.Support(List.of(new ResourceTime.Span(1, 2999, 0, "a"))));
    assertEquals(List.of(new ResourceTime.Span(1000, 2000, 0, "a")), selected.spans());
    assertEquals(0L, remaining.firstGap());
    var rest = remaining.claim(new ResourceTime.Support(List.of(new ResourceTime.Span(0, request.end(), 0, "b"))));
    assertEquals(List.of(new ResourceTime.Span(0, 1000, 0, "b"),
        new ResourceTime.Span(2000, request.end(), 0, "b")), rest.spans());
    assertTrue(remaining.complete());
  }

  @Test void invalidSupportDoesNotPreventFallbackOrPoisonTheNextAttempt() {
    var bad = producer("bad", OPEN, true, new ResourceTime.Span(0, 7000, 0, "outside"));
    var fallback = producer("fallback", OPEN, true, new ResourceTime.Span(1000, 6000, 1000, "valid"));
    assertFalse(resolve(bad, fallback).isEmpty());
    assertFalse(resolve(fallback).isEmpty());
    verify(provider, times(3)).contextualizeResource(any(), any(), any());
  }
}
