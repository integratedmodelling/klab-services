package org.integratedmodelling.klab.data;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.runtime.storage.NumericResourceBuffer;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.runtime.Notification;

public class WrappingDataBuilder extends ScannerAdapter implements Data.Builder {

  private final Data data;
  private final Observation observation;
  private final ContextScope scope;
  private final String adapterId;
  private final Scheduler.Event event;
  private final Storage.Scanner scanner;
  private final List<Notification> notifications = new ArrayList<>();
  private final Urn identity;

  public WrappingDataBuilder(
      Data data,
      Observation observation,
      Scheduler.Event event,
      Storage.Scanner scanner,
      String adapterId,
      ContextScope scope) {
    this.data = data;
    this.observation = observation;
    this.scope = scope;
    this.adapterId = adapterId;
    this.event = event;
    this.scanner = scanner;
    notifications.addAll(data.notifications());
    if (data.empty() && notifications.stream().noneMatch(n -> n.getLevel().severity >= Notification.Level.Error.severity))
      notifications.add(Notification.error("Resource returned empty data"));
    this.identity = data.identity();
  }

  @Override
  public Data.Builder notification(Notification notification) {
    notifications.add(notification);
    return this;
  }

  @Override
  public List<Data.Builder> getObjects() {
    var ret = new ArrayList<Data.Builder>();
    var children = data.children();
    if (children.isEmpty()) return ret;
    var reasoner = scope.getService(Reasoner.class);
    // All children of a single response use the same caller and Reasoner generation.
    var meanings = new java.util.HashMap<String, org.integratedmodelling.klab.api.knowledge.Observable>();
    for (var child : children) {
      var observable = meanings.computeIfAbsent(child.semantics(), reasoner::resolveObservable);
      var predicates = child.objectPredicates();
      var observationBuilder = predicates.isEmpty() ? scope.observation(observable)
          : new Observation.NaiveBuilder(observable, scope);
      observationBuilder.geometry(child.geometry()).identity(child.identity()).metadata(child.metadata());
      observationBuilder.displayName(child.name());
      var sourceId = child.metadata().get("im:relationship-source-id");
      var targetId = child.metadata().get("im:relationship-target-id");
      if (sourceId != null || targetId != null) {
        if (sourceId == null || targetId == null)
          throw new IllegalArgumentException("A remote relationship must supply both participant IDs");
        var source = scope.getObservation(Long.parseLong(sourceId.toString()));
        var target = scope.getObservation(Long.parseLong(targetId.toString()));
        if (source == null || target == null)
          throw new IllegalArgumentException("Unknown remote relationship participant");
        observationBuilder.between(source, target);
      }
      var observation = predicates.isEmpty() ? observationBuilder.register()
          : ((Observation.NaiveBuilder) observationBuilder).make();
      observation.getMetadata().remove("im:relationship-source-id");
      observation.getMetadata().remove("im:relationship-target-id");
      if (observation.getContextualizationData()
          instanceof ObservationImpl.ContextualizationDataImpl contextualizationData) {
        contextualizationData.setAdapterId(adapterId);
        // TODO may need more
      }

      ret.add(new WrappingDataBuilder(child, observation, event, null, adapterId, scope));
    }

    return ret;
  }

  @Override
  public List<String> getObjectPredicates() {
    return data.objectPredicates();
  }

  //  @Override
  //  public Data.Builder adapter(String adapterId) {
  //    return this;
  //  }

  @Override
  public Data.Builder identity(String namespace, String id) {
    return this;
  }

  @Override
  public Data.Builder metadata(String key, Object value) {
    observation.getMetadata().put(key, value);
    return this;
  }

  @Override
  public Data.Builder state(String outputId) {
    // TODO DIOCAN
    return null;
  }

  @Override
  public Data.Builder object(String name, Observable observable, Geometry geometry, Urn identity) {
    throw new KlabIllegalStateException("Operation not admitted on a wrapping data builder.");
  }

  //  @Override
  //  public <T extends Storage.Scanner> T scanner(Class<T> scannerClass) {
  //    // NO DIOCAN
  //    return adapt(scanner, scannerClass);
  //  }
  //
  //  @Override
  //  public <T extends Storage.Scanner> T scanner(String identifier, Class<T> scannerClass) {
  //    // NO HOSTIA
  //    return null;
  //  }

  @Override
  public Observation getObservation() {
    return observation;
  }

  @Override
  public Collection<Notification> getNotifications() {
    return this.notifications;
  }

  public Data.Builder fillShards() {
    if (notifications.stream().noneMatch(n -> n.getLevel().severity >= Notification.Level.Error.severity)) {
      if (scanner != null) NumericResourceBuffer.copyTo(data, scanner,
          data instanceof org.integratedmodelling.common.data.QualityData ? observation.getObservable() : null, scope);
      else if (data.hasStates()) throw new IllegalStateException("Resource has no writable destination");
    }
    return this;
  }
}
