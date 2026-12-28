package org.integratedmodelling.klab.services.resolver;

import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.scale.Scale;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.lang.LogicalConnector;
import org.integratedmodelling.klab.api.lang.ServiceInfo;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.resolver.Coverage;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.jgrapht.Graph;
import org.jgrapht.Graphs;
import org.jgrapht.graph.AbstractBaseGraph;
import org.jgrapht.graph.DirectedMultigraph;
import org.jgrapht.graph.DefaultEdge;
import org.w3.xlink.XlinkFactory;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Next-gen Resolution graph, to substitute Resolution/ResolutionImpl.
 *
 * <p>The nodes can be:
 *
 * <ol>
 *   <li>Observations
 *   <li>Models
 *   <li>Observables to defer resolution to
 * </ol>
 *
 * <p>These are inserted in the graph before resolution. If they are unresolved (i.e. are models or
 * are unresolved observations) they remain there as cached unresolved. The root nodes can only be
 * observations of substantials.
 *
 * <p>The edges report the resolution coverage of the source resolvable. When the target is an
 * observable, the coverage is unknown until there has been a trip back to the runtime.
 *
 * <p>The graph also contains a cache of resolved resolvables with their native coverage, indexed by
 * observable, so that the resolver can quickly assess if a previously used resolvable can be used
 * for other resolutions before searching for models.
 */
public class ResolutionGraph {
  Map<Integer, org.integratedmodelling.common.knowledge.ResourceTime.Plan> resourcePlans = Map.of();
  ValueOperatorPlan valuePlan;
  Model tableModel;
  org.integratedmodelling.common.services.client.engine.TableObservation.Plan tablePlan;

  org.integratedmodelling.klab.api.knowledge.CollectiveSelectionBinding collectiveSelection;
  org.integratedmodelling.klab.api.knowledge.DistributedQualityPlan memberResult;
  // Only allocate for a source-admitted native-to-container mapper, never for plain model ports.
  Map<Model, ContextScope> projectionCandidates;
  // Only for the exact geometry-only provider on this graph, never a cross-request miss.
  boolean distributedProviderAbsent;
  Map<Model, org.integratedmodelling.klab.api.knowledge.DistributedQualityBinding> projections;

  void acceptMemberResult(Scale scale, org.integratedmodelling.klab.api.knowledge.DistributedQualityPlan plan) {
    if (targetCoverage.getCoverage() > 0 || !(target instanceof Observation))
      throw new IllegalStateException("Member results require one whole observation request");
    memberResult = plan;
    targetCoverage = Coverage.create(scale, 1.0);
    graph.addVertex(target);
  }
  ResolutionGraph selectionNative;
  final List<OperationTarget> selectionOperations = new ArrayList<>();
  final Map<Observation, ResolutionGraph> selectionDependencies = new IdentityHashMap<>();

  final Set<ObservationStrategy> classificationChecks = Collections.newSetFromMap(new IdentityHashMap<>());
  private Resolvable target;
  Resolvable target() { return target; }
  final Map<Model, List<DeferredDependency>> classifierDependencies = new HashMap<>();
  final Map<Model,java.util.Map<String,org.integratedmodelling.klab.api.services.runtime.MemberQualityInputPlan>> memberQualityInputs=new IdentityHashMap<>();
  private final Map<Model,org.integratedmodelling.klab.runtime.language.ModelValidationGate.AdmissionReceipt> modelAdmissions = new IdentityHashMap<>();
  void admitModel(Model model,org.integratedmodelling.klab.runtime.language.ModelValidationGate.AdmissionReceipt receipt) {
    rootGraph().modelAdmissions.put(model,Objects.requireNonNull(receipt));
  }
  org.integratedmodelling.klab.runtime.language.ModelValidationGate.AdmissionReceipt admission(Model model) {
    return rootGraph().modelAdmissions.get(model);
  }
  org.integratedmodelling.klab.api.digitaltwin.ProcessPlan processPlan;
  org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.Request scheduleRequest;
  org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation scheduleNegotiation;

  /** Lexically scoped request boundary; catalogs remain shared but requests never mutate a sibling. */
  ResolutionGraph withScheduleRequest(org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.Request request) {
    var result = new ResolutionGraph(rootScope);
    result.parent = this;
    result.semanticReasonerId = semanticReasonerId; result.semanticRevision = semanticRevision; result.semanticFingerprint = semanticFingerprint; result.semanticSessionId = semanticSessionId;
    result.target = target;
    result.targetCoverage = targetCoverage;
    result.observations = observations;
    result.serviceInfos = serviceInfos;
    result.localResources = localResources;
    result.scheduleRequest = request;
    return result;
  }
  private Coverage targetCoverage;

  /** Native discovery and the per-member requests execute inside the bound operation. */
  void acceptMemberPresence(Scale scale) {
    if (valuePlan == null || valuePlan.selection() == null)
      throw new IllegalStateException("Missing native selection");
    targetCoverage = Coverage.create(scale, 1.0);
    graph.addVertex(target);
  }

  /** A direct strategy APPLY has no model edge. Only call after all requested steps were verified. */
  void acceptResource(Scale scale, org.integratedmodelling.common.knowledge.ResourceTime.Plan plan) {
    resourcePlans = Map.of(0, plan);
    targetCoverage = Coverage.create(scale, 1.0);
  }
  private ContextScope rootScope;
  private String semanticReasonerId;
  private long semanticRevision = -1;
  private String semanticFingerprint;
  private String semanticSessionId;
  String semanticSessionId() { return semanticSessionId; }
  String semanticFingerprint() { return semanticFingerprint; }

  String semanticReasonerId() { return semanticReasonerId; }
  long semanticRevision() { return semanticRevision; }

  void requireSemanticSnapshot(ContextScope scope) {
    // A later source publication cannot invalidate the already admitted transaction snapshot.
    if (semanticRevision < 0 || semanticReasonerId == null || semanticReasonerId.isBlank())
      throw new KlabIllegalStateException("Resolution semantic snapshot is unavailable");
  }
  // Two ports may reference the same observation (e.g. both relationship endpoints).
  private DirectedMultigraph<Resolvable, ResolutionGraph.ResolutionEdge> graph =
      new DirectedMultigraph<>(ResolutionEdge.class);
  private ResolutionGraph parent;
  private final AtomicLong internalObservationId = new AtomicLong(-1);
  private Map<Long, Observation> observations;
  private Map<String, ServiceInfo> serviceInfos;
  private List<Notification> notifications = new ArrayList<>();
  //  resources installed by resolving observation that come with contextualization data.
  private List<Resource> localResources = new ArrayList<>();

  // these are only used in the root graph. They collect the merged dependencies of all
  // strategies and models, added only after the runtime has successfully resolved them.
  private ResourceSet dependencies = new ResourceSet();

  /**
   * Setting this one in an otherwise null graph means that the observation being resolved has been
   * resolved successfully upstream and we only need to add a reference to it.
   */
  private Observation resolved;

  private long resolvedKey;

  private boolean empty;

  private ResolutionGraph(ContextScope rootScope) {
    this.rootScope = rootScope;
    var semantic = org.integratedmodelling.klab.runtime.language.ModelValidationGate.semanticSnapshot(rootScope);
    if (semantic != null) {
      semanticReasonerId = semantic.serviceId(); semanticRevision = semantic.revision(); semanticFingerprint = semantic.semanticFingerprint(); semanticSessionId = semantic.semanticSessionId();
    }
    this.observations = new ConcurrentHashMap<>();
    this.localResources = new CopyOnWriteArrayList<>();
    this.serviceInfos = new ConcurrentHashMap<>();
  }

  public Graph<Resolvable, ResolutionEdge> graph() {
    return this.graph;
  }

  public List<Notification> getNotifications() {
    return notifications;
  }

  /** Models begin with full dependency coverage; only accepted output graphs count here. */
  boolean hasPartialOutputAncestor() {
    for(var current=this;current!=null;current=current.parent)
      if(!(current.target instanceof Model) && current.targetCoverage!=null
          && current.targetCoverage.getCoverage()>0 && !current.targetCoverage.isComplete())return true;
    return false;
  }

  public double getResolvedCoverage() {
    return targetCoverage == null ? 0 : targetCoverage.getCoverage();
  }

  public Coverage getCoverage() {
    return targetCoverage;
  }

  private ResolutionGraph(Resolvable target, Scale scaleToCover, ResolutionGraph parent) {

    if (parent.empty) {
      throw new KlabIllegalStateException("cannot use an empty resolution graph");
    }

    this.parent = parent;
    this.scheduleRequest = parent.scheduleRequest;
    this.observations = parent.observations;
    this.localResources = parent.localResources;
    this.serviceInfos = parent.serviceInfos;

    /*
     * Models are resolved from full down, intersecting the coverage of the dependencies. Everything
     * else is resolved from zero up, uniting the coverages.
     */
    this.target = target;
    this.targetCoverage =
        scaleToCover instanceof Coverage cov
            ? cov
            : Coverage.create(scaleToCover, target instanceof Model ? 1.0 : 0.0);
    var tc = getCoverage(target);
    if (tc != null) {
      this.targetCoverage = targetCoverage.merge(tc, LogicalConnector.INTERSECTION);
    }

    this.rootScope = parent.rootScope;
    this.semanticReasonerId = parent.semanticReasonerId; this.semanticRevision = parent.semanticRevision; this.semanticFingerprint = parent.semanticFingerprint; this.semanticSessionId = parent.semanticSessionId;
  }

  private ResolutionGraph(
      Observable target, Observation resolvedObservation, ResolutionGraph parent) {

    if (parent.empty) {
      throw new KlabIllegalStateException("cannot use an empty resolution graph");
    }

    this.parent = parent;
    this.observations = parent.observations;
    this.localResources = parent.localResources;
    this.serviceInfos = parent.serviceInfos;
    this.resolved = resolvedObservation;
    this.scheduleRequest = parent.scheduleRequest;
    this.target = target;
    this.targetCoverage =
        Coverage.create(GeometryRepository.INSTANCE.scale(resolvedObservation.getGeometry()), 1.0);
    this.rootScope = parent.rootScope;
    this.semanticReasonerId = parent.semanticReasonerId; this.semanticRevision = parent.semanticRevision; this.semanticFingerprint = parent.semanticFingerprint; this.semanticSessionId = parent.semanticSessionId;
    this.resolvedKey = referenceKey(resolvedObservation);
    this.observations.put(this.resolvedKey, resolvedObservation);
    //    this.resolutionCatalog.putAll(parent.resolutionCatalog);
  }

  private Scale getCoverage(Resolvable target) {
    return switch (target) {
      case Model model -> GeometryRepository.INSTANCE.scale(model.getCoverage());
      case Observation observation -> GeometryRepository.INSTANCE.scale(observation.getGeometry());
      default -> null;
    };
  }

  public List<Resource> getLocalResources() {
    return List.copyOf(localResources);
  }

  public ResourceSet getDependencies() {
    return rootGraph().dependencies;
  }

  private ResolutionGraph rootGraph() {
    var ret = this;
    while (ret.parent != null) {
      ret = ret.parent;
    }
    return ret;
  }

  public Observation getResolved(long id) {
    return observations.get(id);
  }

  /**
   * Merge the coverage and return the result without setting the coverage in the graph, just
   * invoked for testing stop conditions.
   *
   * @param resolution
   * @return
   */
  public Coverage checkCoverage(ResolutionGraph resolution) {

    if (resolution.isEmpty()) {
      return Coverage.empty();
    }

    return this.targetCoverage.merge(
        resolution.targetCoverage,
        target instanceof Model ? LogicalConnector.INTERSECTION : LogicalConnector.UNION);
  }

  public boolean merge(ResolutionGraph childGraph) {
    return merge(childGraph, null);
  }

  /**
   * Accept the resolution contained in the passed graph for its target, adding all sub-resolvables
   * collected along the way, then add our resolvable to the graph and updating the target coverage
   * according to the kind of merge (uniting for alternative observables, intersecting for model
   * dependencies) and the catalog. Return true if our own target coverage is made complete by the
   * merge.
   */
  public boolean merge(ResolutionGraph childGraph, String localName) {

    selectionDependencies.putAll(childGraph.selectionDependencies);
    if (childGraph.collectiveSelection != null) {
      if (target instanceof Observation o && Objects.equals(o.getObservable().getUrn(), childGraph.collectiveSelection.requested())) {
        if (collectiveSelection != null && collectiveSelection != childGraph.collectiveSelection)
          throw new KlabIllegalStateException("Competing collective selection results for one observation");
        collectiveSelection = childGraph.collectiveSelection;
        selectionNative = childGraph.selectionNative;
        selectionOperations.addAll(childGraph.selectionOperations);
      } else if (childGraph.target instanceof Observation selected) {
        // Preserve the enclosing model's result. This child becomes a typed deferred virtual
        // input during lowering, rather than promoting its view descriptor to the whole flow.
        selectionDependencies.put(selected, childGraph);
      } else throw new KlabIllegalStateException("Unbound collective selection composition");
    }

    classificationChecks.addAll(childGraph.classificationChecks);
    classifierDependencies.putAll(childGraph.classifierDependencies);
    memberQualityInputs.putAll(childGraph.memberQualityInputs);
    if (childGraph.projections != null) {
      if (projections == null) projections = new IdentityHashMap<>();
      projections.putAll(childGraph.projections);
    }
    Graphs.addAllVertices(this.graph, childGraph.graph.vertexSet());
    Graphs.addAllEdges(this.graph, childGraph.graph, childGraph.graph.edgeSet());

    /*
    Our resolvable is resolved by the child's
     */
    this.graph.addVertex(this.target);
    this.graph.addVertex(childGraph.target);
    var edge = new ResolutionEdge(childGraph.targetCoverage, localName);
    edge.resourcePlans = childGraph.resourcePlans;
    edge.valuePlan = childGraph.valuePlan;
    edge.processPlan = childGraph.processPlan;
    edge.scheduleNegotiation = childGraph.scheduleNegotiation;
    edge.scheduleRequest = childGraph.scheduleRequest;
    if (childGraph.getResolved() != null) {
      edge.observationId = childGraph.resolvedKey;
    } else {
      edge.observationId = rootGraph().nextInternalObservationId();
    }
    this.graph.addEdge(this.target, childGraph.target, edge);

    /*
    ...by the amount determined in its coverage, "painting" the incoming extents onto ours.
     */
    this.targetCoverage =
        this.targetCoverage.merge(
            childGraph.targetCoverage,
            this.target instanceof Model ? LogicalConnector.INTERSECTION : LogicalConnector.UNION);

    /*
    TODO UPDATE THE CATALOG WITH THE NATIVE COVERAGE OF THE TARGET
     */

    /*
    if our coverage is satisfactory, signal that the merge has done all we need
     */
    return targetCoverage.isComplete();
  }

  /**
   * Accept the resolution contained in this graph's objects, adding our resolvable to the graph and
   * updating the catalog. Called directly on a parent graph when an existing resolvable is enough
   * to resolve the target.
   */
  public void accept(Resolvable resolvable, Coverage finalCoverage) {

    // resolvable is in the graph already
  }

  public static ResolutionGraph create(ContextScope rootScope) {
    return new ResolutionGraph(rootScope);
  }

  /**
   * Create an isolated graph for one resolution attempt. Context resources are snapshotted at the
   * attempt boundary; observations, service prototypes, dependencies, graph structure and synthetic
   * IDs are not shared with concurrent attempts.
   */
  public ResolutionGraph createAttempt() {
    if (parent != null) {
      throw new KlabIllegalStateException(
          "resolution attempts can only be created from a root graph");
    }
    var ret = new ResolutionGraph(rootScope);
    ret.localResources.addAll(localResources);
    return ret;
  }

  public static ResolutionGraph empty() {
    var ret = new ResolutionGraph(null);
    ret.empty = true;
    return ret;
  }

  public Observation getResolved() {
    return resolved;
  }

  public boolean isEmpty() {
    return empty;
  }

  /**
   * Spawn a new resolution graph to resolve the passed observation in the passed scale, as a child
   * of the previous.
   *
   * @param target
   * @param scaleToCover
   * @return
   */
  public ResolutionGraph createChild(Resolvable target, Scale scaleToCover) {
    return new ResolutionGraph(target, scaleToCover, this);
  }

  /** Follow the active branch, including ordinary model edges, without scanning other candidates. */
  boolean hasValueAncestor(String urn) {
    for (var node = this; node != null; node = node.parent)
      if (node.target instanceof Observation observation
          && urn.equals(observation.getObservable().getUrn())) return true;
    return false;
  }

  /** Sibling ports of the same model can share successful children. A speculative alternative
   * must not borrow a child registered under a different model. */
  ResolutionGraph valueBranch() {
    for (var node = this; node != null; node = node.parent)
      if (node.target instanceof Model && (node.parent == null || node.parent.target != node.target))
        return node;
    return rootGraph();
  }

  public ResolutionGraph createReference(Observable observable, Observation resolving) {
    return new ResolutionGraph(observable, resolving, this);
  }

  /** Add knowledge already present in the runtime as a reference contribution to this target. */
  public void addReference(Observation reference, Coverage coverage) {
    addReference(reference, coverage, null);
  }

  public void addReference(Observation reference, Coverage coverage, org.integratedmodelling.klab.api.geometry.Geometry support) {
    this.graph.addVertex(this.target);
    this.graph.addVertex(reference.getObservable());
    var edge = new ResolutionEdge(coverage, null);
    edge.referenceSupport = support;
    edge.scheduleRequest = scheduleRequest;
    edge.observationId = referenceKey(reference);
    this.observations.put(edge.observationId, reference);
    this.graph.addEdge(this.target, reference.getObservable(), edge);
    this.targetCoverage = this.targetCoverage.merge(coverage, LogicalConnector.UNION);
  }

  private long referenceKey(Observation observation) {
    return observation.getId() == Observation.QUERY_ID
        ? rootGraph().nextInternalObservationId()
        : observation.getId();
  }

  private long nextInternalObservationId() {
    return internalObservationId.decrementAndGet();
  }

  /**
   * Return any known resolvable (already present in the graph) that can resolve the passed
   * observable, paired with the result of intersecting its native coverage with the passed scale.
   *
   * @param observable
   * @return
   */
  public List<Pair<Resolvable, Coverage>> getResolving(Observable observable, Scale scale) {
    return List.of();
  }

  public void setDependencies(ResourceSet dependencies) {
    rootGraph().dependencies = dependencies;
  }

  public List<Resolvable> rootNodes() {
    List<Resolvable> ret = new ArrayList<>();
    for (Resolvable l : graph().vertexSet()) {
      if (graph.incomingEdgesOf(l).isEmpty()) {
        ret.add(l);
      }
    }
    return ret;
  }

  public void addLocalResource(Resource resource) {
    // TODO create a model for immediate resolution as the context's scenario
    localResources.add(resource);
  }

  public ServiceInfo getServiceInfo(String resourceUrn) {
    return serviceInfos.get(resourceUrn);
  }

  public void addServiceInfo(String resourceUrn, ServiceInfo serviceInfo) {
    serviceInfos.put(resourceUrn, serviceInfo);
  }

  /**
   * The RESOLVED_BY edge, only including the resolution coverage for now. Each resolvable may have
   * >1 resolving nodes, successively covering the extents up to "sufficient" coverage.
   */
  public static class ResolutionEdge extends DefaultEdge {
    Map<Integer, org.integratedmodelling.common.knowledge.ResourceTime.Plan> resourcePlans = Map.of();
    ValueOperatorPlan valuePlan;
    org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation.Request scheduleRequest;
    org.integratedmodelling.klab.api.digitaltwin.OccurrenceNegotiation scheduleNegotiation;
    org.integratedmodelling.klab.api.digitaltwin.ProcessPlan processPlan;

    public Coverage coverage;
    /** Actual reference contribution support; Coverage's envelope is not that support. */
    public org.integratedmodelling.klab.api.geometry.Geometry referenceSupport;
    public String localName;
    public long observationId;

    public ResolutionEdge() {}

    public ResolutionEdge(Coverage coverage, String localName) {
      this.coverage = coverage;
      this.localName = localName;
    }
  }
}
