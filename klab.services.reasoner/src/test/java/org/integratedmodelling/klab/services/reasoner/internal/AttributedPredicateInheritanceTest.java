package org.integratedmodelling.klab.services.reasoner.internal;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.xtext.parser.IParser;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.impl.WorldviewImpl;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.language.LanguageAdapter;
import org.integratedmodelling.klab.runtime.language.WorldviewValidationScope;
import org.integratedmodelling.klab.services.reasoner.ReasonerService;
import org.integratedmodelling.languages.OntologySyntaxImpl;
import org.integratedmodelling.languages.WorldviewStandaloneSetup;
import org.integratedmodelling.languages.api.ParsedObject;
import org.integratedmodelling.languages.worldview.Ontology;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AttributedPredicateInheritanceTest {
  @TempDir Path temp;

  @BeforeAll
  static void configure() {
    ServiceConfiguration.injectInstantiators();
  }

  private static final String ROOT = """
      ontology imod "Root." in domain root version 1.0.0;
      abstract thing Subject is core odo:Subject;
      domain Knowledge is core odo:KnowledgeDomain;
      """;

  private static final String LAND = """
      ontology land "Attribution test." version 1.0.0 using imod in domain imod:Knowledge;
      thing Location is imod:Subject;
      thing CoverPatch is land:Location;
      thing OtherPatch is land:Location;
      deniable attribute Natural applies to land:Location;
      deniable attribute SelfEstablished applies to land:Location implies land:Natural;
      identity Vegetation applies to land:CoverPatch implies land:SelfEstablished;
      identity Separate applies to land:CoverPatch;
      attribute FirstParent;
      attribute SecondParent;
      abstract identity Hemisphere has children Western;
      abstract identity Continent has children (African inherits land:Western);
      attribute OnlyParent inherits land:FirstParent;
      attribute BothParents is land:FirstParent inherits land:SecondParent;
      thing Legacy is land:CoverPatch inherits land:FirstParent;
      thing Reference is land:Vegetation land:CoverPatch;
      """;

  @Test
  void comparesImplicationsAndCompilesPredicateParents() throws Exception {
    var world = worldview("");
    var vegetation = world.getOntologies().getLast().getStatements().stream()
        .filter(s -> s.getUrn().endsWith("Vegetation")).findFirst().orElseThrow();
    assertTrue(vegetation.getTraitsInherited().isEmpty());
    assertEquals(1, vegetation.getConsequenceRules().size());
    var actor = load(world);
    try {
      var x = actor.resolveConcept("land:Vegetation");
      var y = actor.resolveConcept("land:SelfEstablished");
      var z = actor.resolveConcept("land:Natural");
      var patch = actor.resolveConcept("land:CoverPatch");
      assertTrue(actor.entailsAttributedPredicate(x, z, patch));
      assertFalse(actor.entailsAttributedPredicate(y, x, patch));
      assertFalse(actor.entailsAttributedPredicate(x, z, actor.resolveConcept("land:OtherPatch")));
      assertFalse(actor.is(x, y));
      assertEquals(-1, actor.assertedDistance(x, y));
      var attributed = actor.resolveConcept("land:Vegetation land:CoverPatch");
      assertFalse(actor.hasTrait(attributed, z));
      assertFalse(actor.directTraits(attributed).contains(z));
      assertFalse(actor.hasTrait(actor.resolveConcept("land:Reference"), z));
      var first = actor.resolveConcept("land:FirstParent");
      var second = actor.resolveConcept("land:SecondParent");
      var only = actor.resolveConcept("land:OnlyParent");
      var both = actor.resolveConcept("land:BothParents");
      assertEquals(java.util.Set.of(first), java.util.Set.copyOf(actor.parents(only)));
      assertEquals(java.util.Set.of(first, second), java.util.Set.copyOf(actor.parents(both)));
      var african = actor.resolveConcept("land:African");
      var western = actor.resolveConcept("land:Western");
      var continent = actor.resolveConcept("land:Continent");
      assertTrue(actor.is(african, western));
      assertTrue(actor.is(african, continent));
      assertEquals(continent, actor.lexicalRoot(african));
      assertFalse(actor.hasTrait(only, first));
      assertTrue(actor.hasTrait(actor.resolveConcept("land:Legacy"), first));
    } finally {
      actor.shutdown();
    }
  }

  @Test
  void deniesContradictionsWithoutSeedingFromNegationOrAnotherSlot() throws Exception {
    var actor = load(worldview(""));
    try {
      var z = actor.resolveConcept("land:Natural");
      var negated = actor.resolveConcept("land:NotSelfEstablished land:CoverPatch");
      assertTrue(actor.satisfiable(negated));
      assertFalse(actor.hasTrait(negated, z));
      var conflict = actor.resolveConcept("land:Vegetation land:NotNatural land:CoverPatch");
      assertFalse(actor.satisfiable(conflict));
      assertTrue(actor.attributionConflictDetail(conflict).contains("land:Vegetation"));
      assertTrue(actor.semanticDistance(conflict, conflict) < 0);
      for (var expression : List.of(
          "(land:Vegetation land:CoverPatch) or (land:Separate land:CoverPatch)",
          "count of (land:Vegetation land:CoverPatch)")) {
        var meaning = actor.resolveConcept(expression);
        assertFalse(meaning.is(SemanticType.NOTHING), expression);
        assertFalse(actor.hasTrait(meaning, z), expression);
      }
    } finally {
      actor.shutdown();
    }
  }

  @Test
  void rejectsUncontainedDomainsAndCycles() throws Exception {
    assertFailure("attribute Unbounded implies land:Natural;",
        "ATTRIBUTION_SCOPE_NOT_CONTAINED");
    assertFailure("""
        attribute First implies land:Second;
        attribute Second implies land:First;
        """, "ATTRIBUTION_CYCLE");
  }

  private void assertFailure(String extra, String diagnostic) throws Exception {
    var failure = assertThrows(KlabValidationException.class, () -> load(worldview(extra)));
    assertTrue(failure.getMessage().contains(diagnostic), failure.getMessage());
  }

  private WorldviewImpl worldview(String extra) {
    var world = new WorldviewImpl();
    world.setUrn("attribution-test");
    world.setWorldviewId("attribution-test");
    world.setEmpty(false);
    var parser = new WorldviewStandaloneSetup().createInjectorAndDoEMFRegistration()
        .getInstance(IParser.class);
    for (var source : List.of(ROOT, LAND + "\n" + extra)) {
      var parsed = parser.parse(new StringReader(source));
      assertFalse(parsed.hasSyntaxErrors(), () -> parsed.getSyntaxErrors().toString());
      var errors = new ArrayList<String>();
      var syntax = new OntologySyntaxImpl((Ontology) parsed.getRootASTElement(),
          new WorldviewValidationScope(world)) {
        @Override
        protected void logError(ParsedObject target, EObject object, EStructuralFeature feature,
                                String message) { errors.add(message); }
        @Override
        protected void logWarning(ParsedObject target, EObject object, EStructuralFeature feature,
                                  String message) {}
      };
      assertTrue(errors.isEmpty(), errors::toString);
      world.getOntologies().add(
          new LanguageAdapter().adaptOntology(syntax, "attribution-test", List.of(), 1L));
    }
    return world;
  }

  private ReasonerService load(WorldviewImpl world) throws Exception {
    var knowledge = Files.createTempDirectory(temp, "knowledge");
    for (var file : List.of("odo.owl", "klab.owl", "dc.owl")) {
      try (var in = getClass().getResourceAsStream("/knowledge/" + file)) {
        Files.copy(Objects.requireNonNull(in, file), knowledge.resolve(file));
      }
    }
    var scope = new SemanticEnvironmentScope(new CapturedSemanticSourceResolver(world).service());
    var actor = new ReasonerService(scope, knowledge, Files.createTempDirectory(temp, "actor"),
        CapturedAuthorityCatalog.empty(), true);
    try {
      actor.bootstrapDisposalBindings(world);
      var loaded = actor.compilePrivateKnowledge(world, scope, () -> false);
      var errors = loaded.getNotifications().stream()
          .filter(n -> n.getLevel() == Notification.Level.Error).toList();
      assertTrue(errors.isEmpty() && !scope.hasErrors(), () -> errors + " " + scope.getNotifications());
      return actor;
    } catch (RuntimeException | AssertionError failure) {
      actor.shutdown();
      throw failure;
    }
  }
}
