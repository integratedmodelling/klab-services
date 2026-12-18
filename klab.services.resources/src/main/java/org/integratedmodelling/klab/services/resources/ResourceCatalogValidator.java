package org.integratedmodelling.klab.services.resources;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.function.Predicate;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;

/** Descriptor checks for catalog editing and publication, matching the IDE editor. */
public final class ResourceCatalogValidator {

  public static final String CONTACT = "dc:contact";
  public static final String LICENSE_ID = "dc:license";
  public static final String LICENSE_TEXT = "im:license-text";
  public static final String LICENSE_URL = "im:license-url";
  public static final String CUSTOM_LICENSE = "custom";
  public static final String USAGE = "im:usage";
  private static final Pattern URN_TOKEN = Pattern.compile("[^\\s:#@]+");
  private static final Pattern IDENTIFIER = Pattern.compile("[a-z0-9][a-z0-9._-]*");

  public enum Section {
    OVERVIEW,
    GEOMETRY,
    INTERFACE,
    PARAMETERS,
    METADATA,
    LICENSE,
    FILES
  }

  public record Issue(Section section, String field, String message) {}

  private ResourceCatalogValidator() {}

  public static boolean validForEditor(Resource resource, String serviceName, Adapter adapter) {
    return adapter != null && validate(resource, serviceName, adapter.getParameters(), file -> true).isEmpty();
  }


  static List<Issue> validate(
      Resource resource, String expectedServiceName, List<Adapter.Parameter> adapterParameters,
      Predicate<File> retainedFile) {
    List<Issue> issues = new ArrayList<>();
    if (resource == null) {
      issues.add(new Issue(Section.OVERVIEW, "resource", "No resource is loaded"));
      return issues;
    }

    validateUrn(resource.getUrn(), expectedServiceName, issues);
    required(resource.getAdapterType(), Section.OVERVIEW, "adapter", "Choose an adapter", issues);
    if (resource.getVersion() == null) {
      issues.add(new Issue(Section.OVERVIEW, "version", "Specify a semantic version"));
    }
    if (resource.getType() == null) {
      issues.add(new Issue(Section.OVERVIEW, "type", "Specify the produced data type"));
    }
    Geometry geometry = resource.getGeometry();
    if (geometry == null || geometry.encode().isBlank() || "X".equals(geometry.encode())) {
      issues.add(new Issue(Section.GEOMETRY, "geometry", "Specify a usable geometry"));
    } else {
      try {
        org.integratedmodelling.common.knowledge.ResourceGeometry.validate(geometry);
      } catch (RuntimeException invalid) {
        issues.add(new Issue(Section.GEOMETRY, "geometry", invalid.getMessage()));
      }
    }

    validateAttributes(resource.getAttributes(), "attributes", "attribute", issues);
    validateAttributes(resource.getInputs(), "inputs", "input", issues);
    validateAttributes(resource.getOutputs(), "outputs", "output", issues);
    validateParameters(resource, adapterParameters, issues);
    validateMetadata(resource.getMetadata(), issues);
    validateFiles(resource.getLocalFiles(), retainedFile, issues);
    return issues;
  }

  private static void validateUrn(String urn, String serviceId, List<Issue> issues) {
    required(urn, Section.OVERVIEW, "urn", "Specify the resource URN", issues);
    if (urn == null || urn.isBlank()) return;
    String base = urn.startsWith("urn:klab:") ? urn.substring("urn:klab:".length()) : urn;
    base = base.split("#", 2)[0].split("@", 2)[0];
    String[] parts = base.split(":", -1);
    if (parts.length != 4) {
      issues.add(
          new Issue(
              Section.OVERVIEW,
              "urn",
              "Use service:originator:namespace:resource-id"));
      return;
    }
    for (int i = 0; i < parts.length; i++) {
      if (!URN_TOKEN.matcher(parts[i]).matches()) {
        issues.add(
            new Issue(
                Section.OVERVIEW,
                "urn",
                "URN fields cannot be empty or contain whitespace, ':', '#' or '@'"));
        break;
      }
    }
    if (serviceId != null && !serviceId.isBlank() && !serviceId.equals(parts[0])) {
      issues.add(
          new Issue(
              Section.OVERVIEW,
              "urn",
              "The first URN field must be the hosting service ID '" + serviceId + "'"));
    }
  }

  private static void validateAttributes(
      Collection<Resource.Attribute> attributes, String field, String kind, List<Issue> issues) {
    if (attributes == null) return;
    Set<String> names = new HashSet<>();
    int row = 0;
    for (Resource.Attribute attribute : attributes) {
      String target = field + "." + row++;
      if (attribute == null || attribute.getName() == null || attribute.getName().isBlank()) {
        issues.add(new Issue(Section.INTERFACE, target + ".name", "Every " + kind + " needs a name"));
        continue;
      }
      String normalized = attribute.getName().toLowerCase(Locale.ROOT);
      if (!IDENTIFIER.matcher(normalized).matches()) {
        issues.add(
            new Issue(
                Section.INTERFACE,
                target + ".name",
                "'" + attribute.getName() + "' is not a valid identifier"));
      }
      if (!names.add(normalized)) {
        issues.add(
            new Issue(
                Section.INTERFACE, target + ".name", "Duplicate " + kind + " name '" + attribute.getName() + "'"));
      }
      if (attribute.getType() == null) {
        issues.add(
            new Issue(
                Section.INTERFACE, target + ".type", "Choose a data type for '" + attribute.getName() + "'"));
      }
      if (attribute.isKey() && attribute.isOptional()) {
        issues.add(
            new Issue(
                Section.INTERFACE,
                target + ".optional",
                "Key '" + attribute.getName() + "' cannot be optional"));
      }
    }
  }

  private static void validateParameters(
      Resource resource, List<Adapter.Parameter> parameters, List<Issue> issues) {
    if (parameters == null) return;
    for (Adapter.Parameter parameter : parameters) {
      if (parameter == null || parameter.isOptional()) continue;
      Object value = resource.getParameters().get(parameter.getName());
      if (value == null || value.toString().isBlank()) {
        issues.add(
            new Issue(
                Section.PARAMETERS,
                parameter.getName(),
                "Required adapter parameter '" + parameter.getName() + "' is missing"));
      }
    }
  }

  private static void validateMetadata(Metadata metadata, List<Issue> issues) {
    if (metadata == null) {
      issues.add(new Issue(Section.METADATA, "extraMetadata", "Metadata are missing"));
      return;
    }
    required(metadata.get(Metadata.DC_LABEL), Section.METADATA, "label", "Add a label", issues);
    required(
        metadata.get(Metadata.DC_ORIGINATOR),
        Section.METADATA,
        "originator",
        "Add the data originator",
        issues);
    required(
        metadata.get(CONTACT),
        Section.METADATA,
        "contact",
        "Add a reference contact",
        issues);
    required(
        metadata.get(Metadata.DC_DESCRIPTION),
        Section.METADATA,
        "description",
        "Add a description",
        issues);
    Object license = metadata.get(LICENSE_ID);
    if (missing(license) && !hasLicenseDetails(metadata)) {
      issues.add(new Issue(Section.LICENSE, "license", "Choose a license"));
    } else if (license instanceof String id && CUSTOM_LICENSE.equals(id.strip()) && !hasLicenseDetails(metadata)) {
      issues.add(new Issue(
          Section.LICENSE, "licenseText", "Provide a URL or text for the custom license"));
    }
    required(
        metadata.get(USAGE),
        Section.LICENSE,
        "usage",
        "State whether usage is open or restricted",
        issues);
  }

  public static boolean hasLicenseDetails(Map<String, ?> metadata) {
    return !missing(metadata.get(LICENSE_URL)) || !missing(metadata.get(LICENSE_TEXT));
  }

  private static void validateFiles(Collection<File> files, Predicate<File> retainedFile, List<Issue> issues) {
    if (files == null) return;
    int index = 0;
    for (File file : files) {
      String target = "files." + index++;
      if (retainedFile.test(file) && (file == null || !file.isFile() || !file.canRead())) {
        issues.add(
            new Issue(
                Section.FILES,
                target,
                "A local resource file is missing or unreadable: " + (file == null ? "unnamed file" : file.getName())));
      }
    }
  }

  private static void required(
      Object value, Section section, String field, String message, List<Issue> issues) {
    if (missing(value)) {
      issues.add(new Issue(section, field, message));
    }
  }

  private static boolean missing(Object value) {
    return value == null || value.toString().isBlank();
  }
}
