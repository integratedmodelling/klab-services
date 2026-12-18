package org.integratedmodelling.klab.support.graphdb.neo4j;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.integratedmodelling.klab.support.graphdb.config.Neo4jServerProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.neo4j.configuration.Config;
import org.neo4j.configuration.GraphDatabaseSettings;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.io.fs.DefaultFileSystemAbstraction;
import org.neo4j.io.layout.Neo4jLayout;
import org.neo4j.kernel.recovery.Recovery;
import org.neo4j.memory.EmptyMemoryTracker;

class EmbeddedNeo4jShutdownTest {
  @Test
  void committedDataReopensWithoutRecovery(@TempDir Path home) throws Exception {
    var properties = new Neo4jServerProperties();
    properties.setDataDirectory(home.resolve("data"));
    properties.setPluginsDirectory(home.resolve("plugins"));
    properties.setBoltPort(0);
    var database = new EmbeddedNeo4jManager(properties);
    try (var driver = GraphDatabase.driver(database.boltUri(), AuthTokens.none());
         var session = driver.session()) {
      session.run("CREATE (:ShutdownProbe {value: 42})").consume();
    } finally {
      database.shutdown();
    }

    var config = Config.defaults(GraphDatabaseSettings.data_directory, properties.getDataDirectory());
    var layout = Neo4jLayout.of(config).databaseLayout(GraphDatabaseSettings.DEFAULT_DATABASE_NAME);
    assertTrue(Files.isDirectory(layout.databaseDirectory()));
    try (var fs = new DefaultFileSystemAbstraction()) {
      assertFalse(Recovery.isRecoveryRequired(fs, layout, config, EmptyMemoryTracker.INSTANCE));
    }
    var reopened = new EmbeddedNeo4jManager(properties);
    try (var driver = GraphDatabase.driver(reopened.boltUri(), AuthTokens.none());
         var session = driver.session()) {
      assertEquals(42, session.run("MATCH (p:ShutdownProbe) RETURN p.value").single().get(0).asInt());
    } finally {
      reopened.shutdown();
    }
  }
}
