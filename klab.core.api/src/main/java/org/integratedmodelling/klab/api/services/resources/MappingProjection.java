package org.integratedmodelling.klab.api.services.resources;

import java.io.Serializable;
import java.util.*;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.scope.Scope;

/** Ordered, inert mapping data. Numeric text is canonical and never rounded by JSON readers. */
public record MappingProjection(
    int version, String invocation, Role role, String revision, String root,
    List<Column> columns, List<List<Cell>> rows, Map<String,String> dependencies)
    implements Serializable {
  public static final String DESCRIPTOR = "im:mappingProfilesV1";
  public static final String PALETTE = "im:mappingPaletteV1";
  public static final int MAX_ROWS = 4096, MAX_COLUMNS = 64, MAX_CELLS = 65536, MAX_BYTES = 4194304;
  public enum Role { CODES, LOOKUP }
  public enum Kind {
    TEXT, INTEGER, NUMBER, BOOLEAN, INTERVAL, CONCEPT;
    public boolean classifier() { return this == INTERVAL || this == CONCEPT; }
  }

  /** Lookup-only decimal intervals. No expressions, open ends, NaNs or reversed bounds. */
  public static org.integratedmodelling.klab.api.data.mediation.impl.NumericRangeImpl interval(String value) {
    if (value != null && value.length() <= 128 && value.length() >= 5
        && "[(".indexOf(value.charAt(0)) >= 0 && "])".indexOf(value.charAt(value.length()-1)) >= 0) {
      var parts = value.substring(1,value.length()-1).split(",",-1);
      if (parts.length == 2) {
        double lower = endpoint(parts[0]), upper = endpoint(parts[1]);
        boolean left = value.startsWith("("), right = value.endsWith(")");
        if (lower < upper || lower == upper && !left && !right)
          return new org.integratedmodelling.klab.api.data.mediation.impl.NumericRangeImpl(lower,upper,left,right);
      }
    }
    throw new IllegalArgumentException("Expected a nonempty bounded decimal interval");
  }

  private static double endpoint(String part) {
    var decimal = new java.math.BigDecimal(part.strip());
    double number = decimal.doubleValue();
    if (!Double.isFinite(number) || decimal.compareTo(java.math.BigDecimal.valueOf(number)) != 0)
      throw new IllegalArgumentException("Interval endpoint outside numeric precision");
    return number;
  }
  public record Column(String name, Kind kind) implements Serializable {
    public Column {
      if (name == null || name.isBlank() || name.length() > 256 || kind == null)
        throw new IllegalArgumentException("Invalid mapping column");
    }
  }
  /** Null represents an absent cell. A wildcard is a distinct token, even in a numeric column. */
  public record Cell(String value, boolean wildcard) implements Serializable {
    public Cell {
      if (wildcard && value != null || value != null && value.length() > 65536)
        throw new IllegalArgumentException("Invalid mapping cell");
    }
  }
  /** The source action. Keep its original spelling apart from canonical request identity. */
  public record Reference(Role role, String invocation, List<String> arguments) implements Serializable {
    public Reference {
      Objects.requireNonNull(role);
      checkUrn(invocation);
      arguments = List.copyOf(arguments);
      if (role == Role.CODES && !arguments.isEmpty() || role == Role.LOOKUP &&
          (arguments.size() > MAX_COLUMNS || Collections.frequency(arguments,"?") != 1
              || arguments.stream().noneMatch(a -> !a.equals("*") && !a.equals("?"))))
        throw new IllegalArgumentException("A resource lookup needs named inputs and one ? result");
    }
  }
  /** With an expected revision the owner reauthorizes and checks freshness, returning no rows. */
  public record Request(String invocation, Role role, String expectedRevision) implements Serializable {
    public Request {
      Objects.requireNonNull(role);
      checkUrn(invocation);
      invocation = Urn.of(invocation).toInvocationString();
      if (expectedRevision != null && (expectedRevision.isBlank() || expectedRevision.length() > 512))
        throw new IllegalArgumentException("Invalid mapping revision");
    }
    public MappingProjection check(MappingProjection result) {
      if (result == null || !invocation.equals(result.invocation()) || role != result.role()
          || expectedRevision == null && result.rows().isEmpty()
          || expectedRevision != null && (!expectedRevision.equals(result.revision()) || !result.rows().isEmpty()))
        throw new IllegalArgumentException("Missing, incompatible or stale mapping " + invocation);
      return result;
    }
  }
  private static void checkUrn(String urn) {
    if (urn == null || urn.length() > 4096 || Urn.of(urn).getUrn().split(":").length < 4)
      throw new IllegalArgumentException("Expected a mapping resource URN");
  }
  public MappingProjection {
    checkUrn(invocation);
    Objects.requireNonNull(role);
    columns = List.copyOf(columns);
    dependencies = Map.copyOf(dependencies);
    int width = columns.size();
    boolean extended = columns.stream().anyMatch(c -> c.kind().classifier());
    if (version != (extended ? 2 : 1) || extended && role != Role.LOOKUP || revision == null || revision.isBlank() || revision.length() > 512
        || width < 2 || width > MAX_COLUMNS || columns.stream().map(Column::name).distinct().count()!=width
        || rows.size() > MAX_ROWS || rows.size() * width > MAX_CELLS || dependencies.size() > 256
        || role == Role.CODES && width > 3)
      throw new IllegalArgumentException("Invalid or oversized mapping");
    rows = rows.stream().map(row -> {
      if (row.size() != width) throw new IllegalArgumentException("Ragged mapping");
      return List.copyOf(row);
    }).toList();
  }
  public interface Reader {
    MappingProjection readMapping(Resource resource, Request request, Scope scope) throws Exception;
  }
}
