package org.integratedmodelling.common.services.federation;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.services.runtime.objects.*;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.*;

/** Service-to-source calls use mTLS and a Hub reference. No user credential survives a request. */
public final class DelegatedSources implements AutoCloseable {
  private final Function<String,URI> route;
  private final Function<Dependency,URI> providers;
  private final Map<URI,FederationHttp> transports = new ConcurrentHashMap<>();

  public DelegatedSources(Function<String,URI> route,Function<Dependency,URI> providers) {
    this.route = route;
    this.providers = providers;
  }
  /** Service-to-provider read. Neither the route nor the provider type comes from an unverified URL in the grant. */
  public DependencyReply dependency(DependencyRead request) {
    try {
      var provider = transports.computeIfAbsent(providers.apply(request.dependency()),FederationHttp::new);
      var reply = provider.call("POST",TwinDelegation.DEPENDENCY_PATH,request,DependencyReply.class);
      if (reply==null) throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
      return reply.verify(request);
    } catch (FederationHttp.Failure failure) { throw sourceFailure(failure); }
  }
  private FederationHttp transport(String id) { return transports.computeIfAbsent(route.apply(id),FederationHttp::new); }

  public Function<SourceExport.Request,SourceExport.Reply> exchange(String context,UUID grant) {
    var peers = new HashMap<String,FederationHttp>();
    return request -> {
      try {
        return peers.computeIfAbsent(request.source().runtimeId(),this::transport)
            .call("POST",ServicesAPI.RUNTIME.DELEGATED_EXPORT,new Export(grant,context,request),SourceExport.Reply.class);
      } catch (FederationHttp.Failure failure) { throw sourceFailure(failure); }
    };
  }

  // Preserve earlier request shapes when no additional approval is required.
  // A strict peer must reject an unsupported release check.
  static Map<String,Object> authorizationBody(Authorization permission) {
    var body=new java.util.LinkedHashMap<String,Object>();
    body.put("grant",permission.grant());
    body.put("context",permission.context());
    body.put("sourceContext",permission.sourceContext());
    body.put("permission",permission.permission());
    if (permission.resultReader()!=null) body.put("resultReader",permission.resultReader());
    if (!permission.resultGroups().isEmpty()) body.put("resultGroups",permission.resultGroups());
    return body;
  }

  public Decision check(String runtime,Authorization permission) {
    try {
      return transport(runtime).call("POST",ServicesAPI.RUNTIME.DELEGATED_AUTHORIZATION,authorizationBody(permission),Decision.class);
    }
    catch (FederationHttp.Failure failure) { throw sourceFailure(failure); }
  }
  public SourceValues.Window values(String context,UUID grant,SourceValues.Request request) {
    return values(context,grant,request,null);
  }
  public SourceValues.Window values(String context,UUID grant,SourceValues.Request request,Long sequence) {
    try {
      Object body = sequence==null ? Map.of("grant",grant,"context",context,"request",request) : new Values(grant,context,request,sequence);
      return transport(request.source().runtimeId()).call("POST",ServicesAPI.RUNTIME.DELEGATED_VALUES,
          body,SourceValues.Window.class).verify(request);
    } catch (FederationHttp.Failure failure) { throw sourceFailure(failure); }
  }
  public SourceValues.Evidence evidence(String context,UUID grant,SourceValues.Revision revision) {
    return evidence(context,grant,revision,null);
  }
  public SourceValues.Evidence evidence(String context,UUID grant,SourceValues.Revision revision,SourceValues.AuthorityIdentity bearer) {
    return evidence(context,grant,revision,bearer,null);
  }
  public SourceValues.Evidence evidence(String context,UUID grant,SourceValues.Revision revision,SourceValues.AuthorityIdentity bearer,Long sequence) {
    try {
      Object request = bearer==null && sequence==null ? Map.of("grant",grant,"context",context,"revision",revision)
          : new Provenance(grant,context,revision,bearer,sequence);
      return transport(revision.source().runtimeId()).call("POST",ServicesAPI.RUNTIME.DELEGATED_PROVENANCE,
          request,SourceValues.Evidence.class).verify(revision,bearer);
    } catch (FederationHttp.Failure failure) { throw sourceFailure(failure); }
  }
  private static SourceExport.Failure sourceFailure(FederationHttp.Failure failure) {
    return new SourceExport.Failure(switch (failure.status) {
      case 400 -> SourceExport.Reason.INVALID;
      case 401,403 -> SourceExport.Reason.FORBIDDEN;
      case 404 -> SourceExport.Reason.NOT_FOUND;
      case 409 -> SourceExport.Reason.GENERATION;
      case 410 -> SourceExport.Reason.EXPIRED;
      case 422 -> SourceExport.Reason.SELECTION;
      case 429 -> SourceExport.Reason.LEASE_LIMIT;
      default -> SourceExport.Reason.UNAVAILABLE;
    });
  }
  @Override public void close() { transports.values().forEach(FederationHttp::close); }
}
