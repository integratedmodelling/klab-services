package org.integratedmodelling.resources.server.controllers;

import java.security.Principal;
import org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.integratedmodelling.resources.server.ResourcesServer;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Secured(Role.USER)
public class TwinProjectBuilderController {
  private final ResourcesServer server;

  public TwinProjectBuilderController(ResourcesServer server) {
    this.server = server;
  }

  @PostMapping(TwinProjectBuilder.PREVIEW)
  public TwinProjectBuilder.Preview preview(@RequestBody TwinProjectBuilder.Request request, Principal principal) {
    var user = requester(principal);
    try {
      return server.klabService().previewTwinProject(request, user);
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, failure.getMessage());
    }
  }

  @PostMapping(TwinProjectBuilder.CREATE)
  public TwinProjectBuilder.Created create(@RequestBody TwinProjectBuilder.Create request, Principal principal) {
    var user = requester(principal);
    try {
      return server.klabService().createTwinProject(request, user);
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, failure.getMessage());
    }
  }

  private ServiceUserScope requester(Principal principal) {
    if (principal instanceof EngineAuthorization authorization && authorization.isAuthenticated()
        && server.klabService().isLocal() && authorization.getScope() instanceof ServiceUserScope user
        && user.getType() == org.integratedmodelling.klab.api.scope.Scope.Type.USER
        && user.getUser() != null && (!user.getUser().isAnonymous() || authorization.isLocal())) return user;
    throw new ResponseStatusException(HttpStatus.FORBIDDEN);
  }
}
