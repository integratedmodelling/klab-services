package org.integratedmodelling.klab.services.application.controllers;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.integratedmodelling.common.services.federation.HubDelegations;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation;
import org.integratedmodelling.klab.services.application.ServiceNetworkedInstance;
import org.integratedmodelling.klab.services.application.security.FederationCertificates;
import org.integratedmodelling.klab.services.federation.DependencyAccess;
import org.integratedmodelling.klab.services.federation.DependencyProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name="klab.federation.delegations.dependency-policy")
public final class DelegatedDependencyController implements AutoCloseable {
  private static final ObjectMapper JSON = new ObjectMapper()
      .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
  private final ServiceNetworkedInstance<?> server;
  private final HubDelegations hub;
  private final DependencyAccess access;

  public DelegatedDependencyController(ServiceNetworkedInstance<?> server,
      @Value("${klab.federation.delegations.hub}") URI endpoint,
      @Value("${klab.federation.delegations.issuer}") String issuer,
      @Value("${klab.federation.delegations.dependency-policy}") String policy) {
    this.server = server;
    this.hub = new HubDelegations(endpoint,issuer);
    this.access = new DependencyAccess(Path.of(policy),check -> hub.inspect(check,server.klabService().serviceId()));
  }

  @PostMapping(value=TwinDelegation.DEPENDENCY_PATH,produces=MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<byte[]> read(HttpServletRequest transport) throws IOException {
    if (!(server.klabService() instanceof DependencyProvider provider)) throw new SourceExport.Failure(SourceExport.Reason.NOT_FOUND);
    var certificate = FederationCertificates.fingerprint(transport);
    if (certificate==null) throw DependencyAccess.denied();
    var bytes = transport.getInputStream().readNBytes(16385);
    if (bytes.length>16384) throw new SourceExport.Failure(SourceExport.Reason.TOO_LARGE);
    TwinDelegation.DependencyRead request;
    try { request = JSON.readValue(bytes,TwinDelegation.DependencyRead.class); }
    catch (com.fasterxml.jackson.core.JsonProcessingException invalid) { throw new SourceExport.Failure(SourceExport.Reason.INVALID); }
    if (request==null) throw new SourceExport.Failure(SourceExport.Reason.INVALID);
    try {
      var reply = access.read(server.klabService(),provider,request,certificate);
      var body = Utils.Json.asString(reply).getBytes(StandardCharsets.UTF_8);
      if (body.length>524288) throw new SourceExport.Failure(SourceExport.Reason.TOO_LARGE);
      return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    } catch (SecurityException denied) { throw DependencyAccess.denied(); }
  }

  @Override public void close() { hub.close(); }
}
