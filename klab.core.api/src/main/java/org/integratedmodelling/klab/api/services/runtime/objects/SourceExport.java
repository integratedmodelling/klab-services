package org.integratedmodelling.klab.api.services.runtime.objects;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Fixed-host, principal-bound snapshot and replay for one source. Cursors are opaque. */
public interface SourceExport {
  int VERSION = 1;
  String PROFILE = "observation-headers-v1";
  /** Request individual event footprints and committed phases as well as ordinary headers. */
  String EVENT_PROFILE = "observation-events-v1";
  enum Operation { DESCRIBE, OPEN, SNAPSHOT, CHANGES, RENEW, RELEASE, CHECK, TRANSACTION, LINEAGE }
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
      boolean granted = !open && operation != Operation.DESCRIBE && operation != Operation.LINEAGE;
      if (operation == Operation.LINEAGE && !TwinComposition.isProjection(source.contextId()))
        throw new IllegalArgumentException("Expected a composition");
      if (open && (profile == null || profile.isBlank()) || !open && profile != null
          || !open && (!source.focusPath().isEmpty() || source.observerId() != null)
          || source.focusPath().size() > 64
          || (granted != (lease != null)) || (granted != (generation != null))
          || (reading != (cursor != null)) || (reading ? limit < 1 || limit > 128 : limit != 0))
        throw new IllegalArgumentException("Invalid selections or cursor for the export operation");
    }

    /** Read a composed root's origin pins without acquiring or forwarding any grants. */
    public static Request lineage(TwinComposition.Source source) {
      return new Request(VERSION, Operation.LINEAGE, source, null, null, null, null, 0);
    }

    public static Request openEvents(TwinComposition.Source source) {
      return new Request(VERSION, Operation.OPEN, source, EVENT_PROFILE, null, null, null, 0);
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
  /** One leaf selection or independently published result stream. Positions belong to the consumer. */
  record Origin(TwinComposition.Source source, UUID twin, UUID generation) {
    public Origin {
      if (source == null || twin == null || generation == null)
        throw new IllegalArgumentException("Incomplete composition origin");
    }
  }

  record Reply(int version, String runtimeId, String contextId, UUID twin, UUID generation,
               Profile profile, Grant grant, Page page, boolean released, List<Origin> lineage) {
    public Reply(int version, String runtimeId, String contextId, UUID twin, UUID generation,
                 Profile profile, Grant grant, Page page, boolean released) {
      this(version,runtimeId,contextId,twin,generation,profile,grant,page,released,null);
    }

    public Reply {
      if (lineage != null) {
        // An empty list is an explicitly opaque composed publication. A null list is no lineage reply.
        if (!TwinComposition.isProjection(contextId) || twin==null || generation==null
            || lineage.size() > TwinComposition.MAX_SOURCES || profile != null
            || grant != null || page != null || released)
          throw new IllegalArgumentException("Invalid composition lineage");
        lineage = List.copyOf(lineage);
      }
    }

    public Request resume(Operation operation, UUID cursor, int limit) {
      if (grant == null) throw new IllegalStateException("A source grant is required");
      return new Request(version, operation, new TwinComposition.Source(runtimeId, contextId, List.of(), null),
          null, generation, grant.lease(), cursor, limit);
    }
  }
}
