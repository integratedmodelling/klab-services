import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.integratedmodelling.common.runtime.actors.AgentConsole;
import org.integratedmodelling.common.services.client.BaseServiceClient;
import org.integratedmodelling.common.services.client.ServiceClientCatalog;
import org.integratedmodelling.common.services.client.engine.EngineImpl;
import org.integratedmodelling.common.services.client.engine.ServiceMonitor;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.collections.Constant;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.organization.impl.ProjectImpl;
import org.integratedmodelling.klab.api.knowledge.organization.impl.WorkspaceImpl;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.lang.kactors.impl.KActorsBehaviorImpl;
import org.integratedmodelling.klab.api.lang.kim.KimNamespace;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;
import org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.services.*;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;

/** Authored private namespace, real service clients, fresh twin and a k.Actors handle round trip. */
public class ObservationTableLiveCheck {
  private static void require(boolean ok, String failure) {
    if (!ok) throw new IllegalStateException(failure);
  }
  private static void accepted(List<ResourceSet> changes) {
    require(changes != null && !changes.isEmpty(), "Missing Resources publication");
    for (var change : changes) for (var message : change.getNotifications())
      require(message.getLevel() != Notification.Level.Error, message.getMessage());
  }

  public static void main(String[] args) {
    try { run(args); System.exit(0); }
    catch (Throwable failure) { failure.printStackTrace(); System.exit(1); }
  }

  private static void run(String[] args) throws Exception {
    ServiceConfiguration.injectInstantiators();
    var peers = new ArrayList<KlabService>();
    class CheckEngine extends EngineImpl {
      ServiceMonitor selected;
      CheckEngine() { super(null, null); }
      @Override public ServiceMonitor getServiceMonitor() {
        return selected == null ? super.getServiceMonitor() : selected;
      }
    }
    var engine = new CheckEngine();
    var user = engine.authenticate();
    require(user.getUser().isAuthenticated() && !user.getUser().isAnonymous(), "Authenticated engine required");
    var catalog = ServiceClientCatalog.INSTANCE;
    var urls = args.length == 0 ? new String[] {"http://127.0.0.1:8094/runtime", "http://127.0.0.1:8093/resolver",
        "http://127.0.0.1:8092/resources", "http://127.0.0.1:8091/reasoner"} : args;
    var runtime = catalog.getService(URI.create(urls[0]).toURL(), engine.getSettings(), user, RuntimeService.class);
    var resolver = catalog.getService(URI.create(urls[1]).toURL(), engine.getSettings(), user, Resolver.class);
    var resources = catalog.getService(URI.create(urls[2]).toURL(), engine.getSettings(), user, ResourcesService.class);
    var reasoner = catalog.getService(URI.create(urls[3]).toURL(), engine.getSettings(), user, Reasoner.class);
    peers.addAll(List.of(runtime, resolver, resources, reasoner));
    for (var service : peers) {
      long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(2);
      while (!service.status().isOperational() && System.nanoTime() < deadline) Thread.sleep(1000);
      require(service.status().isOperational(), "Unavailable " + service.getUrl());
    }
    engine.selected = new ServiceMonitor(user, engine.getSettings(), false, List.of(), null, null) {
      @Override public <T extends KlabService> List<T> getServices(Class<T> cls) {
        return peers.stream().filter(cls::isInstance).map(cls::cast).toList();
      }
    };
    var topology = BaseServiceClient.scopeNotification(user, peers);
    for (var peer : peers) {
      require(((BaseServiceClient) peer).notifyScope(topology), "Could not advertise twin host to " + peer.getUrl());
    }
    String ns = "tablecheck." + UUID.randomUUID().toString().replace("-", "").substring(0,12)
        .chars().mapToObj(c -> Character.toString((char)(c >= '0' && c <= '9' ? 'g'+c-'0' : c)))
        .reduce("", String::concat);
    boolean reuseNamespace = System.getProperty("klab.tableCheckNamespace") != null;
    if (reuseNamespace) ns = System.getProperty("klab.tableCheckNamespace");
    String projectName = ns + ".project", urn = ns + ".dependency_counts";
    var behaviorUrn = ns + ".verify";
    var twinId = System.getProperty("klab.tableCheckTwin");
    org.integratedmodelling.klab.api.scope.ContextScope root;
    Observation area;
    var flags = ResolutionConstraint.of(ResolutionConstraint.Type.DoNotCreateDefaultObserver, true);
    if (twinId != null) {
      require(reuseNamespace && twinId.startsWith("tablecheck-"), "Expected the fixture namespace and twin");
      root = runtime.connectContext(DigitalTwin.Configuration.builder().id(twinId)
          .serverUrl(runtime.getUrl()).serviceId(runtime.serviceId()).build(), user);
      require(root != null && behaviorUrn.equals(root.getConfiguration().getBehaviorUrn()), "Wrong verification twin");
      area = root.getObservation(Long.getLong("klab.tableCheckBearer", 0));
    } else {
      publishFixture(resources, user, ns, projectName, urn, reuseNamespace);
      var config = DigitalTwin.Configuration.builder().name(ns).behaviorUrn(behaviorUrn)
          .serverUrl(runtime.getUrl()).serviceId(runtime.serviceId()).persistence(Persistence.EXPLICIT_ACTION).build();
      var sessionName = "tablecheck-" + UUID.randomUUID().toString().substring(0, 8);
      var session = new org.integratedmodelling.common.services.client.scope.ClientSessionScope(
          (org.integratedmodelling.common.services.client.scope.ClientUserScope) user, sessionName, runtime).withId(sessionName);
      require(sessionName.equals(runtime.declareSessionScope(session, user, null)), "Cannot create isolated test session");
      root = session.createContext(config);
      var published = resources.retrieve(ns, KimNamespace.class, user);
      String regionUrn = ns + ".region";
      var region = published.getStatements().stream().filter(k -> regionUrn.equals(k.getUrn()))
          .map(KimSymbolDefinition.class::cast).findFirst().orElseThrow();
      area = runtime.submit(new Observation.NaiveBuilder(region, root).make(), root.withResolutionConstraints(flags))
          .get(3, TimeUnit.MINUTES);
    }
    require(!area.isEmpty() && area.getId() > 0, "Region failed " + area.getNotifications());
    var focus = root.within(area).withResolutionConstraints(flags);
    System.out.println("LIVE_TABLE_BEARER twin=" + root.getId() + " id=" + area.getId()
        + " observable=" + area.getObservable().getUrn() + " locations=" + area.getGeometry().size());
    long start = System.nanoTime();
    var target = engine.observeTable(urn, focus).get(4, TimeUnit.MINUTES);
    require(target != null && target.getId() > 0 && target.getResolvedCoverage() > 0,
        "Table resolution failed " + (target == null ? "" : target.getNotifications()));
    var result = runtime.readTable(target.getId(), focus).get(2, TimeUnit.MINUTES);
    long elapsed = System.nanoTime() - start;
    var graph = focus.getDigitalTwin().getKnowledgeGraph();
    var sources = graph.getLinks(target, GraphModel.Relationship.Direction.INCOMING, focus, GraphModel.Relationship.AFFECTS);
    require(sources.stream().map(link -> link.source().getId()).sorted().toList().equals(result.inputs().stream()
        .map(input -> input.observationId()).sorted().toList()), "Graph edges differ from reported input IDs");
    require(result.definition().equals(urn) && result.inputs().size() == 2 && result.planId() > 0
        && result.inputs().stream().anyMatch(i -> i.aliases().containsAll(List.of("impedance", "resistance")))
        && result.inputs().stream().anyMatch(i -> i.aliases().equals(List.of("conductance")))
        && result.locations() > 0 && result.root().cells().getLast().table().cells().getFirst().scalar()
            .integerValue() == result.locations(), "Unexpected model ports or nested count " + result);
    System.out.println("LIVE_TABLE twin="+root.getId()+" model="+urn+" observation="+target.getId()
        +" actuator="+result.planId()+" ports="+result.inputs().stream().map(input ->
            input.aliases() + "=" + input.observable() + "#" + input.observationId()).toList()+" locations="+result.locations()
        +" elapsedMs="+elapsed/1_000_000);
    var handle = root.getAgent();
    long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(2);
    while (!(handle instanceof org.integratedmodelling.common.runtime.actors.AgentImpl peer && peer.isAlive() && peer.isMessagingConnected())
        && System.nanoTime() < deadline) {
      Thread.sleep(250);
      handle = root.getAgent();
    }
    require(handle instanceof org.integratedmodelling.common.runtime.actors.AgentImpl peer
        && peer.isAlive() && peer.isMessagingConnected(), "Verification context behavior is unavailable");
    var printed = new CompletableFuture<String>();
    String rendered;
    try (var console = new AgentConsole(handle);
        var listener = console.onOutput(output -> {
          if (output.stream() == RuntimeAgent.ConsoleMessageType.STDOUT && output.text().contains("Measurement coverage"))
            printed.complete(output.text());
        })) {
      rendered = handle.ask(new RuntimeAgent.CustomMessage(Constant.create("TABLE_CHECK"), Long.toString(area.getId())),
          String.class, Duration.ofMinutes(3)).get(4, TimeUnit.MINUTES);
      System.out.print(printed.get(30, TimeUnit.SECONDS));
    }
    require(rendered != null && rendered.contains("\n--CSV--\n"), "Context did not return both table formats");
    String[] sections = rendered.split("\n--MARKDOWN--\n", 2);
    require(sections.length == 2, "Missing handle snapshot");
    String[] ids = sections[0].split(",");
    require(ids.length == 3 && Long.parseLong(ids[0]) > 0
        && Long.parseLong(ids[1]) == result.inputs().get(0).observationId()
        && Long.parseLong(ids[2]) == result.inputs().get(1).observationId(), "Handle did not reuse the model inputs");
    String[] formats = sections[1].split("\n--CSV--\n", 2);
    require(formats.length == 2 && printed.join().stripTrailing().equals(formats[0].stripTrailing())
        && formats[0].contains("Measurement coverage") && formats[0].contains("| High | 9 |")
        && formats[1].contains(",conductance,") && formats[1].contains(",VALUE,"),
        "Unexpected core.table Markdown or CSV: " + rendered);
    System.out.println("LIVE_TABLE_HANDLE core.table actuator=" + ids[0] + " sources=" + ids[1] + "," + ids[2]
        + " markdownBytes="
        + formats[0].getBytes(java.nio.charset.StandardCharsets.UTF_8).length + " csvBytes="
        + formats[1].getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
  }

  private static void publishFixture(ResourcesService resources, org.integratedmodelling.klab.api.scope.UserScope user,
      String ns, String projectName, String urn, boolean reuseNamespace) throws Exception {
    if (!reuseNamespace) {
      var workspace = new WorkspaceImpl();
      workspace.setUrn(ns);
      accepted(resources.submit(workspace, ResourcesService.SubmissionMode.ADD, user));
      var project = new ProjectImpl();
      project.setUrn(ns + "/" + projectName);
      accepted(resources.submit(project, ResourcesService.SubmissionMode.ADD, user));
    }
    var publish = reuseNamespace ? ResourcesService.SubmissionMode.UPDATE : ResourcesService.SubmissionMode.ADD;
    var namespace = new KimNamespaceImpl();
    namespace.setProjectName(projectName);
    namespace.setUrn(ns);
    String example = Files.readString(Path.of("tools/validation/observation-table.kim"));
    namespace.setSourceCode(example.replace("namespace reports.electrical;", "namespace " + ns + ";"));

    var behavior = new KActorsBehaviorImpl();
    behavior.setUrn(ns + ".verify");
    behavior.setProjectName(projectName);
    behavior.setBehaviorType(KActorsBehavior.Type.BEHAVIOR);
    behavior.setSourceCode("""
        behavior %s.verify
          "Observation table verification"
          version 1.0

        @handle(TABLE_CHECK)
        action inspect(payload):
          context_scope <- self.scope()
          report <- self.table("%s" :within [context_scope.getObservation(Long.parseLong(payload))] +print)
          snapshot <- report.result()
          markdown <- report.markdown()
          csv <- report.csv()
          return [snapshot.planId().toString() + "," + snapshot.inputs().get(0).observationId() + "," + snapshot.inputs().get(1).observationId() + "\\n--MARKDOWN--\\n" + markdown + "\\n--CSV--\\n" + csv]
        """.formatted(ns, urn));
    if (reuseNamespace) {
      require(ns.matches("tablecheck\\.[a-p]{12}") && resources.lockProject(projectName, user),
          "Expected a lockable table verification project");
    }
    try {
      accepted(resources.submit(namespace, publish, user));
      accepted(resources.submit(behavior, publish, user));
    } finally {
      if (reuseNamespace) resources.unlockProject(projectName, user);
    }
  }
}
