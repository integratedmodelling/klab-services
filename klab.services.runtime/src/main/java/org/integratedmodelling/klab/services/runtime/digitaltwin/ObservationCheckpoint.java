package org.integratedmodelling.klab.services.runtime.digitaltwin;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.integratedmodelling.common.utils.Utils;

/** Preserve k.Actors numeric types and precision across JSON and Java overload resolution. */
final class ObservationCheckpoint {
  private ObservationCheckpoint() {}

  static String encode(Map<String, Object> snapshot) {
    return Utils.Json.asString(Map.of("format", "observation-state-v1", "actor", encodeValue(snapshot)));
  }

  static Map<String, Object> decode(String checkpoint) {
    var envelope = Utils.Json.parseObject(checkpoint, Map.class);
    if (!"observation-state-v1".equals(envelope.get("format")) || !(envelope.get("actor") instanceof Map<?, ?> state))
      throw new IllegalArgumentException("Unrecognized observation checkpoint");
    return mapValues(state, ObservationCheckpoint::decodeValue);
  }

  private static Map<String, Object> mapValues(Map<?, ?> map, UnaryOperator<Object> convert) {
    var result = new LinkedHashMap<String, Object>();
    map.forEach((key, value) -> result.put((String) key, convert.apply(value)));
    return result;
  }

  private static Object encodeValue(Object value) {
    if (value instanceof Map<?, ?> map) return mapValues(map, ObservationCheckpoint::encodeValue);
    if (value instanceof List<?> list) {
      var result = new ArrayList<Object>(list.size() + 1);
      result.add("List");
      list.forEach(item -> result.add(encodeValue(item)));
      return result;
    }
    if (value instanceof Number number) return List.of(number.getClass().getSimpleName(), number.toString());
    return value;
  }

  private static Object decodeValue(Object value) {
    if (value instanceof Map<?, ?> map) return mapValues(map, ObservationCheckpoint::decodeValue);
    if (!(value instanceof List<?> list)) return value;
    if (list.isEmpty()) throw new IllegalArgumentException("Missing checkpoint value type");
    if ("List".equals(list.getFirst())) {
      var result = new ArrayList<>(list.size() - 1);
      for (int i = 1; i < list.size(); i++) result.add(decodeValue(list.get(i)));
      return result;
    }
    if (list.size() != 2 || !(list.get(1) instanceof String number))
      throw new IllegalArgumentException("Malformed checkpoint number");
    return switch ((String) list.getFirst()) {
      case "Byte" -> Byte.valueOf(number);
      case "Short" -> Short.valueOf(number);
      case "Integer" -> Integer.valueOf(number);
      case "Long" -> Long.valueOf(number);
      case "BigInteger" -> new BigInteger(number);
      case "Float" -> Float.valueOf(number);
      case "Double" -> Double.valueOf(number);
      case "BigDecimal" -> new BigDecimal(number);
      default -> throw new IllegalArgumentException("Unknown checkpoint number type " + list.getFirst());
    };
  }
}
