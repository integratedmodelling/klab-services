package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.mockito.Mockito.*;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.neo4j.driver.*;
import org.neo4j.graphdb.GraphDatabaseService;

/** Feed production graph queries to the embedded engine without sharing the Bolt server's Netty dependency. */
public class EmbeddedBindingGraph extends KnowledgeGraphNeo4j {
  public EmbeddedBindingGraph(GraphDatabaseService database, String context, String hostServiceId) {
    rootContextId = context;
    serviceId = hostServiceId;
    driver = mock(Driver.class);
    when(driver.session()).thenAnswer(call -> {
      var session = mock(Session.class);
      when(session.beginTransaction(any(TransactionConfig.class))).thenAnswer(open ->
          ClassificationPersistenceTest.embeddedTransaction(database.beginTx()));
      when(session.beginTransaction()).thenAnswer(open -> beginTransaction(database));
      org.mockito.stubbing.Answer<Object> managed = operation -> {
        try (var tx = ClassificationPersistenceTest.embeddedTransaction(database.beginTx())) {
          var result = operation.<TransactionCallback<?>>getArgument(0).execute((TransactionContext) tx);
          tx.commit();
          return result;
        }
      };
      when(session.executeRead(any())).thenAnswer(managed);
      when(session.executeWrite(any())).thenAnswer(managed);
      return session;
    });
    when(driver.executableQuery(anyString())).thenAnswer(call -> {
      String cypher = call.getArgument(0);
      var parameters = new AtomicReference<Map<String,Object>>(Map.of());
      var query = mock(ExecutableQuery.class);
      when(query.withParameters(anyMap())).thenAnswer(input -> {
        parameters.set(input.getArgument(0)); return query;
      });
      when(query.execute()).thenAnswer(run -> {
        try (var tx = ClassificationPersistenceTest.embeddedTransaction(database.beginTx())) {
          var result = tx.run(cypher, parameters.get());
          var eager = mock(EagerResult.class);
          var records = result.list();
          var keys = result.keys();
          when(eager.records()).thenReturn(records);
          when(eager.keys()).thenReturn(keys);
          tx.commit();
          return eager;
        }
      });
      return query;
    });
  }

  protected org.neo4j.driver.Transaction beginTransaction(GraphDatabaseService database) {
    return ClassificationPersistenceTest.embeddedTransaction(database.beginTx());
  }

  public KnowledgeGraph contextualize(DigitalTwin.Configuration configuration, UserScope user) {
    if (!rootContextId.equals(configuration.getId())) throw new IllegalArgumentException();
    userScope = user;
    return this;
  }
  /** Match the database-wide allocation bootstrap performed by the Bolt client. */
  public void initializeAssetSequence() {
    RuntimeAssetSequence.initialize(driver);
  }
  public KnowledgeGraph merge(java.net.URL url) { throw new UnsupportedOperationException(); }
  public boolean isOnline() { return true; }
  public void shutdown() {}
}
