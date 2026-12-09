package org.integratedmodelling.klab.runtime.table;

import java.util.ArrayList;
import java.util.List;
import org.geotools.api.referencing.crs.ProjectedCRS;
import org.geotools.api.referencing.operation.MathTransform;
import org.geotools.geometry.jts.JTS;
import org.geotools.measure.Units;
import org.geotools.referencing.CRS;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.scale.space.Projection;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.klab.runtime.scale.space.ProjectionImpl;
import org.integratedmodelling.klab.runtime.scale.space.ShapeImpl;
import org.locationtech.jts.densify.Densifier;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.Polygonal;
import org.locationtech.jts.geom.util.PolygonExtracter;
import org.locationtech.jts.operation.overlayng.OverlayNG;
import org.locationtech.jts.operation.overlayng.OverlayNGRobust;

/** Polygon overlays use the grid CRS; physical areas use the WGS 84 authalic sphere. */
final class TableCellGeometry {
  private static final GeometryFactory FACTORY = new GeometryFactory();
  private static final double AUTHALIC_RADIUS = 6_371_007.1809;
  private final ProjectionImpl projection;
  private final MathTransform toGeographic;
  private final double segmentLength;

  TableCellGeometry(String code) {
    projection = new ProjectionImpl(code);
    try {
      toGeographic = CRS.findMathTransform(projection.getCRS(),
          ProjectionImpl.promote(Projection.getLatLon()).getCRS());
      segmentLength = projection.getCRS() instanceof ProjectedCRS
          ? Units.METRE.getConverterToAny(projection.getUnit()).convert(1_000.0) : 0;
    } catch (Exception ex) {
      throw new IllegalArgumentException("Cannot compute physical table areas in " + code, ex);
    }
  }

  Geometry zone(Observation member) {
    var scale = GeometryRepository.INSTANCE.scale(member.getGeometry());
    if (scale == null || scale.getSpace() == null || scale.getSpace().getGeometricShape() == null)
      throw new IllegalArgumentException("Table member " + member.getId() + " has no spatial shape");
    var shape = ShapeImpl.promote(scale.getSpace().getGeometricShape());
    var polygon = shape.transform(projection).getJTSGeometry();
    if (!(polygon instanceof Polygonal) || polygon.isEmpty() || !polygon.isValid())
      throw new IllegalArgumentException("Table member " + member.getId() + " requires a valid polygon");
    return polygon;
  }

  static Geometry footprint(StorageScan.Cell cell) {
    var pieces = new ArrayList<Polygon>(cell.bounds().size());
    for (var bounds : cell.bounds()) {
      if (bounds.minX() < bounds.maxX() && bounds.minY() < bounds.maxY())
        pieces.add((Polygon) FACTORY.toGeometry(envelope(bounds)));
    }
    return pieces.size() == 1 ? pieces.getFirst() : FACTORY.createMultiPolygon(pieces.toArray(Polygon[]::new));
  }

  static Point centre(StorageScan.Cell cell) {
    var first = cell.bounds().getFirst();
    double width = first.maxX() - first.minX();
    double x = first.minX() + width / 2;
    if (cell.bounds().size() == 2) {
      var second = cell.bounds().getLast();
      double half = (width + second.maxX() - second.minX()) / 2;
      x = half < width ? first.minX() + half : second.minX() + half - width;
    }
    return FACTORY.createPoint(new Coordinate(x, first.minY() + (first.maxY() - first.minY()) / 2));
  }

  static Point alternateSeamCentre(StorageScan.Cell cell, Point centre) {
    if (cell.bounds().size() != 2 || centre.getX() != cell.bounds().getLast().minX()) return null;
    return FACTORY.createPoint(new Coordinate(cell.bounds().getFirst().maxX(), centre.getY()));
  }

  private static Envelope envelope(StorageScan.CellBounds bounds) {
    return new Envelope(bounds.minX(), bounds.maxX(), bounds.minY(), bounds.maxY());
  }

  static Geometry intersect(Geometry first, Geometry second) {
    if (first == null || second == null) return null;
    if (first == second) return first;
    var a = first.getEnvelopeInternal();
    var b = second.getEnvelopeInternal();
    if (Math.min(a.getMaxX(), b.getMaxX()) <= Math.max(a.getMinX(), b.getMinX())
        || Math.min(a.getMaxY(), b.getMaxY()) <= Math.max(a.getMinY(), b.getMinY())) return null;
    return positive(OverlayNGRobust.overlay(first, second, OverlayNG.INTERSECTION));
  }

  static Geometry outside(Geometry cell, Geometry occupied) {
    if (cell == occupied) return null;
    return occupied == null ? cell
        : positive(OverlayNGRobust.overlay(cell, occupied, OverlayNG.DIFFERENCE));
  }

  static Geometry union(List<Geometry> parts) {
    return switch (parts.size()) {
      case 0 -> null;
      case 1 -> parts.getFirst();
      default -> OverlayNGRobust.union(parts);
    };
  }

  private static Geometry positive(Geometry shape) {
    if (shape.getDimension() != 2 || shape.getArea() == 0) return null;
    if (shape instanceof Polygonal) return shape;
    // Overlay can return a polygon and a separate line on touching zone boundaries.
    var polygons = new ArrayList<Polygon>();
    for (var piece : PolygonExtracter.getPolygons(shape)) polygons.add((Polygon) piece);
    return polygons.size() == 1 ? polygons.getFirst() : FACTORY.createMultiPolygon(polygons.toArray(Polygon[]::new));
  }

  double area(Geometry shape) {
    try {
      Geometry geographic = toGeographic.isIdentity() ? shape : JTS.transform(
          segmentLength > 0 ? Densifier.densify(shape, segmentLength) : shape, toGeographic);
      double sum = 0;
      for (int i = 0; i < geographic.getNumGeometries(); i++) {
        if (!(geographic.getGeometryN(i) instanceof Polygon polygon)) continue;
        double polygonArea = ring(polygon.getExteriorRing().getCoordinates());
        for (int j = 0; j < polygon.getNumInteriorRing(); j++)
          polygonArea -= ring(polygon.getInteriorRingN(j).getCoordinates());
        sum += Math.max(0, polygonArea);
      }
      return sum * AUTHALIC_RADIUS * AUTHALIC_RADIUS;
    } catch (org.geotools.api.referencing.operation.TransformException ex) {
      throw new IllegalArgumentException("Cannot transform table cell area to WGS 84", ex);
    }
  }

  /** Integrate the area element along straight longitude/latitude segments. */
  private double ring(Coordinate[] coordinates) {
    double reference = Math.toRadians(coordinates[0].y);
    double sinReference = Math.sin(reference);
    double area = 0;
    for (int i = 1; i < coordinates.length; i++) {
      var a = coordinates[i - 1];
      var b = coordinates[i];
      double longitude = b.x - a.x;
      if (segmentLength > 0) longitude = Math.IEEEremainder(longitude, 360);
      double half = Math.toRadians((b.y - a.y) / 2);
      double middle = Math.toRadians(a.y + (b.y - a.y) / 2);
      double sincMinusOne = Math.abs(half) < 1e-3
          ? -half * half / 6 : Math.sin(half) / half - 1;
      double delta = 2 * Math.cos((middle + reference) / 2) * Math.sin((middle - reference) / 2);
      area += Math.toRadians(longitude) * (delta * (1 + sincMinusOne) + sinReference * sincMinusOne);
    }
    return Math.abs(area);
  }
}
