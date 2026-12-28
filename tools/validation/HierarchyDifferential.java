package org.integratedmodelling.klab.services.reasoner.owl;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import org.semanticweb.HermiT.ReasonerFactory;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.AddImport;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLClassExpression;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLNamedIndividual;
import org.semanticweb.owlapi.model.OWLObjectProperty;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.OWLOntologyCreationException;
import org.semanticweb.owlapi.model.OWLOntologyManager;
import org.semanticweb.owlapi.model.RemoveAxiom;
import org.semanticweb.owlapi.reasoner.NodeSet;

/** Compare each generated hierarchy with a fresh stock HermiT over the same imports closure. */
public final class HierarchyDifferential {
  private static final class Totals {
    long seeds, comparisons, rows, checks, full, incremental, additions, drops, widerTests, witnesses;
  }

  private final OWLOntologyManager manager = OWLManager.createOWLOntologyManager();
  private final OWLDataFactory factory = manager.getOWLDataFactory();
  private final OWLOntology root, part;
  private final Random random;
  private final List<OWLClass> names = new ArrayList<>();
  private final OWLObjectProperty property = factory.getOWLObjectProperty(iri("property"));
  private final OWLObjectProperty subProperty = factory.getOWLObjectProperty(iri("propertyB"));
  private final OWLNamedIndividual individual = factory.getOWLNamedIndividual(iri("individual"));
  private final OWLClass left, right;
  private final IncrementalHierarchyReasoner candidate;
  private final Totals totals;
  private final int seed;
  private final int originalNames;
  private String stage = "initial";

  private static IRI iri(String name) {
    return IRI.create("urn:stress:" + name);
  }

  private OWLClass declare(String name) {
    var c = factory.getOWLClass(iri(name));
    names.add(c);
    manager.addAxiom(part, factory.getOWLDeclarationAxiom(c));
    return c;
  }

  private void bound(OWLClass child, OWLClassExpression parent) {
    manager.addAxiom(random.nextBoolean() ? part : root, factory.getOWLSubClassOfAxiom(child, parent));
  }

  private HierarchyDifferential(int seed, Totals totals) throws OWLOntologyCreationException {
    this.seed = seed;
    this.totals = totals;
    random = new Random(7927L * seed);
    part = manager.createOntology(iri("part"));
    root = manager.createOntology(iri("root"));
    manager.applyChange(new AddImport(root, factory.getOWLImportsDeclaration(iri("part"))));
    var parent = declare("rootClass");
    left = declare("left");
    right = declare("right");
    var alias = declare("alias");
    var empty = declare("unsat");
    var mixed = declare("mixed");
    bound(left, parent);
    bound(right, parent);
    bound(empty, left);
    bound(empty, right);
    manager.addAxiom(root, factory.getOWLDisjointClassesAxiom(left, right));
    manager.addAxiom(part, factory.getOWLEquivalentClassesAxiom(alias, left));
    bound(mixed, factory.getOWLObjectUnionOf(left, right));
    manager.addAxiom(root, factory.getOWLEquivalentClassesAxiom(
        declare("some"), factory.getOWLObjectSomeValuesFrom(property, parent)));
    manager.addAxiom(root, factory.getOWLSubObjectPropertyOfAxiom(subProperty, property));
    if (seed % 4 == 0)
      manager.addAxiom(part, factory.getOWLClassAssertionAxiom(right, individual));
    if (seed % 3 == 0)
      manager.addAxiom(root, factory.getOWLEquivalentClassesAxiom(
          declare("singleton"), factory.getOWLObjectOneOf(individual)));
    if (seed % 5 == 0)
      manager.addAxiom(part, factory.getOWLFunctionalObjectPropertyAxiom(property));
    if (seed % 7 == 0)
      manager.addAxiom(part, factory.getOWLEquivalentClassesAxiom(declare("always"), factory.getOWLThing()));
    originalNames = names.size();
    candidate = new IncrementalHierarchyReasoner(root);
  }

  private static Set<Set<OWLClass>> groups(NodeSet<OWLClass> result) {
    return result.nodes().map(node -> node.getEntities()).collect(Collectors.toSet());
  }

  private void check(String operation, OWLClass name, Object expected, Object actual) {
    totals.checks++;
    if (!expected.equals(actual))
      throw new AssertionError(operation + " for " + name + " expected=" + expected + " actual=" + actual);
  }

  private void compare(int full, int incremental) {
    var stock = new ReasonerFactory().createReasoner(root);
    try {
      boolean consistent = stock.isConsistent();
      check("consistency", null, consistent, candidate.isConsistent());
      if (!consistent) throw new AssertionError("Inconsistent generated ontology");
      var all = new LinkedHashSet<>(names);
      all.add(factory.getOWLNothing());
      all.add(factory.getOWLThing());
      for (var c : all) {
        check("equivalents", c, stock.getEquivalentClasses(c).getEntities(),
            candidate.getEquivalentClasses(c).getEntities());
        check("satisfiability", c, stock.isSatisfiable(c), candidate.isSatisfiable(c));
        for (boolean direct : new boolean[] {true, false}) {
          check("parents direct=" + direct, c, groups(stock.getSuperClasses(c, direct)),
              groups(candidate.getSuperClasses(c, direct)));
          check("children direct=" + direct, c, groups(stock.getSubClasses(c, direct)),
              groups(candidate.getSubClasses(c, direct)));
        }
        totals.rows++;
      }
      var counts = candidate.hierarchyMetrics();
      if (counts.get("fullBuilds") != full || counts.get("incrementalBuilds") != incremental
          || counts.get("classifiedAdditions") != names.size() - originalNames
          || counts.get("hierarchyDrops") != full + incremental - 1)
        throw new AssertionError("Unexpected classification work " + counts);
      totals.comparisons++;
    } finally {
      stock.dispose();
    }
  }

  /** Restriction fillers draw from preceding batches. Add same-batch cycles separately. */
  private OWLClassExpression expression(int available, int depth) {
    if (depth == 0) return names.get(random.nextInt(available));
    var operand = expression(available, depth - 1);
    var role = random.nextBoolean() ? property : subProperty;
    return switch (random.nextInt(14)) {
      case 0 -> factory.getOWLObjectComplementOf(operand);
      case 1 -> factory.getOWLObjectUnionOf(operand, expression(available, depth - 1));
      case 2 -> factory.getOWLObjectIntersectionOf(operand, expression(available, depth - 1));
      case 3 -> factory.getOWLObjectSomeValuesFrom(role, operand);
      case 4 -> factory.getOWLObjectAllValuesFrom(role, operand);
      case 5 -> factory.getOWLObjectSomeValuesFrom(role.getInverseProperty(), operand);
      case 6 -> factory.getOWLObjectComplementOf(
          factory.getOWLObjectUnionOf(operand, names.get(random.nextInt(available))));
      case 7 -> factory.getOWLObjectAllValuesFrom(role.getInverseProperty(), operand);
      case 8 -> factory.getOWLObjectMaxCardinality(1, role, operand);
      case 9 -> factory.getOWLObjectMinCardinality(2, role, operand);
      case 10 -> factory.getOWLObjectOneOf(individual);
      case 11 -> factory.getOWLObjectHasValue(role, individual);
      default -> operand;
    };
  }

  private void extend(int batch) {
    stage = "extension " + batch;
    int start = names.size();
    int size = 3 + random.nextInt(4);
    for (int i = 0; i < size; i++) {
      var fresh = declare("q" + start + "_" + i);
      bound(fresh, expression(start, 2));
      if (random.nextBoolean()) bound(fresh, expression(start, 2));
      // No intervening hierarchy query. The original seed must cover both flushes.
      if (batch == 2 && i == 0) candidate.flush();
    }
    var a = names.get(start + 1);
    var b = names.get(start + 2);
    if (batch == 2) {
      bound(a, b);
      bound(b, a);
    } else {
      bound(names.get(start), factory.getOWLObjectUnionOf(a, b));
      bound(names.get(start), factory.getOWLObjectComplementOf(a));
    }
    candidate.flush();
    compare(1, batch);
  }

  private void run() {
    try {
      compare(1, 0);
      for (int batch = 1; batch <= 3; batch++) extend(batch);
      if (seed % 5 == 0) {
        // This makes an existing class unsatisfiable. Both edits require a full rebuild.
        var constraint = factory.getOWLSubClassOfAxiom(left, right);
        stage = "old class constraint";
        manager.addAxiom(root, constraint);
        candidate.flush();
        compare(2, 3);
        stage = "constraint removal";
        manager.applyChange(new RemoveAxiom(root, constraint));
        candidate.flush();
        compare(3, 3);
      }
      var counts = candidate.hierarchyMetrics();
      totals.full += counts.get("fullBuilds");
      totals.incremental += counts.get("incrementalBuilds");
      totals.additions += counts.get("classifiedAdditions");
      totals.drops += counts.get("hierarchyDrops");
      totals.widerTests += counts.get("widerTests");
      totals.witnesses += counts.get("widerWitnesses");
      totals.seeds++;
    } catch (RuntimeException | AssertionError failure) {
      throw new AssertionError("seed=" + seed + " stage=" + stage, failure);
    } finally {
      candidate.dispose();
    }
  }

  public static void main(String[] args) throws Exception {
    int seeds = args.length == 0 ? 240 : Integer.parseInt(args[0]);
    if (args.length > 1 || seeds <= 0)
      throw new IllegalArgumentException("Expected an optional positive seed count");
    var totals = new Totals();
    for (int i = 0; i < seeds; i++) new HierarchyDifferential(i + 1, totals).run();
    if (totals.seeds != seeds || totals.comparisons != 4L * seeds + 2L * (seeds / 5))
      throw new AssertionError("Incomplete differential run");
    System.out.printf(Locale.ROOT,
        "PASS seeds=%d comparisons=%d classRows=%d checks=%d fullBuilds=%d incrementalBuilds=%d "
            + "classifiedAdditions=%d hierarchyDrops=%d widerTests=%d widerWitnesses=%d%n",
        totals.seeds, totals.comparisons, totals.rows, totals.checks, totals.full, totals.incremental,
        totals.additions, totals.drops, totals.widerTests, totals.witnesses);
  }
}
