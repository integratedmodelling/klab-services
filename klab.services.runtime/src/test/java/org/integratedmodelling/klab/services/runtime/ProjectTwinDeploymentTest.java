package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.integratedmodelling.common.services.ServiceStartupOptions;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimSymbolDefinitionImpl;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.ServiceScope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment;
import org.integratedmodelling.klab.api.settings.DigitalTwinDefinition;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.services.runtime.neo4j.EmbeddedBindingGraph;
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
  void runsOrderedStepsOnceAndRestoresTheirTwinFromDisk() throws Exception {
    var plugin = Path.of(System.getProperty("klab.test.spatial.plugins",
        "../support/klab.support.graphdb/plugins")).toAbsolutePath().normalize();
    org.junit.jupiter.api.Assumptions.assumeTrue(Files.isDirectory(plugin), "Neo4j Spatial fixture");
    runPhase(plugin, "seed");
    runPhase(plugin, "reopen");
  }

  private void runPhase(Path plugin, String phase) throws Exception {
    var cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
    var mockito = Path.of(org.mockito.Mockito.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    var args = temp.resolve(phase + ".args");
    Files.write(args, List.of("-XX:TieredStopAtLevel=1", "-XX:ActiveProcessorCount=4",
        quote("-javaagent:" + mockito),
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
    fixture.exercise(Path.of(args[1]), args[2]);
    System.exit(0);
  }

  private record Receipt(TwinDeployment.Status status, TwinDeployment.Confirm confirmation) {}

  private void exercise(Path plugin, String phase) throws Exception {
    var folder = Files.createDirectories(temp.resolve("example.water.basin")).toString();
    var namespace = new KimNamespaceImpl();
    namespace.setUrn("water.basin");
    namespace.setProjectName("example.water.basin");
    namespace.setStatements(List.of(
        definition("observation", "later", 3, Map.of("semantics", "binding:Reading")),
        definition("observer", "observer", -20, Map.of("semantics", "binding:Person",
            "time", Map.of("year", 2024))),
        definition("observation", "earlier", 1, Map.of("semantics", "binding:Reading")),
        definition("grid", "grid", 99, Map.of("anchor", "POINT (1 2)", "span", "50.m"))));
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
      var user = ObservationBindingRestartIT.user("local", "alice", runtime, supplier, reasoner());
      var deployments = runtime.projectTwinDeployments();
      if ("reopen".equals(phase)) {
        var receipt = mapper.readValue(receiptFile, Receipt.class);
        reopen(database.database("neo4j"), runtime, supplier, user, receipt);
        return;
      }
      var preview = deployments.prepare(new TwinDeployment.Prepare(folder), user);
      assertTrue(preview.needsExtent());
      var confirmation = new TwinDeployment.Confirm(preview.id(), "retry-key", new double[] {1, 2, 3, 4});
      var submitted = deployments.confirm(confirmation, user);
      assertEquals(submitted.id(), deployments.confirm(confirmation, user).id());
      var ready = await(deployments, submitted.id(), user);
      assertEquals(TwinDeployment.State.READY, ready.state(), ready.error());
      assertEquals(List.of("water.basin:grid", "water.basin:observer",
          "water.basin:earlier", "water.basin:later"), ready.completed());
      assertEquals(List.of("water.basin:observer", "water.basin:earlier", "water.basin:later"), runtime.submitted);
      verify(supplier).localTwinSource(eq(folder), eq(false), any());
      verify(supplier).localTwinSource(eq(folder), eq(true), any());
      var id = ready.url().substring(ready.url().lastIndexOf('/') + 1);
      var twin = runtime.getScopeManager().getScope(id, ServiceContextScope.class);
      assertEquals("water.basin:grid", twin.getConfiguration().getGridAlignment().definitionUrn());
      ((DigitalTwinImpl) twin.getDigitalTwin()).shutdown();
      mapper.writeValue(receiptFile, new Receipt(ready, confirmation));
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
    } finally {
      database.shutdown();
    }
  }

  private static void reopen(GraphDatabaseService database, FixtureRuntime runtime, ResourcesService supplier,
      org.integratedmodelling.klab.services.scopes.ServiceUserScope user, Receipt receipt) {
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
      assertEquals(ready.url(), connected.getConfiguration().getUrl().toString());
      assertEquals("water.basin", connected.getConstraint(ResolutionConstraint.Type.ResolutionNamespace, String.class));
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
    return reasoner;
  }

  private static KlabService.ServiceStatus online() {
    var status = mock(KlabService.ServiceStatus.class);
    when(status.isOperational()).thenReturn(true);
    return status;
  }

  private static class FixtureRuntime extends RuntimeService {
    final List<String> submitted = new ArrayList<>();
    String failAt;

    FixtureRuntime(ServiceStartupOptions options, GraphDatabaseService database) throws Exception {
      super(mock(ServiceScope.class), options);
      setInitialized(true);
      setOperational(true);
      var graph = RuntimeService.class.getDeclaredField("knowledgeGraph");
      graph.setAccessible(true);
      graph.set(this, new FixtureGraph(database, null, serviceId()));
    }

    @Override public CompletableFuture<Observation> submit(Observation submitted, ContextScope scope) {
      assertEquals("example.water.basin", scope.getConstraint(ResolutionConstraint.Type.ResolutionProject, String.class));
      assertEquals("water.basin", scope.getConstraint(ResolutionConstraint.Type.ResolutionNamespace, String.class));
      assertEquals("water.basin:grid", scope.getConfiguration().getGridAlignment().definitionUrn());
      assertNotNull(submitted.getGeometry().dimension(org.integratedmodelling.klab.api.geometry.Geometry.Dimension.Type.TIME));
      var step = submitted.getMetadata().get(ProjectTwinDeployments.STEP_ID).toString();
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

  private static class FixtureGraph extends EmbeddedBindingGraph {
    private final GraphDatabaseService database;
    private final String host;

    FixtureGraph(GraphDatabaseService database, String id, String host) {
      super(database, id, host);
      this.database = database;
      this.host = host;
    }

    @Override public KnowledgeGraph contextualize(DigitalTwin.Configuration configuration, UserScope user) {
      var graph = new FixtureGraph(database, configuration.getId(), host);
      graph.initializeContext(configuration, user, null);
      return graph;
    }
  }
}
