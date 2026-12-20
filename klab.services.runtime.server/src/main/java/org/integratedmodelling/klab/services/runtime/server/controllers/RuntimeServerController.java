package org.integratedmodelling.klab.services.runtime.server.controllers;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.security.Principal;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.ExecutionException;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.services.client.runtime.KnowledgeGraphQuery;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.actors.Agent;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException;
import org.integratedmodelling.klab.api.exceptions.KlabInternalErrorException;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.lang.ServiceInfo;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.scope.*;
import org.integratedmodelling.klab.api.services.*;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.resolver.objects.ResolutionRequest;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.runtime.Message;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.objects.ContextInfo;
import org.integratedmodelling.klab.api.services.runtime.objects.ObservationExportRequest;
import org.integratedmodelling.klab.api.services.runtime.objects.ScopeRequest;
import org.integratedmodelling.klab.api.services.runtime.objects.VisualizationRequest;
import org.integratedmodelling.klab.rest.AgentInstantiationRequest;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.runtime.RuntimeService;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j;
import org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol;
import org.integratedmodelling.klab.services.runtime.server.RuntimeServer;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.services.scopes.ServiceSessionScope;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.*;

@RestController
@Secured(Role.USER)
@Tag(
    name = "Runtime",
    description = "Observations, scopes, digital twins, visualization, and knowledge graph queries")
public class RuntimeServerController {

  @Autowired private RuntimeServer runtimeService;

  @GetMapping(value = ServicesAPI.RUNTIME.EXPORT_DATAFLOW, produces = "text/plain;charset=UTF-8")
  @Operation(summary = "Export the committed digital twin as an executable observation document")
  public String exportDataflow(Principal principal) {
    return runtimeService.klabService().exportDataflow(bindingScope(principal));
  }

  @GetMapping(ServicesAPI.RUNTIME.EXPORT_DATAFLOW_SNAPSHOT)
  @Operation(summary = "Export a committed dataflow and its original catalog attribution")
  public org.integratedmodelling.klab.api.services.runtime.DataflowExport exportDataflowSnapshot(
      Principal principal) {
    return runtimeService.klabService().exportDataflowSnapshot(bindingScope(principal));
  }

  @GetMapping(ServicesAPI.RUNTIME.GET_CONTEXT_AGENT)
  @Operation(summary = "Retrieve the live behavior handle of the digital twin")
  public Agent getContextAgent(Principal principal) {
    var scope = bindingScope(principal);
    var handle = runtimeService.klabService().getContextAgent(scope);
    return handle == null ? null : RuntimeService.adaptAgent(handle);
  }

  @GetMapping(ServicesAPI.RUNTIME.GET_OBSERVATION_AGENT)
  @Operation(summary = "Retrieve the live behavior handle for an observation")
  public Agent getObservationAgent(@PathVariable long id, Principal principal) {
    var scope = bindingScope(principal);
    var handle = runtimeService.klabService().getObservationAgent(id, scope);
    return handle == null ? null : RuntimeService.adaptAgent(handle);
  }

  private ContextScope bindingScope(Principal principal) {
    if (!(principal instanceof EngineAuthorization authorization))
      throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.UNAUTHORIZED);
    var scope = authorization.getScope(ContextScope.class);
    if (scope == null)
      throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN);
    return scope;
  }

  @PostMapping(ServicesAPI.RUNTIME.MEMBER_QUALITY_CONSUMER)
  public boolean memberQualityConsumer(
      @RequestBody
          org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityConsumerRequest
              request,
      Principal principal) {
    if (!(principal instanceof EngineAuthorization authorization))
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.UNAUTHORIZED);
    var scope = authorization.getScope(ContextScope.class);
    if (scope == null)
      throw new IllegalArgumentException("Consumer inspection requires an authorized context");
    request.validate();
    return runtimeService
        .klabService()
        .supportsMemberQualityInput(request.call(), request.port(), scope);
  }

  @PostMapping(ServicesAPI.RUNTIME.MEMBER_QUALITY_INPUTS)
  public org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityConsumerInspection
      memberQualityInputs(
          @RequestBody org.integratedmodelling.klab.api.lang.ServiceCall call,
          Principal principal) {
    if (!(principal instanceof EngineAuthorization authorization))
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.UNAUTHORIZED);
    var scope = authorization.getScope(Scope.class);
    if (scope == null)
      throw new IllegalArgumentException("Consumer inspection requires an authorized scope");
    if (call == null || call.getUrn() == null || call.getUrn().isBlank())
      throw new IllegalArgumentException("Consumer inspection requires a named function");
    return runtimeService.klabService().inspectMemberQualityInputs(call, scope);
  }

  @PostMapping(ServicesAPI.RUNTIME.MEMBER_QUALITIES)
  @Operation(
      summary = "Resolve a native quality for each member without creating a container field")
  public long memberQualities(
      @RequestBody
          org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityRequest request,
      Principal principal) {
    if (!(principal instanceof EngineAuthorization authorization))
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.UNAUTHORIZED);
    var scope = authorization.getScope(ContextScope.class);
    if (!(scope instanceof ServiceContextScope serviceScope))
      throw new IllegalArgumentException("Member qualities require an authorized context");
    request.validate();
    if (request.agentName() == null || request.agentName().isBlank())
      throw new IllegalArgumentException("Member qualities require a provenance agent");
    var agent = serviceScope.getDigitalTwin().getKnowledgeGraph().requireAgent(request.agentName());
    var selected =
        serviceScope
            .withResolutionConstraints(
                request.resolutionConstraints().toArray(new ResolutionConstraint[0]))
            .withResolutionConstraints(
                ResolutionConstraint.of(ResolutionConstraint.Type.Provenance, agent));
    var future = runtimeService.klabService().resolveMemberQualities(request, selected);
    return serviceScope
        .getJobManager()
        .submit(future, "Native member qualities", () -> future.cancel(true));
  }

  @PostMapping(ServicesAPI.RUNTIME.READ_TABLE)
  public @ResponseBody Long readTable(@RequestBody long observationId, Principal principal) {
    if (!(principal instanceof EngineAuthorization authorization)
        || !(authorization.getScope(ContextScope.class) instanceof ServiceContextScope scope))
      throw new IllegalArgumentException("Table reads require an authorized context");
    var task = runtimeService.klabService().readTable(observationId, scope);
    return scope.getJobManager().submit(task, "Read table " + observationId, () -> task.cancel(true));
  }

  @Operation(
      summary = "Read one observation cell",
      description = "Exact text from a planned read view; null denotes missing data")
  @PostMapping(value = ServicesAPI.RUNTIME.READ_VALUE, produces = "text/plain")
  public @ResponseBody String readValue(
      @RequestBody org.integratedmodelling.klab.api.data.StorageScan.Point point,
      Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      var scope = authorization.getScope(ContextScope.class);
      if (scope == null)
        throw new IllegalArgumentException("Cell access requires an authorized context");
      return runtimeService.klabService().readValue(point, scope);
    }
    throw new KlabInternalErrorException("Unexpected implementation of request authorization");
  }

  // TODO rename to generalized AGENT geometry endpoint
  @GetMapping(ServicesAPI.RUNTIME.GET_OBSERVER_GEOMETRY)
  @Operation(summary = "Audit occupied and perceived geometry of an observer")
  public org.integratedmodelling.klab.api.services.runtime.objects.ObserverGeometryView
      getObserverGeometry(@PathVariable long id, Principal principal) {
    if (!(principal instanceof EngineAuthorization authorization)) {
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.UNAUTHORIZED);
    }
    try {
      return runtimeService
          .klabService()
          .getObserverGeometry(id, authorization.getScope(ContextScope.class));
    } catch (IllegalArgumentException e) {
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.BAD_REQUEST, e.getMessage(), e);
    }
  }

  // TODO rename to generalized AGENT geometry endpoint
  @PostMapping(ServicesAPI.RUNTIME.UPDATE_OBSERVER_GEOMETRY)
  @Operation(summary = "Replace an observer's perceived spatial extent, preserving time")
  public Observation updateObserverGeometry(
      @RequestBody
          org.integratedmodelling.klab.api.services.runtime.objects.ObserverGeometryUpdate update,
      Principal principal) {
    if (!(principal instanceof EngineAuthorization authorization)) {
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.UNAUTHORIZED);
    }
    try {
      return Observation.forTransport(
          runtimeService
              .klabService()
              .updateObserverGeometry(update, authorization.getScope(ContextScope.class)));
    } catch (java.util.ConcurrentModificationException e) {
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.CONFLICT, e.getMessage(), e);
    } catch (IllegalArgumentException e) {
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.BAD_REQUEST, e.getMessage(), e);
    }
  }

  /**
   * Observations are set into the digital twin by the context after creating them in an unresolved
   * state. The return long ID is the handle to the resolution; according to the messaging protocol,
   * the observation tasks should monitor resolution until completion.
   *
   * @return
   */
  @Operation(
      summary = "Submit observation for resolution",
      description = "Submits an observation request and returns a resolution handle ID")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Observation submitted successfully"),
        @ApiResponse(responseCode = "401", description = "Unauthorized"),
        @ApiResponse(responseCode = "500", description = "Internal server error")
      })
  @PostMapping(ServicesAPI.RUNTIME.SUBMIT_OBSERVATION)
  public @ResponseBody long submit(
      @RequestBody ResolutionRequest resolutionRequest, Principal principal)
      throws ExecutionException, InterruptedException {
    if (principal instanceof EngineAuthorization authorization) {
      var contextScope =
          authorization
              .getScope(ContextScope.class)
              .withResolutionConstraints(
                  resolutionRequest
                      .getResolutionConstraints()
                      .toArray(new ResolutionConstraint[0]));
      if (contextScope instanceof ServiceContextScope serviceContextScope) {
        var scope = serviceContextScope;
        if (serviceContextScope.isProjected())
          throw new org.springframework.web.server.ResponseStatusException(
              org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,"Use the composed observation endpoint");
        if (resolutionRequest.getObservation().getId() != Observation.QUERY_ID) {
          var agent =
              serviceContextScope
                  .getDigitalTwin()
                  .getKnowledgeGraph()
                  .requireAgent(resolutionRequest.getAgentName());
          scope =
              serviceContextScope.withResolutionConstraints(
                  ResolutionConstraint.of(ResolutionConstraint.Type.Provenance, agent));
        }
        if (!runtimeService.klabService().renewTemplateLease(scope)) {
          throw new org.springframework.web.server.ResponseStatusException(
              org.springframework.http.HttpStatus.NOT_FOUND);
        }
        var submission =
            runtimeService.klabService().submit(resolutionRequest.getObservation(), scope);
        var ret = submission.thenApply(Observation::forTransport);
        return serviceContextScope
            .getJobManager()
            .submit(
                ret,
                "Resolution of " + resolutionRequest.getObservation(),
                () -> submission.cancel(true));
      }
    }
    throw new KlabInternalErrorException("Unexpected implementation of request authorization");
  }

  @PostMapping(ServicesAPI.EXPORT_OBSERVATION)
  public void exportObservation(
      @RequestBody ObservationExportRequest request,
      @RequestHeader(HttpHeaders.ACCEPT) String mediaType,
      HttpServletResponse response,
      Principal principal)
      throws IOException {
    if (!(principal instanceof EngineAuthorization authorization))
      throw new KlabAuthorizationException("Observation export requires a context scope");
    var scope = authorization.getScope(ContextScope.class);
    var download = scope.getDigitalTwin().getKnowledgeGraph() instanceof KnowledgeGraphNeo4j graph
        ? graph.sample(scope,UsageProtocol.Kind.DOWNLOAD) : null;
    long bytes;
    try (var stream =
        runtimeService
            .klabService()
            .exportObservation(
                request.getObservation(), mediaType, request.getParameters(), scope)) {
      if (stream == null) throw new IllegalArgumentException("Exporter returned no data");
      response.setContentType(mediaType);
      bytes = stream.transferTo(response.getOutputStream());
    } catch (IOException | RuntimeException failure) {
      if (download != null) download.accept(UsageProtocol.Outcome.FAILED,null);
      throw failure;
    }
    if (download != null) download.accept(UsageProtocol.Outcome.SUCCESS,bytes);
  }

  @PostMapping(ServicesAPI.OBSERVATION_MEMBERS)
  public List<Observation> observationMembers(
      @RequestBody Observation observation, Principal principal) {
    if (!(principal instanceof EngineAuthorization authorization))
      throw new KlabAuthorizationException("Member enumeration requires a context scope");
    return runtimeService
        .klabService()
        .getMembers(observation, authorization.getScope(ContextScope.class))
        .stream()
        .map(Observation::forTransport)
        .toList();
  }

  /**
   * @param request
   * @param principal
   * @return
   */
  @Operation(
      summary = "Instantiate an agent",
      description =
          "Create an agent from a behavior, optionally compiling without starting or binding it")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Agent created successfully"),
        @ApiResponse(responseCode = "401", description = "Unauthorized"),
        @ApiResponse(responseCode = "500", description = "Internal server error")
      })
  @PostMapping(ServicesAPI.RUNTIME.INSTANTIATE_AGENT)
  public @ResponseBody Agent instantiateAgent(
      @RequestBody AgentInstantiationRequest request,
      Principal principal,
      HttpServletResponse response,
      @RequestHeader(value = ServicesAPI.MESSAGING_QUEUES_HEADER, required = false)
          Collection<Message.Queue> queuesHeader) {
    if (principal instanceof EngineAuthorization authorization) {

      var authorizedScope = authorization.getScope();
      if (!(authorizedScope instanceof UserScope)) {
        throw new KlabInternalErrorException(
            "Agent instantiation requires a user, session, or context scope");
      }
      UserScope scope = (UserScope) authorizedScope;
      if (request.getObservationId() > 0) {
        if (request.getBehavior().getBehaviorType() != KActorsBehavior.Type.BEHAVIOR
            && request.getBehavior().getBehaviorType() != KActorsBehavior.Type.TASK) {
          throw new KlabInternalErrorException(
              "Only task and behavior agents can be bound to an observation");
        }
        if (!(scope instanceof ServiceContextScope contextScope)) {
          throw new KlabInternalErrorException(
              "An observation-bound agent requires a context scope");
        }
        var observation = contextScope.getObservation(request.getObservationId());
        if (observation == null) {
          throw new KlabInternalErrorException(
              "Cannot find observation " + request.getObservationId() + " for agent binding");
        }
        scope = contextScope.within(observation);
      }
      var options = EnumSet.noneOf(RuntimeAgent.CompilationOptions.class);
      if (request.isCompileOnly()) {
        options.add(RuntimeAgent.CompilationOptions.DO_NOT_COMPILE_JAVA);
      }
      if (request.isDoNotBindObservation()) {
        options.add(RuntimeAgent.CompilationOptions.DO_NOT_BIND_OBSERVATION);
      }
      if (request.isDoNotBindSession()) {
        options.add(RuntimeAgent.CompilationOptions.DO_NOT_BIND_SESSION);
      }
      if (request.isDoNotStart()) {
        options.add(RuntimeAgent.CompilationOptions.DO_NOT_START);
      }
      if (request.isReportJavaCode()) {
        options.add(RuntimeAgent.CompilationOptions.INCLUDE_JAVA_CODE);
      }

      var ret =
          runtimeService
              .klabService()
              .createAgent(request.getBehavior(), request.getSuggestedName(), options, scope);

      var clientAgent = RuntimeService.adaptAgent(ret);
      clientAgent.setStartDeferred(
          request.isDoNotStart()
              && clientAgent.isMessagingConnected()
              && clientAgent.getStartedAt() < 0);
      if (clientAgent.isMessagingConnected() && clientAgent.getScopeId() != null) {
        var agentSession =
            runtimeService
                .klabService()
                .getScopeManager()
                .getScope(clientAgent.getScopeId(), ServiceSessionScope.class);
        if (agentSession != null) {
          var implementedQueues =
              agentSession.setupQueues(
                  queuesHeader == null ? agentSession.defaultQueues() : queuesHeader);
          response.setHeader(
              ServicesAPI.MESSAGING_QUEUES_HEADER, Utils.Strings.join(implementedQueues, ", "));
        }
      }
      return clientAgent;
    }
    throw new KlabInternalErrorException(
        "Unexpected implementation of agent instantiation authorization");
  }

  /**
   * Observations are set into the digital twin by the context after creating them in an unresolved
   * state. The return long ID is the handle to the resolution; according to the messaging protocol,
   * the observation tasks should monitor resolution until completion.
   *
   * @return
   */
  @Operation(
      summary = "Register an observation",
      description =
          "Register an observation in the authorized context and return its transport representation")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Observation registered successfully"),
        @ApiResponse(responseCode = "401", description = "Unauthorized"),
        @ApiResponse(responseCode = "500", description = "Internal server error")
      })
  @PostMapping(ServicesAPI.RUNTIME.CONFIGURE_GRID)
  public @ResponseBody org.integratedmodelling.klab.api.digitaltwin.GridAlignment configureGrid(
      @RequestBody java.util.Map<String, String> request, Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      return runtimeService
          .klabService()
          .configureGrid(request.get("definitionUrn"), authorization.getScope(ContextScope.class));
    }
    throw new KlabInternalErrorException("Unexpected implementation of request authorization");
  }

  @PostMapping(ServicesAPI.RUNTIME.REGISTER_OBSERVATION)
  public @ResponseBody Observation register(
      @RequestBody Observation observation, Principal principal)
      throws ExecutionException, InterruptedException {
    if (principal instanceof EngineAuthorization authorization) {
      var contextScope = authorization.getScope(ContextScope.class);
      return Observation.forTransport(
          runtimeService.klabService().register(observation, contextScope));
    }
    throw new KlabInternalErrorException("Unexpected implementation of request authorization");
  }

  @Operation(
      summary = "Get an observation sharding strategy",
      description = "Return the runtime's default data sharding strategy for an observation")
  @PostMapping(ServicesAPI.RUNTIME.GET_SHARDING_STRATEGY)
  public @ResponseBody Data.ShardingStrategy getDefaultShardingStrategy(
      @RequestBody Observation observation, Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      var contextScope = authorization.getScope(ContextScope.class);
      if (contextScope != null) {
        return runtimeService.klabService().getDefaultShardingStrategy(observation, contextScope);
      }
    }
    throw new KlabInternalErrorException("Unexpected implementation of request authorization");
  }

  @Operation(
      summary = "List context information",
      description = "Return information about contexts visible to the caller")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Session information retrieved successfully"),
        @ApiResponse(responseCode = "401", description = "Unauthorized")
      })
  @GetMapping(ServicesAPI.RUNTIME.GET_CONTEXT_INFO)
  public @ResponseBody List<ContextInfo> getSessionInfo(Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      return runtimeService.klabService().getContextInfo(authorization.getScope());
    }
    throw new KlabInternalErrorException("Unexpected implementation of request authorization");
  }

  /**
   * Connect to the DT through the service. This may cause the scope chain to be reconstructed if
   * it's present in the knowledge graph but there is no a live scope.
   *
   * @param principal
   * @return
   */
  @Operation(
      summary = "Connect to digital twin",
      description =
          "Connect to the digital twin through the service. This may cause the digital twin to be reconstructed from the knowledge graph.")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Connected successfully"),
        @ApiResponse(responseCode = "401", description = "Unauthorized"),
        @ApiResponse(responseCode = "404", description = "Digital twin not found")
      })
  @PostMapping(value = ServicesAPI.RUNTIME.CONNECT)
  public @ResponseBody DigitalTwin.Configuration connectToDigitalTwin(
      Principal principal,
      @Parameter(description = "Digital twin configuration") @RequestBody ScopeRequest request,
      @RequestHeader(value = ServicesAPI.SCOPE_ADVERTISEMENT_HEADER, required = false)
          String advertisement,
      @RequestHeader(value = ServicesAPI.MESSAGING_QUEUES_HEADER, required = false)
          Collection<Message.Queue> queuesHeader,
      HttpServletResponse response) {

    if (principal instanceof EngineAuthorization authorization) {

      var userScope = authorization.getScope(UserScope.class);
      // A new Runtime can receive CONNECT before the engine's asynchronous scope advertisement.
      // Complete that handshake before reconstructing a scheduler or admitting any actors.
      if ("check".equals(advertisement) && userScope instanceof ServiceUserScope caller
          && !caller.hasAdvertisedServices(request.getServiceIds())) {
        response.setHeader(ServicesAPI.SCOPE_ADVERTISEMENT_HEADER, "required");
        return DigitalTwin.Configuration.builder()
            .withNotification(Notification.warning("Advertise the caller's services before reconnecting")).build();
      }
      var ret = runtimeService.klabService().connectContext(request.getConfiguration(), userScope);

      if (ret == null) {
        return DigitalTwin.Configuration.builder()
            .withNotification(Notification.error("Cannot find a digital twin with requested ID"))
            .build();
      }
      if (ret instanceof ServiceContextScope serviceContextScope) {
        serviceContextScope.setHostServiceId(runtimeService.klabService().serviceId());
        var federation = Klab.INSTANCE.getFederationData(userScope.getUser());
        if (federation != null) {

          if (queuesHeader == null || queuesHeader.isEmpty()) {
            queuesHeader = ret.defaultQueues();
          }

          var implementedQueues =
              serviceContextScope.setupMessaging(
                  federation, request.getConfiguration().getId(), queuesHeader);

          Logging.INSTANCE.info(
              "Queues set up for context "
                  + request.getConfiguration().getId()
                  + ": "
                  + implementedQueues
                  + " on context scope");

          response.setHeader(
              ServicesAPI.MESSAGING_QUEUES_HEADER, Utils.Strings.join(implementedQueues, ", "));
        }
      }

      return ret.getConfiguration();
    }
    throw new KlabInternalErrorException("Unexpected implementation of request authorization");
  }

  @Operation(
      summary = "Get digital twin configuration",
      description = "Return the configuration of a digital twin or scope by identifier")
  @GetMapping(ServicesAPI.RUNTIME.GET_DIGITAL_TWIN_CONFIGURATION)
  public @ResponseBody DigitalTwin.Configuration getDigitalTwinConfiguration(
      @PathVariable(name = "id") String scopeId, Principal principal,
      @RequestHeader(value = ServicesAPI.DEPLOYMENT_ACCESS_HEADER, required = false)
          String deploymentAccess) {
    if (principal instanceof EngineAuthorization authorization) {
      var userScope = authorization.getScope(UserScope.class);
      var runtime = runtimeService.klabService();
      if (deploymentAccess == null) return runtime.getConfiguration(scopeId, userScope);
      var initializing = runtime.getScopeManager().initializingTwin(scopeId, userScope, deploymentAccess);
      return initializing == null ? null : initializing.getConfiguration();
    }
    throw new KlabInternalErrorException("Unexpected implementation of request authorization");
  }

  @Operation(
      operationId = ServicesAPI.RUNTIME.DIGITAL_TWIN,
      summary = "Get a digital twin graph",
      description = "Return the graph representation of a digital twin visible to the caller")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Digital twin graph retrieved successfully"),
        @ApiResponse(responseCode = "404", description = "Digital twin not found"),
        @ApiResponse(responseCode = "401", description = "Unauthorized")
      })
  @GetMapping(value = ServicesAPI.RUNTIME.DIGITAL_TWIN, produces = MediaType.APPLICATION_JSON_VALUE)
  public @ResponseBody GraphModel.DigitalTwin getDigitalTwin(
      Principal principal,
      @Parameter(description = "Digital twin ID") @PathVariable(name = "id") String id,
      @Parameter(description = "Persistence") @RequestParam(name = "persistence", required = false)
          Persistence persistence,
      @Parameter(description = "Access rights") @RequestParam(name = "rights", required = false)
          String rights,
      @Parameter(description = "URN of focus point in graph")
          @RequestParam(name = "focus", required = false)
          String focus,
      @Parameter(description = "Graph depth") @RequestParam(name = "depth", required = false)
          int depth) {
    if (principal instanceof EngineAuthorization authorization) {
      var scope = authorization.getScope();
      // if the scope is a context or session
      DigitalTwinImpl digitalTwin = null;
      ServiceSessionScope sessionScope;
      if (scope instanceof ServiceContextScope contextScope && id.equals(contextScope.getId())) {
        if (contextScope.getDigitalTwin() instanceof DigitalTwinImpl digitalTwin1) {
          digitalTwin = digitalTwin1;
          // TODO continue
        } else {
          sessionScope = scope.getParentScope(Scope.Type.SESSION, ServiceSessionScope.class);
        }
      }
    }
    throw new KlabInternalErrorException("Unexpected implementation of request authorization");
  }

  @Operation(
      summary = "Visualize asset with default parameters",
      description = "Generates a visualization of an asset using default settings")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Visualization generated successfully"),
        @ApiResponse(responseCode = "400", description = "Invalid visualization parameters"),
        @ApiResponse(responseCode = "404", description = "Asset not found")
      })
  @GetMapping(value = ServicesAPI.RUNTIME.VISUALIZE_ASSET)
  public void defaultVisualize(
      @Parameter(description = "Visualization method") @PathVariable(name = "method") String method,
      @Parameter(description = "Asset URN") @PathVariable(name = "urn") String urn,
      @Parameter(description = "Content type") @RequestHeader("Content-Type") MediaType contentType,
      HttpServletResponse response,
      Principal principal)
      throws IOException {

    // TODO find the object to visualize
    // TODO locate the adapter and validate the method w.r.t. the contentType

    response.setContentType(contentType.toString());
    try (OutputStream outputStream = response.getOutputStream()) {
      // TODO invoke the visualization method/class with default parameters, passing the stream to
      //  write on
      //      // Write your binary data
      //      byte[] imageData = getImageData(); // Your method to get binary data
      //      outputStream.write(imageData);
      outputStream.flush();
    }
  }

  @Operation(
      summary = "Visualize asset with custom parameters",
      description = "Generates a visualization of an asset using custom parameters")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Visualization generated successfully"),
        @ApiResponse(responseCode = "400", description = "Invalid visualization parameters"),
        @ApiResponse(responseCode = "404", description = "Asset not found")
      })
  @PostMapping(value = ServicesAPI.RUNTIME.VISUALIZE_ASSET)
  public void visualize(
      @Parameter(description = "Visualization parameters") @RequestBody
          VisualizationRequest visualizationRequest,
      @Parameter(description = "Visualization method") @PathVariable(name = "method") String method,
      @Parameter(description = "Asset URN") @PathVariable(name = "urn") String urn,
      @Parameter(description = "Content type") @RequestHeader("Content-Type") MediaType contentType,
      HttpServletResponse response,
      Principal principal)
      throws IOException {

    // TODO find the object to visualize
    // TODO locate the adapter and validate the method w.r.t. the contentType

    response.setContentType(contentType.toString());
    try (OutputStream outputStream = response.getOutputStream()) {
      // TODO invoke the visualization method/class, passing the stream to write on
      //      // Write your binary data
      //      byte[] imageData = getImageData(); // Your method to get binary data
      //      outputStream.write(imageData);
      outputStream.flush();
    }
  }

  @Operation(
      summary = "Query knowledge graph",
      description = "Executes a query against the knowledge graph")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Query executed successfully"),
        @ApiResponse(responseCode = "400", description = "Invalid query"),
        @ApiResponse(responseCode = "422", description = "Unsupported query operation"),
        @ApiResponse(responseCode = "503", description = "Knowledge graph unavailable"),
        @ApiResponse(responseCode = "500", description = "Query execution failed"),
        @ApiResponse(responseCode = "401", description = "Unauthorized")
      })
  @PostMapping(ServicesAPI.RUNTIME.QUERY)
  public @ResponseBody List<? extends RuntimeAsset> queryKnowledgeGraph(
      @Parameter(description = "Knowledge graph query") @RequestBody KnowledgeGraphQuery<?> query,
      Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      var contextScope = authorization.getScope(ContextScope.class);
      // TODO we may want to cache other RuntimeAssets too
      if (query.getId() < Observation.UNASSIGNED_ID
          && contextScope instanceof ServiceContextScope serviceContextScope
          && !org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition.isProjection(contextScope.getId())
          && query.getResultType() == KnowledgeGraphQuery.AssetType.OBSERVATION) {
        var ret = serviceContextScope.getObservation(query.getId());
        return ret == null ? List.of() : List.of(ret);
      }
      return runtimeService.klabService().queryKnowledgeGraph(query, contextScope);
    }
    throw new KlabInternalErrorException("Unexpected implementation of request authorization");
  }

  @ExceptionHandler(KnowledgeGraph.QueryException.class)
  public org.springframework.http.ResponseEntity<org.springframework.http.ProblemDetail>
      queryFailure(KnowledgeGraph.QueryException failure) {
    var status =
        switch (failure.getCode()) {
          case INVALID_QUERY -> org.springframework.http.HttpStatus.BAD_REQUEST;
          case UNSUPPORTED_QUERY -> org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY;
          case ACCESS_DENIED -> org.springframework.http.HttpStatus.FORBIDDEN;
          case BACKEND_UNAVAILABLE -> org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;
          case EXECUTION_FAILED -> org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR;
        };
    var problem =
        org.springframework.http.ProblemDetail.forStatusAndDetail(status, failure.getMessage());
    problem.setProperty("code", failure.getCode().name());
    return org.springframework.http.ResponseEntity.status(status).body(problem);
  }

  @Operation(
      summary = "Get a knowledge graph asset",
      description = "Return a runtime asset by numeric identifier from the authorized context")
  @GetMapping(ServicesAPI.RUNTIME.RETRIEVE_KNOWLEDGE_GRAPH_ASSET)
  public @ResponseBody RuntimeAsset retrieveAsset(
      @PathVariable(name = "id") long id, Principal principal) {
    return retrieveAsset(id, principal, false);
  }

  @GetMapping(ServicesAPI.RUNTIME.RETRIEVE_OBSERVATION_FOR_ADMISSION)
  public @ResponseBody RuntimeAsset retrieveObservationForAdmission(
      @PathVariable(name = "id") long id, Principal principal) {
    return retrieveAsset(id, principal, true);
  }

  private RuntimeAsset retrieveAsset(long id, Principal principal, boolean forAdmission) {
    if (principal instanceof EngineAuthorization authorization) {
      var contextScope = authorization.getScope(ContextScope.class);
      if (id < Observation.UNASSIGNED_ID) {
        var transaction = contextScope == null ? null : contextScope.getCurrentTransaction();
        if (!(contextScope
                instanceof org.integratedmodelling.klab.services.scopes.ServiceContextScope local)
            || transaction == null
            || transaction.isFailed()
            || local.getTransaction(transaction.getId()) != transaction
            || !(transaction
                instanceof
                org.integratedmodelling.klab.runtime.lifecycle.CycleScopedTransaction scoped))
          throw new org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException(
              "Prospective observation requires an active owned transaction");
        var owner = scoped.executionScope();
        if (owner == null
            || !authorization.isAuthenticated()
            || !java.util.Objects.equals(owner.getId(), local.getId())
            || owner.getUser() == null
            || local.getUser() == null
            || !java.util.Objects.equals(authorization.getUsername(), local.getUser().getUsername())
            || !java.util.Objects.equals(
                owner.getUser().getUsername(), local.getUser().getUsername())
            || owner.getResolutionCycleBinding() == null
            || !owner.getResolutionCycleBinding().equals(local.getResolutionCycleBinding())
            || !java.util.Objects.equals(owner.getObserverId(), local.getObserverId()))
          throw new org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException(
              "Prospective observation differs from its transaction owner");
        var observation = forAdmission
            ? local.getObservationForAdmission(id) : local.getObservation(id);
        if (observation == null || observation.getId() != id)
          throw new org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException(
              "Prospective observation is not registered in this transaction");
        return Observation.forTransport(observation);
      }
      var graph = contextScope.getDigitalTwin().getKnowledgeGraph();
      var asset = graph.getAsset(id, contextScope, RuntimeAsset.class);
      // A cached representation is not proof of current lifecycle status or context ownership.
      return asset instanceof Observation observation
              && !graph.isObservationCurrent(observation, contextScope)
          ? null
          : asset;
    }
    throw new KlabInternalErrorException("Unexpected implementation of request authorization");
  }

  @Operation(
      summary = "Get a knowledge graph asset by URN",
      description = "Return a runtime asset by canonical URN from the authorized context")
  @GetMapping(ServicesAPI.RUNTIME.RETRIEVE_KNOWLEDGE_GRAPH_ASSET_BY_URN)
  public @ResponseBody RuntimeAsset retrieveAssetByUrn(
      @RequestParam(name = "urn") String urn, Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      var contextScope = authorization.getScope(ContextScope.class);
      var contextId = contextScope.getId();
      var authorizedUrn =
          urn.startsWith(contextId + ".")
                  || urn.startsWith(
                      contextId + ":" + ObservationImpl.INDIVIDUALS_CATALOG_NAME + ":")
              ? urn
              : ObservationImpl.catalogUrn(contextId, urn);
      return contextScope
          .getDigitalTwin()
          .getKnowledgeGraph()
          .getAsset(authorizedUrn, contextScope, RuntimeAsset.class);
    }
    throw new KlabInternalErrorException("Unexpected implementation of request authorization");
  }

  @Operation(
      summary = "Get knowledge graph links",
      description = "Return links for a source asset, direction, and optional relationship types")
  @GetMapping(ServicesAPI.RUNTIME.RETRIEVE_KNOWLEDGE_GRAPH_LINKS)
  public @ResponseBody Collection<KnowledgeGraph.LinkInfo> retrieveLinks(
      @RequestParam(name = "sourceId") long sourceId,
      @RequestParam(name = "direction") GraphModel.Relationship.Direction direction,
      @RequestParam(name = "types", required = false) String relationshipTypes,
      Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      var contextScope = authorization.getScope(ContextScope.class);
      var sourceAsset =
          sourceId == RuntimeAsset.CONTEXT_ASSET_ID
              ? RuntimeAsset.CONTEXT_ASSET
              : sourceId == RuntimeAsset.PROVENANCE_ASSET_ID
                  ? RuntimeAsset.PROVENANCE_ASSET
                  : sourceId == RuntimeAsset.DATAFLOW_ASSET_ID
                      ? RuntimeAsset.DATAFLOW_ASSET
                      : contextScope
                          .getDigitalTwin()
                          .getKnowledgeGraph()
                          .getAsset(sourceId, contextScope, RuntimeAsset.class);
      if (sourceAsset == null) {
        return List.of();
      }
      // TODO this should be more general but not in the API
      if (contextScope.getDigitalTwin().getKnowledgeGraph() instanceof KnowledgeGraphNeo4j kg) {
        List<GraphModel.Relationship> types = List.of();
        if (relationshipTypes != null) {
          types = Utils.Data.parseList(relationshipTypes, GraphModel.Relationship.class);
        }
        return kg.getLinkInfo(
            sourceAsset, direction, contextScope, types.toArray(GraphModel.Relationship[]::new));
      }
    }
    throw new KlabInternalErrorException("Unexpected implementation of scope or knowledge graph");
  }

  @Operation(
      summary = "Resolve contextualizers",
      description = "Resolves a list of contextualizable objects")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Contextualizers resolved successfully"),
        @ApiResponse(responseCode = "400", description = "Invalid contextualizers"),
        @ApiResponse(responseCode = "401", description = "Unauthorized")
      })
  @PostMapping(ServicesAPI.RUNTIME.RESOLVE_CONTEXTUALIZERS)
  public @ResponseBody ResourceSet resolveContextualizers(
      @Parameter(description = "List of contextualizable objects") @RequestBody
          List<Contextualizable> contextualizables,
      Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      var contextScope = authorization.getScope(ContextScope.class);
      return runtimeService.klabService().resolveContextualizables(contextualizables, contextScope);
    }
    throw new KlabInternalErrorException("Unexpected implementation of request authorization");
  }

  /**
   * Create a session with the passed name. If a broker is available, also setup messaging and any
   * messaging queues requested with the call, defaulting as per implementation.
   *
   * @param request
   * @param principal
   * @param response
   * @param queuesHeader
   * @return
   */
  @Operation(
      summary = "Create a session scope",
      description = "Create or reuse a runtime session and return its scope identifier")
  @PostMapping(ServicesAPI.CREATE_SESSION)
  public String createSession(
      @RequestBody ScopeRequest request,
      Principal principal,
      HttpServletResponse response,
      @RequestHeader(value = ServicesAPI.MESSAGING_QUEUES_HEADER, required = false)
          Collection<Message.Queue> queuesHeader) {

    if (principal instanceof EngineAuthorization authorization) {

      var userScope = authorization.getScope(ServiceUserScope.class);
      if (userScope != null) {

        // an existing session can be reused by multiple clients that don't know about its existence
        // shouldn't need to validate id==null && behavior != null as clients should never request
        // that
        if (request.getConfiguration().getId() != null) {
          var existing =
              runtimeService
                  .klabService()
                  .getScopeManager()
                  .getScope(request.getConfiguration().getId(), SessionScope.class);
          if (existing != null) {
            if (!(existing instanceof ServiceSessionScope managed)
                || !org.integratedmodelling.klab.services.scopes.ScopeManager.allowsManagedScope(
                    managed, userScope)) {
              throw new org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException(
                  "Session is not accessible to the requesting user");
            }
            return existing.getId();
          }
        }

        var ret = new ServiceSessionScope(userScope);
        ret.setId(request.getConfiguration().getId());
        ret.setName(request.getConfiguration().getName());
        ret.setHostServiceId(runtimeService.klabService().serviceId());
        for (var service : userScope.getServices(KlabService.class)) {
          if (request.getServiceIds().contains(service.serviceId())) {
            ret.addService(service);
          }
        }

        KActorsBehavior behavior = null;
        if (request.getBehaviorUrn() != null) {
          // TODO resolve the behavior with all resources services
        }
        var id = runtimeService.klabService().declareSessionScope(ret, userScope, behavior);

        //        var federation = Klab.INSTANCE.getFederationData(userScope.getUser());
        //        if (federation != null) {
        //          if (queuesHeader == null) {
        //            queuesHeader = ret.defaultQueues();
        //          }
        //
        //          var implementedQueues = ret.setupMessaging(federation, id, queuesHeader);
        //
        //          Logging.INSTANCE.info(
        //              "Queues set up for session " + id + ": " + implementedQueues + " on session
        // scope");
        //
        //          if (!ret.initializeAgents(id)) {
        //            Logging.INSTANCE.warn("agent initialization failed in session creation");
        //          }
        //          response.setHeader(
        //              ServicesAPI.MESSAGING_QUEUES_HEADER, Utils.Strings.join(implementedQueues,
        // ", "));
        //        }
        return id;
      } else {
        Logging.INSTANCE.error("Session instantiation failed: no valid user scope for request");
      }
    }
    return null;
  }

  /**
   * Create a server-side context scope with an empty digital twin and the authorized services for
   * the requesting user. Also setup any messaging queues requested with the call, defaulting as per
   * implementation.
   *
   * @param request
   * @param contextId if passed, the context mirrors an existing one in the calling service
   * @param principal
   * @return the ID of the new context scope
   */
  @Operation(
      summary = "Create a context scope",
      description = "Create a context and its digital twin under the authorized session")
  @PostMapping(ServicesAPI.CREATE_CONTEXT)
  public DigitalTwin.Configuration createContext(
      @RequestBody ScopeRequest request,
      @RequestParam(name = "id", required = false) String contextId,
      Principal principal,
      @RequestHeader(value = ServicesAPI.MESSAGING_QUEUES_HEADER, required = false)
          Collection<Message.Queue> queuesHeader,
      HttpServletResponse response) {

    if (principal instanceof EngineAuthorization authorization) {

      var sessionScope = authorization.getScope(SessionScope.class);

      if (sessionScope != null) {
        // var userScope = authorization.getScope(UserScope.class);
        var userScope =
            runtimeService
                .klabService()
                .getScopeManager()
                .getScope(
                    authorization, UserScope.class, null, runtimeService.klabService().serviceId());
        var identity = (UserIdentity) userScope.getIdentity();
        var federation = Klab.INSTANCE.getFederationData(userScope.getUser());

        if (federation != null
            && !identity.getData().containsKey(UserIdentity.FEDERATION_DATA_PROPERTY)) {
          // TODO see comment in createSession. This shouldn't happen if we've gone through a
          // session, but
          //  a DT could also be created in other ways at production.
          identity.getData().put(UserIdentity.FEDERATION_DATA_PROPERTY, federation);
        }

        if (sessionScope instanceof ServiceSessionScope serviceSessionScope) {

          var requestedId = contextId == null ? request.getConfiguration().getId() : contextId;
          if (requestedId != null) {
            if (!requestedId.startsWith(sessionScope.getId() + ".")) {
              throw new org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException(
                  "Context does not belong to the authorized session");
            }
            var existing = runtimeService.klabService().getConfiguration(requestedId, userScope);
            if (existing != null) {
              var connected = runtimeService.klabService().connectContext(existing, userScope);
              return connected == null ? null : connected.getConfiguration();
            }
          }

          var ret =
              new ServiceContextScope(
                  serviceSessionScope.forRequest((ServiceUserScope) userScope),
                  request.getConfiguration(),
                  userScope.getUser());

          if (request.getConfiguration()
              instanceof
              org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl configuration) {
            configuration.deploymentSource(null);
            configuration.setOwner(userScope.getUser().getUsername());
            configuration.setSessionFederationId(
                org.integratedmodelling.klab.services.scopes.ScopeManager.isSharedDefaultSession(
                            serviceSessionScope, userScope)
                        && federation != null
                    ? federation.getId()
                    : null);
          }

          if (!ret.getUser().getUsername().equals(identity.getUsername())) {
            ret = ret.withIdentity(identity);
          }

          for (var service : userScope.getServices(KlabService.class)) {
            if (request.getServiceIds().contains(service.serviceId())) {
              ret.addService(service);
            }
          }
          ret.setHostServiceId(runtimeService.klabService().serviceId());
          if (contextId != null) {
            ret.setId(contextId);
          }
          if (queuesHeader == null || queuesHeader.isEmpty()) {
            queuesHeader = ret.defaultQueues();
          }

          // this creates the DT and registers the scope
          var id = runtimeService.klabService().declareContextScope(ret, sessionScope, userScope);
          if (federation != null) {

            var implementedQueues = ret.setupMessaging(federation, id.getId(), queuesHeader);

            Logging.INSTANCE.info(
                "Queues set up for context " + id.getId() + ": " + implementedQueues);

            response.setHeader(
                ServicesAPI.MESSAGING_QUEUES_HEADER, Utils.Strings.join(implementedQueues, ", "));
          }

          if (!ret.initializeAgents(id.getId())) {
            id.getNotifications()
                .add(Notification.warning("agent initialization failed in context creation"));
          }
          return id;
        }
      }
    }

    return DigitalTwin.Configuration.empty(
        Notification.error("Context instantiation failed: no valid session scope for request"));
  }

  @Operation(
      summary = "Release the session scope",
      description = "Close the authorized runtime session")
  @GetMapping(ServicesAPI.RELEASE_SESSION)
  public boolean closeSession(Principal principal) {

    if (principal instanceof EngineAuthorization authorization) {
      var sessionScope = authorization.getScope(SessionScope.class);
      if (sessionScope != null) {
        var registered =
            runtimeService
                .klabService()
                .getScopeManager()
                .getScope(sessionScope.getId(), ServiceSessionScope.class);
        if (registered == null) return false;
        var requester =
            runtimeService.klabService().getScopeManager().getOrCreateUserScope(authorization);
        if (!org.integratedmodelling.klab.services.scopes.ScopeManager.allowsManagedScope(
                registered, requester)
            || (org.integratedmodelling.klab.services.scopes.ScopeManager.isSharedDefaultSession(
                    registered)
                && !authorization
                    .getRoles()
                    .contains(
                        org.integratedmodelling.klab.services.application.security.Role
                            .ROLE_ADMINISTRATOR))) {
          throw new org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException(
              "Only an administrator may release a shared federation session");
        }
        registered.close();
        return true;
      }
    }
    return false;
  }

  @Operation(
      summary = "Release the context scope",
      description = "Close the authorized runtime context")
  @GetMapping(ServicesAPI.RELEASE_CONTEXT)
  public boolean closeContext(Principal principal) {

    if (principal instanceof EngineAuthorization authorization) {
      var contextScope = authorization.getScope(ContextScope.class);
      if (contextScope != null) {
        if (org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition.isProjection(contextScope.getId())
            && contextScope instanceof ServiceContextScope serviceScope) {
          return runtimeService.klabService().releaseContext(
              serviceScope.forRequest(RuntimeDashboardController.requester(principal)));
        }
        if (!RuntimeService.isTemplateTwin(contextScope.getConfiguration())) {
          contextScope.close();
          return true;
        }
        var runtime = runtimeService.klabService();
        if (!authorization.isAdministrator()
            && !runtime.projectTwinDeployments().ownsTemplateInstance(
                contextScope.getId(), runtime.getScopeManager().getOrCreateUserScope(authorization))) {
          throw new KlabAuthorizationException("Only the owner or an administrator can delete this twin");
        }
        return runtime.releaseContext(contextScope);
      }
    }
    return false;
  }

  @Operation(
      summary = "Get contextualizer service information",
      description = "Return service-call information for a contextualizer URN")
  @GetMapping(ServicesAPI.RUNTIME.GET_SERVICE_INFO)
  public @ResponseBody ServiceInfo retrieveServiceInfo(
      @PathVariable(name = "urn") String urn, Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      var scope = authorization.getScope(Scope.class);
      return runtimeService.klabService().getServiceInfo(urn, scope);
    }
    throw new KlabInternalErrorException("Request authorization doesn't carry a context scope");
  }

  @Operation(
      summary = "Get knowledge graph commit information",
      description = "Return a digital twin commit by numeric identifier")
  @GetMapping(ServicesAPI.RUNTIME.GET_COMMIT_INFO)
  public @ResponseBody KnowledgeGraph.Commit retrieveCommit(
      @RequestParam(name = "id") long id, Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      var contextScope = authorization.getScope(ContextScope.class);
      if (contextScope != null && contextScope.getDigitalTwin() instanceof DigitalTwinImpl dt) {
        return dt.getCommit(id);
      }
    }
    throw new KlabInternalErrorException("Request authorization doesn't carry a context scope");
  }
}
