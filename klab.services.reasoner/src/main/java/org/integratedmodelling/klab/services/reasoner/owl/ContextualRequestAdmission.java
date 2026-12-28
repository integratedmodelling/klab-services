package org.integratedmodelling.klab.services.reasoner.owl;

import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.SemanticRole;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.semanticweb.owlapi.model.OWLObjectMinCardinality;

/** Request permission only: never a computational mapping, observed member or coverage proof. */
public final class ContextualRequestAdmission {
  private ContextualRequestAdmission() {}

  /** A direct request or several valid native witnesses gives no unique routing choice. */
  public record Decision(boolean admitted, Concept contained) {}
  private static final Decision DIRECT = new Decision(true, null);
  private static final Decision DENIED = new Decision(false, null);

  public static boolean admits(OWL owl, Concept request, Concept context) {
    return evaluate(owl, request, context, false).admitted();
  }

  /** Retain the native witness during admission. Never infer a route from two
   * separately admissible types or launch a second hierarchy walk for planning. */
  public static Decision evaluate(OWL owl, Concept request, Concept context, boolean unique) {
    // Other activities retain their existing applicability/emergence/occurrence contracts.
    if (context == null || !(request.is(SemanticType.QUALITY) || request.is(SemanticType.PROCESS)))
      return DIRECT;
    var clauses = new OWLSemanticClauseSupport(owl);
    var bounds = clauses.bearerConstraints(request);
    if (bounds.isEmpty()
        || clauses.clauseCompatibility(request, SemanticRole.INHERENT, context)
            == OWLSemanticClauseSupport.Compatibility.COMPATIBLE) return DIRECT;

    // One named native bearer must prove the complete native bearer conjunction. Distinct
    // declarations cannot silently coalesce identities. Only named container/native parents are traversed;
    // no transitive containment, geometry, generic min-zero entailment or runtime lookup is used.
    var endpoints = new java.util.HashSet<org.semanticweb.owlapi.model.OWLClass>();
    for (var declaration : ObservationalContainmentSupport.declarationsForContainer(owl, context)) {
      var restriction = (OWLObjectMinCardinality) declaration.getSuperClass();
      var declaredMember = restriction.getFiller().asOWLClass();
      if (!ObservationalContainmentSupport.supportedPair(
          owl.getConceptFor(declaration.getSubClass().asOWLClass()), owl.getConceptFor(declaredMember))) continue;
      endpoints.add(declaredMember);
    }
    if (endpoints.isEmpty()) return DENIED;
    Concept witness = null;
    for (var namedWitness : bounds.stream()
        .flatMap(bound -> namedBearerCandidates(bound.filler()))
        .distinct().toList()) {
      var nativeBearer = owl.getConceptFor(namedWitness);
      if (nativeBearer == null || !owl.isSatisfiable(nativeBearer)
          || clauses.clauseCompatibility(request, SemanticRole.INHERENT, nativeBearer)
          != OWLSemanticClauseSupport.Compatibility.COMPATIBLE) continue;
      var visited = new java.util.HashSet<org.semanticweb.owlapi.model.OWLClass>();
      var parents = new java.util.ArrayDeque<Concept>();
      parents.add(nativeBearer);
      while (!parents.isEmpty()) {
        var current = parents.removeFirst();
        var named = owl.getOWLClass(current);
        if (!visited.add(named)) continue;
        if (endpoints.contains(named)) {
          if (!unique || witness != null) return DIRECT;
          witness = nativeBearer;
          break;
        }
        parents.addAll(owl.getParents(current));
      }
    }
    return witness == null ? DENIED : new Decision(true, witness);
  }

  /** Named leaves of positive boolean bounds are candidates, never proofs on their own.
   * Do not descend into complements or restrictions and invent a native bearer from a filler. */
  static java.util.stream.Stream<org.semanticweb.owlapi.model.OWLClass> namedBearerCandidates(
      org.semanticweb.owlapi.model.OWLClassExpression expression) {
    if (!expression.isAnonymous()) return java.util.stream.Stream.of(expression.asOWLClass());
    if (expression instanceof org.semanticweb.owlapi.model.OWLObjectIntersectionOf intersection)
      return intersection.operands().flatMap(ContextualRequestAdmission::namedBearerCandidates);
    if (expression instanceof org.semanticweb.owlapi.model.OWLObjectUnionOf union)
      return union.operands().flatMap(ContextualRequestAdmission::namedBearerCandidates);
    return java.util.stream.Stream.empty();
  }
}
