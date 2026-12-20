package org.integratedmodelling.klab.services.resources.library;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.geometry.impl.GeometryImpl;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.adapters.Importer;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.extension.Library;
import org.integratedmodelling.klab.runtime.libraries.DataflowAdapter;
import org.integratedmodelling.klab.services.resources.ResourceCatalogValidator;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;

@Library(
    name = "resources",
    description = "Import and export of k.LAB resources",
    version = Version.CURRENT)
public class ResourcesLibrary {

  @Importer(
      schema = "dataflow",
      knowledgeClass = KlabAsset.KnowledgeClass.RESOURCE,
      description = "Import an observation-language replay dataflow as a resource",
      mediaType = "text/plain",
      fileExtensions = "obs")
  public static ResourceSet importDataflow(
      File file, ServiceCall call, ResourcesProvider service, UserScope scope) {
    try {
      var urn = call.getParameters().get("URN", String.class);
      var resource = DataflowAdapter.fromSource(
          urn == null ? Urn.UNDEFINED_URN : urn, Files.readString(file.toPath()));
      ((ResourceImpl) resource).setServiceId(service.serviceId());
      return service.ingestResource(resource, scope);
    } catch (IOException | IllegalArgumentException invalid) {
      return ResourceSet.empty(Notification.error("Cannot import dataflow: " + invalid.getMessage()));
    }
  }

  @Importer(
      schema = "legacy.files",
      knowledgeClass = KlabAsset.KnowledgeClass.RESOURCE,
      description =
          "Register a new resource by importing a legacy json manifest, possibly within a zip file with additional content",
      mediaType = "application/json",
      fileExtensions = {"json", "zip"})
  public static ResourceSet importLegacyResource(
      File archive, ResourcesProvider service, UserScope scope) {
    try {
      return loadLegacyResource(archive, service, scope, null);
    } catch (RuntimeException failure) {
      return ResourceSet.empty(
          Notification.error("Legacy resource ingestion failed: " + failure.getMessage()));
    }
  }

  //  @Importer(
  //      schema = "legacy.zip",
  //      knowledgeClass = KlabAsset.KnowledgeClass.PROJECT,
  //      description = "Register a new resource by importing a zip file with legacy content",
  //      mediaType = "application/zip",
  //      fileExtensions = {"zip"})
  //  public static ResourceSet importLegacyResourceZip(
  //      File archive, ResourcesProvider service, UserScope scope) {
  //    return ResourceSet.empty(Notification.error("Legacy resource ingestion: please implement
  // me"));
  //  }
  //
  //  @Importer(
  //      schema = "json",
  //      knowledgeClass = KlabAsset.KnowledgeClass.PROJECT,
  //      description =
  //          "Register a new resource without content by importing a compliant json manifest",
  //      mediaType = "application/json",
  //      fileExtensions = {"json"})
  //  public static ResourceSet importResourceJson(
  //      File archive, ResourcesProvider service, UserScope scope) {
  //    return ResourceSet.empty(Notification.error("Resource ingestion: please implement me"));
  //  }
  //
  //  @Importer(
  //      schema = "zip",
  //      knowledgeClass = KlabAsset.KnowledgeClass.PROJECT,
  //      description =
  //          "Register a new resource by importing a zip file with full content, including the json
  // manifest",
  //      mediaType = "application/zip",
  //      fileExtensions = {"zip"})
  //  public static ResourceSet importResourceZip(
  //      File archive, ResourcesProvider service, UserScope scope) {
  //    return ResourceSet.empty(Notification.error("Resource ingestion: please implement me"));
  //  }

  private static ResourceSet loadLegacyResource(
      File contents, ResourcesProvider service, UserScope scope, File dataContentDirectory) {

    /*
    File may be a json file, in which case we read it directly, or a zip containing the manifest plus
    additional content.
     */
    Map<String, Object> definition = null;
    if (contents.getName().endsWith(".json")) {
      definition = Utils.Json.load(contents, Map.class);
    } else if (contents.getName().endsWith(".zip")) {
      // TODO unpack in temporary dir, load catalog which must exist
      return ResourceSet.empty(
          Notification.error(
              "Legacy resource ingestion: multi-file import is still unimplemented"));
    } else {
      return ResourceSet.empty(
          Notification.error(
              "Legacy resource ingestion: submitted resource data are not a supported file type (currently json or zip)"));
    }
    if (definition == null) {
      return ResourceSet.empty(Notification.error("Legacy resource ingestion: cannot read JSON definition"));
    }
    for (var field : new String[] {"urn", "type", "geometry", "adapterType", "version"}) {
      var value = definition.get(field);
      if (value == null || value.toString().isBlank()) {
        return ResourceSet.empty(
            Notification.error("Legacy resource ingestion: missing or empty " + field
                + " in resource " + definition.get("urn")));
      }
    }
    String adapter = definition.get("adapterType").toString();
    var parameters = new LinkedHashMap<String, Object>();
    if (definition.get("parameters") instanceof Map<?, ?> legacyParameters) {
      legacyParameters.forEach((key, value) -> parameters.put(key.toString(), value));
    }
    adapter = LegacyGeospatialParameters.adapt(adapter, parameters);

    var builder =
        Resource.builder(definition.get("urn").toString())
            .withServiceId(service.serviceId())
            // the URN will likely change upon storage
            .withMetadata(Metadata.IM_ORIGINAL_URN, definition.get("urn").toString())
            .withAdapterType(adapter)
            .withType(Artifact.Type.valueOf(definition.get("type").toString()));

    if (definition.containsKey("localName")) {
      builder.withLocalName(definition.get("localName").toString());
    }
    var geometry = Geometry.create(definition.get("geometry").toString());
    if (geometry != null) {
      builder.withGeometry(geometry);
      var space = geometry.dimension(Geometry.Dimension.Type.SPACE);
      if (space != null
          && space.getParameters().containsKey(GeometryImpl.PARAMETER_SPACE_BOUNDINGBOX)) {
        /** TODO add {@link Metadata#DC_COVERAGE_SPATIAL} */
      }
      var time = geometry.dimension(Geometry.Dimension.Type.TIME);
      if (time != null && time.getParameters().containsKey(GeometryImpl.PARAMETER_TIME_START)) {
        /** TODO add {@link Metadata#DC_COVERAGE_TEMPORAL} */
      }

    } else {
      return ResourceSet.empty(
          Notification.error("Could not load geometry for resource " + definition.get("urn")));
    }

    if (definition.get("metadata") instanceof Map<?, ?> legacy) {
      var metadata = new LinkedHashMap<String, Object>();
      legacy.forEach((key, value) -> metadata.put(key.toString(), value));
      fillMetadata(metadata, Metadata.DC_LABEL, Metadata.DC_TITLE, Metadata.DC_NAME);
      fillMetadata(metadata, Metadata.DC_DESCRIPTION, Metadata.DC_COMMENT, Metadata.DC_DESCRIPTION_ABSTRACT);
      fillMetadata(metadata, Metadata.DC_SOURCE, Metadata.DC_URL);
      fillMetadata(metadata, Metadata.IM_KEYWORDS, Metadata.DC_SUBJECT);
      mirrorMetadata(metadata, Metadata.DC_CREATOR, Metadata.DC_ORIGINATOR);
      mirrorMetadata(metadata, ResourceCatalogValidator.CONTACT, Metadata.DC_PUBLISHER);
      Object license = metadata.get(ResourceCatalogValidator.LICENSE_ID);
      if (license == null || license.toString().isBlank()) {
        inferLicense(metadata, service);
      } else if (license instanceof String name) {
        fillPresetLicense(metadata, name, service);
      }
      metadata.forEach(builder::withMetadata);
    }

    parameters.forEach(builder::withParameter);
    if (definition.get("resourceTimestamp") instanceof Number timestamp) {
      builder.withResourceTimestamp(timestamp.longValue());
    }
    if (definition.get("version") instanceof String version) {
      builder.withResourceVersion(Version.create(version));
    }
    if (definition.containsKey("notifications")) {}
    if (definition.containsKey("spatialExtent")) {}
    if (definition.containsKey("attributes")) {}
    if (definition.containsKey("inputs")) {}
    if (definition.containsKey("outputs")) {}
    if (definition.containsKey("exportFormats")) {}
    if (dataContentDirectory == null
        && definition.get("localPaths") instanceof Collection<?> localPaths
        && localPaths.size() > 1) {
      builder.withNotifications(
          Notification.warning(
              "Legacy resource ingested as metadata only has non-empty local data"));
    }
    // ignore local paths, we submit whole zips if there are local data
    // ignore history for now. We will treat that differently in 1.0

    // Preserve the actual source identity even if the manifest metadata contains an older origin.
    builder.withMetadata(Metadata.IM_ORIGINAL_URN, definition.get("urn").toString());
    return service.ingestLegacyResource(builder.build(), scope);
  }

  private static void inferLicense(Map<String, Object> metadata, ResourcesProvider service) {
    mirrorMetadata(metadata, Metadata.DC_RIGHTS, ResourceCatalogValidator.LICENSE_URL);
    Object url = metadata.get(ResourceCatalogValidator.LICENSE_URL);
    var preset = url instanceof String link && !link.isBlank()
        ? service.resourceLicensePresets().findByUrl(link)
        : null;
    if (preset != null) {
      metadata.put(ResourceCatalogValidator.LICENSE_ID, preset.value());
      if (missingMetadata(metadata.get(ResourceCatalogValidator.USAGE))) {
        metadata.put(ResourceCatalogValidator.USAGE, preset.usage());
      }
    } else if (ResourceCatalogValidator.hasLicenseDetails(metadata)) {
      metadata.put(ResourceCatalogValidator.LICENSE_ID, ResourceCatalogValidator.CUSTOM_LICENSE);
    }
  }

  private static void fillPresetLicense(
      Map<String, Object> metadata, String license, ResourcesProvider service) {
    boolean needsUrl = missingMetadata(metadata.get(ResourceCatalogValidator.LICENSE_URL));
    boolean needsUsage = missingMetadata(metadata.get(ResourceCatalogValidator.USAGE));
    if (!needsUrl && !needsUsage) return;

    var preset = service.resourceLicensePresets().findByName(license);
    if (preset == null) return;
    if (needsUrl) metadata.put(ResourceCatalogValidator.LICENSE_URL, preset.url());
    if (needsUsage) metadata.put(ResourceCatalogValidator.USAGE, preset.usage());
  }

  private static boolean missingMetadata(Object value) {
    return value == null || value instanceof String text && text.isBlank();
  }

  private static void mirrorMetadata(Map<String, Object> metadata, String first, String second) {
    fillMetadata(metadata, first, second);
    fillMetadata(metadata, second, first);
  }

  private static void fillMetadata(Map<String, Object> metadata, String target, String... sources) {
    if (!missingMetadata(metadata.get(target))) return;
    for (String source : sources) {
      if (metadata.get(source) instanceof String text && !text.isBlank()) {
        metadata.put(target, text);
        return;
      }
    }
  }
}
