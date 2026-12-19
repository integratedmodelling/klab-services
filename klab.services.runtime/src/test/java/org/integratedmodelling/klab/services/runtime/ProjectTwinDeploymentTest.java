package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.integratedmodelling.common.services.ServiceStartupOptions;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.ContextEvent;
import org.integratedmodelling.klab.api.services.runtime.Message;
import org.integratedmodelling.common.authentication.scope.AMQPChannel;
import org.integratedmodelling.klab.api.identities.Federation;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimSymbolDefinitionImpl;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationBuilderImpl;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.geometry.impl.GeometryImpl;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.ServiceScope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment;
import org.integratedmodelling.klab.api.settings.DigitalTwinDefinition;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.services.runtime.neo4j.EmbeddedBindingGraph;
import org.integratedmodelling.klab.services.runtime.neo4j.ObservationBindingStore;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.neo4j.configuration.GraphDatabaseSettings;
import org.neo4j.configuration.connectors.BoltConnector;
import org.neo4j.dbms.api.DatabaseManagementServiceBuilder;
import org.neo4j.graphdb.GraphDatabaseService;

class ProjectTwinDeploymentTest {
  @TempDir Path temp;

  @Test
  void observerMapSeparatesFootprintsAndKeepsTheBoundedCadence() {
    ServiceConfiguration.injectInstantiators();
    var scope = mock(ContextScope.class);
    var reasoner = reasoner();
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    var extent = Map.of("space", Map.of("shape", "EPSG:4326 POINT (4 5)"),
        "time", Map.of("year", 2024, "step", "1.day", "realtime", true));
    var symbol = definition("observer", "station", 1, Map.of(
        "semantics", "binding:Person", "geometry", extent,
        "occupied", Map.of("space", Map.of("shape", "EPSG:4326 POINT (1 2)"))));
    var station = new Observation.NaiveBuilder(symbol, scope).make();
    assertFalse(station.isEmpty(), () -> station.getNotifications().toString());
    assertTrue(station.getGeometry().encode().contains("POINT (1 2)"));
    assertNull(station.getGeometry().dimension(Geometry.Dimension.Type.TIME));
    assertFalse(station.getMetadata().containsKey("occupied"));
    var perceived = station.geometry(Observation.GeometryRelationship.PERCEIVES);
    assertTrue(perceived.encode().contains("POINT (4 5)"));
    assertEquals(ObservationBuilderImpl.declaredGeometry(symbol).encode(), perceived.encode());
    var parameters = Geometry.create(perceived.encode()).dimension(Geometry.Dimension.Type.TIME).getParameters();
    assertEquals("true", parameters.get(GeometryImpl.PARAMETER_TIME_REALTIME).toString());
    assertEquals("day", parameters.get(GeometryImpl.PARAMETER_TIME_SCOPE_UNIT));

    var values = Map.of("semantics", "binding:Person", "time", Map.of("year", 2024));
    var unlocated = new Observation.NaiveBuilder(definition("observer", "station", 1, values), scope).make();
    assertSame(Geometry.UNIVERSAL, unlocated.getGeometry());
    var ordinary = new Observation.NaiveBuilder(definition("observation", "person", 1, values), scope).make();
    assertEquals(unlocated.geometry(Observation.GeometryRelationship.PERCEIVES).encode(),
        ordinary.getGeometry().encode());
    assertNull(ordinary.geometry(Observation.GeometryRelationship.PERCEIVES));
    verify(reasoner, times(3)).resolveObservable("binding:Person");
  }

  @Test
  void implicitEndUsesCurrentTimeOnlyForObservedRealtime() {
    ServiceConfiguration.injectInstantiators();
    var scope = mock(ContextScope.class);
    var reasoner = reasoner();
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    long before = System.currentTimeMillis();
    var time = Map.of("start", before - 86400000L, "step", "1.hour", "realtime", true);
    var symbol = definition("observer", "station", 1, Map.of(
        "semantics", "binding:Person", "geometry", Map.of("time", time)));
    assertTrue(ObservationBuilderImpl.endsAtDeployment(symbol));
    var station = new Observation.NaiveBuilder(symbol, scope).make();
    var perceived = station.geometry(Observation.GeometryRelationship.PERCEIVES);
    long end = endOf(perceived);
    assertTrue(perceived.dimension(Geometry.Dimension.Type.TIME).getParameters()
        .containsKey(GeometryImpl.PARAMETER_TIME_END_AT_LAUNCH));
    assertTrue(end >= before && end <= System.currentTimeMillis());
    assertFalse(time.containsKey("end"));
    var bounded = definition("observer", "station", 1, Map.of("time",
        Map.of("start", before - 86400000L, "end", before - 1, "step", "1.hour", "realtime", true)));
    assertFalse(ObservationBuilderImpl.endsAtDeployment(bounded));
    assertFalse(ObservationBuilderImpl.declaredGeometry(bounded).dimension(Geometry.Dimension.Type.TIME)
        .getParameters().containsKey(GeometryImpl.PARAMETER_TIME_END_AT_LAUNCH));
    assertEquals(before - 1, endOf(ObservationBuilderImpl.declaredGeometry(bounded)));
  }

  private static long endOf(Geometry geometry) {
    return geometry.dimension(Geometry.Dimension.Type.TIME).getParameters()
        .get(GeometryImpl.PARAMETER_TIME_END, Long.class);
  }

  @Test
  void previewRejectsInvalidObserverClockAndOccupancy() {
    ServiceConfiguration.injectInstantiators();
    for (var values : List.of(Map.of("occupied", "here"), Map.of("occupied", Map.of()),
        Map.of("time", Map.of("year", 2024, "realtime", true)),
        Map.of("time", Map.of("step", "1.day", "realtime", true)),
        Map.of("time", Map.of("start", 2024, "realtime", true)),
        Map.of("time", Map.of("start", System.currentTimeMillis() + 86400000L,
            "step", "1.day", "realtime", true)),
        Map.of("time", Map.of("start", 2024, "end", "now", "step", "1.day", "realtime", true)),
        Map.of("time", Map.of("step", "0.day", "year", 2024, "realtime", true)),
        Map.of("time", Map.of("year", 2024, "realtime", "true")),
        Map.of("occupied", Map.of("time", Map.of("year", 2024, "realtime", true))))) {
      assertThrows(KlabIllegalArgumentException.class,
          () -> ObservationBuilderImpl.declaredGeometry(definition("observer", "station", 1, values)));
    }
  }

  @Test
  void dependencyPreviewResolvesTheOrderedClosureAndRejectsChangedRevisionsAndCycles() {
    var definition = new DigitalTwinDefinition("Master", null, null, null, null, null, null,
        List.of("project:example.left", "example.right"));
    var master = new TwinDeployment.LocalSource("example.master", "master-revision", definition, null);
    var supplier = supplier(master);
    var left = dependency("example.left", List.of("example.common"));
    var right = dependency("example.right", List.of("example.common"));
    var common = dependency("example.common", List.of());
    when(supplier.twinSource(any(), any())).thenAnswer(call -> {
      TwinDeployment.SourceRequest request = call.getArgument(0);
      assertTrue(request.dependency());
      var source = Map.of(left.project(), left, right.project(), right, common.project(), common).get(request.folder());
      return source == null || !request.revisionOnly() ? source
          : new TwinDeployment.LocalSource(source.project(), "changed", null, null, source.retained());
    });
    var user = mock(org.integratedmodelling.klab.services.scopes.ServiceUserScope.class);
    when(user.getServices(ResourcesService.class)).thenReturn(List.of(supplier));
    var identity = new org.integratedmodelling.common.authentication.UserIdentityImpl();
    identity.setUsername("alice");
    when(user.getUser()).thenReturn(identity);
    var deployments = new ProjectTwinDeployments(mock(RuntimeService.class), temp);

    var preview = deployments.prepare(new TwinDeployment.Prepare("folder"), user);
    assertEquals(List.of(left.project(), common.project(), right.project()),
        preview.dependencies().stream().map(TwinDeployment.Dependency::project).toList());
    verify(supplier, times(3)).twinSource(any(), any());
    assertTrue(assertThrows(IllegalArgumentException.class, () -> deployments.confirm(
        new TwinDeployment.Confirm(preview.id(), "changed", new double[] {1, 2, 3, 4}), user))
        .getMessage().contains(left.project()));
    verify(supplier, times(1)).twinSource(argThat(request -> request.revisionOnly()), any());

    clearInvocations(supplier);
    var skipped = deployments.prepare(new TwinDeployment.Prepare("folder", null, null, List.of()), user);
    assertTrue(skipped.dependencies().isEmpty());
    verify(supplier, never()).twinSource(any(), any());
    assertThrows(IllegalArgumentException.class, () -> deployments.prepare(
        new TwinDeployment.Prepare("folder", null, null, List.of(master.project())), user));
    verify(supplier, never()).twinSource(any(), any());
  }

  private static TwinDeployment.LocalSource dependency(String project, List<String> parents) {
    var definition = new DigitalTwinDefinition(project, null, null, null, null, null, null, parents);
    return new TwinDeployment.LocalSource(project, "revision", definition, null,
        new TwinDeployment.Revision("archive", null));
  }

  @Test
  void inheritedElevationDrivesPrivateCalculationsAcrossRestart() throws Exception {
    var plugin = Path.of(System.getProperty("klab.test.spatial.plugins",
        "../support/klab.support.graphdb/plugins")).toAbsolutePath().normalize();
    org.junit.jupiter.api.Assumptions.assumeTrue(Files.isDirectory(plugin), "Neo4j Spatial fixture");
    runPhase(plugin,"elevation");
    runPhase(plugin,"elevation-reopen");
  }

  @Test
  void runsOrderedStepsOnceAndRestoresTheirTwinFromDisk() throws Exception {
    var plugin = Path.of(System.getProperty("klab.test.spatial.plugins",
        "../support/klab.support.graphdb/plugins")).toAbsolutePath().normalize();
    org.junit.jupiter.api.Assumptions.assumeTrue(Files.isDirectory(plugin), "Neo4j Spatial fixture");
    runPhase(plugin, "seed");
    runPhase(plugin, "reopen");
    if (Boolean.getBoolean("klab.test.template.load")) runPhase(plugin, "load");
  }

  private void runPhase(Path plugin, String phase) throws Exception {
    var cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
    var mockito = Path.of(org.mockito.Mockito.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    var args = temp.resolve(phase + ".args");
    Files.write(args, List.of("-XX:TieredStopAtLevel=1", "-XX:ActiveProcessorCount=4",
        quote("-javaagent:" + mockito),
        "-Dklab.test.template.revisionDelayMillis=" + Integer.getInteger("klab.test.template.revisionDelayMillis", 0),
        "-Dklab.test.template.amqpPort=" + Integer.getInteger("klab.test.template.amqpPort", 0),
        quote("-Dklab.data.directory=" + temp.resolve("service")), "-cp", quote(cp),
        ProjectTwinDeploymentTest.class.getName(), quote(temp.toString()), quote(plugin.toString()), phase));
    var output = temp.resolve(phase + ".log");
    var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
        "@" + args).redirectErrorStream(true).redirectOutput(output.toFile()).start();
    if (!process.waitFor(180, TimeUnit.SECONDS)) {
      process.destroyForcibly();
      process.waitFor(10, TimeUnit.SECONDS);
      fail(phase + " timed out\n" + Files.readString(output));
    }
    assertEquals(0, process.exitValue(), Files.readString(output));
    System.out.print(Files.readString(output));
  }

  private static String quote(String argument) {
    return "\"" + argument.replace('\\', '/') + "\"";
  }

  public static void main(String[] args) throws Exception {
    ServiceConfiguration.injectInstantiators();
    var fixture = new ProjectTwinDeploymentTest();
    fixture.temp = Path.of(args[0]);
    var debug = org.integratedmodelling.klab.api.utils.Utils.DebugFile.class.getDeclaredField("_debug");
    debug.setAccessible(true);
    debug.set(null, new org.integratedmodelling.klab.api.utils.Utils.DebugFile(
        fixture.temp.resolve("debug.txt").toString(), true));
    try {
      fixture.exercise(Path.of(args[1]), args[2]);
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
    System.exit(0);
  }

  private record Receipt(TwinDeployment.Status status, TwinDeployment.Confirm confirmation, long initialEnd) {}

  private record Sandbox(String template, String first, String second, String parent, long observer,
                         long privateId, long laterId, TwinDeployment.Launch launch) {}

  private static KimNamespaceImpl namespace(boolean realtime) {
    var namespace = new KimNamespaceImpl();
    namespace.setUrn("water.basin");
    namespace.setProjectName("example.water.basin");
    var observer = realtime
        ? Map.of("semantics", "binding:Person", "occupied", Map.of("time", Map.of("year", 1999)),
            "time", Map.of("start", 2024, "step", "1.day", "realtime", true))
        : Map.of("semantics", "binding:Person", "time", Map.of("year", 2024));
    namespace.setStatements(List.of(
        definition("observation", "later", 3, Map.of("semantics", "binding:Reading")),
        definition("observer", "observer", -20, observer),
        definition("observation", "earlier", 1, Map.of("semantics", "binding:Reading")),
        definition("grid", "grid", 99, Map.of("anchor", "POINT (1 2)", "span", "50.m"))));
    return namespace;
  }

  private void exercise(Path plugin, String phase) throws Exception {
    var folder = Files.createDirectories(temp.resolve("example.water.basin")).toString();
    var namespace = namespace("seed".equals(phase));
    var source = new TwinDeployment.LocalSource("example.water.basin", "fixture-revision",
        new DigitalTwinDefinition("Basin", null, null, null, null, null), namespace);
    var mapper = org.integratedmodelling.common.data.jackson.JacksonConfiguration.newObjectMapper();
    var receiptFile = temp.resolve("receipt.json").toFile();
    var startup = ServiceStartupOptions.defaultOptions(KlabService.Type.RUNTIME);
    startup.setDataDir(temp.resolve("service").toFile());
    Files.createDirectories(startup.getDataDir().toPath());
    var database = database(plugin);
    try {
      var runtime = new FixtureRuntime(startup, database.database("neo4j"));
      var supplier = supplier(source);
      var user = ObservationBindingRestartIT.user("local", "alice", runtime, supplier,
          phase.startsWith("elevation") ? ElevationPropagation.configure(reasoner()) : reasoner());
      var deployments = runtime.projectTwinDeployments();
      var dependency = dependency("example.shared", List.of());
      when(supplier.twinSource(argThat(request -> request != null && request.dependency()), any()))
          .thenReturn(dependency);
      if (phase.startsWith("elevation")) {
        var visitor = ObservationBindingRestartIT.user("local","bob",runtime,supplier,ElevationPropagation.configure(reasoner()));
        var receipt = temp.resolve("elevation.json").toFile();
        if ("elevation-reopen".equals(phase)) {
          deployments.recover();
          var saved = mapper.readValue(receipt,ElevationPropagation.Receipt.class);
          var reopened = (ServiceContextScope)runtime.connectContext(
              runtime.getConfiguration(saved.child(),visitor),visitor);
          var parent = (ServiceContextScope)runtime.connectContext(
              runtime.getConfiguration(saved.parent(),user),user);
          ElevationPropagation.recover(saved,parent,reopened);
        } else {
          var live = new TwinDeployment.LocalSource(source.project(),source.revision(),
              new DigitalTwinDefinition("Terrain",null,null,null,null,
                  new DigitalTwinDefinition.Template(60,List.of("bob"),List.of(),true)),namespace);
          when(supplier.localTwinSource(any(),eq(false),any())).thenReturn(live);
          when(supplier.retrieveProjectManifest(eq(source.project()),any())).thenReturn(
              mock(org.integratedmodelling.klab.api.knowledge.organization.Project.Manifest.class));
          when(supplier.twinSource(any(),any())).thenReturn(
              new TwinDeployment.LocalSource(source.project(),source.revision(),null,null));
          var prepared = deployments.prepare(new TwinDeployment.Prepare(folder),user);
          var template = await(deployments,deployments.confirm(
              new TwinDeployment.Confirm(prepared.id(),"terrain",new double[]{1,2,3,4}),user).id(),user);
          assertEquals(TwinDeployment.State.READY,template.state(),template.error());
          var launched = await(deployments,deployments.launch(template.id(),
              new TwinDeployment.Launch(java.util.UUID.randomUUID().toString(),null),visitor).id(),visitor);
          assertEquals(TwinDeployment.State.READY,launched.state(),launched.error());
          var id=launched.url().substring(launched.url().lastIndexOf('/')+1);
          var child=runtime.getScopeManager().getScope(id,ServiceContextScope.class);
          var parent=runtime.getScopeManager().getScope(child.getConfiguration().getTemplateParentId(),ServiceContextScope.class);
          mapper.writeValue(receipt,ElevationPropagation.seed(parent,child));
        }
        return;
      }
      if ("load".equals(phase)) {
        compareLaunches(database.database("neo4j"), runtime, supplier, user, folder, source);
        return;
      }
      if ("reopen".equals(phase)) {
        var receipt = mapper.readValue(receiptFile, Receipt.class);
        reopen(database.database("neo4j"), runtime, supplier, user, receipt);
        var sandbox = mapper.readValue(temp.resolve("sandbox.json").toFile(), Sandbox.class);
        reopenSandbox(runtime, supplier, sandbox);
        return;
      }
      var preview = deployments.prepare(new TwinDeployment.Prepare(folder, null, null,
          List.of(dependency.project())), user);
      assertTrue(preview.needsExtent());
      var confirmation = new TwinDeployment.Confirm(preview.id(), "retry-key", new double[] {1, 2, 3, 4});
      FixtureGraph.failNextLayer = true;
      long previewEnd = endOf(Geometry.create(preview.geometry()));
      assertTrue(previewEnd <= System.currentTimeMillis());
      Thread.sleep(20); // Simulate the pause for choosing map bounds.
      long confirmed = System.currentTimeMillis();
      var submitted = deployments.confirm(confirmation, user);
      assertEquals(submitted.id(), deployments.confirm(confirmation, user).id());
      var ready = await(deployments, submitted.id(), user);
      assertEquals(TwinDeployment.State.READY, ready.state(), ready.error());
      assertFalse(FixtureGraph.failNextLayer);
      assertEquals(List.of("water.basin:grid", "water.basin:observer",
          "water.basin:earlier", "water.basin:later"), ready.completed());
      assertEquals(List.of("water.basin:observer", "water.basin:earlier", "water.basin:later"), runtime.submitted);
      long initialEnd = runtime.initialEnds.getFirst();
      assertTrue(initialEnd > previewEnd && initialEnd >= confirmed && initialEnd <= System.currentTimeMillis());
      assertEquals(List.of(initialEnd, initialEnd, initialEnd), runtime.initialEnds);
      verify(supplier).localTwinSource(eq(folder), eq(false), any());
      verify(supplier).localTwinSource(eq(folder), eq(true), any());
      verify(supplier, times(2)).twinSource(argThat(request -> request.dependency()), any());
      var id = ready.url().substring(ready.url().lastIndexOf('/') + 1);
      var twin = runtime.getScopeManager().getScope(id, ServiceContextScope.class);
      assertClockStarted(twin);
      assertEquals("water.basin:grid", twin.getConfiguration().getGridAlignment().definitionUrn());
      assertEquals(List.of(source.project(), dependency.project()), twin.forRequest(user).getConstraints(
          ResolutionConstraint.Type.DeploymentProject, String.class));
      ((DigitalTwinImpl) twin.getDigitalTwin()).shutdown();
      mapper.writeValue(receiptFile, new Receipt(ready, confirmation, initialEnd));
      var journal = org.integratedmodelling.klab.services.base.BaseService
          .getConfigurationSubdirectory(startup, "twin-deployments").toPath().resolve(ready.id() + ".json");
      var published = mapper.readValue(journal.toFile(), ProjectTwinDeployments.Journal.class);
      mapper.writeValue(journal.toFile(), new ProjectTwinDeployments.Journal(
          published.owner(), published.plan(), published.twin(),
          new TwinDeployment.Status(ready.id(), TwinDeployment.State.INITIALIZING, ready.completed(), null, null)));

      runtime.failAt = "water.basin:later";
      var failed = await(deployments, deployments.confirm(
          new TwinDeployment.Confirm(preview.id(), "failed-initialization", confirmation.bounds()), user).id(), user);
      assertEquals(TwinDeployment.State.FAILED, failed.state(), failed.error());
      assertTrue(failed.error().contains("water.basin:later"), failed.error());
      assertEquals(1, runtime.getMainKnowledgeGraph().getDashboardTwins(null, user).size());
      long remaining = database.database("neo4j").executeTransactionally(
          "MATCH (c:Context) WHERE c.deploymentPending = true RETURN count(c) AS total",
          Map.of(), result -> (Long) result.next().get("total"));
      assertEquals(0L, remaining);
      System.out.printf("Supplier response bytes, full source %d, revision %d%n",
          mapper.writeValueAsBytes(source).length,
          mapper.writeValueAsBytes(new TwinDeployment.LocalSource(source.project(), source.revision(), null, null)).length);
      runtime.failAt = null;
      runtime.submitted.clear();
      var sandbox = hierarchy(runtime, supplier, user, folder, source);
      mapper.writeValue(temp.resolve("sandbox.json").toFile(), sandbox);
    } finally {
      database.shutdown();
    }
  }

  /** Optional, matched workload. Include authentication, allocation, initialization and polling.
   * Supplier and Reasoner are fixture services. Graph, transactions and launch jobs are real. */
  private static void compareLaunches(GraphDatabaseService database, FixtureRuntime runtime,
      ResourcesService supplier, org.integratedmodelling.klab.services.scopes.ServiceUserScope publisher,
      String folder, TwinDeployment.LocalSource original) throws Exception {
    var deployments = runtime.projectTwinDeployments();
    var revision = new TwinDeployment.LocalSource(original.project(), original.revision(), null, null);
    int delay = Integer.getInteger("klab.test.template.revisionDelayMillis", 0);
    var checking = new AtomicInteger();
    var peak = new AtomicInteger();
    when(supplier.twinSource(any(), any())).thenAnswer(call -> {
      peak.accumulateAndGet(checking.incrementAndGet(), Math::max);
      try {
        if (delay > 0) Thread.sleep(delay);
        return revision;
      } finally {
        checking.decrementAndGet();
      }
    });
    var templates = new java.util.LinkedHashMap<Boolean, String>();
    var bounds = new double[] {1, 2, 3, 4};
    for (boolean shared : List.of(false, true)) {
      var definition = new DigitalTwinDefinition("Basin", null, null, null, null,
          new DigitalTwinDefinition.Template(60, List.of(), List.of(), shared));
      when(supplier.localTwinSource(any(), eq(false), any())).thenReturn(
          new TwinDeployment.LocalSource(original.project(), original.revision(), definition, original.root()));
      var preview = deployments.prepare(new TwinDeployment.Prepare(folder), publisher);
      var request = new TwinDeployment.Confirm(preview.id(), "load-" + shared, shared ? bounds : null);
      var registered = await(deployments, deployments.confirm(request, publisher).id(), publisher);
      assertEquals(TwinDeployment.State.READY, registered.state(), registered.error());
      templates.put(shared, registered.id());
    }
    assertEquals(3, runtime.submitted.size());
    var reasoner = reasoner();
    for (int count : List.of(2, 32)) {
      for (var entry : templates.entrySet()) {
        boolean shared = entry.getKey();
        var template = entry.getValue();
        var users = java.util.stream.IntStream.range(0, count).mapToObj(index ->
            ObservationBindingRestartIT.user("local", "visitor" + count + (shared ? "h" : "i") + index,
                runtime, supplier, reasoner)).toList();
        runtime.submitted.clear();
        clearInvocations(supplier);
        FixtureGraph.schemaChecks.set(0);
        peak.set(0);
        var times = new ArrayList<Long>();
        var ids = new java.util.HashSet<String>();
        var gate = new CountDownLatch(1);
        record Sample(String id, long nanos) {}
        long elapsed;
        try (var workers = Executors.newFixedThreadPool(count)) {
          var requests = users.stream().map(user -> workers.submit(() -> {
            var launch = new TwinDeployment.Launch(java.util.UUID.randomUUID().toString(), shared ? null : bounds);
            gate.await();
            long start = System.nanoTime();
            var job = deployments.launch(template, launch, user);
            var ready = await(deployments, job.id(), user);
            assertEquals(TwinDeployment.State.READY, ready.state(), ready.error());
            return new Sample(ready.url().substring(ready.url().lastIndexOf('/') + 1), System.nanoTime() - start);
          })).toList();
          long start = System.nanoTime();
          gate.countDown();
          for (var request : requests) {
            var sample = request.get(60, TimeUnit.SECONDS);
            assertTrue(ids.add(sample.id()));
            times.add(sample.nanos());
          }
          elapsed = System.nanoTime() - start;
        }
        times.sort(Long::compare);
        assertEquals(0, FixtureGraph.schemaChecks.get(), "The schema is already installed");
        assertEquals(shared ? 0 : count * 3, runtime.submitted.size());
        verify(supplier, times(count)).twinSource(argThat(request -> request.revisionOnly()), any());
        verify(supplier, never()).localTwinSource(any(), anyBoolean(), any());
        var totals = database.executeTransactionally("""
            MATCH (c:Context) WHERE c.id IN $ids
            OPTIONAL MATCH (c)-[:INHERITS]->(p:TemplateBase)
            OPTIONAL MATCH (c)-[:HAS_CHILD]->(o:Observation)
            RETURN count(DISTINCT c) AS contexts, count(DISTINCT p) AS parents, count(o) AS own
            """, Map.of("ids", List.copyOf(ids)), result -> result.next());
        assertEquals((long) count, totals.get("contexts"));
        assertEquals(shared ? 1L : 0L, totals.get("parents"));
        assertEquals(shared ? 0L : 3L * count, totals.get("own"));
        var distinct = new java.util.HashSet<Long>();
        var deliveries = new AtomicInteger();
        for (var id : ids) {
          var child = runtime.getScopeManager().getScope(id, ServiceContextScope.class);
          var observations = child.getDigitalTwin().getKnowledgeGraph().query(Observation.class, child)
              .source(child).along(GraphModel.Relationship.HAS_CHILD).run(child);
          assertEquals(3, observations.size());
          observations.forEach(observation -> distinct.add(observation.getId()));
          if (shared && count == 32)
            child.onMessage((ignored, message) -> {
              if (message.getMessageType() == Message.MessageType.UpstreamChanged) deliveries.incrementAndGet();
            }, Message.Queue.Events);
        }
        assertEquals(shared ? 3 : count * 3, distinct.size());
        if (shared && count == 32) {
          var recipient = runtime.getScopeManager().getScope(ids.iterator().next(), ServiceContextScope.class);
          var parentId = ((org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl)
              recipient.getConfiguration()).deploymentSource().parentId();
          var parent = runtime.getScopeManager().getScope(parentId, ServiceContextScope.class);
          var writer = (org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j)
              parent.getDigitalTwin().getKnowledgeGraph();
          var subject = parent.getObservation(distinct.iterator().next());
          long generation = recipient.getDigitalTwin().getKnowledgeGraph().getSemanticRevision();
          var reads = new ArrayList<Long>();
          for (int round = 0; round < 11; round++) {
            long start = System.nanoTime();
            try (var tx = writer.createTransaction(parent)) {
              tx.captureContextCohortCatalogue();
            }
            if (round >= 2) reads.add(System.nanoTime() - start);
          }
          reads.sort(Long::compare);
          System.out.printf("PARENT_READS captures=11 connected=%d hints=%d warmMedian=%.2fms revisionDelta=%d%n",
              count, deliveries.get(), reads.get(4) / 1e6,
              recipient.getDigitalTwin().getKnowledgeGraph().getSemanticRevision() - generation);
          assertEquals(0, deliveries.get());
          assertEquals(generation, recipient.getDigitalTwin().getKnowledgeGraph().getSemanticRevision());
          var commits = new ArrayList<Long>();
          for (int round = 0; round < 11; round++) {
            long start = System.nanoTime();
            writer.update(subject, parent, "name", "round-" + round);
            if (round >= 2) commits.add(System.nanoTime() - start);
            assertEquals(count * (round + 1), deliveries.get());
          }
          commits.sort(Long::compare);
          verify(supplier, times(count)).twinSource(any(), any());
          System.out.printf("PARENT_FANOUT updates=11 connected=%d hints=%d warmMedian=%.2fms revisionReadsDuringUpdates=0%n",
              count, deliveries.get(), commits.get(4) / 1e6);
        }
        for (var id : ids)
          ((DigitalTwinImpl) runtime.getScopeManager().getScope(id, ServiceContextScope.class).getDigitalTwin()).shutdown();
        System.out.printf("Launch comparison hierarchical=%s users=%d total=%.0fms p50=%.0fms p95=%.0fms "
            + "steps=%d revisionChecks=%d distinctObservations=%d schemaChecks=%d delay=%dms peakChecks=%d%n",
            shared, count, elapsed / 1e6,
            (times.get(count / 2 - 1) + times.get(count / 2)) / 2e6,
            times.get((int) Math.ceil(count * .95) - 1) / 1e6, runtime.submitted.size(), count, distinct.size(),
            FixtureGraph.schemaChecks.get(), delay, peak.get());
      }
    }
  }

  private static Sandbox hierarchy(FixtureRuntime runtime, ResourcesService supplier,
      org.integratedmodelling.klab.services.scopes.ServiceUserScope publisher, String folder,
      TwinDeployment.LocalSource original) throws Exception {
    var deployments = runtime.projectTwinDeployments();
    var graph = runtime.getMainKnowledgeGraph();
    var dependency = dependency("example.shared", List.of());
    var definition = new DigitalTwinDefinition("Shared basin", null, null, null, null,
        new DigitalTwinDefinition.Template(60, List.of("bob"), List.of(), true), null,
        List.of(dependency.project()));
    var source = new TwinDeployment.LocalSource(original.project(), original.revision(), definition, namespace(false));
    when(supplier.localTwinSource(any(), eq(false), any())).thenReturn(source);
    var preview = deployments.prepare(new TwinDeployment.Prepare(folder), publisher);
    assertTrue(preview.hierarchical() && preview.extentAtDeployment());
    var bounds = new double[] {1, 2, 3, 4};
    var confirm = new TwinDeployment.Confirm(preview.id(), "publish-template", bounds);
    var registered = await(deployments, deployments.confirm(confirm, publisher).id(), publisher);
    assertEquals(TwinDeployment.State.READY, registered.state(), registered.error());
    assertEquals(registered, deployments.confirm(confirm, publisher));
    assertEquals(3, runtime.submitted.size());
    var template = registered.id();
    assertTrue(registered.url().endsWith("/dt-templates/" + template));
    assertEquals(2, graph.getDashboardTwins(null, publisher).size());
    var visitor = ObservationBindingRestartIT.user("local", "bob", runtime, supplier, reasoner());
    when(supplier.retrieveProjectManifest(eq(source.project()), any())).thenReturn(
        mock(org.integratedmodelling.klab.api.knowledge.organization.Project.Manifest.class));
    var view = deployments.template(template, false, visitor);
    assertTrue(view.hierarchical() && view.live());
    assertNull(view.parentId());
    assertFalse(view.needsExtent());
    assertNull(view.project());
    var launch = new TwinDeployment.Launch(java.util.UUID.randomUUID().toString(), null);
    assertThrows(IllegalArgumentException.class, () -> deployments.launch(template, launch, visitor));
    var revision = new TwinDeployment.LocalSource(source.project(), source.revision(), null, null);
    doAnswer(call -> ((TwinDeployment.SourceRequest) call.getArgument(0)).dependency() ? dependency : revision)
        .when(supplier).twinSource(any(), any());
    assertThrows(IllegalArgumentException.class, () -> deployments.launch(template,
        new TwinDeployment.Launch(launch.key(), bounds), visitor));
    clearInvocations(supplier);
    // The two authorized users must reach Resources concurrently. A retry joins its owner's job.
    var overlap = new CyclicBarrier(2);
    doAnswer(call -> {
      if (((TwinDeployment.SourceRequest) call.getArgument(0)).dependency()) return dependency;
      overlap.await(10, TimeUnit.SECONDS);
      return revision;
    }).when(supplier).twinSource(any(), any());
    TwinDeployment.Status first;
    TwinDeployment.Status second;
    try (var workers = Executors.newFixedThreadPool(3)) {
      var request = workers.submit(() -> deployments.launch(template, launch, visitor));
      var retry = workers.submit(() -> deployments.launch(template, launch, visitor));
      var other = workers.submit(() -> deployments.launch(template, launch, publisher));
      var job = request.get(15, TimeUnit.SECONDS);
      assertEquals(job.id(), retry.get(15, TimeUnit.SECONDS).id());
      first = await(deployments, job.id(), visitor);
      second = await(deployments, other.get(15, TimeUnit.SECONDS).id(), publisher);
    }
    doAnswer(call -> ((TwinDeployment.SourceRequest) call.getArgument(0)).dependency() ? dependency : revision)
        .when(supplier).twinSource(any(), any());
    assertEquals(TwinDeployment.State.READY, first.state(), first.error());
    assertEquals(first, deployments.launch(template, launch, visitor));
    assertEquals(TwinDeployment.State.READY, second.state(), second.error());
    assertNotEquals(first.url(), second.url());
    assertTrue(first.completed().isEmpty() && second.completed().isEmpty());
    assertEquals(3, runtime.submitted.size());
    verify(supplier, times(2)).twinSource(argThat(request -> request.revisionOnly() && !request.dependency()), any());
    verify(supplier, times(2)).twinSource(argThat(request -> request.revisionOnly() && request.dependency()), any());
    var id = first.url().substring(first.url().lastIndexOf('/') + 1);
    var otherId = second.url().substring(second.url().lastIndexOf('/') + 1);
    assertThrows(IllegalArgumentException.class, () -> deployments.launch(id, launch, visitor));
    var child = runtime.getScopeManager().getScope(id, ServiceContextScope.class);
    var sibling = runtime.getScopeManager().getScope(otherId, ServiceContextScope.class);
    var deployment = ((org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl)
        child.getConfiguration()).deploymentSource();
    assertNotNull(deployment.parentId());
    assertEquals(preview.dependencies(), deployment.dependencies());
    assertEquals(deployment.parentId(), deployments.template(template, true, publisher).parentId());
    assertNotNull(runtime.getConfiguration(deployment.parentId(), publisher));
    assertFalse(graph.releaseTemplateParent(deployment.parentId()));
    assertEquals("water.basin:grid", child.getConfiguration().getGridAlignment().definitionUrn());
    var open = SourceExport.Request.open(new TwinComposition.Source(runtime.serviceId(), id, List.of(), null));
    assertEquals(SourceExport.Reason.PROFILE, assertThrows(SourceExport.Failure.class,
        () -> graph.exportSource(open, visitor)).reason);
    var observer = child.getObservation(deployment.observer());
    assertTrue(observer.isInherited());
    assertTrue(sibling.getObservation(observer.getId()).isInherited());
    assertEquals(3, graph.getTwinTree(id, null, visitor).size());
    assertTrue(graph.getTwinObservationDetails(id, observer.getId(), visitor, true).inherited());
    var history = graph.getTwinGraph(id,
        org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.TwinGraphKind.PROVENANCE, visitor);
    assertTrue(history.links().stream().filter(link -> link.source().equals(history.root())).count() >= 2);
    var kg = child.getDigitalTwin().getKnowledgeGraph();
    var initializations = kg.query(Activity.class, child).run(child).stream()
        .filter(activity -> activity.getType() == Activity.Type.CONTEXT_INITIALIZATION).toList();
    assertEquals(2, initializations.size());
    var siblingGraph = sibling.getDigitalTwin().getKnowledgeGraph();
    assertEquals(1, initializations.stream().filter(activity ->
        siblingGraph.getAsset(activity.getId(), sibling, Activity.class) != null).count());
    assertEquals(3, kg.query(Observation.class, child).run(child).size());
    assertEquals(3, kg.query(Observation.class, child).source(child)
        .along(GraphModel.Relationship.HAS_CHILD).run(child).size());
    assertThrows(org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException.class,
        () -> runtime.getConfiguration(id, publisher));
    assertThrows(org.integratedmodelling.klab.api.exceptions.KlabStorageException.class, () -> {
      try (var tx = kg.createTransaction(child)) {
        tx.update(observer, "name", "forbidden");
      }
    });
    var own = ObservationBindingRestartIT.observation(7, false, null);
    own.setId(child.getNextObservationId());
    assertTrue(ObservationBindingRestartIT.submit((DigitalTwinImpl) child.getDigitalTwin(),
        (ServiceContextScope) child.withObserver(observer), List.of(own), false) > 0);
    assertFalse(child.getObservation(own.getId()).isInherited());
    assertEquals(4, graph.getTwinTree(id, null, visitor).size());
    assertEquals(3, graph.getTwinTree(otherId, null, publisher).size());
    assertNull(sibling.getDigitalTwin().getKnowledgeGraph().getAsset(own.getId(), sibling, Observation.class));
    var note = ObservationBindingRestartIT.observation(8, false, null);
    note.setId(child.getNextObservationId());
    var tx = ((DigitalTwinImpl) child.getDigitalTwin()).new TransactionImpl(
        Activity.of(Activity.Type.SUBMISSION), child, RuntimeAsset.PROVENANCE_ASSET);
    tx.link(observer, note, GraphModel.Relationship.HAS_CHILD);
    assertTrue(tx.commit() > 0);
    assertEquals(observer.getId(), child.getObservation(note.getId()).getParentId());
    assertEquals(1, graph.getTwinTree(id, observer.getId(), visitor).size());
    assertFalse(graph.getTwinObservationDetails(id, note.getId(), visitor, true).inherited());
    assertEquals(1, kg.getLinks(observer, GraphModel.Relationship.Direction.OUTGOING, child,
        GraphModel.Relationship.HAS_CHILD).size());
    assertTrue(sibling.getDigitalTwin().getKnowledgeGraph().getLinks(observer,
        GraphModel.Relationship.Direction.OUTGOING, sibling, GraphModel.Relationship.HAS_CHILD).isEmpty());
    assertTrue(graph.getTwinTree(otherId, observer.getId(), publisher).isEmpty());
    assertEquals(1, kg.query(Observation.class, child).source(observer)
        .along(GraphModel.Relationship.HAS_CHILD).run(child).size());
    assertEquals(3, sibling.getDigitalTwin().getKnowledgeGraph().query(Observation.class, sibling).run(sibling).size());
    var parent = runtime.getScopeManager().getScope(deployment.parentId(), ServiceContextScope.class);
    assertNotNull(parent);
    var projectScope = child.forRequest(visitor);
    assertEquals(source.project(), projectScope.getConstraint(ResolutionConstraint.Type.DeploymentProject, String.class));
    var nested = projectScope.withResolutionConstraints(
        ResolutionConstraint.of(ResolutionConstraint.Type.ResolutionProject, "lexical.project"));
    var query = org.integratedmodelling.klab.api.collections.Parameters.<String>create(
        "resolutionConstraints", nested.getResolutionConstraints());
    assertEquals(List.of(dependency.project(), source.project(), "lexical.project"),
        org.integratedmodelling.klab.api.services.resources.ModelCandidateRequest.from(query).projects());
    assertThrows(org.integratedmodelling.klab.api.exceptions.KlabStorageException.class,
        () -> parent.getDigitalTwin().getKnowledgeGraph().deleteContext());
    var changes = new java.util.ArrayList<ContextEvent.UpstreamChange>();
    child.onMessage((channel, message) -> {
      if (message.getMessageType() == Message.MessageType.UpstreamChanged)
        changes.add(message.getPayload(ContextEvent.UpstreamChange.class));
    }, Message.Queue.Events);
    var connection = mock(com.rabbitmq.client.Connection.class);
    var broker = mock(com.rabbitmq.client.Channel.class);
    when(connection.createChannel()).thenReturn(broker);
    int port = Integer.getInteger("klab.test.template.amqpPort", 0);
    var deliveries = new java.util.concurrent.LinkedBlockingQueue<Message>();
    AMQPChannel receiver = null;
    AMQPChannel unrelated = null;
    var unexpected = new java.util.concurrent.LinkedBlockingQueue<Message>();
    if (port > 0) {
      var federation = new Federation("test", "amqp://127.0.0.1:" + port);
      receiver = new AMQPChannel(federation, id, child, deliveries::add);
      unrelated = new AMQPChannel(federation, "unrelated-" + id, child, unexpected::add);
      assertTrue(receiver.isOnline() && unrelated.isOnline());
      projectScope.setupMessaging(federation, id, List.of(Message.Queue.Events));
    } else {
      try (var factories = mockConstruction(com.rabbitmq.client.ConnectionFactory.class,
          (factory, construction) -> when(factory.newConnection()).thenReturn(connection))) {
        projectScope.setupMessaging(new Federation("test", "amqp://broker"), id, List.of(Message.Queue.Events));
      }
    }
    // A second sandbox has a durable subscriber but no connected AMQP client. Leave its
    // delivery unacknowledged until a new JVM opens the store.
    var listening = (FixtureGraph) sibling.getDigitalTwin().getKnowledgeGraph();
    listening.installDeploymentBehavior(new ObservationBindingStore.Binding(
        ObservationBindingStore.CONTEXT, "fixture.listener", "BEHAVIOR", "v1", "alice",
        ObservationBindingStore.State.PENDING, 0, null, null, List.of(ContextEvent.COMMITTED)));
    long before = kg.getSemanticRevision();
    var later = ObservationBindingRestartIT.observation(9, false, null);
    later.setId(parent.getNextObservationId());
    var parentTwin = (DigitalTwinImpl) parent.getDigitalTwin();
    try (var txRead = parentTwin.getKnowledgeGraph().createTransaction(parent)) {
      txRead.captureContextCohortCatalogue();
    }
    assertEquals(before, kg.getSemanticRevision());
    assertTrue(changes.isEmpty());
    assertTrue(ObservationBindingRestartIT.submit(parentTwin, parent, List.of(later), true) < 0);
    assertEquals(before, kg.getSemanticRevision());
    assertTrue(changes.isEmpty());
    assertTrue(ObservationBindingRestartIT.submit(parentTwin, parent, List.of(later), false) > 0);
    assertTrue(kg.getSemanticRevision() > before);
    assertEquals(1, changes.size());
    assertEquals(id, changes.getFirst().contextId());
    assertEquals(deployment.parentId(), changes.getFirst().sourceContextId());
    Message received;
    if (port > 0) {
      received = deliveries.poll(10, TimeUnit.SECONDS);
      assertNotNull(received);
      assertNull(deliveries.poll(300, TimeUnit.MILLISECONDS));
      assertTrue(unexpected.isEmpty());
      receiver.disconnect();
      unrelated.disconnect();

      System.out.println("Parent AMQP broker deliveries=1 unrelated=0");
    } else {
      var wire = org.mockito.ArgumentCaptor.forClass(byte[].class);
      verify(broker, times(1)).basicPublish(eq(id), eq(""), any(), wire.capture());
      received = org.integratedmodelling.common.utils.Utils.Json.parseObject(
          new String(wire.getValue(), java.nio.charset.StandardCharsets.UTF_8), Message.class);
      System.out.printf("Parent AMQP hint bytes=%d%n", wire.getValue().length);
    }
    assertEquals(changes.getFirst(), received.getPayload(ContextEvent.UpstreamChange.class));
    assertTrue(child.getObservation(later.getId()).isInherited());
    assertTrue(sibling.getObservation(later.getId()).isInherited());
    assertFalse(parent.getObservation(later.getId()).isInherited());
    assertNull(parent.getDigitalTwin().getKnowledgeGraph().getAsset(own.getId(), parent, Observation.class));
    assertEquals(5, graph.getTwinTree(id, null, visitor).size());
    assertTrue(deployments.promotion(id, visitor, List.of(), true).permanent());
    System.out.println("Hierarchy: 3 initialization submissions, 2 launches, "
        + "2 master and 2 dependency revision reads, 0 repeated steps");
    var replacement = new TwinDeployment.Confirm(preview.id(), "new-version", bounds, template);
    var updated = await(deployments, deployments.confirm(replacement, publisher).id(), publisher);
    assertEquals(TwinDeployment.State.READY, updated.state(), updated.error());
    assertEquals(registered.url(), updated.url());
    assertEquals(6, runtime.submitted.size());
    assertTrue(graph.unreferencedTemplateParents().isEmpty());
    // A grant returning after withdrawal must not create another instance.
    var checking = new CountDownLatch(1);
    var resume = new CountDownLatch(1);
    doAnswer(call -> {
      checking.countDown();
      assertTrue(resume.await(15, TimeUnit.SECONDS));
      return revision;
    }).when(supplier).twinSource(any(), any());
    var late = new TwinDeployment.Launch(java.util.UUID.randomUUID().toString(), null);
    try (var workers = Executors.newFixedThreadPool(2)) {
      var pending = workers.submit(() -> deployments.launch(template, late, visitor));
      try {
        assertTrue(checking.await(10, TimeUnit.SECONDS));
        workers.submit(() -> deployments.withdraw(template, publisher)).get(10, TimeUnit.SECONDS);
      } finally {
        resume.countDown();
      }
      var failure = assertThrows(ExecutionException.class, () -> pending.get(10, TimeUnit.SECONDS));
      assertInstanceOf(IllegalArgumentException.class, failure.getCause());
    }
    assertThrows(IllegalArgumentException.class, () -> deployments.launch(template, late, visitor));
    ((DigitalTwinImpl) child.getDigitalTwin()).shutdown();
    ((DigitalTwinImpl) sibling.getDigitalTwin()).shutdown();
    return new Sandbox(template, id, otherId, deployment.parentId(), observer.getId(), own.getId(), later.getId(), launch);
  }

  private static void reopenSandbox(FixtureRuntime runtime, ResourcesService supplier, Sandbox sandbox) {
    var visitor = ObservationBindingRestartIT.user("local", "bob", runtime, supplier, reasoner());
    var deployments = runtime.projectTwinDeployments();
    deployments.recover();
    var store = new EmbeddedBindingGraph(((FixtureGraph) runtime.getMainKnowledgeGraph()).database,
        sandbox.second(), runtime.serviceId()).observationBindings();
    var resumed = store.transition(store.recoverable(true).getFirst(),
        ObservationBindingStore.State.RUNNING, null, null);
    var delivery = store.events().next(resumed);
    assertNotNull(delivery);
    assertEquals(ContextEvent.COMMITTED, delivery.event().type());
    assertEquals(sandbox.second(), delivery.event().contextId());
    assertEquals(sandbox.parent(), delivery.event().data().get("sourceContextId"));
    assertEquals(sandbox.laterId(), delivery.subject());
    assertTrue(store.events().acknowledge(resumed, delivery.position(), "restored"));
    assertNull(store.events().next(resumed));
    var original = deployments.launch(sandbox.template(), sandbox.launch(), visitor);
    assertTrue(original.url().endsWith("/dt/" + sandbox.first()));
    var config = runtime.getConfiguration(sandbox.first(), visitor);
    assertNotNull(config);
    var child = (ServiceContextScope) runtime.connectContext(config, visitor);
    assertEquals(sandbox.parent(), child.getConfiguration().getTemplateParentId());
    assertEquals(List.of("example.water.basin", "example.shared"),
        child.getConstraints(ResolutionConstraint.Type.DeploymentProject, String.class));
    assertEquals(sandbox.observer(), child.getObserver().getId());
    assertTrue(child.getObserver().isInherited());
    assertFalse(child.getObservation(sandbox.privateId()).isInherited());
    assertTrue(child.getObservation(sandbox.laterId()).isInherited());
    var publisher = ObservationBindingRestartIT.user("local", "alice", runtime, supplier, reasoner());
    var parent = (ServiceContextScope) runtime.connectContext(runtime.getConfiguration(sandbox.parent(), publisher), publisher);
    var writer = (org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j)
        parent.getDigitalTwin().getKnowledgeGraph();
    assertTrue(writer.isLiveParent());
    assertThrows(org.integratedmodelling.klab.api.exceptions.KlabStorageException.class, writer::deleteContext);
    writer.update(parent.getObservation(sandbox.laterId()), parent, "name", "after-restart");
    assertEquals("after-restart", child.getObservation(sandbox.laterId()).getName());
    assertEquals(6, child.getDigitalTwin().getKnowledgeGraph().query(Observation.class, child).run(child).size());
    assertTrue(runtime.getMainKnowledgeGraph().unreferencedTemplateParents().isEmpty());
    assertEquals(1, runtime.getMainKnowledgeGraph().getTwinTree(sandbox.first(), sandbox.observer(), visitor).size());
    assertThrows(org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException.class,
        () -> runtime.getConfiguration(sandbox.parent(), visitor));
    assertTrue(runtime.submitted.isEmpty());
    verify(supplier, never()).twinSource(any(), any());
    var graph = runtime.getMainKnowledgeGraph();
    ((DigitalTwinImpl) child.getDigitalTwin()).shutdown();
    child.getDigitalTwin().getKnowledgeGraph().deleteContext();
    assertFalse(graph.releaseTemplateParent(sandbox.parent()));
    assertEquals(4, graph.getTwinTree(sandbox.second(), null, visitor).size());
  }

  private static void reopen(GraphDatabaseService database, FixtureRuntime runtime, ResourcesService supplier,
      org.integratedmodelling.klab.services.scopes.ServiceUserScope user, Receipt receipt) throws InterruptedException {
      var ready = receipt.status();
      var id = ready.url().substring(ready.url().lastIndexOf('/') + 1);
      assertEquals(ready, runtime.projectTwinDeployments().confirm(receipt.confirmation(), user));
      DigitalTwin.Configuration configuration = null;
      var samples = new ArrayList<Long>();
      for (int attempt = 0; attempt < 11; attempt++) {
        long start = System.nanoTime();
        configuration = runtime.getConfiguration(id, user);
        if (attempt > 1) samples.add(System.nanoTime() - start);
      }
      samples.sort(Long::compare);
      System.out.printf("Persisted configuration warm median %.2f ms (9 reads)%n",
          samples.get(samples.size() / 2) / 1e6);
      assertEquals(ready.url(), configuration.getUrl().toString());
      assertEquals(1, runtime.getMainKnowledgeGraph().getDashboardTwins(id, user).size());
      long observations = database.executeTransactionally(
          "MATCH (:Context {id:$id})-[:HAS_CHILD]->(o:Observation) RETURN count(o) AS total",
          Map.of("id", id), result -> (Long) result.next().get("total"));
      assertEquals(3L, observations);
      var connected = (ServiceContextScope) runtime.connectContext(configuration, user);
      assertNotNull(connected);
      assertClockStarted(connected);
      var observer = connected.getObserver();
      assertNotNull(observer);
      assertNull(observer.getGeometry().dimension(Geometry.Dimension.Type.SPACE));
      var perceived = observer.geometry(Observation.GeometryRelationship.PERCEIVES);
      assertNotNull(perceived.dimension(Geometry.Dimension.Type.SPACE));
      assertEquals(receipt.initialEnd(), endOf(perceived));
      var source = ((org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl)
          connected.getConfiguration()).deploymentSource();
      assertEquals("true", Geometry.create(source.geometry()).dimension(Geometry.Dimension.Type.TIME)
          .getParameters().get(GeometryImpl.PARAMETER_TIME_END_AT_LAUNCH).toString());
      assertNotEquals(observer.getGeometry().dimension(Geometry.Dimension.Type.TIME).encode(),
          perceived.dimension(Geometry.Dimension.Type.TIME).encode());
      assertEquals(ready.url(), connected.getConfiguration().getUrl().toString());
      assertEquals("water.basin", connected.getConstraint(ResolutionConstraint.Type.ResolutionNamespace, String.class));
      assertEquals(List.of("example.water.basin", "example.shared"),
          connected.getConstraints(ResolutionConstraint.Type.DeploymentProject, String.class));
      assertTrue(runtime.submitted.isEmpty());
      verify(supplier, never()).localTwinSource(any(), anyBoolean(), any());
      ((DigitalTwinImpl) connected.getDigitalTwin()).shutdown();
  }

  private org.neo4j.dbms.api.DatabaseManagementService database(Path plugin) {
    return new DatabaseManagementServiceBuilder(temp.resolve("neo4j"))
        .setConfig(GraphDatabaseSettings.pagecache_memory, 32L << 20)
        .setConfig(GraphDatabaseSettings.plugin_dir, plugin)
        .setConfig(GraphDatabaseSettings.procedure_unrestricted, List.of("spatial.*"))
        .setConfig(BoltConnector.enabled, false).build();
  }

  private static void assertClockStarted(ServiceContextScope context) throws InterruptedException {
    var scheduler = context.getDigitalTwin().getScheduler();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (scheduler.currentModeledInstant().isEmpty() && System.nanoTime() < deadline) Thread.sleep(10);
    assertTrue(scheduler.currentModeledInstant().orElseThrow() >= System.currentTimeMillis() - 60000);
  }

  private static TwinDeployment.Status await(ProjectTwinDeployments deployments, String id,
      org.integratedmodelling.klab.services.scopes.ServiceUserScope user) throws InterruptedException {
    var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
    var status = deployments.status(id, user);
    while (status.state() == TwinDeployment.State.INITIALIZING && System.nanoTime() < deadline) {
      Thread.sleep(25);
      status = deployments.status(id, user);
    }
    return status;
  }

  private static KimSymbolDefinitionImpl definition(String type, String name, int order, Map<String, ?> value) {
    var symbol = new KimSymbolDefinitionImpl();
    symbol.setName(name);
    symbol.setUrn("water.basin:" + name);
    symbol.setNamespace("water.basin");
    symbol.setDefineClass(type);
    symbol.setValue(value);
    symbol.getAnnotations().add(Annotation.of("init", "order", order));
    return symbol;
  }

  private static ResourcesService supplier(TwinDeployment.LocalSource source) {
    var supplier = mock(ResourcesService.class);
    when(supplier.serviceId()).thenReturn("resources");
    when(supplier.isLocal()).thenReturn(true);
    var status = online();
    when(supplier.status()).thenReturn(status);
    when(supplier.localTwinSource(any(), eq(false), any())).thenReturn(source);
    when(supplier.localTwinSource(any(), eq(true), any())).thenReturn(
        new TwinDeployment.LocalSource(source.project(), source.revision(), null, null));
    return supplier;
  }

  private static Reasoner reasoner() {
    var reasoner = mock(Reasoner.class);
    when(reasoner.serviceId()).thenReturn("reasoner");
    var status = online();
    when(reasoner.status()).thenReturn(status);
    var observer = ObservationBindingRestartIT.observation(0, true, null).getObservable();
    var observed = ObservationBindingRestartIT.observation(1, false, null).getObservable();
    when(reasoner.resolveObservable("binding:Person")).thenReturn(observer);
    when(reasoner.resolveObservable("binding:Reading")).thenReturn(observed);
    when(reasoner.resolveObservable(observed.getUrn())).thenReturn(observed);
    return reasoner;
  }

  private static KlabService.ServiceStatus online() {
    var status = mock(KlabService.ServiceStatus.class);
    when(status.isOperational()).thenReturn(true);
    return status;
  }

  private static class FixtureRuntime extends RuntimeService {
    final List<String> submitted = java.util.Collections.synchronizedList(new ArrayList<>());
    final List<Long> initialEnds = java.util.Collections.synchronizedList(new ArrayList<>());
    String failAt;

    FixtureRuntime(ServiceStartupOptions options, GraphDatabaseService database) throws Exception {
      super(mock(ServiceScope.class), options);
      setInitialized(true);
      setOperational(true);
      var graph = RuntimeService.class.getDeclaredField("knowledgeGraph");
      graph.setAccessible(true);
      var main = new FixtureGraph(database, null, serviceId());
      main.initializeAssetSequence();
      graph.set(this, main);
    }

    @Override public CompletableFuture<Observation> submit(Observation submitted, ContextScope scope) {
      assertEquals("example.water.basin", scope.getConstraint(ResolutionConstraint.Type.ResolutionProject, String.class));
      assertEquals("water.basin", scope.getConstraint(ResolutionConstraint.Type.ResolutionNamespace, String.class));
      assertEquals("water.basin:grid", scope.getConfiguration().getGridAlignment().definitionUrn());
      var step = submitted.getMetadata().get(ProjectTwinDeployments.STEP_ID).toString();
      var extent = step.equals("water.basin:observer")
          ? submitted.geometry(Observation.GeometryRelationship.PERCEIVES) : submitted.getGeometry();
      assertNotNull(extent.dimension(Geometry.Dimension.Type.TIME));
      initialEnds.add(endOf(extent));
      if (step.equals(failAt)) throw new IllegalStateException("Injected initialization failure.");
      this.submitted.add(step);
      var observation = (org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl) submitted;
      var execution = (ServiceContextScope) scope;
      observation.setId(execution.getNextObservationId());
      assertTrue(ObservationBindingRestartIT.submit((DigitalTwinImpl) scope.getDigitalTwin(),
          execution, List.of(observation), false) > 0);
      return CompletableFuture.completedFuture(submitted);
    }
  }

  static class FixtureGraph extends EmbeddedBindingGraph {
    final AtomicInteger inputChecks = new AtomicInteger();

    @Override public List<org.integratedmodelling.klab.services.runtime.neo4j.InheritedInputs.Change>
        pendingInputs(ServiceContextScope scope) {
      inputChecks.incrementAndGet();
      return super.pendingInputs(scope);
    }

    private final GraphDatabaseService database;
    private final String host;

    FixtureGraph(GraphDatabaseService database, String id, String host) {
      super(database, id, host);
      this.database = database;
      this.host = host;
    }

    static final AtomicInteger schemaChecks = new AtomicInteger();
    static volatile boolean failNextLayer;

    @Override protected org.neo4j.driver.Transaction beginTransaction(GraphDatabaseService database) {
      var tx = super.beginTransaction(database);
      if (failNextLayer) {
        doAnswer(call -> {
          failNextLayer = false;
          throw new IllegalStateException("Failed to invoke procedure `spatial.addLayer`: Index is read only");
        }).when(tx).run(startsWith("CALL spatial.addLayer"), anyMap());
      }
      return tx;
    }

    @Override protected synchronized org.neo4j.driver.EagerResult query(
        String cypher, Map<String, Object> parameters, org.integratedmodelling.klab.api.scope.Scope scope) {
      if (cypher.startsWith("CREATE INDEX") || cypher.startsWith("CREATE CONSTRAINT")) schemaChecks.incrementAndGet();
      return super.query(cypher, parameters, scope);
    }

    @Override public synchronized KnowledgeGraph contextualize(DigitalTwin.Configuration configuration, UserScope user) {
      ensureRuntimeIndexes(user);
      var graph = new FixtureGraph(database, configuration.getId(), host);
      graph.initializeContext(configuration, user, null);
      return graph;
    }
  }
}
