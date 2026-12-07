package org.integratedmodelling.klab.services.resources.persistence;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import javax.crypto.SecretKey;
import org.integratedmodelling.klab.resources.ResourceDatabase;

/** Portable, versioned stream. The gzip trailer and record count detect incomplete archives. */
final class ResourcesDatabaseBackup {
  private static final String FORMAT = "k.LAB Resources database 1";
  private static final int MAX_RECORD_BYTES = 256 * 1024 * 1024;

  @FunctionalInterface interface Snapshot {
    void write(ResourceDatabase.SnapshotWriter writer) throws IOException;
  }

  private ResourcesDatabaseBackup() {}

  static void write(Path destination, SecretKey key, Snapshot source) throws IOException {
    var temporary = Files.createTempFile(destination.getParent(), ".resources-", ".tmp");
    try {
      try (var file = Files.newOutputStream(temporary);
           var output = new DataOutputStream(new GZIPOutputStream(
               ResourcesBackupEncryption.encrypt(file, key)))) {
        output.writeUTF(FORMAT);
        long[] count = {0};
        source.write((repository, payload) -> {
          if (payload.length > MAX_RECORD_BYTES) throw new IOException("Backup record is too large");
          output.writeUTF(repository);
          output.writeInt(payload.length);
          output.write(payload);
          count[0]++;
        });
        output.writeUTF("");
        output.writeLong(count[0]);
      }
      try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
        channel.force(true);
      }
      Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  static void read(Path archive, SecretKey key, ResourceDatabase.SnapshotWriter target) throws IOException {
    try (var file = Files.newInputStream(archive);
         var decrypted = ResourcesBackupEncryption.decrypt(file, key);
         var input = new DataInputStream(new GZIPInputStream(decrypted))) {
      if (!FORMAT.equals(input.readUTF())) throw new IOException("Unknown Resources backup format");
      long count = 0;
      for (String repository = input.readUTF(); !repository.isEmpty(); repository = input.readUTF()) {
        int size = input.readInt();
        if (size < 0 || size > MAX_RECORD_BYTES) throw new IOException("Invalid backup record length");
        var payload = input.readNBytes(size);
        if (payload.length != size) throw new IOException("Incomplete backup record");
        target.write(repository, payload);
        count++;
      }
      if (input.readLong() != count || input.read() != -1 || decrypted.read() != -1) {
        throw new IOException("Invalid Resources backup record count");
      }
    }
  }
}
