package org.integratedmodelling.klab.resources;

import static org.integratedmodelling.klab.api.geometry.impl.GeometryImpl.*;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.geometry.impl.GeometryImpl;
import org.integratedmodelling.klab.api.knowledge.observation.scale.space.Envelope;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time.Resolution;
import org.integratedmodelling.klab.api.lang.Quantity;
import org.integratedmodelling.klab.runtime.scale.space.EnvelopeImpl;
import org.integratedmodelling.klab.runtime.scale.space.ProjectionImpl;
import org.integratedmodelling.klab.runtime.scale.space.ShapeImpl;
import org.integratedmodelling.klab.runtime.scale.time.TimeImpl;

/** Details for resource editors. Preview only geometry encoded on the descriptor. */
public final class ResourceGeometry {
  private ResourceGeometry() {}

  public record Timeline(Long start, Long end, Time.Type type, Resolution.Type unit, Double step) {}
  public record Footprint(double west, double south, double east, double north,
      boolean grid, Long columns, Long rows) {}
  public record Preview(String encoding, Timeline time, Footprint space) {}

  public static Preview preview(Geometry geometry) {
    return new Preview(geometry.encode(), timeline(geometry), footprint(geometry));
  }

  public static Timeline timeline(Geometry geometry) {
    var dimension = geometry == null ? null : geometry.dimension(Geometry.Dimension.Type.TIME);
    if (dimension == null) return null;
    var parameters = dimension.getParameters();
    Long start = parameters.get(PARAMETER_TIME_START, Long.class);
    Long end = parameters.get(PARAMETER_TIME_END, Long.class);
    long[] period = parameters.get(PARAMETER_TIME_PERIOD, long[].class);
    if (period != null && period.length == 2) {
      start = period[0];
      end = period[1];
    } else if (parameters.containsKey(PARAMETER_TIME_LOCATOR)) {
      start = parameters.get(PARAMETER_TIME_LOCATOR, Long.class);
    }
    String representation = parameters.get(PARAMETER_TIME_REPRESENTATION, String.class);
    var type = dimension.isGeneric() ? Time.Type.LOGICAL : switch (
        representation == null ? "" : representation.strip().toUpperCase(Locale.ROOT)) {
      case "" -> start == null && end == null ? null : Time.Type.PHYSICAL;
      case "GENERIC" -> Time.Type.LOGICAL;
      case "SPECIFIC" -> Time.Type.PHYSICAL;
      default -> Time.Type.valueOf(representation.strip().toUpperCase(Locale.ROOT));
    };
    String unitName = parameters.get(PARAMETER_TIME_SCOPE_UNIT, String.class);
    var unit = unitName == null ? null : Resolution.Type.parse(unitName);
    Double step = parameters.get(PARAMETER_TIME_SCOPE, Double.class);
    String grid = parameters.get(PARAMETER_TIME_GRIDRESOLUTION, String.class);
    if (unit == null && grid != null) {
      var resolution = Resolution.of(Quantity.create(grid));
      unit = resolution.getType();
      step = resolution.getMultiplier();
    }
    return new Timeline(start, end, type, unit, step);
  }

  public static Geometry updateTime(Geometry geometry, Timeline edit) {
    if (edit.type() == null) throw new IllegalArgumentException("Select a time type");
    if (edit.start() != null && edit.end() != null && edit.start() >= edit.end())
      throw new IllegalArgumentException("End must be after start");
    if ((edit.type() == Time.Type.GRID || edit.type() == Time.Type.PHYSICAL)
        && (edit.start() == null || edit.end() == null))
      throw new IllegalArgumentException("This time type requires a start and end");
    if (edit.type() == Time.Type.REAL && edit.start() == null)
      throw new IllegalArgumentException("Real time requires a start");
    if (edit.step() != null && (edit.unit() == null || !Double.isFinite(edit.step()) || edit.step() <= 0))
      throw new IllegalArgumentException("Enter a positive step and select its unit");
    if (edit.type() == Time.Type.GRID && edit.unit() == null)
      throw new IllegalArgumentException("A time grid requires a unit");

    if (edit.equals(timeline(geometry))) return geometry;
    var updated = ((GeometryImpl) Geometry.create(
        geometry == null || geometry.isUniversal() ? "X" : geometry.encode()))
        .temporal(edit.type() == Time.Type.GRID || edit.type() == Time.Type.REAL);
    var dimension = (GeometryImpl.DimensionImpl) updated.dimension(Geometry.Dimension.Type.TIME);
    var parameters = dimension.getParameters();
    if (parameters.containsKey(PARAMETER_TIME_TRANSITIONS))
      throw new IllegalArgumentException("Edit irregular transition points in the geometry encoding");
    dimension.setGeneric(edit.type() == Time.Type.LOGICAL);
    dimension.setRegular(edit.type() == Time.Type.GRID || edit.type() == Time.Type.REAL);
    updated.withTimeType(edit.type().name().toLowerCase(Locale.ROOT));
    parameters.remove(PARAMETER_TIME_PERIOD);
    parameters.remove(PARAMETER_TIME_LOCATOR);
    parameters.remove(PARAMETER_TIME_GRIDRESOLUTION);
    set(parameters, PARAMETER_TIME_START, edit.start());
    set(parameters, PARAMETER_TIME_END, edit.end());
    set(parameters, PARAMETER_TIME_SCOPE_UNIT, edit.unit() == null ? null : edit.unit().name().toLowerCase(Locale.ROOT));
    set(parameters, PARAMETER_TIME_SCOPE, edit.unit() == null ? null : edit.step() == null ? 1.0 : edit.step());
    long count = edit.type() == Time.Type.GRID ? TimeImpl.create(dimension).size()
        : edit.type() == Time.Type.REAL && edit.end() == null ? Geometry.INFINITE_SIZE : 1;
    return Geometry.create(updated.withTemporalShape(count).encode());
  }

  private static void set(java.util.Map<String, Object> parameters, String key, Object value) {
    if (value == null) parameters.remove(key);
    else parameters.put(key, value);
  }

  public static Footprint footprint(Geometry geometry) {
    var dimension = geometry == null ? null : geometry.dimension(Geometry.Dimension.Type.SPACE);
    if (dimension == null) return null;
    var parameters = dimension.getParameters();
    try {
      Envelope extent;
      var box = parameters.get(PARAMETER_SPACE_BOUNDINGBOX);
      var projection = parameters.get(PARAMETER_SPACE_PROJECTION, String.class);
      if (box != null) {
        double[] bounds = box instanceof List<?> list
            ? list.stream().mapToDouble(v -> Double.parseDouble(v.toString())).toArray()
            : Arrays.stream(box.toString().replace("[", "").replace("]", "").strip().split("[,\\s]+"))
                .mapToDouble(Double::parseDouble).toArray();
        if (bounds.length != 4) return null;
        if (projection == null || "EPSG:4326".equalsIgnoreCase(projection) || "CRS:84".equalsIgnoreCase(projection)) {
          return footprint(dimension, bounds[0], bounds[2], bounds[1], bounds[3]);
        }
        extent = EnvelopeImpl.create(bounds[0], bounds[1], bounds[2], bounds[3], new ProjectionImpl(projection));
      } else {
        var shape = parameters.get(PARAMETER_SPACE_SHAPE, String.class);
        if (shape == null) return null;
        extent = (projection == null ? ShapeImpl.create(shape) : ShapeImpl.create(shape, new ProjectionImpl(projection))).getEnvelope();
      }
      var geographic = extent.transform(new ProjectionImpl("EPSG:4326"), true);
      return footprint(dimension, geographic.getMinX(), geographic.getMinY(), geographic.getMaxX(), geographic.getMaxY());
    } catch (RuntimeException unavailable) {
      return null;
    }
  }

  private static Footprint footprint(Geometry.Dimension dimension, double west, double south,
      double east, double north) {
    if (!Double.isFinite(west) || !Double.isFinite(east) || !Double.isFinite(south) || !Double.isFinite(north)
        || west > east || south > north || west < -180 || east > 180 || south < -90 || north > 90) return null;
    var shape = dimension.getShape();
    Long columns = shape == null || shape.size() < 2 || shape.get(0) <= 0 ? null : shape.get(0);
    Long rows = shape == null || shape.size() < 2 || shape.get(1) <= 0 ? null : shape.get(1);
    return new Footprint(west, south, east, north, dimension.isRegular()
        && (columns != null && rows != null || dimension.getParameters().containsKey(PARAMETER_SPACE_GRIDRESOLUTION)
            || dimension.getParameters().containsKey(PARAMETER_SPACE_GRIDURN)), columns, rows);
  }
}
