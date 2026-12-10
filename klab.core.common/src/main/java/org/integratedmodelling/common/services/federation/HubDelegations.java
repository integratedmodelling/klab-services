package org.integratedmodelling.common.services.federation;

import java.net.URI;
import java.util.UUID;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.*;

/** Uses the configured Hub for every decision. The source supplies the coordinator's TLS fingerprint. */
public final class HubDelegations implements AutoCloseable {
  private final FederationHttp transport;
  private final String issuer;

  public HubDelegations(URI hub,String issuer) {
    if (issuer == null || issuer.isBlank()) throw new IllegalArgumentException("A trusted Hub issuer is required");
    transport = new FederationHttp(hub);
    this.issuer = issuer;
  }
  public Issued issue(Issue request,String keycloakAccessToken) {
    // The v1 Hub reader rejects additional fields, including an empty dependency list.
    Object body = request.version()==1 ? java.util.Map.of("version",1,"requestId",request.requestId(),"host",request.host(),
        "context",request.context(),"expires",request.expires(),"sources",request.sources()) : request;
    var reply = transport.call("POST",TwinDelegation.HUB_PATH,body,Issued.class,"Bearer " + keycloakAccessToken);
    if (reply == null || !request.requestId().equals(reply.grant()) || request.expires() != reply.expires())
      throw new IllegalStateException("The Hub grant does not match the request");
    return reply;
  }
  public void revoke(UUID grant,String keycloakAccessToken) {
    transport.call("DELETE",TwinDelegation.HUB_PATH + "/" + grant,null,Void.class,"Bearer " + keycloakAccessToken);
  }
  public Decision inspect(Check check,String sourceRuntime) {
    var decision = transport.call("POST",TwinDelegation.HUB_PATH + "/inspect",check,Decision.class);
    if (decision == null || !check.grant().equals(decision.grant()) || !issuer.equals(decision.issuer())
        || !check.context().equals(decision.context()) || decision.permission() != check.permission()
        || decision.subject() == null || decision.subject().isBlank() || decision.host() == null || decision.host().isBlank()
        || decision.expires() <= System.currentTimeMillis() || decision.selection() == null
        || !decision.selection().permissions().contains(check.permission())
        || !decision.selection().source().identifies(sourceRuntime,check.sourceContext()))
      throw new IllegalStateException("The Hub did not authorize this source operation");
    return decision;
  }
  @Override public void close() { transport.close(); }
  public DependencyDecision inspect(DependencyCheck request,String provider) {
    var decision = transport.call("POST",TwinDelegation.HUB_PATH+"/inspect-dependency",request,DependencyDecision.class);
    if (decision == null || !request.grant().equals(decision.grant()) || !issuer.equals(decision.issuer())
        || !request.context().equals(decision.context()) || !provider.equals(request.dependency().provider())
        || !request.dependency().equals(decision.dependency()) || decision.expires()<=System.currentTimeMillis()
        || decision.subject()==null || decision.subject().isBlank() || decision.host()==null || decision.host().isBlank())
      throw new IllegalStateException("The Hub did not authorize this dependency revision");
    return decision;
  }
}
