package org.integratedmodelling.klab.runtime.storage;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import javax.imageio.ImageIO;
import org.geotools.api.referencing.FactoryException;
import org.geotools.api.referencing.operation.TransformException;
import org.geotools.geometry.jts.ReferencedEnvelope;
import org.geotools.referencing.CRS;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.view.modeler.visualization.ColorRamp;
import org.integratedmodelling.klab.utilities.Utils;

/** A bounded, georeferenced preview of committed quality values for a web map. */
public final class StoragePreview {
  private static final int MAX_SIDE = 384;
  private static final double WORLD_LIMIT = 20037508.342789244;

  private StoragePreview() {}

  /** Bounds in west, south, east, north order. Pixels use Web Mercator. */
  public record Image(byte[] png, double[] bounds) {}

  public static Image render(Observation observation, Storage storage) {
    return render(observation, storage, null, null);
  }

  public static Image render(Observation observation, Storage storage, Long at, String event) {
    var slice = sliceAt(observation, at, event);
    if (slice == null) return null;
    var grid = ConformantScan.Grid.read(
        observation.getGeometry().encode(), "EPSG:4326", false);
    var request = new StorageScan.Request<>(slice,
        new StorageScan.Layout(Data.FillCurve.D2_XY, 1, 0, 0, storage.getNativeType()),
        null, List.of(), null, Storage.Scanner.class, StorageScan.Access.READ_ONLY,
        StorageScan.Precision.LOSSLESS, StorageScan.Coverage.MISSING_OUTSIDE,
        StorageScan.Sampling.EXACT, StorageScan.Budget.defaults());
    try (var session = storage.open(storage.plan(request))) {
      return render(grid, session.scanners().getFirst(), observation, colorRange(observation, storage, slice, at != null));
    } catch (FactoryException | TransformException | IOException exception) {
      throw new IllegalStateException("Cannot render the computed quality values", exception);
    }
  }

  static StorageScan.Slice sliceAt(Observation observation, Long at, String event) {
    var history = observation.getMetadata().get(TemporalHistory.KEY);
    boolean ephemeral = Boolean.TRUE.equals(observation.getMetadata().get(TemporalHistory.EPHEMERAL));
    if (history != null) {
      var revisions = Utils.Json.parseObject(history.toString(), TemporalHistory.class).revisions();
      TemporalHistory.Revision selected = null;
      if (at == null) {
        if (!revisions.isEmpty()) selected = revisions.getLast();
      } else {
        for (var revision : revisions) {
          if (revision.end() == at && revision.event().equals(event)) {
            selected = revision;
            break;
          }
          boolean covers = ephemeral ? revision.start() <= at && revision.end() >= at : revision.end() <= at;
          if (covers && (selected == null || revision.end() >= selected.end())) selected = revision;
        }
      }
      if (selected != null)
        return new StorageScan.Slice(Scheduler.Event.Type.EVENT, selected.event(), selected.start(), selected.end());
    }
    if (at != null && ephemeral) return null;
    // Initialization also selects the current committed revision of an untimed quality.
    return StorageScan.Slice.of(Scheduler.Event.initialization());
  }

  private static double[] colorRange(Observation observation, Storage storage, StorageScan.Slice slice, boolean historical) {
    if (!historical || slice.type() == Scheduler.Event.Type.INITIALIZATION) {
      var histogram = observation.getHistograms().get(slice.end());
      return histogram == null ? null : new double[] {histogram.getMin(), histogram.getMax()};
    }
    // The observation summary is keyed by end time. The selected event's own shards also
    // distinguish two revisions committed at that same instant. Fall back to the sampled range
    // when an older shard was persisted without a histogram.
    double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
    for (var shard : storage.getNativeShards(slice.event())) {
      var histogram = shard.getHistogram();
      if (histogram == null) return null;
      min = Math.min(min, histogram.getMin());
      max = Math.max(max, histogram.getMax());
    }
    return new double[] {min, max};
  }

  private static Image render(ConformantScan.Grid grid, Storage.Scanner scanner,
      Observation observation, double[] range)
      throws FactoryException, TransformException, IOException {
    var nativeCrs = CRS.decode(grid.projection(), true);
    var mercator = CRS.decode("EPSG:3857", true);
    var bounds = grid.bounds();
    var source = new ReferencedEnvelope(bounds[0], bounds[1], bounds[2], bounds[3], nativeCrs);
    var display = source.transform(mercator, true);
    double west = Math.max(display.getMinX(), -WORLD_LIMIT);
    double east = Math.min(display.getMaxX(), WORLD_LIMIT);
    double south = Math.max(display.getMinY(), -WORLD_LIMIT);
    double north = Math.min(display.getMaxY(), WORLD_LIMIT);
    if (!(east > west && north > south)) return null;

    var sourceTransform = CRS.findMathTransform(mercator, nativeCrs, true);
    long columns = grid.shape()[0], rows = grid.shape()[1];
    int side = (int) Math.min(MAX_SIDE, Math.max(32, Math.max(columns, rows)));
    double aspect = (east - west) / (north - south);
    int width = Math.max(1, (int) Math.round(side * Math.min(1, aspect)));
    int height = Math.max(1, (int) Math.round(side / Math.max(1, aspect)));
    var samples = new Object[width * height];
    var xy = new double[2 * height];
    double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
    boolean present = false;
    long previousIndex = -1;
    Object value = null;
    // Follow D2_XY in columns so adjacent samples typically share a storage page.
    for (int x = 0; x < width; x++) {
      double easting = west + (x + 0.5) / width * (east - west);
      for (int y = 0; y < height; y++) {
        xy[2 * y] = easting;
        xy[2 * y + 1] = north - (y + 0.5) / height * (north - south);
      }
      sourceTransform.transform(xy, 0, xy, 0, height);
      for (int y = 0; y < height; y++) {
        double fx = (xy[2 * y] - bounds[0]) / source.getWidth();
        double fy = (xy[2 * y + 1] - bounds[2]) / source.getHeight();
        if (!(fx >= 0 && fx < 1 && fy >= 0 && fy < 1)) continue;
        long index = (long) (fx * columns) * rows + (long) (fy * rows);
        if (index != previousIndex) {
          scanner.seek(index);
          value = scanner.hasNext() && scanner.position() == index && scanner.isValid()
              ? readValue(scanner) : null;
          previousIndex = index;
        }
        if (value instanceof Number number) {
          double numeric = number.doubleValue();
          if (!Double.isFinite(numeric)) continue;
          min = Math.min(min, numeric);
          max = Math.max(max, numeric);
        }
        samples[y * width + x] = value;
        present |= value != null;
      }
    }
    if (!present) return null;

    if (range != null && Double.isFinite(range[0]) && Double.isFinite(range[1])) {
      min = range[0];
      max = range[1];
    }
    var ramp = ColorRamp.fromObservation(observation);
    var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        Object sample = samples[y * width + x];
        if (sample == null) continue;
        int color = switch (sample) {
          case Boolean flag when !ramp.isCategorical() -> ramp.argb(flag ? 1 : 0, 0, 1);
          case Concept category when !ramp.isCategorical() ->
              Color.HSBtoRGB(Math.floorMod(category.getUrn().hashCode(), 360) / 360f, 0.64f, 0.88f);
          default -> ramp.argb(sample, min, max);
        };
        image.setRGB(x, y, color);
      }
    }
    var bytes = new ByteArrayOutputStream();
    ImageIO.write(image, "png", bytes);
    var geographic = new ReferencedEnvelope(west, east, south, north, mercator)
        .transform(CRS.decode("EPSG:4326", true), true);
    return new Image(bytes.toByteArray(), new double[] {
        geographic.getMinX(), geographic.getMinY(), geographic.getMaxX(), geographic.getMaxY()
    });
  }

  private static Object readValue(Storage.Scanner scanner) {
    return switch (scanner) {
      case Storage.DoubleScanner numeric -> numeric.peek();
      case Storage.FloatScanner numeric -> numeric.peek();
      case Storage.IntScanner numeric -> numeric.peek();
      case Storage.LongScanner numeric -> numeric.peek();
      case Storage.BooleanScanner flags -> flags.peek();
      case Storage.KeyScanner<?> keyed -> keyed.peek();
      default -> throw new IllegalArgumentException("Unsupported quality value type");
    };
  }
}
