package org.integratedmodelling.klab.services.reasoner.owl;

import static org.junit.jupiter.api.Assertions.*;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.semanticweb.HermiT.Configuration;
import org.semanticweb.HermiT.Reasoner;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.*;
import org.semanticweb.owlapi.reasoner.InconsistentOntologyException;
import org.semanticweb.owlapi.reasoner.NodeSet;

/** Reclassify the complete imports closure with a fresh stock HermiT as a differential oracle. */
class IncrementalHierarchyReasonerTest {
  private final OWLOntologyManager manager = OWLManager.createOWLOntologyManager();
  private final OWLDataFactory f = manager.getOWLDataFactory();
  private final OWLClass land = named("Land");
  private final OWLClass basin = named("Basin");
  private final OWLClass ridge = named("Ridge");
  private final OWLClass mixed = named("Mixed");
  private final OWLClass impossible = named("Impossible");
  private final OWLObjectProperty part = f.getOWLObjectProperty(iri("part"));
  private OWLOntology root;
  private IncrementalHierarchyReasoner reasoner;

  private static IRI iri(String local) {
    return IRI.create("urn:incremental:" + local);
  }

  private OWLClass named(String local) {
    return f.getOWLClass(iri(local));
  }

  private void sub(OWLClass child, OWLClassExpression parent) {
    manager.addAxiom(root, f.getOWLSubClassOfAxiom(child, parent));
  }

  @BeforeEach
  void build() throws Exception {
    root = manager.createOntology(iri("root"));
    sub(basin, land);
    sub(ridge, land);
    manager.addAxiom(root, f.getOWLDisjointClassesAxiom(basin, ridge));
    manager.addAxiom(root, f.getOWLEquivalentClassesAxiom(basin, named("Alias")));
    sub(impossible, basin);
    sub(impossible, ridge);
    // Both branches entail Land, while neither branch is a necessary parent.
    sub(mixed, f.getOWLObjectUnionOf(basin, ridge));
    manager.addAxiom(root, f.getOWLEquivalentClassesAxiom(
        named("HasLand"), f.getOWLObjectSomeValuesFrom(part, land)));
    reasoner = new IncrementalHierarchyReasoner(root);
    compareWithStock();
    assertBuilds(1, 0, 0);
  }

  @AfterEach
  void dispose() {
    if (reasoner != null) reasoner.dispose();
  }

  private void assertBuilds(long full, long incremental, long additions) {
    var counts = reasoner.hierarchyMetrics();
    assertEquals(full, counts.get("fullBuilds").longValue(), counts::toString);
    assertEquals(incremental, counts.get("incrementalBuilds").longValue(), counts::toString);
    assertEquals(additions, counts.get("classifiedAdditions").longValue(), counts::toString);
  }

  private static Set<Set<OWLClass>> groups(NodeSet<OWLClass> result) {
    return result.nodes().map(node -> node.getEntities()).collect(Collectors.toSet());
  }

  private void compareWithStock() {
    var stock = new Reasoner(new Configuration(), root);
    try {
      assertEquals(stock.isConsistent(), reasoner.isConsistent());
      if (!stock.isConsistent()) {
        assertThrows(InconsistentOntologyException.class, () -> reasoner.getSubClasses(land, false));
        return;
      }
      var names = new LinkedHashSet<OWLClass>();
      root.importsClosure().flatMap(OWLOntology::classesInSignature).forEach(names::add);
      names.add(f.getOWLThing());
      names.add(f.getOWLNothing());
      for (var c : names) {
        assertEquals(stock.isSatisfiable(c), reasoner.isSatisfiable(c), "satisfiable " + c);
        assertEquals(stock.getEquivalentClasses(c).getEntities(),
            reasoner.getEquivalentClasses(c).getEntities(), "equivalents of " + c);
        for (boolean direct : new boolean[] {true, false}) {
          assertEquals(groups(stock.getSuperClasses(c, direct)),
              groups(reasoner.getSuperClasses(c, direct)), "parents of " + c + " direct=" + direct);
          assertEquals(groups(stock.getSubClasses(c, direct)),
              groups(reasoner.getSubClasses(c, direct)), "children of " + c + " direct=" + direct);
        }
      }
    } finally {
      stock.dispose();
    }
  }

  @Test
  void freshSubclassesPreserveInferredGroupsDisjunctionAndBottom() {
    var first = named("First");
    var second = named("Second");
    var resolved = named("Resolved");
    var empty = named("Empty");
    var container = named("Container");
    for (var c : Set.of(first, second, resolved, empty, container)) {
      manager.addAxiom(root, f.getOWLDeclarationAxiom(c));
    }
    sub(first, mixed);
    sub(first, second);
    sub(second, first);
    sub(resolved, first);
    sub(resolved, f.getOWLObjectComplementOf(ridge));
    sub(empty, resolved);
    sub(empty, ridge);
    sub(container, f.getOWLObjectSomeValuesFrom(part, resolved));
    assertFalse(reasoner.getSubClasses(land, false).containsEntity(first));
    reasoner.flush();
    compareWithStock();
    assertTrue(reasoner.getEquivalentClasses(first).contains(second));
    assertTrue(reasoner.getSubClasses(basin, false).containsEntity(resolved));
    assertTrue(reasoner.getSubClasses(named("HasLand"), false).containsEntity(container));
    assertTrue(reasoner.getEquivalentClasses(impossible).contains(empty));
    assertBuilds(1, 1, 5);
    reasoner.flush();
    compareWithStock();
    assertBuilds(1, 1, 5);
    assertEquals(1L, reasoner.hierarchyMetrics().get("hierarchyDrops").longValue());
  }

  @Test
  void twoBufferedExtensionsNeedOneClassificationAndLaterExtensionsCanReuseIt() {
    var parent = named("Parent");
    sub(parent, basin);
    reasoner.flush();
    sub(named("Child"), parent);
    reasoner.flush();
    compareWithStock();
    assertBuilds(1, 1, 2);
    sub(named("Grandchild"), named("Child"));
    reasoner.flush();
    compareWithStock();
    assertBuilds(1, 2, 3);
  }

  @Test
  void oldClassConstraintInvalidatesPendingExtensionAndRemovalRestoresSatisfiability() {
    var fresh = named("NewRidge");
    sub(fresh, ridge);
    reasoner.flush();
    var unsafe = f.getOWLSubClassOfAxiom(basin, fresh);
    manager.addAxiom(root, unsafe);
    reasoner.flush();
    compareWithStock();
    assertFalse(reasoner.isSatisfiable(basin));
    assertBuilds(2, 0, 0);
    manager.removeAxiom(root, unsafe);
    reasoner.flush();
    compareWithStock();
    assertTrue(reasoner.isSatisfiable(basin));
    assertBuilds(3, 0, 0);
  }

  @Test
  void replacementImportWithIdenticalSignatureChangesInferredParents() throws Exception {
    var target = named("Imported");
    var left = manager.createOntology(iri("left"));
    var right = manager.createOntology(iri("right"));
    manager.addAxiom(left, f.getOWLSubClassOfAxiom(target, basin));
    manager.addAxiom(right, f.getOWLSubClassOfAxiom(target, ridge));
    var oldImport = f.getOWLImportsDeclaration(iri("left"));
    manager.applyChange(new AddImport(root, oldImport));
    reasoner.flush();
    compareWithStock();
    assertTrue(reasoner.getSubClasses(basin, true).containsEntity(target));
    assertBuilds(2, 0, 0);
    manager.applyChange(new RemoveImport(root, oldImport));
    manager.applyChange(new AddImport(root, f.getOWLImportsDeclaration(iri("right"))));
    reasoner.flush();
    compareWithStock();
    assertFalse(reasoner.getSubClasses(basin, false).containsEntity(target));
    assertTrue(reasoner.getSubClasses(ridge, true).containsEntity(target));
    assertBuilds(3, 0, 0);
  }

  @Test
  void oneCountermodelCanRuleOutAWideGroupWithoutLosingADeclaredParent() {
    var child = named("WideAlternative");
    var left = named("LeftAlternative");
    var right = named("RightAlternative");
    sub(child, land);
    sub(child, f.getOWLObjectUnionOf(left, right));
    for (int i = 0; i < 16; i++) {
      sub(left, named("LeftOnly" + i));
      sub(right, named("RightOnly" + i));
    }
    reasoner.flush();
    compareWithStock();
    assertTrue(reasoner.getSuperClasses(child, true).containsEntity(land));
    assertFalse(reasoner.getSuperClasses(child, false).containsEntity(named("RightOnly0")));
    assertTrue(reasoner.hierarchyMetrics().get("widerWitnesses") > 0);
  }

  @Test
  void wideDisjunctionStillProvesTheParentSharedByAllAlternatives() {
    var child = named("Wide");
    var left = named("LeftBranch");
    var right = named("RightBranch");
    var shared = named("Shared");
    sub(child, f.getOWLObjectUnionOf(left, right));
    for (var branch : Set.of(left, right)) {
      sub(branch, shared);
      for (int i = 0; i < 16; i++)
        sub(branch, named(branch.getIRI().getShortForm() + "Parent" + i));
    }
    reasoner.flush();
    compareWithStock();
    assertTrue(reasoner.getSuperClasses(child, false).containsEntity(shared));
    assertFalse(reasoner.getSuperClasses(child, false).containsEntity(left));
    assertTrue(reasoner.hierarchyMetrics().get("widerTests") > 0);

    // Rebuild the same graph with no seed so both classification routes are exercised.
    reasoner.dispose();
    reasoner = new IncrementalHierarchyReasoner(root);
    compareWithStock();
    assertTrue(reasoner.hierarchyMetrics().get("widerTests") > 0);
  }

  @Test
  void replacingTheProvisionalDisplayLabelStillClassifiesTheNewName() {
    var child = named("Qualified");
    var provisional = f.getOWLAnnotationAssertionAxiom(
        f.getRDFSLabel(), child.getIRI(), f.getOWLLiteral("provisional"));
    manager.addAxiom(root, f.getOWLDeclarationAxiom(child));
    sub(child, basin);
    manager.addAxiom(root, provisional);
    manager.removeAxiom(root, provisional);
    manager.addAxiom(root, f.getOWLAnnotationAssertionAxiom(
        f.getRDFSLabel(), child.getIRI(), f.getOWLLiteral("final")));
    reasoner.flush();
    compareWithStock();
    assertTrue(reasoner.getSubClasses(land, false).containsEntity(child));
    assertBuilds(1, 1, 1);
    assertEquals(1L, reasoner.hierarchyMetrics().get("annotationRemovals"));
  }

  @Test
  void equivalentDefinitionOfAFreshNameRequiresFullClassification() {
    var equivalent = named("Defined");
    manager.addAxiom(root, f.getOWLEquivalentClassesAxiom(equivalent, land));
    reasoner.flush();
    compareWithStock();
    assertTrue(reasoner.getEquivalentClasses(land).contains(equivalent));
    assertBuilds(2, 0, 0);
  }

  @Test
  void explicitClassificationAfterFinalValidationCanSeedDiscovery() {
    var fresh = named("Discovery");
    sub(fresh, basin);
    reasoner.flush();
    assertFalse(reasoner.getUnsatisfiableClasses().contains(fresh));
    assertTrue(reasoner.getSubClasses(land, false).containsEntity(fresh));
    reasoner.flush();
    compareWithStock();
    assertBuilds(1, 1, 1);
    assertEquals(1L, reasoner.hierarchyMetrics().get("flushes"));
  }

  @Test
  void anInconsistentAssertionCannotBeHiddenByThePriorHierarchy() {
    var fact = f.getOWLClassAssertionAxiom(impossible, f.getOWLNamedIndividual(iri("individual")));
    manager.addAxiom(root, fact);
    reasoner.flush();
    compareWithStock();
    assertFalse(reasoner.isConsistent());
    manager.removeAxiom(root, fact);
    reasoner.flush();
    compareWithStock();
    assertTrue(reasoner.isConsistent());
  }
}
