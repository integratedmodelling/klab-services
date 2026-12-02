import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.integratedmodelling.common.runtime.actors.AgentImpl;
import org.integratedmodelling.common.services.client.BaseServiceClient;
import org.integratedmodelling.common.services.client.engine.EngineImpl;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.actors.Agent;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.collections.Constant;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.organization.impl.ProjectImpl;
import org.integratedmodelling.klab.api.knowledge.organization.impl.WorkspaceImpl;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.lang.kactors.impl.KActorsBehaviorImpl;
import org.integratedmodelling.klab.api.lang.kim.KimNamespace;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;
import org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.*;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.runtime.Notification;

import org.integratedmodelling.klab.configuration.ServiceConfiguration;

/** Two independent client JVMs. Run seed, restart the hosting Runtime cleanly, then run reopen. */
class ContextBehaviorLiveCheck {
  private static final List<String> TARGETS = List.of("person", "monitor", "twin");
  private final Path file;
  private final Properties state = new Properties();
  private final UserScope user;
  private final RuntimeService runtime;
  private final ResourcesService resources;

  public static void main(String[] args) {
    try {
      if (args.length != 2 || !List.of("seed", "reopen").contains(args[0]))
        throw new IllegalArgumentException("Expected seed or reopen and a private state file");
      boolean seed = args[0].equals("seed");
      new ContextBehaviorLiveCheck(Path.of(args[1]), seed).run(seed);
      System.exit(0);
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
  }

  private ContextBehaviorLiveCheck(Path file, boolean seed) throws Exception {
    this.file = file;
    if (Files.exists(file)) try (var in = Files.newInputStream(file)) { state.load(in); }
    ServiceConfiguration.injectInstantiators();
    user = new EngineImpl(null, null).authenticate();
    var federation = Klab.INSTANCE.getFederationData(user.getUser());
    check(user.getUser().isAuthenticated() && !user.getUser().isAnonymous() && federation != null
        && !org.integratedmodelling.klab.api.identities.Federation.LOCAL_FEDERATION_ID.equals(federation.getId())
        && federation.getBroker() != null, "A federated authenticated client is required");
    runtime = local(RuntimeService.class);
    resources = local(ResourcesService.class);
    var peers = List.of(runtime, resources, local(Reasoner.class), local(Resolver.class));
    // Creation uses the normal headless scope advertisement. Reopen exercises RuntimeClient's handshake.
    if (seed) check(((BaseServiceClient) runtime).notifyScope(BaseServiceClient.scopeNotification(user, peers)),
        "Runtime did not acknowledge the service topology");
  }

  private <T extends KlabService> T local(Class<T> type) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(6);
    do {
      for (T service : user.getServices(type)) {
        if (service.getUrl() != null && InetAddress.getByName(service.getUrl().getHost()).isLoopbackAddress()
            && service.status().isOperational()) return service;
      }
      Thread.sleep(1000);
    } while (System.nanoTime() < deadline);
    throw new IllegalStateException(type.getSimpleName() + " is not operational on localhost");
  }

  private static void check(boolean condition, String reason) {
    if (!condition) throw new IllegalStateException(reason);
  }

  private void save() throws Exception {
    try (var out = Files.newOutputStream(file)) { state.store(out, "Test-owned twin and public actor handles"); }
  }

  private String prefix() { return state.getProperty("prefix"); }

  private String projectName() { return prefix() + ".project"; }

  // k.IM namespace components use letters. Keep the UUID entropy for concurrent live runs.
  private String namespace() {
    var name = new StringBuilder();
    for (char c : prefix().toCharArray()) name.append(c >= '0' && c <= '9' ? (char) ('g' + c - '0') : c);
    return name.toString();
  }

  private void publish() {
    var workspace = new WorkspaceImpl();
    workspace.setUrn(prefix());
    accepted(resources.submit(workspace, ResourcesService.SubmissionMode.ADD, user));
    var project = new ProjectImpl();
    project.setUrn(prefix() + "/" + projectName());
    accepted(resources.submit(project, ResourcesService.SubmissionMode.ADD, user));
    for (String target : TARGETS) {
      String urn = namespace() + "." + target;
      if (resources.retrieve(urn, KActorsBehavior.class, user) != null) continue;
      boolean task = target.equals("monitor");
      var behavior = new KActorsBehaviorImpl();
      behavior.setUrn(urn);
      behavior.setProjectName(projectName());
      behavior.setBehaviorType(task ? KActorsBehavior.Type.TASK : KActorsBehavior.Type.BEHAVIOR);
      behavior.setSourceCode((task ? "task " : "behavior ") + urn + """

            "Federated binding verification"
            version 1.0

          action init:
            def remembered "fresh"
            def phase "init"

          action main:
            set phase "main"
          """ + (task ? "  fire 1\n" : "") + """

          action resume:
            set phase "resume"

          @handle(BINDING_PHASE)
          action report_phase:
            return phase

          @handle(BINDING_MEMORY)
          action report_memory:
            return remembered

          @handle(BINDING_ECHO)
          action echo(payload):
            set remembered payload
            return remembered
          """ + (target.equals("twin") ? """

          @handle(BINDING_TWIN)
          action identify_context:
            owned <- self.scope()
            return [owned.id]
          """ : ""));
      accepted(resources.submit(behavior, ResourcesService.SubmissionMode.ADD, user));
      check(resources.retrieve(urn, KActorsBehavior.class, user) != null, "Resources did not publish " + urn);
    }
    var namespace = new KimNamespaceImpl();
    namespace.setUrn(namespace() + ".observations");
    if (resources.retrieve(namespace.getUrn(), KimNamespace.class, user) != null) return;
    namespace.setProjectName(projectName());
    namespace.setSourceCode("""
        private namespace %1$s.observations;
        @bind(%1$s.person)
        define observer person as {
          semantics: society:HumanIndividual
          space: { shape: "EPSG:4326 POLYGON((33 -7,33.02 -7,33.02 -7.02,33 -7.02,33 -7))" }
        };
        @bind(%1$s.monitor)
        define observation monitor as {
          semantics: earth:Region
          space: { shape: "EPSG:4326 POLYGON((33 -7,33.02 -7,33.02 -7.02,33 -7.02,33 -7))" }
        };
        """.formatted(namespace()));
    accepted(resources.submit(namespace, ResourcesService.SubmissionMode.ADD, user));
  }

  private static void accepted(List<ResourceSet> changes) {
    check(changes != null, "Missing authoring response");
    for (var change : changes) for (var message : change.getNotifications()) {
      check(message.getLevel() != Notification.Level.Error, message.getMessage());
    }
  }

  private void run(boolean seed) throws Exception {
    if (seed && prefix() == null) {
      state.setProperty("prefix", "bindingcheck.r" + UUID.randomUUID().toString().replace("-", "").substring(0,12));
      save();
    }
    check(prefix() != null, "Missing seed record");
    ContextScope root;
    if (seed && !state.containsKey("context")) {
      publish();
      var request = DigitalTwin.Configuration.builder().name(prefix()).behaviorUrn(namespace() + ".twin")
          .serverUrl(runtime.getUrl()).serviceId(runtime.serviceId()).persistence(Persistence.EXPLICIT_ACTION).build();
      root = user.getUserSession(runtime).createContext(request);
      check(root != null && root.getId() != null, "Context creation failed");
      state.setProperty("runtime", runtime.serviceId());
      state.setProperty("context", root.getId());
      save();
    } else {
      root = runtime.connectContext(DigitalTwin.Configuration.builder().id(state.getProperty("context"))
          .serverUrl(runtime.getUrl()).serviceId(runtime.serviceId()).build(), user);
    }
    check(runtime.serviceId().equals(state.getProperty("runtime")), "Unexpected hosting Runtime");
    check(root != null && (namespace() + ".twin").equals(root.getConfiguration().getBehaviorUrn()), "Missing persisted context behavior");
    var namespace = resources.retrieve(namespace() + ".observations", KimNamespace.class, user);
    check(namespace != null, "Published k.IM definitions are unavailable");
    for (String target : TARGETS) {
      ContextScope focused = root;
      if (!target.equals("twin")) {
        var key = target + ".id";
        if (!state.containsKey(key)) {
          check(seed, "Missing observation ID for " + target);
          var definition = namespace.getStatements().stream().filter(s -> s instanceof KimSymbolDefinition
              && s.getUrn().endsWith("." + target)).map(KimSymbolDefinition.class::cast).findFirst().orElseThrow();
          var observation = new Observation.NaiveBuilder(definition, root).make();
          check(!observation.isEmpty(), "Cannot build " + target + ": " + observation.getNotifications());
          var result = runtime.submit(observation, root.withResolutionConstraints(
              ResolutionConstraint.of(ResolutionConstraint.Type.DoNotCreateDefaultObserver, true))).get(4, TimeUnit.MINUTES);
          check(result != null && !result.isEmpty() && result.getId() > 0, "Observation submission failed for " + target);
          state.setProperty(key, Long.toString(result.getId()));
          save();
        }
        var observation = root.getObservation(Long.parseLong(state.getProperty(key)));
        check(observation != null && !observation.isEmpty(), "Missing committed " + target);
        check(observation.getObservable().is(SemanticType.AGENT) == target.equals("person"),
            "Unexpected agent semantics for " + target);
        focused = root.within(observation);
      }
      var handle = handle(focused);
      check((namespace() + "." + target).equals(handle.getBehaviorUrn()), "Wrong behavior for " + target);
      var previous = state.getProperty(target + ".urn");
      if (!seed) check(previous != null && !previous.equals(handle.getUrn()), "Expected a new incarnation for " + target);
      String phase = ask(handle,"BINDING_PHASE","");
      check((seed ? "main" : "resume").equals(phase), "Unexpected " + target + " phase " + phase);
      if (!seed) check(state.getProperty(target + ".nonce").equals(ask(handle,"BINDING_MEMORY","")), "Lost state for " + target);
      if (target.equals("twin")) check(root.getId().equals(ask(handle,"BINDING_TWIN","")), "self does not represent this context");
      String nonce = UUID.randomUUID().toString();
      check(nonce.equals(ask(handle, "BINDING_ECHO", nonce)), "Uncorrelated response for " + target);
      state.setProperty(target + ".nonce", nonce);
      state.setProperty(target + ".urn", handle.getUrn());
      save();
      System.out.println("LIVE_BIND target=" + target + " phase=" + phase + " handle=" + handle.getUrn() + " echoed=" + nonce);
    }
    System.out.println("LIVE_BIND verified context=" + root.getId() + " project=" + projectName());
  }

  private static Agent handle(ContextScope scope) throws InterruptedException {
    long end = System.nanoTime() + TimeUnit.MINUTES.toNanos(2);
    do {
      var candidate = scope.getAgent();
      if (candidate instanceof AgentImpl peer && peer.isAlive() && peer.isMessagingConnected()) return peer;
      Thread.sleep(250);
    } while (System.nanoTime() < end);
    throw new IllegalStateException("No live AMQP handle for " + scope.getId());
  }

  private static String ask(Agent handle, String name, String payload) throws Exception {
    return handle.ask(new RuntimeAgent.CustomMessage(Constant.create(name), payload), String.class,
        Duration.ofSeconds(15)).get(20, TimeUnit.SECONDS);
  }
}
