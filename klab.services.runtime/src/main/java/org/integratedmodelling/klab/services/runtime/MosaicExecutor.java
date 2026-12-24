package org.integratedmodelling.klab.services.runtime;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resources.adapters.ResourceAdapter;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.api.services.runtime.ScalarComputation;
import org.integratedmodelling.klab.common.data.Instance;
import org.integratedmodelling.klab.data.AbstractResourceContextualizer;
import org.integratedmodelling.klab.data.LocalResourceContextualizer;
import org.integratedmodelling.klab.data.RemoteResourceContextualizer;
import org.integratedmodelling.klab.runtime.storage.NumericResourceBuffer;
import org.integratedmodelling.klab.runtime.storage.TemporalHistory;

/** One transaction and traversal per output shard, independent of the number of sources. */
final class MosaicExecutor extends AbstractExecutor {
  private final ResourceMosaic mosaic;
  private final Long initial;
  private ScalarComputation transform;

  void transform(ScalarComputation computation) {
    transform = Objects.requireNonNull(computation, "Cannot compile mosaic scalar actions");
  }

  MosaicExecutor(CompiledDataflow.CallDescriptors info, Observation observation,
      Map<String, Observation> dependencies, ContextScope scope, ShardExecution shards,
      ResourceMosaic mosaic) {
    super(info, observation, scope, dependencies, shards);
    this.mosaic = mosaic;
    var time = GeometryRepository.INSTANCE.scale(observation.getGeometry()).getTime();
    initial = time == null || time.getStart() == null ? null : time.getStart().getMilliseconds();
  }

  @Override public boolean validate() {
    var adapter = callInfo.embeddedAdapter();
    for (var resource : mosaic.resources()) {
      if (adapter != null && !adapter.validate(resource, scope,
          ResourceAdapter.Validator.LifecyclePhase.PreContextualization)) {
        cause = new IllegalArgumentException("Invalid mosaic member " + resource.getUrn());
        return false;
      }
    }
    return true;
  }

  @Override protected List<String> temporalOutputPorts() {
    return (resourceExecution != null || mosaic.temporal())
        && Boolean.TRUE.equals(observation.getMetadata().get(TemporalHistory.EPHEMERAL))
        ? List.of(Dataflow.SELF_ID) : List.of();
  }

  @Override protected boolean run(Scheduler.Event event, Map<String, Storage.Scanner> scanners,
      ContextScope scope, RuntimeService.ContextualizationScope context) {
    Long instant = initial;
    if (event != null && event.getType() != Scheduler.Event.Type.INITIALIZATION && event.hasTime())
      instant = event.getTime().getStart().getMilliseconds();
    else if (!temporalOutputPorts().isEmpty())
      instant = null; // A changing quality starts from the earliest available state.
    if (resourceExecution != null) instant = resourceExecution.selected(event).source();
    var tiles = mosaic.select(instant);
    if (transform != null) {
      var output = scanners.get(Dataflow.SELF_ID);
      var input = samples(tiles, output, (source, buffer) -> read(source, buffer, event, scope, context));
      if (input == null) return false;
      var bindings = new HashMap<>(scanners);
      bindings.put("__prior_self", input);
      return transform.execute(bindings, event, scope);
    }
    if (tiles.size() == 1)
      return read(tiles.getFirst().resource(), scanners.get(Dataflow.SELF_ID), event, scope, context);
    if (!(scanners.get(Dataflow.SELF_ID) instanceof Storage.DoubleScanner output))
      throw new IllegalArgumentException("Spatial mosaics require a double output grid");
    return compose(tiles, output, (resource, buffer) -> read(resource, buffer, event, scope, context));
  }

  private boolean read(Resource source, Storage.Scanner scanner, Scheduler.Event event,
      ContextScope scope, RuntimeService.ContextualizationScope context) {
    var grid = TemporalGeometry.localize(scanner.shard().getGeometry(), event);
    var adapter = callInfo.embeddedAdapter();
    Resource resource;
    AbstractResourceContextualizer reader;
    if (adapter != null) {
      resource = adapter.hasContextualizer() ? adapter.contextualize(source, grid, scope) : source;
      reader = new LocalResourceContextualizer(adapter, resource, observation, dependencies);
    } else {
      var service = scope.findService(ResourcesService.class, s -> s.serviceId().equals(source.getServiceId()))
          .orElseThrow(() -> new IllegalStateException("Unavailable provider for " + source.getUrn()));
      resource = callInfo.adapterDescriptor().isContextualizing()
          ? service.contextualizeResource(source, grid, scope) : source;
      reader = new RemoteResourceContextualizer(service, resource, observation, dependencies);
    }
    boolean success = reader.contextualizeMember(scanner, event, scope, context, grid);
    if (success && context instanceof ContextualizationScopeImpl local && local.usage != null)
      local.usage.resource(resource);
    return success;
  }

  @FunctionalInterface interface Read {
    boolean read(Resource resource, Storage.DoubleScanner scanner);
  }

  /** Read just the intersecting windows. Write once in the destination's own (possibly masked) order. */
  static boolean compose(List<ResourceMosaic.Tile> tiles, Storage.DoubleScanner output, Read reader) {
    var input = samples(tiles, output, reader);
    if (input == null) return false;
    while (output.hasNext()) output.add(input.currentCell());
    return true;
  }

  /** Follow the destination's traversal, including masks. A scalar step consumes the
   * current sample once before advancing the writable cursor. */
  private static final class Samples implements Storage.DoubleScanner {
    private final Storage.Scanner output;
    private final int width;
    private final java.util.function.IntToDoubleFunction values;
    private final long[] xy = new long[2];
    private long next;

    Samples(Storage.Scanner output, int width, java.util.function.IntToDoubleFunction values) {
      this.output = output;
      this.width = width;
      this.values = values;
    }

    private double currentCell() {
      if (width == 0) return values.applyAsDouble(Math.toIntExact(output.position()));
      output.spatialCoordinates(xy);
      return values.applyAsDouble(Math.toIntExact(xy[1] * width + xy[0]));
    }
    @Override public double peek() {
      if (next > output.position()) throw new IllegalStateException("Mosaic cell already consumed");
      return currentCell();
    }
    @Override public double get() {
      double value = peek();
      next = output.position() + 1;
      return value;
    }
    @Override public boolean hasNext() { return position() < size(); }
    // A masked destination can skip positions between two consecutive reads.
    @Override public long position() { return Math.max(next, output.position()); }
    @Override public long size() { return output.size(); }
    @Override public Storage.Shard shard() { return output.shard(); }
    @Override public void add(double value) { throw new UnsupportedOperationException("Read-only mosaic"); }
    @Override public long nextLong() { throw new UnsupportedOperationException("Use get()"); }
  }

  private static Samples samples(List<ResourceMosaic.Tile> tiles, Storage.Scanner output, Read reader) {
    var target = ResourceMosaic.Grid.read(output.shard().getGeometry());
    if (tiles.size() == 1) {
      var geometry = target == null ? output.shard().getGeometry() : target.geometry();
      var buffer = NumericResourceBuffer.create(geometry, target == null ? Data.FillCurve.UNSPECIFIED
          : Data.FillCurve.D2_YX, Storage.DoubleScanner.class);
      if (!reader.read(tiles.getFirst().resource(), (Storage.DoubleScanner) buffer)) return null;
      var payload = Instance.newBuilder();
      buffer.finish(payload);
      return new Samples(output, target == null ? 0 : Math.toIntExact(target.width()),
          payload.getDoubleData()::get);
    }
    if (target == null) throw new IllegalArgumentException("Spatial mosaic needs a target grid");
    int width = Math.toIntExact(target.width());
    double[] values = new double[Math.toIntExact(Math.multiplyExact(target.width(), target.height()))];
    int written = 0;
    for (var tile : tiles) {
      var grid = tile.grid();
      if (!grid.projection().equals(target.projection()))
        throw new IllegalArgumentException("Spatial mosaic and target projections differ");
      double west = Math.max(grid.west(), target.west()), east = Math.min(grid.east(), target.east());
      double south = Math.max(grid.south(), target.south()), north = Math.min(grid.north(), target.north());
      if (east <= west || north <= south) continue;
      int x = Math.toIntExact(target.x(west)), y = Math.toIntExact(target.y(south));
      int w = Math.toIntExact(target.x(east)) - x, h = Math.toIntExact(target.y(north)) - y;
      if (w == 0 || h == 0) continue;
      var window = new ResourceMosaic.Grid(target.projection(), west, east, south, north, w, h);
      var buffer = NumericResourceBuffer.create(window.geometry(), Data.FillCurve.D2_YX,
          Storage.DoubleScanner.class);
      if (!reader.read(tile.resource(), (Storage.DoubleScanner) buffer)) return null;
      var payload = Instance.newBuilder();
      buffer.finish(payload);
      var samples = payload.getDoubleData();
      for (int row = 0; row < h; row++)
        for (int col = 0; col < w; col++)
          values[(row + y) * width + x + col] = samples.get(row * w + col);
      written += w * h;
    }
    if (written != values.length)
      throw new IllegalArgumentException("Requested grid exceeds the spatial mosaic");
    return new Samples(output, width, i -> values[i]);
  }
}
