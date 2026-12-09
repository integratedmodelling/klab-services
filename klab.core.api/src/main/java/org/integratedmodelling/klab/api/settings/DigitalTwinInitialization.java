package org.integratedmodelling.klab.api.settings;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import org.integratedmodelling.klab.api.knowledge.organization.Project;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.lang.kim.KimModel;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;
import org.integratedmodelling.klab.api.lang.kim.KlabStatement;

/** Plans initialization from admitted k.IM declarations without resolving or executing them. */
public final class DigitalTwinInitialization {
  private DigitalTwinInitialization() {}

  public enum Kind {
    GRID, OBSERVER, OBSERVATION, MODEL, RESOURCE, TABLE;

    int phase() {
      return switch (this) {
        case GRID -> 0;
        case OBSERVER -> 1;
        default -> 2;
      };
    }
  }

  public record Step(Kind kind, String urn, int order, int declaration, int offset, int length) {}

  public record Diagnostic(String message, int offset, int length) {}

  /** An invalid plan exposes diagnostics and no executable steps. A missing root is valid. */
  public record Plan(String rootNamespace, boolean rootPresent, List<Step> steps, List<Diagnostic> diagnostics) {}

  public static Plan plan(Project project) {
    var projectName = project.getUrn();
    int separator = projectName.indexOf('.');
    if (separator < 0 || separator == projectName.length() - 1) {
      return new Plan(null, false, List.of(), List.of());
    }
    var root = projectName.substring(separator + 1);
    var namespace = project.getNamespaces().stream()
        .filter(candidate -> root.equals(candidate.getUrn()) && projectName.equals(candidate.getProjectName()))
        .findFirst().orElse(null);
    if (namespace == null) return new Plan(root, false, List.of(), List.of());

    var steps = new ArrayList<Step>();
    var diagnostics = new ArrayList<Diagnostic>();
    var uniqueKinds = EnumSet.noneOf(Kind.class);
    int declaration = 0;
    for (var statement : namespace.getStatements()) {
      declaration++;
      if (statement == null) continue;
      var annotations = statement.getAnnotations().stream()
          .filter(annotation -> "init".equals(annotation.getName())).toList();
      if (annotations.isEmpty()) continue;
      var kind = kind(statement);
      if (annotations.size() > 1) {
        diagnostics.add(diagnostic(statement, "A declaration can have only one @init annotation."));
      } else if (kind == null) {
        diagnostics.add(diagnostic(statement, "@init is not supported on this declaration."));
      } else if (kind.phase() < 2 && !uniqueKinds.add(kind)) {
        diagnostics.add(diagnostic(statement, "Only one @init " + kind.name().toLowerCase(Locale.ROOT)
            + " is allowed in the root namespace."));
      } else {
        Integer order = order(annotations.getFirst(), declaration);
        if (order == null) {
          diagnostics.add(diagnostic(statement, "Use @init or @init(order=n) with a 32-bit integer order."));
        } else {
          steps.add(new Step(kind, statement.getUrn(), order, declaration,
              statement.getOffsetInDocument(), statement.getLength()));
        }
      }
    }
    if (!diagnostics.isEmpty()) return new Plan(root, true, List.of(), List.copyOf(diagnostics));
    steps.sort(Comparator.comparingInt((Step step) -> step.kind().phase())
        .thenComparingInt(Step::order).thenComparingInt(Step::declaration));
    return new Plan(root, true, List.copyOf(steps), List.of());
  }

  private static Integer order(Annotation annotation, int declaration) {
    // Transport stores annotation identity and content-class metadata alongside arguments.
    var arguments = annotation.keySet().stream().filter(key -> !key.startsWith("#")).toList();
    if (arguments.isEmpty()) return declaration;
    if (!arguments.equals(List.of("order"))) return null;
    Object value = annotation.get("order");
    if (value instanceof Integer number) return number;
    try {
      return switch (value) {
        case Byte number -> number.intValue();
        case Short number -> number.intValue();
        case Long number -> Math.toIntExact(number);
        case BigInteger number -> number.intValueExact();
        case null, default -> null;
      };
    } catch (ArithmeticException e) {
      return null;
    }
  }

  private static Kind kind(KlabStatement statement) {
    if (statement instanceof KimModel) return Kind.MODEL;
    if (!(statement instanceof KimSymbolDefinition definition) || definition.getDefineClass() == null) return null;
    return switch (definition.getDefineClass()) {
      case "grid" -> Kind.GRID;
      case "observer" -> Kind.OBSERVER;
      case "observation" -> Kind.OBSERVATION;
      case "resource" -> Kind.RESOURCE;
      case "table" -> Kind.TABLE;
      default -> null;
    };
  }

  private static Diagnostic diagnostic(KlabStatement statement, String message) {
    return new Diagnostic(message, statement.getOffsetInDocument(), statement.getLength());
  }
}
