package org.integratedmodelling.klab.services.resources.persistence;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;

import com.mongodb.client.MongoClients;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.integratedmodelling.common.authentication.CredentialVault;
import org.integratedmodelling.klab.api.authentication.ExternalAuthenticationCredentials;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.services.resources.CommentThread;
import org.integratedmodelling.klab.api.services.resources.ResourceInfo;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.api.services.resources.workflow.impl.FlowImpl;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.indexing.ResourceIndexer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ResourcesDatabaseManagerTest {
  @TempDir Path home;
  private static final String URN = "test:catalog:fixture:resource";
  private static final SecretKeySpec KEY = new SecretKeySpec(new byte[32], "AES");

  @Test void restoreReplacesDatabaseAndManagedStateAndPreservesCurrentReceipts() throws Exception {
    var configuration = home.resolve("resources.yaml");
    var project = home.resolve("workspaces/project/.git/config");
    var receipt = home.resolve("private/review-notifications/review-notifications.bin");
    Files.createDirectories(project.getParent());
    Files.createDirectories(receipt.getParent());
    Files.writeString(project, "backup remote configuration");
    Files.writeString(configuration, "servicePath: backup-project-settings\n");
    Files.writeString(receipt, "old receipt");
    var scope = mock(Scope.class);
    var credentials = new ExternalAuthenticationCredentials();
    credentials.setName("repository");
    credentials.setScheme(ExternalAuthenticationCredentials.TOKEN);
    credentials.setParameters(Map.of("username", "contributor", "token", "fixture-token"));
    var endpoint = "https://git.example.test/project";
    var saved = vault().save(endpoint, credentials, scope);

    try (var manager = open()) {
      seed(manager);
      var backup = manager.backup(true);
      assertEquals(1, manager.status().backups().size());
      assertFalse(new String(Files.readAllBytes(home.resolve("backups").resolve(backup.name())),
          java.nio.charset.StandardCharsets.ISO_8859_1).contains("fixture-token"));
      assertTrue(manager.kbox().removeCatalogResource(URN));
      Files.writeString(configuration, "servicePath: new-project-settings\n");
      Files.writeString(project, "new remote configuration");
      Files.writeString(project.resolveSibling("new-file"), "new file");
      Files.writeString(receipt, "later receipt");
      Files.delete(home.resolve("credentials.vault"));
      Files.delete(home.resolve("credentials.key"));
      assertTrue(manager.queueRestore(backup.name()).restartRequired());
      assertNull(manager.kbox().getStatus(URN, null));
    }

    try (var restored = open()) {
      assertNull(restored.status().maintenanceError());
      assertFalse(restored.status().restartRequired());
      assertSeed(restored);
      assertEquals("servicePath: backup-project-settings\n", Files.readString(configuration));
      assertEquals("backup remote configuration", Files.readString(project));
      assertFalse(Files.exists(project.resolveSibling("new-file")));
      assertEquals("later receipt", Files.readString(receipt));
      assertEquals(saved.key(), vault().list(scope).getFirst().key());
      assertEquals("fixture-token", vault().resolve(saved.key(), endpoint, scope).getParameters().get("password"));
    }
    try (var reopened = open()) {
      assertSeed(reopened);
      assertFalse(reopened.status().restartRequired());
    }
  }

  @Test void retentionKeepsManualBackupsAndRejectsDamagedArchives() throws Exception {
    try (var manager = open()) {
      manager.configure(new ResourcesDatabaseManager.Settings("nitrite", null, null,
          home.resolve("backups").toString(), 0, 1));
      var manual = manager.backup(true);
      manager.backup(false);
      manager.backup(false);
      assertEquals(2, manager.status().backups().size());
      assertTrue(manager.status().backups().stream().anyMatch(backup -> backup.name().equals(manual.name())));
      var file = home.resolve("backups").resolve(manual.name());
      byte[] content = Files.readAllBytes(file);
      Files.write(file, java.util.Arrays.copyOf(content, content.length - 1));
      assertThrows(IOException.class, () -> manager.queueRestore(manual.name()));
      assertFalse(manager.status().restartRequired());
    }
  }

  @Test void transfersTheCurrentDatabaseInBothDirectionsWithMongo() throws Exception {
    String uri = System.getenv("KLAB_TEST_MONGO_URI");
    assumeTrue(uri != null && !uri.isBlank(), "Set KLAB_TEST_MONGO_URI to run Mongo integration tests");
    String database = "klab_resources_test_" + UUID.randomUUID().toString().replace("-", "");
    try {
      try (var manager = open()) {
        seed(manager);
        assertTrue(manager.configure(new ResourcesDatabaseManager.Settings("mongo", uri, database,
            null, 0, 7)).restartRequired());
      }
      try (var mongo = open()) {
        assertNull(mongo.status().maintenanceError());
        assertEquals("mongo", mongo.status().activeBackend());
        assertSeed(mongo);
        byte[] large = new byte[10 * 1024 * 1024];
        large[large.length - 1] = 27;
        mongo.kbox().putWorkflowAttachment("large", "flow", "stage", large);
        assertArrayEquals(large, mongo.kbox().getWorkflowAttachment("large"));
        var update = mongo.kbox().getFlow("flow");
        update.setRevision(2);
        assertTrue(mongo.kbox().compareAndSetFlow(update, 1));
        assertFalse(mongo.kbox().compareAndSetFlow(update, 1));
        mongo.configure(new ResourcesDatabaseManager.Settings("nitrite", null, null, null, 0, 7));
      }
      try (var nitrite = open()) {
        assertNull(nitrite.status().maintenanceError());
        assertEquals("nitrite", nitrite.status().activeBackend());
        assertEquals(2, nitrite.kbox().getFlow("flow").getRevision());
        assertEquals(27, nitrite.kbox().getWorkflowAttachment("large")[10 * 1024 * 1024 - 1]);
        assertEquals("owner", nitrite.kbox().getStatus(URN, null).getOwner());
      }
    } finally {
      try (var mongo = MongoClients.create(uri)) { mongo.getDatabase(database).drop(); }
    }
  }

  private ResourcesDatabaseManager open() throws IOException {
    return new ResourcesDatabaseManager(home, true, ResourceIndexer::create, KEY);
  }

  private CredentialVault vault() {
    return new CredentialVault(home, home.resolve("credentials.key"), scope -> true);
  }

  private static void seed(ResourcesDatabaseManager manager) {
    var box = manager.kbox();
    var resource = new ResourceImpl();
    resource.setUrn(URN);
    resource.getMetadata().put(Metadata.IM_ORIGINAL_URN, "old:catalog:fixture:resource");
    var status = ResourceInfo.immediate();
    status.setUrn(URN);
    status.setOwner("owner");
    status.setPermissionsOwnerUrn("workspace");
    assertTrue(box.storeResource(resource, status));
    var flow = new FlowImpl();
    flow.setId("flow");
    flow.setAssetUrn(URN);
    flow.setRevision(1);
    flow.setCreatedAt(Instant.parse("2026-12-07T10:00:00Z"));
    assertTrue(box.putFlow(flow));
    assertTrue(box.putWorkflowAttachment("attachment", "flow", "stage", new byte[] {1, 2, 3}));
    assertTrue(box.putCommentThread(new CommentThread("thread", "project", "ONTOLOGY:test", "test",
        "src/test.kwv", new CommentThread.Anchor("saved", 4, 8),
        new CommentThread.Message("initial", "alice", "2026-12-07T10:00:00Z", "First"),
        List.of(), null, 0, "test:Soil"), -1));
  }

  private static void assertSeed(ResourcesDatabaseManager manager) {
    var box = manager.kbox();
    assertEquals("owner", box.getStatus(URN, null).getOwner());
    assertEquals("workspace", box.getStatus(URN, null).getPermissionsOwnerUrn());
    assertEquals(URN, box.getResourceByOriginalUrn("old:catalog:fixture:resource").getUrn());
    assertEquals(1, box.listFlowsForAssets(java.util.Set.of(URN)).getFirst().getRevision());
    assertEquals("alice", box.commentThreads("project").getFirst().original().author());
    assertArrayEquals(new byte[] {1, 2, 3}, box.getWorkflowAttachment("attachment"));
  }
}
