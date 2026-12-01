package org.integratedmodelling.klab.services.runtime;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.integratedmodelling.klab.api.collections.Identifier;
import org.integratedmodelling.klab.data.DirectDataBuilder;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.digitaltwin.ProcessPlan;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.api.lang.ServiceInfo;
import org.integratedmodelling.klab.api.services.runtime.extension.KlabFunction;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.components.ContextualizerArguments;
import org.integratedmodelling.klab.runtime.language.InitializationOutputs;

public class ContextualizerExecutor extends AbstractExecutor
    implements CompiledDataflow.ContextualExecutor {

  private final ComponentRegistry componentRegistry;
  private final ServiceCall call;
  private final ProcessPlan processPlan;
  private final InitializationOutputs initializationOutputs;
  private final Set<String> optionalInputs;
  private volatile Signature signature;

  private record Signature(
      Method method, Parameter[] parameters, boolean needsBuilder, Map<Parameter, Object> settings,
      Map<Parameter, String> inputs, Map<Parameter, String> outputs, List<String> temporalOutputs,
      Map<String, Class<? extends Storage.Scanner>> scannerInputs) {}

  public ContextualizerExecutor(
      ComponentRegistry componentRegistry,
      CompiledDataflow.CallDescriptors callInfo,
      Observation observation,
      Map<String, Observation> dependencies,
      ServiceCall call,
      ContextScope scope,
      ShardExecution shardExecution) {
    this(componentRegistry, callInfo, observation, dependencies, call, scope, shardExecution,
        null, null, null);
  }

  ContextualizerExecutor(
      ComponentRegistry componentRegistry,
      CompiledDataflow.CallDescriptors callInfo,
      Observation observation,
      Map<String, Observation> dependencies,
      ServiceCall call,
      ContextScope scope,
      ShardExecution shardExecution,
      ProcessPlan processPlan,
      InitializationOutputs initializationOutputs,
      Set<String> optionalInputs) {
    super(callInfo, observation, scope, dependencies, shardExecution);
    this.componentRegistry = componentRegistry;
    this.call = call;
    this.processPlan = processPlan;
    this.initializationOutputs = initializationOutputs;
    this.optionalInputs = optionalInputs;
    var implementation = componentRegistry.implementation(callInfo.serviceInfo());
    signature = prepare(implementation == null ? null : implementation.method);
  }

  @Override
  protected List<String> gridMeanInputs() {
    var method = signature.method();
    if (method == null || method.getDeclaringClass() != org.integratedmodelling.klab.runtime.libraries.GridLibrary.class
        || !method.getName().equals("mean") || !memberQualityInputs().isEmpty()) return List.of();
    var installed = componentRegistry.implementation(callInfo.serviceInfo());
    if (installed == null || !method.equals(installed.method)) return List.of();
    var inputs = signature.inputs();
    String low = inputs.get(signature.parameters()[0]), high = inputs.get(signature.parameters()[1]);
    return low == null || high == null || low.equals(high) ? List.of() : List.of(low,high);
  }

  private Signature prepare(Method method) {
    if (method == null)
      return new Signature(null, new Parameter[0], false, Map.of(), Map.of(), Map.of(), List.of(), Map.of());
    var prototype = callInfo.serviceInfo().serviceInfo;
    var describedInputs = prototype == null ? List.<ServiceInfo.Argument>of() : prototype.listInputs();
    var declaredInputs = new HashMap<String, ServiceInfo.Argument>();
    for (var port : describedInputs) declaredInputs.put(port.getName(), port);
    var declaredOutputs = names(prototype == null ? java.util.List.of() : prototype.listOutputs());
    var dependencyNames = dependencies.keySet().stream()
        .filter(key -> !Dataflow.SELF_ID.equals(key)).toList();
    var inputs = new HashMap<Parameter, String>();
    var outputs = new HashMap<Parameter, String>();
    var scannerInputs = new HashMap<String, Class<? extends Storage.Scanner>>();
    boolean builder = false;
    var parameters = method.getParameters();
    for (var parameter : parameters) {
      builder |= Data.Builder.class.isAssignableFrom(parameter.getType());
      var input = parameter.getAnnotation(KlabFunction.Input.class);
      var output = parameter.getAnnotation(KlabFunction.Output.class);
      if (output == null) {
        String name = input == null ? parameter.getName()
            : ContextualizerArguments.portName(parameter, input.name());
        var declaredInput = declaredInputs.get(name);
        if (declaredInput != null) {
          String binding = name;
          var supplied = call.getParameters().get(name);
          boolean optional = declaredInput.isOptional()
              || input != null && input.optional()
              || optionalInputs != null && optionalInputs.contains(name);
          if (supplied instanceof Identifier reference && dependencies.containsKey(reference.getValue())) {
            binding = reference.getValue();
          } else if (!optional && !dependencies.containsKey(name) && dependencyNames.size() == 1) {
            binding = dependencyNames.getFirst();
          }
          if (optionalInputs != null && !optional && !dependencies.containsKey(binding)
              && (input == null || !input.name().isBlank())
              && parameter.getType()
                  != org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection.class)
            throw new IllegalArgumentException("Unbound required contextualizer input '" + name + "'");
          inputs.put(parameter, binding);
          var type = parameter.getType();
          if (Storage.Scanner.class.isAssignableFrom(type)) {
            scannerInputs.compute(binding, (key, current) ->
                current == null || current == Storage.Scanner.class
                    ? type.asSubclass(Storage.Scanner.class) : current);
          } else if (StorageScan.View.class.isAssignableFrom(type)
              || Storage.Shard.class.isAssignableFrom(type)) {
            scannerInputs.putIfAbsent(binding, Storage.Scanner.class);
          }
        }
      }
      if (input == null) {
        String name = output == null ? parameter.getName()
            : ContextualizerArguments.portName(parameter, output.name());
        if (declaredOutputs.contains(name)) {
          if (declaredOutputs.size() > 1 && !dependencies.containsKey(name)
              && (processPlan == null || processPlan.binding(name) == null)
              && (initializationOutputs == null || !initializationOutputs.ports().containsKey(name))
              && !Dataflow.SELF_ID.equals(name))
            throw new IllegalArgumentException("Unbound contextualizer output '" + name + "'");
          outputs.put(parameter, name);
        }
      }
    }
    if (initializationOutputs != null) {
      var writers = new java.util.HashSet<String>();
      for (var entry : outputs.entrySet()) {
        if (Storage.Scanner.class.isAssignableFrom(entry.getKey().getType())
            && !writers.add(entry.getValue()))
          throw new IllegalArgumentException("Duplicate scanner for output " + entry.getValue());
      }
      var expected = new java.util.HashSet<>(initializationOutputs.ports().keySet());
      expected.add(Dataflow.SELF_ID);
      if (!writers.equals(expected) || !declaredOutputs.equals(expected))
        throw new IllegalArgumentException("Initialization outputs differ from the admitted Java scanners");
    }
    List<String> temporalOutputs = List.of();
    if (observation.getObservable().is(SemanticType.QUALITY)) {
      temporalOutputs = List.of(Dataflow.SELF_ID);
    } else if (processPlan != null && (observation.getObservable().is(SemanticType.PROCESS)
        || observation.getObservable().is(SemanticType.EVENT))) {
      temporalOutputs = outputs.entrySet().stream()
          .filter(entry -> Storage.Scanner.class.isAssignableFrom(entry.getKey().getType()))
          .map(Map.Entry::getValue).distinct().sorted().toList();
      for (var output : temporalOutputs) {
        var binding = processPlan.binding(output);
        if (binding == null || binding.effect() == ProcessPlan.Effect.INPUT
            || binding.effect() == ProcessPlan.Effect.AFFECTED && !dependencies.containsKey(output))
          throw new IllegalArgumentException("Unbound or non-writable process output '" + output + "'");
      }
    }
    return new Signature(method, parameters, builder, ContextualizerArguments.prepare(method, call),
        Map.copyOf(inputs), Map.copyOf(outputs), temporalOutputs, Map.copyOf(scannerInputs));
  }

  private static Set<String> names(java.util.List<ServiceInfo.Argument> ports) {
    return ports.stream().map(ServiceInfo.Argument::getName).collect(Collectors.toUnmodifiableSet());
  }

  @Override
  protected Map<Parameter, Object> typedSettings() { return signature.settings(); }

  @Override
  protected String inputPort(Parameter parameter) { return signature.inputs().get(parameter); }

  @Override
  protected String outputPort(Parameter parameter) { return signature.outputs().get(parameter); }

  @Override
  protected List<String> temporalOutputPorts() {
    return signature.temporalOutputs();
  }

  @Override
  protected Class<? extends Storage.Scanner> inputScannerClass(String name) {
    return signature.scannerInputs().getOrDefault(name, Storage.Scanner.class);
  }

  @Override
  protected boolean needsTemporalInputScanner(String name) {
    return signature.scannerInputs().containsKey(name);
  }

  @Override
  protected boolean temporalReadsOnly() {
    return processPlan != null && observation.getObservable().is(SemanticType.PROCESS)
        && !signature.scannerInputs().isEmpty();
  }

  @Override
  protected void validateInputBindings(Map<String, java.util.List<Storage.Scanner>> scanners) {
    var method = signature.method();
    if (method == null) return;
    for (var parameter : signature.parameters()) {
      var binding = inputPort(parameter);
      if (binding != null && scanners.containsKey(binding))
        for (var scanner : scanners.get(binding))
          adaptObservationArgument(parameter, dependencies.get(binding), scanner);
      else if (outputPort(parameter) != null && observation.getObservable().is(SemanticType.QUALITY)
          && Storage.Scanner.class.isAssignableFrom(parameter.getType())) {
        var nativeType =
            observation.getContextualizationData().getNativeShardingStrategy().getDataType();
        org.integratedmodelling.klab.api.data.StorageScan.operation(
            nativeType,
            org.integratedmodelling.klab.api.data.StorageScan.type(
                parameter.getType().asSubclass(Storage.Scanner.class), nativeType),
            org.integratedmodelling.klab.api.data.StorageScan.Precision.ALLOW_FLOAT_NARROWING);
      }
    }
  }

  @Override
  protected boolean run(
      Scheduler.Event event,
      Map<String, Storage.Scanner> scanners,
      ContextScope scope,
      RuntimeService.ContextualizationScope contextualizationScope) {

    if (!memberQualityInputs().isEmpty()) {
      var actual = componentRegistry.implementation(callInfo.serviceInfo());
      for (var entry : memberQualityInputs().entrySet()) {
        if (actual == null
            || !MemberQualityConsumerSupport.supports(actual.method, entry.getKey())
            || !MemberQualityConsumerSupport.supports(componentRegistry, call, entry.getKey()))
          throw new IllegalStateException(
              "Installed collection consumer changed before invocation");
        MemberQualityResolution.requireForConsumption(entry.getValue(), scope);
      }
    }

    var invocationGeometry =
        contextualizationScope instanceof ContextualizationScopeImpl local
            ? local.executionGeometry()
            : null;
    var outputScanner = scanners.get(Dataflow.SELF_ID);
    if (outputScanner == null && !signature.temporalOutputs().isEmpty())
      outputScanner = scanners.get(signature.temporalOutputs().getFirst());
    var geometry = invocationGeometry == null ? observation.getGeometry() : invocationGeometry;
    if (outputScanner != null) {
      if (event != null && event.getBoundary() != Scheduler.Event.Boundary.NONE
          && event.getEvent() != null && !signature.temporalOutputs().isEmpty()) {
        geometry = StorageScan.parseGeometry(outputScanner.view().partition().geometry());
      } else {
        geometry = outputScanner.shard().getGeometry();
      }
    }
    geometry = TemporalGeometry.localize(geometry, event);

    var implementation = componentRegistry.implementation(callInfo.serviceInfo());
    if (implementation == null || implementation.method == null
        || !callInfo.serviceInfo().staticMethod && implementation.mainClassInstance == null) {
      cause = new IllegalStateException("No local Java method or receiver for " + call.getUrn());
      return false;
    }
    if (!implementation.method.equals(signature.method())) signature = prepare(implementation.method);
    var builder = signature.needsBuilder()
        ? new DirectDataBuilder(observation.getName(), null, observation, scope, null, true) : null;
    var arguments = matchArguments(
        implementation.method, signature.parameters(), callInfo.resource(), geometry, builder,
        scanners, observation, observation.getObservable(),
        callInfo.resource() == null ? null : Urn.of(callInfo.resource().getUrn()),
        call.getParameters(), call, null, null, null, event, scope,
        contextualizationScope instanceof ContextualizationScopeImpl local
            ? local.temporalReferences(dependencies) : dependencies);

    try {
      var receiver = callInfo.serviceInfo().staticMethod ? null : implementation.mainClassInstance;
      if (Boolean.FALSE.equals(implementation.method.invoke(receiver, arguments.toArray())))
        return false;
    } catch (Exception e) {
      cause = e instanceof java.lang.reflect.InvocationTargetException invocation
              && invocation.getCause() != null ? invocation.getCause() : e;
      return false;
    }
    if (builder != null) {
      observation.getNotifications().addAll(builder.getNotifications());
      if (org.integratedmodelling.klab.api.utils.Utils.Notifications.hasErrors(
          builder.getNotifications())) return false;
      var activityMetadata = builder.getActivityMetadata();
      if (!activityMetadata.isEmpty()) {
        if (!(contextualizationScope instanceof ContextualizationScopeImpl local))
          throw new IllegalStateException("Activity metadata requires a local contextualization");
        local.collectActivityMetadata(activityMetadata, scope);
      }
      var cessations = builder.getCessations();
      if (!cessations.isEmpty()) contextualizationScope.reportCessations(cessations, scope);
      var outcomes = builder.getObjects().stream().map(Data.Builder::getObservation).toList();
      contextualizationScope.getOutcomes().addAll(outcomes);
      // Transactional HAS_CHILD registration owns the cumulative count and rollback.
    }
    return true;
  }

  @Override
  public boolean validate() {
    // TODO validate service call, return types etc.
    return true;
  }
}
