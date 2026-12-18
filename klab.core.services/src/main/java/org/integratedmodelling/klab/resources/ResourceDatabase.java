package org.integratedmodelling.klab.resources;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.dizitart.no2.repository.EntityDecorator;

/** Storage contract for the authoritative repositories used by Resources. */
public interface ResourceDatabase extends AutoCloseable {
  <T> Repository<T> repository(EntityDecorator<T> entity);

  interface Repository<T> {
    T getById(String id);
    /** Return only the matching keys, without decoding the stored payloads. */
    Set<String> existingIds(Collection<String> ids);
    boolean put(T value);
    boolean remove(T value);
    boolean replace(String id, String revisionField, long expectedRevision, T value);
    List<T> find();
    List<T> equal(String field, Object value);
    List<T> in(String field, Collection<String> values);
    List<T> regex(String field, String expression);
    void visit(Visitor<T> visitor) throws IOException;
  }

  @FunctionalInterface interface Visitor<T> {
    void accept(T value) throws IOException;
  }

  /** Emit one typed repository at a time using the same codec as normal persistence. */
  @FunctionalInterface
  interface SnapshotWriter {
    void write(String repository, byte[] payload) throws IOException;
  }

  void snapshot(SnapshotWriter writer) throws IOException;
  void load(String repository, byte[] payload) throws IOException;
  @Override void close();
}
