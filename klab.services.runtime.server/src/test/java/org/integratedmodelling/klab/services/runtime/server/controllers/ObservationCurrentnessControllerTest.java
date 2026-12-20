package org.integratedmodelling.klab.services.runtime.server.controllers;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.junit.jupiter.api.Test;

class ObservationCurrentnessControllerTest {
  @Test void observationAgentLookupUsesTheAuthenticatedContext() throws Exception {
    var controller = new RuntimeServerController();
    var server = mock(org.integratedmodelling.klab.services.runtime.server.RuntimeServer.class);
    var runtime = mock(org.integratedmodelling.klab.services.runtime.RuntimeService.class);
    when(server.klabService()).thenReturn(runtime);
    var field = RuntimeServerController.class.getDeclaredField("runtimeService");
    field.setAccessible(true);
    field.set(controller, server);

    var auth = mock(EngineAuthorization.class);
    assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> controller.exportDataflowSnapshot(null));
    assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> controller.exportDataflowSnapshot(auth));
    assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> controller.getObservationAgent(42L, auth));
    assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> controller.getContextAgent(null));
    assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> controller.getContextAgent(auth));
    var scope = mock(ContextScope.class);
    when(auth.getScope(ContextScope.class)).thenReturn(scope);
    var export = new org.integratedmodelling.klab.api.services.runtime.DataflowExport(
        "dataflow demo version 1.0 mode replay;", "demo:site", java.util.Map.of());
    when(runtime.exportDataflowSnapshot(scope)).thenReturn(export);
    assertSame(export, controller.exportDataflowSnapshot(auth));
    var agent = new org.integratedmodelling.common.runtime.actors.AgentImpl();
    agent.setUrn("active");
    when(runtime.getObservationAgent(42L, scope)).thenReturn(agent, null);
    assertEquals("active", controller.getObservationAgent(42L, auth).getUrn());
    assertNull(controller.getObservationAgent(42L, auth));
    when(runtime.getContextAgent(scope)).thenReturn(agent, null);
    assertEquals("active", controller.getContextAgent(auth).getUrn());
    assertNull(controller.getContextAgent(auth));
  }

  @Test void cachedAssetRequiresCurrentnessInTheAuthorizedScope() {
    var scope = mock(ContextScope.class);
    var twin = mock(DigitalTwin.class);
    var graph = mock(KnowledgeGraph.class);
    var authorization = mock(EngineAuthorization.class);
    when(authorization.getScope(ContextScope.class)).thenReturn(scope);
    when(scope.getDigitalTwin()).thenReturn(twin);
    when(twin.getKnowledgeGraph()).thenReturn(graph);
    var observation = new ObservationImpl();
    observation.setId(42);
    when(graph.getAsset(42L, scope, RuntimeAsset.class)).thenReturn(observation);
    var controller = new RuntimeServerController();
    when(graph.isObservationCurrent(observation, scope)).thenReturn(true, false);
    assertSame(observation, controller.retrieveAsset(42L, authorization));
    assertNull(controller.retrieveAsset(42L, authorization));
    when(graph.isObservationCurrent(observation, scope))
        .thenThrow(new IllegalStateException("lifecycle unavailable"));
    assertThrows(IllegalStateException.class, () -> controller.retrieveAsset(42L, authorization));
    verify(graph, times(3)).isObservationCurrent(observation, scope);

    var otherAsset = mock(RuntimeAsset.class);
    when(graph.getAsset(43L, scope, RuntimeAsset.class)).thenReturn(otherAsset);
    assertSame(otherAsset, controller.retrieveAsset(43L, authorization));
    assertNull(controller.retrieveAsset(44L, authorization));
    verify(graph, times(3)).isObservationCurrent(any(), any());
  }
}
