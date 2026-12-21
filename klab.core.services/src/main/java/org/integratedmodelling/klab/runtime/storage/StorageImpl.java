package org.integratedmodelling.klab.runtime.storage;

import com.dynatrace.dynahist.layout.Layout;
import com.dynatrace.dynahist.layout.OpenTelemetryExponentialBucketsLayout;
import java.io.Serial;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Geometries;
import org.integratedmodelling.klab.api.data.Histogram;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.data.mediation.classification.DataKey;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.exceptions.KlabUnimplementedException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.scale.Scale;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.TimeInstant;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.ServiceScope;
import org.integratedmodelling.klab.common.data.impl.ShardImpl;
import org.integratedmodelling.klab.runtime.language.ScannerAdapters;
import org.integratedmodelling.klab.utilities.Utils;
import org.ojalgo.array.BufferArray;
import org.ojalgo.structure.Access1D;
import org.ojalgo.structure.Mutate1D;

public class StorageImpl implements Storage {

  private boolean inherited;
  private long inheritedRevision;

  boolean inheritedRevisionChanged() {
    return inherited && inheritedRevision != scope.getDigitalTwin().getKnowledgeGraph().getSemanticRevision();
  }

  private void requireWritable() {
    if (inherited) throw new KlabIllegalStateException("Inherited storage is read-only");
  }

  private final Observation observation;
  private final ContextScope scope;
  private final Data.ShardingStrategy nativeShardingStrategy;
  private final Object scanLock = new Object();
  private ShardImpl.Publication sealedPilot;
  private final String scanInstance = UUID.randomUUID().toString();
  private long scanGeneration;
  private int scanLeases;
  private boolean closed;
  private final Set<String> readableShards = new HashSet<>();
  private final StorageManagerImpl storageManager;
  private ConceptDataKey dataKey;

  /**
   * Used as a key for the geometry-aware shard cache. In all current implementations, the key will
   * be a single long for time, but this future-proofs the implementation for more dimensions in the
   * geometry.
   */
  private static class ComparableLongList extends ArrayList<Long>
      implements Comparable<ComparableLongList> {
    @Serial private static final long serialVersionUID = 1L;

    public ComparableLongList() {
      super();
    }

    public ComparableLongList(List<Long> key) {
      super(key);
    }

    @Override
    public int compareTo(ComparableLongList other) {
      int size = Math.min(this.size(), other.size());
      for (int i = 0; i < size; i++) {
        int comparison = Long.compare(this.get(i), other.get(i));
        if (comparison != 0) {
          return comparison;
        }
      }
      return Integer.compare(this.size(), other.size());
    }
  }

  class ShardStorage {
    private final Shard shard;
    private final StorageManagerImpl storage;
    private com.dynatrace.dynahist.Histogram histogram;
    private final Access1D<?> data;
    private long coveredSize = -1;

    long coveredSize() {
      if (coveredSize < 0) {
        var coverage = shardCoverage(shard);
        coveredSize = coverage == null ? data.count() : coverage.coveredSize();
      }
      return coveredSize;
    }

    ShardStorage(Shard shard, StorageManagerImpl storage) {
      this(shard, storage, false);
    }

    ShardStorage(Shard shard, StorageManagerImpl storage, LocalPages.Buffer immutable) {
      this.shard = shard;
      this.storage = storage;
      this.data = Objects.requireNonNull(immutable);
    }

    ShardStorage(Shard shard, StorageManagerImpl storage, boolean provisional) {
      this.shard = shard;
      this.storage = storage;
      resetHistogram();
      var scratch = storage.scratchBuffer(shard);
      this.data = scratch != null ? scratch :
          provisional
              ? (BufferArray)
                  StorageManagerImpl.bufferFactory(shard.getNativeType())
                      .make(shard.getGeometry().size())
              : switch (shard.getShardingStrategy().getDataType()) {
                case DOUBLE -> storage.getDoubleBuffer(shard.getGeometry().size());
                case FLOAT -> storage.getFloatBuffer(shard.getGeometry().size());
                case INTEGER, KEYED -> storage.getIntBuffer(shard.getGeometry().size());
                case BOOLEAN -> storage.getBooleanBuffer(shard.getGeometry().size());
                case LONG -> storage.getLongBuffer(shard.getGeometry().size());
              };
    }

    void resetHistogram() {
      this.histogram =
          storage.isRecordHistogram() && shard.getNativeType() != Type.KEYED
              ? com.dynatrace.dynahist.Histogram.createDynamic(
                  histogramLayout(observation.getObservable()))
              : null;
      if (shard instanceof ShardImpl shardImpl) {
        shardImpl.setHistogram(null);
      }
    }

    void rebuildHistogram() {
      resetHistogram();
      if (histogram == null) {
        return;
      }
      var coverage = shardCoverage(shard);
      var cursor = coverage == null ? null : coverage.new Cursor();
      for (long i = 0; i < data.count(); i++) {
        if (cursor != null && (i = cursor.next(i)) == data.count()) break;
        switch (shard.getNativeType()) {
          case DOUBLE -> addToHistogram(histogram, data.doubleValue(i));
          case FLOAT -> addToHistogram(histogram, data.floatValue(i));
          case INTEGER, KEYED -> addToHistogram(histogram, data.intValue(i));
          case LONG -> addToHistogram(histogram, data.longValue(i));
          case BOOLEAN -> {
            if (data.byteValue(i) != 2) addToHistogram(histogram, data.byteValue(i));
          }
        }
      }
    }

    public void close() {
      if (data instanceof LocalPages.Buffer pages) pages.close();
      else ((BufferArray) data).close();
    }
  }

  private final Map<String, LocalPages.Buffer> durableReaders = new ConcurrentHashMap<>();
  private final Map<String, ShardStorage> shardStorage = new ConcurrentHashMap<>();

  /*
   * Buffer storage along slowest-varying dimensions. All dimensions except one (space) must have
   * linear indexing and come from the scheduler event that serves as an index.
   */
  private NavigableMap<ComparableLongList, List<Shard>> shards = new ConcurrentSkipListMap<>();
  private final Map<String, List<Shard>> temporalShards = new LinkedHashMap<>();
  private StateRevisionHistory stateHistory = new StateRevisionHistory(1, List.of());
  private final Map<String, List<Shard>> stateShards = new LinkedHashMap<>();
  private TemporalHistory history = new TemporalHistory(1, List.of());

  /**
   * Create the storage container for the observation according to the observation's own sharding
   * strategy, which determines the specific native type for numeric observations, and all options
   * related to storage and distribution. Shards are created upon first access and reinterpreted
   * according to the requesting sharding strategy.
   *
   * <p>TODO this must have a persistence strategy
   *
   * @param observation
   * @param contextScope
   */
  public StorageImpl(
      Observation observation,
      Data.ShardingStrategy shardingStrategy,
      ContextScope contextScope,
      StorageManagerImpl storageManager) {
    this(observation, shardingStrategy, contextScope, storageManager, null);
  }

  StorageImpl(
      Observation observation,
      Data.ShardingStrategy shardingStrategy,
      ContextScope contextScope,
      StorageManagerImpl storageManager,
      List<Shard> committedShards) {
    this.observation = observation;
    inherited = observation.isInherited();
    if (inherited) inheritedRevision = contextScope.getDigitalTwin().getKnowledgeGraph().getSemanticRevision();
    this.scope = contextScope;
    this.storageManager = storageManager;
    this.nativeShardingStrategy = shardingStrategy.copy().validate();

    /*
     * If the observation comes from the KG, we load any pre-existing shards into lazy containers.
     */
    if (observation.getId() > 0) {
      var encodedHistory = observation.getMetadata().get(TemporalHistory.KEY);
      if (encodedHistory != null)
        history = Utils.Json.parseObject(encodedHistory.toString(), TemporalHistory.class);
      var encodedState = observation.getMetadata().get(StateRevisionHistory.KEY);
      if (encodedState != null)
        stateHistory = Utils.Json.parseObject(encodedState.toString(), StateRevisionHistory.class);
      var stateByUrn = new HashMap<String, String>();
      for (var revision : stateHistory.revisions()) {
        stateShards.put(revision.id(), new ArrayList<>());
        for (var urn : revision.shards()) stateByUrn.put(urn, revision.id());
      }
      var versionByUrn = new HashMap<String, String>();
      for (var revision : history.revisions()) {
        temporalShards.put(revision.event(), new ArrayList<>());
        for (var urn : revision.shards()) versionByUrn.put(urn, revision.event());
      }
      var descriptors = committedShards == null
          ? contextScope.getDigitalTwin().getKnowledgeGraph().query(Shard.class, contextScope)
              .source(observation).along(GraphModel.Relationship.HAS_DATA).run(contextScope)
          : committedShards;
      for (var shard : descriptors) {
        if (shard instanceof ShardImpl descriptor && descriptor.templateOrigin() != null) inherited = true;
        if (shard.getGeometry() == null) {
          throw new KlabIllegalStateException(
              "Cannot reconstruct storage without shard geometry: " + shard.getUrn());
        }
        readableShards.add(shard.getUrn());
        if (stateByUrn.containsKey(shard.getUrn())) {
          stateShards.get(stateByUrn.get(shard.getUrn())).add(shard);
          continue;
        }
        if (versionByUrn.containsKey(shard.getUrn())) {
          temporalShards.get(versionByUrn.get(shard.getUrn())).add(shard);
          continue;
        }
        var time = TimeInstant.create(shard.getTimestamp());
        var scale = GeometryRepository.INSTANCE.scale(observation.getGeometry()).at(time);
        var key =
            scale.getExtents().stream()
                // TODO generalize: remove the moving dimension in the geometry - no scenarios so
                // far
                //  under which it's not space.
                .filter(e -> e.getType() != Geometry.Dimension.Type.SPACE)
                .map(
                    e ->
                        e.getType() == Geometry.Dimension.Type.TIME
                            ? shard.getTimestamp()
                            : /* TODO use the index for any further dimension, unused for now */ 0L)
                .toList();
        shards.computeIfAbsent(new ComparableLongList(key), k -> new ArrayList<>()).add(shard);
      }
      for (var revision : stateHistory.revisions()) {
        var group = stateShards.get(revision.id());
        if (group.size() != revision.shards().size() || group.isEmpty())
          throw new KlabIllegalStateException("Missing committed state data for " + revision.id());
        validateRestoredShards(group, nativeShardingStrategy.getDataType());
      }
      for (var group : shards.values()) {
        validateRestoredShards(group, nativeShardingStrategy.getDataType());
      }
      for (var revision : history.revisions()) {
        var group = temporalShards.get(revision.event());
        if (group.size() != revision.shards().size() || group.isEmpty())
          throw new KlabIllegalStateException(
              "Missing committed temporal data for " + revision.event());
        validateRestoredShards(group, nativeShardingStrategy.getDataType());
      }
    }
    if (getNativeType() == Type.KEYED && !allShards().isEmpty()) {
      var restored = new HashSet<String>();
      for (var shard : allShards())
        if (restored.add(shard.getKeyDictionaryHash()))
          key().restore(storageManager.readDictionary(shard.getKeyDictionaryHash(), shard));
    }
  }

  /** Database traversal order is unspecified; scanner order must follow the native partition. */
  static void validateRestoredShards(List<Shard> group, Type nativeType) {
    group.sort(Comparator.comparingInt(Shard::getShardIndex));
    for (int index = 0; index < group.size(); index++) {
      var shard = group.get(index);
      if (shard.getShardCount() != group.size()
          || shard.getShardIndex() != index
          || shard.getNativeType() != nativeType
          || shard.getShardingStrategy() == null
          || shard.getShardingStrategy().getDataType() != nativeType) {
        throw new KlabIllegalStateException(
            "Incomplete or inconsistent persisted shard group at " + shard.getUrn());
      }
    }
  }

  // used only for testing, won't work for anything else
  private StorageImpl() {
    observation = null;
    scope = null;
    nativeShardingStrategy = Data.ShardingStrategy.trivial(Type.DOUBLE);
    storageManager = null;
  }

  @Override
  public Type getNativeType() {
    return nativeShardingStrategy.getDataType();
  }

  /**
   * Generate the best-case scenario for an overall geometry according to preferences set in the
   * adapter or contextualizer.
   *
   * @param original
   * @param desiredSplits
   * @param minSize
   * @param maxSize
   * @return
   */
  private List<Geometry> getGeometries(
      Geometry original, int desiredSplits, long minSize, long maxSize) {

    if (desiredSplits == 1) {
      return List.of(original);
    }
    var splits = desiredSplits;
    if (splits <= 0) {
      long effectiveMinSize = Math.max(1, minSize);
      var dsplits = Math.max(1, original.size() / effectiveMinSize);
      while (maxSize > 0 && original.size() / dsplits > maxSize) {
        dsplits *= 2;
      }
      splits = (int) Math.min(Integer.MAX_VALUE, dsplits);
    }

    // Shard descriptors need plain geometry, not reconstructed service-local scales.
    return Geometry.forTransport(original).split(splits);
  }

  @Override
  public List<Shard> getNativeShards(Scheduler.Event event) {
    return getNativeShards(event, !inherited && event.getType() == Scheduler.Event.Type.INITIALIZATION);
  }

  List<Shard> getNativeShards(Scheduler.Event event, boolean create) {
    return getNativeShards(event,create,null);
  }

  private List<Shard> getNativeShards(Scheduler.Event event, boolean create, ShardImpl.Publication external) {
    if (create) requireWritable();

    if (!event.hasTime()) {
      if (create)
        throw new KlabIllegalStateException(
            "Current-state writes require a transaction-owned write set");
      var exact = stateShards.get(event.toKey());
      return exact == null ? stateBaseline() : List.copyOf(exact);
    }
    if (event.getType() != Scheduler.Event.Type.INITIALIZATION) {
      if (create)
        throw new KlabIllegalStateException(
            "Temporal writes require a transaction-owned write set");
      var exact = temporalShards.get(event.toKey());
      if (exact != null) return List.copyOf(exact);
      TemporalHistory.Revision covering = null;
      for (var revision : history.revisions()) {
        if (revision.start() <= event.getTime().getStart().getMilliseconds()
            && revision.end() >= event.getTime().getEnd().getMilliseconds()) covering = revision;
      }
      if (covering != null) return List.copyOf(temporalShards.get(covering.event()));
      var baseline =
          temporalBaseline(
              event, Boolean.TRUE.equals(observation.getMetadata().get(TemporalHistory.EPHEMERAL)));
      if (baseline.isEmpty())
        throw new KlabIllegalStateException("No committed state at requested temporal support");
      return baseline;
    }

    if (!stateHistory.revisions().isEmpty()) {
      if (create)
        throw new KlabIllegalStateException(
            "Current-state revisions are immutable; use an input-revision transaction");
      return stateBaseline();
    }
    var time = event.getTime();
    if (time.size() != 1) {
      throw new KlabUnimplementedException(
          "Multiple time steps for a buffer request during contextualization");
    }

    var scale = GeometryRepository.INSTANCE.scale(observation.getGeometry()).at(time);
    long timeStart = time.is(Time.Type.INITIALIZATION) ? 0 : time.getStart().getMilliseconds();
    var key =
        scale.getExtents().stream()
            // TODO generalize: remove the moving dimension in the geometry - no scenarios so far
            //  under which it's not space.
            .filter(e -> e.getType() != Geometry.Dimension.Type.SPACE)
            .map(
                e ->
                    e.getType() == Geometry.Dimension.Type.TIME
                        ? timeStart
                        : /* TODO use the index for any further dimension, unused for now */ 0L)
            .toList();

    var storageKey = new ComparableLongList(key);
    if (!create) {
      var existing = shards.get(storageKey);
      if (existing == null) {
        throw new KlabIllegalStateException(
            "No available storage slice for observation "
                + observation.getId()
                + " at "
                + timeStart);
      }
      return existing;
    }
    return shards.computeIfAbsent(storageKey, k -> createShards(scale, timeStart, external));
  }

  @Override
  public List<StorageScan.Partition> writeLayout(Scheduler.Event event) {
    requireWritable();
    if (event.getType() != Scheduler.Event.Type.INITIALIZATION)
      throw new UnsupportedOperationException("Temporal outputs require a write set");
    var scale = GeometryRepository.INSTANCE.scale(observation.getGeometry()).at(event.getTime());
    var geometries = scale.size() == 1 ? List.<Geometry>of(scale) : temporalLayout(scale);
    var result = new ArrayList<StorageScan.Partition>();
    for (int i = 0; i < geometries.size(); i++) {
      var geometry = geometries.get(i);
      result.add(new StorageScan.Partition("task-" + i, geometry.encode(), geometry.size()));
    }
    return List.copyOf(result);
  }

  private synchronized List<Shard> createShards(Scale scale, long timeStart, ShardImpl.Publication external) {

    var shards = new ArrayList<Shard>();
    var publication = external == null ? storageManager.beginPublication(observation, getNativeType()) : external;
    int index = 0; // TODO do we need this to change with the time slice?
    var geometries =
        scale.size() == 1
            ? List.<Geometry>of(scale)
            : getGeometries(
                scale,
                nativeShardingStrategy.getSuggestedSplits(),
                nativeShardingStrategy.getMinSplitSize(),
                nativeShardingStrategy.getMaxBufferSize());
    for (var geometry : geometries) {
      var shard =
          new ShardImpl(
              GeometryRepository.INSTANCE.geometry(geometry),
              observation,
              nativeShardingStrategy,
              index++,
              geometries.size(),
              timeStart,
              scope.getConfiguration().getPersistence(),
              getNativeType());

      shard.preparePublication(publication);
      if (external == null) shardStorage.put(shard.getUrn(), new ShardStorage(shard, storageManager));

      shards.add(shard);
    }

    return shards;
  }

  /** Validate every native descriptor now. A queued task holds only its writer factory. */
  public List<java.util.function.Supplier<Scanner>> partitionWriters(
      Scheduler.Event event, Data.ShardingStrategy strategy, List<StorageScan.Partition> partitions) {
    synchronized (scanLock) {
      assertOpen();
      assertUnleased();
      if (!strategy.equals(nativeShardingStrategy))
        throw new IllegalArgumentException("Expected native output layout");
      var descriptors = getNativeShards(event, true);
      if (descriptors.size() != partitions.size())
        throw new IllegalStateException("Native write partition count changed after planning");
      class WriteGroup {
        boolean started;

        Scanner open(Shard shard) {
          synchronized (scanLock) {
            if (!started) {
              assertOpen();
              assertUnleased();
              // A completed first task must not expose a mixture of old and new partitions.
              if (descriptors.stream().anyMatch(s -> readableShards.contains(s.getUrn()))) {
                storageManager.flushPendingPersistence();
                descriptors.forEach(s -> readableShards.remove(s.getUrn()));
                scanGeneration++;
              }
              started = true;
            }
            return getNativeScanner(shard, false, true);
          }
        }
      }
      var group = new WriteGroup();
      var writers = new ArrayList<java.util.function.Supplier<Scanner>>();
      for (int i = 0; i < descriptors.size(); i++) {
        var shard = descriptors.get(i);
        var expected = partitions.get(i);
        if (frozenShard(shard) || shard.getGeometry().size() != expected.size()
            || !StorageScan.parseGeometry(shard.getGeometry().encode()).encode().equals(expected.geometry()))
          throw new IllegalStateException("Invalid native write partition " + expected.id());
        writers.add(() -> group.open(shard));
      }
      return List.copyOf(writers);
    }
  }

  @Override
  public <T extends Scanner> List<T> scan(
      Scheduler.Event locator,
      Data.ShardingStrategy shardingStrategy,
      Class<T> scannerClass,
      boolean readOnly) {
    if (!readOnly) requireWritable();
    Objects.requireNonNull(scannerClass, "scannerClass");
    shardingStrategy.validate();
    StorageScan.operation(
        getNativeType(),
        StorageScan.type(scannerClass, getNativeType()),
        StorageScan.Precision.ALLOW_FLOAT_NARROWING);

    synchronized (scanLock) {
      assertOpen();
      if (!readOnly) assertUnleased();
      if (this.nativeShardingStrategy.equals(shardingStrategy)) {
        var ret = new ArrayList<T>();
        for (var shard : getNativeShards(locator, !readOnly)) {
          var scanner = getNativeScanner(shard, readOnly, !readOnly);
          ret.add(ScannerAdapters.adaptType(scanner, scannerClass));
        }
        return ret;
      }
      // Reject before opening scanners: constructing write scanners resets their histograms, so an
      // unsupported remapping request must not have observable side effects.
      return remapScanners(List.of(), shardingStrategy, scannerClass);
    }
  }

  @Override
  public Storage.Scanner getNativeScanner(Shard shard) {
    if (inherited && !readableShards.contains(shard.getUrn()))
      throw new KlabIllegalStateException("Shard is outside the inherited observation");
    boolean immutable = frozenShard(shard);
    return getNativeScanner(shard, immutable, false);
  }

  /**
   * Publishing any revision freezes both the new version and its original initialization baseline.
   */
  private boolean frozenShard(Shard shard) {
    if (inherited) return true;
    if (shard instanceof ShardImpl d && d.getStorageRevision() != null) return true;
    return history.revisions().stream().anyMatch(r -> r.shards().contains(shard.getUrn()))
        || stateHistory.revisions().stream().anyMatch(r -> r.shards().contains(shard.getUrn()))
        || ((!history.revisions().isEmpty() || !stateHistory.revisions().isEmpty())
            && shards.values().stream()
                .flatMap(Collection::stream)
                .anyMatch(s -> s.getUrn().equals(shard.getUrn())));
  }

  /** Shard descriptors may inherit the owner's CRS. Resolve no spatial objects until requested. */
  private String observationProjection() {
    var geometry = observation == null ? null : observation.getGeometry();
    var space = geometry == null ? null : geometry.dimension(Geometry.Dimension.Type.SPACE);
    return space == null ? null : Objects.toString(space.getParameters().get("proj"), null);
  }

  private Storage.Scanner getNativeScanner(Shard shard, boolean readOnly, boolean resetForWrite) {

    synchronized (scanLock) {
      assertOpen();
      if (resetForWrite && frozenShard(shard))
        throw new KlabIllegalStateException("Committed state baseline is immutable");
      if (resetForWrite) assertUnleased();
      if (getNativeType() == Type.KEYED) storageManager.currentWorldview();

      var st = shardStorage.get(shard.getUrn());
      if (!readOnly && scanLeases == 0) {
        var previous = durableReaders.remove(shard.getUrn());
        if (previous != null) previous.close();
      }

      Access1D<?> data = st == null && readOnly ? durableSource(shard) : null;
      if (data == null) {
        if (st == null) st = shardStorage.computeIfAbsent(shard.getUrn(), urn -> restore(shard));
        data = st.data;
      }
      var histogram = st == null ? null : st.histogram;

      if (resetForWrite) {
        // Do not let an asynchronous persistence task observe a buffer while a new run mutates it.
        if (readableShards.contains(shard.getUrn())) storageManager.flushPendingPersistence();
        st.resetHistogram();
        histogram = st.histogram;
        scanGeneration++;
        readableShards.remove(shard.getUrn());
      }

      /**
       * TODO if there is a need for mediation, we should create a MediatingScanner with the
       * appropriate type. All mediation should be in the scanner and nowhere else.
       */
      Storage.Scanner scanner =
          switch (shard.getShardingStrategy().getDataType()) {
            case DOUBLE ->
                new LocalDoubleScanner((ShardImpl) shard, data, histogram, readOnly);
            case FLOAT -> new LocalFloatScanner((ShardImpl) shard, data, histogram, readOnly);
            case INTEGER -> new LocalIntScanner((ShardImpl) shard, data, histogram, readOnly);
            case LONG -> new LocalLongScanner((ShardImpl) shard, data, histogram, readOnly);
            case BOOLEAN ->
                new LocalBooleanScanner((ShardImpl) shard, data, histogram, readOnly);
            case KEYED -> new LocalKeyScanner((ShardImpl) shard, data, readOnly);
          };
      ((BaseScanner) scanner).inheritedProjection = observationProjection();
      // A scanner acquired before publication must lose its write authority at publication too.
      // Typed add methods check this under the same scanLock used by revision publication.
      ((BaseScanner) scanner).writeAuthority = () -> !frozenShard(shard);
      var support = coverageSupport();
      return support == null
          ? scanner
          : CoveredScanner.wrap(
              scanner,
              new SpatialCoverage(
                  shard.getGeometry().encode(),
                  support.projection,
                  shard.getShardingStrategy().getCurve(),
                  support));
    }
  }

  List<String> unpublishedPartitions() {
    return shardStorage.values().stream().map(state -> state.shard)
        .filter(shard -> shard instanceof ShardImpl d && d.publication() != null)
        .map(Shard::getUrn).toList();
  }

  private LocalPages.Buffer durableSource(Shard shard) {
    if (shard.getNativeType() == Type.KEYED) return null;
    return durableReaders.computeIfAbsent(shard.getUrn(), ignored -> storageManager.durableBuffer(shard));
  }

  private ShardStorage restore(Shard shard) {
    if (shard instanceof ShardImpl d && d.getStorageRevision() != null) {
      var source = durableSource(shard);
      var state = new ShardStorage(shard, storageManager, source);
      state.rebuildHistogram();
      d.setHistogram(Utils.Data.adaptHistogram(state.histogram, state.coveredSize()));
      return state;
    }
    var file = inherited ? storageManager.readableFile(shard) : storageManager.getStorageFile(shard);
    if (!file.isFile()) {
      throw new KlabIllegalStateException("Cannot restore missing shard storage " + file);
    }
    var ret = new StorageImpl.ShardStorage(shard, storageManager);
    try {
      if (!(ret.data instanceof BufferArray mapped
          ? storageManager.loadBufferArray(mapped, file, shard.getNativeType())
          : storageManager.loadWorkingBuffer((LocalPages.Buffer) ret.data, file, shard.getNativeType()))) {
        throw new KlabIllegalStateException("Cannot read shard data from local storage: " + file);
      }
      if (shard.getNativeType() == Type.KEYED) {
        var dictionary = storageManager.readDictionary(shard.getKeyDictionaryHash(), shard);
        for (long i = 0; i < ret.data.count(); i++)
          if (ret.data.intValue(i) < 0 || ret.data.intValue(i) > dictionary.entries().size()) {
            throw new IllegalStateException("Unknown code in keyed shard " + shard.getUrn());
          }
        var expected = shard.getCategoryHistogram();
        if (expected == null
            || !expected.equals(categoryHistogram(shard, ret.data, dictionary.fingerprint()))) {
          throw new IllegalStateException("Keyed histogram/dictionary mismatch " + shard.getUrn());
        }
      }
      ret.rebuildHistogram();
      if (shard instanceof ShardImpl shardImpl) {
        shardImpl.setHistogram(Utils.Data.adaptHistogram(ret.histogram, ret.coveredSize()));
      }
      return ret;
    } catch (RuntimeException | Error failure) {
      try { ret.close(); } catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
      throw failure;
    }
  }

  /**
   * Remap a list of scanners to those representing the requested sharding strategy. This may entail
   * creating temporary geometries and merging or splitting scanners to reflect them. Data types may
   * need to be cast to remap to a different compatible type.
   *
   * @param nativeScanners
   * @param shardingStrategy
   * @param scannerClass
   * @param <T>
   * @return
   */
  public static <T extends Scanner> List<T> remapScanners(
      List<Scanner> nativeScanners, Data.ShardingStrategy shardingStrategy, Class<T> scannerClass) {

    // Returning native scanners here used to silently violate the requested curve, split count and
    // scanner type. Keep the limitation explicit until geometry-aware split/merge and type
    // mediation can be implemented as scanner decorators.
    throw new KlabUnimplementedException(
        "Scanner remapping across sharding strategies is not implemented");
  }

  @Override
  public Data.ShardingStrategy getNativeShardingStrategy() {
    return nativeShardingStrategy.copy();
  }

  @Override
  public Set<StorageScan.Capability> scanCapabilities() {
    return Set.of(
        StorageScan.Capability.NATIVE_READ,
        StorageScan.Capability.FLOAT_ADAPTATION,
        StorageScan.Capability.INDEXED_READ,
        StorageScan.Capability.BLOCK_READ,
        StorageScan.Capability.VALIDITY,
        StorageScan.Capability.PINNED_SESSION,
        StorageScan.Capability.CONFORMANT_READ,
        StorageScan.Capability.VALUE_MEDIATION,
        StorageScan.Capability.SPATIAL_READ,
        StorageScan.Capability.KEYED_READ);
  }

  private record NativePlan<T extends Scanner>(
      StorageImpl owner,
      long generation,
      StorageScan.Description description,
      Class<T> scannerClass,
      List<Shard> shards,
      ScanMapping mapping,
      String observationGeometry,
      SpatialCoverage.Support sourceSupport,
      SpatialCoverage.Support targetSupport)
      implements StorageScan.Plan<T> {
    private NativePlan {
      shards = List.copyOf(shards);
    }
  }

  private record PlanKey(
      long generation,
      long observationId,
      String observationGeometry,
      StorageScan.Semantics semantics,
      List<StorageScan.SourceShard> sources,
      StorageScan.Request<?> request,
      boolean acceptsLossy) {}

  // Cache metadata only. Large plans bypass the cache, so its footprint is bounded independently
  // of request budgets and dataset size. Entries contain no readers or payload buffers.
  private final Map<PlanKey, NativePlan<?>> scanPlans = new LinkedHashMap<>(16, 0.75f, true);
  private String coverageEncoding;
  private SpatialCoverage.Support coverageSupport;

  private SpatialCoverage.Support coverageSupport() {
    String encoding = observation.getGeometry().encode();
    if (!encoding.equals(coverageEncoding)) {
      coverageSupport = SpatialCoverage.support(encoding);
      coverageEncoding = encoding;
    }
    return coverageSupport;
  }

  private SpatialCoverage shardCoverage(Shard shard) {
    var support = coverageSupport();
    if (support == null) return null;
    var coverage =
        new SpatialCoverage(
            shard.getGeometry().encode(),
            support.projection,
            shard.getShardingStrategy().getCurve(),
            support);
    return coverage.unrestricted ? null : coverage;
  }

  @Override
  @SuppressWarnings("unchecked") // scannerClass is part of the immutable request/cache key
  public <T extends Scanner> StorageScan.Plan<T> plan(StorageScan.Request<T> request) {
    Objects.requireNonNull(request);
    synchronized (scanLock) {
      assertOpen();
      if (request.access() != StorageScan.Access.READ_ONLY)
        throw new UnsupportedOperationException(
            "Planned writes require a future native ownership protocol");
      if (getNativeType() == Type.KEYED) storageManager.currentWorldview();
      var layout = StorageScan.Layout.of(nativeShardingStrategy);
      if (layout.curve() == Data.FillCurve.UNSPECIFIED
          || layout.curve() == Data.FillCurve.D3_ZYX
          || layout.curve() == Data.FillCurve.D2_HILBERT
          || layout.curve() == Data.FillCurve.D3_HILBERT)
        throw new UnsupportedOperationException("Unsupported native traversal: " + layout.curve());
      var semantics = scanSemantics();
      var targetSemantics = ValueMediation.target(semantics, request.semantics());
      var conversion = ValueMediation.compile(semantics, targetSemantics, request.rate());
      ValueMediation.validateType(conversion, getNativeType());
      var valueType = StorageScan.type(request.scannerClass(), getNativeType());
      if (request.layout().type() != null
          && request.layout().type() != getNativeType()
          && request.layout().type() != valueType)
        throw new IllegalArgumentException("Requested layout type contradicts the scanner type");
      var operation = StorageScan.operation(getNativeType(), valueType, request.precision());
      var nativeShards = List.copyOf(getNativeShards(request.slice().event(), false));
      if (nativeShards.isEmpty())
        throw new KlabIllegalStateException("No initialized source data for scan");
      if (nativeShards.stream().anyMatch(shard -> !readableShards.contains(shard.getUrn())))
        throw new IllegalStateException("Source shards have not been finalized");
      if (nativeShards.size() > request.budget().maxPartitions())
        throw new IllegalArgumentException("Source partition budget exceeded");
      var sources = nativeShards.stream().map(this::scanSource).toList();
      String observationGeometry = observation.getGeometry().encode();
      var sourceSupport = coverageSupport();
      var targetSupport =
          request.geometry() == null ? sourceSupport : SpatialCoverage.support(request.geometry());
      var mask = SpatialCoverage.metadata(sourceSupport, targetSupport);
      boolean acceptsLossy = StorageReads.acceptsLossy(scope);
      var key =
          new PlanKey(
              scanGeneration,
              observation.getId(),
              observationGeometry,
              semantics,
              sources,
              request,
              acceptsLossy);
      var cached = scanPlans.get(key);
      if (cached != null) return (StorageScan.Plan<T>) cached;
      var partitions = request.partitions();
      boolean aligned =
          layout.curve() == request.layout().curve()
              && (request.geometry() == null
                  || request
                      .geometry()
                      .equals(StorageScan.parseGeometry(observationGeometry).encode()));
      if (!partitions.isEmpty()) {
        aligned &= partitions.size() == sources.size();
        for (int i = 0; aligned && i < partitions.size(); i++)
          aligned =
              partitions.get(i).geometry().equals(sources.get(i).geometry())
                  && partitions.get(i).size() == sources.get(i).size();
      } else {
        aligned &=
            layout.splits() == request.layout().splits()
                && layout.minSize() == request.layout().minSize()
                && layout.maxSize() == request.layout().maxSize();
      }
      ScanMapping mapping = null;
      if (aligned) {
        if (partitions.isEmpty())
          partitions =
              sources.stream()
                  .map(
                      source ->
                          new StorageScan.Partition(
                              "native-" + source.index(), source.geometry(), source.size()))
                  .toList();
        for (var partition : partitions)
          if (request.layout().maxSize() > 0 && partition.size() > request.layout().maxSize())
            aligned = false;
      }
      if (!aligned) {
        mapping = SpatialScan.plan(sources, request, observationGeometry, acceptsLossy);
        partitions = mapping.partitions();
      }
      boolean identity = aligned && layout.equals(request.layout());
      SpatialScan.validateConversion(mapping, conversion);
      boolean spatial = mapping instanceof SpatialScan;
      var description =
          new StorageScan.Description(
              mask != null
                  ? 7
                  : hasWorldGrid(sources, partitions)
                      ? 6
                      : getNativeType() == Type.KEYED
                          ? 5
                          : spatial ? 4 : conversion != null ? 3 : identity ? 1 : 2,
              scanInstance + ":" + scanGeneration,
              observation.getId(),
              Objects.toString(observation.getUrn(), ""),
              request.slice(),
              semantics,
              targetSemantics,
              layout,
              request.layout(),
              sources,
              partitions,
              valueType,
              request.precision(),
              spatial ? request.coverage() : StorageScan.Coverage.EXACT,
              spatial ? request.sampling() : StorageScan.Sampling.EXACT,
              request.budget(),
              spatial
                  ? SpatialScan.operations(conversion, operation)
                  : conversion != null
                      ? List.of(
                          StorageScan.Operation.INDEX_REMAP,
                          StorageScan.Operation.VALUE_CONVERSION,
                          operation)
                      : identity && getNativeType() != Type.KEYED
                          ? List.of(operation)
                          : List.of(StorageScan.Operation.INDEX_REMAP, operation),
              StorageScan.HistogramPolicy.UNAVAILABLE,
              conversion,
              SpatialScan.metadata(mapping),
              getNativeType() == Type.KEYED ? key().snapshot() : null,
              mask);
      var plan =
          new NativePlan<>(
              this,
              scanGeneration,
              description,
              request.scannerClass(),
              nativeShards,
              mapping,
              observationGeometry,
              sourceSupport,
              targetSupport);
      long links =
          mapping == null
              ? sources.size()
              : Arrays.stream(mapping.dependencies()).mapToLong(array -> array.length).sum();
      if (sources.size() + partitions.size() + links <= 1024) {
        scanPlans.put(key, plan);
        if (scanPlans.size() > 16) scanPlans.remove(scanPlans.keySet().iterator().next());
      }
      return plan;
    }
  }

  static boolean hasWorldGrid(
      List<StorageScan.SourceShard> sources, List<StorageScan.Partition> partitions) {
    return java.util.stream.Stream.concat(
            sources.stream().map(StorageScan.SourceShard::geometry),
            partitions.stream().map(StorageScan.Partition::geometry))
        .anyMatch(
            text -> {
              var space = StorageScan.parseGeometry(text).dimension(Geometry.Dimension.Type.SPACE);
              return space != null && space.getParameters().containsKey("world");
            });
  }

  private StorageScan.SourceShard scanSource(Shard shard) {
    return new StorageScan.SourceShard(
        shard.getUrn(),
        shard.getGeometry().encode(),
        shard.getGeometry().size(),
        shard.getShardIndex(),
        shard.getTimestamp(),
        StorageScan.Layout.of(shard.getShardingStrategy()));
  }

  private StorageScan.Semantics scanSemantics() {
    return StorageScan.semantics(observation.getObservable());
  }

  @Override
  public <T extends Scanner> StorageScan.Session<T> open(StorageScan.Plan<T> plan) {
    synchronized (scanLock) {
      assertOpen();
      if (!(plan instanceof NativePlan<T> nativePlan) || nativePlan.owner() != this)
        throw new IllegalArgumentException("Scan plan was not issued by this storage instance");
      if (nativePlan.generation() != scanGeneration
          || plan.description().observationId() != observation.getId()
          || !nativePlan.observationGeometry().equals(observation.getGeometry().encode())
          || !plan.description().sourceSemantics().equals(scanSemantics())
          || !nativePlan.shards().stream()
              .map(this::scanSource)
              .toList()
              .equals(plan.description().sources()))
        throw new StorageScan.StalePlanException("Source changed since scan planning; replan explicitly");
      if (nativePlan.mapping() instanceof SpatialScan && !StorageReads.acceptsLossy(scope))
        throw SpatialScan.disabled("spatial extents differ; previously issued resampling plan");
      if (getNativeType() == Type.KEYED) storageManager.currentWorldview();
      scanLeases++;
      var readers = new ArrayList<IndexedStorageReader>();
      try {
        for (var shard : nativePlan.shards())
          readers.add(openReader(shard, plan.description().budget().blockValues()));
        return new LocalScanSession<>(
            plan,
            nativePlan.shards(),
            readers,
            nativePlan.mapping(),
            this::releaseScan,
            nativePlan.sourceSupport(),
            nativePlan.targetSupport(),
            observationProjection());
      } catch (RuntimeException | Error failure) {
        for (var reader : readers) {
          try {
            reader.close();
          } catch (RuntimeException cleanup) {
            failure.addSuppressed(cleanup);
          }
        }
        releaseScan();
        throw failure;
      }
    }
  }

  IndexedStorageReader openReader(Shard shard, int blockValues) {
    var dictionary = getNativeType() == Type.KEYED ? key().readOnly() : null;
    var state = shardStorage.get(shard.getUrn());
    if (state != null)
      return new LocalIndexedReader(state.data, shard.getNativeType(), blockValues, dictionary);
    var source = durableSource(shard);
    if (source != null) return new LocalIndexedReader(source, shard.getNativeType(), blockValues);
    // A keyed shard needs its dictionary and whole-shard histogram checked before first use.
    return new LocalIndexedReader(shard.getGeometry().size(), () -> {
      synchronized (scanLock) {
        return shardStorage.computeIfAbsent(shard.getUrn(), ignored -> restore(shard)).data;
      }
    }, shard.getNativeType(), blockValues, dictionary);
  }

  Runnable pinReads() {
    synchronized (scanLock) {
      assertOpen();
      scanLeases++;
    }
    return this::releaseScan;
  }

  private void releaseScan() {
    synchronized (scanLock) {
      scanLeases--;
    }
  }

  private void assertOpen() {
    if (closed) throw new IllegalStateException("Storage is closed");
  }

  private void assertUnleased() {
    assertOpen();
    if (scanLeases != 0)
      throw new IllegalStateException("Storage is pinned by an open read session");
  }

  public List<Shard> allShards() {
    var ret = new ArrayList<Shard>();
    shards.values().forEach(ret::addAll);
    temporalShards.values().forEach(ret::addAll);
    stateShards.values().forEach(ret::addAll);
    return ret;
  }

  /** Canonical owner of the cached storage and its committed metadata. */
  Observation temporalOwner() {
    return observation;
  }

  /** Select a stable causal baseline; equal-time revisions remain independently addressable. */
  synchronized List<Shard> temporalBaseline(Scheduler.Event event, boolean ephemeral) {
    if (!stateHistory.revisions().isEmpty())
      throw new KlabIllegalStateException("Untimed state has no temporal baseline");
    TemporalHistory.Revision selected = null;
    long start = event.getTime().getStart().getMilliseconds();
    long end = event.getTime().getEnd().getMilliseconds();
    for (var revision : history.revisions()) {
      boolean eligible =
          ephemeral && event.getBoundary() == Scheduler.Event.Boundary.NONE
              ? revision.start() <= start && revision.end() >= end
              : revision.end() <= start;
      if (eligible && (selected == null || revision.end() >= selected.end())) selected = revision;
    }
    if (selected != null) return List.copyOf(temporalShards.get(selected.event()));
    if (ephemeral) return List.of();
    var initial = shards.get(new ComparableLongList(List.of(0L)));
    if (initial == null
        && shards.size() == 1
        && shards.firstEntry().getValue().stream().allMatch(s -> s.getTimestamp() == 0))
      initial = shards.firstEntry().getValue();
    return initial == null ? List.of() : List.copyOf(initial);
  }

  /** Latest committed untimed value, with immutable previous versions retained separately. */
  synchronized List<Shard> stateBaseline() {
    if (!stateHistory.revisions().isEmpty())
      return List.copyOf(stateShards.get(stateHistory.revisions().getLast().id()));
    if (!history.revisions().isEmpty())
      throw new KlabIllegalStateException("A temporal value cannot be read as untimed state");
    if (shards.size() > 1)
      throw new KlabIllegalStateException("Untimed state has ambiguous native groups");
    return shards.isEmpty() ? List.of() : List.copyOf(shards.firstEntry().getValue());
  }

  Object nativeValue(Shard shard, long index) {
    var state = shardStorage.get(shard.getUrn());
    Access1D<?> data = state == null ? durableSource(shard) : state.data;
    if (data == null) data = shardStorage.computeIfAbsent(shard.getUrn(), urn -> restore(shard)).data;
    return switch (getNativeType()) {
      case DOUBLE -> data.doubleValue(index);
      case FLOAT -> data.floatValue(index);
      case INTEGER, KEYED -> data.intValue(index);
      case LONG -> data.longValue(index);
      case BOOLEAN -> data.byteValue(index) == 2 ? BooleanState.MISSING : data.byteValue(index) == 1;
    };
  }

  List<Geometry> temporalLayout(Geometry geometry) {
    return getGeometries(
        geometry,
        nativeShardingStrategy.getSuggestedSplits(),
        nativeShardingStrategy.getMinSplitSize(),
        nativeShardingStrategy.getMaxBufferSize());
  }

  /** Flush detached versions before graph commit; expose them in this storage only afterwards. */
  void stageTemporal(
      Scheduler.Event event,
      Geometry support,
      List<Geometry> layout,
      java.util.function.BiFunction<Integer, Long, Object> value,
      org.integratedmodelling.klab.api.digitaltwin.DigitalTwin.Transaction transaction) {
    if (!event.hasTime()) throw new IllegalArgumentException("Temporal state needs modeled time");
    stageVersion(event, support, layout, value, transaction, true);
  }

  void stageState(
      Scheduler.Event event,
      Geometry support,
      List<Geometry> layout,
      java.util.function.BiFunction<Integer, Long, Object> value,
      org.integratedmodelling.klab.api.digitaltwin.DigitalTwin.Transaction transaction) {
    if (event.hasTime() || event.getType() != Scheduler.Event.Type.INPUT_CHANGE)
      throw new IllegalArgumentException("Untimed state needs an input revision");
    stageVersion(event, support, layout, value, transaction, false);
  }

  private void stageVersion(
      Scheduler.Event event,
      Geometry support,
      List<Geometry> layout,
      java.util.function.BiFunction<Integer, Long, Object> value,
      org.integratedmodelling.klab.api.digitaltwin.DigitalTwin.Transaction transaction,
      boolean timed) {
    requireWritable();
    if (history.revisions().stream().anyMatch(r -> r.event().equals(event.toKey()))
        || stateHistory.revisions().stream().anyMatch(r -> r.id().equals(event.toKey())))
      throw new KlabIllegalStateException("State revision already committed: " + event.toKey());
    var pending = new ArrayList<Shard>();
    var buffers = new ArrayList<ShardStorage>();
    transaction.afterRollback(
        () -> {
          for (var buffer : buffers) {
            buffer.close();
            try {
              java.nio.file.Files.deleteIfExists(
                  storageManager.getStorageFile(buffer.shard).toPath());
            } catch (java.io.IOException e) {
              scope.error(e);
            }
          }
        });
    var publication = storageManager.beginPublication(observation, getNativeType());
    for (int partition = 0; partition < layout.size(); partition++) {
      var shard =
          new ShardImpl(
              Geometry.forTransport(layout.get(partition)),
              observation,
              nativeShardingStrategy,
              partition,
              layout.size(),
              timed ? event.getTime().getEnd().getMilliseconds() : 0L,
              scope.getConfiguration().getPersistence(),
              getNativeType());
      shard.preparePublication(publication);
      var buffer = new ShardStorage(shard, storageManager, true);
      buffers.add(buffer);
      pending.add(shard);
      var coverage = shardCoverage(shard);
      var cursor = coverage == null ? null : coverage.new Cursor();
      for (long index = 0; index < buffer.data.count(); index++) {
        if (cursor != null && (index = cursor.next(index)) == buffer.data.count()) break;
        var nativeValue = value.apply(partition, index);
        if (nativeValue == BooleanState.MISSING) ((Mutate1D) buffer.data).set(index, 2);
        else if (nativeValue instanceof Boolean b) ((Mutate1D) buffer.data).set(index, b ? 1 : 0);
        else if (nativeValue instanceof Long l) ((Mutate1D) buffer.data).set(index, l.longValue());
        else if (nativeValue instanceof Integer i) ((Mutate1D) buffer.data).set(index, i.intValue());
        else ((Mutate1D) buffer.data).set(index, ((Number) nativeValue).doubleValue());
      }
      buffer.rebuildHistogram();
      shard.setHistogram(Utils.Data.adaptHistogram(buffer.histogram, buffer.coveredSize()));
      if (getNativeType() == Type.KEYED) finalizeKeyed(shard, buffer.data);
      storageManager.persistTemporalShard(shard, buffer.data);
    }
    storageManager.sealRevision(observation, event.toKey(), pending, transaction);
    for (var shard : pending) {
      if (timed)
        transaction.link(
            observation,
            shard,
            GraphModel.Relationship.HAS_DATA,
            "eventId",
            event.toKey(),
            "start",
            event.getTime().getStart().getMilliseconds(),
            "end",
            event.getTime().getEnd().getMilliseconds());
      else
        transaction.link(
            observation, shard, GraphModel.Relationship.HAS_DATA, "stateRevision", event.toKey());
    }
    var revisions = new ArrayList<>(history.revisions());
    if (timed)
      revisions.add(
          new TemporalHistory.Revision(
              event.toKey(),
              event.getTime().getStart().getMilliseconds(),
              event.getTime().getEnd().getMilliseconds(),
              Geometry.forTransport(support).encode(),
              pending.stream().map(Shard::getUrn).toList()));
    var next = new TemporalHistory(1, revisions);
    var states = new ArrayList<>(stateHistory.revisions());
    if (!timed)
      states.add(
          new StateRevisionHistory.Revision(
              event.toKey(),
              states.isEmpty() ? null : states.getLast().id(),
              Geometry.forTransport(support).encode(),
              pending.stream().map(Shard::getUrn).toList()));
    var nextState = new StateRevisionHistory(1, states);
    var historyKey = timed ? TemporalHistory.KEY : StateRevisionHistory.KEY;
    var previous = observation.getMetadata().get(historyKey);
    observation.getMetadata().put(historyKey, Utils.Json.asString(timed ? next : nextState));
    if (observation
        instanceof
        org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl concrete) {
      var oldHistograms = concrete.getHistograms();
      var updatedHistograms = new TreeMap<Long, Histogram>(oldHistograms);
      com.dynatrace.dynahist.Histogram aggregate = null;
      long count = 0;
      for (var buffer : buffers) {
        count += buffer.coveredSize();
        if (buffer.histogram != null) {
          if (aggregate == null)
            aggregate =
                com.dynatrace.dynahist.Histogram.createDynamic(buffer.histogram.getLayout());
          aggregate.addHistogram(buffer.histogram);
        }
      }
      if (aggregate != null)
        updatedHistograms.put(
            timed ? event.getTime().getEnd().getMilliseconds() : 0L,
            Utils.Data.adaptHistogram(aggregate, count));
      concrete.setHistograms(updatedHistograms);
      transaction.afterRollback(() -> concrete.setHistograms(oldHistograms));
    }
    transaction.update(observation);
    transaction.afterRollback(
        () -> {
          if (previous == null) observation.getMetadata().remove(historyKey);
          else observation.getMetadata().put(historyKey, previous);
        });
    transaction.afterCommit(
        () -> {
          synchronized (scanLock) {
            if (timed) {
              history = next;
              temporalShards.put(event.toKey(), List.copyOf(pending));
            } else {
              stateHistory = nextState;
              stateShards.put(event.toKey(), List.copyOf(pending));
            }
            for (var buffer : buffers) {
              shardStorage.put(buffer.shard.getUrn(), buffer);
              readableShards.add(buffer.shard.getUrn());
            }
          }
        });
  }

  private Layout histogramLayout(Observable observable) {
    // TODO use sensible types and values for the observable
    return OpenTelemetryExponentialBucketsLayout.create(1);
  }

  public com.dynatrace.dynahist.Histogram histogram() {
    com.dynatrace.dynahist.Histogram ret = null;
    for (var histogram : temporalHistograms().values()) {
      if (ret == null) {
        ret = com.dynatrace.dynahist.Histogram.createDynamic(histogram.getLayout());
      }
      ret.addHistogram(histogram);
    }
    return ret;
  }

  /** Timestamp summaries use the last committed revision; history retains every event identity. */
  private List<Shard> histogramShards() {
    if (!stateHistory.revisions().isEmpty()) return stateBaseline();
    var selected = new TreeMap<Long, List<Shard>>();
    for (var shard : allShards()) {
      selected.computeIfAbsent(shard.getTimestamp(), ignored -> new ArrayList<>()).add(shard);
    }
    for (var revision : history.revisions()) {
      selected.put(revision.end(), temporalShards.get(revision.event()));
    }
    return selected.values().stream().flatMap(List::stream).toList();
  }

  private NavigableMap<Long, com.dynatrace.dynahist.Histogram> temporalHistograms() {
    var ret = new TreeMap<Long, com.dynatrace.dynahist.Histogram>();
    for (var shard : histogramShards()) {
      var shardData = shardStorage.computeIfAbsent(shard.getUrn(), urn -> restore(shard));
      if (shardData.histogram != null) {
        var histogram = ret.get(shard.getTimestamp());
        if (histogram == null) {
          histogram =
              com.dynatrace.dynahist.Histogram.createDynamic(shardData.histogram.getLayout());
          ret.put(shard.getTimestamp(), histogram);
        }
        histogram.addHistogram(shardData.histogram);
      }
    }
    return ret;
  }

  @Override
  public Map<Long, org.integratedmodelling.klab.api.data.mediation.classification.KeyedData.Summary>
      getCategoryHistograms() {
    synchronized (scanLock) {
      if (getNativeType() != Type.KEYED) return Map.of();
      storageManager.currentWorldview();
      var groups = new TreeMap<Long, List<Shard>>();
      for (var shard : histogramShards())
        groups.computeIfAbsent(shard.getTimestamp(), k -> new ArrayList<>()).add(shard);
      var result =
          new TreeMap<
              Long,
              org.integratedmodelling.klab.api.data.mediation.classification.KeyedData.Summary>();
      for (var group : groups.entrySet()) {
        var dictionaries =
            new HashMap<
                String,
                org.integratedmodelling.klab.api.data.mediation.classification.KeyedData
                    .Dictionary>();
        for (var shard : group.getValue())
          dictionaries.computeIfAbsent(
              shard.getKeyDictionaryHash(), hash -> storageManager.readDictionary(hash, shard));
        var target =
            dictionaries.values().stream()
                .max(Comparator.comparingInt(d -> d.entries().size()))
                .orElseThrow();
        var translations = new HashMap<String, int[]>();
        var counts = new TreeMap<Integer, Long>();
        long missing = 0;
        for (var shard : group.getValue()) {
          var histogram = shard.getCategoryHistogram();
          if (histogram == null || !histogram.dictionary().equals(shard.getKeyDictionaryHash()))
            throw new IllegalStateException("Missing/mismatched categorical histogram");
          var translate =
              translations.computeIfAbsent(
                  histogram.dictionary(), id -> dictionaries.get(id).translationTo(target));
          for (var count : histogram.counts().entrySet()) {
            if (count.getKey() >= translate.length)
              throw new IllegalStateException("Unknown histogram code");
            counts.merge(translate[count.getKey()], count.getValue(), Math::addExact);
          }
          missing = Math.addExact(missing, histogram.missing());
        }
        result.put(
            group.getKey(),
            new org.integratedmodelling.klab.api.data.mediation.classification.KeyedData.Summary(
                target,
                new org.integratedmodelling.klab.api.data.mediation.classification.KeyedData
                    .CategoryHistogram(target.fingerprint(), counts, missing)));
      }
      return Collections.unmodifiableMap(result);
    }
  }

  @Override
  public Map<Long, Histogram> getHistograms() {
    var ret = new TreeMap<Long, Histogram>();
    temporalHistograms()
        .forEach(
            (timestamp, histogram) ->
                ret.put(
                    timestamp,
                    Utils.Data.adaptHistogram(
                        histogram,
                        histogramShards().stream()
                            .filter(s -> s.getTimestamp() == timestamp)
                            .mapToLong(s -> shardStorage.get(s.getUrn()).coveredSize())
                            .sum())));
    return Collections.unmodifiableMap(ret);
  }

  @Override
  public Histogram getHistogram() {
    var histogram = histogram();
    return Utils.Data.adaptHistogram(
        histogram,
        histogramShards().stream()
            .mapToLong(s -> shardStorage.get(s.getUrn()).coveredSize())
            .sum());
  }

  @Override
  public DataKey getKey() {
    if (getNativeType() != Type.KEYED) return null;
    storageManager.currentWorldview();
    return key().readOnly();
  }

  void validateKeyWorldview() {
    if (getNativeType() == Type.KEYED) storageManager.currentWorldview();
  }

  ConceptDataKey key() {
    synchronized (scanLock) {
      if (dataKey == null) {
        var reasoner = scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);
        var worldview = storageManager.currentWorldview();
        if (!observation
            .getObservable()
            .is(org.integratedmodelling.klab.api.knowledge.SemanticType.CLASS))
          throw new IllegalArgumentException("KEYED requires a type-of observable");
        var target = reasoner.describedType(observation.getObservable());
        dataKey =
            new ConceptDataKey(
                reasoner,
                target,
                worldview,
                () -> storageManager.bindWorldview(worldview),
                () -> {
                  if (!worldview.equals(storageManager.currentWorldview()))
                    throw new IllegalStateException("Keyed semantic environment changed");
                });
      }
      return dataKey;
    }
  }

  private org.integratedmodelling.klab.api.data.mediation.classification.KeyedData.CategoryHistogram
      categoryHistogram(Shard shard, Access1D<?> data, String hash) {
    var counts = new TreeMap<Integer, Long>();
    long missing = 0;
    var coverage = shardCoverage(shard);
    var cursor = coverage == null ? null : coverage.new Cursor();
    for (long i = 0; i < data.count(); i++) {
      if (cursor != null && (i = cursor.next(i)) == data.count()) break;
      int code = data.intValue(i);
      if (code == 0) missing++;
      else {
        if (code < 0 || code >= key().size())
          throw new IllegalStateException("Unknown keyed code " + code);
        counts.merge(code, 1L, Math::addExact);
      }
    }
    return new org.integratedmodelling.klab.api.data.mediation.classification.KeyedData
        .CategoryHistogram(hash, counts, missing);
  }

  private void finalizeKeyed(ShardImpl shard, Access1D<?> data) {
    var dictionary = key().snapshot();
    storageManager.persistDictionary(dictionary);
    shard.setKeyDictionaryHash(dictionary.fingerprint());
    shard.setCategoryHistogram(categoryHistogram(shard, data, dictionary.fingerprint()));
  }

  @Override
  public void finalizeRun(Scanner scanner) {
    requireWritable();
    scanner = CoveredScanner.unwrap(scanner);
    if (!(scanner instanceof BaseScanner))
      throw new IllegalArgumentException("Finalization requires a native output scanner");
    synchronized (scanLock) {
      assertOpen();
      if (scanner instanceof BaseScanner baseScanner) {
        Histogram histogram = null;
        var storage = shardStorage.get(scanner.shard().getUrn());
        if (storage.histogram != null) {
          var dynaHistogram = storage.histogram;
          histogram = Utils.Data.adaptHistogram(dynaHistogram, storage.coveredSize());
        }
        baseScanner.shard.setHistogram(histogram);
        if (getNativeType() == Type.KEYED) finalizeKeyed(baseScanner.shard, storage.data);
      }
      if (scope.getConfiguration().getPersistence().survivesShutdown) {
        var previous = durableReaders.remove(scanner.shard().getUrn());
        if (previous != null) previous.close();
        storageManager.persistShard(scanner);
      }
      readableShards.add(scanner.shard().getUrn());
    }
  }

  /** Require exactly one write per covered cell on a fresh atomic initialization scanner. */
  public Runnable requireCompleteInitialization(Scanner scanner) {
    var nativeScanner = (BaseScanner) CoveredScanner.unwrap(scanner);
    var coverage = shardCoverage(nativeScanner.shard);
    var cursor = coverage == null ? null : coverage.new Cursor();
    var next = new long[] {cursor == null ? 0 : cursor.next(0)};
    var authority = nativeScanner.writeAuthority;
    nativeScanner.writeAuthority = () -> {
      if (!authority.getAsBoolean()) return false;
      if (nativeScanner.index != next[0] || next[0] >= nativeScanner.size)
        throw new IllegalStateException("Atomic initialization writes must follow covered-cell order");
      long offset = next[0] + 1;
      next[0] = cursor == null ? offset : cursor.next(offset);
      return true;
    };
    return () -> {
      long remaining = cursor == null ? nativeScanner.index : cursor.next(nativeScanner.index);
      if (next[0] != nativeScanner.size || remaining != nativeScanner.size)
        throw new IllegalStateException("Atomic initialization must write every covered cell");
    };
  }

  com.dynatrace.dynahist.Histogram pilotHistogram() {
    return storageManager.isRecordHistogram() ? com.dynatrace.dynahist.Histogram.createDynamic(histogramLayout(observation.getObservable())) : null;
  }

  void installPilotResult(Scheduler.Event event, ShardImpl.Publication grant, List<String> payloads,
      List<com.dynatrace.dynahist.Histogram> histograms, List<StorageScan.Partition> layout,
      org.integratedmodelling.klab.api.digitaltwin.DigitalTwin.Transaction tx, SharedRevisionStore shared) throws java.io.IOException {
    synchronized (scanLock) {
      assertOpen();
      assertUnleased();
      grant.checkActive(scope.isInterrupted());
      if (!allShards().isEmpty()) throw new IllegalStateException("Output changed during Spark execution");
      var group = getNativeShards(event,true,grant);
      Runnable discard = () -> {
        synchronized (scanLock) {
          if (!shards.values().removeIf(value -> value == group)) return;
          if (grant.equals(sealedPilot)) sealedPilot = null;
          scanGeneration++;
          for (var shard : group) {
            var urn = shard.getUrn();
            readableShards.remove(urn);
            shardStorage.remove(urn);
            var buffer = durableReaders.remove(urn);
            if (buffer != null) buffer.close();
          }
          scanPlans.clear();
        }
      };
      try {
        tx.afterRollback(discard);
        if (group.size() != layout.size()) throw new IllegalStateException("Output partition count changed");
        for (int i = 0; i < group.size(); i++) {
          var shard = (ShardImpl) group.get(i);
          if (!StorageScan.parseGeometry(shard.getGeometry().encode()).encode().equals(layout.get(i).geometry())
              || shard.getGeometry().size() != layout.get(i).size()) throw new IllegalStateException("Output grid changed");
          shard.acceptReceipt(shared.finishPartition(shard,payloads.get(i)));
        }
        storageManager.sealRevision(observation,event.toKey(),group,tx);
        sealedPilot = grant;
        for (int i = 0; i < group.size(); i++) {
          var shard = (ShardImpl) group.get(i);
          var state = new ShardStorage(shard,storageManager,durableSource(shard));
          state.histogram = histograms.get(i);
          shard.setHistogram(Utils.Data.adaptHistogram(state.histogram,shard.getGeometry().size()));
          shardStorage.put(shard.getUrn(),state);
          readableShards.add(shard.getUrn());
        }
      } catch (java.io.IOException | RuntimeException failure) {
        discard.run();
        throw failure;
      }
    }
  }

  /** Seal outside the graph transaction, after every partition has finalized. */
  public void sealInitialization(Scheduler.Event event, org.integratedmodelling.klab.api.digitaltwin.DigitalTwin.Transaction tx) {
    requireWritable();
    if (storageManager.sharedWritesEnabled()) {
      var group = getNativeShards(event, false);
      if (!group.isEmpty() && group.getFirst() instanceof ShardImpl d && d.publication() != null
          && !d.publication().equals(sealedPilot)) {
        tx.afterRollback(() -> storageManager.discardSharedInitialization(observation));
        storageManager.sealRevision(observation, event.toKey(), group, tx);
      }
    }
  }

  @Override
  public void flush() {
    storageManager.flushPendingPersistence();
  }

  @Override
  public void close(ServiceScope serviceScope) {
    synchronized (scanLock) {
      if (closed) return;
      assertUnleased();
      flush();
      shardStorage.values().forEach(shardStorage1 -> shardStorage1.close());
      shardStorage.clear();
      durableReaders.values().forEach(LocalPages.Buffer::close);
      durableReaders.clear();
      scanPlans.clear();
      closed = true;
    }
  }

  public static void main(String[] args) {

    var s = new StorageImpl();

    var original = Geometry.create(Geometries.CENTRAL_COLOMBIA);
    for (var g : s.getGeometries(original, -1, 65600, Long.MAX_VALUE)) {
      System.out.println(g);
    }
  }

  public static class BaseScanner implements Storage.Scanner {

    protected final ShardImpl shard;
    protected final long size;
    /** Backing array for subclasses using the public, array-backed constructor. */
    protected final BufferArray data;
    final Access1D<?> values;
    protected final Mutate1D writer;
    protected final com.dynatrace.dynahist.Histogram histogram;
    protected final boolean readOnly;
    private java.util.function.BooleanSupplier writeAuthority = () -> true;
    protected long index = 0L;
    private SpatialCoverage spatial;
    private String inheritedProjection;

    public BaseScanner(ShardImpl shard, BufferArray data,
        com.dynatrace.dynahist.Histogram histogram, boolean readOnly) {
      this(shard, (Access1D<?>) data, histogram, readOnly);
    }

    BaseScanner(
        ShardImpl shard,
        Access1D<?> data,
        com.dynatrace.dynahist.Histogram histogram,
        boolean readOnly) {
      this.shard = shard;
      this.size = shard.getGeometry().size();
      this.data = data instanceof BufferArray array ? array : null;
      this.values = data;
      this.writer = (Mutate1D) data;
      this.histogram = histogram;
      this.readOnly = readOnly;
    }

    @Override
    public ShardImpl shard() {
      return shard;
    }

    @Override
    public long size() {
      return size;
    }

    @Override
    public long nextLong() {
      if (!hasNext()) throw new NoSuchElementException("Scanner exhausted");
      return index++;
    }

    @Override
    public long position() {
      return index;
    }

    @Override
    public void seek(long offset) {
      if (offset < 0 || offset > size) throw new IndexOutOfBoundsException("Scan offset " + offset);
      index = offset;
    }

    @Override
    public boolean isValid() {
      if (!hasNext()) throw new NoSuchElementException("Scanner exhausted");
      return switch (shard.getNativeType()) {
        case DOUBLE -> !Double.isNaN(values.doubleValue(index));
        case FLOAT -> !Float.isNaN(values.floatValue(index));
        case INTEGER -> values.intValue(index) != Integer.MIN_VALUE;
        case LONG -> values.longValue(index) != Long.MIN_VALUE;
        case KEYED -> values.intValue(index) != 0;
        case BOOLEAN -> values.byteValue(index) != 2;
      };
    }

    private SpatialCoverage spatial() {
      if (!hasNext()) throw new NoSuchElementException("Scanner exhausted");
      if (spatial == null)
        spatial =
            new SpatialCoverage(
                shard.getGeometry().encode(),
                inheritedProjection,
                shard.getShardingStrategy().getCurve(),
                null);
      return spatial;
    }

    @Override
    public void spatialCoordinates(long[] coordinates) {
      spatial().coordinates(index, coordinates);
    }

    @Override
    public StorageScan.Cell cell() {
      return spatial().cell(index);
    }

    @Override
    public boolean hasNext() {
      return index < size;
    }

    protected void assertWritable() {
      if (readOnly || !writeAuthority.getAsBoolean()) {
        throw new KlabIllegalStateException(
            "Cannot write through a read-only or frozen storage scanner");
      }
    }
  }

  class LocalKeyScanner extends BaseScanner
      implements ResourceConcepts.Sink {
    private final ConceptDataKey key;

    LocalKeyScanner(ShardImpl shard, Access1D<?> data, boolean readOnly) {
      super(shard, data, null, readOnly);
      key = StorageImpl.this.key();
    }

    public org.integratedmodelling.klab.api.knowledge.Concept[] prepare(List<String> terms) {
      synchronized (scanLock) {
        assertUnleased();
        assertWritable();
        return key.prepare(terms);
      }
    }

    public DataKey key() {
      return key.readOnly();
    }

    public boolean isValid() {
      return peek() != null;
    }

    public org.integratedmodelling.klab.api.knowledge.Concept peek() {
      if (!hasNext()) throw new NoSuchElementException();
      return key.lookup(values.intValue(index));
    }

    public org.integratedmodelling.klab.api.knowledge.Concept get() {
      var value = peek();
      index++;
      return value;
    }

    public void add(org.integratedmodelling.klab.api.knowledge.Concept value) {
      synchronized (scanLock) {
        assertUnleased();
        assertWritable();
        if (!hasNext()) throw new NoSuchElementException();
        int code = key.code(value);
        writer.set(index++, code);
        scanGeneration++;
        readableShards.remove(shard.getUrn());
      }
    }
  }

  class LocalDoubleScanner extends BaseScanner implements Storage.DoubleScanner {

    public LocalDoubleScanner(
        ShardImpl shard,
        Access1D<?> data,
        com.dynatrace.dynahist.Histogram histogram,
        boolean readOnly) {
      super(shard, data, histogram, readOnly);
    }

    @Override
    public double get() {
      return values.doubleValue(index++);
    }

    @Override
    public double peek() {
      return values.doubleValue(index);
    }

    @Override
    public void add(double value) {
      synchronized (scanLock) {
        assertUnleased();
        assertWritable();
        addToHistogram(histogram, value);
        writer.set(index++, value);
        scanGeneration++;
        readableShards.remove(shard.getUrn());
      }
    }
  }

  class LocalFloatScanner extends BaseScanner implements Storage.FloatScanner {

    public LocalFloatScanner(
        ShardImpl shard,
        Access1D<?> data,
        com.dynatrace.dynahist.Histogram histogram,
        boolean readOnly) {
      super(shard, data, histogram, readOnly);
    }

    @Override
    public float get() {
      return values.floatValue(index++);
    }

    @Override
    public float peek() {
      return values.floatValue(index);
    }

    @Override
    public void add(float value) {
      synchronized (scanLock) {
        assertUnleased();
        assertWritable();
        addToHistogram(histogram, value);
        writer.set(index++, value);
        scanGeneration++;
        readableShards.remove(shard.getUrn());
      }
    }
  }

  class LocalIntScanner extends BaseScanner implements Storage.IntScanner {

    public LocalIntScanner(
        ShardImpl shard,
        Access1D<?> data,
        com.dynatrace.dynahist.Histogram histogram,
        boolean readOnly) {
      super(shard, data, histogram, readOnly);
    }

    @Override
    public int get() {
      return values.intValue(index++);
    }

    @Override
    public int peek() {
      return values.intValue(index);
    }

    @Override
    public void add(int value) {
      synchronized (scanLock) {
        assertUnleased();
        assertWritable();
        addToHistogram(histogram, value);
        writer.set(index++, value);
        scanGeneration++;
        readableShards.remove(shard.getUrn());
      }
    }
  }

  class LocalLongScanner extends BaseScanner implements Storage.LongScanner {

    public LocalLongScanner(
        ShardImpl shard,
        Access1D<?> data,
        com.dynatrace.dynahist.Histogram histogram,
        boolean readOnly) {
      super(shard, data, histogram, readOnly);
    }

    @Override
    public long get() {
      return values.longValue(index++);
    }

    @Override
    public long peek() {
      return values.longValue(index);
    }

    @Override
    public void add(long value) {
      synchronized (scanLock) {
        assertUnleased();
        assertWritable();
        addToHistogram(histogram, value);
        writer.set(index++, value);
        scanGeneration++;
        readableShards.remove(shard.getUrn());
      }
    }
  }

  // Native bytes 0 and 1 retain their meaning. Byte 2 represents an absent value.
  enum BooleanState { MISSING }

  class LocalBooleanScanner extends BaseScanner implements Storage.BooleanScanner {

    LocalBooleanScanner(
        ShardImpl shard,
        Access1D<?> data,
        com.dynatrace.dynahist.Histogram histogram,
        boolean readOnly) {
      super(shard, data, histogram, readOnly);
    }

    @Override
    public boolean get() {
      return values.byteValue(index++) == 1;
    }

    @Override
    public boolean peek() {
      return values.byteValue(index) == 1;
    }

    @Override
    public void add(boolean value) { write(value ? 1 : 0); }

    @Override public void addMissing() { write(2); }

    private void write(int value) {
      synchronized (scanLock) {
        assertUnleased();
        assertWritable();
        if (!hasNext()) throw new NoSuchElementException();
        if (value != 2) addToHistogram(histogram, value);
        writer.set(index++, (byte) value);
        scanGeneration++;
        readableShards.remove(shard.getUrn());
      }
    }
  }

  private static void addToHistogram(com.dynatrace.dynahist.Histogram histogram, double value) {
    if (histogram != null && !Double.isNaN(value)) {
      histogram.addValue(value);
    }
    // TODO HistogramImpl supports missing counts but DynaHist does not. Track missing/no-data
    // values alongside the dynamic histogram once the runtime has one canonical no-data policy.
  }
}
