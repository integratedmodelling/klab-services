package org.integratedmodelling.klab.resources;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Path;
import java.util.List;
import org.integratedmodelling.common.services.ServiceStartupOptions;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.resources.CommentThread;
import org.integratedmodelling.klab.indexing.ResourceIndexer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ResourcesCommentStoreTest {
  @TempDir Path home;

  @Test
  void persistsRepliesAndResolutionAcrossReopenAndRejectsStaleUpdates() {
    var original = new CommentThread("thread", "project", "ONTOLOGY:habitat", "habitat", "src/habitat.kwv",
        new CommentThread.Anchor("saved", 4, 8),
        new CommentThread.Message("initial", "alice", "2026-12-07T10:00:00Z", "First"),
        List.of(), null, 0, "habitat:Soil");
    var replied = original.reply(new CommentThread.Message("reply", "bob", "2026-12-07T10:01:00Z", "Second"));
    var closed = replied.resolve(new CommentThread.Resolution("alice", "2026-12-07T10:02:00Z"));
    var store = open();
    try {
      assertTrue(store.putCommentThread(original, -1));
      assertTrue(store.putCommentThread(replied, 0));
      assertFalse(store.putCommentThread(replied, 0));
      assertTrue(store.putCommentThread(closed, 1));
      assertEquals(List.of(), store.commentThreads("other-project"));
    } finally { store.shutdown(); }
    store = open();
    try {
      assertEquals(List.of(closed), store.commentThreads("project"));
    } finally { store.shutdown(); }
  }

  private ResourcesKBox open() {
    var options = new ServiceStartupOptions(new String[0]);
    options.setServiceType(KlabService.Type.RESOURCES);
    options.setDataDir(home.toFile());
    var index = mock(ResourceIndexer.class);
    when(index.hasCurrentSchema()).thenReturn(true);
    return new ResourcesKBox(options, true, () -> index);
  }
}
