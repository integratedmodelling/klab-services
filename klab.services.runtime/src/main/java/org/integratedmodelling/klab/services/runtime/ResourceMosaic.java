package org.integratedmodelling.klab.services.runtime;

import java.util.*;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.common.knowledge.ResourceGeometry;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.geometry.impl.GeometryImpl;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.runtime.scale.space.ShapeImpl;
import org.integratedmodelling.klab.runtime.scale.space.SpaceImpl;
import org.integratedmodelling.klab.utilities.Utils;

/** One direct quality, indexed by sample start. No service access during slice selection. */
final class ResourceMosaic {
  record Grid(String projection, double west, double east, double south, double north,
              long width, long height) {
    double dx() { return (east - west) / width; }
    double dy() { return (north - south) / height; }

    static Grid read(Geometry geometry) {
      var dimension = geometry.dimension(Geometry.Dimension.Type.SPACE);
      if (dimension == null) return null;
      var shape = dimension.getShape();
      if (shape == null || shape.size() != 2 || shape.get(0) <= 0 || shape.get(1) <= 0)
        throw new IllegalArgumentException("Mosaic needs a two-dimensional grid");
      // GeometryImpl.without(TIME) can retain the complete spatial dimension while the
      // outer geometry still encodes as empty. Don't resolve that shard under the empty key.
      var space = geometry.isEmpty() ? SpaceImpl.create(dimension)
          : GeometryRepository.INSTANCE.scale(geometry).getSpace();
      var bounds = space == null ? null : space.getEnvelope();
      if (bounds == null || space.getProjection() == null)
        throw new IllegalArgumentException("Mosaic needs a georeferenced grid");
      var grid = new Grid(space.getProjection().getCode(), bounds.getMinX(), bounds.getMaxX(),
          bounds.getMinY(), bounds.getMaxY(), shape.get(0), shape.get(1));
      if (!(grid.dx() > 0 && grid.dy() > 0 && Double.isFinite(grid.dx() + grid.dy())))
        throw new IllegalArgumentException("Invalid mosaic bounds");
      return grid;
    }

    long x(double value) { return aligned((value - west) / dx()); }
    long y(double value) { return aligned((value - south) / dy()); }

    private static long aligned(double value) {
      if (!Double.isFinite(value) || Math.abs(value - Math.rint(value)) > 1e-6)
        throw new IllegalArgumentException("Mosaic tile boundary is not aligned to the grid");
      return Math.round(value);
    }

    Geometry geometry() {
      return Geometry.create("S2(" + width + "," + height + "){proj=" + projection
          + ",bbox=[" + west + " " + east + " " + south + " " + north + "]}");
    }
  }

  record Tile(Resource resource, Grid grid) {}

  static final String INDEX = "resourceMosaicIndex";

  /** Positions reference the original invocation list. No adapter parameters or files are copied. */
  record Sample(long start, List<Integer> positions, String revision) {}
  record Index(List<Sample> samples) {}

  private final NavigableMap<Long, List<Tile>> slices;
  private final Grid coverage;
  private final List<Resource> members;
  private final Long restoredInstant;

  private ResourceMosaic(NavigableMap<Long, List<Tile>> slices, Grid coverage,
      List<Resource> members, Long restoredInstant) {
    this.slices = Collections.unmodifiableNavigableMap(slices);
    this.coverage = coverage;
    this.members = List.copyOf(members);
    this.restoredInstant = restoredInstant;
  }

  boolean temporal() { return restoredInstant != null || slices.size() > 1; }
  Grid coverage() { return coverage; }
  List<Resource> resources() { return members; }

  private static String revision(List<Tile> tiles) {
    var signature = tiles.stream().map(Tile::resource).map(member -> List.of(member.getUrn(),
        Objects.toString(member.getVersion(), ""), member.getTimestamp(),
        member.getGeometry().encode(), interpretation(member))).toList();
    var encoded = Utils.Json.asString(signature);
    return UUID.nameUUIDFromBytes(encoded.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
  }

  void bindIndex(Map<String, Object> data) {
    bindIndex(data, 0);
  }

  static String indexKey(int stage) {
    return stage == 0 ? INDEX : INDEX + "." + stage;
  }

  void bindIndex(Map<String, Object> data, int stage) {
    if (restoredInstant != null) return;
    var positions = new IdentityHashMap<Resource, Integer>();
    for (int i = 0; i < members.size(); i++) positions.put(members.get(i), i);
    var samples = new ArrayList<Sample>();
    slices.forEach((start, tiles) -> samples.add(new Sample(start,
        tiles.stream().map(tile -> positions.get(tile.resource())).toList(), revision(tiles))));
    var encoded = Utils.Json.asString(new Index(samples));
    var saved = data.putIfAbsent(indexKey(stage), encoded);
    if (saved != null && !encoded.equals(saved))
      throw new IllegalArgumentException("Saved resource mosaic no longer matches its sources");
  }

  /** Each scheduled transaction compiles independently. Reopen only this date under its caller. */
  static ResourceMosaic restore(String encoded, long instant, List<String> urns,
      java.util.function.Function<String, Resource> retrieve) {
    var byDate = new TreeMap<Long, Sample>();
    var seen = new BitSet();
    for (var sample : Utils.Json.parseObject(encoded, Index.class).samples()) {
      if (sample.positions().isEmpty() || byDate.put(sample.start(), sample) != null)
        throw new IllegalArgumentException("Invalid saved mosaic date");
      for (int i : sample.positions()) {
        if (i < 0 || i >= urns.size() || seen.get(i))
          throw new IllegalArgumentException("Invalid saved mosaic member");
        seen.set(i);
      }
    }
    if (byDate.isEmpty() || seen.cardinality() != urns.size())
      throw new IllegalArgumentException("Incomplete saved mosaic");
    var selected = nearest(byDate, instant);
    var members = selected.positions().stream().map(urns::get).map(retrieve).toList();
    var slice = of(members, instant);
    if (slice.slices.size() != 1 || slice.slices.firstKey() != selected.start()
        || !selected.revision().equals(revision(slice.slices.firstEntry().getValue())))
      throw new IllegalArgumentException("Saved mosaic sample no longer matches its sources");
    return slice;
  }

  void requireCoverage(Geometry geometry) {
    if (coverage == null || geometry == null || geometry.getDimensions().isEmpty()) return;
    var target = Grid.read(geometry);
    if (target == null || !coverage.projection.equals(target.projection)
        || target.west < coverage.west - coverage.dx() * 1e-6
        || target.south < coverage.south - coverage.dy() * 1e-6
        || target.east > coverage.east + coverage.dx() * 1e-6
        || target.north > coverage.north + coverage.dy() * 1e-6)
      throw new IllegalArgumentException("The requested grid is outside the mosaic or uses a different CRS");
    for (var slice : slices.values()) {
      if (slice.size() == 1) continue;
      for (var tile : slice) {
        var grid = tile.grid;
        if (grid.east <= target.west || grid.west >= target.east
            || grid.north <= target.south || grid.south >= target.north) continue;
        target.x(Math.max(grid.west, target.west));
        target.x(Math.min(grid.east, target.east));
        target.y(Math.max(grid.south, target.south));
        target.y(Math.min(grid.north, target.north));
      }
    }
  }

  List<Tile> select(Long instant) {
    if (restoredInstant != null && !restoredInstant.equals(instant))
      throw new IllegalStateException("Scheduled mosaic used outside its restored interval");
    return instant == null ? slices.firstEntry().getValue() : nearest(slices, instant);
  }

  private static <T> T nearest(NavigableMap<Long, T> slices, long instant) {
    var before = slices.floorEntry(instant);
    var after = slices.ceilingEntry(instant);
    if (before == null) return after.getValue();
    if (after == null || Long.compareUnsigned(instant - before.getKey(), after.getKey() - instant) <= 0)
      return before.getValue();
    return after.getValue();
  }

  static ResourceMosaic of(List<Resource> resources) {
    if (resources.size() < 2) throw new IllegalArgumentException("Missing mosaic members");
    return of(resources, null);
  }

  private static ResourceMosaic of(List<Resource> resources, Long restoredInstant) {
    var slices = new TreeMap<Long, List<Tile>>();
    var ends = new HashMap<Long, Long>();
    var identifiers = new HashSet<String>();
    List<Object> interpretation = null;
    Boolean dated = null;
    for (var resource : resources) {
      if (resource == null || resource.getUrn() == null || resource.getGeometry() == null
          || resource.getType() != Artifact.Type.NUMBER || resource.getAdapterType() == null)
        throw new IllegalArgumentException("A mosaic requires numeric resources with known geometries");
      if (!identifiers.add(resource.getUrn()))
        throw new IllegalArgumentException("Duplicate mosaic member " + resource.getUrn());
      var signature = interpretation(resource);
      if (interpretation == null) interpretation = signature;
      else if (!interpretation.equals(signature))
        throw new IllegalArgumentException("Incompatible mosaic representation or interpretation at "
            + resource.getUrn());

      var geometry = resource.getGeometry();
      var time = geometry.dimension(Geometry.Dimension.Type.TIME);
      if (dated != null && dated != (time != null))
        throw new IllegalArgumentException("Cannot mix dated and undated mosaic members");
      dated = time != null;
      long start = 0;
      if (dated) {
        var from = time.getParameters().get(GeometryImpl.PARAMETER_TIME_START, Long.class);
        var to = time.getParameters().get(GeometryImpl.PARAMETER_TIME_END, Long.class);
        if (from == null) {
          // A locator or an encoded period can supply the date without an explicit tstart.
          var sample = ResourceGeometry.declaration(geometry);
          if (sample != null) {
            from = sample.start();
            to = sample.end();
          }
        }
        if (from == null || to != null && to < from || time.size() > 1)
          throw new IllegalArgumentException("Expected one dated sample for " + resource.getUrn());
        start = from;
        if (ends.containsKey(start) && !Objects.equals(ends.get(start), to))
          throw new IllegalArgumentException("Mosaic tiles disagree on the sample end");
        ends.put(start, to);
      }
      var grid = Grid.read(geometry);
      if (grid != null && geometry.dimension(Geometry.Dimension.Type.SPACE).getParameters()
          .containsKey(GeometryImpl.PARAMETER_SPACE_SHAPE)
          && !ShapeImpl.promote(GeometryRepository.INSTANCE.scale(geometry).getSpace()
              .getGeometricShape()).getJTSGeometry().isRectangle())
        throw new IllegalArgumentException("Mosaic members require rectangular footprints");
      if (geometry.getDimensions().size() != (grid == null ? 0 : 1) + (dated ? 1 : 0))
        throw new IllegalArgumentException("Unsupported mosaic dimensions at " + resource.getUrn());
      slices.computeIfAbsent(start, ignored -> new ArrayList<>()).add(new Tile(resource, grid));
    }
    Grid coverage = union(slices.firstEntry().getValue());
    for (var slice : slices.tailMap(slices.firstKey(), false).values())
      if (!Objects.equals(coverage, union(slice)))
        throw new IllegalArgumentException("Mosaic samples must cover the same aligned grid");
    slices.replaceAll((key, tiles) -> List.copyOf(tiles));
    return new ResourceMosaic(slices, coverage, resources, restoredInstant);
  }

  private static List<Object> interpretation(Resource resource) {
    var values = new ArrayList<Object>();
    values.add(resource.getAdapterType());
    values.add(resource.getCodelists() == null ? List.of() : resource.getCodelists().stream().sorted().toList());
    var overrides = Urn.of(resource.getUrn()).getParameters();
    for (var key : List.of("unit", "units", "im:unit", "currency", "codelist", "band",
        "bandMixer", "classValue", "transform", "scale", "offset", "dataType", "semantics")) {
      Object value = overrides.get(key);
      if (value == null && resource.getParameters() != null) value = resource.getParameters().get(key);
      if (value == null && resource.getMetadata() != null) value = resource.getMetadata().get(key);
      values.add(Objects.toString(value, null));
    }
    return values;
  }

  /** Disjoint rectangles whose total cell count fills their bounding grid have no holes. */
  private static Grid union(List<Tile> tiles) {
    var first = tiles.getFirst().grid();
    if (tiles.size() == 1) return first;
    double west = Double.POSITIVE_INFINITY, south = west, east = -west, north = east;
    long area = 0;
    for (int i = 0; i < tiles.size(); i++) {
      var grid = tiles.get(i).grid();
      if (grid == null || !first.projection.equals(grid.projection)
          || first.x(grid.east) - first.x(grid.west) != grid.width
          || first.y(grid.north) - first.y(grid.south) != grid.height)
        throw new IllegalArgumentException("Mosaic tiles require the same projection and cell size");
      for (int j = 0; j < i; j++) {
        var other = tiles.get(j).grid();
        if (first.x(grid.west) < first.x(other.east) && first.x(other.west) < first.x(grid.east)
            && first.y(grid.south) < first.y(other.north) && first.y(other.south) < first.y(grid.north))
          throw new IllegalArgumentException("Overlapping mosaic tiles at " + tiles.get(i).resource().getUrn());
      }
      west = Math.min(west, grid.west);
      east = Math.max(east, grid.east);
      south = Math.min(south, grid.south);
      north = Math.max(north, grid.north);
      area = Math.addExact(area, Math.multiplyExact(grid.width, grid.height));
    }
    long width = first.x(east) - first.x(west), height = first.y(north) - first.y(south);
    if (area != Math.multiplyExact(width, height))
      throw new IllegalArgumentException("Gap between mosaic tiles");
    return new Grid(first.projection, west, east, south, north, width, height);
  }
}
