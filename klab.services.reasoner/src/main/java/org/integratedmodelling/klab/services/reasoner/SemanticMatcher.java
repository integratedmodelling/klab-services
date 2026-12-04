package org.integratedmodelling.klab.services.reasoner;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.util.*;
import java.util.function.Function;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.SemanticRole;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.Semantics;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.services.reasoner.internal.SemanticsBuilder;

/**
 * Computes semantic distance between concepts, with configurable caching. Clients should also
 * provide similar caching to minimize network traffic.
 */
public class SemanticMatcher {

  interface Operations {
    Collection<Concept> traits(Semantics concept);

    boolean hasTrait(Semantics concept, Concept trait);

    default boolean hasAttributionRules() { return false; }

    default Concept withoutAttributionTraits(Concept concept, Scope scope) { return concept; }

    default boolean assertedAttribution(Concept source, Semantics bearer) {
      return false;
    }

    default boolean entailsAttributedPredicate(Concept source, Concept target, Semantics bearer) {
      return false;
    }

    Collection<Concept> roles(Semantics concept);

    boolean hasRole(Semantics concept, Concept role);

    Concept directInherent(Semantics concept);

    Concept inherent(Semantics concept);

    Concept goal(Semantics concept);

    Concept cooccurrent(Semantics concept);

    Concept causant(Semantics concept);

    Concept caused(Semantics concept);

    Concept adjacent(Semantics concept);

    Concept compresent(Semantics concept);

    Concept relativeTo(Semantics concept);

    Pair<Concept, List<SemanticType>> splitOperators(Semantics concept);

    Concept withoutModifiers(Concept concept, Scope scope);

    boolean is(Semantics concept, Semantics other);

    Collection<Concept> parents(Semantics concept);

    Scope serviceScope();

    long knowledgeRevision();

    default org.integratedmodelling.klab.api.services.Authority.SemanticDistance authorityDistance(
        Concept target, Concept candidate) {
      return org.integratedmodelling.klab.api.services.Authority.SemanticDistance.unsupported();
    }
    default boolean hasConfiguredAuthorities() { return false; }
  }

  private static final class ServiceOperations implements Operations {
    private final ReasonerService service;

    private ServiceOperations(ReasonerService service) {
      this.service = service;
    }

    public boolean hasAttributionRules() {
      return service.hasAttributionRules();
    }

    public Concept withoutAttributionTraits(Concept concept, Scope scope) {
      return SemanticsBuilder.create(concept, service, scope)
          .without(SemanticRole.modifiers()).without(SemanticRole.TRAIT).buildConcept();
    }

    public boolean assertedAttribution(Concept source, Semantics bearer) {
      return service.assertedAttribution(source, bearer);
    }

    public boolean entailsAttributedPredicate(Concept source, Concept target, Semantics bearer) {
      return service.entailsAttributedPredicate(source, target, bearer);
    }

    public Collection<Concept> traits(Semantics concept) {
      return service.traits(concept);
    }

    public boolean hasTrait(Semantics concept, Concept trait) {
      return service.hasTrait(concept, trait);
    }

    public Collection<Concept> roles(Semantics concept) {
      return service.roles(concept);
    }

    public boolean hasRole(Semantics concept, Concept role) {
      return service.hasRole(concept, role);
    }

    public Concept directInherent(Semantics concept) {
      return service.directInherent(concept);
    }

    public Concept inherent(Semantics concept) {
      return service.inherent(concept);
    }

    public Concept goal(Semantics concept) {
      return service.goal(concept);
    }

    public Concept cooccurrent(Semantics concept) {
      return service.cooccurrent(concept);
    }

    public Concept causant(Semantics concept) {
      return service.causant(concept);
    }

    public Concept caused(Semantics concept) {
      return service.caused(concept);
    }

    public Concept adjacent(Semantics concept) {
      return service.adjacent(concept);
    }

    public Concept compresent(Semantics concept) {
      return service.compresent(concept);
    }

    public Concept relativeTo(Semantics concept) {
      return service.relativeTo(concept);
    }

    public Pair<Concept, List<SemanticType>> splitOperators(Semantics concept) {
      return service.splitOperators(concept);
    }

    public Concept withoutModifiers(Concept concept, Scope scope) {
      return SemanticsBuilder.create(concept, service, scope)
          .without(SemanticRole.modifiers())
          .buildConcept();
    }

    public boolean is(Semantics concept, Semantics other) {
      return service.is(concept, other);
    }

    public Collection<Concept> parents(Semantics concept) {
      return service.parents(concept);
    }

    public Scope serviceScope() {
      return service.serviceScope();
    }

    public org.integratedmodelling.klab.api.services.Authority.SemanticDistance authorityDistance(
        Concept target, Concept candidate) {
      return service.authoritySemanticDistance(target, candidate);
    }
    public boolean hasConfiguredAuthorities() { return service.hasConfiguredAuthorities(); }

    public long knowledgeRevision() {
      return service.knowledgeRevision();
    }
  }

  private record DistanceKey(long revision, Concept target, Concept other, Concept context) {}

  private record HierarchyKey(long revision, Semantics from, Semantics to) {}

  private final Operations operations;

  /**
   * Cache for non-contextual matching with inherency=true and no abstract predicates incarnation
   */
  private final Cache<DistanceKey, Integer> distanceCache =
      Caffeine.newBuilder().maximumSize(10_000).recordStats().build();

  private final Cache<HierarchyKey, Integer> assertedDistanceCache =
      Caffeine.newBuilder().maximumSize(20_000).recordStats().build();

  public SemanticMatcher(ReasonerService reasonerService) {
    this(new ServiceOperations(reasonerService));
  }

  SemanticMatcher(Operations operations) {
    this.operations = operations;
  }

  public int semanticDistance(Semantics target, Semantics other) {
    return semanticDistance(target, other, null);
  }

  public int semanticDistance(Semantics target, Semantics other, Semantics context) {
    Objects.requireNonNull(target, "target");
    Objects.requireNonNull(other, "other");
    Concept targetConcept = target.asConcept();
    Concept otherConcept = other.asConcept();
    Concept contextConcept = context == null ? null : context.asConcept();
    // Authority policy may change independently of OWL revision, including inside modifiers.
    // Bypass the aggregate cache whenever live bridges exist until a policy revision API is defined.
    if (operations.hasConfiguredAuthorities()) return semanticDistance(targetConcept, otherConcept,
        contextConcept, true, null, operations.serviceScope());
    var key =
        new DistanceKey(
            operations.knowledgeRevision(), targetConcept, otherConcept, contextConcept);
    return distanceCache.get(
        key,
        ignored ->
            semanticDistance(
                targetConcept,
                otherConcept,
                contextConcept,
                true,
                null,
                operations.serviceScope()));
  }

  /**
   * The workhorse of semantic distance computation can also consider any predicates that were
   * abstract in the lineage of the passed concept (i.e. the concept is the result of a query with
   * the abstract predicates, which has been contextualized to incarnate them into the passed
   * correspondence with concrete counterparts). In that case, and only in that case, the distance
   * between a concrete candidate and one that contains its predicates in the abstract form can be
   * positive, i.e. a concept with abstract predicates can resolve one with concrete subclasses as
   * long as the lineage contains its resolution.
   *
   * <p>Remains public to address special situations when we have abstract resolutions or special
   * needs about inherency.
   *
   * @param to
   * @param context
   * @param compareInherency
   * @param resolvedAbstractPredicates
   * @return
   */
  public int semanticDistance(
      Concept from,
      Concept to,
      Concept context,
      boolean compareInherency,
      Map<Concept, Concept> resolvedAbstractPredicates,
      Scope scope) {

    if (!org.integratedmodelling.klab.services.reasoner.owl.QuantitativeContainmentSupport.sameOperands(from, to))
      return -50;
    if (from.is(SemanticType.PREDICATE) && to.is(SemanticType.PREDICATE)
        && from.getDescriptionType() != null && to.getDescriptionType() != null
        && from.getDescriptionType() != to.getDescriptionType()) return -50;

    if (from.getUrn().equals(to.getUrn()) && context == null) {
      return 0;
    }

    int distance = 0;

    int mainDistance =
        coreDistance(from, to, context, compareInherency, resolvedAbstractPredicates, scope);
    distance += mainDistance * 50;
    if (distance < 0) {
      return distance;
    }

    // should have all the same traits - additional traits are allowed only
    // in contextual types
    Set<Concept> acceptedTraits = new HashSet<>();
    List<Concept> requiredTraits = new ArrayList<>();
    for (Concept t : operations.traits(from)) {
      if (t.isAbstract()
          && resolvedAbstractPredicates != null
          && resolvedAbstractPredicates.containsKey(t)) {
        int predicateDistance = assertedDistance(resolvedAbstractPredicates.get(t), t);
        if (predicateDistance < 0) {
          return -50;
        }
        distance += predicateDistance;
        acceptedTraits.add(resolvedAbstractPredicates.get(t));
      } else {
        requiredTraits.add(t);
      }
    }
    var candidateTraits = operations.traits(to);
    var traitMatches = matchTraits(requiredTraits, candidateTraits,
        candidate -> acceptedTraits.contains(candidate) || operations.hasTrait(from, candidate));
    if (traitMatches == null) return -50;
    distance += traitMatches.distance();
    acceptedTraits.addAll(traitMatches.acceptedCandidates());

    for (Concept t : candidateTraits) {
      if (!acceptedTraits.contains(t) && !operations.hasTrait(from, t)) {
        int attribution = attributionRefinement(t, requiredTraits, candidateTraits, to);
        if (attribution < 0) return -50;
        distance += attribution;
      }
    }

    // same with roles.
    Set<Concept> acceptedRoles = new HashSet<>();
    for (Concept t : operations.roles(from)) {
      if (t.isAbstract()
          && resolvedAbstractPredicates != null
          && resolvedAbstractPredicates.containsKey(t)) {
        int predicateDistance = assertedDistance(resolvedAbstractPredicates.get(t), t);
        if (predicateDistance < 0) {
          return -50;
        }
        distance += predicateDistance;
        acceptedRoles.add(resolvedAbstractPredicates.get(t));
      } else {
        boolean ok = operations.hasRole(to, t);
        if (!ok) {
          return -50;
        }
      }
    }

    for (Concept t : operations.roles(to)) {
      if (!acceptedRoles.contains(t) && !operations.hasRole(from, t)) {
        return -50;
      }
    }

    int component;

    if (compareInherency) {
      /*
       * any EXPLICIT inherency must be the same in both.
       */
      Concept ourExplicitInherent = operations.directInherent(from);
      Concept itsExplicitInherent = operations.directInherent(to);

      if (ourExplicitInherent != null || itsExplicitInherent != null) {
        if (ourExplicitInherent != null && itsExplicitInherent != null) {
          component = distance(ourExplicitInherent, itsExplicitInherent, true);

          if (component < 0) {
            return normalizedIncompatibility(component);
          }
          distance += component;
        } else {
          return -50;
        }
      }

      /*
       * inherency must be same (theirs is ours) unless our inherent type is abstract
       */
      Concept ourInherent = operations.inherent(from);
      Concept itsInherent = operations.inherent(to);

      if (ourInherent != null || itsInherent != null) {

        if (ourInherent != null && ourInherent.isAbstract()) {
          component = distance(ourInherent, itsInherent, false);
        } else if (ourInherent == null && context != null) {
          /*
           * Situations like: does XXX resolve YYY of ZZZ when ZZZ is the context.
           */
          component = distance(context, itsInherent, false);
        } else {
          component = distance(ourInherent, itsInherent, false);
        }

        if (component < 0) {
          return normalizedIncompatibility(component);
        }
        distance += component;
      }
    }

    component = distance(operations.goal(from), operations.goal(to), false);
    if (component < 0) {
      return normalizedIncompatibility(component);
    }
    distance += component;

    component = distance(operations.cooccurrent(from), operations.cooccurrent(to), false);
    if (component < 0) {
      return normalizedIncompatibility(component);
    }
    distance += component;

    component = distance(operations.causant(from), operations.causant(to), false);
    if (component < 0) {
      return normalizedIncompatibility(component);
    }
    distance += component;

    component = distance(operations.caused(from), operations.caused(to), false);
    if (component < 0) {
      return normalizedIncompatibility(component);
    }
    distance += component;

    component = distance(operations.adjacent(from), operations.adjacent(to), false);
    if (component < 0) {
      return normalizedIncompatibility(component);
    }
    distance += component;

    component = distance(operations.compresent(from), operations.compresent(to), false);
    if (component < 0) {
      return normalizedIncompatibility(component);
    }
    distance += component;

    component = distance(operations.relativeTo(from), operations.relativeTo(to), false);
    if (component < 0) {
      return normalizedIncompatibility(component);
    }
    distance += component;

    return distance;
  }

  private static int normalizedIncompatibility(int component) {
    return -Math.max(10, Math.abs(component) / 10);
  }

  /**
   * Get the distance between the core described observables after factoring out all operators and
   * ensuring they are the same. If not the same, the concepts are incompatible and the distance is
   * negative.
   *
   * @param to
   * @return
   */
  public int coreDistance(
      Concept from,
      Concept to,
      Concept context,
      boolean compareInherency,
      Map<Concept, Concept> resolvedAbstractPredicates,
      Scope scope) {

    if (from == to || from.equals(to)) {
      return 0;
    }

    Pair<Concept, List<SemanticType>> c1ops = operations.splitOperators(from);
    Pair<Concept, List<SemanticType>> c2ops = operations.splitOperators(to);

    if (!c1ops.getSecond().equals(c2ops.getSecond())) {
      return -50;
    }

    if (!c1ops.getSecond().isEmpty()) {
      /*
       * if operators were extracted, the distance must take into account traits and
       * the like for the concepts they describe, so call the main method again, which
       * will call this and perform the core check below.
       */
      return semanticDistance(
          c1ops.getFirst(),
          c2ops.getFirst(),
          context,
          compareInherency,
          resolvedAbstractPredicates,
          scope);
    }

    var core1 = operations.withoutModifiers(c1ops.getFirst(), scope);
    var core2 = operations.withoutModifiers(c2ops.getFirst(), scope);

    /*
     * FIXME this must check: have operator ? (operator == operator && coreObs ==
     * coreObs) : coreObs == coreObs;
     */

    if (core1 == null || core2 == null) {
      return -100;
    }

    if (!from.is(SemanticType.PREDICATE) && !core1.equals(core2)) {
      if (sameAttributionHead(from, to, scope)) return 0;
      /*
       * in order to resolve an observation, the core observables must be equal;
       * subsumption is not OK (lidar elevation does not resolve elevation as it
       * creates different observations; same for different observation techniques -
       * easy strategy to annotate techs that make measurements incompatible = use a
       * subclass instead of a related trait).
       *
       * Predicates are unique in being able to resolve a more specific predicate.
       */
      return -50;
    }

    // Compare the stripped heads here. Independently constructed modified expressions are
    // asserted siblings even when their fillers specialize one another; the remaining semantic
    // distance checks compare those modifiers separately.
    return assertedDistance(core2, core1);
  }

  private record TraitOptions(int distance, boolean mediated, List<Concept> candidates) {}
  private record TraitMatches(int distance, Set<Concept> acceptedCandidates) {}

  /** Retain every equally ranked alternative instead of letting set iteration select one.
   * Exact canonical identity takes precedence over distinct provider-equivalent identities;
   * otherwise keep compatible mediation before hierarchy fallback, then its lowest distance. */
  private TraitOptions traitOptions(Concept target, List<Concept> candidates) {
    var exact = candidates.stream().filter(candidate -> target.getUrn().equals(candidate.getUrn())).toList();
    if (!exact.isEmpty()) return new TraitOptions(0, true, exact);
    var best = new ArrayList<Concept>();
    int distance = Integer.MAX_VALUE;
    boolean mediated = false;
    for (Concept candidate : candidates) {
      var result = operations.authorityDistance(target, candidate);
      switch (result.status()) {
        case COMPATIBLE -> {
          if (!mediated || result.distance() < distance) {
            best.clear(); distance = result.distance(); mediated = true;
          }
          if (result.distance() == distance) best.add(candidate);
        }
        case UNSUPPORTED -> {
          if (!mediated && operations.is(candidate, target)) {
            distance = 0; best.add(candidate);
          }
        }
        case UNKNOWN, INCOMPATIBLE -> { }
      }
    }
    return best.isEmpty() ? null : new TraitOptions(distance, mediated, List.copyOf(best));
  }

  /** Maximize coverage of otherwise-extra traits among the equally best alternatives.
   * Each required trait can mediate at most one candidate. Augmenting paths reconsider earlier
   * choices, so a lexical or iteration-order winner cannot hide a valid complete assignment.
   * Uncovered extras retain the caller's existing rejection or contextual penalty. */
  private TraitMatches matchTraits(Collection<Concept> required, Collection<Concept> candidates,
      java.util.function.Predicate<Concept> alreadyAccepted) {
    var orderedCandidates = candidates.stream().distinct().sorted(Comparator.comparing(Concept::getUrn)).toList();
    var options = new ArrayList<TraitOptions>();
    int distance = 0;
    for (Concept target : required.stream().distinct().sorted(Comparator.comparing(Concept::getUrn)).toList()) {
      var row = traitOptions(target, orderedCandidates);
      if (row == null) return null;
      options.add(row); distance += row.distance();
    }
    Map<Integer, Concept> claimed = new HashMap<>();
    for (Concept candidate : orderedCandidates) {
      if (!alreadyAccepted.test(candidate)) claimTrait(candidate, options, claimed, new HashSet<>());
    }
    return new TraitMatches(distance, new HashSet<>(claimed.values()));
  }

  private int attributionRefinement(
      Concept candidate, Collection<Concept> required, Collection<Concept> candidates,
      Semantics bearer) {
    if (!operations.hasAttributionRules()) return -1;
    boolean extraSource = false;
    // A qualifying asserted seed may provide several jointly entailed findings. A
    // raw alternative projected by legacy traits() is never evidence for this step.
    for (var seed : candidates) {
      if (!operations.assertedAttribution(seed, bearer)) continue;
      if (required.stream().noneMatch(target -> seed.equals(target)
          || operations.entailsAttributedPredicate(seed, target, bearer))) continue;
      if (operations.entailsAttributedPredicate(seed, candidate, bearer)) return 0;
      if (candidate.equals(seed)) extraSource = true;
    }
    return extraSource ? 1 : -1;
  }

  boolean sameAttributionHead(Concept required, Concept candidate, Scope scope) {
    if (!operations.hasAttributionRules()) return false;
    var demanded = operations.traits(required);
    var supplied = operations.traits(candidate);
    if (supplied.stream().filter(seed -> operations.assertedAttribution(seed, candidate))
        .noneMatch(seed -> demanded.stream().anyMatch(target ->
            operations.entailsAttributedPredicate(seed, target, candidate)))) return false;
    var requiredHead = operations.withoutAttributionTraits(required, scope);
    var candidateHead = operations.withoutAttributionTraits(candidate, scope);
    return requiredHead != null && !requiredHead.is(SemanticType.NOTHING)
        && requiredHead.equals(candidateHead);
  }

  private boolean claimTrait(Concept candidate, List<TraitOptions> options,
      Map<Integer, Concept> claimed, Set<Integer> visited) {
    for (int row = 0; row < options.size(); row++) {
      var choices = options.get(row);
      if (!choices.mediated() || !choices.candidates().contains(candidate) || !visited.add(row)) continue;
      var previous = claimed.get(row);
      if (previous == null || claimTrait(previous, options, claimed, visited)) {
        claimed.put(row, candidate);
        return true;
      }
    }
    return false;
  }

  /** Same specialization/trait contract as other semantic clauses; observer classes are constraints. */
  int observerClauseDistance(Concept candidate,Concept requested) {
    return distance(candidate,requested,false);
  }

  private int distance(Concept from, Concept to, boolean acceptAbsent) {

    int ret = 0;
    if (from != null && to != null
        && !org.integratedmodelling.klab.services.reasoner.owl.QuantitativeContainmentSupport.sameOperands(from, to)) return -50;
    if (from == null && to != null) {
      ret = acceptAbsent ? 50 : -50;
    } else if (from != null && to == null) {
      ret = -50;
    } else if (from != null) {
      ret = assertedDistance(to, from);
      if (ret < 0 && sameAttributionHead(from, to, operations.serviceScope())) ret = 0;
      if (ret >= 0) {
        var requested = operations.traits(from);
        var candidates = operations.traits(to);
        var matches = matchTraits(requested, candidates,
            candidate -> operations.hasTrait(from, candidate));
        if (matches == null) return -50;
        ret += matches.distance();
        for (Concept t : candidates) {
          if (!matches.acceptedCandidates().contains(t) && !operations.hasTrait(from, t)) {
            int attribution = attributionRefinement(t, requested, candidates, to);
            ret += attribution < 0 ? 10 : attribution;
          }
        }
      }
    }

    return Math.min(ret, 100);
  }

  public int assertedDistance(Semantics from, Semantics to) {
    Objects.requireNonNull(from, "from");
    Objects.requireNonNull(to, "to");
    if (from.asConcept().isCollective() != to.asConcept().isCollective()) return -1;
    if (from.asConcept().getUrn().equals(to.asConcept().getUrn())) return 0;
    var delegated = operations.authorityDistance(to.asConcept(), from.asConcept());
    if (delegated.status() != org.integratedmodelling.klab.api.services.Authority.DistanceStatus.UNSUPPORTED)
      return delegated.status() == org.integratedmodelling.klab.api.services.Authority.DistanceStatus.COMPATIBLE
          ? delegated.distance() : -1;
    var key = new HierarchyKey(operations.knowledgeRevision(), from, to);
    return assertedDistanceCache.get(
        key, ignored -> shortestAssertedDistance(from, to, operations::parents));
  }

  static int shortestAssertedDistance(
      Semantics from, Semantics to, Function<Semantics, Collection<Concept>> parentProvider) {
    boolean collective = from.asConcept().isCollective();
    if (collective != to.asConcept().isCollective()) return -1;
    if (from.equals(to)) {
      return 0;
    }
    Set<Concept> visited = new HashSet<>();
    ArrayDeque<Pair<Concept, Integer>> queue = new ArrayDeque<>();
    visited.add(from.asConcept());
    queue.add(Pair.of(from.asConcept(), 0));
    while (!queue.isEmpty()) {
      Pair<Concept, Integer> current = queue.removeFirst();
      for (Concept canonicalParent : parentProvider.apply(current.getFirst())) {
        // OWL parents are canonical singular classes. Preserve the query's mode
        // through the hierarchy without admitting collective/singular substitution.
        Concept parent = collective ? canonicalParent.collective() : canonicalParent.singular();
        if (parent.equals(to.asConcept())) {
          return current.getSecond() + 1;
        }
        if (visited.add(parent)) {
          queue.addLast(Pair.of(parent, current.getSecond() + 1));
        }
      }
    }
    return -1;
  }

  public void resetCaches() {
    distanceCache.invalidateAll();
    assertedDistanceCache.invalidateAll();
  }
}
