package org.integratedmodelling.klab.api.services;

import java.io.File;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.LogicalConnector;
import org.integratedmodelling.klab.api.lang.kim.KimConceptStatement;
import org.integratedmodelling.klab.api.lang.kim.KimObservable;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityMatchRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticSearchRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticSearchResponse;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;

/** The reasoner service collects all functionalities that use semantics in k.LAB. */
public interface Reasoner extends KlabService {
  /** Advisory scheduling signal only; never a semantic admission decision. */
  String ACTIVE_SEMANTIC_CYCLES_METADATA = "semantic.activeCycles";

  /** Status metadata advertised by Reasoners that accept batched candidate filtering. */
  String CANDIDATE_FILTERING_BATCH_METADATA = "semantic.candidateFilteringBatch";

  /** Status signal for reading the refinement counter of the actor retained by a cycle. */
  String RETAINED_REFINEMENT_METADATA = "semantic.retainedRefinement";

  /** Status signal for resolving a source model's ordered ports in the retained actor. */
  String MODEL_PORT_BATCH_METADATA = "semantic.modelPortBatch";

  /** Status signal for restoring ordered observable definitions in the retained actor. */
  String OBSERVABLE_BATCH_METADATA = "semantic.observableBatch";

  /** Bound the number of declarations evaluated while holding the actor monitor. */
  int MAX_OBSERVABLE_BATCH_SIZE = 64;

  /** Status signal for ordered classification attribution in a retained semantic cycle. */
  String ATTRIBUTION_BATCH_METADATA = "semantic.attributionBatch";

  /** The retained actor can inspect one member's classification in one request. */
  String MEMBER_CLASSIFICATION_METADATA = "semantic.memberClassification";

  /** The retained actor can answer a live generation check without its full capability catalog. */
  String SEMANTIC_GENERATION_METADATA = "semantic.generationProjection";

  /** In-process refinements within one accepted publication, or -1 when unavailable. */
  default long semanticRefinementGeneration() {
    return -1;
  }

  default org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBeginResult
      beginSemanticCycleResult(
          String runtimeServiceId, String contextId, String cycleId, Scope scope) {
    return new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBeginResult(
        org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBeginResult.Status
            .BOUND,
        beginSemanticCycle(runtimeServiceId, contextId, cycleId, scope),
        null);
  }

  default org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding
      beginSemanticCycle(String runtimeServiceId, String contextId, String cycleId, Scope scope) {
    throw new UnsupportedOperationException("Retained semantic cycles are unavailable");
  }

  default void releaseSemanticCycle(
      org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding binding,
      String runtimeServiceId,
      String contextId,
      String cycleId,
      Scope scope) {
    throw new UnsupportedOperationException("Retained semantic cycles are unavailable");
  }

  default Reasoner bindSemanticCycle(
      org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding binding,
      String runtimeServiceId,
      String contextId,
      String cycleId,
      Scope scope) {
    throw new UnsupportedOperationException("Retained semantic cycles are unavailable");
  }

  /** Explicitly expand deferred external ancestry in place. This may perform network I/O. */
  default Concept resolveAuthorityHierarchy(String authority, String identity, Scope scope) {
    throw new UnsupportedOperationException("Authority hierarchy expansion is unavailable");
  }

  /**
   * Authenticated provider search; failures are explicit statuses, never empty successful results.
   */
  default org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistResponse
      authorityCodelists(
          org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistRequest
              request,
          Scope scope) {
    throw new UnsupportedOperationException("Authority codelists are unavailable");
  }

  default org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse
      searchAuthority(
          org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchRequest request,
          Scope scope) {
    throw new UnsupportedOperationException("Authority search is not supported");
  }

  /** Read canonical identities through a configured provider, using the caller's authority rights. */
  default AuthorityMatchRequest.Result matchAuthorityIdentities(AuthorityMatchRequest request, Scope scope) {
    throw new UnsupportedOperationException("Authority matching is unavailable");
  }

  /** Scoped semantic sessions. HTTP callers must retain the same authenticated user. */
  default SemanticSearchResponse semanticSearch(SemanticSearchRequest request, Scope scope) {
    return semanticSearch(request);
  }

  /**
   * Configure a bridge to an existing identity in the loaded worldview; returns the provider ID.
   */
  default String configureAuthority(Authority.ConfigurationRequest request, Scope scope) {
    throw new UnsupportedOperationException("Authority configuration is not supported");
  }

  /**
   * Documentation for an identity in a configured worldview-local authority (or its advertised
   * search rank alias). Does not materialize an OWL concept. Embedded services return provider
   * URLs; the HTTP metadata endpoint publishes local files through authenticated content URLs.
   */
  default Map<String, java.net.URL> getAuthorityDocumentation(
      String authority, String identity, Scope scope) {
    throw new UnsupportedOperationException("Authority documentation is not supported");
  }

  /**
   * All services publish capabilities and have a call to get them. Capabilities may depend on
   * authentication but the endpoint should be publicly available as well.
   */
  interface Capabilities extends ServiceCapabilities {

    default boolean isMatchingResolutionHeadsSupported() {
      return false;
    }

    /**
     * If this returns true, the reasoner has loaded inconsistent axioms and should not be used.
     *
     * @return
     */
    boolean isConsistent();

    /** Only successfully configured bindings, with public host URLs and no configuration IDs. */
    default java.util.List<org.integratedmodelling.klab.api.knowledge.Worldview.AuthorityBinding>
        getAuthorityBindings() {
      return java.util.List.of();
    }

    /** Stable worldview name for matching authority configurations across Reasoners. */
    default String getWorldviewUrn() {
      return null;
    }

    /**
     * Get the unique ID of the worldview loaded in this service. If this is null, the service knows
     * nothing and is unusable for reasoning.
     *
     * @return
     */
    String getWorldviewId();

    default org.integratedmodelling.klab.api.knowledge.WorldviewCommitment
        getWorldviewCommitment() {
      return null;
    }

    /**
     * Versioned accepted static recipe, independent of process-local generation. A v2 recipe must
     * be composed with an exact scoped semantic-dependency witness; it cannot certify unseen
     * mutable authority answers or replace access, source and freshness checks. Null means no
     * accepted recipe is available. Legacy v1 is not a scoped certificate.
     */
    default String getSemanticContentFingerprint() {
      return null;
    }

    /**
     * Ephemeral owner incarnation for caches/active plans only; never durable semantic evidence.
     */
    default String getSemanticSessionId() {
      return null;
    }

    /** Monotonically increasing revision of the loaded semantic knowledge. */
    default long getKnowledgeRevision() {
      return 0L;
    }
  }

  /**
   * @return
   */
  @Override
  Capabilities capabilities(Scope scope);

  /**
   * Generation fields used for admission and execution checks. The matching-heads flag is a
   * Resolver feature, separate from the four fields that identify the semantic owner.
   * A null fingerprint has the same meaning as in {@link Capabilities}.
   */
  record SemanticGeneration(
      String serviceId, long knowledgeRevision, String semanticContentFingerprint,
      String semanticSessionId, boolean matchingResolutionHeadsSupported) {

    public static SemanticGeneration from(Capabilities capabilities) {
      return capabilities == null ? null : new SemanticGeneration(
          capabilities.getServiceId(), capabilities.getKnowledgeRevision(),
          capabilities.getSemanticContentFingerprint(), capabilities.getSemanticSessionId(),
          capabilities.isMatchingResolutionHeadsSupported());
    }

    /**
     * Read once at each checkpoint. The local monitor only negotiates wire support. Unbound
     * clients still refresh their revision-dependent caches through the capabilities call.
     */
    public static SemanticGeneration read(Reasoner reasoner, Scope scope) {
      if (reasoner == null) return null;
      if (scope instanceof ContextScope context) {
        var binding = context.getResolutionCycleBinding();
        if (binding != null && binding.semanticBinding() != null) {
          var status = reasoner.status();
          if (status != null && status.getMetadata() != null
              && Boolean.TRUE.equals(status.getMetadata().get(SEMANTIC_GENERATION_METADATA))) {
            return reasoner.semanticGeneration(scope);
          }
        }
      }
      return from(reasoner.capabilities(scope));
    }
  }

  /** Live projection within the caller's retained semantic cycle. Never infer it from the pin. */
  default SemanticGeneration semanticGeneration(Scope scope) {
    return SemanticGeneration.from(capabilities(scope));
  }

  /**
   * @param definition
   * @return
   */
  Concept resolveConcept(String definition);

  /**
   * @param definition
   * @return
   */
  Observable resolveObservable(String definition);

  /**
   * Resolve a bounded sequence of graph definitions in row order. Every occurrence goes
   * through the actor's scalar resolver. A declaration can refine the active semantics, and
   * a repeated definition must retry an earlier null or NOTHING result. The cycle transport
   * decodes each position independently even when the actor returns a cached observable.
   */
  default List<Observable> resolveObservables(List<String> definitions) {
    if (definitions == null || definitions.size() > MAX_OBSERVABLE_BATCH_SIZE)
      throw new IllegalArgumentException("Expected at most " + MAX_OBSERVABLE_BATCH_SIZE
          + " observable definitions");
    var results = new java.util.ArrayList<Observable>(definitions.size());
    for (var definition : definitions) results.add(resolveObservable(definition));
    return results;
  }

  /** Qualified member meaning and the concrete predicates newly supplied by its source. */
  record QualifiedObject(Observable observable, List<Concept> added) {}

  /** Check family completeness and the final predicate conjunction on this exact member. */
  default MemberClassification classificationMatch(
      Observable member, List<Concept> families, List<Concept> requested) {
    return MemberClassification.evaluate(this, member, families, requested);
  }

  /** Inspect existing direct traits and roles before invoking a member classifier. */
  default List<Concept> classifiedPredicates(Observable member, Concept family) {
    return MemberClassification.existing(this, member, family);
  }

  /** Check the classifier's concrete result against the retained actor after invocation. */
  default boolean satisfiableSpecialization(Concept value, Concept boundary) {
    // The actor rebinds the supplied URN. Its current flags may differ from the caller's copy.
    return MemberClassification.concretePredicate(value) && satisfiable(value)
        && (java.util.Objects.equals(value.getUrn(), boundary.getUrn()) || is(value, boundary));
  }

  /** Resolve and check one object's source declarations together in its semantic cycle. */
  default QualifiedObject qualifyObject(Observable base, List<String> declarations, ContextScope scope) {
    if (base == null || base.getSemantics() == null || base.getSemantics().isCollective()
        || !SemanticType.isEnumerableSubstantial(base.getSemantics().getType()))
      throw new IllegalArgumentException("Source predicates require a singular substantial");
    var additions = new java.util.TreeMap<String, Concept>();
    for (var declaration : declarations) {
      var predicate = resolveConcept(declaration);
      if (predicate == null || predicate.isCollective() || predicate.isAbstract()
          || predicate.is(SemanticType.ABSTRACT) || predicate.isGeneric()
          || predicate.is(SemanticType.NOTHING)
          || predicate.getType().stream().noneMatch(SemanticType::isPredicate)
          || !satisfiable(predicate))
        throw new IllegalArgumentException("Invalid concrete object predicate: " + declaration);
      if (!carriesObjectPredicate(base, predicate)) additions.put(predicate.getUrn(), predicate);
    }
    if (additions.isEmpty()) return new QualifiedObject(base, List.of());
    var added = List.copyOf(additions.values());
    var builder = new ObservableBuildStrategy(base, scope);
    for (var predicate : added) {
      if (predicate.is(SemanticType.ROLE)) builder.withRole(predicate);
      else builder.withTrait(predicate);
    }
    var qualified = buildObservable(builder, scope);
    // A semantic builder can replace another trait in the same lexical family.
    if (qualified == null || qualified.is(SemanticType.NOTHING) || qualified.isAbstract()
        || !satisfiable(qualified.getSemantics()) || !is(qualified, base)
        || added.stream().anyMatch(predicate -> !carriesObjectPredicate(qualified, predicate)))
      throw new IllegalArgumentException("Incompatible object predicates for " + base.getUrn()
          + ": " + additions.keySet());
    return new QualifiedObject(qualified, added);
  }

  private boolean carriesObjectPredicate(Observable meaning, Concept predicate) {
    return predicate.is(SemanticType.ROLE) ? hasRole(meaning, predicate) : hasTrait(meaning, predicate);
  }

  /** Semantic inputs only. Member identity, support and transaction guards stay in Runtime. */
  record AttributionInput(
      Observable before, List<Concept> families, Concept family, Concept predicate) {
    public AttributionInput {
      families = List.copyOf(families);
    }

    /** Same checks for scalar clients and ordered batches on the retained actor. */
    public Observable prepare(Reasoner reasoner, ContextScope scope) {
      for (var previous : families)
        if (java.util.Objects.equals(previous.getUrn(), family.getUrn())
            || reasoner.is(previous, family)
            || reasoner.is(family, previous)
            || reasoner.is(predicate, previous))
          throw new IllegalStateException("Repeated classification in the same predicate family");
      var existing = new java.util.ArrayList<>(reasoner.directTraits(before));
      existing.addAll(reasoner.directRoles(before));
      for (var direct : existing)
        if (java.util.Objects.equals(direct.getUrn(), family.getUrn()) || reasoner.is(direct, family))
          throw new IllegalStateException("Member is already classified in this predicate family");
      var builder = before.builder(scope);
      if (predicate.is(SemanticType.ROLE)) builder.withRole(predicate);
      else if (predicate.is(SemanticType.PREDICATE)) builder.withTrait(predicate);
      else throw new IllegalArgumentException("Classification result is neither trait nor role");
      var after = builder.buildObservable();
      if (after == null || !reasoner.satisfiable(after.getSemantics()))
        throw new IllegalArgumentException("Inconsistent attributed observable");
      return after;
    }
  }

  /**
   * Prepare independent members in request order under the same retained actor and perspective.
   * An earlier build may refine the actor. Run all checks for every member, including duplicates.
   */
  default List<Observable> prepareAttributions(List<AttributionInput> requests, ContextScope scope) {
    var results = new java.util.ArrayList<Observable>(requests.size());
    for (var request : requests) results.add(request.prepare(this, scope));
    return results;
  }

  /** Port values in declaration order and, when requested, the semantic reads they made. */
  record ModelPorts(List<Observable> ports, Set<String> semanticReads) {}

  default ModelPorts resolveModelPorts(List<KimObservable> ports, boolean trackReads) {
    throw new UnsupportedOperationException("Batch model port resolution is not supported");
  }

  /** Redeclare a complete generated syntax tree, preserving units, provenance and optionality. */
  default Observable declareObservable(
      org.integratedmodelling.klab.api.lang.kim.KimObservable syntax) {
    throw new UnsupportedOperationException("Typed observable declaration is unavailable");
  }

  /**
   * True if the candidate resolves the first observable, i.e. a candidate's description (model) can
   * make an observation of it.
   *
   * @param toResolve
   * @param candidate
   * @param context can be null, defaulting to the natural context of the observables
   * @return
   */
  boolean resolves(Semantics toResolve, Semantics candidate, Semantics context);

  /**
   * Return all the known concepts that can resolve the passed observable.
   *
   * @param semantics
   * @return
   */
  Collection<Concept> resolving(Semantics semantics);

  /** Returns the authored URNs that intersect the semantic resolution heads. */
  default Set<String> matchingResolutionHeads(Semantics semantics, Set<String> candidateUrns) {
    var matches = new java.util.HashSet<String>();
    for (var head : resolving(semantics))
      if (candidateUrns.contains(head.getUrn())) matches.add(head.getUrn());
    return matches;
  }

  /** Match canonical occupied observable URNs against one event or peer concept in this worldview. */
  default Set<String> matchingObservationSubtypes(String expected, Set<String> candidates) {
    var parent = resolveConcept(expected);
    if (parent == null) throw new IllegalArgumentException("Unresolved concept " + expected);
    var matches = new java.util.HashSet<String>();
    for (String urn : candidates) {
      if (expected.equals(urn)) { matches.add(urn); continue; }
      var observable = resolveObservable(urn);
      if (observable != null && is(observable.getSemantics(), parent)) matches.add(urn);
    }
    return matches;
  }

  /** Returns the indexes of candidate groups with a matching output core. */
  default Set<Integer> matchingCandidateOutputs(Concept requested, List<List<Concept>> candidates) {
    throw new UnsupportedOperationException("Batch candidate filtering is not supported");
  }

  /**
   * Basic reasoning operation for subsumption between concepts.
   *
   * @param conceptImpl the concept being checked for subsumption by <code>other</code>
   * @param other the concept we are checking as a possible subsumer of <code>conceptImpl</code>
   * @return
   */
  boolean is(Semantics conceptImpl, Semantics other);

  /**
   * If the target is a union or intersection, return the operands. Otherwise return a singleton
   * with the target itself in it.
   *
   * @param target
   * @return
   */
  Collection<Concept> operands(Semantics target);

  /**
   * The direct asserted children of the target.
   *
   * @param target
   * @return
   */
  Collection<Concept> children(Semantics target);

  /**
   * The direct asserted parents of the target.
   *
   * @param target
   * @return
   */
  Collection<Concept> parents(Semantics target);

  /**
   * For fluency. Returns a single parent for a concept known to be part of a straight hierarchy. If
   * the concept has multiple parents, an exception is thrown.
   *
   * @param c
   * @return
   */
  Concept parent(Semantics c);

  /**
   * Produce the logical OR or AND of the passed concepts. k.LAB does not support exclusion so
   * passing {@link LogicalConnector#EXCLUSION} should throw an exception.
   *
   * @param concepts
   * @param connector
   * @return
   */
  Concept compose(Collection<Concept> concepts, LogicalConnector connector);

  /**
   * Return the set of all children of the target, direct or indirect, using only the asserted
   * hierarchy. For the inferred version use {@link #closure(Semantics)}.
   *
   * @param target
   * @return
   */
  Collection<Concept> allChildren(Semantics target);

  /**
   * Return all the asserted parents of the target, direct or indirect.
   *
   * @param target
   * @return
   */
  Collection<Concept> allParents(Semantics target);

  /**
   * The closure includes the target itself and all inferred specializations. Unlike closure, {@link
   * #allChildren(Semantics)} is a strict traversal of the asserted hierarchy. Inferred results
   * exclude the entire OWL bottom equivalence node: unsatisfiable named classes are not usable
   * specializations, even though OWL places them below every class.
   *
   * @param target
   * @return
   */
  Collection<Concept> closure(Semantics target);

  /**
   * Inferred closure restricted to the accepted source vocabulary: named ontology declarations,
   * their explicit aliases and deniable names. Alias targets retain their complete meaning,
   * including scopes. Runtime-created expressions are excluded unless an authored name denotes that
   * same meaning. Membership and inference are evaluated in one accepted generation.
   * Implementations without source provenance must fail, rather than widen to ordinary closure.
   */
  default Collection<Concept> authoredClosure(Semantics target) {
    throw new UnsupportedOperationException("Authored vocabulary closure is not supported");
  }

  /**
   * Compute a semantic distance score between two concepts. Evaluates the distance between the
   * different dimensions, including inherency and all clauses.
   *
   * <p>Directional: the first argument is the candidate model semantics, the second the request.
   *
   * @param target candidate model semantics (may be broader than the request)
   * @param other requested semantics
   * @return zero if the concepts are equivalent; a positive integer if the concepts are
   *     semantically distant but admitted; a negative integer if matching is not admitted,
   *     including unresolved compatibility or request eligibility. A negative score alone does not
   *     prove semantic disjointness.
   */
  int semanticDistance(Semantics target, Semantics other);

  /**
   * Contextual version of {@link #semanticDistance(Semantics, Semantics)}; argument order is
   * directional.
   *
   * @param target candidate model semantics (may be broader than the request)
   * @param other requested semantics
   * @param context an optional context to contextualize the comparison
   * @return
   */
  int semanticDistance(Semantics target, Semantics other, Semantics context);

  /**
   * Rank against the exact semantic generation that admitted the model and request. A negative
   * result also covers stale or unavailable admission evidence. Implementations without
   * revision-aware matching fail closed instead of invoking the unversioned metric.
   */
  default int semanticDistance(
      Semantics target, Semantics requested, Semantics context, long expectedKnowledgeRevision) {
    return -50;
  }

  /**
   * The core observable represented by the target, from the root namespace of the worldview.
   *
   * @param first
   * @return
   */
  Concept coreObservable(Semantics first);

  /**
   * The base substantial type is the core concrete observable type for an enumerable substantial
   * (subject, event, agent, or relationship) that identifies its cohort category. Normally this is
   * simply the observable (e.g. a Terrestrial Region becomes a Region). All predicates, including
   * identities, roles and their lexical roots, are removed, together with semantic modifiers.
   * Ontology authors can define a substantial subclass when a different cohort category is needed.
   * This category alone does not establish discovery completion or observation compatibility:
   * requests retain their native clauses, scope, geometry, observer and generation guards.
   *
   * @param concept
   * @return
   */
  Concept baseSubstantialType(Semantics concept, Scope scope);

  /**
   * @param concept
   * @return
   */
  Pair<Concept, List<SemanticType>> splitOperators(Semantics concept);

  /**
   * The number of hops in the asserted hierarchy to reach the second concept starting at from. If
   * there is no path, return -1.
   *
   * @param from
   * @param to
   * @return
   */
  int assertedDistance(Semantics from, Semantics to);

  /**
   * All roles adopted by the target, directly or indirectly.
   *
   * @param concept
   * @return
   */
  Collection<Concept> roles(Semantics concept);

  /**
   * @param concept
   * @param role
   * @return
   */
  boolean hasRole(Semantics concept, Concept role);

  /**
   * @param concept
   * @param role
   * @return
   */
  boolean hasDirectRole(Semantics concept, Concept role);

  /**
   * @param concept
   * @return
   */
  Concept directInherent(Semantics concept);

  /**
   * @param concept
   * @return
   */
  Concept inherent(Semantics concept);

  /**
   * @param concept
   * @return
   */
  Concept directGoal(Semantics concept);

  /**
   * @param concept
   * @return
   */
  Concept goal(Semantics concept);

  /**
   * @param concept
   * @return
   */
  Concept directCooccurrent(Semantics concept);

  /**
   * @param concept
   * @return
   */
  Concept directCausant(Semantics concept);

  /**
   * @param concept
   * @return
   */
  Concept directCaused(Semantics concept);

  /**
   * @param concept
   * @return
   */
  Concept directAdjacent(Semantics concept);

  /**
   * @param concept
   * @return
   */
  Concept directCompresent(Semantics concept);

  /**
   * @param concept
   * @return
   */
  Concept directRelativeTo(Semantics concept);

  /**
   * @param concept
   * @return
   */
  Concept cooccurrent(Semantics concept);

  /**
   * @param concept
   * @return
   */
  Concept causant(Semantics concept);

  /**
   * @param concept
   * @return
   */
  Concept caused(Semantics concept);

  /**
   * @param concept
   * @return
   */
  Concept adjacent(Semantics concept);

  /**
   * @param concept
   * @return
   */
  Concept compresent(Semantics concept);

  /**
   * The "comparison" concept when the passed semantics has been modified by a unary operator that
   * implies comparison, such as ratio, proportion or pairwise value.
   *
   * @param concept
   * @return
   */
  Concept relativeTo(Semantics concept);

  /**
   * Return all traits, i.e. identities, attributes and realms.
   *
   * @param concept
   * @return
   */
  Collection<Concept> traits(Semantics concept);

  /**
   * True only for a directionally implied positive predicate on the supplied bearer,
   * under this Reasoner's accepted worldview. Does not report named subsumption or equality.
   */
  default boolean entailsAttributedPredicate(
      Semantics asserted, Semantics required, Semantics bearer) {
    return false;
  }

  /**
   * Return all identities.
   *
   * @param concept
   * @return identities
   */
  Collection<Concept> identities(Semantics concept);

  /**
   * Return all identities.
   *
   * @param concept
   * @return identities
   */
  Collection<Concept> directIdentities(Semantics concept);

  /**
   * Return all identities.
   *
   * @param concept
   * @return identities
   */
  Collection<Concept> directAttributes(Semantics concept);

  /**
   * Return all attributes
   *
   * @param concept
   * @return attributes
   */
  Collection<Concept> attributes(Semantics concept);

  /**
   * Return all realms.
   *
   * @param concept
   * @return realms
   */
  Collection<Concept> realms(Semantics concept);

  /**
   * Return all identities.
   *
   * @param concept
   * @return identities
   */
  Collection<Concept> directRealms(Semantics concept);

  /**
   * getBaseParentTrait.
   *
   * @param trait
   * @return
   */
  Concept lexicalRoot(Semantics trait);

  /**
   * The base observable is the one that was specified in k.IM as the main concept for the
   * observable when specified, without any predicates or modifiers (but keeping any unary
   * operators). If a concept is passed, the base observable is the concept itself.
   *
   * @param observable
   * @return
   */
  Concept baseObservable(Semantics observable);

  /**
   * Remove any attribute or explicit restriction and return the raw observable, without digging
   * down to the core definition.
   *
   * @param observable
   * @return
   */
  Concept rawObservable(Semantics observable);

  /**
   * Check if concept k carries the passed trait. Uses is() on all explicitly expressed traits.
   *
   * @param type
   * @param trait
   * @return a boolean.
   */
  boolean hasTrait(Semantics type, Concept trait);

  /**
   * Check if concept k carries a trait T so that the passed trait is-a T.
   *
   * @return a boolean.
   */
  boolean hasDirectTrait(Semantics type, Concept trait);

  /**
   * Check if concept k carries a role T so that the passed role is-a T.
   *
   * @return a boolean.
   */
  boolean hasParentRole(Semantics o1, Concept t);

  /**
   * Like {@link #traits(Semantics)} but only returns the traits directly attributed to this
   * concept.
   *
   * @param concept
   * @return
   */
  Collection<Concept> directTraits(Semantics concept);

  /**
   * Like {@link #traits(Semantics)} but only returns the traits directly attributed to this
   * concept.
   *
   * @param concept
   * @return
   */
  Collection<Concept> directRoles(Semantics concept);

  /**
   * @deprecated
   * @param semantics
   * @return
   */
  String displayName(Semantics semantics);

  /**
   * @deprecated
   * @param concept
   * @return
   */
  String displayLabel(Semantics concept);

  /**
   * @deprecated
   * @param concept
   * @return
   */
  String style(Concept concept);

  /**
   * Return the base enum type (quality, subject....) for the passed observable.
   *
   * @deprecated
   * @param observable
   * @param acceptTraits if true, will return a trait type (which can be the observable of a class
   *     model although it's not an observable per se).
   * @return the enum type
   */
  SemanticType observableType(Semantics observable, boolean acceptTraits);

  /**
   * Return the asserted source of the relationship, assuming it is unique. If it is not unique, the
   * result is arbitrary among the possible sources.
   *
   * @deprecated
   * @param relationship a relationship concept
   * @return the source. May be null in abstract relationships.
   */
  Concept relationshipSource(Semantics relationship);

  /**
   * Return all the asserted sources of the relationship.
   *
   * @param relationship a relationship concept
   * @return the sources. May be empty in abstract relationships.
   */
  Collection<Concept> relationshipSources(Semantics relationship);

  /**
   * Return the asserted target of the relationship, assuming it is unique. If it is not unique, the
   * result is arbitrary among the possible targets.
   *
   * @deprecated
   * @param relationship a relationship concept
   * @return the target. May be null in abstract relationships.
   */
  Concept relationshipTarget(Semantics relationship);

  /**
   * Return all the asserted targets of the relationship. If the asserted target are the same
   * concept, return only one concept.
   *
   * @param relationship a relationship concept
   * @return the targets. May be empty in abstract relationships.
   */
  Collection<Concept> relationshipTargets(Semantics relationship);

  /**
   * If the passed concept is not negated, return its negation. Otherwise return the concept this
   * has been asserted to be the negation of. If the concept is not a deniable attribute, throw an
   * exception.
   *
   * @param concept
   * @return
   */
  Concept negated(Concept concept);

  /**
   * Use the DL reasoner to check if the passed concept is semantically consistent. As all concepts
   * are automatically checked at the time of definition, the fast way to check for consistency is
   * {@link Concept#is(SemanticType)} using the value NOTHING.
   *
   * @param ret
   * @return
   */
  boolean satisfiable(Semantics ret);

  /**
   * The knowledge domain this concept is part of, defined through the worldview. Should never be
   * null, although currently it may be.
   *
   * @param conceptImpl
   * @return
   */
  Semantics domain(Semantics conceptImpl);

  /**
   * Get all the restricted target of the "applies to" specification for this concept.
   *
   * @param main a concept.
   * @return all applicable concepts or an empty collection
   */
  Collection<Concept> applicableObservables(Concept main);

  /**
   * Evaluate the complete application-domain contract of a configuration. A null context is
   * admitted only when the configuration has no application-domain requirement. This semantic
   * decision is not native graph, support, source-rule or observation-creation authority.
   */
  default boolean consequenceApplicable(Concept configuration, Concept context) {
    throw new UnsupportedOperationException("Complete consequence applicability is unavailable");
  }

  /** Authored candidates in one accepted generation; an unavailable query is not an empty match. */
  default org.integratedmodelling.klab.api.services.reasoner.objects.ConsequenceRuleResponse
      consequenceRules(
          org.integratedmodelling.klab.api.services.reasoner.objects.ConsequenceRuleQuery query) {
    return new org.integratedmodelling.klab.api.services.reasoner.objects.ConsequenceRuleResponse(
        org.integratedmodelling.klab.api.services.reasoner.objects.ConsequenceRuleResponse.Status
            .UNAVAILABLE,
        null,
        java.util.List.of(),
        null,
        "Reasoner does not expose authored consequence rules");
  }

  /**
   * Return the type described by a quality that results from applying a unary operator to it. For
   * example <code>magnitude of earth:AtmosphericTemperature</code> describes
   * AtmosphericTemperature.
   *
   * @param concept
   * @return
   */
  Concept describedType(Semantics concept);

  /**
   * Observational compatibility, considering all elements of the expression.
   *
   * @param concept
   * @param other
   * @return
   */
  boolean compatible(Semantics concept, Semantics other);

  /**
   * Check for compatibility of context1 and context2 as the context for an observation of focus
   * (i.e., focus can be observed by an observation process that happens in context1). Works like
   * isCompatible, but if context1 is an occurrent, it will let through situations where it affects
   * focus in whatever context it is, or where the its own context is the same as context2, thereby
   * there is a common context to refer to.
   *
   * @param focus the focal observable whose context we are checking
   * @param context1 the specific context of the observation (model) that will observe focus
   * @param context2 the mandated context of focus
   * @return true if focus can be observed by an observation process that happens in context1.
   */
  boolean contextuallyCompatible(Semantics focus, Semantics context1, Semantics context2);

  /**
   * @param concept
   * @return
   */
  boolean occurrent(Semantics concept);

  /**
   * Return the most specific ancestor that the concepts in the passed collection have in common, or
   * null if none.
   *
   * @param cc
   * @return
   */
  Concept leastGeneralCommon(Collection<Concept> cc);

  /**
   * True if affecting affects affected. Uses inference when checking. Also true if the concept is a
   * quality describing anything that is affected.
   *
   * @param affected
   * @param affecting
   * @return
   */
  boolean affectedBy(Semantics affected, Semantics affecting);

  /**
   * True if affecting creates affected. Uses inference when checking. Also true if the concept is a
   * quality describing anything that is created or the affecting type itself (this last condition
   * only holds for created, as the affecting type, an occurrent, must occur for its derived quality
   * to exist).
   *
   * @param affected
   * @param affecting
   * @return true if created.
   */
  boolean createdBy(Semantics affected, Semantics affecting);

  /**
   * @param semantics
   * @return
   */
  Collection<Concept> affectedOrCreated(Semantics semantics);

  /**
   * Typed inherited restriction evidence: outgoing direct effects for occurrents; incident
   * descriptive links for qualities/predicates, preserving their declared source and target.
   * Descriptive reachability is not a computational prerequisite or a direct effect.
   */
  default Collection<org.integratedmodelling.klab.api.knowledge.SemanticInfluence> influences(
      Semantics semantics) {
    var result =
        new java.util.ArrayList<org.integratedmodelling.klab.api.knowledge.SemanticInfluence>();
    affected(semantics)
        .forEach(
            target ->
                result.add(
                    new org.integratedmodelling.klab.api.knowledge.SemanticInfluence(
                        target,
                        org.integratedmodelling.klab.api.knowledge.SemanticInfluence.Kind
                            .AFFECTS)));
    created(semantics)
        .forEach(
            target ->
                result.add(
                    new org.integratedmodelling.klab.api.knowledge.SemanticInfluence(
                        target,
                        org.integratedmodelling.klab.api.knowledge.SemanticInfluence.Kind
                            .CREATES)));
    return result;
  }

  /**
   * @param semantics
   * @return
   */
  Collection<Concept> affected(Semantics semantics);

  /**
   * @param semantics
   * @return
   */
  Collection<Concept> created(Semantics semantics);

  /**
   * Check for a match between a concept/observable and a pattern that may use generics. There is a
   * match if the pattern is generic and the passed candidate aligns, or if the concepts are
   * identical. Use the XXX version if you need to retrieve the actually matching generics.
   *
   * @param candidate
   * @param pattern
   * @return
   */
  boolean match(Semantics candidate, Semantics pattern);

  /**
   * Like {@link #match(Semantics, Semantics)}, if the return value is true the <code>matches</code>
   * map will be filled in with the generics that are incarnated in the candidate.
   *
   * @param candidate
   * @param pattern
   * @param matches
   * @return
   */
  boolean match(Semantics candidate, Semantics pattern, Map<Concept, Concept> matches);

  /**
   * Create the concrete version of the passed generic pattern using the passed concrete concepts to
   * substitute the corresponding generic components.
   *
   * @param pattern
   * @param concreteConcepts
   * @param <T>
   * @return
   */
  <T extends Semantics> T concretize(T pattern, Map<Concept, Concept> concreteConcepts);

  /**
   * Create the concrete version of the passed generic pattern using the passed concrete concepts to
   * substitute the corresponding generic components. Use inference to establish which generic
   * components must be substituted by the passed concepts, ignoring those that don't fit. If there
   * are ambiguities, an exception should be thrown as this method should be used only with patterns
   * that are specifically designed for it (e.g. in a generic concept definition with identity
   * redistribution).
   *
   * @param pattern
   * @param concreteConcepts
   * @param <T>
   * @return
   */
  <T extends Semantics> T concretize(T pattern, List<Concept> concreteConcepts);

  /**
   * Roles carried by the observable and roles inferred from semantic consequences in the supplied
   * context. A null context limits inference to the observable and its roles. The result describes
   * semantic applicability and carries no observation-level attribution.
   *
   * @param observable
   * @param context
   * @return
   */
  Collection<Concept> rolesFor(Concept observable, Concept context);

  /**
   * Return the specific role that is baseRole and is implied by the context observable, either
   * directly or through its implication closure. Returns null when no role fits and throws
   * {@link IllegalArgumentException} when several incomparable most-specific roles fit.
   *
   * @param baseRole
   * @param contextObservable
   * @return
   */
  Concept impliedRole(Concept baseRole, Concept contextObservable);

  /**
   * Get all other roles implied by this one. These must be concrete when the role is used in the
   * main observable for a model, which must produce or use them. Optionally include the source and
   * destination endpoints for all roles that apply to a relationship.
   *
   * @param role
   * @param includeRelationshipEndpoints if true, roles that apply to relationships will add the
   *     specialized source and destination types.
   * @return
   */
  Collection<Concept> impliedRoles(Concept role, boolean includeRelationshipEndpoints);

  /**
   * Interface to the observation reasoner, producing the known strategies to observe the passed
   * observation in scope, ordered by increasing cost and complexity.
   *
   * @param observation
   * @param scope
   * @return all the observation strategies for this observable in this context, best first.
   */
  List<ObservationStrategy> computeObservationStrategies(
      Observation observation, ContextScope scope);

  /**
   * Compute the most specific identification strategies to establish identity of individuals of the
   * passed substantial observable in the scope, ordered by increasing cost and complexity.
   *
   * @param observable
   * @param scope
   * @return
   */
  IdentificationStrategy computeIdentificationStrategies(Observable observable, ContextScope scope);

  /**
   * Entry point of the assisted semantic search behind interactive concept definition. If the
   * request has searchId=0, allocate a server-owned session. Reuse the returned ID until explicit
   * cancellation or timeout; unknown nonzero IDs fail without creating a replacement expression.
   *
   * @param request
   */
  SemanticSearchResponse semanticSearch(SemanticSearchRequest request);

  /**
   * Validate a parsed document snapshot without publishing declarations. Diagnostics belong to
   * source occurrences, never cached concepts. Ontologies must match authoritative saved sources;
   * the reasoner may synchronize them and their imports from Resources before validation. The
   * response reports the resulting knowledge revision. Unsaved or unavailable sources return
   * UNAVAILABLE; an obsolete expected revision returns STALE_KNOWLEDGE. Call asynchronously after
   * parsing succeeds and discard responses superseded by an editor or knowledge revision.
   */
  default SemanticValidationResponse validateDocument(
      SemanticValidationRequest request, Scope scope) {
    var ret = SemanticValidationResponse.forRequest(request);
    ret.setReason("This reasoner does not support document semantic validation");
    return ret;
  }

  /**
   * Certify only the exact semantic obligation closure, never the completeness of a caller plan.
   */
  default org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness
      semanticDependencies(
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyRequest
              request,
          Scope scope) {
    return org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness
        .unknown(request, "This reasoner cannot certify semantic dependency closures");
  }

  /**
   * Send a build strategy constructed through a builder and return the result as a concept.
   *
   * <p>TODO this must return a response with inspectable fields to fulfill all the Builder
   * contract.
   *
   * @param builder
   * @return
   */
  Concept buildConcept(ObservableBuildStrategy builder, Scope scope);

  /**
   * Send a build strategy constructed through a builder and return the result as an observable.
   *
   * <p>TODO this must return a response with inspectable fields to fulfill all the Builder
   * contract.
   *
   * @param builder
   * @return
   */
  Observable buildObservable(ObservableBuildStrategy builder, Scope scope);

  /**
   * Administration of a semantic server includes loading specific knowledge and defining the
   * configuration.
   *
   * @author Ferd
   */
  interface Admin {

    /**
     * Load all usable knowledge from the ontologies returned by a resources server. The ontologies
     * are assumed in correct load order, consistent and complete. This must be reentrant, enabling
     * the bulk substitution of the entire knowledge base in one shot.
     *
     * @param worldview
     * @param scope admin user scope to report and validate
     * @return a {@link ResourceSet} including the ontologies, observation strategies, each with any
     *     notifications created during the load process, with the lexical context set as needed
     */
    ResourceSet loadKnowledge(Worldview worldview, Scope scope);

    /**
     * When a reasoner is registered with a resources service by an external orchestrator, changes
     * in the worldview are communicated through this endpoint. This call should only be made after
     * ensuring that the ID of the loaded worldview (reported by {@link
     * org.integratedmodelling.klab.api.services.Reasoner.Capabilities#getWorldviewId()} is the same
     * as the one where the changes have been made. The resources to load must be available through
     * the URL of the reasoner service, which must be in the request, and be open for access by the
     * reasoner through its {@link
     * org.integratedmodelling.klab.api.ServicesAPI.RESOURCES#RETRIEVE_ONTOLOGY} and {@link
     * org.integratedmodelling.klab.api.ServicesAPI.RESOURCES#RETRIEVE_OBSERVATION_STRATEGY_DOCUMENT}.
     *
     * <p>As always with a resource set, the order of loading in the input is assumed to be the
     * correct one, courtesy of the resources service that has produced the input {@link
     * ResourceSet}. The final output of this method should have the same structure of the input
     * ResourceSet, with the addition of any notifications and metadata that parsing into knowledge
     * has produced.
     *
     * @param changes the set of changed ontology and strategy resources with their URLs
     * @param scope admin user scope to report and validate
     * @return a {@link ResourceSet} including the passed ontologies, observation strategies, each
     *     with any notifications created during the load process, with the lexical context set as
     *     needed
     */
    ResourceSet updateKnowledge(ResourceSet changes, UserScope scope);

    /**
     * The "port" to ingest an individual concept definition, called by {@link
     * #loadKnowledge(Worldview, Scope)} (Worldview)}. Provided separately to make it possible for a
     * resolver service to declare individual local concepts, as long as it owns the semantic
     * service. Definition must be made only in terms of known concepts (no forward declaration is
     * allowed), so order of ingestion is critical.
     *
     * @param statement
     * @param scope admin user scope to report and validate
     * @return
     */
    Concept defineConcept(KimConceptStatement statement, Scope scope);

    /**
     * Export a namespace as an OWL ontology with all dependencies.
     *
     * @param namespace
     * @return
     */
    boolean exportNamespace(String namespace, File directory);
  }
}
