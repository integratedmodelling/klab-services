package org.integratedmodelling.klab.services.reasoner.owl;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.function.Function;
import org.integratedmodelling.common.lang.Axiom;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLClassExpression;
import org.semanticweb.owlapi.model.OWLObjectProperty;
import org.semanticweb.owlapi.reasoner.InferenceType;

class BearerIdentityDiscoveryTest {
  private static final String ODO = "http://integratedmodelling.org/odo#";

  private static class Fixture extends IdentityRequirementSupportTest.Fixture {
    Fixture() {
      owl.requireOntology("odo", "http://integratedmodelling.org")
          .define(List.of(Axiom.ObjectPropertyAssertion("isInherentTo"), Axiom.ObjectPropertyAssertion("appliesTo")));
      declare("Height", SemanticType.QUALITY, SemanticType.OBSERVABLE);
      require("Height", type("RootA"));
    }

    OWLObjectProperty property(String name) {
      return f.getOWLObjectProperty(IRI.create(ODO + name));
    }

    OWLClassExpression pair() {
      return f.getOWLObjectIntersectionOf(type("SUBJECT"), type("SecondSubject"));
    }

    void bind(OWLClassExpression bearer) {
      restriction("Height", "isInherentTo", bearer);
    }

    boolean resolved() { return !project("Height").isAbstract(); }
  }

  private void compare(boolean expected, Function<Fixture, OWLClassExpression> setup) throws Exception {
    try (var cold = new Fixture(); var classified = new Fixture()) {
      cold.bind(setup.apply(cold));
      classified.bind(setup.apply(classified));
      var targeted = IdentityHierarchyCacheTest.ready(cold);
      var full = IdentityHierarchyCacheTest.ready(classified);
      full.precomputeInferences(InferenceType.CLASS_HIERARCHY);
      assertEquals(expected, classified.resolved(), "Full hierarchy oracle");
      assertEquals(expected, cold.resolved(), "Targeted inheritance");
      assertEquals(0, targeted.global, "A cold query must avoid global enumeration");
      assertFalse(targeted.isPrecomputed(InferenceType.CLASS_HIERARCHY));
      assertTrue(full.global > 0);
    }
  }

  @Test void namedAndMissingCategoriesAgreeWithTheFullHierarchy() throws Exception {
    compare(true, t -> {
      t.restriction("SUBJECT", "hasIdentity", t.type("A"));
      return t.type("SUBJECT");
    });
    compare(false, t -> {
      t.restriction("SUBJECT", "hasIdentity", t.type("Wrong"));
      t.restriction("ThirdSubject", "hasIdentity", t.type("A"));
      return t.type("SUBJECT");
    });
  }

  @Test void equivalentIntersectionAndInferredSubpropertyCanSupplyEvidence() throws Exception {
    compare(true, t -> {
      t.add(t.f.getOWLEquivalentClassesAxiom(t.type("ThirdSubject"), t.pair()));
      t.add(t.f.getOWLSubObjectPropertyOfAxiom(t.property("specificIdentity"), t.property("hasIdentity")));
      t.restriction("ThirdSubject", "specificIdentity", t.f.getOWLObjectUnionOf(t.type("A"), t.type("Both")));
      return t.pair();
    });
  }

  @Test void aPossibleIdentityCannotProveTheRequiredWitness() throws Exception {
    compare(false, t -> {
      t.add(t.f.getOWLEquivalentClassesAxiom(t.type("ThirdSubject"), t.pair()));
      t.restriction("ThirdSubject", "hasIdentity", t.f.getOWLObjectUnionOf(t.type("A"), t.type("B")));
      return t.pair();
    });
  }

  @Test void impossibleIntersectionCannotVacuouslyDischargeTheRequirement() throws Exception {
    compare(false, t -> {
      t.add(t.f.getOWLDisjointClassesAxiom(t.type("SUBJECT"), t.type("SecondSubject")));
      t.restriction("SUBJECT", "hasIdentity", t.type("A"));
      return t.pair();
    });
  }

  @Test void aStaleAssertionSnapshotCannotPopulateANewGeneration() throws Exception {
    try (var t = new Fixture()) {
      IdentityHierarchyCacheTest.ready(t);
      synchronized (t.owl) {
        var cache = t.owl.identityRequirementCache();
        var stale = cache.assertedIndex(t.owl);
        t.restriction("SUBJECT", "hasIdentity", t.type("A"));
        assertThrows(java.util.ConcurrentModificationException.class,
            () -> cache.evidenceOwners(t.owl, stale, owner -> false));
      }
      t.bind(t.type("SUBJECT"));
      assertTrue(t.resolved());
    }
  }

  @Test void editsRetireTheOwnerListAndEveryAdmissionIsRechecked() throws Exception {
    try (var t = new Fixture()) {
      t.bind(t.pair());
      t.add(t.f.getOWLEquivalentClassesAxiom(t.type("ThirdSubject"), t.pair()));
      var dl = IdentityHierarchyCacheTest.ready(t);
      assertFalse(t.resolved());
      var axiom = t.f.getOWLSubClassOfAxiom(t.type("ThirdSubject"),
          t.f.getOWLObjectSomeValuesFrom(t.property("hasIdentity"), t.type("A")));
      t.add(axiom);
      assertTrue(t.resolved());
      var blocked = new IdentityRequirementSupport(t.owl, (required, identity) -> false);
      assertTrue(blocked.project(t.concept("Height"), t.syntax("Height")).isAbstract());
      assertTrue(t.resolved());
      t.owl.manager.removeAxiom(t.ontology.getOWLOntology(), axiom);
      assertFalse(t.resolved());
      assertEquals(0, dl.global);
    }
  }
}
