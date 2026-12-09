package org.integratedmodelling.klab.runtime.table;

import static org.integratedmodelling.klab.runtime.table.TableCellGeometry.intersect;
import static org.integratedmodelling.klab.runtime.table.NumericTablePlan.ALL;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleUnaryOperator;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.data.table.ObservationTableResult.*;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.services.UnitService;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.table.NumericTablePlan.*;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.prep.PreparedGeometry;
import org.locationtech.jts.geom.prep.PreparedGeometryFactory;
import org.locationtech.jts.index.strtree.STRtree;

/** Reduces selected spatial coordinates using a single pass through the aligned inputs. */
final class SpatialTableReducer {
  private final Map<Integer, ZoneIndex> indexes = new HashMap<>();
  private final Map<Axis, BoundAxis> axes = new IdentityHashMap<>();
  private final Map<Measure, Output> outputs = new HashMap<>();
  private final TableCellGeometry geometry;
  private final BooleanSupplier cancelled;
  private final List<Observable> inputs;
  private final LayoutResult root;
  private long budget;

  SpatialTableReducer(NumericTablePlan spec, Map<Integer, List<Observation>> objects,
      List<Observable> inputs, String projection, BooleanSupplier cancelled) {
    this.geometry = new TableCellGeometry(projection);
    this.cancelled = cancelled;
    this.inputs = inputs;
    objects.forEach((port, members) -> indexes.put(port, new ZoneIndex(members)));
    root = new LayoutResult(spec.root);
  }

  void add(StorageScan.Cell cell, double bin, double[] values) {
    var footprint = TableCellGeometry.footprint(cell);
    if (!footprint.isEmpty()) root.add(new Location(cell, footprint, bin, values), footprint);
  }

  View result() { return root.result(); }

  private record Zone(int index, Observation member, PreparedGeometry shape) {}

  private final class ZoneIndex {
    final List<Zone> zones = new ArrayList<>();
    final STRtree tree = new STRtree();

    ZoneIndex(List<Observation> members) {
      if (members.size() > NumericTablePlan.MAX_CELLS)
        throw new IllegalArgumentException("Object axis exceeds " + NumericTablePlan.MAX_CELLS + " members");
      for (var member : members) {
        ObservationTableProcessor.checkCancellation(cancelled);
        var polygon = geometry.zone(member);
        var zone = new Zone(zones.size(), member, PreparedGeometryFactory.prepare(polygon));
        zones.add(zone);
        for (int i = 0; i < polygon.getNumGeometries(); i++)
          tree.insert(polygon.getGeometryN(i).getEnvelopeInternal(), zone);
      }
      tree.build();
    }

    List<Zone> candidates(Geometry footprint) {
      var found = new LinkedHashSet<Zone>();
      for (int i = 0; i < footprint.getNumGeometries(); i++) {
        tree.query(footprint.getGeometryN(i).getEnvelopeInternal(), item -> found.add((Zone) item));
      }
      return found.stream().sorted(java.util.Comparator.comparingInt(Zone::index)).toList();
    }
  }

  private record Choice(int index, Geometry shape) {}
  private record Selection(List<Choice> choices, Geometry domain) {}
  private record Membership(List<Choice> choices, Geometry union, Geometry outside) {}

  private final class Location {
    final StorageScan.Cell cell;
    final Geometry footprint;
    final double bin;
    final double[] values;
    final Map<ZoneAxis, Membership> memberships = new HashMap<>();
    final Map<Integer, List<Zone>> candidates = new HashMap<>();
    final Map<Geometry, Double> areas = new IdentityHashMap<>();

    Location(StorageScan.Cell cell, Geometry footprint, double bin, double[] values) {
      this.cell = cell;
      this.footprint = footprint;
      this.bin = bin;
      this.values = values;
    }

    double area(Geometry shape) { return areas.computeIfAbsent(shape, geometry::area); }

    Membership membership(ZoneAxis settings) {
      return memberships.computeIfAbsent(settings, axis -> {
        var index = indexes.get(axis.port());
        var zones = candidates.computeIfAbsent(axis.port(), key -> index.candidates(footprint));
        var point = axis.centre() ? TableCellGeometry.centre(cell) : null;
        var seam = point == null ? null : TableCellGeometry.alternateSeamCentre(cell, point);
        var parts = new ArrayList<Choice>();
        var occupied = new ArrayList<Geometry>();
        var centres = new ArrayList<Zone>();
        for (var zone : zones) {
          if (point != null && (zone.shape.covers(point) || seam != null && zone.shape.covers(seam)))
            centres.add(zone);
          if (axis.centre() && axis.allowOverlap()) continue;
          var clip = zone.shape.covers(footprint) ? footprint
              : zone.shape.intersects(footprint) ? intersect(footprint, zone.shape.getGeometry()) : null;
          if (clip == null) continue;
          if (!axis.allowOverlap() && occupied.stream().anyMatch(other -> intersect(other, clip) != null))
            throw new IllegalArgumentException("Overlapping polygon interiors in table dimension " + axis.name());
          occupied.add(clip);
          if (!axis.centre()) parts.add(new Choice(zone.index, clip));
        }
        Geometry union;
        if (axis.centre()) {
          for (var zone : centres) {
            // A corner or a shared border is assigned once. Genuine overlaps still get all members.
            if (parts.isEmpty() || axis.allowOverlap() && centres.stream().anyMatch(other ->
                zone != other && intersect(footprint,
                    intersect(zone.shape.getGeometry(), other.shape.getGeometry())) != null))
              parts.add(new Choice(zone.index, footprint));
          }
          union = parts.isEmpty() ? null : footprint;
        } else {
          union = occupied.stream().anyMatch(part -> part == footprint)
              ? footprint : TableCellGeometry.union(occupied);
        }
        return new Membership(parts, union, axis.outside() ? TableCellGeometry.outside(footprint, union) : null);
      });
    }
  }

  private final class BoundAxis {
    final Axis axis;
    final List<Member> members;
    final boolean total;

    BoundAxis(Axis axis) {
      this.axis = axis;
      total = !axis.members().isEmpty() && axis.members().getLast().total();
      if (axis.zones() == null) {
        members = axis.members();
      } else {
        var settings = axis.zones();
        var entries = new ArrayList<Member>();
        for (var zone : indexes.get(settings.port()).zones) {
          var name = zone.member.getName();
          entries.add(new Member(settings.name() + "/" + zone.member.getId(),
              name == null || name.isBlank() ? zone.member.getUrn() : name, ALL, false));
        }
        if (settings.outside()) entries.add(new Member(settings.name() + "/outside", "Outside", ALL, false));
        if (total) entries.add(new Member(settings.name() + "/all", "All", ALL, true));
        members = List.copyOf(entries);
      }
    }

    Selection select(Location location, Geometry parent) {
      if (axis.implicit()) return new Selection(List.of(new Choice(0, parent)), parent);
      if (axis.zones() == null) {
        int bin;
        if (Double.isNaN(location.bin)) {
          if (!axis.domain().missing()) return new Selection(List.of(), null);
          bin = axis.cuts().length + 1;
        } else {
          double value = location.bin == 0 ? 0 : location.bin;
          int index = Arrays.binarySearch(axis.cuts(), value);
          bin = index >= 0 ? index + 1 : -index - 1;
        }
        var choice = new Choice(bin, parent);
        return new Selection(total ? List.of(choice, new Choice(members.size() - 1, parent)) : List.of(choice),
            parent);
      }
      var settings = axis.zones();
      var membership = location.membership(settings);
      var choices = new ArrayList<Choice>();
      for (var part : membership.choices()) append(choices, part.index(), parent, location, part.shape());
      if (settings.outside())
        append(choices, indexes.get(settings.port()).zones.size(), parent, location, membership.outside());
      var domain = settings.outside() ? parent : clip(parent, location, membership.union());
      if (total && domain != null) choices.add(new Choice(members.size() - 1, domain));
      return new Selection(choices, domain);
    }

    List<Header> headers(List<Header> fields) {
      return members.stream().map(m -> new Header(m.key(), m.title(), "", m.total(),
          fields.isEmpty() ? 1 : fields.size(), fields, axis.zones() != null && axis.zones().allowOverlap())).toList();
    }
  }

  private static void append(List<Choice> result, int index, Geometry parent, Location location, Geometry selected) {
    var shape = clip(parent, location, selected);
    if (shape != null) result.add(new Choice(index, shape));
  }

  private static Geometry clip(Geometry parent, Location location, Geometry selected) {
    if (parent == location.footprint) return selected;
    return selected == location.footprint ? parent : intersect(parent, selected);
  }

  private record Output(String unit, DoubleUnaryOperator converter) {}

  private Output output(Measure measure) {
    if (measure.reduction() == Reduction.COUNT || measure.margin() != Margin.NONE)
      return new Output(measure.unit(), value -> value);
    var units = ServiceConfiguration.INSTANCE.getService(UnitService.class);
    var nativeUnit = measure.reduction() == Reduction.AREA
        ? units.squareMeters() : inputs.get(measure.source()).getUnit();
    if (measure.unit().isEmpty()) return new Output(nativeUnit == null ? "1" : nativeUnit.toString(), value -> value);
    var target = units.getUnit(measure.unit());
    if (target == null || nativeUnit == null || !target.isCompatible(nativeUnit))
      throw new IllegalArgumentException("Incompatible table measure unit " + measure.unit());
    return new Output(measure.unit(), value -> target.convert(value, nativeUnit).doubleValue());
  }

  private static final class Sum {
    private double value, correction;
    void add(double term) {
      double increment = term - correction;
      double next = value + increment;
      correction = (next - value) - increment;
      value = next;
    }
  }

  private static final class Stats {
    long eligible, valid;
    final Sum sum = new Sum(), weights = new Sum();

    void add(Measure measure, Location location, Geometry shape) {
      eligible++;
      double value = measure.source() < 0 ? 1 : location.values[measure.source()];
      if (Double.isNaN(value) || measure.reduction() == Reduction.MEAN && !Double.isFinite(value)) return;
      valid++;
      if (measure.reduction() == Reduction.AREA) sum.add(location.area(shape));
      if (measure.reduction() == Reduction.MEAN) {
        double weight = location.area(shape);
        if (!measure.areaWeight()) weight /= location.area(location.footprint);
        weights.add(weight);
        sum.add(weight * value);
      }
    }

    double additive(Measure measure) { return measure.reduction() == Reduction.COUNT ? valid : sum.value; }

    Scalar scalar(Measure measure, Output output, Stats margin) {
      Status status = eligible == 0 ? Status.EMPTY : Status.VALUE;
      if (status == Status.VALUE && measure.reduction() == Reduction.MEAN && valid == 0)
        status = Status.NO_DATA;
      if (status == Status.VALUE && margin != null && margin.additive(measure) == 0)
        status = Status.UNDEFINED;
      if (status != Status.VALUE) return new Scalar(status, output.unit, null, null, eligible, valid);
      if (margin != null)
        return new Scalar(status, output.unit, null, 100 * additive(measure) / margin.additive(measure), eligible, valid);
      if (measure.reduction() == Reduction.COUNT)
        return new Scalar(status, output.unit, valid, null, eligible, valid);
      double value = measure.reduction() == Reduction.MEAN ? sum.value / weights.value : sum.value;
      if (!Double.isFinite(value)) throw new IllegalArgumentException("Non-finite table measure");
      return new Scalar(status, output.unit, null, output.converter.applyAsDouble(value), eligible, valid);
    }
  }

  private final class LayoutResult {
    final Layout layout;
    final BoundAxis rows, columns;
    final Stats[] values;
    final Stats[][] margins;
    final LayoutResult[] children;
    final int fields, width;
    final boolean rowMargins, columnMargins;

    LayoutResult(Layout layout) {
      this.layout = layout;
      rows = axes.computeIfAbsent(layout.rows(), BoundAxis::new);
      columns = axes.computeIfAbsent(layout.columns(), BoundAxis::new);
      fields = layout.fields().size();
      long height = rows.members.size();
      long size = height * columns.members.size() * fields;
      budget += size;
      if (budget > NumericTablePlan.MAX_CELLS)
        throw new IllegalArgumentException("Table exceeds " + NumericTablePlan.MAX_CELLS + " logical cells");
      width = Math.multiplyExact(columns.members.size(), fields);
      values = new Stats[(int) size];
      children = new LayoutResult[(int) size];
      margins = new Stats[fields][];
      boolean rowShare = false, columnShare = false;
      for (int i = 0; i < fields; i++) {
        var measure = layout.fields().get(i).measure();
        if (measure == null) continue;
        outputs.computeIfAbsent(measure, SpatialTableReducer.this::output);
        rowShare |= measure.margin() == Margin.ROW;
        columnShare |= measure.margin() == Margin.COLUMN;
        margins[i] = switch (measure.margin()) {
          case NONE -> null;
          case ROW -> new Stats[(int) height];
          case COLUMN -> new Stats[columns.members.size()];
        };
      }
      rowMargins = rowShare;
      columnMargins = columnShare;
      // Eagerly size every child, including under empty coordinates, before scanning.
      for (int i = 0; i < values.length; i++) {
        var child = layout.fields().get(i % fields).child();
        if (child != null) children[i] = new LayoutResult(child);
      }
    }

    void add(Location location, Geometry parent) {
      Selection r = rows.select(location, parent), c = columns.select(location, parent);
      for (var row : r.choices) {
        if (rowMargins) addMargins(Margin.ROW, row, c.domain, location, parent);
        for (var column : c.choices) {
          var shape = and(row.shape, column.shape, parent);
          if (shape == null) continue;
          int start = row.index * width + column.index * fields;
          for (int field = 0; field < fields; field++) {
            int i = start + field;
            if (children[i] != null) children[i].add(location, shape);
            else stats(values, i).add(layout.fields().get(field).measure(), location, shape);
          }
        }
      }
      if (columnMargins)
        for (var column : c.choices) addMargins(Margin.COLUMN, column, r.domain, location, parent);
    }

    private void addMargins(Margin margin, Choice choice, Geometry domain, Location location, Geometry parent) {
      Geometry shape = and(choice.shape, domain, parent);
      if (shape == null) return;
      for (int f = 0; f < fields; f++) {
        var measure = layout.fields().get(f).measure();
        if (margins[f] != null && measure.margin() == margin)
          stats(margins[f], choice.index).add(measure, location, shape);
      }
    }

    View result() {
      ObservationTableProcessor.checkCancellation(cancelled);
      var fieldsHeaders = layout.fields().stream()
          .map(f -> new Header(f.id(), f.title(), f.subtitle(), false, 1, List.of())).toList();
      var result = new ArrayList<Cell>(values.length);
      for (int i = 0; i < values.length; i++) {
        int row = i / width, column = i % width, f = column % fields;
        var field = layout.fields().get(f);
        if (children[i] != null) {
          result.add(new Cell(row, column, field.id(), null, children[i].result()));
        } else {
          var measure = field.measure();
          var margin = switch (measure.margin()) {
            case NONE -> null;
            case ROW -> get(margins[f], row);
            case COLUMN -> get(margins[f], column / fields);
          };
          var scalar = get(values, i).scalar(measure, outputs.get(measure), margin);
          result.add(new Cell(row, column, field.id(), scalar, null));
        }
      }
      return new View(layout.title(), layout.subtitle(), rows.headers(List.of()),
          columns.axis.implicit() ? fieldsHeaders : columns.headers(fieldsHeaders), result);
    }
  }

  private static final Stats EMPTY = new Stats();
  private static Stats get(Stats[] stats, int i) { return stats[i] == null ? EMPTY : stats[i]; }
  private static Stats stats(Stats[] stats, int i) {
    if (stats[i] == null) stats[i] = new Stats();
    return stats[i];
  }

  private static Geometry and(Geometry first, Geometry second, Geometry parent) {
    if (first == parent) return second;
    return second == parent ? first : intersect(first, second);
  }
}
