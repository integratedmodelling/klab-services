package org.integratedmodelling.klab.services.reasoner.owl;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import org.semanticweb.HermiT.Configuration;
import org.semanticweb.HermiT.Prefixes;
import org.semanticweb.HermiT.Reasoner;
import org.semanticweb.HermiT.hierarchy.ClassificationProgressMonitor;
import org.semanticweb.HermiT.hierarchy.Hierarchy;
import org.semanticweb.HermiT.hierarchy.QuasiOrderClassification;
import org.semanticweb.HermiT.model.AtomicConcept;
import org.semanticweb.HermiT.tableau.Tableau;
import org.semanticweb.owlapi.model.AddAxiom;
import org.semanticweb.owlapi.model.AddImport;
import org.semanticweb.owlapi.model.OWLAnnotationAssertionAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.OWLSubClassOfAxiom;
import org.semanticweb.owlapi.model.RemoveAxiom;

/**
 * Buffering HermiT backend for a single OWL actor. Always reload the tableau on HermiT's terms.
 * For a provably conservative extension we can seed its next classification with the previous
 * named hierarchy. No satisfiability, authorization, dependency or query result crosses a flush.
 */
final class IncrementalHierarchyReasoner extends Reasoner {
  private Hierarchy<AtomicConcept> seed;
  private Set<OWLOntology> imports;
  private volatile long flushes, hierarchyDrops, fullBuilds, incrementalBuilds, classifiedAdditions,
      fullNanos, incrementalNanos, widerTests, widerWitnesses, annotationRemovals;

  IncrementalHierarchyReasoner(OWLOntology root) {
    super(defaultConfiguration(), root);
    imports = closure();
  }

  private static Configuration defaultConfiguration() {
    // Match ReasonerFactory.createReasoner(ontology), including its datatype policy.
    var configuration = new Configuration();
    configuration.ignoreUnsupportedDatatypes = true;
    return configuration;
  }

  private Set<OWLOntology> closure() {
    var result = Collections.newSetFromMap(new IdentityHashMap<OWLOntology, Boolean>());
    m_rootOntology.importsClosure().forEach(result::add);
    return result;
  }

  @Override
  public void flush() {
    if (m_pendingChanges.isEmpty()) return;
    flushes++;
    // HermiT clears its live change list during flush. Forget the seed before any failing work.
    var classified = m_atomicConceptHierarchy;
    var previous = classified == null ? seed : classified;
    seed = null;
    var current = closure();
    boolean extend = previous != null && imports.equals(current) && onlyFreshBounds(previous);
    super.flush();
    imports = current;
    if (m_atomicConceptHierarchy == null) {
      if (classified != null) hierarchyDrops++;
      if (extend) seed = previous;
    }
  }

  /**
   * Assign all new names the empty set. Every old model then satisfies all additional
   * inclusions, even with mutually recursive bounds. Thus old subsumptions cannot change
   * and no satisfiable old class can be below a new one. Check against the same seed across
   * successive flushes before the next classification.
   */
  private boolean onlyFreshBounds(Hierarchy<AtomicConcept> previous) {
    for (var change : m_pendingChanges) {
      // The derived ontology imports the bearer namespace on first use. Adding a path to
      // an already included document does not change the root's union of axioms. The
      // identity check in flush rejects changes to the set of imported documents.
      // Compare closure objects to closure objects. OWLAPI's getImportedOntology can
      // return a different wrapper for the very same document.
      if (change instanceof AddImport added
          && m_rootOntology.getOWLOntologyManager()
              .getImportedOntology(added.getImportDeclaration()) != null) continue;
      // SemanticsBuilder can replace the display label installed by OWL.makeSubclass.
      // Annotation assertions still retire source proofs but have no DL interpretation.
      if (change instanceof RemoveAxiom remove
          && remove.getAxiom() instanceof OWLAnnotationAssertionAxiom) {
        annotationRemovals++;
        continue;
      }
      if (!(change instanceof AddAxiom add)) return false;
      var axiom = add.getAxiom();
      if (!axiom.isLogicalAxiom()) continue;
      if (!(axiom instanceof OWLSubClassOfAxiom bound)
          || !(bound.getSubClass() instanceof OWLClass child)
          || child.isBuiltIn()) return false;
      String iri = child.getIRI().toString();
      if (Prefixes.isInternalIRI(iri)
          || previous.getNodeForElement(AtomicConcept.create(iri)) != null) return false;
    }
    return true;
  }

  @Override
  protected Hierarchy<AtomicConcept> classifyAtomicConcepts(
      Tableau tableau, ClassificationProgressMonitor monitor, AtomicConcept top, AtomicConcept bottom,
      Set<AtomicConcept> elements, boolean forceQuasiOrder) {
    // HermiT also calls this hook with synthetic concepts for data properties.
    if (top != AtomicConcept.THING || bottom != AtomicConcept.NOTHING || tableau != m_tableau)
      return super.classifyAtomicConcepts(tableau, monitor, top, bottom, elements, forceQuasiOrder);
    var previous = seed;
    seed = null;
    long start = System.nanoTime();
    if (previous != null && elements.containsAll(previous.getAllElements())) {
      int added = elements.size() - previous.getAllElements().size();
      var result = added == 0 ? previous
          : new Extension(tableau, monitor, elements, previous).classify();
      incrementalNanos += System.nanoTime() - start;
      classifiedAdditions += added;
      incrementalBuilds++;
      return result;
    }
    var result = tableau.isDeterministic() && !forceQuasiOrder
        ? super.classifyAtomicConcepts(tableau, monitor, top, bottom, elements, false)
        : new Batched(tableau, monitor, elements).classify();
    fullNanos += System.nanoTime() - start;
    fullBuilds++;
    return result;
  }

  @Override
  public void dispose() {
    seed = null;
    imports = null;
    super.dispose();
  }

  Map<String, Long> hierarchyMetrics() {
    return Map.of("flushes", flushes, "hierarchyDrops", hierarchyDrops,
        "fullBuilds", fullBuilds, "fullNanos", fullNanos,
        "incrementalBuilds", incrementalBuilds, "incrementalNanos", incrementalNanos,
        "classifiedAdditions", classifiedAdditions,
        "widerTests", widerTests, "widerWitnesses", widerWitnesses,
        "annotationRemovals", annotationRemovals);
  }

  /** HermiT 1.4.5.519 normally tries one joint countermodel for 3–6 possible parents.
   * Broad disjunctions can leave several dozen. A single model of the child outside all
   * those parents refutes every candidate. Failure proves nothing about individual edges,
   * so use HermiT's ordinary traversal in that case. Bound the number of assumptions. */
  private class Batched extends QuasiOrderClassification {
    private static final int MAX_CANDIDATES = 64;

    Batched(Tableau tableau, ClassificationProgressMonitor monitor, Set<AtomicConcept> elements) {
      super(tableau, monitor, AtomicConcept.THING, AtomicConcept.NOTHING, elements);
    }

    @Override
    protected boolean isEveryPossibleSubsumerNonSubsumer(
        Set<AtomicConcept> candidates, AtomicConcept child, int lower, int upper) {
      if (candidates.size() < upper || candidates.size() > MAX_CANDIDATES)
        return super.isEveryPossibleSubsumerNonSubsumer(candidates, child, lower, upper);
      widerTests++;
      boolean witness = super.isEveryPossibleSubsumerNonSubsumer(
          candidates, child, lower, MAX_CANDIDATES + 1);
      if (witness) widerWitnesses++;
      return witness;
    }
  }

  /** Supply known edges and initial candidates. HermiT checks nondeterministic candidates,
   * collapses equivalent groups and computes direct edges on the complete, extended graph. */
  private final class Extension extends Batched {
    private final Hierarchy<AtomicConcept> previous;

    Extension(Tableau tableau, ClassificationProgressMonitor monitor, Set<AtomicConcept> elements,
        Hierarchy<AtomicConcept> previous) {
      super(tableau, monitor, elements);
      this.previous = previous;
    }

    @Override
    protected double updateSubsumptionsUsingLeafNodeStrategy(double tasks) {
      for (var concept : m_elements) {
        var old = previous.getNodeForElement(concept);
        if (old != null) {
          addKnownSubsumptions(concept, old.getEquivalentElements());
          for (var parent : old.getParentNodes())
            addKnownSubsumption(concept, parent.getRepresentative());
        } else {
          var root = buildModelForConcept(concept);
          if (root == null) {
            makeConceptUnsatisfiable(concept);
          } else {
            // A witness rules out every absent candidate. Only deterministic labels prove
            // an edge outright. Other labels still need the classifier's subsumption tests.
            readKnownSubsumersFromRootNode(concept, root);
            readPossibleSubsumersFromNodeLabel(concept, root.getCanonicalNode());
          }
        }
        m_progressMonitor.elementClassified(concept);
      }
      return tasks;
    }
  }
}
