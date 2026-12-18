package org.integratedmodelling.klab.services.scopes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import org.integratedmodelling.common.services.client.RuntimeClient;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.authentication.CustomProperty;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.identities.Federation;
import org.integratedmodelling.klab.api.identities.Group;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.SessionScope;
import org.integratedmodelling.klab.api.scope.ServiceScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.services.UserServiceScope;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.Role;
import org.junit.jupiter.api.Test;

class ScopeManagerTest {

  @Test
  void provisionalRelationshipPairsAreRestoredByRemoteConstraintsAndLocallyByRuntime() {
    var scope = mock(ServiceContextScope.class);
    var source = mock(Observation.class);
    var target = mock(Observation.class);
    var paired = mock(ServiceContextScope.class);
    when(scope.getObservation(-10L)).thenReturn(source);
    when(scope.getObservation(10L)).thenReturn(source);
    when(scope.getObservation(20L)).thenReturn(target);
    when(scope.between(source, target)).thenReturn(paired);
    var data = new ContextScope.ScopeData(Scope.Type.CONTEXT, "test.twin", null, Observation.UNASSIGNED_ID);
    var headers = new java.util.HashMap<String, String>();
    headers.put(ServicesAPI.SOURCE_OBSERVATION_ID_HEADER, "-10");
    headers.put(ServicesAPI.TARGET_OBSERVATION_ID_HEADER, "-20");
    var remote = fixture(true).manager;
    assertSame(scope, remote.contextualizeScope(scope, data, headers));
    headers.put(ServicesAPI.TARGET_OBSERVATION_ID_HEADER, "20");
    assertSame(scope, remote.contextualizeScope(scope, data, headers));
    verify(scope, never()).getObservation(org.mockito.ArgumentMatchers.anyLong());
    assertSame(paired, new ScopeManager(mock(RuntimeService.class)).contextualizeScope(scope, data, headers));
    headers.put(ServicesAPI.SOURCE_OBSERVATION_ID_HEADER, "10");
    assertSame(paired, remote.contextualizeScope(scope, data, headers));
  }

  @Test
  void assignsReadOnlyPermissionsByDefault() {
    var scope = createAuthenticatedUserScope(false, List.of());

    assertEquals(Set.of(CRUDOperation.READ), scope.getPermissions());
    assertFalse(scope.isAuthorized(CRUDOperation.ADMINISTER));
  }

  @Test
  void assignsFullPermissionsToLocalAndAdministrativeUsers() {
    assertEquals(
        Set.of(CRUDOperation.values()), createAuthenticatedUserScope(true, List.of()).getPermissions());
    assertEquals(
        Set.of(CRUDOperation.values()),
        createAuthenticatedUserScope(false, List.of(Role.ROLE_ADMINISTRATOR)).getPermissions());
    assertTrue(
        createAuthenticatedUserScope(false, List.of(Role.ROLE_SYSTEM))
            .isAuthorized(CRUDOperation.ADMINISTER));
  }

  @Test
  void reconstructsCanonicalSessionForDefaultLocalFederation() {
    var fixture = fixture(true);

    var session =
        fixture.manager.getScope(
            fixture.authorization,
            SessionScope.class,
            "test_user",
            fixture.runtime.serviceId());

    assertNotNull(session);
    assertEquals("test_user", session.getId());
    verify(fixture.ownerService).declareSessionScope(eq(session), argThat(s -> s.getUser().getUsername().equals("test.user")), isNull());
  }

  @Test
  void reconstructsAgentSessionOnlyAfterRuntimeVerifiesItsContext() {
    var fixture = fixture(true);
    var topology = mock(UserServiceScope.class);
    fixture.authorization.setLocal(true);
    when(fixture.ownerService.serviceScope()).thenReturn(topology);
    var contextId = "test_user_agent-1.context-id";
    var configuration =
        DigitalTwin.Configuration.builder()
            .id(contextId)
            .name("agent context")
            .owner("test.user")
            .accessRights(ResourcePrivileges.create("test.user"))
            .serviceId(fixture.runtime.serviceId())
            .build();
    when(fixture.runtime.getConfiguration(eq(contextId), any()))
        .thenReturn(configuration);
    when(fixture.ownerService.declareContextScope(any(), any(), any())).thenAnswer(call -> {
      fixture.manager.registerScope(call.getArgument(0));
      return configuration;
    });

    var context =
        fixture.manager.getScope(
            fixture.authorization,
            ContextScope.class,
            contextId,
            fixture.runtime.serviceId());

    assertNotNull(context);
    assertEquals(contextId, context.getId());
    var parentSession = (SessionScope) context.getParentScope();
    assertEquals("test_user_agent-1", parentSession.getId());
    for (int request = 0; request < 3; request++) {
      assertNotNull(fixture.manager.getScope(fixture.authorization, ContextScope.class,
          contextId, fixture.runtime.serviceId()));
    }
    verify(fixture.ownerService, never()).serviceScope();
    verify(fixture.runtime).getConfiguration(eq(contextId), argThat(s -> s.getUser().getUsername().equals("test.user")));
    verify(fixture.ownerService)
        .declareSessionScope(argThat(s -> s.getId().equals(parentSession.getId())), argThat(s -> s.getUser().getUsername().equals("test.user")), isNull());
    verify(fixture.ownerService)
        .declareContextScope(argThat(s -> s.getId().equals(contextId) && s.getUser().getUsername().equals("test.user")),
            argThat(s -> s.getId().equals(parentSession.getId())), argThat(s -> s.getUser().getUsername().equals("test.user")));
  }

  @Test
  void rejectsUnverifiedAgentSessionHeader() {
    var fixture = fixture(true);

    var session =
        fixture.manager.getScope(
            fixture.authorization,
            SessionScope.class,
            "test_user_agent-1",
            fixture.runtime.serviceId());

    assertNull(session);
    verify(fixture.ownerService, never())
        .declareSessionScope(any(), any(), any());
  }

  @Test
  void concurrentLoginsKeepTheSameUserScope() throws Exception {
    var service = mock(KlabService.class);
    when(service.serviceId()).thenReturn("resolver");
    var user = mock(UserIdentity.class);
    when(user.getUsername()).thenReturn("concurrent.user");
    var manager = new ScopeManager(service);
    var start = new java.util.concurrent.CountDownLatch(1);
    try (var executor = java.util.concurrent.Executors.newFixedThreadPool(8)) {
      var results = new java.util.ArrayList<java.util.concurrent.Future<ServiceUserScope>>();
      for (int i = 0; i < 32; i++) {
        results.add(executor.submit(() -> {
          start.await();
          return manager.login(user);
        }));
      }
      start.countDown();
      var first = results.getFirst().get(5, java.util.concurrent.TimeUnit.SECONDS);
      for (var result : results) {
        org.junit.jupiter.api.Assertions.assertSame(first,
            result.get(5, java.util.concurrent.TimeUnit.SECONDS));
      }
      org.junit.jupiter.api.Assertions.assertSame(first,
          manager.getScope("concurrent.user", ServiceUserScope.class));
    }
  }

  @Test
  void refreshesKnownRuntimeBeforeRejectingStaleOfflineStatus() {
    var fixture = fixture(true);
    var runtime = mock(org.integratedmodelling.common.services.client.RuntimeClient.class);
    when(runtime.serviceId()).thenReturn("runtime-id");
    var offline = KlabService.ServiceStatus.offline(KlabService.Type.RUNTIME, "runtime-id");
    var online = new org.integratedmodelling.klab.api.services.impl.ServiceStatusImpl();
    online.setOperational(true);
    var current = new java.util.concurrent.atomic.AtomicReference<KlabService.ServiceStatus>(offline);
    when(runtime.status()).thenAnswer(call -> current.get());
    when(runtime.refreshStatus()).thenAnswer(call -> { current.set(online); return online; });
    fixture.userScope.addService(runtime);

    org.junit.jupiter.api.Assertions.assertSame(runtime,
        fixture.manager.findOriginatingRuntime(fixture.userScope, "runtime-id"));
    verify(runtime).refreshStatus();
    assertNull(fixture.manager.findOriginatingRuntime(fixture.userScope, "unknown-runtime"));
  }

  @Test
  void reconstructsContextBeforeLocalRuntimeIsAdvertisedAndReusesItOnLaterRequests() {
    var fixture = fixture(true);
    var monitoredRuntime = mock(RuntimeClient.class);
    var runtime = mock(RuntimeClient.class);
    var reasoner = mock(Reasoner.class);
    var remoteReasoner = mock(Reasoner.class);
    var resources = mock(ResourcesService.class);
    var contextId = "test_user_agent-1.local-context";
    var configuration =
        DigitalTwin.Configuration.builder()
            .id(contextId)
            .owner("test.user")
            .serviceId("local-runtime")
            .build();
    var topology = mock(UserServiceScope.class);
    fixture.authorization.setLocal(true);
    fixture.authorization.setAuthenticated(true);
    when(fixture.ownerService.serviceScope()).thenReturn(topology);
    when(monitoredRuntime.serviceId()).thenReturn("local-runtime");
    when(monitoredRuntime.isLocal()).thenReturn(true);
    when(monitoredRuntime.forScope(topology)).thenReturn(runtime);
    when(runtime.serviceId()).thenReturn("local-runtime");
    var operational = fixture.runtime.status();
    when(runtime.status()).thenReturn(operational);
    when(reasoner.isLocal()).thenReturn(true);
    when(reasoner.status()).thenReturn(operational);
    when(resources.isLocal()).thenReturn(true);
    when(resources.status()).thenReturn(operational);
    when(topology.getServices(KlabService.class)).thenReturn(List.of(remoteReasoner, reasoner, resources));
    when(topology.findService(eq(RuntimeService.class), any()))
        .thenAnswer(call -> Optional.of(monitoredRuntime)
            .filter(call.<Predicate<RuntimeService>>getArgument(1)));
    when(runtime.getConfiguration(eq(contextId), any())).thenReturn(configuration);
    when(fixture.ownerService.declareContextScope(any(), any(), any())).thenAnswer(call -> {
      var context = call.<ServiceContextScope>getArgument(0);
      assertSame(runtime, context.getService(RuntimeService.class));
      assertSame(reasoner, context.getService(Reasoner.class));
      assertSame(resources, context.getService(ResourcesService.class));
      fixture.manager.registerScope(context);
      return configuration;
    });

    for (int request = 0; request < 4; request++) {
      fixture.authorization.setTokenString(request == 0 ? "token" : "later-token");
      var context = fixture.manager.getScope(
          fixture.authorization, ContextScope.class, contextId, "local-runtime");
      assertNotNull(context);
      assertSame(runtime, context.getService(RuntimeService.class));
      assertSame(reasoner, context.getService(Reasoner.class));
      assertSame(resources, context.getService(ResourcesService.class));
      assertEquals(fixture.authorization.getToken(), context.getUser().getId());
    }

    var advertisedReasoner = mock(Reasoner.class);
    when(advertisedReasoner.status()).thenReturn(operational);
    fixture.userScope.addService(advertisedReasoner);
    fixture.userScope.addService(resources);
    var advertised = fixture.manager.getScope(
        fixture.authorization, ContextScope.class, contextId, "local-runtime");
    assertSame(advertisedReasoner, advertised.getService(Reasoner.class));
    assertSame(resources, advertised.getService(ResourcesService.class));

    verify(runtime).getConfiguration(eq(contextId), argThat(scope ->
        "test.user".equals(scope.getUser().getUsername()) && "token".equals(scope.getUser().getId())));
    verify(topology).findService(eq(RuntimeService.class), any());
    verify(topology, times(4)).getServices(KlabService.class);
    verify(monitoredRuntime).forScope(topology);
    verify(fixture.ownerService).declareContextScope(any(), any(), any());
    assertSame(fixture.runtime, fixture.userScope.getService(RuntimeService.class));
  }

  @Test
  void localTopologyCannotBypassRuntimeIdentityOrContextAuthorization() {
    var fixture = fixture(true);
    var runtime = mock(RuntimeService.class);
    var topology = mock(UserServiceScope.class);
    var contextId = "test_user_agent-1.inaccessible";
    when(fixture.ownerService.serviceScope()).thenReturn(topology);
    when(runtime.serviceId()).thenReturn("local-runtime");
    when(runtime.isLocal()).thenReturn(true);
    when(topology.findService(eq(RuntimeService.class), any()))
        .thenAnswer(call -> Optional.of(runtime).filter(call.<Predicate<RuntimeService>>getArgument(1)));

    assertNull(fixture.manager.getScope(
        fixture.authorization, ContextScope.class, contextId, "local-runtime"));
    fixture.authorization.setLocal(true);
    assertNull(fixture.manager.getScope(
        fixture.authorization, ContextScope.class, contextId, "other-runtime"));
    verify(runtime, never()).getConfiguration(any(), any());

    assertNull(fixture.manager.getScope(
        fixture.authorization, ContextScope.class, contextId, "local-runtime"));
    verify(runtime).getConfiguration(eq(contextId), any());
    verify(fixture.ownerService, never()).declareContextScope(any(), any(), any());
  }

  private Fixture fixture(boolean localFederation) {
    var user = mock(UserIdentity.class);
    var ownerService = mock(KlabService.class);
    var runtime = mock(RuntimeService.class);
    var runtimeStatus = mock(KlabService.ServiceStatus.class);
    var authorization =
        new EngineAuthorization(null, "test.user", "token", java.util.Map.of(), List.of(), List.of());

    when(user.getUsername()).thenReturn("test.user");
    when(user.getData()).thenReturn(Parameters.create());
    var groups = localFederation ? Set.of(localFederationGroup()) : Set.<Group>of();
    when(user.getGroups()).thenReturn(groups);
    when(ownerService.serviceId()).thenReturn("resolver-id");
    when(runtime.serviceId()).thenReturn("runtime-id");
    when(runtime.status()).thenReturn(runtimeStatus);
    when(runtimeStatus.isOperational()).thenReturn(true);
    var manager = new ScopeManager(ownerService);
    var userScope = new ServiceUserScope(user, ownerService);
    userScope.setId("test.user");
    userScope.addService(runtime);
    manager.registerScope(userScope);

    return new Fixture(manager, authorization, userScope, ownerService, runtime);
  }

  private ServiceUserScope createAuthenticatedUserScope(boolean local, List<Role> roles) {
    var ownerService = mock(KlabService.class);
    var serviceScope = mock(ServiceScope.class);
    when(ownerService.serviceId()).thenReturn("service-id");
    when(ownerService.serviceName()).thenReturn("test-service");
    when(ownerService.serviceScope()).thenReturn(serviceScope);
    when(serviceScope.getIdentity()).thenReturn(null);
    var authorization =
        new EngineAuthorization(null, "permission.user", "token", java.util.Map.of(), List.of(), roles);
    authorization.setLocal(local);
    return new ScopeManager(ownerService).getOrCreateUserScope(authorization);
  }

  private Group localFederationGroup() {
    var group = mock(Group.class);
    var federationProperty = new CustomProperty();
    federationProperty.setKey("federation.id");
    federationProperty.setValue("true");
    when(group.getName()).thenReturn(Federation.LOCAL_FEDERATION_ID);
    when(group.getCustomProperties()).thenReturn(List.of(federationProperty));
    return group;
  }

  private record Fixture(
      ScopeManager manager,
      EngineAuthorization authorization,
      ServiceUserScope userScope,
      KlabService ownerService,
      RuntimeService runtime) {}
}
