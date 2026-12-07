package org.integratedmodelling.klab.services.resources.persistence;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Encrypt bounded frames so restoring a large archive never buffers the whole ciphertext. */
final class ResourcesBackupEncryption {
  private static final int FRAME = 1024 * 1024;
  private static final int TAG = 16;
  private static final int FORMAT = 0x4b4c4201;
  private static final SecureRandom RANDOM = new SecureRandom();

  private ResourcesBackupEncryption() {}

  static OutputStream encrypt(OutputStream stream, SecretKey key) throws IOException {
    var output = new DataOutputStream(stream);
    output.writeInt(FORMAT);
    byte[] archive = new byte[16];
    RANDOM.nextBytes(archive);
    output.write(archive);
    return new OutputStream() {
      private final byte[] pending = new byte[FRAME];
      private int size;
      private long position;
      private boolean closed;

      @Override public void write(int value) throws IOException {
        pending[size++] = (byte) value;
        if (size == FRAME) frame();
      }

      @Override public void write(byte[] bytes, int offset, int length) throws IOException {
        while (length > 0) {
          int take = Math.min(length, FRAME - size);
          System.arraycopy(bytes, offset, pending, size, take);
          size += take;
          offset += take;
          length -= take;
          if (size == FRAME) frame();
        }
      }

      private void frame() throws IOException {
        byte[] iv = new byte[12];
        RANDOM.nextBytes(iv);
        output.writeInt(size);
        output.write(iv);
        output.write(crypt(Cipher.ENCRYPT_MODE, key, archive, iv, position++, size, pending, size));
        size = 0;
      }

      @Override public void close() throws IOException {
        if (closed) return;
        closed = true;
        try {
          if (size > 0) frame();
          frame();
        } finally {
          Arrays.fill(pending, (byte) 0);
          output.close();
        }
      }
    };
  }

  static InputStream decrypt(InputStream stream, SecretKey key) throws IOException {
    var input = new DataInputStream(stream);
    if (input.readInt() != FORMAT) throw new IOException("Unknown encrypted backup format");
    var archive = input.readNBytes(16);
    if (archive.length != 16) throw new IOException("Incomplete backup header");
    return new InputStream() {
      private byte[] frame = new byte[0];
      private int offset;
      private long position;
      private boolean ended;

      private boolean availableFrame() throws IOException {
        if (offset < frame.length) return true;
        if (ended) return false;
        int size = input.readInt();
        if (size < 0 || size > FRAME) throw new IOException("Invalid encrypted backup frame");
        var iv = input.readNBytes(12);
        var ciphertext = input.readNBytes(size + TAG);
        if (iv.length != 12 || ciphertext.length != size + TAG) throw new IOException("Incomplete backup");
        Arrays.fill(frame, (byte) 0);
        frame = crypt(Cipher.DECRYPT_MODE, key, archive, iv, position++, size, ciphertext, ciphertext.length);
        offset = 0;
        ended = size == 0;
        if (ended && input.read() != -1) throw new IOException("Unexpected backup data after final frame");
        return !ended;
      }

      @Override public int read() throws IOException {
        return availableFrame() ? Byte.toUnsignedInt(frame[offset++]) : -1;
      }

      @Override public int read(byte[] bytes, int start, int length) throws IOException {
        if (length == 0) return 0;
        if (!availableFrame()) return -1;
        int take = Math.min(frame.length - offset, length);
        System.arraycopy(frame, offset, bytes, start, take);
        offset += take;
        return take;
      }

      @Override public void close() throws IOException {
        Arrays.fill(frame, (byte) 0);
        input.close();
      }
    };
  }

  private static byte[] crypt(int mode, SecretKey key, byte[] archive, byte[] iv, long position, int size,
                              byte[] bytes, int length) throws IOException {
    try {
      var cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(mode, key, new GCMParameterSpec(8 * TAG, iv));
      cipher.updateAAD(archive);
      cipher.updateAAD(ByteBuffer.allocate(16).putInt(FORMAT).putLong(position).putInt(size).array());
      return cipher.doFinal(bytes, 0, length);
    } catch (GeneralSecurityException e) {
      throw new IOException("Backup encryption or authentication failed", e);
    }
  }
}
