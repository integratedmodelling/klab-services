package org.integratedmodelling.klab.services.reasoner.owl;

import static org.integratedmodelling.klab.services.reasoner.owl.TargetedBoundDiscoveryTest.*;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import org.integratedmodelling.common.lang.Axiom;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.SemanticType;

/**
 * Standalone companion to TargetedBoundDiscoveryTest. Use a fresh JVM per variant.
 * Exclude trial zero and fixture construction. Classify only after all timed searches.
 */
public final class BoundDiscoveryProfile {
  public static void main(String[] args) throws Exception {
    var cpu = ManagementFactory.getThreadMXBean();
    if (!cpu.isCurrentThreadCpuTimeSupported()) throw new UnsupportedOperationException();
    for (int trial = 0; trial < 4; trial++) {
      try (var fixture = new Fixture()) {
        for (int i = 0; i < 60; i++) fixture.trial(i, "Marker");
        var roots = new ArrayList<Concept>();
        for (int i = 0; i < 32; i++) {
          String name = "Head" + i;
          fixture.domain.define(List.of(
              Axiom.ClassAssertion(name, EnumSet.of(SemanticType.SUBJECT, SemanticType.OBSERVABLE)),
              Axiom.SubClass("Rock", name)));
          var current = fixture.c(name);
          fixture.add(fixture.f.getOWLSubClassOfAxiom(current, fixture.c("Rock")));
          if (i % 10 == 0) {
            fixture.add(fixture.f.getOWLSubClassOfAxiom(
                fixture.f.getOWLObjectIntersectionOf(current, fixture.c("Rock")), fixture.c("Trial" + i)));
          }
          roots.add(fixture.domain.getConcept(name));
        }

        fixture.owl.flushReasoner();
        var support = new OWLSemanticClauseSupport(fixture.owl);
        var results = new ArrayList<List<String>>();
        var before = fixture.owl.compilationMetrics();
        long start = System.nanoTime();
        long threadStart = cpu.getCurrentThreadCpuTime();
        for (var root : roots) results.add(actualBounds(support, root));
        long elapsed = System.nanoTime() - start;
        long used = cpu.getCurrentThreadCpuTime() - threadStart;
        var after = fixture.owl.compilationMetrics();
        var oracle = new OWLSemanticClauseSupport(fixture.owl);
        int positives = 0;
        for (int i = 0; i < roots.size(); i++) {
          var expected = normalize(legacyBounds(fixture.owl, oracle, roots.get(i)));
          if (!expected.equals(results.get(i))) throw new AssertionError("Different records for root " + i);
          if (!expected.isEmpty()) positives++;
        }
        if (positives != 4) throw new AssertionError("Expected four positive roots, got " + positives);
        System.out.printf(Locale.ROOT,
            "trial=%d roots=%d positive=%d wallMs=%.2f cpuMs=%.2f requests=%d indexBuilds=%s%n",
            trial, results.size(), positives, elapsed / 1e6, used / 1e6,
            after.get("entailmentQueries") - before.get("entailmentQueries"),
            after.containsKey("boundIndexBuilds")
                ? after.get("boundIndexBuilds") - before.get("boundIndexBuilds") : "unavailable");
      }
    }
  }
}
