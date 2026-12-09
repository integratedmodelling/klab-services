package org.integratedmodelling.klab.runtime.table;

import org.integratedmodelling.common.services.client.engine.TableModel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.data.table.ObservationTableResult;
import org.integratedmodelling.klab.api.data.table.ObservationTableResult.*;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.runtime.storage.StorageReads;
import org.integratedmodelling.klab.runtime.table.NumericTablePlan.*;

/** A validated table request. A computation pins one committed scan per distinct input. */
public final class ObservationTableProcessor {
  private final String urn;
  private final NumericTablePlan spec;
  private final TableModel model;
  private final List<Observable> inputs;
  private final String revision;
  private final int primary;

  private ObservationTableProcessor(String urn, NumericTablePlan spec, TableModel model,
      List<Observable> inputs, String revision, int primary) {
    this.urn = urn;
    this.spec = spec;
    this.model = model;
    this.inputs = inputs;
    this.revision = revision;
    this.primary = primary;
  }
  public static ObservationTableProcessor prepare(String urn, ContextScope scope) {
    if (urn == null || urn.isBlank()) throw new IllegalArgumentException("Expected a table URN");
    if (scope.getDigitalTwin().isClient())
      throw new UnsupportedOperationException("Run the table agent in the Runtime that owns this digital twin");
    if (scope.getCurrentTransaction() != null)
      throw new IllegalStateException("Table snapshots require a committed context");
    var definition = scope.getService(ResourcesService.class).retrieve(urn, KimSymbolDefinition.class, scope);
    if (definition == null || !urn.equals(definition.getUrn()))
      throw new IllegalArgumentException("Table definition unavailable: " + urn);
    var model = new TableModel(definition);
    var spec = new NumericTablePlan(definition, model);
    var inputs = model.resolvePorts(scope);
    int primary = spec.binSource >= 0 ? spec.binSource : spec.support;
    for (int port = 0; port < inputs.size(); port++) {
      var input = inputs.get(port);
      if (spec.objectPorts.contains(port)) {
        if (!input.is(SemanticType.SUBJECT) || !input.getSemantics().isCollective())
          throw new IllegalArgumentException("An objects dimension requires a collective subject input");
      } else {
        if (!input.is(SemanticType.QUALITY))
          throw new IllegalArgumentException("Table sampling and measure inputs must be qualities");
        if (primary < 0) primary = port;
      }
    }
    if (primary < 0)
      throw new IllegalArgumentException("An object table needs a numeric grid input; specify support when it has no numeric measure or bin");
    return new ObservationTableProcessor(urn, spec, model, inputs, model.revision(), primary);
  }

  public String revision() { return revision; }

  public Observable input() { return inputs.get(primary); }

  /** Object membership is verified by the owning Runtime in the same committed cycle as the scan. */
  @FunctionalInterface
  public interface CohortReader {
    Cohort read(int port, Observable requested, Observation samplingGrid);
  }

  public record Cohort(Observation source, List<Long> contributors, List<Observation> members) {
    public Cohort {
      contributors = contributors.stream().distinct().sorted().toList();
      members = members.stream().sorted(Comparator.comparingLong(Observation::getId)).toList();
      if (source.getId() <= 0 || !contributors.contains(source.getId())
          || members.stream().anyMatch(member -> member.getId() <= 0)
          || members.stream().map(Observation::getId).distinct().count() != members.size())
        throw new IllegalArgumentException("Table requires durable, unique cohort bindings");
    }
  }

  public ObservationTableResult compute(Observation observed, ContextScope scope, BooleanSupplier cancelled) {
    return compute(java.util.Collections.singletonList(observed), scope, cancelled, 0);
  }

  public ObservationTableResult compute(List<Observation> observations, ContextScope scope,
      BooleanSupplier cancelled, long planId) {
    return compute(observations, scope, cancelled, planId, null);
  }

  public ObservationTableResult compute(List<Observation> observations, ContextScope scope,
      BooleanSupplier cancelled, long planId, CohortReader cohorts) {
    if (observations.size() != inputs.size()) throw new IllegalArgumentException("Table port count changed");
    if (!spec.objectPorts.isEmpty() && cohorts == null)
      throw new IllegalArgumentException("Object table reads require the owning Runtime's committed cohort reader");
    for (int attempt = 0; ; attempt++) {
      checkCancellation(cancelled);
      try {
        return spec.spatial ? spatialSnapshot(observations, scope, cancelled, planId, cohorts)
            : snapshot(observations, scope, cancelled, planId);
      } catch (StorageScan.StalePlanException stale) {
        if (attempt == 2) throw stale;
      }
    }
  }

  private record Operand(Observation source, Storage storage, StorageScan.Plan<Storage.Scanner> plan) {}

  private Operand plan(Observation observed, Observable input, ContextScope scope, Operand primary) {
    if (observed == null || observed.isEmpty() || !(observed.getResolvedCoverage() > 0))
      throw new IllegalArgumentException("Table dependency was not contextualized: " + urn);
    if (scope.getCurrentTransaction() != null)
      throw new IllegalStateException("Table snapshots require a committed context");
    var bound = StorageReads.source(observed, scope);
    // A detached query was just resolved by ID. Ordinary submissions and in-memory bindings
    // still need to be verified against the committed observation in this twin.
    var source = observed.getId() == Observation.QUERY_ID ? bound : scope.getObservation(bound.getId());
    if (source == null || source.getId() <= 0 || source.getId() != bound.getId()
        || !java.util.Objects.equals(source.getUrn(), bound.getUrn())
        || source.isEmpty() || !(source.getResolvedCoverage() > 0))
      throw new IllegalArgumentException("Table dependency has no committed source in this context");
    var required = StorageScan.semantics(input);
    if (!required.equals(StorageScan.semantics(source.getObservable()))
        || (observed != source && (!required.equals(StorageScan.semantics(observed.getObservable()))
            || !observed.getGeometry().encode().equals(source.getGeometry().encode()))))
      throw new IllegalArgumentException("Table snapshot requires matching native support, observable and units");
    var event = StorageReads.event(source, spec.initialization ? Scheduler.Event.initialization() : null);
    var storage = scope.getDigitalTwin().getStorageManager().getStorage(source);
    if (storage == null) throw new IllegalArgumentException("Missing storage for table input " + source.getUrn());
    var layout = storage.getNativeShardingStrategy();
    switch (layout.getDataType()) {
      case DOUBLE, FLOAT, INTEGER -> {}
      default -> throw new IllegalArgumentException("Expected native double, float or integer table input");
    }
    var request = StorageScan.Request.nativeRead(event, layout, Storage.Scanner.class);
    if (primary != null) {
      if (!primary.source.getGeometry().encode().equals(source.getGeometry().encode()))
        throw new IllegalArgumentException("Table sources have different grid support");
      var nativePlan = primary.plan.description();
      if (!request.slice().equals(nativePlan.slice())) throw new IllegalArgumentException("Table slice mismatch");
      var grid = nativePlan.requestedLayout();
      request = new StorageScan.Request<>(request.slice(), new StorageScan.Layout(grid.curve(), grid.splits(),
          grid.minSize(), grid.maxSize(), layout.getDataType()), null, nativePlan.partitions(), null,
          Storage.Scanner.class, request.access(), request.precision(), request.coverage(), request.sampling(), request.budget());
    }
    var plan = storage.plan(request);
    if (!required.equals(plan.description().sourceSemantics()) || plan.description().dictionary() != null)
      throw new IllegalArgumentException("Expected native quantitative storage in the declared input units");
    return new Operand(source, storage, plan);
  }

  private ObservationTableResult snapshot(List<Observation> observations, ContextScope scope,
      BooleanSupplier cancelled, long planId) {
    var operands = new Operand[inputs.size()];
    var primary = plan(observations.get(this.primary), input(), scope, null);
    operands[this.primary] = primary;
    for (int i = 0; i < operands.length; i++)
      if (i != this.primary) operands[i] = plan(observations.get(i), inputs.get(i), scope, primary);
    var pinned = new ArrayList<StorageScan.Session<Storage.Scanner>>();
    var evidence = new ArrayList<Input>();
    var histogram = new Histogram(spec.cuts, inputs.size(), this.primary);
    checkCancellation(cancelled);
    try {
      for (int i = 0; i < operands.length; i++) {
        var operand = operands[i];
        var description = operand.plan.description();
        pinned.add(operand.storage.open(operand.plan));
        evidence.add(new Input(model.ports().get(i).aliases(), inputs.get(i).getUrn(), operand.source.getId(),
            description.sourceRevision(), description.slice(), operand.source.getGeometry().encode()));
      }
      var primaryScanners = pinned.get(this.primary).scanners();
      for (int part = 0; part < primaryScanners.size(); part++) {
        if (pinned.size() == 1) histogram.read(primaryScanners.get(part), cancelled);
        else {
          var scanners = new Storage.Scanner[pinned.size()];
          for (int i = 0; i < scanners.length; i++) {
            var list = pinned.get(i).scanners();
            if (list.size() != primaryScanners.size()) throw new IllegalStateException("Unaligned table partitions");
            scanners[i] = list.get(part);
          }
          histogram.readAligned(scanners, cancelled);
        }
      }
    } finally {
      for (var session : pinned.reversed()) session.close();
    }
    histogram.finish();
    var root = histogram.view(spec.root, NumericTablePlan.ALL, cancelled);
    checkCancellation(cancelled);
    var description = primary.plan.description();
    return new ObservationTableResult(1, urn, scope.getId(), primary.source.getId(), description.sourceRevision(),
        description.slice(), histogram.locations, histogram.valid, root, evidence, planId, revision);
  }
  private ObservationTableResult spatialSnapshot(List<Observation> observations, ContextScope scope,
      BooleanSupplier cancelled, long planId, CohortReader cohorts) {
    var grid = plan(observations.get(primary), input(), scope, null);
    var description = grid.plan.description();
    var operands = new Operand[inputs.size()];
    var objectMembers = new HashMap<Integer, List<Observation>>();
    var evidence = new ArrayList<Input>(Collections.nCopies(inputs.size(), null));
    for (int port = 0; port < inputs.size(); port++) {
      checkCancellation(cancelled);
      if (spec.objectPorts.contains(port)) {
        var cohort = cohorts.read(port, inputs.get(port), grid.source);
        objectMembers.put(port, cohort.members());
        evidence.set(port, new Input(model.ports().get(port).aliases(), inputs.get(port).getUrn(),
            cohort.source().getId(), cohortRevision(cohort), description.slice(), grid.source.getGeometry().encode()));
      } else {
        operands[port] = port == primary ? grid : plan(observations.get(port), inputs.get(port), scope, grid);
        var operand = operands[port];
        var planned = operand.plan.description();
        evidence.set(port, new Input(model.ports().get(port).aliases(), inputs.get(port).getUrn(),
            operand.source.getId(), planned.sourceRevision(), planned.slice(), operand.source.getGeometry().encode()));
      }
    }
    var pinned = new java.util.LinkedHashMap<Integer, StorageScan.Session<Storage.Scanner>>();
    long locations = 0, valid = 0;
    // The requested grid CRS is available even when the consumer mask admits no values.
    var spatial = grid.source.getGeometry().dimension(
        org.integratedmodelling.klab.api.geometry.Geometry.Dimension.Type.SPACE);
    if (spatial == null || spatial.getDimensionality() != 2)
      throw new IllegalArgumentException("Spatial table support requires a two-dimensional grid");
    var scale = org.integratedmodelling.common.knowledge.GeometryRepository.INSTANCE.scale(grid.source.getGeometry());
    var reducer = new SpatialTableReducer(
        spec, objectMembers, inputs, scale.getSpace().getProjection().getCode(), cancelled);
    try {
      for (int port = 0; port < operands.length; port++) {
        checkCancellation(cancelled);
        var operand = operands[port];
        if (operand != null) pinned.put(port, operand.storage.open(operand.plan));
      }
      var gridScanners = pinned.get(primary).scanners();
      var values = new double[inputs.size()];
      var scanners = new Storage.Scanner[inputs.size()];
      var readers = new DoubleSupplier[inputs.size()];
      for (int part = 0; part < gridScanners.size(); part++) {
        for (var entry : pinned.entrySet()) {
          var list = entry.getValue().scanners();
          if (list.size() != gridScanners.size()) throw new IllegalStateException("Unaligned table partitions");
          scanners[entry.getKey()] = list.get(part);
          readers[entry.getKey()] = Histogram.reader(list.get(part));
        }
        var scanner = gridScanners.get(part);
        while (scanner.hasNext()) {
          if ((locations & 1023) == 0) checkCancellation(cancelled);
          var cell = scanner.cell();
          for (int port = 0; port < readers.length; port++) {
            if (readers[port] == null) continue;
            if (!scanners[port].hasNext()) throw new IllegalStateException("Short table partition");
            values[port] = readers[port].getAsDouble();
          }
          locations++;
          if (!Double.isNaN(values[primary])) valid++;
          reducer.add(cell, spec.binSource < 0 ? Double.NaN : values[spec.binSource], values);
        }
        for (var input : scanners)
          if (input != null && input.hasNext()) throw new IllegalStateException("Long table partition");
      }
    } finally {
      for (var session : pinned.reversed().values()) session.close();
    }
    return new ObservationTableResult(1, urn, scope.getId(), grid.source.getId(), description.sourceRevision(),
        description.slice(), locations, valid, reducer.result(), evidence, planId, revision);
  }

  private static String cohortRevision(Cohort cohort) {
    try {
      var digest = java.security.MessageDigest.getInstance("SHA-256");
      var bytes = org.integratedmodelling.common.utils.Utils.Json.newObjectMapper().writeValueAsBytes(List.of(
          cohort.contributors(), cohort.members().stream().map(member -> java.util.Arrays.asList(
              member.getId(), member.getName(), member.getGeometry().encode())).toList()));
      return "cohort-v1:" + java.util.HexFormat.of().formatHex(digest.digest(bytes));
    } catch (java.io.IOException | java.security.NoSuchAlgorithmException ex) {
      throw new IllegalStateException("Cannot record table cohort revision", ex);
    }
  }

  static void checkCancellation(BooleanSupplier cancelled) {
    if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
      throw new CancellationException("Table computation cancelled");
  }

  /** After finish(), prefix[i] is the number of valid values in the first i elementary intervals. */
  private static final class Histogram {
    final double[] cuts;
    final long[] prefix;
    final long[][] present;
    final long[] missingPresent;
    final int primary;
    long locations;
    long valid;

    Histogram(double[] cuts, int ports, int primary) {
      this.cuts = cuts;
      this.primary = primary;
      prefix = new long[cuts.length + 2];
      present = new long[ports][];
      missingPresent = new long[ports];
      for (int i = 0; i < ports; i++) present[i] = i == primary ? prefix : new long[prefix.length];
    }

    private static DoubleSupplier reader(Storage.Scanner scanner) {
      return switch (scanner) {
        case Storage.DoubleScanner s -> s::get;
        case Storage.FloatScanner s -> s::get;
        case Storage.IntScanner s -> () -> {
          if (s.isValid()) return s.get();
          s.nextLong();
          return Double.NaN;
        };
        default -> throw new IllegalArgumentException("Unexpected numeric table scanner");
      };
    }

    void read(Storage.Scanner scanner, BooleanSupplier cancelled) {
      DoubleSupplier next = reader(scanner);
      while (scanner.hasNext()) {
        if ((locations & 1023) == 0) checkCancellation(cancelled);
        locations++;
        // Native floating cursors already return NaN for no-data. A separate validity probe
        // would fetch every valid primitive twice on mapped and shared storage.
        double value = next.getAsDouble();
        if (!Double.isNaN(value)) {
          prefix[interval(value) + 1]++;
          valid++;
        }
      }
    }

    void readAligned(Storage.Scanner[] scanners, BooleanSupplier cancelled) {
      var read = java.util.Arrays.stream(scanners).map(Histogram::reader).toArray(DoubleSupplier[]::new);
      while (scanners[primary].hasNext()) {
        if ((locations & 1023) == 0) checkCancellation(cancelled);
        var value = read[primary].getAsDouble();
        int bucket = Double.isNaN(value) ? -1 : interval(value) + 1;
        locations++;
        if (bucket >= 0) { prefix[bucket]++; valid++; }
        for (int i = 0; i < read.length; i++) {
          if (i == primary) continue;
          if (!scanners[i].hasNext()) throw new IllegalStateException("Short table partition");
          if (!Double.isNaN(read[i].getAsDouble())) {
            if (bucket < 0) missingPresent[i]++;
            else present[i][bucket]++;
          }
        }
      }
      for (var scanner : scanners)
        if (scanner.hasNext()) throw new IllegalStateException("Long table partition");
    }

    int interval(double value) {
      int low = 0, high = cuts.length;
      while (low < high) {
        int mid = (low + high) >>> 1;
        if (value < cuts[mid]) high = mid;
        else low = mid + 1;
      }
      return low;
    }

    void finish() {
      for (var counts : present)
        for (int i = 1; i < counts.length; i++) counts[i] += counts[i - 1];
    }

    long count(Range range, int source) {
      var counts = source < 0 ? prefix : present[source];
      long n = range.missing() ? (source < 0 ? locations - valid : missingPresent[source]) : 0;
      if (range.low() < range.high()) {
        int lower = range.low() == Double.NEGATIVE_INFINITY ? 0 : interval(range.low());
        int upper = range.high() == Double.POSITIVE_INFINITY ? prefix.length - 1 : interval(range.high());
        n += counts[upper] - counts[lower];
      }
      return n;
    }

    View view(Layout layout, Range parent, BooleanSupplier cancelled) {
      var rows = layout.rows().members();
      var columns = layout.columns().members();
      var fieldHeaders = layout.fields().stream()
          .map(f -> new Header(f.id(), f.title(), f.subtitle(), false, 1, List.of())).toList();
      var headers = layout.columns().implicit() ? fieldHeaders
          : columns.stream().map(m -> m.header(fieldHeaders)).toList();
      var cells = new ArrayList<Cell>();
      for (int r = 0; r < rows.size(); r++) {
        checkCancellation(cancelled);
        var row = parent.intersect(rows.get(r).range());
        int c = 0;
        for (var member : columns) {
          var column = parent.intersect(member.range());
          var selection = row.intersect(column);
          long eligible = count(selection, -1);
          for (var field : layout.fields()) {
            if (field.child() != null) {
              cells.add(new Cell(r, c++, field.id(), null, view(field.child(), selection, cancelled)));
            } else {
              var measure = field.measure();
              long counted = measure.source() < 0 ? eligible : count(selection, measure.source());
              var status = eligible == 0 ? Status.EMPTY : Status.VALUE;
              Scalar scalar;
              if (measure.margin() == Margin.NONE) {
                scalar = new Scalar(status, "1", status == Status.VALUE ? counted : null, null, eligible, counted);
              } else {
                var margin = measure.margin() == Margin.ROW
                    ? row.intersect(layout.columns().domain()) : column.intersect(layout.rows().domain());
                long denominator = count(margin, measure.source());
                if (eligible > 0 && denominator == 0) status = Status.UNDEFINED;
                scalar = new Scalar(status, "%", null, status == Status.VALUE ? 100.0 * counted / denominator : null,
                    eligible, counted);
              }
              cells.add(new Cell(r, c++, field.id(), scalar, null));
            }
          }
        }
      }
      return new View(layout.title(), layout.subtitle(), rows.stream().map(m -> m.header(List.of())).toList(),
          headers, cells);
    }
  }
}
