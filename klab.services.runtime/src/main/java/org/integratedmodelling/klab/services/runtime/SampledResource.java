package org.integratedmodelling.klab.services.runtime;

import java.util.List;
import java.util.Map;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.digitaltwin.OccurrenceSchedule;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.integratedmodelling.klab.api.lang.UnarySemanticOperator;
import org.integratedmodelling.klab.api.services.RuntimeService.CoreFunctor;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.runtime.storage.TemporalHistory;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;

/** Bind a dated raster or a sequence of resource snapshots to the observation grid. */
final class SampledResource {
  private SampledResource() {}

  static boolean directQuality(Actuator actuator) {
    return actuator.getComputation().size() == 1
        && CoreFunctor.classify(actuator.getComputation().getFirst()) == CoreFunctor.URN_RESOLVER
        && actuator.getChildren().isEmpty()
        && actuator.getObservation() != null
        && actuator.getObservation().getObservable().is(SemanticType.QUALITY);
  }

  private static boolean datedRaster(Resource resource) {
    return resource != null && "stac".equals(resource.getAdapterType())
        && resource.getType() == Artifact.Type.NUMBER && resource.getGeometry() != null
        && resource.getGeometry().dimension(Geometry.Dimension.Type.TIME) != null;
  }

  static List<String> outputPorts(Resource resource, Observation observation) {
    return datedRaster(resource)
            && Boolean.TRUE.equals(observation.getMetadata().get(TemporalHistory.EPHEMERAL))
        ? List.of(Dataflow.SELF_ID) : List.of();
  }

  static void configure(Actuator actuator, Resource resource) {
    configure(actuator, datedRaster(resource));
  }

  static void configure(Actuator actuator, boolean dated) {
    var role = actuator.getExecutionRole();
    if (role != Actuator.ExecutionRole.INITIALIZATION && role != Actuator.ExecutionRole.SAMPLED_RESOURCE)
      return;
    var schedule = dated && directQuality(actuator)
        ? schedule(actuator.getObservation().getGeometry()) : null;
    if (role == Actuator.ExecutionRole.SAMPLED_RESOURCE) {
      if (schedule == null || !Map.of(0, schedule).equals(actuator.getOccurrenceSchedules()))
        throw new IllegalArgumentException("Saved sampled resource no longer matches its source and grid");
    } else if (schedule != null) {
      ((ActuatorImpl) actuator).setExecutionRole(Actuator.ExecutionRole.SAMPLED_RESOURCE);
      actuator.getOccurrenceSchedules().put(0, schedule);
    }
  }

  /** The sampled quality owns the schedule. Its implicit process owns the writer claim only. */
  static void stageChange(DigitalTwinImpl.TransactionImpl transaction, ServiceContextScope scope,
      Actuator actuator, Observation quality, Observation bearer) {
    if (!(actuator.getData().get(Actuator.PRODUCING_MODELS_KEY) instanceof List<?> models)
        || models.size() != 1 || !(models.getFirst() instanceof String model)
        || model.isBlank() || bearer == null)
      throw new IllegalArgumentException("A temporal mosaic needs one producing model and a bearer");
    var meaning = quality.getObservable().builder(scope).as(UnarySemanticOperator.CHANGE).buildObservable();
    if (meaning == null || !meaning.is(SemanticType.CHANGE))
      throw new IllegalArgumentException("Cannot infer change in " + quality.getObservable().getUrn());
    var change = new ObservationImpl();
    change.setId(scope.getNextObservationId());
    change.setObservable(meaning);
    change.setName(meaning.getName());
    change.setGeometry(quality.getGeometry());
    change.setParentId(bearer.getId());
    change.setResolvedCoverage(quality.getResolvedCoverage());
    transaction.add(change);
    transaction.recordObservationCreation(change, scope.getObserver());
    transaction.link(bearer, change, GraphModel.Relationship.HAS_CHILD);
    transaction.link(transaction.getActivity(), change, GraphModel.Relationship.RESOLVED);
    transaction.linkProcessInfluence(change, quality, model, Dataflow.SELF_ID);
  }

  private static OccurrenceSchedule schedule(Geometry geometry) {
    var time = GeometryRepository.INSTANCE.scale(geometry).getTime();
    if (time == null || time.getTimeType() != Time.Type.GRID
        || time.getStart() == null || time.getEnd() == null) return null;
    var schedule = OccurrenceSchedule.fromGeometry(time, OccurrenceSchedule.Source.CONTEXT_GEOMETRY);
    var cadence = new OccurrenceSchedule.Cadence(schedule.step(), schedule.unit());
    return cadence.advance(time.getStart().getMilliseconds()) < time.getEnd().getMilliseconds()
        ? schedule : null;
  }
}
