package org.integratedmodelling.klab.api.services.reasoner.objects;

import java.util.List;
import java.util.Map;

/** Resolve codes or reconcile named records in one authorized worldview binding, in input order. */
public record AuthorityMatchRequest(String authority, String providerUrn, String revision, List<Input> inputs) {
  public static final int MAX_INPUTS = 64;

  public AuthorityMatchRequest {
    AuthorityIdentitySyntax.validateAuthority(authority);
    if (providerUrn == null || providerUrn.isBlank() || providerUrn.length() > 256
        || revision != null && revision.length() > 64 || inputs == null || inputs.size() > MAX_INPUTS)
      throw new IllegalArgumentException("Invalid authority match request");
    inputs = List.copyOf(inputs);
  }

  /** Exactly one code or a set of provider-supported reconciliation fields. */
  public record Input(String code, Map<String, String> fields) {
    public Input {
      fields = fields == null ? Map.of() : Map.copyOf(fields);
      boolean hasCode = code != null;
      boolean hasFields = !fields.isEmpty();
      if (hasCode == hasFields || hasCode && !valid(code, 512)
          || fields.size() > 32 || fields.entrySet().stream()
              .anyMatch(entry -> !valid(entry.getKey(), 64) || !valid(entry.getValue(), 512)))
        throw new IllegalArgumentException("Expected one authority code or reconciliation fields");
    }

    private static boolean valid(String text, int limit) {
      return !text.isBlank() && text.length() <= limit && text.chars().noneMatch(Character::isISOControl);
    }
  }

  /** A null id denotes an explicitly unmatched name. Provider and transport failures fail the call. */
  public record Match(String id, String label, String reference) {}

  /** An opaque revision can be supplied on later pages to require the same configured binding. */
  public record Result(String authority, String revision, List<Match> matches) {
    public Result { matches = List.copyOf(matches); }
  }
}
