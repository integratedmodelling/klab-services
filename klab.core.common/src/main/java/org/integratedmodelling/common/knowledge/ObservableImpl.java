package org.integratedmodelling.common.knowledge;

import java.util.*;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.data.mediation.Currency;
import org.integratedmodelling.klab.api.data.mediation.NumericRange;
import org.integratedmodelling.klab.api.data.mediation.Unit;
import org.integratedmodelling.klab.api.data.mediation.ValueMediator;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.Artifact.Type;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.scope.Scope;

public class ObservableImpl implements Observable {

  private static final long serialVersionUID = 6188649888474774359L;

  private Concept semantics;
  private org.integratedmodelling.klab.api.knowledge.ValueExpression valueExpression;

  @Override
  @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
  public org.integratedmodelling.klab.api.knowledge.ValueExpression getValueExpression() {
    return valueExpression;
  }

  public void setValueExpression(org.integratedmodelling.klab.api.knowledge.ValueExpression expression) {
    this.valueExpression = expression;
  }

  /** Apply once, after declaration has built the base and its mediation suffix. */
  public void applyValueExpression(org.integratedmodelling.klab.api.knowledge.ValueExpression expression) {
    if (expression == null) return;
    String base = semantics.getUrn();
    if (valueExpression != null || !urn.startsWith(base))
      throw new IllegalStateException("Cannot decorate an inconsistent observable");
    valueExpression = expression;
    urn = expression.declaration() + urn.substring(base.length());
    referenceName += "_v_" + java.util.HexFormat.of().formatHex(
        expression.declaration().getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }
  private Concept observerSemantics;
  private Contextualization contextualization;
  private Artifact.Type artifactType;
  private boolean isAbstract;
  private String urn;
  private Unit unit;
  private Currency currency;
  private NumericRange range;
  private boolean optional;
  private boolean generic;
  private Collection<ResolutionDirective> resolutionDirectives =
      EnumSet.noneOf(ResolutionDirective.class);
  private Object defaultValue;
  private Object value;

  @Override public Object getValue() { return value; }
  public void setValue(Object value) { this.value = value; }
  private String statedName;
  private List<Annotation> annotations = new ArrayList<>();
  private String referenceName;
  private String name;
  private String namespace;
  private Metadata metadata = Metadata.create();
  private String serviceId;

  transient Knowledge resolving;
  private Set<Concept> genericComponents = new HashSet<>();
  private List<Pair<Concept, Concept>> specializedComponents = new ArrayList<>();

  public Knowledge getResolving() {
    return resolving;
  }

  public void setResolving(Knowledge resolving) {
    this.resolving = resolving;
  }

  /** Detached observer-only result refinement. The absolute representation tail remains intact. */
  /** Inverse of applyValueExpression. Keep the requested mediators and observer on the input. */
  public static ObservableImpl valueInput(Observable result) {
    if (!(result instanceof ObservableImpl source) || source.valueExpression == null
        || !source.urn.startsWith(source.valueExpression.declaration()))
      throw new IllegalArgumentException("Expected a canonical derived observable");
    var input = new ObservableImpl(source);
    String declaration = source.valueExpression.declaration();
    input.valueExpression = null;
    input.urn = source.semantics.getUrn() + source.urn.substring(declaration.length());
    if (input.referenceName != null)
      input.referenceName = input.referenceName.replace("_v_" + java.util.HexFormat.of().formatHex(
          declaration.getBytes(java.nio.charset.StandardCharsets.UTF_8)), "");
    input.statedName = null;
    input.optional = false;
    return input;
  }

  public static ObservableImpl withObserverSemantics(Observable absolute, Concept observer) {
    if (!(absolute instanceof ObservableImpl implementation) || absolute.getObserverSemantics()!=null
        || observer==null || !observer.is(SemanticType.AGENT) || observer.is(SemanticType.NOTHING))
      throw new IllegalArgumentException("Observer refinement requires an absolute observable and Agent class");
    String base=absolute.getValueExpression() == null ? absolute.asConcept().getUrn()
        : absolute.getValueExpression().declaration(), full=absolute.getUrn();
    if(base==null || full==null || !full.startsWith(base)
        || full.length()>base.length() && full.charAt(base.length())!=' '
        || full.contains(" observed as "))
      throw new IllegalArgumentException("Noncanonical absolute observable identity");
    var result=new ObservableImpl(implementation);
    result.setObserverSemantics(observer);
    result.setUrn(base+" observed as "+observer.getUrn()+full.substring(base.length()));
    if(absolute.getReferenceName()!=null && observer.getReferenceName()!=null)
      result.setReferenceName(absolute.getReferenceName()+"_observed_as_"+observer.getReferenceName());
    return result;
  }

  public void setGenericComponents(Set<Concept> genericComponents) {
    this.genericComponents = genericComponents;
  }

  public void setSpecializedComponents(List<Pair<Concept, Concept>> specializedComponents) {
    this.specializedComponents = specializedComponents;
  }

  @Override
  public String getServiceId() {
    return serviceId;
  }

  public void setServiceId(String serviceId) {
    this.serviceId = serviceId;
  }

  public ObservableImpl() {}

  public ObservableImpl(ObservableImpl other) {
    this.serviceId = other.serviceId;
    this.specializedComponents.addAll(other.specializedComponents);
    this.semantics = other.semantics;
    this.valueExpression = other.valueExpression;
    this.observerSemantics = other.observerSemantics;
    this.contextualization = other.contextualization;
    this.artifactType = other.artifactType;
    this.isAbstract = other.isAbstract;
    this.urn = other.urn;
    this.unit = other.unit;
    this.currency = other.currency;
    this.range = other.range;
    this.genericComponents.addAll(other.genericComponents);
    this.optional = other.optional;
    this.generic = other.generic;
    this.resolutionDirectives.addAll(other.resolutionDirectives);
    this.defaultValue = other.defaultValue;
    this.value = other.value;
    this.statedName = other.statedName;
    this.annotations.addAll(other.annotations);
    this.referenceName = other.referenceName;
    this.name = other.name;
    this.namespace = other.namespace;
    this.metadata.putAll(other.metadata);
  }

  @Override
  public String getUrn() {
    return urn;
  }

  // @Override
  // public Semantics domain() {
  // return semantics == null ? null : semantics.domain();
  // }

  // @Override
  // public boolean is(Semantics other) {
  // // TODO Auto-generated method stub
  // return false;
  // }

  @Override
  public boolean is(SemanticType type) {
    return semantics.is(type);
  }

  @Override
  public boolean isAbstract() {
    return isAbstract;
  }

  @Override
  public Collection<Concept> getGenericComponents() {
    return this.genericComponents;
  }

  @Override
  public Collection<Pair<Concept, Concept>> getSpecializedComponents() {
    return this.specializedComponents;
  }

  @Override
  public String getNamespace() {
    return namespace;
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
  public Concept getSemantics() {
    return this.semantics;
  }

  @Override
  public Concept getObserverSemantics() {
    return this.observerSemantics;
  }

  @Override
  public Unit getUnit() {
    return unit;
  }

  @Override
  public Currency getCurrency() {
    return currency;
  }

  @Override
  public List<Annotation> getAnnotations() {
    return annotations;
  }

  @Override
  public Contextualization getContextualization() {
    return this.contextualization;
  }

  //    @Override
  public Observable as(Contextualization contextualization) {
    var ret = new ObservableImpl(this);
    // TODO check for compatibility!
    ret.setDescriptionType(contextualization);
    return ret;
  }

  @Override
  public boolean is(Contextualization contextualization) {
    // TODO this can be smarter and check for instantiation or resolution in its different forms
    return this.contextualization == contextualization;
  }

  @Override
  public Type getArtifactType() {
    return this.artifactType;
  }

  @Override
  public String getStatedName() {
    return statedName;
  }

  @Override
  public ValueMediator mediator() {
    return this.unit == null ? (this.range == null ? this.currency : this.range) : this.unit;
  }

  @Override
  public Object getDefaultValue() {
    return defaultValue;
  }

  @Override
  public Collection<ResolutionDirective> getResolutionDirectives() {
    return resolutionDirectives;
  }

  @Override
  public boolean isGeneric() {
    return generic;
  }

  @Override
  public boolean isOptional() {
    return optional;
  }

  public NumericRange getRange() {
    return range;
  }

  public void setRange(NumericRange range) {
    this.range = range;
  }

  public void setSemantics(ConceptImpl semantics) {
    setSemantics((Concept) semantics);
  }

  public void setObserverSemantics(Concept observer) {
    this.observerSemantics = observer;
  }

  public void setDescriptionType(Contextualization contextualization) {
    this.contextualization = contextualization;
  }

  public void setArtifactType(Artifact.Type artifactType) {
    this.artifactType = artifactType;
  }

  public void setAbstract(boolean isAbstract) {
    this.isAbstract = isAbstract;
  }

  public void setUrn(String urn) {
    this.urn = urn;
  }

  public void setUnit(Unit unit) {
    this.unit = unit;
  }

  public void setCurrency(Currency currency) {
    this.currency = currency;
  }

  @Override
  public String displayName() {
    return displayLabel();
  }

  @Override
  public String displayLabel() {
    if (statedName != null && !statedName.isBlank()) return statedName;
    for (var key : List.of(Metadata.DISPLAY_LABEL, Metadata.DC_LABEL, Metadata.RDFS_LABEL)) {
      if (metadata.get(key) instanceof String label && !label.isBlank()) return label;
    }
    return semantics == null ? SemanticLabels.expression(urn) : semantics.displayLabel();
  }

  @Override
  public String codeName() {
    return valueExpression == null ? getSemantics().codeName() : referenceName;
  }

  @Override
  public Builder builder(Scope scope) {
    return new ObservableBuildStrategy(this, scope);
  }

  public void setOptional(boolean optional) {
    this.optional = optional;
  }

  public void setGeneric(boolean generic) {
    this.generic = generic;
  }

  public void setResolutionExceptions(Collection<ResolutionDirective> resolutionDirectives) {
    this.resolutionDirectives = resolutionDirectives;
  }

  public void setDefaultValue(Object defaultValue) {
    this.defaultValue = defaultValue;
  }

  public void setStatedName(String statedName) {
    this.statedName = statedName;
  }

  public void setAnnotations(List<Annotation> annotations) {
    this.annotations = annotations;
  }

  public void setReferenceName(String referenceName) {
    this.referenceName = referenceName;
  }

  public void setName(String name) {
    this.name = name;
  }

  public void setNamespace(String namespace) {
    this.namespace = namespace;
  }

  public void setSemantics(Concept semantics) {
    this.semantics = semantics;
    this.isAbstract = semantics != null && semantics.isAbstract();
  }

  public static ObservableImpl promote(Concept concept, Scope scope) {

    ObservableImpl ret = new ObservableImpl();

    ret.semantics = concept;
    ret.urn = concept.getUrn();
    ret.isAbstract = concept.isAbstract();
    ret.referenceName = concept.getReferenceName();
    ret.name = concept.codeName();
    if (ret.referenceName == null) {
      // only happens with non-standard observables from system ontologies
      ret.referenceName = concept.getNamespace() + "_" + concept.getName();
    }
    ret.artifactType = Artifact.Type.forSemantics(concept.getType());
    ret.contextualization = concept.getDescriptionType();
    return ret;
  }

  @Override
  public Concept asConcept() {
    return semantics;
  }

  @Override
  public Metadata getMetadata() {
    metadata.put(Metadata.SUGGESTED_NAME, displayLabel());
    return metadata;
  }

  public void setMetadata(Metadata metadata) {
    this.metadata = metadata;
  }

  @Override
  public int hashCode() {
    return Objects.hash(contextualization, observerSemantics, urn);
  }

  @Override
  public boolean equals(Object obj) {
    if (this == obj) return true;
    if (obj == null) return false;
    if (getClass() != obj.getClass()) return false;
    ObservableImpl other = (ObservableImpl) obj;
    return contextualization == other.contextualization
        && Objects.equals(observerSemantics, other.observerSemantics)
        && Objects.equals(urn, other.urn)
        && Objects.equals(valueExpression, other.valueExpression);
  }

  @Override
  public String toString() {
    return "(O) " + urn;
  }
}
