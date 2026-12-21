package org.integratedmodelling.klab.data;

import java.util.*;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.Notification;

/** The builder to use when the digital twin is available locally. */
public class DirectDataBuilder extends ScannerAdapter implements Data.Builder {

  //  private final Map<String, Storage.Scanner> scanners = new HashMap<>();
  private final ContextScope scope;
  private final String name;
  private final Data inputData;
  private final Observation observation;
  private List<Data.Builder> objects = new ArrayList<>();
  private final List<Notification> notifications;
  private final List<Observation> cessations;
  private final Map<String, Object> activityMetadata;
  private Urn identity;
  private List<String> objectPredicates = List.of();

  public DirectDataBuilder(
      String name,
      Data inputData,
      Observation observation,
      ContextScope contextScope,
      Urn identity) {
    this(name, inputData, observation, contextScope, identity, false);
  }

  public DirectDataBuilder(
      String name, Data inputData, Observation observation, ContextScope contextScope, Urn identity,
      boolean reportActivityMetadata) {
    this(
        name, inputData, observation, contextScope, identity, new ArrayList<>(), new ArrayList<>(),
        reportActivityMetadata ? new LinkedHashMap<>() : null);
  }

  private DirectDataBuilder(
      String name,
      Data inputData,
      Observation observation,
      ContextScope contextScope,
      Urn identity,
      List<Observation> cessations,
      List<Notification> notifications,
      Map<String, Object> activityMetadata) {
    this.cessations = cessations;
    this.notifications = notifications;
    this.activityMetadata = activityMetadata;
    this.scope = contextScope;
    this.name = name;
    this.inputData = inputData;
    this.observation = observation;
    this.identity = identity;
  }

  private DirectDataBuilder(DirectDataBuilder other) {
    this.cessations = other.cessations;
    this.notifications = other.notifications;
    this.activityMetadata = other.activityMetadata;
    this.scope = other.scope;
    this.name = other.name;
    this.inputData = other.inputData;
    this.observation = other.observation;
    this.identity = other.identity;
    //    this.scanners.putAll(other.scanners);
  }

  @Override
  public Data.Builder notification(Notification notification) {
    this.notifications.add(notification);
    return this;
  }

  @Override
  public List<Data.Builder> getObjects() {
    return objects;
  }

  @Override
  public Data.Builder cease(Observation target) {
    if (target == null
        || target.getId() <= 0
        || target.isEmpty()
        || target.getObservable() == null
        || target.getObservable().getSemantics() == null
        || target.getObservable().getSemantics().isCollective()
        || target
            .getObservable()
            .is(org.integratedmodelling.klab.api.knowledge.SemanticType.CONFIGURATION)
        || !(target
                .getObservable()
                .is(org.integratedmodelling.klab.api.knowledge.SemanticType.SUBJECT)
            || target
                .getObservable()
                .is(org.integratedmodelling.klab.api.knowledge.SemanticType.AGENT)))
      throw new IllegalArgumentException(
          "Cessation requires an existing singular Subject or Agent");
    // Preserve the exact supplied handle. Resolving a DTO by ID here would invent authority.
    synchronized (cessations) {
      if (cessations.stream().noneMatch(existing -> existing == target)) cessations.add(target);
    }
    return this;
  }

  @Override
  public List<Observation> getCessations() {
    synchronized (cessations) {
      return List.copyOf(cessations);
    }
  }

  @Override
  public Data.Builder identity(String namespace, String id) {
    this.identity = Urn.of(namespace + ":" + id);
    return this;
  }

  //  @Override
  //  public Data.Builder adapter(String adapterId) {
  //    return this;
  //  }

  @Override
  public Data.Builder metadata(String key, Object value) {
    observation.getMetadata().put(key, value);
    return this;
  }

  @Override
  public Data.Builder activityMetadata(String key, Object value) {
    if (activityMetadata == null) return Data.Builder.super.activityMetadata(key, value);
    if (key == null || key.isBlank() || value == null)
      throw new IllegalArgumentException("Activity metadata requires a nonblank key and value");
    var previous = activityMetadata.putIfAbsent(key, value);
    if (previous != null && !previous.equals(value))
      throw new IllegalArgumentException("Conflicting activity metadata for " + key);
    return this;
  }

  public Map<String, Object> getActivityMetadata() {
    return activityMetadata == null || activityMetadata.isEmpty() ? Map.of()
        : Map.copyOf(activityMetadata);
  }

  @Override
  public Data.Builder state(String observableKey) {
    var ret = new DirectDataBuilder(this);
    // TODO find the observation and substitute it
    // TODO change the "self" scanner to the one from the observation and put the master obs in with
    //  its name
    return this;
  }

  @Override
  public Data.Builder object(String name, Observable observable, Geometry geometry, Urn identity) {
    return object(name, observable, geometry, identity, List.of());
  }

  @Override
  public Data.Builder object(String name, Observable observable, Geometry geometry, Urn identity,
      Collection<String> predicateUrns) {
    return individual(name, observable, geometry, identity, predicateUrns, null, null);
  }

  private Data.Builder individual(String name, Observable observable, Geometry geometry, Urn identity,
      Collection<String> predicateUrns, Observation source, Observation target) {
    var predicates = Data.canonicalObjectPredicates(predicateUrns);
    // Registration can return an existing cohort member. Keep a source-qualified emission
    // private until Runtime has checked its declaration and can register its actual meaning.
    var observationBuilder = predicates.isEmpty() ? scope.observation(observable)
        : new Observation.NaiveBuilder(observable, scope);
    observationBuilder.geometry(geometry).identity(identity);
    observationBuilder.displayName(name);
    if (source != null) observationBuilder.between(source, target);
    var observation = predicates.isEmpty() ? observationBuilder.register()
        : ((Observation.NaiveBuilder) observationBuilder).make();
    var builder =
        new DirectDataBuilder(
            name, null, observation, scope, identity, cessations, notifications, activityMetadata);
    builder.objectPredicates = predicates;
    objects.add(builder);
    return builder;
  }

  @Override
  public List<String> getObjectPredicates() {
    return objectPredicates;
  }

  //  @Override
  //  public <T extends Storage.Scanner> T scanner(Class<T> scannerClass) {
  //    return adapt(scanners.get(Dataflow.SELF_ID), scannerClass);
  //  }
  //
  //  @Override
  //  public <T extends Storage.Scanner> T scanner(String identifier, Class<T> scannerClass) {
  //    return adapt(scanners.get(identifier), scannerClass);
  //  }

  @Override
  public Observation getObservation() {
    return observation;
  }

  @Override
  public Data.Builder relationship(
      String name,
      Observable observable,
      Geometry geometry,
      Urn identity,
      Observation source,
      Observation target) {
    return relationship(name, observable, geometry, identity, source, target, List.of());
  }

  @Override
  public Data.Builder relationship(String name, Observable observable, Geometry geometry, Urn identity,
      Observation source, Observation target, Collection<String> predicateUrns) {
    return individual(name, observable, geometry, identity, predicateUrns,
        java.util.Objects.requireNonNull(source, "Missing relationship source"),
        java.util.Objects.requireNonNull(target, "Missing relationship target"));
  }

  @Override
  public Collection<Notification> getNotifications() {
    return this.notifications;
  }

  //  public void setScanner(String self, Storage.Scanner scanner) {
  //    scanners.put(self, scanner);
  //  }
}
