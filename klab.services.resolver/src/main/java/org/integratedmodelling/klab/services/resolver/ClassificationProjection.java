package org.integratedmodelling.klab.services.resolver;

import com.google.common.base.Suppliers;
import java.util.Objects;
import java.util.function.Predicate;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Model;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.runtime.computation.CompiledValueMapping;

/** A broader classification can supply a requested identity only through a filtered result. */
final class ClassificationProjection {
  private ClassificationProjection() {}

  private static boolean differentClass(Model model, Observable requested) {
    return model.getObservables().stream().anyMatch(output -> output.is(SemanticType.CLASS))
        && model.getObservables().stream().noneMatch(output ->
            Objects.equals(output.asConcept().getUrn(), requested.asConcept().getUrn()));
  }

  private static Concept category(Observable requested, ContextScope scope) {
    var identity = scope.getService(Reasoner.class).describedType(requested.getSemantics());
    if (identity == null || identity.is(SemanticType.NOTHING))
      throw new KlabIllegalStateException("Missing classification predicate for " + requested.getUrn());
    return identity.is(SemanticType.AUTHORITY_IDENTITY) ? identity : null;
  }

  // At most one described-type lookup per candidate set. Never widen an unfiltered resource,
  // function or secondary output merely because the model's declared type is broad enough.
  static Predicate<Model> supported(Observable requested, ContextScope scope) {
    var category = Suppliers.memoize(() -> category(requested, scope));
    return model -> !differentClass(model, requested) || category.get() == null || canFilter(model);
  }

  private static boolean canFilter(Model model) {
    if (model.getObservables().size() != 1 || model.getComputation().isEmpty()) return false;
    var last = model.getComputation().getLast();
    return last.getClassification() != null || last.getAccordingTo() != null
        || last.getMappingReference() != null || last.getLookupTable() != null;
  }

  static ServiceCall bind(ServiceCall call, Model model, Observable requested, ContextScope scope) {
    if (requested == null || !requested.is(SemanticType.CLASS) || !differentClass(model, requested))
      return call;
    var identity = category(requested, scope);
    if (identity == null) return call;
    if (!canFilter(model)
        || !RuntimeService.CoreFunctor.LUT_RESOLVER.getServiceCallName().equals(call.getUrn()))
      throw new KlabIllegalStateException("Cannot restrict classification from " + model.getUrn());
    // MappingActions caches the source binding. Never mutate it or the model's primary output.
    return new ServiceCallImpl(call, CompiledValueMapping.REQUESTED_CATEGORY, identity.getUrn());
  }
}
