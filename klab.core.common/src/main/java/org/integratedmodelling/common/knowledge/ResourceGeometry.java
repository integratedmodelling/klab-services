package org.integratedmodelling.common.knowledge;

import static org.integratedmodelling.klab.api.geometry.impl.GeometryImpl.*;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.integratedmodelling.common.lang.QuantityImpl;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.geometry.impl.GeometryImpl;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time.Resolution;
import org.integratedmodelling.klab.api.services.ResourcesService.ResourceFootprint;

/** Details for resource editors. Preview only geometry encoded on the descriptor. */
public final class ResourceGeometry {
  private ResourceGeometry() {}

  public static final String POLICY = "tpolicy";
  public enum Policy { LOGICAL, PHYSICAL }
  public record Timeline(Long start, Long end, Time.Type type, Resolution.Type unit, Double step,
                         Policy policy) {
    public Timeline(Long start, Long end, Time.Type type, Resolution.Type unit, Double step) {
      this(start, end, type, unit, step, null);
    }

    public boolean logical() {
      return type == Time.Type.LOGICAL || type == Time.Type.GRID && policy == Policy.LOGICAL;
    }

    public boolean requiresPhysical() {
      return type == Time.Type.PHYSICAL || type == Time.Type.GRID && policy == Policy.PHYSICAL;
    }
  }
  public record Preview(String encoding, Timeline time, ResourceFootprint space,
                        boolean locator, boolean irregular, boolean hasSpace) {
    public Preview(Geometry geometry, ResourceFootprint space) {
      this(geometry.encode(), timeline(geometry), space, has(geometry, PARAMETER_TIME_LOCATOR),
          has(geometry, PARAMETER_TIME_TRANSITIONS), geometry.dimension(Geometry.Dimension.Type.SPACE) != null);
    }
  }

  private static boolean has(Geometry geometry, String parameter) {
    var dimension = geometry.dimension(Geometry.Dimension.Type.TIME);
    return dimension != null && dimension.getParameters().containsKey(parameter);
  }

  /** Keep a point distinct from an open interval. Irregular schedules have their own sampler. */
  public static Timeline declaration(Geometry geometry) {
    if (geometry == null || has(geometry, PARAMETER_TIME_TRANSITIONS)) return null;
    var time = timeline(geometry);
    return has(geometry, PARAMETER_TIME_LOCATOR)
        ? new Timeline(time.start(), time.start(), Time.Type.PHYSICAL, null, null) : time;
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
      var quantity = QuantityImpl.parse(grid);
      if (quantity != null && quantity.getUnit() != null) {
        var resolution = Resolution.of(quantity);
        unit = resolution.getType();
        step = resolution.getMultiplier();
      }
    }
    var policy = parameters.get(POLICY, String.class);
    return new Timeline(start, end, type, unit, step,
        policy == null ? null : Policy.valueOf(policy.toUpperCase(Locale.ROOT)));
  }

  /** Locators, legacy grids without cadence and irregular transitions are not form edits. */
  public static void validate(Geometry geometry) {
    var dimension = geometry == null ? null : geometry.dimension(Geometry.Dimension.Type.TIME);
    if (dimension == null) return;
    var parameters = dimension.getParameters();
    var time = timeline(geometry);
    if (time.type() == null || parameters.containsKey(PARAMETER_TIME_LOCATOR)
        || parameters.containsKey(PARAMETER_TIME_TRANSITIONS)) return;
    validate(time, time.policy() == null && !dimension.isRegular());
  }

  private static void validate(Timeline edit, boolean legacy) {
    if (edit.type() == null) throw new IllegalArgumentException("Select a time type");
    if (edit.policy() != null && edit.type() != Time.Type.GRID)
      throw new IllegalArgumentException("Only a time grid takes a separate coverage policy");
    if (edit.start() != null && edit.end() != null && edit.start() >= edit.end())
      throw new IllegalArgumentException("End must be after start");
    if ((edit.type() == Time.Type.GRID || edit.type() == Time.Type.PHYSICAL)
        && edit.start() == null)
      throw new IllegalArgumentException("This time type requires a start");
    if (edit.type() == Time.Type.REAL && edit.start() == null)
      throw new IllegalArgumentException("Real time requires a start");
    if (edit.step() != null && (edit.unit() == null || !Double.isFinite(edit.step()) || edit.step() <= 0))
      throw new IllegalArgumentException("Enter a positive step and select its unit");
    if (edit.type() == Time.Type.GRID && edit.unit() == null && !legacy)
      throw new IllegalArgumentException("A time grid requires a unit");
    if (edit.type() == Time.Type.GRID && edit.unit() != null) {
      try {
        new org.integratedmodelling.klab.api.digitaltwin.OccurrenceSchedule.Cadence(
            edit.step() == null ? 1 : edit.step(), edit.unit());
      } catch (RuntimeException invalid) {
        throw new IllegalArgumentException(invalid.getMessage(), invalid);
      }
    }
  }

  public static Geometry updateTime(Geometry geometry, Timeline edit) {
    validate(edit, false);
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
    set(parameters, POLICY, edit.policy() == null ? null : edit.policy().name().toLowerCase(Locale.ROOT));
    set(parameters, PARAMETER_TIME_SCOPE_UNIT, edit.unit() == null ? null : edit.unit().name().toLowerCase(Locale.ROOT));
    set(parameters, PARAMETER_TIME_SCOPE, edit.unit() == null ? null : edit.step() == null ? 1.0 : edit.step());
    long count = 1;
    if (edit.type() == Time.Type.GRID && edit.end() == null) {
      count = Geometry.UNDEFINED;
    } else if (edit.type() == Time.Type.GRID && edit.unit().isRegular()) {
      double interval = edit.unit().getMilliseconds() * (edit.step() == null ? 1.0 : edit.step());
      double steps = ((double) edit.end() - edit.start()) / interval;
      count = steps >= Long.MAX_VALUE ? Geometry.INFINITE_SIZE : (long) steps + 1;
    } else if (edit.type() == Time.Type.REAL && edit.end() == null) {
      count = Geometry.INFINITE_SIZE;
    }
    return Geometry.create(updated.withTemporalShape(count).encode());
  }

  private static void set(java.util.Map<String, Object> parameters, String key, Object value) {
    if (value == null) parameters.remove(key);
    else parameters.put(key, value);
  }

  /** Bounds already expressed in longitude and latitude need no projection service. */
  public static ResourceFootprint footprint(Geometry geometry) {
    var dimension = geometry == null ? null : geometry.dimension(Geometry.Dimension.Type.SPACE);
    if (dimension == null) return null;
    var projection = dimension.getParameters().get(PARAMETER_SPACE_PROJECTION, String.class);
    if (projection != null && !"EPSG:4326".equalsIgnoreCase(projection)
        && !"CRS:84".equalsIgnoreCase(projection)) return null;
    var bounds = encodedBounds(dimension);
    if (bounds == null) return null;
    var nativeFootprint = footprint(dimension, bounds[0], bounds[2], bounds[1], bounds[3]);
    if (nativeFootprint != null) return nativeFootprint;

    // Legacy descriptors can contain west, south, east, north in the geographic bbox.
    if (bounds[0] < -180 || bounds[2] > 180) return null;
    return footprint(dimension, bounds[0], bounds[1], bounds[2], bounds[3]);
  }

  /** Catalog projection can resolve encoded bounds or shapes that lack a literal geographic box. */
  public static boolean hasEncodedFootprint(Geometry geometry) {
    var dimension = geometry == null ? null : geometry.dimension(Geometry.Dimension.Type.SPACE);
    return dimension != null && (dimension.getParameters().containsKey(PARAMETER_SPACE_BOUNDINGBOX)
        || dimension.getParameters().containsKey(PARAMETER_SPACE_SHAPE));
  }

  public static double[] encodedBounds(Geometry.Dimension dimension) {
    var box = dimension.getParameters().get(PARAMETER_SPACE_BOUNDINGBOX);
    if (box == null) return null;
    try {
      double[] bounds = box instanceof List<?> list
          ? list.stream().mapToDouble(v -> Double.parseDouble(String.valueOf(v))).toArray()
          : Arrays.stream(box.toString().replace("[", "").replace("]", "").strip().split("[,\\s]+"))
              .mapToDouble(Double::parseDouble).toArray();
      return bounds.length == 4 ? bounds : null;
    } catch (NumberFormatException invalid) {
      return null;
    }
  }

  public static ResourceFootprint footprint(Geometry.Dimension dimension, double west, double south,
      double east, double north) {
    if (!Double.isFinite(west) || !Double.isFinite(east) || !Double.isFinite(south) || !Double.isFinite(north)
        || west > east || south > north || south < -90 || north > 90) return null;
    // A full longitude turn covers the world even when grid edges extend past the antimeridian.
    if (east - west >= 360) {
      west = -180;
      east = 180;
    } else if (west < -180 || east > 180) {
      return null;
    }
    var shape = dimension.getShape();
    Long columns = shape == null || shape.size() < 2 || shape.get(0) <= 0 ? null : shape.get(0);
    Long rows = shape == null || shape.size() < 2 || shape.get(1) <= 0 ? null : shape.get(1);
    return new ResourceFootprint(west, south, east, north, dimension.isRegular()
        && (columns != null && rows != null || dimension.getParameters().containsKey(PARAMETER_SPACE_GRIDRESOLUTION)
            || dimension.getParameters().containsKey(PARAMETER_SPACE_GRIDURN)), columns, rows);
  }
}
