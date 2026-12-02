package org.integratedmodelling.klab.api.services.reasoner.objects;

import java.util.List;

/** Present the specified canonical codes in request order, under one worldview-local binding. */
public record ExplorerIdentityRequest(String authority, List<String> codes) {
  public ExplorerIdentityRequest {
    AuthorityIdentitySyntax.validateAuthority(authority);
    if (codes == null || codes.isEmpty() || codes.size() > 64)
      throw new IllegalArgumentException("Expected 1 to 64 authority codes");
    for (String code : codes)
      if (code == null || code.isBlank() || code.length() > AuthorityIdentitySyntax.MAX_CODE_LENGTH
          || code.chars().anyMatch(Character::isISOControl))
        throw new IllegalArgumentException("Invalid authority code");
    codes = List.copyOf(codes);
  }

  /** The published source reference and the provider label, when each is available. */
  public record Term(String alias, String label) {}
}
