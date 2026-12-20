package org.integratedmodelling.klab.services.runtime;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.common.runtime.DataflowImpl;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Contextualization;
import org.integratedmodelling.klab.api.knowledge.InstantiationResolution;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument.*;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.RuntimeService.CoreFunctor;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;

/** Per-invocation bindings. Neither graph identities nor selected model admissions survive import. */
final class DataflowReplay {
  private final RuntimeService runtime;
  private final ServiceContextScope scope;
  private final Map<String, Object> constants = new HashMap<>();
  private final Map<String, Observation> outputs = new LinkedHashMap<>();
  private final Map<String, Observable> meanings = new HashMap<>();
  private final Map<String, String> ports = new HashMap<>();
  private final Set<String> checked = new HashSet<>();

  DataflowReplay(RuntimeService runtime, ServiceContextScope scope) {
    this.runtime = runtime;
    this.scope = scope;
  }

  /** Delay binding until registration has assigned the destination identity and native parent. */
  record Recorded(String name, ObservationStep step, List<ServiceCallImpl> calls,
                  Map<String, Observation> inputs, boolean unresolved, List<Node> children) implements InstantiationPlanning.Planner {
    @Override public InstantiationResolution.Mode mode() { return InstantiationResolution.Mode.NONE; }

    @Override
    public CompletableFuture<Dataflow> plan(Observation child, ServiceContextScope execution) {
      var flow = InstantiationPlanning.acknowledgment(child);
      if (unresolved && flow instanceof DataflowImpl acknowledgment) {
        acknowledgment.setResolvedCoverage(0);
        acknowledgment.setResolutionOutcome(Dataflow.ResolutionOutcome.NO_MODEL);
      }
      var root = (ActuatorImpl) flow.getComputation().getFirst();
      // Reserve all producer identities before resolving references to sibling actuators.
      allocate(execution);
      configure(root, child);
      return CompletableFuture.completedFuture(flow);
    }

    private void allocate(ServiceContextScope execution) {
      for (var node : children) {
        var observation = (ObservationImpl) node.observation();
        if (!node.attached()) {
          observation.setId(execution.getNextObservationId());
          observation.setParentId(node.bearer() == null ? 0 : node.bearer().getId());
          execution.registerProvisionalObservation(observation);
        }
        node.recorded().allocate(execution);
      }
    }

    private void configure(ActuatorImpl root, Observation child) {
      root.setName(name);
      if (calls.isEmpty()) root.getData().put(InstantiationPlanning.ACKNOWLEDGMENT, true);
      if (!calls.isEmpty()) {
        root.getData().remove(InstantiationPlanning.ACKNOWLEDGMENT);
        root.getComputation().addAll(calls);
      }
      if (step != null) {
        if (child.getObservable().getContextualization() == Contextualization.INSTANTIATION) {
          // Run the original producer once. Each new member is an acknowledgment, not a
          // request to rediscover the original model in the destination catalog.
          var policy = new InstantiationResolution.Declaration(null, InstantiationResolution.Mode.NONE,
              Annotation.of(InstantiationResolution.ANNOTATION, Annotation.VALUE_PARAMETER_KEY, "none"));
          var encoded = org.integratedmodelling.klab.utilities.Utils.Json.asString(policy);
          for (int i = 0; i < calls.size(); i++)
            root.getData().put(InstantiationResolution.DATA_PREFIX + i, encoded);
        }
        root.setStrategyUrn(step.strategy());
        root.setShardingStrategy(PortableValues.sharding(step.metadata()));
        root.setAnnotations(PortableValues.annotations(step.metadata().get("callAnnotations")));
        step.metadata().forEach((key, value) -> {
          if (key.startsWith(Actuator.OPTIONAL_INPUTS_KEY)) root.getData().put(key, PortableValues.parse(value));
        });
        var producers = new LinkedHashMap<String, ActuatorImpl>();
        var aliases = new IdentityHashMap<Observation, String>();
        inputs.forEach((alias, input) -> aliases.putIfAbsent(input, alias));
        for (var node : children) {
          var observation = node.observation();
          var plan = new ActuatorImpl();
          plan.setId(observation.getId());
          plan.setObservation(observation);
          plan.setActuatorType(Actuator.Type.OBSERVE);
          plan.setType(observation.getObservable().getArtifactType());
          plan.setCoverage(Geometry.forTransport(observation.getGeometry()));
          node.recorded().configure(plan, observation);
          var port = node.recorded().step().metadata().getOrDefault("port", aliases.getOrDefault(observation, node.name()));
          plan.setName(port);
          if (producers.put(port, plan) != null)
            throw new IllegalArgumentException("Duplicate actuator port " + port);
        }
        inputs.forEach((alias, input) -> {
          var producer = producers.remove(alias);
          if (producer != null) {
            if (producer.getObservation() != input)
              throw new IllegalArgumentException("Conflicting child binding " + alias);
            root.getChildren().add(producer);
            return;
          }
          var ref = new ActuatorImpl();
          ref.setActuatorType(Actuator.Type.REFERENCE);
          ref.setName(alias);
          ref.setId(input.getId());
          ref.setObservation(input);
          ref.setType(input.getObservable().getArtifactType());
          ref.setCoverage(input.getGeometry());
          root.getChildren().add(ref);
        });
        root.getChildren().addAll(producers.values());
        root.setChildrenCount(root.getChildren().size());
      }
    }
  }

  private record Node(String name, Observation bearer, Observation observation, Recorded recorded,
                      boolean attached) {}

  Map<String, Observation> run(DataflowDocument document, Geometry override, Observation target,
      Scheduler.Event event, String requested, Map<String, String> aliases) {
    if (document.mode() != Mode.REPLAY) throw new IllegalArgumentException("Expected replay mode");
    for (var requirement : document.requirements()) {
      if (requirement.version() != null || requirement.checksum() != null
          || requirement.kind() != RequirementKind.RESOURCE && requirement.kind() != RequirementKind.WORLDVIEW)
        throw new IllegalArgumentException("Unsupported pinned requirement " + requirement.identity());
    }
    var selected = target == null ? null : select(document, target, requested, aliases);
    String parent = selected instanceof ObservationStep step ? step.within() : null;
    var declarations = document.allDeclarations();
    for (var declaration : declarations) {
      var name = declaration.name();
      if (declaration instanceof ValueDefinition constant) {
        constants.put(name, PortableValues.read(constant.type(), constant.value()));
        continue;
      }
      String within, semantics, support;
      Map<String, String> metadata;
      var step = declaration instanceof ObservationStep s ? s : null;
      if (step != null) {
        if (step.computation().isEmpty() && step.children().isEmpty()) throw new IllegalArgumentException("Missing computation on " + name);
        within = step.within();
        semantics = step.observable();
        support = step.geometry();
        metadata = step.metadata();
      } else if (declaration instanceof ObservationDefinition definition) {
        within = definition.within();
        semantics = definition.observable();
        support = definition.geometry();
        metadata = definition.metadata();
      } else throw new IllegalArgumentException("Unbound external input " + name);

      Observation bound = declaration == selected ? target : null;
      if (name.equals(parent) && (declaration instanceof ObservationDefinition
          || step != null && step.computation().isEmpty()) && scope.getContextObservation() != null)
        bound = scope.getContextObservation();
      var observable = bound == null ? meaning(aliases.getOrDefault(name, semantics)) : bound.getObservable();
      compatible(name, observable, metadata);
      if (bound == null) {
        Geometry geometry = override != null ? override : support != null ? Geometry.create(support)
            : within == null ? null : outputs.get(within).getGeometry();
        if (geometry == null || geometry.isEmpty()) throw new IllegalArgumentException("Missing geometry for " + name);
        var builder = scope.observation(observable).geometry(geometry);
        if (metadata.containsKey("perceives"))
          builder.geometry(override != null ? override : Geometry.create(metadata.get("perceives")),
              Observation.GeometryRelationship.PERCEIVES);
        if (declaration instanceof ObservationDefinition definition) {
          builder.identity(identity(document, definition.identity()));
          if (!definition.participants().isEmpty())
            builder.between(outputs.get(definition.participants().getFirst()),
                outputs.get(definition.participants().getLast()));
          if (definition.value() != null) builder.value(PortableValues.read("", definition.value()));
        } else if (metadata.containsKey("identity")) builder.identity(identity(document, metadata.get("identity")));
        metadata.forEach((key, text) -> {
          if (key.startsWith("property.") && PortableValues.property(key.substring(9)))
            builder.metadata(key.substring(9), PortableValues.parse(text));
        });
        PortableValues.annotations(metadata.get("annotations")).forEach(builder::withAnnotation);
        bound = builder.build();
        if (bound.isEmpty()) throw new IllegalArgumentException("Invalid observation " + name + " " + bound.getNotifications());
        if (bound instanceof ObservationImpl impl) impl.setName(metadata.getOrDefault("name", name));
      }
      outputs.put(name, bound);
      if (step != null && !step.computation().isEmpty())
        ports.put(name, step.computation().getLast().output());
    }
    var nodes = new ArrayList<Node>();
    for (var declaration : document.declarations()) {
      if (!(declaration instanceof ValueDefinition)) nodes.add(assemble(declaration, target, nodes));
    }
    if (outputs.isEmpty()) throw new IllegalArgumentException("No outputs");
    for (var alias : aliases.keySet())
      if (!outputs.containsKey(alias)) throw new IllegalArgumentException("Unknown model output " + alias);
    // All symbols, versions, meanings and physical output types are checked before staging work.
    for (var node : nodes) {
      var execution = node.attached() ? scope : scope.within(node.bearer());
      if (node.attached()) {
        var recorded = node.recorded();
        if (recorded.calls().isEmpty() && recorded.children().isEmpty()) continue;
        var flow = recorded.plan(node.observation(), execution).join();
        var compiled = new CompiledDataflow(runtime, node.observation(), execution, flow);
        var root = flow.getComputation().getFirst();
        if (!compiled.executeEmbedded(root, target, event, execution))
          throw new IllegalStateException("Dataflow target failed: " + node.name());
      } else {
        var result = runtime.submitRecorded(node.observation(), execution, node.recorded());
        if (result != node.observation() || result.isEmpty())
          throw new IllegalStateException("Replay failed or identity already exists: " + node.name());
      }
    }
    return Collections.unmodifiableMap(outputs);
  }

  /** Build one plan per submission. An outer adapter already owns its bound target and context. */
  private Node assemble(Declaration declaration, Observation target, List<Node> submissions) {
    var name = declaration.name();
    var bound = outputs.get(name);
    var attached = bound == target || bound == scope.getContextObservation();
    String within;
    Recorded recorded;
    if (declaration instanceof ObservationStep step) {
      within = step.within();
      var children = new ArrayList<Node>();
      for (var child : step.children()) {
        var node = assemble(child, target, submissions);
        // An existing target cannot become a new dependent of a freshly allocated parent.
        // Execute only that bound branch inline, leaving its siblings with their own plan.
        if (node.attached() && !attached) submissions.add(node);
        else children.add(node);
      }
      recorded = lower(step, children);
    } else {
      var definition = (ObservationDefinition) declaration;
      within = definition.within();
      if (bound.getObservable().is(SemanticType.QUALITY)) {
        if (definition.value() == null) throw new IllegalArgumentException("Missing supplied quality value for " + name);
        var call = new ServiceCallImpl(CoreFunctor.CONSTANT_RESOLVER.getServiceCallName(),
            "value", PortableValues.read("", definition.value()));
        recorded = new Recorded(name, null, List.of(call), Map.of(), false, List.of());
      } else {
        recorded = new Recorded(name, null, List.of(), Map.of(),
            "NO_MODEL".equals(definition.metadata().get("resolutionOutcome")), List.of());
      }
    }
    return new Node(name, within == null ? null : outputs.get(within), bound, recorded, attached);
  }

  private static Urn identity(DataflowDocument document, String original) {
    // The observation builder requires a namespace even for a document-local identity.
    return Urn.of(original.contains(":") ? original : document.name() + ":" + original);
  }

  private static Declaration select(DataflowDocument document, Observation target, String requested,
      Map<String, String> aliases) {
    String name = requested;
    if (name == null) for (var entry : aliases.entrySet())
      if (entry.getValue().equals(target.getObservable().getUrn())) {
        if (name != null) throw new IllegalArgumentException("Ambiguous output binding");
        name = entry.getKey();
      }
    if (name == null) name = target.getObservable().getStatedName();
    Declaration last = null;
    for (var declaration : document.allDeclarations()) {
      if (declaration instanceof ValueDefinition) continue;
      if (declaration.name().equals(name)) return declaration;
      if (name == null && declaration.name().equals(target.getObservable().getName())) return declaration;
      last = declaration;
    }
    if (name == null && last != null) return last;
    throw new IllegalArgumentException("Unknown dataflow output " + name);
  }

  private static void compatible(String name, Observable observable, Map<String, String> metadata) {
    if ("INSTANTIATION".equals(metadata.get("contextualization"))
        && observable.getContextualization() != Contextualization.INSTANTIATION)
      throw new IllegalArgumentException("Expected an instantiator for " + name);
    if (metadata.containsKey("artifactType") && !Artifact.Type.isCompatible(
        observable.getArtifactType(), Artifact.Type.valueOf(metadata.get("artifactType"))))
      throw new IllegalArgumentException("Incompatible artifact for " + name);
    if (metadata.containsKey("unit") && !metadata.get("unit").equals(Objects.toString(observable.getUnit(), "")))
      throw new IllegalArgumentException("Unit conversion is required for " + name);
  }

  private Observable meaning(String source) {
    var observable = meanings.computeIfAbsent(source,
        key -> scope.getService(Reasoner.class).resolveObservable(key));
    if (observable == null || observable.getSemantics() == null)
      throw new IllegalArgumentException("Cannot bind observable " + source);
    return observable;
  }

  static boolean supports(CoreFunctor implementation) {
    return implementation == CoreFunctor.CONSTANT_RESOLVER
        || implementation == CoreFunctor.EXPRESSION_RESOLVER
        || implementation == CoreFunctor.ADAPTER_RESOLVER
        || implementation == CoreFunctor.URN_RESOLVER;
  }

  private Recorded lower(ObservationStep step, List<Node> children) {
    var inputs = new LinkedHashMap<String, Observation>();
    var calls = new ArrayList<ServiceCallImpl>();
    for (var apply : step.computation()) {
      var call = new ServiceCallImpl(apply.implementation());
      var preset = CoreFunctor.classify(call);
      if (preset != null) {
        if (!apply.version().equals(Version.CURRENT) || !supports(preset))
          throw new IllegalArgumentException("Unsupported core implementation " + apply.implementation()
              + "@" + apply.version());
      } else {
        call.setRequiredVersion(Version.create(apply.version()));
        if (checked.add(apply.implementation() + "@" + apply.version())
            && runtime.getComponentRegistry().resolveServiceCall(call.getUrn(), call.getRequiredVersion())
                .stream().noneMatch(owner -> owner.version().toString().equals(apply.version())))
          throw new IllegalArgumentException("Missing implementation " + apply.implementation() + "@" + apply.version());
      }
      var urns = new ArrayList<String>();
      for (var argument : apply.arguments()) {
        String key = step.metadata().getOrDefault("argument." + calls.size() + "." + argument.name(), argument.name());
        Object value;
        if (argument.value() instanceof PortReference ref) {
          if (constants.containsKey(ref.node())) value = constants.get(ref.node());
          else {
            var source = outputs.get(ref.node());
            if (source == null || ref.output() != null && !ref.output().equals(ports.get(ref.node())))
              throw new IllegalArgumentException("Only a completed observation can supply " + ref);
            var prior = inputs.putIfAbsent(key, source);
            if (prior != null && prior != source) throw new IllegalArgumentException("Conflicting input " + key);
            continue;
          }
        } else if (argument.value() instanceof ObservableValue semantic) value = meaning(semantic.observable());
        else value = PortableValues.read("", argument.value());
        if (preset == CoreFunctor.URN_RESOLVER && key.matches("resource_urn(_[0-9]+)?") && value instanceof String urn)
          urns.add(urn);
        else if (call.getParameters().putIfAbsent(key, value) != null)
          throw new IllegalArgumentException("Duplicate parameter " + key);
      }
      if (preset == CoreFunctor.URN_RESOLVER) {
        if (urns.isEmpty()) throw new IllegalArgumentException("Missing resource URN");
        call.getParameters().put("urns", urns);
      } else if (preset == CoreFunctor.ADAPTER_RESOLVER) {
        if (!(call.getParameters().get("value") instanceof ObservationImpl.ContextualizationDataImpl supplied))
          throw new IllegalArgumentException("Missing adapter definition");
        supplied.setServiceId(runtime.serviceId());
      }
      calls.add(call);
    }
    return new Recorded(step.name(), step, calls, inputs, false, children);
  }
}
