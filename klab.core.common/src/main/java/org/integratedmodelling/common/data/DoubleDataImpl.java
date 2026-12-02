package org.integratedmodelling.common.data;

import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.common.data.Instance;

import java.util.Collection;
import java.util.PrimitiveIterator;

public class DoubleDataImpl extends BaseDataImpl implements PrimitiveIterator.OfDouble {

  //  private OfLong iterator;
  private long offset;
  private long index = 0;
  private final long size;

  public DoubleDataImpl(Instance instance, Collection<Notification> notifications, long size, long offset) {
    super(instance, notifications);
    this.offset = offset;
    this.size = size;
  }

  @Override
  public long size() {
    return size;
  }

  @Override
  public boolean hasStates() {
    return true;
  }

  @Override
  public double nextDouble() {
    if (!hasNext()) throw new java.util.NoSuchElementException();
    int position = Math.toIntExact(offset++);
    index++;
    return instance.getDoubleData() == null ? instance.getFloatData().get(position)
        : instance.getDoubleData().get(position);
  }

  @Override
  public boolean hasNext() {
    return index < size;
  }
}
