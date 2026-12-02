package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;
import org.eclipse.emf.ecore.*;
import org.eclipse.xtext.parser.IParser;
import org.integratedmodelling.common.services.ServiceStartupOptions;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.data.*;
import org.integratedmodelling.klab.api.digitaltwin.*;
import org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.common.authentication.UserIdentityImpl;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.lang.kim.KimModel;
import org.integratedmodelling.klab.api.lang.kim.KimNamespace;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.scope.*;
import org.integratedmodelling.klab.api.services.*;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.runtime.objects.ContextInfo;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.kactors.RuntimeAgentBase;
import org.integratedmodelling.klab.runtime.kactors.compiler.runtime.AgentRegistry;
import org.integratedmodelling.klab.runtime.language.LanguageAdapter;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.runtime.bindingfixture.BindingLibrary;
import org.integratedmodelling.klab.services.runtime.bindingfixture.BindingLibrary.Probe;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.services.runtime.neo4j.EmbeddedBindingGraph;
import org.integratedmodelling.klab.services.scopes.*;
import org.integratedmodelling.languages.BehaviorSyntaxImpl;
import org.integratedmodelling.languages.KimStandaloneSetup;
import org.integratedmodelling.languages.NamespaceSyntaxImpl;
import org.integratedmodelling.languages.api.SemanticSyntax;
import org.integratedmodelling.languages.validation.BasicObservableValidationScope;
import org.integratedmodelling.languages.KActorsStandaloneSetup;
import org.integratedmodelling.languages.api.ParsedObject;
import org.integratedmodelling.languages.kActors.Behavior;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.neo4j.configuration.GraphDatabaseSettings;
import org.neo4j.configuration.connectors.BoltConnector;
import org.neo4j.graphdb.GraphDatabaseService;
import org.neo4j.dbms.api.DatabaseManagementServiceBuilder;

public class ObservationBindingRestartIT {
  private static final String TWIN = "session.bound";
  private static final String AGENT = "binding.person", MONITOR = "binding.monitor", FINITE = "binding.once";
  private static final String CHANGED = "binding.changed", INTERRUPTED = "binding.interrupted";
  private static final AgentRegistry REGISTRY = AgentRegistry.INSTANCE;

  private static List<String> effects(long observationId) throws IOException {
    return Files.readAllLines(Probe.file).stream().filter(line -> line.startsWith(observationId + " "))
        .map(line -> line.substring(line.indexOf(' ') + 1)).toList();
  }

  private static void seed(GraphDatabaseService db) {
    try (var tx = db.beginTx()) {
      tx.execute("""
          MERGE (c:Context {id:$id}) SET c.user='alice', c.rights='*', c.name='bound',
            c.expiration='EXPLICIT_ACTION', c.description=''
          MERGE (p:Provenance {id:$prov}) MERGE (c)-[:HAS_PROVENANCE]->(p)
          """,Map.of("id", TWIN, "prov", TWIN+".PROVENANCE")).close();
      tx.commit();
    }
  }

  private static void setTwinAccess(GraphDatabaseService db, String owner, String rights) {
    try (var tx = db.beginTx()) {
      tx.execute("MATCH (c:Context {id:$id}) SET c.user=$owner, c.rights=$rights",
          Map.of("id", TWIN, "owner", owner, "rights", rights)).close();
      tx.commit();
    }
  }

  private static List<Map<String,Object>> records(GraphDatabaseService db) {
    try (var tx=db.beginTx(); var rows=tx.execute("MATCH (b:ObservationBehavior) RETURN properties(b) AS b ORDER BY b.observationId")) {
      var result=new ArrayList<Map<String,Object>>();
      rows.<Map<String,Object>>columnAs("b").forEachRemaining(result::add);
      return result;
    }
  }

  private static KActorsBehavior behavior(IParser parser, String urn, String kind, boolean finite) {
    var init = INTERRUPTED.equals(urn) ? "interrupt" : "init";
    var source = kind + " " + urn + "\n  \"Observation binding test\"\n  version 1.0\n  using binding.probe as probe\n"
        + "action init:\n  probe.mark(\"" + init + "\")\n  def phase 1\n  def restored 0\n"
        + "action main:\n  set phase 2\n  probe.mark(\"main\")\n"
        + (finite ? "  return 7\n" : kind.equals("task") ? "  fire 1\n" : "")
        + "action resume:\n  set restored phase\n  set phase 3\n  probe.mark(\"resume\")\n";
    var result = parser.parse(new StringReader(source));
    assertFalse(result.hasSyntaxErrors(), () -> result.getSyntaxErrors().iterator().next().getSyntaxErrorMessage().getMessage());
    var syntax = new BehaviorSyntaxImpl((Behavior) result.getRootASTElement(), null) {
      protected void logWarning(ParsedObject p, EObject o, EStructuralFeature f, String message) {}
      protected void logError(ParsedObject p, EObject o, EStructuralFeature f, String message) { fail(message); }
    };
    return LanguageAdapter.INSTANCE.adaptBehavior(syntax, "binding", new ArrayList<>(), 1);
  }

  private static KimNamespace declarations() {
    var parser = new KimStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
    var parsed = parser.parse(new StringReader("""
        private namespace binding.examples;
        @bind(binding.person)
        model each binding:Person;
        @bind(binding.monitor)
        define observation reading as { semantics: 'binding:Reading' };
        @bind(binding.changed)
        define observer watcher as { semantics: 'binding:Person' };
        """));
    assertFalse(parsed.hasSyntaxErrors());
    var document = (org.integratedmodelling.languages.kim.Model) parsed.getRootASTElement();
    new org.eclipse.emf.ecore.resource.impl.ResourceImpl(org.eclipse.emf.common.util.URI.createURI("memory:/binding.kim"))
        .getContents().add(document);
    var types = new BasicObservableValidationScope() {
      @Override public ConceptDescriptor getConceptDescriptor(String name) {
        return name.equals("binding:Person")
            ? new ConceptDescriptor("binding", "Person", SemanticSyntax.Type.AGENT, "Person", "", false, false)
            : super.getConceptDescriptor(name);
      }
    };
    var syntax = new NamespaceSyntaxImpl(document, types) {
      protected void logWarning(ParsedObject p, EObject o, EStructuralFeature f, String message) {}
      protected void logError(ParsedObject p, EObject o, EStructuralFeature f, String message) { fail(message); }
    };
    var namespace = LanguageAdapter.INSTANCE.adaptNamespace(syntax, "binding", List.of(), 1);
    return Utils.Json.parseObject(Utils.Json.asString(namespace), KimNamespace.class);
  }

  private static ObservationImpl defined(KimSymbolDefinition symbol, ServiceContextScope scope) {
    var builder = new Observation.NaiveBuilder(symbol, scope);
    builder.geometry(Geometry.UNIVERSAL);
    var result = (ObservationImpl) builder.make();
    assertFalse(result.isEmpty(), result.getNotifications().toString());
    result.setId(scope.getNextObservationId());
    result.setName(symbol.getName());
    if (result.getUrn() == null) result.setUrn(symbol.getUrn());
    return result;
  }

  static ServiceUserScope user(String issuer, String name, RuntimeService runtime, ResourcesService resources, Reasoner reasoner) {
    var identity = new UserIdentityImpl();
    identity.setUsername(name);
    var credential = new EngineAuthorization(issuer, name, UUID.randomUUID().toString(), Map.of(), List.of(), List.of());
    credential.setAuthenticated(true);
    var user = new ServiceUserScope(identity, runtime).forAuthorization(credential);
    user.addService(runtime);
    user.addService(reasoner);
    user.addService(resources);
    return user;
  }

  static ObservationImpl observation(int i, boolean agent, String urn) {
    var o = InstantiationPolicyTest.observation(-100-i, "binding:o"+i, false, Geometry.UNIVERSAL);
    o.setName("observation"+i);
    var observable = (org.integratedmodelling.common.knowledge.ObservableImpl) o.getObservable();
    var semantics = (org.integratedmodelling.common.knowledge.ConceptImpl) observable.getSemantics();
    if (agent) {
      semantics.getType().add(SemanticType.AGENT);
      semantics.setUrn("binding:Person");
    } else if (MONITOR.equals(urn)) {
      semantics.setType(EnumSet.of(SemanticType.OBSERVABLE, SemanticType.QUALITY));
      semantics.setUrn("binding:Reading");
      observable.setDescriptionType(Contextualization.QUANTIFICATION);
      observable.setArtifactType(Artifact.Type.NUMBER);
      var histogram = new org.integratedmodelling.klab.api.data.impl.HistogramImpl();
      histogram.setEmpty(false);
      histogram.setMin(42.5);
      histogram.setMax(42.5);
      o.setHistograms(Map.of(0L, histogram));
    }
    observable.setUrn(semantics.getUrn());
    if (urn != null) o.mergeAnnotations(List.of(Annotation.of("bind", "behavior", urn)), ObservationImpl.DEFINITION_ANNOTATIONS);
    return o;
  }

  static long submit(DigitalTwinImpl twin, ServiceContextScope scope, List<ObservationImpl> observations, boolean abort) {
    var tx = twin.new TransactionImpl(Activity.of(Activity.Type.SUBMISSION), scope, RuntimeAsset.PROVENANCE_ASSET);
    for (var o : observations) tx.link(RuntimeAsset.CONTEXT_ASSET, o, GraphModel.Relationship.HAS_CHILD);
    if (abort) tx.fail(new IllegalStateException("rollback"));
    return tx.commit();
  }

  public static void main(String[] args) throws Exception {
    var dir = Path.of(args[0]);
    // The Runtime's diagnostic writer also uses user.home. Isolate it in this child JVM.
    System.setProperty("user.home", dir.toAbsolutePath().toString());
    boolean seed = args[1].equals("seed");
    boolean interrupted = args[1].equals("uncertain");
    Probe.file = dir.resolve("effects");

    ServiceConfiguration.injectInstantiators();
    var management = new DatabaseManagementServiceBuilder(dir.resolve("neo4j"))
        .setConfig(GraphDatabaseSettings.pagecache_memory, 32L << 20)
        .setConfig(BoltConnector.enabled, false).build();
    var db = management.database("neo4j");
    try {
      if (seed) seed(db);
      var options = ServiceStartupOptions.defaultOptions(KlabService.Type.RUNTIME);
      var runtime = new RuntimeService(mock(ServiceScope.class), options);
      runtime.setInitialized(true);
      runtime.setOperational(true);
      runtime.getComponentRegistry().loadExtensions(BindingLibrary.class.getPackageName());
      var graph = new EmbeddedBindingGraph(db, TWIN, runtime.serviceId());
      var mainGraph = RuntimeService.class.getDeclaredField("knowledgeGraph");
      mainGraph.setAccessible(true);
      mainGraph.set(runtime, graph);
      var manager = runtime.getScopeManager();

      var parser = new KActorsStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
      var behaviors = Map.of(AGENT, behavior(parser, AGENT, "behavior", false),
          MONITOR, behavior(parser, MONITOR, "task", false), FINITE, behavior(parser, FINITE, "task", true),
          CHANGED, behavior(parser, CHANGED, "behavior", false), INTERRUPTED, behavior(parser, INTERRUPTED, "behavior", false));
      if (!seed) {
        var edited = (org.integratedmodelling.klab.api.lang.kactors.impl.KActorsBehaviorImpl) behaviors.get(CHANGED);
        edited.setSourceCode(edited.getSourceCode() + "\n// new revision");
      }
      var resources = mock(ResourcesService.class);
      when(resources.serviceId()).thenReturn("resources");
      var allowed = new AtomicBoolean(seed || interrupted);
      var headers = new AtomicInteger();
      var documents = new AtomicInteger();
      var documentBytes = new AtomicLong();
      when(resources.resolve(anyString(), eq(KlabAsset.KnowledgeClass.BEHAVIOR), any())).thenAnswer(call -> {
        headers.incrementAndGet();
        var urn = call.getArgument(0, String.class);
        if (!allowed.get() || !behaviors.containsKey(urn)) return ResourceSet.empty();
        return ResourceSet.of(new ResourceSet.Resource("resources", urn, "binding",
            behaviors.get(urn).getVersion(), KlabAsset.KnowledgeClass.BEHAVIOR, 1, false));
      });
      when(resources.retrieve(anyString(), eq(KActorsBehavior.class), any())).thenAnswer(call -> {
        documents.incrementAndGet();
        var result = behaviors.get(call.getArgument(0, String.class));
        documentBytes.addAndGet(Utils.Json.asString(result).getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        return result;
      });
      var reasoner = mock(Reasoner.class);
      when(reasoner.serviceId()).thenReturn("reasoner");
      for (var target : List.of(observation(0,true,null), observation(0,false,MONITOR), observation(0,false,null))) {
        var meaning = target.getObservable();
        when(reasoner.resolveObservable(meaning.getUrn())).thenReturn(meaning);
      }
      var online = mock(KlabService.ServiceStatus.class);
      when(online.isOperational()).thenReturn(true);
      for (var service : List.<KlabService>of(resources, reasoner)) when(service.status()).thenReturn(online);
      var alice = user("first-hub", "alice", runtime, resources, reasoner);
      var viewer = user("first-hub", "viewer", runtime, resources, reasoner);
      var opener = seed || interrupted ? alice : viewer;
      var session = new ServiceSessionScope(opener);
      session.setId("session");
      manager.registerScope(session);
      var config = (ConfigurationImpl) DigitalTwin.Configuration.builder().build();
      config.setId(TWIN); config.setName("bound"); config.setOwner("alice");
      config.setPersistence(Persistence.EXPLICIT_ACTION);
      config.setAccessRights(org.integratedmodelling.klab.api.authentication.ResourcePrivileges.create("*"));
      // Scheduled maintenance runs immediately at boot, before surviving twins have scopes.
      if (!seed) {
        var idle = new ContextInfo();
        idle.setCreationTime(System.currentTimeMillis());
        idle.setIdleTimeMs(1_000);
        idle.setConfiguration(config);
        var maintenance = RuntimeService.class.getDeclaredMethod("checkForOrphanContext", ContextInfo.class);
        maintenance.setAccessible(true);
        for (var persistence : List.of(Persistence.IDLE_TIMEOUT, Persistence.REINITIALIZED_ON_TIMEOUT)) {
          config.setPersistence(persistence);
          maintenance.invoke(runtime, idle);
        }
        config.setPersistence(Persistence.EXPLICIT_ACTION);
      }
      if (seed) {
        var root = new ServiceContextScope(session, config, opener.getUser());
        root.setHostServiceId(runtime.serviceId());
        runtime.declareContextScope(root, session, opener);
      } else {
        assertNull(manager.getScope(TWIN, ServiceContextScope.class));
        assertNotNull(runtime.connectContext(config, opener));
      }
      var scope = manager.getScope(TWIN, ServiceContextScope.class);
      var twin = (DigitalTwinImpl) scope.getDigitalTwin();
      assertNotNull(twin);
      if (seed) {
        var before = REGISTRY.getCompiledBehaviorCount();
        var plain = new ArrayList<ObservationImpl>();
        for (int i=0;i<13;i++) plain.add(observation(100+i,false,null));
        assertTrue(submit(twin,scope,plain,false)>0);
        assertEquals(0, headers.get());
        assertTrue(records(db).isEmpty());
        assertTrue(submit(twin,scope,List.of(observation(90,true,AGENT)),true)<0);
        assertEquals(0, headers.get());
        var statements = declarations().getStatements();
        var model = (KimModel) statements.getFirst();
        var members = new ArrayList<ObservationImpl>();
        for (int i=0;i<13;i++) members.add(observation(i,true,null));
        var producer = InstantiationPolicyTest.observation(-1, "people", true, Geometry.UNIVERSAL);
        var outputs = InstantiationPolicyTest.batch(producer, members, null);
        outputs.bindBehavior(0, ObservationBehavior.urn(ObservationBehavior.annotation(model.getAnnotations())));
        InstantiationPlanning.prepare(outputs, scope);
        assertTrue(submit(twin,scope,members,false)>0);
        await(() -> logged("main") == 13);
        var duplicate = new ServiceContextScope(session, config, alice.getUser());
        duplicate.setHostServiceId(runtime.serviceId());
        assertNotNull(runtime.declareContextScope(duplicate, session, alice));
        assertSame(twin, duplicate.getDigitalTwin());
        assertEquals(1, headers.get());
        assertEquals(1, documents.get());
        assertEquals(1, REGISTRY.getCompiledBehaviorCount()-before);
        assertEquals(13, REGISTRY.getRegisteredAgentCount(), records(db).toString());
        var individual = members.getFirst();
        var focusedHandle = (AgentRegistry.ManagedAgent) scope.within(individual).getAgent();
        assertEquals(individual.getId(), focusedHandle.getObservationId());
        assertNull(scope.forRequest(viewer).within(individual).getAgent());
        assertNull(scope.within(plain.getFirst()).getAgent());
        assertEquals(13, members.stream().map(Observation::getId).distinct().count());
        assertTrue(documentBytes.get() > 0);
        System.out.println("13 agent members, one behavior document, UTF-8 bytes = " + documentBytes.get());
        var reading = defined((KimSymbolDefinition) statements.get(1), scope);
        reading.setHistograms(observation(42, false, MONITOR).getHistograms());
        assertTrue(submit(twin,scope,List.of(reading,observation(43,false,FINITE)),false)>0);
        await(() -> logged("main") == 15 && REGISTRY.getRegisteredAgentCount() == 14
            && records(db).stream().anyMatch(b -> b.get("state").equals("COMPLETED")));
        assertTrue(submit(twin,scope,List.of(observation(44,false,AGENT)),false)<0);
        var statuses = REGISTRY.getRegisteredAgentStatus();
        Files.write(dir.resolve("handles"),statuses.stream().map(s -> s.observationId()+" "+s.urn()).toList());
        for (var status : statuses) assertPhase(status.urn(), 2, 0);
        var watcher = defined((KimSymbolDefinition) statements.get(2), scope);
        assertEquals(true, watcher.getMetadata().get(Metadata.IM_OBSERVER_TAG));
        assertTrue(submit(twin, scope, List.of(watcher), false) > 0);
        await(() -> logged("main") == 16);
        for (var b : records(db)) assertEquals(List.of("init", "main"), effects((long) b.get("observationId")));
      } else if (interrupted) {
        // The unclaimed observation starts. The interrupted constructor stays paused.
        await(() -> logged("main") == 17);
        assertEquals(1, REGISTRY.getRegisteredAgentCount());
        assertEquals(1, headers.get());
        assertEquals(1, documents.get());
        assertEquals(16, records(db).stream().filter(b -> b.get("state").equals("PAUSED")).count());
        assertEquals(1, records(db).stream().filter(b -> b.get("state").equals("COMPLETED")).count());
        var crash = records(db).stream().filter(b -> b.get("urn").equals(INTERRUPTED)
            && b.get("state").equals("PAUSED")).findFirst().orElseThrow();
        assertTrue(crash.get("reason").toString().contains("without a clean"));
        assertEquals(List.of("interrupt"), effects((long) crash.get("observationId")));
        var claimed = REGISTRY.getRegisteredAgentStatus().getFirst();
        assertEquals(List.of("init", "main"), effects(claimed.observationId()));
        assertTrue(runtime.shutdown());
        assertEquals(0, REGISTRY.getRegisteredAgentCount());
        return;
      } else {
        assertEquals(0, REGISTRY.getRegisteredAgentCount());
        assertEquals(15, records(db).stream().filter(b -> b.get("state").equals("WAITING_AUTHORITY")).count());
        assertEquals(0, headers.get());
        var namesake = user("other-hub", "alice", runtime, resources, reasoner);
        runtime.connectContext(config, namesake);
        runtime.connectContext(config, user("", "alice", runtime, resources, reasoner));
        assertEquals(0, headers.get());
        setTwinAccess(db, "custodian", "custodian");
        runtime.connectContext(config, alice);
        await(() -> records(db).stream().filter(b -> Objects.toString(b.get("reason")).contains("not accessible")).count()==15);
        assertEquals(0, headers.get());
        setTwinAccess(db, "alice", "*");
        runtime.connectContext(config, alice);
        await(() -> records(db).stream().filter(b -> Objects.toString(b.get("reason")).contains("unavailable")).count()==15);
        assertEquals(0, REGISTRY.getRegisteredAgentCount());
        allowed.set(true);
        var first = Thread.startVirtualThread(() -> runtime.connectContext(config, alice));
        var second = Thread.startVirtualThread(() -> runtime.connectContext(config, alice));
        first.join(); second.join();
        await(() -> REGISTRY.getRegisteredAgentStatus().size()==14 && logged("resume") == 14);
        var old = new HashMap<Long,String>();
        for (var row : Files.readAllLines(dir.resolve("handles"))) {
          var fields = row.split(" ");
          old.put(Long.valueOf(fields[0]), fields[1]);
          assertNull(REGISTRY.getAgent(fields[1]));
        }
        for (var status : REGISTRY.getRegisteredAgentStatus()) {
          assertNotNull(old.get(status.observationId()));
          assertNotEquals(old.get(status.observationId()), status.urn());
          assertPhase(status.urn(), 3, 2);
          assertEquals(List.of("init", "main", "resume"), effects(status.observationId()));
        }
        var restored = REGISTRY.getRegisteredAgentStatus().getFirst();
        var ownerScope = scope.forRequest(alice);
        var target = twin.getKnowledgeGraph().getAsset(restored.observationId(), ownerScope, Observation.class);
        assertEquals(restored.urn(), ownerScope.within(target).getAgent().getUrn());
        assertEquals(3, documents.get());
        await(() -> records(db).stream().anyMatch(b -> b.get("urn").equals(CHANGED) && b.get("state").equals("PAUSED")));
        var changed = records(db).stream().filter(b -> b.get("urn").equals(CHANGED)).findFirst().orElseThrow();
        assertEquals(List.of("init", "main"), effects((long) changed.get("observationId")));
        assertTrue(changed.get("reason").toString().contains("revision changed"));
        var owner = scope.forRequest(alice);
        Probe.interruptStartup = () -> {
          var tx = twin.new TransactionImpl(Activity.of(Activity.Type.SUBMISSION), owner, RuntimeAsset.PROVENANCE_ASSET);
          tx.link(RuntimeAsset.CONTEXT_ASSET, observation(47,true,AGENT), GraphModel.Relationship.HAS_CHILD);
          // Simulate process loss after a second observation commits, before its launch callback.
          tx.afterCommit(() -> Runtime.getRuntime().halt(73));
          tx.commit();
        };
        assertTrue(submit(twin, owner, List.of(observation(46,true,INTERRUPTED)), false) > 0);
        await(() -> false);
        fail("The interrupted actor must terminate this JVM from its init action");
      }
      assertTrue(runtime.shutdown());
      assertEquals(0, REGISTRY.getRegisteredAgentCount());
      assertEquals(15, records(db).stream().filter(b -> b.get("state").equals("SUSPENDED")).count(),records(db).toString());
      assertEquals(1, records(db).stream().filter(b -> b.get("state").equals("COMPLETED")).count());
    } catch (Exception | AssertionError failure) {
      System.err.println("Persisted binding states: " + records(db));
      if (Files.exists(Probe.file)) System.err.println("Recorded lifecycle calls: " + Files.readAllLines(Probe.file));
      throw failure;
    } finally {
      management.shutdown();
    }
  }

  static void assertPhase(String urn, int phase, int restored) {
    var actor = (RuntimeAgentBase) REGISTRY.getRuntimeAgent(urn);
    var state = (Map<?,?>) actor.checkpointState().get("state");
    assertEquals(phase, state.get("phase"), state.toString());
    assertEquals(restored, state.get("restored"), state.toString());
  }

  static long logged(String action) {
    try {
      return Files.exists(Probe.file)
          ? Files.readAllLines(Probe.file).stream().filter(line -> line.endsWith(" " + action)).count() : 0;
    } catch (IOException failure) {
      throw new java.io.UncheckedIOException(failure);
    }
  }

  static void await(java.util.function.BooleanSupplier ready) throws Exception {
    long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
    while (!ready.getAsBoolean() && System.nanoTime()<deadline) Thread.sleep(25);
    assertTrue(ready.getAsBoolean());
  }

  @Test void resumesUnderOriginalAuthorityAcrossRuntimeProcesses(@TempDir Path directory) throws Exception {
    String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
    var agent = Path.of(net.bytebuddy.agent.ByteBuddyAgent.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    for (var phase : List.of("seed", "reopen", "uncertain")) {
      var arguments = directory.resolve("jvm.args");
      Files.writeString(arguments, "-Xmx640m\n-XX:ActiveProcessorCount=4\n\"-Dklab.data.directory="+directory.resolve("data").toString().replace('\\','/')
          +"\"\n\"-javaagent:"+agent.toString().replace('\\','/')+"\"\n-cp\n\""
          +cp.replace('\\','/')+"\"\n"+getClass().getName()+"\n\""+directory.toString().replace('\\','/')+"\"\n"+phase);
      var log = directory.resolve(phase+".log");
      var process = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
          "@"+arguments).redirectErrorStream(true).redirectOutput(log.toFile()).start();
      try {
        assertTrue(process.waitFor(300,TimeUnit.SECONDS), phase+" timed out");
        assertEquals(phase.equals("reopen") ? 73 : 0, process.exitValue(), Files.readString(log));
        if (phase.equals("seed")) Files.readAllLines(log).stream()
            .filter(line -> line.startsWith("13 agent members")).forEach(System.out::println);
      } finally { if (process.isAlive()) process.destroyForcibly(); }
    }
  }
}
