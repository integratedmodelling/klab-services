package org.integratedmodelling.common.data;

import java.io.IOException;
import java.io.OutputStream;
import java.util.*;

import org.apache.avro.io.EncoderFactory;
import org.apache.avro.specific.SpecificDatumWriter;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.exceptions.KlabIOException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.common.data.Instance;

/**
 * The base implementation for a {@link Data} interface, used when the observation it describes is
 * not a quality. For those the system will build an iterating one of the correct type.
 */
public class BaseDataImpl implements Data {

  protected final Instance instance;
  private final String semantics;
  private final Geometry geometry;
  private final String name;
  private boolean empty = false;
  private Map<Integer, String> dataKey;
  private Metadata metadata = Metadata.create();
  private List<Notification> notifications = new ArrayList<>();
  private Urn identity;
  private List<String> objectPredicates = List.of();

  public BaseDataImpl(Instance instance, Collection<Notification> notifications) {
    this.instance = instance;
    this.semantics = instance.getObservable().toString();
    this.geometry =
        instance.getDoubleData() != null || instance.getFloatData() != null
                || instance.getIntData() != null || instance.getLongData() != null
            ? Geometry.create(instance.getGeometry().toString())
            : GeometryRepository.INSTANCE.get(instance.getGeometry().toString(), Geometry.class);
    this.name = instance.getName().toString();
    this.empty = instance.getEmpty();
    this.notifications.addAll(notifications);
    if (instance.getNotifications() != null) {
      for (var entry : instance.getNotifications()) {
        var level = switch (entry.getLevel()) {
          case DEBUG -> Notification.Level.Debug;
          case INFO -> Notification.Level.Info;
          case WARNING -> Notification.Level.Warning;
          case ERROR -> Notification.Level.Error;
        };
        this.notifications.add(Notification.of(entry.getMessage().toString(), level));
      }
    }
    this.empty |= this.notifications.stream().anyMatch(n -> n.getLevel().severity >= Notification.Level.Error.severity);
    if (instance.getIdentity() != null && !instance.getIdentity().toString().isBlank())
      this.identity = Urn.of(instance.getIdentity().toString());
    if (instance.getMetadata() != null)
      objectPredicates = WireMetadata.decode(instance.getMetadata(), metadata);
  }

  public BaseDataImpl(Observable observable, Geometry geometry, String name, Instance instance) {
    this.semantics = observable.getUrn();
    this.geometry = geometry;
    this.name = name;
    this.instance = instance;
  }

  @Override
  public String name() {
    return name;
  }

  @Override
  public Urn identity() {
    return identity;
  }

  @Override
  public String semantics() {
    return semantics;
  }

  @Override
  public List<String> objectPredicates() {
    return objectPredicates;
  }

  @Override
  public Geometry geometry() {
    return geometry;
  }

  @Override
  public Metadata metadata() {
    return metadata;
  }

  @Override
  public boolean empty() {
    return empty;
  }

  @Override
  public List<Notification> notifications() {
    return notifications;
  }

  @Override
  public List<Data> children() {
    if (instance.getInstances() == null || instance.getInstances().isEmpty()) {
      return List.of();
    }
    return instance.getInstances().stream().map(i -> BaseDataImpl.create(i, List.of())).toList();
  }

  @Override
  public Map<Integer, String> dataKey() {
    return dataKey;
  }

  @Override
  public long size() {
    if (instance.getDoubleData() != null) return instance.getDoubleData().size();
    if (instance.getFloatData() != null) return instance.getFloatData().size();
    if (instance.getIntData() != null) return instance.getIntData().size();
    if (instance.getLongData() != null) return instance.getLongData().size();
    return instance.getInstances() == null ? 0 : instance.getInstances().size();
  }

  @Override
  public boolean hasStates() {
    return false;
  }

  public void setEmpty(boolean empty) {
    this.empty = empty;
  }

  public Map<Integer, String> getDataKey() {
    return dataKey;
  }

  public void setIdentity(Urn identity) {
    this.identity = identity;
  }

  public void setDataKey(Map<Integer, String> dataKey) {
    this.dataKey = dataKey;
  }

  public Metadata getMetadata() {
    return metadata;
  }

  public void setMetadata(Metadata metadata) {
    this.metadata = metadata;
  }

  @Override
  public String toString() {
    return "BaseDataImpl{" + semantics + '\'' + ", instance=" + instance + '}';
  }

  public Instance asInstance() {
    return this.instance;
  }

  public void copyTo(OutputStream dataStream) {
    try {
      var encoder = EncoderFactory.get().binaryEncoder(dataStream, null);
      var writer = new SpecificDatumWriter<>(Instance.class);
      writer.write(this.instance, encoder);
      encoder.flush();
    } catch (IOException e) {
      throw new KlabIOException(e);
    }
  }

  public static Data create(Instance instance, Collection<Notification> notifications) {

    int types = (instance.getDoubleData() != null ? 1 : 0) + (instance.getFloatData() != null ? 1 : 0)
        + (instance.getLongData() != null ? 1 : 0) + (instance.getIntData() != null ? 1 : 0);
    if (instance.getDataKey() != null && instance.getIntData() == null)
      throw new IllegalArgumentException("Remote dictionary requires integer states");
    if (types > 1) throw new IllegalArgumentException("Remote data contains multiple numeric arrays");
    if (instance.getDoubleData() != null || instance.getFloatData() != null) {
      int count = instance.getDoubleData() == null ? instance.getFloatData().size() : instance.getDoubleData().size();
      return new DoubleDataImpl(instance, notifications, count, 0);
    } else if (instance.getIntData() != null) {
      if (instance.getDataKey() != null) {
        return new QualityData(instance,notifications);
      }
      return new IntDataImpl(instance, notifications);
    } else if (instance.getLongData() != null) {
      return new LongDataImpl(instance, notifications);
    }

    return new BaseDataImpl(instance, notifications);
  }
}
