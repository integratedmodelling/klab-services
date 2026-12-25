package org.integratedmodelling.klab.runtime.storage;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection;
import org.integratedmodelling.klab.runtime.scale.space.ShapeImpl;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.index.strtree.STRtree;

/**
 * Immutable after construction. Positive area of overlap counts as presence. Edge contact
 * alone does not. A qualifying member dominates any number of unknown overlapping members.
 */
public final class MemberFootprints {
  private record Entry(SpatialCoverage.Support footprint, Boolean selected) {}

  private final STRtree index = new STRtree();
  private final List<ValueOperatorPlan.Evidence> evidence = new ArrayList<>();
  private final String projection;

  private MemberFootprints(String projection) {
    this.projection = projection;
  }

  public List<ValueOperatorPlan.Evidence> evidence() {
    return List.copyOf(evidence);
  }

  /** Collective discovery returns the intersection polygon, even for a request on
   * a grid. Compare its actual area and every nonspatial dimension before using it. */
  public static boolean sameDomain(Geometry actual, Geometry requested) {
    if (actual == null || requested == null) return false;
    var a = Geometry.forTransport(actual);
    var b = Geometry.forTransport(requested);
    if (a.getDimensions().size() != b.getDimensions().size()) return false;
    for (var dimension : a.getDimensions()) {
      if (dimension.getType() == Geometry.Dimension.Type.SPACE) continue;
      var expected = b.dimension(dimension.getType());
      if (expected == null || !expected.encode().equals(dimension.encode())) return false;
    }
    var left = footprint(a);
    var right = footprint(b);
    return left.projection.equals(right.projection) && left.polygon.equalsTopo(right.polygon);
  }

  static SpatialCoverage.Support footprint(Geometry geometry) {
    var space = geometry.dimension(Geometry.Dimension.Type.SPACE);
    if (space == null || space.getDimensionality() != 2 || space.getParameters().get("shape") == null)
      throw new IllegalArgumentException("Expected a native polygonal footprint");
    var result = new SpatialCoverage.Support(space.encode(),
        ShapeImpl.create(space.getParameters().get("shape").toString()));
    if (result.polygon.isEmpty()) throw new IllegalArgumentException("Empty native footprint");
    return result;
  }

  public static MemberFootprints read(ValueOperatorPlan plan, Observable quality,
      MemberQualityCollection collection, Geometry support, ContextScope scope) {
    var space = support.dimension(Geometry.Dimension.Type.SPACE);
    var projection = space.getParameters().get("proj");
    if (projection == null || space.getDimensionality() != 2 || space.getShape().size() != 2)
      throw new IllegalArgumentException("Member presence requires a projected two-dimensional grid");
    var result = new MemberFootprints(projection.toString());
    var expression = plan.expression();
    var comparison = new ValueOperatorKernel(Artifact.Type.NUMBER, null);
    var semantics = StorageScan.semantics(quality);
    boolean exchange = comparison.compile(expression.memberTest(), quality, semantics, plan.rate());
    if (plan.rate() != null && !exchange)
      throw new IllegalArgumentException("Unused member currency quote");
    boolean negative = expression.selection().operator() == ValueOperator.WITHOUT;
    for (var entry : collection.getEntries()) {
      if (scope.isInterrupted() || Thread.currentThread().isInterrupted())
        throw new CancellationException("Member evidence read interrupted");
      var member = entry.getMember();
      var footprint = footprint(member.getGeometry());
      if (!result.projection.equals(footprint.projection))
        throw new IllegalArgumentException("Misaligned footprint for " + member.getId());
      var observation = scope.getObservation(entry.getQuality().getId());
      if (observation == null || !semantics.equals(StorageScan.semantics(observation.getObservable())))
        throw new IllegalStateException("Member quality or its mediator changed");
      double value;
      try (var read = StorageReads.open(observation, scope, null, null, Storage.Scanner.class)) {
        var scanner = read.scanners().getFirst();
        if (scanner.size() != 1)
          throw new IllegalStateException("A distributed member quality requires an explicit reduction");
        value = scanner.isValid() ? ValueOperatorKernel.read(scanner) : Double.NaN;
      }
      Boolean selected = Double.isNaN(value) ? null
          : negative == Double.isNaN(comparison.evaluate(value));
      result.evidence.add(new ValueOperatorPlan.Evidence(member.getId(), observation.getId(), selected));
      if (!Boolean.FALSE.equals(selected))
        result.index.insert(footprint.envelope, new Entry(footprint, selected));
    }
    result.index.build();
    return result;
  }

  public Boolean at(StorageScan.Cell cell) {
    if (!projection.equals(cell.projection()))
      throw new IllegalArgumentException("Presence cell and member projections differ");
    boolean unknown = false;
    for (var bounds : cell.bounds()) {
      var box = new Envelope(bounds.minX(), bounds.maxX(), bounds.minY(), bounds.maxY());
      for (Object candidate : index.query(box)) {
        var entry = (Entry) candidate;
        var footprint = entry.footprint();
        if (box.intersection(footprint.envelope).getArea() <= 0) continue;
        if (!footprint.rectangle && !footprint.polygon.relate(
            footprint.polygon.getFactory().toGeometry(box), "2********")) continue;
        if (entry.selected() != null) return true;
        unknown = true;
      }
    }
    return unknown ? null : Boolean.FALSE;
  }
}
