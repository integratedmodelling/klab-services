package org.integratedmodelling.klab.services.resolver;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.StringReader;
import java.util.List;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.eclipse.xtext.parser.IParser;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.klab.api.knowledge.ObservationStrategy;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.kim.KimModel;
import org.integratedmodelling.klab.api.lang.kim.KimNamespace;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.runtime.language.LanguageAdapter;
import org.integratedmodelling.klab.runtime.language.ModelValidationGate;
import org.integratedmodelling.klab.runtime.language.SourceModelMapper;
import org.integratedmodelling.klab.utilities.Utils;
import org.integratedmodelling.languages.KimStandaloneSetup;
import org.integratedmodelling.languages.NamespaceSyntaxImpl;
import org.integratedmodelling.languages.api.ParsedObject;
import org.integratedmodelling.languages.api.SemanticSyntax;
import org.integratedmodelling.languages.kim.Model;
import org.integratedmodelling.languages.validation.BasicObservableValidationScope;

/** Compile the selected source model with the resolver's normal producer and URN encoding. */
public final class RasterModelFixture {
  private RasterModelFixture() {}

  public static Actuator compile(Observation quality, ContextScope scope) {
    var parser = new KimStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
    var parsed = parser.parse(new StringReader("""
        private namespace test.maps version 1.0;
        model test.data:maps:relief:r2021,
              test.data:maps:relief:r2011,
              test.data:maps:relief:r2015
          as test:Relief;
        """));
    assertFalse(parsed.hasSyntaxErrors());
    var document = (Model) parsed.getRootASTElement();
    new ResourceImpl(URI.createURI("memory:/maps.kim")).getContents().add(document);
    var types = new BasicObservableValidationScope() {
      @Override public ConceptDescriptor getConceptDescriptor(String name) {
        return name.equals("test:Relief")
            ? new ConceptDescriptor("test", "Relief", SemanticSyntax.Type.QUANTITY, name, name, false, false)
            : super.getConceptDescriptor(name);
      }
    };
    var syntax = new NamespaceSyntaxImpl(document, types) {
      protected void logWarning(ParsedObject p, EObject o, EStructuralFeature f, String message) {}
      protected void logError(ParsedObject p, EObject o, EStructuralFeature f, String message) { fail(message); }
    };
    var adapted = LanguageAdapter.INSTANCE.adaptNamespace(syntax, "maps", List.of(), 1);
    var namespace = Utils.Json.parseObject(Utils.Json.asString(adapted), KimNamespace.class);
    var statement = assertInstanceOf(KimModel.class, namespace.getStatements().getFirst());
    var reasoner = scope.getService(Reasoner.class);
    when(reasoner.resolveObservable("test:Relief")).thenReturn(quality.getObservable());
    var capabilities = mock(Reasoner.Capabilities.class);
    when(capabilities.getServiceId()).thenReturn("reasoner");
    when(capabilities.getKnowledgeRevision()).thenReturn(1L);
    when(reasoner.capabilities(scope)).thenReturn(capabilities);
    var model = SourceModelMapper.load(statement, namespace, scope);
    var graph = ResolutionGraph.create(scope);
    graph.graph().addVertex(model);
    graph.admitModel(model, new ModelValidationGate.AdmissionReceipt(model.getUrn(), model.getNamespace(),
        "1", "b".repeat(64), ModelValidationGate.executableHash(model), "reasoner", 1, List.of()));
    var plan = new ActuatorImpl();
    plan.setId(quality.getId());
    plan.setName("relief");
    plan.setObservation(quality);
    plan.setActuatorType(Actuator.Type.RESOLVE);
    new DataflowCompiler(quality, graph, scope).compileModel(plan, quality, quality.getGeometry(),
        mock(ObservationStrategy.class), model, null);
    return plan;
  }
}
