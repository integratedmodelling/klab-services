/*
 * This file is part of k.LAB.
 *
 * k.LAB is free software: you can redistribute it and/or modify
 * it under the terms of the Affero GNU General Public License as published
 * by the Free Software Foundation, either version 3 of the License,
 * or (at your option) any later version.
 *
 * A copy of the GNU Affero General Public License is distributed in the root
 * directory of the k.LAB distribution (LICENSE.txt). If this cannot be found
 * see <http://www.gnu.org/licenses/>.
 *
 * Copyright (C) 2007-2018 integratedmodelling.org and any authors mentioned
 * in author tags. All rights reserved.
 */
package org.integratedmodelling.klab.api.knowledge.observation;

import java.net.URL;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Histogram;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.geometry.Locator;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationBuilderImpl;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.kim.KlabStatement;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.Notification;

/**
 * The interface Observation, which is the semantic equivalent of an Artifact and represents an
 * observable in the observation graph of a k.LAB context. Once created in a k.LAB session, it can
 * be made reactive by supplementing it with a behavior, which will create an agent accessible
 * through the context scope focused on the observation. Models may bind instantiated observations
 * to actor files that will provide behaviors for their instances (or a subset thereof). Once made
 * reactive, they can interact with each other and the system.
 *
 * <p>The ID of an observation is a positive long for efficiency. If the ID is negative, the
 * observation is unresolved and does not yet exist in the knowledge graph. Apart from an ID of
 * Observation.UNASSIGNED_ID, which is the initial value of an observation that hasn't been
 * registered with a runtime yet, the ID (either negative or positive) is unique within the the
 * scope where it was created.
 *
 * <p>TODO we could just use Observation (abstract) + DirectObservation (rename to Substantial) and
 * State, then everything else is taken care of by the semantics (folder ==
 * getObservable().isCollective()), the DT and its graph.
 *
 * @author ferdinando.villa
 * @version $Id: $Id
 */
public interface Observation extends Knowledge, Artifact, Resolvable, RuntimeAsset {

  /** True when this scope reads the observation from a parent and cannot modify it. */
  default boolean isInherited() { return false; }

  /**
   * The relationship between an observation and its geometry. The default {@link #getGeometry()}
   * reports the OCCUPIES relationship.
   */
  enum GeometryRelationship {
    OCCUPIES(GraphModel.Relationship.HAS_GEOMETRY),
    PERCEIVES(GraphModel.Relationship.PERCEIVES_GEOMETRY),
    OVERSEES(GraphModel.Relationship.OVERSEES_GEOMETRY),
    AFFECTS(GraphModel.Relationship.AFFECTS_GEOMETRY);

    final GraphModel.Relationship relationship;

    /**
     * The relationship between an observation and its geometry that is encoded in the knowledge
     * graph.
     */
    GraphModel.Relationship getRelationship() {
      return relationship;
    }

    GeometryRelationship(GraphModel.Relationship relationship) {
      this.relationship = relationship;
    }
  }

  /**
   * An observation whose ID is -1 has not been registered with a runtime for submission and is
   * always illegal to use.
   */
  long UNASSIGNED_ID = -1;

  /**
   * An observation whose ID is 0 is either a query submitted to the runtime or a query result.
   * Query results are detached views of existing knowledge and are never stored in the knowledge
   * graph. Quality views retain a durable source ID while exposing the requested geometry and
   * observable for mediated reads. Normal quality submissions still use contextual lookup.
   *
   * <p>Collective query results report the observations that contributed knowledge of the requested
   * geometry in metadata. Their geometry may include areas where the contributing collective
   * observations found no substantial instances.
   */
  long QUERY_ID = 0;

  /**
   * Participants supplied when creating a relationship. Directed relationships use source, target
   * order; bonds have no participant order. Durable participants are obtained through {@link
   * ContextScope#getRelationshipParticipants(Observation)}.
   */
  default List<Observation> getParticipants() {
    return List.of();
  }

  /**
   * A builder for creating new observations is only created by a context scope, which communicates
   * with the assigned runtime service. To obtain a builder, get a context scope and call {@link
   * ContextScope#observation(Observable)} on it. The builder does not have a <code>build</code>
   * method but will accept {@link #submit()} (the normal operation to trigger resolution) or {@link
   * #register()} when the submission to the runtime is managed directly through the API.
   */
  interface Builder {

    /** Add a request annotation with the same precedence as an originating k.IM define. */
    Builder withAnnotation(org.integratedmodelling.klab.api.lang.Annotation annotation);

    /** Set the two substantial participants of an individual relationship or bond. */
    Builder between(Observation source, Observation target);

    /**
     * Mandatory for all observations except dependents, which inherit their geometry from their
     * context (which must be defined in the scope that provides the builder). This is equivalent to
     * calling {@link #geometry(Geometry, GeometryRelationship)} with {@link
     * GeometryRelationship#OCCUPIES}.
     *
     * @param geometry
     * @return
     */
    Builder geometry(Geometry geometry);

    /**
     * Specify the geometry along with the relationship it belongs to. Calling this on a non-agent
     * with anything that is not OCCUPIES will make build() fail.
     *
     * @param geometry
     * @param relationship
     * @return
     */
    Builder geometry(Geometry geometry, GeometryRelationship relationship);

    /**
     * If called, the observation built will only resolve through the current content of the
     * knowledge graph, without causing any new resolution. The resulting observation, if not empty,
     * will be the view of the knowledge graph for the passed observable and context, adapted to the
     * requesting geometry. The extents may be different from the requested if source observations
     * exist but do not cover the requested geometry. Coverage should be reported in metadata.
     *
     * @return
     */
    Builder query();

    /**
     * Observation of qualities may come with a scalar value, which must be acceptable for the
     * semantics.
     *
     * @param value
     * @return
     */
    Builder value(Object value);

    /**
     * Mandatory for substantials, causes an illegal state exception on dependents. Use this or the
     * other but not both.
     *
     * @param namespace
     * @param name
     * @return
     */
    Builder identity(String namespace, String name);

    Builder definition(Map<?, ?> definition);

    /**
     * Mandatory for substantials, causes an illegal state exception on dependents. Use this or the
     * other but not both.
     *
     * @param urn
     * @return
     */
    Builder identity(Urn urn);

    /** Set the human-readable name after assigning a stable identity. */
    default Builder displayName(String name) {
      return this;
    }

    /**
     * One metadata entry.
     *
     * @param key
     * @param value
     * @return
     */
    Builder metadata(String key, Object value);

    /**
     * Whole ingestion of metadata object.
     *
     * @param metadata
     * @return
     */
    Builder metadata(Map<String, Object> metadata);

    /**
     * Observable. Null-safe. Used internally and only on a naïve builder: the normal use * of the
     * builder is through submit().
     *
     * @param observable
     * @return
     */
    Builder observable(Observable observable);

    /**
     * Build the unresolved observation. Used internally and only on a naïve builder: the normal use
     * of the builder is through submit().
     *
     * @return
     */
    Observation build();

    /**
     * Submit the observation for resolution. The returned future will complete when the observation
     * is resolved or fails.
     *
     * @return
     */
    CompletableFuture<Observation> submit();

    /**
     * Return an observation that has been registered by the runtime service but not submitted for
     * resolution. Only used when the resolution is managed directly using the {@link
     * org.integratedmodelling.klab.api.services.RuntimeService} API.
     *
     * @return
     */
    Observation register();
  }

  /**
   * In resolved observations, reports adapter and its parameters, if any, plus the service ID where
   * the observation is hosted. Unresolved observations may provide contextualization data if they
   * have been computed already outside the digital twin, so that the resolver can validate the
   * source and compile it.
   */
  interface ContextualizationData {
    /**
     * This is non-null if there is inline content. Must fit the observation's geometry.
     *
     * @return
     */
    Data getData();

    /**
     * The URL of the service where the observation is hosted. Null in non-resolved observations at
     * client side.
     *
     * @return
     */
    URL getServiceUrl();

    /**
     * The service ID where the observation is hosted. Null in non-resolved observations.
     *
     * @return
     */
    String getServiceId();

    /**
     * The ID of the adapter that contextualized the observation, if any.
     *
     * @return
     */
    String getAdapterId();

    /**
     * The parameters for the adapter that contextualized the observation, if any. Parameters
     * prefixed with `resource.` specify more persistent operations to create or update existing
     * resources in specified services.
     *
     * @return
     */
    Parameters<String> getParameters();

    /**
     * The native sharding strategy, if a quality. Calculated from the contextualization strategy on
     * the first contextualization. We need this when reconstructing an existing observation, so we
     * save it in the graph.
     *
     * @return
     */
    Data.ShardingStrategy getNativeShardingStrategy();

    /**
     * If true, we are asking the resolver to persist this contextualization data as a resource and
     * an annotated model that uses it. These will be part of a scenario unique to the running
     * scope, and may be later published to a chosen resources service upon further validation and
     * curation. They will appear in the modeler when tuned to the scope.
     *
     * @return
     */
    boolean isPersistent();
  }

  /**
   * The role played by an observation in a dependency hierarchy. This depends solely on the
   * observable's semantics so it's redundant, but being able to classify it streamlines and
   * clarifies the code and any API use.
   */
  enum Role {
    COLLECTIVE_SUBSTANTIAL,
    INDIVIDUAL_SUBSTANTIAL,
    RELATIONAL,
    DEPENDENT
    // TODO classifications and categorizations
  }

  default RuntimeAsset.Type classify() {
    return RuntimeAsset.Type.OBSERVATION;
  }

  /**
   * A name should never be null, although only substantials have the name as a defining feature.
   * Names do not need to be unique or conform to any syntax rule.
   *
   * @return
   */
  String getName();

  /**
   * Return the observable.
   *
   * @return the observation's observable
   */
  Observable getObservable();

  /**
   * In situations where messaging is unavailable or the scope aren't receiving messages, the
   * observation returning from a {@link
   * org.integratedmodelling.klab.api.services.RuntimeService#submit(Observation, ContextScope)}
   * will contain notifications to inform of whatever exception or warning happened during its
   * resolution or contextualization. If the returning observation is empty, there should be an
   * error notification explaining why.
   *
   * @return
   */
  List<Notification> getNotifications();

  /**
   * Return a view of this observation restricted to the passed locator, which is applied to the
   * scale to obtain a new scale, used as a filter to obtain the view. The result should be able to
   * handle both conformant scaling (e.g. fix one dimension) and non-conformant (i.e. one state maps
   * to multiple ones with irregular extent coverage) in both reading and writing.
   *
   * @param locator
   * @return a rescaled view of this observation
   * @throws IllegalArgumentException if the locator is unsuitable for the observation
   */
  Observation at(Locator locator);

  Observation EMPTY_OBSERVATION =
      new ObservationImpl() {

        @Override
        public boolean isEmpty() {
          return true;
        }
      };

  static Observation empty() {
    return EMPTY_OBSERVATION;
  }

  static Observation empty(Notification notification) {
    var ret = new ObservationImpl();
    ret.setEmpty(true);
    ret.getNotifications().add(notification);
    return ret;
  }

  /**
   * Return a detached representation suitable for service transport. Runtime scale implementations
   * carry local indexes and caches and must never be serialized; geometries and any geometries
   * nested in portable parameter values are reduced to their encoded API representation.
   */
  static Observation forTransport(Observation observation) {
    if (observation == null) {
      return null;
    }
    var ret = new ObservationImpl();
    ret.setObservable(observation.getObservable());
    // Participant references must retain transaction-local IDs across service transport, without
    // recursively serializing the participant's own relationships.
    ret.setParticipants(
        observation.getParticipants().stream()
            .map(
                participant -> {
                  var reference = new ObservationImpl();
                  reference.setId(participant.getId());
                  reference.setUrn(participant.getUrn());
                  reference.setObservable(participant.getObservable());
                  return (Observation) reference;
                })
            .toList());
    ret.mergeAnnotations(observation);
    ret.setGeometry(Geometry.forTransport(observation.getGeometry()));
    if (observation.getObservable() != null && observation.getObservable().is(SemanticType.AGENT)) {
      ret.setPerceivedGeometry(
          Geometry.forTransport(observation.geometry(GeometryRelationship.PERCEIVES)));
    }
    var metadata = org.integratedmodelling.klab.api.data.Metadata.create();
    observation
        .getMetadata()
        .forEach((key, value) -> metadata.put(key, Geometry.valueForTransport(value)));
    ret.setMetadata(metadata);
    ret.setId(observation.getId());
    ret.setInherited(observation.isInherited());
    ret.setUrn(observation.getUrn());
    ret.setValue(Geometry.valueForTransport(observation.getValue()));
    var histograms = new java.util.TreeMap<Long, Histogram>();
    observation
        .getHistograms()
        .forEach((time, histogram) -> histograms.put(time, Histogram.forTransport(histogram)));
    ret.setHistograms(histograms);
    ret.setName(observation.getName());
    ret.setResolvedCoverage(observation.getResolvedCoverage());
    ret.setEventTimestamps(new java.util.ArrayList<>(observation.getEventTimestamps()));
    if (observation.getContextualizationData() != null) {
      var source = observation.getContextualizationData();
      var contextualization = new ObservationImpl.ContextualizationDataImpl();
      contextualization.setData(source.getData());
      contextualization.setServiceUrl(source.getServiceUrl());
      contextualization.setServiceId(source.getServiceId());
      contextualization.setAdapterId(source.getAdapterId());
      var parameters = Parameters.<String>create();
      source
          .getParameters()
          .forEach((key, value) -> parameters.put(key, Geometry.valueForTransport(value)));
      contextualization.setParameters(parameters);
      contextualization.setNativeShardingStrategy(source.getNativeShardingStrategy());
      contextualization.setPersistent(source.isPersistent());
      ret.setContextualizationData(contextualization);
    }
    ret.setNotifications(new java.util.ArrayList<>(observation.getNotifications()));
    ret.setTransientId(observation.getTransientId());
    ret.setParentId(observation.getParentId());
    ret.setChildrenCount(observation.getChildrenCount());
    ret.setParentTransientId(observation.getParentTransientId());
    if (observation instanceof ObservationImpl observationImpl) {
      ret.setEmpty(observationImpl.isEmpty());
      ret.setSubstantialQuality(observationImpl.isSubstantialQuality());
    }
    return ret;
  }

  Object getValue();

  /**
   * Durable histogram snapshots for quality observations, keyed by the start timestamp of each
   * temporal slice. Initialization and timeless observations use timestamp 0. Implementations must
   * expose serialized {@link org.integratedmodelling.klab.api.data.impl.HistogramImpl} values, not
   * backend-specific live histograms.
   *
   * @return the available temporal histogram snapshots, or an empty map
   */
  default Map<Long, Histogram> getHistograms() {
    return Map.of();
  }

  /**
   * The observation records the timestamps of last update due to any event that required its
   * contextualization. Substantials and their qualities have an initial 0 value to represent the
   * "past" - that's because substantials exists besides simulated time, so that their first state
   * (computed when the INITIALIZATION event is received) is represented by the period 0-(beginning
   * re: time in geometry of context observation). If this is empty the observation hasn't been
   * resolved yet.
   *
   * @return
   */
  List<Long> getEventTimestamps();

  /**
   * In resolved observations, reports adapter and its parameters, if any, plus the service ID where
   * the observation is hosted. Unresolved observations may provide contextualization data if they
   * have been computed already outside the digital twin. If an observation with contextualization
   * data is submitted, the resolver is obliged to validate the source and compile it.
   *
   * @return contextualization data or null. If the observation comes from a service, this is never
   *     null.
   */
  ContextualizationData getContextualizationData();

  /**
   * After resolution, this will report the 0-1 coverage resolved. Before resolution this will be 0.
   *
   * @return
   */
  double getResolvedCoverage();

  /**
   * Observations of agents can have additional geometries that they perceive, oversee or affect.
   * This method returns the geometry associated with the given relationship. The default
   * #getGeometry() reports the OCCUPIES relationship. Calling this with any other relationship on a
   * non-agent is an error. Otherwise, it will return null or a valid geometry.
   *
   * <p>PERCEIVES is a transported snapshot of the graph's perceived geometry. Successful perception
   * updates invalidate graph caches and notify clients; callers should use the current scope's
   * observer rather than retaining an older observation snapshot. A missing perceived geometry is
   * null and must not fall back to OCCUPIES. OVERSEES and AFFECTS remain unimplemented.
   *
   * @param relationship
   * @return
   */
  Geometry geometry(GeometryRelationship relationship);

  /**
   * A trivial builder that does not support submission or registration and exposes a {@link
   * #make()} method to produce an unregistered observation. Only to be used when the service API is
   * used directly. Normal use is to create observations with {@link
   * ContextScope#observation(Observable)} and submit through that builder.
   */
  class NaiveBuilder extends ObservationBuilderImpl {

    NaiveBuilder(ContextScope scope) {
      super((Observable) null, scope);
    }

    public NaiveBuilder(Observable observable, ContextScope contextScope) {
      super(observable, contextScope);
    }

    public NaiveBuilder(Map<?, ?> definition, ContextScope contextScope) {
      super(definition, contextScope);
    }

    public NaiveBuilder(Data data, ContextScope scope) {
      super(data, scope);
    }

    public NaiveBuilder(KlabStatement observable, ContextScope contextScope) {
      super(observable, contextScope);
    }

    public Observation make() {
      return build();
    }

    @Override
    public CompletableFuture<Observation> submit() {
      throw new KlabIllegalStateException("The naive builder cannot submit observations.");
    }

    @Override
    public Observation register() {
      throw new KlabIllegalStateException("The naive builder cannot register observations.");
    }
  }

  static Builder builder(ContextScope scope) {
    return new NaiveBuilder(scope);
  }

  static Role classifyRole(Observation observation) {

    // TODO check classifications and categorizations
    if (observation.getObservable().is(SemanticType.QUALITY)
        || observation.getObservable().is(SemanticType.PROCESS)) {
      return Role.DEPENDENT;
    } else if (observation.getObservable().getSemantics().isCollective()) {
      // Connection producers are collectives hosted in cohorts, like object producers.
      return Role.COLLECTIVE_SUBSTANTIAL;
    } else if (observation.getObservable().is(SemanticType.RELATIONSHIP)) {
      return Role.RELATIONAL;
    }
    return Role.INDIVIDUAL_SUBSTANTIAL;
  }
}
