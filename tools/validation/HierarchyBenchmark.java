package org.integratedmodelling.klab.services.reasoner.owl;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.semanticweb.HermiT.ReasonerFactory;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.reasoner.InferenceType;
import org.semanticweb.owlapi.reasoner.NodeSet;
import org.semanticweb.owlapi.reasoner.OWLReasoner;

/** Paired JDK 21 benchmark on a flattened local ontology. Neither backend shares state. */
public final class HierarchyBenchmark {
  private record Backend(String name, OWLReasoner reasoner, List<Double> times) {
    void classify(OWLClass region, int trial) {
      long start = System.nanoTime();
      reasoner.flush();
      if (reasoner.isPrecomputed(InferenceType.CLASS_HIERARCHY))
        throw new AssertionError("Expected a cold hierarchy before each measurement");
      if (!reasoner.isConsistent()) throw new AssertionError("Inconsistent input");
      long flushed = System.nanoTime();
      var cpu = ManagementFactory.getThreadMXBean();
      long before = cpu.getCurrentThreadCpuTime();
      int size = reasoner.getSubClasses(region, false).entities().toList().size();
      long end = System.nanoTime();
      double total = (end - start) * 1e-6;
      double cpuMs = (cpu.getCurrentThreadCpuTime() - before) * 1e-6;
      if (trial > 0) times.add(total);
      System.out.printf(Locale.ROOT,
          "%s trial=%d totalMs=%.3f hierarchyMs=%.3f hierarchyCpuMs=%.3f descendants=%d%n",
          name, trial, total, (end - flushed) * 1e-6, cpuMs, size);
    }
  }

  private static Set<Set<OWLClass>> groups(NodeSet<OWLClass> result) {
    return result.nodes().map(node -> node.getEntities()).collect(Collectors.toSet());
  }

  private static void compare(OWLOntology ontology, OWLReasoner a, OWLReasoner b) {
    var names = ontology.getClassesInSignature();
    var factory = ontology.getOWLOntologyManager().getOWLDataFactory();
    names.add(factory.getOWLThing());
    names.add(factory.getOWLNothing());
    for (var c : names) {
      if (!a.getEquivalentClasses(c).getEntities().equals(b.getEquivalentClasses(c).getEntities())
          || a.isSatisfiable(c) != b.isSatisfiable(c))
        throw new AssertionError("Mismatch on " + c);
      for (boolean direct : new boolean[] {false, true}) {
        if (!groups(a.getSubClasses(c, direct)).equals(groups(b.getSubClasses(c, direct)))
            || !groups(a.getSuperClasses(c, direct)).equals(groups(b.getSuperClasses(c, direct))))
          throw new AssertionError("Hierarchy mismatch on " + c + " direct=" + direct);
      }
    }
    System.out.println("Verified " + names.size() + " names");
  }

  public static void main(String[] args) throws Exception {
    if (args.length != 3)
      throw new IllegalArgumentException("Expected a flattened ontology path, parent IRI and odd trial count");
    var manager = OWLManager.createOWLOntologyManager();
    var ontology = manager.loadOntologyFromOntologyDocument(new File(args[0]));
    if (ontology.importsDeclarations().findAny().isPresent())
      throw new IllegalArgumentException("Expected an imports-expanded ontology");
    var factory = manager.getOWLDataFactory();
    var region = factory.getOWLClass(IRI.create(args[1]));
    if (!ontology.containsClassInSignature(region.getIRI()))
      throw new IllegalArgumentException("Unknown parent");
    int trials = Integer.parseInt(args[2]);
    if (trials <= 0 || trials % 2 == 0) throw new IllegalArgumentException("Use odd positive trials");
    var reference = new ReasonerFactory().createReasoner(ontology);
    var candidate = new IncrementalHierarchyReasoner(ontology);
    var order = new ArrayList<>(List.of(new Backend("reference", reference, new ArrayList<>()),
        new Backend("candidate", candidate, new ArrayList<>())));
    try {
      for (int i = -1; i <= trials; i++) {
        if (i >= 0) {
          var name = factory.getOWLClass(IRI.create("urn:klab:hierarchy-test:" + i));
          if (ontology.containsClassInSignature(name.getIRI()))
            throw new IllegalArgumentException("Name collision");
          manager.addAxiom(ontology, factory.getOWLDeclarationAxiom(name));
          manager.addAxiom(ontology, factory.getOWLSubClassOfAxiom(name, region));
        }
        for (var backend : order) backend.classify(region, i);
        compare(ontology, reference, candidate);
        Collections.reverse(order);
      }
      for (var backend : order) {
        Collections.sort(backend.times);
        System.out.println(backend.name + " medianMs=" + backend.times.get(trials / 2));
      }
      var metrics = candidate.hierarchyMetrics();
      System.out.println(metrics);
      if (metrics.get("fullBuilds") != 1L
          || metrics.get("incrementalBuilds") != trials + 1L
          || metrics.get("classifiedAdditions") != trials + 1L)
        throw new AssertionError("Unexpected classification work");
    } finally {
      reference.dispose();
      candidate.dispose();
    }
  }
}
