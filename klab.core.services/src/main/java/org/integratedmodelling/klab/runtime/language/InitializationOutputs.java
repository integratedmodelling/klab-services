package org.integratedmodelling.klab.runtime.language;

import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import java.util.LinkedHashMap;
import java.util.Map;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.Model;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.ServiceInfo;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;

/** Secondary outputs of one admitted initialization computation. */
public record InitializationOutputs(String model, Map<String, Observable> ports) {
  public static final String DATA_KEY = "klab.initialization.outputs";

  public static InitializationOutputs fromModel(Model model, Observable target, ServiceInfo prototype) {
    var declared = model.getObservables();
    if (declared.size() < 2 || model.getNamespace() == null || model.getNamespace().isBlank()
        || model.getComputation().size() != 1
        || !ValueOperatorPlan.compatible(target, declared.getFirst())
        || !declared.getFirst().getSemantics().equals(target.getSemantics())
        || prototype.listOutputs().stream().noneMatch(port -> Dataflow.SELF_ID.equals(port.getName())))
      throw new IllegalArgumentException(
          "Secondary initialization requires one Java computation of the saved model's primary quality");
    var named = new LinkedHashMap<String, Observable>();
    for (var output : declared.subList(1, declared.size())) {
      if (output.getStatedName() != null && named.putIfAbsent(output.getStatedName(), output) != null)
        throw new IllegalArgumentException("Duplicate modeled output " + output.getStatedName());
    }
    var inputs = new java.util.HashSet<String>();
    for (var input : model.getDependencies()) inputs.add(input.getStatedName());
    var ports = new LinkedHashMap<String, Observable>();
    for (var output : prototype.listOutputs()) {
      var name = output.getName();
      if (Dataflow.SELF_ID.equals(name)) continue;
      if (!named.containsKey(name) || inputs.contains(name) || ports.putIfAbsent(name, named.get(name)) != null)
        throw new IllegalArgumentException("Ambiguous or undeclared secondary output " + name);
    }
    return new InitializationOutputs(model.getUrn(), ports);
  }

  public InitializationOutputs {
    if (model == null || model.isBlank() || ports.isEmpty())
      throw new IllegalArgumentException("Initialization outputs require a producing model");
    for (var entry : ports.entrySet()) {
      if (entry.getKey().isBlank() || Dataflow.SELF_ID.equals(entry.getKey())
          || !entry.getKey().equals(entry.getValue().getStatedName())
          || !entry.getValue().is(SemanticType.QUALITY) || entry.getValue().isOptional()
          || entry.getValue().getObserverSemantics() != null)
        throw new IllegalArgumentException("Invalid secondary initialization output " + entry.getKey());
    }
    ports = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(new java.util.TreeMap<>(ports)));
  }
}
