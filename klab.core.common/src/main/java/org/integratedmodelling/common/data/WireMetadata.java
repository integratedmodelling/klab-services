package org.integratedmodelling.common.data;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.*;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Metadata;

/** A typed companion to Avro's string map. Legacy peers still see each original display value. */
final class WireMetadata {
  static final String KEY = "im:avro-metadata-types-v1";
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String OBJECT_PREDICATES = "object-predicates-v1";
  private WireMetadata() {}

  static String encode(Map<String, Object> values, List<String> objectPredicates) {
    var types = JSON.createObjectNode();
    values.forEach((key, value) -> {
      String tag = switch (value) {
        case null -> "null";
        case Boolean b -> "boolean";
        case Byte n -> "byte";
        case Short n -> "short";
        case Integer n -> "int";
        case Long n -> "long";
        case Float n -> "float";
        case Double n -> "double";
        case java.math.BigInteger n -> "integer";
        case java.math.BigDecimal n -> "decimal";
        case Instant i -> "instant";
        case LocalDate d -> "date";
        case LocalDateTime d -> "datetime";
        case OffsetDateTime d -> "offset";
        case java.util.Date d -> "millis";
        case Map<?,?> m -> "json";
        case List<?> l -> "json";
        default -> "string";
      };
      if (!tag.equals("string") || key.equals(KEY)) {
        var entry = types.putArray(key).add(tag);
        if (value instanceof java.util.Date date) entry.add(date.getTime());
        else if (tag.equals("json")) entry.add(JSON.valueToTree(value));
        else entry.add(value == null ? "" : value.toString());
      }
    });
    // Raw nested Avro records have no writer schema. Keep their binary layout stable. The
    // existing type table also escapes a source metadata value supplied under KEY itself.
    if (objectPredicates.isEmpty()) return types.isEmpty() ? null : types.toString();
    return JSON.createArrayNode().add(OBJECT_PREDICATES).add(types)
        .add(JSON.valueToTree(objectPredicates)).toString();
  }

  static List<String> decode(Map<CharSequence, CharSequence> wire, Metadata target) {
    wire.forEach((k,v) -> target.put(k.toString(), v.toString()));
    if (!(target.get(KEY) instanceof String companion)) return List.of();
    boolean objectEnvelope = false;
    try {
      JsonNode types = JSON.readTree(companion);
      List<String> predicates = List.of();
      objectEnvelope = types != null && types.isArray() && OBJECT_PREDICATES.equals(types.path(0).asText());
      if (objectEnvelope) {
        if (types.size() != 3 || !types.get(1).isObject() || !types.get(2).isArray())
          throw new IllegalArgumentException("Malformed object predicate envelope");
        var declarations = new ArrayList<String>();
        types.get(2).forEach(entry -> declarations.add(entry.textValue()));
        predicates = Data.canonicalObjectPredicates(declarations);
        types = types.get(1);
      } else if (types == null || !types.isObject() || types.isEmpty()) return List.of();
      var restored = new LinkedHashMap<String,Object>();
      var fields = types.fields();
      while (fields.hasNext()) {
        var field = fields.next();
        var entry = field.getValue();
        if (!entry.isArray() || entry.size() != 2 || !target.containsKey(field.getKey()))
          throw new IllegalArgumentException("Malformed metadata type entry");
        var value = entry.get(1);
        String s = value.asText();
        Object typed = switch (entry.get(0).asText()) {
          case "null" -> null;
          case "boolean" -> Boolean.valueOf(s);
          case "byte" -> Byte.valueOf(s);
          case "short" -> Short.valueOf(s);
          case "int" -> Integer.valueOf(s);
          case "long" -> Long.valueOf(s);
          case "float" -> Float.valueOf(s);
          case "double" -> Double.valueOf(s);
          case "integer" -> new java.math.BigInteger(s);
          case "decimal" -> new java.math.BigDecimal(s);
          case "instant" -> Instant.parse(s);
          case "date" -> LocalDate.parse(s);
          case "datetime" -> LocalDateTime.parse(s);
          case "offset" -> OffsetDateTime.parse(s);
          case "millis" -> new java.util.Date(value.longValue());
          case "json" -> JSON.convertValue(value, Object.class);
          case "string" -> s;
          default -> throw new IllegalArgumentException("Unrecognized metadata type");
        };
        restored.put(field.getKey(), typed);
      }
      target.remove(KEY);
      target.putAll(restored);
      return predicates;
    } catch (RuntimeException | java.io.IOException legacy) {
      if (objectEnvelope) throw new IllegalArgumentException("Malformed object predicate envelope", legacy);
      // Existing payloads may contain ordinary text under the companion key.
      return List.of();
    }
  }
}
