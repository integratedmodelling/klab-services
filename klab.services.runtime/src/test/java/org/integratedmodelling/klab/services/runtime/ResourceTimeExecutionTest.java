package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.List;
import java.util.Map;
import org.integratedmodelling.common.knowledge.ResourceGeometry;
import org.integratedmodelling.common.knowledge.ResourceTime;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler.TransitionEvent;
import org.junit.jupiter.api.*;

class ResourceTimeExecutionTest {
  @BeforeAll static void configure() { ServiceConfiguration.injectInstantiators(); }

  @Test void scheduledBindingsAndInitializationUseOnlyTheSelectedStep() {
    var source = new ResourceImpl();
    source.setUrn("test:reader:data:rain");
    source.setAdapterType("raster");
    source.setGeometry(Geometry.create("T1{ttype=grid,tstart=1000,tunit=second,tscope=1,tpolicy=physical}"));
    var target = Geometry.create("T1(5){ttype=grid,tstart=1000,tend=5000,tunit=second,tscope=1}");
    var declaration = new ResourceTime.Declaration(ResourceGeometry.timeline(source.getGeometry()),
        true, 0, "", "raster");
    var plan = new ResourceTime.Plan(source.getUrn(), declaration, new ResourceTime.Support(List.of(
        new ResourceTime.Span(1000, 3000, 1000, "a"), new ResourceTime.Span(4000, 5000, 4000, "b"))));
    var actuator = new ActuatorImpl();
    actuator.getData().put(ResourceTime.PLAN + 0, Utils.Json.asString(plan));
    var execution = new ResourceExecution(ResourceExecution.read(actuator, 0), target, source);
    var whole = new ResourceTime.Plan(source.getUrn(), declaration, new ResourceTime.Support(
        List.of(new ResourceTime.Span(1000, 5000, 1000, "whole"))));
    assertEquals(5000L, new ResourceExecution(whole, target, source, false).selected(null).end());
    assertNull(new ResourceExecution(plan, target, source, false).selected(null));
    var adapter = mock(Adapter.class);
    when(adapter.hasContextualizer()).thenReturn(true);
    when(adapter.encode(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(true);
    var observation = new ObservationImpl();
    observation.setGeometry(target);
    observation.setObservable(mock(Observable.class));
    var scope = mock(ContextScope.class);
    var executor = new LocalAdapterExecutor(new CompiledDataflow.CallDescriptors(null, null, source, adapter),
        observation, Map.of(), scope, new ShardExecution(() -> 1));
    executor.resourceExecution = execution;
    assertEquals(2000L, execution.selected(null).end());
    assertTrue(executor.run(null, Map.of(), scope, new ContextualizationScopeImpl(observation, null)));
    verify(adapter).encode(argThat(r -> "a".equals(r.getMetadata().get(ResourceTime.BINDING))),
        argThat(g -> ResourceGeometry.timeline(g).end() == 2000L), isNull(), any(), any(), any(), any(), any(), any(), any());
    assertNull(execution.selected(new TransitionEvent("gap", 3000, 4000, null)));
    assertNull(execution.selected(new TransitionEvent("overlap", 2000, 4000, null)));
    var last = new TransitionEvent("last", 4000, 5000, null);
    assertTrue(executor.run(last, Map.of(), scope, new ContextualizationScopeImpl(observation, last)));
    verify(adapter).encode(argThat(r -> "b".equals(r.getMetadata().get(ResourceTime.BINDING))),
        argThat(g -> ResourceGeometry.timeline(g).start() == 4000L), same(last), any(), any(), any(), any(), any(), any(), any());
    verify(adapter, never()).contextualize(any(), any(), any());
    assertFalse(source.getMetadata().containsKey(ResourceTime.BINDING));
    source.setTimestamp(1);
    assertThrows(IllegalStateException.class, () -> new ResourceExecution(plan, target, source));
  }
}
