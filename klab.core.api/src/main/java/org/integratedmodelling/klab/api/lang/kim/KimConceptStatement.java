package org.integratedmodelling.klab.api.lang.kim;

import java.util.List;
import java.util.Set;
import org.integratedmodelling.klab.api.collections.impl.PairImpl;
import org.integratedmodelling.klab.api.knowledge.SemanticType;

public interface KimConceptStatement extends KlabStatement {
  default org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Nature
      getDeclaredRelationshipNature() {
    return org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Nature.UNSPECIFIED;
  }

  default org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Orientation
      getDeclaredRelationshipOrientation() {
    return org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Orientation.UNSPECIFIED;
  }

  /** Whether the declaration inherits its fundamental type from its is expression. */
  default boolean isGenericQuality() {
    return false;
  }

  record DeclarationClause(String kind, String source, int offset, int length) {}

  /** Authored actionable clauses, distinct from integrity requirements and execution evidence. */
  default List<KimConsequenceRule> getConsequenceRules() {
    return List.of();
  }

  /**
   * Canonical container-to-contained declaration, independent of authored clause direction. Does
   * not establish observed membership, inherency or an executable contextual route.
   */
  record ObservationalContainment(KimConcept container, KimConcept contained) {}

  default List<ObservationalContainment> getObservationalContainments() {
    return List.of();
  }

  default List<DeclarationClause> getDeclarationClauses() {
    return List.of();
  }

  /** Local name introduced by {@code deniable as}, retained across bean transport. */
  default String getDeniedAlias() {
    return null;
  }

  /** Also accepts source-only beans produced before the typed alias field was available. */
  default String deniedAlias() {
    if (getDeniedAlias() != null) {
      if (!getDeniedAlias().matches("[A-Z][a-zA-Z0-9_]*"))
        throw new IllegalArgumentException("Invalid denial alias: " + getDeniedAlias());
      return getDeniedAlias();
    }
    for (var clause : getDeclarationClauses()) {
      if ("deniabilityClause".equals(clause.kind())) {
        var matcher =
            java.util.regex.Pattern.compile(
                    "(?s)\\s*deniable(?:\\s+as\\s+([A-Z][a-zA-Z0-9_]*))?\\s*;?\\s*")
                .matcher(clause.source().replaceAll("(?s)/\\*.*?\\*/|//[^\\r\\n]*", " "));
        if (!matcher.matches())
          throw new IllegalArgumentException("Invalid deniable as clause: " + clause.source());
        return matcher.group(1);
      }
    }
    return null;
  }

  /** Deniability may be a declaration modifier or a clause with an optional alias. */
  default boolean deniable() {
    return getDeniedAlias() != null
        || getType().contains(SemanticType.DENIABLE)
        || getDeclarationClauses().stream().anyMatch(c -> "deniabilityClause".equals(c.kind()));
  }

  /** Source references, including references in clauses not yet compiled to OWL. */
  default List<KimConcept> getDeclaredReferences() {
    return List.of();
  }

  /**
   * Types of descriptional relationships to other concepts
   *
   * @author ferdinando.villa
   */
  enum DescriptionType {
    /** One-way necessary characterization; never reverse sufficiency or computation. */
    DESCRIBES,
    /** Nondecreasing within scope with other conditions fixed; plateaus allowed, no causality. */
    INCREASES_WITH,
    /** Nonincreasing within scope with other conditions fixed; plateaus allowed, no causality. */
    DECREASES_WITH,
    /** Imposes no value, truth or threshold; models assign values. */
    MARKS,
    /** Does not imply an exclusive or exhaustive partition. */
    CLASSIFIES,
    /**
     * Numeric nonoverlap, contiguity and complete declared-range coverage, with one endpoint owner.
     */
    DISCRETIZES
  }

  /**
   * Explicit PhysicalDomain targets interpreted by this KnowledgeDomain declaration. This is
   * authored linkage, not evidence inferred from an OWL existential. Language surface syntax must
   * populate this field once its spelling is settled.
   */
  default List<KimConcept> getInterpretedPhysicalDomains() {
    return List.of();
  }

  /**
   * Anything that "applies to" (including subject linked by relationships) gets this descriptor. If
   * the application is defined for a role, the original observable is also indicated.
   *
   * @author ferdinando.villa
   */
  interface ApplicableConcept {

    /**
     * If the application is through a role, the original observable that is expected to incarnate
     * it. Otherwise null.
     *
     * @return a concept declaration or null
     */
    KimConcept getOriginalObservable();

    /**
     * Only filled in when the target concept is a relationship.
     *
     * @return a concept declaration or null
     */
    KimConcept getSource();

    /**
     * The concept that constitutes the target of the application. In relationships, the target of
     * the relationship.
     *
     * @return a concept declaration or null
     */
    KimConcept getTarget();
  }

  default boolean isChildrenDisjoint() {
    return false;
  }

  default List<KimConcept> getImpliedObservables() {
    return List.of();
  }

  /** Value syntax retained until its semantic interpretation is defined. */
  default String getDescriptionValue() {
    return null;
  }

  default java.util.Map<String, Object> getAuthorityParameters() {
    return java.util.Map.of();
  }

  String REPOSITORY_CODELIST_NAMESPACES = "authority.repository.namespaces";

  /** Namespace projection in the accepted worldview, including repository-managed lists. */
  default Object authorityCodelistNamespaces() {
    return getMetadata() == null ? getAuthorityParameters().get("codelists")
        : getMetadata().getOrDefault(REPOSITORY_CODELIST_NAMESPACES, getAuthorityParameters().get("codelists"));
  }

  List<KimConceptStatement> getChildren();

  Set<SemanticType> getType();

  String getUpperConceptDefined();

  String getAuthorityDefined();

  String getAuthorityRequired();

  List<KimConcept> getQualitiesAffected();

  List<KimConcept> getObservablesCreated();

  /**
   * Sources named by an {@code affected by} clause on this declaration. The Reasoner translates
   * each entry exactly as if that source had declared {@code affects} this concept.
   */
  default List<KimConcept> getAffectedBy() {
    return List.of();
  }

  /**
   * Sources named by a {@code created by} clause on this declaration. The Reasoner translates each
   * entry exactly as if that source had declared {@code creates} this concept.
   */
  default List<KimConcept> getCreatedBy() {
    return List.of();
  }

  List<KimConcept> getTraitsConferred();

  List<KimConcept> getTraitsInherited();

  /** Predicates implied when this named predicate is positively attributed to a bearer. */
  default List<KimConcept> getAttributionInheritedPredicates() {
    return List.of();
  }

  List<KimConcept> getRequiredRealms();

  List<KimConcept> getRequiredIdentities();

  List<KimConcept> getEmergenceTriggers();

  KimConcept getDeclaredParent();

  /**
   * The semantics in the <code>within</code> clause.
   *
   * @return
   */
  KimConcept getDeclaredInherent();

  //    List<KimRestriction> getRestrictions();

  boolean isAlias();

  boolean isAbstract();

  String getNamespace();

  String getUrn();

  //    boolean isMacro();

  boolean isSubjective();

  boolean isSealed();

  List<PairImpl<KimConcept, DescriptionType>> getObservablesDescribed();

  List<ApplicableConcept> getSubjectsLinked();

  List<ApplicableConcept> getAppliesTo();

  /**
   * Concept documentation as Markdown source, or null when absent. Preserve the source in
   * transport and render it as Markdown in documentation views.
   */
  String getDocstring();
}
