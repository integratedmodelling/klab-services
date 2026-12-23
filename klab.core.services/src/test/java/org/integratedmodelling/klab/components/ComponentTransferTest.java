package org.integratedmodelling.klab.components;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.apache.commons.codec.digest.DigestUtils;
import org.integratedmodelling.klab.utilities.Utils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ComponentTransferTest {
  @TempDir Path directory;

  @Test
  void exposesOnlyTheLastVerifiedJarToReadersDuringTransfer() throws Exception {
    var jar = Files.writeString(directory.resolve("provider.jar"), "previous");
    byte[] data = {1, 2, 3};
    var md5 = Utils.Files.hash(Files.write(directory.resolve("reference"), data).toFile());
    var closing = new CountDownLatch(1);
    var finish = new CountDownLatch(1);
    var input = new ByteArrayInputStream(data) {
      @Override public void close() throws IOException {
        closing.countDown();
        try {
          if (!finish.await(10, TimeUnit.SECONDS)) throw new IOException("close timed out");
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new IOException(interrupted);
        }
      }
    };
    try (var pool = Executors.newSingleThreadExecutor()) {
      var pending = pool.submit(() ->
          ComponentRegistry.stageComponent(input, jar, md5, DigestUtils.sha256Hex(data)));
      try {
        assertTrue(closing.await(10, TimeUnit.SECONDS));
        assertEquals("previous", Files.readString(jar));
      } finally {
        finish.countDown();
      }
      assertNull(pending.get(10, TimeUnit.SECONDS));
      assertArrayEquals(data, Files.readAllBytes(jar));
    }
  }

  @Test
  void rejectsBrokenTransfersAndEitherPinMismatchWithoutReplacingTheActiveJar() throws Exception {
    var jar = Files.writeString(directory.resolve("provider.jar"), "previous");
    var md5 = Utils.Files.hash(jar.toFile());
    var data = Files.readAllBytes(jar);
    var shortTransfer = new ByteArrayInputStream(new byte[] {1});
    assertEquals(OwnedBootstrapDiagnostics.Reason.MD5_MISMATCH,
        ComponentRegistry.stageComponent(shortTransfer, jar, md5, DigestUtils.sha256Hex(data)));
    assertEquals(OwnedBootstrapDiagnostics.Reason.SHA256_MISMATCH,
        ComponentRegistry.stageComponent(new ByteArrayInputStream(data), jar, md5, "invalid"));
    assertThrows(IOException.class, () -> ComponentRegistry.stageComponent(new InputStream() {
      @Override public int read() throws IOException { throw new IOException("connection lost"); }
    }, jar, null, null));
    assertThrows(IOException.class, () -> ComponentRegistry.stageComponent(new ByteArrayInputStream(data) {
      @Override public void close() throws IOException { throw new IOException("incomplete"); }
    }, jar, null, null));
    assertEquals("previous", Files.readString(jar));
    try (var paths = Files.list(directory)) {
      assertEquals(java.util.List.of(jar), paths.toList());
    }
  }
}
