package org.integratedmodelling.klab.services.runtime.digitaltwin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class UsageCommitBoundaryTest {
  @BeforeAll static void configure() {
    org.integratedmodelling.klab.configuration.ServiceConfiguration.injectInstantiators();
  }

  @Test void childDoesNotAppendAndFailedActivationKeepsReceipt() throws Exception {
    try (var f = new ConsequenceEngineTest.Fixture()) {
      var tx = mock(KnowledgeGraphNeo4j.TransactionImpl.class);
      doAnswer(call -> {
        f.storage.store(call.getArgument(0));
        return null;
      }).when(tx).store(any());
      when(f.graph.createTransaction(any())).thenReturn(tx);
      var root = f.transaction(f.scope);
      var child = root.getChild(Activity.of(Activity.Type.RESOLUTION), f.scope);
      assertEquals(0, child.commit());
      verify(tx, never()).usageRoot(anyLong(), any());
      var failure = new IllegalStateException("activation");
      root.afterCommit(() -> { throw failure; });
      assertEquals(900, root.commit());
      var order = inOrder(tx, f.graph);
      order.verify(tx).usageRoot(900,root.getActivity());
      order.verify(tx).close();
      order.verify(f.graph).recordIncident("postCommit","ACTIVATION_FAILED",failure,900);
    }
  }

  @Test void failedCloseHasOneIncidentWithoutAnInventedSuccessfulCommit() throws Exception {
    try (var f = new ConsequenceEngineTest.Fixture()) {
      var failure = new IllegalStateException("close");
      doThrow(failure).when(f.storage).close();
      assertEquals(-1,f.transaction(f.scope).commit());
      verify(f.graph).recordIncident("commit","GRAPH_WRITE_FAILED",failure,0);
    }
  }
}
