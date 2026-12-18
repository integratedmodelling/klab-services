package org.integratedmodelling.klab.services.scopes;

// import io.reacted.core.config.reactorsystem.ReActorSystemConfig;
// import io.reacted.core.reactorsystem.ReActorSystem;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.integratedmodelling.common.authentication.UserIdentityImpl;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.services.client.BaseServiceClient;
import org.integratedmodelling.common.services.client.RuntimeClient;
import org.integratedmodelling.common.services.client.ServiceClientCatalog;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException;
import org.integratedmodelling.klab.api.identities.Federation;
import org.integratedmodelling.klab.api.identities.Identity;
import org.integratedmodelling.klab.api.identities.PartnerIdentity;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.ReactiveScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.scope.ServiceSideScope;
import org.integratedmodelling.klab.api.scope.SessionScope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.rest.GroupImpl;
import org.integratedmodelling.klab.services.UserServiceScope;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.Role;

/**
 * The scope manager maintains service-side scopes that are generated through the orchestrating
 * engine. When actors are requested, the necessary chain is created as needed. The main strategy
 * for resource maintenance and session expiration is here.
 */
public class ScopeManager {

  public static final String PERSISTED_SESSION_OWNER = "klab.session.persisted-owner";
  public static final String SESSION_FEDERATION = "klab.session.federation";

  /** A context ACL is independent of membership in its parent session's federation. */
  public static boolean allowsManagedScope(ServiceUserScope managed, UserScope requester) {
    if (managed == null || requester == null || requester.getUser() == null) return false;
    var username = requester.getUser().getUsername();
    if (username == null || username.isBlank()) return false;
    if (managed instanceof ContextScope context) {
      var configuration = context.getConfiguration();
      return configuration != null
          && (Objects.equals(configuration.getOwner(), username)
              || (configuration.getAccessRights() != null
                  && configuration
                      .getAccessRights()
                      .checkAuthorization(username, requester.getUser().getGroups())));
    }
    var restoredOwner = managed.getData().get(PERSISTED_SESSION_OWNER);
    var owner =
        restoredOwner instanceof String persisted
            ? persisted
            : managed.getUser() == null ? null : managed.getUser().getUsername();
    return isSharedDefaultSession(managed)
        ? isSharedDefaultSession(managed, requester)
        : Objects.equals(owner, username);
  }

  private static String sharedSessionFederationId(ServiceUserScope managed) {
    if (!(managed instanceof SessionScope) || managed.getUser() == null) return null;
    var federationId = managed.getData().get(SESSION_FEDERATION);
    if (!(federationId instanceof String)
        && !managed.getData().containsKey(PERSISTED_SESSION_OWNER)) {
      var ownerFederation = Klab.INSTANCE.getFederationData(managed.getUser());
      federationId = ownerFederation == null ? null : ownerFederation.getId();
    }
    return federationId instanceof String id
            && !id.isBlank()
            && !Federation.LOCAL_FEDERATION_ID.equals(id)
            && id.replace(".", "_").equals(managed.getId())
        ? id
        : null;
  }

  /** Classify the registered parent independently of the caller's membership. */
  public static boolean isSharedDefaultSession(ServiceUserScope managed) {
    return sharedSessionFederationId(managed) != null;
  }

  /** Only a canonical default session with matching verified membership is shared. */
  public static boolean isSharedDefaultSession(ServiceUserScope managed, UserScope requester) {
    if (requester == null || requester.getUser() == null) return false;
    var id = sharedSessionFederationId(managed);
    var federation = Klab.INSTANCE.getFederationData(requester.getUser());
    return id != null && federation != null && id.equals(federation.getId());
  }

  //  private ReActorSystem actorSystem = null;
  private KlabService service;

  /**
   * Every scope managed by this service. The relationship between scopes is managed through the
   * scope graph, using only the IDs. Scopes may persist in services that allow that, and that is
   * managed externally by recreating the scopes and their content upon request.
   */
  private final Map<String, ServiceUserScope> scopes = new ConcurrentHashMap<>();
  private final Map<String, ServiceContextScope> initializingTwins = new ConcurrentHashMap<>();

  public void registerInitializingTwin(ServiceContextScope context) {
    initializingTwins.put(context.getId(), context);
  }

  public void releaseInitializingTwin(String contextId) {
    initializingTwins.remove(contextId);
  }

  /** Pending twins are available only to deployment service calls acting on behalf of the owner. */
  public ServiceContextScope initializingTwin(String contextId, UserScope requester, String access) {
    if (access == null) return null;
    var context = initializingTwins.get(contextId);
    return matchesDeploymentAccess(context, requester, access) ? context : null;
  }

  private static boolean matchesDeploymentAccess(
      ServiceContextScope context, UserScope requester, String access) {
    return access != null && context != null && requester != null && requester.getUser() != null
        && access.equals(context.getDeploymentAccess())
        && Objects.equals(context.getConfiguration().getOwner(), requester.getUser().getUsername());
  }

  private Map<String, Long> idleScopeTime = new ConcurrentHashMap<>();
  private final ScheduledExecutorService executor =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().daemon(true).name("klab-scope-maintenance").factory());

  public ScopeManager(KlabService service) {

    this.service = service;

    executor.scheduleAtFixedRate(() -> expiredScopeCheck(), 60, 60, TimeUnit.SECONDS);
  }

  private String serviceId() {
    return service == null ? "<no-service>" : service.serviceId();
  }

  private String scopeId(Scope scope) {
    if (scope instanceof ServiceSideScope serviceSideScope) {
      return serviceSideScope.getId();
    }
    if (scope instanceof SessionScope sessionScope) {
      return sessionScope.getId();
    }
    return "<no-id>";
  }

  private String describeScope(Scope scope) {
    if (scope == null) {
      return "<null-scope>";
    }

    var ret =
        new StringBuilder(scope.getClass().getSimpleName())
            .append("[type=")
            .append(scope.getType())
            .append(", id=")
            .append(scopeId(scope));

    if (scope instanceof ReactiveScope reactiveScope) {
      ret.append(", host=").append(reactiveScope.getHostServiceId());
    }
    if (scope instanceof UserScope userScope && userScope.getUser() != null) {
      ret.append(", user=").append(userScope.getUser().getUsername());
    }
    if (scope.getParentScope() != null) {
      ret.append(", parent=").append(scopeId(scope.getParentScope()));
    }
    return ret.append("]").toString();
  }

  private String describeAuthorization(EngineAuthorization authorization) {
    return authorization == null
        ? "<no-authorization>"
        : "user="
            + authorization.getUsername()
            + ", authenticated="
            + authorization.isAuthenticated()
            + ", local="
            + authorization.isLocal();
  }

  private String header(Map<String, String> requestHeaders, String header) {
    return requestHeaders == null ? null : requestHeaders.get(header);
  }

  private long parseHeaderLong(
      Map<String, String> requestHeaders, String header, ServiceContextScope scope) {
    var value = header(requestHeaders, header);
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException e) {
      Logging.INSTANCE.error(
          "Invalid scope propagation header "
              + header
              + "="
              + value
              + " for "
              + describeScope(scope)
              + " in service "
              + serviceId()
              + ": "
              + Utils.Exceptions.stackTrace(e));
      throw e;
    }
  }

  private void expiredScopeCheck() {

    // send each scope closing to a virtual thread after removing from the scope map
  }

  public void registerScope(ServiceUserScope serviceScope) {
    if (serviceScope == null || serviceScope.getId() == null) {
      Logging.INSTANCE.error(
          "Cannot register null or unidentified scope in service "
              + serviceId()
              + ": "
              + describeScope(serviceScope));
      throw new KlabIllegalArgumentException("Cannot register a scope without an ID");
    }

    var previous = scopes.put(serviceScope.getId(), serviceScope);
    if (previous != null && previous != serviceScope) {
      Logging.INSTANCE.warn(
          "Replacing managed scope "
              + describeScope(previous)
              + " with "
              + describeScope(serviceScope)
              + " in service "
              + serviceId());
    } else {
      Logging.INSTANCE.info(
          "Registered scope " + describeScope(serviceScope) + " in service " + serviceId());
    }
  }

  /** Keep the registered scope when a browser and another client create the same default. */
  public ServiceUserScope registerScopeIfAbsent(ServiceSessionScope session) {
    var previous = scopes.putIfAbsent(session.getId(), session);
    return previous == null ? session : previous;
  }

  public synchronized ServiceUserScope login(UserIdentity user) {

    ServiceUserScope ret = scopes.get(user.getUsername());
    if (ret == null) {
      ret = new ServiceUserScope(user, service);
      ret.setId(user.getUsername());
      scopes.put(user.getUsername(), ret);
      Logging.INSTANCE.info(
          "Created service user scope for " + user.getUsername() + " in service " + serviceId());
    }

    return ret;
  }

  /**
   * Logout a previously logged in scope. Based on the ID, this will match a scope at any level and
   * release any resources held by that scope or any scope at a lower level.
   *
   * @param scopeId
   * @return true if the scope existed and was released.
   */
  public boolean logout(String scopeId) {
    // TODO kill the actor if it's there, that should release all resources
    var scope = scopes.get(scopeId);
    return false;
  }

  private UserIdentity createUserIdentity(EngineAuthorization engineAuthorization) {

    Logging.INSTANCE.info(
        service.serviceName()
            + " received user identity request for "
            + engineAuthorization.getUsername());

    UserIdentityImpl ret = new UserIdentityImpl();
    ret.setUsername(engineAuthorization.getUsername());
    ret.setEmailAddress(engineAuthorization.getEmailAddress());
    ret.setId(engineAuthorization.getToken());
    ret.setAuthenticated(engineAuthorization.isAuthenticated());
    ret.setIdentityType(Identity.Type.ENGINE_USER);
    ret.setAnonymous(
        "anonymous".equals(engineAuthorization.getUsername())
            || ServicesAPI.ANONYMOUS_TOKEN.equals(engineAuthorization.getToken()));
    ret.setOnline(!ret.isAnonymous());
    URL hub = null;
    if (service.serviceScope().getIdentity() instanceof PartnerIdentity serviceIdentity) {
      Collection<GroupImpl> groups = null;
      try {
        hub = new URI(serviceIdentity.getAuthenticatingHub()).toURL();
      } catch (MalformedURLException | URISyntaxException e) {
        throw new KlabIllegalArgumentException(e);
      }
      String token = serviceIdentity.getToken();
      Utils.Http.Client client = Utils.Http.getClient(hub, service.serviceScope());
      groups =
          client
              .withAuthentication(token)
              .getCollection(
                  ServicesAPI.HUB.USER_BASE_ID_SERVICES.replace("{id}", ret.getUsername()),
                  GroupImpl.class);
      if (groups != null) {
        ret.getGroups().addAll(groups);
      }
    } else {
      ret.getGroups().addAll(engineAuthorization.getGroups());
    }
    return ret;
  }

  public synchronized <T extends Scope> List<T> getScopes(Scope.Type type, Class<T> scopeClass) {
    List<T> ret = new ArrayList<>();
    for (var scope : scopes.values()) {
      if (scope.getType() == type) {
        ret.add((T) scope);
      }
    }
    return ret;
  }

  public synchronized ServiceUserScope getOrCreateUserScope(EngineAuthorization authorization) {

    var ret = scopes.get(authorization.getUsername());
    if (ret instanceof ServiceUserScope userScope) {
      return userScope.forAuthorization(authorization);
    }

    ret = login(createUserIdentity(authorization));

    ret.getRoles().addAll(authorization.getRoles());
    ret.setLocal(authorization.isLocal());
    ret.setPermissions(
        authorization.isLocal()
                || authorization.getRoles().contains(Role.ROLE_ADMINISTRATOR)
                || authorization.getRoles().contains(Role.ROLE_SYSTEM)
            ? EnumSet.allOf(CRUDOperation.class)
            : EnumSet.of(CRUDOperation.READ));
    var federation = Klab.INSTANCE.getFederationData(ret.getUser());
    if (federation != null) {
      var brokerURI = federation.getBroker();
      if (brokerURI != null) {
        ret.setupMessaging(federation, federation.getId(), ret.defaultQueues());
      }
    }
    Logging.INSTANCE.info(
        "User "
            + ret.getUser().getUsername()
            + (federation == null
                ? " is not part of any federation"
                : " part of federation " + federation.getId()));
    return ret.forAuthorization(authorization);
  }

  /**
   * Assuming a valid rootScope is passed corresponding to the scope ID in the contextualization,
   * create the child scopes as specified by the other elements of the scope token.
   *
   * @param rootScope
   * @param contextualization
   * @return
   */
  public ContextScope contextualizeScope(
      ServiceContextScope rootScope,
      ContextScope.ScopeData contextualization,
      Map<String, String> requestHeaders) {

    ServiceContextScope ret = rootScope;

    var encodedCause = requestHeaders.get(ServicesAPI.CONSEQUENCE_HEADER);
    if (encodedCause != null) {
      var cause =
          Utils.Json.parseObject(
              new String(
                  java.util.Base64.getDecoder().decode(encodedCause),
                  java.nio.charset.StandardCharsets.UTF_8),
              org.integratedmodelling.klab.api.digitaltwin.Consequence.Cause.class);
      // Authentication and context access have already been checked. This header grants no access;
      // validate the context and isolate diagnostics before resolving the propagated
      // focus/transaction.
      ret = rootScope.forConsequence(cause);
    }

    var encodedCycle = requestHeaders.get(ServicesAPI.RESOLUTION_CYCLE_HEADER);
    if (encodedCycle != null) {
      var binding =
          Utils.Json.parseObject(
              new String(
                  java.util.Base64.getDecoder().decode(encodedCycle),
                  java.nio.charset.StandardCharsets.UTF_8),
              org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding
                  .class);
      ret = ret.withResolutionCycleBinding(binding);
      // The authenticated Reasoner endpoint validates its retained actor directly. Other services
      // must use the pinned facade, including calls whose API does not accept a Scope argument.
      if (!(service instanceof org.integratedmodelling.klab.api.services.Reasoner)) {
        if (binding.semanticBinding() == null) ret = ret.withCycleReasoner(null);
        else {
          var pinned = binding.semanticBinding();
          var original =
              ret.getServices(org.integratedmodelling.klab.api.services.Reasoner.class).stream()
                  .filter(candidate -> pinned.reasonerServiceId().equals(candidate.serviceId()))
                  .findFirst()
                  .orElseThrow(
                      () ->
                          new KlabResourceAccessException("Frozen cycle Reasoner is unavailable"));
          ret =
              ret.withCycleReasoner(
                  java.util.Objects.requireNonNull(
                      original.bindSemanticCycle(
                          pinned,
                          binding.runtimeServiceId(),
                          binding.contextId(),
                          binding.cycleId(),
                          ret),
                      "Frozen cycle Reasoner is unavailable"));
        }
      }
    }

    if (contextualization.observationPath() != null) {
      for (var observationId : contextualization.observationPath()) {
        var observation = ret.getObservationForAdmission(observationId);
        if (observation == null) {
          throw new KlabResourceAccessException(
              "Observation with ID "
                  + observationId
                  + " not "
                  + "found in context "
                  + ret.getName());
        }
        ret = ret.within(observation);
      }
    }

    if (contextualization.observerId() != Observation.UNASSIGNED_ID) {
      try {
        ret =
            ret.withResolutionConstraints(
                org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint.of(
                    org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint.Type
                        .Observer,
                    contextualization.observerId()));
      } catch (IllegalArgumentException e) {
        throw new KlabResourceAccessException(
            "Observer with ID "
                + contextualization.observerId()
                + " is not an accessible Agent in "
                + "context "
                + ret.getName());
      }
    }

    if (ret instanceof ServiceContextScope serviceContextScope) {

      // the scope
      if (requestHeaders.get(ServicesAPI.TRANSACTION_ID_HEADER) != null) {
        if (service instanceof RuntimeService runtimeService) {

          var transaction =
              ret.getTransaction(requestHeaders.get(ServicesAPI.TRANSACTION_ID_HEADER));
          if (transaction != null) {
            ret = ret.withTransaction(transaction);
            Logging.INSTANCE.debug(
                "Attached transaction "
                    + requestHeaders.get(ServicesAPI.TRANSACTION_ID_HEADER)
                    + " to "
                    + describeScope(ret)
                    + " in service "
                    + serviceId());
          } else {
            Logging.INSTANCE.warn(
                "Requested transaction "
                    + requestHeaders.get(ServicesAPI.TRANSACTION_ID_HEADER)
                    + " is not registered in "
                    + describeScope(ret)
                    + " for service "
                    + serviceId());
          }

        } else {
          ret = new ServiceContextScope(serviceContextScope);
          ret.setRemoteTransactionId(requestHeaders.get(ServicesAPI.TRANSACTION_ID_HEADER));
          Logging.INSTANCE.debug(
              "Propagated remote transaction "
                  + requestHeaders.get(ServicesAPI.TRANSACTION_ID_HEADER)
                  + " to "
                  + describeScope(ret)
                  + " in service "
                  + serviceId());
        }
      }

      if (service instanceof RuntimeService runtimeService
          && requestHeaders.get(ServicesAPI.CONTEXT_OBSERVATION_ID_HEADER) != null) {
        // lookup observations either in the current transaction or knowledge graph
        var contextObservationId =
            parseHeaderLong(
                requestHeaders, ServicesAPI.CONTEXT_OBSERVATION_ID_HEADER, serviceContextScope);
        var ctx = ret.getObservationForAdmission(contextObservationId);
        if (ctx != null) {
          ret = ret.within(ctx);
          Logging.INSTANCE.debug(
              "Contextualized "
                  + describeScope(ret)
                  + " within observation "
                  + contextObservationId
                  + " in service "
                  + serviceId());
        } else {
          Logging.INSTANCE.error(
              "Null observation for context header "
                  + ServicesAPI.CONTEXT_OBSERVATION_ID_HEADER
                  + "="
                  + requestHeaders.get(ServicesAPI.CONTEXT_OBSERVATION_ID_HEADER)
                  + " in "
                  + describeScope(ret)
                  + " for service "
                  + serviceId());
        }
      }

      if (!(service instanceof RuntimeService)
          && requestHeaders.get(ServicesAPI.CONTEXT_OBSERVATION_ID_HEADER) != null) {
        long id = parseHeaderLong(requestHeaders, ServicesAPI.CONTEXT_OBSERVATION_ID_HEADER, ret);
        if (id == Observation.UNASSIGNED_ID || id == Observation.QUERY_ID)
          throw new KlabResourceAccessException("A scope focus must name an owned observation");
        if (id < Observation.UNASSIGNED_ID) {
          // Prospective focus is intentionally absent from the persistent observation path.
          // Ask its authenticated Runtime/TX owner; never accept a body-supplied scope or cache it.
          if (ret.getTransactionId() == null
              || ret.getTransactionId().isBlank()
              || !(ret.getDigitalTwin().getKnowledgeGraph()
                  instanceof
                  org.integratedmodelling.common.services.client.digitaltwin.ClientKnowledgeGraph
                      remote))
            throw new KlabResourceAccessException(
                "Prospective focus requires its Runtime transaction");
          var focus = remote.getObservationForAdmission(id, ret.within(null));
          if (focus == null)
            throw new KlabResourceAccessException(
                "Prospective focus is not accessible in its Runtime transaction");
          ret = ret.within(focus);
        }
      }

      if (requestHeaders.get(ServicesAPI.SOURCE_OBSERVATION_ID_HEADER) != null
          && requestHeaders.get(ServicesAPI.TARGET_OBSERVATION_ID_HEADER) != null) {
        long sourceId = parseHeaderLong(
            requestHeaders, ServicesAPI.SOURCE_OBSERVATION_ID_HEADER, serviceContextScope);
        long targetId = parseHeaderLong(
            requestHeaders, ServicesAPI.TARGET_OBSERVATION_ID_HEADER, serviceContextScope);
        // Only Runtime can look up provisional IDs in the owning transaction. Resolver and
        // Reasoner restore and validate both snapshots together from the resolution constraints.
        // Looking up the committed half of a mixed pair here would also waste a graph request.
        if (!(service instanceof RuntimeService)
            && (sourceId < Observation.UNASSIGNED_ID || targetId < Observation.UNASSIGNED_ID)
            && sourceId != targetId && sourceId != Observation.UNASSIGNED_ID
            && targetId != Observation.UNASSIGNED_ID && sourceId != Observation.QUERY_ID
            && targetId != Observation.QUERY_ID) return ret;
        var src = ret.getObservation(sourceId);
        var tgt = ret.getObservation(targetId);
        if (src != null && tgt != null) {
          ret = (ServiceContextScope) ret.between(src, tgt);
          Logging.INSTANCE.debug(
              "Contextualized "
                  + describeScope(ret)
                  + " between observations "
                  + requestHeaders.get(ServicesAPI.SOURCE_OBSERVATION_ID_HEADER)
                  + " and "
                  + requestHeaders.get(ServicesAPI.TARGET_OBSERVATION_ID_HEADER)
                  + " in service "
                  + serviceId());
        } else {
          Logging.INSTANCE.error(
              "Null observations for relationship headers "
                  + requestHeaders.get(ServicesAPI.SOURCE_OBSERVATION_ID_HEADER)
                  + ", "
                  + requestHeaders.get(ServicesAPI.TARGET_OBSERVATION_ID_HEADER)
                  + " in "
                  + describeScope(ret)
                  + " for service "
                  + serviceId());
        }
      } else if (requestHeaders.get(ServicesAPI.SOURCE_OBSERVATION_ID_HEADER) != null
          || requestHeaders.get(ServicesAPI.TARGET_OBSERVATION_ID_HEADER) != null) {
        Logging.INSTANCE.warn(
            "Incomplete relationship scope headers for "
                + describeScope(ret)
                + " in service "
                + serviceId()
                + ": source="
                + requestHeaders.get(ServicesAPI.SOURCE_OBSERVATION_ID_HEADER)
                + ", target="
                + requestHeaders.get(ServicesAPI.TARGET_OBSERVATION_ID_HEADER));
      }
    }
    return ret;
  }

  public <T extends Scope> T getScope(String scopeId, Class<T> scopeClass) {
    if (scopeId == null) {
      Logging.INSTANCE.warn(
          "Scope lookup requested with null ID for "
              + scopeClass.getSimpleName()
              + " in service "
              + serviceId());
      return null;
    }
    var ret = scopes.get(scopeId);
    if (ret != null && scopeClass.isAssignableFrom(ret.getClass())) {
      return (T) ret;
    }
    if (ret != null) {
      Logging.INSTANCE.warn(
          "Scope "
              + scopeId
              + " found as "
              + describeScope(ret)
              + " but requested as "
              + scopeClass.getSimpleName()
              + " in service "
              + serviceId());
    }
    return null;
  }

  /**
   * Remove a scope from the catalog. Does not do anything else: meant to be used after scope
   * closing and child scope removal.
   *
   * @param scopeId
   * @return
   */
  public boolean releaseScope(String scopeId) {
    if (scopeId == null) {
      Logging.INSTANCE.warn("Ignoring null scope release request in service " + serviceId());
      return false;
    }
    var removed = scopes.remove(scopeId);
    if (removed != null) {
      Logging.INSTANCE.info(
          "Released scope " + describeScope(removed) + " from service " + serviceId());
      return true;
    }
    Logging.INSTANCE.warn("Requested release of unknown scope " + scopeId + " in " + serviceId());
    return false;
  }

  /**
   * Get the scope for the passed parameters. If the scope isn't there or has expired, rebuild it by
   * locating the service
   *
   * @param authorization
   * @param scopeClass
   * @param scopeId
   * @param <T>
   * @return
   */
  public <T extends Scope> T getScope(
      EngineAuthorization authorization, Class<T> scopeClass, String scopeId, String runtimeId) {
    return getScope(authorization, scopeClass, scopeId, runtimeId, null);
  }

  public <T extends Scope> T getScope(EngineAuthorization authorization, Class<T> scopeClass,
      String scopeId, String runtimeId, String deploymentAccess) {
    var userScope = getOrCreateUserScope(authorization);
    if (scopeId == null && userScope != null && scopeClass.isAssignableFrom(userScope.getClass())) {
      return (T) userScope;
    }

    if (scopeId != null && userScope != null) {

      ContextScope.ScopeData scopeData;
      try {
        scopeData = ContextScope.parseScopeId(scopeId);
      } catch (RuntimeException e) {
        Logging.INSTANCE.error(
            "Cannot parse propagated scope ID "
                + scopeId
                + " while resolving "
                + scopeClass.getSimpleName()
                + " in service "
                + serviceId()
                + " for "
                + describeAuthorization(authorization)
                + ": "
                + Utils.Exceptions.stackTrace(e));
        throw e;
      }

      var ret = scopes.get(scopeId);
      if (ret instanceof ServiceContextScope context && context.getDeploymentAccess() != null
          && !matchesDeploymentAccess(context, userScope, deploymentAccess)) ret = null;
      if (ret == null) ret = initializingTwin(scopeId, userScope, deploymentAccess);
      if (ret != null && scopeClass.isAssignableFrom(ret.getClass())) {
        if (!allowsManagedScope(ret, userScope)) {
          throw new org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException(
              "Scope is not accessible to the requesting user");
        }
        if (ret instanceof ServiceContextScope context) {
          if (context.hasLocalRuntime()) {
            addLocalResolutionPeers(userScope);
          }
          ret = context.forRequest(userScope);
          Logging.INSTANCE.debug(
              "Using context scope "
                  + scopeId
                  + " with request identity "
                  + userScope.getUser().getUsername()
                  + " in service "
                  + serviceId());
        } else if (ret instanceof ServiceSessionScope session) {
          ret = session.forRequest(userScope);
        }

        return (T) ret;
      } else if (ret != null) {
        Logging.INSTANCE.warn(
            "Managed scope "
                + describeScope(ret)
                + " did not match requested class "
                + scopeClass.getSimpleName()
                + " for propagated scope "
                + scopeId
                + " in service "
                + serviceId());
      }

      // not available but it's an inner scope; see if we can reconstruct the scope
      if (ContextScope.class.isAssignableFrom(scopeClass)) {

        if (runtimeId == null) {
          Logging.INSTANCE.warn(
              "Cannot reconstruct context scope "
                  + scopeId
                  + " without "
                  + ServicesAPI.SERVICE_ID_HEADER
                  + " header in service "
                  + serviceId()
                  + " for "
                  + describeAuthorization(authorization));
          return null;
        }

        // we need the original service to retrieve the configuration
        var originalService = findOriginatingRuntime(userScope, runtimeId);
        RuntimeService localOrigin = null;
        if (originalService == null
            && userScope.isLocal()
            && service.serviceScope() instanceof UserServiceScope localServices) {
          // Local services already monitor their peers independently of engine advertisements.
          // The header can select only the exact local peer, and the configuration request
          // still carries the authenticated user's scope for the Runtime's ACL check.
          localOrigin =
              localServices
                  .findService(
                      RuntimeService.class,
                      runtime -> runtime.isLocal() && runtimeId.equals(runtime.serviceId()))
                  .orElse(null);
          if (localOrigin instanceof RuntimeClient client) {
            // The monitor can predate the Runtime's local key on a fresh stack.
            localOrigin = client.forScope(localServices);
          }
          originalService = localOrigin;
        }

        if (originalService != null) {
          Logging.INSTANCE.debug(
              "Requesting configuration for reconstructed context "
                  + scopeId
                  + " from runtime "
                  + runtimeId
                  + " in service "
                  + serviceId());
          var configuration = deploymentAccess != null && originalService instanceof RuntimeClient client
              ? client.getConfiguration(scopeId, userScope, deploymentAccess)
              : originalService.getConfiguration(scopeId, userScope);
          if (configuration != null && scopeId.equals(configuration.getId())) {
            boolean localRuntime = (localOrigin != null || originalService.isLocal())
                && !Objects.equals(runtimeId, serviceId());
            if (localRuntime) {
              addLocalResolutionPeers(userScope);
            }
            /*
             * The host runtime has confirmed that this authenticated user can access the context.
             * This is the authority needed to accept a noncanonical parent session, such as the
             * private session created for an application, script or test-case agent.
             */
            var sessionId = scopeId.split("\\.")[0];
            var sessionScope =
                getOrCreateSessionScope(sessionId, authorization, userScope, runtimeId, true);
            if (sessionScope == null) {
              Logging.INSTANCE.warn(
                  "Cannot reconstruct context scope "
                      + scopeId
                      + ": runtime-verified session "
                      + sessionId
                      + " is unavailable in service "
                      + serviceId()
                      + " for "
                      + describeAuthorization(authorization));
              return null;
            }

            sessionScope.getData().put(PERSISTED_SESSION_OWNER, configuration.getOwner());
            if (configuration.getSessionFederationId() != null) {
              sessionScope
                  .getData()
                  .put(SESSION_FEDERATION, configuration.getSessionFederationId());
            }
            var context =
                new ServiceContextScope(
                    sessionScope.forRequest(userScope), configuration, userScope.getUser());
            context.setId(scopeId);
            context.setDeploymentAccess(deploymentAccess);
            context.setHostServiceId(runtimeId);
            context.setLocalRuntime(localRuntime);
            if (localOrigin != null) {
              context.setLocalOrigin(localOrigin);
            }
            service.declareContextScope(context, sessionScope, userScope);
            Logging.INSTANCE.info(
                "Reconstructed context scope "
                    + describeScope(context)
                    + " from runtime "
                    + runtimeId
                    + " in service "
                    + serviceId());
            return (T) context.forRequest(userScope);
          } else if (configuration == null) {
            Logging.INSTANCE.warn(
                "Runtime "
                    + runtimeId
                    + " returned no configuration for context "
                    + scopeId
                    + " in service "
                    + serviceId());
          } else {
            Logging.INSTANCE.warn(
                "Runtime "
                    + runtimeId
                    + " returned configuration "
                    + configuration.getId()
                    + " while reconstructing context "
                    + scopeId
                    + " in service "
                    + serviceId());
          }
        } else {
          Logging.INSTANCE.warn(
              "Cannot reconstruct context scope "
                  + scopeId
                  + ": runtime "
                  + runtimeId
                  + " is not available to "
                  + describeScope(userScope)
                  + " in service "
                  + serviceId());
        }

      } else if (SessionScope.class.isAssignableFrom(scopeClass)) {
        return (T) getOrCreateSessionScope(scopeId, authorization, userScope, runtimeId);
      }
    }
    Logging.INSTANCE.warn(
        "Scope resolution failed for scopeId="
            + scopeId
            + ", requestedClass="
            + scopeClass.getSimpleName()
            + ", runtimeId="
            + runtimeId
            + " in service "
            + serviceId()
            + " for "
            + describeAuthorization(authorization));
    return null;
  }

  /** Supply same-stack dependencies after the originating Runtime verifies a local context. */
  private void addLocalResolutionPeers(ServiceUserScope requester) {
    if (!requester.isLocal() || !requester.getUser().isAuthenticated()
        || (requester.hasServiceRoute(KlabService.Type.REASONER)
            && requester.hasServiceRoute(KlabService.Type.RESOURCES))
        || !(service.serviceScope() instanceof UserServiceScope localServices)) {
      return;
    }
    // Engine advertisements arrive asynchronously. Keep their routes when present, including
    // temporarily offline routes, and use only already monitored local peers for missing types.
    for (var peer : localServices.getServices(KlabService.class)) {
      var type = KlabService.Type.classify(peer);
      if ((type == KlabService.Type.REASONER || type == KlabService.Type.RESOURCES)
          && peer.isLocal() && !requester.hasServiceRoute(type)) {
        requester.addService(peer instanceof BaseServiceClient client
            ? ServiceClientCatalog.INSTANCE.forScope(client, requester)
            : peer);
      }
    }
  }

  /**
   * Look up the advertised Runtime and refresh its status if necessary.
   */
  RuntimeService findOriginatingRuntime(ServiceUserScope userScope, String runtimeId) {
    var usable = userScope.findService(RuntimeService.class, s -> runtimeId.equals(s.serviceId()));
    if (usable.isPresent()) {
      return usable.get();
    }
    for (var candidate : userScope.getServices(KlabService.class)) {
      if (candidate instanceof RuntimeService runtime && runtimeId.equals(runtime.serviceId())) {
        if (candidate instanceof BaseServiceClient client) {
          try {
            client.refreshStatus();
          } catch (RuntimeException e) {
            Logging.INSTANCE.warn("Could not refresh originating Runtime " + runtimeId + ": " + e);
            return null;
          }
        }
        return userScope
            .findService(RuntimeService.class, s -> runtimeId.equals(s.serviceId()))
            .orElse(null);
      }
    }
    return null;
  }

  public ServiceSessionScope getOrCreateSessionScope(
      String sessionId,
      EngineAuthorization authorization,
      ServiceUserScope userScope,
      String runtimeId) {
    return getOrCreateSessionScope(sessionId, authorization, userScope, runtimeId, false);
  }

  private ServiceSessionScope getOrCreateSessionScope(
      String sessionId,
      EngineAuthorization authorization,
      ServiceUserScope userScope,
      String runtimeId,
      boolean verifiedByHostRuntime) {

    var ret = getScope(sessionId, ServiceSessionScope.class);
    if (ret != null) {
      if (!verifiedByHostRuntime && !allowsManagedScope(ret, userScope)) {
        throw new org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException(
            "Session is not accessible to the requesting user");
      }
      return ret.forRequest(userScope);
    }

    var federation = Klab.INSTANCE.getFederationData(userScope.getUser());
    var acceptedSessionId =
        federation == null || Federation.LOCAL_FEDERATION_ID.equals(federation.getId())
            ? userScope.getUser().getUsername().replace(".", "_")
            : federation.getId().replace(".", "_");
    if (sessionId.equals(acceptedSessionId) || verifiedByHostRuntime) {
      ret = new ServiceSessionScope(userScope);
      ret.setStatus(Scope.Status.WAITING);
      ret.setId(sessionId);
      ret.setHostServiceId(runtimeId);
      ret.setName(
          federation == null || Federation.LOCAL_FEDERATION_ID.equals(federation.getId())
              ? userScope.getUser().getUsername()
              : federation.getId());
      for (var service : userScope.getServices(KlabService.class)) {
        if (service instanceof RuntimeService
            && runtimeId != null
            && !runtimeId.equals(service.serviceId())) {
          continue;
        }
        ret.addService(service);
      }
      service.declareSessionScope(ret, userScope, null);
      Logging.INSTANCE.info(
          "Created "
              + (verifiedByHostRuntime && !sessionId.equals(acceptedSessionId)
                  ? "runtime-verified "
                  : "")
              + "reconstructed session scope "
              + describeScope(ret)
              + " for "
              + describeAuthorization(authorization)
              + " in service "
              + serviceId());
      return ret;
    }
    Logging.INSTANCE.warn(
        "Rejected propagated session scope "
            + sessionId
            + " for "
            + describeAuthorization(authorization)
            + " in service "
            + serviceId()
            + "; accepted session ID is "
            + acceptedSessionId);
    return null;
  }

  public void shutdown() {
    executor.shutdownNow();
    // Local messaging cleanup must not invoke ContextScope.close(), which disposes digital twins.
    for (var scope : List.copyOf(scopes.values())) {
      try {
        scope.releaseLocalResources();
      } catch (Exception e) {
        Logging.INSTANCE.warn("Cannot close messaging for scope " + scope.getId() + ": " + e);
      }
    }
    scopes.clear();
    idleScopeTime.clear();
  }

  /**
   * Create a new scope that will record the payload of the messages it sees when they match the
   * passed class. The ID of the scope is set to that of the service and will be used as the ID of
   * the {@link org.integratedmodelling.klab.api.services.resources.ResourceSet} generated from
   * collected notifications.
   *
   * @param scope
   * @param payloadClass
   * @param payloadCollection
   * @param <T>
   * @param <S>
   * @return
   */
  public <T, S extends Scope> S collectMessagePayload(
      S scope, Class<T> payloadClass, List<T> payloadCollection) {
    // TODO create a new scope with collector of any message payload that matches the passed class
    if (scope instanceof ServiceUserScope serviceUserScope) {
      var ret = serviceUserScope.copy();
      ret.setId(service.serviceId());
      ret.collectMessagePayload(payloadClass, payloadCollection);
      return (S) ret;
    }
    return scope;
  }
}
