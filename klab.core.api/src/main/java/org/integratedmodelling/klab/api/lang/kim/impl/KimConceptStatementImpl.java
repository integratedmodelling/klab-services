package org.integratedmodelling.klab.api.lang.kim.impl;

import java.io.Serial;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.integratedmodelling.klab.api.collections.impl.PairImpl;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.kim.KimConcept;
import org.integratedmodelling.klab.api.lang.kim.KimConceptStatement;

public class KimConceptStatementImpl extends KimStatementImpl implements KimConceptStatement {
  private org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Nature
      declaredRelationshipNature =
          org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Nature.UNSPECIFIED;
  private org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Orientation
      declaredRelationshipOrientation =
          org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Orientation.UNSPECIFIED;

  @Override
  public org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Nature
      getDeclaredRelationshipNature() {
    return declaredRelationshipNature;
  }

  public void setDeclaredRelationshipNature(
      org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Nature value) {
    declaredRelationshipNature = java.util.Objects.requireNonNull(value);
  }

  @Override
  public org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Orientation
      getDeclaredRelationshipOrientation() {
    return declaredRelationshipOrientation;
  }

  public void setDeclaredRelationshipOrientation(
      org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Orientation value) {
    declaredRelationshipOrientation = java.util.Objects.requireNonNull(value);
  }

  private boolean genericQuality;
  private String deniedAlias;

  @Override
  public String getDeniedAlias() {
    return deniedAlias;
  }

  public void setDeniedAlias(String deniedAlias) {
    this.deniedAlias = deniedAlias;
  }

  @Override
  public boolean isGenericQuality() {
    return genericQuality;
  }

  public void setGenericQuality(boolean genericQuality) {
    this.genericQuality = genericQuality;
  }

  private List<DeclarationClause> declarationClauses = new ArrayList<>();
  private List<org.integratedmodelling.klab.api.lang.kim.KimConsequenceRule> consequenceRules =
      new ArrayList<>();

  @Override
  public List<org.integratedmodelling.klab.api.lang.kim.KimConsequenceRule> getConsequenceRules() {
    return consequenceRules;
  }

  public void setConsequenceRules(
      List<org.integratedmodelling.klab.api.lang.kim.KimConsequenceRule> rules) {
    consequenceRules = rules;
  }

  private List<KimConcept> declaredReferences = new ArrayList<>();

  @Override
  public List<DeclarationClause> getDeclarationClauses() {
    return declarationClauses;
  }

  public void setDeclarationClauses(List<DeclarationClause> clauses) {
    this.declarationClauses = clauses;
  }

  @Override
  public List<KimConcept> getDeclaredReferences() {
    return declaredReferences;
  }

  public void setDeclaredReferences(List<KimConcept> references) {
    this.declaredReferences = references;
  }

  @Serial private static final long serialVersionUID = 2640057106561346868L;

  private Set<SemanticType> type = EnumSet.noneOf(SemanticType.class);
  private String authorityRequired;
  private boolean childrenDisjoint;
  private String descriptionValue;
  private List<KimConcept> impliedObservables = new ArrayList<>();
  private java.util.Map<String, Object> authorityParameters = new java.util.LinkedHashMap<>();

  @Override
  public boolean isChildrenDisjoint() {
    return childrenDisjoint;
  }

  public void setChildrenDisjoint(boolean value) {
    childrenDisjoint = value;
  }

  @Override
  public String getDescriptionValue() {
    return descriptionValue;
  }

  public void setDescriptionValue(String value) {
    descriptionValue = value;
  }

  @Override
  public List<KimConcept> getImpliedObservables() {
    return impliedObservables;
  }

  public void setImpliedObservables(List<KimConcept> value) {
    impliedObservables = value;
  }

  @Override
  public java.util.Map<String, Object> getAuthorityParameters() {
    return authorityParameters;
  }

  public void setAuthorityParameters(java.util.Map<String, Object> value) {
    authorityParameters = value;
  }

  private List<KimConcept> qualitiesAffected = new ArrayList<>();
  private List<KimConcept> observablesCreated = new ArrayList<>();
  private List<KimConcept> affectedBy = new ArrayList<>();
  private List<KimConcept> createdBy = new ArrayList<>();
  private List<ObservationalContainment> observationalContainments = new ArrayList<>();

  @Override
  public List<ObservationalContainment> getObservationalContainments() {
    return observationalContainments;
  }

  public void setObservationalContainments(List<ObservationalContainment> declarations) {
    this.observationalContainments = declarations;
  }

  private List<KimConcept> traitsConferred = new ArrayList<>();
  private List<KimConcept> traitsInherited = new ArrayList<>();
  private List<KimConcept> attributionInheritedPredicates = new ArrayList<>();
  private List<KimConcept> requiredRealms = new ArrayList<>();
  private List<KimConcept> requiredIdentities = new ArrayList<>();
  private List<KimConcept> emergenceTriggers = new ArrayList<>();
  //    private List<KimRestriction> restrictions = new ArrayList<>();
  private KimConcept declaredParent;
  private List<KimConceptStatement> children = new ArrayList<>();
  private KimConcept declaredInherent;
  private boolean alias;
  private boolean isAbstract;
  private boolean subjective;
  private boolean sealed;
  private String urn;
  //    private boolean macro;
  private List<PairImpl<KimConcept, DescriptionType>> observablesDescribed = new ArrayList<>();
  private List<KimConcept> interpretedPhysicalDomains = new ArrayList<>();

  @Override
  public List<KimConcept> getInterpretedPhysicalDomains() {
    return interpretedPhysicalDomains;
  }

  public void setInterpretedPhysicalDomains(List<KimConcept> domains) {
    interpretedPhysicalDomains = domains == null ? new ArrayList<>() : new ArrayList<>(domains);
  }

  private List<ApplicableConcept> subjectsLinked = new ArrayList<>();
  private List<ApplicableConcept> appliesTo = new ArrayList<>();
  private String docstring;
  private String upperConceptDefined;
  private String authorityDefined;

  //    private List<ParentConcept> parents = new ArrayList<>();

  @Override
  public Set<SemanticType> getType() {
    return this.type;
  }

  @Override
  public String getAuthorityRequired() {
    return this.authorityRequired;
  }

  @Override
  public List<KimConcept> getQualitiesAffected() {
    return this.qualitiesAffected;
  }

  @Override
  public List<KimConcept> getObservablesCreated() {
    return this.observablesCreated;
  }

  @Override
  public List<KimConcept> getAffectedBy() {
    return this.affectedBy;
  }

  @Override
  public List<KimConcept> getCreatedBy() {
    return this.createdBy;
  }

  @Override
  public List<KimConcept> getTraitsConferred() {
    return this.traitsConferred;
  }

  @Override
  public List<KimConcept> getTraitsInherited() {
    return this.traitsInherited;
  }

  @Override
  public List<KimConcept> getRequiredRealms() {
    return this.requiredRealms;
  }

  @Override
  public List<KimConcept> getRequiredIdentities() {
    return this.requiredIdentities;
  }

  @Override
  public List<KimConcept> getEmergenceTriggers() {
    return this.emergenceTriggers;
  }

  //    @Override
  //    public List<KimRestriction> getRestrictions() {
  //        return this.restrictions;
  //    }

  @Override
  public boolean isAlias() {
    return this.alias;
  }

  @Override
  public boolean isAbstract() {
    return this.isAbstract;
  }

  @Override
  public String getUrn() {
    return this.urn;
  }

  //    @Override
  //    public boolean isMacro() {
  //        return this.macro;
  //    }

  @Override
  public List<PairImpl<KimConcept, DescriptionType>> getObservablesDescribed() {
    return this.observablesDescribed;
  }

  @Override
  public List<ApplicableConcept> getSubjectsLinked() {
    return this.subjectsLinked;
  }

  @Override
  public List<ApplicableConcept> getAppliesTo() {
    return this.appliesTo;
  }

  @Override
  public String getDocstring() {
    return this.docstring;
  }

  public void setType(Set<SemanticType> type) {
    this.type = type;
  }

  public void setAuthorityRequired(String authorityRequired) {
    this.authorityRequired = authorityRequired;
  }

  public void setQualitiesAffected(List<KimConcept> qualitiesAffected) {
    this.qualitiesAffected = qualitiesAffected;
  }

  public void setObservablesCreated(List<KimConcept> observablesCreated) {
    this.observablesCreated = observablesCreated;
  }

  public void setAffectedBy(List<KimConcept> affectedBy) {
    this.affectedBy = affectedBy;
  }

  public void setCreatedBy(List<KimConcept> createdBy) {
    this.createdBy = createdBy;
  }

  public void setTraitsConferred(List<KimConcept> traitsConferred) {
    this.traitsConferred = traitsConferred;
  }

  @Override
  public List<KimConcept> getAttributionInheritedPredicates() {
    return attributionInheritedPredicates;
  }

  public void setAttributionInheritedPredicates(List<KimConcept> predicates) {
    attributionInheritedPredicates = predicates == null ? new ArrayList<>() : new ArrayList<>(predicates);
  }

  public void setTraitsInherited(List<KimConcept> traitsInherited) {
    this.traitsInherited = traitsInherited;
  }

  public void setRequiredRealms(List<KimConcept> requiredRealms) {
    this.requiredRealms = requiredRealms;
  }

  public void setRequiredIdentities(List<KimConcept> requiredIdentities) {
    this.requiredIdentities = requiredIdentities;
  }

  public void setEmergenceTriggers(List<KimConcept> emergenceTriggers) {
    this.emergenceTriggers = emergenceTriggers;
  }

  //    public void setRestrictions(List<KimRestriction> restrictions) {
  //        this.restrictions = restrictions;
  //    }

  public void setAlias(boolean alias) {
    this.alias = alias;
  }

  public void setAbstract(boolean isAbstract) {
    this.isAbstract = isAbstract;
  }

  public void setUrn(String urn) {
    this.urn = urn;
  }

  //    public void setMacro(boolean macro) {
  //        this.macro = macro;
  //    }

  public void setObservablesDescribed(
      List<PairImpl<KimConcept, DescriptionType>> observablesDescribed) {
    this.observablesDescribed = observablesDescribed;
  }

  public void setSubjectsLinked(List<ApplicableConcept> subjectsLinked) {
    this.subjectsLinked = subjectsLinked;
  }

  public void setAppliesTo(List<ApplicableConcept> appliesTo) {
    this.appliesTo = appliesTo;
  }

  public void setDocstring(String docstring) {
    this.docstring = docstring;
  }

  @Override
  public String getUpperConceptDefined() {
    return this.upperConceptDefined;
  }

  @Override
  public String getAuthorityDefined() {
    return this.authorityDefined;
  }

  public void setUpperConceptDefined(String upperConceptDefined) {
    this.upperConceptDefined = upperConceptDefined;
  }

  public void setAuthorityDefined(String authorityDefined) {
    this.authorityDefined = authorityDefined;
  }

  //    @Override
  //    public List<ParentConcept> getParents() {
  //        return parents;
  //    }
  //
  //    public void setParents(List<ParentConcept> parents) {
  //        this.parents = parents;
  //    }

  @Override
  public boolean isSubjective() {
    return subjective;
  }

  public void setSubjective(boolean subjective) {
    this.subjective = subjective;
  }

  @Override
  public boolean isSealed() {
    return sealed;
  }

  public void setSealed(boolean sealed) {
    this.sealed = sealed;
  }

  @Override
  public KimConcept getDeclaredParent() {
    return declaredParent;
  }

  public void setDeclaredParent(KimConcept declaredParent) {
    this.declaredParent = declaredParent;
  }

  @Override
  public KimConcept getDeclaredInherent() {
    return declaredInherent;
  }

  public void setDeclaredInherent(KimConcept declaredInherent) {
    this.declaredInherent = declaredInherent;
  }

  @Override
  public List<KimConceptStatement> getChildren() {
    return children;
  }

  public void setChildren(List<KimConceptStatement> children) {
    this.children = children;
  }

  @Override
  public <T> T format(CodeAppender<T> appender) {
    return null;
  }
}
