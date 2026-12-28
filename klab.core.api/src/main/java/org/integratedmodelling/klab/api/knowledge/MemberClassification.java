package org.integratedmodelling.klab.api.knowledge;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import org.integratedmodelling.klab.api.services.Reasoner;

/** Semantic checks for one member at one instant. No graph reads or cross-member cache. */
public enum MemberClassification {
  INCOMPLETE,
  INCLUDED,
  EXCLUDED;

  private static List<Concept> attributions(Reasoner reasoner, Observable member) {
    var values = new ArrayList<>(reasoner.directTraits(member));
    values.addAll(reasoner.directRoles(member));
    return values;
  }

  public static boolean concretePredicate(Concept value) {
    return value != null && value.is(SemanticType.PREDICATE)
        && !value.isAbstract() && !value.is(SemanticType.ABSTRACT)
        && !value.is(SemanticType.NOTHING);
  }

  /** Existing members of the lexical family, including classes excluded by the final filter. */
  public static List<Concept> existing(Reasoner reasoner, Observable member, Concept family) {
    var classified = new LinkedHashMap<String, Concept>();
    for (var value : attributions(reasoner, member)) {
      boolean same = java.util.Objects.equals(value.getUrn(), family.getUrn());
      if (!same && !reasoner.is(value, family)) continue;
      // The unbound fallback can see a refinement during satisfiability checking.
      if (!concretePredicate(value) || !reasoner.satisfiable(value) || (!same && !reasoner.is(value, family)))
        throw new IllegalArgumentException("Member has an invalid attribution in this predicate family");
      classified.putIfAbsent(value.getUrn(), value);
    }
    return List.copyOf(classified.values());
  }

  /** Check every value of each required family before testing the requested conjunction. */
  public static MemberClassification evaluate(
      Reasoner reasoner, Observable member, List<Concept> families, List<Concept> requested) {
    var values = attributions(reasoner, member);
    var validity = new IdentityHashMap<Concept, Boolean>(values.size());
    java.util.function.Predicate<Concept> valid = p -> validity.computeIfAbsent(
        p, value -> concretePredicate(value) && reasoner.satisfiable(value));
    for (var family : families) {
      if (family == null) return INCOMPLETE;
      boolean known = false;
      for (var value : values) {
        if (value == null) throw new IllegalStateException("Invalid native predicate");
        if (!reasoner.is(value, family)) continue;
        if (!valid.test(value))
          throw new IllegalStateException("Invalid native attribution in selection family");
        known = true;
      }
      if (!known) return INCOMPLETE;
    }
    for (var predicate : requested) {
      if (predicate == null || values.stream().noneMatch(p -> valid.test(p) && reasoner.is(p, predicate)))
        return EXCLUDED;
    }
    return INCLUDED;
  }
}
