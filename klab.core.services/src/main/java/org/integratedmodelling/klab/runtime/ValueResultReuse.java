package org.integratedmodelling.klab.runtime;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;

/** An owning twin can verify committed value results. A remote graph view cannot grant reuse. */
public interface ValueResultReuse {
  boolean currentValue(Observation request, Observation candidate, ServiceContextScope scope);

  /** A remote input can narrow its owner's visibility. Only an exact match permits reuse.
   * Keep scenario and explicit model priority, canonicalize unordered membership filters. */
  static String visibility(ContextScope scope) {
    var constraints = new EnumMap<ResolutionConstraint.Type, List<String>>(ResolutionConstraint.Type.class);
    for (var c : scope.getResolutionConstraints()) {
      switch (c.getType()) {
        case Geometry, Provenance, Observer, ObserverUrn, UnresolvedContextObservation -> {}
        case Scenarios, ResolutionNamespace, ResolutionProject, DeploymentProject, UsingModel,
            Whitelist, Blacklist, InstantiationTierZero, DisableConsequences, DoNotCreateDefaultObserver -> {
          var values = constraints.computeIfAbsent(c.getType(), ignored -> new ArrayList<>());
          for (var value : c.payload(c.getType().dataClass)) values.add(String.valueOf(value));
        }
        default -> { return ""; } // Mutable models, parameters or endpoint bindings need their own proof.
      }
    }
    var key = new StringBuilder();
    constraints.forEach((type, values) -> {
      key.append(type).append('=');
      var entries = switch (type) {
        case Whitelist, Blacklist -> values.stream().distinct().sorted();
        default -> values.stream();
      };
      entries.forEach(v -> key.append(v.length()).append(':').append(v));
    });
    return SemanticValidationRequest.sourceHash(key.toString());
  }
}
