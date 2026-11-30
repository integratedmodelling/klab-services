package org.integratedmodelling.klab.runtime.storage;

import java.io.File;
import java.nio.file.Path;
import java.util.concurrent.atomic.LongAdder;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.ojalgo.array.BufferArray;

/** Measures file transfers at the production durable I/O boundary, including the file header. */
public final class GridBenchmarkStorage extends StorageManagerImpl implements AutoCloseable {
  public final LongAdder reads = new LongAdder();
  public final LongAdder readBytes = new LongAdder();
  public final LongAdder writes = new LongAdder();
  public final LongAdder writtenBytes = new LongAdder();
  public final LongAdder writeNanos = new LongAdder();

  public GridBenchmarkStorage(ServiceContextScope scope, Path directory, String scratch) {
    super(scope, directory.resolve(scratch).toFile(), directory.resolve("durable").toFile());
  }

  public long readCount() { return reads.sum() + durablePageFileOpens() + sharedReads(); }
  public long bytesRead() { return readBytes.sum() + durablePageBytesRead() + sharedBytesRead(); }

  @Override
  protected boolean savePagedBuffer(org.ojalgo.structure.Access1D<?> buffer, File file, Storage.Type type) {
    long start = System.nanoTime();
    if (!super.savePagedBuffer(buffer, file, type)) return false;
    writeNanos.add(System.nanoTime() - start);
    writes.increment();
    writtenBytes.add(file.length());
    return true;
  }

  @Override
  public boolean loadBufferArray(BufferArray buffer, File file, Storage.Type type) {
    if (!super.loadBufferArray(buffer, file, type)) return false;
    reads.increment();
    readBytes.add(file.length());
    return true;
  }

  @Override
  public boolean saveBufferArray(BufferArray buffer, File file, Storage.Type type) {
    long start = System.nanoTime();
    if (!super.saveBufferArray(buffer, file, type)) return false;
    writeNanos.add(System.nanoTime() - start);
    writes.increment();
    writtenBytes.add(file.length());
    return true;
  }
}
