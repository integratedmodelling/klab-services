package org.integratedmodelling.klab.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.integratedmodelling.klab.api.exceptions.KlabIOException;
import org.integratedmodelling.klab.api.knowledge.organization.ProjectStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileProjectStorageLifecycleTest {

  @TempDir Path projectRoot;

  @Test
  void updateMovesRenamedBehaviorToItsCanonicalPath() throws Exception {
    var storage = new FileProjectStorage(projectRoot.toFile(), "test.project", null);
    var oldPath = projectRoot.resolve("behaviors/old/name.kactors");
    Files.createDirectories(oldPath.getParent());
    Files.writeString(oldPath, "behavior old.name\n");

    var updated =
        storage.update(
            ProjectStorage.ResourceType.BEHAVIOR,
            "old.name",
            "new.name",
            "behavior new.name\n");

    var newPath = projectRoot.resolve("behaviors/new/name.kactors");
    assertFalse(Files.exists(oldPath));
    assertTrue(Files.isRegularFile(newPath));
    assertEquals(newPath.toUri().toURL(), updated);
    assertEquals("behavior new.name\n", Files.readString(newPath));
  }

  @Test
  void createOrUpdateCanReplaceAnExistingRenameTarget() throws Exception {
    var storage = new FileProjectStorage(projectRoot.toFile(), "test.project", null);
    var oldPath = projectRoot.resolve("behaviors/old/name.kactors");
    var targetPath = projectRoot.resolve("behaviors/new/name.kactors");
    Files.createDirectories(oldPath.getParent());
    Files.createDirectories(targetPath.getParent());
    Files.writeString(oldPath, "behavior old.name\n");
    Files.writeString(targetPath, "stale target\n");

    storage.update(
        ProjectStorage.ResourceType.BEHAVIOR,
        "old.name",
        "new.name",
        "behavior new.name\n",
        true);

    assertFalse(Files.exists(oldPath));
    assertEquals("behavior new.name\n", Files.readString(targetPath));
  }

  @Test
  void testcasePathIncludesTheFilenameInItsUrn() {
    var document =
        ProjectStorage.getDocumentData(
            "testcases/klab/staging/vxii/testsuite.kactors");

    assertEquals(ProjectStorage.ResourceType.TESTCASE, document.getFirst());
    assertEquals("klab.staging.vxii.testsuite", document.getSecond());
  }

  @Test
  void deletionIsStagedAndCanBeDiscardedBeforeCommit() throws Exception {
    projectRoot = Files.createDirectory(projectRoot.resolve("project with spaces"));
    try (var git = org.eclipse.jgit.api.Git.init().setDirectory(projectRoot.toFile()).call()) {
      var path = projectRoot.resolve("src/test.kim");
      Files.createDirectories(path.getParent());
      Files.writeString(path, "namespace test;\n");
      git.add().addFilepattern(".").call();
      git.commit().setMessage("Initial").setAuthor("Test", "test@example.org").call();
      var head = git.getRepository().resolve("HEAD");
      var storage = new FileProjectStorage(projectRoot.toFile(), "test.project", null);

      storage.deleteDocument("test", ProjectStorage.ResourceType.MODEL_NAMESPACE);

      assertFalse(Files.exists(path));
      assertTrue(git.status().call().getRemoved().contains("src/test.kim"));
      assertEquals(head, git.getRepository().resolve("HEAD"));
      git.reset().setMode(org.eclipse.jgit.api.ResetCommand.ResetType.HARD).call();
      assertTrue(Files.exists(path));
    }
  }

  @Test
  void stagesOnlySelectedUntrackedDocumentsWithoutChangingHead() throws Exception {
    try (var git = org.eclipse.jgit.api.Git.init().setDirectory(projectRoot.toFile()).call()) {
      var src = Files.createDirectory(projectRoot.resolve("src"));
      Files.writeString(src.resolve("tracked.kim"), "namespace tracked;");
      git.add().addFilepattern("src/tracked.kim").call();
      var head = git.commit().setMessage("Initial").setAuthor("Test", "test@example.org").call();
      Files.writeString(src.resolve("tracked.kim"), "modified");
      Files.writeString(src.resolve("first.kim"), "namespace first;");
      Files.writeString(src.resolve("second.kwv"), "ontology second;");
      Files.writeString(src.resolve("hidden.kim"), "namespace hidden;");
      Files.writeString(projectRoot.resolve("README.md"), "material");
      var storage = new FileProjectStorage(projectRoot.toFile(), "test.project", null);

      assertThrows(KlabIOException.class,
          () -> storage.stageDocuments(new String[] {"src/first.kim", "src/../README.md"}));
      assertTrue(git.status().call().getAdded().isEmpty());

      var paths = new String[] {"src/first.kim", "src/second.kwv", "src/tracked.kim"};
      storage.stageDocuments(paths);
      storage.stageDocuments(paths);

      var status = git.status().call();
      assertEquals(Set.of("src/first.kim", "src/second.kwv"), status.getAdded());
      assertEquals(Set.of("src/tracked.kim"), status.getModified());
      assertEquals(Set.of("README.md", "src/hidden.kim"), status.getUntracked());
      assertEquals(head.getId(), git.getRepository().resolve("HEAD"));
    }
  }

  @Test
  void unstagingKeepsTheWorkingFileAndOtherIndexEntries() throws Exception {
    try (var git = org.eclipse.jgit.api.Git.init().setDirectory(projectRoot.toFile()).call()) {
      var src = Files.createDirectory(projectRoot.resolve("src"));
      var tracked = src.resolve("tracked.kim");
      Files.writeString(tracked, "original");
      git.add().addFilepattern("src/tracked.kim").call();
      var head = git.commit().setMessage("Initial").setAuthor("Test", "test@example.org").call();

      var selected = src.resolve("new.kim");
      Files.writeString(selected, "staged contents");
      Files.writeString(src.resolve("other.kim"), "other");
      Files.writeString(tracked, "staged modification");
      git.add().addFilepattern("src").call();
      Files.writeString(selected, "working contents");
      var storage = new FileProjectStorage(projectRoot.toFile(), "test.project", null);

      var paths = new String[] {"src/new.kim", "src/tracked.kim"};
      assertEquals(1, storage.unstageDocuments(paths));
      assertEquals(0, storage.unstageDocuments(paths));

      var status = git.status().call();
      assertEquals("working contents", Files.readString(selected));
      assertEquals(Set.of("src/new.kim"), status.getUntracked());
      assertEquals(Set.of("src/other.kim"), status.getAdded());
      assertEquals(Set.of("src/tracked.kim"), status.getChanged());
      assertEquals(head.getId(), git.getRepository().resolve("HEAD"));
    }
  }

  @Test
  void branchNamesPreserveTheirFullPath() throws Exception {
    try (var git = org.eclipse.jgit.api.Git.init().setDirectory(projectRoot.toFile()).call()) {
      Files.writeString(projectRoot.resolve("README"), "test");
      git.add().addFilepattern(".").call();
      git.commit().setMessage("Initial").setAuthor("Test", "test@example.org").call();
      git.branchCreate().setName("feature/shared").call();
      var storage = new FileProjectStorage(projectRoot.toFile(), "test.project", null);
      assertTrue(storage.getRepositoryState().getBranchNames().contains("feature/shared"));
      assertFalse(storage.getRepositoryState().getBranchNames().contains("shared"));
    }
  }
}
