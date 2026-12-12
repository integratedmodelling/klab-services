package org.integratedmodelling.klab.services.runtime.server.controllers;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.scope.ServiceScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.scale.space.ShapeImpl;
import org.integratedmodelling.klab.runtime.storage.StoragePreview;
import org.integratedmodelling.klab.services.JobManager;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.runtime.RuntimeService;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.DashboardTwin;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.TwinGraph;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.TwinGraphKind;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.TwinGraphNode;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.TwinObserver;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.TwinObservationDetails;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.TwinObservationFootprint;
import org.integratedmodelling.klab.services.runtime.server.RuntimeServer;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class RuntimeTwinViewControllerTest {
  @Test
  void detailReadsCheckTwinVisibilityAndOnlyProjectMetadataForTheOwner() {
    ServiceConfiguration.injectInstantiators();
    var runtime = mock(RuntimeService.class);
    var server = mock(RuntimeServer.class);
    var graph = mock(KnowledgeGraphNeo4j.class);
    var owner = mock(ServiceUserScope.class);
    var identity = mock(UserIdentity.class);
    var auth = mock(EngineAuthorization.class);
    when(auth.isAuthenticated()).thenReturn(true);
    when(auth.getRoles()).thenReturn(List.of(Role.ROLE_USER));
    when(auth.getScope()).thenReturn(owner);
    when(owner.getType()).thenReturn(Scope.Type.USER);
    when(owner.getUser()).thenReturn(identity);
    when(identity.getUsername()).thenReturn("owner");
    when(server.klabService()).thenReturn(runtime);
    when(runtime.getMainKnowledgeGraph()).thenReturn(graph);
    when(graph.isOnline()).thenReturn(true);
    var twin = new DashboardTwin("field.open", "Estuary", "", Persistence.EXPLICIT_ACTION, "owner", null, null);
    when(graph.getDashboardTwins("field.open", null)).thenReturn(List.of(twin));
    when(graph.getDashboardTwins("field.open", owner)).thenReturn(List.of(twin));
    var space = "S2(2,2){bbox=[-3 -2 43 44],proj=EPSG:4326}";
    when(graph.getTwinObservationDetails("field.open", 31L, null, false)).thenReturn(
        new TwinObservationDetails("field.open.31", "w:Surveyor", "AGENT", true, false, null, space, Map.of()));
    when(graph.getTwinObservationDetails("field.open", 31L, owner, true)).thenReturn(
        new TwinObservationDetails("field.open.31", "w:Surveyor", "AGENT", true, false, null, space,
            Map.of("source", "Survey")));

    var controller = new RuntimeTwinViewController(server);
    assertTrue(controller.canObserve("field.open", auth));
    verify(graph, never()).getTwinObservers(any(), any(), any());
    var guestDetails = controller.publicObservationDetails("field.open", 31L);
    assertEquals("w:Surveyor", guestDetails.observable());
    assertEquals(List.of("SPACE"), guestDetails.perceivedDimensions());
    assertTrue(guestDetails.metadata().isEmpty());
    assertEquals(Map.of("source", "Survey"), controller.userObservationDetails("field.open", 31L, auth).metadata());
    assertEquals(404, assertThrows(ResponseStatusException.class,
        () -> controller.publicObservationDetails("field.open", 32L)).getStatusCode().value());
    assertEquals(404, assertThrows(ResponseStatusException.class,
        () -> controller.publicObservationDetails("field.private", 31L)).getStatusCode().value());
    verify(graph, never()).getTwinObservationDetails(eq("field.private"), anyLong(), any(), anyBoolean());
    verify(runtime, never()).connectContext(any(), any());
    verify(runtime, never()).getTwinQualityImage(any(), anyLong(), any());
  }

  @Test
  void guestMapReadsTheSoleObserverWithoutOpeningAContext() {
    var runtime = mock(RuntimeService.class);
    var server = mock(RuntimeServer.class);
    var graph = mock(KnowledgeGraphNeo4j.class);
    when(server.klabService()).thenReturn(runtime);
    when(runtime.getMainKnowledgeGraph()).thenReturn(graph);
    when(graph.isOnline()).thenReturn(true);
    when(graph.getDashboardTwins("field.open", null)).thenReturn(List.of(
        new DashboardTwin("field.open", "Estuary", "", Persistence.EXPLICIT_ACTION, "owner", null, null)));
    when(graph.getTwinObservers("field.open", "", null))
        .thenReturn(List.of(new TwinObserver("11", "Observer", "Survey team", false)));
    when(graph.getTwinObservedGeometry("field.open", 11, null)).thenReturn("*");
    var dataflow = new TwinGraph("root", List.of(new TwinGraphNode("root", "Dataflow", "Dataflow", "")), List.of(), false);
    when(graph.getTwinGraph("field.open", TwinGraphKind.DATAFLOW, null)).thenReturn(dataflow);
    var controller = new RuntimeTwinViewController(server);
    var view = controller.publicMap("field.open", null);
    assertEquals("11", view.observerId());
    assertNull(view.observedGeoJson());
    assertFalse(view.canObserve());
    assertSame(dataflow, controller.publicGraph("field.open", "dataflow"));
    assertEquals(404, assertThrows(ResponseStatusException.class, () -> controller.publicGraph("field.private", "provenance"))
        .getStatusCode().value());
    assertEquals(404, assertThrows(ResponseStatusException.class, () -> controller.publicMap("field.private", null))
        .getStatusCode().value());
    assertEquals(404, assertThrows(ResponseStatusException.class, () -> controller.publicMap("field.open", 12L))
        .getStatusCode().value());
    assertEquals(403, assertThrows(ResponseStatusException.class, () -> controller.observe("field.open", null, null))
        .getStatusCode().value());
    verify(runtime, never()).connectContext(any(), any());
    verify(graph, never()).getTwinObservers(eq("field.private"), any(), any());
    verify(graph, never()).getTwinGraph(eq("field.private"), any(), any());
  }

  @Test
  void guestCanReadWgs84FootprintsOnlyFromVisibleTwins() {
    ServiceConfiguration.injectInstantiators();
    var runtime = mock(RuntimeService.class);
    var server = mock(RuntimeServer.class);
    var graph = mock(KnowledgeGraphNeo4j.class);
    when(server.klabService()).thenReturn(runtime);
    when(runtime.getMainKnowledgeGraph()).thenReturn(graph);
    when(graph.isOnline()).thenReturn(true);
    when(graph.getDashboardTwins("field.open", null)).thenReturn(List.of(
        new DashboardTwin("field.open", "Estuary", "", Persistence.EXPLICIT_ACTION, "owner", null, null)));
    when(graph.getTwinObservationFootprint("field.open", 31, null)).thenReturn(new TwinObservationFootprint(
        "Weather station", ShapeImpl.create("EPSG:3857 POINT (111319.49079327357 0)").encode(), false));
    when(graph.getTwinObservationFootprint("field.open", 32, null)).thenReturn(new TwinObservationFootprint(
        "Duration", "T0(1){tstart=10,tend=20,ttype=PHYSICAL}", true));
    when(graph.getTwinObservationFootprint("field.open", 34, null)).thenReturn(new TwinObservationFootprint(
        "Elevation", "S2(2,2){bbox=[-3 -2 43 44],proj=EPSG:4326}", true));
    var image = new StoragePreview.Image(new byte[] {1, 2, 3}, new double[] {-3, 43, -2, 44});
    when(runtime.getTwinQualityImage("field.open", 34, null)).thenReturn(image);

    var controller = new RuntimeTwinViewController(server);
    var footprint = controller.publicObservationGeometry("field.open", 31L, null, null, null);
    assertFalse(footprint.quality());
    assertEquals("Weather station", footprint.name());
    var json = Utils.Json.parseObject(footprint.geoJson(), Map.class);
    assertEquals("Point", json.get("type"));
    var coordinates = (List<?>) json.get("coordinates");
    assertEquals(1.0, ((Number) coordinates.getFirst()).doubleValue(), 0.00001);
    assertNull(controller.publicObservationGeometry("field.open", 32L, null, null, null).geoJson());
    var quality = controller.publicObservationGeometry("field.open", 34L, null, null, null);
    assertTrue(quality.quality());
    assertNull(quality.geoJson());
    assertSame(image, quality.image());
    when(runtime.getTwinQualityImage("field.open", 34, null, 20L, "step")).thenReturn(image);
    assertSame(image, controller.publicObservationGeometry("field.open", 34L, 10L, 20L, "step").image());
    assertEquals(400, assertThrows(ResponseStatusException.class,
        () -> controller.publicObservationGeometry("field.open", 34L, 30L, 20L, null)).getStatusCode().value());
    assertEquals(404, assertThrows(ResponseStatusException.class,
        () -> controller.publicTimeline("field.private")).getStatusCode().value());
    assertEquals(404, assertThrows(ResponseStatusException.class,
        () -> controller.publicEventGeometry("field.private", 2L, 31L)).getStatusCode().value());
    verify(graph, never()).getTwinTimeline("field.private", null);
    verify(graph, never()).getTwinEventGeometry("field.private", 2L, 31L, null);
    assertEquals(404, assertThrows(ResponseStatusException.class,
        () -> controller.publicObservationGeometry("field.open", 33L, null, null, null)).getStatusCode().value());
    assertEquals(404, assertThrows(ResponseStatusException.class,
        () -> controller.publicObservationGeometry("field.private", 31L, null, null, null)).getStatusCode().value());
    verify(graph, never()).getTwinObservationFootprint(eq("field.private"), anyLong(), any());
    verify(runtime, never()).getTwinQualityImage(eq("field.private"), anyLong(), any());
    verify(runtime, never()).getTwinQualityImage(eq("field.open"), eq(32L), any());
    verify(runtime, never()).connectContext(any(), any());
  }

  @Test
  void viewportUsesFiniteWgs84Bounds() {
    assertFalse(RuntimeTwinViewController.viewport(new double[] {-4, 42, -2, 44}).isEmpty());
    assertThrows(ResponseStatusException.class,
        () -> RuntimeTwinViewController.viewport(new double[] {-4, 42, Double.NaN, 44}));
    assertThrows(ResponseStatusException.class,
        () -> RuntimeTwinViewController.viewport(new double[] {2, 42, -2, 44}));
  }

  @Test
  void ownerSubmitsThroughTheRuntimeUsingTheSelectedContextGeometry() {
    var runtime = mock(RuntimeService.class);
    var server = mock(RuntimeServer.class);
    var graph = mock(KnowledgeGraphNeo4j.class);
    var reasoner = mock(Reasoner.class);
    var services = mock(ServiceScope.class);
    var scope = mock(ServiceContextScope.class);
    var user = mock(ServiceUserScope.class);
    var identity = mock(UserIdentity.class);
    var auth = mock(EngineAuthorization.class);
    var jobs = mock(JobManager.class);
    var focus = mock(Observation.class);
    var observable = mock(Observable.class);
    var geometry = RuntimeTwinViewController.viewport(new double[] {-4, 42, -2, 44});
    when(auth.isAuthenticated()).thenReturn(true);
    when(auth.getRoles()).thenReturn(List.of(Role.ROLE_USER));
    when(auth.getScope()).thenReturn(user);
    when(user.getType()).thenReturn(Scope.Type.USER);
    when(user.getUser()).thenReturn(identity);
    when(user.getJobManager()).thenReturn(jobs);
    when(identity.getUsername()).thenReturn("owner");
    when(server.klabService()).thenReturn(runtime);
    when(runtime.getMainKnowledgeGraph()).thenReturn(graph);
    when(graph.isOnline()).thenReturn(true);
    when(graph.getDashboardTwins("field.open", user)).thenReturn(List.of(
        new DashboardTwin("field.open", "Estuary", "", Persistence.EXPLICIT_ACTION, "owner", null, null)));
    when(runtime.serviceScope()).thenReturn(services);
    when(services.getServices(Reasoner.class)).thenReturn(List.of(reasoner));
    when(reasoner.resolveObservable("w:Meadow")).thenReturn(observable);
    when(observable.getUrn()).thenReturn("w:Meadow");
    when(runtime.connectContext(any(), same(user))).thenReturn(scope);
    when(scope.getObservation(31L)).thenReturn(focus);
    when(scope.within(focus)).thenReturn(scope);
    when(scope.withObserver(null)).thenReturn(scope);
    when(focus.getGeometry()).thenReturn(geometry);
    when(runtime.submit(any(), same(scope))).thenReturn(new CompletableFuture<>());
    when(jobs.submit(any(), eq("Observe w:Meadow"), any())).thenReturn(19L);
    var controller = new RuntimeTwinViewController(server);
    assertEquals(19, controller.observe("field.open",
        new RuntimeTwinViewController.ObservationRequest("w:Meadow", null, 31L, null), auth));
    verify(runtime).submit(argThat(observation -> observation.getObservable() == observable
        && observation.getGeometry() == geometry), same(scope));
  }
}
