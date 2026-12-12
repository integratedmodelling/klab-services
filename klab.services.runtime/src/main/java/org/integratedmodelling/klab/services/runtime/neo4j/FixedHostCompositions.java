package org.integratedmodelling.klab.services.runtime.neo4j;

import java.time.Duration;
import java.util.*;
import java.util.function.Function;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.Coordination.Writer;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceValues;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinLinkPolicy;
import org.neo4j.driver.Driver;
import org.neo4j.driver.TransactionContext;

/** Persistent fixed-host import. Network operations never run within a database transaction. */
public final class FixedHostCompositions {
  /** Select either the online caller or a Hub grant bound to this exact intent. */
  @FunctionalInterface public interface Sources {
    Function<SourceExport.Request,SourceExport.Reply> open(String context,UUID grant);
  }
  public record Subscription(String principal, UUID request, String context, UUID grant, TwinComposition.FollowStatus status,
                             String homeHost,List<TwinDelegation.Dependency> dependencies,String checkedBoot,long checkedRevision,
                             boolean scientific,int pending) {}
  @FunctionalInterface public interface Notifications {
    void committed(String source, Collection<String> destinations, long revision);
  }
  private final Notifications notifications;
  private final Driver driver;
  private final int pageSize;
  private final Writer writer;
  private final String host;
  private static final long WAIT = Duration.ofSeconds(25).toNanos();
  private static final String INTENT = "MATCH (c:KlabComposition {context:$context}) ";
  private static final String BRANCH = "MATCH (b:KlabImport {context:$context, side:$side}) ";

  FixedHostCompositions(Driver driver, int pageSize) {
    this.driver = driver;
    this.pageSize = pageSize;
    this.writer = null;
    this.notifications = null;
    this.host = null;
    for (String schema : List.of(
        "CREATE CONSTRAINT klab_composition_request IF NOT EXISTS FOR (c:KlabComposition) REQUIRE (c.principal,c.request) IS UNIQUE",
        "CREATE CONSTRAINT klab_composition_context IF NOT EXISTS FOR (c:KlabComposition) REQUIRE c.context IS UNIQUE",
        "CREATE CONSTRAINT klab_composition_branch IF NOT EXISTS FOR (b:KlabImport) REQUIRE (b.context,b.side) IS UNIQUE",
        "CREATE CONSTRAINT klab_projection_origin IF NOT EXISTS FOR (r:KlabProjectionRecord) REQUIRE (r.context,r.origin,r.key) IS UNIQUE",
        "CREATE CONSTRAINT klab_event_receipt IF NOT EXISTS FOR (r:KlabEventReceipt) REQUIRE (r.ownerContextId,r.identity) IS UNIQUE",
        "CREATE INDEX klab_published_result IF NOT EXISTS FOR (o:KlabPublishedResult) ON (o.context)",
        "CREATE INDEX klab_projection_asset IF NOT EXISTS FOR (o:KlabProjectedObservation) ON (o.context,o.id)",
        "CREATE CONSTRAINT klab_composition_cut IF NOT EXISTS FOR (h:KlabCompositionCut) REQUIRE (h.context,h.revision,h.origin) IS UNIQUE",
        "CREATE CONSTRAINT klab_calculation_key IF NOT EXISTS FOR (o:KlabOwnedCalculation) REQUIRE (o.context,o.key) IS UNIQUE",
        "CREATE CONSTRAINT klab_study_area IF NOT EXISTS FOR (s:KlabStudyArea) REQUIRE (s.context,s.site) IS UNIQUE"))
      driver.executableQuery(schema).execute();
  }

  private FixedHostCompositions(FixedHostCompositions base,String host,Writer writer) {
    this(base, host, writer, base.notifications);
  }

  private FixedHostCompositions(FixedHostCompositions base, String host, Writer writer, Notifications notifications) {
    this.notifications = notifications;
    this.driver = base.driver;
    this.pageSize = base.pageSize;
    this.writer = writer;
    this.host = Objects.requireNonNull(host);
  }

  /** Capture the quorum grant once for the operation, including all fetched pages and late replies. */
  public FixedHostCompositions asWriter(Writer writer) { return new FixedHostCompositions(this,writer.placement().host(),writer); }

  public FixedHostCompositions onHost(String runtimeId) { return new FixedHostCompositions(this,runtimeId,null); }

  public FixedHostCompositions notifying(Notifications listener) {
    return new FixedHostCompositions(this, host, writer, listener);
  }

  public Writer writer() { return writer; }

  /** An owner may subscribe a deployed context to coherent cuts. No values or grants cross this edge. */
  public void watch(String context, String principal, String destination, boolean subscribe, long authorizedCut) {
    var args = Map.<String,Object>of("context", context, "principal", principal, "id", destination,
        "revision", authorizedCut);
    write(tx -> {
      var row = tx.run(INTENT + """
          WHERE c.principal=$principal
          SET c.state=c.state WITH c
          MATCH (n:Context {id:$id,ownerAccount:$principal})
          WHERE n.deploymentSource IS NOT NULL AND NOT coalesce(n.deploymentPending,false)
            AND (n.templateDeadline IS NULL OR n.templateDeadline>timestamp())
          RETURN c.fence AS fence, c.state AS state, c.revision AS revision
          """, args);
      if (!row.hasNext()) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
      var current = row.single();
      checkFence(context, current.get("fence").asString(null));
      if (subscribe && (!"ACTIVE".equals(current.get("state").asString())
          || current.get("revision").asLong() != authorizedCut)) throw new TwinComposition.Pending();
      tx.run(INTENT + "MATCH (n:Context {id:$id}) " + (subscribe
          ? "MERGE (n)-[w:WATCHES_COMPOSITION]->(c) ON CREATE SET w.since=c.revision SET c.watched=true"
          : "OPTIONAL MATCH (n)-[r:WATCHES_COMPOSITION]->(c) DELETE r WITH c "
              + "SET c.watched=EXISTS { (:Context)-[:WATCHES_COMPOSITION]->(c) }"), args).consume();
      if (!subscribe)
        tx.run(INTENT+"WHERE NOT c.watched MATCH (c)-[q:QUEUED_REGISTRATION]->() DELETE q",args).consume();
      return null;
    });
  }

  static List<String> journalCut(TransactionContext tx, String context, long revision) {
    return FederatedEvents.publish(tx,context,revision);
  }

  public RetainedCalculations calculations() {
    if (writer!=null) throw new UnsupportedOperationException("Scientific publications require their original fixed host");
    return new RetainedCalculations(driver,host,notifications);
  }

  private void checkHost(String original,String context,String fence) {
    if (host == null) return;
    if (fence == null && !host.equals(original)) throw new SourceExport.Failure(SourceExport.Reason.NOT_FOUND);
    checkFence(context,fence);
  }

  public SharedProjectionPlacement placement() { return new SharedProjectionPlacement(driver); }

  private void checkFence(String context,String actual) {
    if (writer != null && !writer.placement().context().equals(context)
        || !Objects.equals(actual,SharedProjectionPlacement.key(writer))) throw new TwinComposition.Conflict("The composition writer was fenced");
  }

  private record Branch(int side, SourceExport.Reply manifest, String phase, UUID cursor,
                        long boundary, long sequence, boolean complete,long renewAt) {
    boolean renewalDue() {
      return System.currentTimeMillis()>=(renewAt<0 ? manifest.grant().expires()-60_000 : renewAt);
    }
  }
  private record Intent(String context, TwinComposition.State state, TwinComposition payload, long revision,
                        UUID grant,List<CompositionLineage.Leaf> leaves,boolean eligible,String fence,int pending,boolean historyGap) {
    void requireAncestors() {
      if (!eligible) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    }
  }

  private <T> T read(Function<TransactionContext,T> action) {
    try (var session = driver.session()) { return session.executeRead(action::apply); }
  }

  private <T> T write(Function<TransactionContext,T> action) {
    try (var session = driver.session()) { return session.executeWrite(action::apply); }
  }

  private static Intent intent(org.neo4j.driver.Record row) {
    var payload = Utils.Json.parseObject(row.get("payload").asString(), TwinComposition.class);
    return new Intent(row.get("context").asString(), TwinComposition.State.valueOf(row.get("state").asString()),
        payload,row.get("revision").asLong(0),row.get("grant").isNull() ? null : UUID.fromString(row.get("grant").asString()),
        CompositionLineage.leaves(payload,row.get("leaves")),row.get("eligible").asBoolean(),row.get("fence").asString(null),
        row.get("pending").asInt(0),row.get("historyGap").asBoolean());
  }
  private static final String RETURN_INTENT = " RETURN c.context AS context,c.state AS state,c.payload AS payload,c.revision AS revision,"
      + "c.delegation AS grant,c.leaves AS leaves,c.fence AS fence,c.pendingCount AS pending,c.historyGap IS NOT NULL AS historyGap," + CompositionLineage.VISIBLE + " AS eligible";

  public SourceExport.Reply lineage(String principal,TwinComposition.Source source) {
    return lineage(new TwinLinkPolicy.Identity(principal,List.of()),source);
  }

  public SourceExport.Reply lineage(TwinLinkPolicy.Identity reader,TwinComposition.Source source) {
    if (host==null || !host.equals(source.runtimeId()) || writer!=null)
      throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    return write(tx -> CompositionLineage.describe(tx,reader,source));
  }

  private Intent reserve(TwinLinkPolicy.Identity reader, String sessionId, TwinComposition request, Sources sources) {
    var principal=reader.principal();
    String candidate = sessionId + TwinComposition.PROJECTION_PREFIX + UUID.randomUUID();
    var remote = new HashMap<TwinComposition.Source,SourceExport.Reply>();
    if (CompositionLineage.nested(request)) {
      var parents = request.sources().stream().filter(s -> TwinComposition.isProjection(s.contextId())
          && !request.hostId().equals(s.runtimeId())).toList();
      // No network access inside a retryable Neo4j transaction. Existing intents always
      // resume their own pins and cursors, even if a parent has since changed.
      if (!parents.isEmpty() && !read(tx -> tx.run("""
          MATCH (c:KlabComposition {principal:$principal,request:$request}) RETURN c.context
          """,Map.of("principal",principal,"request",request.requestId().toString())).hasNext())) {
        var user = sources.open(candidate,null);
        for (var parent : parents) remote.put(parent,exchange(user,SourceExport.Request.lineage(parent)));
      }
    }
    var parameters = Map.<String,Object>of("principal", principal, "request", request.requestId().toString(),
        "context", candidate, "payload", Utils.Json.asString(request),"host",request.hostId(),
        "scientific",request.scientific(),"lastSide",request.sources().size()-1);
    return write(tx -> {
      var stored = intent(tx.run("""
          MERGE (c:KlabComposition {principal:$principal,request:$request})
          ON CREATE SET c.context=$context,c.payload=$payload,c.homeHost=$host,c.state='PREPARING',c.created=timestamp(),
              c.scientific=CASE WHEN $scientific THEN true END
          """ + RETURN_INTENT, parameters).single());
      checkFence(stored.context(),stored.fence());
      checkHost(stored.payload().hostId(),stored.context(),stored.fence());
      if (!request.equals(stored.payload()))
        throw new TwinComposition.Conflict("The request ID already identifies different source selections");
      if (stored.state() == TwinComposition.State.DELETED)
        throw new TwinComposition.Conflict("The composed twin was deleted");
      if (candidate.equals(stored.context())) {
        if (CompositionLineage.nested(request)) {
          var plan = CompositionLineage.expand(tx,reader,candidate,request,remote);
          var nested = new HashMap<>(parameters);
          nested.put("leaves",Utils.Json.asString(plan.leaves()));
          nested.put("parents",plan.parents());
          nested.put("sides",java.util.stream.IntStream.range(0,plan.leaves().size()).boxed().toList());
          tx.run("UNWIND $sides AS side CREATE (:KlabImport {context:$context,side:side,phase:'OPEN'})",nested).consume();
          return intent(tx.run(INTENT + "SET c.leaves=$leaves,c.parents=$parents" + RETURN_INTENT,nested).single());
        }
        tx.run("""
            UNWIND range(0,$lastSide) AS side CREATE (:KlabImport {context:$context,side:side,phase:'OPEN'})
            """, parameters).consume();
      }
      return stored;
    });
  }

  private Intent find(String principal, String field, String value) {
    return read(tx -> {
      var rows = tx.run("MATCH (c:KlabComposition {principal:$principal," + field + ":$value})" + RETURN_INTENT,
          Map.of("principal",principal,"value",value));
      if (!rows.hasNext()) throw new SourceExport.Failure(SourceExport.Reason.NOT_FOUND);
      var found = intent(rows.single());
      checkHost(found.payload().hostId(),found.context(),found.fence());
      return found;
    });
  }

  public TwinComposition.Outcome outcome(String principal, UUID request) {
    return read(tx -> {
      var rows = tx.run("""
          MATCH (c:KlabComposition {principal:$principal,request:$request})
          RETURN c.state AS state,c.context AS context,c.revision AS revision,c.cut AS cut,c.followStatus AS follow,
                 c.fence AS fence,c.homeHost AS host,CASE WHEN c.homeHost IS NULL THEN c.payload END AS legacy
          """,Map.of("principal",principal,"request",request.toString()));
      if (!rows.hasNext()) throw new SourceExport.Failure(SourceExport.Reason.NOT_FOUND);
      var row = rows.single();
      checkHost(homeHost(row),row.get("context").asString(),row.get("fence").asString(null));
      var state = TwinComposition.State.valueOf(row.get("state").asString());
      boolean active = state == TwinComposition.State.ACTIVE;
      var cut = active && !row.get("cut").isNull()
          ? List.of(Utils.Json.parseObject(row.get("cut").asString(),TwinComposition.Cut[].class))
          : List.<TwinComposition.Cut>of();
      return new TwinComposition.Outcome(request,state,active ? row.get("context").asString() : null,
          row.get("revision").asLong(0),cut,TwinComposition.FollowStatus.valueOf(row.get("follow").asString("ON_DEMAND")));
    });
  }

  private List<Branch> branches(String context) {
    return read(tx -> branches(tx,context));
  }

  private List<Branch> branches(TransactionContext tx,String context) {
    return tx.run("""
        MATCH (b:KlabImport {context:$context})
        RETURN b.side AS side,b.phase AS phase,b.manifest AS manifest,b.cursor AS cursor,
               b.boundary AS boundary,b.sequence AS sequence,b.complete AS complete,b.renewAt AS renewAt ORDER BY side
        """,Map.of("context",context)).list(row -> new Branch(row.get("side").asInt(),
            row.get("manifest").isNull() ? null : Utils.Json.parseObject(row.get("manifest").asString(),SourceExport.Reply.class),
            row.get("phase").asString(),row.get("cursor").isNull() ? null : UUID.fromString(row.get("cursor").asString()),
            row.get("boundary").asLong(-1),row.get("sequence").asLong(-1),row.get("complete").asBoolean(true),row.get("renewAt").asLong(-1)));
  }

  /** Serialize changes to one intent, then compare the persisted phase/cursor with the fetched page. */
  private boolean preparing(TransactionContext tx, Map<String,Object> parameters) {
    var rows = tx.run(INTENT + "SET c.state=c.state WITH c WHERE " + CompositionLineage.VISIBLE
        + " RETURN c.state AS state,c.fence AS fence",parameters);
    if (!rows.hasNext()) return false;
    var row = rows.single();
    checkFence((String)parameters.get("context"),row.get("fence").asString(null));
    return row.get("state").asString().equals("PREPARING");
  }

  private static SourceExport.Reply exchange(Function<SourceExport.Request,SourceExport.Reply> source,
                                              SourceExport.Request request) {
    var reply = source.apply(request);
    if (reply == null || reply.version() != request.version() || reply.twin() == null || reply.generation() == null
        || !request.source().identifies(reply.runtimeId(),reply.contextId())
        || request.generation() != null && !request.generation().equals(reply.generation()))
      throw new IllegalStateException("Source returned an inconsistent export identity");
    return reply;
  }

  private static SourceExport.Reply openSelection(Function<SourceExport.Request,SourceExport.Reply> source,
                                                  TwinComposition.Source selection) {
    try {
      return exchange(source, SourceExport.Request.openEvents(selection));
    } catch (SourceExport.Failure unsupported) {
      // An older HTTP peer maps an unsupported profile to the same 422 as a bad selection.
      if (unsupported.reason != SourceExport.Reason.PROFILE && unsupported.reason != SourceExport.Reason.SELECTION)
        throw unsupported;
      return exchange(source, SourceExport.Request.open(selection));
    }
  }

  private void enroll(String context, int side, CompositionLineage.Leaf selection,UUID expectedGrant,
                      Function<SourceExport.Request,SourceExport.Reply> source) {
    var manifest = openSelection(source, selection.source());
    var grant = manifest.grant();
    if (grant == null || grant.lease() == null || grant.snapshot() == null || grant.changesStart() == null
        || manifest.profile() == null || !(SourceExport.PROFILE.equals(manifest.profile().name())
            || SourceExport.EVENT_PROFILE.equals(manifest.profile().name())))
      throw new IllegalStateException("The source did not grant the requested export profile");
    if (selection.twin() != null && (!selection.twin().equals(manifest.twin()) || !selection.generation().equals(manifest.generation()))) {
      source.apply(manifest.resume(SourceExport.Operation.RELEASE,null,0));
      throw new TwinComposition.Conflict("The nested source generation changed");
    }
    var args = Map.<String,Object>of("context",context,"side",side,"manifest",Utils.Json.asString(manifest),
        "cursor",grant.snapshot().toString(),"sequence",grant.cut(),"delegation",Objects.toString(expectedGrant,""));
    boolean saved = write(tx -> preparing(tx,args) && tx.run(BRANCH + """
        WHERE b.phase='OPEN' AND coalesce(b.delegation,'')=$delegation
        SET b.manifest=$manifest,b.phase='SNAPSHOT',b.cursor=$cursor,b.sequence=$sequence REMOVE b.renewAt
        RETURN b.side AS side
        """,args).hasNext());
    if (!saved) source.apply(manifest.resume(SourceExport.Operation.RELEASE,null,0));
  }

  public TwinComposition.Activated compose(String principal, String session, TwinComposition request,
                                         Sources source) {
    return compose(new TwinLinkPolicy.Identity(principal,List.of()),session,request,source);
  }

  public TwinComposition.Activated compose(TwinLinkPolicy.Identity reader, String session, TwinComposition request,
                                           Sources source) {
    return finish(reader.principal(), reserve(reader,session,request,source), source);
  }

  private TwinComposition.Activated finish(String principal, Intent stored,
                                           Sources sources) {
    long deadline = System.nanoTime() + WAIT;
    var request = stored.payload();
    var context = stored.context();
    var grant = stored.grant();
    var source = sources.open(context,grant);
    while (stored.state() != TwinComposition.State.DELETED) {
      checkFence(context,stored.fence());
      stored.requireAncestors();
      if (!Objects.equals(grant,stored.grant())) throw new TwinComposition.Pending();
      var branches = branches(context);
      if (branches.size() != stored.leaves().size()) throw new TwinComposition.Conflict("The composition was deleted");
      if (stored.state() == TwinComposition.State.ACTIVE) {
        for (var b : branches) validateGrant(context,b,source,true);
        return new TwinComposition.Activated(request.requestId(),request.hostId(),context);
      }
      // Acquire all manifests before consuming the first snapshot.
      var open = branches.stream().filter(b -> b.phase().equals("OPEN")).findFirst();
      if (open.isPresent()) {
        int side = open.get().side();
        enroll(context,side,stored.leaves().get(side),grant,source);
      } else {
        var origins = new HashSet<UUID>();
        for (var branch : branches)
          if (!origins.add(branch.manifest().twin())) throw new TwinComposition.Conflict("Multiple routes identify the same source twin");
        var pending = branches.stream().filter(b -> !b.phase().equals("READY")).findFirst();
        if (pending.isPresent()) {
          advance(context,pending.get(),source,request.scientific());
        } else {
          for (var b : branches) validateGrant(context,b,source,true);
          if (publish(context,branches))
            return new TwinComposition.Activated(request.requestId(),request.hostId(),context);
        }
      }
      if (System.nanoTime() >= deadline) throw new TwinComposition.Pending();
      stored = find(principal,"context",context);
    }
    throw new TwinComposition.Conflict("The composed twin was deleted");
  }

  /** A page may end inside a source transaction. Keep the import private until all cuts close. */
  private void advance(String context, Branch branch, Function<SourceExport.Request,SourceExport.Reply> source,boolean scientific) {
    var page = fetch(context,branch,source,scientific);
    if (page == null) return;
    write(tx -> {
      if (preparing(tx,Map.of("context",context))) apply(tx,context,page,scientific);
      return null;
    });
  }

  private record Page(Branch from, SourceExport.Page data, String phase, UUID cursor,
                      long boundary, long sequence, boolean complete) {}

  private Page fetch(String context, Branch branch, Function<SourceExport.Request,SourceExport.Reply> source,boolean scientific) {
    boolean snapshot = branch.phase().equals("SNAPSHOT");
    var operation = snapshot ? SourceExport.Operation.SNAPSHOT : scientific ? SourceExport.Operation.TRANSACTION : SourceExport.Operation.CHANGES;
    // At the chosen boundary finish the current transaction without chasing newer commits.
    int limit = !scientific && branch.phase().equals("CHANGES") && branch.boundary() >= 0 && branch.sequence() >= branch.boundary() ? 1 : pageSize;
    SourceExport.Reply reply;
    try {
      if (branch.renewalDue()) renew(context,branch,source);
      reply = exchange(source,branch.manifest().resume(operation,branch.cursor(),limit));
    } catch (SourceExport.Failure failure) {
      restartExpired(context,branch,failure);
      return null;
    }
    var page = reply.page();
    if (!reply.twin().equals(branch.manifest().twin()) || page == null || page.next() == null
        || page.records() == null || page.records().size() > limit
        || page.more() && page.records().isEmpty()
        || page.records().isEmpty() != page.next().equals(branch.cursor())
        || page.watermark() < branch.sequence())
      throw new IllegalStateException("Invalid export page or continuation");
    long boundary = !snapshot && (branch.boundary() < 0 || branch.phase().equals("READY"))
        ? page.watermark() : branch.boundary();
    long sequence = branch.sequence();
    boolean complete = branch.complete();
    for (var entry : page.records()) {
      if (scientific && !snapshot && entry.sequence()!=page.watermark())
        throw new IllegalStateException("The source crossed the requested scientific transaction boundary");
      if (snapshot ? entry.sequence() != branch.manifest().grant().cut()
          : entry.sequence() > page.watermark() || (complete ? entry.sequence() <= sequence : entry.sequence() != sequence))
        throw new IllegalStateException("Source transaction sequence changed within a page");
      sequence = entry.sequence();
      complete = entry.last();
    }
    if (!page.more() && !complete) throw new IllegalStateException("Incomplete final source transaction");
    String phase = snapshot ? (page.more() ? "SNAPSHOT" : "CHANGES")
        : complete && (!page.more() || sequence >= boundary) ? "READY" : "CHANGES";
    UUID cursor = snapshot && !page.more() ? branch.manifest().grant().changesStart() : page.next();
    return new Page(branch,page,phase,cursor,boundary,!snapshot && !page.more() ? page.watermark() : sequence,complete);
  }

  private void apply(TransactionContext tx,String context,Page page,boolean scientific) {
    var branch = page.from();
    var args = new HashMap<String,Object>();
    args.put("context",context); args.put("side",branch.side()); args.put("old",branch.cursor().toString());
    args.put("from",branch.phase()); args.put("phase",page.phase()); args.put("cursor",page.cursor().toString());
    args.put("boundary",page.boundary()); args.put("sequence",page.sequence()); args.put("complete",page.complete());
    if (tx.run(BRANCH + """
        WHERE b.cursor=$old AND b.phase=$from
        SET b.cursor=$cursor,b.phase=$phase,b.sequence=$sequence,b.complete=$complete,b.boundary=$boundary
        RETURN b.side AS side
        """,args).hasNext()) {
      FederatedEvents.stage(tx, context, origin(branch), page.data().records(), "SNAPSHOT".equals(branch.phase()),
          SourceExport.EVENT_PROFILE.equals(branch.manifest().profile().name()));
      boolean ports=TwinComposition.isProjection(branch.manifest().contextId())
          && branch.manifest().profile().nodeFields()!=null
          && branch.manifest().profile().nodeFields().contains("inputPorts");
      if (ProjectionRecords.apply(tx,context,origin(branch),page.data().records(),ports))
        tx.run(INTENT + "SET c.topologyDirty=true",args).consume();
      if (scientific) RetainedCalculations.markChanges(tx,context,origin(branch),page.data().records());
    }
  }

  /** Poll each durable cursor under the current viewer. An unchanged cut keeps its revision. */
  public TwinComposition.Outcome refresh(String principal, UUID request, Sources sources) {
    var stored = find(principal,"request",request.toString());
    checkFence(stored.context(),stored.fence());
    stored.requireAncestors();
    String context = stored.context();
    boolean scientific=stored.payload().scientific();
    if (stored.historyGap()) throw new SourceExport.Failure(SourceExport.Reason.EXPIRED);
    if (stored.pending()>0) {
      authorize(context,principal,sources);
      return outcome(principal,request);
    }
    if (stored.state() == TwinComposition.State.ACTIVE) {
      var source = sources.open(context,stored.grant());
      var branches = branches(context);
      var pages = new ArrayList<Page>(branches.size());
      if (branches.size() != stored.leaves().size() || branches.stream().anyMatch(b -> !b.phase().equals("READY")))
        throw new TwinComposition.Pending();
      for (var b : branches) {
        var page = fetch(context,b,source,scientific);
        if (page == null) throw new TwinComposition.Pending();
        pages.add(page);
      }
      if (pages.stream().anyMatch(page -> !page.data().records().isEmpty())) {
        if (scientific && pages.stream().filter(p -> !p.data().records().isEmpty()).count()>1) {
          // Give each origin a turn while preserving every observable source transaction as a separate C cut.
          int start=(int)(stored.revision()%pages.size());
          while (pages.get(start).data().records().isEmpty()) start=(start+1)%pages.size();
          var chosen=pages.get(start);
          pages.removeIf(p -> p!=chosen && !p.data().records().isEmpty());
        }
        var args = Map.<String,Object>of("context",context,"revision",stored.revision());
        write(tx -> {
          // A competing refresh may already have published these pages or started a resnapshot.
          var locked = tx.run(INTENT + """
              SET c.state=c.state WITH c WHERE c.state='ACTIVE' AND c.revision=$revision AND coalesce(c.pendingCount,0)=0
              SET c.state='PREPARING' RETURN c.fence AS fence
              """,args);
          if (locked.hasNext()) {
            checkFence(context,locked.single().get("fence").asString(null));
            for (var page : pages) apply(tx,context,page,scientific);
          }
          return null;
        });
      } else {
        var current = outcome(principal,request);
        if (current.state() == TwinComposition.State.ACTIVE && current.projectionRevision() == stored.revision())
          return current;
      }
      stored = find(principal,"request",request.toString());
    }
    finish(principal,stored,sources);
    var current = outcome(principal,request);
    if (current.state() != TwinComposition.State.ACTIVE) throw new TwinComposition.Pending();
    return current;
  }

  private static String origin(Branch b) { return b.manifest().twin() + "/" + b.manifest().generation(); }

  private boolean publish(String context, List<Branch> branches) {
    record Publication(long revision, List<String> recipients) {}
    Publication cutPublished = write(tx -> {
      var cut = branches.stream().map(b -> new TwinComposition.Cut(b.manifest().twin(),b.manifest().generation(),b.sequence())).toList();
      var args = Map.<String,Object>of("context",context,"cursors",branches.stream().map(b -> b.cursor().toString()).toList(),
          "cut",Utils.Json.asString(cut));
      if (!preparing(tx,args)) return null;
      long ready = tx.run("""
          MATCH (b:KlabImport {context:$context,phase:'READY'}) WHERE b.cursor=$cursors[b.side] RETURN count(b) AS n
          """,args).single().get("n").asLong();
      if (ready != branches.size()) return null;
      var state = tx.run(INTENT + "RETURN coalesce(c.topologyDirty,true) AS dirty,c.historySides AS history,c.delegation AS grant,c.calculationCount AS outputs,c.watched AS watched,"
          + CompositionLineage.VISIBLE+" AS eligible",args).single();
      if (!state.get("eligible").asBoolean()) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
      if (state.get("dirty").asBoolean())
        ProjectionRecords.publish(tx,context);
      long revision = tx.run(INTENT + "SET c.state='ACTIVE',c.revision=coalesce(c.revision,0)+1,c.cut=$cut,c.topologyDirty=false RETURN c.revision AS revision",args)
          .single().get("revision").asLong();
      int pending = state.get("outputs").asInt(0)>0 ? RetainedCalculations.enqueue(tx,context,revision) : 0;
      if (!state.get("history").isNull()) {
        var sides = state.get("history").asList(org.neo4j.driver.Value::asInt);
        var positions = branches.stream().filter(b -> sides.contains(b.side())).map(b -> Map.of(
            "origin",origin(b),"lease",b.manifest().grant().lease().toString(),"host",b.manifest().runtimeId(),
            "source",b.manifest().contextId(),"sequence",b.sequence())).toList();
        if (!positions.isEmpty()) {
          tx.run("""
              UNWIND $positions AS pos CREATE (h:KlabCompositionCut {context:$context,revision:$revision,grant:$grant}) SET h+=pos
              """,Map.of("positions",positions,"context",context,"revision",revision,"grant",state.get("grant").asString())).consume();
          if (revision>256) tx.run("MATCH (h:KlabCompositionCut {context:$context,revision:$old}) DELETE h",
              Map.of("context",context,"old",revision-256)).consume();
        }
      }
      return new Publication(revision, pending==0 && state.get("watched").asBoolean(false)
          ? journalCut(tx, context, revision) : List.of());
    });
    if (cutPublished == null) return false;
    if (notifications != null && !cutPublished.recipients().isEmpty())
      notifications.committed(context, cutPublished.recipients(), cutPublished.revision());
    return true;
  }

  /** Verify all source authorities for this viewer, including on an already attached scope. */
  public long authorize(String context, String principal, Sources sources) {
    var stored = find(principal,"context",context);
    checkFence(context,stored.fence());
    stored.requireAncestors();
    if (stored.state() != TwinComposition.State.ACTIVE) throw new SourceExport.Failure(SourceExport.Reason.NOT_FOUND);
    var branches = branches(context);
    if (branches.size() != stored.leaves().size()) throw new SourceExport.Failure(SourceExport.Reason.NOT_FOUND);
    var source = sources.open(context,stored.grant());
    for (var b : branches) validateGrant(context,b,source,false);
    return stored.revision();
  }

  /** Resolve the durable request identity for ordinary context disposal. */
  public UUID requestId(String context, String principal) {
    return find(principal,"context",context).payload().requestId();
  }

  private void validateGrant(String context, Branch b, Function<SourceExport.Request,SourceExport.Reply> source,
                             boolean allowResnapshot) {
    if (!b.phase().equals("READY")) throw new TwinComposition.Pending();
    try {
      var manifest = b.manifest();
      SourceExport.Reply confirmed;
      try {
        confirmed = exchange(source,manifest.resume(SourceExport.Operation.CHECK,null,0));
      } catch (SourceExport.Failure unsupportedCheck) {
        if (unsupportedCheck.reason != SourceExport.Reason.INVALID) throw unsupportedCheck;
        // Original v1 exporters validate the very same grant during renewal.
        confirmed = renew(context,b,source);
      }
      if (confirmed.profile()==null && b.renewalDue() && confirmed.grant()!=null
          && confirmed.grant().expires() - System.currentTimeMillis() < 60_000)
        confirmed = renew(context,b,source);
      if (!manifest.twin().equals(confirmed.twin()) || confirmed.grant() == null
          || !manifest.grant().lease().equals(confirmed.grant().lease()))
        throw new IllegalStateException("Source did not confirm the pinned selection");
    } catch (SourceExport.Failure failure) {
      if (!allowResnapshot) throw failure;
      restartExpired(context,b,failure);
      throw new TwinComposition.Pending();
    }
  }

  private SourceExport.Reply renew(String context,Branch branch,Function<SourceExport.Request,SourceExport.Reply> source) {
    var before=branch.manifest();
    var reply=exchange(source,before.resume(SourceExport.Operation.RENEW,null,0));
    var grant=reply.grant();
    if (grant==null || !before.twin().equals(reply.twin()) || !before.grant().lease().equals(grant.lease())
        || before.grant().cut()!=grant.cut() || !before.grant().changesStart().equals(grant.changesStart()))
      throw new IllegalStateException("The renewal changed the enrolled source snapshot");
    var now=System.currentTimeMillis();
    if (grant.expires()<=now) throw new SourceExport.Failure(SourceExport.Reason.EXPIRED);
    // At the original deadline no further renewal can extend the lease.
    long next=grant.expires()-now>60_000 ? grant.expires()-60_000 : grant.expires();
    var args=Map.<String,Object>of("context",context,"side",branch.side(),"cursor",branch.cursor().toString(),"next",next);
    write(tx -> {
      var checkpoint=tx.run(INTENT+"SET c.state=c.state WITH c WHERE c.state<>'DELETED' "+BRANCH+"""
          WHERE b.cursor=$cursor SET b.renewAt=$next RETURN c.fence AS fence
          """,args);
      if (checkpoint.hasNext()) checkFence(context,checkpoint.single().get("fence").asString(null));
      return null;
    });
    return reply;
  }

  private void restartExpired(String context, Branch b, SourceExport.Failure failure) {
    if (failure.reason != SourceExport.Reason.EXPIRED && failure.reason != SourceExport.Reason.GENERATION) throw failure;
    var args = Map.<String,Object>of("context",context,"side",b.side(),"old",b.cursor().toString(),"origin",origin(b),
        "sequence",b.sequence());
    boolean historyGap = write(tx -> {
      // Neither missed source computations nor observed events can be recovered from a baseline.
      var gap = tx.run(INTENT + "SET c.state=c.state WITH c WHERE c.state <> 'DELETED' AND (c.calculationCount>0 OR "
          + "EXISTS { MATCH (n:Context)-[:INHERITS*0..1]->(:Context)-[:WATCHES_COMPOSITION]->(c) "
          + "WHERE n.ownerAccount=c.principal AND any(k IN n.agentEventTypes WHERE k STARTS WITH '@event:' OR k='CONTEXT_OCCURRENCE_BOUNDARY') }) " + BRANCH + """
          WHERE b.cursor=$old SET c.historyGap=$origin,c.gapSequence=$sequence,c.followStatus='DEGRADED'
          RETURN c.fence AS fence
          """,args);
      if (gap.hasNext()) {
        checkFence(context,gap.single().get("fence").asString(null));
        return true;
      }
      var found = tx.run(INTENT + "SET c.state=c.state WITH c WHERE c.state <> 'DELETED' " + BRANCH + """
          WHERE b.cursor=$old SET c.state='PREPARING',c.topologyDirty=true,b.phase='OPEN',b.cursor=null,b.manifest=null,
            b.sequence=null,b.boundary=null,b.complete=null
          REMOVE c.klabExportGeneration RETURN c.fence AS fence
          """,args);
      if (found.hasNext()) {
        checkFence(context,found.single().get("fence").asString(null));
        ProjectionRecords.reset(tx,args);
      }
      return false;
    });
    if (historyGap) throw failure;
  }

  public void delete(String principal, UUID request, Sources sources) {
    var stored = find(principal,"request",request.toString());
    var context = stored.context();
    record Cleanup(UUID grant,List<Branch> branches) {}
    var cleanup = write(tx -> {
      var args = Map.<String,Object>of("context",context);
      var row = tx.run(INTENT + "SET c.state='DELETED' RETURN c.delegation AS grant,c.fence AS fence,c.scientific AS scientific",args).single();
      checkFence(context,row.get("fence").asString(null));
      var grant = row.get("grant");
      if (row.get("scientific").asBoolean(false)) RetainedCalculations.clear(tx,context);
      tx.run(INTENT + "MATCH (:Context)-[r:WATCHES_COMPOSITION]->(c) DELETE r", args).consume();
      ProjectionRecords.delete(tx,args);
      return new Cleanup(grant.isNull() ? null : UUID.fromString(grant.asString()),branches(tx,context));
    });
    // Keep an unacknowledged release durable. The user may retry and source leases also expire.
    RuntimeException unavailable = null;
    var source = sources.open(context,cleanup.grant());
    for (var b : cleanup.branches()) {
      if (b.manifest() != null) {
        try {
          var reply = source.apply(b.manifest().resume(SourceExport.Operation.RELEASE,null,0));
          if (!reply.released()) throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
        } catch (SourceExport.Failure failure) {
          if (failure.reason != SourceExport.Reason.EXPIRED && failure.reason != SourceExport.Reason.NOT_FOUND
              && failure.reason != SourceExport.Reason.GENERATION && failure.reason != SourceExport.Reason.FORBIDDEN) {
            unavailable = failure;
            continue;
          }
        } catch (RuntimeException failure) {
          unavailable = failure;
          continue;
        }
      }
      write(tx -> {
        var params = Map.<String,Object>of("context",context,"side",b.side());
        var lock = tx.run(INTENT+"SET c.state=c.state RETURN c.fence AS fence",params).single();
        checkFence(context,lock.get("fence").asString(null));
        return tx.run(BRANCH+"DELETE b",params).consume();
      });
    }
    if (unavailable != null) throw unavailable;
  }

  /** The owner has matching Hub and source consent for every branch. Re-enroll under the new grant. */
  public void bind(String principal, UUID request, UUID grant,long revision, Sources sources) {
    bind(principal,request,new TwinDelegation.Binding(grant,List.of()),revision,sources);
  }

  public void bind(String principal,UUID request,TwinDelegation.Binding binding,long revision,Sources sources) {
    bind(principal,request,binding,revision,sources,List.of());
  }

  public void bind(String principal,UUID request,TwinDelegation.Binding binding,long revision,Sources sources,List<Integer> historySides) {
    var grant = binding.grant();
    var stored = find(principal,"request",request.toString());
    if (grant.equals(stored.grant())) {
      if (!binding.dependencies().equals(dependencies(principal,request,grant)))
        throw new TwinComposition.Conflict("The grant already has a different dependency manifest");
      return;
    }
    var prior = write(tx -> {
      var args = Map.<String,Object>of("context",stored.context(),"grant",grant.toString(),"revision",revision,
          "assets",Utils.Json.asString(binding.dependencies()),"history",List.copyOf(historySides));
      var lock = tx.run(INTENT + """
          SET c.state=c.state WITH c WHERE c.state='ACTIVE' AND c.revision=$revision
          RETURN c.delegation AS previous,c.fence AS fence
          """,args);
      if (!lock.hasNext()) throw new TwinComposition.Conflict("The projection changed during delegation");
      var row = lock.single();
      checkFence(stored.context(),row.get("fence").asString(null));
      if (writer != null) throw new UnsupportedOperationException("The shared-store placement profile requires on-demand source grants");
      var previous = row.get("previous").asString(null);
      if (!Objects.equals(previous,Objects.toString(stored.grant(),null))) throw new TwinComposition.Pending();
      var branches = branches(tx,stored.context());
      if (previous!=null && stored.payload().scientific()) RetainedCalculations.clear(tx,stored.context());
      FederatedEvents.discard(tx,stored.context());
      tx.run("MATCH (h:KlabCompositionCut {context:$context}) DELETE h",args).consume();
      for (var branch : branches) ProjectionRecords.reset(tx,Map.of("context",stored.context(),"origin",origin(branch)));
      tx.run(INTENT + """
          SET c.state='PREPARING',c.delegation=$grant,c.dependencies=$assets,c.topologyDirty=true,c.followStatus='RESYNCING',
              c.historySides=CASE WHEN size($history)>0 THEN $history END
          REMOVE c.dependencyBoot,c.dependencyRevision,c.pendingCount,c.calculationCount,c.historyGap,c.gapSequence,c.klabExportGeneration
          WITH c MATCH (b:KlabImport {context:c.context})
          SET b.delegation=$grant,b.phase='OPEN',b.cursor=null,b.manifest=null,b.sequence=null,b.boundary=null,b.complete=null
          """,args).consume();
      return branches;
    });
    // Superseded grants are bounded by source expiry even if the caller disconnects during release.
    var exchange = sources.open(stored.context(),stored.grant());
    for (var branch : prior) {
      try { exchange.apply(branch.manifest().resume(SourceExport.Operation.RELEASE,null,0)); }
      catch (RuntimeException unavailable) {
        org.integratedmodelling.common.logging.Logging.INSTANCE.warn("A superseded source lease will expire");
      }
    }
  }

  /** Retained for callers predating independent publication streams. */
  public List<TwinComposition.Source> nativeSources(String principal,UUID id) {
    return origins(principal,id);
  }

  /** Ordered export origins, including independently owned composition publications. */
  public List<TwinComposition.Source> origins(String principal,UUID id) {
    var intent=find(principal,"request",id.toString());
    intent.requireAncestors();
    return intent.leaves().stream().map(CompositionLineage.Leaf::source).toList();
  }

  public record PublicationAuthority(String producer,UUID grant,List<SourceExport.Origin> origins,
                                     List<TwinDelegation.Dependency> dependencies,Set<String> contributors) {}

  /** One local read. Recheck a producer's own delegation outside the graph transaction. */
  public Optional<PublicationAuthority> publicationAuthority(TwinLinkPolicy.Identity reader,TwinComposition.Source input,
                                                             UUID generation,String beneficiary) {
    return read(tx -> {
      var rows=tx.run("""
          MATCH (c:KlabComposition {context:$context,homeHost:$host,state:'ACTIVE',klabExportGeneration:$generation})
          WHERE c.fence IS NULL AND """+" "+CompositionLineage.VISIBLE+"""
          RETURN c.delegation AS grant,c.dependencies AS dependencies,c.payload AS payload,c.leaves AS leaves,c.cut AS cut,
                 c.principal AS producer,c.klabLinkRevision AS revision,c.calculationCount AS results
          """,Map.of("context",input.contextId(),"host",host,"generation",generation.toString()));
      if (!rows.hasNext()) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
      var row=rows.single();
      String producer=row.get("producer").asString();
      var access=TwinLinks.access(tx,input.contextId(),reader,producer,!row.get("revision").isNull());
      if (row.get("grant").isNull()) return Optional.empty();
      Set<String> contributors=Set.of();
      if (!producer.equals(beneficiary) && row.get("results").asLong(0)>0) {
        // Only the inputs actually bound to exported calculations need permission for
        // onward publication. Group all their ports by origin before contacting providers.
        var ids=access.rule()==null ? List.<Long>of() : access.rule().observations();
        contributors=Set.copyOf(tx.run("""
            MATCH (o:KlabOwnedCalculation {context:$context})-[:FEDERATION_PORT]->(i:KlabProjectionRecord)
            WHERE size($ids)=0 OR o.id IN $ids
            RETURN DISTINCT i.origin AS origin
            """,Map.of("context",input.contextId(),"ids",ids)).list(r -> r.get("origin").asString()));
      }
      var inputs=CompositionLineage.origins(row,input);
      if (!contributors.isEmpty() && !inputs.stream().map(pin -> pin.twin()+"/"+pin.generation())
          .collect(java.util.stream.Collectors.toSet()).containsAll(contributors))
        throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
      return Optional.of(new PublicationAuthority(producer,UUID.fromString(row.get("grant").asString()),
          inputs,dependencies(row.get("dependencies")),contributors));
    });
  }

  public TwinComposition request(String principal,UUID id) { return find(principal,"request",id.toString()).payload(); }

  private static List<TwinDelegation.Dependency> dependencies(org.neo4j.driver.Value encoded) {
    return encoded.isNull() ? List.of() : List.of(Utils.Json.parseObject(encoded.asString(),TwinDelegation.Dependency[].class));
  }

  public List<TwinDelegation.Dependency> dependencies(String principal,UUID id,UUID grant) {
    return read(tx -> {
      var rows = tx.run("MATCH (c:KlabComposition {principal:$principal,request:$id,delegation:$grant}) "
          +"WHERE c.state<>'DELETED' RETURN c.dependencies AS assets",Map.of("principal",principal,"id",id.toString(),"grant",grant.toString()));
      if (!rows.hasNext()) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
      return dependencies(rows.single().get("assets"));
    });
  }

  public boolean boundTo(String principal, UUID id, UUID grant) {
    var intent = find(principal,"request",id.toString());
    return intent.state() != TwinComposition.State.DELETED && grant.equals(intent.grant());
  }

  public record SelectedRevision(String context,UUID grant,SourceValues.Revision revision) {
    public SourceValues.Request range(SourceValues.InProjection window) {
      return new SourceValues.Request(1,revision.source(),revision.twin(),revision.generation(),revision.lease(),
          revision.observationId(),revision.revision(),window.partition(),window.offset(),window.count());
    }
  }

  public SelectedRevision selectedRevision(String principal,UUID id,SourceValues.ProjectedRevision window) {
    return selectedRevisions(principal,id,window.projectionRevision(),Map.of(window.observationId(),window.revision()))
        .get(window.observationId());
  }

  public record HistoricalRevision(SelectedRevision input,long sequence) {}

  /** Resolve the recorded bearer to an actual observation in the same published projection. */
  public long bearerId(String principal,UUID request,long cut,SourceValues.Evidence evidence) {
    var bearer = evidence.bearer();
    if (bearer==null) throw new TwinComposition.Conflict("The selected source has no visible bearer");
    return read(tx -> {
      var rows=tx.run("""
          MATCH (c:KlabComposition {principal:$principal,request:$request,state:'ACTIVE',revision:$cut}),
                (b:KlabProjectedObservation {context:c.context,origin:$origin,key:$key,observable:$meaning,originUrn:$urn})
          RETURN b.id AS id
          """,Map.of("principal",principal,"request",request.toString(),"cut",cut,"origin",evidence.twin()+"/"+evidence.generation(),
              "key","o:"+bearer.id(),"meaning",bearer.observable(),"urn",bearer.urn()));
      if (!rows.hasNext()) throw new TwinComposition.Conflict("The source bearer differs from the current projection");
      return rows.single().get("id").asLong();
    });
  }

  /** Map a known C cut to its original lease. The source verifies the header as of that sequence. */
  public HistoricalRevision historicalRevision(String principal,UUID request,SourceValues.ProjectedRevision wanted) {
    return read(tx -> {
      var rows = tx.run("""
          MATCH (c:KlabComposition {principal:$principal,request:$request,state:'ACTIVE'}),
                (o:KlabProjectedObservation {context:c.context,id:$id}),
                (h:KlabCompositionCut {context:c.context,revision:$cut,origin:o.origin})
          WHERE h.grant=c.delegation AND c.fence IS NULL
          RETURN c.context AS context,c.delegation AS grant,h.origin AS origin,h.lease AS lease,h.sequence AS sequence,
                 h.host AS host,h.source AS source,o.originId AS native
          """,Map.of("principal",principal,"request",request.toString(),"id",wanted.observationId(),"cut",wanted.projectionRevision()));
      if (!rows.hasNext()) throw new SourceExport.Failure(SourceExport.Reason.NOT_FOUND);
      var row = rows.single();
      var origin = row.get("origin").asString().split("/",2);
      var source = new TwinComposition.Source(row.get("host").asString(),row.get("source").asString(),List.of(),null);
      var revision = new SourceValues.Revision(source,UUID.fromString(origin[0]),UUID.fromString(origin[1]),
          UUID.fromString(row.get("lease").asString()),row.get("native").asLong(),wanted.revision());
      return new HistoricalRevision(new SelectedRevision(row.get("context").asString(),UUID.fromString(row.get("grant").asString()),revision),
          row.get("sequence").asLong());
    });
  }

  /** Map all selected observations against one cut. Read the branch manifests once per request. */
  public Map<Long,SelectedRevision> selectedRevisions(String principal,UUID id,long revision,Map<Long,String> heads) {
    if (heads.isEmpty() || heads.size()>32) throw new IllegalArgumentException("Invalid input selection size");
    return read(tx -> {
      var args = Map.<String,Object>of("principal",principal,"request",id.toString(),"ids",List.copyOf(heads.keySet()));
      var rows = tx.run("""
          MATCH (c:KlabComposition {principal:$principal,request:$request,state:'ACTIVE'})
          WHERE """ + " " + CompositionLineage.VISIBLE + """
          UNWIND $ids AS id MATCH (o:KlabProjectedObservation {context:c.context,id:id})
          RETURN c.context AS context,c.revision AS revision,c.delegation AS grant,o.origin AS origin,
                 o.id AS localId,o.originId AS sourceId,o.storageRevision AS head
          """,args).list();
      if (rows.size()!=heads.size()) throw new SourceExport.Failure(SourceExport.Reason.NOT_FOUND);
      var first = rows.getFirst();
      if (first.get("revision").asLong()!=revision) throw new TwinComposition.Conflict("The published cut changed");
      String context = first.get("context").asString();
      var grant = first.get("grant").isNull() ? null : UUID.fromString(first.get("grant").asString());
      var manifests = new HashMap<String,SourceExport.Reply>();
      for (var b : branches(tx,context)) {
        if (!b.phase().equals("READY")) throw new TwinComposition.Pending();
        manifests.put(origin(b),b.manifest());
      }
      var selected = new HashMap<Long,SelectedRevision>();
      for (var row : rows) {
        long localId = row.get("localId").asLong();
        String head = heads.get(localId);
        if (!head.equals(row.get("head").asString(null)))
          throw new TwinComposition.Conflict("The requested source revision is outside the published cut");
        var source = manifests.get(row.get("origin").asString());
        if (source == null) throw new TwinComposition.Pending();
        var route = new TwinComposition.Source(source.runtimeId(),source.contextId(),List.of(),null);
        var publication = new SourceValues.Revision(route,source.twin(),source.generation(),source.grant().lease(),
            row.get("sourceId").asLong(),head);
        selected.put(localId,new SelectedRevision(context,grant,publication));
      }
      return Map.copyOf(selected);
    });
  }

  /** Keyset scan. Empty deployments pay no source requests. */
  public List<Subscription> subscriptions(String after,int limit) {
    return read(tx -> tx.run("""
        MATCH (c:KlabComposition) WHERE c.delegation IS NOT NULL AND c.state<>'DELETED' AND c.context>$after
          AND ($host='' OR c.homeHost IS NULL OR c.homeHost=$host)
        RETURN c.context AS context,c.principal AS principal,c.request AS request,c.delegation AS grant,c.followStatus AS status,
               c.homeHost AS host,CASE WHEN c.homeHost IS NULL THEN c.payload END AS legacy,
            c.dependencies AS assets,c.dependencyBoot AS boot,c.dependencyRevision AS checked,c.scientific AS scientific,c.pendingCount AS pending
        ORDER BY c.context LIMIT $limit
        """,Map.of("host",Objects.toString(host,""),"after",after,"limit",limit)).list(row -> new Subscription(row.get("principal").asString(),
            UUID.fromString(row.get("request").asString()),row.get("context").asString(),UUID.fromString(row.get("grant").asString()),
            TwinComposition.FollowStatus.valueOf(row.get("status").asString("RESYNCING")),homeHost(row),
            dependencies(row.get("assets")),row.get("boot").asString(null),row.get("checked").asLong(-1),
            row.get("scientific").asBoolean(false),row.get("pending").asInt(0))));
  }

  private static String homeHost(org.neo4j.driver.Record row) {
    return row.get("host").isNull() ? Utils.Json.parseObject(row.get("legacy").asString(),TwinComposition.class).hostId()
        : row.get("host").asString();
  }

  private void followStatus(Subscription work,TwinComposition.FollowStatus status) {
    if (status == work.status()) return;
    write(tx -> tx.run(INTENT + """
        SET c.state=c.state WITH c WHERE c.fence IS NULL AND c.delegation=$grant AND c.state <> 'DELETED' AND coalesce(c.followStatus,'')<>$status
        SET c.followStatus=$status
        """,Map.of("context",work.context(),"grant",work.grant().toString(),"status",status.name())).consume());
  }

  /** One bounded sweep of the persisted grants. No Engine or user credential participates. */
  public String follow(String after, int limit, Sources sources) {
    return follow(after,limit,sources,null,null);
  }

  /** Recheck named dependencies on the first sweep after restart and when the cut advances. */
  public String follow(String after,int limit,Sources sources,String boot,java.util.function.Consumer<Subscription> checkDependencies) {
    return follow(after,limit,sources,boot,checkDependencies,null);
  }
  public String follow(String after,int limit,Sources sources,String boot,java.util.function.Consumer<Subscription> checkDependencies,
                       java.util.function.Consumer<Subscription> processResults) {
    if (limit < 1 || limit > 64) throw new IllegalArgumentException("Invalid subscription batch size");
    var work = subscriptions(after,limit);
    String next = after;
    for (var subscription : work) {
      if (Thread.currentThread().isInterrupted()) return next;
      next = subscription.context();
      if (host != null && !host.equals(subscription.homeHost())) continue;
      try {
        var cut = refresh(subscription.principal(),subscription.request(),sources);
        if (!subscription.dependencies().isEmpty() && (subscription.status()!=TwinComposition.FollowStatus.CURRENT
            || boot==null || !boot.equals(subscription.checkedBoot())
            || cut.projectionRevision()!=subscription.checkedRevision())) {
          if (boot==null || checkDependencies==null) throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
          checkDependencies.accept(subscription);
          var args = Map.<String,Object>of("context",subscription.context(),"grant",subscription.grant().toString(),
              "assets",Utils.Json.asString(subscription.dependencies()),"revision",cut.projectionRevision(),"boot",boot);
          var recorded = write(tx -> tx.run(INTENT + """
              SET c.state=c.state WITH c WHERE c.state='ACTIVE' AND c.fence IS NULL AND c.revision=$revision
                AND c.delegation=$grant AND c.dependencies=$assets
              SET c.dependencyBoot=$boot,c.dependencyRevision=$revision RETURN c.revision
              """,args).hasNext());
          if (!recorded) continue;
        }
        if (subscription.scientific() && (subscription.pending()>0 || cut.projectionRevision()!=subscription.checkedRevision())) {
          if (processResults!=null) processResults.accept(subscription);
          else if (subscription.pending()>0) throw new TwinComposition.Pending();
        }
        followStatus(subscription,TwinComposition.FollowStatus.CURRENT);
      } catch (TwinComposition.Pending resumable) {
        followStatus(subscription,TwinComposition.FollowStatus.RESYNCING);
      } catch (RuntimeException unavailable) {
        followStatus(subscription,TwinComposition.FollowStatus.DEGRADED);
      }
    }
    return work.size() < limit ? "" : next;
  }
}
