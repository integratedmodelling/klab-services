package org.integratedmodelling.klab.api.services.runtime.objects;

import java.util.List;
import java.util.UUID;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.RuntimeService;

/** Ordered sources. Each owning Runtime must authorize its selection. */
public record TwinComposition(int version, UUID requestId, Source left, Source right,
    List<Source> additional, String coordinatorId) {
  public static final int VERSION = 1;

  /** Explicit opt-in to a fixed-host, read-only observation-header projection. */
  public static final int READ_ONLY_VERSION = 2;

  /** Scientific composition of three to sixteen whole roots. */
  public static final int MULTI_SOURCE_VERSION = 3;
  /** Ordered read-only selections, including independently hosted compositions. */
  public static final int MULTI_READ_ONLY_VERSION = 4;
  public static final int MAX_SOURCES = 16;

  public enum Mode { READ_ONLY, SCIENTIFIC }

  public TwinComposition(int version, UUID requestId, Source left, Source right, List<Source> additional) {
    this(version, requestId, left, right, additional, null);
  }

  /** The left host remains the implicit coordinator for existing intents. */
  public String hostId() {
    return coordinatorId == null ? left.runtimeId() : coordinatorId;
  }

  public TwinComposition onHost(String runtimeId) {
    if (runtimeId == null || runtimeId.isBlank()) throw new IllegalArgumentException("Missing coordinator");
    return new TwinComposition(version, requestId, left, right, additional, runtimeId);
  }

  public TwinComposition(int version, UUID requestId, Source left, Source right) {
    this(version, requestId, left, right, List.of());
  }

  public boolean scientific() {
    return version == VERSION || version == MULTI_SOURCE_VERSION;
  }

  public List<Source> sources() {
    return additional.isEmpty() ? List.of(left, right) :
        java.util.stream.Stream.concat(java.util.stream.Stream.of(left, right), additional.stream()).toList();
  }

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
    if (version != VERSION && version != READ_ONLY_VERSION && version != MULTI_SOURCE_VERSION
        && version != MULTI_READ_ONLY_VERSION)
      throw new IllegalArgumentException("Unsupported twin composition version");
    if (requestId == null || left == null || right == null)
      throw new IllegalArgumentException("A request ID and two twin selections are required");
    if (left.identifies(right.runtimeId(), right.contextId()))
      throw new IllegalArgumentException("Select two distinct source twins");
    if (coordinatorId != null && (coordinatorId.isBlank() || !coordinatorId.equals(coordinatorId.trim())))
      throw new IllegalArgumentException("Invalid coordinator Runtime ID");
    if (left.runtimeId().equals(coordinatorId)) coordinatorId = null;
    additional = additional == null ? List.of() : List.copyOf(additional);
    boolean multiSource = !additional.isEmpty();
    if (multiSource != (version == MULTI_SOURCE_VERSION || version == MULTI_READ_ONLY_VERSION)
        || additional.size() > MAX_SOURCES - 2)
      throw new IllegalArgumentException("Use versions 3 or 4 for three to sixteen source twins");
    if (multiSource) {
      record Route(String host, String context) {}
      var seen = new java.util.HashSet<Route>();
      for (var source : java.util.stream.Stream.concat(java.util.stream.Stream.of(left,right), additional.stream()).toList()) {
        if (!seen.add(new Route(source.runtimeId(), source.contextId())))
          throw new IllegalArgumentException("Select distinct source twins");
        if (version == MULTI_SOURCE_VERSION && (!source.focusPath().isEmpty() || source.observerId() != null))
          throw new IllegalArgumentException("Select whole roots for scientific composition");
      }
    }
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

  /**
   * Connect by published routes. The consumer never needs an attached context or
   * an impersonation credential on a partner's Runtime. Only the new root is opened.
   */
  public ContextScope connect(RuntimeService coordinator,UserScope caller) {
    var id=activatedContextId(coordinator.composeContexts(this,caller));
    var configuration=DigitalTwin.Configuration.builder().serviceId(hostId()).id(id).build();
    var connected=coordinator.connectContext(configuration,caller);
    if (connected==null || connected.isEmpty() || !id.equals(connected.getId())
        || !hostId().equals(connected.getHostServiceId()))
      throw new IllegalStateException("Could not attach to the activated twin for request "+requestId);
    return connected;
  }

  /** Issued after authorized activation and registration. The caller attaches on the selected coordinator. */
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

  /** One source's last complete sequence in the published cut, in request order. */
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
        || !hostId().equals(result.runtimeId())
        || result.contextId() == null
        || result.contextId().isBlank()
        || sources().stream().anyMatch(s -> s.identifies(result.runtimeId(), result.contextId())))
      throw new IllegalStateException(
          "Expected a new context on the coordinating Runtime for request " + requestId);
    return result.contextId();
  }
}
