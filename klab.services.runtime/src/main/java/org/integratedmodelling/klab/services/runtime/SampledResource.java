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
    var calls = actuator.getComputation();
    if (calls.isEmpty() || actuator.getObservation() == null
        || !actuator.getObservation().getObservable().is(SemanticType.QUALITY)) return false;
    if (mosaicPipeline(actuator)) return true;
    return actuator.getChildren().isEmpty() && (calls.size() == 1 || planned(actuator))
        && calls.stream().allMatch(c -> CoreFunctor.classify(c) == CoreFunctor.URN_RESOLVER);
  }

  /** The scalar tail consumes the selected cells. Only the leading URN call owns time support. */
  static boolean mosaicPipeline(Actuator actuator) {
    var calls = actuator.getComputation();
    if (calls.size() < 2 || CoreFunctor.classify(calls.getFirst()) != CoreFunctor.URN_RESOLVER
        || !(calls.getFirst().getParameters().get("urns") instanceof java.util.Collection<?> urns)
        || urns.size() < 2) return false;
    for (int i = 1; i < calls.size(); i++) {
      switch (CoreFunctor.classify(calls.get(i))) {
        case EXPRESSION_RESOLVER, CONSTANT_RESOLVER, LUT_RESOLVER -> {}
        case null, default -> { return false; }
      }
    }
    return true;
  }

  static int writerCount(Actuator actuator) {
    return mosaicPipeline(actuator) ? 1 : actuator.getComputation().size();
  }

  static boolean planned(Actuator actuator) {
    int writers = writerCount(actuator);
    for (int i = 0; i < writers; i++)
      if (!(actuator.getData().get(org.integratedmodelling.common.knowledge.ResourceTime.PLAN + i)
          instanceof String)) return false;
    return writers > 0;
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
      if (schedule == null || actuator.getOccurrenceSchedules().size() != actuator.getComputation().size()
          || !actuator.getOccurrenceSchedules().values().stream().allMatch(schedule::equals))
        throw new IllegalArgumentException("Saved sampled resource no longer matches its source and grid");
    } else if (schedule != null) {
      ((ActuatorImpl) actuator).setExecutionRole(Actuator.ExecutionRole.SAMPLED_RESOURCE);
      for (int i = 0; i < actuator.getComputation().size(); i++)
        actuator.getOccurrenceSchedules().put(i, schedule);
    }
  }

  /** The sampled quality owns the schedule. Its implicit process owns the writer claim only. */
  static void stageChange(DigitalTwinImpl.TransactionImpl transaction, ServiceContextScope scope,
      Actuator actuator, Observation quality, Observation bearer) {
    if (!(actuator.getData().get(Actuator.PRODUCING_MODELS_KEY) instanceof List<?> models)
        || models.isEmpty() || models.stream().anyMatch(m -> !(m instanceof String id) || id.isBlank())
        || models.size() > 1 && (!planned(actuator) || models.size() != actuator.getComputation().size())
        || bearer == null)
      throw new IllegalArgumentException("A temporal mosaic needs producing models and a bearer");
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
    for (var model : models)
      transaction.linkProcessInfluence(change, quality, (String) model, Dataflow.SELF_ID);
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
