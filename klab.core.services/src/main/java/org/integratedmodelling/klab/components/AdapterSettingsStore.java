package org.integratedmodelling.klab.components;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.services.resources.adapters.ResourceAdapter;

/** Host-local configuration for resource adapter providers. */
public final class AdapterSettingsStore {

  public record Field(
      String name, String description, Artifact.Type type, String value) {}

  public record Entry(String id, String component, String adapter, String version, List<Field> fields) {}

  private final Path file;
  private Properties saved;

  AdapterSettingsStore(Path file) {
    this.file = file;
  }

  static String id(String component, String componentVersion, String adapter, String version) {
    return component.length() + ":" + component + ":" + adapter + ":" + componentVersion + ":" + version;
  }

  synchronized Map<String, Object> bind(String id, List<ResourceAdapter.Setting> settings) {
    if (settings.isEmpty()) return Map.of();
    load();
    var values = new LinkedHashMap<String, Object>();
    for (var setting : settings) {
      if (setting.name().isBlank() || values.containsKey(setting.name())) {
        throw new IllegalArgumentException("Empty or duplicate adapter setting name in " + id);
      }
      var value = parse(setting, setting.value());
      var configured = saved.getProperty(key(id, setting.name()));
      if (configured != null) {
        try {
          value = parse(setting, configured);
        } catch (IllegalArgumentException e) {
          Logging.INSTANCE.warn("Using the default for adapter " + id + ": " + e.getMessage());
        }
      }
      values.put(setting.name(), value);
    }
    return Collections.unmodifiableMap(values);
  }

  synchronized Map<String, Object> save(
      String id, List<ResourceAdapter.Setting> settings, Map<String, String> values,
      Map<String, Object> active) {
    var updated = new Properties();
    updated.putAll(saved);
    var next = new LinkedHashMap<>(active);
    for (var setting : settings) {
      if (values.containsKey(setting.name())) {
        var value = parse(setting, values.get(setting.name()));
        updated.setProperty(key(id, setting.name()), value.toString());
        next.put(setting.name(), value);
      }
    }
    if (values.isEmpty() || values.keySet().stream()
        .anyMatch(name -> settings.stream().noneMatch(setting -> setting.name().equals(name)))) {
      throw new IllegalArgumentException("Supply values for declared adapter settings");
    }
    if (saved.equals(updated)) return active;
    try {
      Files.createDirectories(file.getParent());
      var temporary = Files.createTempFile(file.getParent(), "adapter-settings-", ".tmp");
      try {
        try (var writer = Files.newBufferedWriter(temporary)) {
          updated.store(writer, "k.LAB adapter settings");
        }
        Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } finally {
        Files.deleteIfExists(temporary);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot save adapter settings", e);
    }
    saved = updated;
    return Collections.unmodifiableMap(next);
  }

  private void load() {
    if (saved != null) return;
    var properties = new Properties();
    if (file != null) {
      try (var reader = Files.newBufferedReader(file)) {
        properties.load(reader);
      } catch (NoSuchFileException absent) {
        // A new host starts with the declared defaults.
      } catch (IOException e) {
        throw new UncheckedIOException("Cannot read adapter settings", e);
      }
    }
    saved = properties;
  }

  private static String key(String id, String name) {
    return id.length() + ":" + id + ":" + name;
  }

  private static Object parse(ResourceAdapter.Setting setting, String value) {
    if (value != null) {
      switch (setting.type()) {
        case TEXT:
          return value;
        case BOOLEAN:
          if ("true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value)) {
            return Boolean.valueOf(value);
          }
          break;
        case NUMBER:
          try {
            return new BigDecimal(value.strip());
          } catch (NumberFormatException ignored) {
            break;
          }
        default:
          throw new IllegalArgumentException(
              "Unsupported type " + setting.type() + " for adapter setting " + setting.name());
      }
    }
    throw new IllegalArgumentException("Expected " + setting.type() + " for " + setting.name());
  }
}
