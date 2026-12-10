package org.integratedmodelling.klab.support.graphdb.neo4j;

import org.neo4j.kernel.extension.ExtensionFactory;
import org.neo4j.kernel.extension.ExtensionType;
import org.neo4j.kernel.extension.context.ExtensionContext;
import org.neo4j.kernel.internal.GraphDatabaseAPI;
import org.neo4j.kernel.internal.event.GlobalTransactionEventListeners;
import org.neo4j.kernel.lifecycle.Lifecycle;
import org.neo4j.kernel.lifecycle.LifecycleAdapter;

/** Install the journal before the database accepts transactions, including after a crash. */
public final class SourceJournalExtension extends ExtensionFactory<SourceJournalExtension.Dependencies> {
  public interface Dependencies {
    GraphDatabaseAPI database();
    GlobalTransactionEventListeners listeners();
  }

  public SourceJournalExtension() {
    super(ExtensionType.DATABASE, "klab-source-journal");
  }

  @Override public Lifecycle newInstance(ExtensionContext context, Dependencies deps) {
    var database = deps.database();
    if ("system".equals(database.databaseName())) return new LifecycleAdapter();
    var journal = context.dependencySatisfier().satisfyDependency(new SourceJournal());
    return new LifecycleAdapter() {
      @Override public void init() {
        deps.listeners().registerTransactionEventListener(database.databaseName(), journal);
      }
      @Override public void shutdown() {
        deps.listeners().unregisterTransactionEventListener(database.databaseName(), journal);
      }
    };
  }
}
