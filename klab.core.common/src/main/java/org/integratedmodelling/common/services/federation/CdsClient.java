package org.integratedmodelling.common.services.federation;

import java.net.URI;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.integratedmodelling.klab.api.services.runtime.objects.Coordination;
import org.integratedmodelling.klab.api.services.runtime.objects.Coordination.*;

/** Caller-scoped directory operations and renewable process registration on a configured CDS domain. */
public final class CdsClient implements AutoCloseable {
  private volatile FederationHttp transport;
  private final java.util.function.Supplier<FederationHttp> bootstrap;
  private UUID incarnation = UUID.randomUUID();
  private UUID predecessor;
  private boolean started;
  private boolean closed;

  public CdsClient(URI endpoint) { this(endpoint,null); }
  public CdsClient(URI endpoint,javax.net.ssl.SSLContext identity) {
    transport = new FederationHttp(endpoint,identity);
    bootstrap = null;
  }

  private CdsClient(java.util.function.Supplier<FederationHttp> bootstrap) { this.bootstrap=bootstrap; }

  /** The first registration or lookup fetches the route. An unavailable Hub is retried on the next call. */
  public static CdsClient configured(String direct,String hub,String issuer,String domain,javax.net.ssl.SSLContext identity) {
    if (hub==null || hub.isBlank()) return direct==null || direct.isBlank() ? null : new CdsClient(URI.create(direct),identity);
    if (direct!=null && !direct.isBlank() || issuer==null || issuer.isBlank() || domain==null || !domain.matches("[A-Za-z0-9_-]{1,80}"))
      throw new IllegalArgumentException("Hub discovery needs one routing authority, an expected issuer and a domain");
    return new CdsClient(() -> {
      try (var authority=new FederationHttp(URI.create(hub),identity)) {
        var route=authority.call("GET",Coordination.HUB_DIRECTORY,null,Bootstrap.class);
        if (route==null || !issuer.equals(route.issuer()) || !domain.equals(route.domain()))
          throw new IllegalStateException("The Hub returned another discovery domain");
        var directory=new FederationHttp(route.endpoint(),identity);
        try {
          var actual=directory.call("GET",Coordination.BASE+"/domain",null,Domain.class);
          if (actual==null || !domain.equals(actual.domain())) throw new IllegalStateException("The CDS quorum serves another domain");
          return directory;
        } catch (RuntimeException unavailable) {
          directory.close();
          throw unavailable;
        }
      }
    });
  }

  private FederationHttp transport() {
    var connected=transport;
    if (connected!=null) return connected;
    synchronized (this) {
      if (closed) throw new IllegalStateException("The CDS client has closed");
      if (transport==null) transport=bootstrap.get();
      return transport;
    }
  }

  public Service service(String id) {
    if (id == null || !id.matches("[A-Za-z0-9._-]{1,128}")) throw new IllegalArgumentException("Invalid service ID");
    var service = transport().call("GET",Coordination.BASE + "/services/" + id,null,Service.class);
    if (service == null || !id.equals(service.id()) || service.expiresAt() <= System.currentTimeMillis())
      throw new IllegalStateException("An active service lease is required");
    return service;
  }

  public Snapshot snapshot(Scan scan) { return transport().call("POST",Coordination.BASE + "/snapshot",scan,Snapshot.class); }
  public Changes watch(Watch watch) { return transport().call("POST",Coordination.BASE + "/watch",watch,Changes.class); }
  public Twin placement(UUID twin) {
    return transport().call("GET",Coordination.BASE + "/placements/" + twin,null,Twin.class);
  }
  public synchronized Twin place(Twin twin) {
    return transport().call("POST",Coordination.BASE + "/placements",Map.of("incarnation",incarnation,"twin",twin),Twin.class);
  }

  public synchronized Writer enrollWriter(Twin twin,String storageWitness) {
    var expected = new Writer(twin,incarnation,storageWitness);
    var result = transport().call("POST",Coordination.BASE + "/writers",expected,Writer.class);
    if (!expected.equals(result)) throw new IllegalStateException("The enrolled writer differs from the requested placement");
    return result;
  }
  public synchronized Writer writer(UUID twin) {
    var result = transport().call("POST",Coordination.BASE+"/writers/current",Map.of("twin",twin,"incarnation",incarnation),Writer.class);
    if (result == null || !twin.equals(result.placement().twin()) || !incarnation.equals(result.incarnation()))
      throw new IllegalStateException("The writer belongs to another process");
    return result;
  }
  public synchronized void retire(Writer writer) {
    var receipt = transport().call("POST",Coordination.BASE+"/writers/retire",writer,Writer.class);
    if (!writer.equals(receipt)) throw new IllegalStateException("Could not confirm the retired placement");
  }
  public synchronized Handoff prepare(UUID request,UUID twin,long expectedEpoch) {
    var result = transport().call("POST",Coordination.BASE+"/handoffs/prepare",new Claim(request,twin,expectedEpoch,incarnation),Handoff.class);
    if (result == null || !request.equals(result.request()) || !twin.equals(result.predecessor().placement().twin())
        || result.predecessor().placement().epoch()!=expectedEpoch || !twin.equals(result.successor().placement().twin())
        || result.successor().placement().epoch()!=Math.addExact(expectedEpoch,1))
      throw new IllegalStateException("The ownership ticket differs from the requested handoff");
    return result;
  }
  public synchronized Writer confirm(Handoff handoff) {
    var before = handoff.predecessor().placement();
    var result = transport().call("POST",Coordination.BASE+"/handoffs/confirm",
        new Claim(handoff.request(),before.twin(),before.epoch(),incarnation),Writer.class);
    if (!handoff.successor().equals(result)) throw new IllegalStateException("CDS did not confirm the selected writer");
    return result;
  }

  public synchronized Service renew(String id,Set<String> protocols,boolean ready,int seconds) {
    if (!started) {
      predecessor = transport().call("GET",Coordination.BASE + "/registration",null,UUID.class);
      started = true;
    }
    try {
      var registered = transport().call("POST",Coordination.BASE + "/registration",
          new Registration(incarnation,predecessor,protocols,ready,seconds),Service.class);
      if (registered == null || !id.equals(registered.id()) || !incarnation.equals(registered.incarnation()))
        throw new IllegalStateException("The CDS credential belongs to a different service");
      return registered;
    } catch (FederationHttp.Failure failure) {
      if (failure.status == 409 && incarnation.equals(transport().call("GET",Coordination.BASE + "/registration",null,UUID.class))) {
        // This instance lost its own lease. A lease held by a newer process cannot be taken back.
        predecessor = incarnation;
        incarnation = UUID.randomUUID();
      }
      throw failure;
    }
  }

  public synchronized void withdraw() {
    if (started) transport().call("DELETE",Coordination.BASE + "/registration/" + incarnation,null,Void.class);
  }
  @Override public synchronized void close() {
    closed=true;
    if (transport!=null) transport.close();
  }
}
