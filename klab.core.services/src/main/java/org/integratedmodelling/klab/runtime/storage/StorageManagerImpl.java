package org.integratedmodelling.klab.runtime.storage;

import java.io.*;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.digitaltwin.StorageManager;
import org.integratedmodelling.klab.api.exceptions.KlabIOException;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ServiceScope;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.runtime.objects.ContextInfo;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceValues;
import org.integratedmodelling.klab.common.data.impl.ShardImpl;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.services.base.BaseService;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.utilities.Utils;
import org.ojalgo.array.BufferArray;
import org.ojalgo.structure.Access1D;
import org.ojalgo.structure.Mutate1D;

/**
 * There is one separate <code>StorageScope</code> in each {@link
 * org.integratedmodelling.klab.api.scope.ContextScope}. It's built on demand based on the
 * configuration available from the context data, including whatever user-level configuration was
 * passed, and stored in the context data at the runtime side. The StorageScope is managed by the
 * StorageManager, which is a singleton used by the DigitalTwin.
 */
public class StorageManagerImpl implements StorageManager {

  private static final String NEXT_ID_PROPERTY = "storage.mmap.nextid";
  static final int STORAGE_MAGIC = 0x4B4C4142; // "KLAB"
  private static final int STORAGE_VERSION = 1;
  static final int STORAGE_HEADER_SIZE = Integer.BYTES * 4 + Long.BYTES;

  // Each slot has exactly one 16 KiB backing array, shared across sources and outputs.
  private final LocalPages pages = new LocalPages(Integer.getInteger("klab.storage.pageSlots", 256));

  LocalPages.Buffer scratchBuffer(Storage.Shard shard) {
    return pages.new Buffer(new File(workspace, UUID.randomUUID() + ".bin"), shard.getNativeType(),
        shard.getGeometry().size(), false);
  }

  private final SparkPilotSettings pilotSettings;
  private final BaseService configurationOwner;
  private final java.net.URI sharedUri;

  public boolean sparkPilotEnabled() { return pilotSettings != null && pilotSettings.pilot() && sharedWrites; }

  /** Returns false before submission when this initialization requires the local executor. */
  public boolean executeGridMean(StorageImpl output, Scheduler.Event event, ServiceContextScope scope,
      List<StorageScan.Partition> layout, List<StorageScan.Description> inputs, List<Storage> stores,
      Predicate<BooleanSupplier> admission) {
    if (!sparkPilotEnabled() || scope.getCurrentTransaction() == null
        || !contextScope.getConfiguration().getPersistence().survivesShutdown) return false;
    var pilot = SparkGridPilot.admit(output,event,layout,inputs,stores);
    if (pilot == null) return false;
    return admission.test(() -> {
      var grant = beginPublication(output.temporalOwner(), Storage.Type.FLOAT);
      try {
        pilot.execute(pilotSettings,sharedStore(),workspace.toPath(),output,event,scope,grant);
        return true;
      } catch (IOException failure) { throw new UncheckedIOException(failure); }
    });
  }
  private final boolean sharedWrites;
  private volatile SharedRevisionStore shared;
  private SharedRevisionStore inheritedStore;
  private String inheritedContext;

  private synchronized SharedRevisionStore readableStore(ShardImpl shard) {
    var origin = shard.templateOrigin();
    if (origin == null) return sharedStore();
    if (inheritedStore == null) {
      inheritedStore = openSharedStore(sharedUri, origin, pilotSettings, configurationOwner);
      inheritedContext = origin;
    }
    if (!origin.equals(inheritedContext)) throw new IllegalStateException("Mixed template generations");
    return inheritedStore;
  }

  private static java.net.URI sharedLocation() {
    String location = System.getProperty("klab.storage.shared.uri");
    return location == null || location.isBlank() ? null : java.net.URI.create(location);
  }

  static boolean sharedWrites(java.net.URI location) {
    return switch (System.getProperty("klab.storage.provider", "local")) {
      case "local" -> false;
      case "shared" -> {
        if (location == null) throw new IllegalArgumentException("Shared provider requires klab.storage.shared.uri");
        yield true;
      }
      default -> throw new IllegalArgumentException("Expected klab.storage.provider=local or shared");
    };
  }

  private synchronized SharedRevisionStore sharedStore() {
    if (shared == null) shared = openSharedStore(sharedUri,contextScope.getId(),pilotSettings,configurationOwner);
    return shared;
  }

  private static SharedRevisionStore openSharedStore(java.net.URI location,String context,
                                                      SparkPilotSettings settings,BaseService owner) {
    var objects = settings != null && "s3".equals(location.getScheme())
        ? new S3RevisionObjects(location,RevisionObjects.hash(context.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
            settings.endpoint(),settings.region(),settings.credentials(owner)) : RevisionObjects.open(location,context);
    return new SharedRevisionStore(objects,context);
  }

  org.integratedmodelling.klab.common.data.impl.ShardImpl.Publication beginPublication(Observation obs, Storage.Type type) {
    if (!sharedWrites || type == Storage.Type.KEYED || !contextScope.getConfiguration().getPersistence().survivesShutdown)
      return null;
    var owner = (org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl) obs;
    long lifetime = Long.getLong("klab.storage.publicationMillis", 3_600_000L);
    if (lifetime <= 0) throw new IllegalArgumentException("Storage publication lifetime must be positive");
    var grant = new org.integratedmodelling.klab.common.data.impl.ShardImpl.Publication(contextScope.getId(),
        owner.getStorageRevision(), UUID.randomUUID().toString(), Math.addExact(System.currentTimeMillis(), lifetime));
    // Persist identity before staging so recovery can resolve a lost commit acknowledgement.
    var journal = new File(getContextStorageDirectory(), "storage-operations");
    writeJson(new File(journal, grant.operation() + ".json"), Map.of("grant", grant, "observation", obs.getUrn() == null ? Long.toString(obs.getId()) : obs.getUrn()));
    return grant;
  }

  void sealRevision(Observation obs, String slice, List<Storage.Shard> shards,
      DigitalTwin.Transaction tx) {
    if (!sharedWrites || shards.isEmpty()) return;
    var first = (org.integratedmodelling.klab.common.data.impl.ShardImpl) shards.getFirst();
    var grant = first.publication();
    if (grant == null) return;
    grant.checkActive(contextScope.isInterrupted());
    var receipts = new ArrayList<String>(shards.size());
    for (var s : shards) {
      var shard = (org.integratedmodelling.klab.common.data.impl.ShardImpl) s;
      if (!grant.equals(shard.publication()) || shard.stagedReceipt() == null)
        throw new IllegalStateException("Incomplete shared revision " + grant.operation());
      receipts.add(shard.stagedReceipt());
    }
    try {
      String root = sharedStore().seal(obs, slice, grant.operation(), grant.parent(), shards, receipts);
      grant.checkActive(contextScope.isInterrupted());
      for (var shard : shards) ((org.integratedmodelling.klab.common.data.impl.ShardImpl) shard).setStorageRevision(root);
      tx.afterCommit(() -> {
        ((org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl) obs).setStorageRevision(root);
        for (var shard : shards) ((org.integratedmodelling.klab.common.data.impl.ShardImpl) shard).preparePublication(null);
      });
    } catch (IOException failure) { throw new UncheckedIOException(failure); }
  }

  LocalPages.Buffer durableBuffer(Storage.Shard shard) {
    if (shard instanceof org.integratedmodelling.klab.common.data.impl.ShardImpl descriptor
        && descriptor.getStorageRevision() != null) {
      if (sharedUri == null) throw new IllegalStateException("Shared storage endpoint required for revision " + descriptor.getStorageRevision());
      return pages.new Buffer(null, shard.getNativeType(), shard.getGeometry().size(), true,
          readableStore(descriptor).source(descriptor.getStorageRevision(), shard));
    }
    return pages.new Buffer(readableFile(shard), shard.getNativeType(), shard.getGeometry().size(), true);
  }

  /** High-water mark of allocated payload pages, excluding descriptors and the OS file cache. */
  public long peakPageBytes() { return pages.peakBytes(); }
  public long durablePageBytesRead() { return pages.durableBytes(); }
  public long durablePageFileOpens() { return pages.durableOpens(); }

  private final ServiceContextScope contextScope;
  private final File propertyFile;
  private final File workspace;
  private final List<File> mappedBufferFiles = Collections.synchronizedList(new ArrayList<>());
  private final int histogramBinSize = 20;
  private final Map<Long, Storage> storage = new ConcurrentHashMap<>();
  private final AtomicLong nextId = new AtomicLong(0);
  private final ExecutorService shardMaintenance = Executors.newSingleThreadExecutor();
  private final Map<String, Future<Boolean>> pendingPersistence = new ConcurrentHashMap<>();
  private final File persistentSpace;

  public boolean isRecordHistogram() {
    return recordHistogram;
  }

  private boolean recordHistogram = true;

  // Called to remove any orphan files from disk.
  public static void removeStorage(ContextInfo scope, RuntimeService service) {
    final var path =
        BaseService.getConfigurationSubdirectory(
            ((BaseService) service).startupOptions(), "storage");
    final var storagePath = new File(path + File.separator + scope.getConfiguration().getId());
    if (storagePath.isDirectory()) {
      Utils.Files.deleteQuietly(storagePath);
    }
  }

  public StorageManagerImpl(RuntimeService service, ServiceContextScope scope) {
    this(service, scope, false);
  }

  /** Create or verify the immutable namespace witness used when installing a shared-store writer. */
  public static String placementWitness(RuntimeService service,String context,String expected) {
    var configuration = service.settings();
    var settings = configuration == null ? null : SparkPilotSettings.from(configuration);
    var location = settings == null ? sharedLocation() : settings.namespace();
    if (location == null) throw new UnsupportedOperationException("Placement requires shared revision storage");
    // The marker lives outside the namespace swept by this twin's scientific revision collector.
    try (var store = openSharedStore(location,"federation-placement/"+context,settings,(BaseService)service)) {
      if (expected != null) {
        if (store.objects.get(expected).length != 32) throw new java.io.IOException("Invalid shared storage witness");
        return expected;
      }
      var nonce = new byte[32];
      new java.security.SecureRandom().nextBytes(nonce);
      return store.objects.put(nonce);
    } catch (java.io.IOException unavailable) {
      throw new org.integratedmodelling.klab.api.exceptions.KlabStorageException(unavailable);
    }
  }

  /** The source authority supplies the matching graph publication; this reader only opens immutable shared storage. */
  public static org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.Window readPublishedWindow(
      RuntimeService service,org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.Request request,
      String operation) {
    try (var store = publishedStore(service,request.source().contextId(),false)) {
      return store.readWindow(request,operation);
    } catch (java.io.IOException failure) {
      throw new org.integratedmodelling.klab.api.exceptions.KlabStorageException(failure);
    }
  }

  private static SharedRevisionStore publishedStore(RuntimeService service,String context,boolean writing) {
    var configuration = service.settings();
    var settings = configuration == null ? null : SparkPilotSettings.from(configuration);
    var location = settings == null ? sharedLocation() : settings.namespace();
    if (location==null || writing && !(settings==null ? sharedWrites(location) : settings.write()))
      throw new UnsupportedOperationException("The requested shared revision store is unavailable");
    return openSharedStore(location,context,settings,(BaseService)service);
  }

  /** Check capability when activating scientific C without opening an object store or allocating a shard. */
  public static boolean canPublishSharedRevisions(RuntimeService service) {
    var configuration=service.settings();
    return configuration==null ? sharedWrites(sharedLocation()) : SparkPilotSettings.from(configuration).write();
  }

  /** Stage immutable bytes. The coordinator makes the result visible by advancing the native graph head. */
  public static ShardImpl stageCalculation(RuntimeService service,String context,Observation output,SourceValues.CalculatedWindow window,
      String operation,String parent) {
    try (var store=publishedStore(service,context,true)) {
      return store.stageResult(output,window,operation,parent);
    } catch (java.io.IOException failure) { throw new org.integratedmodelling.klab.api.exceptions.KlabStorageException(failure); }
  }

  public static SourceValues.CalculatedWindow readCalculation(RuntimeService service,String context,SourceValues.ResultVersion version) {
    try (var store=publishedStore(service,context,false)) {
      return store.readResult(version);
    } catch (java.io.IOException failure) { throw new org.integratedmodelling.klab.api.exceptions.KlabStorageException(failure); }
  }

  /** Read a selected owner's durable shards without registering a Runtime context or a storage writer. */
  public static <T> T withCommittedStorage(RuntimeService service, ServiceContextScope scope,
      Observation owner, List<Storage.Shard> shards, Function<Storage, T> read) {
    var manager = new StorageManagerImpl(service, scope, true);
    try {
      var layout = owner.getContextualizationData().getNativeShardingStrategy();
      var restored = new StorageImpl(owner, layout, scope, manager, List.copyOf(shards));
      manager.storage.put(owner.getId(), restored);
      return read.apply(restored);
    } finally {
      manager.close();
    }
  }

  private StorageManagerImpl(RuntimeService service, ServiceContextScope scope,
      boolean committedRead) {
    // choose the mm files, parallelism level and the floating point representation
    this.workspace = committedRead ? null : ServiceConfiguration.INSTANCE.getScratchDataDirectory(scope.getId());
    this.configurationOwner = (BaseService) service;
    var settings = service.settings();
    this.pilotSettings = settings == null ? null : SparkPilotSettings.from(settings);
    this.sharedUri = pilotSettings == null ? sharedLocation() : pilotSettings.namespace();
    this.sharedWrites = !committedRead && (pilotSettings == null ? sharedWrites(sharedUri) : pilotSettings.write());
    this.persistentSpace =
        BaseService.getConfigurationSubdirectory(
            ((BaseService) service).startupOptions(), "storage");
    this.contextScope = scope;
    this.propertyFile =
        committedRead ? null
            : ServiceConfiguration.INSTANCE.getFileWithTemplate("storage.properties", NEXT_ID_PROPERTY + "=0");
    // Descriptors are reconstructed on demand; primitive buffers remain unloaded until scanned.
    if (!committedRead) {
      if (!workspace.exists()) workspace.mkdirs();
      readConfiguration();
    }
    validateWorldviewOnReopen();
  }

  /** Explicit directories for embedded runtimes and storage conformance tests. */
  StorageManagerImpl(ServiceContextScope scope, File workspace, File persistentSpace) {
    this(scope, workspace, persistentSpace, sharedLocation());
  }

  StorageManagerImpl(ServiceContextScope scope, File workspace, File persistentSpace, java.net.URI location) {
    this(scope,workspace,persistentSpace,location,null);
  }

  StorageManagerImpl(ServiceContextScope scope, File workspace, File persistentSpace, java.net.URI location, SparkPilotSettings settings) {
    this.configurationOwner = null;
    this.pilotSettings = settings;
    this.sharedUri = location;
    this.sharedWrites = settings == null ? sharedWrites(location) : settings.write();
    this.contextScope = scope;
    this.workspace = workspace;
    this.persistentSpace = persistentSpace;
    workspace.mkdirs();
    this.propertyFile = new File(workspace, "storage.properties");
    if (!propertyFile.exists()) writeConfiguration();
    readConfiguration();
    validateWorldviewOnReopen();
  }

  private org.integratedmodelling.klab.api.knowledge.WorldviewCommitment committedWorldview;
  private boolean worldviewPublished;
  private final Map<
          String,
          org.integratedmodelling.klab.api.data.mediation.classification.KeyedData.Dictionary>
      dictionaryCache = new LinkedHashMap<>(16, 0.75f, true);

  org.integratedmodelling.klab.api.knowledge.WorldviewCommitment currentWorldview() {
    var reasoner =
        contextScope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);
    if (reasoner == null)
      throw new IllegalStateException("A reasoner is required for keyed storage");
    var capabilities = reasoner.capabilities(contextScope);
    var worldview = capabilities == null ? null : capabilities.getWorldviewCommitment();
    if (worldview == null || !capabilities.isConsistent())
      throw new IllegalStateException(
          "Keyed storage requires a consistent, content-fingerprinted worldview");
    if (committedWorldview != null && !committedWorldview.equals(worldview))
      throw new IllegalStateException(
          "Context worldview differs from the active reasoner; reopen rejected");
    return worldview;
  }

  private void validateWorldviewOnReopen() {
    committedWorldview = contextScope.getConfiguration().getWorldviewCommitment();
    var file = new File(getContextStorageDirectory(), "worldview.json");
    if (file.exists()) {
      var persisted =
          readJson(file, org.integratedmodelling.klab.api.knowledge.WorldviewCommitment.class);
      if (committedWorldview != null && !committedWorldview.equals(persisted))
        throw new IllegalStateException("Root and storage worldview commitments differ");
      committedWorldview = persisted;
    }
    if (committedWorldview != null) {
      currentWorldview();
      if (contextScope.getConfiguration()
          instanceof org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl config)
        config.setWorldviewCommitment(committedWorldview);
    }
  }

  synchronized void bindWorldview(
      org.integratedmodelling.klab.api.knowledge.WorldviewCommitment worldview) {
    if (!worldview.equals(currentWorldview()))
      throw new IllegalStateException("Worldview changed during keyed insertion");
    if (worldviewPublished) return;
    // A failed insertion may leave a commitment, but can never leave uncommitted semantic data.
    contextScope.getDigitalTwin().getKnowledgeGraph().bindWorldview(worldview);
    writeJson(new File(getContextStorageDirectory(), "worldview.json"), worldview);
    committedWorldview = worldview;
    worldviewPublished = true;
    if (contextScope.getConfiguration()
        instanceof org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl config)
      config.setWorldviewCommitment(worldview);
    if (contextScope.getDigitalTwin().getOptions()
        instanceof org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl config)
      config.setWorldviewCommitment(worldview);
  }

  void persistDictionary(
      org.integratedmodelling.klab.api.data.mediation.classification.KeyedData.Dictionary
          dictionary) {
    bindWorldview(dictionary.worldview());
    var file = new File(getContextStorageDirectory(), "key-" + dictionary.fingerprint() + ".json");
    if (file.exists()) {
      if (!readDictionary(dictionary.fingerprint()).equals(dictionary))
        throw new IllegalStateException("Dictionary hash collision");
    } else writeJson(file, dictionary);
  }

  org.integratedmodelling.klab.api.data.mediation.classification.KeyedData.Dictionary
      readDictionary(String hash) {
    return readDictionary(hash, null);
  }

  org.integratedmodelling.klab.api.data.mediation.classification.KeyedData.Dictionary
      readDictionary(String hash, Storage.Shard shard) {
    if (hash == null || !hash.matches("[0-9a-f]{64}"))
      throw new IllegalStateException("Missing or invalid keyed dictionary reference");
    synchronized (dictionaryCache) {
      var cached = dictionaryCache.get(hash);
      if (cached != null) return cached;
    }
    var dictionary =
        readJson(
            new File(readableDirectory(shard), "key-" + hash + ".json"),
            org.integratedmodelling.klab.api.data.mediation.classification.KeyedData.Dictionary
                .class);
    if (!hash.equals(dictionary.fingerprint()))
      throw new IllegalStateException("Keyed dictionary hash mismatch");
    if (committedWorldview == null || !committedWorldview.equals(dictionary.worldview()))
      throw new IllegalStateException("Keyed dictionary lacks matching root worldview commitment");
    if (dictionary.entries().size() <= 4096)
      synchronized (dictionaryCache) {
        dictionaryCache.put(hash, dictionary);
        if (dictionaryCache.size() > 16)
          dictionaryCache.remove(dictionaryCache.keySet().iterator().next());
      }
    return dictionary;
  }

  private static <T> T readJson(File file, Class<T> type) {
    try {
      return Utils.Json.parseObject(Files.readString(file.toPath()), type);
    } catch (IOException e) {
      throw new IllegalStateException("Missing/corrupt semantic storage: " + file, e);
    }
  }

  private static void writeJson(File file, Object value) {
    java.nio.file.Path temporary = null;
    try {
      Files.createDirectories(file.toPath().getParent());
      temporary = Files.createTempFile(file.toPath().getParent(), "semantic-", ".pending");
      Files.writeString(temporary, Utils.Json.asString(value));
      try (var channel =
          java.nio.channels.FileChannel.open(temporary, java.nio.file.StandardOpenOption.WRITE)) {
        channel.force(true);
      }
      try {
        Files.move(
            temporary,
            file.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING);
      } catch (java.nio.file.AtomicMoveNotSupportedException e) {
        Files.move(temporary, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }
    } catch (IOException e) {
      throw new IllegalStateException("Cannot persist semantic storage " + file, e);
    } finally {
      if (temporary != null)
        try {
          Files.deleteIfExists(temporary);
        } catch (IOException ignored) {
        }
    }
  }

  private synchronized File nextBufferFile(String prefix) {
    var ret = new File(this.workspace, prefix + nextBufferId() + ".bin");
    mappedBufferFiles.add(ret);
    return ret;
  }

  public void close() {
    storage.values().forEach(s -> s.close(null));
    storage.clear();

    flushPendingPersistence();
    shardMaintenance.shutdown();
    pages.close();
    if (shared != null) shared.close();
    if (inheritedStore != null) inheritedStore.close();
    try {
      if (!shardMaintenance.awaitTermination(30, TimeUnit.SECONDS)) {
        shardMaintenance.shutdownNow();
      }
    } catch (InterruptedException e) {
      shardMaintenance.shutdownNow();
      Thread.currentThread().interrupt();
    }

    synchronized (mappedBufferFiles) {
      // TODO OJAlgo does not expose deterministic unmapping through BufferArray. On Windows a JVM
      // may therefore keep these scratch files locked until GC; a cache/offload implementation
      // should own the FileChannel/MappedByteBuffer lifecycle and explicitly release mappings.
      for (var file : mappedBufferFiles) {
        Utils.Files.deleteQuietly(file);
      }
      mappedBufferFiles.clear();
    }
  }

  public synchronized BufferArray getIntBuffer(long sliceSize) {
    return createMappedBuffer(nextBufferFile("istorage-"), sliceSize, Storage.Type.INTEGER);
  }

  public synchronized BufferArray getLongBuffer(long sliceSize) {
    return createMappedBuffer(nextBufferFile("lstorage-"), sliceSize, Storage.Type.LONG);
  }

  public synchronized BufferArray getFloatBuffer(long sliceSize) {
    return BufferArray.R032.newMapped(nextBufferFile("fstorage-")).make(sliceSize);
  }

  public synchronized BufferArray getBooleanBuffer(long sliceSize) {
    return createMappedBuffer(nextBufferFile("bstorage-"), sliceSize, Storage.Type.BOOLEAN);
  }

  public synchronized BufferArray getDoubleBuffer(long sliceSize) {
    return BufferArray.R064.newMapped(nextBufferFile("dstorage-")).make(sliceSize);
  }

  static BufferArray createMappedBuffer(File file, long size, Storage.Type type) {
    return bufferFactory(type).newMapped(file).make(size);
  }

  static BufferArray.Factory bufferFactory(Storage.Type type) {
    return switch (type) {
      case DOUBLE -> BufferArray.R064;
      case FLOAT -> BufferArray.R032;
      case INTEGER, KEYED -> BufferArray.Z032;
      case LONG -> BufferArray.Z064;
      case BOOLEAN -> BufferArray.Z008;
    };
  }

  public int getHistogramBinSize() {
    return histogramBinSize;
  }

  public Storage getStorage(Observation observation) {

    if (observation.getId() == Observation.QUERY_ID)
      return getStorage(StorageReads.source(observation, contextScope));
    var ret = this.storage.get(observation.getId());
    if (ret instanceof StorageImpl cached && cached.inheritedRevisionChanged()) {
      // Reconstruct metadata on demand. A scan already in flight keeps its own immutable pages.
      this.storage.remove(observation.getId(), cached);
      ret = null;
    }
    if (sharedUri != null && ret instanceof StorageImpl cached && cached.temporalOwner() != observation
        && cached.temporalOwner() instanceof org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl previous
        && observation instanceof org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl requested
        && !Objects.equals(previous.getStorageRevision(), requested.getStorageRevision()))
      throw new IllegalStateException("Cached storage belongs to a different graph revision for " + observation.getUrn());
    if (ret == null && observation.getId() > 0) {
      ret =
          this.storage.computeIfAbsent(observation.getId(), id -> reconstructStorage(observation));
    }

    if (ret == null) {
      throw new KlabIllegalStateException(
          "cannot create storage: no storage found for "
              + observation
              + " or insufficient information to reconstruct storage");
    }
    return ret;
  }

  private Storage reconstructStorage(Observation observation) {
    var contextualizationData = observation.getContextualizationData();
    if (contextualizationData == null) return null;
    var shardingStrategy = contextualizationData.getNativeShardingStrategy();
    if (shardingStrategy == null) return null;
    var restored = new StorageImpl(observation, shardingStrategy, contextScope, this);
    // The graph, not the presence of an unrelated .dat file, defines existing storage.
    return restored.allShards().isEmpty() ? null : restored;
  }

  @Override
  public void deleteStorage(DigitalTwin.Configuration digitalTwin, ServiceScope serviceScope) {
    close();
    Utils.Files.deleteQuietly(getContextStorageDirectory());
  }

  @Override
  public Storage createStorage(Observation observation) {
    if (observation.isInherited()) throw new IllegalArgumentException("Inherited observations are read-only");
    if (observation.getId() == Observation.QUERY_ID)
      throw new IllegalArgumentException("Detached queries cannot own storage");
    var cd = observation.getContextualizationData();
    if (cd == null || cd.getNativeShardingStrategy() == null) {
      throw new KlabIllegalStateException(
          "Cannot create storage for "
              + observation
              + ": contextualization data or native sharding strategy is not set");
    }
    return this.storage.computeIfAbsent(
        observation.getId(),
        obs -> createShard(observation, cd.getNativeShardingStrategy(), contextScope));
  }

  @Override
  public <T extends Storage.Scanner> T getTemporaryScanner(
      Geometry geometry, Data.FillCurve fillCurve, Class<T> scannerClass) {
    // TODO
    return null;
  }

  /**
   * Finalize a temporary storage by moving it to a permanent ID when the observation is committed
   * to the knowledge graph. MUST be called upon commit. Also sets the observation up for
   * persistence.
   */
  @Override
  public boolean finalizeStorage(long temporaryId, long finalizedId) {
    var storage = this.storage.get(temporaryId);
    if (storage == null) {
      return false;
    }
    this.storage.put(finalizedId, storage);
    this.storage.remove(temporaryId);
    // TODO shard persistence should start here
    return true;
  }

  private Storage createShard(
      Observation observation,
      Data.ShardingStrategy shardingStrategy,
      ServiceContextScope contextScope) {
    // TODO set up a persistable peer object for the shard and expose it into the maintenance thread
    return new StorageImpl(observation, shardingStrategy, contextScope, this);
  }

  @Override
  public void clear() {
    close();
    Utils.Files.deleteQuietly(getContextStorageDirectory());
  }

  /**
   * Return a new unique ID for a buffer. TODO this must survive reboots.
   *
   * @return
   */
  public long nextBufferId() {
    long ret = nextId.incrementAndGet();
    writeConfiguration();
    return ret;
  }

  private void readConfiguration() {
    Properties properties = new Properties();
    try (InputStream input = new FileInputStream(propertyFile)) {
      properties.load(input);
      this.nextId.set(Long.parseLong(properties.getProperty(NEXT_ID_PROPERTY)));
    } catch (Exception e) {
      throw new KlabIOException("cannot read configuration properties");
    }
  }

  private void writeConfiguration() {
    Properties p = new Properties();
    p.setProperty(NEXT_ID_PROPERTY, nextId.get() + "");
    try (var output = new FileOutputStream(propertyFile)) {
      p.store(output, null);
    } catch (Exception e) {
      throw new KlabIOException(e);
    }
  }

  public boolean saveBufferArray(BufferArray array, File file, Storage.Type type) {
    try {
      writeBufferArray(array, file, type);
      return true;
    } catch (Exception e) {
      contextScope.error("Error saving buffer array: " + e.getMessage());
      return false;
    }
  }

  static void writeBufferArray(Access1D<?> array, File file, Storage.Type type) throws IOException {
    try (var fileOutput = new FileOutputStream(file);
        var bufferedOutput = new BufferedOutputStream(fileOutput);
        var output = new DataOutputStream(bufferedOutput)) {
      int elementSize = type.size();
      Math.multiplyExact(array.count(), elementSize);
      writeHeader(output, type, array.count());

      ShardBufferIO.write(array, output, type);
      output.flush();
      fileOutput.getFD().sync();
    }
  }

  private static void writeHeader(DataOutput output, Storage.Type type, long count) throws IOException {
    output.writeInt(STORAGE_MAGIC);
    output.writeInt(STORAGE_VERSION);
    output.writeInt(type.ordinal());
    output.writeInt(type.size());
    output.writeLong(count);
  }

  static void validateHeader(DataInput input, Storage.Type type, long count, long length, File file)
      throws IOException {
    if (input.readInt() != STORAGE_VERSION || input.readInt() != type.ordinal()
        || input.readInt() != type.size() || input.readLong() != count
        || length - STORAGE_HEADER_SIZE != Math.multiplyExact(count, type.size()))
      throw new IOException("Invalid or incompatible shard storage header in " + file);
  }

  protected boolean savePagedBuffer(Access1D<?> data, File destination, Storage.Type type) {
    var buffer = (LocalPages.Buffer) data;
    try {
      pages.flushScratch(buffer);
      try (var raw = new FileOutputStream(destination);
           var output = new DataOutputStream(raw);
           var input = new FileInputStream(buffer.path)) {
        writeHeader(output, type, buffer.count());
        if (input.transferTo(output) != buffer.length) throw new EOFException("Short scratch file");
        raw.getFD().sync();
      }
      return true;
    } catch (IOException | RuntimeException e) {
      contextScope.error("Error persisting " + destination, e);
      return false;
    }
  }

  public boolean loadBufferArray(BufferArray array, File file, Storage.Type type) {
    return loadNativeValues(array, file, type);
  }

  boolean loadWorkingBuffer(LocalPages.Buffer array, File file, Storage.Type type) {
    return loadNativeValues(array, file, type);
  }

  private boolean loadNativeValues(Mutate1D array, File file, Storage.Type type) {
    try {
      readBufferArray(array, file, type);
      return true;
    } catch (Exception e) {
      contextScope.error("Error loading buffer array: " + e.getMessage());
      return false;
    }
  }

  static void readBufferArray(Mutate1D array, File file, Storage.Type type) throws IOException {
    try (var fileInput = new FileInputStream(file);
        var bufferedInput = new BufferedInputStream(fileInput);
        var input = new DataInputStream(bufferedInput)) {
      long expectedPayloadSize = Math.multiplyExact(array.count(), type.size());
      long fileSize = file.length();
      bufferedInput.mark(STORAGE_HEADER_SIZE);
      boolean legacy = fileSize < STORAGE_HEADER_SIZE || input.readInt() != STORAGE_MAGIC;
      if (!legacy) {
        validateHeader(input, type, array.count(), fileSize, file);
      } else {
        // Backward-compatible reader for the original headerless, native-endian format.
        if (fileSize != expectedPayloadSize) {
          throw new IOException("Invalid legacy shard storage length in " + file);
        }
        bufferedInput.reset();
      }

      ShardBufferIO.read(
          array, input, type, legacy ? ByteOrder.nativeOrder() : ByteOrder.BIG_ENDIAN);
    }
  }

  // TODO check that this is executed transparently and only after the obs is finalized
  // TODO also clean up the persisted storage for orphan shards on startup and periodically
  public void persistShard(Storage.Scanner scanner) {
    if (scanner instanceof StorageImpl.BaseScanner baseScanner) {
      final var shard = baseScanner.shard();
      final var storagePath = getContextStorageDirectory();
      storagePath.mkdirs();
      final var outFile = new File(storagePath + File.separator + shard.getUrn() + ".dat");
      final var temporaryFile =
          new File(storagePath, shard.getUrn() + ".dat.tmp-" + UUID.randomUUID());
      var future =
          shardMaintenance.submit(
              () -> {
                if (!(baseScanner.values instanceof BufferArray mapped
                    ? saveBufferArray(mapped, temporaryFile, shard.getNativeType())
                    : savePagedBuffer(baseScanner.values, temporaryFile, shard.getNativeType()))) {
                  Utils.Files.deleteQuietly(temporaryFile);
                  return false;
                }
                try {
                  if (shard.publication() != null) {
                    try {
                      shard.publication().checkActive(contextScope.isInterrupted());
                      shard.acceptReceipt(sharedStore().stage(shard, temporaryFile));
                      return true;
                    } finally { Files.deleteIfExists(temporaryFile.toPath()); }
                  }
                  try {
                    Files.move(
                        temporaryFile.toPath(),
                        outFile.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
                  } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                    Files.move(
                        temporaryFile.toPath(),
                        outFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
                  }
                  return true;
                } catch (IOException e) {
                  Utils.Files.deleteQuietly(temporaryFile);
                  throw new UncheckedIOException("Publishing shard " + shard.getUrn(), e);
                }
              });
      pendingPersistence.put(shard.getUrn(), future);
      if (baseScanner.values instanceof LocalPages.Buffer buffer) buffer.pending = future;
    }
  }

  public boolean sharedWritesEnabled() { return sharedWrites; }
  public long sharedReads() { return shared == null ? 0 : shared.objects.reads.sum(); }
  public long sharedBytesRead() { return shared == null ? 0 : shared.objects.bytesRead.sum(); }
  public void discardSharedInitialization(Observation owner) {
    if (!sharedWrites) return;
    if (storage.get(owner.getId()) instanceof StorageImpl attempt && attempt.temporalOwner() == owner)
      discardSharedAttempt(attempt);
  }

  private void discardSharedAttempt(StorageImpl attempt) {
    var partitions = attempt.unpublishedPartitions();
    if (partitions.isEmpty()) return;
    for (String urn : partitions) {
      var write = pendingPersistence.remove(urn);
      if (write != null) {
        try { write.get(); }
        catch (ExecutionException rolledBack) { /* Failure has already aborted publication. */ }
        catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("Interrupted while discarding staged storage", e);
        }
      }
    }
    storage.values().removeIf(value -> value == attempt);
    attempt.close(null);
  }

  public boolean hasExistingData() {
    var directory = getContextStorageDirectory();
    var files = directory.listFiles((dir, name) -> name.endsWith(".dat"));
    return files != null && files.length > 0;
  }

  public void flushPendingPersistence() {
    while (!pendingPersistence.isEmpty()) {
      var pending = new ArrayList<>(pendingPersistence.entrySet());
      for (var entry : pending) {
        try {
          if (!entry.getValue().get()) {
            throw new KlabIOException("Cannot persist shard " + entry.getKey());
          }
          pendingPersistence.remove(entry.getKey(), entry.getValue());
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new KlabIOException(e);
        } catch (ExecutionException e) {
          throw new KlabIOException(e.getCause());
        }
      }
    }
  }

  private File getContextStorageDirectory() {
    return new File(persistentSpace, contextScope.getId());
  }

  private File readableDirectory(Storage.Shard shard) {
    if (!(shard instanceof ShardImpl descriptor) || descriptor.templateOrigin() == null)
      return getContextStorageDirectory();
    var origin = descriptor.templateOrigin();
    if (!origin.matches("[^/\\\\:]+\\.base-[0-9a-f-]{36}"))
      throw new IllegalArgumentException("Invalid template storage origin");
    return new File(persistentSpace, origin);
  }

  File readableFile(Storage.Shard shard) {
    return new File(readableDirectory(shard), shard.getUrn() + ".dat");
  }

  public File getStorageFile(Storage.Shard shard) {
    if (shard instanceof ShardImpl descriptor && descriptor.templateOrigin() != null)
      throw new IllegalArgumentException("Inherited shards are read-only");
    return new File(getContextStorageDirectory(), shard.getUrn() + ".dat");
  }

  /** Remove only an uncommitted observation's local storage container. */
  public void discardProvisionalStorage(long temporaryId) {
    if (temporaryId >= 0)
      throw new IllegalArgumentException("Cannot discard committed observation storage");
    var discarded = storage.remove(temporaryId);
    if (discarded != null) discarded.close(null);
  }

  /** Take rollback ownership before opening any scanner on a new initialization output. */
  public void ownFreshInitialization(
      Observation observation, org.integratedmodelling.klab.api.digitaltwin.DigitalTwin.Transaction tx) {
    long provisionalId = observation.getId();
    if (provisionalId >= Observation.UNASSIGNED_ID)
      throw new IllegalArgumentException("Atomic initialization requires new observations");
    var target = (StorageImpl) createStorage(observation);
    if (target.temporalOwner() != observation || !target.allShards().isEmpty())
      throw new IllegalStateException("Atomic initialization requires unused output storage");
    var key = new InitializationClaim(observation.getParentId(), observation.getObservable().getUrn());
    if (initializationClaims.putIfAbsent(key, observation) != null) {
      discardProvisionalStorage(provisionalId);
      throw new IllegalStateException("Another initialization owns " + key.observable());
    }
    tx.afterCommit(() -> initializationClaims.remove(key, observation));
    tx.afterRollback(() -> {
      var shards = target.allShards();
      if (sharedWrites) discardSharedAttempt(target);
      storage.remove(provisionalId, target);
      // The graph backend can rekey provisional storage before a failed database commit.
      storage.remove(observation.getId(), target);
      try {
        target.close(null);
      } finally {
        initializationClaims.remove(key, observation);
        for (var shard : shards) {
          try {
            Files.deleteIfExists(getStorageFile(shard).toPath());
          } catch (IOException e) {
            contextScope.error(e);
          }
        }
      }
    });
  }

  private record InitializationClaim(long bearer, String observable) {}

  private final java.util.concurrent.ConcurrentMap<InitializationClaim, Observation> initializationClaims =
      new java.util.concurrent.ConcurrentHashMap<>();

  /** Synchronous immutable-file preparation for a graph-owned temporal revision. */
  void persistTemporalShard(Storage.Shard shard, Access1D<?> data) {
    var destination = getStorageFile(shard).toPath();
    java.nio.file.Path temporary = null;
    try {
      Files.createDirectories(destination.getParent());
      temporary = Files.createTempFile(destination.getParent(), shard.getUrn(), ".pending");
      writeBufferArray(data, temporary.toFile(), shard.getNativeType());
      if (shard instanceof org.integratedmodelling.klab.common.data.impl.ShardImpl descriptor
          && descriptor.publication() != null) {
        descriptor.publication().checkActive(contextScope.isInterrupted());
        descriptor.acceptReceipt(sharedStore().stage(shard, temporary.toFile()));
        return;
      }
      try (var channel =
          java.nio.channels.FileChannel.open(temporary, java.nio.file.StandardOpenOption.WRITE)) {
        channel.force(true);
      }
      try {
        Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE);
      } catch (java.nio.file.AtomicMoveNotSupportedException e) {
        Files.move(temporary, destination);
      }
    } catch (IOException e) {
      throw new org.integratedmodelling.klab.api.exceptions.KlabIOException(e);
    } finally {
      if (temporary != null)
        try {
          Files.deleteIfExists(temporary);
        } catch (IOException e) {
          contextScope.error(e);
        }
    }
  }
}
