package org.integratedmodelling.klab.services.reasoner.controllers;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.security.Principal;
import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;
import org.integratedmodelling.common.diagnostics.SemanticOperationTrace;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.exceptions.KlabInternalErrorException;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.ConcretizationRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.resolver.objects.ResolutionRequest;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.reasoner.ReasonerServer;
import org.integratedmodelling.klab.services.reasoner.internal.AcceptedSemanticRuntime.InvalidConceptException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Tag(
    name = "Reasoning",
    description = "Concept resolution, semantic relationships, and logical inference")
public class ReasonerController {

  @Autowired private ReasonerServer reasoner;

  @ExceptionHandler(InvalidConceptException.class)
  public ProblemDetail invalidConcept(InvalidConceptException invalid) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, invalid.getMessage());
  }

  private static <T> T traced(String operation, Supplier<T> call) {
    if (SemanticOperationTrace.enabled(operation)
        && RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
      return SemanticOperationTrace.inbound(
          attributes.getRequest().getHeader(SemanticOperationTrace.HEADER), call);
    }
    return call.get();
  }

  private <T> T cycleCall(
      Principal principal,
      java.util.function.Function<org.integratedmodelling.klab.api.scope.Scope, T> call) {
    if (!(principal instanceof EngineAuthorization authorization))
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.FORBIDDEN,
          "Semantic cycles require authenticated context ownership");
    try {
      return call.apply(authorization.getScope());
    } catch (SecurityException denied) {
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.FORBIDDEN, denied.getMessage());
    } catch (IllegalArgumentException malformed) {
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.BAD_REQUEST, malformed.getMessage());
    }
  }

  @PostMapping(ServicesAPI.REASONER.SEMANTIC_CYCLE_BEGIN)
  public org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBeginResult
      beginSemanticCycle(
          @RequestBody
              org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleRequest
                  request,
          Principal principal) {
    return cycleCall(
        principal,
        scope ->
            reasoner
                .klabService()
                .beginSemanticCycleResult(
                    request.runtimeServiceId(), request.contextId(), request.cycleId(), scope));
  }

  @PostMapping(ServicesAPI.REASONER.SEMANTIC_CYCLE_RELEASE)
  public Boolean releaseSemanticCycle(
      @RequestBody
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleRequest request,
      Principal principal) {
    return cycleCall(
        principal,
        scope -> {
          reasoner
              .klabService()
              .releaseSemanticCycle(
                  request.binding(),
                  request.runtimeServiceId(),
                  request.contextId(),
                  request.cycleId(),
                  scope);
          return true;
        });
  }

  @PostMapping(ServicesAPI.REASONER.SEMANTIC_CYCLE_INVOKE)
  public org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleResult
      invokeSemanticCycle(
          @RequestBody
              org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleInvocation
                  request,
          Principal principal) {
    return cycleCall(
        principal,
        scope -> traced(request.method(), () -> reasoner.klabService().invokeSemanticCycle(request, scope)));
  }

  @Operation(summary = "Configure an authority bridge in the loaded worldview")
  @PostMapping(ServicesAPI.REASONER.CONFIGURE_AUTHORITY)
  public String configureAuthority(
      @RequestBody org.integratedmodelling.klab.api.services.Authority.ConfigurationRequest request,
      Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      try {
        return reasoner.klabService().configureAuthority(request, authorization.getScope());
      } catch (UnsupportedOperationException e) {
        throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
      } catch (org.integratedmodelling.klab.api.exceptions.KlabValidationException
          | IllegalArgumentException e) {
        throw new org.springframework.web.server.ResponseStatusException(
            org.springframework.http.HttpStatus.BAD_REQUEST, e.getMessage());
      }
    }
    throw new org.springframework.web.server.ResponseStatusException(
        org.springframework.http.HttpStatus.FORBIDDEN,
        "Authority configuration requires an authorized scope");
  }

  @Operation(summary = "Certify the authority dependency closure of exact semantic obligations")
  @PostMapping(ServicesAPI.REASONER.SEMANTIC_DEPENDENCIES)
  public org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness
      semanticDependencies(
          @RequestBody
              org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyRequest
                  request,
          Principal principal) {
    if (principal instanceof EngineAuthorization authorization)
      return reasoner.klabService().semanticDependencies(request, authorization.getScope());
    throw new org.springframework.web.server.ResponseStatusException(
        org.springframework.http.HttpStatus.FORBIDDEN,
        "Semantic dependency certification requires an authorized scope");
  }

  @Operation(
      summary = "Validate document semantics",
      description = "Return source-bound diagnostics for a parsed document snapshot")
  @PostMapping(ServicesAPI.REASONER.VALIDATE_DOCUMENT)
  public SemanticValidationResponse validateDocument(
      @RequestBody SemanticValidationRequest request, Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      try {
        request.document();
      } catch (IllegalArgumentException e) {
        throw new org.springframework.web.server.ResponseStatusException(
            org.springframework.http.HttpStatus.BAD_REQUEST, e.getMessage());
      }
      return reasoner.klabService().validateDocument(request, authorization.getScope());
    }
    throw new org.springframework.web.server.ResponseStatusException(
        org.springframework.http.HttpStatus.FORBIDDEN,
        "Semantic validation requires an authorized scope");
  }

  @Operation(
      summary = "Build a concept",
      description = "Replay a portable semantic builder; creates no observations")
  @PostMapping(ServicesAPI.REASONER.BUILD_CONCEPT)
  public @ResponseBody Concept buildConcept(
      @RequestBody ObservableBuildStrategy builder, Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      return reasoner.klabService().buildConcept(builder, authorization.getScope());
    }
    throw new IllegalArgumentException("Semantic construction requires an authorized scope");
  }

  @Operation(
      summary = "Build an observable",
      description = "Replay a portable semantic builder; creates no observations")
  @PostMapping(ServicesAPI.REASONER.BUILD_OBSERVABLE)
  public @ResponseBody Observable buildObservable(
      @RequestBody ObservableBuildStrategy builder, Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      return traced("buildObservable",
          () -> reasoner.klabService().buildObservable(builder, authorization.getScope()));
    }
    throw new IllegalArgumentException("Semantic construction requires an authorized scope");
  }

  private static Concept baseConcept(Semantics value) {
    return value instanceof Concept concept ? concept : value.asConcept();
  }

  private static void requireArguments(
      Semantics[] arguments, int minimum, int maximum, String operation) {
    if (arguments == null || arguments.length < minimum || arguments.length > maximum) {
      String expected = minimum == maximum ? Integer.toString(minimum) : minimum + " to " + maximum;
      throw new IllegalArgumentException(
          operation + " requires " + expected + " concept argument(s)");
    }
    int i = 1;
    for (Semantics argument : arguments) {
      if (argument == null && i < minimum) {
        throw new IllegalArgumentException(operation + " does not accept null concepts");
      }
      i++;
    }
  }

  /**
   * POST /resolve/concept from a semantic definition
   *
   * @param definition
   * @return
   */
  @Operation(
      summary = "Resolve a concept",
      description =
          "Resolve a semantic concept definition, optionally through the resources service")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Concept resolved successfully"),
        @ApiResponse(responseCode = "400", description = "Invalid concept definition")
      })
  @PostMapping(ServicesAPI.REASONER.RESOLVE_CONCEPT)
  public @ResponseBody Concept resolveConcept(
      @Parameter(description = "Concept definition") @RequestBody String definition,
      @Parameter(description = "Use alternative resolution method")
          @RequestParam(name = "alt", required = false)
          boolean alternative,
      Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {

      var scope = authorization.getScope();
      if (alternative) {
        return reasoner.klabService().resolveConceptWithBuilder(definition, scope);
      }
    }
    return reasoner.klabService().resolveConcept(definition);
  }

  @Operation(
      summary = "Compute observation strategies",
      description = "Infers strategies for observing the specified resolution request")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Observation strategies computed successfully"),
        @ApiResponse(responseCode = "400", description = "Invalid resolution request"),
        @ApiResponse(responseCode = "401", description = "Unauthorized")
      })
  @PostMapping(ServicesAPI.REASONER.COMPUTE_OBSERVATION_STRATEGIES)
  public @ResponseBody List<ObservationStrategy> inferStrategies(
      @Parameter(description = "Resolution request") @RequestBody ResolutionRequest request,
      Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      var contextScope =
          authorization
              .getScope(ContextScope.class)
              .withResolutionConstraints(
                  request.getResolutionConstraints().toArray(new ResolutionConstraint[0]));
      return traced("computeObservationStrategies",
          () -> reasoner.klabService().computeObservationStrategies(request.getObservation(), contextScope));
    }
    throw new KlabInternalErrorException("Unexpected implementation of request authorization");
  }

  @Operation(
      summary = "Compute identification strategy",
      description =
          "Infers the most specific strategy for establishing identity for substantials of a specified observable")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Identification strategy computed successfully"),
        @ApiResponse(responseCode = "400", description = "Invalid resolution request"),
        @ApiResponse(responseCode = "401", description = "Unauthorized")
      })
  @PostMapping(ServicesAPI.REASONER.COMPUTE_IDENTIFICATION_STRATEGY)
  public @ResponseBody IdentificationStrategy inferIdentificationStrategy(
      @Parameter(description = "Resolution request") @RequestBody ResolutionRequest request,
      Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      var contextScope =
          authorization
              .getScope(ContextScope.class)
              .withResolutionConstraints(
                  request.getResolutionConstraints().toArray(new ResolutionConstraint[0]));
      return reasoner
          .klabService()
          .computeIdentificationStrategies(request.getObservable(), contextScope);
    }
    throw new KlabInternalErrorException("Unexpected implementation of request authorization");
  }

  /**
   * /resolve/observable
   *
   * @param definition
   * @return
   */
  @Operation(
      summary = "Resolve observable",
      description = "Resolves an observable from its definition")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Observable resolved successfully"),
        @ApiResponse(responseCode = "400", description = "Invalid observable definition")
      })
  @PostMapping(ServicesAPI.REASONER.DECLARE_OBSERVABLE)
  public @ResponseBody Observable declareObservable(
      @RequestBody org.integratedmodelling.klab.api.lang.kim.KimObservable syntax) {
    return reasoner.klabService().declareObservable(syntax);
  }

  @PostMapping(ServicesAPI.REASONER.RESOLVE_OBSERVABLE)
  public @ResponseBody Observable resolveObservable(
      @Parameter(description = "Observable definition") @RequestBody String definition) {
    return reasoner.klabService().resolveObservable(definition);
  }

  /**
   * POST /subsumes
   *
   * @param concepts
   * @return
   */
  @Operation(
      summary = "Check if one concept subsumes another",
      description = "Determines if the first concept subsumes the second concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Subsumption check completed successfully")
      })
  @PostMapping(ServicesAPI.REASONER.SUBSUMES)
  public boolean subsumes(
      @Parameter(description = "Array of two concepts to check") @RequestBody Concept[] concepts) {
    requireArguments(concepts, 2, 2, "Subsumption");
    return reasoner.klabService().is(concepts[0], concepts[1]);
  }

  /**
   * POST /matches
   *
   * @param concepts
   * @return
   */
  @Operation(
      summary = "Check if concepts match",
      description = "Determines if the first concept matches the second concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Match check completed successfully")
      })
  @PostMapping(ServicesAPI.REASONER.MATCHES)
  public boolean matches(
      @Parameter(description = "Array of two semantic expressions to check") @RequestBody
          Semantics[] concepts) {
    requireArguments(concepts, 2, 2, "Matching");
    return reasoner.klabService().match(concepts[0], concepts[1]);
  }

  /**
   * POST /operands
   *
   * @param target
   * @return
   */
  @Operation(
      summary = "Get concept operands",
      description = "Retrieves the operands of the specified concept")
  @ApiResponses(
      value = {@ApiResponse(responseCode = "200", description = "Operands retrieved successfully")})
  @PostMapping(ServicesAPI.REASONER.OPERANDS)
  public @ResponseBody Collection<Concept> operands(
      @Parameter(description = "Target concept") @RequestBody Concept target) {
    return reasoner.klabService().operands(target);
  }

  /**
   * POST /children
   *
   * @param target
   * @return
   */
  @Operation(
      summary = "Get concept children",
      description = "Retrieves the direct children of the specified concept")
  @ApiResponses(
      value = {@ApiResponse(responseCode = "200", description = "Children retrieved successfully")})
  @PostMapping(ServicesAPI.REASONER.CHILDREN)
  public @ResponseBody Collection<Concept> children(
      @Parameter(description = "Target concept") @RequestBody Concept target) {
    return reasoner.klabService().children(target);
  }

  /**
   * POST /parents
   *
   * @param target
   * @return
   */
  @Operation(
      summary = "Get concept parents",
      description = "Retrieves the direct parents of the specified concept")
  @ApiResponses(
      value = {@ApiResponse(responseCode = "200", description = "Parents retrieved successfully")})
  @PostMapping(ServicesAPI.REASONER.PARENTS)
  public @ResponseBody Collection<Concept> parents(
      @Parameter(description = "Target concept") @RequestBody Concept target) {
    return reasoner.klabService().parents(target);
  }

  /**
   * POST /resolving
   *
   * @param target
   * @return
   */
  @Operation(
      summary = "Get concepts resolving another",
      description = "Computes the concepts that resolve an observable")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Resolvers retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.RESOLVING)
  public @ResponseBody Collection<Concept> resolving(
      @Parameter(description = "Target concept") @RequestBody Concept target) {
    return reasoner.klabService().resolving(target);
  }

  /**
   * POST /parent
   *
   * @param c
   * @return
   */
  @Operation(
      summary = "Get concept parent",
      description = "Retrieves the direct parent of the specified concept")
  @ApiResponses(
      value = {@ApiResponse(responseCode = "200", description = "Parent retrieved successfully")})
  @PostMapping(ServicesAPI.REASONER.PARENT)
  public @ResponseBody Concept parent(
      @Parameter(description = "Target concept") @RequestBody Concept c) {
    return reasoner.klabService().parent(c);
  }

  /**
   * POST /allchildren
   *
   * @param target
   * @return
   */
  @Operation(
      summary = "Get all concept children",
      description = "Retrieves all children (direct and indirect) of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "All children retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.ALL_CHILDREN)
  public @ResponseBody Collection<Concept> allChildren(
      @Parameter(description = "Target concept") @RequestBody Concept target) {
    return reasoner.klabService().allChildren(target);
  }

  /**
   * POST /allparents
   *
   * @param target
   * @return
   */
  @Operation(
      summary = "Get all concept parents",
      description = "Retrieves all parents (direct and indirect) of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "All parents retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.ALL_PARENTS)
  public @ResponseBody Collection<Concept> allParents(
      @Parameter(description = "Target concept") @RequestBody Concept target) {
    return reasoner.klabService().allParents(target);
  }

  /**
   * POST /closure
   *
   * @param target
   * @return
   */
  @Operation(
      summary = "Get concept closure",
      description = "Retrieves the closure (all related concepts) of the specified concept")
  @ApiResponses(
      value = {@ApiResponse(responseCode = "200", description = "Closure retrieved successfully")})
  @PostMapping(ServicesAPI.REASONER.CLOSURE)
  public @ResponseBody Collection<Concept> closure(
      @Parameter(description = "Target concept") @RequestBody Concept target) {
    return reasoner.klabService().closure(target);
  }

  @Operation(summary = "Get inferred closure restricted to the accepted authored vocabulary")
  @PostMapping(ServicesAPI.REASONER.AUTHORED_CLOSURE)
  public @ResponseBody Collection<Concept> authoredClosure(@RequestBody Concept target) {
    return reasoner.klabService().authoredClosure(target);
  }

  @Operation(
      summary = "Find source-owned consequence candidates in one accepted semantic generation")
  @PostMapping(ServicesAPI.REASONER.CONSEQUENCE_RULES)
  public @ResponseBody org.integratedmodelling.klab.api.services.reasoner.objects
          .ConsequenceRuleResponse
      consequenceRules(
          @RequestBody
              org.integratedmodelling.klab.api.services.reasoner.objects.ConsequenceRuleQuery
                  query) {
    return reasoner.klabService().consequenceRules(query);
  }

  /** Get the core observable of a concept */
  @Operation(
      summary = "Get core observable",
      description = "Retrieves the core observable of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Core observable retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.CORE_OBSERVABLE)
  public @ResponseBody Concept coreObservable(
      @Parameter(description = "Target concept") @RequestBody Concept first) {
    return reasoner.klabService().coreObservable(first);
  }

  /** Split operators from a concept */
  @Operation(
      summary = "Split operators",
      description = "Splits operators from the specified concept")
  @ApiResponses(
      value = {@ApiResponse(responseCode = "200", description = "Operators split successfully")})
  @PostMapping(ServicesAPI.REASONER.SPLIT_OPERATORS)
  public @ResponseBody Pair<Concept, List<SemanticType>> splitOperators(
      @Parameter(description = "Target concept") @RequestBody Concept concept) {
    return reasoner.klabService().splitOperators(concept);
  }

  /**
   * Asserted or semantic distance between two concepts. If asserted is true, the asserted distance
   * is returned. Otherwise semantic distance is computed, and the input array may contain a third
   * concept to compute the distance in its context.
   */
  @Operation(
      summary = "Calculate distance between concepts",
      description = "Calculates the asserted or semantic distance between two concepts")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Distance calculated successfully")
      })
  @PostMapping(ServicesAPI.REASONER.DISTANCE)
  public int assertedDistance(
      @Parameter(description = "Array of concepts (2 or 3)") @RequestBody Semantics[] concepts,
      @Parameter(description = "Whether to use asserted distance")
          @RequestParam(name = "asserted", defaultValue = "false")
          boolean asserted,
      @RequestParam(name = "knowledgeRevision", defaultValue = "-1") long knowledgeRevision) {
    requireArguments(concepts, 2, 3, "Distance");
    return asserted
        ? knowledgeRevision < 0
            ? reasoner.klabService().assertedDistance(concepts[0], concepts[1])
            : reasoner
                .klabService()
                .assertedDistanceAtRevision(
                    baseConcept(concepts[0]), baseConcept(concepts[1]), knowledgeRevision)
        : knowledgeRevision < 0
            ? reasoner
                .klabService()
                .semanticDistance(
                    concepts[0], concepts[1], concepts.length == 2 ? null : concepts[2])
            : reasoner
                .klabService()
                .semanticDistance(
                    concepts[0],
                    concepts[1],
                    concepts.length == 2 ? null : concepts[2],
                    knowledgeRevision);
  }

  @Operation(summary = "Compute distance against an admitted semantic generation")
  @PostMapping(ServicesAPI.REASONER.VALIDATED_DISTANCE)
  public int validatedDistance(
      @RequestBody Semantics[] concepts,
      @RequestParam(name = "asserted", defaultValue = "false") boolean asserted,
      @RequestParam(name = "knowledgeRevision") long knowledgeRevision) {
    if (knowledgeRevision < 0)
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.BAD_REQUEST,
          "Validated distance requires a nonnegative knowledge revision");
    return assertedDistance(concepts, asserted, knowledgeRevision);
  }

  @Operation(
      summary = "Get concept roles",
      description = "Retrieves the roles of the specified concept")
  @ApiResponses(
      value = {@ApiResponse(responseCode = "200", description = "Roles retrieved successfully")})
  @PostMapping(ServicesAPI.REASONER.ROLES)
  public @ResponseBody Collection<Concept> roles(
      @Parameter(description = "Target concept") @RequestBody Concept concept,
      @Parameter(description = "Whether to get direct roles only")
          @RequestParam(name = "direct", defaultValue = "false")
          boolean direct) {
    return direct
        ? reasoner.klabService().directRoles(concept)
        : reasoner.klabService().roles(concept);
  }

  @Operation(
      summary = "Check if concept has role",
      description = "Determines if the first concept has the second concept as a role")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Role check completed successfully")
      })
  @PostMapping(ServicesAPI.REASONER.HAS_ROLE)
  public boolean hasRole(
      @Parameter(description = "Array of two concepts to check") @RequestBody Concept[] concept,
      @Parameter(description = "Whether to check direct roles only")
          @RequestParam(name = "direct", defaultValue = "false")
          boolean direct) {
    requireArguments(concept, 2, 2, "Role check");
    return direct
        ? reasoner.klabService().hasDirectRole(concept[0], concept[1])
        : reasoner.klabService().hasRole(concept[0], concept[1]);
  }

  @Operation(
      summary = "Get concept inherent",
      description = "Retrieves the inherent concept of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Inherent concept retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.INHERENT)
  public @ResponseBody Concept inherent(
      @Parameter(description = "Target concept") @RequestBody Concept concept,
      @Parameter(description = "Whether to get direct inherent only")
          @RequestParam(name = "direct", defaultValue = "false")
          boolean direct) {
    return direct
        ? reasoner.klabService().directInherent(concept)
        : reasoner.klabService().inherent(concept);
  }

  @Operation(
      summary = "Get concept goal",
      description = "Retrieves the goal concept of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Goal concept retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.GOAL)
  public @ResponseBody Concept goal(
      @Parameter(description = "Target concept") @RequestBody Concept concept,
      @Parameter(description = "Whether to get direct goal only")
          @RequestParam(name = "direct", defaultValue = "false")
          boolean direct) {
    return direct
        ? reasoner.klabService().directGoal(concept)
        : reasoner.klabService().goal(concept);
  }

  @Operation(
      summary = "Get cooccurrent concept",
      description = "Retrieves the cooccurrent concept of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Cooccurrent concept retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.COOCCURRENT)
  public @ResponseBody Concept cooccurrent(
      @Parameter(description = "Target concept") @RequestBody Concept concept,
      @Parameter(description = "Whether to get direct cooccurrent only")
          @RequestParam(name = "direct", defaultValue = "false")
          boolean direct) {
    return direct
        ? reasoner.klabService().directCooccurrent(concept)
        : reasoner.klabService().cooccurrent(concept);
  }

  @Operation(
      summary = "Get causant concept",
      description = "Retrieves the causant concept of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Causant concept retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.CAUSANT)
  public Concept causant(
      @Parameter(description = "Target concept") @RequestBody Concept concept,
      @Parameter(description = "Whether to get direct causant only")
          @RequestParam(name = "direct", defaultValue = "false")
          boolean direct) {
    return direct
        ? reasoner.klabService().directCausant(concept)
        : reasoner.klabService().causant(concept);
  }

  @Operation(
      summary = "Get caused concept",
      description = "Retrieves the caused concept of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Caused concept retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.CAUSED)
  public Concept caused(
      @Parameter(description = "Target concept") @RequestBody Concept concept,
      @Parameter(description = "Whether to get direct caused only")
          @RequestParam(name = "direct", defaultValue = "false")
          boolean direct) {
    return direct
        ? reasoner.klabService().directCaused(concept)
        : reasoner.klabService().caused(concept);
  }

  @Operation(
      summary = "Get adjacent concept",
      description = "Retrieves the adjacent concept of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Adjacent concept retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.ADJACENT)
  public Concept adjacent(
      @Parameter(description = "Target concept") @RequestBody Concept concept,
      @Parameter(description = "Whether to get direct adjacent only")
          @RequestParam(name = "direct", defaultValue = "false")
          boolean direct) {
    return direct
        ? reasoner.klabService().directAdjacent(concept)
        : reasoner.klabService().adjacent(concept);
  }

  @Operation(
      summary = "Get compresent concept",
      description = "Retrieves the compresent concept of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Compresent concept retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.COMPRESENT)
  public Concept compresent(
      @Parameter(description = "Target concept") @RequestBody Concept concept,
      @Parameter(description = "Whether to get direct compresent only")
          @RequestParam(name = "direct", defaultValue = "false")
          boolean direct) {
    return direct
        ? reasoner.klabService().directCompresent(concept)
        : reasoner.klabService().compresent(concept);
  }

  @Operation(
      summary = "Get relative concept",
      description = "Retrieves the relative concept of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Relative concept retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.RELATIVE_TO)
  public Concept relativeTo(
      @Parameter(description = "Target concept") @RequestBody Concept concept) {
    return reasoner.klabService().relativeTo(concept);
  }

  @Operation(
      summary = "Get concept traits",
      description = "Retrieves the traits of the specified concept")
  @ApiResponses(
      value = {@ApiResponse(responseCode = "200", description = "Traits retrieved successfully")})
  @PostMapping(ServicesAPI.REASONER.TRAITS)
  public Collection<Concept> traits(
      @Parameter(description = "Target concept") @RequestBody Concept concept,
      @Parameter(description = "Whether to get direct traits only")
          @RequestParam(name = "direct", defaultValue = "false")
          boolean direct) {
    return direct
        ? reasoner.klabService().directTraits(concept)
        : reasoner.klabService().traits(concept);
  }

  @Operation(
      summary = "Get concept identities",
      description = "Retrieves the identities of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Identities retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.IDENTITIES)
  public Collection<Concept> identities(
      @Parameter(description = "Target concept") @RequestBody Concept concept,
      @Parameter(description = "Whether to get direct identities only")
          @RequestParam(name = "direct", defaultValue = "false")
          boolean direct) {
    return direct
        ? reasoner.klabService().directIdentities(concept)
        : reasoner.klabService().identities(concept);
  }

  @Operation(
      summary = "Get concept attributes",
      description = "Retrieves the attributes of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Attributes retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.ATTRIBUTES)
  public Collection<Concept> attributes(
      @Parameter(description = "Target concept") @RequestBody Concept concept,
      @Parameter(description = "Whether to get direct attributes only")
          @RequestParam(name = "direct", defaultValue = "false")
          boolean direct) {
    return direct
        ? reasoner.klabService().directAttributes(concept)
        : reasoner.klabService().attributes(concept);
  }

  @Operation(
      summary = "Get concept realms",
      description = "Retrieves the realms of the specified concept")
  @ApiResponses(
      value = {@ApiResponse(responseCode = "200", description = "Realms retrieved successfully")})
  @PostMapping(ServicesAPI.REASONER.REALMS)
  public Collection<Concept> realms(
      @Parameter(description = "Target concept") @RequestBody Concept concept,
      @Parameter(description = "Whether to get direct realms only")
          @RequestParam(name = "direct", defaultValue = "false")
          boolean direct) {
    return direct
        ? reasoner.klabService().directRealms(concept)
        : reasoner.klabService().realms(concept);
  }

  @Operation(
      summary = "Get lexical root",
      description = "Retrieves the lexical root (base parent trait) of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Lexical root retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.LEXICAL_ROOT)
  public Concept baseParentTrait(
      @Parameter(description = "Target concept") @RequestBody Concept trait) {
    return reasoner.klabService().lexicalRoot(trait);
  }

  @Operation(
      summary = "Get base observable",
      description = "Retrieves the base observable of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Base observable retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.BASE_OBSERVABLE)
  public Concept baseObservable(
      @Parameter(description = "Target observable") @RequestBody Concept observable) {
    return reasoner.klabService().baseObservable(observable);
  }

  @Operation(
      summary = "Get raw observable",
      description = "Retrieves the raw observable of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Raw observable retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.RAW_OBSERVABLE)
  public Concept rawObservable(
      @Parameter(description = "Target observable") @RequestBody Concept observable) {
    return reasoner.klabService().rawObservable(observable);
  }

  @Operation(
      summary = "Check if type has trait",
      description = "Determines if the semantic type has the specified trait")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Trait check completed successfully")
      })
  @PostMapping(ServicesAPI.REASONER.HAS_TRAIT)
  public boolean hasTrait(
      @Parameter(description = "Semantic type and trait") @RequestBody Concept[] concepts,
      @Parameter(description = "Whether to check direct traits only")
          @RequestParam(name = "direct", defaultValue = "false")
          boolean direct) {
    requireArguments(concepts, 2, 2, "Trait check");
    return direct
        ? reasoner.klabService().hasDirectTrait(concepts[0], concepts[1])
        : reasoner.klabService().hasTrait(concepts[0], concepts[1]);
  }

  @Operation(
      summary = "Check for parent role",
      description = "Determines if the concept has the specified parent role")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Parent role check completed successfully")
      })
  @PostMapping(ServicesAPI.REASONER.HAS_PARENT_ROLE)
  public boolean hasParentRole(
      @Parameter(description = "Target concept and role") @RequestBody Concept[] concepts) {
    requireArguments(concepts, 2, 2, "Parent-role check");
    return reasoner.klabService().hasParentRole(concepts[0], concepts[1]);
  }

  @Operation(
      summary = "Get display name",
      description = "Retrieves the display name of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Display name retrieved successfully")
      })
  public String displayName(
      @Parameter(description = "Target concept") @RequestBody Concept semantics) {
    return reasoner.klabService().displayName(semantics);
  }

  @Operation(
      summary = "Get display label",
      description = "Retrieves the display label of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Display label retrieved successfully")
      })
  public String displayLabel(
      @Parameter(description = "Target concept") @RequestBody Concept concept) {
    return reasoner.klabService().displayLabel(concept);
  }

  @Operation(summary = "Get style", description = "Retrieves the style of the specified concept")
  @ApiResponses(
      value = {@ApiResponse(responseCode = "200", description = "Style retrieved successfully")})
  public String style(@Parameter(description = "Target concept") @RequestBody Concept concept) {
    return reasoner.klabService().style(concept);
  }

  @Operation(
      summary = "Get semantic type",
      description = "Retrieves the semantic type of the specified observable")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Semantic type retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.SEMANTIC_TYPE)
  public SemanticType observableType(
      @Parameter(description = "Target observable") @RequestBody Concept observable,
      @Parameter(description = "Whether to accept traits")
          @RequestParam(name = "acceptTraits", defaultValue = "false")
          boolean acceptTraits) {
    return reasoner.klabService().observableType(observable, acceptTraits);
  }

  @Operation(
      summary = "Get relationship source",
      description = "Retrieves the source concept of the specified relationship")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Relationship source retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.RELATIONSHIP_SOURCE)
  public Concept relationshipSource(
      @Parameter(description = "Target relationship") @RequestBody Concept relationship) {
    return reasoner.klabService().relationshipSource(relationship);
  }

  @Operation(
      summary = "Get relationship sources",
      description = "Retrieves all source concepts of the specified relationship")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Relationship sources retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.RELATIONSHIP_SOURCES)
  public Collection<Concept> relationshipSources(
      @Parameter(description = "Target relationship") @RequestBody Concept relationship) {
    return reasoner.klabService().relationshipSources(relationship);
  }

  @Operation(
      summary = "Get relationship target",
      description = "Retrieves the target concept of the specified relationship")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Relationship target retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.RELATIONSHIP_TARGET)
  public Concept relationshipTarget(
      @Parameter(description = "Target relationship") @RequestBody Concept relationship) {
    return reasoner.klabService().relationshipTarget(relationship);
  }

  @Operation(
      summary = "Get relationship targets",
      description = "Retrieves all target concepts of the specified relationship")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Relationship targets retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.RELATIONSHIP_TARGETS)
  public Collection<Concept> relationshipTargets(
      @Parameter(description = "Target relationship") @RequestBody Concept relationship) {
    return reasoner.klabService().relationshipTargets(relationship);
  }

  @Operation(
      summary = "Get negated concept",
      description = "Retrieves the negated form of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Negated concept retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.NEGATED)
  public Concept negated(@Parameter(description = "Target concept") @RequestBody Concept concept) {
    return reasoner.klabService().negated(concept);
  }

  @Operation(
      summary = "Check if concept is satisfiable",
      description = "Determines if the specified concept is satisfiable")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Satisfiability check completed successfully")
      })
  @PostMapping(ServicesAPI.REASONER.SATISFIABLE)
  public boolean satisfiable(@Parameter(description = "Target concept") @RequestBody Concept ret) {
    return reasoner.klabService().satisfiable(ret);
  }

  @Operation(
      summary = "Get concept domain",
      description = "Retrieves the semantic domain of the specified concept")
  @ApiResponses(
      value = {@ApiResponse(responseCode = "200", description = "Domain retrieved successfully")})
  @PostMapping(ServicesAPI.REASONER.DOMAIN)
  public Semantics domain(
      @Parameter(description = "Target concept") @RequestBody Concept conceptImpl) {
    return reasoner.klabService().domain(conceptImpl);
  }

  @Operation(
      summary = "Get applicable observables",
      description = "Retrieves all observables that are applicable to the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Applicable observables retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.APPLICABLE)
  public Collection<Concept> applicableObservables(
      @Parameter(description = "Target concept") @RequestBody Concept main) {
    return reasoner.klabService().applicableObservables(main);
  }

  @Operation(
      summary = "Get described type",
      description = "Retrieves the described type of the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Described type retrieved successfully"),
        @ApiResponse(responseCode = "400", description = "Concept is invalid in the accepted worldview")
      })
  @PostMapping(ServicesAPI.REASONER.DESCRIBED)
  public Concept describedType(
      @Parameter(description = "Target concept") @RequestBody Concept concept) {
    return reasoner.klabService().describedType(concept);
  }

  @Operation(
      summary = "Check if concepts are compatible",
      description = "Determines if two concepts are compatible with each other")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Compatibility check completed successfully")
      })
  @PostMapping(ServicesAPI.REASONER.COMPATIBLE)
  public boolean compatible(
      @Parameter(description = "Array of two semantic expressions to check") @RequestBody
          Semantics[] args) {
    requireArguments(args, 2, 2, "Compatibility check");
    return reasoner.klabService().compatible(args[0], args[1]);
  }

  @Operation(
      summary = "Check if concepts are contextually compatible",
      description = "Determines if two concepts are compatible in the context of a third concept")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Contextual compatibility check completed successfully")
      })
  @PostMapping(ServicesAPI.REASONER.CONTEXTUALLY_COMPATIBLE)
  public boolean contextuallyCompatible(
      @Parameter(description = "Array of three semantic expressions to check") @RequestBody
          Semantics[] args) {
    requireArguments(args, 3, 3, "Contextual compatibility check");
    return reasoner.klabService().contextuallyCompatible(args[0], args[1], args[2]);
  }

  @Operation(
      summary = "Check if concept is occurrent",
      description = "Determines if the specified concept is occurrent")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Occurrent check completed successfully")
      })
  @PostMapping(ServicesAPI.REASONER.OCCURRENT)
  public boolean occurrent(
      @Parameter(description = "Target concept") @RequestBody Concept concept) {
    return reasoner.klabService().occurrent(concept);
  }

  @Operation(
      summary = "Get least general common concept",
      description = "Retrieves the least general concept that is common to all input concepts")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Least general common concept retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.LGC)
  public Concept leastGeneralCommon(
      @Parameter(description = "Collection of concepts") @RequestBody Collection<Concept> cc) {
    return reasoner.klabService().leastGeneralCommon(cc);
  }

  @Operation(
      summary = "Check if concept is affected by another",
      description = "Determines if the first concept is affected by the second concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Affected check completed successfully")
      })
  @PostMapping(ServicesAPI.REASONER.AFFECTED_BY)
  public boolean affectedBy(
      @Parameter(description = "Array of two concepts to check") @RequestBody Concept[] args) {
    requireArguments(args, 2, 2, "Affected-by check");
    return reasoner.klabService().affectedBy(args[0], args[1]);
  }

  @Operation(
      summary = "Check if concept is created by another",
      description = "Determines if the first concept is created by the second concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Creation check completed successfully")
      })
  @PostMapping(ServicesAPI.REASONER.CREATED_BY)
  public boolean createdBy(
      @Parameter(description = "Array of two concepts to check") @RequestBody Concept[] args) {
    requireArguments(args, 2, 2, "Created-by check");
    return reasoner.klabService().createdBy(args[0], args[1]);
  }

  @Operation(
      summary = "Get affected or created concepts",
      description = "Retrieves all concepts that are affected or created by the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Affected or created concepts retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.AFFECTED_OR_CREATED)
  public Collection<Concept> affectedOrCreated(
      @Parameter(description = "Target concept") @RequestBody Concept semantics) {
    return reasoner.klabService().affectedOrCreated(semantics);
  }

  @PostMapping(ServicesAPI.REASONER.INFLUENCES)
  public Collection<org.integratedmodelling.klab.api.knowledge.SemanticInfluence> influences(
      @RequestBody Concept semantics) {
    return reasoner.klabService().influences(semantics);
  }

  @Operation(
      summary = "Get affected concepts",
      description = "Retrieves all concepts that are affected by the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Affected concepts retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.AFFECTED)
  public Collection<Concept> affected(
      @Parameter(description = "Target concept") @RequestBody Concept semantics) {
    return reasoner.klabService().affected(semantics);
  }

  @Operation(
      summary = "Get created concepts",
      description = "Retrieves all concepts that are created by the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Created concepts retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.CREATED)
  public Collection<Concept> created(
      @Parameter(description = "Target concept") @RequestBody Concept semantics) {
    return reasoner.klabService().created(semantics);
  }

  @Operation(
      summary = "Get roles for concept",
      description =
          "Retrieves all roles for the specified concept, optionally in context of another concept")
  @ApiResponses(
      value = {@ApiResponse(responseCode = "200", description = "Roles retrieved successfully")})
  @PostMapping(ServicesAPI.REASONER.ROLES_FOR)
  public Collection<Concept> rolesFor(
      @Parameter(description = "Array of one or two concepts") @RequestBody Concept[] args) {
    requireArguments(args, 1, 2, "Context role inference");
    try {
      return reasoner.klabService().rolesFor(args[0], args.length == 1 ? null : args[1]);
    } catch (IllegalArgumentException e) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
    } catch (IllegalStateException e) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }
  }

  @Operation(
      summary = "Get implied role",
      description =
          "Retrieves the implied role for the specified concept, optionally in context of another concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Implied role retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.IMPLIED_ROLE)
  public Concept impliedRole(
      @Parameter(description = "Array of one or two concepts") @RequestBody Concept[] args) {
    requireArguments(args, 1, 2, "Implied-role inference");
    try {
      return reasoner.klabService().impliedRole(args[0], args.length == 1 ? null : args[1]);
    } catch (IllegalArgumentException e) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
    } catch (IllegalStateException e) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }
  }

  @PostMapping(ServicesAPI.REASONER.CONCRETIZE)
  public Semantics concretize(@RequestBody ConcretizationRequest request) {
    try {
      return reasoner.klabService().concretize(request.pattern(), request.concreteConcepts());
    } catch (IllegalArgumentException e) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
    }
  }

  @Operation(
      summary = "Get core substantial",
      description = "Retrieves the core substantial type for the passed type")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Core substantial retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.CORE_SUBSTANTIAL)
  public Concept coreSubstantial(
      @Parameter(description = "The substantial concept to analyze") @RequestBody Concept arg,
      Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      var scope = authorization.getScope();
      return reasoner.klabService().baseSubstantialType(arg, scope);
    }
    throw new IllegalArgumentException("Principal must be an EngineAuthorization");
  }

  @Operation(
      summary = "Get implied roles",
      description = "Retrieves all implied roles for the specified concept")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Implied roles retrieved successfully")
      })
  @PostMapping(ServicesAPI.REASONER.IMPLIED_ROLES)
  public @ResponseBody Collection<Concept> impliedRoles(
      @Parameter(description = "Target role concept") @RequestBody Concept role,
      @Parameter(description = "Whether to include relationship endpoints")
          @RequestParam(name = "includeRelationshipEndpoints", defaultValue = "false")
          boolean includeRelationshipEndpoints) {
    return reasoner.klabService().impliedRoles(role, includeRelationshipEndpoints);
  }
}
