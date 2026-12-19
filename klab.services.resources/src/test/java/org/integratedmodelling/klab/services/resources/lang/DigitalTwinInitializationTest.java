package org.integratedmodelling.klab.services.resources.lang;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.util.List;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.eclipse.xtext.parser.IParser;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.geometry.impl.GeometryImpl;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationBuilderImpl;
import org.integratedmodelling.klab.api.knowledge.organization.impl.ProjectImpl;
import org.integratedmodelling.klab.api.lang.kim.KimNamespace;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;
import org.integratedmodelling.klab.api.settings.DigitalTwinInitialization;
import org.integratedmodelling.klab.api.settings.DigitalTwinInitialization.Kind;
import org.integratedmodelling.klab.api.settings.DigitalTwinInitialization.Step;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.language.LanguageAdapter;
import org.integratedmodelling.languages.KimStandaloneSetup;
import org.integratedmodelling.languages.NamespaceSyntaxImpl;
import org.integratedmodelling.languages.api.ParsedObject;
import org.integratedmodelling.languages.api.SemanticSyntax;
import org.integratedmodelling.languages.kim.Model;
import org.integratedmodelling.languages.validation.BasicObservableValidationScope;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class DigitalTwinInitializationTest {
  private static final String PROJECT = "example.water.basin";
  private static IParser parser;

  @BeforeAll static void configure() {
    ServiceConfiguration.injectInstantiators();
    parser = new KimStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
  }

  @Test void plansRealDeclarationsInPhaseOrderAndPreservesSourceOrderForTies() {
    var code = """
        project private namespace water.basin;
        define flag as true;
        @init
        define observation region as { semantics: earth:Region };
        @init(order=2)
        define table summary as { version: 1 };
        @init(order=-2)
        define resource input as "local:example:data";
        @init(order=-9)
        define observer analyst as { semantics: society:HumanIndividual };
        @init(order=12)
        define grid lattice as { anchor: "POINT (1 2)" span: 50.m };
        @init(order=4)
        model 5 as physical:Conductance;
        """;
    var side = parse(PROJECT, "namespace water.other; @init(order=\"wrong\") define flag as true;");
    var plan = DigitalTwinInitialization.plan(project(PROJECT, side, parse(PROJECT, code)));
    assertTrue(plan.diagnostics().isEmpty(), plan.diagnostics().toString());
    assertEquals("water.basin", plan.rootNamespace());
    assertTrue(plan.rootPresent());
    assertEquals(List.of(Kind.GRID, Kind.OBSERVER, Kind.RESOURCE, Kind.OBSERVATION, Kind.TABLE, Kind.MODEL),
        plan.steps().stream().map(Step::kind).toList());
    assertEquals(List.of(12, -9, -2, 2, 2, 4), plan.steps().stream().map(Step::order).toList());
    assertEquals(List.of(6, 5, 4, 2, 3, 7), plan.steps().stream().map(Step::declaration).toList());
    assertTrue(plan.steps().stream().allMatch(step -> step.offset() >= 0 && step.length() > 0));
  }

  @Test void observerPreviewRetainsTheAuthoredGridAcrossSourceTransport() {
    var namespace = parse(PROJECT, """
        namespace water.basin;
        @init
        define observer analyst as {
          semantics: society:HumanIndividual
          time: { start: 2024, end: 2025, step: 1.day, realtime: true }
          occupied: { space: { shape: "EPSG:4326 POINT (32.6 -5.2)" } }
        };
        define observer live as {
          semantics: society:HumanIndividual
          time: { start: 2024, step: 1.day, realtime: true }
        };
        """);
    var symbol = (KimSymbolDefinition) namespace.getStatements().getFirst();
    var geometry = ObservationBuilderImpl.declaredGeometry(symbol);
    assertNull(geometry.dimension(Geometry.Dimension.Type.SPACE));
    var parameters = geometry.dimension(Geometry.Dimension.Type.TIME).getParameters();
    assertEquals(true, parameters.get(GeometryImpl.PARAMETER_TIME_REALTIME));
    assertEquals("day", parameters.get(GeometryImpl.PARAMETER_TIME_SCOPE_UNIT));
    var copy = Utils.Json.parseObject(Utils.Json.asString(project(PROJECT, namespace)), ProjectImpl.class);
    var transported = (KimSymbolDefinition) copy.getNamespaces().getFirst().getStatements().getFirst();
    assertEquals(geometry.encode(), ObservationBuilderImpl.declaredGeometry(transported).encode());
    var live = (KimSymbolDefinition) copy.getNamespaces().getFirst().getStatements().getLast();
    assertTrue(ObservationBuilderImpl.endsAtDeployment(live));
    var liveTime = ObservationBuilderImpl.declaredGeometry(live).dimension(Geometry.Dimension.Type.TIME);
    assertEquals(parameters.get(GeometryImpl.PARAMETER_TIME_START),
        liveTime.getParameters().get(GeometryImpl.PARAMETER_TIME_START));
    assertTrue(liveTime.getParameters().get(GeometryImpl.PARAMETER_TIME_END, Long.class) <= System.currentTimeMillis());
  }

  @Test void rejectsUnsupportedAnnotationsAndDuplicateGridAndObserverDeclarations() {
    var code = """
        namespace water.basin;
        @init @init(order=1) define observation twice as { semantics: earth:Region };
        @init(order=1.5) define observation fractional as { semantics: earth:Region };
        @init(order="2") define observation quoted as { semantics: earth:Region };
        @init(order=1, order=2) define observation repeated as { semantics: earth:Region };
        @init(rank=1) define observation badorder as { semantics: earth:Region };
        @init define query unsupported as { semantics: earth:Region };
        @init define grid first as { anchor: "POINT (1 2)" span: 20.m };
        @init define grid second as { anchor: "POINT (1 2)" span: 40.m };
        @init define observer firstobserver as { semantics: society:HumanIndividual };
        @init define observer secondobserver as { semantics: society:HumanIndividual };
        """;
    var authored = project(PROJECT, parse(PROJECT, code));
    var plan = DigitalTwinInitialization.plan(authored);
    assertTrue(plan.steps().isEmpty());
    assertEquals(8, plan.diagnostics().size(), plan.diagnostics().toString());
    assertTrue(plan.diagnostics().stream().allMatch(item -> item.offset() >= 0 && item.length() > 0));
    assertTrue(plan.diagnostics().stream().anyMatch(item -> item.message().contains("only one @init annotation")));
    assertTrue(plan.diagnostics().stream().anyMatch(item -> item.message().contains("@init grid")));
    assertTrue(plan.diagnostics().stream().anyMatch(item -> item.message().contains("@init observer")));
    var transported = Utils.Json.parseObject(Utils.Json.asString(authored), ProjectImpl.class);
    assertEquals(plan, DigitalTwinInitialization.plan(transported));
  }

  @Test void missingRootEmptyPlanAndForeignRootAreDistinct() {
    var parsed = parse(PROJECT, "namespace water.basin; define flag as true;");
    assertTrue(DigitalTwinInitialization.plan(project(PROJECT, parsed)).rootPresent());
    assertTrue(DigitalTwinInitialization.plan(project(PROJECT, parsed)).steps().isEmpty());
    assertFalse(DigitalTwinInitialization.plan(project(PROJECT, parse("foreign", "namespace water.basin;"))).rootPresent());
    assertNull(DigitalTwinInitialization.plan(project("single", parsed)).rootNamespace());
  }

  private static ProjectImpl project(String name, KimNamespace... namespaces) {
    var project = new ProjectImpl();
    project.setUrn(name);
    project.getNamespaces().addAll(List.of(namespaces));
    return project;
  }

  private static KimNamespace parse(String project, String source) {
    var parsed = parser.parse(new StringReader(source));
    var errors = new java.util.ArrayList<String>();
    parsed.getSyntaxErrors().forEach(node -> errors.add("Line " + node.getStartLine() + ": "
        + node.getSyntaxErrorMessage().getMessage()));
    assertFalse(parsed.hasSyntaxErrors(), errors.toString());
    var model = (Model) parsed.getRootASTElement();
    new ResourceImpl(URI.createURI("memory:/twin-initialization.kim")).getContents().add(model);
    var validation = new BasicObservableValidationScope() {
      @Override public ConceptDescriptor getConceptDescriptor(String urn) {
        var parts = urn.split(":");
        var type = switch (urn) {
          case "earth:Region" -> SemanticSyntax.Type.SUBJECT;
          case "society:HumanIndividual" -> SemanticSyntax.Type.AGENT;
          default -> SemanticSyntax.Type.LENGTH;
        };
        return new ConceptDescriptor(parts[0], parts[1], type, urn, "fixture", false, false);
      }
    };
    return LanguageAdapter.INSTANCE.adaptNamespace(new NamespaceSyntaxImpl(model, validation) {
      @Override protected void logWarning(ParsedObject target, EObject object, EStructuralFeature feature, String message) {}
      @Override protected void logError(ParsedObject target, EObject object, EStructuralFeature feature, String message) {}
    }, project, List.of(), 1L);
  }
}
