package org.integratedmodelling.common.authentication;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import org.integratedmodelling.klab.api.authentication.KlabCertificate;

/** Stores one explicitly imported certificate per username in the local configuration. */
public final class CertificateCatalog {
  private final Path directory;
  private final Path active;

  public CertificateCatalog(Path configurationDirectory) {
    this.directory = configurationDirectory.resolve("certificates");
    this.active = configurationDirectory.resolve("klab.cert");
  }

  public Map<String, Path> entries() throws IOException {
    var entries = new TreeMap<String, Path>();
    var activeUsername = storedUsername(active);
    if (activeUsername != null) entries.put(activeUsername, active);

    if (Files.isDirectory(directory)) {
      try (var files = Files.newDirectoryStream(directory, "klab.cert-*")) {
        for (var file : files) {
          var username = storedUsername(file);
          if (username != null && file.equals(pathFor(username))) entries.put(username, file);
        }
      }
    }
    return entries;
  }

  public String importCertificate(Path source) throws IOException {
    if (!CertificateInstallation.accepts(source)) {
      throw new IllegalArgumentException("Drop one readable file named klab.cert or starting with klab.cert");
    }
    return save(source, true);
  }

  public void retainActiveCertificate() throws IOException {
    var username = storedUsername(active);
    if (username != null && !Files.exists(pathFor(username))) save(active, false);
  }

  private String save(Path source, boolean requireValid) throws IOException {
    Files.createDirectories(directory);
    var staged = Files.createTempFile(directory, ".klab-certificate-", ".tmp");
    try {
      Files.copy(source, staged, StandardCopyOption.REPLACE_EXISTING);
      var certificate = KlabCertificateImpl.createFromFile(staged.toFile());
      var username = declaredUsername(certificate, requireValid);
      if (username == null) {
        throw new IllegalArgumentException("The file is not a valid k.LAB engine certificate with a username");
      }
      CertificateInstallation.replace(staged, pathFor(username));
      return username;
    } finally {
      Files.deleteIfExists(staged);
    }
  }

  private Path pathFor(String username) {
    try {
      var digest = MessageDigest.getInstance("SHA-256")
          .digest(username.getBytes(StandardCharsets.UTF_8));
      return directory.resolve("klab.cert-" + HexFormat.of().formatHex(digest));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String storedUsername(Path path) {
    if (!Files.isRegularFile(path)) return null;
    return declaredUsername(KlabCertificateImpl.createFromFile(path.toFile()), false);
  }

  private static String declaredUsername(KlabCertificate certificate, boolean requireValid) {
    try {
      // Load the properties and keep expired accounts visible for certificate renewal.
      if (!certificate.isValid() && requireValid) return null;
      var username = certificate.getProperty(KlabCertificate.KEY_USERNAME);
      var payload = certificate.getProperty(KlabCertificate.KEY_CERTIFICATE);
      return certificate.getType() == KlabCertificate.Type.ENGINE
              && username != null && !username.isBlank() && payload != null && !payload.isBlank()
          ? username : null;
    } catch (RuntimeException invalid) {
      return null;
    }
  }
}
