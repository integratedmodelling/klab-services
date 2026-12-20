package org.integratedmodelling.klab.runtime.libraries;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.xtext.parser.IParser;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument.*;
import org.integratedmodelling.klab.api.lang.kim.KimModel;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.resources.adapters.ResourceAdapter;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.data.LocalResourceContextualizer;
import org.integratedmodelling.klab.runtime.language.LanguageAdapter;
import org.integratedmodelling.klab.runtime.language.ModelValidationGate;
import org.integratedmodelling.klab.runtime.language.SourceModelMapper;
import org.integratedmodelling.klab.services.base.BaseService;
import org.integratedmodelling.languages.KimStandaloneSetup;
import org.integratedmodelling.languages.NamespaceSyntaxImpl;
import org.integratedmodelling.languages.api.ParsedObject;
import org.integratedmodelling.languages.api.SemanticSyntax;
import org.integratedmodelling.languages.validation.BasicObservableValidationScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DataflowAdapterTest {
  private static final String URN = "local:test:demo:topography";
  private static final String SOURCE = """
      dataflow demo.reconstruction version 1.0 mode replay
      requires { worldview "original"; resource "local:test:demo:terrain"; };

      define observation basin {
        observable {{ geography:Region }};
        identity "ruaha";
        geometry "1";
      };
      define value raster type "text" as literal "local:test:demo:terrain";
      observe height as {{ geography:Elevation in m }} within basin using "demo.measure" {
        metadata {"artifactType": "NUMBER", "model": "demo.height", "unit": "m"};
        apply "klab.core.urn.resolver" version "1.0" (resource_urn = ref raster) output resultport;
      };
      """;

  @Test
  void resourceRoundTripPreservesPublicOutputNamesAndOriginalSemantics() {
    var descriptor = DataflowAdapter.fromSource(URN, SOURCE);
    var restored = Utils.Json.parseObject(Utils.Json.asString(descriptor), ResourceImpl.class);
    assertEquals("dataflow", restored.getAdapterType());
    assertEquals("*", restored.getGeometry().encode());
    assertEquals(SOURCE, restored.getParameters().get("source"));
    assertEquals(Artifact.Type.NUMBER, restored.getType());
    assertEquals(List.of("basin", "height"),
        restored.getOutputs().stream().map(Resource.Attribute::getName).toList());
    var metadata = restored.getMetadata();
    assertEquals("original", metadata.get("dataflow.requirement.0.identity"));
    assertEquals("ruaha", metadata.get("dataflow.output.basin.identity"));
    assertEquals("basin", metadata.get("dataflow.output.height.within"));
    assertEquals("geography:Elevation in m", metadata.get("dataflow.output.height.observable"));
    assertEquals("demo.measure", metadata.get("dataflow.output.height.strategy"));
    assertEquals("m", metadata.get("dataflow.output.height.metadata.unit"));
    assertEquals("demo.height", metadata.get("dataflow.output.height.metadata.model"));
    assertEquals("raster", metadata.get("dataflow.output.height.apply.resultport.input.resource_urn"));
    assertEquals(DataflowAdapter.document(descriptor), DataflowAdapter.document(restored));

    restored.getParameters().put("source", SOURCE.replace("height", "altitude"));
    restored.getMetadata().put("dc:contact", "scientist");
    DataflowAdapter.validate(restored);
    assertFalse(metadata.containsKey("dataflow.output.height.observable"));
    assertEquals("geography:Elevation in m", metadata.get("dataflow.output.altitude.observable"));
    assertEquals("scientist", metadata.get("dc:contact"));
  }

  @Test
  void scalarInputsAreOptionalTypedAndLocalToOneInvocation() {
    String source = """
        dataflow calibration version 1.0 mode replay;
        define value slope_detail type "integer" as literal 9;
        define value slope_range type "range" as literal "[0.0,80.0)";
        define value unused type "integer" as literal 9;
        observe terrain_plan as {{ geography:Region }} {
          @model("demo.slope")
          observe slope as {{ geography:Slope }} within terrain_plan {
            apply "terrain" version "1.0" (detail = ref slope_detail, limits = ref slope_range,
                roughness = literal 0.9, other = literal 0.9) output resultport;
          };
        };
        """;
    var resource = DataflowAdapter.fromSource(URN, source);
    var restored = Utils.Json.parseObject(Utils.Json.asString(resource), ResourceImpl.class);
    assertEquals(List.of("slope_detail", "slope_roughness", "slope_other"),
        restored.getInputs().stream().map(Resource.Attribute::getName).toList());
    assertTrue(restored.getInputs().stream().allMatch(a -> a.isOptional() && a.getType() == Artifact.Type.NUMBER));
    assertEquals("integer", restored.getMetadata().get("dataflow.input.slope_detail.type"));
    assertEquals("9", restored.getMetadata().get("dataflow.input.slope_detail.default"));
    assertEquals("terrain_plan", restored.getMetadata().get("dataflow.output.slope.actuatorParent"));
    assertEquals("demo.slope", restored.getMetadata().get("dataflow.output.slope.metadata.model"));
    var scope = mock(ContextScope.class);
    var target = mock(Observation.class);
    var runtime = mock(RuntimeService.class, withSettings().extraInterfaces(DataflowAdapter.Replayer.class));
    when(scope.getService(RuntimeService.class)).thenReturn(runtime);
    var invocations = new ArrayList<DataflowDocument>();
    when(((DataflowAdapter.Replayer) runtime).replay(any(), any(), any(), any(), any(), any(), any()))
        .thenAnswer(call -> invocations.add(call.getArgument(0, DataflowDocument.class)));
    var request = Urn.of(URN + "#slope_detail=4&slope_roughness=0.25");
    assertTrue(DataflowAdapter.encode(restored, Geometry.UNIVERSAL, target, null, scope, null, request));
    var changed = invocations.getFirst();
    assertEquals("4", ((NumberValue) ((ValueDefinition) changed.declarations().getFirst()).value()).value().toString());
    var args = ((ObservationStep) changed.declarations().getLast())
        .children().getFirst().computation().getFirst().arguments();
    assertEquals(0.25, ((NumberValue) args.get(2).value()).value().doubleValue());
    assertEquals(0.9, ((NumberValue) args.get(3).value()).value().doubleValue());
    assertThrows(IllegalArgumentException.class, () -> DataflowAdapter.encode(restored,
        Geometry.UNIVERSAL, target, null, scope, null, Urn.of(URN + "#slope_detail=4.5")));
    assertTrue(DataflowAdapter.encode(restored, Geometry.UNIVERSAL, target, null, scope, null, Urn.of(URN)));
    assertEquals(2, invocations.size());
    assertEquals(DataflowAdapter.document(resource), invocations.getLast());
    assertEquals(source, restored.getParameters().get("source"));

    var observable = mock(Observable.class);
    when(target.getObservable()).thenReturn(observable);
    when(observable.getUrn()).thenReturn("geography:Slope");
    var supplied = mock(Observation.class);
    when(supplied.getValue()).thenReturn(6);
    var adapter = mock(org.integratedmodelling.klab.api.services.resources.adapters.Adapter.class);
    when(adapter.encode(eq(restored), any(), any(), any(), any(), eq(target), eq(observable),
        any(), any(), eq(scope))).thenAnswer(call ->
            DataflowAdapter.encode(restored, Geometry.UNIVERSAL, target, call.getArgument(3), scope, null, request));
    var contextualizer = new LocalResourceContextualizer(adapter, restored, target,
        Map.of("slope_detail", supplied));
    assertTrue(contextualizer.contextualizeMember(null, null, scope, null, Geometry.UNIVERSAL));
    var detail = (ValueDefinition) invocations.getLast().declarations().getFirst();
    assertEquals("6", ((NumberValue) detail.value()).value().toString());
  }

  @Test
  void invalidOrIncompleteProgramsCannotBeImported() {
    assertThrows(IllegalArgumentException.class, () -> DataflowAdapter.fromSource(URN, "dataflow"));
    assertThrows(IllegalArgumentException.class, () -> DataflowAdapter.fromSource(URN,
        SOURCE.replace("mode replay", "mode adaptive")));
    assertThrows(IllegalArgumentException.class, () -> DataflowAdapter.fromSource(URN,
        SOURCE + "reference other to \"external\" as {{ geography:Region }};"));
    assertThrows(IllegalArgumentException.class, () -> DataflowAdapter.fromSource(URN,
        SOURCE.replace("literal \"local:test:demo:terrain\"",
            "payload \"external\" checksum \"digest\" media \"text/plain\"")));
    var resource = DataflowAdapter.fromSource(URN, SOURCE);
    resource.getParameters().put("output", "raster");
    assertThrows(IllegalArgumentException.class, () -> DataflowAdapter.validate(resource));
  }

  @Test
  void registeredAdapterDispatchesOneLocalReplayOnTheInvocationGeometry(@TempDir Path home)
      throws Exception {
    var host = mock(BaseService.class);
    when(host.serviceType()).thenReturn(KlabService.Type.RUNTIME);
    var capabilities = mock(KlabService.ServiceCapabilities.class);
    when(capabilities.getType()).thenReturn(KlabService.Type.RUNTIME);
    when(capabilities.getServiceId()).thenReturn("runtime");
    when(host.serviceId()).thenReturn("runtime");
    when(host.capabilities(null)).thenReturn(capabilities);
    var registry = ComponentRegistry.ownedBootstrap(host, null, home.resolve("registry"));
    try {
      registry.loadExtensions(DataflowAdapter.class.getPackageName());
      var scope = mock(ContextScope.class);
      var adapter = registry.getAdapter("dataflow", Version.ANY_VERSION, scope);
      assertNotNull(adapter);
      assertTrue(adapter.isEmbeddable());
      assertTrue(adapter.hasValidator(ResourceAdapter.Validator.LifecyclePhase.LocalImport));
      assertEquals(1, adapter.getAdapterInfo().getSplits());
      var runtime = mock(RuntimeService.class, withSettings().extraInterfaces(DataflowAdapter.Replayer.class));
      when(scope.getService(RuntimeService.class)).thenReturn(runtime);
      var replayer = (DataflowAdapter.Replayer) runtime;
      var resource = DataflowAdapter.fromSource(URN, SOURCE);
      resource.getMetadata().put("outputBindings", Map.of("height", "fake:Height"));
      var target = mock(Observation.class);
      var geometry = Geometry.create("S2(3,5)");
      var builder = mock(Data.Builder.class);
      var event = mock(Scheduler.Event.class);
      var urn = Urn.of(URN + "#output=height");
      var document = DataflowAdapter.document(resource);
      when(replayer.replay(document, scope, geometry, target, event, "height", Map.of()))
          .thenReturn(true);
      assertTrue(adapter.encode(resource, geometry, event, builder, null, target, null, urn, null, scope));
      verify(replayer).replay(document, scope, geometry, target, event, "height", Map.of());
      verifyNoMoreInteractions(replayer);
    } finally {
      registry.closeOwnedBootstrap();
    }
  }

  @Test
  void invocationCarriesOnlyFrozenNamedModelObservables() throws Exception {
    var parser = new KimStandaloneSetup().createInjector().getInstance(IParser.class);
    var parsed = parser.parse(new StringReader("""
        namespace demo.alternate version 1.0;
        model local:test:demo:topography as
          different:Altitude in m named height, different:Site named basin;
        """));
    assertFalse(parsed.hasSyntaxErrors(), parsed.getSyntaxErrors().toString());
    var errors = new ArrayList<String>();
    var types = new BasicObservableValidationScope() {
      public ConceptDescriptor getConceptDescriptor(String urn) {
        return new ConceptDescriptor("different", urn.substring(urn.indexOf(':') + 1),
            urn.equals("different:Site") ? SemanticSyntax.Type.SUBJECT : SemanticSyntax.Type.LENGTH,
            urn, "fixture", false, false);
      }
    };
    var syntax = new NamespaceSyntaxImpl(
        (org.integratedmodelling.languages.kim.Model) parsed.getRootASTElement(), types) {
      protected void logWarning(ParsedObject p, EObject o, EStructuralFeature f, String m) {}
      protected void logError(ParsedObject p, EObject o, EStructuralFeature f, String m) { errors.add(m); }
    };
    var namespace = LanguageAdapter.INSTANCE.adaptNamespace(syntax, "fixture", List.of(), 1L);
    assertTrue(errors.isEmpty(), errors.toString());
    var scope = mock(ContextScope.class);
    var reasoner = mock(Reasoner.class);
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    when(reasoner.resolveObservable(anyString())).thenAnswer(call -> {
      var value = new ObservableImpl();
      var concept = new ConceptImpl();
      concept.setUrn(call.getArgument(0));
      value.setSemantics(concept);
      value.setUrn(call.getArgument(0));
      value.setStatedName("cached");
      return value;
    });
    var previous = Klab.INSTANCE.getConfiguration();
    Klab.INSTANCE.setConfiguration(mock(Klab.Configuration.class));
    org.integratedmodelling.klab.api.knowledge.Model model;
    try {
      model = SourceModelMapper.load((KimModel) namespace.getStatements().getFirst(), namespace, scope);
    } finally {
      Klab.INSTANCE.setConfiguration(previous);
    }
    assertEquals(1, model.getComputation().size());
    assertEquals(URN, model.getComputation().getFirst().getResourceUrns().getFirst().toString());
    var snapshot = ModelValidationGate.snapshot(model);
    ((ObservableImpl) model.getObservables().getLast()).setStatedName("height");
    assertThrows(IllegalArgumentException.class,
        () -> DataflowAdapter.outputBindings(ModelValidationGate.snapshot(model)));
    var bindings = DataflowAdapter.outputBindings(snapshot);
    assertEquals(Map.of("height", "different:Altitude in m", "basin", "different:Site"), bindings);
    var runtime = mock(RuntimeService.class, withSettings().extraInterfaces(DataflowAdapter.Replayer.class));
    when(scope.getService(RuntimeService.class)).thenReturn(runtime);
    var replayer = (DataflowAdapter.Replayer) runtime;
    var resource = DataflowAdapter.fromSource(URN, SOURCE);
    var target = mock(Observation.class);
    var observable = mock(Observable.class);
    when(target.getObservable()).thenReturn(observable);
    when(observable.getUrn()).thenReturn("different:Altitude in m");
    var geometry = Geometry.create("1");
    var adapter = mock(org.integratedmodelling.klab.api.services.resources.adapters.Adapter.class);
    var scanner = mock(Storage.Scanner.class);
    var event = mock(Scheduler.Event.class);
    when(adapter.encode(eq(resource), eq(geometry), eq(event), any(), eq(scanner), eq(target),
        eq(observable), any(), any(), eq(scope))).thenAnswer(call ->
            DataflowAdapter.encode(resource, geometry, target, call.getArgument(3), scope,
                event, call.getArgument(7)));
    when(replayer.replay(any(), eq(scope), eq(geometry), eq(target), eq(event),
        isNull(), eq(bindings))).thenReturn(true);
    var contextualizer = new LocalResourceContextualizer(adapter, resource, target, Map.of(), bindings);
    assertTrue(contextualizer.contextualize(scanner, event, scope, null, geometry));
    verify(replayer).replay(any(), eq(scope), eq(geometry), eq(target), eq(event),
        isNull(), eq(bindings));
  }
}
