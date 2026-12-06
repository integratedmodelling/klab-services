package org.integratedmodelling.klab.services.resources;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.core.type.TypeReference;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.lang.AnnotationImpl;
import org.integratedmodelling.klab.api.services.resources.ResourceInfo;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.resources.impl.AttributeImpl;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.api.services.runtime.Notification;

/** Transport views for the service catalog. Search results carry only display headers. */
public final class ResourceCatalog {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {};
  private static final TypeReference<List<AttributeImpl>> ATTRIBUTES = new TypeReference<>() {};
  private static final TypeReference<List<Map<String, Object>>> ANNOTATIONS = new TypeReference<>() {};

  private ResourceCatalog() {}

  public record Hit(String urn, String label, String description, ResourceInfo.Stage stage) {
    static Hit from(ResourceInfo info) {
      var metadata = info.getMetadata();
      return new Hit(info.getUrn(), summary(metadata, 160, Metadata.DC_LABEL, Metadata.DC_TITLE, Metadata.DC_NAME),
          summary(metadata, 360, Metadata.DC_DESCRIPTION, Metadata.DC_DESCRIPTION_ABSTRACT), info.getStage());
    }
  }

  private static String summary(Metadata metadata, int limit, String... keys) {
    if (metadata == null) return null;
    for (var key : keys) {
      if (metadata.get(key) instanceof String value && !value.isBlank()) {
        var text = value.strip();
        return text.codePointCount(0, text.length()) <= limit
            ? text : text.substring(0, text.offsetByCodePoints(0, limit - 1)) + "…";
      }
    }
    return null;
  }

  public record Revision(String version, long timestamp) {
    static Revision of(Resource resource) {
      return new Revision(Objects.toString(resource.getVersion(), null), resource.getTimestamp());
    }
  }

  public record VersionEntry(String version, long timestamp, String label) {}
  public record AttributeEntry(String name, Artifact.Type type, boolean key, boolean optional, int index) {}
  public record Dimension(Geometry.Dimension.Type type, int dimensionality, List<Long> shape) {}

  public record Detail(
      String urn, Revision revision, Map<String, Object> fields, String owner, String serviceId,
      ResourceInfo.Type status, ResourceInfo.Stage stage, Set<CRUDOperation> permissions,
      boolean temporaryUpdate, boolean published, String authoritativeResourceUrn,
      String permissionsOwnerUrn, String rights, List<String> files, List<VersionEntry> history,
      List<Adapter.Parameter> adapterParameters, List<Dimension> dimensions, List<Notification> notifications) {}

  public record Edit(
      Revision revision, String version, boolean temporary, ObjectNode fields, List<Integer> retainedFiles) {}

  @FunctionalInterface
  public interface FileContent {
    InputStream open() throws IOException;
  }

  public record Upload(String filename, FileContent content) {}

  public record AccessEdit(String previous, String rules) {}

  static Map<String, Object> fields(Resource resource) {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("localName", resource.getLocalName());
    fields.put("adapterType", resource.getAdapterType());
    fields.put("type", resource.getType());
    fields.put("geometry", resource.getGeometry() == null ? null : resource.getGeometry().encode());
    fields.put("metadata", new LinkedHashMap<>(resource.getMetadata()));
    fields.put("parameters", new LinkedHashMap<>(resource.getParameters()));
    fields.put("attributes", attributes(resource.getAttributes()));
    fields.put("inputs", attributes(resource.getInputs()));
    fields.put("outputs", attributes(resource.getOutputs()));
    fields.put("categorizables", resource.getCategorizables());
    fields.put("codelists", resource.getCodelists());
    fields.put("annotations", resource.getAnnotations().stream().map(LinkedHashMap::new).toList());
    return fields;
  }

  private static List<AttributeEntry> attributes(Collection<Resource.Attribute> attributes) {
    return attributes.stream()
        .map(a -> new AttributeEntry(a.getName(), a.getType(), a.isKey(), a.isOptional(), a.getIndex()))
        .toList();
  }

  static List<Dimension> dimensions(Resource resource) {
    if (resource.getGeometry() == null) return List.of();
    return resource.getGeometry().getDimensions().stream()
        .map(d -> new Dimension(d.getType(), d.getDimensionality(), d.getShape())).toList();
  }

  static void apply(ResourceImpl resource, ObjectNode fields) {
    try {
      for (var field : fields.properties()) {
        var value = field.getValue();
        switch (field.getKey()) {
          case "localName" -> resource.setLocalName(text(value));
          case "adapterType" -> resource.setAdapterType(text(value));
          case "type" -> resource.setType(value.isNull() ? null : Artifact.Type.valueOf(text(value)));
          case "geometry" -> resource.setGeometry(value.isNull() ? null : Geometry.create(text(value)));
          case "metadata" -> {
            var metadata = object(value);
            var originalUrn = resource.getMetadata().get(Metadata.IM_ORIGINAL_URN);
            if (metadata.containsKey(Metadata.IM_ORIGINAL_URN)
                && !Objects.equals(originalUrn, metadata.get(Metadata.IM_ORIGINAL_URN))) {
              throw new IllegalArgumentException("The original resource URN is assigned by the service");
            }
            if (originalUrn != null) metadata.put(Metadata.IM_ORIGINAL_URN, originalUrn);
            resource.setMetadata(Metadata.create(metadata));
          }
          case "parameters" -> resource.setParameters(Parameters.create(object(value)));
          case "attributes" -> resource.setAttributes(attributes(value));
          case "inputs" -> resource.setInputs(attributes(value));
          case "outputs" -> resource.setOutputs(attributes(value));
          case "categorizables" -> resource.setCategorizables(strings(value));
          case "codelists" -> resource.setCodelists(strings(value));
          case "annotations" -> {
            plain(value);
            List<Annotation> annotations = MAPPER.convertValue(value, ANNOTATIONS).stream()
                .<Annotation>map(AnnotationImpl::new).toList();
            resource.setAnnotations(new ArrayList<>(annotations));
          }
          default -> throw new IllegalArgumentException("Unknown field " + field.getKey());
        }
      }
    } catch (Exception invalid) {
      throw new KlabIllegalArgumentException("Invalid resource descriptor: " + invalid.getMessage(), invalid);
    }
  }

  private static String text(JsonNode value) {
    if (value.isNull()) return null;
    if (!value.isTextual()) throw new IllegalArgumentException("Expected a text value");
    return value.textValue();
  }

  private static List<String> strings(JsonNode value) {
    if (!value.isArray()) throw new IllegalArgumentException("Expected a list of strings");
    var values = new ArrayList<String>();
    for (var entry : value) {
      if (!entry.isTextual()) throw new IllegalArgumentException("Expected a list of strings");
      values.add(entry.textValue());
    }
    return values;
  }

  private static List<Resource.Attribute> attributes(JsonNode value) {
    if (!value.isArray()) throw new IllegalArgumentException("Expected a list of attributes");
    var attributes = new ArrayList<Resource.Attribute>();
    for (var attribute : MAPPER.convertValue(value, ATTRIBUTES)) {
      if (attribute == null || attribute.getName() == null || attribute.getName().isBlank()
          || attribute.getType() == null) throw new IllegalArgumentException("Attributes require a name and a type");
      attributes.add(attribute);
    }
    return attributes;
  }

  private static Map<String, Object> object(JsonNode value) {
    if (!value.isObject()) throw new IllegalArgumentException("Expected an object");
    plain(value);
    return MAPPER.convertValue(value, OBJECT);
  }

  private static void plain(JsonNode value) {
    if (value.has("@CLASS")) throw new IllegalArgumentException("Use plain JSON values");
    value.forEach(ResourceCatalog::plain);
  }
}
