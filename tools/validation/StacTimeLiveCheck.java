import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.integratedmodelling.common.knowledge.ResourceGeometry;
import org.integratedmodelling.common.services.client.engine.EngineImpl;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.data.*;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.kim.KimNamespace;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.*;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.storage.TemporalHistory;

/** Run with stac_time_fixture.py against the four local services and the VXII staging project. */
class StacTimeLiveCheck {
  static final String PROJECT = "klab.staging.vxii";
  static final long JAN1 = 1735689600000L, DAY = 86400000L;
  // Keep the entire name alphabetic for both the namespace and resource URN grammars.
  final String id = "timecheck" + UUID.randomUUID().toString().substring(0, 8).chars()
      .map(c -> 'a' + Character.digit(c, 16))
      .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append);
  final List<String> assets = new ArrayList<>(), namespaces = new ArrayList<>();
  ResourcesService resources;
  RuntimeService runtime;
  UserScope user;
  String server;

  static void check(boolean ok, String message) {
    if (!ok) throw new IllegalStateException(message);
  }

  static void accepted(List<ResourceSet> results) {
    check(results != null && !results.isEmpty(), "Missing Resources result");
    for (var set : results) for (var notification : set.getNotifications())
      check(notification.getLevel() != Notification.Level.Error, notification.getMessage());
  }

  String publish(String name, String collection, String policy) throws Exception {
    var descriptor = Resource.builder("local:staging:" + id + ":" + name)
        .withResourceVersion(Version.create("1.0.0")).withResourceTimestamp(System.currentTimeMillis())
        .withLocalName(name).withServiceId(resources.serviceId()).withAdapterType("stac")
        .withType(Artifact.Type.NUMBER)
        .withGeometry(Geometry.create("T1{ttype=grid,tstart=" + JAN1 + ",tunit=day,tscope=1,tpolicy="
            + policy + "}S2(16,16){bbox=[10 12 20 22],proj=EPSG:4326}"))
        .withParameter("collection", server + "/" + collection + "/collection.json")
        .withParameter("asset", "data");
    if (policy.equals("physical")) descriptor.withParameter("sampleDuration", "P1D");
    var results = resources.submit(descriptor.build(), ResourcesService.SubmissionMode.ADD, user);
    accepted(results);
    var urn = results.getFirst().getResources().getFirst().getResourceUrn();
    check(urn.contains(":staging:" + id + ":"), "Unexpected fixture URN " + urn);
    assets.add(urn);
    var saved = resources.retrieve(urn, Resource.class, user);
    var timeline = ResourceGeometry.timeline(saved.getGeometry());
    check(timeline.end() == null && timeline.start() == JAN1 && timeline.policy().name().equalsIgnoreCase(policy)
            && timeline.step() == 1 && timeline.unit().name().equals("DAY"),
        "Lost catalog policy " + timeline);
    System.out.println("STAC catalog " + urn + " " + timeline);
    return urn;
  }

  String model(String test, String... sources) throws Exception {
    var ns = "staging.vxii.test." + id + test;
    String code = "private namespace " + ns + " version 1.0;\n";
    for (var source : sources) code += "private model " + source + " as geography:Elevation in m;\n";
    // ADD commits the entire Git index. Use the local file watcher for these disposable files.
    var file = Path.of(System.getProperty("user.home"), ".klab/services/resources/workspaces",
        PROJECT, "src", ns.replace('.', '/') + ".kim");
    Files.writeString(file, code, StandardOpenOption.CREATE_NEW);
    namespaces.add(ns);
    return ns;
  }

  void observe(String namespace, int... expected) throws Exception {
    try (var marker = URI.create(server + "/check/" + namespace.substring(namespace.indexOf(id) + id.length()))
        .toURL().openStream()) {
      check(marker.read() == '1', "Cannot mark fixture phase");
    }
    var config = DigitalTwin.Configuration.builder().name(namespace)
        .serverUrl(runtime.getUrl()).serviceId(runtime.serviceId()).createWhenAbsent(true)
        .persistence(Persistence.ONE_OFF).build();
    var root = user.getUserSession(runtime).createContext(config);
    try {
      var reasoner = user.getService(Reasoner.class);
      var grid = Geometry.create("T1(6){ttype=grid,tstart=" + JAN1 + ",tend=" + (JAN1 + 5 * DAY)
          + ",tscope=1,tunit=day}S2(2,2){bbox=[10.5 11.5 20.5 21.5],proj=EPSG:4326}");
      var region = new Observation.NaiveBuilder(reasoner.resolveObservable("earth:Terrestrial earth:Region"), root);
      region.identity(namespace, "area").geometry(grid);
      var flags = ResolutionConstraint.of(ResolutionConstraint.Type.DoNotCreateDefaultObserver, true);
      var area = runtime.submit(region.make(), root.withResolutionConstraints(flags)).get(2, TimeUnit.MINUTES);
      check(area != null && !area.isEmpty(), "Region failed " + (area == null ? "" : area.getNotifications()));
      var focus = root.within(area).withResolutionConstraints(flags,
          ResolutionConstraint.of(ResolutionConstraint.Type.ResolutionNamespace, namespace),
          ResolutionConstraint.of(ResolutionConstraint.Type.ResolutionProject, PROJECT));
      var target = new Observation.NaiveBuilder(reasoner.resolveObservable("geography:Elevation in m"), focus);
      target.geometry(grid);
      var result = runtime.submit(target.make(), focus).get(3, TimeUnit.MINUTES);
      check(result != null, "Missing submission result");
      System.out.println("STAC result " + namespace + " id=" + result.getId() + " coverage="
          + result.getResolvedCoverage() + " " + result.getNotifications());
      if (expected.length == 0) {
        check(result.isEmpty() && result.getResolvedCoverage() == 0
            && result.getNotifications().stream().anyMatch(n -> n.getMessage().contains("empty dataflow")),
            "Expected incomplete Physical coverage to prevent execution");
        return;
      }
      check(!result.isEmpty() && result.getId() > 0 && result.getResolvedCoverage() == 1,
          "Failed observation " + namespace);
      var quality = focus.getObservation(result.getId());
      var history = quality.getMetadata().get(TemporalHistory.KEY, String.class);
      check(history != null, "No committed temporal history for " + quality.getGeometry().encode());
      var revisions = Utils.Json.parseObject(history, TemporalHistory.class).revisions();
      check(revisions.size() == expected.length, "Unexpected transition count " + revisions.size());
      for (int i = 0; i < expected.length; i++) {
        var r = revisions.get(i);
        check(r.start() == JAN1 + DAY * i && r.end() == r.start() + DAY, "Unexpected support " + r);
        var slice = new StorageScan.Slice(Scheduler.Event.Type.TEMPORAL_TRANSITION, r.event(), r.start(), r.end());
        for (int cell = 0; cell < 4; cell++) {
          String actual = runtime.readValue(new StorageScan.Point(quality.getId(), slice,
              Data.FillCurve.D2_XY, null, null, cell), focus);
          check(Double.parseDouble(actual) == expected[i], "Day " + (i+1) + " cell " + cell
              + " expected " + expected[i] + " got " + actual);
        }
        System.out.println("STAC day " + (i+1) + " four cells = " + expected[i]);
      }
    } finally { root.close(); }
  }

  void run(String url) throws Exception {
    server = url;
    ServiceConfiguration.injectInstantiators();
    var engine = new EngineImpl(status -> {}, (service, status) -> {});
    engine.boot();
    user = engine.getOwner();
    check(user != null && !user.getUser().isAnonymous(), "Authenticated owner required");
    runtime = user.getService(RuntimeService.class);
    resources = user.getService(ResourcesService.class);
    for (KlabService service : List.of(runtime, resources, user.getService(Reasoner.class), user.getService(Resolver.class)))
      check(service.getUrl().equals(KlabService.Type.classify(service).localServiceUrl()) && service.status().isOperational(),
          "Local service unavailable " + KlabService.Type.classify(service));
    try (AutoCloseable fixtures = this::cleanup) {
      var state = publish("state", "primary", "logical");
      var measurement = publish("measurement", "primary", "physical");
      var other = publish("alternative", "fallback", "physical");
      String logical = model("logical", state);
      String physical = model("physical", measurement, other);
      String gap = model("gap", measurement);
      for (String ns : namespaces) {
        for (int i = 0; i < 60 && resources.resolve(ns, KnowledgeClass.NAMESPACE, user).isEmpty(); i++)
          Thread.sleep(500);
        check(!resources.resolve(ns, KnowledgeClass.NAMESPACE, user).isEmpty(), "Not published " + ns);
        var source = resources.retrieve(ns, KimNamespace.class, user);
        check(source.getStatements().stream().map(s -> s.getUrn()).distinct().count()
            == (ns.equals(physical) ? 2 : 1), "Missing or duplicate model identifiers in " + ns);
        System.out.println("STAC namespace " + ns + " " + source.getStatements().stream()
            .map(s -> s.getUrn()).toList() + " " + source.getNotifications());
      }
      observe(logical, 11, 12, 12, 14, 14);
      observe(physical, 11, 12, 23, 14, 25);
      observe(gap);
    }
  }

  void cleanup() {
    var errors = new ArrayList<String>();
    if (!namespaces.isEmpty() && resources.lockProject(PROJECT, user)) {
      try {
        for (String ns : namespaces) {
          try { accepted(resources.delete(PROJECT + "/" + ns, KnowledgeClass.NAMESPACE, user)); }
          catch (Exception e) { errors.add(ns + " " + e); }
        }
      } finally { resources.unlockProject(PROJECT, user); }
    } else errors.addAll(namespaces);
    for (var urn : assets) {
      try { accepted(resources.delete(urn, KnowledgeClass.RESOURCE, user)); }
      catch (Exception e) { errors.add(urn + " " + e); }
    }
    check(errors.isEmpty(), "Cleanup failed " + errors);
    System.out.println("STAC cleaned " + id);
  }

  public static void main(String[] args) {
    try { new StacTimeLiveCheck().run(args[0]); System.out.println("STAC PASS"); System.exit(0); }
    catch (Throwable failure) { failure.printStackTrace(); System.exit(1); }
  }
}
