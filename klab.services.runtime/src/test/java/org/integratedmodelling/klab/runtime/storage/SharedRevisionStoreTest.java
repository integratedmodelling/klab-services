package org.integratedmodelling.klab.runtime.storage;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SharedRevisionStoreTest {
  @TempDir Path directory;

  @Test void localRemainsDefaultEvenWithAnEndpointConfigured() throws Exception {
    String previous = System.clearProperty("klab.storage.provider");
    try {
      var scope = org.mockito.Mockito.mock(org.integratedmodelling.klab.services.scopes.ServiceContextScope.class);
      org.mockito.Mockito.when(scope.getId()).thenReturn("local-default");
      org.mockito.Mockito.when(scope.getConfiguration()).thenReturn(
          org.integratedmodelling.klab.api.digitaltwin.DigitalTwin.Configuration.builder().id("local-default").build());
      var manager = new StorageManagerImpl(scope,directory.resolve("scratch").toFile(),directory.toFile(),
          java.net.URI.create("s3://future-cluster/pilot"));
      try {
        assertFalse(manager.sharedWritesEnabled());
        assertNull(manager.beginPublication(null, org.integratedmodelling.klab.api.data.Storage.Type.FLOAT));
        assertEquals(0,manager.sharedReads());
      } finally { manager.close(); }
    } finally {
      if (previous != null) System.setProperty("klab.storage.provider",previous);
    }
  }

  @Test void revisionRetryForeignNamespaceCorruptionAndOfflineGc() throws Exception {
    var uri = directory.resolve("objects").toUri();
    try (var fixture = new SharedStorageFixture(directory,"twin");
         var foreign = new SharedStorageFixture(directory,"other")) {
      String receipt = fixture.stage(1);
      assertEquals(receipt,fixture.stage(1));
      String root = fixture.seal(receipt,"one",null);
      assertEquals(root, fixture.seal(receipt,"one",null));
      assertEquals(8193f, fixture.last(root));
      assertThrows(IOException.class, () -> foreign.last(root));
      assertThrows(IllegalStateException.class, () -> fixture.shard.acceptReceipt("changed"));
      assertThrows(IOException.class, () -> fixture.store.seal(fixture.observation,"init","two",root,
          List.of(fixture.shard),List.of()));
      String orphan = fixture.store.objects.put(new byte[]{3,4,5});
      String other = fixture.store.objects.put(new byte[]{6,7});
      try (var paths = Files.walk(directory.resolve("objects"))) {
        for (var path : paths.filter(p -> Set.of(orphan,other).contains(p.getFileName().toString())).toList())
          Files.setLastModifiedTime(path,java.nio.file.attribute.FileTime.from(Instant.EPOCH.plusSeconds(1)));
      }
      assertEquals(0, SharedStorageMaintenance.collectOffline(uri,"twin",List.of(root),Instant.EPOCH,1));
      assertEquals(1, SharedStorageMaintenance.collectOffline(uri,"twin",List.of(root),Instant.now(),1));
      assertEquals(1, SharedStorageMaintenance.collectOffline(uri,"twin",List.of(root),Instant.now(),1));
      assertThrows(IOException.class,()->fixture.store.objects.get(orphan));
      assertThrows(IOException.class,()->fixture.store.objects.get(other));
      assertEquals(8193f,fixture.last(root));

      // Damage the last four-byte FLOAT chunk without changing its length.
      var key = RevisionObjects.hash(ByteBuffer.allocate(4).putFloat(8193f).array());
      Path chunk;
      try (var paths = Files.walk(directory.resolve("objects"))) {
        chunk = paths.filter(p->p.getFileName().toString().equals(key)).findFirst().orElseThrow();
      }
      Files.write(chunk,new byte[4]);
      assertThrows(IOException.class,()->fixture.last(root));
      String retained = fixture.store.objects.put(new byte[]{10,20});
      assertThrows(IOException.class,()->SharedStorageMaintenance.collectOffline(uri,"twin",List.of(root),Instant.now(),1));
      assertArrayEquals(new byte[]{10,20},fixture.store.objects.get(retained));
      assertThrows(IOException.class,()->fixture.stage(1));
    }
  }

  @Test void indexSeeksAcrossEveryFanoutBoundary() throws Exception {
    var pages = new HashMap<String,byte[]>();
    var objects = new RevisionObjects() {
      @Override boolean create(String key, byte[] value) { return pages.putIfAbsent(key,value) == null; }
      @Override InputStream read(String key) { return new ByteArrayInputStream(pages.get(key)); }
    };
    for (int n : List.of(1,127,128,129,16384,16385)) {
      var index = new RevisionIndex(objects);
      var keys = new ArrayList<String>();
      for (int i = 0; i < n; i++) {
        String key = RevisionObjects.hash(ByteBuffer.allocate(4).putInt(i).array());
        keys.add(key); index.add(key);
      }
      var cursor = new RevisionIndex.Cursor(objects,index.finish(),n);
      for (int i = n-1; i >= 0; i--) assertEquals(keys.get(i),cursor.at(i));
    }
  }
}
