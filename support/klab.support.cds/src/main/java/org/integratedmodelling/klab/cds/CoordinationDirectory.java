package org.integratedmodelling.klab.cds;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import org.apache.zookeeper.CreateMode;
import org.apache.zookeeper.KeeperException;
import org.apache.zookeeper.Op;
import org.apache.zookeeper.ZooDefs;
import org.apache.zookeeper.ZooKeeper;
import org.apache.zookeeper.data.Stat;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.runtime.objects.Coordination.*;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;

/** One bounded discovery domain per quorum znode. Only authenticated CDS replicas access it. */
public final class CoordinationDirectory {
  private static final ObjectMapper JSON = new ObjectMapper();
  private final ZooKeeper quorum;
  private final String path;
  private final String domain;
  private final Clock clock;
  private final int history;

  /** Trusted certificate binding. Published routes come exclusively from this operator/Hub roster. */
  public record Peer(String id, URI endpoint, KlabService.Type type, Set<String> readableServices,Set<String> mayReplace) {
    public Peer(String id,URI endpoint,KlabService.Type type,Set<String> readableServices) {
      this(id,endpoint,type,readableServices,Set.of());
    }
    public Peer {
      if (id == null || !id.matches("[A-Za-z0-9._-]{1,128}") || readableServices == null
          || endpoint != null && (!"https".equals(endpoint.getScheme()) || endpoint.getHost() == null
              || endpoint.getUserInfo() != null || endpoint.getQuery() != null || endpoint.getFragment() != null)
          || (type == null) != (endpoint == null))
        throw new IllegalArgumentException("Invalid trusted discovery identity or endpoint");
      readableServices = Set.copyOf(readableServices);
      mayReplace = mayReplace == null ? Set.of() : Set.copyOf(mayReplace);
    }

    boolean mayRead(String service) { return id.equals(service) || readableServices.contains(service); }
  }

  public static final class Error extends RuntimeException {
    public final int status;
    Error(int status,String detail) { super(detail); this.status = status; }
  }

  public record Transition(long revision, String id, Service before, Service after) {}
  public static final class State {
    public long revision;
    public long compactedThrough;
    public Map<String,Service> live = new TreeMap<>();
    public Map<String,UUID> last = new TreeMap<>();
    public Map<UUID,Twin> twins = new TreeMap<>();
    public Map<UUID,Writer> writers = new TreeMap<>();
    public Map<UUID,Writer> retired = new TreeMap<>();
    public Map<UUID,Handoff> handoffs = new TreeMap<>();
    public List<Transition> events = new ArrayList<>();
  }

  public CoordinationDirectory(ZooKeeper quorum,String domain,Clock clock,int history)
      throws KeeperException, InterruptedException, IOException {
    if (!domain.matches("[A-Za-z0-9_-]{1,80}") || history < 1 || history > 256)
      throw new IllegalArgumentException("Invalid discovery domain or history limit");
    this.quorum = quorum;
    this.clock = clock;
    this.domain = domain;
    this.path = "/klab-cds-" + domain;
    this.history = history;
    try {
      quorum.create(path,JSON.writeValueAsBytes(new State()),ZooDefs.Ids.CREATOR_ALL_ACL,CreateMode.PERSISTENT);
    } catch (KeeperException.NodeExistsException alreadyInitialized) {
      quorum.getData(path,false,null);
    }
  }

  public Domain domain() { return transaction(state -> new Domain(domain)); }

  /** The check operation in multi goes through the quorum even for a read or a no-op. */
  private <T> T transaction(Function<State,T> action) {
    for (int attempt = 0; attempt < 12; attempt++) {
      try {
        var stat = new Stat();
        var state = JSON.readValue(quorum.getData(path,false,stat),State.class);
        long baseline = state.revision;
        long now = clock.millis();
        for (var expired : state.live.values().stream().filter(s -> s.expiresAt() <= now).toList())
          change(state,expired.id(),null);
        T value = action.apply(state);
        var ops = new ArrayList<Op>();
        ops.add(Op.check(path,stat.getVersion()));
        if (state.revision != baseline) {
          byte[] encoded = JSON.writeValueAsBytes(state);
          if (encoded.length > 768 * 1024) throw new Error(429,"Directory domain capacity reached");
          ops.add(Op.setData(path,encoded,stat.getVersion()));
        }
        quorum.multi(ops);
        return value;
      } catch (KeeperException.BadVersionException concurrent) {
        // Recompute visibility, expiry and the user's precondition against the winner.
      } catch (InterruptedException stopped) {
        Thread.currentThread().interrupt();
        throw new Error(503,"Directory request interrupted");
      } catch (KeeperException | IOException unavailable) {
        throw new Error(503,"Directory quorum unavailable");
      }
    }
    throw new Error(503,"Concurrent registry changes. Retry the request");
  }

  private void change(State state,String id,Service service) {
    var before = service == null ? state.live.remove(id) : state.live.put(id,service);
    if (Objects.equals(before,service)) return;
    state.events.add(new Transition(++state.revision,id,before,service));
    if (state.events.size() > history) state.compactedThrough = state.events.removeFirst().revision();
  }

  public UUID lastIncarnation(Peer caller) {
    return transaction(state -> state.last.get(caller.id()));
  }

  public Service register(Peer caller,Registration request) {
    if (caller.endpoint() == null) throw new Error(403,"A certified publisher is required");
    return transaction(state -> {
      String id = caller.id();
      var current = state.live.get(id);
      var last = state.last.get(id);
      if (current != null && !current.incarnation().equals(request.incarnation())
          || current == null && (Objects.equals(last,request.incarnation()) || !Objects.equals(last,request.previousIncarnation())))
        throw new Error(409,"The service incarnation has changed");
      var service = new Service(id,caller.endpoint(),caller.type(),request.incarnation(),request.protocols(),
          request.ready(),clock.millis() + request.leaseSeconds()*1000L);
      state.last.put(id,request.incarnation());
      change(state,id,service);
      return service;
    });
  }

  public void withdraw(Peer caller,UUID incarnation) {
    transaction(state -> {
      if (!incarnation.equals(state.last.get(caller.id()))) throw new Error(409,"The service incarnation has changed");
      change(state,caller.id(),null);
      return null;
    });
  }

  public Service lookup(Peer caller,String id) {
    if (!caller.mayRead(id)) throw new Error(404,"Unknown service");
    var service = transaction(state -> state.live.get(id));
    if (service == null) throw new Error(404,"Unknown service");
    return service;
  }

  public Snapshot snapshot(Peer caller,Scan scan) {
    return transaction(state -> {
      if (scan.revision() != 0 && scan.revision() != state.revision)
        throw new Error(409,"Restart the catalog snapshot");
      var selected = state.live.values().stream().filter(s -> caller.mayRead(s.id()) && scan.filter().includes(s))
          .filter(s -> scan.afterId() == null || s.id().compareTo(scan.afterId()) > 0)
          .sorted(java.util.Comparator.comparing(Service::id)).limit(scan.limit()+1L).toList();
      boolean more = selected.size() > scan.limit();
      var page = more ? selected.subList(0,scan.limit()) : selected;
      return new Snapshot(state.revision,List.copyOf(page),more ? page.getLast().id() : null);
    });
  }

  public Changes watch(Peer caller,Watch watch) {
    return transaction(state -> {
      if (watch.after() < state.compactedThrough) throw new Error(410,"Catalog history compacted. Take a new snapshot");
      if (watch.after() > state.revision) throw new Error(409,"Watch cursor is ahead of the catalog");
      var page = new ArrayList<Change>();
      for (var event : state.events) {
        if (event.revision() <= watch.after() || !caller.mayRead(event.id())) continue;
        boolean included = watch.filter().includes(event.after());
        if (!included && !watch.filter().includes(event.before())) continue;
        if (page.size() == watch.limit()) return new Changes(page.getLast().revision(),true,List.copyOf(page));
        page.add(new Change(event.revision(),event.id(),included ? event.after() : null));
      }
      return new Changes(state.revision,false,List.copyOf(page));
    });
  }

  /** The first host registers the durable identity. A newer process may refresh its own configuration. */
  public Twin place(Peer caller,UUID incarnation,Twin placement) {
    if (!caller.id().equals(placement.host()) || caller.type() != KlabService.Type.RUNTIME)
      throw new Error(403,"Placement requires the source Runtime");
    return transaction(state -> {
      var host = state.live.get(caller.id());
      if (host == null || !host.ready() || !host.incarnation().equals(incarnation))
        throw new Error(409,"The source Runtime lease is unavailable");
      var previous = state.twins.get(placement.twin());
      if (state.writers.containsKey(placement.twin()) || state.retired.containsKey(placement.twin()))
        throw new Error(409,"The twin has a managed placement");
      if (placement.epoch() != 1 || previous != null && (!previous.host().equals(caller.id())
          || !previous.generation().equals(placement.generation()) || !previous.context().equals(placement.context())
          || placement.configurationRevision() < previous.configurationRevision()))
        throw new Error(409,"Conflicting fixed placement");
      if (!placement.equals(previous)) {
        state.twins.put(placement.twin(),placement);
        state.revision++;
      }
      return placement;
    });
  }

  public Twin twin(Peer caller,UUID id) {
    return transaction(state -> {
      var retired = state.retired.get(id);
      if (retired != null && caller.mayRead(retired.placement().host())) throw new Error(410,"The twin was deleted");
      var placement = state.twins.get(id);
      if (placement == null || !caller.mayRead(placement.host())) throw new Error(404,"Unknown twin");
      var handoff = state.handoffs.get(id);
      if (handoff != null && !state.writers.get(id).equals(handoff.successor())) throw new Error(503,"Twin handoff in progress");
      return placement;
    });
  }

  private static void liveProcess(State state,Peer peer,UUID incarnation) {
    var live = state.live.get(peer.id());
    if (peer.type()!=KlabService.Type.RUNTIME || live == null || !live.ready() || !live.incarnation().equals(incarnation))
      throw new Error(409,"The certified Runtime process has no active lease");
  }

  /** The source host explicitly enrolls a qualified shared-store projection. Native twins remain fixed. */
  public Writer enrollWriter(Peer peer,Writer writer) {
    var placement = writer.placement();
    if (!peer.id().equals(placement.host()) || placement.epoch()!=1
        || !TwinComposition.isProjection(placement.context())
        || !placement.context().endsWith(TwinComposition.PROJECTION_PREFIX+placement.twin()))
      throw new Error(403,"Only the initial host may enroll a composed twin");
    return transaction(state -> {
      liveProcess(state,peer,writer.incarnation());
      if (state.retired.containsKey(placement.twin())) throw new Error(410,"The twin was deleted");
      var previous = state.writers.get(placement.twin());
      if (previous != null && !writer.equals(previous) || previous == null && state.twins.containsKey(placement.twin()))
        throw new Error(409,"Conflicting writer enrollment");
      if (previous == null) {
        state.writers.put(placement.twin(),writer); state.twins.put(placement.twin(),placement); state.revision++;
      }
      return writer;
    });
  }

  /** Reserve a unique successor. Publication requires acknowledgement of the sink fence. */
  public Handoff prepare(Peer candidate,Claim claim) {
    return transaction(state -> {
      liveProcess(state,candidate,claim.incarnation());
      var current = state.writers.get(claim.twin());
      if (current == null) throw new Error(404,"No managed projection");
      var old = current.placement();
      var previous = state.handoffs.get(claim.twin());
      if (previous != null && previous.request().equals(claim.request())
          && previous.predecessor().placement().epoch()==claim.expectedEpoch()
          && previous.successor().placement().host().equals(candidate.id())) return previous;
      if (!old.host().equals(candidate.id()) && !candidate.mayReplace().contains(old.host()))
        throw new Error(403,"This Runtime is outside the deployment's handoff policy");
      if (old.epoch()!=claim.expectedEpoch() || previous != null && !previous.successor().equals(current))
        throw new Error(409,"A different ownership epoch or handoff is current");
      var next = new Twin(old.twin(),old.generation(),old.context(),candidate.id(),old.configurationRevision(),Math.addExact(old.epoch(),1));
      var transfer = new Handoff(claim.request(),current,new Writer(next,claim.incarnation(),current.storageWitness()));
      state.handoffs.put(claim.twin(),transfer); state.revision++;
      return transfer;
    });
  }

  /** A certified successor acknowledges the durable CAS in the shared graph. Retries reuse their request ID. */
  public Writer confirm(Peer candidate,Claim claim) {
    return transaction(state -> {
      liveProcess(state,candidate,claim.incarnation());
      var move = state.handoffs.get(claim.twin());
      if (move == null || !move.request().equals(claim.request()) || !move.successor().placement().host().equals(candidate.id())
          || move.predecessor().placement().epoch()!=claim.expectedEpoch()) throw new Error(409,"Unknown handoff");
      var current = state.writers.get(claim.twin());
      if (move.successor().equals(current)) return current;
      if (!move.predecessor().equals(current)) throw new Error(409,"Obsolete handoff");
      state.writers.put(claim.twin(),move.successor()); state.twins.put(claim.twin(),move.successor().placement()); state.revision++;
      return move.successor();
    });
  }

  public Writer writer(Peer caller,UUID twin,UUID incarnation) {
    return transaction(state -> {
      liveProcess(state,caller,incarnation);
      var retired = state.retired.get(twin);
      if (retired != null && retired.placement().host().equals(caller.id())) throw new Error(410,"The twin was deleted");
      var writer = state.writers.get(twin);
      if (writer == null || !caller.id().equals(writer.placement().host()) || !incarnation.equals(writer.incarnation()))
        throw new Error(409,"This process does not own the writer");
      var move = state.handoffs.get(twin);
      if (move != null && !writer.equals(move.successor())) throw new Error(503,"Waiting for the shared-store fence");
      return writer;
    });
  }

  /** Called after the graph tombstone and source releases commit. A lost acknowledgement is repeatable. */
  public Writer retire(Peer caller,Writer writer) {
    if (!writer.placement().host().equals(caller.id())) throw new Error(403,"Writer identity mismatch");
    return transaction(state -> {
      var id = writer.placement().twin();
      if (writer.equals(state.retired.get(id))) return writer;
      liveProcess(state,caller,writer.incarnation());
      if (!writer.equals(state.writers.get(id))) throw new Error(409,"Obsolete writer");
      state.retired.put(id,writer);
      state.twins.remove(id);
      state.writers.remove(id);
      state.handoffs.remove(id);
      state.revision++;
      return writer;
    });
  }
}
