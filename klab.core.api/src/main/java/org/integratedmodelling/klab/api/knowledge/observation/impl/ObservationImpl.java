package org.integratedmodelling.klab.api.knowledge.observation.impl;

import java.io.Serial;
import java.net.URL;
import java.util.*;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Histogram;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.exceptions.KlabUnimplementedException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.geometry.Locator;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.lang.AnnotationCollector;
import org.integratedmodelling.klab.api.provenance.Provenance;
import org.integratedmodelling.klab.api.services.runtime.Notification;

/**
 * A "naked" observation only has an observable + metadata and provenance info. Additional metadata
 * are inserted to distinguish submitted observations from those that have been generated during
 * resolution.
 */
public class ObservationImpl implements Observation, Cloneable {

  private boolean inherited;

  @Override
  public boolean isInherited() { return inherited; }

  public void setInherited(boolean inherited) { this.inherited = inherited; }

  // Local read stamp. A transported observation cannot certify a parent read for publication.
  private transient long inheritedInputRevision = -1;

  public long inheritedInputRevision() { return inheritedInputRevision; }

  public void inheritedInputRevision(long revision) { inheritedInputRevision = revision; }

  /** In-process read binding only; durable snapshots serialize the resolved identity, not this link. */
  private transient ObservationImpl storageSource;

  public ObservationImpl storageSource() { return storageSource; }

  /** Follow source identity/coverage through initialization while retaining consumer semantics. */
  public ObservationImpl copyForReadBinding(Observable requested) {
    var copy = copyForAttribution(requested);
    copy.storageSource = this;
    return copy;
  }


  @Serial private static final long serialVersionUID = 8993700853991252827L;

  /** The catalog name for the URN of a resolved substantial observation. */
  public static final String INDIVIDUALS_CATALOG_NAME = "individuals";

  private static final String INDIVIDUALS_CATALOG_SEPARATOR = ":" + INDIVIDUALS_CATALOG_NAME + ":";

  /**
   * Return the logical identity URN of an observation, removing the context-local catalog prefix
   * used by the knowledge graph if present. The namespace/name separator in an identity such as
   * {@code test.tanzania:ruaha} is preserved.
   */
  public static String logicalUrn(String urn) {
    if (urn == null) {
      return null;
    }
    var catalogSeparator = urn.indexOf(INDIVIDUALS_CATALOG_SEPARATOR);
    return catalogSeparator < 0
        ? urn
        : urn.substring(catalogSeparator + INDIVIDUALS_CATALOG_SEPARATOR.length());
  }

  /** Return the context-qualified knowledge-graph URN for a logical observation identity. */
  public static String catalogUrn(String contextId, String urn) {
    return urn == null ? null : contextId + INDIVIDUALS_CATALOG_SEPARATOR + logicalUrn(urn);
  }

  /**
   * Extract the numeric ID from the canonical URN of an anonymous observation. Named substantial
   * observations deliberately use the {@code :individuals:} catalog and therefore have no ID
   * suffix.
   */
  public static OptionalLong idFromUrn(String contextId, String urn) {
    if (contextId == null || urn == null) {
      return OptionalLong.empty();
    }
    var prefix = contextId + ".";
    if (!urn.startsWith(prefix)) {
      return OptionalLong.empty();
    }
    var suffix = urn.substring(prefix.length());
    try {
      return suffix.isEmpty() ? OptionalLong.empty() : OptionalLong.of(Long.parseLong(suffix));
    } catch (NumberFormatException ignored) {
      return OptionalLong.empty();
    }
  }

  /** Resolve the mandatory display name without confusing it with the observed concept's name. */
  public static String nameFromIdentity(String urn) {
    var identity = logicalUrn(urn);
    if (identity == null || identity.isBlank()) {
      return null;
    }
    var separator = identity.lastIndexOf(':');
    return separator < 0 ? identity : identity.substring(separator + 1);
  }

  private Observable observable;
  private List<Observation> participants = new ArrayList<>();

  @Override
  public List<Observation> getParticipants() { return Collections.unmodifiableList(participants); }

  public void setParticipants(List<Observation> participants) {
    this.participants = new ArrayList<>(participants == null ? List.of() : participants);
  }
  private List<Annotation> annotations = new ArrayList<>();
  // The service mapper may deserialize integral values as Long rather than Integer.
  private Map<String, Number> annotationPriorities = new HashMap<>();
  /** Annotations collected from the semantic expression, in declaration precedence order. */
  public static final int CONCEPT_ANNOTATIONS = 0;
  /** Annotations on a dependency or on the model contextualizing its first observable. */
  public static final int MODEL_ANNOTATIONS = 1;
  /** Annotations on an explicit observation definition, retained across late resolution. */
  public static final int DEFINITION_ANNOTATIONS = 2;
  private Geometry geometry;
  private Metadata metadata = Metadata.create();
  private long id = UNASSIGNED_ID;
  private long transientId = Klab.getNextId();
  private long parentTransientId = 0;
  private int childrenCount;
  private long parentId = -1;
  private String urn;
  private Object value;
  private Map<Long, Histogram> histograms = new TreeMap<>();
  private String name;
  private double resolvedCoverage;
  private List<Long> eventTimestamps = new ArrayList<>();
  private boolean substantialQuality;
  private List<Notification> notifications = new ArrayList<>();
  private ContextualizationData contextualizationData;
  private boolean empty;
  private String serviceId;

  public static class ContextualizationDataImpl implements ContextualizationData {

    private Data data;
    private String serviceId;
    private String adapterId;
    private Parameters<String> parameters = Parameters.create();
    private URL serviceUrl;
    private Data.ShardingStrategy nativeShardingStrategy;
    private boolean persistent;

    @Override
    public Data getData() {
      return this.data;
    }

    @Override
    public String getServiceId() {
      return this.serviceId;
    }

    @Override
    public String getAdapterId() {
      return this.adapterId;
    }

    @Override
    public Parameters<String> getParameters() {
      return this.parameters;
    }

    public void setData(Data data) {
      this.data = data;
    }

    public void setServiceId(String serviceId) {
      this.serviceId = serviceId;
    }

    public void setAdapterId(String adapterId) {
      this.adapterId = adapterId;
    }

    public void setParameters(Parameters<String> parameters) {
      this.parameters = parameters;
    }

    @Override
    public URL getServiceUrl() {
      return serviceUrl;
    }

    public void setServiceUrl(URL serviceUrl) {
      this.serviceUrl = serviceUrl;
    }

    @Override
    public Data.ShardingStrategy getNativeShardingStrategy() {
      return nativeShardingStrategy;
    }

    public void setNativeShardingStrategy(Data.ShardingStrategy nativeShardingStrategy) {
      this.nativeShardingStrategy = nativeShardingStrategy;
    }

    @Override
    public boolean isPersistent() {
      return persistent;
    }

    public void setPersistent(boolean persistent) {
      this.persistent = persistent;
    }

    @Override
    public String toString() {
      return "ContextualizationDataImpl{"
          + "serviceId='"
          + serviceId
          + '\''
          + ", adapterId='"
          + adapterId
          + '\''
          + '}';
    }
  }

  /** Detached semantic-update view; identity and immutable geometry are preserved. */
  public ObservationImpl copyForAttribution(Observable observable) {
    try {
      var copy = (ObservationImpl) super.clone();
      copy.id = getId(); copy.urn = getUrn(); copy.geometry = getGeometry(); copy.transientId = getTransientId();
      copy.storageSource = null;
      copy.contextualizationData = getContextualizationData();
      copy.metadata = Metadata.create();
      copy.metadata.putAll(metadata);
      copy.notifications = new ArrayList<>(notifications);
      copy.annotations = AnnotationCollector.merge(annotations);
      copy.annotationPriorities = new HashMap<>(annotationPriorities);
      copy.setObservable(Objects.requireNonNull(observable));
      return copy;
    } catch (CloneNotSupportedException e) {
      throw new IllegalStateException(e);
    }
  }

  public ObservationImpl() {}

  protected ObservationImpl(Observable observable) {
    setObservable(observable);
  }

  @Override
  public Geometry getGeometry() {
    return storageSource == null ? this.geometry : storageSource.getGeometry();
  }

  @Override
  public Metadata getMetadata() {
    if (observable != null && observable.getSemantics() != null)
      metadata.put(Metadata.SUGGESTED_NAME, observable.displayLabel());
    return this.metadata;
  }

  @Override
  public String getUrn() {
    return storageSource == null ? this.urn : storageSource.getUrn();
  }

  @Override
  public Collection<Artifact> collect(Concept concept) {
    // TODO Auto-generated method stub
    return null;
  }

  @Override
  public Artifact trace(Concept role, Observation roleContext) {
    // TODO Auto-generated method stub
    return null;
  }

  @Override
  public Collection<Artifact> getChildArtifacts() {
    // TODO Auto-generated method stub
    return null;
  }

  @Override
  public Collection<Artifact> collect(Concept role, Observation roleContext) {
    // TODO Auto-generated method stub
    return null;
  }

  @Override
  public int groupSize() {
    // TODO Auto-generated method stub
    return 0;
  }

  @Override
  public Provenance getProvenance() {
    // TODO Auto-generated method stub
    return null;
  }

  @Override
  public void release() {
    // TODO Auto-generated method stub

  }

  @Override
  public boolean is(Class<?> cls) {
    // TODO Auto-generated method stub
    return false;
  }

  @Override
  public <T> T as(Class<?> cls) {
    // TODO Auto-generated method stub
    return null;
  }

  @Override
  public boolean isArchetype() {
    // TODO Auto-generated method stub
    return false;
  }

  @Override
  public long getParentId() {
    return parentId;
  }

  public void setParentId(long parentId) {
    this.parentId = parentId;
  }

  @Override
  public boolean hasChangedDuring(Time time) {
    // TODO Auto-generated method stub
    return false;
  }

  @Override
  public long getId() {
    return storageSource == null ? this.id : storageSource.getId();
  }

  @Override
  public boolean isEmpty() {
    return empty;
  }

  public void setEmpty(boolean empty) {
    this.empty = empty;
  }

  @Override
  public Iterator<Artifact> iterator() {
    return Collections.singleton((Artifact) this).iterator();
  }

  @Override
  public Observable getObservable() {
    return this.observable;
  }

  @Override
  public Observation at(Locator locator) {
    // TODO Auto-generated method stub
    return null;
  }

  /** Effective annotations, unique by name; definitions override models and dependencies,
   * which override concept annotations. Known annotations are available before submission.
   */
  @Override
  public List<Annotation> getAnnotations() {
    return annotations;
  }

  public void setAnnotations(List<Annotation> annotations) {
    this.annotations = AnnotationCollector.merge(annotations);
  }

  /** Serialized with annotations so late upstream contributors cannot override a definition. */
  public Map<String, Integer> getAnnotationPriorities() {
    Map<String, Integer> result = new HashMap<>();
    annotationPriorities.forEach((name, priority) -> result.put(name, priority.intValue()));
    return result;
  }

  public void setAnnotationPriorities(Map<String, ? extends Number> priorities) {
    annotationPriorities = priorities == null ? new HashMap<>() : new HashMap<>(priorities);
  }

  public void mergeAnnotations(Collection<Annotation> incoming, int priority) {
    if (incoming == null) return;
    for (var annotation : incoming) {
      int currentPriority = annotationPriorities.getOrDefault(annotation.getName(),
          annotations.stream().anyMatch(a -> Objects.equals(a.getName(), annotation.getName()))
              ? DEFINITION_ANNOTATIONS : -1).intValue();
      var current = annotations.stream()
          .filter(a -> Objects.equals(a.getName(), annotation.getName())).findFirst().orElse(null);
      boolean replace = priority >= currentPriority;
      if (priority < DEFINITION_ANNOTATIONS && currentPriority < DEFINITION_ANNOTATIONS
          && AnnotationCollector.overrides(current) != AnnotationCollector.overrides(annotation)) {
        replace = AnnotationCollector.overrides(annotation);
      }
      if (replace) {
        // Priority has already selected the winner, including explicit definitions.
        var updated = new ArrayList<>(annotations);
        updated.removeIf(a -> Objects.equals(a.getName(), annotation.getName()));
        updated.add(new org.integratedmodelling.klab.api.lang.AnnotationImpl(annotation));
        annotations = updated;
        annotationPriorities.put(annotation.getName(), priority);
      }
    }
  }

  public void mergeAnnotations(Observation source) {
    if (source == null || source == this || source.getAnnotations() == null) return;
    for (var annotation : source.getAnnotations()) {
      int priority = source instanceof ObservationImpl impl
          ? impl.annotationPriorities.getOrDefault(annotation.getName(), DEFINITION_ANNOTATIONS).intValue()
          : DEFINITION_ANNOTATIONS;
      mergeAnnotations(List.of(annotation), priority);
    }
  }

  public void setObservable(Observable observable) {
    this.observable = observable;
    if (observable != null) {
      if (observable.getSemantics() != null) {
        mergeAnnotations(observable.getSemantics().getAnnotations(), CONCEPT_ANNOTATIONS);
      }
      mergeAnnotations(observable.getAnnotations(), MODEL_ANNOTATIONS);
    }
  }

  public void setMetadata(Metadata metadata) {
    this.metadata = metadata;
  }

  public void setId(long id) {
    this.id = id;
  }

  public void setUrn(String urn) {
    this.urn = urn;
  }

  public void setGeometry(Geometry geometry) {
    this.geometry = geometry;
  }

  @Override
  public Object getValue() {
    return value;
  }

  public void setValue(Object value) {
    this.value = value;
  }

  @Override
  public Map<Long, Histogram> getHistograms() {
    return histograms;
  }

  public void setHistograms(Map<Long, ? extends Histogram> histograms) {
    this.histograms = histograms == null ? new TreeMap<>() : new TreeMap<>(histograms);
  }

  public String getName() {
    if (name != null && !name.isBlank()) {
      return name;
    }
    var identityName = nameFromIdentity(urn);
    if (identityName != null) return identityName;
    for (var key : java.util.List.of(Metadata.DISPLAY_LABEL, Metadata.DC_LABEL, Metadata.RDFS_LABEL)) {
      if (metadata.get(key) instanceof String label && !label.isBlank()) return label;
    }
    return observable == null ? null : observable.displayLabel();
  }

  public void setName(String name) {
    this.name = name;
  }

  @Override
  public double getResolvedCoverage() {
    return resolvedCoverage;
  }

  @Override
  public Geometry geometry(GeometryRelationship relationship) {
    if (relationship == GeometryRelationship.OCCUPIES) {
      return geometry;
    }
    if (!observable.is(SemanticType.AGENT)) {
      throw new KlabIllegalArgumentException(
          "Non-agent observations cannot have geometries in relationship " + relationship);
    }
    if (relationship == GeometryRelationship.PERCEIVES) return perceivedGeometry;
    throw new KlabUnimplementedException(
        "Observation still cannot access geometries for relationship " + relationship);
  }

  private Geometry perceivedGeometry;

  public Geometry getPerceivedGeometry() {
    return perceivedGeometry;
  }

  public void setPerceivedGeometry(Geometry geometry) {
    this.perceivedGeometry = geometry;
  }

  public void setResolvedCoverage(double resolvedCoverage) {
    this.resolvedCoverage = resolvedCoverage;
  }

  @Override
  public List<Long> getEventTimestamps() {
    return eventTimestamps;
  }

  @Override
  public ContextualizationData getContextualizationData() {
    return storageSource == null ? contextualizationData : storageSource.getContextualizationData();
  }

  public void setContextualizationData(ContextualizationData contextualizationData) {
    this.contextualizationData = contextualizationData;
  }

  public void setEventTimestamps(List<Long> eventTimestamps) {
    this.eventTimestamps = eventTimestamps;
  }

  @Override
  public long getTransientId() {
    return storageSource == null ? transientId : storageSource.getTransientId();
  }

  /** DO NOT CALL - reserved for serialization purposes */
  public void setTransientId(long transientId) {
    this.transientId = transientId;
  }

  @Override
  public String toString() {
    return "(OBS) "
        + observable
        + " ["
        + urn
        + "#"
        + (geometry == null ? "0" : geometry.size())
        + "]"
        + (contextualizationData == null ? "X" : "*");
  }

  @Override
  public List<Notification> getNotifications() {
    return notifications;
  }

  public void setNotifications(List<Notification> notifications) {
    this.notifications = notifications;
  }

  /**
   * Non-API: we record the fact that an observation is a quality of a substantial, so that we know
   * when to initialize or check for initialization without having to interrogate the knowledge
   * graph to extract the observation's parent.
   *
   * @return
   */
  public boolean isSubstantialQuality() {
    return this.substantialQuality;
  }

  private volatile String storageRevision;
  public String getStorageRevision() { return storageRevision; }
  public void setStorageRevision(String revision) { this.storageRevision = revision; }

  public void setSubstantialQuality(boolean substantialQuality) {
    this.substantialQuality = substantialQuality;
  }

  @Override
  public int getChildrenCount() {
    return childrenCount;
  }

  public void setChildrenCount(int childrenCount) {
    this.childrenCount = childrenCount;
  }

  @Override
  public long getParentTransientId() {
    return parentTransientId;
  }

  public void setParentTransientId(long parentTransientId) {
    this.parentTransientId = parentTransientId;
  }

  @Override
  public String getServiceId() {
    return serviceId;
  }

  public void setServiceId(String serviceId) {
    this.serviceId = serviceId;
  }
}
