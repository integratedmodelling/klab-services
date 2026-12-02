import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.integratedmodelling.common.runtime.actors.AgentConsole;
import org.integratedmodelling.common.runtime.actors.AgentImpl;
import org.integratedmodelling.common.services.client.BaseServiceClient;
import org.integratedmodelling.common.services.client.engine.EngineImpl;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.actors.Agent;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.collections.Constant;
import org.integratedmodelling.klab.api.collections.DomainObject;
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
import org.integratedmodelling.klab.api.services.runtime.Message;
import org.integratedmodelling.klab.api.services.runtime.Notification;

import org.integratedmodelling.klab.configuration.ServiceConfiguration;

/** Two independent client JVMs. Run seed, restart the hosting Runtime cleanly, then run reopen. */
class ContextBehaviorLiveCheck {
  private static final List<String> TARGETS = List.of("person", "monitor", "twin");
  private static final boolean communication = Boolean.getBoolean("klab.verifyCommunication");
  private static final boolean phases = Boolean.getBoolean("klab.verifyPhases");
  private static final boolean changes = Boolean.getBoolean("klab.verifyChanges");
  private final Path file;
  private final Properties state = new Properties();
  private final UserScope user;
  private final RuntimeService runtime;
  private final ResourcesService resources;

  public static void main(String[] args) {
    try {
      if (args.length != 2 || !List.of("seed", "reopen", "cessation").contains(args[0]))
        throw new IllegalArgumentException("Expected seed, reopen or cessation and a private state file");
      if (changes && (!communication || !phases)) throw new IllegalArgumentException("The graph-change checks require communication and phase verification");
      boolean seed = args[0].equals("seed");
      var suite = new ContextBehaviorLiveCheck(Path.of(args[1]), seed);
      if (args[0].equals("cessation")) suite.verifyCessation();
      else suite.run(seed);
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
          """ + (communication ? """
            def last_commit "empty"
            def last_storm "empty"
            def last_ceased "empty"
            def last_clock "empty"
            def known_ref "empty"
            def ping_count 0
            def last_boundary "empty"
            def last_preparation "empty"
            def last_cleanup "empty"
          """ : "") + (changes ? """
            def last_join "empty"
            def last_leave "empty"
            def last_view "empty"
            def last_start "empty"
            def last_end "empty"
          """ : "") + """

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
          """ : "") + (changes ? """

          @handle(CONTEXT_COHORT_MEMBERSHIP_CHANGED)
          action membership(event):
            receipt <- [event.data.operation + "|" + event.data.cohortId + "|" + event.data.memberId + "|" + event.eventId]
            if [event.data.operation == "ADDED"] set last_join receipt
            if [event.data.operation == "REMOVED"] set last_leave receipt

          @handle(CONTEXT_PERCEPTION_CHANGED)
          action perception(event):
            set last_view [String.valueOf(event.data.previousRevision) + "|" + event.data.revision + "|" + event.data.dimensions.join(",") + "|" + event.eventId]

          @handle(CONTEXT_OCCURRENCE_BOUNDARY)
          action occurrence(event):
            receipt <- [event.data.boundary + "|" + event.data.instant + "|" + event.data.boundaryId + "|" + event.eventId]
            if [event.data.boundary == "START"] set last_start receipt
            if [event.data.boundary == "END"] set last_end receipt

          @handle(BINDING_JOINED)
          action joined:
            return last_join

          @handle(BINDING_LEFT)
          action left_cohort:
            return last_leave

          @handle(BINDING_VIEW)
          action view_revision:
            return last_view

          @handle(BINDING_STARTED)
          action occurrence_start:
            return last_start

          @handle(BINDING_ENDED)
          action occurrence_end:
            return last_end
          """ : "") + (changes && target.equals("twin") ? """

          @handle(BINDING_CHANGE_MONITOR)
          action assign_change_monitor:
            monitors <- self.agents(:kind TASK :limit 1)
            self.monitor([monitors.items.get(0).ref], CONTEXT_COHORT_MEMBERSHIP_CHANGED)
            self.monitor([monitors.items.get(0).ref], CONTEXT_OCCURRENCE_BOUNDARY)
            return "assigned"
          """ : "") + (communication ? """

          @handle(CONTEXT_OBSERVATION_COMMITTED)
          action notice_commit(event):
            set last_commit [event.eventId]

          @handle(BINDING_EVENT)
          action report_event:
            return last_commit
          """ : "") + (communication && target.equals("twin") ? """

          @handle(CONTEXT_OBSERVATION_CEASED)
          action notice_cessation(event):
            set last_ceased [event.eventId]

          @handle(CONTEXT_TIME_ADVANCED)
          action notice_clock(event):
            set last_clock [event.eventId]

          @handle({{ earth:MeteorologicalEvent }})
          action notice_storm(event):
            set last_storm [event.eventId]

          @handle(BINDING_STORM)
          action report_storm:
            return last_storm

          @handle(BINDING_CEASED)
          action report_cessation:
            return last_ceased

          @handle(BINDING_CLOCK)
          action report_clock:
            return last_clock

          @handle(BINDING_AGENT)
          action find_agent:
            peers <- self.agents(:semantics {{ society:HumanIndividual }} :handles BINDING_PHASE :limit 1)
            contact <- self.agent([peers.items.get(0).ref])
            response <- contact.ask(BINDING_PHASE, "" :timeout 8.s)
            return response

          @handle(BINDING_TASK)
          action find_task:
            peers <- self.agents(:kind TASK :handles BINDING_PHASE :limit 1)
            contact <- self.agent([peers.items.get(0).ref])
            response <- contact.ask(BINDING_PHASE, "" :timeout 8.s)
            return response
          """ : "") + (phases && target.equals("twin") ? """

          @handle({{ earth:MeteorologicalEvent }}, phase = BOTH)
          action boundary(event, phase):
            set last_boundary [phase.value + "/" + event.data.observationId]

          @handle({{ earth:MeteorologicalEvent }}, phase = BEFORE_START, offset = 1.hour)
          action prepare(event, phase):
            set last_preparation [phase.value + "/" + event.data.observationId]

          @handle({{ earth:MeteorologicalEvent }}, phase = AFTER_END, offset = 1.hour)
          action cleanup(event, phase):
            set last_cleanup [phase.value + "/" + event.data.observationId]

          @handle(BINDING_MONITORS)
          action assign_monitors:
            people <- self.agents(:handles BINDING_PHASE :limit 1)
            monitors <- self.agents(:kind TASK :limit 1)
            set known_ref [people.items.get(0).ref]
            self.monitor(known_ref, CONTEXT_OBSERVATION_COMMITTED)
            self.monitor([monitors.items.get(0).ref], CONTEXT_OBSERVATION_COMMITTED)
            return "assigned"

          @handle(BINDING_CONTACT)
          action contact_saved:
            current <- self.agent(known_ref)
            report <- current.ask(BINDING_PHASE, "" :timeout 8.s)
            return report

          @handle(BINDING_NEAREST)
          action find_nearest:
            people <- self.agents(:semantics {{ society:HumanIndividual }} :limit 1)
            nearby <- self.agents(:semantics {{ imod:Agent }} :match SUBTYPES :near [people.items.get(0).observationId] :radius 0.m :limit 1)
            return [String.valueOf(nearby.items.get(0).distance)]

          action increment_count(previous):
            return [Integer.parseInt(String.valueOf(previous)) + 1]

          @handle(BINDING_PING)
          action count_ping:
            next_count <- increment_count(ping_count)
            set ping_count next_count
            return ping_count

          @handle(BINDING_PING_COUNT)
          action report_ping_count:
            return ping_count

          @handle(BINDING_ADVANCE)
          action advance(payload):
            clock <- self.scheduler()
            return [String.valueOf(clock.advanceTo(Long.parseLong(payload)))]

          @handle(BINDING_BOUNDARY)
          action report_boundary:
            return last_boundary

          @handle(BINDING_PREPARATION)
          action report_preparation:
            return last_preparation

          @handle(BINDING_CLEANUP)
          action report_cleanup:
            return last_cleanup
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
      var previous = state.getProperty(target + ".seedUrn", state.getProperty(target + ".urn"));
      if (!seed) check(previous != null && !previous.equals(handle.getUrn()), "Expected a new incarnation for " + target);
      String phase = ask(handle,"BINDING_PHASE","");
      check((seed ? "main" : "resume").equals(phase), "Unexpected " + target + " phase " + phase);
      if (!seed) check(state.getProperty(target + ".nonce").equals(ask(handle,"BINDING_MEMORY","")), "Lost state for " + target);
      if (target.equals("twin")) check(root.getId().equals(ask(handle,"BINDING_TWIN","")), "self does not represent this context");
      String nonce = UUID.randomUUID().toString();
      check(nonce.equals(ask(handle, "BINDING_ECHO", nonce)), "Uncorrelated response for " + target);
      state.setProperty(target + ".nonce", nonce);
      if (seed) state.setProperty(target + ".seedUrn", handle.getUrn());
      else state.putIfAbsent(target + ".seedUrn", previous);
      state.setProperty(target + ".urn", handle.getUrn());
      save();
      System.out.println("LIVE_BIND target=" + target + " phase=" + phase + " handle=" + handle.getUrn() + " echoed=" + nonce);
    }
    if (communication) {
      var twin=handle(root);
      for (String kind : List.of("AGENT","TASK")) {
        var phase=ask(twin,"BINDING_"+kind,"");
        check((seed ? "main" : "resume").equals(phase),"Unexpected discovered " + kind + " phase " + phase);
        System.out.println("LIVE_COMM discovery=" + kind + " correlatedPhase=" + phase);
      }
      if (phases && Boolean.getBoolean("klab.verifyMonitoring")) {
        if (seed) check("assigned".equals(ask(twin,"BINDING_MONITORS","")),"Cannot assign the test monitors");
        check((seed ? "main" : "resume").equals(ask(twin,"BINDING_CONTACT","")), "Saved reference did not resolve");
      }
      if (Boolean.getBoolean("klab.verifyRouting")) verifyRouting(root, twin);
      if (Boolean.getBoolean("klab.verifyDistance")) {
        check(Double.parseDouble(ask(twin,"BINDING_NEAREST","")) == 0,
            "Expected the visible agent at zero distance under its parent semantics");
        System.out.println("LIVE_COMM discovery=SUBTYPES distanceMetres=0");
      }
      if (changes) {
        if (seed) check("assigned".equals(ask(twin, "BINDING_CHANGE_MONITOR", "")), "Could not grant change monitoring");
        else for (var key : List.of("BINDING_VIEW", "BINDING_STARTED", "BINDING_JOINED")) {
          check(state.getProperty(key).equals(ask(twin, key, "")), "Lost " + key + " receipt on restart");
        }
        verifyPerception(root, twin, seed);
      }
      if (!seed && phases) {
        long previousStorm=Long.parseLong(state.getProperty("storm"));
        long end=Long.parseLong(state.getProperty("end"));
        check(List.of("START/"+previousStorm,"END/"+previousStorm).contains(ask(twin,"BINDING_BOUNDARY","")),
            "The restored storm has no committed boundary state");
        advance(twin,end);
        check(("END/"+previousStorm).equals(awaitEvent(twin,"BINDING_BOUNDARY",previousStorm,"END/")), "Missing END");
        if (changes) verifyBoundary(root, twin, "END", previousStorm, end);
        advance(twin,end+3_600_000L);
        check(("AFTER_END/"+previousStorm).equals(awaitEvent(twin,"BINDING_CLEANUP",previousStorm)), "Missing restored alarm");
        System.out.println("LIVE_COMM restored pending END and AFTER_END for " + previousStorm);
      }
      int stormYear = seed ? 2014 : java.time.Instant.ofEpochMilli(Long.parseLong(state.getProperty("end", "0")))
          .atZone(java.time.ZoneOffset.UTC).getYear() + 1;
      String suffix = seed ? "Before" : "After" + Math.max(2016, stormYear);
      var observed=submit(root,"earth:Lake","lake" + suffix,null);
      String event=awaitEvent(twin,"BINDING_EVENT",observed.getId());
      check(!event.equals(state.getProperty("lastCommit")), "Expected a new durable event");
      state.setProperty("lastCommit",event);
      save();
      System.out.println("LIVE_COMM committed=" + event);
      if (phases && Boolean.getBoolean("klab.verifyMonitoring")) for (String who : List.of("person","monitor")) {
        var receiver=handle(root.within(root.getObservation(Long.parseLong(state.getProperty(who+".id")))));
        check(event.equals(awaitEvent(receiver,"BINDING_EVENT",observed.getId())),"Different event identity for " + who);
        System.out.println("LIVE_COMM monitor=" + who + " sharedEvent=" + event);
      }
      String lastPlacement = changes ? verifyJoined(root, twin, observed.getId(), event) : null;
      var storm=submit(root,"earth:Storm","storm" + suffix,seed ? 2014 : Math.max(2016, stormYear));
      String registration=awaitEvent(twin,"BINDING_STORM",storm.getId());
      System.out.println("LIVE_COMM semantic=" + registration);
      if (phases) {
        var time=org.integratedmodelling.klab.api.knowledge.observation.scale.Scale.create(storm.getGeometry()).getTime();
        long start=time.getStart().getMilliseconds(), end=time.getEnd().getMilliseconds();
        String priorClock = ask(twin, "BINDING_CLOCK", "");
        advance(twin,start-3_600_000L);
        check(("BEFORE_START/"+storm.getId()).equals(awaitEvent(twin,"BINDING_PREPARATION",storm.getId())), "Missing preparation");
        if (changes) check(lastPlacement.equals(ask(twin, "BINDING_JOINED", "")),
            "A pending occurrence disclosed its placement before START");
        advance(twin,start);
        check(("START/"+storm.getId()).equals(awaitEvent(twin,"BINDING_BOUNDARY",storm.getId(),"START/")), "Missing START");
        String clock = awaitEvent(twin, "BINDING_CLOCK", 0, root.getId() + "/", priorClock);
        System.out.println("LIVE_COMM BEFORE_START and START for " + storm.getId() + " clock=" + clock);
        if (changes) {
          verifyBoundary(root, twin, "START", storm.getId(), start);
          var visible = awaitEvent(twin, "BINDING_EVENT", storm.getId());
          verifyJoined(root, twin, storm.getId(), visible);
          System.out.println("LIVE_COMM membershipVisibleAtStart=" + visible);
        }
        if (!seed) {
          advance(twin,end);
          check(("END/"+storm.getId()).equals(awaitEvent(twin,"BINDING_BOUNDARY",storm.getId(),"END/")), "Missing END");
          if (changes) verifyBoundary(root, twin, "END", storm.getId(), end);
          advance(twin,end+3_600_000L);
          check(("AFTER_END/"+storm.getId()).equals(awaitEvent(twin,"BINDING_CLEANUP",storm.getId())), "Missing cleanup");
        }
        if (changes) for (var key : List.of("BINDING_VIEW", "BINDING_STARTED", "BINDING_JOINED"))
          state.setProperty(key, ask(twin, key, ""));
        state.setProperty("storm",Long.toString(storm.getId()));
        state.setProperty("end",Long.toString(end));
        save();
      }
    }
    if (Boolean.getBoolean("klab.verifyCessation")) {
      if (!seed && state.containsKey("cessation.event")) {
        var scope = runtime.connectContext(DigitalTwin.Configuration.builder().id(state.getProperty("cessation.context"))
            .serverUrl(runtime.getUrl()).serviceId(runtime.serviceId()).build(), user);
        var resumed = handle(scope);
        check(!resumed.getUrn().equals(state.getProperty("cessation.handle")), "Expected a new cessation monitor");
        check(state.getProperty("cessation.event").equals(ask(resumed, "BINDING_CEASED", "")),
            "The resumed context lost its committed cessation receipt");
        if (changes) check(state.getProperty("membership.removal").equals(ask(resumed, "BINDING_LEFT", "")),
            "Lost the committed membership removal on restart");
        System.out.println("LIVE_COMM restored ceased=" + state.getProperty("cessation.event"));
      }
      verifyCessation();
    }
    System.out.println("LIVE_BIND verified context=" + root.getId() + " project=" + projectName());
  }

  private Agent boundHandle(ContextScope root, String who) throws Exception {
    return handle(root.within(root.getObservation(Long.parseLong(state.getProperty(who + ".id")))));
  }

  private String verifyJoined(ContextScope root, Agent twin, long member, String observationEvent) throws Exception {
    var receipt = awaitEvent(twin, "BINDING_JOINED", member, "ADDED|");
    checkMembership(receipt, member, observationEvent);
    for (var subscriber : List.of("person", "monitor")) {
      check(receipt.equals(awaitEvent(boundHandle(root, subscriber), "BINDING_JOINED", member)),
          subscriber + " missed visible membership for " + member);
    }
    System.out.println("LIVE_COMM joined=" + receipt);
    return receipt;
  }

  private static void checkMembership(String receipt, long member, String observationEvent) {
    var fields = receipt.split("\\|", 4);
    check(fields.length == 4 && Long.parseLong(fields[1]) > 0 && Long.parseLong(fields[2]) == member,
        "Incorrect membership endpoints: " + receipt);
    String expected = observationEvent.substring(0, observationEvent.indexOf("/CONTEXT_OBSERVATION_"))
        + "/CONTEXT_COHORT_MEMBERSHIP_CHANGED/" + fields[1] + "/" + member;
    check(expected.equals(fields[3]), "Membership and observation belong to different commits: " + receipt);
  }

  private void verifyPerception(ContextScope root, Agent twin, boolean seed) throws Exception {
    long id = Long.parseLong(state.getProperty("person.id"));
    var before = runtime.getObserverGeometry(id, root).getObserver().geometry(Observation.GeometryRelationship.PERCEIVES);
    var update = new org.integratedmodelling.klab.api.services.runtime.objects.ObserverGeometryUpdate();
    update.setObserverId(id);
    update.setExpectedGeometry(before == null ? null : before.encode());
    update.setWest(33.0); update.setSouth(-8.0); update.setEast(seed ? 34.0 : 35.0); update.setNorth(-7.0);
    String old = ask(twin, "BINDING_VIEW", "");
    runtime.updateObserverGeometry(update, root);
    var receipt = awaitEvent(twin, "BINDING_VIEW", id, "", old);
    var fields = receipt.split("\\|", 4);
    check(fields.length == 4 && List.of(fields[2].split(",")).contains("SPACE")
        && fields[3].contains("/CONTEXT_PERCEPTION_CHANGED/") && Long.parseLong(fields[1]) > 0,
        "Invalid perception revision: " + receipt);
    if (!"null".equals(fields[0])) check(Long.parseLong(fields[0]) < Long.parseLong(fields[1]), "Perception did not advance");
    check(receipt.equals(awaitEvent(boundHandle(root,"person"), "BINDING_VIEW", id, "", old)), "Observer missed its own perception");
    check("empty".equals(ask(boundHandle(root,"monitor"), "BINDING_VIEW", "")), "Unassigned task received another observer's perception");
    System.out.println("LIVE_COMM perception=" + receipt + " own=true passiveExcluded=true");
  }

  private void verifyBoundary(ContextScope root, Agent twin, String phase, long observation, long instant) throws Exception {
    String key = phase.equals("START") ? "BINDING_STARTED" : "BINDING_ENDED";
    String receipt = awaitEvent(twin, key, observation, phase + "|" + instant + "|");
    var fields = receipt.split("\\|", 4);
    check(fields.length == 4 && !fields[2].isBlank() && receipt.contains("/CONTEXT_OCCURRENCE_BOUNDARY/" + phase + "/"),
        "Missing scheduler boundary identity: " + receipt);
    check(receipt.equals(awaitEvent(boundHandle(root,"person"), key, observation)), "Person missed visible occurrence boundary");
    check(receipt.equals(awaitEvent(boundHandle(root,"monitor"), key, observation)), "Task missed granted occurrence boundary");
    System.out.println("LIVE_COMM occurrence=" + receipt);
  }

  private Observation submit(ContextScope root,String semantics,String name,Integer year) throws Exception {
    var values=new java.util.LinkedHashMap<String,Object>();
    values.put("namespace",namespace());
    values.put("name",name);
    values.put("semantics",semantics);
    values.put("space",java.util.Map.of("shape","EPSG:4326 POLYGON((33 -7,33.01 -7,33.01 -7.01,33 -7.01,33 -7))"));
    if (year != null) values.put("time",java.util.Map.of("year",year));
    var draft=new Observation.NaiveBuilder(values,root).make();
    check(!draft.isEmpty(),"Cannot build " + name + " " + draft.getNotifications());
    var result=runtime.submit(draft,root.withResolutionConstraints(
        ResolutionConstraint.of(ResolutionConstraint.Type.DoNotCreateDefaultObserver,true),
        ResolutionConstraint.of(ResolutionConstraint.Type.ResolutionProject,projectName()),
        ResolutionConstraint.of(ResolutionConstraint.Type.ResolutionNamespace,namespace()+".observations"))).get(3,TimeUnit.MINUTES);
    check(result!=null && !result.isEmpty(),"Cannot resolve " + name + " " + (result==null ? "" : result.getNotifications()));
    return result;
  }

  /** Exercise Data.Builder.cease under a testcase's private fixture permit and read the host's receipt. */
  private void verifyCessation() throws Exception {
    check(prefix() != null && runtime.serviceId().equals(state.getProperty("runtime")),
        "Cessation requires a seeded project and its original hosting Runtime");

    var template = Path.of("tools/validation/context-behavior-cessation.kactors.template");
    var fixture = Files.createTempFile("context-behavior-cessation-", ".kactors");
    KActorsBehavior behavior;
    try {
      Files.writeString(fixture, Files.readString(template).formatted(namespace(), projectName()));
      behavior = resources.parseAsset(fixture.toUri().toURL(), KActorsBehavior.class, user);
    } finally {
      Files.deleteIfExists(fixture);
    }
    check(behavior != null, "Could not parse the modeled-cessation testcase");
    var testcase = (AgentImpl) runtime.createAgent(behavior, "Modeled cessation verification",
        EnumSet.of(RuntimeAgent.CompilationOptions.DO_NOT_START), user.getUserSession(runtime));
    check(testcase != null && testcase.isViable() && testcase.isMessagingConnected(),
        "Cannot connect to the cessation testcase: " + (testcase == null ? "missing handle" : testcase.getNotifications()));
    var target = new CompletableFuture<String[]>();
    var done = new CompletableFuture<DomainObject>();
    try (var console = new AgentConsole(testcase);
         var output = console.onOutput(chunk -> {
           var line = chunk.text().strip();
           if (line.startsWith("CEASED_TARGET ")) target.complete(line.split("\\s+"));
           if (line.startsWith("CEASED_")) System.out.println(line);
         });
         var listener = testcase.addMessageListener(message -> {
           if (message.getMessageType() != Message.MessageType.CustomAgentMessage) return;
           var event = message.getPayload(RuntimeAgent.CustomMessage.class);
           if (event != null && event.type() != null
               && RuntimeAgent.TestMessageType.TEST_FINISHED.messageClass().equals(event.type().getValue())
               && event.payload() instanceof DomainObject report
               && "observe_cessation".equals(report.get("urn"))) done.complete(report);
         })) {
      check(testcase.start(), "Could not start the modeled-cessation testcase");
      // The exact committed input is a literal in the model admitted by Resources and the Reasoner.
      var data = target.get(2, TimeUnit.MINUTES);
      check(data.length == 3, "Missing modeled-cessation location");
      long retiring = Long.parseLong(data[2]);
      check(retiring > 0, "Cessation requires a permanent observation ID");
      var models = new KimNamespaceImpl();
      String suffix = data[2].chars().mapToObj(c -> String.valueOf((char) ('a' + c - '0')))
          .collect(java.util.stream.Collectors.joining());
      models.setUrn(namespace() + ".cessation" + suffix);
      models.setProjectName(projectName());
      models.setSourceCode("""
          private namespace %s version 1.0;
          private model geography:Elevation in m using klab.tests.fixtures.ceaseid(target = %d);
          """.formatted(models.getUrn(), retiring));
      accepted(resources.submit(models, ResourcesService.SubmissionMode.ADD, user));
      check(resources.retrieve(models.getUrn(), KimNamespace.class, user) != null,
          "The exact-input model was not published");
      check("true".equals(ask(testcase, "BINDING_CESSATION_MODEL", models.getUrn())),
          "The testcase did not accept the published model");
      var report = done.get(3, TimeUnit.MINUTES);
      check(Boolean.TRUE.equals(report.get("outcome")) &&
          report.get("assertionsPassed") instanceof Number count && count.intValue() == 4,
          "The modeled-cessation testcase failed: " + report.get("stacktrace"));
      var scope = runtime.connectContext(DigitalTwin.Configuration.builder().id(data[1])
          .serverUrl(runtime.getUrl()).serviceId(runtime.serviceId()).build(), user);
      var root = handle(scope);
      var receipt = awaitEvent(root, "BINDING_CEASED", Long.parseLong(data[2]));
      check(receipt.contains("/CONTEXT_OBSERVATION_CEASED/"), "Unexpected cessation receipt " + receipt);
      if (changes) {
        var removed = awaitEvent(root, "BINDING_LEFT", retiring, "REMOVED|");
        checkMembership(removed, retiring, receipt);
        state.setProperty("membership.removal", removed);
        System.out.println("LIVE_COMM left=" + removed);
      }
      state.setProperty("cessation.context", data[1]);
      state.setProperty("cessation.event", receipt);
      state.setProperty("cessation.handle", root.getUrn());
      save();
      System.out.println("LIVE_COMM ceased=" + receipt + " handle=" + root.getUrn());
    } finally {
      testcase.disconnect();
    }
  }

  private static void verifyRouting(ContextScope root, Agent host) throws Exception {
    var listener = new AgentImpl();
    listener.setUrn(host.getUrn());
    listener.setViable(true);
    var requestsSeen = new java.util.concurrent.atomic.AtomicInteger();
    var statusReports = new java.util.concurrent.CountDownLatch(1);
    try (var subscription = listener.addMessageListener(message -> {
      switch (message.getMessageType()) {
        case CustomAgentMessage, AgentStartRequested, AgentStopRequested, AgentStatusRequested -> requestsSeen.incrementAndGet();
        case AgentStatusChanged -> statusReports.countDown();
        default -> { }
      }
    })) {
      // Scope lookups reuse the cached handle. Attach a distinct observer on the same exchange.
      check(listener.connect(root), "Could not attach the second AMQP client");
      try {
        long initial = Long.parseLong(ask(host, "BINDING_PING_COUNT", ""));
        check(Long.parseLong(ask(host,"BINDING_PING","ask")) == initial + 1, "One ask should run one handler");
        host.tell(new RuntimeAgent.CustomMessage(Constant.create("BINDING_PING"), "tell"));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        long count;
        do {
          count = Long.parseLong(ask(host,"BINDING_PING_COUNT",""));
          if (count == initial + 2) break;
          Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        check(count == initial + 2, "One tell should run one handler");
        check(Long.parseLong(ask(host,"BINDING_PING_COUNT","")) == initial + 2, "A reply reentered the handler");
        check(statusReports.await(10,TimeUnit.SECONDS), "Second listener did not receive a host status report");
        check(requestsSeen.get() == 0, "A protocol request or reply reached a client listener");
        System.out.println("LIVE_COMM routing=1tell+1ask handlerCalls=2 clientEchoes=0 statusReceived=true");
      } finally { listener.disconnect(); }
    }
  }

  private static void advance(Agent twin,long time) throws Exception {
    // A modeled advance can execute native transactions and revalidate the retained Reasoner cycle.
    String response = twin.ask(new RuntimeAgent.CustomMessage(Constant.create("BINDING_ADVANCE"), Long.toString(time)),
        String.class, Duration.ofMinutes(2)).get(125, TimeUnit.SECONDS);
    check("true".equals(response), "Modeled advance failed at " + time);
  }

  private static String awaitEvent(Agent target,String type,long observationId) throws Exception {
    return awaitEvent(target,type,observationId,"");
  }

  private static String awaitEvent(Agent target,String type,long observationId,String prefix) throws Exception {
    return awaitEvent(target, type, observationId, prefix, null);
  }

  private static String awaitEvent(Agent target, String type, long observationId, String prefix,
      String previous) throws Exception {
    long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(35);
    String last=null;
    do {
      last=ask(target,type,"");
      if (last != null && !last.equals(previous) && last.startsWith(prefix)
          && last.endsWith("/" + observationId)) return last;
      Thread.sleep(100);
    } while (System.nanoTime()<deadline);
    throw new IllegalStateException("Missing " + type + " for " + observationId + ", last " + last);
  }

  private static Agent handle(ContextScope scope) throws InterruptedException {
    // Reopening a host can also recompile other persistent bindings for this principal.
    long end = System.nanoTime() + TimeUnit.MINUTES.toNanos(6);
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
