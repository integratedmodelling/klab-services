package org.integratedmodelling.klab.api.services.runtime.objects;

import java.util.List;
import java.util.UUID;

/** A request to compose two source selections. Each owning Runtime must authorize its selection. */
public record TwinComposition(int version, UUID requestId, Source left, Source right) {
  public static final int VERSION = 1;

  /** Explicit opt-in to a fixed-host, read-only observation-header projection. */
  public static final int READ_ONLY_VERSION = 2;

  public static final String PROJECTION_PREFIX = ".federated-";

  public static boolean isProjection(String contextId) {
    if (contextId == null) return false;
    int start = contextId.length() - 36 - PROJECTION_PREFIX.length();
    if (start <= 0 || !contextId.startsWith(PROJECTION_PREFIX, start)) return false;
    String suffix = contextId.substring(start + PROJECTION_PREFIX.length());
    try {
      return UUID.fromString(suffix).toString().equals(suffix);
    } catch (IllegalArgumentException invalid) {
      return false;
    }
  }

  public TwinComposition {
    if (version != VERSION && version != READ_ONLY_VERSION)
      throw new IllegalArgumentException("Unsupported twin composition version");
    if (requestId == null || left == null || right == null)
      throw new IllegalArgumentException("A request ID and two twin selections are required");
    if (left.identifies(right.runtimeId(), right.contextId()))
      throw new IllegalArgumentException("Select two distinct source twins");
  }

  /** Routing identities and durable observation IDs in the source twin's own namespace. */
  public record Source(String runtimeId, String contextId, List<Long> focusPath, Long observerId) {
    public Source {
      if (runtimeId == null || runtimeId.isBlank() || contextId == null || contextId.isBlank())
        throw new IllegalArgumentException("A source requires its hosting Runtime and context ID");
      if (focusPath == null
          || focusPath.stream().anyMatch(id -> id == null || id <= 0)
          || observerId != null && observerId <= 0)
        throw new IllegalArgumentException("Focus and observer selections require persisted IDs");
      focusPath = List.copyOf(focusPath);
    }

    public boolean identifies(String host, String context) {
      return runtimeId.equals(host) && contextId.equals(context);
    }
  }

  /** Issued after authorized activation and registration. The caller attaches on the left host. */
  public record Activated(UUID requestId, String runtimeId, String contextId) {}

  public enum State {
    PREPARING,
    ACTIVE,
    DELETED
  }

  public enum FollowStatus {
    ON_DEMAND,
    RESYNCING,
    CURRENT,
    DEGRADED
  }

  /** One source's last complete sequence in the published cut, ordered left then right. */
  public record Cut(UUID twin, UUID generation, long sequence) {}

  /** Only ACTIVE exposes an attachable context. Repeat the original POST to advance PREPARING. */
  public record Outcome(
      UUID requestId,
      State state,
      String contextId,
      long projectionRevision,
      List<Cut> sources,
      FollowStatus followStatus) {
    public Outcome {
      sources = sources == null ? List.of() : List.copyOf(sources);
      if (followStatus == null) followStatus = FollowStatus.ON_DEMAND;
    }

    public Outcome(
        UUID requestId, State state, String contextId, long projectionRevision, List<Cut> sources) {
      this(requestId, state, contextId, projectionRevision, sources, FollowStatus.ON_DEMAND);
    }

    public Outcome(UUID requestId, State state, String contextId, long projectionRevision) {
      this(requestId, state, contextId, projectionRevision, List.of());
    }
  }

  public static class Conflict extends RuntimeException {
    public Conflict(String detail) {
      super(detail);
    }
  }

  public static class Pending extends RuntimeException {
    public Pending() {
      super("Import checkpointed. Retry with the same composition request ID.");
    }
  }

  /** Current host routing and optional persisted ontology commitment, visible to a reader. */
  public record SourceHeader(
      int version, String runtimeId, String contextId, String worldviewCommitmentFingerprint) {}

  public String activatedContextId(Activated result) {
    if (result == null
        || !requestId.equals(result.requestId())
        || !left.runtimeId().equals(result.runtimeId())
        || result.contextId() == null
        || result.contextId().isBlank()
        || left.identifies(result.runtimeId(), result.contextId())
        || right.identifies(result.runtimeId(), result.contextId()))
      throw new IllegalStateException(
          "Expected a new context on the coordinating Runtime for request " + requestId);
    return result.contextId();
  }
}
