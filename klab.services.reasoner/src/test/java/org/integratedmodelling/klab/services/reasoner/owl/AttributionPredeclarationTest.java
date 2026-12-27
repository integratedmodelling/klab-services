package org.integratedmodelling.klab.services.reasoner.owl;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.*;
import org.integratedmodelling.common.lang.Axiom;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.lang.kim.impl.KimConceptImpl;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.scope.ServiceScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.services.reasoner.ReasonerService;
import org.integratedmodelling.klab.services.reasoner.internal.CoreOntology;
import org.integratedmodelling.klab.services.reasoner.internal.SemanticsBuilder;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.reasoner.OWLReasoner;

class AttributionPredeclarationTest {
  private static final class Fixture implements AutoCloseable {
    final ServiceScope scope = mock(ServiceScope.class);
    final ReasonerService reasoner = mock(ReasonerService.class);
    final OWL owl = new OWL(scope);
    final Ontology domain;
    final OWLReasoner dl;

    Fixture() throws Exception {
      owl.manager = OWLManager.createOWLOntologyManager();
      domain = owl.requireOntology("audit");
      var odo = owl.requireOntology("odo");
      odo.define(List.of(Axiom.ObjectPropertyAssertion("appliesTo"),
          Axiom.ObjectPropertyAssertion("hasAttribute"), Axiom.ObjectPropertyAssertion("isInherentTo")));
      for (var name : List.of("Patch", "Other"))
        domain.define(List.of(Axiom.ClassAssertion(name, EnumSet.of(
            SemanticType.SUBJECT, SemanticType.COUNTABLE, SemanticType.OBSERVABLE))));
      for (var name : List.of("Wet", "Tree", "Grass", "Reed", "Alien")) {
        domain.define(List.of(Axiom.ClassAssertion(name,
            EnumSet.of(SemanticType.ATTRIBUTE, SemanticType.PREDICATE))));
        var trait = domain.getConcept(name);
        trait.getMetadata().put(CoreOntology.NS.TRAIT_RESTRICTING_PROPERTY, "odo:hasAttribute");
        owl.setApplicableObservables(trait,
            List.of(domain.getConcept(name.equals("Alien") ? "Other" : "Patch")), domain);
      }
      // Only the joint restriction is contradictory. Each predicate alone is satisfiable.
      var factory = owl.manager.getOWLDataFactory();
      var attribute = owl.getProperty("odo:hasAttribute").getOWLEntity().asOWLObjectProperty();
      var impossible = factory.getOWLObjectIntersectionOf(
          owl.getOWLClass(domain.getConcept("Patch")),
          factory.getOWLObjectSomeValuesFrom(attribute, owl.getOWLClass(domain.getConcept("Reed"))),
          factory.getOWLObjectSomeValuesFrom(attribute, owl.getOWLClass(domain.getConcept("Grass"))));
      owl.manager.addAxiom(domain.getOWLOntology(), factory.getOWLSubClassOfAxiom(impossible, factory.getOWLNothing()));
      var merged = owl.requireOntology("merged");
      merged.addImport(odo);
      merged.addImport(domain);
      merged.addImport(owl.requireOntology(OWL.INTERNAL_ONTOLOGY_ID));
      dl = new org.semanticweb.HermiT.ReasonerFactory().createReasoner(merged.getOWLOntology());
      var field = OWL.class.getDeclaredField("reasoner");
      field.setAccessible(true);
      field.set(owl, dl);
      var resources = mock(ResourcesService.class);
      when(scope.getService(Reasoner.class)).thenReturn(reasoner);
      when(scope.getService(ResourcesService.class)).thenReturn(resources);
      when(resources.declareConcept(anyString())).thenAnswer(call -> syntax(owl.existingMeaning(call.getArgument(0))));
      when(reasoner.owl()).thenReturn(owl);
      when(reasoner.serviceScope()).thenReturn(scope);
      when(reasoner.predeclareAttributions(anyList())).thenCallRealMethod();
      when(reasoner.buildObservable(any(), any())).thenCallRealMethod();
      when(reasoner.semanticContentFingerprint()).thenCallRealMethod();
      when(reasoner.isSemanticExecution()).thenReturn(true);
      when(reasoner.resolveConcept(anyString())).thenAnswer(call -> owl.existingMeaning(call.getArgument(0)));
      when(reasoner.lexicalRoot(any())).thenAnswer(call -> call.getArgument(0));
    }

    private KimConceptImpl syntax(Concept concept) {
      var ret = new KimConceptImpl();
      ret.setName(concept.getUrn());
      ret.setType(EnumSet.copyOf(concept.getType()));
      ret.resetDefinition();
      return ret;
    }

    SemanticsBuilder builder(String other) {
      var builder = SemanticsBuilder.create(syntax(domain.getConcept("Patch")), reasoner, scope);
      builder.withTrait(List.of(domain.getConcept("Wet"), domain.getConcept(other)));
      return builder;
    }

    Observable.Builder strategy(String other) {
      return ObservableImpl.promote(domain.getConcept("Patch"), scope).builder(scope)
          .withTrait(List.of(domain.getConcept("Wet"), domain.getConcept(other)));
    }

    @Override public void close() { dl.dispose(); }
  }

  private record Result(List<String> identities, long flushes, long indices) {}

  private Result run(boolean prepare) throws Exception {
    try (var f = new Fixture()) {
      var branches = List.of("Tree", "Grass", "Reed").stream().map(f::strategy).toList();
      if (prepare) assertEquals(3, f.reasoner.predeclareAttributions(branches));
      for (var strategy : branches)
        assertEquals(1, ((ObservableBuildStrategy) strategy).getOperations().size());
      assertEquals(0L, f.owl.compilationMetrics().get("actualFlushes"));
      var identities = new ArrayList<String>();
      for (var builder : branches) {
        var result = builder.buildObservable();
        assertTrue(f.owl.isSatisfiable(result));
        assertEquals(2, f.owl.directlyAttributedPredicates(result.asConcept()).size());
        assertEquals(2, f.owl.getDirectRestrictedClasses(
            result.asConcept(), f.owl.getProperty("odo:hasAttribute")).size());
        identities.add(result.getUrn());
      }
      var metrics = f.owl.compilationMetrics();
      return new Result(identities, metrics.get("actualFlushes"), metrics.get("boundIndexBuilds"));
    }
  }

  @Test void preparesAllRestrictionsWithoutFlushingAndReplaysEveryBranch() throws Exception {
    var ordinary = run(false);
    var batch = run(true);
    assertEquals(ordinary.identities(), batch.identities());
    assertTrue(ordinary.flushes() >= 3);
    assertEquals(1, batch.flushes());
    assertTrue(batch.indices() < ordinary.indices());
  }

  @Test void ordinaryReplayStillRejectsAnInapplicablePredicate() throws Exception {
    try (var f = new Fixture()) {
      var invalid = f.strategy("Alien");
      assertEquals(1, f.reasoner.predeclareAttributions(List.of(invalid)));
      assertThrows(KlabValidationException.class, invalid::buildObservable);
    }
  }

  @Test void theJointSatisfiabilityCheckStillSeesEveryRestriction() throws Exception {
    try (var f = new Fixture()) {
      var invalid = f.builder("Reed");
      invalid.withTrait(f.domain.getConcept("Grass"));
      assertTrue(invalid.predeclareAttribution());
      var result = invalid.buildObservable();
      assertFalse(f.owl.isSatisfiable(result));
    }
  }

  @Test void sealedAndDeploymentActorsCannotPreparePrivateStrategies() throws Exception {
    try (var f = new Fixture()) {
      var strategy = f.strategy("Tree");
      var field = ReasonerService.class.getDeclaredField("semanticContentFingerprint");
      field.setAccessible(true);
      field.set(f.reasoner, "accepted");
      assertEquals(0, f.reasoner.predeclareAttributions(List.of(strategy)));
      assertFalse(f.builder("Tree").predeclareAttribution());
      field.set(f.reasoner, null);
      when(f.reasoner.isSemanticExecution()).thenReturn(false);
      assertEquals(0, f.reasoner.predeclareAttributions(List.of(strategy)));
      assertTrue(f.dl.getPendingChanges().isEmpty());
    }
  }

  @Test void unsupportedShapesDoNotInstallPartialAxioms() throws Exception {
    try (var f = new Fixture()) {
      var collective = f.builder("Tree");
      collective.collective(true);
      assertFalse(collective.predeclareAttribution());
      var nested = f.builder("Reed");
      nested.of(f.domain.getConcept("Other"));
      assertFalse(nested.predeclareAttribution());
      assertFalse(f.builder("Wet").predeclareAttribution());
      when(f.reasoner.isSemanticExecution()).thenReturn(false);
      assertFalse(f.builder("Grass").predeclareAttribution());
      assertTrue(f.dl.getPendingChanges().isEmpty());
    }
  }
}
