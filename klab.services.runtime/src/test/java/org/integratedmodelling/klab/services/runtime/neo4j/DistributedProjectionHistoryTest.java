package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.integratedmodelling.klab.services.runtime.neo4j.ModeledMembershipCommitTest.*;

import com.google.common.cache.CacheBuilder;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.integratedmodelling.common.knowledge.*;
import org.integratedmodelling.common.lang.ServiceInfoImpl;
import org.integratedmodelling.common.runtime.ObserverProvenance;
import org.integratedmodelling.klab.api.configuration.*;
import org.integratedmodelling.klab.api.data.*;
import org.integratedmodelling.klab.api.digitaltwin.*;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.services.*;
import org.integratedmodelling.klab.api.services.reasoner.objects.*;
import org.integratedmodelling.klab.api.services.resources.ValueSourceRevision;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.extension.*;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.runtime.storage.*;
import org.integratedmodelling.klab.services.resolver.MemberQualityParentPlanningFixture;
import org.integratedmodelling.klab.services.runtime.*;
import org.integratedmodelling.klab.services.runtime.RuntimeService;
import org.integratedmodelling.klab.services.runtime.digitaltwin.*;
import org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler.*;
import org.integratedmodelling.klab.services.scopes.*;
import org.integratedmodelling.klab.utilities.Utils;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/**
 * Controlled catalog, discovery and native source. Actual typed mapper, native temporal
 * writes, committed subscriptions, scheduler closure, portable replay and disk history.
 */
public class DistributedProjectionHistoryTest {
  private static final String REGION = "test:Region", STREAM = "test:Stream";
  private static final String MEMBERS = "each " + STREAM, FLOW = "test:StreamGradient";
  private static final Data.ShardingStrategy LAYOUT =
      new Data.ShardingStrategy(Data.FillCurve.D1_LINEAR, 1, 0, 0, Storage.Type.DOUBLE);
  private static final AtomicInteger invocations = new AtomicInteger();

  @BeforeAll static void start() {
    org.integratedmodelling.klab.configuration.ServiceConfiguration.injectInstantiators();
  }

  private static void openGraph(Path directory) {
    var management = new org.neo4j.dbms.api.DatabaseManagementServiceBuilder(directory.resolve("graph"))
        .setConfig(org.neo4j.configuration.GraphDatabaseSettings.pagecache_memory, 32L << 20)
        .setConfig(org.neo4j.configuration.connectors.BoltConnector.enabled, false).build();
    var handle = mock(org.neo4j.harness.Neo4j.class);
    when(handle.defaultDatabaseService()).thenReturn(management.database("neo4j"));
    doAnswer(call -> { management.shutdown(); return null; }).when(handle).close();
    ClassificationPersistenceTest.connect(handle);
  }

  @AfterEach void stop() { ClassificationPersistenceTest.stop(); }

  /** A test model explicitly reads this transition's native values, including staged changes. */
  public static boolean maximum(
      @KlabFunction.Input(name="gradients") MemberQualityCollection collection,
      @KlabFunction.Output(name="self") Storage.DoubleScanner self, ContextScope scope) {
    invocations.incrementAndGet();
    var writes = scope.getCurrentTransaction().getTemporalWrites();
    double max = Double.NEGATIVE_INFINITY;
    for (var entry : collection.getEntries()) {
      var quality = scope.getObservation(entry.getQuality().getId());
      assertEquals(entry.getMember().getId(), quality.getParentId());
      if (writes != null) {
        var current = writes.scan(quality, LAYOUT, Storage.DoubleScanner.class,
            TemporalWriteSet.Access.CURRENT).getFirst();
        assertTrue(current.isValid());
        max = Math.max(max, current.get());
      } else {
        max = Math.max(max, read(quality, scope, Scheduler.Event.initialization()));
      }
    }
    assertEquals(2, collection.getEntries().size());
    while (self.hasNext()) self.add(max);
    return true;
  }

  private static double read(Observation quality, ContextScope scope, Scheduler.Event event) {
    var storage = scope.getDigitalTwin().getStorageManager().getStorage(quality);
    var request = StorageReads.request(quality, event,
        new Data.ShardingStrategy(Data.FillCurve.D1_LINEAR, 1, 0, 0, null), List.of(),
        Storage.DoubleScanner.class, quality.getGeometry());
    try (var values = storage.open(storage.plan(request))) {
      var scanner = values.scanners().getFirst();
      assertTrue(scanner.isValid());
      return scanner.get();
    }
  }

  private static Scheduler.Event interval(long start) {
    return new StorageScan.Slice(Scheduler.Event.Type.TEMPORAL_TRANSITION, "step-" + start,
        start, start + 1000).event();
  }

  @Test void scheduledProjectionRetainsEarlierSlicesAndRestoresOnlyCurrentPlans(@TempDir Path path)
      throws Exception {
    openGraph(path);
    ClassificationPersistenceTest.rows(
        "CREATE (c:Context{id:'a'}),(p:Provenance{id:'a.PROVENANCE'}),(d:Dataflow{id:'a.DATAFLOW'}) "
        + "CREATE (c)-[:HAS_PROVENANCE]->(p),(c)-[:HAS_DATAFLOW]->(d)", Map.of());
    invocations.set(0);
    Keys keys;
    try (var first = new RuntimeFixture(path)) {
      keys = first.seed();
      first.installDiscovery(keys);
      keys = first.initialize(keys);
      first.assertHistory(keys, .4);
      first.transition(keys, 1000, .7);
      first.assertHistory(keys, .4, .7);
      first.transition(keys, 2000, .3);
      first.assertHistory(keys, .4, .7, .4);
    }

    ClassificationPersistenceTest.stop();
    openGraph(path);
    try (var reopened = new RuntimeFixture(path)) {
      reopened.installDiscovery(keys);
      var stored = reopened.scope.getObservation(keys.output());
      assertFalse(reopened.twin.currentValue(stored, stored, reopened.scope),
          "A durable observation must not mint a fresh runtime reuse receipt");
      reopened.assertHistory(keys, .4, .7, .4);
      reopened.transition(keys, 3000, .9);
      reopened.assertHistory(keys, .4, .7, .4, .9);
      reopened.rejectChangedCatalog(keys);
      reopened.assertHistory(keys, .4, .7, .4, .9);
    }
    assertEquals(4, invocations.get(), "Only INIT and the three changed inputs should invoke the mapper");
  }

  private record Keys(long region, long cohort, long first, long second, long a, long b, long output) {}

  private static final class RuntimeFixture implements AutoCloseable {
    final ModeledMembershipCountTest.Graph graph = new ModeledMembershipCountTest.Graph() {
      // The base fixture's in-memory ID counter would restart at 500 and collide with prior assets.
      private long next = (Long) ClassificationPersistenceTest.rows(
          "MATCH (n) RETURN coalesce(max(toIntegerOrNull(n.id)), 499) + 1 AS next", Map.of())
          .getFirst().get("next");
      @Override public long nextKey() { return next++; }
    };
    final RuntimeService runtime = mock(RuntimeService.class, CALLS_REAL_METHODS);
    final Reasoner reasoner = mock(Reasoner.class);
    final ResourcesService resources = mock(ResourcesService.class);
    final DigitalTwinImpl twin = mock(DigitalTwinImpl.class, CALLS_REAL_METHODS);
    final ResolutionCycles cycles;
    final ModeledMembershipCountTest.CapturingScope scope;
    final SchedulerImpl scheduler;
    final StorageManagerImpl storage;
    final Geometry support = GeometryRepository.INSTANCE.sanitize(
        Geometry.create("t0(1){tstart=1000,tend=4000,ttype=PHYSICAL}"));
    final ObservationImpl region = entity(-10, REGION);
    final ObservationImpl first = entity(-11, STREAM);
    final ObservationImpl second = entity(-12, STREAM);
    final ObservationImpl query = entity(Observation.QUERY_ID, MEMBERS);
    final ObservationImpl projected = quality(-14, FLOW);
    final ObservationImpl dependency = quality(-15, FLOW + " of " + MEMBERS);

    RuntimeFixture(Path directory) throws Exception {
      var settings = mock(Settings.class);
      doAnswer(c -> c.getArgument(0, Setting.class).defaultValue).when(settings).get(any(), any());
      doReturn(settings).when(runtime).settings();
      doReturn("runtime").when(runtime).serviceId();
      doReturn(KlabService.Type.RUNTIME).when(runtime).serviceType();
      doReturn(java.net.URI.create("http://localhost:1").toURL()).when(runtime).getUrl();
      var status = mock(KlabService.ServiceStatus.class);
      when(status.isOperational()).thenReturn(true);
      doReturn(status).when(runtime).status();
      when(resources.status()).thenReturn(status);
      when(reasoner.status()).thenReturn(status);
      var user = mock(UserIdentity.class);
      when(user.getUsername()).thenReturn("tester");
      when(user.getId()).thenReturn("tester");
      scope = new ModeledMembershipCountTest.CapturingScope(
          new ServiceSessionScope(new ServiceUserScope(user, runtime)),
          DigitalTwin.Configuration.builder().id("a").name("isolated")
              .persistence(Persistence.EXPLICIT_ACTION).build(), user);
      scope.setId("a");
      scope.addService(reasoner);
      scope.addService(resources);
      scope.addService(runtime);
      graph.bind(scope);
      when(reasoner.beginSemanticCycleResult(anyString(), anyString(), anyString(), any())).thenReturn(
          new SemanticCycleBeginResult(SemanticCycleBeginResult.Status.BOUND,
              new SemanticCycleBinding(SemanticCycleBinding.VERSION, "reasoner", "session", 3, BASE, "lease"), null));
      when(reasoner.bindSemanticCycle(any(), anyString(), anyString(), anyString(), any())).thenReturn(reasoner);
      var caps = mock(Reasoner.Capabilities.class);
      when(reasoner.capabilities(any())).thenReturn(caps);
      when(caps.getServiceId()).thenReturn("reasoner");
      when(caps.getKnowledgeRevision()).thenReturn(3L);
      when(caps.getSemanticSessionId()).thenReturn("session");
      when(caps.getSemanticContentFingerprint()).thenReturn(BASE);
      when(caps.isConsistent()).thenReturn(true);
      when(reasoner.semanticDependencies(any(), any())).thenAnswer(c -> witness(c.getArgument(0)));
      ((ConceptImpl)query.getObservable().asConcept()).setCollective(true);
      when(reasoner.resolveObservable(anyString())).thenAnswer(c ->
          List.of(region, first, projected, dependency, query).stream()
              .map(Observation::getObservable)
              .filter(o -> o.getUrn().equals(c.getArgument(0))).findFirst().orElseThrow());
      when(reasoner.resolveConcept(STREAM)).thenReturn(first.getObservable().asConcept());
      when(reasoner.inherent(projected.getObservable())).thenReturn(first.getObservable().asConcept());
      when(reasoner.directInherent(dependency.getObservable())).thenReturn(query.getObservable().asConcept());
      when(reasoner.baseSubstantialType(any(), any())).thenReturn(first.getObservable().asConcept());
      when(reasoner.is(any(), any())).thenReturn(true);
      when(resources.valueSourceRevision(any())).thenReturn(new ValueSourceRevision(1, "a".repeat(64)));

      cycles = new ResolutionCycles(runtime, "a");
      inject(twin, "knowledgeGraph", graph);
      inject(twin, "commitCache", CacheBuilder.newBuilder().build());
      inject(twin, "resolutionCycles", cycles);
      scope.setDigitalTwin(twin);
      doReturn(scope.getConfiguration()).when(twin).getOptions();
      scheduler = new SchedulerImpl(scope, twin);
      inject(twin, "scheduler", scheduler);
      storage = MembershipStorageFactory.open(scope, directory);
      doReturn(storage).when(twin).getStorageManager();
      MembershipCountInvocation.scalar(runtime);
      var registry = mock(ComponentRegistry.class);
      doReturn(registry).when(runtime).getComponentRegistry();
      var info = new ServiceInfoImpl();
      info.setName("test.explicit.maximum");
      var input = new ServiceInfoImpl.ArgumentImpl();
      input.setName("gradients");
      info.getInputs().add(input);
      var output = new ServiceInfoImpl.ArgumentImpl();
      output.setName("self");
      info.getOutputs().add(output);
      var descriptor = new Extensions.FunctionDescriptor();
      descriptor.staticMethod = true;
      descriptor.serviceInfo = info;
      var implementation = new ComponentRegistry.ServiceImplementation();
      implementation.method = DistributedProjectionHistoryTest.class.getMethod("maximum",
          MemberQualityCollection.class, Storage.DoubleScanner.class, ContextScope.class);
      when(registry.implementation(descriptor)).thenReturn(implementation);
      when(registry.getFunctionDescriptor(any(ServiceCall.class))).thenReturn(List.of(descriptor));
      when(registry.getFunctionDescriptor(any(ServiceCall.class), any())).thenReturn(List.of(descriptor));
      doReturn(0).when(runtime).matchImplementation(any(), any(), any(), any(), any());
      doReturn(LAYOUT).when(runtime).getDefaultShardingStrategy(any(), any());
    }

    private ObservationImpl entity(long id, String urn) {
      var value = observation(id, urn, Contextualization.ACKNOWLEDGEMENT);
      value.setGeometry(support);
      value.setEventTimestamps(List.of(0L));
      return value;
    }

    private ObservationImpl quality(long id, String urn) {
      var value = observation(id, urn, Contextualization.QUANTIFICATION);
      var concept = (ConceptImpl)value.getObservable().asConcept();
      concept.setType(EnumSet.of(SemanticType.QUALITY, SemanticType.OBSERVABLE, SemanticType.RATIO));
      ((ObservableImpl)value.getObservable()).setArtifactType(Artifact.Type.NUMBER);
      ((ObservableImpl)value.getObservable()).setStatedName("gradients");
      value.setGeometry(support);
      var data = new ObservationImpl.ContextualizationDataImpl();
      data.setNativeShardingStrategy(LAYOUT);
      value.setContextualizationData(data);
      return value;
    }

    Keys seed() throws Exception {
      var cohort = new CohortImpl();
      cohort.setId(-16);
      cohort.setObservable(first.getObservable());
      cohort.setGeometry(support);
      var a = quality(-17, FLOW);
      var b = quality(-18, FLOW);
      try (var tx = graph.createTransaction(scope)) {
        tx.store(region);
        tx.store(cohort);
        tx.store(first);
        tx.store(second);
        tx.link(RuntimeAsset.CONTEXT_ASSET, region, GraphModel.Relationship.HAS_CHILD);
        tx.link(RuntimeAsset.CONTEXT_ASSET, cohort, GraphModel.Relationship.HAS_CHILD);
        tx.link(cohort, first, GraphModel.Relationship.HAS_MEMBER);
        tx.link(cohort, second, GraphModel.Relationship.HAS_MEMBER);
        projected.setParentId(region.getId());
        a.setParentId(first.getId());
        b.setParentId(second.getId());
        tx.store(a);
        tx.store(b);
        tx.link(first, a, GraphModel.Relationship.HAS_CHILD);
        tx.link(second, b, GraphModel.Relationship.HAS_CHILD);
      }
      initializeNative(first, a, .2);
      initializeNative(second, b, .4);
      return new Keys(region.getId(), cohort.getId(), first.getId(), second.getId(),
          a.getId(), b.getId(), projected.getId());
    }

    private void initializeNative(Observation member, ObservationImpl value, double number) throws Exception {
      try (var admitted = cycles.admit(scope.within(member), true).get(10, TimeUnit.SECONDS)) {
        var execution = executing(admitted.scope(), value);
        var tx = execution.getCurrentTransaction();
        var store = storage.createStorage(value);
        var event = Scheduler.Event.initialization();
        var cursor = store.scan(event, LAYOUT, Storage.DoubleScanner.class, false).getFirst();
        cursor.add(number);
        store.finalizeRun(cursor);
        store.flush();
        ((StorageImpl)store).sealInitialization(event, tx);
        value.setEventTimestamps(List.of(0L));
        tx.update(value);
        tx.link(execution.getActivity(), value, GraphModel.Relationship.RESOLVED);
        for (var shard : store.getNativeShards(event)) tx.link(value, shard, GraphModel.Relationship.HAS_DATA);
        assertTrue(execution.commit() > 0);
      }
    }

    private ServiceContextScope executing(ServiceContextScope original, Observation target) {
      var execution = original.executing(Activity.of(Activity.Type.SUBMISSION), target);
      ObserverProvenance.recordSelection(execution.getActivity(), original.getObserver());
      return execution;
    }

    void installDiscovery(Keys keys) {
      query.getMetadata().put(Metadata.IM_QUERY_COHORT_ID, keys.cohort());
      query.getMetadata().put(Metadata.IM_QUERY_COVERAGE, 1.0);
      query.getMetadata().put(Metadata.IM_QUERY_GEOMETRY, support.encode());
      MembershipCountInvocation.discovered(runtime, query);
      doAnswer(call -> {
        var local = call.getArgument(1, ContextScope.class);
        return List.of(local.getObservation(keys.first()), local.getObservation(keys.second()));
      }).when(runtime).getMembers(same(query), any());
      doAnswer(call -> {
        var submitted = call.getArgument(0, Observation.class);
        var local = call.getArgument(1, ContextScope.class);
        if (MEMBERS.equals(submitted.getObservable().getUrn()))
          return CompletableFuture.completedFuture(query);
        assertEquals(FLOW, submitted.getObservable().getUrn());
        var member = local.getContextObservation().getId();
        assertTrue(member == keys.first() || member == keys.second());
        return CompletableFuture.completedFuture(
            local.getObservation(member == keys.first() ? keys.a() : keys.b()));
      }).when(runtime).submit(any(), any());
    }

    Keys initialize(Keys keys) throws Exception {
      var container = scope.getObservation(keys.region());
      var planning = mock(ServiceContextScope.class);
      when(planning.getId()).thenReturn("a");
      when(planning.getContextObservation()).thenReturn(container);
      when(planning.getObservation(keys.region())).thenReturn(container);
      when(planning.getService(Reasoner.class)).thenReturn(reasoner);
      when(planning.getService(ResourcesService.class)).thenReturn(resources);
      doReturn(runtime).when(planning).getService(org.integratedmodelling.klab.api.services.RuntimeService.class);
      var plan = MemberQualityParentPlanningFixture.plan(projected, query.getObservable(),
          dependency.getObservable(), planning, reasoner).actuator();
      try (var admitted = cycles.admit(scope.within(container), true).get(10, TimeUnit.SECONDS)) {
        var execution = executing(admitted.scope(), projected);
        execution.getCurrentTransaction().link(execution.getActivity(), projected, GraphModel.Relationship.CREATED);
        execution.getCurrentTransaction().link(container, projected, GraphModel.Relationship.HAS_CHILD);
        var compiled = new CompiledDataflow(runtime, projected, execution);
        if (!compiled.compile(plan)) throw new AssertionError("Compilation", compiled.getCause());
        assertTrue(compiled.store((DigitalTwinImpl.TransactionImpl) execution.getCurrentTransaction()));
        if (!scheduler.submit(projected, execution))
          throw new AssertionError("Projection failed", scope.failures.isEmpty()
              ? MembershipCountInvocation.failure(compiled) : scope.failures.getFirst());
        assertTrue(execution.commit() > 0);
      }
      assertTrue(projected.getId() > 0);
      return new Keys(keys.region(), keys.cohort(), keys.first(), keys.second(), keys.a(), keys.b(),
          projected.getId());
    }

    void transition(Keys keys, long start, double number) throws Exception {
      var event = interval(start);
      var before = invocations.get();
      try (var admitted = cycles.admit(scope.within(scope.getObservation(keys.region())), true)
          .get(10, TimeUnit.SECONDS)) {
        var source = scope.getObservation(keys.a());
        var targets = ComputationalClosure.ordered(source, source.getParentId(),
            LocalTemporalWriteSet.localize(source.getGeometry(), event), graph, admitted.scope());
        assertEquals(List.of(keys.output()), targets.stream().map(Observation::getId).toList());
        var target = targets.getFirst();
        var execution = executing(admitted.scope(), target);
        var writes = new LocalTemporalWriteSet(event, execution);
        var nativeValue = writes.scan(source, LAYOUT, Storage.DoubleScanner.class,
            TemporalWriteSet.Access.WRITE).getFirst();
        nativeValue.add(number);
        var compiled = new CompiledDataflow(runtime, target, execution);
        var executor = compiled.restoreOccurrenceExecutor(saved(target));
        if (!executor.run(LocalTemporalWriteSet.localize(target.getGeometry(), event), event, execution))
          throw new AssertionError("Temporal execution failed", scope.failures.isEmpty()
              ? MembershipCountInvocation.failure(compiled) : scope.failures.getFirst());
        assertEquals(before + 1, invocations.get(), "One native update should trigger one mapper");
        assertTrue(writes.changed(target));
        writes.prepare();
        assertTrue(execution.commit() > 0);
      }
    }

    void rejectChangedCatalog(Keys keys) throws Exception {
      when(resources.valueSourceRevision(any())).thenReturn(new ValueSourceRevision(1, "b".repeat(64)));
      try (var admitted = cycles.admit(scope.within(scope.getObservation(keys.region())), true)
          .get(10, TimeUnit.SECONDS)) {
        var target = scope.getObservation(keys.output());
        assertFalse(twin.currentValue(target, target, admitted.scope()));
        var failure = assertThrows(IllegalStateException.class, () ->
            new CompiledDataflow(runtime, target, admitted.scope()).restoreOccurrenceExecutor(saved(target)));
        assertTrue(failure.getMessage().contains("VALUE_OPERATOR_REPLAN"), failure.getMessage());
      }
    }

    private Actuator saved(Observation target) {
      return Utils.Json.parseObject(target.getMetadata().get(Scheduler.PLAN_METADATA_KEY).toString(),
          Actuator.class);
    }

    void assertHistory(Keys keys, double... values) {
      var target = scope.getObservation(keys.output());
      assertEquals(keys.region(), target.getParentId());
      assertTrue(target.getMetadata().containsKey(DistributedQualityDependencies.INPUTS));
      assertEquals(values[0], read(target, scope, Scheduler.Event.initialization()), 1e-10);
      for (int i = 1; i < values.length; i++)
        assertEquals(values[i], read(target, scope, interval(1000L * i)), 1e-10);
      assertEquals(1, graph.projectionPrerequisites(target, scope).size(),
          "Scheduler only loads the cohort. Member and value edges are notifications");
      var edges = ClassificationPersistenceTest.rows(
          "MATCH ()-[r:AFFECTS]->(:Observation {id:$id}) WHERE r.distributedInput IS NOT NULL "
          + "RETURN count(r) AS n", Map.of("id", target.getId()));
      assertEquals(5L, edges.getFirst().get("n"));
    }

    @Override public void close() {
      scheduler.close();
      storage.close();
    }
  }
}
