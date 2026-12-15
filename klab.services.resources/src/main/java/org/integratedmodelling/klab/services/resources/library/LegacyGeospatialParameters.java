package org.integratedmodelling.klab.services.resources.library;

import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Translates the OGC parameters used in legacy resource manifests before adapter selection. */
final class LegacyGeospatialParameters {
  private LegacyGeospatialParameters() {}

  static String adapt(String adapter, Map<String, Object> parameters) {
    switch (adapter) {
      case "wfs" -> {
        rename(parameters, "wfsIdentifier", "typeName");
        rename(parameters, "wfsUrl", "serviceUrl");
        removeBlank(parameters, "filter", "nameAttribute");
        // The legacy WFS encoder did not sanitize features. False flags never changed the extent.
        parameters.remove("sanitize");
        for (String flag : new String[] {"computeHull", "computeUnion"}) {
          if (parameters.get(flag) != null && "false".equalsIgnoreCase(text(parameters, flag))) {
            parameters.remove(flag);
          }
        }
      }
      case "wcs" -> {
        rename(parameters, "noData", "nodata");
        rename(parameters, "bandmixer", "bandMixer");
        removeBlank(parameters, "transform", "nodata", "bandMixer");
      }
      case "stac" -> {
        rename(parameters, "s3EndpointUrl", "s3Endpoint");
        rename(parameters, "noData", "nodata");
        rename(parameters, "bandMixer", "bandmixer");
        removeBlank(parameters, "cog", "collection", "collectionId", "catalogUrl", "asset",
            "assetSource", "jsonSelector", "jsonValue", "transform", "bandmixer", "nodata");
        String cog = text(parameters, "cog");
        if (cog != null) {
          URI source = URI.create(cog);
          if (source.getScheme() != null && source.getHost() != null
              && Set.of("http", "https", "s3").contains(source.getScheme().toLowerCase(Locale.ROOT))) {
            rename(parameters, "cog", "url");
            // Legacy STAC opened the COG directly and returned before applying asset selectors.
            parameters.keySet().removeAll(Set.of("collection", "collectionId", "catalogUrl",
                "asset", "assetSource", "jsonSelector", "jsonValue", "aggregation"));
            return "cog";
          }
          if (source.getScheme() == null && cog.equals(text(parameters, "collectionId"))
              && (text(parameters, "asset") != null || text(parameters, "jsonSelector") != null)) {
            parameters.remove("cog");
          } else {
            throw new IllegalArgumentException("Expected a COG object URL or a STAC collection with an asset selector");
          }
        }
        if (text(parameters, "collection") != null) {
          // A legacy collection URL already includes the collection identity.
          parameters.remove("collectionId");
          parameters.remove("catalogUrl");
        }
      }
      default -> {}
    }
    return adapter;
  }

  private static void rename(Map<String, Object> parameters, String oldName, String newName) {
    String legacyValue = text(parameters, oldName);
    String currentValue = text(parameters, newName);
    if (legacyValue != null) {
      if (currentValue == null) {
        parameters.put(newName, parameters.get(oldName));
      } else if (!legacyValue.equals(currentValue)) {
        throw new IllegalArgumentException("Conflicting " + oldName + " and " + newName + " parameters");
      }
    }
    parameters.remove(oldName);
  }

  private static void removeBlank(Map<String, Object> parameters, String... names) {
    for (String name : names) {
      if (text(parameters, name) == null) parameters.remove(name);
    }
  }

  private static String text(Map<String, Object> parameters, String name) {
    Object value = parameters.get(name);
    if (value == null) return null;
    String text = value.toString().strip();
    return text.isEmpty() ? null : text;
  }
}
