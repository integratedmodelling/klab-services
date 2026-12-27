package org.integratedmodelling.klab.api.knowledge;

import java.util.List;

/**
 * Optional optimization for an embedded authority validating a private worldview candidate.
 * After preparing a group of new builders, the caller must still build and validate every
 * original builder, unchanged, before admitting the candidate. A failed batch must be discarded.
 */
public interface AttributionPredeclaration {
  /**
   * Stage direct attribution axioms for supported builders without flushing the Reasoner.
   * Returns the number of accepted hints for diagnostics only. This does not establish
   * consistency, applicability or satisfaction of any branch.
   */
  int predeclareAttributions(List<Observable.Builder> builders);
}

