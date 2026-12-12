package org.integratedmodelling.klab.services.runtime.server.controllers;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.security.Principal;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.resolver.objects.ResolutionRequest;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinLinkPolicy;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceValues;
import org.integratedmodelling.klab.api.services.runtime.objects.Coordination;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.services.runtime.server.RuntimeServer;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Secured(Role.USER)
public class RuntimeTwinCompositionController {
  // Ignoring an unknown selection field could widen the authorized export the caller requested.
  private static final ObjectReader REQUEST = new ObjectMapper().readerFor(TwinComposition.class)
      .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .with(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
      .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
  private final RuntimeServer server;
  private static final ObjectReader EXPORT = REQUEST.forType(SourceExport.Request.class)
      .with(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS, DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
      .with(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

  public RuntimeTwinCompositionController(RuntimeServer server) {
    this.server = server;
  }

  @PostMapping(ServicesAPI.RUNTIME.COMPOSITION_OBSERVATION)
  public ResponseEntity<Observation> observe(@RequestBody ResolutionRequest request, Principal principal) {
    if (!(principal instanceof EngineAuthorization auth))
      throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    var scope = auth.getScope(ContextScope.class);
    if (!(scope instanceof ServiceContextScope composition) || !composition.isProjected()
        || request == null || request.getObservation() == null || request.getResolutionConstraints() == null)
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"A composed context and an observation are required");
    var selected = composition.withResolutionConstraints(request.getResolutionConstraints().toArray(ResolutionConstraint[]::new));
    try {
      var completed = server.klabService().submit(request.getObservation(),selected).join();
      return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(completed);
    } catch (java.util.concurrent.CompletionException failure) {
      if (failure.getCause() instanceof RuntimeException cause) throw cause;
      throw failure;
    }
  }

  @PostMapping(ServicesAPI.RUNTIME.COMPOSITION_PLACEMENT)
  public ResponseEntity<Coordination.Twin> placement(
      @PathVariable("id") java.util.UUID request,Principal principal) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
        server.klabService().enrollCompositionPlacement(request,RuntimeDashboardController.requester(principal)));
  }

  @Secured(Role.ADMINISTRATOR)
  @PostMapping(ServicesAPI.RUNTIME.COMPOSITION_HANDOFF)
  public ResponseEntity<Coordination.Twin> handoff(@RequestBody String json, Principal principal)
      throws JsonProcessingException {
    var claim = EXPORT.forType(Coordination.Transfer.class).<Coordination.Transfer>readValue(json);
    if (claim == null)
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
        server.klabService().acceptCompositionHandoff(claim,RuntimeDashboardController.requester(principal)));
  }

  @GetMapping(ServicesAPI.RUNTIME.TWIN_LINKS)
  public ResponseEntity<TwinLinkPolicy> links(@PathVariable("id") String id,Principal principal) {
    var caller=RuntimeDashboardController.requester(principal);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(server.klabService().twinLinks(id,caller));
  }

  // A reader may omit either subject or group. Keep the revision mandatory even on first write.
  private record LinkUpdate(Long revision,java.util.List<TwinLinkPolicy.Rule> rules) {}

  @PostMapping(value=ServicesAPI.RUNTIME.TWIN_LINKS,consumes=MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<TwinLinkPolicy> links(@PathVariable("id") String id,@RequestBody String body,Principal principal)
      throws JsonProcessingException {
    var caller=RuntimeDashboardController.requester(principal);
    if (body.length()>262144) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
    var update=EXPORT.forType(LinkUpdate.class).<LinkUpdate>readValue(body);
    if (update==null || update.revision()==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    final TwinLinkPolicy policy;
    try { policy=new TwinLinkPolicy(update.revision(),update.rules()); }
    catch (IllegalArgumentException invalid) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST,invalid.getMessage()); }
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(server.klabService().setTwinLinks(id,policy,caller));
  }

  @GetMapping(ServicesAPI.RUNTIME.COMPOSITION_SOURCE)
  public ResponseEntity<TwinComposition.SourceHeader> sourceHeader(
      @PathVariable("id") String contextId, Principal principal) {
    var caller = RuntimeDashboardController.requester(principal);
    var runtime = server.klabService();
    var configuration = runtime.getConfiguration(contextId, caller);
    if (configuration == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    var commitment = configuration.getWorldviewCommitment();
    var header = new TwinComposition.SourceHeader(TwinComposition.VERSION, runtime.serviceId(),
        configuration.getId(), commitment == null ? null : commitment.fingerprint());
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(header);
  }

  @PostMapping(value = ServicesAPI.RUNTIME.COMPOSE_CONTEXTS, consumes = MediaType.APPLICATION_JSON_VALUE)
  public TwinComposition.Activated compose(@RequestBody String body, Principal principal)
      throws JsonProcessingException {
    var caller = RuntimeDashboardController.requester(principal);
    TwinComposition request = REQUEST.readValue(body);
    if (request == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing composition request");
    var runtime = server.klabService();
    if (!request.hostId().equals(runtime.serviceId()))
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Send the request to its selected coordinator");
    try {
      var result = runtime.composeContexts(request, caller);
      request.activatedContextId(result);
      return result;
    } catch (UnsupportedOperationException unavailable) {
      throw new ResponseStatusException(HttpStatus.NOT_IMPLEMENTED, unavailable.getMessage(), unavailable);
    }
  }

  @ExceptionHandler({HttpMessageNotReadableException.class, JsonProcessingException.class})
  public ResponseEntity<ProblemDetail> invalidRequest() {
    return ResponseEntity.badRequest().body(
        ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Invalid twin composition request or version"));
  }

  @GetMapping(ServicesAPI.RUNTIME.COMPOSITION_OUTCOME)
  public ResponseEntity<TwinComposition.Outcome> outcome(@PathVariable("id") java.util.UUID id, Principal principal) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
        server.klabService().compositionOutcome(id, RuntimeDashboardController.requester(principal)));
  }

  @DeleteMapping(ServicesAPI.RUNTIME.COMPOSITION_OUTCOME)
  public ResponseEntity<Void> delete(@PathVariable("id") java.util.UUID id, Principal principal) {
    server.klabService().deleteComposition(id, RuntimeDashboardController.requester(principal));
    return ResponseEntity.noContent().build();
  }

  @PostMapping(ServicesAPI.RUNTIME.COMPOSITION_REFRESH)
  public ResponseEntity<TwinComposition.Outcome> refresh(@PathVariable("id") java.util.UUID id, Principal principal) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
        server.klabService().refreshComposition(id, RuntimeDashboardController.requester(principal)));
  }
  private record Bind(java.util.UUID grant,java.util.List<org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Dependency> dependencies) {}
  @PostMapping(ServicesAPI.RUNTIME.COMPOSITION_VALUES)
  public ResponseEntity<SourceValues.Window> projectedValues(@PathVariable("id") java.util.UUID id,@RequestBody String body,Principal principal)
      throws JsonProcessingException {
    var request = EXPORT.forType(SourceValues.InProjection.class).<SourceValues.InProjection>readValue(body);
    if (request == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
        server.klabService().readCompositionValues(id,request,RuntimeDashboardController.requester(principal)));
  }
  @PostMapping(ServicesAPI.RUNTIME.COMPOSITION_PAST_VALUES)
  public ResponseEntity<SourceValues.Window> pastValues(@PathVariable("id") java.util.UUID id,@RequestBody String body,Principal principal)
      throws JsonProcessingException {
    var range = EXPORT.forType(SourceValues.InProjection.class).<SourceValues.InProjection>readValue(body);
    if (range==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
        server.klabService().readCompositionHistoricalValues(id,range,RuntimeDashboardController.requester(principal)));
  }

  @PostMapping(ServicesAPI.RUNTIME.COMPOSITION_PAST_PROVENANCE)
  public ResponseEntity<SourceValues.Evidence> pastEvidence(@PathVariable("id") java.util.UUID id,@RequestBody String body,Principal principal)
      throws JsonProcessingException {
    var revision = EXPORT.forType(SourceValues.ProjectedRevision.class).<SourceValues.ProjectedRevision>readValue(body);
    if (revision==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
        server.klabService().readCompositionHistoricalEvidence(id,revision,RuntimeDashboardController.requester(principal)));
  }

  @PostMapping(ServicesAPI.RUNTIME.COMPOSITION_DELEGATION)
  public ResponseEntity<TwinComposition.Outcome> bind(@PathVariable("id") java.util.UUID id,@RequestBody String body,Principal principal)
      throws JsonProcessingException {
    Bind bind = REQUEST.forType(Bind.class).readValue(body);
    if (bind == null || bind.grant() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    try {
      var caller = RuntimeDashboardController.requester(principal);
      if (bind.dependencies()!=null) return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
          server.klabService().bindCompositionDependencies(id,new org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Binding(
              bind.grant(),bind.dependencies()),caller));
      return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
          server.klabService().bindCompositionDelegation(id,bind.grant(),caller));
    } catch (UnsupportedOperationException disabled) { throw new ResponseStatusException(HttpStatus.NOT_IMPLEMENTED); }
  }

  @PostMapping(ServicesAPI.RUNTIME.COMPOSITION_PROVENANCE)
  public ResponseEntity<SourceValues.Evidence> provenance(@PathVariable("id") java.util.UUID id,@RequestBody String body,Principal principal)
      throws JsonProcessingException {
    var request = EXPORT.forType(SourceValues.ProjectedRevision.class).<SourceValues.ProjectedRevision>readValue(body);
    if (request == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
        server.klabService().readCompositionEvidence(id,request,RuntimeDashboardController.requester(principal)));
  }

  @PostMapping(ServicesAPI.RUNTIME.COMPOSITION_INPUTS)
  public ResponseEntity<SourceValues.VerifiedInputs> verifyInputs(@PathVariable("id") java.util.UUID id,
      @RequestBody String body, Principal principal) throws JsonProcessingException {
    var inputs = EXPORT.forType(SourceValues.Inputs.class).<SourceValues.Inputs>readValue(body);
    if (inputs == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
        server.klabService().verifyCompositionInputs(id,inputs,RuntimeDashboardController.requester(principal)));
  }

  @PostMapping(ServicesAPI.RUNTIME.COMPOSITION_CALCULATE)
  public ResponseEntity<SourceValues.CalculatedWindow> calculate(@PathVariable("id") java.util.UUID id,@RequestBody String body,Principal principal)
      throws JsonProcessingException {
    var request = EXPORT.forType(SourceValues.Calculation.class).<SourceValues.Calculation>readValue(body);
    if (request==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
        server.klabService().calculateCompositionWindow(id,request,RuntimeDashboardController.requester(principal)));
  }

  @PostMapping(ServicesAPI.RUNTIME.COMPOSITION_RESULTS)
  public ResponseEntity<SourceValues.ResultVersion> publish(@PathVariable("id") java.util.UUID id,@RequestBody String body,Principal principal)
      throws JsonProcessingException {
    var request=EXPORT.forType(SourceValues.Output.class).<SourceValues.Output>readValue(body);
    if (request==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
        server.klabService().publishCompositionResult(id,request,RuntimeDashboardController.requester(principal)));
  }

  @PostMapping(ServicesAPI.RUNTIME.COMPOSITION_READ_RESULT)
  public ResponseEntity<SourceValues.RetainedResult> readResult(@PathVariable("id") java.util.UUID id,@RequestBody String body,Principal principal)
      throws JsonProcessingException {
    var request=EXPORT.forType(SourceValues.ResultLookup.class).<SourceValues.ResultLookup>readValue(body);
    if (request==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
        server.klabService().readCompositionResult(id,request,RuntimeDashboardController.requester(principal)));
  }

  @GetMapping(value = ServicesAPI.RUNTIME.COMPOSITION_SOURCE, params = "exportVersion")
  public ResponseEntity<SourceExport.Reply> describe(@PathVariable("id") String id,
      @RequestParam("exportVersion") int version, Principal principal) {
    var caller = RuntimeDashboardController.requester(principal);
    if (version != SourceExport.VERSION) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    var source = new TwinComposition.Source(server.klabService().serviceId(), id, java.util.List.of(), null);
    return export(new SourceExport.Request(version, SourceExport.Operation.DESCRIBE, source, null,
        null, null, null, 0), caller);
  }

  @PostMapping(value = ServicesAPI.RUNTIME.SOURCE_EXPORT, consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<SourceExport.Reply> sourceExport(@RequestBody String body, Principal principal)
      throws JsonProcessingException {
    var caller = RuntimeDashboardController.requester(principal);
    SourceExport.Request request = EXPORT.readValue(body);
    if (request == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    return export(request, caller);
  }

  @PostMapping(value = ServicesAPI.RUNTIME.SOURCE_VALUES, consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<SourceValues.Window> readValues(@RequestBody String body, Principal principal)
      throws JsonProcessingException {
    var caller = RuntimeDashboardController.requester(principal);
    SourceValues.Request request = EXPORT.forType(SourceValues.Request.class).readValue(body);
    if (request == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    try {
      return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(server.klabService().readSourceValues(request,caller));
    } catch (UnsupportedOperationException unsupported) {
      throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,unsupported.getMessage(),unsupported);
    } catch (IllegalArgumentException | IndexOutOfBoundsException invalid) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid source window",invalid);
    }
  }

  private ResponseEntity<SourceExport.Reply> export(SourceExport.Request request,
      org.integratedmodelling.klab.api.scope.UserScope caller) {
    try {
      var reply = server.klabService().exportSource(request, caller);
      return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reply);
    } catch (UnsupportedOperationException unavailable) {
      throw new ResponseStatusException(HttpStatus.NOT_IMPLEMENTED, unavailable.getMessage(), unavailable);
    }
  }

}
