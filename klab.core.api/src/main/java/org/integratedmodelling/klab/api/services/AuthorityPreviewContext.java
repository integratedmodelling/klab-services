package org.integratedmodelling.klab.api.services;

import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Optional, local-only context for an authority's read-only preview on an accepted Reasoner.
 * This is neither a service endpoint nor a certificate for admission or execution.
 */
public interface AuthorityPreviewContext {
  /**
   * Return the static environment shared by this provider's previews, or {@code null} if
   * unavailable. A v1 result is {@code authority-preview-v1:} followed by 64 lowercase hex
   * digits. It omits configured snapshot state, repository entry definitions and published
   * mappings for every binding of this provider. The caller must independently key the exact
   * effective inputs, policies and dependencies of each cached comparison. It must not reuse
   * results that depend on unverified mutable answers, or bypass access or snapshot checks.
   *
   * @param providerUrn the provider's own {@link Authority#getUrn()} value
   */
  String authorityPreviewFingerprint(String providerUrn);

  /**
   * Offer optional work during validation of a configured authority. A host may run it
   * only on the accepted generation, one short step at a time. Return true when finished.
   * Check the supplied yield signal between comparisons and return false to resume later.
   * Implementations must only read the admitted binding and never initiate remote requests.
   */
  default void registerAuthorityPreviewWarmup(String binding, Predicate<BooleanSupplier> step) {}

  /** Allow providers to distinguish a queued preview from a host that only caches on demand. */
  default boolean tryRegisterAuthorityPreviewWarmup(String binding, Predicate<BooleanSupplier> step) {
    return false;
  }
}
