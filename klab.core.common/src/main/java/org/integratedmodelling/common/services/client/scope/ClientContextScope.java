package org.integratedmodelling.common.services.client.scope;

import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import java.net.URL;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.integratedmodelling.common.runtime.actors.AgentImpl;
import org.integratedmodelling.common.services.client.digitaltwin.ClientDigitalTwin;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl;
import org.integratedmodelling.klab.api.exceptions.KlabInternalErrorException;
import org.integratedmodelling.klab.api.identities.Federation;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationBuilderImpl;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.provenance.Agent;
import org.integratedmodelling.klab.api.provenance.Provenance;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.api.services.runtime.Report;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;

public class ClientContextScope extends ClientSessionScope implements ContextScope {

  // Shared by all focused views through their root. Unbound twins allocate no subscriptions.
  private Map<Long, AgentImpl> observationPeers;
  private boolean observationPeersClosed;
  private Observation observer;
  private Observation contextObservation;
  private Observation sourceObservation;
  private Observation targetObservation;
  private String transactionId;
  private org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding
      resolutionCycleBinding;

  private final Map<ResolutionConstraint.Type, ResolutionConstraint> resolutionConstraints =
      new LinkedHashMap<>();
  private ClientDigitalTwin digitalTwin;
  private DigitalTwin.Transaction transaction;
  private DigitalTwin.Configuration configuration;
  private Data.ShardingStrategy shardingStrategy;

  /**
   * The default client scope has the user as the embedded agent.
   *
   * @param parent
   * @param runtimeService
   */
  public ClientContextScope(
      ClientSessionScope parent,
      RuntimeService runtimeService,
      DigitalTwin.Configuration configuration) {
    super(parent, configuration.getName(), runtimeService);
    this.configuration = configuration;
    if (configuration.getGridAlignment() != null)
      getData()
          .put(
              org.integratedmodelling.klab.api.digitaltwin.GridAlignment.SCOPE_KEY,
              configuration.getGridAlignment());
    this.observer = configuration.getObserver();
    if (observer != null)
      resolutionConstraints.put(
          ResolutionConstraint.Type.Observer,
          ResolutionConstraint.of(ResolutionConstraint.Type.Observer, observer.getId()));
    this.name = configuration.getName();
    this.shardingStrategy = new Data.ShardingStrategy();
    this.setHostServiceId(runtimeService.serviceId());
    // user in the session may be different from the user owning the engine
    var userScope = getParentScope(Type.USER, UserScope.class);
    resolutionConstraints.put(
        ResolutionConstraint.Type.Provenance,
        ResolutionConstraint.of(
            ResolutionConstraint.Type.Provenance, Agent.create(userScope.getUser().getUsername())));
  }

  /**
   * This is for derived scopes only
   *
   * @param parent
   */
  private ClientContextScope(ClientContextScope parent) {
    super(parent, parent.name, parent.runtimeService);
    // this will have been reset by super to the user's id
    setId(parent.getId());
    this.digitalTwin = parent.digitalTwin;
    resolutionConstraints.putAll(parent.resolutionConstraints);
    observer = parent.observer;
    configuration = parent.configuration;
    contextObservation = parent.contextObservation;
    sourceObservation = parent.sourceObservation;
    targetObservation = parent.targetObservation;
    shardingStrategy = parent.shardingStrategy;
    this.transaction = parent.transaction;
    this.transactionId = parent.transactionId;
    this.resolutionCycleBinding = parent.resolutionCycleBinding;
  }

  @Override
  public org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding
      getResolutionCycleBinding() {
    return resolutionCycleBinding;
  }

  /** Preserve transport metadata on a detached view; server registries still authorize its use. */
  public ClientContextScope withResolutionCycleBinding(
      org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding binding) {
    if (binding != null && !Objects.equals(getId(), binding.contextId()))
      throw new IllegalArgumentException("Resolution cycle belongs to another context");
    var ret = new ClientContextScope(this);
    ret.resolutionCycleBinding = binding;
    return ret;
  }

  @Override
  public org.integratedmodelling.klab.api.collections.Parameters<String> getData() {
    var data = super.getData();
    if (configuration != null && configuration.getGridAlignment() != null)
      data.put(
          org.integratedmodelling.klab.api.digitaltwin.GridAlignment.SCOPE_KEY,
          configuration.getGridAlignment());
    return data;
  }

  @Override
  public URL getUrl() {
    return configuration.getUrl();
  }

  @Override
  public Long getObserverId() {
    return observer == null ? null : observer.getId();
  }

  @Override
  public Observation getObserver() {
    if (observer != null
        && digitalTwin != null
        && (observer.isInherited() || digitalTwin.getTransitionHistory().modifies(observer.getId()))) {
      var refreshed =
          digitalTwin.getKnowledgeGraph().getAsset(observer.getId(), this, Observation.class);
      if (refreshed == null
          || refreshed.getObservable() == null
          || !refreshed.getObservable().is(SemanticType.AGENT))
        throw new IllegalStateException("Selected observer is no longer an accessible Agent");
      return refreshed;
    }
    return this.observer;
  }

  @Override
  public Observation getContextObservation() {
    return currentSnapshot(this.contextObservation);
  }

  private Observation currentSnapshot(Observation observation) {
    if (observation != null
        && digitalTwin != null
        && (observation.isInherited() || digitalTwin.getTransitionHistory().modifies(observation.getId()))) {
      var refreshed =
          digitalTwin.getKnowledgeGraph().getAsset(observation.getId(), this, Observation.class);
      if (refreshed != null || observation.isInherited()) return refreshed;
    }
    return observation;
  }

  @Override
  public ContextScope withObserver(Observation observer) {
    if (observer != null
        && (observer.getId() <= 0
            || observer.getObservable() == null
            || !observer.getObservable().is(SemanticType.AGENT)))
      throw new IllegalArgumentException("An observer must be a persisted agent");
    var ret = childContext(this);
    ret.observer = observer;
    ret.resolutionConstraints.remove(ResolutionConstraint.Type.Observer);
    ret.resolutionConstraints.remove(ResolutionConstraint.Type.ObserverUrn);
    if (observer != null)
      ret.resolutionConstraints.put(
          ResolutionConstraint.Type.Observer,
          ResolutionConstraint.of(ResolutionConstraint.Type.Observer, observer.getId()));
    return ret;
  }

  protected ClientContextScope childContext(final ClientContextScope parent) {
    var ret = new ClientContextScope(parent);
    ret.copyMessagingSetup(parent);
    return ret;
  }

  @Override
  public ContextScope within(Observation contextObservation) {
    var ret = childContext(this);
    ret.contextObservation = contextObservation;
    // A new non-null within focus replaces relationship endpoints. Null only clears ambient
    // context (used while planning independent substantials) and preserves a paired scope.
    if (contextObservation != null) {
      ret.sourceObservation = null;
      ret.targetObservation = null;
      ret.resolutionConstraints.remove(ResolutionConstraint.Type.UnresolvedSourceObservation);
      ret.resolutionConstraints.remove(ResolutionConstraint.Type.UnresolvedTargetObservation);
    }
    return ret;
  }

  /** Replace the interactive context without nesting it under a previously selected context. */
  public ClientContextScope withCurrentContext(Observation contextObservation) {
    var ret = childContext(this);
    ret.parentScope = getRootContextScope();
    ret.contextObservation = contextObservation;
    return ret;
  }

  @Override
  public Provenance getProvenanceOf(Observation observation) {
    // TODO
    return null;
  }

  @Override
  public void setId(String id) {
    super.setId(id);
    if (this.configuration instanceof ConfigurationImpl configurationImpl) {
      configurationImpl.setId(id);
      configurationImpl.setUrl(Utils.URLs.newURL(runtimeService.getUrl() + "/dt/" + id));
    }
  }

  @Override
  public ContextScope connect(ContextScope remoteContext) {
    return connect(remoteContext, UUID.randomUUID());
  }

  @Override
  public ContextScope connect(ContextScope remoteContext, UUID requestId) {
    return attachComposition(runtimeService, prepareComposition(remoteContext, requestId));
  }

  @Override
  public ContextScope connectAll(java.util.List<? extends ContextScope> peers, UUID requestId) {
    return connectOn(runtimeService, peers, TwinComposition.Mode.SCIENTIFIC, requestId);
  }

  @Override
  public ContextScope connectReadOnly(ContextScope remoteContext, UUID requestId) {
    return connectReadOnlyOn(runtimeService, remoteContext, requestId);
  }

  @Override
  public ContextScope connectOn(RuntimeService coordinator, List<? extends ContextScope> peers,
                                TwinComposition.Mode mode, UUID requestId) {
    if (coordinator == null || mode == null || peers == null || peers.isEmpty()
        || peers.size() >= TwinComposition.MAX_SOURCES)
      throw new IllegalArgumentException("Select a coordinator, mode and one to fifteen peers");
    var left = compositionSource(this);
    var right = compositionPeer(peers.getFirst());
    List<TwinComposition.Source> others = peers.size() == 1 ? List.of()
        : peers.stream().skip(1).map(this::compositionPeer).toList();
    int version = switch (mode) {
      case SCIENTIFIC -> others.isEmpty() ? TwinComposition.VERSION : TwinComposition.MULTI_SOURCE_VERSION;
      case READ_ONLY -> others.isEmpty() ? TwinComposition.READ_ONLY_VERSION : TwinComposition.MULTI_READ_ONLY_VERSION;
    };
    String host = null;
    if (coordinator != runtimeService) {
      host = coordinator.serviceId();
      if (host == null) throw new IllegalArgumentException("Missing coordinator Runtime ID");
    }
    return attachComposition(coordinator, new TwinComposition(version, requestId, left, right, others, host));
  }

  private ContextScope attachComposition(RuntimeService coordinator, TwinComposition request) {
    return request.connect(coordinator,getParentScope(Type.USER,UserScope.class));
  }

  /** Capture the ordered selections for inspection or retry, using the connected handles only. */
  public TwinComposition prepareComposition(ContextScope remoteContext, UUID requestId) {
    return new TwinComposition(
        TwinComposition.VERSION, requestId, compositionSource(this), compositionPeer(remoteContext));
  }

  private TwinComposition.Source compositionPeer(ContextScope remoteContext) {
    var selection = compositionSource(remoteContext);
    var left = getConfiguration().getWorldviewCommitment();
    var right = remoteContext.getConfiguration().getWorldviewCommitment();
    // Independent Resources installations can assign different IDs to the same worldview content.
    // The host still needs accepted semantic content and authority evidence for execution.
    if (left != null && right != null && !left.ontologies().equals(right.ontologies()))
      throw new IllegalArgumentException(
          "The source twins have different committed ontology sources");
    return selection;
  }

  private static TwinComposition.Source compositionSource(ContextScope scope) {
    if (scope == null || scope.isEmpty())
      throw new IllegalArgumentException("Composition requires two attached context scopes");
    var config = scope.getConfiguration();
    if (config == null
        || config.isEmpty()
        || !Objects.equals(config.getId(), scope.getId())
        || config.getServiceId() != null && !config.getServiceId().equals(scope.getHostServiceId()))
      throw new IllegalArgumentException("Composition requires two attached context scopes");
    var twin = scope.getDigitalTwin();
    if (twin == null
        || twin instanceof ClientDigitalTwin peer
            && (peer.isDisposed() || !Objects.equals(peer.getContextId(), scope.getId())))
      throw new IllegalStateException("The source twin has no open connection");
    if (scope.getCurrentTransaction() != null
        || scope.getTransactionId() != null
        || scope.getResolutionCycleBinding() != null
        || scope.getDeploymentAccess() != null
        || scope.getConsequenceCause() != null)
      throw new IllegalStateException(
          "Composition requires a committed source outside an executing request");
    if (scope.getSourceObservation() != null || scope.getTargetObservation() != null)
      throw new UnsupportedOperationException(
          "Composition of relationship-focused scopes is unavailable");
    for (var constraint : scope.getResolutionConstraints()) {
      if (constraint.getType() != ResolutionConstraint.Type.Observer
          && constraint.getType() != ResolutionConstraint.Type.Provenance)
        throw new UnsupportedOperationException(
            "Unsupported composition constraint " + constraint.getType());
    }

    // Keep the scope-token order, including nested within() selections. Reading the stored client
    // focus avoids refreshing a modified observation merely to obtain its durable ID.
    var path = new ArrayDeque<Long>();
    for (var view = scope; view != null; ) {
      var focus =
          view instanceof ClientContextScope client
              ? client.contextObservation
              : view.getContextObservation();
      if (focus == null) break;
      if (!Objects.equals(path.peekFirst(), focus.getId())) path.addFirst(focus.getId());
      view = view.getParentScope() instanceof ContextScope parent ? parent : null;
    }
    return new TwinComposition.Source(
        scope.getHostServiceId(), scope.getId(), List.copyOf(path), scope.getObserverId());
  }

  private CompletableFuture<Observation> submit(Observation observation) {
    var runtime =
        TwinComposition.isProjection(getId()) ? runtimeService : getService(RuntimeService.class);
    var submissionContext = this;
    // substantials are always submitted at root level
    if (SemanticType.isSubstantial(observation.getObservable().getSemantics().getType())
        && contextObservation != null) {
      // keep scenarios and any other config by deriving a new context with ctx = null
      submissionContext = (ClientContextScope) submissionContext.within(null);
    }
    return runtime.submit(
        observation,
        org.integratedmodelling.common.runtime.ObserverSubmissionPolicy.apply(
            submissionContext, getEngine() == null ? null : getEngine().getSettings()));
  }

  @Override
  public Observation.Builder observation(Observable observable) {

    return new ObservationBuilderImpl(observable, this) {
      @Override
      public CompletableFuture<Observation> submit() {
        var observation = build();
        // save a call
        if (observation.getId() > 0 || observation.isEmpty()) {
          return CompletableFuture.completedFuture(observation);
        }
        return ClientContextScope.this.submit(observation);
      }

      @Override
      public Observation register() {
        return runtimeService.register(build(), ClientContextScope.this);
      }
    };
  }

  @Override
  public Provenance getProvenance() {
    return null;
  }

  @Override
  public Report getReport() {
    return null;
  }

  @Override
  public Dataflow getDataflow() {
    return null;
  }

  @Override
  public RuntimeAsset getParentOf(RuntimeAsset observation) {
    if (TwinComposition.isProjection(getId()))
      return digitalTwin
          .getKnowledgeGraph()
          .getLinks(
              observation,
              GraphModel.Relationship.Direction.INCOMING,
              this,
              GraphModel.Relationship.HAS_CHILD)
          .stream()
          .map(KnowledgeGraph.Link::source)
          .findFirst()
          .orElse(null);

    if (observation.getParentId() <= 1000) {
      // switching on long would be so much better
      return observation.getParentId() == RuntimeAsset.CONTEXT_ASSET_ID
          ? RuntimeAsset.CONTEXT_ASSET
          : (observation.getParentId() == RuntimeAsset.PROVENANCE_ASSET_ID
              ? RuntimeAsset.PROVENANCE_ASSET
              : RuntimeAsset.DATAFLOW_ASSET);
    }

    if (observation.getParentId() > 0) {
      return digitalTwin
          .getKnowledgeGraph()
          .getAsset(observation.getParentId(), this, RuntimeAsset.class);
    }

    // this only happens with parentId == -1, which is probably an error. Observations
    // that are being resolved should never be in the client-side KG.
    return digitalTwin
        .getKnowledgeGraph()
        .getLinks(
            observation,
            GraphModel.Relationship.Direction.INCOMING,
            this,
            GraphModel.Relationship.HAS_CHILD)
        .stream()
        .map(KnowledgeGraph.Link::source)
        .findAny()
        .orElse(null);
  }

  @Override
  public Collection<RuntimeAsset> getChildrenOf(RuntimeAsset asset) {

    if (asset instanceof Observation view
        && view.getId() == Observation.QUERY_ID
        && view.getObservable() != null
        && view.getObservable().getSemantics().isCollective()) {
      return new java.util.ArrayList<>(getService(RuntimeService.class).getMembers(view, this));
    }

    return digitalTwin.getKnowledgeGraph().getChildAssets(asset);
  }

  @Override
  public Collection<RuntimeAsset> getOutgoingRelationshipsOf(RuntimeAsset observation) {
    if (TwinComposition.isProjection(getId()))
      return org.integratedmodelling.common.runtime.ProjectionNavigation.relationships(
          this, observation, GraphModel.Relationship.HAS_RELATIONSHIP_SOURCE);
    return digitalTwin
        .getKnowledgeGraph()
        .query(RuntimeAsset.class, this)
        .source(observation)
        .along(GraphModel.Relationship.HAS_RELATIONSHIP_TARGET)
        .run(this);
  }

  @Override
  public Collection<RuntimeAsset> getIncomingRelationshipsOf(RuntimeAsset observation) {
    if (TwinComposition.isProjection(getId()))
      return org.integratedmodelling.common.runtime.ProjectionNavigation.relationships(
          this, observation, GraphModel.Relationship.HAS_RELATIONSHIP_TARGET);
    return digitalTwin
        .getKnowledgeGraph()
        .query(RuntimeAsset.class, this)
        .target(observation)
        .along(GraphModel.Relationship.HAS_RELATIONSHIP_TARGET)
        .run(this);
  }

  @Override
  public List<Observation> getRelationshipParticipants(Observation relationship) {
    if (TwinComposition.isProjection(getId()))
      return org.integratedmodelling.common.runtime.ProjectionNavigation.participants(
          this, relationship);
    return ContextScope.super.getRelationshipParticipants(relationship);
  }

  @Override
  public void close() {
    closePeer();
    var runtime =
        TwinComposition.isProjection(getId()) ? runtimeService : getService(RuntimeService.class);
    if (runtime != null) {
      runtime.releaseContext(this);
    } else {
      throw new KlabInternalErrorException("Context scope: no runtime service available");
    }
  }

  /** Reuse the subscription across independently focused views of the same observation. */
  public AgentImpl connectObservationAgent(long observationId, AgentImpl current) {
    var root = rootContext();
    synchronized (root) {
      if (root.observationPeersClosed) return null;
      var peers = root.observationPeers;
      var previous = peers == null ? null : peers.get(observationId);
      if (previous != null) {
        if (current != null
            && current.isMessagingConnected()
            && previous.getUrn().equals(current.getUrn())) {
          return previous;
        }
        peers.remove(observationId);
        previous.disconnect();
      }
      if (current != null && current.isMessagingConnected() && current.connect(this)) {
        if (root.observationPeers == null) root.observationPeers = new HashMap<>();
        root.observationPeers.put(observationId, current);
      }
    }
    return current;
  }

  /** Release local listeners, messaging and recovery workers without deleting the remote twin. */
  @Override
  public void closePeer() {
    try {
      var root = rootContext();
      synchronized (root) {
        root.observationPeersClosed = true;
        if (root.observationPeers != null) {
          root.observationPeers.values().forEach(AgentImpl::disconnect);
          root.observationPeers = null;
        }
      }
      if (digitalTwin != null) digitalTwin.dispose();
    } finally {
      super.closePeer();
    }
  }

  @Override
  public <T extends Observation> Collection<T> getPerspectives(Observable observable) {
    return org.integratedmodelling.common.runtime.ObservationPerspectives.find(this, observable);
  }

  @Override
  public Observation getObserverOf(Observation observation) {
    return org.integratedmodelling.common.runtime.ObserverProvenance.recover(this, observation)
        .observer();
  }

  //  @Override
  public Collection<Observation> getRootObservations() {
    return getRootContextScope().getObservations();
  }

  @Override
  public ContextScope getRootContextScope() {
    return rootContext();
  }

  private ClientContextScope rootContext() {
    var ret = this;
    while (ret.parentScope instanceof ClientContextScope contextScope) {
      ret = contextScope;
    }
    return ret;
  }

  @Override
  public ContextScope between(Observation source, Observation target) {
    var ret = childContext(this);
    ret.sourceObservation = source;
    ret.targetObservation = target;
    return ret;
  }

  @Override
  public ContextScope withResolutionConstraints(ResolutionConstraint... resolutionConstraints) {

    final var thisScope = this;
    ClientContextScope ret = childContext(this);

    if (resolutionConstraints == null) {
      ret.resolutionConstraints.clear();
    } else {
      var namedObservers =
          java.util.Arrays.stream(resolutionConstraints)
              .filter(java.util.Objects::nonNull)
              .filter(c -> c.getType() == ResolutionConstraint.Type.ObserverUrn && !c.empty())
              .flatMap(c -> c.payload(String.class).stream())
              .distinct()
              .toList();
      if (namedObservers.size() > 1 || namedObservers.stream().anyMatch(String::isBlank))
        throw new IllegalArgumentException("A submission must select one nonblank observer URN");
      for (var constraint : resolutionConstraints) {
        if (constraint == null || constraint.empty()) {
          continue;
        }
        if (constraint.getType() == ResolutionConstraint.Type.UnresolvedContextObservation) {
          ret.contextObservation = constraint.payload(Observation.class).getFirst();
        } else if (constraint.getType() == ResolutionConstraint.Type.ObserverUrn) {
          if (ret.getDigitalTwin() == null)
            throw new IllegalArgumentException("Observer selection requires a knowledge graph");
          var selected =
              ret.getDigitalTwin()
                  .getKnowledgeGraph()
                  .getAsset(namedObservers.getFirst(), ret, Observation.class);
          if (selected == null) throw new IllegalArgumentException("Unknown observer");
          ret = (ClientContextScope) ret.withObserver(selected);
        } else if (constraint.getType() == ResolutionConstraint.Type.Observer) {
          if (!namedObservers.isEmpty()) continue;
          var selected =
              ret.getDigitalTwin()
                  .getKnowledgeGraph()
                  .getAsset(constraint.payload(Long.class).getFirst(), ret, Observation.class);
          if (selected == null) throw new IllegalArgumentException("Unknown observer");
          ret = (ClientContextScope) ret.withObserver(selected);
        } else if (constraint.getType().incremental
            && ret.resolutionConstraints.containsKey(constraint.getType())) {
          ret.resolutionConstraints.put(
              constraint.getType(),
              ret.resolutionConstraints.get(constraint.getType()).merge(constraint));
        } else {
          ret.resolutionConstraints.put(constraint.getType(), constraint);
        }
      }
    }

    var endpoints = ResolutionConstraint.unresolvedRelationshipScope(ret, resolutionConstraints);
    if (endpoints != null) {
      ret.sourceObservation = endpoints.source();
      ret.targetObservation = endpoints.target();
    }
    return ret;
  }

  @Override
  public List<ResolutionConstraint> getResolutionConstraints() {
    return Utils.Collections.promoteToList(this.resolutionConstraints.values());
  }

  @Override
  public <T> T getConstraint(ResolutionConstraint.Type type, T defaultValue) {
    var constraint = resolutionConstraints.get(type);
    if (constraint == null || constraint.size() == 0) {
      return defaultValue;
    }
    return (T) constraint.payload(defaultValue.getClass()).getFirst();
  }

  @Override
  public <T> T getConstraint(ResolutionConstraint.Type type, Class<T> resultClass) {
    var constraint = resolutionConstraints.get(type);
    if (constraint == null || constraint.size() == 0) {
      return null;
    }
    return (T) constraint.payload(resultClass).getFirst();
  }

  @Override
  public <T> List<T> getConstraints(ResolutionConstraint.Type type, Class<T> resultClass) {
    var constraint = resolutionConstraints.get(type);
    if (constraint == null || constraint.size() == 0) {
      return List.of();
    }
    return constraint.payload(resultClass);
  }

  @Override
  public Observation getObservation(Observation observation) {

    var query =
        digitalTwin
            .getKnowledgeGraph()
            .query(Observation.class, this)
            .source(contextObservation == null ? this : contextObservation)
            .along(GraphModel.Relationship.HAS_CHILD);
    if (SemanticType.isEnumerableSubstantial(
        observation.getObservable().getSemantics().getType())) {
      query =
          query.where(
              "urn",
              KnowledgeGraph.Query.Operator.EQUALS,
              ObservationImpl.catalogUrn(getId(), observation.getUrn()));
    } else {
      query =
          query.where(
              "semantics",
              KnowledgeGraph.Query.Operator.EQUALS,
              observation.getObservable().asConcept().getUrn());
    }

    var ret = query.run(this);

    for (var candidate : ret)
      if (ValueOperatorPlan.reusable(observation, candidate))
        return candidate;
    return null;
  }

  @Override
  public List<Observation> getObservations() {
    return digitalTwin
        .getKnowledgeGraph()
        .query(Observation.class, this)
        .source(this)
        .along(GraphModel.Relationship.HAS_CHILD)
        .run(this);
  }

  @Override
  public Data getData(Observation... observations) {
    return null;
  }

  @Override
  public ClientDigitalTwin getDigitalTwin() {
    return this.digitalTwin;
  }

  public synchronized void createDigitalTwin(String id) {
    if (digitalTwin != null) {
      if (id.equals(digitalTwin.getContextId()) && !digitalTwin.isDisposed()) return;
      digitalTwin.dispose();
    }
    this.digitalTwin = new ClientDigitalTwin(this, id);
  }

  @Override
  public DigitalTwin.Transaction getCurrentTransaction() {
    return transaction;
  }

  public String toString() {
    return "[ClientContextScope] "
        + name
        + ": "
        + getId()
        + " ("
        + (isConnected() ? "connected" : "not connected")
        + ")";
  }

  @Override
  public Data.ShardingStrategy getShardingStrategy(Observation observation) {
    return shardingStrategy;
  }

  @Override
  public DigitalTwin.Configuration getConfiguration() {
    return configuration;
  }

  @Override
  public Observation getSourceObservation() {
    return sourceObservation;
  }

  @Override
  public Observation getTargetObservation() {
    return targetObservation;
  }

  @Override
  public String getTransactionId() {
    return transactionId;
  }

  public void resolveDefaultObserver() {

    if (getFederation() != null && getFederation().getId().equals(Federation.LOCAL_FEDERATION_ID)) {
      // TODO
    }
    // TODO
  }

  public void setFromConfiguration(DigitalTwin.Configuration configuration) {
    if (configuration == null
        || configuration.isEmpty()
        || configuration.getId() == null
        || configuration.getId().isBlank()) {
      throw new KlabInternalErrorException(
          "Cannot initialize a client context without a valid runtime configuration");
    }
    // Keep a private authoritative descriptor: derived scopes subsequently share this snapshot.
    this.configuration = DigitalTwin.Configuration.builder(configuration).build();
    if (this.configuration instanceof ConfigurationImpl descriptor) {
      descriptor.setShardingStrategy(configuration.getShardingStrategy());
      if (descriptor.getServiceUrl() == null) descriptor.setServiceUrl(runtimeService.getUrl());
      if (descriptor.getServiceId() == null) descriptor.setServiceId(runtimeService.serviceId());
      if (descriptor.getUrl() == null) {
        descriptor.setUrl(
            Utils.URLs.newURL(descriptor.getServiceUrl() + "/dt/" + descriptor.getId()));
      }
    }
    setId(configuration.getId());
    setEmpty(false);
    this.name = configuration.getName();
    this.shardingStrategy = configuration.getShardingStrategy();
    this.observer = configuration.getObserver();
    resolutionConstraints.remove(ResolutionConstraint.Type.Observer);
    if (observer != null)
      resolutionConstraints.put(
          ResolutionConstraint.Type.Observer,
          ResolutionConstraint.of(ResolutionConstraint.Type.Observer, observer.getId()));
  }
}
