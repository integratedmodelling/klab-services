package org.integratedmodelling.klab.api.services.runtime.objects;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Fixed-host, principal-bound snapshot and replay for one source. Cursors are opaque. */
public interface SourceExport {
  int VERSION = 1;
  String PROFILE = "observation-headers-v1";
  enum Operation { DESCRIBE, OPEN, SNAPSHOT, CHANGES, RENEW, RELEASE, CHECK, TRANSACTION }
  enum Reason { NOT_FOUND, FORBIDDEN, GENERATION, EXPIRED, INVALID, PROFILE, SELECTION, TOO_LARGE, LEASE_LIMIT, UNAVAILABLE }
  class Failure extends RuntimeException {
    public final Reason reason;
    public Failure(Reason reason) { super("Source export: " + reason); this.reason = reason; }
  }

  record Request(int version, Operation operation, TwinComposition.Source source, String profile,
                 UUID generation, UUID lease, UUID cursor, int limit) {
    public Request {
      if (version != VERSION || operation == null || source == null)
        throw new IllegalArgumentException("Invalid source export version or source");
      boolean open = operation == Operation.OPEN;
      boolean reading = operation == Operation.SNAPSHOT || operation == Operation.CHANGES || operation == Operation.TRANSACTION;
      boolean granted = !open && operation != Operation.DESCRIBE;
      if (open && (profile == null || profile.isBlank()) || !open && profile != null
          || !open && (!source.focusPath().isEmpty() || source.observerId() != null)
          || source.focusPath().size() > 64
          || (granted != (lease != null)) || (granted != (generation != null))
          || (reading != (cursor != null)) || (reading ? limit < 1 || limit > 128 : limit != 0))
        throw new IllegalArgumentException("Invalid selections or cursor for the export operation");
    }

    public static Request open(TwinComposition.Source source) {
      return new Request(VERSION, Operation.OPEN, source, PROFILE, null, null, null, 0);
    }
  }

  record Limits(int pageSize, int pageBytes, int records, int headerChars, int activeLeases,
                long ttlMillis, long maxLifetimeMillis) {}
  record Profile(String name, List<String> nodeTypes, List<String> nodeFields, List<String> edgeTypes,
                 List<String> edgeFields, Limits limits, String worldviewCommitmentFingerprint) {}
  record Grant(UUID lease, long expires, long cut, UUID snapshot, UUID changesStart,
               String worldviewCommitmentFingerprint) {}
  record Header(String type, Long id, String source, String target, Map<String,Object> properties) {}
  /** A null record removes the key. Buffer a source transaction until last is true. */
  record Entry(long sequence, String key, boolean last, Header record) {}
  record Page(List<Entry> records, UUID next, boolean more, long watermark) {}
  record Reply(int version, String runtimeId, String contextId, UUID twin, UUID generation,
               Profile profile, Grant grant, Page page, boolean released) {
    public Request resume(Operation operation, UUID cursor, int limit) {
      if (grant == null) throw new IllegalStateException("A source grant is required");
      return new Request(version, operation, new TwinComposition.Source(runtimeId, contextId, List.of(), null),
          null, generation, grant.lease(), cursor, limit);
    }
  }
}
