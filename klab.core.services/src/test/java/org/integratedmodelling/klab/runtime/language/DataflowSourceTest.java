package org.integratedmodelling.klab.runtime.language;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.eclipse.xtext.parser.IParser;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument.*;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocumentBuilder;
import org.integratedmodelling.languages.ObservationStandaloneSetup;
import org.integratedmodelling.languages.ObservationSyntaxAdapter;
import org.integratedmodelling.languages.api.ObservationSyntax;
import org.integratedmodelling.languages.api.ParsedObject;
import org.integratedmodelling.languages.api.SemanticSyntax;
import org.integratedmodelling.languages.validation.BasicObservableValidationScope;
import org.junit.jupiter.api.Test;

class DataflowSourceTest {
  private final DataflowSource serializer = new DataflowSource();

  @Test
  void modelAnnotationsSurviveAdaptationIntoTheObservationLanguageModel() {
    var parser = new ObservationStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
    var parsed = parser.parse(new StringReader("""
        dataflow demo version 1.0 mode replay;
        @model("demo.region")
        observe area as {{ geography:Region }} {
          @model("demo.height") @model("demo.correct")
          observe height as {{ geography:Elevation in m }} within area {};
        };
        """));
    assertFalse(parsed.hasSyntaxErrors());
    var root = (org.integratedmodelling.languages.observation.ObservationDocument) parsed.getRootASTElement();
    new ResourceImpl(URI.createURI("memory:/reconstruction.obs")).getContents().add(root);
    var scope = new BasicObservableValidationScope() {
      public ConceptDescriptor getConceptDescriptor(String urn) {
        return new ConceptDescriptor("geography", urn.substring(urn.indexOf(':') + 1),
            urn.endsWith(":Region") ? SemanticSyntax.Type.SUBJECT : SemanticSyntax.Type.LENGTH,
            urn, "fixture", false, false);
      }
    };
    var syntax = (ObservationSyntax.ExecutableDocument) new ObservationSyntaxAdapter() {
      protected void logWarning(ParsedObject p, EObject o, EStructuralFeature f, String m) {}
      protected void logError(ParsedObject p, EObject o, EStructuralFeature f, String m) { fail(m); }
    }.adapt(root, scope);
    var annotation = syntax.getDeclarations().getFirst().getAnnotations().getFirst();
    assertEquals("model", annotation.getName());
    assertTrue(annotation.getArguments().containsKey("value"));
    var parent = (ObservationSyntax.ExecutionObservation) syntax.getDeclarations().getFirst();
    assertEquals(2, parent.getChildren().getFirst().getAnnotations().size());
  }

  @Test
  void roundTripsGeneratedGrammarAndAllBindings() {
    var document = new DataflowDocumentBuilder("demo.reconstruction", "1.0", Mode.REPLAY)
        .require(new Requirement(RequirementKind.RESOURCE, "example:terrain", null, null))
        .require(new Requirement(RequirementKind.COMPONENT, "demo", "1.2.3", "sha256:example"))
        .add(new ValueDefinition("threshold", "number", new NumberValue(new BigDecimal("-0.1250"))))
        .add(new ValueDefinition("enabled", "boolean", new BooleanValue(true)))
        .add(new ObservationDefinition("region", "earth:Terrestrial earth:Region",
            "demo:region", null, "S2", null, Map.of("name", "Ruaha", "note", "\"\\\né")))
        .add(new ObservationDefinition("sample", "geography:Elevation in m", "demo:sample",
            "region", null, new Payload("demo:sample", "sha256:value", "text/plain")))
        .add(new ReferenceStep("external", "input:other", "geography:Slope"))
        .add(new ObservationStep("elevation", "geography:Elevation in m", "region", "demo.strategy",
            "S2", List.of(
                new Apply("demo.read", "1.0", List.of(
                    new Argument("input", new PortReference("sample", null)),
                    new Argument("label", new Text("line 1\n\tline 2")),
                    new Argument("criterion", new ObservableValue("geography:Elevation in m")),
                    new Argument("limit", new PortReference("threshold", null))), "raw"),
                new Apply("demo.scale", "2.0", List.of(
                    new Argument("input", new PortReference("elevation", "raw"))), "scaled")),
            Map.of("unit", "m")))
        .build();
    var source = serializer.serialize(document);
    assertTrue(source.contains("define value threshold"));
    assertTrue(source.contains("\n    input = ref elevation output raw\n"));
    var restored = DataflowSource.parse(source);
    assertEquals(document, restored);
    assertEquals(source, serializer.serialize(restored));
  }

  @Test
  void relationshipLinksUseEarlierLocalDeclarations() {
    var document = new DataflowDocumentBuilder("network", "1.0", Mode.REPLAY)
        .add(new ObservationDefinition("west", "geo:Site", "demo:west", null, "1", null))
        .add(new ObservationDefinition("east", "geo:Site", "demo:east", null, "1", null))
        .add(new ObservationDefinition("route", "geo:Road", "demo:route", null, "1", null,
            Map.of(), List.of("west", "east")))
        .build();
    var source = serializer.serialize(document);
    assertEquals(document, DataflowSource.parse(source));
    assertThrows(IllegalArgumentException.class,
        () -> DataflowSource.parse(source.replace("to east", "to west")));
  }

  @Test
  void preservesDecimalPrecisionAndScaleAcrossGrammarIntegerLimits() {
    for (var number : List.of("123456789012345", "-0.14159265358979323", "0.00009999999999",
        "1E-8", "1.25E+10", "-1234567890123456789")) {
      var document = new DataflowDocumentBuilder("demo", "1.0", Mode.REPLAY)
          .add(new ValueDefinition("threshold", "number", new NumberValue(new BigDecimal(number))))
          .build();
      assertEquals(document, DataflowSource.parse(serializer.serialize(document)));
    }
  }

  @Test
  void modelAnnotationsPreserveProvenanceAndLegacyComments() {
    var metadata = Map.of("model.10", "last", "model.2", "second", "model", "first\"\n\r\u2028",
        "model.title", "ignored");
    var document = new DataflowDocumentBuilder("demo", "1.0", Mode.REPLAY)
        .add(new ObservationStep("height", "geography:Elevation in m", null, null, null,
            List.of(), metadata))
        .build();
    var source = serializer.serialize(document);
    String annotations = "@model(\"first\\\"\\n\\r\\u2028\")\n"
        + "@model(\"second\")\n"
        + "@model(\"last\")\n";
    assertTrue(source.contains(annotations + "observe height"), source);
    assertEquals(document, DataflowSource.parse(source.replace("@model", "// @model")));
    var standalone = DataflowSource.parse("""
        dataflow demo version 1.0 mode replay;
        @model("demo.region")
        define observation area { observable {{ geography:Region }}; identity "demo:area"; };
        @model("demo.height") @model("demo.correct")
        observe height as {{ geography:Elevation in m }} within area {};
        """);
    assertEquals("demo.region", ((ObservationDefinition) standalone.declarations().getFirst()).metadata().get("model"));
    assertEquals("demo.correct", ((ObservationStep) standalone.declarations().getLast()).metadata().get("model.2"));
    assertEquals(standalone, DataflowSource.parse(serializer.serialize(standalone)));
    assertThrows(IllegalArgumentException.class, () -> DataflowSource.parse(source.replace("@model(\"last\")", "@model(\"other\")")));
  }

  @Test
  void rejectsUnsupportedOrUnboundDataflows() {
    var header = "dataflow demo version 1.0 mode replay;\n";
    var observation = "observe height as {{ geography:Elevation in m }} ";
    for (var body : List.of(
        observation + "within missing {};",
        observation + "within threshold {};",
        observation + "{ metadata {\"number\": 1}; };",
        observation + "{ apply \"test\" version \"1\" (x = ref height output raw) output raw; };",
        "define value other type \"string\" as literal (1, 2);")) {
      assertThrows(IllegalArgumentException.class,
          () -> DataflowSource.parse(header + "define value threshold type \"int\" as literal 1;\n" + body),
          body);
    }
    assertThrows(IllegalArgumentException.class,
        () -> DataflowSource.parse("strategies demo version 1.0;"));
    var bad = new DataflowDocument("demo", "1.0", Mode.REPLAY, List.of(),
        List.of(new ReferenceStep("bad", "input:test", "earth:Region }}; //")));
    assertThrows(IllegalArgumentException.class, () -> serializer.serialize(bad));
  }

  @Test
  void preservesSourceNamesWhenLegalAndEscapesKeywords() {
    assertEquals("observation", DataflowSource.localName("observation"));
    assertEquals("df_observe", DataflowSource.localName("observe"));
    assertEquals("df_1_high_ground", DataflowSource.localName("1 High-Ground"));
  }
}
