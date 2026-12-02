package org.integratedmodelling.common.data;

import java.util.Collection;
import java.util.PrimitiveIterator;

import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.common.data.Instance;

public class LongDataImpl extends BaseDataImpl implements PrimitiveIterator.OfLong {

  private int index;

  public LongDataImpl(Instance instance, Collection<Notification> notifications) {
    super(instance, notifications);

  }

  public LongDataImpl(Observable observable, Geometry geometry, String name, Instance instance) {
    super(observable, geometry, name, instance);

  }

  @Override
  public boolean hasStates() {
    return true;
  }

  @Override
  public long nextLong() {
    if (!hasNext()) throw new java.util.NoSuchElementException();
    return instance.getLongData().get(index++);
  }

  @Override
  public boolean hasNext() {
    return index < size();
  }
}
