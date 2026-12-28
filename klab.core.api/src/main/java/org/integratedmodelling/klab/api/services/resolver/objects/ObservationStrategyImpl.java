package org.integratedmodelling.klab.api.services.resolver.objects;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.knowledge.DistributedQualityBinding;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.ObservationStrategy;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.lang.Contextualizable;

public class ObservationStrategyImpl implements ObservationStrategy {

  private DistributedQualityBinding distributedQuality;
  @Override public DistributedQualityBinding getDistributedQuality() { return distributedQuality; }
  public void setDistributedQuality(DistributedQualityBinding value) { distributedQuality = value; }

  private org.integratedmodelling.klab.api.knowledge.CollectiveSelectionBinding collectiveSelection;
  public org.integratedmodelling.klab.api.knowledge.CollectiveSelectionBinding getCollectiveSelection() { return collectiveSelection; }
  public void setCollectiveSelection(org.integratedmodelling.klab.api.knowledge.CollectiveSelectionBinding value) { collectiveSelection = value; }

  private org.integratedmodelling.klab.api.knowledge.SingularContextBinding contextBinding;
  public org.integratedmodelling.klab.api.knowledge.SingularContextBinding getContextBinding() { return contextBinding; }
  public void setContextBinding(org.integratedmodelling.klab.api.knowledge.SingularContextBinding value) { contextBinding = value; }

  private org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding collectiveReduction;
  public org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding getCollectiveReduction() { return collectiveReduction; }
  public void setCollectiveReduction(org.integratedmodelling.klab.api.knowledge.CollectiveReductionBinding value) { collectiveReduction = value; }

  private String urn;
  private String namespace;
  private Metadata metadata;
  private int rank;
  private List<Operation> operations = new ArrayList<>();
  private String documentation;
  List<Annotation> annotations = new ArrayList<>();
  private String serviceId;

  public static class OperationImpl implements Operation {

    private ObservationStrategy.Operation.Type type;
    private Observable observable;
    private List<Contextualizable> contextualizables = new ArrayList<>();
    private List<List<Operation>> contextualStrategies = new ArrayList<>();
    private String id;
    private String transformationTarget;
    private Map<String, String> inputs = new LinkedHashMap<>();

    @Override
    public Map<String, String> getInputs() { return inputs; }

    public void setInputs(Map<String, String> inputs) { this.inputs = inputs; }

    @Override
    public ObservationStrategy.Operation.Type getType() {
      return this.type;
    }

    @Override
    public Observable getObservable() {
      return this.observable;
    }

    @Override
    public List<Contextualizable> getContextualizables() {
      return this.contextualizables;
    }

    public void setContextualizables(List<Contextualizable> contextualizable) {
      this.contextualizables = contextualizable;
    }

    public void setObservable(Observable observable) {
      this.observable = observable;
    }

    public void setType(ObservationStrategy.Operation.Type type) {
      this.type = type;
    }

    @Override
    public List<List<Operation>> getContextualStrategies() {
      return contextualStrategies;
    }

    public void setContextualStrategies(List<List<Operation>> contextualStrategies) {
      this.contextualStrategies = contextualStrategies;
    }

    @Override
    public String getId() {
      return id;
    }

    public void setId(String id) {
      this.id = id;
    }

    @Override
    public String getTransformationTarget() {
      return transformationTarget;
    }

    public void setTransformationTarget(String transformationTarget) {
      this.transformationTarget = transformationTarget;
    }

    @Override
    public String toString() {
      return type
          + (observable != null ? (" " + observable) : "")
          + (contextualizables.isEmpty() ? "" : (" " + contextualizables))
          + (contextualStrategies.isEmpty() ? "" : (" *->" + contextualStrategies));
    }
  }

  @Override
  public int getRank() {
    return rank;
  }

  public void setRank(int rank) {
    this.rank = rank;
  }

  public void setUrn(String urn) {
    this.urn = urn;
  }

  @Override
  public String getNamespace() {
    return namespace;
  }

  public void setNamespace(String namespace) {
    this.namespace = namespace;
  }

  @Override
  public String getUrn() {
    return urn;
  }

  @Override
  public Metadata getMetadata() {
    return metadata;
  }

  public void setMetadata(Metadata metadata) {
    this.metadata = metadata;
  }

  @Override
  public List<Operation> getOperations() {
    return operations;
  }

  public void setOperations(List<Operation> operations) {
    this.operations = operations;
  }

  @Override
  public String getDocumentation() {
    return documentation;
  }

  public void setDocumentation(String documentation) {
    this.documentation = documentation;
  }

  @Override
  public List<Annotation> getAnnotations() {
    return annotations;
  }

  public void setAnnotations(List<Annotation> annotations) {
    this.annotations = annotations;
  }

  @Override
  public String getServiceId() {
    return serviceId;
  }

  public void setServiceId(String serviceId) {
    this.serviceId = serviceId;
  }

  @Override
  public String toString() {
    return "(S) urn=" + urn + " #" + operations.size() /*(operations.isEmpty()
            ? ""
            : (", operations=\n   " + Utils.Strings.join(operations, "\n   ")))*/;
  }
}
