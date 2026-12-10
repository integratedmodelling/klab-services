package org.integratedmodelling.klab.api.services.runtime.objects;

import java.net.URI;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.integratedmodelling.klab.api.services.KlabService;

/** Fixed-placement CDS protocol. Registry revisions order changes within one discovery domain. */
public interface Coordination {
  String BASE = "/api/v1/cds";
  String HUB_DIRECTORY = "/api/v2/federation/directory";
  int MAX_PAGE = 64;

  record Domain(String domain) {}

  /** Private routing header from the authenticated Hub for one discovery domain. */
  record Bootstrap(int version,String issuer,String domain,URI endpoint) {
    public Bootstrap {
      if (version!=1 || issuer==null || issuer.isBlank() || domain==null || !domain.matches("[A-Za-z0-9_-]{1,80}")
          || endpoint==null || !"https".equals(endpoint.getScheme()) || endpoint.getHost()==null || endpoint.getRawUserInfo()!=null
          || endpoint.getRawQuery()!=null || endpoint.getRawFragment()!=null)
        throw new IllegalArgumentException("Invalid Hub directory route");
    }
  }

  record Service(String id, URI endpoint, KlabService.Type type, UUID incarnation,
                 Set<String> protocols, boolean ready, long expiresAt) {
    public Service {
      protocols = Set.copyOf(protocols);
    }
  }

  /** The authenticated publisher's registered identity, type and HTTPS endpoint come from the CDS trust configuration. */
  record Registration(UUID incarnation, UUID previousIncarnation, Set<String> protocols, boolean ready, int leaseSeconds) {
    public Registration {
      if (incarnation == null || protocols == null || protocols.size() > 16 || leaseSeconds < 1 || leaseSeconds > 300)
        throw new IllegalArgumentException("Invalid registration or lease");
      protocols = Set.copyOf(protocols);
      if (protocols.stream().anyMatch(value -> !value.matches("[a-zA-Z0-9._-]{1,80}")))
        throw new IllegalArgumentException("Invalid protocol identifier");
    }
  }

  record Filter(KlabService.Type type, String protocol) {
    public boolean includes(Service service) {
      return service != null && (type == null || type == service.type())
          && (protocol == null || service.protocols().contains(protocol));
    }
  }
  /** Use revision zero on the first snapshot. Subsequent pages retain the returned revision and filter. */
  record Scan(Filter filter, long revision, String afterId, int limit) {
    public Scan {
      if (revision < 0 || limit < 1 || limit > MAX_PAGE || afterId != null && revision == 0)
        throw new IllegalArgumentException("Invalid catalog continuation");
      if (filter == null) filter = new Filter(null,null);
    }
  }
  record Snapshot(long revision, List<Service> services, String nextAfterId) {}
  record Watch(Filter filter, long after, int limit) {
    public Watch {
      if (after < 0 || limit < 1 || limit > MAX_PAGE) throw new IllegalArgumentException("Invalid watch cursor");
      if (filter == null) filter = new Filter(null,null);
    }
  }
  /** A null service withdraws the ID. next advances across changes outside the authenticated view. */
  record Change(long revision, String id, Service service) {}
  record Changes(long next, boolean more, List<Change> changes) {}

  /** Fixed placement survives process lease expiry. Routing can resume once the owning host returns. */
  record Twin(UUID twin, UUID generation, String context, String host, long configurationRevision, long epoch) {
    public Twin {
      if (twin == null || generation == null || context == null || context.isBlank() || context.length() > 256
          || host == null || host.isBlank() || configurationRevision < 0 || epoch < 1)
        throw new IllegalArgumentException("Invalid twin placement");
    }
  }

  /** Epoch that must match the shared graph under its write lock. The witness identifies C's revision namespace. */
  record Writer(Twin placement,UUID incarnation,String storageWitness) {
    public Writer {
      if (placement == null || incarnation == null || storageWitness == null || !storageWitness.matches("[0-9a-f]{64}"))
        throw new IllegalArgumentException("Invalid shared-store writer");
    }
  }
  record Handoff(UUID request,Writer predecessor,Writer successor) {}
  record Transfer(UUID request, UUID twin, long expectedEpoch) {
    public Transfer {
      if (request == null || twin == null || expectedEpoch < 1 || expectedEpoch == Long.MAX_VALUE)
        throw new IllegalArgumentException("Invalid placement transfer");
    }
  }
  record Claim(UUID request,UUID twin,long expectedEpoch,UUID incarnation) {
    public Claim {
      if (request == null || twin == null || expectedEpoch <= 0 || incarnation == null)
        throw new IllegalArgumentException("Invalid handoff request");
    }
  }
}
