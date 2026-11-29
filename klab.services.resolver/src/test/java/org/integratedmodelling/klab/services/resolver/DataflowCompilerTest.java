package org.integratedmodelling.klab.services.resolver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.integratedmodelling.common.lang.ContextualizableImpl;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.common.lang.ServiceInfoImpl;
import org.integratedmodelling.common.knowledge.ModelImpl;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.knowledge.observation.scale.Scale;
import org.integratedmodelling.klab.api.lang.ServiceInfo;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.resolver.Coverage;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.runtime.scale.CoverageImpl;
import org.integratedmodelling.klab.runtime.scale.ScaleImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;

class DataflowCompilerTest {

  @Test
  void aTransformerPipelineRequiresOneBaseBindingAndOnlyDeclaredIntermediatePorts() {
    var model = new ModelImpl();
    var graph = ResolutionGraph.create(mock(ContextScope.class));
    var first = new ServiceInfoImpl();
    var later = new ServiceInfoImpl();
    for (var name : java.util.List.of("test.frombase", "test.finish")) {
      var contextualizer = new ContextualizableImpl();
      contextualizer.setServiceCall(new ServiceCallImpl(name));
      model.getComputation().add(contextualizer);
    }
    graph.addServiceInfo("test.frombase", first);
    graph.addServiceInfo("test.finish", later);
    var base = new ServiceInfoImpl.ArgumentImpl();
    base.setName("source");
    base.getTags().add(ServiceInfo.Tag.INPUT);
    first.getInputs().add(base);
    var output = new ServiceInfoImpl.ArgumentImpl();
    output.setName("self");
    first.getOutputs().add(output);
    later.getOutputs().add(output);

    assertEquals("source", ResolutionCompiler.transformerBasePort(first, "base"));
    assertTrue(ResolutionCompiler.supportsTransformer(model, "base", graph));
    var unknown = new ServiceInfoImpl.ArgumentImpl();
    unknown.setName("unknown");
    later.getInputs().add(unknown);
    assertFalse(ResolutionCompiler.supportsTransformer(model, "base", graph));
    later.getInputs().clear();
    later.getOutputs().clear();
    assertFalse(ResolutionCompiler.supportsTransformer(model, "base", graph));
  }

  @Test
  void sharedUnresolvedEndpointCompilesOneProducerAndTwoNamedPorts() {
    var scope = mock(ContextScope.class);
    var scale = new ScaleImpl(Geometry.UNIVERSAL);
    var observable = mock(Observable.class);
    when(observable.getSemantics()).thenReturn(mock(org.integratedmodelling.klab.api.knowledge.Concept.class));
    var endpoint = new ObservationImpl();
    endpoint.setId(-2); endpoint.setObservable(observable); endpoint.setGeometry(scale);
    var strategy = mock(org.integratedmodelling.klab.api.knowledge.ObservationStrategy.class);
    var graph = ResolutionGraph.create(scope).createChild(endpoint, scale);
    graph.merge(graph.createChild(strategy, scale));
    var compiler = new DataflowCompiler(endpoint, graph, scope);
    var source = compiler.compileObservation(endpoint, scale, strategy, "source").getFirst();
    var target = compiler.compileObservation(endpoint, scale, strategy, "target").getFirst();
    assertEquals(Actuator.Type.OBSERVE, source.getActuatorType());
    assertEquals(Actuator.Type.REFERENCE, target.getActuatorType());
    assertEquals(source.getId(), target.getId());
    assertEquals("source", source.getName());
    assertEquals("target", target.getName());
  }

  @BeforeAll
  static void configure() { ServiceConfiguration.injectInstantiators(); }

  @Test
  void compilesTheRootNodeAndPreservesResolutionMetadata() throws Exception {
    var scope = mock(ContextScope.class);
    when(scope.getId()).thenReturn("context");

    var requested = mock(Observation.class);
    when(requested.getId()).thenReturn(-2L);
    when(requested.getName()).thenReturn("requested");

    var rootObservable = mock(Observable.class);
    when(rootObservable.is(SemanticType.COUNTABLE)).thenReturn(false);
    when(rootObservable.getName()).thenReturn("resolvedRoot");

    // Universal geometry is fully covered by definition; use an extent for fractional coverage.
    var rootScale = new ScaleImpl(Geometry.create("T0(1){tend=10,tstart=0,ttype=PHYSICAL}"));
    var root = new ObservationImpl();
    root.setId(42L);
    root.setName("root");
    root.setObservable(rootObservable);
    root.setGeometry(rootScale);

    var coverage = new CoverageImpl(rootScale, 0.75);
    var graph = ResolutionGraph.create(scope);
    var targetCoverage = ResolutionGraph.class.getDeclaredField("targetCoverage");
    targetCoverage.setAccessible(true);
    targetCoverage.set(graph, coverage);
    graph.graph().addVertex(root);

    var requirements = new ResourceSet();
    requirements.setWorkspace("test-workspace");
    graph.setDependencies(requirements);

    var dataflow = new DataflowCompiler(requested, graph, scope).compile();
    var chart = org.junit.jupiter.api.Assertions.assertInstanceOf(
        org.integratedmodelling.klab.api.documentation.FlowChart.class,
        dataflow.getMetadata().get(org.integratedmodelling.klab.api.data.Metadata.IM_RESOLUTION_GRAPH));
    chart.validate();
    assertEquals(1, chart.getRoot().getChildren().size());

    assertEquals(1, dataflow.getComputation().size());
    assertNotSame(root, dataflow.getComputation().getFirst().getObservation());
    assertFalse(dataflow.getComputation().getFirst().getObservation().getGeometry() instanceof Scale);
    assertEquals(Actuator.Type.REFERENCE, dataflow.getComputation().getFirst().getActuatorType());
    assertFalse(dataflow.getCoverage() instanceof Scale);
    assertFalse(dataflow.getCoverage() instanceof Coverage);
    assertEquals(requirements, dataflow.getRequirements());
    assertEquals(
        0.75,
        ((org.integratedmodelling.common.runtime.DataflowImpl) dataflow).getResolvedCoverage());
  }
}
