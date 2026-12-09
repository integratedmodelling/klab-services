package org.integratedmodelling.klab.api.services.runtime.objects;

import java.io.Serializable;
import java.util.List;

/** Explicit, publisher-authored guest data. It carries no internal asset identifiers. */
public interface TwinPublication {

  record Content(String title, String summary, List<Double> bounds, List<Fact> facts)
      implements Serializable {
    public Content {
      title = text(title, 120);
      if (title.isEmpty()) throw new IllegalArgumentException("Enter a public title.");
      summary = text(summary, 2000);
      if (bounds == null) bounds = List.of();
      if (!bounds.isEmpty() && (bounds.size() != 4
          || bounds.stream().anyMatch(value -> value == null || !Double.isFinite(value))
          || bounds.get(0) < -180 || bounds.get(2) > 180 || bounds.get(0) >= bounds.get(2)
          || bounds.get(1) < -90 || bounds.get(3) > 90 || bounds.get(1) >= bounds.get(3))) {
        throw new IllegalArgumentException("Enter valid west, south, east and north bounds.");
      }
      bounds = List.copyOf(bounds);
      if (facts != null && (facts.size() > 12 || facts.stream().anyMatch(java.util.Objects::isNull))) {
        throw new IllegalArgumentException("Enter at most 12 public facts.");
      }
      facts = facts == null ? List.of() : List.copyOf(facts);
    }
  }

  record Fact(String label, String value) implements Serializable {
    public Fact {
      label = text(label, 80);
      value = text(value, 300);
      if (label.isEmpty() || value.isEmpty()) {
        throw new IllegalArgumentException("A public fact needs a label and a value.");
      }
    }
  }

  private static String text(String value, int limit) {
    var normalized = value == null ? "" : value.strip();
    if (normalized.length() > limit || normalized.codePoints()
        .anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\t')) {
      throw new IllegalArgumentException("Public text exceeds the limit or contains control characters.");
    }
    return normalized;
  }
}
