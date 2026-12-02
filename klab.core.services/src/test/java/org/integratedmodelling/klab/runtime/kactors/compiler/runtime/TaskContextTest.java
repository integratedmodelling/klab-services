package org.integratedmodelling.klab.runtime.kactors.compiler.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.List;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.junit.jupiter.api.Test;

class TaskContextTest {
  @Test void derivedHandlesReadDetachedResultsAndCannotWrite() {
    ServiceConfiguration.injectInstantiators();
    var root = mock(ContextScope.class);
    var focused = mock(ContextScope.class);
    var foreign = mock(ContextScope.class);
    var obs = new ObservationImpl();
    obs.setId(41);
    var twin = mock(DigitalTwin.class);
    var graph = mock(KnowledgeGraph.class);
    when(root.within(obs)).thenReturn(focused);
    when(focused.getRootContextScope()).thenReturn(root);
    when(focused.getContextObservation()).thenReturn(obs);
    when(focused.getDigitalTwin()).thenReturn(twin);
    when(twin.getKnowledgeGraph()).thenReturn(graph);
    @SuppressWarnings("unchecked")
    var query = (KnowledgeGraph.Query<Observation>) mock(KnowledgeGraph.Query.class, RETURNS_SELF);
    when(graph.query(Observation.class, focused)).thenReturn(query);
    when(query.run(focused)).thenReturn(List.of(obs));
    var scope = TaskContext.readOnly(root).within(obs);
    var detached = scope.getContextObservation();
    assertNotSame(obs, detached);
    assertEquals(41, detached.getId());
    var taskGraph = scope.getDigitalTwin().getKnowledgeGraph();
    assertEquals(41, taskGraph.query(Observation.class, foreign).id(41).run(foreign).getFirst().getId());
    verify(query, never()).run(foreign);
    assertThrows(SecurityException.class, () -> scope.getRootContextScope().getService(RuntimeService.class));
    assertThrows(SecurityException.class, () -> taskGraph.createTransaction(scope));
    assertThrows(SecurityException.class, () -> scope.getDigitalTwin().dispose());
    assertThrows(SecurityException.class, scope::close);
  }
}
