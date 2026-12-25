package org.integratedmodelling.common.services.client;

import org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard;
import org.integratedmodelling.common.utils.SemanticSyntax;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.google.common.collect.Lists;
import java.io.File;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import org.integratedmodelling.common.diagnostics.SemanticOperationTrace;
import org.integratedmodelling.common.services.ReasonerCapabilitiesImpl;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.configuration.Settings;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.exceptions.KlabUnimplementedException;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.LogicalConnector;
import org.integratedmodelling.klab.api.lang.kim.KimConceptStatement;
import org.integratedmodelling.klab.api.scope.*;
import org.integratedmodelling.klab.api.services.*;
import org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityMatchRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticSearchRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticSearchResponse;
import org.integratedmodelling.klab.api.services.reasoner.objects.ConcretizationRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse;
import org.integratedmodelling.klab.api.services.resolver.objects.ResolutionRequest;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;

/**
 * TODO the reasoner client should cache a configurable amount of info so to minimize the likely
 * frequent back-and-forth with the server. Best candidates are the RESOLVE/DECLARE endpoints and
 * the COMPATIBLE ones. We could also compile full info at x-level inheritance about each
 * concept/observable and cache that instead of asking for frequent atomic ops, maybe even based on
 * frequency and/or memory available to the client.
 */
public class ReasonerClient extends BaseServiceClient implements Reasoner, Reasoner.Admin {

  @Override
  public org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding
      beginSemanticCycle(String runtimeServiceId, String contextId, String cycleId, Scope scope) {
    return beginSemanticCycleResult(runtimeServiceId, contextId, cycleId, scope).requireBinding();
  }

  @Override
  public org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBeginResult
      beginSemanticCycleResult(
          String runtimeServiceId, String contextId, String cycleId, Scope scope) {
    return client
        .withScope(SemanticCycleFacade.ownershipScope(scope))
        .postRequired(
            ServicesAPI.REASONER.SEMANTIC_CYCLE_BEGIN,
            new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleRequest(
                runtimeServiceId, contextId, cycleId, null),
            org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBeginResult
                .class);
  }

  @Override
  public void releaseSemanticCycle(
      org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding binding,
      String runtimeServiceId,
      String contextId,
      String cycleId,
      Scope scope) {
    var owner = scope instanceof SessionScope
        ? scope.getParentScope(Scope.Type.USER, UserScope.class) : scope;
    if (!(owner instanceof UserScope) || owner instanceof SessionScope)
      throw new SecurityException("Semantic cycle cleanup requires an authenticated user scope");
    var cleanup = client.withScope(owner);
    var request = new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleRequest(
        runtimeServiceId, contextId, cycleId, binding);
    for (int attempt = 0; ; attempt++) {
      try {
        var accepted = cleanup.postWithStatus(
            ServicesAPI.REASONER.SEMANTIC_CYCLE_RELEASE, request, Boolean.class);
        if (!Boolean.TRUE.equals(accepted))
          throw new IllegalStateException("Semantic cycle release was not acknowledged");
        return;
      } catch (org.integratedmodelling.common.utils.Utils.Http.Client.RequestFailure failure) {
        // Release is idempotent for this exact owner/binding. Never retry authorization errors.
        if (attempt >= 2 || Thread.currentThread().isInterrupted()
            || (failure.getStatus() != 0 && failure.getStatus() < 500)) throw failure;
      }
    }
  }

  @Override
  public Reasoner bindSemanticCycle(
      org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding binding,
      String runtimeServiceId,
      String contextId,
      String cycleId,
      Scope scope) {
    if (binding == null || !Objects.equals(serviceId(), binding.reasonerServiceId()))
      throw new SecurityException("Semantic cycle belongs to another Reasoner");
    var request =
        new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleRequest(
            runtimeServiceId, contextId, cycleId, binding);
    return SemanticCycleFacade.create(
        this,
        request,
        scope,
        (call, authorized) ->
            semanticClient(SemanticCycleFacade.transportScope(call, authorized), call.method())
                .postRequired(
                    ServicesAPI.REASONER.SEMANTIC_CYCLE_INVOKE,
                    call,
                    org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleResult
                        .class));
  }

  private Utils.Http.Client semanticClient(Scope scope, String operation) {
    var scoped = client.withScope(scope);
    var id = SemanticOperationTrace.currentId(operation);
    return id == null ? scoped : scoped.withHeader(SemanticOperationTrace.HEADER, id);
  }

  // TODO link to configuration for debugging
  private boolean useCaches = true;
  private volatile Capabilities capabilities;

  private record BinaryKey(long revision, Concept first, Concept second) {}

  private record DistanceKey(long revision, String target, String other, String context) {}

  private static String semanticKey(Semantics value) {
    if (value == null) return "<null>";
    if (!(value instanceof Observable o)) return "concept:" + value.getUrn();
    return "observable:"
        + o.getUrn()
        + "|observer="
        + (o.getObserverSemantics() == null ? "<absolute>" : o.getObserverSemantics().getUrn())
        + "|method="
        + o.getContextualization()
        + "|unit="
        + o.getUnit()
        + "|currency="
        + o.getCurrency()
        + "|range="
        + o.getRange()
        + "|genericComponents="
        + o.getGenericComponents().stream().map(c -> c.getUrn()).sorted().toList();
  }

  /** Caches for concepts and observables. */
  private final Cache<String, Concept> concepts =
      Caffeine.newBuilder().maximumSize(2_000).recordStats().build();

  private final Cache<String, Observable> observables =
      Caffeine.newBuilder().maximumSize(2_000).recordStats().build();

  private final Cache<BinaryKey, Boolean> subsumption =
      Caffeine.newBuilder().maximumSize(20_000).recordStats().build();

  private final Cache<DistanceKey, Integer> semanticDistances =
      Caffeine.newBuilder().maximumSize(10_000).recordStats().build();

  ReasonerClient(
      ServiceClientCatalog.ClientMonitor monitor,
      Scope userScope,
      Settings settings,
      BiConsumer<ServiceStatus, Boolean>... statusListeners) {
    super(monitor, userScope, settings, statusListeners);
  }

  @Override
  public Capabilities capabilities(Scope scope) {
    Capabilities latest = getCapabilities(scope, ReasonerCapabilitiesImpl.class);
    Capabilities previous = capabilities;
    if (previous != null && previous.getKnowledgeRevision() != latest.getKnowledgeRevision()) {
      invalidateCaches();
    }
    capabilities = latest;
    return latest;
  }

  @Override
  public Concept resolveConcept(String definition) {
    if (!useCaches) {
      return resolveConceptInternal(removeExcessParentheses(definition));
    }
    String normalized = removeExcessParentheses(definition);
    Concept resolved = concepts.getIfPresent(normalized);
    if (resolved == null) {
      resolved = resolveConceptInternal(normalized);
      // Preserve failure diagnostics for the caller, but allow subsequent attempts to retry.
      if (resolved != null && !resolved.is(SemanticType.NOTHING))
        concepts.put(normalized, resolved);
    }
    return resolved == null ? Concept.nothing() : resolved;
  }

  @Override
  public Observable resolveObservable(String definition) {
    if (!useCaches) {
      return resolveObservableInternal(removeExcessParentheses(definition));
    }
    String normalized = removeExcessParentheses(definition);
    Observable resolved = observables.getIfPresent(normalized);
    if (resolved == null) {
      resolved = resolveObservableInternal(normalized);
      if (resolved != null && !resolved.is(SemanticType.NOTHING))
        observables.put(normalized, resolved);
    }
    return resolved == null ? Observable.nothing(null) : resolved;
  }

  private String removeExcessParentheses(String definition) {
    return org.integratedmodelling.common.utils.SemanticSyntax.stripOuterParentheses(definition);
  }

  public Concept resolveConceptInternal(String definition) {
    SemanticSyntax.requireSupportedDeclaration(definition);
    return client.postRequired(ServicesAPI.REASONER.RESOLVE_CONCEPT, definition, Concept.class);
  }

  @Override
  public org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistResponse
      authorityCodelists(
          org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistRequest
              request,
          Scope scope) {
    return client
        .withScope(scope)
        .postRequired(
            ServicesAPI.REASONER.AUTHORITY_CODELISTS,
            request,
            org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistResponse
                .class);
  }

  @Override
  public String configureAuthority(
      org.integratedmodelling.klab.api.services.Authority.ConfigurationRequest request,
      Scope scope) {
    return client
        .withScope(scope)
        .postRequired(ServicesAPI.REASONER.CONFIGURE_AUTHORITY, request, String.class);
  }

  @Override
  public Concept resolveAuthorityHierarchy(String authority, String identity, Scope scope) {
    return client
        .withScope(scope)
        .postRequired(
            ServicesAPI.REASONER.AUTHORITY_HIERARCHY,
            new org.integratedmodelling.klab.api.services.reasoner.objects
                .AuthorityHierarchyRequest(authority, identity),
            Concept.class);
  }

  @Override
  public org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse
      searchAuthority(
          org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchRequest request,
          Scope scope) {
    return client
        .withScope(scope)
        .postRequired(
            ServicesAPI.REASONER.AUTHORITY_SEARCH,
            request,
            org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse
                .class);
  }

  @Override
  public AuthorityMatchRequest.Result matchAuthorityIdentities(AuthorityMatchRequest request, Scope scope) {
    return client.withScope(scope).postRequired(ServicesAPI.REASONER.AUTHORITY_MATCH, request,
        AuthorityMatchRequest.Result.class);
  }

  @Override
  public SemanticSearchResponse semanticSearch(SemanticSearchRequest request, Scope scope) {
    return checkSearchResult(client.withScope(scope)
        .postRequired(ServicesAPI.REASONER.SEMANTIC_SEARCH, request, SemanticSearchResponse.class));
  }

  @Override
  public Map<String, java.net.URL> getAuthorityDocumentation(
      String authority, String identity, Scope scope) {
    var response =
        client
            .withScope(scope)
            .get(
                ServicesAPI.REASONER.AUTHORITY_DOCUMENTATION,
                Map.class,
                "authority",
                authority,
                "identity",
                identity);
    if (response == null)
      throw new org.integratedmodelling.klab.api.exceptions.KlabServiceAccessException(
          "Authority documentation lookup failed");
    var result = new java.util.LinkedHashMap<String, java.net.URL>();
    for (Object key : response.keySet()) {
      try {
        if (!(key instanceof String type) || !(response.get(key) instanceof String value))
          throw new IllegalArgumentException("Invalid documentation entry");
        result.put(type, java.net.URI.create(value).toURL());
      } catch (IllegalArgumentException | java.net.MalformedURLException e) {
        throw new org.integratedmodelling.klab.api.exceptions.KlabServiceAccessException(
            "Invalid authority documentation URL response");
      }
    }
    return Map.copyOf(result);
  }

  @Override
  public Observable declareObservable(
      org.integratedmodelling.klab.api.lang.kim.KimObservable syntax) {
    var expected = org.integratedmodelling.klab.api.knowledge.ValueExpression.project(syntax).expression();
    var result = client.postRequired(ServicesAPI.REASONER.DECLARE_OBSERVABLE, syntax, Observable.class);
    if (!java.util.Objects.equals(expected, result.getValueExpression()))
      throw incompatibleDeclaration();
    return result;
  }

  public Observable resolveObservableInternal(String definition) {
    var result = client.postRequired(
        ServicesAPI.REASONER.RESOLVE_OBSERVABLE, definition, Observable.class);
    verifyDeclaration(definition, result);
    return result;
  }

  @Override
  public boolean is(Semantics conceptImpl, Semantics other) {
    var key = new BinaryKey(currentRevision(), conceptImpl.asConcept(), other.asConcept());
    return subsumption.get(
        key,
        ignored -> {
          Boolean result =
              client.postRequired(
                  ServicesAPI.REASONER.SUBSUMES,
                  List.of(conceptImpl.asConcept(), other.asConcept()),
                  Boolean.class);
          if (result == null) {
            throw new org.integratedmodelling.klab.api.exceptions.KlabServiceAccessException(
                "Subsumption check returned an empty response");
          }
          return result;
        });
  }

  @Override
  public Collection<Concept> operands(Semantics target) {
    return client.postCollection(ServicesAPI.REASONER.OPERANDS, target.asConcept(), Concept.class);
  }

  @Override
  public Collection<Concept> children(Semantics target) {
    return client.postCollection(ServicesAPI.REASONER.CHILDREN, target.asConcept(), Concept.class);
  }

  @Override
  public Collection<Concept> parents(Semantics target) {
    return client.postCollection(ServicesAPI.REASONER.PARENTS, target.asConcept(), Concept.class);
  }

  @Override
  public Concept parent(Semantics target) {
    return client.post(ServicesAPI.REASONER.PARENT, target.asConcept(), Concept.class);
  }

  @Override
  public Concept compose(Collection<Concept> concepts, LogicalConnector connector) {
    if (concepts.isEmpty()) {
      return Concept.nothing();
    }
    if (concepts.size() == 1) {
      return concepts.iterator().next();
    }
    String operator =
        switch (connector) {
          case UNION -> " or ";
          case INTERSECTION -> " and ";
          default ->
              throw new KlabIllegalArgumentException("Unsupported semantic connector " + connector);
        };
    return resolveConcept(
        concepts.stream()
            .map(Concept::getUrn)
            .collect(java.util.stream.Collectors.joining(operator)));
  }

  @Override
  public Collection<Concept> allChildren(Semantics target) {
    return client.postCollection(
        ServicesAPI.REASONER.ALL_CHILDREN, target.asConcept(), Concept.class);
  }

  @Override
  public Collection<Concept> allParents(Semantics target) {
    return client.postCollection(
        ServicesAPI.REASONER.ALL_PARENTS, target.asConcept(), Concept.class);
  }

  @Override
  public Collection<Concept> closure(Semantics target) {
    return client.postCollection(ServicesAPI.REASONER.CLOSURE, target.asConcept(), Concept.class);
  }

  @Override
  public Collection<Concept> authoredClosure(Semantics target) {
    var result =
        client.postCollectionOrThrow(
            ServicesAPI.REASONER.AUTHORED_CLOSURE, target.asConcept(), Concept.class);
    if (result == null)
      throw new IllegalStateException("Reasoner did not return an authored vocabulary closure");
    return result;
  }

  @Override
  public org.integratedmodelling.klab.api.services.reasoner.objects.ConsequenceRuleResponse
      consequenceRules(
          org.integratedmodelling.klab.api.services.reasoner.objects.ConsequenceRuleQuery query) {
    var result =
        client.post(
            ServicesAPI.REASONER.CONSEQUENCE_RULES,
            query,
            org.integratedmodelling.klab.api.services.reasoner.objects.ConsequenceRuleResponse
                .class);
    return result == null
        ? new org.integratedmodelling.klab.api.services.reasoner.objects.ConsequenceRuleResponse(
            org.integratedmodelling.klab.api.services.reasoner.objects.ConsequenceRuleResponse
                .Status.UNAVAILABLE,
            null,
            java.util.List.of(),
            null,
            "Authored consequence query is unavailable from the selected Reasoner")
        : result;
  }

  @Override
  public int semanticDistance(Semantics target, Semantics other) {
    return semanticDistance(target, other, null);
  }

  @Override
  public int semanticDistance(Semantics target, Semantics other, Semantics context) {
    var key =
        new DistanceKey(
            currentRevision(), semanticKey(target), semanticKey(other), semanticKey(context));
    return semanticDistances.get(
        key,
        ignored ->
            client.post(
                ServicesAPI.REASONER.DISTANCE,
                Lists.newArrayList(target, other, context),
                Integer.class));
  }

  @Override
  public int semanticDistance(
      Semantics target, Semantics requested, Semantics context, long expectedKnowledgeRevision) {
    if (expectedKnowledgeRevision < 0) return -50;
    // Preserve complete wrappers; server compatibility/representation checks use the same receipt.
    return validatedDistanceScore(
        Lists.newArrayList(target, requested, context),
        "knowledgeRevision",
        Long.toString(expectedKnowledgeRevision));
  }

  private int validatedDistanceScore(Object payload, Object... parameters) {
    Integer score =
        client.postRequired(
            ServicesAPI.REASONER.VALIDATED_DISTANCE, payload, Integer.class, parameters);
    if (score == null)
      throw new org.integratedmodelling.common.utils.Utils.Http.Client.RequestFailure(
          0, "Validated semantic distance returned no score", null);
    return score;
  }

  @Override
  public Concept coreObservable(Semantics target) {
    return client.post(ServicesAPI.REASONER.CORE_OBSERVABLE, target.asConcept(), Concept.class);
  }

  @Override
  public Concept baseSubstantialType(Semantics concept, Scope scope) {
    // TODO this is called frequently for the same type, should cache
    return client
        // using the user scope because it's guaranteed to be there even just after the context
        // scope was created, to avoid missing the user scope because it's being broadcast at the
        // moment of the call
        .withScope(scope.getParentScope(Scope.Type.USER, UserScope.class))
        .post(ServicesAPI.REASONER.CORE_SUBSTANTIAL, concept.asConcept(), Concept.class);
  }

  @Override
  public Pair<Concept, List<SemanticType>> splitOperators(Semantics concept) {
    throw new KlabUnimplementedException(
        "The split-operator response needs a typed transport object");
  }

  @Override
  public int assertedDistance(Semantics from, Semantics to) {
    return client.post(
        ServicesAPI.REASONER.DISTANCE,
        Lists.newArrayList(from.asConcept(), to.asConcept()),
        Integer.class,
        "asserted",
        "true");
  }

  @Override
  public Collection<Concept> roles(Semantics concept) {
    return client.postCollection(ServicesAPI.REASONER.ROLES, concept.asConcept(), Concept.class);
  }

  @Override
  public boolean hasRole(Semantics concept, Concept role) {
    return client.post(
        ServicesAPI.REASONER.HAS_ROLE, List.of(concept.asConcept(), role), Boolean.class);
  }

  @Override
  public boolean hasDirectRole(Semantics concept, Concept role) {
    return client.post(
        ServicesAPI.REASONER.HAS_ROLE,
        List.of(concept.asConcept(), role),
        Boolean.class,
        "direct",
        "true");
  }

  @Override
  public Concept directInherent(Semantics concept) {
    return client.post(
        ServicesAPI.REASONER.INHERENT, concept.asConcept(), Concept.class, "direct", "true");
  }

  @Override
  public Concept inherent(Semantics concept) {
    return client.post(ServicesAPI.REASONER.INHERENT, concept.asConcept(), Concept.class);
  }

  @Override
  public Concept directGoal(Semantics concept) {
    return client.post(
        ServicesAPI.REASONER.GOAL, concept.asConcept(), Concept.class, "direct", "true");
  }

  @Override
  public Concept goal(Semantics concept) {
    return client.post(ServicesAPI.REASONER.GOAL, concept.asConcept(), Concept.class);
  }

  @Override
  public Concept directCooccurrent(Semantics concept) {
    return client.post(
        ServicesAPI.REASONER.COOCCURRENT, concept.asConcept(), Concept.class, "direct", "true");
  }

  @Override
  public Concept directCausant(Semantics concept) {
    return client.post(
        ServicesAPI.REASONER.CAUSANT, concept.asConcept(), Concept.class, "direct", "true");
  }

  @Override
  public Concept directCaused(Semantics concept) {
    return client.post(
        ServicesAPI.REASONER.CAUSED, concept.asConcept(), Concept.class, "direct", "true");
  }

  @Override
  public Concept directAdjacent(Semantics concept) {
    return client.post(
        ServicesAPI.REASONER.ADJACENT, concept.asConcept(), Concept.class, "direct", "true");
  }

  @Override
  public Concept directCompresent(Semantics concept) {
    return client.post(
        ServicesAPI.REASONER.COMPRESENT, concept.asConcept(), Concept.class, "direct", "true");
  }

  @Override
  public Concept directRelativeTo(Semantics concept) {
    return client.post(
        ServicesAPI.REASONER.RELATIVE_TO, concept.asConcept(), Concept.class, "direct", "true");
  }

  @Override
  public Concept cooccurrent(Semantics concept) {
    return client.post(ServicesAPI.REASONER.COOCCURRENT, concept.asConcept(), Concept.class);
  }

  @Override
  public Concept causant(Semantics concept) {
    return client.post(ServicesAPI.REASONER.CAUSANT, concept.asConcept(), Concept.class);
  }

  @Override
  public Concept caused(Semantics concept) {
    return client.post(ServicesAPI.REASONER.CAUSED, concept.asConcept(), Concept.class);
  }

  @Override
  public Concept adjacent(Semantics concept) {
    return client.post(ServicesAPI.REASONER.ADJACENT, concept.asConcept(), Concept.class);
  }

  @Override
  public Concept compresent(Semantics concept) {
    return client.post(ServicesAPI.REASONER.COMPRESENT, concept.asConcept(), Concept.class);
  }

  @Override
  public Concept relativeTo(Semantics concept) {
    return client.post(ServicesAPI.REASONER.RELATIVE_TO, concept.asConcept(), Concept.class);
  }

  @Override
  public Collection<Concept> traits(Semantics concept) {
    return client.postCollection(ServicesAPI.REASONER.TRAITS, concept.asConcept(), Concept.class);
  }

  @Override
  public Collection<Concept> identities(Semantics concept) {
    return client.postCollection(
        ServicesAPI.REASONER.IDENTITIES, concept.asConcept(), Concept.class);
  }

  @Override
  public Collection<Concept> directIdentities(Semantics concept) {
    return client.postCollection(
        ServicesAPI.REASONER.IDENTITIES, concept.asConcept(), Concept.class, "direct", "true");
  }

  @Override
  public Collection<Concept> directAttributes(Semantics concept) {
    return client.postCollection(
        ServicesAPI.REASONER.ATTRIBUTES, concept.asConcept(), Concept.class, "direct", "true");
  }

  @Override
  public Collection<Concept> attributes(Semantics concept) {
    return client.postCollection(
        ServicesAPI.REASONER.ATTRIBUTES, concept.asConcept(), Concept.class);
  }

  @Override
  public Collection<Concept> realms(Semantics concept) {
    return client.postCollection(ServicesAPI.REASONER.REALMS, concept.asConcept(), Concept.class);
  }

  @Override
  public Collection<Concept> directRealms(Semantics concept) {
    return client.postCollection(
        ServicesAPI.REASONER.REALMS, concept.asConcept(), Concept.class, "direct", "true");
  }

  @Override
  public Concept lexicalRoot(Semantics trait) {
    return client.post(ServicesAPI.REASONER.LEXICAL_ROOT, trait.asConcept(), Concept.class);
  }

  @Override
  public Concept baseObservable(Semantics observable) {
    return client.post(ServicesAPI.REASONER.BASE_OBSERVABLE, observable.asConcept(), Concept.class);
  }

  @Override
  public Concept rawObservable(Semantics observable) {
    return client.post(ServicesAPI.REASONER.RAW_OBSERVABLE, observable.asConcept(), Concept.class);
  }

  @Override
  public boolean hasTrait(Semantics type, Concept trait) {
    return client.post(
        ServicesAPI.REASONER.HAS_TRAIT, List.of(type.asConcept(), trait), Boolean.class);
  }

  @Override
  public boolean hasDirectTrait(Semantics type, Concept trait) {
    return client.post(
        ServicesAPI.REASONER.HAS_TRAIT,
        List.of(type.asConcept(), trait),
        Boolean.class,
        "direct",
        "true");
  }

  @Override
  public boolean hasParentRole(Semantics o1, Concept t) {
    return client.post(
        ServicesAPI.REASONER.HAS_PARENT_ROLE, List.of(o1.asConcept(), t), Boolean.class);
  }

  @Override
  public Collection<Concept> directTraits(Semantics concept) {
    return client.postCollection(
        ServicesAPI.REASONER.TRAITS, concept.asConcept(), Concept.class, "direct", "true");
  }

  @Override
  public Collection<Concept> directRoles(Semantics concept) {
    return client.postCollection(
        ServicesAPI.REASONER.ROLES, concept.asConcept(), Concept.class, "direct", "true");
  }

  @Override
  public String displayName(Semantics semantics) {
    return semantics.displayName();
  }

  @Override
  public String displayLabel(Semantics concept) {
    return concept.displayLabel();
  }

  @Override
  public String style(Concept concept) {
    throw new KlabUnimplementedException("Reasoner concept styling is not supported");
  }

  @Override
  public SemanticType observableType(Semantics observable, boolean acceptTraits) {
    if (observable instanceof Observable o && o.getArtifactType() == Artifact.Type.VOID) {
      return SemanticType.NOTHING;
    }
    var types = java.util.EnumSet.copyOf(observable.asConcept().getType());
    types.retainAll(SemanticType.BASE_MODELABLE_TYPES);
    if (types.size() != 1) {
      throw new KlabIllegalArgumentException("Not an observable semantic type: " + observable);
    }
    return types.iterator().next();
  }

  @Override
  public Concept relationshipSource(Semantics relationship) {
    return relationshipSources(relationship).stream().findFirst().orElse(null);
  }

  @Override
  public Collection<Concept> relationshipSources(Semantics relationship) {
    return client.postCollection(
        ServicesAPI.REASONER.RELATIONSHIP_SOURCES, relationship.asConcept(), Concept.class);
  }

  @Override
  public Concept relationshipTarget(Semantics relationship) {
    return relationshipTargets(relationship).stream().findFirst().orElse(null);
  }

  @Override
  public Collection<Concept> relationshipTargets(Semantics relationship) {
    return client.postCollection(
        ServicesAPI.REASONER.RELATIONSHIP_TARGETS, relationship.asConcept(), Concept.class);
  }

  @Override
  public Collection<Concept> resolving(Semantics relationship) {
    return client.postCollectionOrThrow(
        ServicesAPI.REASONER.RESOLVING, relationship.asConcept(), Concept.class);
  }

  @Override
  public Concept negated(Concept concept) {
    return client.post(ServicesAPI.REASONER.NEGATED, concept.asConcept(), Concept.class);
  }

  @Override
  public boolean satisfiable(Semantics concept) {
    return client.post(ServicesAPI.REASONER.SATISFIABLE, concept.asConcept(), Boolean.class);
  }

  @Override
  public Semantics domain(Semantics concept) {
    return client.post(ServicesAPI.REASONER.DOMAIN, concept.asConcept(), Concept.class);
  }

  @Override
  public Collection<Concept> applicableObservables(Concept concept) {
    return client.postCollection(
        ServicesAPI.REASONER.APPLICABLE, concept.asConcept(), Concept.class);
  }

  @Override
  public Concept describedType(Semantics concept) {
    return client.post(ServicesAPI.REASONER.DESCRIBED, concept.asConcept(), Concept.class);
  }

  @Override
  public boolean compatible(Semantics concept, Semantics other) {
    return client.post(ServicesAPI.REASONER.COMPATIBLE, List.of(concept, other), Boolean.class);
  }

  @Override
  public boolean contextuallyCompatible(Semantics focus, Semantics context1, Semantics context2) {
    return client.post(
        ServicesAPI.REASONER.CONTEXTUALLY_COMPATIBLE,
        List.of(focus, context1, context2),
        Boolean.class);
  }

  @Override
  public boolean occurrent(Semantics concept) {
    return client.post(ServicesAPI.REASONER.OCCURRENT, concept.asConcept(), Boolean.class);
  }

  @Override
  public Concept leastGeneralCommon(Collection<Concept> cc) {
    return client.post(ServicesAPI.REASONER.LGC, cc, Concept.class);
  }

  @Override
  public boolean affectedBy(Semantics affected, Semantics affecting) {
    return client.post(
        ServicesAPI.REASONER.AFFECTED_BY,
        List.of(affected.asConcept(), affecting.asConcept()),
        Boolean.class);
  }

  @Override
  public boolean createdBy(Semantics affected, Semantics affecting) {
    return client.post(
        ServicesAPI.REASONER.CREATED_BY,
        List.of(affected.asConcept(), affecting.asConcept()),
        Boolean.class);
  }

  @Override
  public Collection<Concept> affectedOrCreated(Semantics semantics) {
    return client.postCollection(
        ServicesAPI.REASONER.AFFECTED_OR_CREATED, semantics.asConcept(), Concept.class);
  }

  @Override
  public Collection<Concept> affected(Semantics semantics) {
    return client.postCollection(
        ServicesAPI.REASONER.AFFECTED, semantics.asConcept(), Concept.class);
  }

  @Override
  public Collection<org.integratedmodelling.klab.api.knowledge.SemanticInfluence> influences(
      Semantics semantics) {
    return client.postCollection(
        ServicesAPI.REASONER.INFLUENCES,
        semantics.asConcept(),
        org.integratedmodelling.klab.api.knowledge.SemanticInfluence.class);
  }

  @Override
  public Collection<Concept> created(Semantics semantics) {
    return client.postCollection(
        ServicesAPI.REASONER.CREATED, semantics.asConcept(), Concept.class);
  }

  @Override
  public boolean match(Semantics candidate, Semantics pattern) {
    return client.post(ServicesAPI.REASONER.MATCHES, List.of(candidate, pattern), Boolean.class);
  }

  @Override
  public boolean match(Semantics candidate, Semantics pattern, Map<Concept, Concept> matches) {
    if (match(candidate, pattern) && !pattern.isAbstract()) {
      return true;
    }
    throw new KlabUnimplementedException(
        "Generic semantic matching with captured substitutions is not implemented");
  }

  @Override
  public <T extends Semantics> T concretize(T pattern, Map<Concept, Concept> concreteConcepts) {
    String declaration = pattern.getUrn();
    for (var replacement : concreteConcepts.entrySet()) {
      declaration =
          declaration.replace(replacement.getKey().getUrn(), replacement.getValue().getUrn());
    }
    @SuppressWarnings("unchecked")
    T ret =
        (T)
            (pattern instanceof Observable
                ? resolveObservable(declaration)
                : resolveConcept(declaration));
    return ret;
  }

  @Override
  public <T extends Semantics> T concretize(T pattern, List<Concept> concreteConcepts) {
    Class<? extends Semantics> resultType =
        pattern instanceof Observable ? Observable.class : Concept.class;
    @SuppressWarnings("unchecked")
    T result = (T) client.postRequired(
        ServicesAPI.REASONER.CONCRETIZE,
        new ConcretizationRequest(pattern, concreteConcepts),
        resultType);
    return result;
  }

  @Override
  public Collection<Concept> rolesFor(Concept observable, Concept context) {
    return client.postCollection(
        ServicesAPI.REASONER.ROLES_FOR,
        context == null ? List.of(observable) : List.of(observable, context),
        Concept.class);
  }

  @Override
  public Concept impliedRole(Concept baseRole, Concept contextObservable) {
    return client.post(
        ServicesAPI.REASONER.IMPLIED_ROLE,
        contextObservable == null ? List.of(baseRole) : List.of(baseRole, contextObservable),
        Concept.class);
  }

  @Override
  public Collection<Concept> impliedRoles(Concept role, boolean includeRelationshipEndpoints) {
    return client.postCollection(
        ServicesAPI.REASONER.IMPLIED_ROLES,
        role,
        Concept.class,
        "includeRelationshipEndpoints",
        Boolean.toString(includeRelationshipEndpoints));
  }

  @Override
  public SemanticSearchResponse semanticSearch(SemanticSearchRequest request) {
    return checkSearchResult(client.post(ServicesAPI.REASONER.SEMANTIC_SEARCH, request, SemanticSearchResponse.class));
  }

  private static SemanticSearchResponse checkSearchResult(SemanticSearchResponse result) {
    // A proposed operator is harmless. A completed declaration may have lost it.
    if (result != null && result.getObservable() != null)
      verifyDeclaration(result.getDeclaration(), result.getObservable());
    return result;
  }

  private static void verifyDeclaration(String source, Observable result) {
    var expression = result == null ? null : result.getValueExpression();
    if (expression == null) SemanticSyntax.requireSupportedDeclaration(source);
    else if (result.getUrn() == null || !result.getUrn().startsWith(expression.declaration())
        || !SemanticSyntax.preservesOperators(source, expression))
      throw incompatibleDeclaration();
  }

  private static org.integratedmodelling.klab.api.exceptions.KlabValidationException incompatibleDeclaration() {
    return new org.integratedmodelling.klab.api.exceptions.KlabValidationException(
        "VALUE_OPERATOR_UNSUPPORTED: Reasoner did not preserve the requested expression");
  }

  @Override
  public org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness
      semanticDependencies(
          org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyRequest
              request,
          Scope scope) {
    var result =
        client
            .withScope(scope)
            .post(
                ServicesAPI.REASONER.SEMANTIC_DEPENDENCIES,
                request,
                org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness
                    .class);
    return result == null
        ? org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness
            .unknown(request, "Semantic closure certification is unavailable")
        : result;
  }

  @Override
  public SemanticValidationResponse validateDocument(
      SemanticValidationRequest request, Scope scope) {
    var response =
        client
            .withScope(scope)
            .post(
                ServicesAPI.REASONER.VALIDATE_DOCUMENT, request, SemanticValidationResponse.class);
    if (response == null) {
      response = SemanticValidationResponse.forRequest(request);
      response.setReason("Semantic validation is unavailable from the selected reasoner");
    }
    response.deduplicateNotifications();
    return response;
  }

  @Override
  public List<ObservationStrategy> computeObservationStrategies(
      Observation observation, ContextScope scope) {
    try (var trace = SemanticOperationTrace.client("computeObservationStrategies")) {
      ResolutionRequest resolutionRequest = new ResolutionRequest();
      resolutionRequest.setObservation(Observation.forTransport(observation));
      resolutionRequest.setResolutionConstraints(ResolverClient.scopeForTransport(scope));
      var result = semanticClient(scope, "computeObservationStrategies")
          .postCollection(
              ServicesAPI.REASONER.COMPUTE_OBSERVATION_STRATEGIES,
              resolutionRequest,
              ObservationStrategy.class);
      if (trace != null && result != null) trace.completed();
      return result;
    }
  }

  @Override
  public IdentificationStrategy computeIdentificationStrategies(
      Observable observable, ContextScope scope) {
    ResolutionRequest resolutionRequest = new ResolutionRequest();
    resolutionRequest.setObservable(observable);
    resolutionRequest.setResolutionConstraints(ResolverClient.scopeForTransport(scope));
    return client
        .withScope(scope)
        .post(
            ServicesAPI.REASONER.COMPUTE_IDENTIFICATION_STRATEGY,
            resolutionRequest,
            IdentificationStrategy.class);
  }

  @Override
  public Concept buildConcept(ObservableBuildStrategy builder, Scope scope) {
    ValueOperatorGuard.requireExecutable(builder);
    return client.withScope(scope).post(ServicesAPI.REASONER.BUILD_CONCEPT, builder, Concept.class);
  }

  @Override
  public Observable buildObservable(ObservableBuildStrategy builder, Scope scope) {
    try (var trace = SemanticOperationTrace.client("buildObservable")) {
      var result = semanticClient(scope, "buildObservable")
          .post(ServicesAPI.REASONER.BUILD_OBSERVABLE, builder, Observable.class);
      var base = builder.getBaseObservable();
      int expected = base == null || base.getValueExpression() == null ? 0
          : base.getValueExpression().operations().size();
      for (var op : builder.getOperations()) {
        if (op.getType() == ObservableBuildStrategy.OperationType.WITHOUT_VALUE_OPERATORS) expected = 0;
        if (op.getType() == ObservableBuildStrategy.OperationType.WITH_VALUE_OPERATOR) expected++;
      }
      if (expected > 0 && (result == null || result.getValueExpression() == null
          || result.getValueExpression().operations().size() < expected)) throw incompatibleDeclaration();
      if (trace != null && result != null) trace.completed();
      return result;
    }
  }

  @Override
  public boolean resolves(Semantics toResolve, Semantics candidate, Semantics context) {
    return semanticDistance(toResolve, candidate, context) >= 0;
  }

  @Override
  public ResourceSet loadKnowledge(Worldview worldview, Scope scope) {
    var ret = client.post(ServicesAPI.REASONER.LOAD_KNOWLEDGE, worldview, ResourceSet.class);
    invalidateCaches();
    return ret;
  }

  private void invalidateCaches() {
    concepts.invalidateAll();
    observables.invalidateAll();
    subsumption.invalidateAll();
    semanticDistances.invalidateAll();
  }

  private long currentRevision() {
    Capabilities current = capabilities;
    return current == null ? 0L : current.getKnowledgeRevision();
  }

  @Override
  public ResourceSet updateKnowledge(ResourceSet changes, UserScope scope) {
    var ret = client.post(ServicesAPI.REASONER.UPDATE_KNOWLEDGE, changes, ResourceSet.class);
    invalidateCaches();
    return ret;
  }

  @Override
  public Concept defineConcept(KimConceptStatement statement, Scope scope) {
    return client.post(ServicesAPI.REASONER.DEFINE_CONCEPT, statement, Concept.class);
  }

  @Override
  public boolean exportNamespace(String namespace, File directory) {
    throw new KlabUnimplementedException(
        "A remote reasoner cannot export into a client-local directory");
  }
}
