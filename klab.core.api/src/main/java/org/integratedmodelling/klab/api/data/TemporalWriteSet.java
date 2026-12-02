package org.integratedmodelling.klab.api.data;

import java.util.List;
import java.util.Set;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;

/** Transaction-owned temporal output, independent of the local or distributed storage backend. */
public interface TemporalWriteSet {
  enum Access {
    PRIOR,
    CURRENT,
    WRITE
  }

  <T extends Storage.Scanner> List<T> scan(
      Observation observation, Data.ShardingStrategy layout, Class<T> scannerType, Access access);

  /** Metadata-only output partition preview; does not create writable cursors. */
  default List<StorageScan.Partition> writeLayout(Observation observation) {
    throw new UnsupportedOperationException("Temporal layout preview is unavailable");
  }

  /** Plan and open a read-only snapshot of PRIOR or CURRENT transaction state. */
  default <T extends Storage.Scanner> StorageScan.Session<T> read(
      Observation observation, StorageScan.Request<T> request, Access access) {
    throw new UnsupportedOperationException("Temporal read mediation is unavailable");
  }

  /** Read the last committed accumulator at or before the step start, including interval-created outputs. */
  default <T extends Storage.Scanner> StorageScan.Session<T> readPreviousIntegral(
      Observation observation, StorageScan.Request<T> request) {
    return read(observation, request, Access.PRIOR);
  }

  /** Writable event view. Closing scatters explicit writes to covered native cell centers only. */
  default <T extends Storage.Scanner> StorageScan.Session<T> write(
      Observation observation, StorageScan.Request<T> request) {
    throw new UnsupportedOperationException("Event-local writes are unavailable");
  }

  boolean changed(Observation observation);

  Set<Observation> changedObservations();

  /** Flush immutable data and stage descriptors/coverage in the owning graph transaction. */
  void prepare();
}
