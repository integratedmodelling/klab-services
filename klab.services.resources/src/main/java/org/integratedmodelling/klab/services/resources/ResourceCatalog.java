package org.integratedmodelling.klab.services.resources;

import com.fasterxml.jackson.databind.JsonMappingException;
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

  public record Review(ResourceInfo.Stage stage, int reviewTier) {}

  public record Hit(String urn, String label, String description, ResourceInfo.Stage stage, boolean valid) {
    static Hit from(ResourceInfo info) {
      var metadata = info.getMetadata();
      return new Hit(info.getUrn(), displayLabel(metadata),
          summary(metadata, 360, Metadata.DC_DESCRIPTION, Metadata.DC_DESCRIPTION_ABSTRACT), info.getStage(),
          Boolean.TRUE.equals(info.getEditorValid()));
    }
  }

  static String displayLabel(Metadata metadata) {
    return summary(metadata, 160, Metadata.DC_LABEL, Metadata.DC_TITLE, Metadata.DC_NAME);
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

  public record Detail(
      String urn, Revision revision, Map<String, Object> fields, String owner, String serviceId,
      ResourceInfo.Type status, ResourceInfo.Stage stage, int reviewTier, Set<CRUDOperation> permissions,
      boolean temporaryUpdate, boolean canPublish, boolean published, String authoritativeResourceUrn,
      String permissionsOwnerUrn, String rights, List<String> files, List<VersionEntry> history,
      List<Adapter.Parameter> adapterParameters, List<Notification> notifications,
      boolean temporalAvailability) {}

  public record Edit(
      Revision revision, String version, boolean temporary, ObjectNode fields, List<Integer> retainedFiles) {}

  public record ValidationEdit(Revision revision, String version, ObjectNode fields, List<Integer> retainedFiles) {}

  @FunctionalInterface
  public interface FileContent {
    InputStream open() throws IOException;
  }

  public record Upload(String filename, FileContent content) {}

  public record AccessEdit(String previous, String rules) {}

  static ObjectNode tableFields(org.integratedmodelling.klab.api.services.resources.TableDraft.Save edit) {
    var fields = MAPPER.createObjectNode().put("localName", edit.localName());
    fields.set("metadata", MAPPER.valueToTree(edit.metadata()));
    fields.set("parameters", MAPPER.valueToTree(edit.draft().parameters()));
    return fields;
  }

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

  static void apply(ResourceImpl resource, ObjectNode fields) {
    for (var field : fields.properties()) {
      try {
        applyField(resource, field.getKey(), field.getValue());
      } catch (RuntimeException invalid) {
        throw new KlabIllegalArgumentException("Invalid resource descriptor: " + invalid.getMessage(), invalid);
      }
    }
  }

  static List<ResourceCatalogValidator.Issue> applyForValidation(ResourceImpl resource, ObjectNode fields) {
    var issues = new ArrayList<ResourceCatalogValidator.Issue>();
    for (var field : fields.properties()) {
      String key = field.getKey();
      try {
        applyField(resource, key, field.getValue());
      } catch (RuntimeException invalid) {
        var section = switch (key) {
          case "geometry" -> ResourceCatalogValidator.Section.GEOMETRY;
          case "metadata" -> ResourceCatalogValidator.Section.METADATA;
          case "parameters" -> ResourceCatalogValidator.Section.PARAMETERS;
          case "attributes", "inputs", "outputs", "categorizables", "codelists", "annotations" ->
              ResourceCatalogValidator.Section.INTERFACE;
          default -> ResourceCatalogValidator.Section.OVERVIEW;
        };
        String target = key.equals("metadata") ? "extraMetadata" : key;
        if (invalid instanceof InvalidAttribute error) target += error.path;
        issues.add(new ResourceCatalogValidator.Issue(section, target, invalid.getMessage()));
      }
    }
    return issues;
  }

  private static void applyField(ResourceImpl resource, String key, JsonNode value) {
    switch (key) {
      case "localName" -> resource.setLocalName(text(value));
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
        // Profile metadata is derived on import. An ordinary metadata edit must neither discard
        // the profile marker (and its access checks) nor inject it into a static adapter.
        boolean table = org.integratedmodelling.klab.api.services.resources.TableDraft.supports(resource.getAdapterType());
        metadata.keySet().removeIf(name -> name.startsWith("im:resourceProfile") || table && name.startsWith("table:"));
        resource.getMetadata().forEach((name, entry) -> {
          if (name.startsWith("im:resourceProfile") || table && name.startsWith("table:")) metadata.put(name, entry);
        });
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
      default -> throw new IllegalArgumentException("Unknown field " + key);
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
    List<AttributeImpl> decoded;
    try {
      decoded = MAPPER.convertValue(value, ATTRIBUTES);
    } catch (IllegalArgumentException invalid) {
      if (invalid.getCause() instanceof JsonMappingException mapping
          && mapping.getPath().size() == 2 && "type".equals(mapping.getPath().getLast().getFieldName())) {
        throw new InvalidAttribute("." + mapping.getPath().getFirst().getIndex() + ".type",
            "Choose a valid artifact type");
      }
      throw invalid;
    }
    for (int row = 0; row < decoded.size(); row++) {
      var attribute = decoded.get(row);
      if (attribute == null || attribute.getName() == null || attribute.getName().isBlank())
        throw new InvalidAttribute("." + row + ".name", "Enter a name");
      if (attribute.getType() == null)
        throw new InvalidAttribute("." + row + ".type", "Choose an artifact type");
    }
    return new ArrayList<>(decoded);
  }

  private static final class InvalidAttribute extends IllegalArgumentException {
    private final String path;

    private InvalidAttribute(String path, String message) {
      super(message);
      this.path = path;
    }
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
