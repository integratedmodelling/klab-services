package org.integratedmodelling.klab.api.services.reasoner.objects;

import java.io.Serializable;
import java.util.List;
import java.util.Objects;

/**
 * Typed JSON result with one slot per parameter. Input-only slots can be the JSON literal
 * {@code null}. Only the third parameter of {@code match} carries an output binding map.
 */
public record SemanticCycleResult(String result, List<String> arguments) implements Serializable {
  public SemanticCycleResult {
    Objects.requireNonNull(result);
    arguments = List.copyOf(arguments);
  }
}
