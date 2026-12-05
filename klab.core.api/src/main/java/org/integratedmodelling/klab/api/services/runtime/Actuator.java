/*
 * This file is part of k.LAB.
 *
 * k.LAB is free software: you can redistribute it and/or modify it under the terms of
 * the Affero
 * GNU General Public License as published by the Free Software Foundation, either
 * version 3 of the
 * License, or (at your option) any later version.
 *
 * A copy of the GNU Affero General Public License is distributed in the root directory
 *  of the k.LAB
 * distribution (LICENSE.txt). If this cannot be found see <http://www.gnu.org/licenses/>.
 *
 * Copyright (C) 2007-2018 integratedmodelling.org and any authors mentioned in author
 * tags. All
 * rights reserved.
 */
package org.integratedmodelling.klab.api.services.runtime;

import java.io.Serializable;
import java.util.List;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.services.ResourcesService;

/**
 * Actuators are the computable dataflow elements. They compute observations or describe explicit
 * semantic updates to existing members, without creating a result observation. Within an actuator,
 * the individual runtime operations are represented by k.LAB {@link ServiceCall}s that serve as
 * entry points into the runtime, and derived from {@link Contextualizable} in k.LAB models. Before
 * computing an actuator, the runtime must ensure that all the components serving the needed service
 * calls are available, authorized and loaded, interacting appropriately with the {@link
 * ResourcesService}s in the scope. An actuator with no computation is just responsible for creating
 * its observation, and only non-dependent observables; "substantials" have the ability to just
 * "acknowledge" the observation without providing a computation strategy.
 *
 * <p>Actuators may be references, corresponding to "input ports" in other workflow systems and used
 * only to establish the chain of computation, and they must be computed before they are referenced.
 * In a k.LAB dataflow, references are always resolved and in their k.DL serialization the original
 * actuator will always be serialized before any references to it is inserted. Within an actuator
 * that creates instances, the "resolve" actuators are chosen to "explain" each instance, and they
 * may appear in multiple implementations linked to specific portions of the covered scale.
 *
 * <p>In a dataflow, the ID returned by {@link #getId()} becomes the base for the ID of the
 * observation(s) that it handles. If the observation is of a dependent the ID may be the same or
 * derived through a known transformation; otherwise instances of an instantiator will use it as a
 * base for the ID, adding a progressive counter. The ID is not unique as the ID of a reference
 * actuator must be the same of its referenced one, but it uniquely identifies an observable and its
 * observation. Observations must be able to trace their way back to the actuator and the other way
 * around, without actually storing the objects, to allow the dataflow to grow incrementally with
 * successive queries and a coherent provenance graph to be maintained.
 *
 * @author ferdinando.villa
 */
public interface Actuator extends Serializable, RuntimeAsset {

  /** Model-declared optional Java input aliases, indexed by computation within this actuator. */
  String OPTIONAL_INPUTS_KEY = "klab.contextualizer.optionalInputs.";
  /** Intrinsic, execution-checked satisfaction; an empty classifier model is not this operation. */
  String CLASSIFICATION_CHECK_ONLY = "klab.classification.check-only";
  /** Read-only native cohort query, refreshed after its classification dependency completes. */
  String COMPLETE_COHORT_REFERENCE = "klab.classification.cohort-reference";
  String COMPLETE_COHORT_OPERATION = "klab.classification.cohort-operation";

  /** Ordered model contributions, including empty models; blank marks unknown identity. Not a reuse lease. */
  String PRODUCING_MODELS_KEY = "im:producing-models";

  default List<ClassifierDependencyPlan> getClassifierDependencies() { return List.of(); }
  /** An unresolved virtual cohort input, expanded inside the enclosing native transaction before
   * eager compilation. Its placeholder is never a durable observation or a new producer. */
  default Dataflow getCollectiveSelectionDependency() { return null; }
  /** Separate typed ports: never coerced to scalar Observation dependencies. */
  default java.util.Map<String,MemberQualityInputPlan> getMemberQualityInputs() { return java.util.Map.of(); }

  enum ExecutionRole { INITIALIZATION, PROCESS, EVENT_INSTANTIATOR, EVENT, SAMPLED_RESOURCE }

  default ExecutionRole getExecutionRole() { return ExecutionRole.INITIALIZATION; }

  /** Effective model schedules keyed by computation index, like computation constraints. */
  default java.util.Map<Integer, org.integratedmodelling.klab.api.digitaltwin.OccurrenceSchedule>
      getOccurrenceSchedules() { return java.util.Map.of(); }

  enum Type {
    /** Execute a semantic update; has no result observation or observation ID. */
    UPDATE,
    /** Resolve an existing observation identified by the same ID of this actuator */
    RESOLVE,
    /**
     * Resolve an observation that should be created in the runtime if it is not present. This is
     * relevant when the dataflow is executed from a stored serialized form.
     */
    OBSERVE,
    /**
     * The actuator merely references an observation that is handled by another observation and has
     * been contextualized when this actuator is encountered.
     */
    REFERENCE
  }

  default RuntimeAsset.Type classify() {
    return RuntimeAsset.Type.ACTUATOR;
  }

  /**
   * For observation-producing nodes the ID is that of the observation. UPDATE nodes have ID zero
   * and are identified within the plan by their transient ID. The observation ID is specific to the
   * DT and shouldn't be propagated to the serialized form.
   *
   * @return the observation's ID.
   */
  long getId();

  /**
   * Used to discriminate observations as k.LAB-build vs. user-provided when compiling the actuator
   * into a persistent serializable form.
   *
   * @return
   */
  Actuator.Type getActuatorType();

  /**
   * All actuators have a name that corresponds 1-to-1 to the semantics it was created to resolve
   * (observable reference name). The only case for duplication of the same name is when a direct
   * observation is made as instantiation (with type <code>object</code>) and later, inside the
   * instantiating actuator, as resolution (with type <code>void</code>). References may provide a
   * different name (alias) for the same actuator.
   *
   * @return the name
   */
  String getName();

  /**
   * Each actuator can bring with itself arbitrary data that can be referenced by ID in the
   * computations downstream. This includes observations, geometries, internal or user-modifiable
   * parameters with values or defaults for the service calls harvested from the models, as well as
   * contextualized classifications and lookup tables defined in models and needed for computation.
   *
   * @return
   */
  Parameters<String> getData();

  /** Producing-model lexical constraints keyed by zero-based computation index. These travel with
   * the contextual plan so instantiated members can resolve in their instantiator's namespace.
   * An absent entry inherits the execution scope. Keep indices aligned when editing computation.
   */
  java.util.Map<Integer, java.util.List<org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint>>
      getComputationConstraints();

  /**
   * Each actuator reports the artifact type of the observation it produces. Pure resolvers (e.g.
   * the resolver for an object) are de facto void, but report the special RESOLVE type; VOID
   * actuators resolve views or predicates. Actuators whose type defines an occurrent are not run at
   * initialization but are just called upon to schedule temporal actions.
   *
   * @return
   */
  Artifact.Type getType();

  /**
   * Actuators carry the observation they explain; null for UPDATE nodes.
   *
   * @return
   */
  Observation getObservation();

  /** Explicit operation semantics, distinct from the semantics of affected members. */
  Observable getOperationObservable();

  /** Original model dependency that triggered this operation, or null for other requests.
   * Only its optional flag permits an empty classifier result; strategy targets do not confer it. */
  Observable getModelDependency();

  org.integratedmodelling.klab.api.knowledge.Contextualization getContextualization();

  enum Effect {
    OBSERVATION,
    SEMANTIC_UPDATE
  }

  Effect getEffect();

  /**
   * Inputs evaluated before this node. Members are deduplicated by observation identity, across all
   * listed cohort producers; cohort support is not classification completion.
   */
  interface TargetBinding extends Serializable {
    enum Kind {
      COHORT_MEMBERS,
      OBSERVATION
    }

    Kind getKind();

    List<String> getSources();

    Observation getTarget();
  }

  List<TargetBinding> getTargetBindings();

  /** Requested operation support. Resolved cohort coverage does not imply that an update ran. */
  Geometry getRequestedSupport();

  /**
   * Return all child actuators in order of declaration in the dataflow. This may not correspond to
   * the order of contextualization, which is computed by the runtime, although it is expected that
   * child actuators at the same level without mutual dependencies have a non-random order that
   * should be honored by serial runtimes.
   *
   * <p>In a runtime context, the child list may contain actuators that serve as inputs, outputs,
   * references, filters, and other dataflows from deferred resolutions.
   *
   * @return all the internal actuators in order of declaration.
   */
  List<Actuator> getChildren();

  /**
   * Return the list of all computations in this actuator, or an empty list. If the actuator is a
   * reference, the list should be empty: any mediations are part of the referencing actuator's
   * computations.
   *
   * @return all computations. Never null, possibly empty.
   */
  List<ServiceCall> getComputation();

  /**
   * The URN of the observation strategy that produced this actuator, if any. Only used for
   * provenance compilation.
   *
   * @return
   */
  String getStrategyUrn();

  default DependencyFamily.Binding getDependencyFamilyBinding() { return null; }
  default java.util.List<DependencyFamily> getDependencyFamilies() { return java.util.List.of(); }

  default org.integratedmodelling.klab.api.knowledge.SingularContextBinding getContextBinding() { return null; }

  /**
   * The actuator's geometry is a merge of the native coverage of all models downstream of the
   * actuator. Dealing with different coverages within a model is the responsibility of the runtime.
   * A null or empty coverage returned here means universal coverage, as no actuators are output by
   * a resolution that does not succeed.
   *
   * @return the merged coverage of all models in or below this actuator.
   */
  Geometry getCoverage();

  /**
   * For non-quality actuators, this will normally be null (that may change in the future). For
   * quality observation, this <em>may</em> be non-null if the resolved model or any of its
   * antecedents have annotations that mandate a specific distribution strategy. Those will need to
   * be negotiated in the runtime with the needs of any adapters and/or contextualizers involved,
   * ideally overriding them if possible, and causing a warning at model validation or dataflow
   * compilation if not.
   *
   * @return the distribution strategy from the resolved model, or null if none is specified.
   */
  Data.ShardingStrategy getShardingStrategy();

  /**
   * The set of annotations is harvested from the language specifications starting at the
   * observable, then the model, then the namespace and so on. Annotations that are more specific
   * for the observation override the outer ones; they may specify visualization options (e.g.
   * colors or colormaps), computation options (e.g. integration methods, parallelism or desired
   * filling curve), interactive parameterization and defaults for expressions, etc.
   *
   * @return all annotations that influence the target observation
   */
  List<Annotation> getAnnotations();
}
