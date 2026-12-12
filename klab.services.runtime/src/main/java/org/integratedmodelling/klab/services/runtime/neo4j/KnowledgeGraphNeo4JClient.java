package org.integratedmodelling.klab.services.runtime.neo4j;

import java.net.URL;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.GraphDatabase;

public class KnowledgeGraphNeo4JClient extends KnowledgeGraphNeo4j implements KnowledgeGraph {

  private final KnowledgeGraphNeo4JClient driverOwner;
  private volatile boolean online;
  private boolean driverClosed;

  public KnowledgeGraphNeo4JClient(String url) {
    if (url == null) throw new KlabIllegalArgumentException("Database url is mandatory");
    this.driverOwner = this;
    this.driver = GraphDatabase.driver(url, AuthTokens.none());
    try {
      // TODO launch a timed something to verify connectivity periodically
      this.driver.verifyConnectivity();
      RuntimeAssetSequence.initialize(driver);
      online = true;
      Logging.INSTANCE.info("Connected to Neo4J at " + url);
    } catch (Exception e) {
      Logging.INSTANCE.error("Failed to connect to Neo4J at " + url, e);
      online = false;
    }
  }

  private KnowledgeGraphNeo4JClient(KnowledgeGraphNeo4JClient parent, String scopeId) {
    this.driverOwner = parent.driverOwner;
    this.driver = parent.driver;
    this.rootContextId = scopeId;
    this.serviceId = parent.serviceId;
  }

  @Override
  public synchronized KnowledgeGraph contextualize(
      DigitalTwin.Configuration digitalTwinConfig, UserScope userScope) {

    return contextualize(digitalTwinConfig, userScope, null);
  }

  @Override
  public synchronized KnowledgeGraph contextualize(DigitalTwin.Configuration digitalTwinConfig,
      UserScope userScope, ObservationBindingStore.Binding contextBinding) {
    if (digitalTwinConfig.getId().equals(rootContextId)) {
      if (contextBinding != null) throw new IllegalStateException("Context already exists");
      return this;
    }

    driverOwner.ensureRuntimeIndexes(userScope);
    var ret = new KnowledgeGraphNeo4JClient(this, digitalTwinConfig.getId());

    ret.initializeContext(digitalTwinConfig, userScope, contextBinding);

    return ret;
  }

  @Override
  public KnowledgeGraph merge(URL remoteDigitalTwinURL) {
    return null;
  }

  @Override
  public boolean isOnline() {
    return driverOwner.online;
  }

  @Override
  public synchronized void shutdown() {
    if (driverOwner == this && !driverClosed) {
      driverClosed = true;
      online = false;
      driver.close();
    }
  }
}
