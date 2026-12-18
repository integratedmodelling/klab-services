package org.integratedmodelling.klab.services.resources.library;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;

/** License defaults shared with the Resources web editor. */
public final class ResourceLicensePresets {
  private static final String RESOURCE = "/resource-license-presets.json";
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Pattern NAME_SEPARATORS = Pattern.compile("[\\s-]+");
  private static final Pattern TAG = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,79}");
  private static final List<Preset> BUILT_INS = loadBuiltIns();

  public record Preset(String value, String label, String url, String usage) {}

  private record Index(List<Preset> entries, Map<String, Preset> byName, Map<String, Preset> byUrl) {}

  private final Path file;
  private Index index;

  public ResourceLicensePresets(Path file) {
    this.file = file;
  }

  public List<Preset> entries() {
    return index().entries();
  }

  Preset findByName(String license) {
    return index().byName().get(normalizeName(license));
  }

  Preset findByUrl(String url) {
    return index().byUrl().get(normalizeUrl(url));
  }

  public synchronized Preset add(Preset requested) {
    var preset = validated(requested);
    var current = index();
    var existing = current.byName().get(normalizeName(preset.value()));
    if (preset.equals(existing)) return existing;
    if (existing != null || current.byName().containsKey(normalizeName(preset.label()))
        || current.byUrl().containsKey(normalizeUrl(preset.url()))) {
      throw new ConcurrentModificationException("The license tag, label or URL is already in the catalog");
    }

    var entries = new ArrayList<>(current.entries());
    entries.add(preset);
    var updated = index(entries);
    persist(entries.subList(BUILT_INS.size(), entries.size()));
    index = updated;
    return preset;
  }

  private synchronized Index index() {
    if (index != null) return index;
    var entries = new ArrayList<>(BUILT_INS);
    try (var input = Files.newInputStream(file)) {
      entries.addAll(List.of(JSON.readValue(input, Preset[].class)));
    } catch (java.nio.file.NoSuchFileException absent) {
      // The service has no added licenses yet.
    } catch (IOException e) {
      throw new UncheckedIOException("Could not read the Resources license catalog", e);
    }
    return index = index(entries);
  }

  private void persist(List<Preset> added) {
    try {
      Files.createDirectories(file.getParent());
      var temporary = Files.createTempFile(file.getParent(), "licenses-", ".json");
      try {
        JSON.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), added);
        Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } finally {
        Files.deleteIfExists(temporary);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Could not save the Resources license catalog", e);
    }
  }

  private static Index index(List<Preset> entries) {
    var byName = new HashMap<String, Preset>();
    var byUrl = new HashMap<String, Preset>();
    for (var preset : entries) {
      byName.put(normalizeName(preset.value()), preset);
      byName.put(normalizeName(preset.label()), preset);
      byUrl.put(normalizeUrl(preset.url()), preset);
    }
    return new Index(List.copyOf(entries), Map.copyOf(byName), Map.copyOf(byUrl));
  }

  private static List<Preset> loadBuiltIns() {
    try (var input = ResourceLicensePresets.class.getResourceAsStream(RESOURCE)) {
      if (input == null) {
        throw new IllegalStateException("Missing resource license presets: " + RESOURCE);
      }
      return List.of(JSON.readValue(input, Preset[].class));
    } catch (IOException e) {
      throw new IllegalStateException("Could not read resource license presets", e);
    }
  }

  private static Preset validated(Preset requested) {
    if (requested == null) throw new KlabIllegalArgumentException("Enter the license details");
    String tag = trimmed(requested.value());
    String label = trimmed(requested.label());
    String url = trimmed(requested.url());
    String usage = trimmed(requested.usage());
    if (!TAG.matcher(tag).matches() || tag.equalsIgnoreCase("custom")) {
      throw new KlabIllegalArgumentException("Use an unused license tag with letters, digits, dots, underscores or hyphens");
    }
    if (label.isBlank() || label.length() > 160 || label.equalsIgnoreCase("Custom license")) {
      throw new KlabIllegalArgumentException("Enter a license label of at most 160 characters");
    }
    try {
      var uri = URI.create(url);
      if (url.length() > 2048 || uri.getHost() == null || uri.getUserInfo() != null
          || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
        throw new IllegalArgumentException();
      }
    } catch (IllegalArgumentException e) {
      throw new KlabIllegalArgumentException("Enter a valid HTTP or HTTPS license URL");
    }
    if (!"open".equals(usage) && !"restricted".equals(usage)) {
      throw new KlabIllegalArgumentException("Choose Open or Restricted usage");
    }
    return new Preset(tag, label, url, usage);
  }

  private static String trimmed(String value) {
    return value == null ? "" : value.strip();
  }

  private static String normalizeName(String name) {
    return NAME_SEPARATORS.matcher(name.strip().toLowerCase(Locale.ROOT)).replaceAll("-");
  }

  private static String normalizeUrl(String url) {
    String trimmed = url.strip();
    return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
  }
}
