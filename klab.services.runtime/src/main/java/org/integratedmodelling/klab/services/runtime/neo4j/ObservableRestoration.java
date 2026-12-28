package org.integratedmodelling.klab.services.runtime.neo4j;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.integratedmodelling.common.services.client.engine.TableObservation;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.Reasoner;

/** Ordered meanings for one native result. Never retain observations or semantic answers across reads. */
final class ObservableRestoration {
  private ObservableRestoration() {}

  /**
   * Return null to use the ordinary scalar path. The offsets preserve native row order even when
   * some records are empty or table observations are interleaved with semantic observations.
   * A failed retained call must propagate, including on the last chunk.
   */
  static <T> Observable[] batch(
      List<T> rows, Scope scope, boolean localTables, Function<T, String> source) {
    if (rows.size() < 2 || !(scope instanceof ContextScope context)) return null;
    var cycle = context.getResolutionCycleBinding();
    if (cycle == null || cycle.semanticBinding() == null) return null;

    Reasoner reasoner = null;
    var result = new Observable[rows.size()];
    int capacity = Math.min(rows.size(), Reasoner.MAX_OBSERVABLE_BATCH_SIZE);
    var offsets = new int[capacity];
    var definitions = new ArrayList<String>(capacity);
    int row = 0;
    for (var record : rows) {
      var urn = source.apply(record);
      if (urn != null) {
        if (localTables && urn.startsWith(TableObservation.PREFIX)) {
          result[row] = TableObservation.observable(urn.substring(TableObservation.PREFIX.length()));
        } else {
          if (reasoner == null) {
            reasoner = scope.getService(Reasoner.class);
            var status = reasoner.status();
            if (status == null || status.getMetadata() == null
                || !Boolean.TRUE.equals(status.getMetadata().get(Reasoner.OBSERVABLE_BATCH_METADATA)))
              return null;
          }
          offsets[definitions.size()] = row;
          definitions.add(urn);
          if (definitions.size() == capacity && row + 1 < rows.size()) {
            resolve(reasoner, definitions, offsets, result);
            definitions = new ArrayList<>(capacity);
          }
        }
      }
      row++;
    }
    if (!definitions.isEmpty()) resolve(reasoner, definitions, offsets, result);
    return result;
  }

  private static void resolve(
      Reasoner reasoner, List<String> definitions, int[] offsets, Observable[] result) {
    if (definitions.size() == 1) {
      result[offsets[0]] = reasoner.resolveObservable(definitions.getFirst());
      return;
    }
    var meanings = reasoner.resolveObservables(definitions);
    if (meanings == null || meanings.size() != definitions.size())
      throw new IllegalStateException("Incomplete retained observable batch");
    for (int i = 0; i < meanings.size(); i++) result[offsets[i]] = meanings.get(i);
  }
}
