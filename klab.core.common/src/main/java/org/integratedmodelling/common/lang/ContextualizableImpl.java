package org.integratedmodelling.common.lang;

import java.io.Serial;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.lang.kim.impl.KimStatementImpl;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.lang.ExpressionCode;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.lang.kim.KimClassification;
import org.integratedmodelling.klab.api.lang.kim.KimLookupTable;
import org.integratedmodelling.klab.api.lang.kim.KimObservable;
import org.integratedmodelling.klab.api.services.RuntimeService;

public class ContextualizableImpl extends KimStatementImpl implements Contextualizable {

  @Serial private static final long serialVersionUID = -1700963983184974464L;

  //  private Type type;
  private String targetId;
  private KimObservable target;
  //  private String mediationTargetId;
  private String language;
  private Object literal;
  private ServiceCall serviceCall;
  private ExpressionCode expression;
  private KimClassification classification;
  private KimLookupTable lookupTable;
  private String accordingTo;
  @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
  private org.integratedmodelling.klab.api.services.resources.MappingProjection.Reference mappingReference;
  private List<Urn> resourceUrns = new ArrayList<>();
  private Collection<Pair<String, Artifact.Type>> inputs;
  private Collection<String> interactiveParameters = new ArrayList<>();
  private Contextualizable condition;
  private boolean negated;
  private boolean mediation;
  private Geometry geometry;
  private boolean variable;
  private boolean empty;
  private String urn;
  private Trigger trigger;
  private Action action;
  private Observation.ContextualizationData contextualizationData;

  public ContextualizableImpl() {}

  public ContextualizableImpl(ServiceCall serviceCall) {
    this.serviceCall = serviceCall;
  }

  public ContextualizableImpl(Observation.ContextualizationData contextualizationData) {
    this.contextualizationData = contextualizationData;
  }

  public ContextualizableImpl(List<Urn> resourceUrns) {
    this.resourceUrns.addAll(resourceUrns);
  }

  /**
   * Put back the actuator service call into a contextualizable so that it can be passed to the
   * executor.
   *
   * @param call
   * @return
   */
  public static Contextualizable of(ServiceCall call) {
    // TODO
    var preset = RuntimeService.CoreFunctor.classify(call);
    if (preset != null) {
      return switch (preset) {
        case URN_RESOLVER -> null; // TODO
        case EXPRESSION_RESOLVER, PROCEDURE, RATE_INTEGRATOR -> {
          var result = new ContextualizableImpl();
          result.expression = call.getParameters().get("expression", ExpressionCode.class);
          result.action = preset == RuntimeService.CoreFunctor.PROCEDURE ? Action.DO
              : preset == RuntimeService.CoreFunctor.RATE_INTEGRATOR ? Action.INTEGRATE : Action.SET;
          result.targetId = call.getParameters().get("_targetId", String.class);
          result.target = call.getParameters().get("_target", KimObservable.class);
          yield result;
        }
        case LUT_RESOLVER -> null; // TODO
        case CONSTANT_RESOLVER -> null; // TODO
        case ADAPTER_RESOLVER -> null; // TODO
      };
    }
    return new ContextualizableImpl(call);
  }

  @Override
  public String getTargetId() {
    return this.targetId;
  }

  @Override
  public KimObservable getTarget() {
    return this.target;
  }

  public Observation.ContextualizationData getContextualizationData() {
    return contextualizationData;
  }

  public void setContextualizationData(Observation.ContextualizationData contextualizationData) {
    this.contextualizationData = contextualizationData;
  }

  @Override
  public String getLanguage() {
    return this.language;
  }

  @Override
  public Object getLiteral() {
    return this.literal;
  }

  @Override
  public ServiceCall getServiceCall() {
    return this.serviceCall;
  }

  @Override
  public ExpressionCode getExpression() {
    return this.expression;
  }

  @Override
  public KimClassification getClassification() {
    return this.classification;
  }

  @Override
  public KimLookupTable getLookupTable() {
    return this.lookupTable;
  }

  @Override
  public String getAccordingTo() {
    return this.accordingTo;
  }

  public String getUrn() {
    return urn;
  }

  @Override
  public List<Urn> getResourceUrns() {
    return this.resourceUrns;
  }

  @Override
  public Collection<Pair<String, Artifact.Type>> getInputs() {
    return this.inputs;
  }

  @Override
  public Collection<String> getInteractiveParameters() {
    return this.interactiveParameters;
  }

  @Override
  public Contextualizable getCondition() {
    return this.condition;
  }

  @Override
  public Action getAction() {
    return action;
  }

  public void setAction(Action action) {
    this.action = action;
  }

  @Override
  public boolean isNegated() {
    return this.negated;
  }

  @Override
  public boolean isMediation() {
    return this.mediation;
  }

  @Override
  public Geometry getGeometry() {
    return this.geometry;
  }

  @Override
  public boolean isVariable() {
    return this.variable;
  }

  @Override
  public boolean isEmpty() {
    return this.empty;
  }

  public void setTargetId(String targetId) {
    this.targetId = targetId;
  }

  public void setTarget(KimObservable target) {
    this.target = target;
  }

  public void setLanguage(String language) {
    this.language = language;
  }

  public void setLiteral(Object literal) {
    this.literal = literal;
  }

  public void setServiceCall(ServiceCall serviceCall) {
    this.serviceCall = serviceCall;
  }

  public void setExpression(ExpressionCode expression) {
    this.expression = expression;
  }

  public void setClassification(KimClassification classification) {
    this.classification = classification;
  }

  public void setLookupTable(KimLookupTable lookupTable) {
    this.lookupTable = lookupTable;
  }

  @Override
  public org.integratedmodelling.klab.api.services.resources.MappingProjection.Reference getMappingReference() {
    return mappingReference;
  }

  public void setMappingReference(org.integratedmodelling.klab.api.services.resources.MappingProjection.Reference reference) {
    this.mappingReference = reference;
  }

  public void setAccordingTo(String accordingTo) {
    this.accordingTo = accordingTo;
  }

  public void setResourceUrns(List<Urn> resourceUrns) {
    this.resourceUrns = resourceUrns;
  }

  public void setUrn(String urn) {
    this.urn = urn;
  }

  public void setInputs(Collection<Pair<String, Artifact.Type>> inputs) {
    this.inputs = inputs;
  }

  public void setInteractiveParameters(Collection<String> interactiveParameters) {
    this.interactiveParameters = interactiveParameters;
  }

  public void setCondition(Contextualizable condition) {
    this.condition = condition;
  }

  public void setNegated(boolean negated) {
    this.negated = negated;
  }

  public void setMediation(boolean mediation) {
    this.mediation = mediation;
  }

  public void setGeometry(Geometry geometry) {
    this.geometry = geometry;
  }

  public void setVariable(boolean variable) {
    this.variable = variable;
  }

  @Override
  public Trigger getTrigger() {
    return trigger;
  }

  public void setTrigger(Trigger trigger) {
    this.trigger = trigger;
  }

  public void setEmpty(boolean empty) {
    this.empty = empty;
  }

  @Override
  public <T> T format(CodeAppender<T> appender) {
    return null;
  }
}
