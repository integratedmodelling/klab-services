package org.integratedmodelling.klab.services.runtime;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;

import java.util.*;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Contextualization;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.runtime.language.ModelValidationGate;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.utilities.Utils;

/** One instance per enabled root. Retain output references until graph storage assigns durable IDs. */
public final class UsageCollector {
  private Authority authority;
  private long trigger;
  private final List<Invocation> completed = new ArrayList<>();
  private final Set<String> gaps = new TreeSet<>();
  private final Map<Actuator,List<Asset>> models = new IdentityHashMap<>();
  private final Map<Geometry,String> encoded = new IdentityHashMap<>();
  private final Map<String,Integer> supports = new LinkedHashMap<>();
  private final Map<String,Observed> observations = new TreeMap<>();

  public UsageCollector(Authority authority) { this.authority = authority; }
  public Authority authority() { return authority; }
  public long trigger() { return trigger; }
  public void continuation(long id) { trigger = id > 0 ? id : -1; }
  public void inherit(Authority original, String runtime) {
    authority = original == null ? new Authority(Principal.UNKNOWN,null,null,runtime,true)
        : new Authority(original.principal(),original.account(),original.groups(),runtime,true);
  }

  static UsageCollector current(ContextScope scope) {
    return scope.getCurrentTransaction() instanceof DigitalTwinImpl.TransactionImpl tx ? tx.usage() : null;
  }

  private static String text(String value, int limit) {
    return value == null || value.isBlank() || value.length() > limit
        || value.chars().anyMatch(Character::isISOControl) ? null : value;
  }

  private List<Asset> producers(Actuator actuator) {
    var result = new ArrayList<Asset>();
    var revisions = new HashMap<String,String>();
    if (actuator.getData().get(ModelValidationGate.PRODUCER_ADMISSIONS) instanceof List<?> admissions)
      for (var entry : admissions) {
        var receipt = Utils.Json.parseObject((String)entry, ModelValidationGate.AdmissionReceipt.class);
        revisions.put(receipt.modelUrn(),text(receipt.sourceHash(),512));
      }
    if (actuator.getData().get(Actuator.PRODUCING_MODELS_KEY) instanceof List<?> names)
      for (var name : names)
        if (name instanceof String urn && text(urn,2048) != null)
          result.add(new Asset(Role.MODEL,urn,revisions.get(urn),null));
    return result.stream().distinct().sorted(Comparator.comparing(Asset::urn)).toList();
  }

  /** Invocation state belongs to this execution, never to the cached compiled executor. */
  final class Invocation {
    private final long started = System.nanoTime();
    private final Actuator plan;
    private final String operation;
    private final Geometry geometry;
    private final Scheduler.Event event;
    private final List<Observation> outputs = new ArrayList<>();
    private final Set<Asset> resources = new HashSet<>();
    private Meter meter = Meter.scalarCall;
    private Long quantity = 1L;
    private long elapsed;
    private int partitions;
    private int accepted;
    private long active;

    Invocation(Actuator plan, String operation, Geometry geometry, Scheduler.Event event) {
      this.plan = plan;
      this.operation = operation;
      this.geometry = geometry;
      this.event = event;
    }

    void partitions(List<StorageScan.Partition> partitions, Collection<Observation> targets) {
      meter = Meter.cellStep;
      outputs.addAll(targets);
      this.partitions = partitions.size();
      try {
        long count = 0;
        for (var partition : partitions) count = Math.addExact(count,partition.size());
        quantity = count;
      } catch (ArithmeticException overflow) { quantity = null; }
    }

    /** Called once per successful output partition, independent of the number of named outputs. */
    synchronized void accepted(Storage.Scanner output) {
      accepted++;
      try {
        long count = org.integratedmodelling.klab.runtime.storage.CoveredScanner.completedLocations(output);
        if (count < 0) quantity = null;
        else active = Math.addExact(active,count);
      } catch (RuntimeException unavailable) { quantity = null; }
    }

    void members(Collection<Observation> members, long count, boolean relationships) {
      meter = relationships ? Meter.relationshipStep : Meter.memberStep;
      outputs.clear();
      outputs.addAll(members);
      quantity = count;
    }

    synchronized void resource(Resource resource) {
      String urn = text(resource.getUrn(),2048);
      // Request parameters and fragments are not part of a resource's accounting identity.
      if (urn != null) urn = text(urn.split("[?#]",2)[0],2048);
      if (urn != null) resources.add(new Asset(Role.RESOURCE,urn,
          resource.getVersion() == null ? null : text(resource.getVersion().toString(),512),
          text(resource.getServiceId(),256)));
    }

    void complete(Observation target, List<Observation> generated) {
      if (meter == Meter.cellStep && accepted > 0 && quantity != null)
        quantity = accepted == partitions && active <= quantity ? active : null;
      if (!resources.isEmpty()) {
        if (meter == Meter.cellStep) {
          meter = Meter.deliveredByte;
          try {
            Storage.Type type = target.getContextualizationData().getNativeShardingStrategy().getDataType();
            quantity = Math.multiplyExact(quantity,type.size());
          } catch (RuntimeException unavailable) { quantity = null; }
        } else {
          meter = Meter.resourceUse;
          quantity = 1L;
        }
        outputs.addAll(generated);
      } else if (target != null && target.getObservable() != null
          && (target.getObservable().getContextualization() == Contextualization.INSTANTIATION
              || target.getObservable().getContextualization() == Contextualization.CONNECTION)) {
        members(generated,generated.size(),
            target.getObservable().getContextualization() == Contextualization.CONNECTION);
      }
      if (outputs.isEmpty() && target != null) outputs.add(target);
      elapsed = (System.nanoTime() - started) / 1_000_000;
      synchronized (UsageCollector.this) { completed.add(this); }
    }

    Work line() {
      var assets = new ArrayList<Asset>(models.computeIfAbsent(plan,UsageCollector.this::producers));
      assets.addAll(resources.stream().sorted(Comparator.comparing(Asset::toString)).toList());
      if (assets.isEmpty()) {
        var calls = plan.getComputation();
        if (calls.size() == 1 && text(calls.getFirst().getUrn(),2048) != null)
          assets.add(new Asset(Role.FUNCTION,calls.getFirst().getUrn(),null,null));
        else gaps.add("asset");
      }
      if (assets.stream().anyMatch(a -> a.revision() == null)) gaps.add("revision");
      if (resources.size() > 1 || assets.stream().filter(a -> a.role() == Role.MODEL).count() > 1)
        gaps.add("allocation");
      if (quantity == null) gaps.add("quantity");
      Long start = null, end = null;
      if (event != null && event.hasTime()) {
        if (event.getBoundary() != Scheduler.Event.Boundary.NONE) {
          start = end = event.getInstant().getMilliseconds();
        } else if (event.getTime().getStart() != null && event.getTime().getEnd() != null) {
          start = event.getTime().getStart().getMilliseconds();
          end = event.getTime().getEnd().getMilliseconds();
        } else gaps.add("time");
      }
      var ids = outputs.stream().map(UsageCollector.this::observe).filter(Objects::nonNull)
          .distinct().sorted().toList();
      var support = event != null && event.getBoundary() != Scheduler.Event.Boundary.NONE
          && event.getEvent() != null ? event.getEvent().getGeometry() : geometry;
      return new Work(operation,meter,quantity == null ? null : quantity.toString(),List.copyOf(assets),
          ids,support(support),start,end,elapsed);
    }
  }

  Invocation begin(Actuator plan, String operation, Geometry geometry, Scheduler.Event event) {
    return new Invocation(plan,operation,geometry,event);
  }

  private int support(Geometry geometry) {
    try {
      if (geometry != null) {
        String value = encoded.computeIfAbsent(geometry,g -> text(g.encode(),MAX_BYTES));
        if (value != null) return supports.computeIfAbsent(value,k -> supports.size());
      }
    } catch (RuntimeException unavailable) { /* Capture the missing dimension explicitly. */ }
    gaps.add("geometry");
    return -1;
  }

  private String observe(Observation observation) {
    if (observation.getId() <= 0) {
      gaps.add("output");
      return null;
    }
    String id = Long.toString(observation.getId());
    observations.computeIfAbsent(id,key -> new Observed(key,observation.getObservable() == null
        ? null : text(observation.getObservable().getUrn(),4096),support(observation.getGeometry())));
    return id;
  }

  public synchronized Measurement finish(Collection<?> added, Collection<?> changed, String reason) {
    if (authority.account() == null) gaps.add("identity");
    if (authority.groups() == null) gaps.add("groups");
    var lines = new ArrayList<Work>();
    try {
      for (var assets : List.of(added,changed))
        assets.stream().filter(Observation.class::isInstance).map(Observation.class::cast)
            .sorted(Comparator.comparingLong(Observation::getId)).forEach(this::observe);
    } catch (RuntimeException unavailable) { gaps.add("observation"); }
    for (var invocation : completed) {
      try { lines.add(invocation.line()); }
      catch (RuntimeException unavailable) { gaps.add("evidence"); }
    }
    lines.sort(Comparator.comparing(Work::operation).thenComparing(w -> w.assets().toString())
        .thenComparing(w -> w.outputs().toString()).thenComparing(w -> String.valueOf(w.start())));
    return new Measurement(1,authority,List.copyOf(supports.keySet()),List.copyOf(observations.values()),
        lines,List.copyOf(gaps),lines.isEmpty() ? (completed.isEmpty() ? reason : "unknown") : null);
  }
}
