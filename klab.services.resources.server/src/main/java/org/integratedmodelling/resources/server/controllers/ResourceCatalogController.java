package org.integratedmodelling.resources.server.controllers;

import java.security.Principal;
import java.util.ConcurrentModificationException;
import java.util.List;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.resources.ResourceGeometry;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.resources.ResourceCatalog;
import org.integratedmodelling.resources.server.ResourcesServer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.multipart.MultipartFile;

@RestController
@Secured(Role.USER)
@RequestMapping(ServicesAPI.API_BASE + "/resource-catalog")
public class ResourceCatalogController {
  private static final int SEARCH_LIMIT = 25;
  private final ResourcesServer server;

  public record GeometryRequest(String encoding, ResourceGeometry.Timeline time) {}

  public ResourceCatalogController(ResourcesServer server) {
    this.server = server;
  }

  @GetMapping
  public List<ResourceCatalog.Hit> search(@RequestParam(defaultValue = "") String q, Principal principal) {
    if (q.length() > 200) throw new KlabIllegalArgumentException("Search terms must be at most 200 characters");
    return server.klabService().searchResourceCatalog(q.strip(), SEARCH_LIMIT, user(principal));
  }

  @GetMapping("/resource")
  public ResourceCatalog.Detail resource(@RequestParam String urn, Principal principal) {
    var resource = server.klabService().catalogResource(urn, user(principal));
    if (resource == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Resource unavailable");
    return resource;
  }

  @PostMapping("/geometry")
  public ResourceGeometry.Preview geometry(@RequestBody GeometryRequest request, Principal principal) {
    user(principal);
    try {
      var geometry = Geometry.create(request.encoding() == null || request.encoding().isBlank()
          ? "X" : request.encoding());
      if (request.time() != null) geometry = ResourceGeometry.updateTime(geometry, request.time());
      return ResourceGeometry.preview(geometry);
    } catch (RuntimeException invalid) {
      throw new KlabIllegalArgumentException("Invalid geometry: " + invalid.getMessage(), invalid);
    }
  }

  @PutMapping("/resource")
  public ResourceSet save(@RequestParam String urn, @RequestBody ResourceCatalog.Edit edit, Principal principal) {
    if (edit.revision() == null) throw new KlabIllegalArgumentException("A resource revision is required");
    return server.klabService().saveCatalogResource(urn, edit, List.of(), user(principal));
  }

  @PostMapping(value = "/resource", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResourceSet saveWithFiles(@RequestParam String urn,
      @RequestPart("edit") ResourceCatalog.Edit edit, @RequestPart("files") List<MultipartFile> files,
      Principal principal) {
    if (edit.revision() == null) throw new KlabIllegalArgumentException("A resource revision is required");
    var scope = user(principal);
    var uploads = files.stream()
        .map(file -> new ResourceCatalog.Upload(file.getOriginalFilename(), file::getInputStream)).toList();
    return server.klabService().saveCatalogResource(urn, edit, uploads, scope);
  }

  @PutMapping("/access")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void access(@RequestParam String urn, @RequestBody ResourceCatalog.AccessEdit edit, Principal principal) {
    server.klabService().updateCatalogAccess(urn, edit, user(principal));
  }

  @DeleteMapping("/resource")
  public ResourceSet delete(@RequestParam String urn, @RequestParam(required = false) String version,
      @RequestParam long timestamp, Principal principal) {
    return server.klabService().deleteCatalogResource(urn,
        new ResourceCatalog.Revision(version, timestamp), user(principal));
  }

  @ExceptionHandler(KlabResourceAccessException.class)
  public ProblemDetail forbidden(KlabResourceAccessException failure) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, failure.getMessage());
  }

  @ExceptionHandler(KlabIllegalArgumentException.class)
  public ProblemDetail invalid(KlabIllegalArgumentException failure) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, failure.getMessage());
  }

  @ExceptionHandler(ConcurrentModificationException.class)
  public ProblemDetail conflict(ConcurrentModificationException failure) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, failure.getMessage());
  }

  private UserScope user(Principal principal) {
    if (principal instanceof EngineAuthorization authorization
        && authorization.getScope() instanceof UserScope scope
        && scope.getUser() != null && !scope.getUser().isAnonymous()
        && scope.getUser().getUsername() != null && !scope.getUser().getUsername().isBlank()) return scope;
    throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Sign in to browse the resource catalog");
  }
}
