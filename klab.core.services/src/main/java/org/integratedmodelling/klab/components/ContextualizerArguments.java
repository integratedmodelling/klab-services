package org.integratedmodelling.klab.components;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.runtime.extension.KlabFunction;

/** Names and call-setting conversions shared by registration and the Runtime executors. */
public final class ContextualizerArguments {
  private ContextualizerArguments() {}

  public static String portName(Parameter parameter, String declaredName) {
    return declaredName.isEmpty() ? parameter.getName() : declaredName;
  }

  public static boolean supportsPort(Class<?> type, boolean input) {
    return Observation.class.isAssignableFrom(type)
        || Storage.Scanner.class.isAssignableFrom(type)
        || Storage.Shard.class.isAssignableFrom(type)
        || org.integratedmodelling.klab.api.data.StorageScan.View.class.isAssignableFrom(type)
        || input && type == org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection.class;
  }

  public static KlabFunction.Argument setting(Parameter parameter) {
    var definition = parameter.getAnnotation(KlabFunction.Argument.class);
    var type = parameter.getType();
    if (definition != null
        && (definition.name().isBlank()
            || definition.type().length == 0
            || definition.artifact()
            || definition.optional() && type.isPrimitive()
            || Observation.class.isAssignableFrom(type)
            || Scope.class.isAssignableFrom(type)
            || Storage.Scanner.class.isAssignableFrom(type)
            || Data.Builder.class.isAssignableFrom(type)
            || parameter.isAnnotationPresent(KlabFunction.Input.class)
            || parameter.isAnnotationPresent(KlabFunction.Output.class))) {
      throw new IllegalArgumentException("Invalid typed setting declaration on " + parameter);
    }
    return definition;
  }

  /** Convert explicit typed settings once for a call, independently of its observation bindings. */
  public static Map<Parameter, Object> prepare(Method method, ServiceCall call) {
    if (method == null) return Map.of();
    Map<Parameter, Object> values = null;
    for (var parameter : method.getParameters()) {
      var setting = setting(parameter);
      if (setting == null) continue;
      if (values == null) values = new HashMap<>();
      var value = call.getParameters().get(setting.name());
      if (value == null) {
        if (!setting.optional()) throw invalid(call, setting, "a value is required");
      } else {
        var actual = switch (value) {
          case Concept ignored -> Artifact.Type.CONCEPT;
          case Urn ignored -> Artifact.Type.URN;
          case Geometry ignored -> Artifact.Type.GEOMETRY;
          case Enum<?> ignored -> Artifact.Type.ENUM;
          case Map<?, ?> ignored -> Artifact.Type.MAP;
          default -> Artifact.Type.classify(value);
        };
        if (setting.constant() && !(value instanceof String || value instanceof Number
            || value instanceof Boolean)) {
          throw invalid(call, setting, "a literal is required");
        }
        if (Arrays.stream(setting.type()).noneMatch(type ->
                type == actual || type == Artifact.Type.VALUE
                    || actual == Artifact.Type.NUMBER && type == Artifact.Type.QUANTITY)) {
          throw invalid(call, setting, "expected " + Arrays.toString(setting.type()));
        }
        value = convert(value, parameter.getType(), call, setting);
      }
      values.put(parameter, value);
    }
    return values == null ? Map.of() : Collections.unmodifiableMap(values);
  }

  private static Object convert(
      Object value, Class<?> type, ServiceCall call, KlabFunction.Argument setting) {
    if (type.isInstance(value) || type == boolean.class && value instanceof Boolean) return value;
    if (value instanceof Number number) {
      if (type == double.class || type == Double.class) {
        if (number instanceof Byte || number instanceof Short || number instanceof Integer
            || number instanceof Long || number instanceof Float || number instanceof Double) {
          return number.doubleValue();
        }
      }
      if (type == float.class || type == Float.class) {
        if (number instanceof Byte || number instanceof Short || number instanceof Integer
            || number instanceof Long || number instanceof Float) return number.floatValue();
      }
      if (number instanceof Byte || number instanceof Short || number instanceof Integer
          || number instanceof Long) {
        long integer = number.longValue();
        if (type == long.class || type == Long.class) return integer;
        if ((type == int.class || type == Integer.class)
            && integer >= Integer.MIN_VALUE && integer <= Integer.MAX_VALUE) return (int) integer;
        if ((type == short.class || type == Short.class)
            && integer >= Short.MIN_VALUE && integer <= Short.MAX_VALUE) return (short) integer;
        if ((type == byte.class || type == Byte.class)
            && integer >= Byte.MIN_VALUE && integer <= Byte.MAX_VALUE) return (byte) integer;
      }
    }
    throw invalid(call, setting, "cannot bind " + value.getClass().getSimpleName()
        + " to " + type.getSimpleName());
  }

  private static IllegalArgumentException invalid(
      ServiceCall call, KlabFunction.Argument setting, String reason) {
    return new IllegalArgumentException(call.getUrn() + ": setting '" + setting.name() + "' " + reason);
  }
}
