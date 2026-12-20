package org.integratedmodelling.klab.services.runtime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.util.*;
import org.integratedmodelling.klab.api.collections.Identifier;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.mediation.NumericRange;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.lang.AnnotationImpl;
import org.integratedmodelling.klab.api.lang.ExpressionCode;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument.*;
import org.integratedmodelling.klab.api.services.runtime.Actuator;

/** Only data, never runtime classes or polymorphic type tags, crosses the source boundary. */
final class PortableValues {
  private static final ObjectMapper JSON = new ObjectMapper()
      .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

  private PortableValues() {}

  static ValueDefinition constant(String name, Object value) {
    if (value instanceof Observation.ContextualizationData supplied) {
      if (supplied.getData() != null || supplied.getAdapterId() == null || supplied.getAdapterId().isBlank())
        throw new IllegalArgumentException("unsupported_document_field: adapter requires a payload or identity");
      // Resource.builder(contextualizationData) only needs the adapter and its parameters.
      // Service coordinates are local to the destination.
      return new ValueDefinition(name, "adapter:" + supplied.getAdapterId(), new Text(json(supplied.getParameters())));
    }
    if (value instanceof NumericRange range) {
      String lower = range.isLeftInfinite() ? "" : Double.toString(range.getLowerBound());
      String upper = range.isRightInfinite() ? "" : Double.toString(range.getUpperBound());
      return new ValueDefinition(name, "range", new Text((range.isLowerExclusive() ? "(" : "[")
          + lower + "," + upper + (range.isUpperExclusive() ? ")" : "]")));
    }
    if (value instanceof Identifier identifier)
      return new ValueDefinition(name, "identifier", new Text(identifier.getValue()));
    if (value instanceof ExpressionCode expression)
      return new ValueDefinition(name, (expression.isForcedScalar() ? "scalar:" : "expression:")
          + Objects.toString(expression.getLanguage(), ""), new Text(expression.getCode()));
    if (value instanceof Map<?, ?> || value instanceof List<?>)
      return new ValueDefinition(name, "json", new Text(json(value)));
    if (value == null) throw new IllegalArgumentException("unsupported_document_field: null parameter");
    return new ValueDefinition(name, value.getClass().getSimpleName().toLowerCase(Locale.ROOT),
        PortableDataflowExtractor.literal(value));
  }

  static Object read(String type, Value value) {
    return switch (value) {
      case BooleanValue bool -> bool.value();
      case NumberValue number -> switch (type) {
        case "integer" -> number.value().intValueExact();
        case "long" -> number.value().longValueExact();
        case "short" -> number.value().shortValueExact();
        case "byte" -> number.value().byteValueExact();
        case "float" -> number.value().floatValue();
        case "bigdecimal" -> number.value();
        default -> number.value().doubleValue();
      };
      case Text text -> {
        if (type.startsWith("adapter:")) {
          var adapter = new ObservationImpl.ContextualizationDataImpl();
          adapter.setAdapterId(type.substring("adapter:".length()));
          if (adapter.getAdapterId().isBlank() || !(parse(text.value()) instanceof Map<?, ?> parameters))
            throw new IllegalArgumentException("Expected an adapter and its parameter map");
          parameters.forEach((key, item) -> adapter.getParameters().put((String) key, item));
          yield adapter;
        }
        if (type.equals("range")) yield NumericRange.create(text.value());
        if (type.equals("identifier")) yield Identifier.create(text.value());
        if (type.equals("json")) yield parse(text.value());
        if (type.startsWith("expression:") || type.startsWith("scalar:")) {
          var language = type.substring(type.indexOf(':') + 1);
          var expression = ExpressionCode.of(text.value(), language.isEmpty() ? null : language);
          expression.setForcedScalar(type.startsWith("scalar:"));
          expression.setSourceCode(text.value());
          yield expression;
        }
        yield text.value();
      }
      default -> throw new IllegalArgumentException("Unsupported inline value");
    };
  }

  static void describe(Observation observation, Actuator plan, Map<String, String> fields) {
    observation.getMetadata().forEach((key, value) -> {
      // Transaction, scheduler, agent handles and source admissions are not user properties.
      if (property(key)) fields.put("property." + key, json(value));
    });
    if (!observation.getAnnotations().isEmpty())
      fields.put("annotations", json(observation.getAnnotations()));
    if (plan == null) return;
    if (!plan.getAnnotations().isEmpty()) fields.put("callAnnotations", json(plan.getAnnotations()));
    var layout = plan.getShardingStrategy();
    if (layout != null) {
      if (layout.getDataType() != null) fields.put("storage", layout.getDataType().name());
      fields.put("curve", layout.getCurve().name());
      fields.put("splits", Integer.toString(layout.getSuggestedSplits()));
      fields.put("minSplit", Long.toString(layout.getMinSplitSize()));
      fields.put("maxBuffer", Long.toString(layout.getMaxBufferSize()));
    }
    plan.getData().forEach((key, value) -> {
      if (key.startsWith(Actuator.OPTIONAL_INPUTS_KEY)) fields.put(key, json(value));
    });
  }

  static boolean property(String key) {
    return !key.startsWith("klab.") && !key.startsWith("im:") && !key.startsWith("modelAdmission");
  }

  static Data.ShardingStrategy sharding(Map<String, String> fields) {
    if (!fields.containsKey("curve")) return null;
    return new Data.ShardingStrategy(
        Data.FillCurve.valueOf(fields.get("curve")), Integer.parseInt(fields.get("splits")),
        Long.parseLong(fields.get("minSplit")), Long.parseLong(fields.get("maxBuffer")),
        fields.containsKey("storage") ? Storage.Type.valueOf(fields.get("storage")) : null).validate();
  }

  @SuppressWarnings("unchecked")
  static List<Annotation> annotations(String text) {
    var result = new ArrayList<Annotation>();
    if (text != null) for (var item : (List<?>) parse(text))
      result.add(new AnnotationImpl((Map<String, Object>) item));
    return result;
  }

  static Object parse(String text) {
    try {
      return JSON.readValue(text, Object.class);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("Invalid structured constant", e);
    }
  }

  private static void check(Object value) {
    switch (value) {
      case null -> {}
      case String ignored -> {}
      case Number ignored -> {}
      case Boolean ignored -> {}
      case List<?> items -> items.forEach(PortableValues::check);
      case Map<?, ?> map -> map.forEach((key, item) -> {
        if (!(key instanceof String)) throw new IllegalArgumentException("Expected a text key");
        check(item);
      });
      default -> throw new IllegalArgumentException("unsupported_document_field: " + value.getClass().getSimpleName());
    }
  }

  private static String json(Object value) {
    check(value);
    try {
      return JSON.writeValueAsString(value);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("Invalid structured constant", e);
    }
  }
}
