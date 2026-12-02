package org.integratedmodelling.klab.runtime.language;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.xtext.parser.IParser;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.lang.Contextualizable.Action;
import org.integratedmodelling.klab.api.lang.kim.KimModel;
import org.integratedmodelling.klab.api.lang.kim.KimNamespace;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.languages.KimStandaloneSetup;
import org.integratedmodelling.languages.NamespaceSyntaxImpl;
import org.integratedmodelling.languages.api.ParsedObject;
import org.integratedmodelling.languages.api.SemanticSyntax;
import org.integratedmodelling.languages.kim.Model;
import org.integratedmodelling.languages.validation.BasicObservableValidationScope;
import org.junit.jupiter.api.Test;

class ModelActionLanguageTest {
  private static final IParser PARSER =
      new KimStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);

  private static KimNamespace parse(String declaration) {
    var parsed = PARSER.parse(new StringReader("namespace examples.hydrology version 1.0; " + declaration));
    assertFalse(parsed.hasSyntaxErrors(), () -> parsed.getSyntaxErrors().toString());
    var scope = new BasicObservableValidationScope() {
      @Override public ConceptDescriptor getConceptDescriptor(String urn) {
        var parts = urn.split(":");
        var type = switch (parts[1]) {
          case "WaterRouting" -> SemanticSyntax.Type.PROCESS;
          case "Reservoir" -> SemanticSyntax.Type.SUBJECT;
          default -> SemanticSyntax.Type.VOLUME;
        };
        return new ConceptDescriptor(parts[0], parts[1], type, urn, "fixture", false, false);
      }
    };
    var source = new NamespaceSyntaxImpl((Model) parsed.getRootASTElement(), scope) {
      @Override protected void logWarning(ParsedObject p, EObject o, EStructuralFeature f, String message) {}
      @Override protected void logError(ParsedObject p, EObject o, EStructuralFeature f, String message) {
        fail(message);
      }
    };
    return LanguageAdapter.INSTANCE.adaptNamespace(source, "fixture", new ArrayList<>(), 1);
  }

  private static KimModel model(KimNamespace namespace) {
    return (KimModel) namespace.getStatements().getFirst();
  }

  private static List<Notification> diagnostics(KimNamespace namespace) {
    var visitor = new KimNamespaceVisitor();
    visitor.visit(namespace);
    return visitor.getNotifications();
  }

  @Test void defaultOutputExplicitCodeNameAndNamedOutputBindTheSamePort() {
    for (var declaration : List.of("WaterBalance observing hydrology:PrecipitationVolume set to",
        "WaterBalance observing hydrology:PrecipitationVolume set water_balance to",
        "WaterBalance named balance observing hydrology:PrecipitationVolume set balance to")) {
      var ns = parse("model hydrology:" + declaration + " [precipitation_volume];");
      var model = model(ns);
      assertEquals("precipitation_volume", model.getDependencies().getFirst().getCodeName());
      var step = model.getContextualization().getFirst();
      assertSame(model.getObservables().getFirst(), step.getTarget());
      assertEquals(Action.SET, step.getAction());
      assertEquals("precipitation_volume", step.getExpression().getCode());
      assertTrue(diagnostics(ns).isEmpty());
    }
  }

  @Test void proceduresSurviveParsingHaveNoValueTargetAndDoNotSupplyAQuality() {
    for (var clause : List.of("do [precipitation - evapotranspiration]", "[precipitation - evapotranspiration]")) {
      var ns = parse("model hydrology:WaterBalance observing hydrology:PrecipitationVolume named precipitation,"
          + " hydrology:EvapotranspirationVolume named evapotranspiration " + clause + ";");
      var step = model(ns).getContextualization().getFirst();
      assertEquals(Action.DO, step.getAction());
      assertNull(step.getTarget());
      assertNull(step.getTargetId());
      var issues = diagnostics(ns);
      assertEquals(List.of(ModelActionValidation.MISSING_QUALITY_VALUE),
          issues.stream().map(Notification::getMessage).toList());
      assertEquals(step.getOffsetInDocument(), issues.getFirst().getLexicalContext().getOffsetInDocument());
    }
  }

  @Test void expressionSourceAndCommaTailsKeepTheirOwnKindsAcrossTransport() throws Exception {
    var ns = parse("model [3] as hydrology:WaterBalance, hydrology:StoredVolume named storage "
        + "do [record()] , storage to [2];");
    var mapper = JacksonConfiguration.newObjectMapper();
    var restored = mapper.readValue(mapper.writeValueAsBytes(ns), KimNamespace.class);
    for (var source : List.of(ns, restored)) {
      var steps = model(source).getContextualization();
      assertEquals(List.of(Action.SET, Action.DO, Action.SET),
          steps.stream().map(Contextualizable::getAction).toList());
      assertEquals(List.of("3", "record()", "2"), steps.stream().map(s -> s.getExpression().getCode()).toList());
      assertEquals("storage", steps.get(2).getTargetId());
      assertTrue(diagnostics(source).isEmpty());
    }
  }

  @Test void processAssignmentsAndRatesUseDeclaredQualityNamesAndRejectWrongTargets() {
    var ns = parse("model hydrology:WaterRouting, hydrology:StoredVolume "
        + "observing hydrology:NetInflowRate named inflow_rate "
        + "do [record()] set stored_volume to [2] integrate stored_volume as [inflow_rate];");
    var steps = model(ns).getContextualization();
    assertEquals(List.of(Action.DO, Action.SET, Action.INTEGRATE),
        steps.stream().map(Contextualizable::getAction).toList());
    assertSame(model(ns).getObservables().get(1), steps.get(2).getTarget());
    assertTrue(diagnostics(ns).isEmpty());
    for (var invalid : List.of("model hydrology:WaterRouting set to [1];",
        "model hydrology:Reservoir set to [1];",
        "model hydrology:WaterRouting, hydrology:StoredVolume set missing to [1];",
        "model hydrology:WaterBalance integrate water_balance as [2];",
        "model hydrology:WaterRouting observing a:StoredVolume, b:StoredVolume set stored_volume to [1];")) {
      assertFalse(diagnostics(parse(invalid)).isEmpty(), invalid);
    }
    assertTrue(diagnostics(parse("model hydrology:WaterRouting observing a:StoredVolume named upstream,"
        + " b:StoredVolume named downstream set downstream to [upstream];")).isEmpty());
  }

  @Test void commaSeparatedClausesPreserveTheirTargetsOrderAndSetPhase() {
    var quality = parse("model hydrology:WaterBalance, hydrology:StoredVolume "
        + "on transition set to [1], stored_volume to [2];");
    var assignments = model(quality).getContextualization();
    assertEquals(2, assignments.size());
    assertNull(assignments.getFirst().getTargetId());
    assertEquals("stored_volume", assignments.getLast().getTargetId());
    for (var assignment : assignments) {
      assertEquals(Action.SET, assignment.getAction());
      assertEquals(List.of("TRANSITION"),
          assignment.getMetadata().get(ConfigurationTerminationValidation.AUTHORED_PHASES));
    }

    var process = parse("model hydrology:WaterRouting, hydrology:StoredVolume, hydrology:WaterBalance "
        + "integrate stored_volume as [1], water_balance as [2];");
    var rates = model(process).getContextualization();
    assertEquals(List.of("stored_volume", "water_balance"), rates.stream().map(Contextualizable::getTargetId).toList());
    assertTrue(rates.stream().allMatch(step -> step.getAction() == Action.INTEGRATE));
    for (var invalid : List.of("set water-balance to [1]", "set to water_balance [1]",
        "integrate as [1]", "on transition do [record()]")) {
      assertTrue(PARSER.parse(new StringReader("namespace examples.hydrology version 1.0; "
          + "model hydrology:WaterBalance " + invalid + ";")).hasSyntaxErrors(), invalid);
    }
  }
}
