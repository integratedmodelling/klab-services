package org.integratedmodelling.klab.services.reasoner.owl;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.integratedmodelling.klab.api.knowledge.SemanticRole;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.model.*;
import org.semanticweb.owlapi.reasoner.InferenceType;

class TargetedApplicationTest {
  private static class Fixture extends TargetedBoundDiscoveryTest.Fixture {
    final OWLSemanticClauseSupport support;
    Fixture() throws Exception {
      support = new OWLSemanticClauseSupport(owl);
    }
    OWLSemanticClauseSupport.Compatibility check(String bearer) {
      return support.clauseCompatibility(domain.getConcept("Trait"), SemanticRole.INHERENT, domain.getConcept(bearer));
    }
    void mark(OWLClass owner, OWLClass target) {
      add(f.getOWLAnnotationAssertionAxiom(f.getOWLAnnotationProperty(OWLSemanticClauseSupport.AUTHORED_BEARER),
          owner.getIRI(), target.getIRI()));
    }
  }

  @Test void documentEditsDoNotReclassifyTheWorld() throws Exception {
    try (var t = new Fixture()) {
      for (int i=0; i<128; ++i) {
        var owner = t.f.getOWLClass(IRI.create("urn:application:other"+i));
        t.add(t.f.getOWLSubClassOfAxiom(owner, t.f.getOWLObjectSomeValuesFrom(t.p("appliesTo"), t.c("Rock"))));
      }
      for (int i=0; i<6; ++i) {
        t.add(t.f.getOWLSubClassOfAxiom(t.f.getOWLClass(IRI.create("urn:application:edit"+i)), t.c("Plant")));
        assertEquals(OWLSemanticClauseSupport.Compatibility.COMPATIBLE, t.check("Oak"));
        t.dl.testedParents.clear();
        assertEquals(OWLSemanticClauseSupport.Compatibility.IMPOSSIBLE, t.check("Rock"));
        assertTrue(t.dl.testedParents.stream().flatMap(OWLClassExpression::classesInSignature)
            .noneMatch(c -> c.getIRI().toString().startsWith("urn:application:other")),
            "The same predicate with a different bearer repeated owner discovery");
      }
      assertTrue(t.dl.entailments < 6 * 128, "Unrelated declarations should be excluded in batches");
      assertEquals(0, t.dl.classifications);
      assertEquals(0, t.dl.globalQueries);
    }
  }

  @Test void onlyInheritingAUnionDoesNotRequireEitherOwnersBound() throws Exception {
    try (var t = new Fixture()) {
      var owners = new LinkedHashSet<OWLClass>();
      for (int i = 0; i < 16; ++i) {
        var owner = t.f.getOWLClass(IRI.create("urn:application:choice" + i));
        owners.add(owner);
        t.add(t.f.getOWLSubClassOfAxiom(owner, t.f.getOWLObjectSomeValuesFrom(t.p("appliesTo"), t.c("Rock"))));
      }
      t.add(t.f.getOWLSubClassOfAxiom(t.c("Trait"), t.f.getOWLObjectUnionOf(owners)));
      assertEquals(OWLSemanticClauseSupport.Compatibility.COMPATIBLE, t.check("Oak"));
      assertEquals(0, t.dl.classifications);
      t.dl.precomputeInferences(InferenceType.CLASS_HIERARCHY);
      assertEquals(OWLSemanticClauseSupport.Compatibility.COMPATIBLE, t.check("Oak"));
    }
  }

  @Test void inferredContributorsAgreeWithAnAlreadyClassifiedHierarchy() throws Exception {
    try (var cold = new Fixture(); var classified = new Fixture()) {
      for (int step=0; step<5; step++) {
        for (var t : List.of(cold, classified)) {
          var property = t.p("appliesTo");
          var rockOnly = t.f.getOWLObjectSomeValuesFrom(property, t.c("Rock"));
          var owner = t.c("Inferred");
          // Trait entails Inferred via an intersection. There is no asserted path to it.
          switch (step) {
            case 0 -> { }
            case 1 -> {
              var mark = t.f.getOWLAnnotation(t.f.getOWLAnnotationProperty(DescriptionBearerSupport.PROVENANCE),
                  t.f.getOWLLiteral("derived:description-bearer-intersection"));
              t.add(t.f.getOWLSubClassOfAxiom(owner, rockOnly, Set.of(mark)));
            }
            case 2 -> t.mark(owner, t.c("Rock"));
            case 3 -> {
              var axiom = t.f.getOWLAnnotationAssertionAxiom(t.f.getOWLAnnotationProperty(
                  OWLSemanticClauseSupport.AUTHORED_BEARER),owner.getIRI(),t.c("Rock").getIRI());
              t.owl.manager.removeAxiom(t.domain.getOWLOntology(), axiom);
            }
            case 4 -> {
              var external = t.owl.manager.createOntology(IRI.create("urn:application:outside"));
              var parent = t.f.getOWLClass(IRI.create("urn:outside:parent"));
              t.owl.manager.addAxiom(external, t.f.getOWLSubClassOfAxiom(owner, parent));
              t.owl.manager.addAxiom(external, t.f.getOWLSubClassOfAxiom(parent, rockOnly));
            }
          }
        }
        classified.owl.flushReasoner();
        classified.dl.precomputeInferences(InferenceType.CLASS_HIERARCHY);
        var oracle = classified.check("Oak");
        assertEquals(step == 2 || step == 4 ? OWLSemanticClauseSupport.Compatibility.IMPOSSIBLE
            : OWLSemanticClauseSupport.Compatibility.COMPATIBLE, oracle, "step " + step);
        assertEquals(oracle, cold.check("Oak"), "step " + step);
      }
      assertEquals(0, cold.dl.globalQueries);
      assertTrue(classified.dl.globalQueries > 0);
    }
  }
}
