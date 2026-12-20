package org.integratedmodelling.klab.api.lang.dataflow;

import java.io.Serializable;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Initial portable semantic model for the observation language's dataflow persuasion. This is a
 * document, not a runtime Dataflow or a certificate of replay completeness. Provenance
 * reconstruction may combine multiple resolutions to reproduce graph contents from scratch; a
 * Resolver Dataflow instead specifies work within an existing graph. Immutable value records
 * contain no graph handles, database IDs, parser objects or live scopes. Only the finite
 * define/observe/reference subset is represented so far. See docs/DATAFLOW.md.
 */
public record DataflowDocument(
    String name,
    String version,
    Mode mode,
    List<Requirement> requirements,
    List<Declaration> declarations)
    implements Serializable {

  public DataflowDocument {
    requirements = List.copyOf(requirements);
    declarations = List.copyOf(declarations);
  }

  /** Document order including named outputs inside each submitted plan. */
  public List<Declaration> allDeclarations() {
    var result = new ArrayList<Declaration>();
    for (var declaration : declarations) append(declaration, result);
    return List.copyOf(result);
  }

  private static void append(Declaration declaration, List<Declaration> result) {
    result.add(declaration);
    if (declaration instanceof ObservationStep step)
      for (var child : step.children()) append(child, result);
  }

  public enum Mode {
    REPLAY,
    ADAPTIVE
  }

  public enum RequirementKind {
    WORLDVIEW,
    RESOURCE,
    COMPONENT,
    NAMESPACE,
    CAPABILITY,
    OBSERVATION
  }

  public record Requirement(RequirementKind kind, String identity, String version, String checksum)
      implements Serializable {}

  public sealed interface Declaration extends Serializable
      permits ObservationDefinition, ObservationStep, ReferenceStep, ValueDefinition {
    String name();
  }

  /** A named constant available to apply arguments through a portless reference. */
  public record ValueDefinition(String name, String type, Value value) implements Declaration {}

  /** A submitted input. Observable is the full closed observable source, including units. */
  public record ObservationDefinition(
      String name, String observable, String identity, String within, String geometry, Value value,
      Map<String, String> metadata, List<String> participants)
      implements Declaration {
    public ObservationDefinition {
      metadata = Map.copyOf(metadata);
      participants = List.copyOf(participants);
    }

    public ObservationDefinition(
        String name, String observable, String identity, String within, String geometry, Value value,
        Map<String, String> metadata) {
      this(name, observable, identity, within, geometry, value, metadata, List.of());
    }

    public ObservationDefinition(
        String name, String observable, String identity, String within, String geometry, Value value) {
      this(name, observable, identity, within, geometry, value, Map.of());
    }
  }

  /**
   * Chosen computations, in execution order. Strategy is provenance only, never a search request.
   */
  public record ObservationStep(
      String name,
      String observable,
      String within,
      String strategy,
      String geometry,
      List<Apply> computation,
      Map<String, String> metadata,
      List<ObservationStep> children)
      implements Declaration {
    public ObservationStep {
      children = List.copyOf(children);
      computation = List.copyOf(computation);
      metadata = Map.copyOf(metadata);
    }

    public ObservationStep(String name, String observable, String within, String strategy,
        String geometry, List<Apply> computation, Map<String, String> metadata) {
      this(name, observable, within, strategy, geometry, computation, metadata, List.of());
    }

    public ObservationStep(
        String name, String observable, String within, String strategy, String geometry,
        List<Apply> computation) {
      this(name, observable, within, strategy, geometry, computation, Map.of());
    }
  }

  /** An external observation prerequisite, not a reference to a source database numeric ID. */
  public record ReferenceStep(String name, String identity, String observable)
      implements Declaration {}

  public record Apply(
      String implementation, String version, List<Argument> arguments, String output)
      implements Serializable {
    public Apply {
      arguments = List.copyOf(arguments);
    }
  }

  public record Argument(String name, Value value) implements Serializable {}

  public sealed interface Value extends Serializable
      permits Text, NumberValue, BooleanValue, ObservableValue, PortReference, Payload {}

  public record Text(String value) implements Value {}

  public record NumberValue(BigDecimal value) implements Value {}

  public record BooleanValue(boolean value) implements Value {}

  public record ObservableValue(String observable) implements Value {}

  /** Local symbol and optional named output; references never point to Java declaration objects. */
  public record PortReference(String node, String output) implements Value {}

  public record Payload(String resource, String checksum, String mediaType) implements Value {}
}
