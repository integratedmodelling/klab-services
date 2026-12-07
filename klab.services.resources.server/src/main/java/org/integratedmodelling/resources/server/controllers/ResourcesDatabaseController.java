package org.integratedmodelling.resources.server.controllers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.Principal;
import org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.resources.persistence.ResourcesDatabaseManager;
import org.integratedmodelling.resources.server.ResourcesServer;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/database")
@Secured(Role.ADMINISTRATOR)
public class ResourcesDatabaseController {
  public record Restore(String backup) {}

  private final ResourcesServer server;

  public ResourcesDatabaseController(ResourcesServer server) {
    this.server = server;
  }

  @GetMapping
  public ResponseEntity<ResourcesDatabaseManager.Status> status(Principal principal) throws IOException {
    return response(database(principal).status());
  }

  @PutMapping
  public ResponseEntity<ResourcesDatabaseManager.Status> configure(
      @RequestBody ResourcesDatabaseManager.Settings settings, Principal principal) throws IOException {
    return response(database(principal).configure(settings));
  }

  @PostMapping("/backup")
  public ResponseEntity<ResourcesDatabaseManager.Backup> backup(Principal principal) throws IOException {
    return response(database(principal).backup(true));
  }

  @PostMapping("/restore")
  public ResponseEntity<ResourcesDatabaseManager.Status> restore(@RequestBody Restore restore,
      Principal principal) throws IOException {
    return response(database(principal).queueRestore(restore.backup()));
  }

  @DeleteMapping("/restore")
  public ResponseEntity<ResourcesDatabaseManager.Status> cancel(Principal principal) throws IOException {
    return response(database(principal).cancelRestore());
  }

  private ResourcesDatabaseManager database(Principal principal) {
    if (!(principal instanceof EngineAuthorization authorization) || !authorization.isAuthenticated()
        || !authorization.getRoles().contains(Role.ROLE_ADMINISTRATOR)
        || !(authorization.getScope() instanceof UserScope scope)) {
      throw new KlabResourceAccessException("Service administrator required");
    }
    return server.klabService().databaseAdministration(scope);
  }

  private static <T> ResponseEntity<T> response(T value) {
    return ResponseEntity.ok().header("Cache-Control", "private, no-store").body(value);
  }

  @ExceptionHandler(KlabResourceAccessException.class)
  public ResponseEntity<Void> denied() { return ResponseEntity.status(HttpStatus.FORBIDDEN).build(); }

  @ExceptionHandler(IllegalArgumentException.class)
  public ProblemDetail invalid(IllegalArgumentException failure) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, failure.getMessage());
  }

  @ExceptionHandler({IOException.class, UncheckedIOException.class})
  public ProblemDetail unavailable() {
    return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
        "The database operation failed. Check the recovery key, backup file and server directory.");
  }
}
