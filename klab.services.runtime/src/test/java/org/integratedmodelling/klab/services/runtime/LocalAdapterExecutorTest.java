package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Map;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.junit.jupiter.api.Test;

class LocalAdapterExecutorTest {
  @Test void dataflowRunsOnceWithoutAnOuterWriterOrDuplicatedSource() {
    var adapter = mock(Adapter.class);
    var resource = Resource.builder("test:local:resource:data")
        .withAdapterType("dataflow").withParameter("source", "recorded program").build();
    var target = new ObservationImpl();
    var geometry = Geometry.create("S2(3,5)");
    target.setGeometry(geometry);
    var observable = mock(Observable.class);
    when(observable.is(SemanticType.QUALITY)).thenReturn(true);
    target.setObservable(observable);
    target.setContextualizationData(new ObservationImpl.ContextualizationDataImpl());
    target.getContextualizationData().getParameters().put("existing", true);
    var scope = mock(ServiceContextScope.class);
    var event = mock(Scheduler.Event.class);
    when(event.getType()).thenReturn(Scheduler.Event.Type.INITIALIZATION);
    when(adapter.encode(eq(resource), same(geometry), same(event), any(), isNull(),
        same(target), same(observable), any(), any(), same(scope))).thenReturn(true);
    try (var shards = new ShardExecution(() -> fail("Replay must not hold an outer shard permit"))) {
      var executor = new LocalAdapterExecutor(
          new CompiledDataflow.CallDescriptors(null, null, resource, adapter), target, Map.of(), scope, shards);
      assertTrue(executor.execute(event, scope, new ContextualizationScopeImpl(target, event)));
    }
    verify(adapter).encode(eq(resource), same(geometry), same(event), any(), isNull(),
        same(target), same(observable), any(), any(), same(scope));
    verify(scope, never()).getDigitalTwin();
    assertEquals(Map.of("existing", true), target.getContextualizationData().getParameters());
  }

  private Adapter successfulAdapter() {
    var adapter = mock(Adapter.class);
    when(adapter.encode(any(), any(), isNull(), any(), nullable(org.integratedmodelling.klab.api.data.Storage.Scanner.class),
        any(), any(), any(), any(), any())).thenReturn(true);
    return adapter;
  }
  @Test void nonQualityAdapterUsesObservationGeometryWithEmptyScannerMap() {
    var adapter = successfulAdapter();
    var resource = mock(Resource.class);
    when(resource.getUrn()).thenReturn("test:local:resource:data");
    var observation = new ObservationImpl();
    observation.setGeometry(Geometry.UNIVERSAL);
    observation.setObservable(mock(Observable.class));
    var scope = mock(ContextScope.class);
    when(adapter.hasContextualizer()).thenReturn(true);
    when(adapter.contextualize(resource, Geometry.UNIVERSAL, scope)).thenReturn(resource);
    var executor = new LocalAdapterExecutor(
        new CompiledDataflow.CallDescriptors(null, null, resource, adapter), observation, Map.of(), scope, new ShardExecution(() -> 1));
    assertTrue(executor.run(null, Map.of(), scope, new ContextualizationScopeImpl(observation, null)));
    verify(adapter).contextualize(resource, Geometry.UNIVERSAL, scope);
    verify(adapter).encode(eq(resource), same(Geometry.UNIVERSAL), isNull(), any(), isNull(),
        same(observation), same(observation.getObservable()), any(), any(), same(scope));
  }
  @Test void adapterContextualizationAndEncodingReceiveFragmentWithoutChangingProducer() {
    var adapter = successfulAdapter(); var resource = mock(Resource.class);
    when(resource.getUrn()).thenReturn("test:local:resource:data");
    var observation = new ObservationImpl();
    var full = Geometry.create("T0(1){ttype=PHYSICAL,tstart=1000,tend=10000}");
    var fragment = Geometry.create("T0(1){ttype=PHYSICAL,tstart=1000,tend=5000}");
    observation.setGeometry(full); observation.setObservable(mock(Observable.class));
    var scope = mock(ContextScope.class);
    when(adapter.hasContextualizer()).thenReturn(true);
    when(adapter.contextualize(resource, fragment, scope)).thenReturn(resource);
    var executor = new LocalAdapterExecutor(new CompiledDataflow.CallDescriptors(null, null, resource, adapter),
        observation, Map.of(), scope, new ShardExecution(() -> 1));
    assertTrue(executor.run(null, Map.of(), scope, new ContextualizationScopeImpl(observation, null, fragment)));
    verify(adapter).contextualize(resource, fragment, scope);
    verify(adapter).encode(eq(resource), same(fragment), isNull(), any(), isNull(),
        same(observation), same(observation.getObservable()), any(), any(), same(scope));
    assertSame(full, observation.getGeometry());
  }

  @Test void outputScannerGeometryStillWinsForAdapterContextualizationAndEncoding() {
    var adapter = successfulAdapter(); var resource = mock(Resource.class);
    when(resource.getUrn()).thenReturn("test:local:resource:data");
    var observation = new ObservationImpl(); observation.setGeometry(Geometry.UNIVERSAL);
    observation.setObservable(mock(Observable.class)); var scope = mock(ContextScope.class);
    var fragment = Geometry.create("T0(1){ttype=PHYSICAL,tstart=1000,tend=5000}");
    var shard = Geometry.create("T0(1){ttype=PHYSICAL,tstart=2000,tend=3000}");
    var scanner = mock(org.integratedmodelling.klab.api.data.Storage.Scanner.class, RETURNS_DEEP_STUBS);
    when(scanner.shard().getGeometry()).thenReturn(shard);
    when(adapter.hasContextualizer()).thenReturn(true);
    when(adapter.contextualize(resource, shard, scope)).thenReturn(resource);
    var executor = new LocalAdapterExecutor(new CompiledDataflow.CallDescriptors(null, null, resource, adapter),
        observation, Map.of(), scope, new ShardExecution(() -> 1));
    assertTrue(executor.run(null, Map.of(org.integratedmodelling.klab.api.services.runtime.Dataflow.SELF_ID, scanner),
        scope, new ContextualizationScopeImpl(observation, null, fragment)));
    verify(adapter).contextualize(resource, shard, scope);
    verify(adapter).encode(eq(resource), same(shard), isNull(), any(), same(scanner),
        same(observation), same(observation.getObservable()), any(), any(), same(scope));
  }
}
