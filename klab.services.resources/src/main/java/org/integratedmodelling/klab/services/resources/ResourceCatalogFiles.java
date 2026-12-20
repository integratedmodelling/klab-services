package org.integratedmodelling.klab.services.resources;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.runtime.libraries.DataflowAdapter;

/** Stage ancillary files with the descriptor edit and retain paths referenced by older versions. */
final class ResourceCatalogFiles implements AutoCloseable {
  private static final Pattern RESERVED = Pattern.compile("[<>:\"/\\\\|?*\\p{Cntrl}]");
  private static final Pattern DEVICE_NAME =
      Pattern.compile("(?i)(?:CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])(?:\\..*)?");
  private final List<Path> created = new ArrayList<>();
  private boolean committed;

  /** Reserve one managed file per version. Never overwrite an earlier version's program. */
  void dataflow(ResourceImpl descriptor, Resource previous, String source, Path directory)
      throws IOException {
    String filename = "reconstruction.obs";
    var retained = new ArrayList<Integer>();
    var files = descriptor.getLocalFiles();
    for (int i = 0; i < files.size(); i++) {
      if (!filename.equalsIgnoreCase(files.get(i).getName())) retained.add(i);
    }
    if (previous != null && source.equals(previous.getParameters().get(DataflowAdapter.SOURCE))) {
      for (var file : previous.getLocalFiles()) {
        if (filename.equals(file.getName()) && file.toPath().startsWith(directory) && file.isFile()) {
          apply(descriptor, retained, List.of(), directory);
          descriptor.getLocalFiles().add(file);
          return;
        }
      }
    }
    apply(descriptor, retained, List.of(new ResourceCatalog.Upload(filename,
        () -> new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)))), directory);
  }

  void apply(ResourceImpl resource, List<Integer> retained, List<ResourceCatalog.Upload> uploads, Path directory)
      throws IOException {
    var originals = resource.getLocalFiles();
    var files = new ArrayList<File>();
    if (retained == null) {
      files.addAll(originals);
    } else {
      var seen = new HashSet<Integer>();
      for (Integer index : retained) {
        if (index == null || index < 0 || index >= originals.size() || !seen.add(index)) {
          throw new KlabIllegalArgumentException("Invalid associated file selection");
        }
        files.add(originals.get(index));
      }
    }
    if (!uploads.isEmpty()) {
      var batch = Files.createTempDirectory(directory, "upload-");
      created.add(batch);
      for (var upload : uploads) {
        var name = upload.filename();
        if (name == null || name.isBlank() || name.length() > 180 || name.endsWith(".") || name.endsWith(" ")
            || RESERVED.matcher(name).find() || DEVICE_NAME.matcher(name).matches()) {
          throw new KlabIllegalArgumentException("Use a portable file name without path separators or reserved characters");
        }
        var entry = Files.createDirectory(batch.resolve(Integer.toString(files.size())));
        created.add(entry);
        var path = entry.resolve(name);
        created.add(path);
        try (var source = upload.content().open()) {
          Files.copy(source, path);
        }
        files.add(path.toFile());
      }
    }
    resource.setLocalFiles(files);
  }

  void commit() { committed = true; }

  @Override
  public void close() {
    if (committed) return;
    for (var path : created.reversed()) {
      try {
        Files.deleteIfExists(path);
      } catch (IOException failure) {
        Logging.INSTANCE.warn("Could not clean a staged resource attachment", failure);
      }
    }
  }
}
