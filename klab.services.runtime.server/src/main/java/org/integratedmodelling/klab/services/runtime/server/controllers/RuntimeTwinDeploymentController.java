package org.integratedmodelling.klab.services.runtime.server.controllers;

import java.security.Principal;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment;
import org.integratedmodelling.klab.api.settings.DigitalTwinDefinition.PromotionPolicy;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.runtime.server.RuntimeServer;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Secured(Role.USER)
public class RuntimeTwinDeploymentController {
  private final RuntimeServer server;

  public RuntimeTwinDeploymentController(RuntimeServer server) {
    this.server = server;
  }

  @PostMapping(TwinDeployment.PREPARE)
  public TwinDeployment.Preview prepare(@RequestBody TwinDeployment.Prepare request, Principal principal) {
    var user = requester(principal, request.kind() == TwinDeployment.SourceKind.FOLDER);
    return server.klabService().projectTwinDeployments().prepare(request, user);
  }

  @PostMapping(TwinDeployment.CONFIRM)
  public TwinDeployment.Status confirm(@RequestBody TwinDeployment.Confirm request, Principal principal) {
    var user = requester(principal, false);
    return server.klabService().projectTwinDeployments().confirm(request, user);
  }

  @GetMapping(TwinDeployment.STATUS)
  public TwinDeployment.Status status(@PathVariable("id") String id, Principal principal) {
    var user = requester(principal, false);
    var status = server.klabService().projectTwinDeployments().status(id, user);
    if (status == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    return status;
  }

  @PutMapping(TwinDeployment.FEDERATED_EVENTS)
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void watch(@PathVariable("id") String id, @PathVariable("composition") String source, Principal principal) {
    server.klabService().watchComposition(id, source, true, RuntimeDashboardController.requester(principal));
  }

  @DeleteMapping(TwinDeployment.FEDERATED_EVENTS)
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void unwatch(@PathVariable("id") String id, @PathVariable("composition") String source, Principal principal) {
    server.klabService().watchComposition(id, source, false, RuntimeDashboardController.requester(principal));
  }

  @GetMapping(TwinDeployment.TEMPLATE)
  public org.springframework.http.ResponseEntity<TwinDeployment.TemplateView> template(
      @PathVariable("id") String id, @RequestParam(name = "manage", defaultValue = "false") boolean manage,
      Principal principal) {
    var user = RuntimeDashboardController.requester(principal);
    return org.springframework.http.ResponseEntity.ok()
        .cacheControl(org.springframework.http.CacheControl.noStore())
        .body(server.klabService().projectTwinDeployments().template(id, manage, user));
  }

  @PostMapping(value = TwinDeployment.TEMPLATE + "/launch", consumes = "application/json")
  public org.springframework.http.ResponseEntity<TwinDeployment.Status> launch(
      @PathVariable("id") String id, @RequestBody TwinDeployment.Launch request, Principal principal) {
    var user = RuntimeDashboardController.requester(principal);
    return org.springframework.http.ResponseEntity.ok()
        .cacheControl(org.springframework.http.CacheControl.noStore())
        .body(server.klabService().projectTwinDeployments().launch(id, request, user));
  }

  @DeleteMapping(TwinDeployment.TEMPLATE)
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void withdraw(@PathVariable("id") String id, Principal principal) {
    server.klabService().projectTwinDeployments().withdraw(id, RuntimeDashboardController.requester(principal));
  }

  @PutMapping(value = TwinDeployment.PROMOTION_POLICY, consumes = "application/json")
  public org.springframework.http.ResponseEntity<PromotionPolicy> promotionPolicy(@PathVariable("id") String id,
      @RequestBody PromotionPolicy policy, Principal principal) {
    var user = RuntimeDashboardController.requester(principal);
    return org.springframework.http.ResponseEntity.ok()
        .cacheControl(org.springframework.http.CacheControl.noStore())
        .body(server.klabService().projectTwinDeployments().setPromotionPolicy(id, policy, user));
  }

  @ExceptionHandler(IllegalArgumentException.class)
  public org.springframework.http.ResponseEntity<java.util.Map<String, String>> invalid(
      IllegalArgumentException failure) {
    return org.springframework.http.ResponseEntity.badRequest().body(java.util.Map.of(
        "message", java.util.Objects.toString(failure.getMessage(), "Invalid deployment request.")));
  }

  private ServiceUserScope requester(Principal principal, boolean localOnly) {
    if (principal instanceof EngineAuthorization authorization && authorization.isAuthenticated()
        && authorization.isLocal() && server.klabService().isLocal()
        && authorization.getScope() instanceof ServiceUserScope user
        && user.getType() == org.integratedmodelling.klab.api.scope.Scope.Type.USER
        && user.getUser() != null) return user;
    if (localOnly) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    return RuntimeDashboardController.requester(principal);
  }
}
