package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.*;
import org.integratedmodelling.common.knowledge.*;
import org.integratedmodelling.common.services.ServiceStartupOptions;
import org.integratedmodelling.klab.api.configuration.DataRootBootstrap;
import org.integratedmodelling.klab.api.data.*;
import org.integratedmodelling.klab.api.data.mediation.impl.UnitImpl;
import org.integratedmodelling.klab.api.digitaltwin.*;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.scope.*;
import org.integratedmodelling.klab.api.services.*;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.data.DirectDataBuilder;
import org.integratedmodelling.klab.runtime.storage.*;
import org.integratedmodelling.klab.services.base.BaseService;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

/** Integration boundary between the Runtime and a separately packaged geospatial component. */
@EnabledIfSystemProperty(named = "klab.geospatial.archive", matches = ".+")
class GeospatialWritebackIT {
  @TempDir static Path directory;
  @BeforeAll static void start() {
    DataRootBootstrap.PROCESS.prepare(System.getProperties(), directory.resolve("klab"));
    ServiceConfiguration.injectInstantiators();
    ClassificationPersistenceTest.start();
  }
  @AfterAll static void stop() { ClassificationPersistenceTest.stop(); }

  private static final Data.ShardingStrategy layout =
      new Data.ShardingStrategy(Data.FillCurve.D2_XY, 1, 0, 0, Storage.Type.DOUBLE);

  private static ObservationImpl quality(long id, String label) {
    var concept = new ConceptImpl();
    concept.setName(label); concept.setUrn("geography:" + label);
    concept.getType().addAll(EnumSet.of(SemanticType.QUALITY, SemanticType.QUANTIFIABLE));
    var observable = (ObservableImpl) ObservableImpl.promote(concept, null);
    observable.setArtifactType(Artifact.Type.NUMBER);
    observable.setUnit(new UnitImpl("m"));
    var observation = new ObservationImpl();
    observation.setObservable(observable); observation.setId(id); observation.setUrn("hm-fixture." + id);
    observation.setName(label);
    observation.setResolvedCoverage(1);
    observation.setGeometry(Geometry.create("S2(9,9){proj=EPSG:32632,bbox=[500000 500090 4500000 4500090]}"));
    var data = new ObservationImpl.ContextualizationDataImpl();
    data.setNativeShardingStrategy(layout);
    observation.setContextualizationData(data);
    return observation;
  }

  private static void seed(Storage storage, boolean terrain) {
    var writer = storage.scan(Scheduler.Event.initialization(), layout, Storage.DoubleScanner.class, false).getFirst();
    long[] xy = new long[2];
    while (writer.hasNext()) {
      writer.spatialCoordinates(xy);
      writer.add(!terrain ? 0 : xy[0] == 4 && xy[1] == 4 ? 50 : 150 - 3 * xy[0] - xy[1]);
    }
    storage.finalizeRun(writer);
  }

  private static double center(Observation target, ContextScope scope) {
    try (var read = StorageReads.open(target, scope, null, Data.FillCurve.D2_XY, Storage.DoubleScanner.class)) {
      var scanner = read.scanners().getFirst();
      var xy = new long[2];
      while (scanner.hasNext()) {
        scanner.spatialCoordinates(xy);
        double value = scanner.get();
        if (xy[0] == 4 && xy[1] == 4) return value;
      }
    }
    throw new AssertionError("Missing centre cell");
  }

  private static Scheduler.Event change(String id) {
    return new Scheduler.Event() {
      public boolean hasTime() { return false; }
      public Time getTime() { return null; }
      public Type getType() { return Type.INPUT_CHANGE; }
      public String toKey() { return id; }
      public Observation getEvent() { return null; }
    };
  }

  @Test void packagedContextualizerCommitsLineageAndRollsBackCancelledWrites() throws Exception {
    String twinId = "hm-fixture";
    ClassificationPersistenceTest.rows("""
        CREATE (c:Context {id:$id}),(p:Provenance {id:$id+'.PROVENANCE'}),(c)-[:HAS_PROVENANCE]->(p),
        (s:Observation {id:41, urn:'hm-fixture.41', ownerContextId:$id}),
        (t:Observation {id:42, urn:'hm-fixture.42', ownerContextId:$id}),
        (c)-[:HAS_CHILD]->(s),(c)-[:HAS_CHILD]->(t)
        """, Map.of("id",twinId));
    var graph = new ModeledCessationPersistenceTest.Graph(twinId) {
      public KnowledgeGraph contextualize(DigitalTwin.Configuration configuration, UserScope user) { return this; }
    };
    var host = mock(BaseService.class, withSettings().extraInterfaces(RuntimeService.class).defaultAnswer(RETURNS_DEEP_STUBS));
    var options = mock(ServiceStartupOptions.class);
    when(options.getDataDir()).thenReturn(directory.toFile());
    when(options.getServiceType()).thenReturn(KlabService.Type.RUNTIME);
    when(host.startupOptions()).thenReturn(options);
    when(host.serviceType()).thenReturn(KlabService.Type.RUNTIME);
    when(host.serviceId()).thenReturn("fixture-runtime");
    when(host.capabilities(host.serviceScope()).getServiceId()).thenReturn("fixture-runtime");
    when(host.capabilities(host.serviceScope()).getType()).thenReturn(KlabService.Type.RUNTIME);
    var scope = mock(ServiceContextScope.class, RETURNS_DEEP_STUBS);
    when(scope.getId()).thenReturn(twinId);
    when(scope.getUser().getUsername()).thenReturn("hydrologist");
    when(scope.getConfiguration()).thenReturn(DigitalTwin.Configuration.builder().id(twinId)
        .name(twinId).owner("hydrologist").persistence(Persistence.EXPLICIT_ACTION).build());
    when(scope.getConsequenceCause()).thenReturn(null);
    when(scope.getObserver()).thenReturn(null);
    when(scope.getResolutionCycle()).thenReturn(null);
    var active = new AtomicReference<DigitalTwin.Transaction>();
    when(scope.getCurrentTransaction()).thenAnswer(call -> active.get());
    doAnswer(call -> { active.set(call.getArgument(0)); return null; }).when(scope).registerTransaction(any());
    doAnswer(call -> { active.compareAndSet(call.getArgument(0), null); return null; }).when(scope).unregisterTransaction(any());
    var errors = new ArrayList<Object>();
    doAnswer(call -> { errors.addAll(Arrays.asList(call.getArguments())); return null; }).when(scope).error(any(Object[].class));
    var registry = ComponentRegistry.ownedBootstrap(host, options, directory.resolve("registry"));
    var twin = new DigitalTwinImpl((RuntimeService)host, scope, twinId, scope, graph, false);
    when(scope.getDigitalTwin()).thenReturn(twin);
    try {
      var archive = registry.installComponent(Path.of(System.getProperty("klab.geospatial.archive")).toFile(), null);
      assertNotNull(archive.getFirst(), archive.getSecond().getNotifications()::toString);
      var descriptor = registry.getFunctionDescriptor("hm.geomorphology.pitfill", Version.ANY_VERSION).getFirst();
      var function = registry.implementation(descriptor).method;
      var source = quality(41, "Elevation"); var target = quality(42, "FilledElevation");
      var selection = quality(Observation.QUERY_ID, "Elevation");
      selection.getMetadata().put(Metadata.IM_QUERY_SOURCE_IDS, List.of(source.getId()));
      when(scope.getObservation(41)).thenReturn(source);
      when(scope.getObservation(42)).thenReturn(target);
      seed(twin.getStorageManager().createStorage(source), true);
      seed(twin.getStorageManager().createStorage(target), false);
      assertEquals(50, center(source, scope));
      assertEquals(0, center(target, scope));
      String sourceRevision;
      try (var read = StorageReads.open(source, scope, null, Data.FillCurve.D2_XY, Storage.DoubleScanner.class)) {
        sourceRevision = read.description().sourceRevision();
      }
      long committed = -1;
      for (boolean abort : List.of(true, false)) {
        var activity = Activity.of(Activity.Type.QUANTIFICATION);
        var tx = twin.new TransactionImpl(activity, scope, RuntimeAsset.PROVENANCE_ASSET, target);
        var event = change(abort ? "rollback" : "commit");
        var writes = new LocalTemporalWriteSet(event, scope);
        var writer = writes.scan(target, layout, Storage.DoubleScanner.class, TemporalWriteSet.Access.WRITE).getFirst();
        var output = new DirectDataBuilder("pitfill", null, target, scope, null, true);
        if (abort) {
          var stagedCells = new AtomicInteger();
          var countedWriter = mock(Storage.DoubleScanner.class, org.mockito.AdditionalAnswers.delegatesTo(writer));
          doAnswer(call -> {
            writer.add(call.getArgument(0, Double.class));
            stagedCells.incrementAndGet();
            return null;
          }).when(countedWriter).add(anyDouble());
          when(scope.isInterrupted()).thenAnswer(call -> stagedCells.get() >= 45);
          var failure = assertThrows(java.lang.reflect.InvocationTargetException.class,
              () -> function.invoke(null, selection, countedWriter, target, output, scope, event));
          if (!(failure.getCause() instanceof CancellationException)) {
            throw new AssertionError("Expected cancellation during staged output", failure.getCause());
          }
          assertEquals(45, stagedCells.get());
          tx.fail(failure.getCause());
          when(scope.isInterrupted()).thenReturn(false);
          assertEquals(0, center(target, scope));
          assertEquals(0L, ClassificationPersistenceTest.rows("MATCH (a:Activity) RETURN count(a) AS n",
              Map.of()).getFirst().get("n"));
        } else {
          function.invoke(null, selection, writer, target, output, scope, event);
          activity.getMetadata().put(Metadata.IM_CONTEXTUALIZER_METADATA, output.getActivityMetadata());
          tx.link(source, target, GraphModel.Relationship.AFFECTS);
          writes.prepare();
          committed = tx.commit();
          assertTrue(committed > 0, errors::toString);
        }
      }
      assertTrue(center(target, scope) > 50);
      assertEquals(50, center(source, scope));
      var evidence = ClassificationPersistenceTest.rows("""
          MATCH (:Context {id:$id})-[:HAS_PROVENANCE]->()-[:HAS_CHILD]->(a:Activity)-[:CREATED]->(t:Observation {id:42}),
              (:Observation {id:41})-[:AFFECTS]->(t) RETURN a[$field] AS metadata
          """, Map.of("id", twinId, "field", GraphModel.Fields.METADATA));
      assertEquals(1, evidence.size());
      var metadata = org.integratedmodelling.klab.utilities.Utils.Json.parseObject(
          (String) evidence.getFirst().get("metadata"), Map.class);
      var lineage = assertInstanceOf(Map.class, metadata.get(Metadata.IM_CONTEXTUALIZER_METADATA));
      assertEquals("OmsPitfiller", lineage.get("hm:module"));
      assertEquals("0.11.3", lineage.get("hm:version"));
      assertEquals("m", lineage.get("hm:unit"));
      assertEquals(List.of(source.getUrn()), lineage.get("hm:sources"));
      assertEquals(List.of(sourceRevision), lineage.get("hm:source-revisions"));
    } finally { twin.shutdown(); registry.closeOwnedBootstrap(); }
  }
}
