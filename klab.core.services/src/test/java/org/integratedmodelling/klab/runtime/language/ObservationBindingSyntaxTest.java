package org.integratedmodelling.klab.runtime.language;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.StringReader;
import java.util.List;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.integratedmodelling.languages.api.ParsedObject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.eclipse.xtext.parser.IParser;
import org.integratedmodelling.klab.api.lang.kim.KimModel;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.api.knowledge.ObservationBehavior;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.languages.KimStandaloneSetup;
import org.integratedmodelling.languages.NamespaceSyntaxImpl;
import org.integratedmodelling.languages.api.SemanticSyntax;
import org.integratedmodelling.languages.validation.BasicObservableValidationScope;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.lang.kim.KimNamespace;

class ObservationBindingSyntaxTest {
  @org.junit.jupiter.api.Test void declarationsSurviveTransport() {
    ServiceConfiguration.injectInstantiators();
    var parser = new KimStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
    var types = new BasicObservableValidationScope() {
      @Override public ConceptDescriptor getConceptDescriptor(String name) {
        if (name.equals("test:Agent")) return new ConceptDescriptor("test", "Agent", SemanticSyntax.Type.AGENT, "Agent", "", false, false);
        return super.getConceptDescriptor(name);
      }
    };
    var reasoner = mock(Reasoner.class);
    var scope = mock(ContextScope.class);
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    var concept = new org.integratedmodelling.common.knowledge.ConceptImpl();
    concept.setUrn("test:Agent");
    concept.setName("Agent");
    concept.getType().add(org.integratedmodelling.klab.api.knowledge.SemanticType.AGENT);
    var observable = org.integratedmodelling.common.knowledge.ObservableImpl.promote(concept, null);
    when(reasoner.resolveObservable(anyString())).thenReturn(observable);
    int cases = 0;
    for (String annotation : List.of("@bind(\"project.behaviors.monitor\")",
          "@bind(behavior = \"project.behaviors.monitor\")", "@bind(project.behaviors.monitor)")) {
      for (String statement : List.of("model each test:Agent;", "define observation person as { semantics: 'test:Agent' };",
          "define observer person as { semantics: 'test:Agent' };")) {
        var result = parser.parse(new StringReader("private namespace test.binding;\n" + annotation + "\n" + statement));
        assertFalse(result.hasSyntaxErrors(), annotation + " on " + statement);
        var root = (org.integratedmodelling.languages.kim.Model) result.getRootASTElement();
        new ResourceImpl(URI.createURI("memory:/binding.kim")).getContents().add(root);
        var syntax = new NamespaceSyntaxImpl(root, types) {
          @Override protected void logWarning(ParsedObject p, EObject o, EStructuralFeature f, String message) {}
          @Override protected void logError(ParsedObject p, EObject o, EStructuralFeature f, String message) {
            fail(message);
          }
        };
        var namespace = LanguageAdapter.INSTANCE.adaptNamespace(syntax, "project", List.of(), 1L);
        var restored = Utils.Json.parseObject(Utils.Json.asString(namespace), KimNamespace.class);
        var first = restored.getStatements().getFirst();
        var annotations = first instanceof KimModel model ? model.getAnnotations()
            : ((KimSymbolDefinition) first).getAnnotations();
        assertEquals(1, annotations.size());
        assertEquals("project.behaviors.monitor", ObservationBehavior.urn(annotations.iterator().next()));
        var observation = new Observation.NaiveBuilder(first, scope).make();
        var binding = first instanceof KimModel ? ObservationBehavior.annotation(observation.getAnnotations())
            : ObservationBehavior.definition(observation);
        assertEquals("project.behaviors.monitor", ObservationBehavior.urn(binding));
        cases++;
      }
    }
    assertEquals(9, cases);
  }
}
