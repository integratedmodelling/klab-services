package org.integratedmodelling.common.data;

import java.util.*;
import java.util.stream.Collectors;

import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.exceptions.KlabUnimplementedException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.utils.Utils;
import org.integratedmodelling.klab.common.data.Instance;
import org.integratedmodelling.klab.common.data.Level;

/**
 * The builder to use within the providing resources service to prepare a data package for a remote
 * client to consume. Wraps an Avro-enabled {@link Instance}.
 */
public class SerializingDataBuilder implements Data.Builder {

  private final Instance.Builder builder;
  private Instance.Builder parentBuilder;
  private final List<SerializingDataBuilder> objects = new ArrayList<>();
  private final Geometry geometry;
  private final Map<String, Object> metadataValues = new LinkedHashMap<>();
  private List<String> objectPredicates = List.of();

  private Map<Object, Integer> objectKey;
//  private int objectCounter = 1;
//  private String adapter;
  private Data input;
  private List<Notification> notifications = new ArrayList<>();
  private Urn identity;

  public SerializingDataBuilder(String name, Data input, Geometry geometry, Urn identity) {
    this.builder = Instance.newBuilder();
    this.builder.setName(name);
    this.builder.setGeometry(geometry.encode());
    this.builder.setNotifications(new ArrayList<>());
    this.builder.setMetadata(new LinkedHashMap<>());
    this.builder.setInstances(null);
    this.builder.setDoubleData(null);
    this.builder.setFloatData(null);
    this.builder.setIntData(null);
    this.builder.setLongData(null);
    this.builder.setDataKey(null);
    this.builder.setIdentity(identity == null ? "" : identity.toString());
    this.geometry = geometry;
    this.input = input;
  }

  public SerializingDataBuilder(String name, Observable observable, Data input, Geometry geometry, Urn identity) {
    this(name, input, geometry, identity);
    this.builder.setObservable(observable.getUrn());
  }

  private SerializingDataBuilder(
      String name, Data input, Geometry geometry, Urn identity, Instance.Builder parentBuilder) {
    this(name, input, geometry, identity);
    this.parentBuilder = parentBuilder;
  }

  @Override
  public Data.Builder notification(Notification notification) {
    var encoded = org.integratedmodelling.klab.common.data.Notification.newBuilder()
        .setMessage(notification.getMessage()).setActivityUrn(null).setCode(null).setMetadata(null);
    var level = switch (notification.getLevel()) {
      case Debug -> Level.DEBUG;
      case Info -> Level.INFO;
      case Warning -> Level.WARNING;
      case Error, SystemError -> Level.ERROR;
    };
    encoded.setLevel(level);
    builder.getNotifications().add(encoded.build());
    notifications.add(notification);
    if (level == Level.ERROR) builder.setEmpty(true);
    return this;
  }

  @Override
  public List<Data.Builder> getObjects() {
    return new ArrayList<>(objects);
  }

//  @Override
//  public Data.Builder adapter(String adapterId) {
//    this.adapter = adapterId;
//    return this;
//  }

  public Data.Builder identity(String namespace, String id) {
    this.identity = Urn.of(namespace + ":" + id);
    this.builder.setIdentity(identity.getUrn());
    return this;
  }

  @Override
  public Data.Builder metadata(String key, Object value) {
    metadataValues.put(key, value);
    builder.getMetadata().put(key, value == null ? "" : Utils.Data.asString(value));
    return this;
  }

  @Override
  public Data.Builder state(String observable) {
    return new SerializingDataBuilder(observable, input, this.geometry, null, this.builder);
  }

  @Override
  public Data.Builder object(String name, Observable observable, Geometry geometry, Urn identity) {
    return object(name, observable, geometry, identity, List.of());
  }

  @Override
  public Data.Builder object(String name, Observable observable, Geometry geometry, Urn identity,
      Collection<String> predicateUrns) {
    var child = new SerializingDataBuilder(name, observable, input,
        geometry == null ? this.geometry : geometry, identity);
    child.objectPredicates = Data.canonicalObjectPredicates(predicateUrns);
    objects.add(child);
    return child;
  }

  @Override
  public List<String> getObjectPredicates() {
    return objectPredicates;
  }

  @Override
  public Observation getObservation() {
    return null;
  }

  @Override
  public Collection<Notification> getNotifications() {
    return this.notifications;
  }

  public Data build() {
    return build(instance -> {});
  }

  public Data build(java.util.function.Consumer<Instance.Builder> writeStates) {
    String types = WireMetadata.encode(metadataValues, objectPredicates);
    if (types != null) builder.getMetadata().put(WireMetadata.KEY, types);
    if (!builder.getEmpty()) writeStates.accept(builder);
    if (!objects.isEmpty()) {
      builder.setInstances(objects.stream().map(child -> ((BaseDataImpl) child.build()).asInstance()).toList());
    }
    if (objectKey != null) {
      builder.setDataKey(
          objectKey.entrySet().stream()
              .map(e -> Map.entry(e.getKey().toString(), e.getValue().toString()))
              .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)));
    }
    var instance = builder.build();
    if (parentBuilder != null) {
      if (parentBuilder.getInstances() == null) {
        parentBuilder.setInstances(new ArrayList<>());
      }
      parentBuilder.getInstances().add(instance);
    }
    return BaseDataImpl.create(instance, List.of());
  }
}
