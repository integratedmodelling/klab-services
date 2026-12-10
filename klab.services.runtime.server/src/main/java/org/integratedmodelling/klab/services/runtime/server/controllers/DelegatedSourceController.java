package org.integratedmodelling.klab.services.runtime.server.controllers;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.security.Principal;
import java.util.UUID;
import org.integratedmodelling.common.services.federation.FederationHttp;
import org.integratedmodelling.common.services.federation.HubDelegations;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceValues;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.*;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.runtime.server.RuntimeServer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name="klab.federation.delegations.hub")
public class DelegatedSourceController implements AutoCloseable {
  private static final ObjectMapper JSON = new ObjectMapper()
      .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
          DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
      .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
      .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
  private final RuntimeServer server;
  private final HubDelegations hub;

  public DelegatedSourceController(RuntimeServer server,@Value("${klab.federation.delegations.hub}") URI endpoint,
      @Value("${klab.federation.delegations.issuer}") String issuer) {
    this.server = server;
    hub = new HubDelegations(endpoint,issuer);
  }

  private static <T> T body(String json,Class<T> type) {
    try {
      if (json != null && json.length() <= 32768) {
        var parsed = JSON.readValue(json,type);
        if (parsed != null) return parsed;
      }
    } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
      throw new SourceExport.Failure(SourceExport.Reason.INVALID);
    }
    throw new SourceExport.Failure(SourceExport.Reason.INVALID);
  }
  @Secured(Role.USER) @PutMapping(ServicesAPI.RUNTIME.SOURCE_POLICY)
  public ResponseEntity<Void> set(@PathVariable("id") String id,@PathVariable("grant") UUID grant,@RequestBody String json,Principal principal) {
    server.klabService().setSourcePolicy(id,grant,body(json,Policy.class),RuntimeDashboardController.requester(principal));
    return ResponseEntity.noContent().build();
  }
  @Secured(Role.USER) @DeleteMapping(ServicesAPI.RUNTIME.SOURCE_POLICY)
  public ResponseEntity<Void> revoke(@PathVariable("id") String id,@PathVariable("grant") UUID grant,Principal principal) {
    server.klabService().setSourcePolicy(id,grant,null,RuntimeDashboardController.requester(principal));
    return ResponseEntity.noContent().build();
  }
  private Decision decision(UUID grant,String context,String sourceContext,Permission permission,HttpServletRequest request) {
    var certificate = DelegatedSourceSecurity.certificate(request);
    if (certificate == null) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    if (grant == null || context == null || sourceContext == null || permission == null)
      throw new SourceExport.Failure(SourceExport.Reason.INVALID);
    try {
      return hub.inspect(new Check(grant,certificate,context,sourceContext,permission),server.klabService().serviceId());
    } catch (FederationHttp.Failure failure) {
      if (failure.status == 401 || failure.status == 403 || failure.status == 404)
        throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
      throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
    }
  }

  @PostMapping(ServicesAPI.RUNTIME.DELEGATED_EXPORT)
  public ResponseEntity<SourceExport.Reply> export(@RequestBody String json,HttpServletRequest tls) {
    var call = body(json,Export.class);
    if (call.request() == null || !server.klabService().serviceId().equals(call.request().source().runtimeId()))
      throw new SourceExport.Failure(SourceExport.Reason.INVALID);
    var authority = decision(call.grant(),call.context(),call.request().source().contextId(),Permission.HEADERS,tls);
    var reply = server.klabService().getMainKnowledgeGraph().delegatedExport(call.request(),authority);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reply);
  }
  @PostMapping(ServicesAPI.RUNTIME.DELEGATED_VALUES)
  public ResponseEntity<SourceValues.Window> values(@RequestBody String json,HttpServletRequest tls) {
    var call = body(json,Values.class);
    if (call.request() == null || !server.klabService().serviceId().equals(call.request().source().runtimeId()))
      throw new SourceExport.Failure(SourceExport.Reason.INVALID);
    var window = server.klabService().readDelegatedValues(call.request(),call.sequence(),() ->
        decision(call.grant(),call.context(),call.request().source().contextId(),Permission.VALUES,tls));
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(window);
  }
  @PostMapping(ServicesAPI.RUNTIME.DELEGATED_AUTHORIZATION)
  public ResponseEntity<Decision> authorization(@RequestBody String json,HttpServletRequest tls) {
    var call = body(json,Authorization.class);
    var authority = decision(call.grant(),call.context(),call.sourceContext(),call.permission(),tls);
    server.klabService().getMainKnowledgeGraph().checkSourcePolicy(authority);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(authority);
  }
  @PostMapping(ServicesAPI.RUNTIME.DELEGATED_PROVENANCE)
  public ResponseEntity<SourceValues.Evidence> provenance(@RequestBody String json,HttpServletRequest tls) {
    var call = body(json,Provenance.class);
    var revision = call.revision();
    if (revision == null || !server.klabService().serviceId().equals(revision.source().runtimeId()))
      throw new SourceExport.Failure(SourceExport.Reason.INVALID);
    var authority = decision(call.grant(),call.context(),revision.source().contextId(),Permission.PROVENANCE,tls);
    var evidence = server.klabService().getMainKnowledgeGraph().productionEvidence(call,authority);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(evidence);
  }
  @Override public void close() { hub.close(); }
}
