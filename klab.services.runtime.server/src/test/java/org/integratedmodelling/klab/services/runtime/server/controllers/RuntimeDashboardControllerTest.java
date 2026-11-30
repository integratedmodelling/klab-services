package org.integratedmodelling.klab.services.runtime.server.controllers;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.integratedmodelling.common.authentication.UserIdentityImpl;
import org.integratedmodelling.klab.api.identities.Federation;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.services.KlabService.ServiceStatus;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.runtime.RuntimeService;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.DashboardTwin;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.SessionTwinOwner;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.TwinParticipation;
import org.integratedmodelling.klab.services.runtime.server.RuntimeServer;
import org.integratedmodelling.klab.services.scopes.ScopeManager;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.services.scopes.ServiceSessionScope;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class RuntimeDashboardControllerTest {
  private final RuntimeService runtime = mock(RuntimeService.class);
  private final KnowledgeGraphNeo4j graph = mock(KnowledgeGraphNeo4j.class);
  private final ScopeManager manager = new ScopeManager(runtime);
  private final RuntimeDashboardController controller;

  RuntimeDashboardControllerTest() {
    var server = mock(RuntimeServer.class);
    var status = mock(ServiceStatus.class);
    when(server.klabService()).thenReturn(runtime);
    when(runtime.status()).thenReturn(status);
    when(status.isOperational()).thenReturn(true);
    when(runtime.serviceId()).thenReturn("runtime");
    when(runtime.getScopeManager()).thenReturn(manager);
    when(runtime.getMainKnowledgeGraph()).thenReturn(graph);
    when(graph.isOnline()).thenReturn(true);
    when(runtime.declareSessionScope(any(), any(), isNull())).thenAnswer(call -> {
      var session = call.getArgument(0, ServiceUserScope.class);
      manager.registerScope(session);
      return session.getId();
    });
    controller = new RuntimeDashboardController(server);
  }

  @Test
  void publicCatalogHasNoCreationRightsAndPrivateLinksGiveNotFound() {
    var twin = new DashboardTwin("team.open", "Open", "", Persistence.EXPLICIT_ACTION, "alice", null, Long.MAX_VALUE);
    when(graph.getDashboardTwins(null, null)).thenReturn(List.of(twin));
    when(graph.getDashboardTwins("team.open", null)).thenReturn(List.of(twin));
    when(graph.getTwinParticipation(List.of("team.open"), null))
        .thenReturn(Map.of("team.open", new TwinParticipation(3, Set.of("alice"))));
    var workspace = controller.publicWorkspace();
    assertFalse(workspace.canCreateSession());
    var session = workspace.sessions().getFirst();
    assertFalse(session.canCreateTwin());
    assertEquals(new RuntimeDashboardController.Twin("team.open", "Open", Persistence.EXPLICIT_ACTION, 3L, 1L, 0L, false),
        session.twins().getFirst());
    assertEquals("Open", controller.publicTwin("team.open").name());
    assertEquals(404, assertThrows(ResponseStatusException.class,
        () -> controller.publicTwin("team.private")).getStatusCode().value());
    assertEquals(403, assertThrows(ResponseStatusException.class,
        () -> controller.createSession(new RuntimeDashboardController.NewSession("Guest"), null))
        .getStatusCode().value());
    var alice = authorization("alice");
    var bob = authorization("bob");
    when(graph.getDashboardTwins("team.open", alice.getScope(ServiceUserScope.class)))
        .thenReturn(List.of(twin));
    when(graph.getDashboardTwins("team.open", bob.getScope(ServiceUserScope.class)))
        .thenReturn(List.of(twin));
    controller.presence("team.open", alice);
    controller.presence("team.open", bob);
    assertEquals(2L, controller.publicWorkspace().sessions().getFirst().twins().getFirst().active());
    var requested = List.of("team.open", "team.private");
    when(graph.getDashboardIdleTimes(requested, null)).thenReturn(Map.of("team.open", 12L));
    when(graph.getTwinParticipation(List.of("team.open"), null))
        .thenReturn(Map.of("team.open", new TwinParticipation(4, Set.of("alice", "carol"))));
    assertEquals(Map.of("team.open", new RuntimeDashboardController.TwinMetrics(12L, 4L, 3L)),
        controller.publicTwinMetrics(requested));
    verify(graph, never()).getTwinParticipation(eq(requested), any());
  }

  @Test
  void deletionChecksEveryOwnerAndRejectsAChangedConfirmation() {
    var alice = authorization("alice");
    var bob = authorization("bob");
    var session = controller.createSession(new RuntimeDashboardController.NewSession("Field notes"), alice);
    var id = session.id() + ".twin";
    var config = org.integratedmodelling.klab.api.digitaltwin.DigitalTwin.Configuration.builder()
        .id(id).owner("alice").build();
    when(runtime.getConfiguration(eq(id), any())).thenReturn(config);
    assertEquals(403, assertThrows(ResponseStatusException.class,
        () -> controller.deleteTwin(id, bob)).getStatusCode().value());
    assertEquals(403, assertThrows(ResponseStatusException.class,
        () -> controller.deleteTwin(id, null)).getStatusCode().value());
    verify(runtime, never()).deleteInactiveTwin(any());
    assertEquals(403, assertThrows(ResponseStatusException.class,
        () -> controller.deleteSession(session.id(), List.of(id), bob)).getStatusCode().value());
    var federation = new ServiceSessionScope(alice.getScope(ServiceUserScope.class));
    federation.setId("verified_federation");
    manager.registerScope(federation);
    assertEquals(403, assertThrows(ResponseStatusException.class,
        () -> controller.deleteSession(federation.getId(), List.of(), alice)).getStatusCode().value());
    var otherId = session.id() + ".private";
    var own = new SessionTwinOwner(id, "alice", null);
    when(graph.getSessionTwinOwners(eq(List.of(session.id())), any()))
        .thenReturn(List.of(own, new SessionTwinOwner(otherId, "bob", null)), List.of(own));
    assertEquals(403, assertThrows(ResponseStatusException.class,
        () -> controller.deleteSession(session.id(), List.of(id), alice)).getStatusCode().value());
    assertEquals(409, assertThrows(ResponseStatusException.class,
        () -> controller.deleteSession(session.id(), List.of(), alice)).getStatusCode().value());
    verify(runtime, never()).deleteInactiveTwin(any());
    verify(runtime, never()).releaseSession(any());
    var liveId = session.id() + ".live";
    var liveConfig = org.integratedmodelling.klab.api.digitaltwin.DigitalTwin.Configuration.builder()
        .id(liveId).owner("alice").build();
    var live = mock(ServiceContextScope.class);
    when(live.getId()).thenReturn(liveId);
    when(live.getConfiguration()).thenReturn(liveConfig);
    when(live.getType()).thenReturn(org.integratedmodelling.klab.api.scope.Scope.Type.CONTEXT);
    manager.registerScope(live);
    when(runtime.releaseContext(live)).thenAnswer(call -> manager.releaseScope(liveId));
    when(runtime.releaseSession(any())).thenReturn(true);
    controller.deleteSession(session.id(), List.of(id, liveId), alice);
    var order = inOrder(runtime);
    order.verify(runtime).releaseContext(live);
    order.verify(runtime).deleteInactiveTwin(argThat(candidate -> id.equals(candidate.getId())));
    order.verify(runtime).releaseSession(argThat(scope -> session.id().equals(scope.getId())));
  }

  @Test
  void catalogHidesSessionDeletionWhenAStoredTwinIsPrivateToAnotherOwner() {
    var alice = authorization("alice");
    var scope = alice.getScope(ServiceUserScope.class);
    var session = controller.createSession(new RuntimeDashboardController.NewSession("Field notes"), alice);
    var id = session.id() + ".twin";
    var own = new DashboardTwin(id, "Open", "", Persistence.EXPLICIT_ACTION, "alice", null, null);
    when(graph.getDashboardTwins(null, scope)).thenReturn(List.of(own));
    when(graph.getSessionTwinOwners(Set.of(session.id()), scope)).thenReturn(
        List.of(new SessionTwinOwner(id, "alice", null),
            new SessionTwinOwner(session.id() + ".hidden", "bob", null)),
        List.of(new SessionTwinOwner(id, "alice", null)));
    var first = controller.workspace(alice).sessions().stream()
        .filter(item -> item.id().equals(session.id())).findFirst().orElseThrow();
    assertFalse(first.canDelete());
    assertTrue(first.twins().getFirst().canDelete());
    assertTrue(controller.workspace(alice).sessions().stream()
        .filter(item -> item.id().equals(session.id())).findFirst().orElseThrow().canDelete());
  }

  @Test
  void creationUsesCallerIdentityAndChecksTheRegisteredParent() {
    var alice = authorization("alice");
    var bob = authorization("bob");
    var personal = controller.workspace(alice).sessions().stream()
        .filter(session -> session.name().equals("Personal session")).findFirst().orElseThrow();
    assertTrue(personal.canCreateTwin());
    assertTrue(controller.workspace(alice).sessions().stream()
        .anyMatch(session -> session.id().equals("verified_federation")));
    var session = controller.createSession(new RuntimeDashboardController.NewSession("Field notes"), alice);
    var federation = new ServiceSessionScope(alice.getScope(ServiceUserScope.class));
    federation.setId("verified_federation");
    manager.registerScope(federation);
    var request = new RuntimeDashboardController.NewTwin("Open", "", Persistence.EXPLICIT_ACTION, "*", null, null);
    assertEquals(403, assertThrows(ResponseStatusException.class,
        () -> controller.createTwin(session.id(), request, bob)).getStatusCode().value());
    when(runtime.declareContextScope(any(), any(), any())).thenAnswer(call -> {
      var context = call.getArgument(0, ServiceContextScope.class);
      var user = call.getArgument(2, ServiceUserScope.class);
      assertEquals("bob", user.getUser().getUsername());
      assertEquals("bob", context.getUser().getUsername());
      assertTrue(context.getConfiguration().getAccessRights().isPublic());
      context.setId("verified_federation.open");
      return context.getConfiguration();
    });
    assertEquals("verified_federation.open", controller.createTwin("verified_federation", request, bob).id());
  }

  private EngineAuthorization authorization(String name) {
    var user = new UserIdentityImpl();
    user.setUsername(name);
    user.setId(name + "-credential");
    user.setAnonymous(false);
    user.setAuthenticated(true);
    user.getData().put(UserIdentity.FEDERATION_DATA_PROPERTY, new Federation("verified.federation", null));
    var scope = new ServiceUserScope(user, runtime);
    scope.setId("webui:" + name);
    scope.addService(runtime);
    var auth = new EngineAuthorization("hub", name, user.getId(), Map.of(), List.of(), List.of(Role.ROLE_USER));
    auth.setAuthenticated(true);
    auth.setScope(scope);
    return auth;
  }
}
