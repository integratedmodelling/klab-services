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
import org.integratedmodelling.klab.api.services.resources.TableDraft;
import org.integratedmodelling.common.knowledge.ResourceGeometry;
import org.integratedmodelling.klab.api.geometry.impl.GeometryImpl;
import org.integratedmodelling.klab.api.knowledge.observation.scale.space.Envelope;
import org.integratedmodelling.klab.api.services.ResourcesService.ResourceFootprint;
import org.integratedmodelling.klab.runtime.scale.space.EnvelopeImpl;
import org.integratedmodelling.klab.runtime.scale.space.ProjectionImpl;
import org.integratedmodelling.klab.runtime.scale.space.ShapeImpl;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.resources.ResourceCatalog;
import org.integratedmodelling.klab.services.resources.library.ResourceLicensePresets;
import org.integratedmodelling.klab.services.resources.workflow.WorkflowManager;
import org.integratedmodelling.resources.server.ResourcesServer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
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
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.multipart.MultipartFile;

@RestController
@Secured(Role.USER)
@RequestMapping(ServicesAPI.RESOURCES.RESOURCE_CATALOG)
public class ResourceCatalogController {
  private static final int SEARCH_LIMIT = 25;
  private final ResourcesServer server;

  public record GeometryRequest(String encoding, ResourceGeometry.Timeline time) {}

  public record LicenseCatalog(List<ResourceLicensePresets.Preset> presets, boolean canAdd) {}

  private final CatalogPublication publication;

  public ResourceCatalogController(ResourcesServer server) {
    this.server = server;
    this.publication = new CatalogPublication(server);
  }

  @GetMapping("/tables")
  public java.util.Map<String,Object> tables(Principal principal) {
    var service = server.klabService();
    return java.util.Map.of("service", service.serviceName(), "adapters", service.tableAdapters(user(principal)));
  }

  private static List<ResourceCatalog.Upload> tableFiles(List<MultipartFile> files) {
    if (files == null || files.isEmpty()) return List.of();
    if (files.size() != 1 || files.getFirst().getSize() > 16L * 1024 * 1024)
      throw new KlabIllegalArgumentException("Choose a single table file up to 16 MiB");
    var file = files.getFirst();
    return List.of(new ResourceCatalog.Upload(file.getOriginalFilename(), file::getInputStream));
  }

  @PostMapping(value = "/tables/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public TableDraft.Preview previewTable(@RequestPart("draft") String draft,
      @RequestPart(value = "file", required = false) List<MultipartFile> files, Principal principal) {
    var scope = user(principal);
    return server.klabService().previewTableUpload(
        org.integratedmodelling.common.utils.Utils.Json.parseObject(draft, TableDraft.class), tableFiles(files), scope);
  }

  @PostMapping(value = "/tables", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResourceSet saveTable(@RequestPart("draft") String draft,
      @RequestPart(value = "file", required = false) List<MultipartFile> files, Principal principal) {
    var scope = user(principal);
    return server.klabService().saveTableUpload(
        org.integratedmodelling.common.utils.Utils.Json.parseObject(draft, TableDraft.Save.class), tableFiles(files), scope);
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

  @GetMapping("/resource/review")
  public ResponseEntity<ResourceCatalog.Review> review(@RequestParam String urn, Principal principal) {
    var review = server.klabService().catalogReview(urn, user(principal));
    if (review == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Resource unavailable");
    return ResponseEntity.ok().header("Cache-Control", "private, no-store").body(review);
  }

  @GetMapping("/licenses")
  public ResponseEntity<LicenseCatalog> licenses(Principal principal) {
    var scope = user(principal);
    var service = server.klabService();
    return ResponseEntity.ok().header("Cache-Control", "private, no-store")
        .body(new LicenseCatalog(service.resourceLicensePresets().entries(), service.canAddResourceLicense(scope)));
  }

  @PostMapping("/licenses")
  public ResourceLicensePresets.Preset addLicense(
      @RequestBody ResourceLicensePresets.Preset preset, Principal principal) {
    return server.klabService().addResourceLicense(preset, user(principal));
  }

  @PostMapping("/resource/validation")
  public List<org.integratedmodelling.klab.services.resources.ResourceCatalogValidator.Issue> validate(
      @RequestParam String urn, @RequestBody ResourceCatalog.ValidationEdit edit, Principal principal) {
    if (edit.revision() == null) throw new KlabIllegalArgumentException("A resource revision is required");
    return server.klabService().validateCatalogResource(urn, edit, user(principal));
  }

  @GetMapping("/resource/publication")
  public org.springframework.http.ResponseEntity<List<CatalogPublication.Target>> publicationTargets(
      @RequestParam String urn, Principal principal) {
    return org.springframework.http.ResponseEntity.ok().header("Cache-Control", "private, no-store")
        .body(publication.targets(urn, user(principal)));
  }

  @PostMapping("/resource/publication")
  public CatalogPublication.Accepted publish(
      @RequestParam String urn, @RequestBody CatalogPublication.Request request, Principal principal) {
    return publication.publish(urn, request, user(principal));
  }

  @GetMapping(value = "/resource/workflow-events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public ResponseEntity<SseEmitter> workflowEvents(@RequestParam String urn, Principal principal) {
    var service = server.klabService();
    if (!service.canStartResourceWorkflow(urn, user(principal))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    return WorkflowEventStream.open(service.subscribeWorkflowChanges(
        urn, org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass.RESOURCE));
  }

  @GetMapping("/resource/workflows")
  public org.springframework.http.ResponseEntity<List<org.integratedmodelling.klab.services.resources.workflow.WorkflowManager.StartOption>>
      resourceWorkflows(@RequestParam String urn, Principal principal) {
    var scope = user(principal);
    var service = server.klabService();
    if (!service.canStartResourceWorkflow(urn, scope)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    return org.springframework.http.ResponseEntity.ok().header("Cache-Control", "private, no-store")
        .body(service.workflowStartOptions(urn, org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass.RESOURCE, scope));
  }

  @ExceptionHandler(WorkflowManager.ActiveWorkflowException.class)
  public ProblemDetail activeWorkflow(WorkflowManager.ActiveWorkflowException failure) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, failure.getMessage());
  }

  @PostMapping("/resource/workflows")
  public org.integratedmodelling.klab.api.services.resources.workflow.Flow startResourceWorkflow(
      @RequestParam String urn, @RequestBody WorkspacesController.StartWorkflow request, Principal principal) {
    var scope = user(principal);
    var service = server.klabService();
    if (!service.canStartResourceWorkflow(urn, scope)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    return service.createFlow(request.workflow(),
        request.initialState(org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass.RESOURCE, urn), scope);
  }

  @PostMapping(ServicesAPI.RESOURCES.RESOURCE_CATALOG_GEOMETRY)
  public ResourceGeometry.Preview geometry(@RequestBody GeometryRequest request, Principal principal) {
    user(principal);
    try {
      var geometry = Geometry.create(request.encoding() == null || request.encoding().isBlank()
          ? "X" : request.encoding());
      if (request.time() != null) geometry = ResourceGeometry.updateTime(geometry, request.time());
      ResourceGeometry.validate(geometry);
      var footprint = ResourceGeometry.footprint(geometry);
      if (footprint == null) footprint = projectFootprint(geometry);
      return new ResourceGeometry.Preview(geometry, footprint);
    } catch (RuntimeException invalid) {
      throw new KlabIllegalArgumentException("Invalid geometry: " + invalid.getMessage(), invalid);
    }
  }

  static ResourceFootprint projectFootprint(Geometry geometry) {
    var dimension = geometry.dimension(Geometry.Dimension.Type.SPACE);
    if (dimension == null) return null;
    var parameters = dimension.getParameters();
    var projection = parameters.get(GeometryImpl.PARAMETER_SPACE_PROJECTION, String.class);
    var bounds = ResourceGeometry.encodedBounds(dimension);
    try {
      Envelope extent;
      if (bounds != null && projection != null) {
        extent = EnvelopeImpl.create(bounds[0], bounds[1], bounds[2], bounds[3],
            new ProjectionImpl(projection));
      } else {
        var shape = parameters.get(GeometryImpl.PARAMETER_SPACE_SHAPE, String.class);
        if (shape == null) return null;
        extent = (projection == null ? ShapeImpl.create(shape)
            : ShapeImpl.create(shape, new ProjectionImpl(projection))).getEnvelope();
      }
      var geographic = EnvelopeImpl.promote(extent).getJTSEnvelope()
          .transform(new ProjectionImpl("EPSG:4326").getCRS(), true);
      return ResourceGeometry.footprint(dimension, geographic.getMinX(), geographic.getMinY(),
          geographic.getMaxX(), geographic.getMaxY());
    } catch (org.geotools.api.referencing.FactoryException
        | org.geotools.api.referencing.operation.TransformException | RuntimeException unavailable) {
      return null;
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
