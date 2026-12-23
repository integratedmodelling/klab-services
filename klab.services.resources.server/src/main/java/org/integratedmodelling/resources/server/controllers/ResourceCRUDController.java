package org.integratedmodelling.resources.server.controllers;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.lang.kactors.impl.KActorsBehaviorImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimObservationStrategiesImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimOntologyImpl;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.organization.impl.ProjectImpl;
import org.integratedmodelling.klab.api.knowledge.organization.impl.WorkspaceImpl;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resources.PublicationCoordinates;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.api.services.resources.workflow.Flow;
import org.integratedmodelling.klab.api.services.resources.workflow.Workflow;
import org.integratedmodelling.klab.api.services.resources.workflow.WorkflowUrns;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.resources.storage.ReviewSubmission;
import org.integratedmodelling.klab.services.resources.ResourceCatalog;
import org.integratedmodelling.resources.server.ResourcesServer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.multipart.MultipartFile;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@Tag(
    name = "Resource management",
    description = "Retrieve, list, submit, resolve, delete, and inspect k.LAB assets")
@Secured(Role.USER)
public class ResourceCRUDController {

  @Autowired private ResourcesServer resourcesServer;

  private static final com.fasterxml.jackson.databind.ObjectWriter WORLDVIEW_JSON =
      org.integratedmodelling.common.data.jackson.JacksonConfiguration.newObjectMapper().writer();

  @GetMapping(ServicesAPI.RESOURCES.PREPARE_RESOURCE_PUBLICATION)
  public org.integratedmodelling.klab.api.knowledge.Resource prepareResourcePublication(
      @RequestParam("urn") String urn, @RequestParam("targetServiceName") String targetServiceName,
      Principal principal) {
    return preparePublication(urn, targetServiceName, null, principal);
  }

  @PostMapping(ServicesAPI.RESOURCES.PREPARE_RESOURCE_PUBLICATION)
  public org.integratedmodelling.klab.api.knowledge.Resource prepareResourcePublication(
      @RequestParam("urn") String urn, @RequestParam("targetServiceName") String targetServiceName,
      @RequestBody PublicationCoordinates coordinates, Principal principal) {
    return preparePublication(urn, targetServiceName, coordinates, principal);
  }

  private org.integratedmodelling.klab.api.knowledge.Resource preparePublication(
      String urn, String targetServiceName, PublicationCoordinates coordinates, Principal principal) {
    if (!(principal instanceof EngineAuthorization authorization)
        || !(authorization.getScope() instanceof UserScope scope))
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Sign in to prepare a resource for publication");
    try {
      var service = resourcesServer.klabService();
      return coordinates == null
          ? service.prepareResourcePublication(urn, targetServiceName, scope)
          : service.prepareResourcePublication(urn, targetServiceName, coordinates, scope);
    } catch (org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException forbidden) {
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, forbidden.getMessage(), forbidden);
    } catch (org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException invalid) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.getMessage(), invalid);
    }
  }

  @PostMapping(value = ServicesAPI.RESOURCES.PUBLISH_RESOURCE_FILES,
      consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResourceSet publishResource(@RequestParam("descriptor") String descriptor,
      @RequestPart("files") List<MultipartFile> files, Principal principal) {
    if (!(principal instanceof EngineAuthorization authorization)
        || !(authorization.getScope() instanceof UserScope scope)
        || !resourcesServer.klabService().publicationAllowed(scope))
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Publication requires create access on a certified remote Resources service");
    var resource = Utils.Json.parseObject(descriptor, ResourceImpl.class);
    var uploads = files.stream()
        .map(file -> new ResourceCatalog.Upload(file.getOriginalFilename(), file::getInputStream)).toList();
    return resourcesServer.klabService().publishResource(resource, uploads, scope);
  }

  @Operation(
      summary = "Retrieve asset",
      description = "Retrieve a k.LAB asset by its knowledge class and URN")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Asset retrieved successfully"),
    @ApiResponse(responseCode = "401", description = "Unauthorized"),
    @ApiResponse(responseCode = "403", description = "Forbidden"),
    @ApiResponse(responseCode = "404", description = "Asset not found")
  })
  @GetMapping(ServicesAPI.RESOURCES.RETRIEVE)
  public <T extends KlabAsset> @ResponseBody T retrieve(
      @Parameter(description = "URN of the asset to retrieve") @PathVariable(name = "urn")
          String urn,
      @Parameter(description = "Knowledge class of the asset")
          @PathVariable(name = "knowledgeClass")
          KlabAsset.KnowledgeClass assetClass,
      @RequestParam(name = "manifestOnly", defaultValue = "false") boolean manifestOnly,
      Principal principal) {
    var scope =
        principal instanceof EngineAuthorization authorization ? authorization.getScope() : null;

    if (scope instanceof UserScope userScope) {
      var asset = resourcesServer.klabService().retrieve(urn, assetClass.getAssetClass(), userScope);
      if (manifestOnly && asset instanceof org.integratedmodelling.klab.api.knowledge.organization.Project project) {
        var summary = new ProjectImpl();
        summary.setUrn(project.getUrn());
        summary.setManifest(project.getManifest());
        return (T) summary;
      }
      return (T) asset;
    }

    throw new KlabAuthorizationException("No valid scope in resource RETRIEVE request");
  }

  @GetMapping(ServicesAPI.RESOURCES.RETRIEVE_QUERY)
  public KlabAsset retrieveByUrn(@RequestParam String urn,
      @PathVariable KlabAsset.KnowledgeClass knowledgeClass,
      @RequestParam(name = "manifestOnly", defaultValue = "false") boolean manifestOnly, Principal principal) {
    return retrieve(urn, knowledgeClass, manifestOnly, principal);
  }

  @PutMapping(ServicesAPI.RESOURCES.SUBMIT_QUERY)
  public List<ResourceSet> submitByUrn(@RequestParam String urn,
      @PathVariable KlabAsset.KnowledgeClass knowledgeClass,
      @PathVariable ResourcesService.SubmissionMode submissionMode, @RequestBody String contents, Principal principal) {
    return submit(urn, knowledgeClass, submissionMode, contents, principal);
  }

  @PostMapping(ServicesAPI.API_BASE + "/project-review/bundles")
  public ReviewSubmission.Receipt submitReviewBundle(
      @RequestBody ReviewSubmission.Request request, Principal principal) {
    if (principal instanceof EngineAuthorization authorization
        && authorization.getScope() instanceof UserScope userScope) {
      try {
        return resourcesServer.klabService().submitReviewBundle(request, userScope);
      } catch (org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException forbidden) {
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, forbidden.getMessage(), forbidden);
      } catch (IllegalArgumentException invalid) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.getMessage(), invalid);
      }
    }
    throw new KlabAuthorizationException("No valid user scope in project review submission");
  }

  @Operation(
      summary = "List assets",
      description = "List all assets for the specified knowledge class")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Assets listed successfully"),
    @ApiResponse(responseCode = "401", description = "Unauthorized"),
    @ApiResponse(responseCode = "403", description = "Forbidden")
  })
  @GetMapping(ServicesAPI.RESOURCES.LIST)
  public <T extends KlabAsset> List<T> list(
      @Parameter(description = "Knowledge class to list") @PathVariable(name = "knowledgeClass")
          KlabAsset.KnowledgeClass assetClass,
      @RequestParam(name = "worldviewHeaders", defaultValue = "false") boolean worldviewHeaders,
      Principal principal) {

    var scope =
        principal instanceof EngineAuthorization authorization ? authorization.getScope() : null;

    if (scope instanceof UserScope userScope) {
      if (worldviewHeaders && assetClass == KlabAsset.KnowledgeClass.WORLDVIEW)
        return (List<T>) resourcesServer.klabService().listWorldviewHeaders(userScope);
      return (List<T>) resourcesServer.klabService().list(assetClass.getAssetClass(), userScope);
    }

    throw new KlabAuthorizationException("No valid scope in resource LIST request");
  }

  /** Revalidate the exact authorized representation, including diagnostics and authority metadata. */
  @GetMapping(value = ServicesAPI.RESOURCES.LIST, params = {"worldviewPoll=true", "!worldviewHeaders"})
  public void pollWorldview(
      @PathVariable("knowledgeClass") KlabAsset.KnowledgeClass assetClass,
      @RequestHeader(name = "If-None-Match", required = false) String previous,
      Principal principal, jakarta.servlet.http.HttpServletResponse response) throws java.io.IOException {
    if (assetClass != KlabAsset.KnowledgeClass.WORLDVIEW)
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    // Always perform normal access checks, component selection and authority validation first.
    byte[] body = WORLDVIEW_JSON.writeValueAsBytes(list(assetClass, false, principal));
    String tag = "\"sha256-" + org.apache.commons.codec.digest.DigestUtils.sha256Hex(body) + "\"";
    response.setHeader("Cache-Control", "private, no-cache");
    response.setHeader("ETag", tag);
    if (tag.equals(previous)) {
      response.setStatus(jakarta.servlet.http.HttpServletResponse.SC_NOT_MODIFIED);
      return;
    }
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.getOutputStream().write(body);
  }

  @Operation(summary = "Delete asset", description = "Delete a k.LAB asset by its URN")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Asset deleted successfully"),
    @ApiResponse(responseCode = "401", description = "Unauthorized"),
    @ApiResponse(responseCode = "403", description = "Forbidden"),
    @ApiResponse(responseCode = "404", description = "Asset not found")
  })
  @DeleteMapping(ServicesAPI.RESOURCES.DELETE_QUERY)
  public List<ResourceSet> deleteByUrn(
      @org.springframework.web.bind.annotation.RequestParam("urn") String urn,
      @PathVariable("knowledgeClass") KlabAsset.KnowledgeClass knowledgeClass,
      Principal principal) {
    return delete(urn, knowledgeClass, principal);
  }

  @DeleteMapping(ServicesAPI.RESOURCES.DELETE)
  public List<ResourceSet> delete(
      @Parameter(description = "URN of the asset to delete") @PathVariable(name = "urn") String urn,
      @Parameter(description = "Knowledge class of the asset")
          @PathVariable(name = "knowledgeClass")
          KlabAsset.KnowledgeClass knowledgeClass,
      Principal principal) {

    var scope =
        principal instanceof EngineAuthorization authorization ? authorization.getScope() : null;

    if (scope instanceof UserScope userScope) {
      try {
        return resourcesServer.klabService().delete(urn, knowledgeClass, userScope);
      } catch (org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException forbidden) {
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, forbidden.getMessage(), forbidden);
      }
    }

    return List.of(
        ResourceSet.empty(Notification.error("No valid scope in resource SUBMIT request")));
  }

  @Operation(summary = "Resolve asset", description = "Resolve a k.LAB asset by its URN")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Asset resolved successfully"),
    @ApiResponse(responseCode = "401", description = "Unauthorized"),
    @ApiResponse(responseCode = "403", description = "Forbidden"),
    @ApiResponse(responseCode = "404", description = "Asset not found")
  })
  @GetMapping(ServicesAPI.RESOURCES.RESOLVE)
  public ResourceSet resolve(
      @Parameter(description = "URN of the asset to resolve") @PathVariable(name = "urn")
          String urn,
      @Parameter(description = "Knowledge class of the asset")
          @PathVariable(name = "knowledgeClass")
          KlabAsset.KnowledgeClass assetClass,
      Principal principal) {
    var scope =
        principal instanceof EngineAuthorization authorization ? authorization.getScope() : null;

    if (scope instanceof UserScope userScope) {
      // TODO check authorization
      return resourcesServer.klabService().resolve(urn, assetClass, userScope);
    }
    return ResourceSet.empty(Notification.error("No valid scope in resource SUBMIT request"));
  }

  @Operation(
      summary = "Submit asset",
      description =
          "Submit or update an asset definition for the specified knowledge class and submission mode")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Asset submitted successfully"),
    @ApiResponse(responseCode = "400", description = "Invalid asset payload"),
    @ApiResponse(responseCode = "401", description = "Unauthorized"),
    @ApiResponse(responseCode = "403", description = "Forbidden")
  })
  @PutMapping(ServicesAPI.RESOURCES.SUBMIT)
  public <T> List<ResourceSet> submit(
      @Parameter(description = "URN of the asset to submit") @PathVariable(name = "urn") String urn,
      @Parameter(description = "Knowledge class of the asset")
          @PathVariable(name = "knowledgeClass")
          KlabAsset.KnowledgeClass knowledgeClass,
      @Parameter(description = "Submission mode (add, update, replace)")
          @PathVariable(name = "submissionMode")
          ResourcesService.SubmissionMode submissionMode,
      @Parameter(description = "Serialized asset definition") @RequestBody String contents,
      Principal principal) {

    var scope =
        principal instanceof EngineAuthorization authorization ? authorization.getScope() : null;

    if (scope instanceof UserScope userScope) {

      switch (knowledgeClass) {
        case ADDITIONAL_MATERIAL -> {
          var material = Utils.Json.parseObject(contents, org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial.class);
          if (!urn.equals(material.getUrn())) throw new KlabIllegalArgumentException("Material path URN does not match body");
          return resourcesServer.klabService().submit(material, submissionMode, userScope);
        }
        case WORKFLOW -> {
          var workflow = Utils.Json.parseObject(contents, Workflow.class);
          if (!urn.equals(workflow.getUrn())) {
            throw new KlabIllegalArgumentException("Path URN does not match submitted workflow " + workflow.getUrn());
          }
          return resourcesServer.klabService().submit(workflow, submissionMode, userScope);
        }
        case FLOW -> {
          var coordinates = WorkflowUrns.parse(urn, knowledgeClass);
          var flow = Utils.Json.parseObject(contents, Flow.class);
          flow.setId(coordinates.ownerId());
          return resourcesServer.klabService().submit(flow, submissionMode, userScope);
        }
        case FLOW_STATE -> {
          var coordinates = WorkflowUrns.parse(urn, knowledgeClass);
          var state = Utils.Json.parseObject(contents, Flow.State.class);
          state.setFlowId(coordinates.ownerId());
          state.setId(coordinates.artifactId());
          return resourcesServer.klabService().submit(state, submissionMode, userScope);
        }
        case FLOW_TRANSITION -> {
          var coordinates = WorkflowUrns.parse(urn, knowledgeClass);
          if (!coordinates.artifactId().equals("new")) {
            throw new KlabIllegalArgumentException("FLOW_TRANSITION submission URN must end in :new");
          }
          var request = Utils.Json.parseObject(contents, Flow.TransitionRequest.class);
          request.setTransactionId(UUID.randomUUID().toString());
          resourcesServer.klabService().transitionFlow(coordinates.ownerId(), request, userScope);
          var descriptor = new ResourceSet.Resource(
              CRUDOperation.CREATE,
              resourcesServer.klabService().serviceId(),
              WorkflowUrns.flowTransition(coordinates.ownerId(), request.getTransactionId()),
              null,
              Version.EMPTY_VERSION,
              knowledgeClass,
              System.currentTimeMillis(),
              false);
          return List.of(ResourceSet.of(descriptor));
        }
        case FLOW_ATTACHMENT -> {
          var coordinates = WorkflowUrns.parse(urn, knowledgeClass);
          var upload = Utils.Json.parseObject(contents, Flow.AttachmentUpload.class);
          var attachment = resourcesServer.klabService()
              .addFlowAttachment(coordinates.ownerId(), coordinates.artifactId(), upload, userScope);
          return List.of(resourcesServer.klabService().resolve(
              attachment.getUrn(), knowledgeClass, userScope));
        }
        case WORKFLOW_STATE, WORKFLOW_TRANSITION -> throw new KlabIllegalArgumentException(
            knowledgeClass + " is immutable and must be submitted as part of a WORKFLOW");
        case RESOURCE -> {
          var resource = Utils.Json.parseObject(contents, ResourceImpl.class);
          if (!urn.equals(resource.getUrn())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Resource URN does not match the request");
          }
          return resourcesServer.klabService().submit(resource, submissionMode, userScope);
        }
        case NAMESPACE -> {
          var namespace = Utils.Json.parseObject(contents, KimNamespaceImpl.class);
          return resourcesServer.klabService().submit(namespace, submissionMode, userScope);
        }
        case BEHAVIOR, COMPONENT, SCRIPT, TESTCASE, APPLICATION -> {
          var behavior = Utils.Json.parseObject(contents, KActorsBehaviorImpl.class);
          return resourcesServer.klabService().submit(behavior, submissionMode, userScope);
        }
        case ONTOLOGY -> {
          var ontology = Utils.Json.parseObject(contents, KimOntologyImpl.class);
          return resourcesServer.klabService().submit(ontology, submissionMode, userScope);
        }
        case OBSERVATION_STRATEGY_DOCUMENT -> {
          var strategies = Utils.Json.parseObject(contents, KimObservationStrategiesImpl.class);
          return resourcesServer.klabService().submit(strategies, submissionMode, userScope);
        }
        case PROJECT -> {
          var project = Utils.Json.parseObject(contents, ProjectImpl.class);
          return resourcesServer.klabService().submit(project, submissionMode, userScope);
        }
        case WORKSPACE -> {
          var workspace = Utils.Json.parseObject(contents, WorkspaceImpl.class);
          return resourcesServer.klabService().submit(workspace, submissionMode, userScope);
        }
      }
    }

    return List.of(
        ResourceSet.empty(
            Notification.error("Cannot delete URN " + urn + " of type " + knowledgeClass)));
  }

  @Operation(
      summary = "Get asset status",
      description = "Retrieve status information for a k.LAB asset by URN")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Asset status retrieved successfully"),
    @ApiResponse(responseCode = "401", description = "Unauthorized"),
    @ApiResponse(responseCode = "403", description = "Forbidden"),
    @ApiResponse(responseCode = "404", description = "Asset not found")
  })
  @GetMapping(ServicesAPI.RESOURCES.STATUS)
  public Object status(
      @Parameter(description = "URN of the asset") String urn,
      @Parameter(description = "Knowledge class of the asset") KlabAsset.KnowledgeClass assetClass,
      Principal scope) {
    return null;
  }
}
