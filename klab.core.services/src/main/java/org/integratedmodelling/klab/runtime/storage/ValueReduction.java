package org.integratedmodelling.klab.runtime.storage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.index.strtree.STRtree;
import org.locationtech.jts.operation.union.UnaryUnionOp;

/**
 * One event, all partitions. The first pass reduces in partition order. After the
 * barrier, writers only read the index and finished buckets. No per-cell reasoning.
 */
final class ValueReduction {
  /** Compensated sum for both extensive amounts and weighted numerators. */
  static final class Bucket {
    private double sum, compensation, weight;
    private long count;

    void add(double value, double area, double fullArea, double duration, boolean mean) {
      if (Double.isNaN(value)) return;
      if (!Double.isFinite(value) || !(area > 0) || !(fullArea > 0) || !(duration > 0))
        throw new IllegalArgumentException("Invalid aggregate contribution");
      double w = mean ? area * duration : Math.min(1, area / fullArea);
      double term = value * w;
      double next = sum + term;
      compensation += Math.abs(sum) >= Math.abs(term) ? (sum - next) + term : (term - next) + sum;
      sum = next;
      weight += w;
      count++;
      if (!Double.isFinite(sum) || !Double.isFinite(weight) || !Double.isFinite(compensation))
        throw new ArithmeticException("Aggregate exceeds numeric range");
    }

    double value(boolean mean) {
      if (count == 0) return Double.NaN;
      double result = (sum + compensation) / (mean ? weight : 1);
      if (!Double.isFinite(result)) throw new ArithmeticException("Non-finite aggregate");
      return result;
    }
  }

  /** Materialize the unique first specialization below the declared domain once per term. */
  private static final class Hierarchy {
    final Concept root;
    final Reasoner reasoner;
    final Set<String> branches = new HashSet<>();
    final Map<String, String> labels = new HashMap<>();

    Hierarchy(Concept root, Reasoner reasoner) {
      if (root == null || root.is(SemanticType.NOTHING))
        throw new IllegalArgumentException("down to requires a declared hierarchy");
      this.root = root;
      this.reasoner = reasoner;
      for (var child : reasoner.children(root)) branches.add(child.getUrn());
      if (branches.isEmpty()) throw new IllegalArgumentException("No grouping level below " + root.getUrn());
    }

    String key(Concept term) {
      return labels.computeIfAbsent(term.getUrn(), urn -> {
        if (branches.contains(urn)) return urn;
        String match = null;
        for (var parent : reasoner.allParents(term)) {
          String id = parent.getUrn();
          if (!branches.contains(id)) continue;
          if (match != null && !match.equals(id))
            throw new IllegalArgumentException("Ambiguous grouping level for " + urn);
          match = id;
        }
        if (match == null)
          throw new IllegalArgumentException(urn + " is outside the level below " + root.getUrn());
        return match;
      });
    }
  }

  private record Zone(Bucket bucket, org.locationtech.jts.geom.Geometry shape) {}
  private final Map<String, Bucket> groups = new TreeMap<>();
  private final Map<String, Bucket> categories = new HashMap<>();
  private final STRtree zones;
  private final boolean mean;
  private final boolean spatial;
  private final Bucket whole;
  private final SpatialCoverage.Support support;

  ValueReduction(ValueOperatorPlan plan, Geometry geometry, Reasoner reasoner, Observable classifier,
      List<Storage.Scanner> keys, List<Observation> members) {
    var expression = plan.expression();
    var group = expression.grouping();
    mean = expression.reduction().operator() == ValueOperator.AVERAGED;
    var space = geometry.dimension(Geometry.Dimension.Type.SPACE);
    spatial = space != null && (space.size() > 1 || plan.memberGroup() != null);
    if (spatial && (!space.isRegular() || space.getDimensionality() != 2))
      throw new IllegalArgumentException("Spatial aggregation requires a two-dimensional grid");
    support = spatial && space.getParameters().get("shape") != null
        ? MemberFootprints.footprint(geometry) : null;
    whole = group == null ? bucket("all") : null;
    if (plan.memberGroup() != null) {
      if (!spatial || members == null || support == null)
        throw new IllegalArgumentException("Missing spatial grouping domain");
      var hierarchy = group.operator() == ValueOperator.DOWN_TO
          ? new Hierarchy(reasoner.resolveConcept(group.operand().source()), reasoner) : null;
      var shapes = new TreeMap<String, List<org.locationtech.jts.geom.Geometry>>();
      for (var member : members) {
        var footprint = MemberFootprints.footprint(member.getGeometry());
        if (!support.projection.equals(footprint.projection))
          throw new IllegalArgumentException("Member projection differs from the grid");
        var key = hierarchy == null ? Long.toString(member.getId())
            : hierarchy.key(member.getObservable().getSemantics());
        shapes.computeIfAbsent(key, k -> new ArrayList<>()).add(footprint.polygon);
      }
      zones = new STRtree();
      shapes.forEach((key, parts) -> {
        // Overlapping members of one hierarchy branch cover each cell only once.
        var shape = parts.size() == 1 ? parts.getFirst() : UnaryUnionOp.union(parts);
        zones.insert(shape.getEnvelopeInternal(), new Zone(bucket(key), shape));
      });
      zones.build();
    } else {
      zones = null;
      if (group == null) return;
      if (classifier == null || !classifier.is(SemanticType.CLASS) || keys == null || keys.isEmpty())
        throw new IllegalArgumentException("Missing categorical grouping input");
      var hierarchy = group.operator() == ValueOperator.DOWN_TO
          ? new Hierarchy(reasoner.describedType(classifier), reasoner) : null;
      var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
      for (var key : keys) {
        if (!(key instanceof Storage.KeyScanner<?> keyed))
          throw new IllegalArgumentException("Grouping needs a semantic dictionary");
        var dictionary = keyed.key();
        if (!seen.add(dictionary)) continue;
        for (int i = 0; i < dictionary.size(); i++) {
          var term = dictionary.lookup(i);
          if (term == null) continue;
          if (!(term instanceof Concept category) || category.getUrn() == null)
            throw new IllegalArgumentException("Nonsemantic grouping key");
          String name = hierarchy == null ? category.getUrn() : hierarchy.key(category);
          categories.put(category.getUrn(), bucket(name));
        }
      }
    }
  }

  private Bucket bucket(String key) {
    return groups.computeIfAbsent(key, ignored -> new Bucket());
  }

  List<ValueOperatorPlan.Group> summary() {
    var ret = new ArrayList<ValueOperatorPlan.Group>();
    groups.forEach((name, bucket) -> ret.add(new ValueOperatorPlan.Group(name, bucket.count,
        bucket.count == 0 ? null : bucket.value(mean))));
    return List.copyOf(ret);
  }

  /** A shared cell with distinct group values has no single numeric projection. */
  StorageScan.Cell position(Storage.Scanner source, boolean collect) {
    return zones != null || collect && mean && spatial ? source.cell() : null;
  }

  double visit(Concept category, StorageScan.Cell cell, double number, double duration, boolean collect) {
    if (zones == null) {
      var bucket = whole;
      if (bucket == null) {
        if (category == null) return Double.NaN;
        bucket = categories.get(category.getUrn());
        if (bucket == null) throw new IllegalStateException("Grouping dictionary changed");
      }
      if (!collect) return bucket.value(mean);
      double weight = mean && spatial ? area(cell, null) : 1;
      if (weight > 0) bucket.add(number, weight, weight, duration, mean);
      return Double.NaN;
    }
    double full = collect ? area(cell, null) : 1;
    if (full <= 0) return Double.NaN;
    double result = Double.NaN;
    // A wrapped cell can query the same polygon twice. Its two pieces contribute together.
    Set<Zone> visited = cell.bounds().size() > 1 ? new HashSet<>() : null;
    for (var bounds : cell.bounds()) {
      for (var item : zones.query(box(bounds))) {
        var zone = (Zone) item;
        if (visited != null && !visited.add(zone)) continue;
        double overlap = area(cell, zone.shape());
        if (overlap <= 0) continue;
        if (collect) zone.bucket().add(number, overlap, full, duration, mean);
        else {
          double value = zone.bucket().value(mean);
          if (!Double.isNaN(result) && result != value) return Double.NaN;
          result = value;
        }
      }
    }
    return result;
  }

  private static Envelope box(StorageScan.CellBounds b) {
    return new Envelope(b.minX(), b.maxX(), b.minY(), b.maxY());
  }

  /** Relative area. Projected grids use their native plane. Geographic weights
   * integrate on the unit sphere, including clipped polygon boundaries and holes. */
  private double area(StorageScan.Cell cell, org.locationtech.jts.geom.Geometry zone) {
    boolean geographic = "EPSG:4326".equals(cell.projection());
    if (support != null && !support.projection.equals(cell.projection()))
      throw new IllegalArgumentException("Incompatible reduction projection");
    double total = 0;
    for (var bounds : cell.bounds()) {
      var box = box(bounds);
      if (support != null) box = box.intersection(support.envelope);
      if (zone != null) box = box.intersection(zone.getEnvelopeInternal());
      if (box.getArea() <= 0) continue;
      boolean clip = support != null && !support.rectangle;
      if (!clip && (zone == null || zone.isRectangle())) {
        total += geographic ? Math.toRadians(box.getWidth())
            * (Math.sin(Math.toRadians(box.getMaxY())) - Math.sin(Math.toRadians(box.getMinY())))
            : box.getArea();
      } else {
        var polygon = (clip ? support.polygon : zone).getFactory().toGeometry(box);
        if (clip) polygon = support.polygon.intersection(polygon);
        if (zone != null && !zone.isRectangle()) polygon = zone.intersection(polygon);
        total += geographic ? spherical(polygon) : polygon.getArea();
      }
    }
    return total;
  }

  private static double spherical(org.locationtech.jts.geom.Geometry geometry) {
    if (geometry.isEmpty() || geometry.getDimension() < 2) return 0;
    if (geometry instanceof Polygon polygon) {
      double area = ring(polygon.getExteriorRing());
      for (int i = 0; i < polygon.getNumInteriorRing(); i++) area -= ring(polygon.getInteriorRingN(i));
      return Math.max(0, area);
    }
    double sum = 0;
    for (int i = 0; i < geometry.getNumGeometries(); i++)
      sum += spherical(geometry.getGeometryN(i));
    return sum;
  }

  private static double ring(LineString ring) {
    double sum = 0;
    var previous = ring.getCoordinateN(0);
    for (int i = 1; i < ring.getNumPoints(); i++) {
      var next = ring.getCoordinateN(i);
      double half = Math.toRadians(next.y - previous.y) / 2;
      sum += Math.toRadians(next.x - previous.x) * Math.sin(Math.toRadians((previous.y + next.y) / 2))
          * (half == 0 ? 1 : Math.sin(half) / half);
      previous = next;
    }
    return Math.abs(sum);
  }
}
