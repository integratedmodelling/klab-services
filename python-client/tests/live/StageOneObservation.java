import org.integratedmodelling.klab.api.geometry.Geometry;
import java.util.ArrayList;
import java.nio.file.Files;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.integratedmodelling.common.services.client.ServiceClientCatalog;
import org.integratedmodelling.common.services.client.engine.EngineImpl;
import org.integratedmodelling.common.services.client.engine.ServiceMonitor;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.digitaltwin.*;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.services.*;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;

/** Native half of stage_one.py. The Python process owns and releases the disposable twin. */
public class StageOneObservation {
  public static void main(String[] args) {
    try {
      check(args);
      System.exit(0);
    } catch (Throwable failure) {
      System.err.println("STAGE_FAILURE " + failure.getClass().getSimpleName());
      for (var frame : failure.getStackTrace())
        if (frame.getClassName().contains("StageOneObservation"))
          System.err.println("STAGE_FAILURE " + frame.getMethodName() + " line " + frame.getLineNumber());
      System.exit(1);
    }
  }

  private static void check(String[] args) throws Exception {
    ServiceConfiguration.injectInstantiators();
    var peers = new ArrayList<KlabService>();
    class LocalEngine extends EngineImpl {
      ServiceMonitor selected;
      LocalEngine() { super(null, null); }
      @Override public ServiceMonitor getServiceMonitor() {
        return selected == null ? super.getServiceMonitor() : selected;
      }
    }
    var engine = new LocalEngine();
    var user = engine.authenticate();
    if (!user.getUser().isAuthenticated() || user.getUser().isAnonymous())
      throw new IllegalStateException("Owner authentication failed");
    var catalog = ServiceClientCatalog.INSTANCE;
    var runtime = catalog.getService(KlabService.Type.RUNTIME.localServiceUrl(), engine.getSettings(), user, RuntimeService.class);
    var reasoner = catalog.getService(KlabService.Type.REASONER.localServiceUrl(), engine.getSettings(), user, Reasoner.class);
    peers.addAll(List.of(runtime, reasoner,
        catalog.getService(KlabService.Type.RESOURCES.localServiceUrl(), engine.getSettings(), user, ResourcesService.class),
        catalog.getService(KlabService.Type.RESOLVER.localServiceUrl(), engine.getSettings(), user, Resolver.class)));
    engine.selected = new ServiceMonitor(user, engine.getSettings(), false, List.of(), null, null) {
      @Override public <T extends KlabService> List<T> getServices(Class<T> cls) {
        return peers.stream().filter(cls::isInstance).map(cls::cast).toList();
      }
    };
    var root = runtime.connectContext(DigitalTwin.Configuration.builder().id(args[0])
        .serverUrl(runtime.getUrl()).serviceId(runtime.serviceId()).build(), user);
    if (root == null || !args[0].equals(root.getId())) throw new IllegalStateException("Twin attachment failed");
    var focus = root.within(root.getObservation(Long.parseLong(args[1]))).withResolutionConstraints(
        ResolutionConstraint.of(ResolutionConstraint.Type.ResolutionNamespace, args[2]),
        ResolutionConstraint.of(ResolutionConstraint.Type.ResolutionProject, args[3]));
    if ("--table".equals(args[4])) {
      var table = engine.observeTable(args[5], focus).get(120, TimeUnit.SECONDS);
      if (table.getId() <= 0 || table.getResolvedCoverage() <= 0)
        throw new IllegalStateException("Native table did not resolve");
      System.out.println("STAGE_TABLE " + table.getId());
      return;
    }
    var bytes = new long[2];
    Observation target;
    var values = new ArrayList<String>();
    long elapsed;
    var recordingPath = Files.createTempFile("klab-parity-", ".jfr");
    try (var recording = new Recording()) {
      recording.enable("jdk.SocketRead").withoutThreshold().withoutStackTrace();
      recording.enable("jdk.SocketWrite").withoutThreshold().withoutStackTrace();
      recording.start();
      long start = System.nanoTime();
      System.out.println("STAGE_BEGIN");
      var request = new ObservationImpl();
      request.setObservable(reasoner.resolveObservable(args[4]));
      target = runtime.submit(request, focus).get(90, TimeUnit.SECONDS);
      if (target.isEmpty() || target.getResolvedCoverage() <= 0) throw new IllegalStateException("Unresolved target");
      var slice = new StorageScan.Slice(Scheduler.Event.Type.INITIALIZATION, "0-0", 0, 0);
      for (int i = 0; i < Integer.parseInt(args[5]); i++)
        values.add(runtime.readValue(new StorageScan.Point(target.getId(), slice, Data.FillCurve.D2_XY, null, null, i), focus));
      System.out.println("STAGE_END");
      elapsed = System.nanoTime() - start;
      recording.stop();
      recording.dump(recordingPath);
      for (var event : RecordingFile.readAllEvents(recordingPath)) {
        int port = event.getInt("port");
        if (port < 8091 || port > 8094 || !"127.0.0.1".equals(event.getString("address"))) continue;
        boolean read = event.getEventType().getName().equals("jdk.SocketRead");
        bytes[read ? 1 : 0] += Math.max(0, event.getLong(read ? "bytesRead" : "bytesWritten"));
      }
    } finally {
      Files.deleteIfExists(recordingPath);
    }
    var result = new LinkedHashMap<String,Object>();
    result.put("localSocketBytes", bytes);
    result.put("milliseconds", TimeUnit.NANOSECONDS.toMillis(elapsed));
    result.put("twin", root.getId());
    result.put("observable", target.getObservable().getUrn());
    result.put("unit", target.getObservable().getUnit() == null ? null : target.getObservable().getUnit().toString());
    result.put("values", values);
    result.put("id",target.getId());
    result.put("size",target.getGeometry().size());
    result.put("geometry",Geometry.forTransport(target.getGeometry()));
    var graph = focus.getDigitalTwin().getKnowledgeGraph();
    var inputs = graph.getLinks(target, GraphModel.Relationship.Direction.INCOMING, focus, GraphModel.Relationship.AFFECTS);
    var plan = graph.getLinks(target, GraphModel.Relationship.Direction.OUTGOING, focus,
        GraphModel.Relationship.CONTEXTUALIZED_BY);
    var actuators = plan.stream().map(link -> link.target()).toList();
    result.put("actuators", actuators.stream().map(a -> a.getId()).toList());
    var urns = java.util.regex.Pattern.compile("staging\\.vxii[.a-zA-Z0-9_-]+");
    result.put("planUrns", actuators.stream().flatMap(a -> urns.matcher(Utils.Json.asString(a))
        .results().map(match -> match.group())).distinct().sorted().toList());
    result.put("inputChildren", inputs.stream().filter(link -> link.source() instanceof Observation)
        .map(link -> link.source().getChildrenCount()).toList());
    System.out.println("STAGE_RESULT " + Utils.Json.asString(result).replace("\n","").replace("\r",""));
  }
}
