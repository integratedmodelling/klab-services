package org.integratedmodelling.klab.runtime.storage;

import java.util.List;
import java.util.function.IntConsumer;
import org.integratedmodelling.common.data.QualityData;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.Reasoner;

/** Bind a finite source dictionary once before writing any cells. Zero always means missing. */
public final class ResourceConcepts {
  private ResourceConcepts() {}

  interface Sink extends Storage.KeyScanner<Concept> {
    Concept[] prepare(List<String> terms);
  }

  @SuppressWarnings("unchecked")
  public static IntConsumer writer(Storage.KeyScanner<?> scanner, List<String> terms,
                                   Observable observable, Scope scope) {
    if (terms.size() > QualityData.MAX_TERMS)
      throw new IllegalArgumentException("Remote category limit exceeded");
    Concept[] values;
    if (CoveredScanner.unwrap(scanner) instanceof Sink sink) {
      // The actual target storage owns its worldview, type and persistent code allocation.
      values = sink.prepare(terms);
    } else {
      values = new Concept[terms.size()+1];
      if (!terms.isEmpty()) {
        Reasoner reasoner = scope == null ? null : scope.getService(Reasoner.class);
        if (observable == null || !observable.is(SemanticType.CLASS) || reasoner == null)
          throw new IllegalArgumentException("Concept quality requires a type-of observable and Reasoner");
        var root = reasoner.describedType(observable);
        if (root == null) throw new IllegalArgumentException("Unknown concept quality target");
        int i = 0;
        for (String urn : terms) {
          var concept = reasoner.resolveConcept(QualityData.checkUrn(urn));
          if (concept == null || !urn.equals(concept.getUrn()) || concept.isAbstract()
              || concept.isGeneric() || concept.is(SemanticType.NOTHING)
              || urn.equals(root.getUrn()) || !reasoner.is(concept,root))
            throw new IllegalArgumentException("Invalid concept quality member at position " + (i+1));
          values[++i] = concept;
        }
      }
    }
    var target = (Storage.KeyScanner<Concept>) scanner;
    return code -> target.add(values[code]);
  }
}
