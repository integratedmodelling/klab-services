package org.integratedmodelling.klab.api.services.runtime;

import java.util.Map;

/**
 * An observation program and its catalog attribution from one committed snapshot.
 * The submission is the logical identity of the first user input, when available.
 * Metadata describes the source twin and confers no permissions on the new resource.
 */
public record DataflowExport(String source, String submission, Map<String, String> metadata) {
  public DataflowExport {
    if (source == null || source.isBlank()) throw new IllegalArgumentException("Empty dataflow");
    metadata = Map.copyOf(metadata);
  }
}
