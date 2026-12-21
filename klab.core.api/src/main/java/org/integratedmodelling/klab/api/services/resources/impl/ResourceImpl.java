package org.integratedmodelling.klab.api.services.resources.impl;

import java.io.File;
import java.io.Serial;
import java.util.ArrayList;
import java.util.List;

import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.services.runtime.Notification;

public class ResourceImpl implements Resource {

  @Serial private static final long serialVersionUID = -4380402174665342610L;

  private String urn;
  private Version version;
  private String adapterType;
  private Geometry geometry;
  private String localName;
  private Artifact.Type type;
  private long timestamp;
  private Metadata metadata = Metadata.create();
  private Parameters<String> parameters = Parameters.create();
  private List<File> localFiles = new ArrayList<>();
  private List<Resource> history = new ArrayList<>();
  private List<Notification> notifications = new ArrayList<>();
  private List<Attribute> attributes = new ArrayList<>();
  private List<Attribute> inputs = new ArrayList<>();
  private List<Attribute> outputs = new ArrayList<>();
  private List<String> categorizables = new ArrayList<>();
  private List<String> codelists = new ArrayList<>();
  private String serviceId;
  private List<Annotation> annotations = new ArrayList<>();

  public List<Attribute> getOutputs() {
    return outputs;
  }

  public void setOutputs(List<Attribute> outputs) {
    this.outputs = outputs;
  }

  private String localProjectName;

  public ResourceImpl() {}

  /** Invocation overlays replace interface fields and metadata, never mutate the catalog record. */
  public ResourceImpl forInvocation(String invocation) {
    var copy = new ResourceImpl();
    copy.urn = invocation;
    copy.version = version;
    copy.adapterType = adapterType;
    copy.geometry = geometry;
    copy.localName = localName;
    copy.type = type;
    copy.timestamp = timestamp;
    copy.metadata = Metadata.create(metadata);
    copy.parameters = parameters;
    copy.localFiles = localFiles;
    copy.history = history;
    copy.notifications = notifications;
    copy.attributes = attributes;
    copy.inputs = inputs;
    copy.outputs = outputs;
    copy.categorizables = categorizables;
    copy.codelists = codelists;
    copy.serviceId = serviceId;
    copy.annotations = annotations;
    copy.localProjectName = localProjectName;
    return copy;
  }

  public String getUrn() {
    return urn;
  }

  public void setUrn(String urn) {
    this.urn = urn;
  }

  public Version getVersion() {
    return version;
  }

  public void setVersion(Version version) {
    this.version = version;
  }

  public String getAdapterType() {
    return adapterType;
  }

  public void setAdapterType(String adapterType) {
    this.adapterType = adapterType;
  }

  public Geometry getGeometry() {
    return geometry;
  }

  public void setGeometry(Geometry geometry) {
    this.geometry = geometry;
  }

  public Artifact.Type getType() {
    return type;
  }

  public void setType(Artifact.Type type) {
    this.type = type;
  }

  public long getTimestamp() {
    return timestamp;
  }

  public void setTimestamp(long resourceTimestamp) {
    this.timestamp = resourceTimestamp;
  }

  public Metadata getMetadata() {
    return metadata;
  }

  public void setMetadata(Metadata metadata) {
    this.metadata = metadata;
  }

  public Parameters<String> getParameters() {
    return parameters;
  }

  public void setParameters(Parameters<String> parameters) {
    this.parameters = parameters;
  }

  @Override
  public List<File> getLocalFiles() {
    return localFiles;
  }

  public void setLocalFiles(List<File> localFiles) {
    this.localFiles = localFiles;
  }

  public List<Resource> getHistory() {
    return history;
  }

  public void setHistory(List<Resource> history) {
    this.history = history;
  }

  public List<Notification> getNotifications() {
    return notifications;
  }

  public void setNotifications(List<Notification> notifications) {
    this.notifications = notifications;
  }

  public String getLocalName() {
    return localName;
  }

  public void setLocalName(String localName) {
    this.localName = localName;
  }

  public List<Attribute> getAttributes() {
    return attributes;
  }

  public void setAttributes(List<Attribute> attributes) {
    this.attributes = attributes;
  }

  public List<Attribute> getInputs() {
    return inputs;
  }

  public void setInputs(List<Attribute> dependencies) {
    this.inputs = dependencies;
  }

  public List<String> getCategorizables() {
    return categorizables;
  }

  public void setCategorizables(List<String> categorizables) {
    this.categorizables = categorizables;
  }

  public List<String> getCodelists() {
    return codelists;
  }

  public void setCodelists(List<String> codelists) {
    this.codelists = codelists;
  }

  @Override
  public String getLocalProjectName() {
    return localProjectName;
  }

  @Override
  public String getServiceId() {
    return serviceId;
  }

  public void setServiceId(String serviceId) {
    this.serviceId = serviceId;
  }

  public void setLocalProjectName(String localProjectName) {
    this.localProjectName = localProjectName;
  }

  @Override
  public List<Annotation> getAnnotations() {
    return annotations;
  }

  public void setAnnotations(List<Annotation> annotations) {
    this.annotations = annotations;
  }

  public String toString() {
    var uurn = Urn.of(urn);
    return "\u03c1 " + uurn.getNamespace() + ":" + uurn.getResourceId();
  }


}
