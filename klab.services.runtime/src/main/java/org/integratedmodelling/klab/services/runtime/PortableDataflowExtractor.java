package org.integratedmodelling.klab.services.runtime;

import java.math.BigDecimal;
import java.util.*;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Contextualization;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument.*;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocumentBuilder;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.RuntimeService.CoreFunctor;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.DataflowExtractor;
import org.integratedmodelling.klab.runtime.language.DataflowSource;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j;
import org.integratedmodelling.klab.services.runtime.neo4j.ReconstructionSnapshot;

/** Reconstruct the recorded finite computation. No catalog, model or implementation discovery. */
public final class PortableDataflowExtractor implements DataflowExtractor {
  @Override
  public Draft extract(KnowledgeGraph graph, ContextScope scope, Request request) {
    String token = null;
    try {
      if (!(graph instanceof KnowledgeGraphNeo4j nativeGraph))
        throw new IllegalArgumentException("snapshot_incomplete: requires a native committed graph");
      var snapshot = nativeGraph.reconstructionSnapshot(scope);
      token = snapshot.token();
      return new Draft(document(snapshot, request), token, List.of());
    } catch (IllegalStateException | IllegalArgumentException failure) {
      String message = String.valueOf(failure.getMessage());
      int split = message.indexOf(':');
      String code = split > 0 && message.substring(0, split).matches("[a-z_]+")
          ? message.substring(0, split) : "unsupported_document_field";
      return new Draft(null, token, List.of(new Diagnostic(Severity.ERROR, code, null, message)));
    }
  }

  static DataflowDocument document(ReconstructionSnapshot snapshot, Request request) {
    if (request.mode() != Mode.REPLAY)
      throw new IllegalArgumentException("unsupported_document_field: only finite replay is supported");
    if (request.snapshot() != null && !snapshot.token().equals(request.snapshot()))
      throw new IllegalStateException("snapshot_incomplete: committed graph changed");
    var builder = new DataflowDocumentBuilder(request.name(), request.version(), request.mode());
    var symbols = new HashMap<Long, String>();
    var names = new HashSet<String>();
    var requirements = new LinkedHashSet<Requirement>();
    if (snapshot.worldview() != null && !snapshot.worldview().isBlank())
      requirements.add(new Requirement(RequirementKind.WORLDVIEW, snapshot.worldview(), null, null));

    var entries = new LinkedHashMap<Long, ReconstructionSnapshot.Entry>();
    record Owner(long parent, String port) {}
    var owners = new HashMap<Long, Owner>();
    var targets = new HashSet<Long>();
    var roots = new HashSet<>(request.rootActivityUrns());
    var missing = new HashSet<>(roots);
    for (var entry : snapshot.entries()) {
      long id = entry.observation().getId();
      if (entries.put(id, entry) != null)
        throw new IllegalStateException("unsupported_document_field: repeated execution");
      if (roots.isEmpty() || roots.contains(entry.rootUrn())) {
        targets.add(id);
        missing.remove(entry.rootUrn());
      }
      for (var child : entry.children())
        if (owners.putIfAbsent(child.observationId(), new Owner(id, child.name())) != null)
          throw new IllegalStateException("missing_binding: multiple actuator parents for " + child.name());
    }
    if (!missing.isEmpty()) throw new IllegalArgumentException("missing_binding: unknown submission");
    // Bearers precede their children while call arguments can point into a nested plan.
    // Close partial requests in both directions without revisiting shared producers.
    if (!roots.isEmpty()) {
      var pending = new ArrayDeque<>(targets);
      while (!pending.isEmpty()) {
        var entry = entries.get(pending.remove());
        if (entry == null) throw new IllegalArgumentException("unresolved_reference: missing prerequisite");
        var owner = owners.get(entry.observation().getId());
        if (owner != null && targets.add(owner.parent())) pending.add(owner.parent());
        if (!roots.contains(entry.rootUrn()) && request.externalReferences() != ExternalReferences.INCLUDE_PRODUCERS)
          throw new IllegalArgumentException("unresolved_reference: partial export needs an external binding");
        if (entry.contextId() != null && targets.add(entry.contextId())) pending.add(entry.contextId());
        for (var endpoint : entry.observation().getParticipants())
          if (targets.add(endpoint.getId())) pending.add(endpoint.getId());
        for (var input : entry.dependencies())
          if (targets.add(input.observationId())) pending.add(input.observationId());
      }
    }
    // Allocate all local names before lowering parent calls that reference their children.
    for (var entry : entries.values()) {
      var observation = entry.observation();
      if (!targets.contains(observation.getId())) continue;
      var plan = entry.actuator();
      var identity = identity(observation);
      var suggested = (plan == null || plan.getComputation().isEmpty()) && identity != null
          ? ObservationImpl.nameFromIdentity(identity)
          : plan != null && plan.getName() != null ? plan.getName() : observation.getObservable().getName();
      symbols.put(observation.getId(), unique(names, suggested == null ? "item" : suggested));
    }
    var declarations = new LinkedHashMap<Long, Declaration>();
    for (var entry : entries.values()) {
      var observation = entry.observation();
      if (!targets.contains(observation.getId())) continue;
      var name = symbols.get(observation.getId());
      var plan = entry.actuator();
      var observable = observation.getObservable();
      if (observable == null || observable.getUrn() == null || observation.getGeometry() == null)
        throw new IllegalStateException("missing_binding: missing observable or geometry");
      if (observation instanceof ObservationImpl impl && partial(impl.getResolvedCoverage())
          || plan instanceof ActuatorImpl actuator && partial(actuator.getResolvedCoverage()))
        throw new IllegalStateException("unsupported_document_field: partial execution coverage");
      var geometry = Geometry.forTransport(observation.getGeometry()).encode();
      var within = entry.contextId() == null ? null : symbol(symbols, entry.contextId());
      var identity = identity(observation);
      var metadata = new TreeMap<String, String>();
      if (observation instanceof ObservationImpl impl && impl.getPerceivedGeometry() != null)
        metadata.put("perceives", Geometry.forTransport(impl.getPerceivedGeometry()).encode());
      if (identity != null) metadata.put("identity", identity);
      if (observation.getName() != null && !Objects.equals(observation.getName(), observation.getUrn()))
        metadata.put("name", observation.getName());
      if (observable.getArtifactType() != null) metadata.put("artifactType", observable.getArtifactType().name());
      if (observable.getUnit() != null) metadata.put("unit", observable.getUnit().toString());
      if (observable.getSemantics() != null) {
        metadata.put("semantics", observable.getSemantics().getUrn());
        metadata.put("semanticTypes", String.join(", ", observable.getSemantics().getType().stream()
            .map(Enum::name).sorted().toList()));
      }
      if (observable.getStatedName() != null) metadata.put("statedName", observable.getStatedName());
      if (observable.getReferenceName() != null) metadata.put("referenceName", observable.getReferenceName());
      if (observable.getNamespace() != null) metadata.put("namespace", observable.getNamespace());
      if (observable.getContextualization() != null)
        metadata.put("contextualization", observable.getContextualization().name());
      if (observable.isOptional()) metadata.put("optional", "true");
      if (snapshot.worldview() != null) metadata.put("worldview", snapshot.worldview());
      PortableValues.describe(observation, plan, metadata);
      if (plan != null) {
        if (plan.getExecutionRole() != Actuator.ExecutionRole.INITIALIZATION
            || plan.getActuatorType() == Actuator.Type.UPDATE
            || !plan.getOccurrenceSchedules().isEmpty() || plan.getEffect() != Actuator.Effect.OBSERVATION)
          throw new IllegalStateException("unsupported_document_field: scheduled or semantic update");
        if (plan.getData().get(Actuator.PRODUCING_MODELS_KEY) instanceof List<?> models) {
          int i = 0;
          for (var model : models) if (model instanceof String urn && !urn.isBlank())
            metadata.put(++i == 1 ? "model" : "model." + i, urn);
        }
      }
      var owner = owners.get(observation.getId());
      if (owner != null && !name.equals(owner.port())) metadata.put("port", owner.port());
      if (plan == null || plan.getComputation().isEmpty() && entry.children().isEmpty()) {
        // A successful optional change request can register an observation with no writer.
        // Keep its existence without turning absence of a model into full coverage on replay.
        if (entry.noModel() && observation.getResolvedCoverage() == 0)
          metadata.put("resolutionOutcome", "NO_MODEL");
        if (observable.is(SemanticType.QUALITY) && observation.getValue() == null)
          throw new IllegalStateException("missing_binding: missing supplied value for " + name);
        if (!entry.dependencies().isEmpty())
          throw new IllegalStateException("missing_binding: no computation for dependent " + name);
        declarations.put(observation.getId(), new ObservationDefinition(name, observable.getUrn(),
            identity == null ? request.name() + ":" + name : identity, within, geometry,
            observation.getValue() == null ? null : literal(observation.getValue()), metadata,
            observation.getParticipants().stream().map(p -> symbol(symbols, p.getId())).toList()));
        continue;
      }
      if (!observation.getParticipants().isEmpty())
        throw new IllegalStateException("unsupported_document_field: computed relationship");
      if (observable.getSemantics() != null && observable.getSemantics().isCollective()
          && observable.getContextualization() != Contextualization.INSTANTIATION)
        throw new IllegalStateException("unsupported_document_field: unsupported collective computation");
      if (plan.getComputation().isEmpty() && !entry.children().equals(entry.dependencies()))
        throw new IllegalStateException("missing_binding: group has unbound reference inputs " + name);
      var calls = new ArrayList<Apply>();
      for (var call : plan.getComputation()) {
        int index = calls.size();
        var version = plan.getData().get("replayVersion." + index);
        if (!(version instanceof String pin) || pin.isBlank() || pin.equals(Version.ANY_VERSION.toString()))
          throw new IllegalStateException("missing_implementation_version: " + call.getUrn());
        var arguments = new ArrayList<Argument>();
        var used = new HashSet<String>();
        if (index == 0) {
          for (var input : entry.dependencies()) {
            var port = argumentName(input.name(), used, metadata, index);
            arguments.add(new Argument(port, new PortReference(symbol(symbols, input.observationId()), null)));
          }
        }
        var preset = CoreFunctor.classify(call);
        if (preset != null && !DataflowReplay.supports(preset))
          throw new IllegalStateException("unsupported_document_field: " + call.getUrn());
        for (var parameter : call.getParameters().entrySet()) {
          var key = parameter.getKey();
          var raw = parameter.getValue();
          if (preset == CoreFunctor.URN_RESOLVER && key.equals("urns")) {
            if (!(raw instanceof Collection<?> urns) || urns.isEmpty())
              throw new IllegalStateException("missing_binding: missing resource URNs on " + name);
            for (var item : urns) {
              var urn = item instanceof Urn u ? u.toInvocationString() : item instanceof String s ? s : null;
              if (urn == null || urn.isBlank())
                throw new IllegalStateException("missing_binding: invalid resource URN on " + name);
              requirements.add(new Requirement(RequirementKind.RESOURCE, urn, null, null));
              arguments.add(new Argument(unique(used, "resource_urn"), new Text(urn)));
            }
            continue;
          }
          String arg = argumentName(key, used, metadata, index);
          var constant = unique(names, name + "_" + arg);
          var definition = PortableValues.constant(constant, raw);
          builder.add(definition);
          arguments.add(new Argument(arg, new PortReference(constant, null)));
        }
        calls.add(new Apply(call.getUrn(), pin, arguments, "result_" + (index + 1)));
      }
      declarations.put(observation.getId(), new ObservationStep(name, observable.getUrn(), within, plan.getStrategyUrn(),
          geometry, calls, metadata));
    }
    requirements.forEach(builder::require);
    for (var entry : declarations.entrySet()) {
      if (!owners.containsKey(entry.getKey()))
        builder.add(nest(entry.getKey(), entries, declarations));
    }
    return builder.build();
  }

  private static String identity(org.integratedmodelling.klab.api.knowledge.observation.Observation observation) {
    var identity = ObservationImpl.logicalUrn(observation.getUrn());
    if (identity != null && (identity.isBlank() || identity.equals(observation.getUrn())
        && identity.endsWith("." + observation.getId()))) return null;
    return identity;
  }

  private static Declaration nest(long id, Map<Long, ReconstructionSnapshot.Entry> entries,
      Map<Long, Declaration> declarations) {
    var declaration = declarations.get(id);
    var children = entries.get(id).children();
    if (children.isEmpty()) return declaration;
    var step = (ObservationStep) declaration;
    var nested = new ArrayList<ObservationStep>();
    for (var child : children) {
      if (!(nest(child.observationId(), entries, declarations) instanceof ObservationStep producer))
        throw new IllegalStateException("missing_binding: child has no computation " + child.name());
      nested.add(producer);
    }
    return new ObservationStep(step.name(), step.observable(), step.within(), step.strategy(),
        step.geometry(), step.computation(), step.metadata(), nested);
  }

  private static boolean partial(double coverage) {
    return coverage > 0 && coverage < 1;
  }

  private static String symbol(Map<Long, String> symbols, long id) {
    var name = symbols.get(id);
    if (name == null) throw new IllegalStateException("unresolved_reference: missing prerequisite");
    return name;
  }

  private static String argumentName(String name, Set<String> used, Map<String, String> metadata, int index) {
    var local = unique(used, name);
    if (!local.equals(name)) metadata.put("argument." + index + "." + local, name);
    return local;
  }

  private static String unique(Set<String> used, String proposed) {
    String base = DataflowSource.localName(proposed);
    String name = base;
    for (int i = 2; !used.add(name); i++) name = base + "_" + i;
    return name;
  }

  static Value literal(Object value) {
    return switch (value) {
      case String text -> new Text(text);
      case Boolean bool -> new BooleanValue(bool);
      case Number number -> new NumberValue(new BigDecimal(number.toString()));
      default -> throw new IllegalArgumentException("unsupported_document_field: supplied value");
    };
  }
}
