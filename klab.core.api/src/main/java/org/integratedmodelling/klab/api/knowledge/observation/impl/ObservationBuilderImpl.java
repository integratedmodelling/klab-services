package org.integratedmodelling.klab.api.knowledge.observation.impl;

import java.util.*;
import org.integratedmodelling.klab.api.collections.Identifier;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.digitaltwin.OccurrenceSchedule;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.TimeInstant;
import org.integratedmodelling.klab.api.lang.Quantity;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.lang.AnnotationCollector;
import org.integratedmodelling.klab.api.lang.kim.*;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.utils.Utils;

public abstract class ObservationBuilderImpl implements Observation.Builder {

  private Observable observable;
  private List<Observation> participants = List.of();

  @Override
  public Observation.Builder between(Observation source, Observation target) {
    this.participants = List.of(source, target);
    return this;
  }

  private ContextScope scope;
  private Urn identity;
  private Map<Observation.GeometryRelationship, Geometry> geometries = new HashMap<>();
  private Object defaultValue;
  private final Metadata metadata = Metadata.create();
  private Observation.ContextualizationData contextualizationData;
  private final List<Notification> notifications = new ArrayList<>();
  private String name;
  private boolean query = false;
  private List<Annotation> annotations = new ArrayList<>();
  private List<Annotation> conceptAnnotations = new ArrayList<>();
  private final List<Annotation> requestAnnotations = new ArrayList<>();
  private int annotationPriority = ObservationImpl.MODEL_ANNOTATIONS;

  private final Set<String> knownKeys = Set.of("observation", "semantics", "space", "time");

  public ObservationBuilderImpl(Observable observable, ContextScope contextScope) {
    this.scope = contextScope;
    this.observable = observable;
  }

  public ObservationBuilderImpl(Map<?, ?> definition, ContextScope contextScope) {
    this.scope = contextScope;
    defineFromMap(definition, null);
  }

  /**
   * This is to build an observation from a data object coming from an adapter. Its use is internal
   * to the runtime service. For substantials, an identity is mandatory: if the name provided in the
   * data objects does not contain a namespace, the scope ID is used. For non-substantials, any name
   * in the data is ignored.
   *
   * @param data
   * @param scope
   */
  public ObservationBuilderImpl(Data data, ContextScope scope) {
    this.scope = scope;
    observable = scope.getService(Reasoner.class).resolveObservable(data.semantics());
    // TODO Data must have the same geometry breakdown
    geometries.put(Observation.GeometryRelationship.OCCUPIES, data.geometry());
    if (observable == null) {
      notifications.add(Notification.error("Cannot resolve observable: " + data.semantics()));
    } else if (observable.getSemantics().is(SemanticType.COUNTABLE)
        && !observable.getSemantics().isCollective()) {
      var namespace = data.name().contains(":") ? data.name().split(":")[0] : scope.getId();
      var name = data.name().contains(":") ? data.name().split(":")[1] : data.name();
      this.identity = Urn.of(namespace + ":" + name);
      this.name = name;
    }
    metadata.putAll(data.metadata());
  }

  protected ObservationBuilderImpl() {}

  @Override
  public Observation.Builder withAnnotation(Annotation annotation) {
    if (annotation != null) {
      requestAnnotations.add(annotation);
    }
    return this;
  }

  public ObservationBuilderImpl query() {
    this.query = true;
    return this;
  }

  /**
   * Clients can use this constructor to create an observation from a statement.
   *
   * @param observable
   * @param contextScope
   */
  public ObservationBuilderImpl(KlabStatement observable, ContextScope contextScope) {
    this.scope = contextScope;
    switch (observable) {
      case KimModel model ->
          this.observable =
              scope
                  .getService(Reasoner.class)
                  .resolveObservable(model.getObservables().getFirst().getUrn());
      case KimSymbolDefinition symbol -> defineFromSymbol(symbol);
      case KimConcept concept ->
          this.observable =
              contextScope.getService(Reasoner.class).resolveObservable(concept.getUrn());
      case KimObservable obs ->
          this.observable = contextScope.getService(Reasoner.class).resolveObservable(obs.getUrn());
      default -> {}
    }

    if (observable instanceof KimModel model) {
      var main = model.getObservables().getFirst();
      conceptAnnotations =
          AnnotationCollector.collect(
              main.getSemantics(), scope.getService(Reasoner.class)::resolveConcept);
      annotations = AnnotationCollector.merge(main.getAnnotations(), model.getAnnotations());
    } else if (observable instanceof KimObservable obs) {
      conceptAnnotations =
          AnnotationCollector.collect(
              obs.getSemantics(), scope.getService(Reasoner.class)::resolveConcept);
      annotations = AnnotationCollector.merge(obs.getAnnotations());
    } else if (observable instanceof KimConcept concept) {
      annotations =
          AnnotationCollector.collect(concept, scope.getService(Reasoner.class)::resolveConcept);
      annotationPriority = ObservationImpl.CONCEPT_ANNOTATIONS;
    }

    if (this.observable == null) {
      notifications.add(Notification.error("Cannot resolve observable: " + observable));
    }
  }

  @Override
  public Observation.Builder definition(Map<?, ?> definition) {
    if (definition == null) {
      return this;
    }
    defineFromMap(definition, null);
    return this;
  }

  @Override
  public Observation.Builder identity(Urn urn) {
    this.identity = urn;
    if (urn != null) {
      this.name = Utils.Paths.getLast(urn.toString(), ':');
    }
    return this;
  }

  @Override
  public Observation.Builder displayName(String name) {
    if (name != null && !name.isBlank()) this.name = name;
    return this;
  }

  @Override
  public Observation.Builder metadata(Map<String, Object> metadata) {
    this.metadata.putAll(metadata);
    return this;
  }

  private void defineFromMap(Map<?, ?> definition, String urn) {
    defineFromMap(definition, urn, false);
  }

  private void defineFromMap(Map<?, ?> definition, String urn, boolean observer) {

    if (urn == null) {
      // must have either `urn` or `namespace` + `name`
      if (definition.containsKey("namespace") && definition.containsKey("name")) {
        identity =
            Urn.of(
                definition.get("namespace").toString() + ":" + definition.get("name").toString());
      } else if (definition.containsKey("urn")) {
        identity = Urn.of(definition.get("urn").toString());
      } else {
        notifications.add(
            Notification.error("Observation must have either `urn` or `namespace` + `name`"));
      }
    }

    if (definition.containsKey("semantics")) {
      var syntax = definition.get("semantics");
      if (syntax instanceof KimObservable declaration) {
        conceptAnnotations =
            AnnotationCollector.collect(
                declaration.getSemantics(), scope.getService(Reasoner.class)::resolveConcept);
        annotations = AnnotationCollector.merge(annotations, declaration.getAnnotations());
      } else if (syntax instanceof KimConcept declaration) {
        conceptAnnotations =
            AnnotationCollector.collect(
                declaration, scope.getService(Reasoner.class)::resolveConcept);
      }
      observable =
          scope
              .getService(Reasoner.class)
              .resolveObservable(
                  syntax instanceof KlabStatement statement
                      ? statement.getUrn()
                      : syntax.toString());
      if (observable == null) {
        notifications.add(
            Notification.error(
                "Invalid semantics in observation definition: " + definition.get("semantics")));
      }
    }
    var extent = declaredGeometry(definition, observer, notifications);
    if (extent != null) {
      geometries.put(observer ? Observation.GeometryRelationship.PERCEIVES
          : Observation.GeometryRelationship.OCCUPIES, extent);
    }
    if (observer && definition.containsKey("occupied")) {
      geometries.put(Observation.GeometryRelationship.OCCUPIES, occupied(definition, notifications));
    }

    if (definition.containsKey("contextualization")
        && definition.get("contextualization") instanceof Map<?, ?> contextualization) {
      // TODO must be either collective or quality. Geometry is supplied externally and it's
      //  illegal here.
      if (extent != null || geometries.get(Observation.GeometryRelationship.OCCUPIES) != null) {
        notifications.add(
            Notification.error(
                "Geometry cannot be supplied when contextualization data are given. Observation: "
                    + urn));
      } else {
        contextualizationData = defineContextualization(contextualization, scope);
      }
    } else if (observer) {
      geometries.putIfAbsent(Observation.GeometryRelationship.OCCUPIES, Geometry.UNIVERSAL);
    }

    for (var key : definition.keySet()) {
      if (!knownKeys.contains(key.toString())
          && !(observer && ("occupied".equals(key) || "geometry".equals(key)))) {
        metadata.put(key.toString(), definition.get(key));
      }
    }
  }

  private void defineFromSymbol(KimSymbolDefinition symbol) {

    // Classified observation definitions share conversion and annotation handling.
    if (("observation".equals(symbol.getDefineClass())
            || "observer".equals(symbol.getDefineClass())
            || "query".equals(symbol.getDefineClass()))
        && symbol.getValue() instanceof Map<?, ?> definition) {

      if ("query".equals(symbol.getDefineClass())) {
        query();
      }
      if ("observer".equals(symbol.getDefineClass())) {
        // tell the clients that this has been defined as an observer
        metadata.put(Metadata.IM_OBSERVER_TAG, true);
      }
      identity = Urn.of(symbol.getNamespace() + ":" + symbol.getName());
      defineFromMap(definition, symbol.getUrn(), "observer".equals(symbol.getDefineClass()));
      annotations = AnnotationCollector.merge(annotations, symbol.getAnnotations());
      annotationPriority = ObservationImpl.DEFINITION_ANNOTATIONS;
    }
  }

  @Override
  public Observation.Builder geometry(Geometry geometry) {
    this.geometries.put(Observation.GeometryRelationship.OCCUPIES, geometry);
    return this;
  }

  @Override
  public Observation.Builder geometry(
      Geometry geometry, Observation.GeometryRelationship relationship) {
    this.geometries.put(relationship, geometry);
    return this;
  }

  @Override
  public Observation.Builder value(Object value) {
    defaultValue = value;
    return this;
  }

  @Override
  public Observation.Builder identity(String namespace, String name) {
    if (namespace != null && name != null) {
      this.identity = Urn.of(namespace + ":" + name);
      this.name = name;
    }
    return this;
  }

  @Override
  public Observation.Builder metadata(String key, Object value) {
    metadata.put(key, value);
    return this;
  }

  public ObservationImpl build() {

    ObservationImpl ret = new ObservationImpl();
    if (observable == null || observable.is(SemanticType.NOTHING)) {
      notifications.add(
          Notification.error(
              "Cannot build an observation with unresolved or inconsistent semantics"));
    }
    ret.setGeometry(geometries.get(Observation.GeometryRelationship.OCCUPIES));
    ret.getMetadata().putAll(metadata);
    ret.setObservable(observable);
    ret.setParticipants(participants);
    if (!participants.isEmpty()
        && (observable == null
            || !observable.is(SemanticType.RELATIONSHIP)
            || observable.getSemantics().isCollective())) {
      notifications.add(
          Notification.error("Only individual relationships or bonds can specify participants"));
    }
    if (geometries.containsKey(Observation.GeometryRelationship.PERCEIVES)) {
      if (observable == null || !observable.is(SemanticType.AGENT)) {
        notifications.add(Notification.error("Only agents can have perceived geometry"));
      } else {
        ret.setPerceivedGeometry(geometries.get(Observation.GeometryRelationship.PERCEIVES));
      }
    }
    ret.mergeAnnotations(conceptAnnotations, ObservationImpl.CONCEPT_ANNOTATIONS);
    ret.mergeAnnotations(annotations, annotationPriority);
    ret.mergeAnnotations(requestAnnotations, ObservationImpl.DEFINITION_ANNOTATIONS);
    ret.setValue(defaultValue);
    ret.setContextualizationData(contextualizationData);
    ret.setName(name);

    if (query) {
      ret.setId(Observation.QUERY_ID);
    }

    if (identity != null) {
      // mandatory for substantials, and must be namespace:name
      if (identity.length() != 2) {
        notifications.add(Notification.error("Identity must be in the form namespace:id"));
      }
    }

    if (observable != null
        && !observable.getSemantics().isCollective()
        && SemanticType.isEnumerableSubstantial(observable.getSemantics().getType())) {
      if (identity == null) {
        notifications.add(
            Notification.error(
                "Observations of individual substantials must specify a unique identity, passed as a Urn object <namespace>:<identifier>"));
      } else {
        ret.setUrn(identity.getUrn());
      }
    }

    ret.getNotifications().addAll(notifications);
    if (Utils.Notifications.hasErrors(ret.getNotifications())) {
      ret.setEmpty(true);
    }

    return ret;
  }

  static Observation.ContextualizationData defineContextualization(
      Map<?, ?> contextualization, Scope scope) {

    var ret = new ObservationImpl.ContextualizationDataImpl();

    ret.setAdapterId(contextualization.get("adapter").toString());
    ret.setServiceId(scope.getService(RuntimeService.class).serviceId());
    ret.setServiceUrl(scope.getService(RuntimeService.class).getUrl());

    if ((contextualization.containsKey("persist")
            && contextualization.get("persist") instanceof Boolean persist
            && persist)
        || (contextualization.get("resource") instanceof Map<?, ?>)) {
      ret.setPersistent(true);
    }

    for (var key : contextualization.keySet()) {
      if (!"adapter".equals(key.toString()) && !"persist".equals(key.toString())) {
        ret.getParameters().put(key.toString(), contextualization.get(key));
      }
    }

    return ret;
  }

  private static Geometry occupied(Map<?, ?> definition, List<Notification> notifications) {
    if (!(definition.get("occupied") instanceof Map<?, ?> occupied)
        || !(occupied.containsKey("space") || occupied.containsKey("time"))
        || (occupied.containsKey("space") && !(occupied.get("space") instanceof Map<?, ?>))
        || (occupied.containsKey("time") && !(occupied.get("time") instanceof Map<?, ?>))) {
      throw new KlabIllegalArgumentException("Observer occupied requires a space or time map");
    }
    return defineGeometry(occupied, notifications, false);
  }

  /** Preview the observed extent of an observer, or the occupied extent of an observation. */
  public static Geometry declaredGeometry(KimSymbolDefinition symbol) {
    if (!(symbol.getValue() instanceof Map<?, ?> definition)) return Geometry.EMPTY;
    boolean observer = "observer".equals(symbol.getDefineClass());
    var notifications = new ArrayList<Notification>();
    if (observer && definition.containsKey("occupied")) occupied(definition, notifications);
    return Objects.requireNonNullElse(declaredGeometry(definition, observer, notifications), Geometry.EMPTY);
  }

  private static Geometry declaredGeometry(
      Map<?, ?> definition, boolean observer, List<Notification> notifications) {
    if (definition.get("geometry") instanceof Map<?, ?> nested)
      return defineGeometry(nested, notifications, observer);
    return definition.containsKey("space") || definition.containsKey("time")
        ? defineGeometry(definition, notifications, observer) : null;
  }

  /** A preview can predate an independent template launch by an arbitrary amount. */
  public static boolean endsAtDeployment(KimSymbolDefinition symbol) {
    if (!"observer".equals(symbol.getDefineClass())
        || !(symbol.getValue() instanceof Map<?, ?> definition)) return false;
    var extent = definition.get("geometry") instanceof Map<?, ?> nested ? nested : definition;
    return extent.get("time") instanceof Map<?, ?> time && endsAtCurrentTime(time);
  }

  private static boolean endsAtCurrentTime(Map<?, ?> time) {
    return Boolean.TRUE.equals(time.get("realtime"))
        && time.containsKey("start") && !time.containsKey("end");
  }

  private static Geometry defineGeometry(
      Map<?, ?> definition, List<Notification> notifications, boolean perceived) {
    var geometryBuilder = Geometry.builder();
    if (definition.containsKey("space")) {
      var spaceBuilder = geometryBuilder.space();
      if (definition.get("space") instanceof Map<?, ?> spaceDefinition) {
        if (spaceDefinition.containsKey("shape")) {
          spaceBuilder.shape(spaceDefinition.get("shape").toString());
        }
        if (spaceDefinition.containsKey("grid")) {
          spaceBuilder.resolution(spaceDefinition.get("grid").toString());
        }
        if (spaceDefinition.containsKey("projection")) {
          spaceBuilder.projection(spaceDefinition.get("projection").toString());
        } else if (spaceDefinition.containsKey("crs")) {
          spaceBuilder.projection(spaceDefinition.get("crs").toString());
        } else if (spaceDefinition.containsKey("shape")
            && spaceDefinition.get("shape").toString().contains(" ")) {
          var split = spaceDefinition.get("shape").toString().split(" ");
          spaceBuilder.projection(split[0]);
        } else {
          spaceBuilder.projection("EPSG:4326");
          notifications.add(
              Notification.warning("No spatial projection in shape: assuming EPSG:4326"));
        }
        // TODO add bounding box etc
      }
      geometryBuilder = spaceBuilder.build();
    }
    if (definition.containsKey("time")) {
      var timeBuilder = geometryBuilder.time();
      if (definition.get("time") instanceof Map<?, ?> timeDefinition) {
        if (timeDefinition.containsKey("realtime")
            && (!perceived || !(timeDefinition.get("realtime") instanceof Boolean))) {
          throw new KlabIllegalArgumentException(
              "realtime must be a boolean in the observer's observed time");
        }
        boolean realtime = Boolean.TRUE.equals(timeDefinition.get("realtime"));
        boolean bounded = false;
        boolean implicitEnd = endsAtCurrentTime(timeDefinition);
        if (implicitEnd || (timeDefinition.containsKey("start") && timeDefinition.containsKey("end"))) {
          var start = timeDefinition.get("start");
          var end = implicitEnd ? System.currentTimeMillis() : timeDefinition.get("end");
          if (start instanceof Number startNumber && end instanceof Number endNumber) {

            if (startNumber.longValue() > 0 && startNumber.longValue() < 3000) {
              // assume year
              startNumber = TimeInstant.create(startNumber.intValue()).getMilliseconds();
            }
            if (endNumber.longValue() > 0 && endNumber.longValue() < 3000) {
              // assume year
              endNumber = TimeInstant.create(endNumber.intValue()).getMilliseconds();
            }

            if (startNumber.longValue() >= endNumber.longValue()) {
              throw new KlabIllegalArgumentException("Start time must precede end time");
            }
            timeBuilder.start(startNumber.longValue()).end(endNumber.longValue());
            bounded = true;
          }
        } else if (timeDefinition.containsKey("year")) {
          var year = timeDefinition.get("year");
          if (year instanceof Number number) {
            timeBuilder.year(number.intValue());
            bounded = true;
          } else if (year instanceof Identifier identifier
              && "default".equals(identifier.getValue())) {
            timeBuilder.year(TimeInstant.create().getYear());
            bounded = true;
          }
        }

        if (timeDefinition.containsKey("step")) {
          try {
            var step = timeDefinition.get("step") instanceof Quantity quantity
                ? quantity : Quantity.create(timeDefinition.get("step").toString());
            timeBuilder.step(step);
            if (perceived) {
              // An explicit step takes precedence over year()'s default annual resolution.
              var resolution = Time.Resolution.of(step);
              timeBuilder.resolution(resolution);
              if (realtime) {
                new OccurrenceSchedule.Cadence(resolution.getMultiplier(), resolution.getType());
                timeBuilder.realtime(implicitEnd);
              }
            }
          } catch (RuntimeException e) {
            throw new KlabIllegalArgumentException("Invalid time step: " + timeDefinition.get("step"), e);
          }
        }
        if (realtime && (!bounded || !timeDefinition.containsKey("step"))) {
          throw new KlabIllegalArgumentException(
              "Real-time observers require a year or start, and a time step");
        }
      }
      geometryBuilder = timeBuilder.build();
    }
    return geometryBuilder.build();
  }

  @Override
  public Observation.Builder observable(Observable observable) {
    this.observable = observable;
    return this;
  }
}
