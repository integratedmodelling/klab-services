package org.integratedmodelling.klab.services.runtime.server.controllers;

import jakarta.servlet.http.HttpServletRequest;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.services.application.controllers.KlabWebUiController;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.util.UriComponentsBuilder;

/** Serves the browser shell. Twin data is authorized separately by RuntimeTwinViewController. */
@Controller
public class RuntimeTwinPageController {
  private final KlabWebUiController webUi;

  public RuntimeTwinPageController(KlabWebUiController webUi) {
    this.webUi = webUi;
  }

  @GetMapping(value = {"/dt/{id}", "/dt/{id}/", ServicesAPI.RUNTIME.DIGITAL_TWIN},
      produces = MediaType.TEXT_HTML_VALUE)
  public ResponseEntity<String> explorer(HttpServletRequest request,
      @PathVariable(value = "id", required = false) String id) {
    var shell = webUi.dashboard(request);
    if (!RuntimeTwinPublicationController.isPublicationKey(id)) return shell;
    return ResponseEntity.status(shell.getStatusCode()).headers(shell.getHeaders())
        .header("X-Robots-Tag", "noindex, nofollow")
        .header("Referrer-Policy", "no-referrer")
        .cacheControl(org.springframework.http.CacheControl.noStore())
        .body(shell.getBody());
  }

  @GetMapping(value = "/deployment-extent", produces = MediaType.TEXT_HTML_VALUE)
  public ResponseEntity<String> deploymentExtent(HttpServletRequest request) {
    return webUi.dashboard(request);
  }

  @GetMapping(value = {"/dt-templates/{id}", "/dt-templates/{id}/"}, produces = MediaType.TEXT_HTML_VALUE)
  public ResponseEntity<String> template(HttpServletRequest request) {
    var shell = webUi.dashboard(request);
    return ResponseEntity.status(shell.getStatusCode()).headers(shell.getHeaders())
        .header("X-Robots-Tag", "noindex, nofollow")
        .cacheControl(org.springframework.http.CacheControl.noStore())
        .body(shell.getBody());
  }

  /** Older Runtime configurations append a federated ID directly to the URL path. */
  @GetMapping(value = "/dt/{federation}/{id}", produces = MediaType.TEXT_HTML_VALUE)
  public ResponseEntity<Void> legacyFederatedLink(HttpServletRequest request,
      @PathVariable("federation") String federation, @PathVariable("id") String id) {
    var target = UriComponentsBuilder.fromPath(request.getContextPath())
        .pathSegment("dt", TwinWebId.encode(federation + "/" + id)).build().toUri();
    return ResponseEntity.status(HttpStatus.FOUND).location(target).build();
  }
}
