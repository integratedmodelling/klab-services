package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.integratedmodelling.common.lang.ContextualizableImpl;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.common.knowledge.ResourceGeometry;
import org.integratedmodelling.common.knowledge.ResourceTime;
import org.integratedmodelling.klab.utilities.Utils;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.configuration.Settings;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.UnarySemanticOperator;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.api.services.runtime.extension.AdapterDescriptor;
import org.integratedmodelling.klab.common.data.Instance;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.storage.NumericResourceBuffer;
import org.integratedmodelling.klab.runtime.storage.TemporalHistory;
import org.integratedmodelling.klab.services.base.BaseService;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler.TransitionEvent;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ResourceMosaicTest {
  @BeforeAll static void configure() { ServiceConfiguration.injectInstantiators(); }

  private static final String WEST = "S2(2,2){proj=EPSG:4326,bbox=[0 2 0 2]}";
  private static final String EAST = "S2(2,2){proj=EPSG:4326,bbox=[2 4 0 2]}";
  private static final String GRID =
      "T1(3){ttype=GRID,tstart=1577836800000,tend=1578009600000,tscope=1,tunit=DAY}";

  static ResourceImpl member(String id, Long start, String space) {
    var resource = new ResourceImpl();
    resource.setUrn("test.data:maps:rain:" + id);
    resource.setAdapterType("raster");
    resource.setType(Artifact.Type.NUMBER);
    resource.setGeometry(Geometry.create((start == null ? "" :
        "T0(1){ttype=PHYSICAL,tstart=" + start + ",tend=" + (start + 10) + "}") + space));
    return resource;
  }

  @Test void irregularSnapshotsUseNearestStartAndEarlierTies() {
    var a = member("a", 1000L, WEST);
    var b = member("b", 3000L, WEST);
    var c = member("c", 9000L, WEST);
    var plan = ResourceMosaic.of(List.of(c, a, b));
    assertSame(a, plan.select(null).getFirst().resource());
    assertSame(a, plan.select(Long.MIN_VALUE).getFirst().resource());
    assertSame(a, plan.select(2000L).getFirst().resource());
    assertSame(b, plan.select(2001L).getFirst().resource());
    assertSame(b, plan.select(6000L).getFirst().resource());
    assertSame(c, plan.select(Long.MAX_VALUE).getFirst().resource());
  }

  @Test void incompatibleOrAmbiguousMembersFailBeforeWriting() {
    var a = member("a", 1000L, WEST);
    var b = member("b", 2000L, WEST);
    for (var invalid : List.of(a, member("c", null, WEST), member("d", 1000L, WEST),
        member("e", 2000L, EAST), member("f", 1000L, EAST.replace("2 4", "3 5")),
        member("g", 1000L, EAST.replace("4326", "3857")),
        member("h", 1000L, EAST.replace("2,2", "4,2"))))
      assertThrows(IllegalArgumentException.class, () -> ResourceMosaic.of(List.of(a, invalid)));
    b.getParameters().put("unit", "m");
    assertThrows(IllegalArgumentException.class, () -> ResourceMosaic.of(List.of(a, b)));
    b.getParameters().clear();
    b.setType(Artifact.Type.OBJECT);
    assertThrows(IllegalArgumentException.class, () -> ResourceMosaic.of(List.of(a, b)));
  }

  @Test void clippedWindowsPreserveCoordinatesAndSkipUnrelatedTiles() {
    var a = member("a", null, WEST);
    var b = member("b", null, EAST);
    var plan = ResourceMosaic.of(List.of(b, a));
    assertFalse(plan.temporal());
    assertEquals(4, plan.coverage().width());
    plan.requireCoverage(Geometry.create(WEST));
    assertThrows(IllegalArgumentException.class, () -> plan.requireCoverage(
        Geometry.create(WEST.replace("0 2 0 2", "3 5 0 2"))));
    assertThrows(IllegalArgumentException.class, () -> plan.requireCoverage(
        Geometry.create(WEST.replace("0 2 0 2", "0 3 0 2"))));
    var reads = new ArrayList<Resource>();
    MosaicExecutor.Read reader = (source, scanner) -> {
      reads.add(source);
      var xy = new long[2];
      while (scanner.hasNext()) {
        scanner.spatialCoordinates(xy);
        scanner.add((source == a ? 10 : 20) + xy[1]);
      }
      return true;
    };
    var buffer = NumericResourceBuffer.create(Geometry.create(WEST.replace("0 2 0 2", "1 3 0 2")),
        Data.FillCurve.D2_XInvY, Storage.DoubleScanner.class);
    assertTrue(MosaicExecutor.compose(plan.select(null), (Storage.DoubleScanner) buffer, reader));
    var payload = Instance.newBuilder();
    buffer.finish(payload);
    assertEquals(List.of(11., 10., 21., 20.), payload.getDoubleData());
    assertEquals(2, reads.size());
    reads.clear();
    var west = NumericResourceBuffer.create(Geometry.create(WEST), Data.FillCurve.D2_XY, Storage.DoubleScanner.class);
    assertTrue(MosaicExecutor.compose(plan.select(null), (Storage.DoubleScanner) west, reader));
    assertEquals(List.of(a), reads);
  }

  @Test void scheduledRestoreReadsOnlyTheSelectedTilesAndAbortsBeforeWritingOnFailure() {
    var west = member("west", 3000L, WEST);
    var east = member("east", 3000L, EAST);
    var whole = member("whole", 9000L, "S2(4,2){proj=EPSG:4326,bbox=[0 4 0 2]}");
    var members = List.<Resource>of(east, whole, west);
    var mosaic = ResourceMosaic.of(members);
    var data = new java.util.HashMap<String, Object>();
    mosaic.bindIndex(data);
    var identifiers = members.stream().map(Resource::getUrn).toList();
    var fetched = new ArrayList<String>();
    var restored = ResourceMosaic.restore(data.get(ResourceMosaic.INDEX).toString(), 4000,
        identifiers, urn -> {
          fetched.add(urn);
          return members.get(identifiers.indexOf(urn));
        });
    assertEquals(List.of(east.getUrn(), west.getUrn()), fetched);
    assertThrows(IllegalStateException.class, () -> restored.select(9000L));
    var output = NumericResourceBuffer.create(whole.getGeometry().without(Geometry.Dimension.Type.TIME),
        Data.FillCurve.D2_XY, Storage.DoubleScanner.class);
    assertFalse(MosaicExecutor.compose(restored.select(4000L), (Storage.DoubleScanner) output,
        (member, scanner) -> {
          if (member == west) return false;
          while (scanner.hasNext()) scanner.add(1);
          return true;
        }));
    assertEquals(0, output.position());
  }

  @Test void runtimeChecksEveryMemberBeforeAcceptingACombination() throws Exception {
    var runtime = mock(RuntimeService.class, CALLS_REAL_METHODS);
    var scope = mock(ServiceContextScope.class);
    var service = mock(ResourcesService.class);
    var field = BaseService.class.getDeclaredField("settings");
    field.setAccessible(true);
    var settings = mock(Settings.class);
    when(settings.get(org.integratedmodelling.klab.api.configuration.Setting.LOAD_REMOTE_RUNTIME_COMPONENTS,
        Boolean.class)).thenReturn(false);
    field.set(runtime, settings);
    when(scope.getData()).thenReturn(Parameters.create());
    when(scope.getService(ResourcesService.class)).thenReturn(service);
    when(scope.findService(eq(ResourcesService.class), any())).thenReturn(Optional.of(service));
    var a = member("a", 1000L, WEST);
    var b = member("b", 2000L, WEST);
    for (var resource : List.of(a, b)) {
      when(service.resolve(resource.getUrn(), KlabAsset.KnowledgeClass.RESOURCE, scope))
          .thenReturn(ResourceSet.of(new ResourceSet.Resource("service", resource.getUrn(), null,
              Version.ANY_VERSION, KlabAsset.KnowledgeClass.RESOURCE, 42L, false)));
      when(service.retrieve(resource.getUrn(), Resource.class, scope)).thenReturn(resource);
    }
    var step = new ContextualizableImpl(List.of(Urn.of(a.getUrn()), Urn.of(b.getUrn())));
    var resolved = runtime.resolveContextualizables(List.of(step), scope).getResults();
    assertEquals(2, resolved.size());
    assertTrue(resolved.stream().allMatch(r -> r.getMetadata().containsKey(ResourceTime.DECLARATION)));
    verify(service, times(2)).retrieve(anyString(), eq(Resource.class), same(scope));
    b.setGeometry(a.getGeometry());
    assertTrue(runtime.resolveContextualizables(List.of(step), scope).isEmpty());
  }

  @Test void compiledPlanReadsOnlySelectedResourceAndDoesNotRepeatCatalogLookups() {
    var scope = mock(ServiceContextScope.class);
    var service = mock(ResourcesService.class);
    var runtime = mock(RuntimeService.class);
    var registry = mock(ComponentRegistry.class);
    var adapter = mock(Adapter.class);
    when(scope.getData()).thenReturn(Parameters.create());
    when(scope.getService(ResourcesService.class)).thenReturn(service);
    when(runtime.shardExecution()).thenReturn(mock(ShardExecution.class));
    when(registry.getAdapter("raster", Version.ANY_VERSION, scope)).thenReturn(adapter);
    when(adapter.getAdapterInfo()).thenReturn(new AdapterDescriptor());
    when(adapter.validate(any(), any(), any())).thenReturn(true);
    var reads = new ArrayList<Resource>();
    when(adapter.encode(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
        .thenAnswer(call -> reads.add(call.getArgument(0)));
    var a = member("a", 1577750400000L, WEST);
    var b = member("b", 1577836800000L, WEST);
    when(service.retrieve(a.getUrn(), Resource.class, scope)).thenReturn(a);
    when(service.retrieve(b.getUrn(), Resource.class, scope)).thenReturn(b);
    var quality = new ObservationImpl();
    var concept = new ConceptImpl();
    concept.setName("Rain");
    concept.setNamespace("test");
    concept.setUrn("test:Rain");
    concept.getType().add(SemanticType.QUALITY);
    quality.setObservable(ObservableImpl.promote(concept, null));
    quality.setId(101);
    quality.setUrn("context.101");
    when(scope.getObservation(101L)).thenReturn(quality);
    quality.setGeometry(Geometry.create(GRID + WEST));
    var plan = new ActuatorImpl();
    plan.setObservation(quality);
    var call = new ServiceCallImpl("klab.core.urn.resolver", "urns",
        List.of(Urn.of(b.getUrn()), Urn.of(a.getUrn())));
    plan.getComputation().add(call);
    var compiled = new CompiledDataflow(runtime, mock(Dataflow.class), registry, scope);
    assertNotNull(compiled.getCallInfo(call, quality));
    var execution = compiled.new ExecutorImpl(plan);
    var executor = assertInstanceOf(MosaicExecutor.class, execution.executors.getFirst());
    assertEquals(Actuator.ExecutionRole.SAMPLED_RESOURCE, plan.getExecutionRole());
    var scanner = NumericResourceBuffer.create(Geometry.create(WEST), Data.FillCurve.D2_XY, Storage.DoubleScanner.class);
    var context = mock(RuntimeService.ContextualizationScope.class);
    // A standalone initial request looks up its own start. Only scheduled INIT uses the earliest.
    assertTrue(executor.run(Scheduler.Event.initialization(), Map.of(Dataflow.SELF_ID, scanner), scope, context));
    assertEquals(List.of(b), reads);
    reads.clear();
    quality.getMetadata().put(TemporalHistory.EPHEMERAL, true);
    for (var event : List.of(Scheduler.Event.initialization(),
        new TransitionEvent("1", 1577836800000L, 1577923200000L, null),
        new TransitionEvent("2", 1577923200000L, 1578009600000L, null))) {
      assertTrue(executor.run(event, Map.of(Dataflow.SELF_ID, scanner), scope, context));
    }
    assertEquals(List.of(a, b, b), reads);
    verify(service, times(2)).retrieve(anyString(), eq(Resource.class), same(scope));
    var saved = Utils.Json.asString(CompiledDataflow.portableOccurrencePlan(plan));
    var restored = new CompiledDataflow(runtime, mock(Dataflow.class), registry, scope);
    assertNotNull(restored.restoreOccurrenceExecutor(Utils.Json.parseObject(saved, Actuator.class)));
    verify(service, times(4)).retrieve(anyString(), eq(Resource.class), same(scope));
    var transition = new TransitionEvent("tick", 1577923200000L, 1578009600000L, null);
    var tick = new CompiledDataflow(runtime, mock(Dataflow.class), registry, scope);
    var rebound = (CompiledDataflow.ExecutorImpl) tick.restoreOccurrenceExecutor(
        Utils.Json.parseObject(saved, Actuator.class), transition);
    var scheduled = assertInstanceOf(MosaicExecutor.class, rebound.executors.getFirst());
    assertTrue(scheduled.run(transition, Map.of(Dataflow.SELF_ID, scanner), scope, context));
    verify(service, times(2)).retrieve(a.getUrn(), Resource.class, scope);
    verify(service, times(3)).retrieve(b.getUrn(), Resource.class, scope);
    assertEquals(List.of(a, b, b, b), reads);
    b.setTimestamp(19L);
    var stale = new CompiledDataflow(runtime, mock(Dataflow.class), registry, scope);
    assertThrows(IllegalArgumentException.class, () ->
        stale.restoreOccurrenceExecutor(Utils.Json.parseObject(saved, Actuator.class), transition));
  }

  @Test void restoredSecondDayReadsOnlyTheSecondProducer() {
    var scope = mock(ServiceContextScope.class);
    var service = mock(ResourcesService.class);
    var runtime = mock(RuntimeService.class);
    var registry = mock(ComponentRegistry.class);
    var adapter = mock(Adapter.class);
    when(scope.getData()).thenReturn(Parameters.create());
    when(scope.getService(ResourcesService.class)).thenReturn(service);
    when(runtime.shardExecution()).thenReturn(mock(ShardExecution.class));
    when(registry.getAdapter("raster", Version.ANY_VERSION, scope)).thenReturn(adapter);
    when(adapter.getAdapterInfo()).thenReturn(new AdapterDescriptor());
    when(adapter.validate(any(), any(), any())).thenReturn(true);
    when(adapter.encode(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(true);
    var quality = new ObservationImpl();
    var concept = new ConceptImpl();
    concept.setName("Rain");
    concept.setNamespace("test");
    concept.setUrn("test:Rain");
    concept.getType().add(SemanticType.QUALITY);
    quality.setObservable(ObservableImpl.promote(concept, null));
    quality.setId(101);
    quality.setUrn("context.101");
    when(scope.getObservation(101L)).thenReturn(quality);
    quality.setGeometry(Geometry.create(GRID + WEST));
    var plan = new ActuatorImpl();
    plan.setObservation(quality);
    long day = 86400000L, start = 1577836800000L;
    for (int i = 0; i < 2; i++) {
      var source = member("p" + i, null, WEST);
      source.setGeometry(Geometry.create(GRID + WEST));
      when(service.retrieve(source.getUrn(), Resource.class, scope)).thenReturn(source);
      var declaration = new ResourceTime.Declaration(ResourceGeometry.timeline(source.getGeometry()),
          false, source.getTimestamp(), java.util.Objects.toString(source.getVersion(), ""), "raster");
      var span = new ResourceTime.Span(start + i * day, start + (i + 1) * day, start, null);
      plan.getData().put(ResourceTime.PLAN + i, Utils.Json.asString(
          new ResourceTime.Plan(source.getUrn(), declaration, new ResourceTime.Support(List.of(span)))));
      plan.getComputation().add(new ServiceCallImpl("klab.core.urn.resolver", "urns", List.of(Urn.of(source.getUrn()))));
    }
    var compiled = new CompiledDataflow(runtime, mock(Dataflow.class), registry, scope);
    var execution = compiled.new ExecutorImpl(plan);
    assertEquals(2, execution.executors.size());
    assertEquals(2, plan.getOccurrenceSchedules().size());
    var saved = Utils.Json.asString(CompiledDataflow.portableOccurrencePlan(plan));
    clearInvocations(service);
    var restored = new CompiledDataflow(runtime, mock(Dataflow.class), registry, scope);
    var event = new TransitionEvent("tick", start + day, start + 2 * day, null);
    var tick = (CompiledDataflow.ExecutorImpl) restored.restoreOccurrenceExecutor(
        Utils.Json.parseObject(saved, Actuator.class), event);
    assertEquals(1, tick.executors.size());
    var active = assertInstanceOf(LocalAdapterExecutor.class, tick.executors.getFirst());
    assertTrue(active.run(event, Map.of(), scope, new ContextualizationScopeImpl(quality, event)));
    verify(service).retrieve("test.data:maps:rain:p1", Resource.class, scope);
    verify(service, never()).retrieve("test.data:maps:rain:p0", Resource.class, scope);
    verify(adapter).encode(argThat(r -> r.getUrn().endsWith(":p1")), any(), same(event), any(), any(),
        any(), any(), any(), any(), any());
    assertThrows(IllegalStateException.class, () -> ResourceExecution.writer(plan, start, start + 2 * day));
  }

  @Test void sampledChangeClaimsTheQualityInItsOwnTransaction() {
    var scope = mock(ServiceContextScope.class);
    var tx = mock(DigitalTwinImpl.TransactionImpl.class);
    var bearer = mock(Observation.class);
    var quality = new ObservationImpl();
    var observable = mock(Observable.class);
    var meaning = mock(Observable.class);
    var builder = mock(Observable.Builder.class);
    quality.setObservable(observable);
    quality.setGeometry(Geometry.create(GRID + WEST));
    quality.setResolvedCoverage(1);
    when(observable.builder(scope)).thenReturn(builder);
    when(builder.as(UnarySemanticOperator.CHANGE)).thenReturn(builder);
    when(builder.buildObservable()).thenReturn(meaning);
    when(meaning.is(SemanticType.CHANGE)).thenReturn(true);
    when(bearer.getId()).thenReturn(42L);
    var plan = new ActuatorImpl();
    plan.getData().put(Actuator.PRODUCING_MODELS_KEY, List.of("test.rain"));
    SampledResource.stageChange(tx, scope, plan, quality, bearer);
    var process = ArgumentCaptor.forClass(Observation.class);
    verify(tx).linkProcessInfluence(process.capture(), same(quality), eq("test.rain"), eq(Dataflow.SELF_ID));
    assertSame(meaning, process.getValue().getObservable());
    assertEquals(1, process.getValue().getResolvedCoverage());
    assertEquals(42, process.getValue().getParentId());
    verify(tx).link(bearer, process.getValue(), GraphModel.Relationship.HAS_CHILD);
  }
}
