package org.integratedmodelling.klab.services.reasoner.controllers;

import java.security.Principal;
import java.util.ConcurrentModificationException;
import java.util.NoSuchElementException;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.services.Authority;
import org.integratedmodelling.klab.services.reasoner.ReasonerServer;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class AuthorityPreviewController {
  private final ReasonerServer reasoner;
  public AuthorityPreviewController(ReasonerServer reasoner) { this.reasoner = reasoner; }

  @PostMapping(value = ServicesAPI.REASONER.AUTHORITY_PREVIEW, consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<?> preview(@PathVariable("authority") String authority, @PathVariable("page") String page,
      @RequestBody String json, @RequestParam(name = "refresh", defaultValue = "false") boolean refresh, Principal principal) {
    var scope = AuthoritySearchController.authorizedScope(principal);
    try {
      String result = reasoner.klabService().previewAuthority(authority, page, json, refresh, scope);
      return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_JSON).body(result);
    } catch (Authority.PreviewInputException invalid) {
      return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PROBLEM_JSON)
          .body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, invalid.getMessage()));
    } catch (SecurityException denied) {
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Authority access denied");
    } catch (NoSuchElementException | UnsupportedOperationException absent) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Authority preview unavailable");
    } catch (ConcurrentModificationException stale) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "The authority binding has changed");
    } catch (IllegalArgumentException invalid) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid authority preview request");
    } catch (IllegalStateException unavailable) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Authority preview unavailable");
    }
  }
}
