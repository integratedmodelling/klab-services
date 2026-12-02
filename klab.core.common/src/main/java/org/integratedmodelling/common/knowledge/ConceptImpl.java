package org.integratedmodelling.common.knowledge;

import java.io.Serial;
import java.util.*;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Contextualization;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.lang.LogicalConnector;
import org.integratedmodelling.klab.api.services.runtime.Notification;

public class ConceptImpl implements Concept {

  /**
   * Numeric IDs for concepts that are not in ontologies (including owl:Nothing in its non-semantic
   * version). These are fixed across reasoners. Positive concept IDs may be attributed on a
   * reasoner-specific basis.
   */
  public static final int NOTHING_ID = -1;

  public static final int NONSEMANTIC_SUBJECT_ID = -2;
  public static final int NONSEMANTIC_EVENT_ID = -3;
  public static final int NONSEMANTIC_RELATIONSHIP_ID = -4;
  public static final int NONSEMANTIC_NUMBER_ID = -5;
  public static final int NONSEMANTIC_CATEGORY_ID = -6;
  public static final int NONSEMANTIC_BOOLEAN_ID = -7;
  public static final int NONSEMANTIC_TABLE_ID = -8;

  @Serial private static final long serialVersionUID = -6871573029225503370L;

  //  private long id;
  private String urn;
  private Metadata metadata = Metadata.create();
  private Set<SemanticType> type = EnumSet.noneOf(SemanticType.class);
  private String namespace;
  private String name;
  private String referenceName;
  private boolean isAbstract;
  private boolean collective;
  private List<Annotation> annotations = new ArrayList<>();
  private LogicalConnector qualifier;
  private List<Notification> notifications = new ArrayList<>();
  private Contextualization contextualization;
  private int nonSemanticId;
  private String serviceId;

  public ConceptImpl() {}

  public ConceptImpl(ConceptImpl other) {
    //    this.id = other.id;
    this.urn = other.urn;
    this.metadata.putAll(other.metadata);
    this.type.addAll(other.type);
    this.namespace = other.namespace;
    this.name = other.name;
    this.referenceName = other.referenceName;
    this.isAbstract = other.isAbstract;
    this.collective = other.collective;
    this.annotations.addAll(other.annotations);
    this.notifications.addAll(other.notifications);
    this.qualifier = other.qualifier;
    this.contextualization = other.contextualization;
    this.nonSemanticId = other.nonSemanticId;
    this.serviceId = other.serviceId;
  }

  public Contextualization getContextualization() {
    return contextualization;
  }

  public void setContextualization(Contextualization contextualization) {
    this.contextualization = contextualization;
  }

  public int getNonSemanticId() {
    return nonSemanticId;
  }

  public void setNonSemanticId(int nonSemanticId) {
    this.nonSemanticId = nonSemanticId;
  }

  public void setQualifier(LogicalConnector qualifier) {
    this.qualifier = qualifier;
  }

  @Override
  public String getServiceId() {
    return serviceId;
  }

  public void setServiceId(String serviceId) {
    this.serviceId = serviceId;
  }

  @Override
  public String getUrn() {
    return urn;
  }

  @Override
  public Set<SemanticType> getType() {
    return type;
  }

  @Override
  public boolean is(SemanticType type) {
    return this.type.contains(type);
  }

  @Override
  public Metadata getMetadata() {
    return metadata;
  }

  @Override
  public LogicalConnector getQualifier() {
    return this.qualifier;
  }

  //  public long getId() {
  //    return id;
  //  }
  //
  //  public void setId(long id) {
  //    this.id = id;
  //  }

  public void setUrn(String urn) {
    this.urn = urn;
  }

  public void setMetadata(Metadata metadata) {
    this.metadata = metadata;
  }

  public void setType(Set<SemanticType> type) {
    this.type = EnumSet.noneOf(SemanticType.class);
    this.type.addAll(type);
  }

  public void setAbstract(boolean isAbstract) {
    this.isAbstract = isAbstract;
    if (isAbstract) {
      this.type.add(SemanticType.ABSTRACT);
    } else {
      this.type.remove(SemanticType.ABSTRACT);
    }
  }

  /** Preserve query selectors on a detached result without relabeling a canonical concept. */
  public ConceptImpl withSelectors(Set<SemanticType> syntaxTypes) {
    var result = new ConceptImpl(this);
    for (var flag : EnumSet.of(SemanticType.ANY, SemanticType.ALL, SemanticType.NONE)) {
      if (syntaxTypes.contains(flag)) result.getType().add(flag);
    }
    return result;
  }

  /** Project expression status onto a detached concept, preserving canonical declarations. */
  public ConceptImpl withExpressionStatus(
      org.integratedmodelling.klab.api.lang.kim.KimConcept syntax,
      java.util.function.Function<String, Concept> lookup) {
    return withExpressionStatus(syntax, lookup, null);
  }

  /** Backend head evaluation may add dischargeable requirements without changing declarations. */
  public ConceptImpl withExpressionStatus(
      org.integratedmodelling.klab.api.lang.kim.KimConcept syntax,
      java.util.function.Function<String, Concept> lookup,
      java.util.function.Predicate<org.integratedmodelling.klab.api.lang.kim.KimConcept> abstractHead) {
    var status = org.integratedmodelling.klab.api.lang.kim.ExpressionStatus.evaluate(syntax, leaf -> {
      var resolved = leaf.getName() == null ? null : lookup.apply(leaf.getName());
      if (resolved == null) return org.integratedmodelling.klab.api.lang.kim.ExpressionStatus.declarationTypes(leaf);
      var flags = EnumSet.noneOf(SemanticType.class);
      if (resolved.isAbstract()) flags.add(SemanticType.ABSTRACT);
      if (resolved.is(SemanticType.SUBJECTIVE)) flags.add(SemanticType.SUBJECTIVE);
      return flags;
    }, abstractHead);
    var result = withSelectors(syntax.getType());
    result.setAbstract(status.contains(SemanticType.ABSTRACT));
    result.getType().remove(SemanticType.SUBJECTIVE);
    if (status.contains(SemanticType.SUBJECTIVE)) result.getType().add(SemanticType.SUBJECTIVE);
    return result;
  }

  /** Project description-value subjectivity onto a copy, preserving canonical semantics. */
  public ConceptImpl withObservableStatus(
      org.integratedmodelling.klab.api.lang.kim.KimObservable syntax,
      java.util.function.Function<String, Concept> lookup) {
    var result = new ConceptImpl(this);
    if (org.integratedmodelling.klab.api.lang.kim.ExpressionStatus.isSubjective(syntax, leaf -> {
      var resolved = leaf.getName() == null ? null : lookup.apply(leaf.getName());
      return resolved == null ? org.integratedmodelling.klab.api.lang.kim.ExpressionStatus.declarationTypes(leaf) : resolved.getType();
    })) result.getType().add(SemanticType.SUBJECTIVE);
    return result;
  }

  @Override
  public boolean isAbstract() {
    return isAbstract;
  }

  public void setName(String name) {
    this.name = name;
  }

  public void setReferenceName(String referenceName) {
    this.referenceName = referenceName;
  }

  @Override
  public String getNamespace() {
    return namespace;
  }

  public void setNamespace(String namespace) {
    this.namespace = namespace;
  }

  @Override
  public String getName() {
    return name;
  }

  @Override
  public String getReferenceName() {
    return referenceName;
  }

  @Override
  public String codeName() {
    return Utils.CamelCase.toLowerCase(identifierLabel(), '_');
  }

  @Override
  public String displayName() {
    return displayLabel();
  }

  // Preserve historical code identifiers independently of human-readable naming.
  private String identifierLabel() {

    String ret = getMetadata().get(Metadata.DC_LABEL, String.class);
    if (ret == null) {
      ret = getName();
    }
    if (ret == null) ret = SemanticLabels.expression(urn);
    if (ret.startsWith("i")) {
      ret = ret.substring(1);
    }

    return ret;
  }

  @Override
  public String displayLabel() {
    return SemanticLabels.label(this);
  }

  @Override
  public Concept asConcept() {
    return this;
  }

  @Override
  public boolean isGeneric() {
    return false;
  }

  @Override
  public String toString() {
    return this.urn;
  }

  @Override
  public int hashCode() {
    return Objects.hash(urn);
  }

  @Override
  public boolean equals(Object obj) {
    if (this == obj) return true;
    if (obj == null) return false;
    if (getClass() != obj.getClass()) return false;
    ConceptImpl other = (ConceptImpl) obj;
    return Objects.equals(urn, other.urn);
  }

  @Override
  public List<Annotation> getAnnotations() {
    return this.annotations;
  }

  public void setAnnotations(List<Annotation> annotations) {
    this.annotations = annotations;
  }

  @Override
  public boolean isCollective() {
    return collective;
  }

  public void setCollective(boolean collective) {
    this.collective = collective;
  }

  @Override
  public List<Notification> getNotifications() {
    return notifications;
  }

  public void setNotifications(List<Notification> notifications) {
    this.notifications = notifications;
  }

  @Override
  public ConceptImpl collective() {

    if (this.isCollective()) {
      return this;
    }

    var ret = new ConceptImpl(this);
    ret.setCollective(true);
    if (ret.contextualization == Contextualization.ACKNOWLEDGEMENT) {
      ret.contextualization = ret.is(SemanticType.RELATIONSHIP)
          ? Contextualization.CONNECTION : Contextualization.INSTANTIATION;
    }
    ret.setReferenceName("each_" + this.getReferenceName());
    ret.setUrn("each " + this.getUrn());
    return ret;
  }

  @Override
  public Contextualization getDescriptionType() {
    return contextualization;
  }

  public void setDescriptionType(Contextualization contextualization) {
    this.contextualization = contextualization;
  }

  public ConceptImpl singular() {

    if (!this.isCollective()) {
      return this;
    }

    var ret = new ConceptImpl(this);
    ret.setCollective(false);
    if (ret.contextualization == Contextualization.INSTANTIATION
        || ret.contextualization == Contextualization.CONNECTION) {
      ret.contextualization = Contextualization.ACKNOWLEDGEMENT;
    }
    ret.setReferenceName(this.getReferenceName().replaceFirst("each_", ""));
    ret.setUrn(this.getUrn().replaceFirst("each ", ""));
    return ret;
  }

  public void error(String s) {
    if (notifications.stream().noneMatch(n ->
        n.getLevel() == Notification.Level.Error && Objects.equals(s, n.getMessage())))
      notifications.add(Notification.error(s));
    this.type = EnumSet.of(SemanticType.NOTHING);
  }

  public void info(String s) {
    notifications.add(Notification.error(s));
  }

  public void warn(String s) {
    notifications.add(Notification.error(s));
  }
}
