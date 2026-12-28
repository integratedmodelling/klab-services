package org.integratedmodelling.klab.api.knowledge;

import java.util.List;
import java.util.Map;
import org.integratedmodelling.klab.api.lang.Contextualizable;

/**
 * The operational side of the observation strategy, coming from the reasoner after the matching to
 * observable and context has been done. Compared to the syntactic form {@link
 * org.integratedmodelling.klab.api.lang.kim.KimObservationStrategy}, this only needs to expose the
 * operations and the identifiers/documentation for provenance; cost and other informations are only
 * used for reporting, as the observation reasoner returns the matching strategies in order of rank
 * and cost.
 *
 * @author Ferd
 */
public interface ObservationStrategy extends Knowledge, Resolvable {

  /**
   * The definition of one or more operations that compose the strategy. Different operations will
   * leave different "states" on the contextualization stack for the next operation to use; the last
   * one produces the final observation.
   */
  interface Operation {

    /** Executable producers; APPLY is retained for existing contextualizer consumers. */
    enum Type { RESOLVE, OBSERVE, APPLY }

    /**
     * The type of operation to perform - either observation of the observable (looking for a
     * model), recursive resolution of a different observable, or application of a contextualizable.
     *
     * @return
     */
    Type getType();

    /**
     * The observable for OBSERVE and RESOLVE types, computed from the patterns in the syntactic
     * form applied to observable and scope.
     *
     * @return
     */
    Observable getObservable();

    /**
     * The contextualizable(s) for APPLY types, of which the resolver will determine accessibility.
     *
     * @return
     */
    List<Contextualizable> getContextualizables();

    /**
     * Strategies to trigger on the contextualized result of the operation, if any. For example,
     * resolve the individual observations created in a collective observation.
     *
     * <p>Each of the returned strategies is a list of contextualized operations; they represent
     * alternatives of increasing cost, i.e. resolution is complete after the first one succeeds.
     *
     * @return
     */
    List<List<Operation>> getContextualStrategies();

    /**
     * Strategy-scoped internal identifier for internal reference, used in RESOLVE operations to
     * identify transformation targets and in OBSERVE operations when referenced in dataflows.
     *
     * @return
     */
    String getId();

    /** Input port to earlier producer graph name, scoped to this strategy. */
    Map<String, String> getInputs();

    /**
     * Base graph consumed by a terminal transform merge lowered to this OBSERVE operation.
     * Also supports the legacy 'transform TT through OBSERVABLE' representation.
     *
     * @return
     */
    String getTransformationTarget();
  }

  /**
   * The operations involved in the actual execution of the strategy. The resolver establishes if
   * these are applicable to the context..
   *
   * @return
   */
  List<Operation> getOperations();

  /** Explicit native singular binding; null for ordinary flat plans. */
  default SingularContextBinding getContextBinding() { return null; }

  /** Typed whole-support unary reduction, evaluated only after completed collective discovery. */
  default CollectiveReductionBinding getCollectiveReduction() { return null; }

  /** Bounded native discovery and normal family classification followed by a virtual view. */
  default CollectiveSelectionBinding getCollectiveSelection() { return null; }

  /** Deferred member measurements or a native domain for an explicit outer mapper. */
  default DistributedQualityBinding getDistributedQuality() { return null; }

  /**
   * The compiled Markdown/AsciiDoc documentation relative to the observable being resolved by this
   * strategy, ready for inclusion in documentation and provenance. This is obtained in each
   * returned strategy by computing the template provided as documentation for the strategy in its
   * source form.
   *
   * @return
   */
  String getDocumentation();

  /**
   * Exposed for documentation and use by the reasoner.
   *
   * @return
   */
  String getNamespace();

  /**
   * Lower ranks are attempted first. Rank zero is the direct model tier; contextual
   * recursive routes belong to rank one or higher and run only for outstanding support.
   *
   * @return
   */
  int getRank();
}
