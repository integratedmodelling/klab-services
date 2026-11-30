package org.integratedmodelling.klab.runtime.storage;

import java.io.*;
import java.util.*;


/** Fixed fanout, content-addressed index. Sealing and seeking both use O(tree height) pages. */
final class RevisionIndex {
  private static final int FANOUT = 128, DIGEST = 32;
  private final RevisionObjects objects;
  private final List<ByteArrayOutputStream> levels = new ArrayList<>();
  private long count;

  RevisionIndex(RevisionObjects objects) { this.objects = objects; }

  void add(String hash) throws IOException {
    append(0, hash);
    count = Math.incrementExact(count);
  }

  private void append(int level, String hash) throws IOException {
    if (level == levels.size()) levels.add(new ByteArrayOutputStream(FANOUT * DIGEST));
    var buffer = levels.get(level);
    buffer.writeBytes(HexFormat.of().parseHex(RevisionObjects.checkKey(hash)));
    if (buffer.size() == FANOUT * DIGEST) flush(level);
  }

  private void flush(int level) throws IOException {
    var buffer = levels.get(level);
    String page = objects.put(buffer.toByteArray());
    buffer.reset();
    append(level + 1, page);
  }

  String finish() throws IOException {
    if (count == 0) return "";
    for (int level = 0; level < height(count); level++)
      if (levels.get(level).size() != 0) flush(level);
    byte[] top = levels.get(height(count)).toByteArray();
    if (top.length != DIGEST) throw new IllegalStateException("Incomplete revision index");
    return HexFormat.of().formatHex(top);
  }

  private static int height(long count) {
    int height = 0;
    while (count > 1) {
      count = 1 + (count - 1) / FANOUT;
      height++;
    }
    return height;
  }

  static final class Cursor {
    private final RevisionObjects objects;
    private final String root;
    private final long count;
    private final byte[][] pages;
    private final String[] keys;

    Cursor(RevisionObjects objects, String root, long count) {
      this.objects = objects;
      this.root = root;
      this.count = count;
      pages = new byte[height(count)][];
      keys = new String[pages.length];
    }

    String at(long index) throws IOException {
      Objects.checkIndex(index, count);
      String key = root;
      for (int level = pages.length - 1; level >= 0; level--) {
        if (!key.equals(keys[level])) {
          byte[] page = objects.get(key);
          long pageNumber = (index >>> (7 * level)) / FANOUT;
          long entries = 1 + ((count - 1) >>> (7 * level));
          int expected = (int) Math.min(FANOUT, entries - pageNumber * FANOUT);
          if (page.length != expected * DIGEST) throw new IOException("Invalid revision index " + key);
          pages[level] = page;
          keys[level] = key;
        }
        int slot = (int) ((index >>> (7 * level)) & (FANOUT - 1));
        key = HexFormat.of().formatHex(pages[level], slot * DIGEST, (slot + 1) * DIGEST);
      }
      return key;
    }
  }
}
