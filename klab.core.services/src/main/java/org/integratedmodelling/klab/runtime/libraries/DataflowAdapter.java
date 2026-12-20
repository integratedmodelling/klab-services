package org.integratedmodelling.klab.runtime.libraries;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument.*;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.resources.adapters.Parameter;
import org.integratedmodelling.klab.api.services.resources.adapters.ResourceAdapter;
import org.integratedmodelling.klab.api.services.resources.impl.AttributeImpl;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.data.LocalResourceContextualizer;
import org.integratedmodelling.klab.runtime.language.DataflowSource;
import org.integratedmodelling.klab.runtime.language.ModelValidationGate;

/**
 * An observation-language program stored in a resource descriptor. The source travels with the
 * resource so a Runtime can execute it locally without access to the importing host's filesystem.
 * Import only inspects the document. Output semantics belong to the invoking model.
 */
@ResourceAdapter(
    name = DataflowAdapter.NAME,
    version = "1.0.0",
    description = "Replay a finite observation dataflow using the requested geometry.",
    embeddable = true,
    geometry = "*",
    splits = 1,
    parameters = {
        @Parameter(name = DataflowAdapter.SOURCE, type = Artifact.Type.TEXT,
            description = "Observation-language dataflow source"),
        @Parameter(name = DataflowAdapter.OUTPUT, type = Artifact.Type.TEXT, optional = true,
            urnParameter = true, description = "Local output name when the model does not name one")
    })
public final class DataflowAdapter {
  public static final String NAME = "dataflow";
  public static final String SOURCE = "source";
  public static final String OUTPUT = "output";
  private static final String PREFIX = "dataflow.";

  /** The local Runtime owns transaction, storage, and model bindings. */
  @FunctionalInterface
  public interface Replayer {
    boolean replay(
        DataflowDocument document, ContextScope scope, Geometry geometry, Observation target,
        Scheduler.Event event, String output, Map<String, String> outputBindings);
  }

  /** Read the exact model admission carried by the actuator, without reopening its namespace. */
  public static Map<String, String> outputBindings(ModelValidationGate.ProducerSnapshot snapshot) {
    if (snapshot == null) throw new IllegalArgumentException("Missing dataflow producer admission");
    var model = Utils.Json.parseObject(snapshot.content(), Map.class);
    if (!(model.get("observables") instanceof List<?> outputs) || outputs.isEmpty())
      throw new IllegalArgumentException("Missing dataflow model outputs");
    var bindings = new LinkedHashMap<String, String>();
    for (var output : outputs) {
      if (!(output instanceof Map<?, ?> fields))
        throw new IllegalArgumentException("Invalid model observable");
      if (fields.get("statedName") == null) continue;
      if (!(fields.get("statedName") instanceof String name) || name.isBlank()
          || !(fields.get("urn") instanceof String urn) || urn.isBlank())
        throw new IllegalArgumentException("Invalid dataflow model output " + fields.get("statedName"));
      // k.IM syntax can include the local alias in the URN. It is not part of the target
      // observable's identity and is already represented by the binding key.
      var suffix = " named " + name;
      var meaning = urn.endsWith(suffix) ? urn.substring(0, urn.length() - suffix.length()) : urn;
      if (bindings.putIfAbsent(name, meaning) != null)
        throw new IllegalArgumentException("Duplicate dataflow model output " + name);
    }
    return Map.copyOf(bindings);
  }

  public static Resource fromSource(String urn, String source) {
    return validate(Resource.builder(urn).withAdapterType(NAME).withParameter(SOURCE, source).build());
  }

  public static DataflowDocument document(Resource resource) {
    if (!NAME.equals(resource.getAdapterType())
        || !(resource.getParameters().get(SOURCE) instanceof String source) || source.isBlank()) {
      throw new IllegalArgumentException("A dataflow resource requires observation-language source");
    }
    var document = DataflowSource.parse(source);
    if (document.mode() != Mode.REPLAY) {
      throw new IllegalArgumentException("Only finite replay dataflows can be resources");
    }
    boolean hasOutput = false;
    for (var declaration : document.allDeclarations()) {
      switch (declaration) {
        case ReferenceStep reference -> throw new IllegalArgumentException(
            "Unbound external observation " + reference.name());
        case ValueDefinition value -> checkInline(value.value());
        case ObservationDefinition definition -> {
          checkInline(definition.value());
          hasOutput = true;
        }
        case ObservationStep step -> {
          if (step.computation().isEmpty() && step.children().isEmpty())
            throw new IllegalArgumentException("Missing computation on " + step.name());
          for (var call : step.computation()) {
            for (var argument : call.arguments()) checkInline(argument.value());
          }
          hasOutput = true;
        }
      }
    }
    if (!hasOutput) throw new IllegalArgumentException("Dataflow has no observation outputs");
    return document;
  }

  private static void checkInline(Value value) {
    if (value instanceof Payload payload)
      throw new IllegalArgumentException("Unbound dataflow payload " + payload.resource());
  }

  @ResourceAdapter.Type
  public static Artifact.Type type(Resource resource) {
    return resource.getType() == null ? Artifact.Type.VALUE : resource.getType();
  }

  /** Rebuild derived fields on edits, preserving the catalog identity and user metadata. */
  @ResourceAdapter.Validator(phase = ResourceAdapter.Validator.LifecyclePhase.LocalImport)
  public static Resource validate(Resource resource) {
    var document = document(resource);
    if (!(resource instanceof ResourceImpl descriptor)) {
      throw new IllegalArgumentException("A mutable resource descriptor is required for import");
    }
    var metadata = new LinkedHashMap<String, String>();
    metadata.put(PREFIX + "name", document.name());
    metadata.put(PREFIX + "version", document.version());
    metadata.put(PREFIX + "mode", document.mode().name());
    int index = 0;
    for (var requirement : document.requirements()) {
      var key = PREFIX + "requirement." + index++ + ".";
      metadata.put(key + "kind", requirement.kind().name());
      metadata.put(key + "identity", requirement.identity());
      put(metadata, key + "version", requirement.version());
      put(metadata, key + "checksum", requirement.checksum());
    }

    var outputs = new ArrayList<Resource.Attribute>();
    for (var declaration : document.allDeclarations()) {
      var name = declaration.name();
      var key = PREFIX + "output." + name + ".";
      switch (declaration) {
        case ValueDefinition ignored -> {}
        case ReferenceStep ignored -> throw new IllegalArgumentException("Unbound input " + name);
        case ObservationDefinition definition -> {
          metadata.put(key + "identity", definition.identity());
          if (!definition.participants().isEmpty()) {
            metadata.put(key + "source", definition.participants().getFirst());
            metadata.put(key + "target", definition.participants().getLast());
          }
          outputs.add(output(name, metadata, definition.observable(), definition.geometry(),
              definition.within(), definition.metadata(), Artifact.Type.OBJECT));
        }
        case ObservationStep step -> {
          for (int i = 0; i < step.children().size(); i++) {
            var childKey = PREFIX + "output." + step.children().get(i).name() + ".";
            metadata.put(childKey + "actuatorParent", name);
            metadata.put(childKey + "position", Integer.toString(i));
          }
          put(metadata, key + "strategy", step.strategy());
          outputs.add(output(name, metadata, step.observable(), step.geometry(),
              step.within(), step.metadata(), Artifact.Type.VALUE));
          for (var call : step.computation()) {
            var port = key + "apply." + call.output() + ".";
            metadata.put(port + "implementation", call.implementation());
            metadata.put(port + "version", call.version());
            for (var argument : call.arguments()) {
              if (argument.value() instanceof PortReference ref) {
                metadata.put(port + "input." + argument.name(),
                    ref.node() + (ref.output() == null ? "" : "." + ref.output()));
              }
            }
          }
        }
      }
    }
    String selection = resource.getParameters().get(OUTPUT, String.class);
    // An unannotated invocation defaults to the final observation in document order.
    var primary = selection == null ? outputs.getLast()
        : outputs.stream().filter(port -> port.getName().equals(selection)).findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Unknown dataflow output " + selection));
    var inputs = new ArrayList<Resource.Attribute>();
    for (var input : DataflowInputs.discover(document)) {
      var attribute = port(input.name(), Artifact.Type.NUMBER);
      attribute.setOptional(true);
      inputs.add(attribute);
      var key = PREFIX + "input." + input.name() + ".";
      metadata.put(key + "type", input.type());
      metadata.put(key + "default", input.literal().value().toString());
    }
    descriptor.setInputs(inputs);
    descriptor.setOutputs(outputs);
    descriptor.setType(primary.getType());
    if (descriptor.getGeometry() == null) descriptor.setGeometry(Geometry.create("*"));
    if (descriptor.getVersion() == null) descriptor.setVersion(Version.create(document.version()));
    if (descriptor.getLocalName() == null && Urn.UNDEFINED_URN.equals(descriptor.getUrn()))
      descriptor.setLocalName(document.name());
    descriptor.getMetadata().keySet().removeIf(key -> key.startsWith(PREFIX));
    descriptor.getMetadata().putAll(metadata);
    descriptor.getMetadata().putIfAbsent(Metadata.DC_LABEL, document.name());
    descriptor.getMetadata().putIfAbsent(Metadata.DC_DESCRIPTION,
        "Recorded observations and computations from " + document.name());
    return descriptor;
  }

  private static Resource.Attribute output(
      String name, Map<String, String> metadata, String observable, String geometry, String within,
      Map<String, String> original, Artifact.Type fallback) {
    var key = PREFIX + "output." + name + ".";
    metadata.put(key + "observable", observable);
    put(metadata, key + "geometry", geometry);
    put(metadata, key + "within", within);
    new TreeMap<>(original).forEach((field, value) -> metadata.put(key + "metadata." + field, value));
    return port(name, Artifact.Type.valueOf(original.getOrDefault("artifactType", fallback.name())));
  }

  private static void put(Map<String, String> metadata, String key, String value) {
    if (value != null) metadata.put(key, value);
  }

  private static AttributeImpl port(String name, Artifact.Type type) {
    var port = new AttributeImpl();
    port.setName(name);
    port.setType(type);
    port.setIndex(-1);
    return port;
  }

  @ResourceAdapter.Encoder
  public static boolean encode(
      Resource resource, Geometry geometry, Observation target,
      Data.Builder builder, ContextScope scope, Scheduler.Event event, Urn urn) {
    if (target == null || scope == null
        || !(scope.getService(RuntimeService.class) instanceof Replayer runtime))
      throw new IllegalStateException("Dataflow replay requires a local Runtime and a target observation");
    var output = urn.getParameters().getOrDefault(OUTPUT, resource.getParameters().get(OUTPUT, String.class));
    var inputs = builder instanceof LocalResourceContextualizer.BoundBuilder local ? local : null;
    var program = DataflowInputs.bind(document(resource), name -> {
      if (inputs != null && inputs.dependencies().containsKey(name)) {
        var value = inputs.dependencies().get(name).getValue();
        if (!(value instanceof Number))
          throw new IllegalArgumentException("Dataflow input " + name + " requires a scalar number");
        return value;
      }
      if (urn.getParameters().containsKey(name)) return urn.getParameters().get(name);
      return resource.getParameters().get(name);
    });
    return runtime.replay(program, scope, geometry, target, event, output,
        inputs == null ? Map.of() : inputs.outputBindings());
  }
}
