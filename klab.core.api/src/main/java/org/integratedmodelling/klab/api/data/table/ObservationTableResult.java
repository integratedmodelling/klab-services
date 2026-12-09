package org.integratedmodelling.klab.api.data.table;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Objects;
import org.integratedmodelling.klab.api.data.StorageScan;

/** Immutable, renderer-independent result of an observation table request. Coordinates index header leaves. */
public record ObservationTableResult(
    int version, String definition, String contextId, long sourceId, String sourceRevision,
    StorageScan.Slice slice, long locations, long validLocations, View root, List<Input> inputs,
    long planId, String definitionRevision) {

  /** One committed binding for each distinct model port. Aliases retain the authored names. */
  public record Input(List<String> aliases, String observable, long observationId,
                      String revision, StorageScan.Slice slice, String geometry) {
    public Input {
      aliases = List.copyOf(aliases);
      if (aliases.isEmpty() || observationId <= 0) throw new IllegalArgumentException("Invalid table port");
      Objects.requireNonNull(observable);
      Objects.requireNonNull(revision);
      Objects.requireNonNull(slice);
      Objects.requireNonNull(geometry);
    }
  }

  public ObservationTableResult(int version, String definition, String contextId, long sourceId,
      String sourceRevision, StorageScan.Slice slice, long locations, long validLocations, View root) {
    this(version, definition, contextId, sourceId, sourceRevision, slice, locations, validLocations,
        root, List.of(), 0, null);
  }

  public ObservationTableResult {
    if (version != 1 || sourceId <= 0 || validLocations < 0 || validLocations > locations)
      throw new IllegalArgumentException("Invalid snapshot version, source or coverage");
    Objects.requireNonNull(definition);
    Objects.requireNonNull(contextId);
    Objects.requireNonNull(sourceRevision);
    Objects.requireNonNull(slice);
    Objects.requireNonNull(root);
    inputs = inputs == null ? List.of() : List.copyOf(inputs);
    if (planId < 0 || planId > 0 && (inputs.isEmpty() || definitionRevision == null))
      throw new IllegalArgumentException("Missing committed table plan evidence");
  }

  public record View(String title, String subtitle, List<Header> rows, List<Header> columns,
                     List<Cell> cells) {
    public View {
      Objects.requireNonNull(title);
      Objects.requireNonNull(subtitle);
      rows = List.copyOf(rows);
      columns = List.copyOf(columns);
      cells = List.copyOf(cells);
      long height = rows.stream().mapToLong(Header::span).sum();
      long width = columns.stream().mapToLong(Header::span).sum();
      if (Math.multiplyExact(height, width) != cells.size())
        throw new IllegalArgumentException("Incomplete table rectangle");
      for (int i = 0; i < cells.size(); i++) {
        var cell = cells.get(i);
        if (cell.row != i / width || cell.column != i % width)
          throw new IllegalArgumentException("Expected row-major cell at index " + i);
      }
    }
  }

  /** Keys are stable within the parent. Span is the number of descendant leaves including this leaf. */
  public record Header(String key, String title, String subtitle, boolean total, int span,
                       List<Header> children,
                       @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean nonAdditive) {
    public Header(String key, String title, String subtitle, boolean total, int span,
                  List<Header> children) {
      this(key, title, subtitle, total, span, children, false);
    }
    public Header {
      Objects.requireNonNull(key);
      Objects.requireNonNull(title);
      Objects.requireNonNull(subtitle);
      children = List.copyOf(children);
      if (span != (children.isEmpty() ? 1 : children.stream().mapToLong(Header::span).sum()))
        throw new IllegalArgumentException("Incorrect leaf span for header " + key);
    }
  }

  public enum Status { VALUE, EMPTY, NO_DATA, UNDEFINED }

  /** Integers retain all 64 bits. Both numeric slots are absent for an empty or undefined result. */
  public record Scalar(Status status, String unit, Long integerValue, Double realValue,
                       long eligible, long valid) {
    public Scalar {
      Objects.requireNonNull(status);
      Objects.requireNonNull(unit);
      int values = (integerValue == null ? 0 : 1) + (realValue == null ? 0 : 1);
      if (values != (status == Status.VALUE ? 1 : 0) || valid < 0 || valid > eligible)
        throw new IllegalArgumentException("Invalid scalar value or coverage");
    }
  }

  /** Exactly one of scalar and table is populated. */
  public record Cell(int row, int column, String field, Scalar scalar, View table) {
    public Cell {
      Objects.requireNonNull(field);
      if ((scalar == null) == (table == null)) {
        throw new IllegalArgumentException("Expected a scalar or an embedded table");
      }
    }
  }
}
