package org.integratedmodelling.klab.services.resources.lang;

import org.integratedmodelling.klab.runtime.language.LanguageAdapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.eclipse.xtext.parser.IParser;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.languages.KimStandaloneSetup;
import org.integratedmodelling.languages.NamespaceSyntaxImpl;
import org.integratedmodelling.languages.api.ParsedObject;
import org.integratedmodelling.languages.api.SemanticSyntax;
import org.integratedmodelling.languages.kim.Model;
import org.integratedmodelling.languages.validation.LanguageValidationScope;
import org.integratedmodelling.klab.api.lang.kim.KimLookupTable;
import org.integratedmodelling.klab.api.lang.kim.KimModel;
import org.integratedmodelling.klab.api.lang.kim.KimNamespace;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.runtime.language.KimNamespaceVisitor;
import org.junit.jupiter.api.Test;

class LookupTableLanguageAdapterTest {

  @Test
  void mappingUrnsSurviveParsingAdaptationAndTransport() throws Exception {
    var parsed = syntax("""
        private namespace test.external version 1.0;
        model type of test:CoverType observing test:CoverCode named code
          classified according to atlas:stats:lab:legend@1.0.0#profile=forest;
        model test:Score observing test:CoverClass named cover, test:ZoneId named zone
          lookup(cover,zone,?,*) into atlas:stats:lab:scores#profile=summer;
        model test:Index observing test:CoverCode named code
          on transition classified according to atlas:stats:lab:legend;
        """);
    var namespace = LanguageAdapter.INSTANCE.adaptNamespace(parsed,"test-project", List.of(),1L);
    var mapper = JacksonConfiguration.newObjectMapper();
    var saved = mapper.readValue(mapper.writeValueAsBytes(namespace),KimNamespace.class);
    var codes = ((KimModel)saved.getStatements().getFirst()).getContextualization().getFirst();
    assertEquals("atlas:stats:lab:legend@1.0.0#profile=forest",codes.getMappingReference().invocation());
    assertEquals("CODES",codes.getMappingReference().role().name());
    assertTrue(codes.getResourceUrns().isEmpty());
    var lookup = ((KimModel)saved.getStatements().get(1)).getContextualization().getFirst();
    assertEquals("atlas:stats:lab:scores#profile=summer",lookup.getMappingReference().invocation());
    assertEquals("LOOKUP",lookup.getMappingReference().role().name());
    assertEquals(List.of("cover","zone","?","*"),lookup.getMappingReference().arguments());
    var timed = ((KimModel)saved.getStatements().getLast()).getContextualization().getFirst();
    assertTrue(mapper.writeValueAsString(timed).contains("TRANSITION"));
    var visitor = new KimNamespaceVisitor();
    visitor.visit(saved);
    var errors = visitor.getNotifications().stream().map(Notification::getMessage).toList();
    // Only the third model has a numeric output instead of type of X.
    assertEquals(1,errors.stream().filter(message -> message.contains("type of X")).count(),errors.toString());
    assertFalse(errors.stream().anyMatch(message -> message.contains("lookup dependency")),errors.toString());
  }

  @Test
  void resourceDiscretizationReportsAnError() throws Exception {
    var namespace = LanguageAdapter.INSTANCE.adaptNamespace(syntax("""
        private namespace test.invalid version 1.0;
        model test:Index discretized according to atlas:stats:lab:legend;
        """),"test-project", List.of(),1L);
    assertTrue(namespace.getNotifications().stream().anyMatch(n -> n.getMessage().contains("discretized")));
  }

  @Test
  void publishedMosaicAndItsDirectClassificationSurviveNamespaceStorage() throws Exception {
    var prefix = "im.resources-main:eu.land:im.data.global:im-data-global-landcover.";
    var members = List.of(
        prefix + "clc2000acc_v2018_20_4326",
        prefix + "clc2006acc_v2018_20",
        prefix + "clc2012acc_v2018_20_4326",
        prefix + "clc2018acc_v2018_20_4326");
    var mapping = "resources.example:staging:eu.land.legends:imod.corine.latest";
    var parsed = syntax("""
        namespace data.land.eu.corine version 1.0 using land;
        model %s as type of land:LandCover
          classified according to %s;
        """.formatted(String.join(",\n      ", members), mapping));
    var namespace = LanguageAdapter.INSTANCE.adaptNamespace(parsed, "test-project", List.of(), 1L);
    var mapper = JacksonConfiguration.newObjectMapper();
    var restored = mapper.readValue(mapper.writeValueAsBytes(namespace), KimNamespace.class);
    assertEquals(1, restored.getStatements().size());
    var cover = assertInstanceOf(KimModel.class, restored.getStatements().getFirst());
    assertEquals(members, cover.getResourceUrns().stream().map(Object::toString).toList());
    assertTrue(cover.getDependencies().isEmpty());
    assertEquals(1, cover.getContextualization().size());
    assertEquals(mapping, cover.getContextualization().getFirst().getMappingReference().invocation());
  }

  @Test
  void savedMosaicPreservesEveryInvocationInDeclarationOrder() throws Exception {
    var namespace = LanguageAdapter.INSTANCE.adaptNamespace(syntax("""
        private namespace test.mosaic version 1.0;
        model public.data:climate:maps:rain2021 {band: 2},
              public.data:climate:maps:rain2015 {band: 2}
          as test:Rainfall in mm;
        """), "test-project", List.of(), 1L);
    var mapper = JacksonConfiguration.newObjectMapper();
    var restored = mapper.readValue(mapper.writeValueAsBytes(namespace), KimNamespace.class);
    var model = assertInstanceOf(KimModel.class, restored.getStatements().getFirst());
    assertEquals(List.of("rain2021", "rain2015"),
        model.getResourceUrns().stream().map(urn -> urn.getResourceId()).toList());
    assertEquals(List.of("2", "2"),
        model.getResourceUrns().stream().map(urn -> urn.getParameters().get("band")).toList());
  }

  @Test
  void savedResourceInvocationRetainsInlineAndExplicitSelectors() throws Exception {
    var namespace = LanguageAdapter.INSTANCE.adaptNamespace(syntax("""
        private namespace test.opendata version 1.0;
        model klab:opendata:osm:points#amenity=cafe { query: 'n[name="A&B"]' } as each test:Place;
        model klab:opendata:eonet:severeStorms as each test:Storm;
        model klab:opendata:gdacs:EQ as each test:Earthquake;
        model klab:opendata:gdacs:all {
          start: '2024-01-01', end: '2024-01-31', alertlevel: 'Orange;Red', predicate.eq: 'hazard:Seismic'
        } as each test:Disaster;
        model klab:opendata:eonet:wildfires { source: 'InciWeb' } as each test:Wildfire;
        model klab:opendata:usgs:earthquakes { start: '2019-07-06', end: '2019-07-06', minmagnitude: 7 } as each test:Earthquake;
        model klab:opendata:gbif:occurrences { taxon: 'FAUNA:5WZLF', qualifyTaxon: true, limit: 25 } as each test:Occurrence;
        model klab:opendata:gbif:occurrences { authority: 'FAUNA' } as each test:Occurrence;
        """), "test-project", List.of(), 1L);
    var mapper = JacksonConfiguration.newObjectMapper();
    var restored = mapper.readValue(mapper.writeValueAsBytes(namespace), KimNamespace.class);
    var model = assertInstanceOf(KimModel.class, restored.getStatements().getFirst());
    var urn = model.getResourceUrns().getFirst();
    var invocation = org.integratedmodelling.klab.api.knowledge.Urn.of(urn.toInvocationString());
    assertEquals(java.util.Map.of("amenity", "cafe", "query", "n[name=\"A&B\"]"), invocation.getParameters());
    assertEquals("severeStorms", ((KimModel) restored.getStatements().get(1)).getResourceUrns().getFirst().getResourceId());
    assertEquals("EQ", ((KimModel) restored.getStatements().get(2)).getResourceUrns().getFirst().getResourceId());
    var all = ((KimModel) restored.getStatements().get(3)).getResourceUrns().getFirst();
    assertEquals("all", all.getResourceId());
    assertEquals("Orange;Red", all.getParameters().get("alertlevel"));
    assertEquals("hazard:Seismic", all.getParameters().get("predicate.eq"));
    var wildfire = ((KimModel) restored.getStatements().get(4)).getResourceUrns().getFirst();
    assertEquals("InciWeb", wildfire.getParameters().get("source"));
    var quake = ((KimModel) restored.getStatements().get(5)).getResourceUrns().getFirst();
    assertEquals("7", quake.getParameters().get("minmagnitude"));
    var occurrences = ((KimModel) restored.getStatements().get(6)).getResourceUrns().getFirst();
    assertEquals(java.util.Map.of("taxon", "FAUNA:5WZLF", "qualifyTaxon", "true", "limit", "25"),
        occurrences.getParameters());
    assertEquals("FAUNA", ((KimModel) restored.getStatements().get(7)).getResourceUrns().getFirst()
        .getParameters().get("authority"));
  }

  @Test
  void savedMultiOutputModelRestoresNamedPortsAndSettings(
      @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
    var file = directory.resolve("atomic.kim");
    java.nio.file.Files.writeString(file, """
        private namespace test.atomic version 1.0;

        model test:AdjustedElevation in m,
              test:ElevationOffset in m named adjustment
          observing test:Elevation optional in m named elevation
          using example.terrain.adjust(amount = 2);
        """);
    for (int open = 0; open < 2; open++) {
      var namespace = LanguageAdapter.INSTANCE.adaptNamespace(
          syntax(java.nio.file.Files.readString(file)), "test-project", List.of(), 1L);
      var model = assertInstanceOf(KimModel.class, namespace.getStatements().getFirst());
      assertEquals(2, model.getObservables().size());
      assertEquals("adjustment", model.getObservables().get(1).getFormalName());
      assertEquals("elevation", model.getDependencies().getFirst().getFormalName());
      assertTrue(model.getDependencies().getFirst().isOptional());
      var call = model.getContextualization().getFirst().getServiceCall();
      assertEquals("example.terrain.adjust", call.getUrn());
      assertEquals(2, ((Number) call.getParameters().get("amount")).intValue());
    }
  }

  @Test
  void adaptsAndTransportsAForwardReferenceToTheStagingTable() throws Exception {
    var syntax = syntax(source());
    var namespace = LanguageAdapter.INSTANCE.adaptNamespace(syntax, "test-project", List.of(), 1L);

    var model = assertInstanceOf(KimModel.class, namespace.getStatements().get(0));
    var lookup = model.getContextualization().getFirst().getLookupTable();
    assertTable(lookup);
    assertEquals(
        "staging.vxii.test.lut.basic.RECREATION_OPPORTUNITY_TABLE", lookup.getUrn());

    var definition = assertInstanceOf(KimSymbolDefinition.class, namespace.getStatements().get(1));
    assertTable(assertInstanceOf(KimLookupTable.class, definition.getValue()));

    var mapper = JacksonConfiguration.newObjectMapper();
    var transported =
        mapper.readValue(
            mapper.writerFor(KimNamespace.class).writeValueAsString(namespace), KimNamespace.class);
    var transportedModel = (KimModel) transported.getStatements().get(0);
    assertTable(transportedModel.getContextualization().getFirst().getLookupTable());
  }

  @Test
  void invalidContextualizationTargetReachesTheKimVisitorOnce() {
    var namespace =
        LanguageAdapter.INSTANCE.adaptNamespace(
            syntax(
                """
                private namespace test.invalid.target version 1.0;

                model test:Score
                  observing test:Elevation
                  set unbound_target to [1];
                """),
            "test-project",
            List.of(),
            1L);

    var model = assertInstanceOf(KimModel.class, namespace.getStatements().getFirst());
    assertEquals(1, model.getContextualization().size());
    assertTrue(model.getNotifications().isEmpty());
    assertTrue(namespace.getNotifications().isEmpty());

    var visitor = new KimNamespaceVisitor();
    visitor.visit(namespace);
    var errors =
        visitor.getNotifications().stream()
            .filter(notification -> notification.getLevel() == Notification.Level.Error)
            .filter(
                notification ->
                    notification
                        .getMessage()
                        .contains("Unknown contextualization target unbound_target"))
            .toList();
    assertEquals(1, errors.size());
  }

  @Test
  void processAssignmentCanTargetAnObservingDependency() {
    var namespace =
        LanguageAdapter.INSTANCE.adaptNamespace(
            syntax(
                """
                private namespace test.process.target version 1.0;

                model test:Erosion
                  observing test:Elevation named elevation
                  set elevation to [1];
                """),
            "test-project",
            List.of(),
            1L);

    var model = assertInstanceOf(KimModel.class, namespace.getStatements().getFirst());
    assertEquals(1, model.getContextualization().size());
    assertEquals("elevation", model.getContextualization().getFirst().getTargetId());
    assertEquals(
        model.getDependencies().getFirst(), model.getContextualization().getFirst().getTarget());

    var visitor = new KimNamespaceVisitor();
    visitor.visit(namespace);
    assertFalse(
        visitor.getNotifications().stream()
            .anyMatch(n -> n.getMessage().contains("Unknown contextualization target")));
  }

  private static void assertTable(KimLookupTable lookup) {
    assertEquals(9, lookup.getTable().getRowCount());
    assertEquals(4, lookup.getTable().getColumnCount());
    assertEquals(
        List.of("remoteness", "recreation_potential", "score", "description"),
        lookup.getTable().getHeaders());
    // Definitions do not choose a result until invoked; model references do.
    if (!lookup.getArguments().isEmpty()) {
      assertEquals(2, lookup.getLookupColumnIndex());
      assertEquals("*", lookup.getArguments().get(3).id);
    }
    assertEquals(
        "low provision, easily accessible", lookup.getTable().row(0)[3].getStringMatch());
    assertEquals(
        "high provision, not easily accessible", lookup.getTable().row(8)[3].getStringMatch());
  }

  private static NamespaceSyntaxImpl syntax(String text) {
    IParser parser =
        new KimStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
    var result = parser.parse(new StringReader(text));
    var errors = new ArrayList<String>();
    result.getSyntaxErrors().forEach(node -> errors.add(node.getSyntaxErrorMessage().getMessage()));
    assertTrue(errors.isEmpty(), errors.toString());
    var root = (Model) result.getRootASTElement();
    new ResourceImpl(URI.createURI("memory:/staging-lut.kim")).getContents().add(root);
    return new NamespaceSyntaxImpl(root, scope()) {
      @Override
      protected void logWarning(
          ParsedObject target, EObject object, EStructuralFeature feature, String message) {}

      @Override
      protected void logError(
          ParsedObject target, EObject object, EStructuralFeature feature, String message) {
        throw new AssertionError(message);
      }
    };
  }

  private static LanguageValidationScope scope() {
    return new LanguageValidationScope() {
      @Override
      public ConceptDescriptor getConceptDescriptor(String urn) {
        var parts = urn.split(":", 2);
        return new ConceptDescriptor(
            parts[0], parts[1], (urn.equals("test:CoverType") || urn.equals("land:LandCover"))
                ? SemanticSyntax.Type.IDENTITY
                : SemanticSyntax.Type.QUANTITY, urn, urn, false, false);
      }

      @Override
      public void notifyCoreConcept(String urn, SemanticSyntax.Type type) {}

      @Override
      public LanguageValidationScope contextualize(EObject context) {
        return this;
      }
    };
  }

  private static String source() {
    return """
        private namespace staging.vxii.test.lut.basic version 1.0;

        model test:Score
          lookup (remoteness, recreation_potential, ?, *) into RECREATION_OPPORTUNITY_TABLE;

        define RECREATION_OPPORTUNITY_TABLE as
        ===
          remoteness | recreation_potential | score | description
          ---------------------------------------------------------
          <= 0.25     | < 0.5                | 1     | 'low provision, easily accessible',
          0.25 to 0.5 | < 0.5                | 2     | 'low provision, accessible',
          > 0.5       | < 0.5                | 3     | 'low provision, not easily accessible',
          <= 0.25     | 0.5 to 0.75          | 4     | 'medium provision, easily accessible',
          0.25 to 0.5 | 0.5 to 0.75          | 5     | 'medium provision, accessible',
          > 0.5       | 0.5 to 0.75          | 6     | 'medium provision, not easily accessible',
          <= 0.25     | > 0.75               | 7     | 'high provision, easily accessible',
          0.25 to 0.5 | > 0.75               | 8     | 'high provision, accessible',
          > 0.5       | > 0.75               | 9     | 'high provision, not easily accessible'
        ===;
        """;
  }
}
