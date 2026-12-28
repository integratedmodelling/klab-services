package org.integratedmodelling.klab.services.runtime.neo4j;

import org.integratedmodelling.klab.services.runtime.UsageCollector;
import org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader.InvalidCacheLoadException;
import com.google.common.util.concurrent.UncheckedExecutionException;
import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;
import org.integratedmodelling.common.knowledge.CohortImpl;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.common.services.client.runtime.KnowledgeGraphQuery;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.impl.HistogramImpl;
import org.integratedmodelling.klab.api.data.impl.LinkImpl;
import org.integratedmodelling.klab.api.digitaltwin.ContextEvent;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.digitaltwin.ObservedEvent;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.exceptions.KlabInternalErrorException;
import org.integratedmodelling.klab.api.exceptions.KlabStorageException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Cohort;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.knowledge.observation.scale.Extent;
import org.integratedmodelling.klab.api.knowledge.observation.scale.Scale;
import org.integratedmodelling.klab.api.knowledge.observation.scale.space.Projection;
import org.integratedmodelling.klab.api.knowledge.observation.scale.space.Space;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.integratedmodelling.klab.runtime.scale.space.ShapeImpl;
import org.integratedmodelling.klab.runtime.scale.space.TileImpl;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.provenance.Agent;
import org.integratedmodelling.klab.api.provenance.Plan;
import org.integratedmodelling.klab.api.provenance.Provenance;
import org.integratedmodelling.klab.api.provenance.impl.ActivityImpl;
import org.integratedmodelling.klab.api.provenance.impl.AgentImpl;
import org.integratedmodelling.klab.api.provenance.impl.PlanImpl;
import org.integratedmodelling.klab.api.scope.*;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.resolver.Coverage;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.objects.ContextInfo;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceValues;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment;
import org.integratedmodelling.klab.api.services.runtime.objects.SessionInfo;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinLinkPolicy;
import org.integratedmodelling.klab.common.data.impl.ShardImpl;
import org.integratedmodelling.klab.runtime.scale.space.ShapeImpl;
import org.integratedmodelling.klab.utilities.Utils;
import org.integratedmodelling.klab.api.documentation.FlowChart;
import org.integratedmodelling.klab.api.documentation.OpenEOProcessGraph;
import org.locationtech.jts.io.ParseException;
import org.locationtech.jts.io.WKBReader;
import org.neo4j.cypherdsl.core.*;
import org.neo4j.driver.*;

/**
 * TODO check spatial queries:
 * https://www.lyonwj.com/blog/neo4j-spatial-procedures-congressional-boundaries and
 * https://neo4j-contrib.github.io/spatial/0.24-neo4j-3.1/index.html
 *
 * <p>TODO must figure out where the heck the neo4j-spatial-5.20.0.jar is (no, it's not in
 * https://github.com/neo4j-contrib/m2 nor in osgeo)
 */
public abstract class KnowledgeGraphNeo4j extends AbstractKnowledgeGraph {

  private static final Set<String> OBSERVATION_PROPERTIES =
      Set.of(
          Queries.OWNER_CONTEXT,
          SUPPLIED_VALUE,
          "templateOrigin",
          "inputRevision",
          "inputInstant",
          "individualEvent",
          "eventStartedAt",
          "eventEndedAt",
          "storageRevision",
          "perceptionRevision",
          "semanticRevision",
          // Neo4j Spatial Constants.PROP_TYPE, injected by spatial.addNode for WKB observations.
          // This is index structure, not a legacy flattened user metadata entry.
          "gtype",
          GraphModel.Fields.METADATA,
          GraphModel.Fields.NAME,
          GraphModel.Fields.TYPE,
          GraphModel.Fields.URN,
          GraphModel.Fields.CHILDREN_COUNT,
          GraphModel.Fields.SEMANTICTYPE,
          GraphModel.Fields.SEMANTICS,
          GraphModel.Fields.OBSERVABLE,
          GraphModel.Fields.ANNOTATIONS_JSON,
          GraphModel.Fields.ANNOTATION_PRIORITIES,
          GraphModel.Fields.ID,
          GraphModel.Fields.PARENT_ID,
          GraphModel.Fields.EVENT_TIMESTAMPS,
          GraphModel.Fields.RESOLVED_COVERAGE,
          GraphModel.Fields.HISTOGRAMS,
          GraphModel.Fields.HISTOGRAM,
          GraphModel.Fields.SUBSTANTIAL,
          GraphModel.Fields.ADAPTER_ID,
          GraphModel.Fields.ADAPTER_PARAMETERS,
          GraphModel.Fields.FILL_CURVE,
          GraphModel.Fields.SUGGESTED_SPLITS,
          GraphModel.Fields.MAX_BUFFER_SIZE,
          GraphModel.Fields.MIN_SPLIT_SIZE,
          GraphModel.Fields.DATA_TYPE,
          GraphModel.Fields.SHAPE,
          GraphModel.Fields.LATITUDE,
          GraphModel.Fields.LONGITUDE);

  protected Driver driver;
  RuntimeStatistics statistics;
  private org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.Twin usageTwin;

  public boolean measuresUsage() { return statistics != null && usageTwin != null; }

  /** Capture authorization before dispatch, including attempts which never open a write transaction. */
  public java.util.function.BiConsumer<UsageProtocol.Outcome,Long> sample(
      ContextScope scope, UsageProtocol.Kind kind) {
    if (!measuresUsage()) return null;
    var snapshot = newUsage(scope).finish(List.of(),List.of(),"diagnostic");
    var twin = usageTwin;
    var journal = statistics.incidents;
    var id = java.util.UUID.randomUUID().toString();
    var start = System.nanoTime();
    return (outcome,bytes) -> journal.append(new UsageProtocol.Event(kind,id,System.currentTimeMillis(),
        twin,snapshot.authority().account(),kind.name(),null,snapshot,
        new UsageProtocol.Sample(outcome,(System.nanoTime()-start)/1_000_000,bytes)));
  }

  public UsageCollector newUsage(ContextScope scope) {
    return new UsageCollector(statistics.authority(scope,usageTwin));
  }

  void bindStatistics(TwinDeployment.Source deployment) {
    if (statistics != null) usageTwin = statistics.twin(rootContextId, deployment);
  }

  public void recordExecutionFailure(Throwable failure) {
    if (statistics == null) return;
    while ((failure instanceof java.util.concurrent.CompletionException
        || failure instanceof java.util.concurrent.ExecutionException) && failure.getCause() != null)
      failure = failure.getCause();
    // Absence of a model, rejected input and cancellation are ordinary outcomes.
    if (failure instanceof IllegalStateException || failure instanceof NullPointerException
        || failure instanceof ArithmeticException || failure instanceof IndexOutOfBoundsException
        || failure instanceof KlabStorageException
        || failure instanceof org.integratedmodelling.klab.api.exceptions.KlabInternalErrorException)
      recordIncident("execution", "EXECUTION_FAILED", failure, 0);
  }

  public void recordIncident(String phase, String code, Throwable failure, long committed) {
    if (statistics != null && usageTwin != null && failure != null
        && !(failure instanceof java.util.concurrent.CancellationException)
        && !(failure instanceof InterruptedException))
      statistics.incidents.record(usageTwin, phase, code, failure,
          committed > 0 ? Long.toString(committed) : null);
  }
  private FixedHostCompositions compositions;

  public synchronized FixedHostCompositions compositions() {
    if (compositions == null) compositions = new FixedHostCompositions(driver, 128);
    return compositions;
  }

  public ProjectionGraph projection(String id, java.util.function.ToLongFunction<UserScope> authorize,
                                    java.util.function.BiConsumer<UserScope,RetainedCalculations.Stored> authorizeResult) {
    return new ProjectionGraph(driver, id, authorize, authorizeResult);
  }

  public String authorizeWindow(org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.Request request,UserScope caller) {
    return Neo4jSourceExport.authorizeWindow(driver,request,caller);
  }

  public TwinLinkPolicy twinLinks(String context,String host,UserScope caller,TwinLinkPolicy replacement) {
    return TwinLinks.manage(driver,context,host,caller,replacement);
  }

  public void setSourcePolicy(String context,UUID grant,org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Policy policy,
                              UserScope owner) {
    SourceExportPolicies.set(driver,context,grant,policy,owner);
  }

  public SourceExport.Reply delegatedExport(SourceExport.Request request,org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Decision decision) {
    return Neo4jSourceExport.exchange(driver,request,null,decision);
  }

  public String delegatedWindow(org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.Request request,
      org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Decision decision) {
    return Neo4jSourceExport.authorizeWindow(driver,request,null,decision);
  }

  public String delegatedWindow(SourceValues.Request request,TwinDelegation.Decision decision,long sequence) {
    return Neo4jSourceExport.authorizeWindow(driver,request,null,decision,sequence);
  }

  public void checkSourcePolicy(org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Decision decision) {
    checkSourcePolicy(decision,null);
  }

  public void checkSourcePolicy(org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Decision decision,
                                TwinLinkPolicy.Identity resultReader) {
    String context = decision.selection().source().contextId();
    try (var session = driver.session();var tx = session.beginTransaction()) {
      var guard = tx.run("CALL klab.federation.guard($context,false) YIELD value RETURN value",Map.of("context",context))
          .single().get("value").asMap();
      var consent=SourceExportPolicies.authorize(tx,context,guard,decision);
      if (resultReader!=null && consent.policy().publishTo().stream().noneMatch(resultReader::matches))
        throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
      tx.commit();
    }
  }

  public org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.Evidence productionEvidence(
      org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.Revision revision,
      org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Decision decision) {
    return Neo4jSourceExport.evidence(driver,revision,decision);
  }

  public SourceValues.Evidence productionEvidence(SourceValues.Revision revision,TwinDelegation.Decision decision,
                                                 SourceValues.AuthorityIdentity expectedBearer) {
    return Neo4jSourceExport.evidence(driver,revision,decision,expectedBearer);
  }

  public SourceValues.Evidence productionEvidence(TwinDelegation.Provenance read,TwinDelegation.Decision decision) {
    return Neo4jSourceExport.evidence(driver,read.revision(),decision,read.bearer(),read.sequence());
  }

  /** Listing reads the creator index without initializing the optional coordinator on a native-only host. */
  public List<ContextInfo> activeProjections(String principal, Scope scope) {
    var filter = scope instanceof ContextScope ? " AND c.context=$id"
        : scope instanceof SessionScope ? " AND c.context STARTS WITH ($id+'.')" : "";
    var args = new HashMap<String,Object>();
    args.put("principal",principal);
    if (scope instanceof SessionScope selected) args.put("id",selected.getId());
    try (var session = driver.session()) {
      return session.executeRead(tx -> tx.run("MATCH (c:KlabComposition {principal:$principal}) WHERE c.state='ACTIVE'"
          + filter + " RETURN c.context AS id,c.created AS created ORDER BY id",args).list(row -> {
            var info = new ContextInfo();
            info.setConfiguration(DigitalTwin.Configuration.builder().id(row.get("id").asString()).build());
            info.setCreationTime(row.get("created").asLong());
            return info;
          }));
    }
  }

  protected Agent user;
  protected Agent klab;
  protected String rootContextId;
  private String templateParentId;
  // Shared only by the graph handles for a live parent and its children on this Runtime.
  private static final java.util.concurrent.ConcurrentMap<String, java.util.concurrent.atomic.AtomicLong>
      PARENT_REVISIONS = new com.google.common.collect.MapMaker().weakValues().makeMap();
  private java.util.concurrent.atomic.AtomicLong parentRevision;
  private boolean liveParent;
  private volatile boolean hasInheritedInputs;

  public boolean hasLiveParent() {
    return templateParentId != null && parentRevision != null;
  }

  public boolean followsInputsFrom(String source) {
    return hasInheritedInputs && Objects.equals(templateParentId, source);
  }

  public List<InheritedInputs.Change> pendingInputs(ServiceContextScope scope) {
    if (!hasInheritedInputs || !rootContextId.equals(scope.getId())) return List.of();
    try (var session = driver.session(); var tx = session.beginTransaction()) {
      var changes = InheritedInputs.pending(tx, scope);
      tx.commit();
      return changes;
    }
  }

  public boolean isLiveParent() { return liveParent; }

  private void bindParentRevision(String id) {
    parentRevision = PARENT_REVISIONS.computeIfAbsent(id, key -> new java.util.concurrent.atomic.AtomicLong());
  }
  private final RuntimeAsset contextNode = RuntimeAsset.CONTEXT_ASSET;
  private final RuntimeAsset dataflowNode = RuntimeAsset.DATAFLOW_ASSET;
  private final RuntimeAsset provenanceNode = RuntimeAsset.PROVENANCE_ASSET;
  private final ScheduledExecutorService executor = Executors.newScheduledThreadPool(1);
  protected String serviceId;
  private static final java.util.concurrent.atomic.AtomicLong SEMANTIC_CACHE_REVISION =
      new java.util.concurrent.atomic.AtomicLong();
  private volatile long cachedSemanticRevision;

  @Override
  public long getSemanticRevision() {
    return SEMANTIC_CACHE_REVISION.get() + (templateParentId == null || parentRevision == null ? 0 : parentRevision.get());
  }

  private Cache<Long, RuntimeAsset> assetCache =
      CacheBuilder.newBuilder()
          .maximumSize(/* TODO initialize from service settings */ 1000)
          .expireAfterAccess(/* TODO this too */ 3, TimeUnit.HOURS)
          .build();

  protected void startMaintenanceThread(int periodInSeconds) {
    executor.scheduleAtFixedRate(() -> maintenanceThread(), 0, periodInSeconds, TimeUnit.SECONDS);
  }

  private void maintenanceThread() {}

  private String getShapeLayerName() {
    return getShapeLayerName(rootContextId);
  }

  private static String getShapeLayerName(String contextId) {
    return "shape_" + Utils.Paths.getLast(contextId, '.');
  }

  /**
   * Predefined Cypher queries. FIXME some should be substituted by programmatic queries, leaving
   * only graph initialization
   */
  interface Queries {

    String OWNER_CONTEXT = "ownerContextId";
    // Ownership edges only: causal/reference edges must never authorize deletion.
    // Effect/reference links do not establish ownership. Stored ownership also finds assets
    // whose only incoming link is an effect, or whose provenance path has been lost.
    String DELETION_OWNERSHIP =
        "HAS_CHILD|HAS_MEMBER|HAS_PROVENANCE|HAS_DATAFLOW|HAS_DATA|HAS_ACTIVITY|"
            + "TRIGGERED|HAS_PLAN|CONTEXTUALIZED_BY|CREATED|RESOLVED";
    String REMOVE_CONTEXT =
        "MATCH (ctx:Context {id:$contextId}) "
            + "MATCH (seed) WHERE seed = ctx OR coalesce(seed.ownerContextId, "
            + "seed.`im:context-id`) = $contextId "
            + "OPTIONAL MATCH path=(seed)-[:"
            + DELETION_OWNERSHIP
            + "*0..]->(owned) "
            + "WHERE NOT owned:Agent AND NOT owned:Geometry AND NOT owned:Context "
            + "AND all(n IN nodes(path) WHERE NOT n:Agent AND NOT n:Geometry "
            + "AND (NOT n:Context OR n = ctx) "
            + "AND coalesce(n.ownerContextId, n.`im:context-id`, $contextId) = $contextId) "
            + "AND NOT EXISTS { MATCH (other:Context)-[:"
            + DELETION_OWNERSHIP
            + "*1..]->(owned) WHERE other <> ctx } "
            + "AND NOT EXISTS { MATCH (foreign)-[:"
            + DELETION_OWNERSHIP
            + "*0..]->(owned) WHERE coalesce(foreign.ownerContextId, "
            + "foreign.`im:context-id`, $contextId) <> $contextId } "
            + "WITH ctx, collect(DISTINCT owned) AS assets "
            + "OPTIONAL MATCH (asset)-[:HAS_GEOMETRY|PERCEIVES_GEOMETRY|OVERSEES_GEOMETRY|"
            + "AFFECTS_GEOMETRY]->(geometry:Geometry) WHERE asset IN assets OR asset = ctx "
            + "WITH ctx, assets, collect(DISTINCT geometry) AS geometries "
            + "FOREACH (asset IN assets | DETACH DELETE asset) DETACH DELETE ctx "
            + "WITH geometries FOREACH (g IN [g IN geometries WHERE NOT EXISTS { (g)--() }] "
            + "| DELETE g)";
    // An automatic, universal user observer has no spatial allocation and may predate installation.
    String BLOCKS_GRID =
        "(NOT coalesce(o.`klab.observer.automatic`,false) "
            + "OR NOT EXISTS { MATCH (o)-[:HAS_GEOMETRY]->(:Geometry {definition:'*'}) } "
            + "OR EXISTS { MATCH (o)-[:HAS_DATA]->() })";
    String GRID_OCCUPIED =
        "MATCH (ctx:Context {id:$id}) RETURN "
            + "EXISTS { MATCH (ctx)-[:HAS_CHILD|HAS_MEMBER|HAS_PROVENANCE|HAS_DATAFLOW|HAS_ACTIVITY|CREATED|RESOLVED*1..]->(o:Observation) WHERE "
            + BLOCKS_GRID
            + " } "
            + "OR EXISTS { MATCH (o:Observation) WHERE coalesce(o.ownerContextId,o.`im:context-id`)=$id AND "
            + BLOCKS_GRID
            + " } AS occupied";
    String FIND_CONTEXT =
        ("MATCH (ctx:"
            + GraphModel.Labels.CONTEXT
            + " {"
            + GraphModel.Fields.ID
            + ": $"
            + GraphModel.Fields.CONTEXT_ID
            + "}) RETURN ctx");
    String CREATE_WITH_PROPERTIES =
        ("CREATE (n:{"
            + GraphModel.Fields.TYPE
            + "}) SET n = $"
            + GraphModel.Fields.PROPERTIES
            + " RETURN n");
    String CREATE_WITH_SHAPE =
        ("CREATE (n:{"
            + GraphModel.Fields.TYPE
            + "}) SET n = $"
            + GraphModel.Fields.PROPERTIES
            + " WITH n CALL spatial.addNode($"
            + GraphModel.Fields.LAYER_NAME
            + ", n) YIELD node RETURN node");
    String UPDATE_PROPERTIES =
        ("MATCH (n:{"
            + GraphModel.Fields.TYPE
            + "} {"
            + GraphModel.Fields.ID
            + ": $"
            + GraphModel.Fields.ID
            + "}) WHERE n.templateOrigin IS NULL SET n += $"
            + GraphModel.Fields.PROPERTIES
            + " RETURN n");
    String[] INITIALIZATION_QUERIES =
        new String[] {
          ("MATCH (klab:"
                  + GraphModel.Labels.AGENT
                  + " {"
                  + GraphModel.Fields.NAME
                  + ": 'k.LAB'}), ("
                  + GraphModel.Fields.USER
                  + ":"
                  + GraphModel.Labels.AGENT
                  + " {"
                  + GraphModel.Fields.NAME
                  + ": $"
                  + GraphModel.Fields.USERNAME
                  + "}) CREATE // main context ")
              + "node\n"
              + ("\t(ctx:"
                  + GraphModel.Labels.CONTEXT
                  + " {"
                  + GraphModel.Fields.ID
                  + ": $"
                  + GraphModel.Fields.CONTEXT_ID
                  + ", "
                  + GraphModel.Fields.NAME
                  + ": $"
                  + GraphModel.Fields.NAME
                  + ", "
                  + GraphModel.Fields.USER
                  + ": $"
                  + GraphModel.Fields.USERNAME
                  + ", "
                  + GraphModel.Fields.CREATED
                  + ": ")
              + ("$" + GraphModel.Fields.TIMESTAMP + ", ")
              + (GraphModel.Fields.RIGHTS + ": $" + GraphModel.Fields.RIGHTS + ", ")
              + (GraphModel.Fields.FEDERATION + ": $" + GraphModel.Fields.FEDERATION + ", ")
              + (GraphModel.Fields.DESCRIPTION + ": $" + GraphModel.Fields.DESCRIPTION + ", ")
              + (GraphModel.Fields.LAST_UPDATE + ": $" + GraphModel.Fields.LAST_UPDATE + ", ")
              + (GraphModel.Fields.EXPIRATION + ": $" + GraphModel.Fields.EXPIRATION_TYPE + "}),\n")
              + "\t// main provenance and dataflow nodes\n"
              + ("\t(prov:"
                  + GraphModel.Labels.PROVENANCE
                  + " {"
                  + GraphModel.Fields.NAME
                  + ": '"
                  + GraphModel.Labels.PROVENANCE
                  + "', "
                  + GraphModel.Fields.ID
                  + ": $"
                  + GraphModel.Fields.CONTEXT_ID
                  + " + '.PROVENANCE'}), ")
              + ("(df:" + GraphModel.Labels.DATAFLOW + " ")
              + ("{"
                  + GraphModel.Fields.NAME
                  + ": '"
                  + GraphModel.Labels.DATAFLOW
                  + "', "
                  + GraphModel.Fields.ID
                  + ": $"
                  + GraphModel.Fields.CONTEXT_ID
                  + " + '.DATAFLOW'}),\n")
              + ("\t(ctx)-[:" + GraphModel.Relationship.HAS_PROVENANCE.name() + "]->(prov),\n")
              + ("\t(ctx)-[:" + GraphModel.Relationship.HAS_DATAFLOW.name() + "]->(df),\n")
              + ("\t(prov)-[:"
                  + GraphModel.Relationship.HAS_AGENT.name()
                  + "]->("
                  + GraphModel.Fields.USER
                  + "),\n")
              + ("\t(prov)-[:" + GraphModel.Relationship.HAS_AGENT.name() + "]->(klab),\n")
              + "\t// ACTIVITY that created the whole thing\n"
              + ("\t(creation:"
                  + GraphModel.Labels.ACTIVITY
                  + " {"
                  + GraphModel.Fields.START
                  + ": $"
                  + GraphModel.Fields.TIMESTAMP
                  + ", "
                  + GraphModel.Fields.END
                  + ": $"
                  + GraphModel.Fields.TIMESTAMP
                  + ", "
                  + GraphModel.Fields.TYPE
                  + ": ")
              + ("'CONTEXT_INITIALIZATION', "
                  + GraphModel.Fields.ID
                  + ": $"
                  + GraphModel.Fields.ACTIVITY_ID
                  + "}),\n")
              + "\t// created by user\n"
              + ("\t(creation)-[:"
                  + GraphModel.Relationship.BY_AGENT.name()
                  + "]->("
                  + GraphModel.Fields.USER
                  + "),\n")
              + ("\t(ctx)<-[:" + GraphModel.Relationship.CREATED.name() + "]-(creation),\n")
              + ("(prov)-[:" + GraphModel.Relationship.HAS_CHILD.name() + "]->(creation) ")
              + "SET ctx.ownerAccount=$ownerAccount, creation.ownerContextId=ctx.id, "
              + "prov.ownerContextId=ctx.id, df.ownerContextId=ctx.id"
        };
  }

  public ObservationBindingStore observationBindings() {
    return new ObservationBindingStore(driver, rootContextId);
  }

  public SourceExport.Reply exportSource(SourceExport.Request request, UserScope caller) {
    return Neo4jSourceExport.exchange(driver, request, caller);
  }

  public class TransactionImpl implements Transaction {

    private List<Map<String,Object>> inputBindings;
    private Map<Long,Long> publishedInputs;

    public void bindInherited(ObservationImpl input, Observation target, Actuator plan, Object... properties) {
      if (closed || templateParentId == null || parentRevision == null)
        throw new KlabStorageException("A live parent is required for inherited computations");
      if (inputBindings == null) inputBindings = new ArrayList<>();
      inputBindings.add(InheritedInputs.binding(input,target,plan,asParameters(null,properties)));
    }

    public void acknowledgeInputs(List<InheritedInputs.Change> changes) {
      if (closed || !hasInheritedInputs) throw new KlabStorageException("No inherited computations");
      InheritedInputs.acknowledge(transaction, (ServiceContextScope)contextScope, changes);
    }
    @Override
    public void bindObservation(long id, String urn, String kind, String revision, String authority) {
      ObservationBindingStore.insert(transaction, rootContextId, id, urn, kind, revision, authority);
    }


    private java.util.Set<String> eventInterests;
    private ContextGraphChanges graphChanges;
    private ContextEventJournal.Downstream downstream;
    private boolean linkedOrPublished;
    private long graphChangeCommit;
    private long usageRoot;
    private String usageOperation;
    private UsageCollector usage;
    private UsageProtocol.Measurement measurement;
    private String usageAuthority;

    public void bindUsage(UsageCollector collector) {
      usage = collector;
      if (usage.trigger() != 0) {
        UsageProtocol.Authority parent = null;
        if (usage.trigger() > 0) {
          var source = transaction.run("MATCH (a:Activity {id:$id," + Queries.OWNER_CONTEXT
              + ":$context}) RETURN a.usageAuthority AS snapshot",
              Map.of("id",usage.trigger(),"context",rootContextId)).list();
          if (source.size() == 1 && !source.getFirst().get("snapshot").isNull()) {
            try {
              parent = UsageOutbox.JSON.readValue(source.getFirst().get("snapshot").asString(),
                  UsageProtocol.Authority.class);
            } catch (IOException ignored) { /* missing original authority stays pending */ }
          }
        }
        usage.inherit(parent,statistics.outbox.producer.runtime());
      }
      try {
        usageAuthority = UsageOutbox.JSON.writeValueAsString(usage.authority());
      } catch (IOException invalid) { throw new IllegalStateException(invalid); }
    }

    public void measured(UsageProtocol.Measurement value) { measurement = value; }

    public void usageRoot(long commitId, org.integratedmodelling.klab.api.provenance.Activity activity) {
      if (statistics == null) return;
      if (commitId <= 0 || usageRoot != 0) throw new IllegalStateException("Invalid usage root");
      usageRoot = commitId;
      usageOperation = activity.getType().name();
    }

    // Discovery also opens native transactions. Only a writer needs to inspect the children.
    @Override public java.util.Set<String> contextEventInterests() {
      if (liveParent && downstream == null) {
        downstream = ContextEventJournal.pendingParent(transaction, rootContextId);
        setInterests(downstream.interests());
      }
      return eventInterests;
    }

    private void setInterests(java.util.Set<String> interests) {
      eventInterests = interests;
      if (graphChanges == null && (interests.contains(ContextEvent.MEMBERSHIP) || interests.contains(ContextEvent.PERCEPTION)))
        graphChanges = new ContextGraphChanges();
    }

    @Override public Map<Long,Map<String,Object>> contextObservationState(Collection<Long> ids) {
      if (ids.isEmpty()) return Map.of();
      var states=new HashMap<Long,Map<String,Object>>();
      var result=transaction.run("""
          UNWIND $ids AS id MATCH(o:Observation{ownerContextId:$ctx,id:id})
          OPTIONAL MATCH(o)-[:HAS_GEOMETRY]->(g:Geometry)
          RETURN id,o.observable AS observable,g.definition AS geometry,o.storageRevision AS data,
                 o {.name,.resolvedCoverage,.resolvedGeometry,.resolved,.histogram} AS state,o.metadata AS metadata
          """,Map.of("ctx",rootContextId,"ids",List.copyOf(ids)));
      for (var row:result.list()) {
        var fields=new TreeMap<>(row.asMap());
        fields.remove("id");
        var metadata=fields.remove("metadata");
        if (metadata instanceof String json && !json.isBlank()) {
          var publicValues=ContextEventJournal.fields(json);
          publicValues.keySet().removeIf(k -> k.startsWith("klab.scheduler.") || k.startsWith("klab.event."));
          if (!publicValues.isEmpty()) fields.put("metadata",publicValues);
        }
        states.put(row.get("id").asLong(),fields);
      }
      return states;
    }

    @Override public void declareContextHandlers(long observationId, List<String> handlers, long birthCommit) {
      ContextEventJournal.declare(transaction, rootContextId, observationId, handlers, birthCommit);
    }

    @Override
    public void stageStartedEventMemberships(Collection<Long> observationIds) {
      if (observationIds.isEmpty() || !contextEventInterests().contains(ContextEvent.MEMBERSHIP)) return;
      var placements = transaction.run("""
          UNWIND $ids AS id
          MATCH (:Context {id:$context})-[:HAS_CHILD]->(c:Cohort)-[:HAS_MEMBER]->(o:Observation {id:id})
          WHERE coalesce(o.klabCurrent,true) AND NOT coalesce(o.`klab.event.pending`,false)
            AND coalesce(o.ownerContextId,o.`im:context-id`,$context)=$context
          OPTIONAL MATCH (o)-[:HAS_GEOMETRY]->(g:Geometry)
          RETURN DISTINCT c.id AS cohort, o.id AS member, o.observable AS observable,
                          g.definition AS occupied, c.geometry AS cohortGeometry
          ORDER BY member, cohort
          """, Map.of("ids", List.copyOf(observationIds), "context", rootContextId)).list();
      for (var row : placements) {
        graphChanges.membership(row.get("cohort").asLong(), row.get("member").asLong(),
            row.get("observable").asString(null), row.get("occupied").asString(null),
            row.get("cohortGeometry").asString(null), "ADDED");
      }
    }

    /** Publish source-owned event phases even when no native behavior is subscribed. */
    @Override public void publishEventBoundaries(List<org.integratedmodelling.klab.api.digitaltwin.SchedulerJournal> entries) {
      FederatedEvents.recordBoundaries(transaction, rootContextId, entries);
    }

    @Override public boolean appendContextEvents(long commit, List<ContextEvent.Fact> facts) {
      if (graphChanges != null) {
        var changes = graphChanges.drain();
        if (!changes.isEmpty()) {
          facts = new ArrayList<>(facts);
          facts.addAll(changes);
        }
      }
      if (facts.isEmpty()) return false;
      linkedOrPublished = true;
      if (liveParent) {
        contextEventInterests();
        downstream.append(transaction, rootContextId, commit, facts);
      }
      return (downstream == null || !downstream.local().isEmpty())
          && ContextEventJournal.append(transaction, rootContextId, commit, facts);
    }

    private final org.neo4j.driver.Transaction transaction;
    private final org.neo4j.driver.Session session;
    private final Set<RuntimeAsset> stored = new HashSet<>();
    private final Map<Long, RuntimeAsset> idCache = new HashMap<>();
    private final Set<Long> semanticUpdates = new HashSet<>();
    private final RevisionPublication revisions = new RevisionPublication();
    private final boolean exportProvenance = System.getProperty("klab.federation.delegations.hub") != null;
    private final List<Pair<Long, Long>> links = new ArrayList<>();
    private boolean closed;
    private boolean sessionClosed;
    private final ContextScope contextScope;

    TransactionImpl(ContextScope contextScope) {
      this(contextScope,false);
    }

    TransactionImpl(ContextScope contextScope, boolean readsParent) {
      this.contextScope = contextScope;
      this.session = driver.session(); // new session should make this thread safe
      this.transaction =
          this.session.beginTransaction(
              TransactionConfig.builder().withTimeout(Duration.ZERO).build());
      try {
        // Parent publications lock the parent before appending facts to child journals.
        // Keep this order for cross-twin publication, after computation has finished.
        if (readsParent) lockContext(transaction,templateParentId);
        setInterests(lockContext(transaction, rootContextId));
      } catch (RuntimeException e) {
        try {
          transaction.close();
        } finally {
          session.close();
        }
        throw e;
      }
    }

    @Override
    public ContextCohortCatalogue captureContextCohortCatalogue() {
      if (closed) throw new KlabStorageException("Closed context catalogue transaction");
      try {
        return readContextCatalogue();
      } catch (RuntimeException failure) {
        closed = true;
        throw storageFailure("capturing context catalogue", failure);
      }
    }

    private ContextCohortCatalogue readContextCatalogue() {
      var rows =
          transaction
              .run(
                  "MATCH(ctx:Context{id:$context}) OPTIONAL MATCH(ctx)-[r:HAS_CHILD]->(c:Cohort) "
                      + "RETURN elementId(ctx) AS contextElement,labels(ctx) AS contextLabels,coalesce(ctx.consequenceCatalogueRevision,0) AS revision,"
                      + "elementId(r) AS edge,properties(r) AS edgeProperties,elementId(c) AS cohortElement,c.id AS cohortId,labels(c) AS cohortLabels,properties(c) AS cohortProperties "
                      + "ORDER BY cohortId,edge",
                  Map.of("context", rootContextId))
              .list();
      if (rows.isEmpty()) throw new KlabStorageException("Missing context catalogue");
      var element = rows.getFirst().get("contextElement").asString();
      long revision = rows.getFirst().get("revision").asLong();
      var cohorts = new TreeMap<Long, ConsequenceAssetSnapshot>();
      var edges = new ArrayList<ConsequenceEdgeSnapshot>();
      for (var row : rows) {
        if (!element.equals(row.get("contextElement").asString())
            || revision != row.get("revision").asLong())
          throw new KlabStorageException("Ambiguous or changing context catalogue");
        if (row.get("cohortElement").isNull()) continue;
        if (row.get("cohortId").isNull())
          throw new KlabStorageException("Unaddressable catalogue cohort");
        long id = row.get("cohortId").asLong();
        var properties = row.get("cohortProperties").asMap();
        var owner = properties.get("ownerContextId");
        if (owner != null && !rootContextId.equals(owner))
          throw new KlabStorageException("Foreign owned cohort in context catalogue");
        var header =
            new ConsequenceAssetSnapshot(
                id,
                row.get("cohortElement").asString(),
                row.get("cohortLabels").asList(org.neo4j.driver.Value::asString),
                properties,
                null,
                null);
        var previous = cohorts.putIfAbsent(id, header);
        if (previous != null && !previous.equals(header))
          throw new KlabStorageException("Duplicate or changing catalogue cohort identity");
        edges.add(
            new ConsequenceEdgeSnapshot(
                row.get("edge").asString(),
                new ConsequenceAssetRef(
                    element,
                    rootContextId,
                    row.get("contextLabels").asList(org.neo4j.driver.Value::asString)),
                new ConsequenceAssetRef(header.elementId(), id, header.labels()),
                GraphModel.Relationship.HAS_CHILD,
                row.get("edgeProperties").asMap()));
      }
      return new ContextCohortCatalogue(
          rootContextId, element, revision, List.copyOf(cohorts.values()), edges);
    }

    @Override
    public void validateContextCohortCatalogue(ContextCohortCatalogue expected) {
      if (closed) throw new KlabStorageException("Closed context catalogue transaction");
      try {
        if (!rootContextId.equals(expected.contextId()))
          throw new KlabStorageException("Catalogue belongs to another context");
        // Constructor already owns the string context lock. Callers must acquire their full
        // positive union before this step; these idempotent header locks also protect standalone
        // use.
        lockConsequenceInputs(expected.cohortIds());
        if (!expected.equals(readContextCatalogue()))
          throw new KlabStorageException("Native context cohort catalogue changed");
      } catch (RuntimeException failure) {
        closed = true;
        throw storageFailure("validating context catalogue", failure);
      }
    }

    @Override
    public ClassificationReadSet captureClassificationMembers(long cohortId) {
      if (closed) throw new KlabStorageException("Closed classification capture transaction");
      try {
        var anchors =
            transaction
                .run(
                    "MATCH (:Context {id:$context})-[:HAS_CHILD]->(c:Cohort {id:$cohort}) SET c.id=c.id RETURN c.id AS id, c.observable AS observable",
                    Map.of("context", rootContextId, "cohort", cohortId))
                .list();
        if (anchors.size() != 1)
          throw new KlabStorageException("Missing or foreign classification cohort");
        // Context lock freezes this cohort's membership. Shared members also require their own
        // locks, in the same ascending order as root semantic updates, before reading baselines.
        var ids =
            transaction
                .run(
                    "MATCH (:Cohort {id:$cohort})-[:HAS_MEMBER]->(n:Observation) WHERE coalesce(n.klabCurrent,true)=true RETURN DISTINCT n.id AS id ORDER BY id",
                    Map.of("cohort", cohortId))
                .list();
        var members = new ArrayList<ClassificationMemberSnapshot>();
        for (var id : ids) {
          long memberId = id.get("id").asLong();
          var rows =
              transaction
                  .run(
                      "MATCH (n:Observation {id:$id}) SET n.id=n.id WITH n "
                          + "OPTIONAL MATCH (n)-[:HAS_GEOMETRY]->(g:Geometry) "
                          + "OPTIONAL MATCH (n)-[:PERCEIVES_GEOMETRY]->(p:Geometry) "
                          + "RETURN n.observable AS observable, g.definition AS geometry, properties(n) AS properties, "
                          + "p.definition AS perceived, coalesce(n.semanticRevision,0) AS revision",
                      Map.of("id", memberId))
                  .list();
          if (rows.size() != 1)
            throw new KlabStorageException("Ambiguous classification member support");
          var row = rows.getFirst();
          members.add(
              new ClassificationMemberSnapshot(
                  memberId,
                  row.get("observable").asString(),
                  row.get("geometry").asString(null),
                  row.get("revision").asLong(),
                  row.get("properties").asMap(),
                  row.get("perceived").asString(null)));
        }
        return new ClassificationReadSet(
            rootContextId, cohortId, anchors.getFirst().get("observable").asString(null), members);
      } catch (RuntimeException failure) {
        closed = true;
        throw storageFailure("capturing classification input", failure);
      }
    }

    // Let synchronous driver calls finish, but don't start another read for a closing twin.
    private void checkConsequenceCancellation() {
      if (contextScope instanceof ServiceContextScope service
          && service.getConsequenceCause() != null && service.isInterrupted())
        throw new CancellationException("Consequence capture cancelled");
    }

    @Override
    public void lockConsequenceInputs(Collection<Long> ids) {
      if (closed) throw new KlabStorageException("Closed consequence input lock transaction");
      try {
        for (long id : new TreeSet<>(ids)) {
          checkConsequenceCancellation();
          if (id <= 0)
            throw new IllegalArgumentException("Only durable consequence inputs have native locks");
          var rows =
              transaction
                  .run(
                      "MATCH (n {id:$id}) WHERE n:Observation OR n:Cohort OR n:Activity "
                          + "SET n.id=n.id RETURN n.id AS id",
                      Map.of("id", id))
                  .list();
          if (rows.size() != 1) {
            if (Boolean.getBoolean("klab.consequences.trace"))
              try {
                contextScope.warn(
                    "CONSEQUENCE_INPUT_LOCK context="
                        + rootContextId
                        + " inputId="
                        + id
                        + " matches="
                        + rows.size());
              } catch (RuntimeException ignored) {
                /* Preserve the original guarded failure. */
              }
            throw new KlabStorageException("Missing or ambiguous consequence input " + id);
          }
        }
      } catch (RuntimeException failure) {
        closed = true;
        if (failure instanceof CancellationException cancelled) throw cancelled;
        throw storageFailure("locking consequence inputs", failure);
      }
    }

    @Override
    public ConsequenceReadSet captureConsequenceInputs(
        Collection<Long> ids, Collection<ConsequenceEdgeSelection> selections) {
      if (closed) throw new KlabStorageException("Closed consequence capture transaction");
      try {
        var orderedIds = new ArrayList<>(new TreeSet<>(ids));
        var orderedSelections =
            selections.stream()
                .distinct()
                .sorted(
                    Comparator.comparingLong(ConsequenceEdgeSelection::assetId)
                        .thenComparing(selection -> selection.relationship().name())
                        .thenComparing(selection -> selection.direction().name()))
                .toList();
        if (orderedSelections.stream()
            .anyMatch(selection -> !orderedIds.contains(selection.assetId())))
          throw new IllegalArgumentException(
              "Consequence edge selections must anchor a requested input");
        lockConsequenceInputs(orderedIds);
        return readConsequenceInputs(orderedIds, orderedSelections);
      } catch (RuntimeException failure) {
        closed = true;
        if (failure instanceof CancellationException cancelled) throw cancelled;
        throw storageFailure("capturing consequence inputs", failure);
      }
    }

    private ConsequenceReadSet readConsequenceInputs(
        List<Long> ids, List<ConsequenceEdgeSelection> selections) {
      // Every native reader, including final publication receipts, uses the same canonical order.
      ids = new ArrayList<>(new TreeSet<>(ids));
      selections =
          selections.stream()
              .distinct()
              .sorted(
                  Comparator.comparingLong(ConsequenceEdgeSelection::assetId)
                      .thenComparing(selection -> selection.relationship().name())
                      .thenComparing(selection -> selection.direction().name()))
              .toList();
      var assets = new ArrayList<ConsequenceAssetSnapshot>();
      // Only a live sandbox may capture its parent's current observations as read evidence.
      // Mutating operations still use their own local ownership guards.
      var parentInput = templateParentId == null ? "" :
          " OR (n:Observation AND coalesce(n.klabCurrent,true) AND EXISTS { "
          + "MATCH (c:Context {id:$context})-[:INHERITS]->(p:Context:TemplateBase {templateLive:true}) "
          + "WHERE c.templateParentId=p.id AND n.ownerContextId=p.id "
          + "AND (c.templateDeadline IS NULL OR c.templateDeadline>timestamp()) })";
      for (long id : ids) {
        checkConsequenceCancellation();
        var rows =
            transaction
                .run(
                    "MATCH (n {id:$id}) WHERE (n:Observation OR n:Cohort OR n:Activity) AND (("
                        + "coalesce(n.ownerContextId,n.`im:context-id`,$context)=$context AND (coalesce(n.ownerContextId,n.`im:context-id`)=$context OR EXISTS { "
                        + "MATCH (:Context {id:$context})-[:HAS_CHILD|HAS_MEMBER*1..]->(n) } OR (n:Activity AND EXISTS { MATCH (:Context {id:$context})-[:HAS_PROVENANCE]->(:Provenance)-[:HAS_CHILD|TRIGGERED*1..]->(n) })) "
                        + ")" + parentInput + ") WITH n OPTIONAL MATCH (n)-[:HAS_GEOMETRY]->(g:Geometry) "
                        + "OPTIONAL MATCH (n)-[:PERCEIVES_GEOMETRY]->(p:Geometry) "
                        + "RETURN elementId(n) AS element,labels(n) AS labels,properties(n) AS properties, "
                        + "g.definition AS geometry,p.definition AS perceived",
                    Map.of("id", id, "context", rootContextId))
                .list();
        if (rows.size() != 1)
          throw new KlabStorageException("Missing, foreign or ambiguous consequence input " + id);
        var row = rows.getFirst();
        assets.add(
            new ConsequenceAssetSnapshot(
                id,
                row.get("element").asString(),
                row.get("labels").asList(org.neo4j.driver.Value::asString),
                row.get("properties").asMap(),
                row.get("geometry").asString(null),
                row.get("perceived").asString(null)));
      }
      // Input locks freeze the selected neighborhoods against structural writes. Existing
      // relationships also need their own locks so property-only updates cannot race validation.
      var edgeIds = new TreeSet<String>();
      for (var selection : selections) {
        checkConsequenceCancellation();
        String relation = selection.relationship().name();
        String pattern =
            selection.direction() == GraphModel.Relationship.Direction.OUTGOING
                ? "(n)-[r:" + relation + "]->()"
                : "(n)<-[r:" + relation + "]-()";
        transaction
            .run(
                "MATCH " + pattern + " WHERE n.id=$id RETURN DISTINCT elementId(r) AS element",
                Map.of("id", selection.assetId()))
            .list()
            .forEach(row -> edgeIds.add(row.get("element").asString()));
      }
      var edges = new ArrayList<ConsequenceEdgeSnapshot>();
      for (String id : edgeIds) {
        checkConsequenceCancellation();
        var rows =
            transaction
                .run(
                    "MATCH (a)-[r]->(b) WHERE elementId(r)=$element SET r.id=r.id "
                        + "RETURN elementId(a) AS sourceElement,CASE WHEN a:SandboxFocus THEN a.focusId ELSE a.id END AS sourceId,"
                        + "CASE WHEN a:SandboxFocus THEN ['Observation'] ELSE labels(a) END AS sourceLabels, "
                        + "elementId(b) AS targetElement,b.id AS targetId,labels(b) AS targetLabels, "
                        + "type(r) AS relationship,properties(r) AS properties",
                    Map.of("element", id))
                .list();
        if (rows.size() != 1)
          throw new KlabStorageException("Consequence structural edge disappeared");
        var row = rows.getFirst();
        var source =
            new ConsequenceAssetRef(
                row.get("sourceElement").asString(),
                row.get("sourceId").asObject(),
                row.get("sourceLabels").asList(org.neo4j.driver.Value::asString));
        var target =
            new ConsequenceAssetRef(
                row.get("targetElement").asString(),
                row.get("targetId").asObject(),
                row.get("targetLabels").asList(org.neo4j.driver.Value::asString));
        edges.add(
            new ConsequenceEdgeSnapshot(
                id,
                source,
                target,
                GraphModel.Relationship.valueOf(row.get("relationship").asString()),
                row.get("properties").asMap()));
      }
      return new ConsequenceReadSet(rootContextId, assets, selections, edges);
    }

    private void diagnoseConsequenceReadSet(
        ConsequenceReadSet expected, ConsequenceReadSet actual) {
      if (!Boolean.getBoolean("klab.diagnostics.configurationRecompute")) return;
      try {
        var data = new LinkedHashMap<String, Object>();
        data.put("nativeTransaction", System.identityHashCode(transaction));
        data.put("thread", Thread.currentThread().threadId());
        data.put("differences", ConsequenceReadSetDiagnostics.differences(expected, actual));
        Logging.INSTANCE.info(
            "CONSEQUENCE_READSET_DIAGNOSTIC "
                + org.integratedmodelling.klab.utilities.Utils.Json.asString(data));
      } catch (RuntimeException ignored) {
        /* Diagnostics never change validation. */
      }
    }

    @Override
    public void validateConsequenceInputs(ConsequenceReadSet expected) {
      if (closed) throw new KlabStorageException("Closed consequence validation transaction");
      try {
        Objects.requireNonNull(expected, "Missing consequence read set");
        if (!Objects.equals(rootContextId, expected.contextId()))
          throw new KlabStorageException("Consequence read set belongs to another context");
        var actual = captureConsequenceInputs(expected.assetIds(), expected.selections());
        if (!expected.equals(actual)) {
          diagnoseConsequenceReadSet(expected, actual);
          throw new KnowledgeGraph.ConsequenceInputsChangedException();
        }
      } catch (KnowledgeGraph.ConsequenceInputsChangedException | CancellationException superseded) {
        closed = true;
        throw superseded;
      } catch (RuntimeException failure) {
        closed = true;
        throw storageFailure("validating consequence inputs", failure);
      }
    }

    @Override
    public void lockClassificationInputs(Collection<Long> ids) {
      if (closed) throw new KlabStorageException("Closed classification input lock transaction");
      try {
        for (long id : new java.util.TreeSet<>(ids)) {
          if (id <= 0)
            throw new IllegalArgumentException("Only persisted inputs have native locks");
          if (transaction
                  .run(
                      "MATCH (n:Observation {id:$id}) SET n.id=n.id RETURN n.id AS id",
                      Map.of("id", id))
                  .list()
                  .size()
              != 1) throw new KlabStorageException("Missing classification input " + id);
        }
      } catch (RuntimeException failure) {
        closed = true;
        throw storageFailure("locking classification inputs", failure);
      }
    }

    @Override
    public void validateClassificationMembers(ClassificationReadSet expected) {
      try {
        Objects.requireNonNull(expected, "Missing classification snapshot");
        if (!Objects.equals(rootContextId, expected.contextId())) {
          closed = true;
          throw new KlabStorageException("Classification snapshot belongs to another context");
        }
        // Never acquire a newly added member lock after the caller has locked its global union.
        var ids =
            transaction
                .run(
                    "MATCH (:Cohort {id:$cohort})-[:HAS_MEMBER]->(n:Observation) WHERE coalesce(n.klabCurrent,true)=true RETURN DISTINCT n.id AS id ORDER BY id",
                    Map.of("cohort", expected.cohortId()))
                .list()
                .stream()
                .map(row -> row.get("id").asLong())
                .toList();
        if (!ids.equals(
            expected.members().stream().map(ClassificationMemberSnapshot::id).toList())) {
          closed = true;
          throw new KlabStorageException("Classification membership changed");
        }
        if (!expected.equals(captureClassificationMembers(expected.cohortId()))) {
          closed = true;
          throw new KlabStorageException("Classification membership or input changed");
        }
      } catch (RuntimeException failure) {
        closed = true;
        throw storageFailure("validating classification inputs", failure);
      }
    }

    private record ConfigurationWrite(
        Observation observation,
        List<Long> participants,
        long revision,
        long previous,
        String history,
        Map<String, Object> properties) {}

    @Override
    public void updateConfiguration(
        Observation replacement,
        ConsequenceReadSet expected,
        List<Long> participants,
        long revision,
        String historyJson) {
      updateConfigurations(
          List.of(
              new ConfigurationUpdate(replacement, expected, participants, revision, historyJson)));
    }

    @Override
    public RoleSupportCatalogue captureRoleSupportCatalogue(Collection<Long> sourceIds) {
      if (closed) throw new KlabStorageException("Closed role support catalogue transaction");
      try {
        var sources = new ArrayList<>(new TreeSet<>(sourceIds));
        if (sources.stream().anyMatch(id -> id <= 0))
          throw new IllegalArgumentException("Durable role-support source required");
        // Anchor the traversal in the owning context. This is a bounded local property query,
        // never an enumeration of observations or role rows in other twins.
        var matches =
            transaction
                .run(
                    "MATCH(ctx:Context{id:$context})-[:HAS_CHILD|HAS_MEMBER*1..64]->(recipient:Observation)<-[r:CLASSIFIED]-(activity:Activity) "
                        + "WHERE (toString(r.sourceId) IN $sources OR toString(r.observerId) IN $sources OR toString(r.focusId) IN $sources) AND coalesce(recipient.ownerContextId,recipient.`im:context-id`,$context)=$context "
                        + "RETURN DISTINCT elementId(r) AS edge,properties(r) AS properties,elementId(activity) AS sourceElement,activity.id AS sourceId,labels(activity) AS sourceLabels,"
                        + "elementId(recipient) AS targetElement,recipient.id AS targetId,labels(recipient) AS targetLabels ORDER BY edge",
                    Map.of(
                        "context",
                        rootContextId,
                        "sources",
                        sources.stream().map(String::valueOf).toList()))
                .list();
        var ids = new TreeSet<Long>(sources);
        var recipients = new TreeSet<Long>();
        var edges = new ArrayList<ConsequenceEdgeSnapshot>();
        for (var row : matches) {
          long activity = row.get("sourceId").asLong(), recipient = row.get("targetId").asLong();
          ids.add(activity);
          ids.add(recipient);
          recipients.add(recipient);
          edges.add(
              new ConsequenceEdgeSnapshot(
                  row.get("edge").asString(),
                  new ConsequenceAssetRef(
                      row.get("sourceElement").asString(),
                      activity,
                      row.get("sourceLabels").asList(org.neo4j.driver.Value::asString)),
                  new ConsequenceAssetRef(
                      row.get("targetElement").asString(),
                      recipient,
                      row.get("targetLabels").asList(org.neo4j.driver.Value::asString)),
                  GraphModel.Relationship.CLASSIFIED,
                  row.get("properties").asMap()));
        }
        var selections =
            recipients.stream()
                .map(
                    id ->
                        new ConsequenceEdgeSelection(
                            id,
                            GraphModel.Relationship.CLASSIFIED,
                            GraphModel.Relationship.Direction.INCOMING))
                .toList();
        var preliminary = readConsequenceInputs(new ArrayList<>(ids), selections);
        for (var edge : preliminary.edges())
          if (edge.relationship() == GraphModel.Relationship.CLASSIFIED) {
            if (edge.source().id() instanceof Number id) ids.add(id.longValue());
            var source = edge.properties().get("sourceId");
            if (source instanceof Number id && id.longValue() > 0) ids.add(id.longValue());
            else if (source instanceof String text)
              try {
                long id = Long.parseLong(text);
                if (id > 0) ids.add(id);
              } catch (NumberFormatException ignored) {
                /* Ledger validator explicitly rejects ambiguous legacy rows. */
              }
            for (var field : List.of("observerId", "focusId")) {
              var qualifier = edge.properties().get(field);
              if (qualifier instanceof Number id && id.longValue() > 0) ids.add(id.longValue());
              else if (qualifier instanceof String text)
                try {
                  long id = Long.parseLong(text);
                  if (id > 0) ids.add(id);
                } catch (NumberFormatException ignored) {
                  /* Unsupported legacy qualifier remains explicit to ledger validation. */
                }
            }
          }
        var inputs = readConsequenceInputs(new ArrayList<>(ids), selections);
        if (!inputs.edges().containsAll(edges))
          throw new KlabStorageException(
              "Role support catalogue changed during provisional capture");
        return new RoleSupportCatalogue(rootContextId, sources, edges, inputs);
      } catch (RuntimeException failure) {
        closed = true;
        throw storageFailure("capturing source role supports", failure);
      }
    }

    @Override
    public void validateRoleSupportCatalogue(RoleSupportCatalogue expected) {
      if (closed) throw new KlabStorageException("Closed role support catalogue transaction");
      try {
        if (expected == null || !rootContextId.equals(expected.contextId()))
          throw new KlabStorageException("Role support catalogue belongs to another context");
        lockConsequenceInputs(expected.inputs().assetIds());
        if (!expected.equals(captureRoleSupportCatalogue(expected.sourceIds())))
          throw new KlabStorageException(
              "Source role support rows or their complete native proof changed");
      } catch (RuntimeException failure) {
        closed = true;
        throw storageFailure("validating source role supports", failure);
      }
    }

    private final class PreparedCessationBatch implements CessationPublication {
      private final TransactionImpl owner = TransactionImpl.this;
      private final List<ObservationCessation> cessations;
      private final Map<Long, ConsequenceAssetSnapshot> cohorts;
      private final Map<Long, List<Long>> originalMembers;
      private final Set<Long> targets;
      private boolean used;

      private PreparedCessationBatch(
          List<ObservationCessation> cessations,
          Map<Long, ConsequenceAssetSnapshot> cohorts,
          Map<Long, List<Long>> originalMembers,
          Set<Long> targets) {
        this.cessations = List.copyOf(cessations);
        this.cohorts = Map.copyOf(cohorts);
        this.originalMembers = Map.copyOf(originalMembers);
        this.targets = Set.copyOf(targets);
      }
    }

    @Override
    public List<CohortMembershipChange> ceaseObservations(List<ObservationCessation> cessations) {
      return publishCessations(prepareCessations(cessations));
    }

    @Override
    public CessationPublication prepareCessations(List<ObservationCessation> cessations) {
      if (closed) throw new KlabStorageException("Closed modeled cessation transaction");
      try {
        var targets = new TreeSet<Long>();
        var locks = new TreeSet<Long>();
        var cohorts = new TreeMap<Long, ConsequenceAssetSnapshot>();
        var originalMembers = new TreeMap<Long, List<Long>>();
        var inputReads = new TreeMap<Long, ConsequenceReadSet>();
        for (var cessation : cessations) {
          if (!rootContextId.equals(cessation.before().contextId())
              || !targets.add(cessation.observationId()))
            throw new KlabStorageException("Cessation identity/context duplicated or changed");
          locks.addAll(cessation.before().assetIds());
        }
        lockConsequenceInputs(locks);
        // Validate every original proof before any target status or membership revision changes.
        for (var cessation : cessations) {
          var before = cessation.before();
          validateConsequenceInputs(before);
          var target =
              before.assets().stream()
                  .filter(a -> a.id() == cessation.observationId())
                  .findFirst()
                  .orElseThrow();
          if (Boolean.FALSE.equals(target.properties().get(CURRENT_PROPERTY)))
            throw new KlabStorageException("Observation is already inoperative");
          for (var type :
              List.of(
                  GraphModel.Relationship.HAS_MEMBER,
                  GraphModel.Relationship.HAS_CHILD,
                  GraphModel.Relationship.AFFECTS))
            if (!before
                .selections()
                .contains(
                    new ConsequenceEdgeSelection(
                        target.id(), type, GraphModel.Relationship.Direction.INCOMING)))
              throw new KlabStorageException(
                  "Cessation requires exact incoming placement/dependency evidence");
          if (!before
              .selections()
              .contains(
                  new ConsequenceEdgeSelection(
                      target.id(),
                      GraphModel.Relationship.AFFECTS,
                      GraphModel.Relationship.Direction.OUTGOING)))
            throw new KlabStorageException("Cessation requires outgoing dependency evidence");
          for (var edge : before.edges())
            if (edge.relationship() == GraphModel.Relationship.HAS_MEMBER
                && Objects.equals(edge.target().id(), target.id())) {
              if (!(edge.source().id() instanceof Long id)
                  || !edge.source().labels().contains(GraphModel.Labels.COHORT))
                throw new KlabStorageException("Cessation cohort identity unavailable");
              var cohort =
                  before.assets().stream()
                      .filter(a -> a.id() == id && a.labels().contains(GraphModel.Labels.COHORT))
                      .findFirst()
                      .orElseThrow();
              for (var type :
                  List.of(GraphModel.Relationship.HAS_MEMBER, GraphModel.Relationship.AFFECTS))
                if (!before
                    .selections()
                    .contains(
                        new ConsequenceEdgeSelection(
                            id, type, GraphModel.Relationship.Direction.OUTGOING)))
                  throw new KlabStorageException(
                      "Complete cohort membership/dependency neighborhood required");
              var current = new TreeSet<Long>();
              for (var member : before.edges())
                if (member.relationship() == GraphModel.Relationship.HAS_MEMBER
                    && Objects.equals(member.source().id(), id)) {
                  if (!(member.target().id() instanceof Long memberId))
                    throw new KlabStorageException("Non-durable cohort member");
                  var captured =
                      before.assets().stream()
                          .filter(
                              a ->
                                  a.id() == memberId
                                      && a.labels().contains(GraphModel.Labels.OBSERVATION))
                          .findFirst()
                          .orElseThrow();
                  if (!Boolean.FALSE.equals(captured.properties().get(CURRENT_PROPERTY)))
                    current.add(memberId);
                }
              if (!current.contains(target.id()))
                throw new KlabStorageException(
                    "Cessation target is absent from current cohort membership");
              var old = cohorts.putIfAbsent(id, cohort);
              if (old != null && !old.equals(cohort))
                throw new KlabStorageException("Inconsistent cohort beforeimages");
              var members = originalMembers.putIfAbsent(id, List.copyOf(current));
              if (members != null && !members.equals(List.copyOf(current)))
                throw new KlabStorageException("Inconsistent current cohort set");
              inputReads.put(id, before);
            }
        }
        return new PreparedCessationBatch(cessations, cohorts, originalMembers, targets);
      } catch (RuntimeException failure) {
        closed = true;
        throw storageFailure("preparing modeled cessation", failure);
      }
    }

    @Override
    public List<CohortMembershipChange> publishCessations(CessationPublication handle) {
      if (closed) throw new KlabStorageException("Closed modeled cessation transaction");
      try {
        if (!(handle instanceof TransactionImpl.PreparedCessationBatch prepared)
            || prepared.owner != this
            || prepared.used)
          throw new KlabStorageException(
              "Cessation handle belongs to another native transaction or was consumed");
        prepared.used = true;
        flushParentIds();
        // Model writes may add members/dependencies after preparation, but cannot rewrite a
        // disappearing target's preserved payload in the same transition without an explicit
        // contract.
        for (var cessation : prepared.cessations) {
          var prior =
              cessation.before().assets().stream()
                  .filter(a -> a.id() == cessation.observationId())
                  .findFirst()
                  .orElseThrow();
          var actual =
              readConsequenceInputs(List.of(cessation.observationId()), List.of())
                  .assets()
                  .getFirst();
          if (!actual.equals(prior))
            throw new KlabStorageException(
                "Cessation target was also modified after its captured beforeimage");
          var structural =
              cessation.before().selections().stream()
                  .filter(
                      selection ->
                          selection.assetId() == cessation.observationId()
                              && (selection.relationship() == GraphModel.Relationship.HAS_MEMBER
                                  || selection.relationship() == GraphModel.Relationship.HAS_CHILD
                                  || selection.relationship()
                                      == GraphModel.Relationship.HAS_RELATIONSHIP_SOURCE
                                  || selection.relationship()
                                      == GraphModel.Relationship.HAS_RELATIONSHIP_TARGET
                                  || selection.relationship()
                                      == GraphModel.Relationship.HAS_RELATIONSHIP_PARTICIPANT))
                  .toList();
          var current = readConsequenceInputs(List.of(cessation.observationId()), structural);
          var originalEdges =
              cessation.before().edges().stream()
                  .filter(
                      edge ->
                          structural.stream()
                              .anyMatch(
                                  selection ->
                                      selection.relationship() == edge.relationship()
                                          && Objects.equals(
                                              selection.direction()
                                                      == GraphModel.Relationship.Direction.INCOMING
                                                  ? edge.target().id()
                                                  : edge.source().id(),
                                              selection.assetId())))
                  .toList();
          if (!current.edges().equals(originalEdges))
            throw new KlabStorageException(
                "Cessation target acquired a new placement/necessary endpoint after capture; no committed beforeimage exists for that joint change");
          if (contextEventInterests().contains(ContextEvent.MEMBERSHIP)
              && !Boolean.TRUE.equals(prior.properties().get(ObservedEvent.PENDING))) {
            graphChangeCommit = cessation.commitId();
            for (var edge : originalEdges) {
              if (edge.relationship() != GraphModel.Relationship.HAS_MEMBER
                  || !Objects.equals(edge.target().id(), prior.id())) continue;
              long cohortId = (Long) edge.source().id();
              var cohort = prepared.cohorts.get(cohortId);
              graphChanges.membership(cohortId, prior.id(),
                  Objects.toString(prior.properties().get(GraphModel.Fields.OBSERVABLE), null),
                  prior.geometry(), Objects.toString(cohort.properties().get("geometry"), null), "REMOVED");
            }
          }
        }
        for (var cessation : prepared.cessations) {
          var history = Utils.Json.asString(cessation);
          var changed =
              transaction
                  .run(
                      """
                      MATCH (n:Observation {id:$id}) WHERE n.templateOrigin IS NULL AND coalesce(n.klabCurrent,true)
                        AND coalesce(n.ownerContextId,n.`im:context-id`,$ctx)=$ctx
                      SET n.klabCessationHistory=coalesce(n.klabCessationHistory,[])+[$history],
                          n.klabCurrent=false, n.klabCeasedAtCommit=$commit
                      WITH n
                      CALL (n) {
                        MATCH (b:ObservationBehavior {ownerContextId:n.ownerContextId, observationId:n.id})
                        SET b.state='RETIRED', b.generation=b.generation+1, b.checkpoint=null, b.reason=null
                      }
                      RETURN n.id AS id
                      """,
                      Map.of(
                          "id",
                          cessation.observationId(),
                          "ctx", rootContextId,
                          "history",
                          history,
                          "commit",
                          cessation.commitId()))
                  .list();
          if (changed.size() != 1)
            throw new KlabStorageException("Cessation current-status compare-and-set failed");
          semanticUpdates.add(cessation.observationId());
        }
        if (!prepared.cessations.isEmpty() && !eventInterests.isEmpty())
          ContextEventJournal.refreshTypes(transaction, rootContextId);

        var result = new ArrayList<CohortMembershipChange>();
        for (var entry : prepared.cohorts.entrySet()) {
          long id = entry.getKey();
          var header = entry.getValue();
          var raw = header.properties().get(MEMBERSHIP_REVISION_PROPERTY);
          long original = raw instanceof Number n ? n.longValue() : 0;
          var current =
              transaction
                  .run(
                      "MATCH(c:Cohort{id:$id}) RETURN coalesce(c.klabMembershipRevision,0) AS revision,c.observable AS observable,c.geometry AS support",
                      Map.of("id", id))
                  .single();
          long revision = current.get("revision").asLong();
          if (revision < original
              || !Objects.equals(
                  header.properties().get(GraphModel.Fields.OBSERVABLE),
                  current.get("observable").asString()))
            throw new KlabStorageException(
                "Prepared cohort identity or revision changed incompatibly");
          var members =
              transaction
                  .run(
                      "MATCH(:Cohort{id:$id})-[:HAS_MEMBER]->(n:Observation) RETURN DISTINCT n.id AS id,coalesce(n.klabCurrent,true) AS current ORDER BY id",
                      Map.of("id", id))
                  .list();
          var ids = new TreeSet<Long>();
          ids.add(id);
          var after = new ArrayList<Long>();
          for (var member : members) {
            long memberId = member.get("id").asLong();
            ids.add(memberId);
            if (member.get("current").asBoolean()) after.add(memberId);
          }
          var changed =
              transaction
                  .run(
                      "MATCH(c:Cohort{id:$id}) WHERE c.templateOrigin IS NULL AND coalesce(c.ownerContextId,c.`im:context-id`,$ctx)=$ctx AND coalesce(c.klabMembershipRevision,0)=$previous SET c.klabMembershipRevision=$next,c.childrenCount=$size RETURN c.id AS id",
                      Map.of("ctx", rootContextId,
                          "id",
                          id,
                          "previous",
                          revision,
                          "next",
                          revision + 1,
                          "size",
                          after.size()))
                  .list();
          if (changed.size() != 1)
            throw new KlabStorageException("Cohort membership revision compare-and-set failed");
          var selections =
              List.of(
                  new ConsequenceEdgeSelection(
                      id,
                      GraphModel.Relationship.HAS_MEMBER,
                      GraphModel.Relationship.Direction.OUTGOING),
                  new ConsequenceEdgeSelection(
                      id,
                      GraphModel.Relationship.AFFECTS,
                      GraphModel.Relationship.Direction.OUTGOING));
          var proof = readConsequenceInputs(new ArrayList<>(ids), selections);
          result.add(
              new CohortMembershipChange(
                  rootContextId,
                  id,
                  current.get("observable").asString(),
                  original,
                  revision + 1,
                  prepared.originalMembers.get(id),
                  after,
                  current.get("support").asString(),
                  proof));
          semanticUpdates.add(id);
        }
        return List.copyOf(result);
      } catch (RuntimeException failure) {
        closed = true;
        throw storageFailure("publishing modeled cessation", failure);
      }
    }

    @Override
    public void updateConfigurations(List<ConfigurationUpdate> updates) {
      if (closed) throw new KlabStorageException("Closed configuration transaction");
      try {
        updates = List.copyOf(updates);
        var targets = new HashSet<Long>();
        var lockIds = new TreeSet<Long>();
        for (var update : updates) {
          if (!targets.add(update.replacement().getId()))
            throw new KlabStorageException("Configuration batch repeats a target identity");
          lockIds.addAll(update.expected().assetIds());
          lockIds.add(update.replacement().getId());
          lockIds.addAll(update.participants());
        }
        lockConsequenceInputs(lockIds);
        var writes = new ArrayList<ConfigurationWrite>();
        // Complete native validation for the entire original batch precedes every configuration
        // mutation. Later rows may legitimately read a target updated by an earlier row.
        for (var update : updates) {
          var replacement = update.replacement();
          var expected = update.expected();
          var participants = update.participants();
          if (replacement.getId() <= 0
              || replacement.getObservable() == null
              || !replacement.getObservable().is(SemanticType.CONFIGURATION)
              || replacement.getObservable().getSemantics().isCollective()
              || replacement.getGeometry() == null
              || (replacement.getGeometry().isEmpty() && !participants.isEmpty())
              || update.revision() <= 0
              || update.historyJson().isBlank())
            throw new KlabStorageException(
                "Configuration revision requires durable identity, actual support and history");
          if (participants.stream().anyMatch(id -> id == null || id <= 0)
              || new HashSet<>(participants).size() != participants.size())
            throw new KlabStorageException(
                "Configuration participants must have distinct durable identities");
          var baseline =
              expected.assets().stream()
                  .filter(asset -> asset.id() == replacement.getId())
                  .findFirst()
                  .orElseThrow();
          var prior = baseline.nativeProperties().get("configurationRevision");
          long previous = prior instanceof Number number ? number.longValue() : 0;
          if (update.revision() != previous + 1
              || !Objects.equals(
                  baseline.nativeProperties().get("observable"),
                  replacement.getObservable().getUrn())
              || !expected.assetIds().containsAll(participants)
              || !expected
                  .selections()
                  .contains(
                      new ConsequenceEdgeSelection(
                          replacement.getId(),
                          GraphModel.Relationship.EMERGED_FROM,
                          GraphModel.Relationship.Direction.OUTGOING)))
            throw new KlabStorageException(
                "Configuration identity/revision/participant authority differs from captured baseline");
          boolean managed =
              Boolean.TRUE.equals(
                  replacement.getMetadata().get("klab.configuration.managedInputs"));
          var rawContext = replacement.getMetadata().get("klab.configuration.applicationContext");
          long applicationContext = rawContext instanceof Number number ? number.longValue() : 0;
          var priorContext =
              baseline.nativeProperties().get("klab.configuration.applicationContext");
          long previousContext = priorContext instanceof Number number ? number.longValue() : 0;
          if (rawContext != null
                  && !(rawContext instanceof Byte
                      || rawContext instanceof Short
                      || rawContext instanceof Integer
                      || rawContext instanceof Long)
              || applicationContext < 0
              || applicationContext != previousContext
              || applicationContext > 0
                  && expected.assets().stream()
                      .noneMatch(
                          asset ->
                              asset.id() == applicationContext
                                  && asset.labels().contains(GraphModel.Labels.OBSERVATION)))
            throw new KlabStorageException(
                "Configuration application context differs from its captured immutable identity");
          if (managed
              && !expected
                  .selections()
                  .contains(
                      new ConsequenceEdgeSelection(
                          replacement.getId(),
                          GraphModel.Relationship.AFFECTS,
                          GraphModel.Relationship.Direction.INCOMING)))
            throw new KlabStorageException(
                "Managed configuration dependency absence/change is not captured");
          validateConsequenceInputs(expected);
          for (var id : participants)
            if (expected.assets().stream()
                .noneMatch(
                    asset ->
                        asset.id() == id && asset.labels().contains(GraphModel.Labels.OBSERVATION)))
              throw new KlabStorageException(
                  "Configuration participant is not a captured observation");
          var properties = asParameters(replacement);
          properties.remove(GraphModel.Fields.ID);
          properties.remove("configurationHistory");
          properties.remove("configurationRevision");
          String history = update.historyJson();
          if (managed)
            try {
              var json =
                  org.integratedmodelling.common.data.jackson.JacksonConfiguration
                      .newObjectMapper();
              var row = json.readTree(history);
              if (!(row instanceof com.fasterxml.jackson.databind.node.ObjectNode object))
                throw new IllegalArgumentException("History must be an object");
              object.set(
                  "previousManagedDependencies",
                  json.valueToTree(
                      expected.edges().stream()
                          .filter(
                              e ->
                                  e.relationship() == GraphModel.Relationship.AFFECTS
                                      && Objects.equals(e.target().id(), replacement.getId())
                                      && "configuration-input".equals(e.properties().get("role")))
                          .toList()));
              history = json.writeValueAsString(object);
            } catch (java.io.IOException malformed) {
              throw new KlabStorageException(malformed);
            }
          writes.add(
              new ConfigurationWrite(
                  replacement, participants, update.revision(), previous, history, properties));
        }
        for (var write : writes) {
          var replacement = write.observation();
          var changed =
              transaction
                  .run(
                      "MATCH(n:Observation{id:$id}) WHERE n.templateOrigin IS NULL AND coalesce(n.ownerContextId,n.`im:context-id`,$ctx)=$ctx AND coalesce(n.configurationRevision,0)=$previous AND n.observable=$observable "
                          + "SET n += $properties, n.configurationRevision=$revision, n.configurationHistory=coalesce(n.configurationHistory,[])+[$history] RETURN n.id AS id",
                      Map.of(
                          "id",
                          replacement.getId(),
                          "ctx", rootContextId,
                          "previous",
                          write.previous(),
                          "observable",
                          replacement.getObservable().getUrn(),
                          "properties",
                          write.properties(),
                          "revision",
                          write.revision(),
                          "history",
                          write.history()))
                  .list();
          if (changed.size() != 1)
            throw new KlabStorageException("Configuration revision compare-and-set failed");
          transaction
              .run(
                  "MATCH(n:Observation{id:$id})-[r:EMERGED_FROM]->() DELETE r",
                  Map.of("id", replacement.getId()))
              .consume();
          transaction
              .run(
                  "MATCH(n:Observation{id:$id})-[r:HAS_GEOMETRY]->() DELETE r",
                  Map.of("id", replacement.getId()))
              .consume();
          boolean managed =
              Boolean.TRUE.equals(
                  replacement.getMetadata().get("klab.configuration.managedInputs"));
          if (managed)
            transaction
                .run(
                    "MATCH ()-[r:AFFECTS]->(n:Observation{id:$id}) WHERE r.role=$role DELETE r",
                    Map.of("id", replacement.getId(), "role", "configuration-input"))
                .consume();
          // Content-addressed geometry nodes remain intact for historical support.
          storeGeometry(replacement.getGeometry(), replacement, transaction);
          var dependencies = new TreeSet<Long>(write.participants());
          if (replacement.getMetadata().get("klab.configuration.applicationContext")
                  instanceof Number context
              && context.longValue() > 0) dependencies.add(context.longValue());
          for (var id : write.participants()) {
            var participant =
                new org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl();
            participant.setId(id);
            KnowledgeGraphNeo4j.this.link(
                transaction,
                replacement,
                participant,
                GraphModel.Relationship.EMERGED_FROM,
                contextScope,
                "revision",
                write.revision());
          }
          if (managed)
            for (var id : dependencies) {
              var dependency =
                  new org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl();
              dependency.setId(id);
              KnowledgeGraphNeo4j.this.link(
                  transaction,
                  dependency,
                  replacement,
                  GraphModel.Relationship.AFFECTS,
                  contextScope,
                  "role",
                  "configuration-input",
                  "revision",
                  write.revision(),
                  "authorities",
                  replacement.getMetadata().get("klab.configuration.authorities"),
                  "explanation",
                  replacement.getMetadata().get("klab.configuration.explanation"));
            }
          semanticUpdates.add(replacement.getId());
        }
      } catch (RuntimeException failure) {
        closed = true;
        throw storageFailure("publishing configuration batch", failure);
      }
    }

    @Override
    public void store(RuntimeAsset asset, Object... additionalProperties) {
      if (closed) {
        throw new KlabStorageException(
            "Cannot store an asset in a closed knowledge-graph transaction");
      }
      if (asset == RuntimeAsset.CONTEXT_ASSET
          || asset == RuntimeAsset.PROVENANCE_ASSET
          || asset == RuntimeAsset.DATAFLOW_ASSET) {
        return;
      }

      try {
        if (usageAuthority != null && asset instanceof Activity) {
          int length = additionalProperties.length;
          additionalProperties = java.util.Arrays.copyOf(additionalProperties,length+2);
          additionalProperties[length] = "usageAuthority";
          additionalProperties[length+1] = usageAuthority;
        }
        var id =
            KnowledgeGraphNeo4j.this.store(transaction, asset, contextScope, additionalProperties);
        if (id <= 0 || asset.getId() <= 0) {
          throw new KlabStorageException(
              "Knowledge graph did not assign a persistent ID to "
                  + asset.getClass().getSimpleName()
                  + " (returned ID "
                  + id
                  + ", asset ID "
                  + asset.getId()
                  + ")");
        }
        stored.add(asset);
        idCache.put(id, asset);
        if (asset instanceof Observation observer && contextEventInterests().contains(ContextEvent.PERCEPTION)
            && observer.getObservable().is(SemanticType.AGENT)) {
          var perceived = observer.geometry(Observation.GeometryRelationship.PERCEIVES);
          if (perceived != null) {
            graphChanges.perception(id, observer.getObservable().getUrn(), null, null,
                GeometryRepository.INSTANCE.scale(perceived).encode(), 1);
          }
        }
      } catch (Exception e) {
        closed = true;
        throw storageFailure("storing " + asset.getClass().getSimpleName(), e);
      }
    }

    @Override
    public void update(RuntimeAsset asset, Object... properties) {
      if (closed) {
        throw new KlabStorageException(
            "Cannot update an asset in a closed knowledge-graph transaction");
      }
      try {
        KnowledgeGraphNeo4j.this.update(transaction, asset, userScope, properties);
        stored.add(asset);
      } catch (Exception e) {
        closed = true;
        throw storageFailure("updating " + asset.getClass().getSimpleName(), e);
      }
    }

    @Override
    public Geometry perceive(Observation observer, Geometry observed) {
      if (closed) throw new KlabStorageException("Closed perceived-geometry transaction");
      if (observer == null
          || observer.getId() <= 0
          || observer.getObservable() == null
          || !observer.getObservable().is(SemanticType.AGENT)) {
        closed = true;
        throw new KlabStorageException("Only a persisted agent can observe");
      }
      try {
        var rows =
            transaction
                .run(
                    "MATCH (n:Observation {id: $id}) "
                        + writableObservationFilter() + " SET n.id = n.id "
                        + "WITH n OPTIONAL MATCH (n)-[:PERCEIVES_GEOMETRY]->(g:Geometry) "
                        + "RETURN g.definition AS geometry, n.perceptionRevision AS revision"
                        + (liveParent || eventInterests.contains(ContextEvent.PERCEPTION)
                            ? ", (coalesce(n.ownerContextId,n.`im:context-id`,'')=$ctx OR "
                                + "(n.ownerContextId IS NULL AND n.`im:context-id` IS NULL AND EXISTS { "
                                + "MATCH (:Context {id:$ctx})-[:HAS_CHILD]->(:Cohort)-[:HAS_MEMBER]->(n) })) AS inTwin"
                            : ""),
                    Map.of("id", observer.getId(), "ctx", rootContextId))
                .list();
        if (rows.size() != 1)
          throw new KlabStorageException("Missing or ambiguous observer geometry");
        Geometry current =
            rows.getFirst().get("geometry").isNull()
                ? null
                : Geometry.create(rows.getFirst().get("geometry").asString());
        Geometry merged = mergePerceivedGeometry(current, observed);
        if (merged != null && merged != current) writePerception(observer, rows.getFirst(), merged);
        return merged;
      } catch (RuntimeException e) {
        closed = true;
        throw storageFailure("updating perceived geometry", e);
      }
    }

    @Override
    public void replacePerceivedSpace(
        Observation observer, String expectedGeometry, Geometry space) {
      if (closed) throw new KlabStorageException("Closed perceived-geometry transaction");
      try {
        if (observer == null
            || observer.getId() <= 0
            || observer.getObservable() == null
            || !observer.getObservable().is(SemanticType.AGENT)
            || space == null
            || space.getDimensions().size() != 1
            || space.dimension(Geometry.Dimension.Type.SPACE) == null) {
          throw new IllegalArgumentException(
              "A persisted agent and a spatial geometry are required");
        }
        var rows =
            transaction
                .run(
                    "MATCH (:Context {id:$context})-[:HAS_CHILD]->(:Cohort)-[:HAS_MEMBER]->(n:Observation {id:$id}) "
                        + "WITH DISTINCT n SET n.id=n.id "
                        + "WITH n OPTIONAL MATCH (n)-[:PERCEIVES_GEOMETRY]->(g:Geometry) "
                        + "RETURN g.definition AS geometry, n.perceptionRevision AS revision, true AS inTwin",
                    Map.of("context", rootContextId, "id", observer.getId()))
                .list();
        if (rows.size() != 1)
          throw new IllegalArgumentException(
              "Agent is not in this twin or has ambiguous perception");
        Geometry current =
            rows.getFirst().get("geometry").isNull()
                ? null
                : Geometry.create(rows.getFirst().get("geometry").asString());
        String actual =
            current == null ? null : GeometryRepository.INSTANCE.scale(current).encode();
        String expected =
            expectedGeometry == null
                ? null
                : GeometryRepository.INSTANCE.scale(Geometry.create(expectedGeometry)).encode();
        if (!Objects.equals(actual, expected)) {
          throw new ConcurrentModificationException(
              "Perceived geometry changed; reload before saving your edit");
        }
        var replacement =
            current == null
                ? GeometryRepository.INSTANCE.scale(space)
                : GeometryRepository.INSTANCE
                    .scale(current)
                    .with(GeometryRepository.INSTANCE.scale(space).getSpace());
        writePerception(observer, rows.getFirst(), replacement);
      } catch (RuntimeException e) {
        closed = true;
        throw e;
      }
    }

    private void writePerception(Observation observer, org.neo4j.driver.Record previous, Geometry replacement) {
      String before = previous.get("geometry").asString(null);
      String after = GeometryRepository.INSTANCE.scale(replacement).encode();
      if (Objects.equals(before, after)) return;
      long revision = previous.get("revision").asLong(0);
      transaction.run("""
          MATCH (n:Observation {id:$id}) SET n.perceptionRevision=$revision
          WITH n OPTIONAL MATCH (n)-[r:PERCEIVES_GEOMETRY]->() DELETE r
          """, Map.of("id", observer.getId(), "revision", revision + 1)).consume();
      storeGeometry(replacement, observer, transaction, GraphModel.Relationship.PERCEIVES_GEOMETRY, after);
      if (statistics != null && usageRoot == 0) usageOperation = "PERCEPTION";
      semanticUpdates.add(observer.getId());
      if (contextEventInterests().contains(ContextEvent.PERCEPTION) && previous.get("inTwin").asBoolean()) {
        graphChanges.perception(observer.getId(), observer.getObservable().getUrn(), before,
            before == null ? null : revision, after, revision + 1);
      }
    }

    @Override
    public void markExplicitAgent(Observation agent) {
      if (closed) throw new KlabStorageException("Closed explicit-agent transaction");
      try {
        var row =
            transaction
                .run(
                    "MATCH (n:Observation {id:$id}) "
                        + writableObservationFilter() + " SET n.perceptionRevision = coalesce(n.perceptionRevision,0) "
                        + "RETURN n.metadata AS metadata",
                    Map.of("id", agent.getId(), "ctx", rootContextId))
                .list();
        if (row.size() != 1) throw new KlabStorageException("Missing agent");
        Map<String, Object> metadata =
            row.getFirst().get("metadata").isNull()
                ? new HashMap<>()
                : Utils.Json.parseObject(row.getFirst().get("metadata").asString(), Map.class);
        if (statistics != null && usageRoot == 0
            && !Boolean.TRUE.equals(metadata.get(org.integratedmodelling.klab.api.knowledge.DefaultObserver.EXPLICIT)))
          usageOperation = "EXPLICIT_AGENT";
        metadata.put(org.integratedmodelling.klab.api.knowledge.DefaultObserver.EXPLICIT, true);
        transaction
            .run(
                "MATCH (n:Observation {id:$id}) SET n.metadata=$metadata",
                Map.of("id", agent.getId(), "metadata", Utils.Json.asString(metadata)))
            .consume();
        semanticUpdates.add(agent.getId());
      } catch (RuntimeException e) {
        closed = true;
        throw storageFailure("marking explicit agent", e);
      }
    }

    @Override
    public void updateSemantics(Observation observation, String expectedObservable) {
      updateSemantics(observation, expectedObservable, 0);
    }

    @Override
    public void updateSemantics(
        Observation observation, String expectedObservable, int ownedChildDelta) {
      if (closed) throw new KlabStorageException("Closed semantic-update transaction");
      try {
        if (ownedChildDelta < 0) throw new IllegalArgumentException("Negative owned child delta");
        // The write acquires the observation lock before reading the baseline. This also
        // serializes classifications of shared observations from different context roots.
        var row =
            transaction
                .run(
                    "MATCH (n:Observation {id: $id}) "
                        + writableObservationFilter() + " SET n.semanticRevision = coalesce(n.semanticRevision, 0) "
                        + "WITH n WHERE coalesce(n.klabCurrent,true)=true RETURN n.observable AS observable",
                    Map.of("id", observation.getId(), "ctx", rootContextId))
                .list();
        if (row.size() != 1
            || !Objects.equals(expectedObservable, row.getFirst().get("observable").asString()))
          throw new KlabStorageException(
              "Stale or missing classification target " + observation.getId());
        var properties = asParameters(observation);
        var semantics = new HashMap<String, Object>();
        for (var field :
            List.of(
                GraphModel.Fields.OBSERVABLE,
                GraphModel.Fields.SEMANTICS,
                GraphModel.Fields.SEMANTICTYPE)) semantics.put(field, properties.get(field));
        transaction
            .run(
                "MATCH (n:Observation {id: $id}) SET n += $semantics, "
                    + "n.semanticRevision = n.semanticRevision + 1"
                    + (ownedChildDelta == 0
                        ? ""
                        : ", n.childrenCount = coalesce(n.childrenCount,0) + $ownedChildDelta"),
                Map.of(
                    "id",
                    observation.getId(),
                    "semantics",
                    semantics,
                    "ownedChildDelta",
                    ownedChildDelta))
            .consume();
        semanticUpdates.add(observation.getId());
      } catch (RuntimeException failure) {
        closed = true;
        throw failure;
      }
    }

    @Override
    public void link(
        RuntimeAsset source,
        RuntimeAsset destination,
        GraphModel.Relationship relationship,
        Object... additionalProperties) {
      if (closed) {
        throw new KlabStorageException(
            "Cannot link assets in a closed knowledge-graph transaction");
      }
      try {
        if (relationship == GraphModel.Relationship.HAS_MEMBER) {
          boolean capture = contextEventInterests().contains(ContextEvent.MEMBERSHIP)
              && source instanceof Cohort && destination instanceof Observation;
          String lock = "MATCH (:Context {id:$context})-[:HAS_CHILD]->(c:Cohort {id:$cohort}) SET c.id=c.id ";
          var owner = capture
              ? transaction.run(lock + """
                  WITH c OPTIONAL MATCH (o:Observation {id:$member})
                  OPTIONAL MATCH (o)-[:HAS_GEOMETRY]->(g:Geometry)
                  RETURN c.id AS id, c.geometry AS cohortGeometry, o.observable AS observable,
                         g.definition AS occupied, o IS NOT NULL AND coalesce(o.klabCurrent,true)
                         AND NOT coalesce(o.`klab.event.pending`,false)
                         AND coalesce(o.ownerContextId,o.`im:context-id`,$context)=$context
                         AND NOT EXISTS { MATCH (c)-[:HAS_MEMBER]->(o) } AS added
                  """, Map.of("context", rootContextId, "cohort", source.getId(), "member", destination.getId())).list()
              : transaction.run(lock + "RETURN c.id AS id",
                  Map.of("context", rootContextId, "cohort", source.getId())).list();
          if (owner.size() != 1)
            throw new KlabStorageException("Membership writes require the owning context cohort");
          if (capture && owner.getFirst().get("added").asBoolean()) {
            var row = owner.getFirst();
            graphChanges.membership(source.getId(), destination.getId(), row.get("observable").asString(null),
                row.get("occupied").asString(null), row.get("cohortGeometry").asString(null), "ADDED");
          }
        }
        if (relationship == GraphModel.Relationship.HAS_DATA && destination instanceof ShardImpl shard
            && (shard.getStorageRevision() != null || shard.publication() != null))
          revisions.include(rootContextId, source.getId(), shard);
        if (exportProvenance && source instanceof Activity producer && destination instanceof Observation output
            && GraphModel.Relationship.CONTEXTUALIZATION_EFFECTS.contains(relationship) && stored.contains(producer))
          revisions.produced(producer,output,relationship);
        KnowledgeGraphNeo4j.this.link(
            transaction, source, destination, relationship, userScope, additionalProperties);
        if (liveParent && relationship == GraphModel.Relationship.HAS_DATA
            && source instanceof Observation && destination instanceof Storage.Shard) {
          if (publishedInputs == null) publishedInputs = new TreeMap<>();
          Long instant = null;
          for (int k=0;k+1<additionalProperties.length;k+=2)
            if ("end".equals(additionalProperties[k]) && additionalProperties[k+1] instanceof Number time)
              instant = time.longValue();
          publishedInputs.put(source.getId(),instant);
        }
        linkedOrPublished = true;
        if (relationship == GraphModel.Relationship.HAS_CHILD
            || relationship == GraphModel.Relationship.HAS_MEMBER) {
          links.add(Pair.of(source.getId(), destination.getId()));
        }
      } catch (Exception e) {
        closed = true;
        throw storageFailure("linking assets through " + relationship, e);
      }
    }

    private KlabStorageException storageFailure(String operation, Exception cause) {
      Logging.INSTANCE.error("Knowledge-graph transaction failed while " + operation, cause);
      return cause instanceof KlabStorageException storageException
          ? storageException
          : new KlabStorageException(cause);
    }

    @Override
    public void fail(Exception e) {
      this.closed = true;
      rollbackOpenTransaction();
      clearTransactionState();
      closeSession();
    }

    private void flushParentIds() {
      for (var link : links) {
        var asset = idCache.get(link.getSecond());
        if (asset != null) {
          var props = Map.of(GraphModel.Fields.PARENT_ID, link.getFirst());
          requireSingleWrite(
              query(
                  transaction,
                  Queries.UPDATE_PROPERTIES.replace("{type}", getLabel(asset)),
                  Map.of(GraphModel.Fields.ID, asset.getId(), GraphModel.Fields.PROPERTIES, props),
                  userScope),
              "updating parent of " + getLabel(asset));
        }
      }
    }

    @Override
    public void close() throws IOException {

      if (this.closed) {
        rollbackOpenTransaction();
        clearTransactionState();
        closeSession();
        return;
      }
      this.closed = true;

      try {
        flushParentIds();
        if (inputBindings != null)
          InheritedInputs.bind(transaction, (ServiceContextScope)contextScope, inputBindings);

        commitTransaction();
      } catch (RuntimeException e) {
        if (usageRoot == 0 && usageOperation != null)
          recordIncident("commit", "DIRECT_WRITE_FAILED", e, 0);
        rollbackOpenTransaction();
        throw e;
      } finally {
        closeSession();
      }
    }

    private void setParentId(RuntimeAsset asset, Long first) {
      switch (asset) {
        case ObservationImpl observation -> observation.setParentId(first);
        case PlanImpl plan -> plan.setParentId(first);
        case ActuatorImpl actuator -> actuator.setParentId(first);
        case CohortImpl cohort -> cohort.setParentId(first);
        default -> {}
      }
    }

    public void commitTransaction() {

      if (!transaction.isOpen()) {
        if (usageOperation != null)
          throw new KlabStorageException("Usage transaction closed before commit");
        Logging.INSTANCE.warn("Transaction is not open, skipping commit. Shouldn't happen");
        return;
      }
      try {
        if (!revisions.owners().isEmpty()) revisions.publish(transaction, rootContextId, contextScope::isInterrupted);
        // Explicit perception edits and reuse can commit directly, outside a digital-twin dataflow.
        var changes = graphChanges == null ? List.<ContextEvent.Fact>of() : graphChanges.drain();
        boolean wake = !changes.isEmpty() && appendContextEvents(
            graphChangeCommit == 0 ? nextKey() : graphChangeCommit, changes);

        // Publish the revision with the existing timestamp update only for effective writes.
        long now = System.currentTimeMillis();
        Map<String, Long> props;
        if (liveParent && (linkedOrPublished || !stored.isEmpty() || !semanticUpdates.isEmpty())) {
          contextEventInterests();
          props = Map.of(GraphModel.Fields.LAST_UPDATE, now, "inheritanceRevision", downstream.revision());
          if (publishedInputs != null) {
            // One statement per value-producing commit, independent of partitions and subscribers.
            var ids = List.copyOf(publishedInputs.keySet());
            long stamped = transaction.run("""
                UNWIND range(0,size($ids)-1) AS k
                MATCH (o:Observation {ownerContextId:$context,id:$ids[k]})
                SET o.inputRevision=$revision, o.inputInstant=$times[k]
                RETURN count(o) AS n
                """,Map.of("context",rootContextId,"revision",downstream.revision(),"ids",ids,
                    "times",new ArrayList<>(publishedInputs.values()))).single().get("n").asLong();
            if (stamped!=ids.size()) throw new KlabStorageException("Missing parent input publication");
          }
        } else {
          downstream = null;
          props = Map.of(GraphModel.Fields.LAST_UPDATE, now);
        }
        var update = Queries.UPDATE_PROPERTIES.replace("{type}", GraphModel.Labels.CONTEXT);
        if (templateParentId != null && (hasInheritedInputs || inputBindings != null)
            && (linkedOrPublished || !stored.isEmpty() || !semanticUpdates.isEmpty() || inputBindings != null))
          update = "MATCH (n:Context {id:$id}) WHERE n.templateOrigin IS NULL "
              + "SET n += $properties, n.inputEpoch=coalesce(n.inputEpoch,0)+1 RETURN n";
        var updated = query(
            transaction, update,
            Map.of(GraphModel.Fields.ID, rootContextId, GraphModel.Fields.PROPERTIES, props),
            userScope);
        if (downstream != null) requireSingleWrite(updated, "publishing the parent revision");
        if (statistics != null && usageOperation != null) {
          String key = usageRoot == 0 ? java.util.UUID.randomUUID().toString() : Long.toString(usageRoot);
          if (usage == null && measuresUsage()) usage = newUsage(contextScope);
          if (measurement == null && usage != null)
            measurement = usage.finish(stored,List.of(),usageRoot == 0 ? "bookkeeping" : "unmeasured");
          statistics.outbox.append(transaction, new UsageProtocol.Event(UsageProtocol.Kind.COMMIT,
              key,now,usageTwin,measurement == null ? null : measurement.authority().account(),
              usageOperation,null,measurement));
        }
        transaction.commit();
        if (inputBindings != null) hasInheritedInputs = true;
        if (downstream != null && parentRevision != null) parentRevision.incrementAndGet();
        for (var link : links) {
          var asset = idCache.get(link.getSecond());
          if (asset != null) setParentId(asset, link.getFirst());
        }
        stored.forEach(asset -> assetCache.put(asset.getId(), asset));
        revisions.owners().forEach(assetCache::invalidate);
        semanticUpdates.forEach(assetCache::invalidate);
        if (!semanticUpdates.isEmpty()) SEMANTIC_CACHE_REVISION.incrementAndGet();
        if ((wake || downstream != null && !downstream.children().isEmpty())
            && contextScope.getDigitalTwin() instanceof org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl twin) {
          if (wake) twin.contextEventsCommitted();
          if (downstream != null)
            twin.notifyChildren(downstream.children(), downstream.revision(), publishedInputs != null);
        }
      } finally {
        clearTransactionState();
      }
    }

    private void rollbackOpenTransaction() {
      if (!sessionClosed && transaction.isOpen()) {
        transaction.rollback();
      }
    }

    private void clearTransactionState() {
      stored.clear();
      semanticUpdates.clear();
      links.clear();
      idCache.clear();
    }

    private void closeSession() {
      if (!sessionClosed) {
        session.close();
        sessionClosed = true;
      }
    }
  }

  @Override
  public List<ConsequenceAssetSnapshot> inspectAssetHeaders(Collection<Long> ids, ContextScope scope) {
    if (scope == null || !Objects.equals(scope.getId(), rootContextId))
      throw new SecurityException("Native header inspection belongs to another context");
    var ordered = new ArrayList<>(new TreeSet<>(ids));
    if (ordered.stream().anyMatch(id -> id <= 0))
      throw new IllegalArgumentException("Native headers require durable asset IDs");
    if (ordered.isEmpty()) return List.of();
    try (var reader = driver.session(); var inspection = reader.beginTransaction()) {
      var rows = inspection.run(
          "MATCH (n) WHERE n.id IN $ids AND coalesce(n.ownerContextId,n.`im:context-id`,$context)=$context AND "
              + "(coalesce(n.ownerContextId,n.`im:context-id`)=$context OR EXISTS { "
              + "MATCH (:Context {id:$context})-[:HAS_CHILD|HAS_MEMBER*1..]->(n) } "
              + "OR (n:Activity AND EXISTS { MATCH (:Context {id:$context})-[:HAS_PROVENANCE]"
              + "->(:Provenance)-[:HAS_CHILD|TRIGGERED*1..]->(n) })) "
              + "RETURN n.id AS id,elementId(n) AS element,labels(n) AS labels, "
              + "n.semantictype AS semanticType,n.`klab.transition.commit` AS journal ORDER BY id,element",
          Map.of("ids", ordered, "context", rootContextId)).list();
      var result = new ArrayList<ConsequenceAssetSnapshot>();
      for (var row : rows) {
        var properties = new LinkedHashMap<String, Object>();
        if (!row.get("semanticType").isNull())
          properties.put(GraphModel.Fields.SEMANTICTYPE, row.get("semanticType").asString());
        if (!row.get("journal").isNull())
          properties.put(org.integratedmodelling.klab.api.digitaltwin.TransitionCommit.METADATA_KEY,
              row.get("journal").asString());
        result.add(new ConsequenceAssetSnapshot(row.get("id").asLong(),row.get("element").asString(),
            row.get("labels").asList(org.neo4j.driver.Value::asString),properties,null,null));
      }
      return List.copyOf(result);
    }
  }

  @Override
  public String committedStorageRevision(String operation) {
    try (var session = driver.session()) {
      return session.executeRead(tx -> RevisionPublication.committed(tx, rootContextId, operation));
    }
  }

  @Override
  public Transaction createTransaction(ContextScope contextScope) {
    return new TransactionImpl(contextScope);
  }

  public Transaction createParentReadTransaction(ContextScope child) {
    if (!hasLiveParent() || !rootContextId.equals(child.getId()))
      throw new IllegalStateException("Expected a live sandbox");
    return new TransactionImpl(child,true);
  }

  protected synchronized EagerResult query(
      String query, Map<String, Object> parameters, Scope scope) {
    return executeStandaloneQuery(query, parameters, scope);
  }

  private EagerResult executeStandaloneQuery(
      String query, Map<String, Object> parameters, Scope scope) {
    if (isOnline()) {
      try {
        //                System.out.printf("\nQUERY " + query + "\n     WITH " + parameters);
        return parameters == null || parameters.isEmpty()
            ? driver.executableQuery(query).execute()
            : driver.executableQuery(query).withParameters(parameters).execute();
      } catch (Throwable t) {
        if (scope != null) {
          scope.error(t.getMessage(), t);
        } else {
          Logging.INSTANCE.error(t);
        }
      }
    }
    return null;
  }

  /**
   * The caller owns the native transaction. Do not take the graph-wide monitor while native locks
   * are held: standalone callers may hold that monitor while waiting for those locks. Serialize
   * this passthrough per transaction; result consumption and all other native work still require
   * normal single-caller transaction ownership.
   */
  protected Result query(
      org.neo4j.driver.Transaction transaction,
      String query,
      Map<String, Object> parameters,
      Scope scope) {
    synchronized (transaction) {
      if (!isOnline()) {
        throw new KlabStorageException("Knowledge graph is offline");
      }
      return transaction.run(query, parameters);
    }
  }

  @Override
  public void bindWorldview(
      org.integratedmodelling.klab.api.knowledge.WorldviewCommitment commitment) {
    try (var session = driver.session();
        var transaction = session.beginTransaction()) {
      lockContext(transaction, rootContextId);
      var node =
          transaction
              .run(Queries.FIND_CONTEXT, Map.of(GraphModel.Fields.CONTEXT_ID, rootContextId))
              .single()
              .get(0)
              .asNode();
      var existing = node.get("worldviewCommitment");
      if (!existing.isNull()
          && !commitment.equals(
              Utils.Json.parseObject(
                  existing.asString(),
                  org.integratedmodelling.klab.api.knowledge.WorldviewCommitment.class)))
        throw new IllegalStateException("Context is committed to a different worldview");
      transaction.run(
          "MATCH (n) WHERE elementId(n) = $id SET n.worldviewCommitment = $commitment",
          Map.of("id", node.elementId(), "commitment", Utils.Json.asString(commitment)));
      transaction.commit();
    }
  }

  /** Ensure things are OK re: main agents and the like. Must be called only once */
  public KnowledgeGraph contextualize(DigitalTwin.Configuration configuration, UserScope scope,
      ObservationBindingStore.Binding contextBinding) {
    if (contextBinding != null) throw new UnsupportedOperationException("This graph cannot persist a context behavior");
    return contextualize(configuration, scope);
  }

  public void installDeploymentBehavior(ObservationBindingStore.Binding binding) {
    try (var session = driver.session(); var transaction = session.beginTransaction()) {
      lockContext(transaction, rootContextId);
      ObservationBindingStore.insertContext(transaction, rootContextId, binding);
      ContextEventJournal.declare(transaction, rootContextId, ObservationBindingStore.CONTEXT,
          binding.handlers(), 0);
      transaction.commit();
    }
  }

  public void publishDeployment(String id,
      org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.Source source) {
    publishDeployment(id, source, null);
  }

  public void publishDeployment(String id,
      org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.Source source,
      org.integratedmodelling.klab.api.services.runtime.objects.TwinPublication.Content draft) {
    publishDeployment(id, source, draft, null);
  }

  public void publishDeployment(String id,
      org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.Source source,
      org.integratedmodelling.klab.api.services.runtime.objects.TwinPublication.Content draft,
      String templateOwner) {
    try (var session = driver.session(); var transaction = session.beginTransaction()) {
      var result = transaction.run("""
          MATCH (c:Context {id:$id}) WHERE c.deploymentPending = true
          SET c.deploymentPending = false, c.deploymentSource = $source, c.deploymentGeometry = $geometry
          FOREACH (_ IN CASE WHEN $draft = '' THEN [] ELSE [1] END | SET c.publicationDraft = $draft)
          FOREACH (_ IN CASE WHEN $template = '' THEN [] ELSE [1] END |
            SET c.templateId = $template, c.templateLastActivity = timestamp(),
              c.templateDeadline = timestamp() + c.deploymentTimeoutMinutes * 60000)
          FOREACH (_ IN CASE WHEN $owner = '' THEN [] ELSE [1] END | SET c.templateOwner = $owner)
          RETURN c.id
          """, Map.of("id", id, "source", Utils.Json.asString(source), "geometry", source.geometry(),
              "draft", draft == null ? "" : Utils.Json.asString(draft),
              "template", source.templateId() == null ? "" : source.templateId(),
              "owner", templateOwner == null ? "" : templateOwner));
      if (!result.hasNext()) throw new IllegalStateException("Provisional twin is unavailable.");
      result.consume();
      transaction.commit();
    }
  }

  /** Preserve the original Context, including its writer, behaviors and durable storage. */
  public void stageTemplateParent(String id, String registration, TwinDeployment.Source source,
      org.integratedmodelling.klab.api.services.runtime.objects.TwinPublication.Content draft) {
    if (source.pending() || source.parentId() != null || source.templateId() != null)
      throw new IllegalArgumentException("Only a completed independent twin can become a parent.");
    try (var session = driver.session(); var tx = session.beginTransaction()) {
      var rows = tx.run("""
          MATCH (c:Context {id:$id}) WHERE c.deploymentPending AND c.templateParentId IS NULL
          SET c:TemplateBase, c.templateRegistration=$registration, c.deploymentSource=$source,
              c.deploymentGeometry=$geometry, c.templateLive=true, c.inheritanceRevision=0
          FOREACH (_ IN CASE WHEN $draft = '' THEN [] ELSE [1] END | SET c.publicationDraft=$draft)
          RETURN c.id AS id
          """, Map.of("id", id, "registration", registration, "source", Utils.Json.asString(source),
              "geometry", source.geometry(), "draft", draft == null ? "" : Utils.Json.asString(draft))).list();
      if (rows.size() != 1) throw new IllegalStateException("Provisional template is unavailable.");
      tx.commit();
    }
  }

  public void activateTemplateParent(String id) {
    try (var session = driver.session(); var tx = session.beginTransaction()) {
      tx.run("""
          MATCH (c:Context:TemplateBase {id:$id,templateLive:true})
          SET c.deploymentPending=false RETURN c.id
          """, Map.of("id", id)).single();
      tx.commit();
    }
  }

  public void retireTemplateParent(String id) {
    try (var session = driver.session(); var tx = session.beginTransaction()) {
      tx.run("MATCH (c:Context:TemplateBase {id:$id}) SET c.templateRetired=true", Map.of("id", id)).consume();
      tx.commit();
    }
  }

  public boolean isTemplateParent(String id) {
    try (var session = driver.session(); var tx = session.beginTransaction()) {
      return tx.run("MATCH (b:TemplateBase {id:$id}) RETURN b.id AS id", Map.of("id", id)).hasNext();
    }
  }

  public Map<String, String> unreferencedTemplateParents() {
    var candidates = new HashMap<String, String>();
    try (var session = driver.session(); var tx = session.beginTransaction()) {
      for (var row : tx.run("""
          MATCH (b:TemplateBase) WHERE (NOT b:Context OR b.deploymentPending)
              AND NOT EXISTS { (:Context)-[:INHERITS]->(b) }
          RETURN b.id AS id, b.templateRegistration AS registration
          """, Map.of()).list())
        candidates.put(row.get("id").asString(), row.get("registration").asString());
    }
    return candidates;
  }

  /** Return an unused generation to the provisional cleanup path. Never detach a live sandbox. */
  public boolean releaseTemplateParent(String id) {
    try (var session = driver.session(); var tx = session.beginTransaction()) {
      var rows = tx.run("""
          MATCH (b:TemplateBase {id:$id}) SET b.id=b.id
          WITH b WHERE (NOT b:Context OR b.deploymentPending)
            AND NOT EXISTS { (:Context)-[:INHERITS]->(b) }
          SET b:Context REMOVE b:TemplateBase, b.templateLive, b.templateRegistration
          RETURN b.id AS id
          """, Map.of("id", id)).list();
      tx.commit();
      return rows.size() == 1;
    }
  }

  private void inheritTemplate(org.neo4j.driver.Transaction tx, DigitalTwin.Configuration configuration,
      TwinDeployment.Source source, boolean create) {
    var rows = tx.run("""
        MATCH (c:Context {id:$id}), (b:TemplateBase {id:$parent, templateRegistration:$template})
        """ + (create ? """
        SET b.id=b.id WITH c,b WHERE b:TemplateBase AND c.deploymentPending AND c.templateParentId IS NULL
          AND (NOT b:Context OR (b.templateLive AND NOT b.deploymentPending AND NOT coalesce(b.templateRetired,false)))
        CREATE (c)-[:INHERITS]->(b)
        SET c.templateParentId=b.id, c.gridAlignment=b.gridAlignment, c.gridFrozen=true,
            c.worldviewCommitment=b.worldviewCommitment
        """ : """
        WHERE c.templateParentId=b.id AND (c)-[:INHERITS]->(b)
        """) + """
        RETURN b.deploymentSource AS source, c.gridAlignment AS grid, c.worldviewCommitment AS worldview,
               b.templateLive AS live, c.inheritedInputs AS inputs
        """, Map.of("id", rootContextId, "parent", source.parentId(), "template", source.templateId())).list();
    if (rows.size() != 1) throw new IllegalStateException("The read-only template generation is unavailable.");
    var row = rows.getFirst();
    var base = Utils.Json.parseObject(row.get("source").asString(), TwinDeployment.Source.class);
    if (!base.revision().equals(source.revision()) || !base.supplier().equals(source.supplier())
        || !base.project().equals(source.project()) || !base.geometry().equals(source.geometry())
        || !create && !Objects.equals(base.observer(), source.observer()))
      throw new IllegalStateException("The sandbox does not match its template generation.");
    templateParentId = source.parentId();
    hasInheritedInputs = row.get("inputs").asBoolean(false);
    if (row.get("live").asBoolean(false)) bindParentRevision(templateParentId);
    restoreGrid(configuration, row.get("grid"));
    if (!row.get("worldview").isNull())
      ((org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl) configuration)
          .setWorldviewCommitment(Utils.Json.parseObject(row.get("worldview").asString(),
              org.integratedmodelling.klab.api.knowledge.WorldviewCommitment.class));
  }

  public boolean isPublishedDeployment(String id) {
    return deploymentExists(id, false);
  }

  public boolean isProvisionalDeployment(String id) {
    return deploymentExists(id, true);
  }

  private boolean deploymentExists(String id, boolean pending) {
    try (var session = driver.session(); var transaction = session.beginTransaction()) {
      return transaction.run("""
          MATCH (c:Context {id:$id}) WHERE c.deploymentPending = $pending
            AND (c.templateDeadline IS NULL OR c.templateDeadline > timestamp())
          RETURN c.id
          """, Map.of("id", id, "pending", pending)).hasNext();
    }
  }

  public long countTemplateInstances(String owner) {
    try (var session = driver.session()) {
      return session.executeRead(tx -> tx.run("""
          MATCH (c:Context)
          WHERE c.templateDeadline > timestamp() AND c.user = $owner
          RETURN count(c) AS total
          """, Map.of("owner", owner)).single().get("total").asLong());
    }
  }

  public long nextTemplateDeadline() {
    try (var session = driver.session()) {
      return session.executeRead(tx -> {
        var result = tx.run("""
            MATCH (c:Context) WHERE c.templateDeadline IS NOT NULL
            RETURN c.templateDeadline AS deadline ORDER BY deadline LIMIT 1
            """);
        return result.hasNext() ? result.single().get("deadline").asLong() : Long.MAX_VALUE;
      });
    }
  }

  public List<String> expiredTemplateInstances() {
    try (var session = driver.session()) {
      return session.executeRead(tx -> tx.run("""
          MATCH (c:Context) WHERE c.templateDeadline <= timestamp()
          RETURN c.id AS id ORDER BY c.templateDeadline LIMIT 32
          """).list(row -> row.get("id").asString()));
    }
  }

  public boolean renewTemplateInstance(String id, UserScope user) {
    try (var session = driver.session()) {
      return session.executeWrite(tx -> tx.run("""
          MATCH (c:Context {id:$id, user:$owner})
          WHERE c.templateDeadline > timestamp()
          SET c.templateLastActivity = timestamp(),
            c.templateDeadline = timestamp() + c.deploymentTimeoutMinutes * 60000
          RETURN c.id
          """, Map.of("id", id, "owner", user.getUser().getUsername())).hasNext());
    }
  }

  public record TemplateInstance(String templateId, String owner, Persistence persistence) {}

  public TemplateInstance templateInstance(String id) {
    try (var session = driver.session()) {
      return session.executeRead(tx -> {
        var result = tx.run("""
            MATCH (c:Context {id:$id}) WHERE c.templateId IS NOT NULL
              AND NOT coalesce(c.deploymentPending, false)
              AND (c.templateDeadline IS NULL OR c.templateDeadline > timestamp())
            RETURN c.templateId AS template, c.templateOwner AS owner, c.expiration AS persistence
            """, Map.of("id", id));
        if (!result.hasNext()) return null;
        var row = result.single();
        return new TemplateInstance(row.get("template").asString(), row.get("owner").asString(null),
            Persistence.valueOf(row.get("persistence").asString()));
      });
    }
  }

  public boolean promoteTemplateInstance(String id, String template, String owner) {
    try (var session = driver.session()) {
      return session.executeWrite(tx -> tx.run("""
          MATCH (c:Context {id:$id, templateId:$template, templateOwner:$owner})
          WHERE c.expiration = 'IDLE_TIMEOUT' AND NOT coalesce(c.deploymentPending, false)
            AND c.templateDeadline > timestamp()
          WITH c, c.templateDeadline AS previousDeadline
          SET c.expiration = 'EXPLICIT_ACTION'
          REMOVE c.templateDeadline, c.deploymentTimeoutMinutes
          CREATE (:TwinPromotionEvent {twinId:$id, templateId:$template, actor:$owner,
             previousDeadline:previousDeadline, time:timestamp()})
          RETURN c.id
          """, Map.of("id", id, "template", template, "owner", owner)).hasNext());
    }
  }

  public Set<String> templateOwnersMissing() {
    try (var session = driver.session()) {
      return session.executeRead(tx -> new HashSet<>(tx.run("""
          MATCH (c:Context) WHERE c.templateDeadline IS NOT NULL AND c.templateOwner IS NULL
          RETURN c.id AS id
          """).list(row -> row.get("id").asString())));
    }
  }

  public void restoreTemplateOwners(List<Map<String, String>> owners) {
    if (owners.isEmpty()) return;
    try (var session = driver.session()) {
      session.executeWriteWithoutResult(tx -> tx.run("""
          UNWIND $owners AS entry
          MATCH (c:Context {id:entry.id, templateId:entry.template})
          WHERE c.templateDeadline IS NOT NULL AND c.templateOwner IS NULL
          SET c.templateOwner = entry.owner
          """, Map.of("owners", owners)).consume());
    }
  }

  protected void initializeContext(DigitalTwin.Configuration configuration, UserScope scope,
      ObservationBindingStore.Binding contextBinding) {

    this.rootContextId = configuration.getId();
    this.userScope = scope;
    this.serviceId = scope.getHostServiceId();
    this.klab = getOrCreateAgent("k.LAB", "AI");
    this.user = getOrCreateAgent(scope.getUser().getUsername(), "USER");

    for (int attempt = 0; !initializeContextAttempt(configuration, scope, contextBinding, attempt < 3); attempt++) {
      try {
        Thread.sleep(5L << attempt);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new KlabStorageException("Interrupted while creating a spatial layer");
      }
    }
  }

  private boolean initializeContextAttempt(DigitalTwin.Configuration configuration, UserScope scope,
      ObservationBindingStore.Binding contextBinding, boolean mayRetryLayer) {
    try (var session = driver.session();
        var transaction = session.beginTransaction()) {
      var result =
          transaction.run(
              Queries.FIND_CONTEXT, Map.of(GraphModel.Fields.CONTEXT_ID, configuration.getId()));

      boolean newContext = !result.hasNext();
      if (newContext) bindStatistics(null);
      if (!newContext) {
        lockContext(transaction, configuration.getId());
        var contextNode = result.single().get(0).asNode();
        TwinDeployment.Source deployment = null;
        if ((statistics != null || !contextNode.get("templateParentId").isNull())
            && !contextNode.get("deploymentSource").isNull())
          deployment = Utils.Json.parseObject(
              contextNode.get("deploymentSource").asString(), TwinDeployment.Source.class);
        bindStatistics(deployment);
        if (contextBinding != null) throw new IllegalStateException("Context already exists");
        ((org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl) configuration)
            .setBehaviorUrn(contextNode.get("behaviorUrn").asString(null));
        restoreGrid(configuration, contextNode.get("gridAlignment"));
        if (contextNode.get("templateLive").asBoolean(false)) {
          liveParent = true;
          bindParentRevision(rootContextId);
        }
        if (!contextNode.get("templateParentId").isNull()) {
          inheritTemplate(transaction, configuration, deployment, false);
        }
        var persisted = contextNode.get("worldviewCommitment");
        if (!persisted.isNull()) {
          var commitment =
              Utils.Json.parseObject(
                  persisted.asString(),
                  org.integratedmodelling.klab.api.knowledge.WorldviewCommitment.class);
          if (configuration.getWorldviewCommitment() != null
              && !configuration.getWorldviewCommitment().equals(commitment))
            throw new IllegalStateException("Context worldview commitment differs");
          ((org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl) configuration)
              .setWorldviewCommitment(commitment);
        }
      }
      if (newContext) {

        if (rootContextId.contains(".base-") && isTemplateParent(rootContextId))
          throw new IllegalStateException("A sealed template cannot be opened as a context.");
        // Spatial's dynamic-layer lookup can open another context's R-tree read-only while
        // its writer is replacing nodes. Discard this transaction before retrying. No context
        // rows, bindings or initialization steps have been written yet. Never retry a commit.
        try {
          ensureSpatialLayer(transaction, configuration.getId(), true);
        } catch (RuntimeException failure) {
          String message = failure.getMessage();
          if (!mayRetryLayer || message == null || !message.contains("spatial.addLayer")
              || !message.contains("Index is read only")) throw failure;
          return false;
        }
        long timestamp = System.currentTimeMillis();
        var activityId = nextKey();

        var federation = Klab.INSTANCE.getFederationData(scope.getUser());
        var rights = configuration.getAccessRights();
        if (rights == null) {
          rights = ResourcePrivileges.create(scope);
        }

        var properties = new HashMap<String,Object>();
        properties.put(GraphModel.Fields.CONTEXT_ID,configuration.getId());
        properties.put(GraphModel.Fields.NAME,configuration.getName());
        properties.put(GraphModel.Fields.RIGHTS,rights.toString());
        properties.put(GraphModel.Fields.TIMESTAMP,timestamp);
        properties.put(GraphModel.Fields.FEDERATION,federation == null ? "" : federation.getId());
        properties.put(GraphModel.Fields.DESCRIPTION,Objects.toString(configuration.getDescription(),"No description given"));
        properties.put(GraphModel.Fields.LAST_UPDATE,System.currentTimeMillis());
        properties.put(GraphModel.Fields.USERNAME,scope.getUser().getUsername());
        properties.put(GraphModel.Fields.EXPIRATION_TYPE,configuration.getPersistence().name());
        properties.put(GraphModel.Fields.ACTIVITY_ID,activityId);
        String ownerAccount = null;
        if (scope instanceof org.integratedmodelling.klab.services.scopes.ServiceUserScope owner
            && !owner.getUser().isAnonymous() && Objects.equals(configuration.getOwner(),owner.getUser().getUsername())
            && owner.authenticatedIssuer() != null && !owner.authenticatedIssuer().isBlank()) {
          ownerAccount = Neo4jSourceExport.principal(owner);
        }
        properties.put("ownerAccount",ownerAccount);
        for (var query : Queries.INITIALIZATION_QUERIES) transaction.run(query,properties).consume();
      }

      if (newContext && configuration.getBehaviorUrn() != null) {
        if (contextBinding == null) throw new IllegalStateException("Context behavior has not been admitted");
        ObservationBindingStore.insertContext(transaction, rootContextId, contextBinding);
        ContextEventJournal.declare(transaction, rootContextId, ObservationBindingStore.CONTEXT,
            contextBinding.handlers(), 0);
      }
      if (newContext && configuration instanceof
          org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl implementation
          && implementation.deploymentSource() != null) {
        bindStatistics(implementation.deploymentSource());
        transaction.run("""
            MATCH (c:Context {id:$id})
            SET c.deploymentPending = true, c.deploymentSource = $source,
                c.deploymentTimeoutMinutes = $timeout
            """, Map.of("id", configuration.getId(),
                "source", Utils.Json.asString(implementation.deploymentSource()),
                "timeout", configuration.getTimeoutUnit() == null ? 0
                    : configuration.getTimeoutUnit().toMinutes(configuration.getTimeout()))).consume();
        liveParent = rootContextId.contains(".base-") && implementation.deploymentSource().templateId() == null;
        if (liveParent) bindParentRevision(rootContextId);
        if (implementation.deploymentSource().parentId() != null)
          inheritTemplate(transaction, configuration, implementation.deploymentSource(), true);
      }
      if (newContext && configuration.getSessionFederationId() != null) {
        transaction
            .run(
                "MATCH (c:"
                    + GraphModel.Labels.CONTEXT
                    + " {"
                    + GraphModel.Fields.ID
                    + ": $id}) SET c.sessionFederationId = $federation",
                Map.of(
                    "id",
                    configuration.getId(),
                    "federation",
                    configuration.getSessionFederationId()))
            .consume();
      }
      if (newContext && templateParentId == null && configuration.getGridUrn() != null) {
        var grid =
            configuration.getGridDefinition() == null
                ? org.integratedmodelling.klab.runtime.scale.space.GridAlignmentSupport.resolve(
                    configuration.getGridUrn(), scope)
                : org.integratedmodelling.klab.runtime.scale.space.GridAlignmentSupport.decode(
                    configuration.getGridDefinition());
        transaction
            .run(
                "MATCH (ctx:Context {id:$id}) SET ctx.gridAlignment=$grid",
                Map.of("id", configuration.getId(), "grid", Utils.Json.asString(grid)))
            .consume();
        ((org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl) configuration)
            .setGridAlignment(grid);
      }
      if (!newContext) ensureSpatialLayer(transaction, configuration.getId(), false);
      transaction.commit();
      return true;
    }
  }

  static void restoreGrid(
      DigitalTwin.Configuration configuration, org.neo4j.driver.Value persisted) {
    var grid =
        persisted.isNull()
            ? null
            : Utils.Json.parseObject(
                persisted.asString(),
                org.integratedmodelling.klab.api.digitaltwin.GridAlignment.class);
    if (configuration.getGridUrn() != null
        && (grid == null || !configuration.getGridUrn().equals(grid.definitionUrn())))
      throw new IllegalStateException("Context grid definition differs from persisted instruction");
    ((org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl) configuration)
        .setGridAlignment(grid);
  }

  /** Registration seals configuration even before the observation is committed, across runtimes. */
  public org.integratedmodelling.klab.api.digitaltwin.GridAlignment sealGrid() {
    try (var session = driver.session();
        var tx = session.beginTransaction()) {
      lockContext(tx, rootContextId);
      var value =
          tx.run(
                  "MATCH (ctx:Context {id:$id}) SET ctx.gridFrozen=true RETURN ctx.gridAlignment AS grid",
                  Map.of("id", rootContextId))
              .single()
              .get("grid");
      var grid =
          value.isNull()
              ? null
              : Utils.Json.parseObject(
                  value.asString(),
                  org.integratedmodelling.klab.api.digitaltwin.GridAlignment.class);
      tx.commit();
      return grid;
    }
  }

  /**
   * Freeze one definition before observation registration, under the same Context lock as commits.
   */
  public org.integratedmodelling.klab.api.digitaltwin.GridAlignment installGrid(
      org.integratedmodelling.klab.api.digitaltwin.GridAlignment grid) {
    try (var session = driver.session();
        var tx = session.beginTransaction()) {
      lockContext(tx, rootContextId);
      var node =
          tx.run(Queries.FIND_CONTEXT, Map.of(GraphModel.Fields.CONTEXT_ID, rootContextId))
              .single()
              .get(0)
              .asNode();
      var persisted = node.get("gridAlignment");
      if (!persisted.isNull()) {
        var existing =
            Utils.Json.parseObject(
                persisted.asString(),
                org.integratedmodelling.klab.api.digitaltwin.GridAlignment.class);
        if (!existing.definitionUrn().equals(grid.definitionUrn()))
          throw new IllegalStateException("A digital twin supports only one grid instruction");
        tx.commit();
        return existing;
      }
      if (node.get("gridFrozen").asBoolean(false))
        throw new IllegalStateException("Install a grid before making observations");
      var occupied =
          tx.run(Queries.GRID_OCCUPIED, Map.of("id", rootContextId))
              .single()
              .get("occupied")
              .asBoolean();
      if (occupied) throw new IllegalStateException("Install a grid before making observations");
      tx.run(
              "MATCH (ctx:Context {id:$id}) SET ctx.gridAlignment=$grid",
              Map.of("id", rootContextId, "grid", Utils.Json.asString(grid)))
          .consume();
      tx.commit();
      return grid;
    }
  }

  // WKB layers created by the bundled Neo4j Spatial plugin use Constants.LABEL_LAYER and
  // PROP_LAYER. spatial.layers() opens every layer, including unrelated indexes being written
  // by other contexts. Only inspect the requested layer's registration in this transaction.
  private static boolean hasSpatialLayer(org.neo4j.driver.Transaction tx, String layer) {
    return tx.run("MATCH (l:SpatialLayer {layer:$layer}) RETURN count(l)>0 AS present",
        Map.of("layer", layer)).single().get("present").asBoolean();
  }

  static void ensureSpatialLayer(
      org.neo4j.driver.Transaction transaction, String contextId, boolean newContext) {
    // Existing twins must not silently acquire an empty spatial index.
    // Validate the layer on every reopen, in the same transaction as initialization.
    String layerName = getShapeLayerName(contextId);
    boolean layerExists = hasSpatialLayer(transaction, layerName);
    if (newContext && layerExists) {
      throw new KlabStorageException(
          "Spatial layer already exists for new context "
              + contextId
              + "; refusing to reuse a potentially foreign index");
    }
    if (!layerExists) {
      if (!newContext) {
        throw new KlabStorageException(
            "Missing spatial layer "
                + layerName
                + " for existing context "
                + contextId
                + "; explicit spatial-index recovery is required");
      }
      transaction
          .run(
              ("CALL spatial.addLayer($"
                  + GraphModel.Fields.LAYER_NAME
                  + ", 'WKB', '"
                  + GraphModel.Fields.SHAPE
                  + "')"),
              Map.of(GraphModel.Fields.LAYER_NAME, layerName))
          .consume();
    }
  }

  private org.neo4j.driver.Driver indexedDriver;

  /** Install schema once per database connection owner, including after a Runtime restart. */
  protected final synchronized void ensureRuntimeIndexes(Scope scope) {
    if (driver != null && driver == indexedDriver) return;
    boolean complete = true;
    for (var statement :
        List.of(
            "CREATE CONSTRAINT twin_publication_key IF NOT EXISTS FOR (c:Context) REQUIRE c.publicationKey IS UNIQUE",
            "CREATE INDEX template_instance_deadline IF NOT EXISTS FOR (c:Context) ON (c.templateDeadline)",
            "CREATE INDEX context_id IF NOT EXISTS FOR (c:Context) ON (c.id)",
            "CREATE INDEX klab_spatial_layer_name IF NOT EXISTS FOR (l:SpatialLayer) ON (l.layer)",
            "CREATE INDEX template_instance_owner_deadline IF NOT EXISTS FOR (c:Context) ON (c.user,c.templateDeadline)",
            "CREATE CONSTRAINT template_base_id IF NOT EXISTS FOR (b:TemplateBase) REQUIRE b.id IS UNIQUE",
            "CREATE CONSTRAINT observation_behavior_identity IF NOT EXISTS FOR (b:ObservationBehavior) REQUIRE (b.ownerContextId,b.observationId) IS UNIQUE",
            "CREATE CONSTRAINT context_behavior_identity IF NOT EXISTS FOR (b:ContextBehavior) REQUIRE b.ownerContextId IS UNIQUE",
            "CREATE CONSTRAINT context_event_identity IF NOT EXISTS FOR (e:ContextEvent) REQUIRE (e.ownerContextId,e.eventId) IS UNIQUE",
            "CREATE INDEX context_event_sequence IF NOT EXISTS FOR (e:ContextEvent) ON (e.ownerContextId,e.sequence)",
            "CREATE CONSTRAINT context_alarm_identity IF NOT EXISTS FOR (a:ContextAlarm) REQUIRE (a.ownerContextId,a.eventId) IS UNIQUE",
            "CREATE INDEX context_alarm_due IF NOT EXISTS FOR (a:ContextAlarm) ON (a.ownerContextId,a.due)",
            "CREATE INDEX observation_behavior_context IF NOT EXISTS FOR (b:ObservationBehavior) ON (b.ownerContextId)",
            "CREATE INDEX storage_revision_operation IF NOT EXISTS FOR (r:StorageRevision) ON (r.ownerContextId,r.operation)",
            ("CREATE INDEX observation_id IF NOT EXISTS FOR (n:"
                + GraphModel.Labels.OBSERVATION
                + ") ON (n."
                + GraphModel.Fields.ID
                + ")"),
            ("CREATE INDEX observation_urn IF NOT EXISTS FOR (n:"
                + GraphModel.Labels.OBSERVATION
                + ") ON (n."
                + GraphModel.Fields.URN
                + ")"),
            ("CREATE INDEX observation_semantics IF NOT EXISTS FOR (n:"
                + GraphModel.Labels.OBSERVATION
                + ") ON (n."
                + GraphModel.Fields.SEMANTICS
                + ")"),
            ("CREATE INDEX observation_observable IF NOT EXISTS FOR (n:"
                + GraphModel.Labels.OBSERVATION
                + ") ON (n."
                + GraphModel.Fields.OBSERVABLE
                + ")"),
            ("CREATE INDEX cohort_id IF NOT EXISTS FOR (n:"
                + GraphModel.Labels.COHORT
                + ") ON (n."
                + GraphModel.Fields.ID
                + ")"),
            ("CREATE INDEX cohort_urn IF NOT EXISTS FOR (n:"
                + GraphModel.Labels.COHORT
                + ") ON (n."
                + GraphModel.Fields.URN
                + ")"),
            ("CREATE INDEX cohort_observable IF NOT EXISTS FOR (n:"
                + GraphModel.Labels.COHORT
                + ") ON (n."
                + GraphModel.Fields.OBSERVABLE
                + ")"),
            ("CREATE INDEX activity_id IF NOT EXISTS FOR (n:"
                + GraphModel.Labels.ACTIVITY
                + ") ON (n."
                + GraphModel.Fields.ID
                + ")"),
            ("CREATE INDEX activity_urn IF NOT EXISTS FOR (n:"
                + GraphModel.Labels.ACTIVITY
                + ") ON (n."
                + GraphModel.Fields.URN
                + ")"),
            ("CREATE INDEX data_id IF NOT EXISTS FOR (n:"
                + GraphModel.Labels.DATA
                + ") ON (n."
                + GraphModel.Fields.ID
                + ")"),
            ("CREATE INDEX data_urn IF NOT EXISTS FOR (n:"
                + GraphModel.Labels.DATA
                + ") ON (n."
                + GraphModel.Fields.URN
                + ")"))) {
      if (query(statement, Map.of(), scope) == null) complete = false;
    }
    // A transient failure must leave the next open eligible to retry.
    if (complete) indexedDriver = driver;
  }

  protected Agent getOrCreateAgent(String name, String ai) {
    var result =
        adapt(
            query(
                ("MATCH (a:"
                    + GraphModel.Labels.AGENT
                    + " {"
                    + GraphModel.Fields.NAME
                    + ": $"
                    + GraphModel.Fields.AGENT_NAME
                    + "}) RETURN a"),
                Map.of(GraphModel.Fields.AGENT_NAME, name),
                userScope),
            Agent.class,
            userScope);
    if (!result.isEmpty()) {
      return result.getFirst();
    }

    var agent = new AgentImpl();
    agent.setName(name);
    var id = store(agent, userScope, GraphModel.Fields.TYPE, ai);
    agent.setId(id);
    return agent;
  }

  /** Lock the durable context for the full write transaction, including commit/rollback. */
  static java.util.Set<String> lockContext(org.neo4j.driver.SimpleQueryRunner transaction, String contextId) {
    var result =
        transaction.run(
            "MATCH (ctx:"
                + GraphModel.Labels.CONTEXT
                + " {"
                + GraphModel.Fields.ID
                + ": $contextId}) SET ctx."
                + GraphModel.Fields.ID
                + " = ctx."
                + GraphModel.Fields.ID
                + " RETURN ctx.agentEventTypes AS interests",
            Map.of("contextId", contextId));
    if (!result.hasNext()) {
      throw new KlabStorageException("Context no longer exists: " + contextId);
    }
    var interests = result.single().get("interests");
    return interests.isNull() ? java.util.Set.of() : java.util.Set.copyOf(interests.asList(org.neo4j.driver.Value::asString));
  }

  @Override
  public void deleteContext() {
    deleteContextAtomically(rootContextId);
  }

  @Override
  public void deleteContext(ContextInfo contextScope, ServiceScope serviceScope) {
    deleteContextAtomically(contextScope.getConfiguration().getId());
  }

  /** Refuse disposal before disconnecting a parent's actors. Recheck under the delete lock. */
  public void requireRemovable() {
    if (!liveParent) return;
    try (var session = driver.session(); var tx = session.beginTransaction()) {
      requireParentRemovable(tx, rootContextId);
    }
  }

  private static void requireParentRemovable(org.neo4j.driver.Transaction tx, String id) {
    if (tx.run("""
        MATCH (b:TemplateBase {id:$id}) WHERE NOT coalesce(b.templateRetired,false)
          OR EXISTS { (:Context)-[:INHERITS]->(b) } RETURN b.id
        """, Map.of("id", id)).hasNext())
      throw new KlabStorageException("Withdraw the template and delete all its children before deleting its parent.");
  }

  private void deleteContextAtomically(String contextId) {
    try (var session = driver.session();
        var transaction = session.beginTransaction()) {
      lockContext(transaction, contextId);
      if (contextId.contains(".base-")) requireParentRemovable(transaction, contextId);
      var layerName = getShapeLayerName(contextId);
      // A missing index must prevent reopening, but must not prevent disposal of the assets.
      if (hasSpatialLayer(transaction, layerName)) {
        transaction
            .run(
                "CALL spatial.removeLayer($" + GraphModel.Fields.LAYER_NAME + ")",
                Map.of(GraphModel.Fields.LAYER_NAME, layerName))
            .consume();
      }
      transaction
          .run(Queries.REMOVE_CONTEXT, Map.of(GraphModel.Fields.CONTEXT_ID, contextId))
          .consume();
      transaction.commit();
    }
    if (Objects.equals(contextId, rootContextId)) assetCache.invalidateAll();
  }

  /**
   * @param query
   * @param requiredClass
   * @param <T>
   * @return
   */
  protected <T> List<T> adapt(EagerResult query, Class<T> requiredClass, Scope scope) {

    List<T> ret = new ArrayList<>();
    var records = query.records();
    Observable[] meanings = null;
    if (records.size() > 1) {
      boolean observations = Observation.class.isAssignableFrom(requiredClass);
      if (observations || Cohort.class.isAssignableFrom(requiredClass)) {
        meanings = ObservableRestoration.batch(records, scope, observations, record -> {
          var values = record.values();
          return values.isEmpty() || values.getFirst() == null ? null
              : values.getFirst().get(GraphModel.Fields.OBSERVABLE).asString();
        });
      }
    }
    int row = -1;
    for (var record : records) {
      row++;

      Value node = null;
      Map<String, Object> properties = new HashMap<>();
      if (!record.values().isEmpty()) {
        // must be one field for the node
        node = record.values().getFirst();
      }

      if (node == null) {
        continue;
      }

      var cls = requiredClass;
      if (cls == RuntimeAsset.class) {
        cls = null;
        for (var label : node.asNode().labels()) {
          cls =
              switch (label) {
                case GraphModel.Labels.OBSERVATION -> (Class<T>) Observation.class;
                case GraphModel.Labels.AGENT -> (Class<T>) Agent.class;
                case GraphModel.Labels.PLAN -> (Class<T>) Plan.class;
                case GraphModel.Labels.ACTUATOR -> (Class<T>) Actuator.class;
                case GraphModel.Labels.GEOMETRY -> (Class<T>) Geometry.class;
                case GraphModel.Labels.ACTIVITY -> (Class<T>) Activity.class;
                case GraphModel.Labels.CONTEXT -> (Class<T>) ContextScope.class;
                case GraphModel.Labels.DATAFLOW -> (Class<T>) Dataflow.class;
                case GraphModel.Labels.PROVENANCE -> (Class<T>) Provenance.class;
                case GraphModel.Labels.DATA -> (Class<T>) Storage.Shard.class;
                case GraphModel.Labels.COHORT -> (Class<T>) Cohort.class;
                default -> null;
              };
          if (cls != null) {
            break;
          }
        }
        if (cls == null) {
          continue;
        }
      }

      if (cls == ContextScope.class || cls == RuntimeAsset.ContextAsset.class) {
        ret.add((T) RuntimeAsset.CONTEXT_ASSET);
      } else if (cls == Dataflow.class || cls == RuntimeAsset.DataflowAsset.class) {
        ret.add((T) RuntimeAsset.DATAFLOW_ASSET);
      } else if (cls == Provenance.class || cls == RuntimeAsset.ProvenanceAsset.class) {
        ret.add((T) RuntimeAsset.PROVENANCE_ASSET);
      } else if (Map.class.isAssignableFrom(cls)) {

        ret.add((T) node.asMap(Map.of()));

      } else if (Link.class.isAssignableFrom(cls)) {

        var link = new LinkImpl();
        link.getProperties().putAll(node.asMap());
        ret.add((T) link);

      } else if (Agent.class.isAssignableFrom(cls)) {

        var instance = new AgentImpl();
        instance.setName(node.get(GraphModel.Fields.NAME).asString());
        instance.setId(node.get(GraphModel.Fields.ID).asLong());
        instance.setEmpty(false);

        ret.add((T) instance);

      } else if (Cohort.class.isAssignableFrom(cls)) {

        var instance = new CohortImpl();
        instance.setInherited(inheritedOrigin(node) != null);
        instance.setObservable(meanings == null
            ? scope.getService(Reasoner.class).resolveObservable(node.get(GraphModel.Fields.OBSERVABLE).asString())
            : meanings[row]);
        instance.setUrn(node.get(GraphModel.Fields.URN).asString());
        instance.setId(node.get(GraphModel.Fields.ID).asLong());
        instance.setChildrenCount(node.get(GraphModel.Fields.CHILDREN_COUNT).asInt());
        instance.setParentId(node.get(GraphModel.Fields.PARENT_ID).asLong());
        if (!node.get(GraphModel.Fields.GEOMETRY).isNull()) {
          // TODO remove - this is a backward-compatibility check when the code is still tentative
          instance.setGeometry(
              GeometryRepository.INSTANCE.get(
                  node.get(GraphModel.Fields.GEOMETRY).asString(), Geometry.class));
        }

        ret.add((T) instance);

      } else if (Observation.class.isAssignableFrom(cls)) {

        var instance = meanings == null ? restoreObservationProperties(node, scope)
            : restoreObservationProperties(node, scope, meanings[row], false);

        var gResult =
            query(
                ("MATCH (o:"
                        + GraphModel.Labels.OBSERVATION
                        + ")-[:"
                        + GraphModel.Relationship.HAS_GEOMETRY.name()
                        + "]->(g:"
                        + GraphModel.Labels.GEOMETRY
                        + ") WHERE o."
                        + GraphModel.Fields.ID)
                    + (" = $" + GraphModel.Fields.ID + " RETURN g"),
                Map.of(GraphModel.Fields.ID, node.get(GraphModel.Fields.ID).asLong()),
                scope);

        if (gResult != null && !gResult.records().isEmpty()) {
          instance.setGeometry(adapt(gResult, Geometry.class, scope).getFirst());
        }

        if (instance.getObservable().is(SemanticType.AGENT)) {
          var perceived =
              query(
                  "MATCH (o:Observation {id: $id})-[:PERCEIVES_GEOMETRY]->(g:Geometry) RETURN g",
                  Map.of("id", instance.getId()),
                  scope);
          if (perceived != null && !perceived.records().isEmpty()) {
            instance.setPerceivedGeometry(adapt(perceived, Geometry.class, scope).getFirst());
          }
        }

        ret.add((T) instance);

      } else if (Activity.class.isAssignableFrom(cls)) {
        var instance = new ActivityImpl();
        instance.setStart(node.get(GraphModel.Fields.START).asLong(0));
        instance.setEnd(node.get(GraphModel.Fields.END).asLong(0));
        instance.setObservationUrn(
            node.get(GraphModel.Fields.OBSERVATION_URN).isNull()
                ? null
                : node.get(GraphModel.Fields.OBSERVATION_URN).asString());
        instance.setName(
            node.get(GraphModel.Fields.NAME).isNull()
                ? null
                : node.get(GraphModel.Fields.NAME).asString());
        instance.setServiceName(
            node.get(GraphModel.Fields.SERVICE_NAME).isNull()
                ? null
                : node.get(GraphModel.Fields.SERVICE_NAME).asString());
        instance.setServiceId(
            node.get(GraphModel.Fields.SERVICE_ID).isNull()
                ? null
                : node.get(GraphModel.Fields.SERVICE_ID).asString());
        instance.setServiceType(
            node.get(GraphModel.Fields.SERVICE_TYPE).isNull()
                ? null
                : KlabService.Type.valueOf(node.get(GraphModel.Fields.SERVICE_TYPE).asString()));
        instance.setUrn(
            node.get(GraphModel.Fields.URN).isNull()
                ? null
                : node.get(GraphModel.Fields.URN).asString());
        instance.setDataflow(
            node.get(GraphModel.Fields.DATAFLOW).isNull()
                ? null
                : node.get(GraphModel.Fields.DATAFLOW).asString());
        instance.setType(
            node.get(GraphModel.Fields.TYPE).isNull()
                ? null
                : Activity.Type.valueOf(node.get(GraphModel.Fields.TYPE).asString()));
        instance.setOutcome(
            node.get(GraphModel.Fields.OUTCOME).isNull()
                ? null
                : Activity.Outcome.valueOf(node.get(GraphModel.Fields.OUTCOME).asString()));
        instance.setCredits(node.get(GraphModel.Fields.CREDITS).asLong(0));
        instance.setSize(node.get(GraphModel.Fields.SIZE).asLong(0));
        instance.setSchedulerTime(
            node.get(GraphModel.Fields.SCHEDULER_TIME).isNull()
                ? List.of()
                : node.get(GraphModel.Fields.SCHEDULER_TIME).asList(value -> value.asLong()));
        instance.setStackTrace(
            node.get(GraphModel.Fields.STACK_TRACE).isNull()
                ? null
                : node.get(GraphModel.Fields.STACK_TRACE).asString());
        instance.setTriggeringActivityUrn(
            node.get(GraphModel.Fields.TRIGGERING_ACTIVITY_URN).isNull()
                ? null
                : node.get(GraphModel.Fields.TRIGGERING_ACTIVITY_URN).asString());
        restoreMetadata(node, instance.getMetadata());
        instance.setDescription(
            node.get(GraphModel.Fields.DESCRIPTION).isNull()
                ? "No description"
                : node.get(GraphModel.Fields.DESCRIPTION).asString());
        instance.setId(node.get(GraphModel.Fields.ID).asLong());
        instance.setParentId(node.get(GraphModel.Fields.PARENT_ID).asLong(-1));
        instance.setTransientId(node.get("transientId").asLong(instance.getTransientId()));
        instance.setParentTransientId(node.get("parentTransientId").asLong(0));
        ret.add((T) instance);
      } else if (Actuator.class.isAssignableFrom(cls)) {
        ret.add((T) restoreActuatorProperties(node, scope));
      } else if (Plan.class.isAssignableFrom(cls)) {
        var instance = new PlanImpl();
        instance.setId(node.get(GraphModel.Fields.ID).asLong());
        instance.setName(node.get(GraphModel.Fields.NAME).asString(null));
        instance.setParentId(node.get(GraphModel.Fields.PARENT_ID).asLong(-1));
        restoreMetadata(node, instance.getMetadata());
        ret.add((T) instance);
      } else if (Geometry.class.isAssignableFrom(cls)) {
        // TODO use a cache storing scales
        ret.add(
            (T)
                GeometryRepository.INSTANCE.get(
                    node.get(GraphModel.Fields.DEFINITION).asString(), Geometry.class));
      } else if (Storage.Shard.class.isAssignableFrom(cls)) {

        var shardingStrategy = new Data.ShardingStrategy();
        shardingStrategy.setDataType(
            Storage.Type.valueOf(node.get(GraphModel.Fields.DATA_TYPE).asString()));
        shardingStrategy.setCurve(
            Data.FillCurve.valueOf(node.get(GraphModel.Fields.FILL_CURVE).asString()));
        shardingStrategy.setSuggestedSplits(node.get(GraphModel.Fields.SUGGESTED_SPLITS).asInt());
        shardingStrategy.setMaxBufferSize(node.get(GraphModel.Fields.MAX_BUFFER_SIZE).asLong());
        shardingStrategy.setMinSplitSize(node.get(GraphModel.Fields.MIN_SPLIT_SIZE).asLong());

        var instance = new ShardImpl();
        instance.templateOrigin(inheritedOrigin(node));
        instance.setUrn(node.get(GraphModel.Fields.URN).asString());
        instance.setId(node.get(GraphModel.Fields.ID).asLong());
        instance.setShardCount(node.get(GraphModel.Fields.SHARD_COUNT).asInt());
        instance.setStorageRevision(node.get("storageRevision").asString(null));
        if (!node.get("keyDictionaryHash").isNull())
          instance.setKeyDictionaryHash(node.get("keyDictionaryHash").asString());
        if (!node.get("categoryHistogram").isNull())
          instance.setCategoryHistogram(
              Utils.Json.parseObject(
                  node.get("categoryHistogram").asString(),
                  org.integratedmodelling.klab.api.data.mediation.classification.KeyedData
                      .CategoryHistogram.class));
        instance.setNativeType(
            Storage.Type.valueOf(node.get(GraphModel.Fields.NATIVE_TYPE).asString()));
        instance.setTimestamp(node.get(GraphModel.Fields.TIMESTAMP).asLong());
        instance.setShardIndex(node.get(GraphModel.Fields.SHARD_INDEX).asInt());
        instance.setPersistence(
            Persistence.valueOf(node.get(GraphModel.Fields.PERSISTENCE).asString()));
        if (!node.get(GraphModel.Fields.HISTOGRAM).isNull()) {
          instance.setHistogram(
              Utils.Json.parseObject(
                  node.get(GraphModel.Fields.HISTOGRAM).asString(), HistogramImpl.class));
        }
        instance.setShardingStrategy(shardingStrategy);

        var gResult =
            query(
                ("MATCH (o:"
                        + GraphModel.Labels.DATA
                        + ")-[:"
                        + GraphModel.Relationship.HAS_GEOMETRY.name()
                        + "]->(g:"
                        + GraphModel.Labels.GEOMETRY
                        + ") WHERE o."
                        + GraphModel.Fields.URN)
                    + (" = $" + GraphModel.Fields.URN + " RETURN g"),
                Map.of(GraphModel.Fields.URN, node.get(GraphModel.Fields.URN).asString()),
                scope);

        if (gResult != null && !gResult.records().isEmpty()) {
          instance.setGeometry(adapt(gResult, Geometry.class, scope).getFirst());
        }

        ret.add((T) instance);
      }
    }
    return ret;
  }

  @SuppressWarnings("unchecked")
  static void restoreObservationAnnotations(Value node, ObservationImpl observation) {
    if (!node.get(GraphModel.Fields.ANNOTATIONS_JSON).isNull()) {
      observation.setAnnotations(
          node.get(GraphModel.Fields.ANNOTATIONS_JSON)
              .asList(
                  value ->
                      Utils.Json.parseObject(
                          value.asString(),
                          org.integratedmodelling.klab.api.lang.Annotation.class)));
    }
    if (!node.get(GraphModel.Fields.ANNOTATION_PRIORITIES).isNull()) {
      Map<String, Integer> priorities = new HashMap<>();
      Utils.Json.parseObject(
              node.get(GraphModel.Fields.ANNOTATION_PRIORITIES).asString(), Map.class)
          .forEach((key, value) -> priorities.put(key.toString(), ((Number) value).intValue()));
      observation.setAnnotationPriorities(priorities);
    }
  }

  private org.integratedmodelling.klab.api.knowledge.Observable restoreObservable(String urn, Scope scope) {
    var prefix = org.integratedmodelling.common.services.client.engine.TableObservation.PREFIX;
    return urn.startsWith(prefix)
        ? org.integratedmodelling.common.services.client.engine.TableObservation.observable(urn.substring(prefix.length()))
        : scope.getService(Reasoner.class).resolveObservable(urn);
  }

  @SuppressWarnings("unchecked")
  /** Ownership is relative to the reader. A parent's own view must remain writable. */
  private String inheritedOrigin(Value node) {
    if (templateParentId != null && templateParentId.equals(node.get("ownerContextId").asString(null)))
      return templateParentId;
    return node.get("templateOrigin").asString(null); // Legacy frozen bases.
  }

  @SuppressWarnings("unchecked")
  ActuatorImpl restoreActuatorProperties(Value node, Scope scope) {
    return restoreActuatorProperties(node, scope, null);
  }

  ActuatorImpl restoreActuatorProperties(Value node, Scope scope,
      Map<String, org.integratedmodelling.klab.api.knowledge.Observable> exportMeanings) {
    var instance =
        node.get("operationPlan").isNull()
            ? new ActuatorImpl()
            : (ActuatorImpl)
                Utils.Json.parseObject(node.get("operationPlan").asString(), Actuator.class);
    if (!node.get(GraphModel.Fields.OPERATION_OBSERVABLE).isNull()) {
      var source = node.get(GraphModel.Fields.OPERATION_OBSERVABLE).asString();
      instance.setOperationObservable(exportMeanings == null ? restoreObservable(source, scope)
          : exportMeanings.computeIfAbsent(source, key -> restoreObservable(key, scope)));
    }
    instance.setId(node.get(GraphModel.Fields.ID).asLong());
    instance.setParentId(node.get(GraphModel.Fields.PARENT_ID).asLong(-1));
    instance.setName(node.get(GraphModel.Fields.NAME).asString(null));
    instance.setStrategyUrn(node.get(GraphModel.Fields.STRATEGY).asString(null));
    instance.setChildrenCount(node.get(GraphModel.Fields.CHILDREN_COUNT).asInt(0));
    if (!node.get(GraphModel.Fields.TYPE).isNull()) {
      instance.setType(
          org.integratedmodelling.klab.api.knowledge.Artifact.Type.valueOf(
              node.get(GraphModel.Fields.TYPE).asString()));
    }
    if (!node.get(GraphModel.Fields.ACTUATOR_TYPE).isNull()) {
      instance.setActuatorType(
          Actuator.Type.valueOf(node.get(GraphModel.Fields.ACTUATOR_TYPE).asString()));
    }
    if (!node.get(GraphModel.Fields.COVERAGE).isNull()) {
      instance.setCoverage(Geometry.create(node.get(GraphModel.Fields.COVERAGE).asString()));
    }
    if (!node.get(GraphModel.Fields.RESOLVED_GEOMETRY).isNull()) {
      instance.setResolvedGeometry(
          Geometry.create(node.get(GraphModel.Fields.RESOLVED_GEOMETRY).asString()));
    }
    instance.setResolvedCoverage(node.get(GraphModel.Fields.RESOLVED_COVERAGE).asDouble(0));
    // Legacy textual computations are not a lossless executable representation. Leave them
    // unavailable rather than fabricating runnable calls from incomplete historical nodes.
    if (node.get(GraphModel.Fields.ACTUATOR_SCHEMA_VERSION).asInt(0) == 1) {
      if (!node.get(GraphModel.Fields.EXECUTION_ROLE).isNull()) {
        instance.setExecutionRole(
            Actuator.ExecutionRole.valueOf(
                node.get(GraphModel.Fields.EXECUTION_ROLE).asString()));
      }
      if (!node.get(GraphModel.Fields.OCCURRENCE_SCHEDULES_JSON).isNull()) {
        for (var json :
            node.get(GraphModel.Fields.OCCURRENCE_SCHEDULES_JSON)
                .asList(value -> value.asString())) {
          var entry =
              Utils.Json.parseObject(
                  json,
                  org.integratedmodelling.klab.api.digitaltwin.OccurrenceSchedule.Computation
                      .class);
          instance.getOccurrenceSchedules().put(entry.index(), entry.schedule());
        }
      }
      if (!node.get(GraphModel.Fields.DATA_JSON).isNull()) {
        instance.setData(
            Utils.Json.parseObject(
                node.get(GraphModel.Fields.DATA_JSON).asString(), Parameters.class));
      }
      instance.setComputation(
          node.get(GraphModel.Fields.COMPUTATION_JSON)
              .asList(
                  value ->
                      Utils.Json.parseObject(
                          value.asString(),
                          org.integratedmodelling.klab.api.lang.ServiceCall.class)));
      if (!node.get(GraphModel.Fields.ANNOTATIONS_JSON).isNull()) {
        instance.setAnnotations(
            node.get(GraphModel.Fields.ANNOTATIONS_JSON)
                .asList(
                    value ->
                        Utils.Json.parseObject(
                            value.asString(),
                            org.integratedmodelling.klab.api.lang.Annotation.class)));
      }
      if (!node.get(GraphModel.Fields.SHARDING_STRATEGY_JSON).isNull()) {
        instance.setShardingStrategy(
            Utils.Json.parseObject(
                node.get(GraphModel.Fields.SHARDING_STRATEGY_JSON).asString(),
                Data.ShardingStrategy.class));
      }
    }
    return instance;
  }

  /** One materialized committed view. Never combine this with an in-progress transaction. */
  public ReconstructionSnapshot reconstructionSnapshot(ContextScope scope) {
    if (rootContextId == null || scope == null || !rootContextId.equals(scope.getId())
        || scope.getDigitalTwin() == null || scope.getDigitalTwin().getKnowledgeGraph() != this)
      throw new SecurityException("An authorized scope for this graph is required");
    if (scope.getCurrentTransaction() != null)
      throw new IllegalStateException("snapshot_incomplete: export outside the active transaction");
    if (templateParentId != null)
      throw new IllegalStateException("unsupported_document_field: inherited observations");
    return ReconstructionSnapshot.read(this, scope);
  }

  private ObservationImpl restoreObservationProperties(Value node, Scope scope) {
    return restoreObservationProperties(node, scope, null);
  }

  ObservationImpl restoreObservationProperties(Value node, Scope scope,
      Map<String, org.integratedmodelling.klab.api.knowledge.Observable> exportMeanings) {
    var source = node.get(GraphModel.Fields.OBSERVABLE).asString();
    var meaning = exportMeanings == null ? restoreObservable(source, scope)
        : exportMeanings.computeIfAbsent(source, key -> restoreObservable(key, scope));
    return restoreObservationProperties(node, scope, meaning, exportMeanings != null);
  }

  private ObservationImpl restoreObservationProperties(
      Value node, Scope scope, Observable meaning, boolean exporting) {
    var instance = new ObservationImpl();
    instance.setInherited(inheritedOrigin(node) != null);
    if (instance.isInherited())
      instance.inheritedInputRevision(node.get("inputRevision").asLong(0));

    instance.setName(node.get(GraphModel.Fields.NAME).asString());
    instance.setObservable(meaning);
    instance.setUrn(node.get(GraphModel.Fields.URN).asString());
    instance.setId(node.get(GraphModel.Fields.ID).asLong());
    instance.setChildrenCount(node.get(GraphModel.Fields.CHILDREN_COUNT).asInt());
    instance.setParentId(node.get(GraphModel.Fields.PARENT_ID).asLong());
    instance.setEventTimestamps(
        node.get(GraphModel.Fields.EVENT_TIMESTAMPS).asList(value -> value.asLong()));
    instance.setStorageRevision(node.get("storageRevision").asString(null));
    instance.setSubstantialQuality(node.get(GraphModel.Fields.SUBSTANTIAL).asBoolean(false));
    // Older records contain no resolution receipt. Missing evidence remains unknown (zero).
    instance.setResolvedCoverage(node.get(GraphModel.Fields.RESOLVED_COVERAGE).asDouble(0));
    restoreObservationMetadata(node, instance);
    restoreObservationAnnotations(node, instance);
    // Export has no use for computed histograms, local storage state or service coordinates.
    if (exporting) return instance;
    if (!node.get(GraphModel.Fields.HISTOGRAMS).isNull()) {
      instance.setHistograms(
          Utils.Data.deserializeHistogramMap(node.get(GraphModel.Fields.HISTOGRAMS).asString()));
    } else if (!node.get(GraphModel.Fields.HISTOGRAM).isNull()) {
      // Legacy observations stored one aggregate histogram. Its temporal distribution cannot
      // be recovered, so retain it under the initialization timestamp until the observation is
      // contextualized again and a true slice map replaces it.
      instance.setHistograms(
          Map.of(
              0L,
              Utils.Json.parseObject(
                  node.get(GraphModel.Fields.HISTOGRAM).asString(), HistogramImpl.class)));
    }
    //        var instanceUrn = node.get(GraphModel.Fields.URN).asString();
    //        if (instanceUrn != null) {
    //          instance.getMetadata().put(Metadata.IM_FEATURE_URN, instanceUrn);
    //        }
    var cData = new ObservationImpl.ContextualizationDataImpl();
    var service = scope.getService(RuntimeService.class);
    cData.setServiceUrl(service.getUrl());
    cData.setServiceId(serviceId);
    cData.setAdapterId(
        node.get(GraphModel.Fields.ADAPTER_ID).isNull()
            ? null
            : node.get(GraphModel.Fields.ADAPTER_ID).asString());
    if (!node.get(GraphModel.Fields.ADAPTER_PARAMETERS).isNull()) {
      var params =
          Utils.Json.parseObject(
              node.get(GraphModel.Fields.ADAPTER_PARAMETERS).asString(), Parameters.class);
      cData.getParameters().putAll(params);
    }

    // sharding strategy, if any.
    if (!node.get(GraphModel.Fields.FILL_CURVE).isNull()) {
      var shardingStrategy = new Data.ShardingStrategy();
      shardingStrategy.setDataType(
          Storage.Type.valueOf(node.get(GraphModel.Fields.DATA_TYPE).asString()));
      shardingStrategy.setCurve(
          Data.FillCurve.valueOf(node.get(GraphModel.Fields.FILL_CURVE).asString()));
      shardingStrategy.setSuggestedSplits(node.get(GraphModel.Fields.SUGGESTED_SPLITS).asInt());
      shardingStrategy.setMaxBufferSize(node.get(GraphModel.Fields.MAX_BUFFER_SIZE).asLong());
      shardingStrategy.setMinSplitSize(node.get(GraphModel.Fields.MIN_SPLIT_SIZE).asLong());
      cData.setNativeShardingStrategy(shardingStrategy);
    }

    instance.setContextualizationData(cData);

    return instance;
  }

  @Override
  public Observation materializeClassificationMember(
      ClassificationMemberSnapshot snapshot, ContextScope scope) {
    if (snapshot.properties().isEmpty())
      throw new KlabStorageException("Missing full captured observation properties");
    if (Boolean.FALSE.equals(snapshot.properties().get(CURRENT_PROPERTY)))
      throw new KlabStorageException(
          "Captured observation is inoperative; use explicit immutable history");
    var instance =
        restoreObservationProperties(
            org.neo4j.driver.Values.value(snapshot.nativeProperties()), scope);
    instance.setGeometry(Geometry.create(snapshot.geometry()));
    if (snapshot.perceivedGeometry() != null)
      instance.setPerceivedGeometry(Geometry.create(snapshot.perceivedGeometry()));
    return instance;
  }

  @Override
  public Observation materializeConsequenceObservation(
      ConsequenceAssetSnapshot snapshot, ContextScope scope) {
    requireCapturedObservation(snapshot);
    return materializeCaptured(snapshot, scope, null, 0);
  }

  /** Decode only the captured payload. Keep native identity and support checks per asset. */
  public List<Observation> materializeConsequenceObservations(
      List<ConsequenceAssetSnapshot> snapshots, ContextScope scope) {
    for (var snapshot : snapshots) requireCapturedObservation(snapshot);
    var meanings = ObservableRestoration.batch(snapshots, scope, true,
        snapshot -> (String) snapshot.properties().get(GraphModel.Fields.OBSERVABLE));
    var observations = new ArrayList<Observation>(snapshots.size());
    for (var snapshot : snapshots)
      observations.add(materializeCaptured(snapshot, scope, meanings, observations.size()));
    return observations;
  }

  private static void requireCapturedObservation(ConsequenceAssetSnapshot snapshot) {
    if (Boolean.FALSE.equals(snapshot.properties().get(CURRENT_PROPERTY)))
      throw new KlabStorageException(
          "Captured observation is inoperative; use explicit immutable history");
    if (!snapshot.labels().contains(GraphModel.Labels.OBSERVATION)
        || !(snapshot.properties().get(GraphModel.Fields.ID) instanceof Number id)
        || !(snapshot.properties().get(GraphModel.Fields.OBSERVABLE) instanceof String)
        || id.longValue() != snapshot.id())
      throw new KlabStorageException(
          "Consequence observation snapshot has an invalid identity/type");
  }

  private Observation materializeCaptured(
      ConsequenceAssetSnapshot snapshot, ContextScope scope, Observable[] meanings, int row) {
    var node = org.neo4j.driver.Values.value(snapshot.nativeProperties());
    var instance = meanings == null ? restoreObservationProperties(node, scope)
        : restoreObservationProperties(node, scope, meanings[row], false);
    instance.setGeometry(Geometry.create(snapshot.geometry()));
    if (snapshot.perceivedGeometry() != null)
      instance.setPerceivedGeometry(Geometry.create(snapshot.perceivedGeometry()));
    return instance;
  }

  private void restoreObservationMetadata(Value node, ObservationImpl observation) {
    restoreMetadata(node, observation.getMetadata());
    // Compatibility with observations stored before metadata received its own serialized field.
    node.asMap()
        .forEach(
            (key, value) -> {
              if (!OBSERVATION_PROPERTIES.contains(key)) {
                observation.getMetadata().putIfAbsent(key, value);
              }
            });
  }

  @SuppressWarnings("unchecked")
  private void restoreMetadata(Value node, Metadata metadataTarget) {
    if (!node.get(GraphModel.Fields.METADATA).isNull()) {
      var metadata =
          Utils.Json.parseObject(node.get(GraphModel.Fields.METADATA).asString(), Map.class);
      if (metadata != null) {
        metadataTarget.putAll(metadata);
      }
    }
  }

  @Override
  public Agent user() {
    return this.user;
  }

  @Override
  public Agent klab() {
    return this.klab;
  }

  public Geometry getAssetGeometry(RuntimeAsset asset, ContextScope scope) {

    if (asset instanceof Observation observation) {
      if (observation.getGeometry() != null) {
        return observation.getGeometry();
      }
      var result =
          query(
              ("MATCH (o:"
                  + GraphModel.Labels.OBSERVATION
                  + " {"
                  + GraphModel.Fields.ID
                  + ": $"
                  + GraphModel.Fields.ID
                  + "})-[:"
                  + GraphModel.Relationship.HAS_GEOMETRY.name()
                  + "]->(g:"
                  + GraphModel.Labels.GEOMETRY
                  + ") RETURN g"),
              Map.of(GraphModel.Fields.ID, observation.getId()),
              scope);
      if (result != null && !result.records().isEmpty()) {
        var geometries = adapt(result, Geometry.class, scope);
        return geometries.isEmpty() ? Geometry.EMPTY : geometries.getFirst();
      }
    } else if (asset instanceof Cohort cohort) {
      var space = getCohortSpatialExtent(asset.getId(), scope);
      var stored =
          cohort.getGeometry() == null || cohort.getGeometry().isUniversal()
              ? null
              : GeometryRepository.INSTANCE.scale(cohort.getGeometry());
      List<Extent<?>> extents =
          stored == null ? new ArrayList<>() : new ArrayList<>(stored.getExtents());
      extents.removeIf(
          extent ->
              (extent.getType() == Geometry.Dimension.Type.SPACE && space != null)
                  || (extent.getType() == Geometry.Dimension.Type.TIME
                      && !SemanticType.isOccurrentSubstantial(
                          cohort.getObservable().getSemantics().getType())));
      if (space != null) {
        extents.add(space);
      }
      return extents.isEmpty() ? Geometry.EMPTY : Scale.create(extents).as(Geometry.class);
    }
    return null;
  }

  private Space getCohortSpatialExtent(long cohortId, ContextScope scope) {
    var convexHull = getCohortMembersConvexHull(cohortId, scope);
    if (convexHull != null) {
      return ShapeImpl.create(convexHull, Projection.getLatLon());
    }
    return null;
  }

  /**
   * Return the convex hull of all indexed shapes for observations linked to the cohort by
   * HAS_MEMBER.
   *
   * <p>The spatial index is used to enumerate shape-bearing observation nodes from the current
   * context layer, then the graph pattern restricts the result to members of the requested cohort.
   *
   * @param cohort the cohort whose member observations are used
   * @param scope the current context scope
   * @return a JTS geometry in lat/lon coordinates, or null if the cohort has no indexed member
   *     shape
   */
  public org.locationtech.jts.geom.Geometry getCohortMembersConvexHull(
      Cohort cohort, ContextScope scope) {
    return cohort == null ? null : getCohortMembersConvexHull(cohort.getId(), scope);
  }

  /**
   * Return the convex hull of all indexed shapes for observations linked to the cohort by
   * HAS_MEMBER.
   *
   * @param cohortId the stored cohort node id
   * @param scope the current context scope
   * @return a JTS geometry in lat/lon coordinates, or null if the cohort has no indexed member
   *     shape
   */
  public org.locationtech.jts.geom.Geometry getCohortMembersConvexHull(
      long cohortId, ContextScope scope) {
    if (cohortId == Observation.UNASSIGNED_ID) {
      return null;
    }

    var result =
        query(
            """
            CALL spatial.bbox($%s, $%s, $%s) YIELD node
            MATCH (:%s {%s: $%s})-[:%s]->(node:%s)
            WHERE node.%s IS NOT NULL
            RETURN node.%s AS %s
            """
                .formatted(
                    GraphModel.Fields.LAYER_NAME,
                    GraphModel.Fields.LOWER_LEFT,
                    GraphModel.Fields.UPPER_RIGHT,
                    GraphModel.Labels.COHORT,
                    GraphModel.Fields.ID,
                    GraphModel.Fields.COHORT_ID,
                    GraphModel.Relationship.HAS_MEMBER.name(),
                    GraphModel.Labels.OBSERVATION,
                    GraphModel.Fields.SHAPE,
                    GraphModel.Fields.SHAPE,
                    GraphModel.Fields.SHAPE),
            Map.of(
                GraphModel.Fields.LAYER_NAME,
                getShapeLayerName(),
                GraphModel.Fields.COHORT_ID,
                cohortId,
                GraphModel.Fields.LOWER_LEFT,
                Map.of(GraphModel.Fields.LONGITUDE, -180.0, GraphModel.Fields.LATITUDE, -90.0),
                GraphModel.Fields.UPPER_RIGHT,
                Map.of(GraphModel.Fields.LONGITUDE, 180.0, GraphModel.Fields.LATITUDE, 90.0)),
            scope);

    if (result == null || result.records().isEmpty()) {
      return null;
    }

    var reader = new WKBReader();
    List<org.locationtech.jts.geom.Geometry> shapes = new ArrayList<>();
    for (var record : result.records()) {
      var shape = readShape(reader, record.get(GraphModel.Fields.SHAPE), scope);
      if (shape != null && !shape.isEmpty()) {
        shapes.add(shape);
      }
    }

    if (shapes.isEmpty()) {
      return null;
    }

    var geometryFactory = shapes.getFirst().getFactory();
    var collection =
        geometryFactory.createGeometryCollection(
            shapes.toArray(new org.locationtech.jts.geom.Geometry[0]));
    return collection.convexHull();
  }

  private org.locationtech.jts.geom.Geometry readShape(WKBReader reader, Value shape, Scope scope) {
    if (shape == null || shape.isNull()) {
      return null;
    }
    try {
      return reader.read(shape.asByteArray());
    } catch (ParseException | IllegalArgumentException e) {
      if (scope != null) {
        scope.error("Cannot parse indexed observation shape", e);
      } else {
        Logging.INSTANCE.error(e);
      }
      return null;
    }
  }

  @Override
  public List<ContextInfo> getExistingContexts(UserScope scope) {

    var ret = new ArrayList<ContextInfo>();
    var effectiveScope = scope == null ? userScope : scope;
    var runtime = effectiveScope == null ? null : effectiveScope.getService(RuntimeService.class);
    var result =
        query(
            "MATCH (c:Context) WHERE $user IS NULL OR c.user=$user "
                + "RETURN c.id AS id,c.name AS name,c.user AS user,c.description AS description,"
                + "c.lastUpdate AS lastUpdate,c.expiration AS expiration,c.created AS startTime,"
                + "c.worldviewCommitment AS worldviewCommitment,c.gridAlignment AS gridAlignment,c.behaviorUrn AS behaviorUrn",
            java.util.Collections.singletonMap(
                "user", scope == null ? null : scope.getUser().getUsername()),
            scope);

    for (var record : result.records()) {
      ContextInfo info = new ContextInfo();
      info.setCreationTime(record.get(GraphModel.Fields.START_TIME).asLong(0));
      info.setIdleTimeMs(
          System.currentTimeMillis()
              - record.get(GraphModel.Fields.LAST_UPDATE).asLong(System.currentTimeMillis()));
      info.setConfiguration(
          DigitalTwin.Configuration.builder()
              .url(
                  runtime == null
                      ? null
                      : Utils.URLs.newURL(
                          runtime.getUrl()
                              + ServicesAPI.RUNTIME.DIGITAL_TWIN.replace(
                                  "{id}", record.get(GraphModel.Fields.ID).asString())))
              .worldviewCommitment(
                  record.get("worldviewCommitment").isNull()
                      ? null
                      : Utils.Json.parseObject(
                          record.get("worldviewCommitment").asString(),
                          org.integratedmodelling.klab.api.knowledge.WorldviewCommitment.class))
              .gridAlignment(
                  record.get("gridAlignment").isNull()
                      ? null
                      : Utils.Json.parseObject(
                          record.get("gridAlignment").asString(),
                          org.integratedmodelling.klab.api.digitaltwin.GridAlignment.class))
              .behaviorUrn(record.get("behaviorUrn").asString(null))
              .id(record.get(GraphModel.Fields.ID).asString())
              .name(record.get(GraphModel.Fields.NAME).asString())
              .serviceId(serviceId)
              .owner(record.get(GraphModel.Fields.USER).asString())
              .description(record.get(GraphModel.Fields.DESCRIPTION).asString())
              .serverUrl(runtime == null ? null : runtime.getUrl())
              .persistence(Persistence.valueOf(record.get(GraphModel.Fields.EXPIRATION).asString()))
              .timeout(
                  runtime == null
                      ? 0
                      : runtime.settings().get(Setting.DIGITAL_TWIN_TIMEOUT_MINUTES, Integer.class),
                  TimeUnit.MINUTES)
              .build());
      if (effectiveScope != null) info.getConfiguration().validate(effectiveScope);

      // TODO something is probably missing

      // TODO the rest
      ret.add(info);
    }
    return ret;
  }

  @Override
  public void clear() {
    if (rootContextId == null) {
      driver.executableQuery("MATCH (n) WHERE NOT (n:RuntimeAssetSequence OR n:UsageProducer OR n:UsageReceipt) DETACH DELETE n").execute();
      assetCache.invalidateAll();
    } else {
      deleteContextAtomically(rootContextId);
    }
  }

  private RuntimeAsset retrieveFromGraph(
      Object key, Class<? extends RuntimeAsset> assetClass, Scope scope) {
    var field = key instanceof String ? GraphModel.Fields.URN : GraphModel.Fields.ID;
    var label = assetClass == RuntimeAsset.class ? "" : ":" + getLabel(assetClass);
    var parameters = new HashMap<String, Object>();
    parameters.put(GraphModel.Fields.KEY, key);
    var ownership = readableAssetFilter("n", parameters);
    var result =
        query(
            "MATCH (n" + label + " {" + field + ":$" + GraphModel.Fields.KEY + "})"
                + " WHERE (NOT n:Observation OR coalesce(n.klabCurrent,true))"
                + ownership + " RETURN n",
            parameters,
            scope);
    if (result == null) throw new KlabStorageException("Knowledge graph lookup failed");
    var adapted = adapt(result, assetClass, scope);
    if (adapted.size() > 1) {
      throw new KlabStorageException("Ambiguous knowledge graph identity: " + key);
    }
    return adapted.isEmpty() ? null : adapted.getFirst();
  }

  private String readableAssetFilter(String alias, Map<String, Object> parameters) {
    var owned = ownedAssetFilter(alias, parameters);
    if (templateParentId == null) return owned;
    parameters.put("parent", templateParentId);
    return " AND coalesce(" + alias + ".ownerContextId," + alias
        + ".`im:context-id`, $assetOwnerContext) IN [$assetOwnerContext,$parent]";
  }

  private String ownedAssetFilter(String alias, Map<String, Object> parameters) {
    if (rootContextId == null) return "";
    parameters.put("assetOwnerContext", rootContextId);
    return " AND coalesce(" + alias + ".ownerContextId, " + alias
        + ".`im:context-id`, $assetOwnerContext) = $assetOwnerContext";
  }

  private static String writableObservationFilter() {
    return "WHERE n.templateOrigin IS NULL AND coalesce(n.ownerContextId,n.`im:context-id`,$ctx)=$ctx";
  }

  private String readableObservation() {
    var owned = "coalesce(n.ownerContextId,n.`im:context-id`,$context)=$context AND "
        + "(coalesce(n.ownerContextId,n.`im:context-id`)=$context OR EXISTS{MATCH(ctx)-[:HAS_CHILD|HAS_MEMBER*1..]->(n)})";
    return templateParentId == null ? owned : "((" + owned
        + ") OR coalesce(n.ownerContextId,n.`im:context-id`)=ctx.templateParentId)";
  }

  @Override
  public boolean isObservationCurrent(Observation observation, ContextScope scope) {
    if (observation == null || scope == null || !Objects.equals(rootContextId, scope.getId()))
      return false;
    if (scope.getCurrentTransaction()
            instanceof
            org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl
                    .TransactionImpl
                transaction
        && scope.getDigitalTwin() != null
        && scope.getDigitalTwin().getKnowledgeGraph() == this) {
      var pending = transaction.currentStatusFor(observation);
      if (pending.isPresent()) return pending.get();
    }
    if (observation.getId() <= 0)
      return false; // No proof of an owned transient birth; not a blanket negative-ID ban.
    var rows =
        query(
            "MATCH(ctx:Context{id:$context}),(n:Observation{id:$id}) WHERE coalesce(n.klabCurrent,true)=true AND "
                + readableObservation() + " RETURN n.id AS id",
            Map.of("context", rootContextId, "id", observation.getId()),
            scope);
    if (rows == null) throw new KlabStorageException("Current observation status is unavailable");
    if (rows.records().size() > 1)
      throw new KlabStorageException("Ambiguous current observation identity");
    return rows.records().size() == 1;
  }

  /** Batch status exclusively for a committed read in the owning twin. */
  public Set<Long> currentObservationIds(Collection<Long> ids, ContextScope scope) {
    if (scope.getCurrentTransaction() != null || !Objects.equals(rootContextId, scope.getId()))
      throw new IllegalArgumentException("Expected a committed observation status read in the owning twin");
    if (ids.isEmpty()) return Set.of();
    var rows = query("""
        MATCH (ctx:Context{id:$context})
        UNWIND $ids AS id
        MATCH (n:Observation{id:id})
        WHERE coalesce(n.klabCurrent,true) AND NOT coalesce(n.`klab.event.pending`,false)
          AND %s
        RETURN n.id AS id
        """.formatted(readableObservation()), Map.of("context", rootContextId, "ids", List.copyOf(ids)), scope);
    if (rows == null) throw new KlabStorageException("Current observation status is unavailable");
    var result = new HashSet<Long>();
    for (var row : rows.records())
      if (!result.add(row.get("id").asLong()))
        throw new KlabStorageException("Ambiguous current observation identity");
    return result;
  }

  @Override
  public List<ObservationCessation> getObservationHistory(long id, ContextScope scope) {
    if (id <= 0 || scope == null || !Objects.equals(rootContextId, scope.getId()))
      throw new KlabStorageException("History requires its owning durable context");
    var result =
        query(
            "MATCH(ctx:Context{id:$context}),(n:Observation{id:$id}) WHERE "
                + readableObservation() + " RETURN coalesce(n.klabCessationHistory,[]) AS history",
            Map.of("id", id, "context", rootContextId),
            scope);
    if (result.records().isEmpty()) return List.of();
    if (result.records().size() != 1) throw new KlabStorageException("Ambiguous history identity");
    return result
        .records()
        .getFirst()
        .get("history")
        .asList(v -> Utils.Json.parseObject(v.asString(), ObservationCessation.class));
  }

  @Override
  protected <T extends RuntimeAsset> T retrieve(Object key, Class<T> assetClass, Scope scope) {
    return retrieve(key, assetClass, scope, true);
  }

  /** Scheduler dependencies need only the cohort identity and observable. The query or
   * membership receipt supplies support, so computing a spatial hull here is unnecessary. */
  public Cohort cohortHeader(long id, ContextScope scope) {
    return retrieve(id, Cohort.class, scope, false);
  }

  private <T extends RuntimeAsset> T retrieve(
      Object key, Class<T> assetClass, Scope scope, boolean computeCohortExtent) {

    long revision = getSemanticRevision();
    if (cachedSemanticRevision != revision) {
      assetCache.invalidateAll();
      cachedSemanticRevision = revision;
    }
    if (scope instanceof ContextScope context
        && rootContextId != null && !rootContextId.equals(context.getId())) return null;
    if (!(key instanceof Long id)) return assetClass.cast(retrieveFromGraph(key, assetClass, scope));

    RuntimeAsset asset;
    try {
      asset = assetCache.get(id, () -> retrieveFromGraph(id, assetClass, scope));
    } catch (InvalidCacheLoadException e) {
      return null;
    } catch (ExecutionException | UncheckedExecutionException e) {
      if (e.getCause() instanceof KlabStorageException failure) throw failure;
      throw new KlabStorageException(e.getCause());
    }
    if (!assetClass.isInstance(asset)) {
      asset = retrieveFromGraph(id, assetClass, scope);
    }
    if (computeCohortExtent && asset instanceof CohortImpl cohort && scope instanceof ContextScope contextScope) {
      // The cohort geometry is recomputed at each query.
      var geometry = getAssetGeometry(cohort, contextScope);
      if (!geometry.isEmpty()) cohort.setGeometry(geometry);
    }
    return assetClass.cast(asset);
  }

  @Override
  protected long store(RuntimeAsset asset, Scope scope, Object... additionalProperties) {

    var type = getLabel(asset);

    var props = asParameters(asset, additionalProperties);
    if (asset instanceof Observation input) captureSuppliedValue(props, input.getValue());
    props.remove("templateOrigin");
    if (rootContextId != null && !(asset instanceof Agent)) {
      props.put(Queries.OWNER_CONTEXT, rootContextId);
    }
    var ret = nextKey();
    if (ret <= 0) {
      throw new KlabStorageException("Could not allocate a persistent knowledge-graph ID");
    }
    props.put(GraphModel.Fields.ID, ret);
    if (asset instanceof Observation || asset instanceof Activity) {

      // URN for substantials will be not null and set to the pre-resolution identity
      // TODO substantial observations must carry their bounding box and centroid
      var urn =
          asset instanceof Observation observation
              ? (observation.getUrn() == null
                  ? (rootContextId + "." + ret)
                  : ObservationImpl.catalogUrn(rootContextId, observation.getUrn()))
              : (rootContextId + "." + ret);

      props.put(GraphModel.Fields.URN, urn);
    }
    var result =
        query(
            Queries.CREATE_WITH_PROPERTIES.replace("{type}", type),
            Map.of(GraphModel.Fields.PROPERTIES, props),
            scope);
    if (result == null || result.records().size() != 1) {
      throw new KlabStorageException("Could not confirm creation of " + type);
    }
    setId(asset, ret, null);
    var geometry =
        switch (asset) {
          case Observation observation -> observation.getGeometry();
          case Actuator actuator -> actuator.getCoverage();
          case Storage.Shard shard -> shard.getGeometry();
          default -> null;
        };
    if (geometry != null) {
      storeGeometry(geometry, asset, null);
    }

    return ret;
  }

  protected long store(
      org.neo4j.driver.Transaction transaction,
      RuntimeAsset asset,
      ContextScope scope,
      Object... additionalProperties) {

    var type = getLabel(asset);

    var props = asParameters(asset, additionalProperties);
    if (asset instanceof Observation input) captureSuppliedValue(props, input.getValue());
    props.remove("templateOrigin");
    var perceived = asset instanceof Observation observation && observation.getObservable().is(SemanticType.AGENT)
        ? observation.geometry(Observation.GeometryRelationship.PERCEIVES) : null;
    if (perceived != null) props.put("perceptionRevision", 1L);
    if (rootContextId != null && !(asset instanceof Agent)) {
      props.put(Queries.OWNER_CONTEXT, rootContextId);
    }
    var ret = nextKey();
    if (ret <= 0) {
      throw new KlabStorageException("Could not allocate a persistent knowledge-graph ID");
    }
    props.put(GraphModel.Fields.ID, ret);

    if (asset instanceof Observation || asset instanceof Activity) {

      // URN for substantials will be not null and set to the pre-resolution identity
      var urn =
          asset instanceof Observation observation
              ? (observation.getUrn() == null
                  ? (rootContextId + "." + ret)
                  : ObservationImpl.catalogUrn(rootContextId, observation.getUrn()))
              : (rootContextId + "." + ret);

      props.put(GraphModel.Fields.URN, urn);
    }

    boolean storeSpatialData =
        asset instanceof Observation observation
            && observation.getObservable().is(SemanticType.COUNTABLE)
            && observation.getGeometry() != null
            && observation.getGeometry().getDimensions().stream()
                .anyMatch(d -> d.getType() == Geometry.Dimension.Type.SPACE);

    if (storeSpatialData) {
      var scale = GeometryRepository.INSTANCE.scale(((Observation) asset).getGeometry());
      var shape = scale.getSpace().getGeometricShape().transform(Projection.getLatLon());
      if (shape instanceof ShapeImpl shape1) {
        // The graph stores binary WKB; the text geometry encoder returns hexadecimal instead.
        props.put(
            GraphModel.Fields.SHAPE,
            new org.locationtech.jts.io.WKBWriter().write(shape1.getJTSGeometry()));
        var xy = shape1.getCenter(true);
        props.put(GraphModel.Fields.LATITUDE, xy[1]);
        props.put(GraphModel.Fields.LONGITUDE, xy[0]);
      } else {
        storeSpatialData = false;
      }
    }

    var query =
        storeSpatialData
            ? Queries.CREATE_WITH_SHAPE.replace("{type}", type)
            : Queries.CREATE_WITH_PROPERTIES.replace("{type}", type);

    var parameters =
        storeSpatialData
            ? Map.<String, Object>of(
                GraphModel.Fields.PROPERTIES,
                props,
                GraphModel.Fields.LAYER_NAME,
                getShapeLayerName())
            : Map.<String, Object>of(GraphModel.Fields.PROPERTIES, props);
    requireSingleWrite(query(transaction, query, parameters, scope), "creating " + type);
    setId(asset, ret, scope);
    var geometry =
        switch (asset) {
          case Observation observation -> observation.getGeometry();
          case Actuator actuator -> actuator.getCoverage();
          case Storage.Shard shard -> shard.getGeometry();
          default -> null;
        };
    if (geometry != null) {
      storeGeometry(geometry, asset, transaction);
    }
    if (perceived != null) {
      storeGeometry(perceived, asset, transaction, GraphModel.Relationship.PERCEIVES_GEOMETRY);
    }

    return ret;
  }

  protected void link(
      org.neo4j.driver.Transaction transaction,
      RuntimeAsset source,
      RuntimeAsset destination,
      GraphModel.Relationship relationship,
      Scope scope,
      Object... additionalProperties) {

    if (templateParentId != null && relationship == GraphModel.Relationship.HAS_CHILD
        && source instanceof Observation focus && focus.isInherited() && destination instanceof Observation) {
      // A new quality can describe an inherited subject. Both the edge and its anchor belong
      // to the sandbox, so this write cannot alter the publisher's child count or relationships.
      var rows = transaction.run("""
          MATCH (c:Context {id:$context})-[:INHERITS]->(b:TemplateBase),
                (o:Observation {id:$focus}), (n:Observation {id:$child,ownerContextId:$context})
          WHERE o.ownerContextId=b.id AND coalesce(o.klabCurrent,true) AND n.templateOrigin IS NULL
          MERGE (c)-[:HAS_FOCUS]->(f:SandboxFocus {ownerContextId:$context,focusId:$focus})
          CREATE (f)-[r:HAS_CHILD]->(n) SET r=$properties
          RETURN n.id AS id
          """, Map.of("context", rootContextId, "focus", source.getId(), "child", destination.getId(),
              "properties", asParameters(null, additionalProperties))).list();
      if (rows.size() != 1) throw new KlabStorageException("Unavailable inherited focus or private child");
      return;
    }
    lockConsequenceStructuralEndpoints(transaction, source, destination, relationship);

    // find out if the internal ID or what stored ID should be used
    var parameters = new HashMap<String, Object>();
    parameters.put(GraphModel.Fields.SOURCE_ID, getId(source));
    parameters.put(GraphModel.Fields.TARGET_ID, getId(destination));
    parameters.put(GraphModel.Fields.PROPERTIES, asParameters(null, additionalProperties));
    var sourceQuery = matchAsset(source, "n", GraphModel.Fields.SOURCE_ID)
        + " AND n.templateOrigin IS NULL" + ownedAssetFilter("n", parameters);
    var targetQuery = matchAsset(destination, "c", GraphModel.Fields.TARGET_ID)
        + referenceGuard(relationship, parameters);
    var query =
        ("MATCH (n:{fromLabel}), (c:{toLabel}) WHERE {sourceQuery} AND {targetQuery} CREATE (n)"
                + ("-[r:{relationshipLabel}]->(c) SET r = $"
                    + GraphModel.Fields.PROPERTIES
                    + " RETURN 1"))
            .replace("{sourceQuery}", sourceQuery)
            .replace("{targetQuery}", targetQuery)
            .replace("{relationshipLabel}", relationship.name())
            .replace("{fromLabel}", getLabel(source))
            .replace("{toLabel}", getLabel(destination));

    var result =
        query(
            transaction,
            query,
            parameters,
            scope);
    requireSingleWrite(result, "creating " + relationship + " relationship");
    if (source instanceof Cohort
        && destination instanceof Observation
        && relationship == GraphModel.Relationship.HAS_MEMBER)
      transaction
          .run(
              "MATCH(c:Cohort{id:$id}) SET c.klabMembershipRevision=coalesce(c.klabMembershipRevision,0)+1",
              Map.of("id", source.getId()))
          .consume();
    if (source.classify() == RuntimeAsset.Type.CONTEXT
        && destination instanceof Cohort
        && relationship == GraphModel.Relationship.HAS_CHILD)
      transaction
          .run(
              "MATCH(ctx:Context{id:$context}) SET ctx.consequenceCatalogueRevision=coalesce(ctx.consequenceCatalogueRevision,0)+1",
              Map.of("context", rootContextId))
          .consume();
  }

  private Set<Long> consequenceStructuralEndpoints(
      RuntimeAsset source, RuntimeAsset destination, GraphModel.Relationship relationship) {
    var ids = new TreeSet<Long>();
    if (ConsequenceEdgeSelection.supports(relationship)) {
      for (var asset : List.of(source, destination))
        if ((asset instanceof Observation || asset instanceof Cohort || asset instanceof Activity)
            && asset.getId() > 0) ids.add(asset.getId());
    }
    return ids;
  }

  /**
   * Dense Neo4j nodes do not take the observation property lock automatically on edge creation. All
   * participating structural writers must take it explicitly before creating the edge.
   */
  private void lockConsequenceStructuralEndpoints(
      org.neo4j.driver.Transaction transaction,
      RuntimeAsset source,
      RuntimeAsset destination,
      GraphModel.Relationship relationship) {
    for (long id : consequenceStructuralEndpoints(source, destination, relationship)) {
      var rows =
          transaction
              .run(
                  "MATCH (n {id:$id}) WHERE n:Observation OR n:Cohort OR n:Activity "
                      + "SET n.id=n.id RETURN n.id AS id",
                  Map.of("id", id))
              .list();
      if (rows.size() != 1)
        throw new KlabStorageException("Missing or ambiguous structural endpoint " + id);
    }
  }

  private void storeGeometry(
      Geometry geometry, RuntimeAsset asset, @Nullable org.neo4j.driver.Transaction transaction) {

    storeGeometry(geometry, asset, transaction, GraphModel.Relationship.HAS_GEOMETRY);
  }

  static Geometry mergePerceivedGeometry(Geometry current, Geometry observed) {
    if (observed == null || observed.isEmpty() || observed.isUniversal()) return current;
    if (current == null || current.isEmpty() || current.isUniversal())
      return Geometry.forTransport(observed);
    return switch (org.integratedmodelling.klab.api.knowledge.PerceivedGeometryPolicy.DEFAULT) {
      case UNION -> {
        var known = GeometryRepository.INSTANCE.scale(current);
        var incoming = GeometryRepository.INSTANCE.scale(observed);
        // Union reconstructs a shape and a physical interval, losing the original grids.
        // Keep the locked baseline (and its revision) when perception did not grow.
        if (alreadyPerceived(known, incoming)) yield current;
        yield Geometry.forTransport(GeometryRepository.INSTANCE.outerUnion(known, incoming));
      }
    };
  }

  private static boolean alreadyPerceived(Scale known, Scale incoming) {
    var before = known.getTime();
    var after = incoming.getTime();
    int dimensions = before == null ? 1 : 2;
    if ((before == null) != (after == null)
        || known.getExtents().size() != dimensions || incoming.getExtents().size() != dimensions)
      return false;
    if (before != null) {
      if (before.getTimeType() != Time.Type.GRID && before.getTimeType() != Time.Type.PHYSICAL
          || before.getStart() == null || before.getEnd() == null
          || after.getStart() == null || after.getEnd() == null
          || before.getStart().getMilliseconds() >= before.getEnd().getMilliseconds()
          || before.getStart().getMilliseconds() != after.getStart().getMilliseconds()
          || before.getEnd().getMilliseconds() != after.getEnd().getMilliseconds()) return false;
      // Discovery may represent the entire original grid as one physical interval.
      boolean wholeGrid = before.getTimeType() == Time.Type.GRID
          && after.getTimeType() == Time.Type.PHYSICAL && after.size() == 1;
      if (!wholeGrid && before != after && !before.encode().equals(after.encode())) return false;
    }
    var area = known.getSpace();
    var added = incoming.getSpace();
    if (!knownFootprint(area) || !knownFootprint(added) || area.getProjection() == null
        || !area.getProjection().equals(added.getProjection())) return false;
    // Footprint containment alone cannot establish equivalence of two grids.
    if (added instanceof TileImpl)
      return area == added || area instanceof TileImpl && area.encode().equals(added.encode());
    return area.contains(added);
  }

  private static boolean knownFootprint(Space space) {
    return space != null && (space.getClass() == ShapeImpl.class || space.getClass() == TileImpl.class)
        && !space.isEmpty();
  }

  private void storeGeometry(
      Geometry geometry,
      RuntimeAsset asset,
      @Nullable org.neo4j.driver.Transaction transaction,
      GraphModel.Relationship geometryRelationship) {

    storeGeometry(geometry, asset, transaction, geometryRelationship, GeometryRepository.INSTANCE.scale(geometry).encode());
  }

  private void storeGeometry(Geometry geometry, RuntimeAsset asset,
      @Nullable org.neo4j.driver.Transaction transaction, GraphModel.Relationship geometryRelationship, String encoded) {
    var relationship = geometryRelationship.name();

    // Must be called after update() and this may happen more than once, so we must check to avoid
    // multiple relationships.
    var exists =
        transaction == null
            ? query(
                ("MATCH (n:{assetLabel} {"
                        + GraphModel.Fields.ID
                        + ": $"
                        + GraphModel.Fields.ASSET_ID
                        + "})-[:{relationship}]->(g:"
                        + GraphModel.Labels.GEOMETRY
                        + ") RETURN g")
                    .replace("{assetLabel}", getLabel(asset))
                    .replace("{relationship}", relationship),
                Map.of(GraphModel.Fields.ASSET_ID, getId(asset)),
                userScope)
            : query(
                transaction,
                ("MATCH (n:{assetLabel} {"
                        + GraphModel.Fields.ID
                        + ": $"
                        + GraphModel.Fields.ASSET_ID
                        + "})-[:{relationship}]->(g:"
                        + GraphModel.Labels.GEOMETRY
                        + ") RETURN g")
                    .replace("{assetLabel}", getLabel(asset))
                    .replace("{relationship}", relationship),
                Map.of(GraphModel.Fields.ASSET_ID, getId(asset)),
                userScope);

    if (checkExists(exists)) {
      return;
    }

    // only record fully specified scales, not syntactic specifications
    geometry = GeometryRepository.INSTANCE.scale(geometry);

    double coverage = geometry instanceof Coverage cov ? cov.getCoverage() : 1.0;

    // the idea is that looking up the size before the monster string can be faster.
    var query =
        ("MATCH (g:"
            + GraphModel.Labels.GEOMETRY
            + ") WHERE g."
            + GraphModel.Fields.DEFINITION
            + " = $"
            + GraphModel.Fields.DEFINITION
            + " RETURN g");
    var result =
        transaction == null
            ? query(query, Map.of(GraphModel.Fields.DEFINITION, encoded), userScope)
            : query(transaction, query, Map.of(GraphModel.Fields.DEFINITION, encoded), userScope);

    if (!checkExists(result)) {
      // TODO more geometry data (bounding box, time boundaries etc.)
      if (transaction == null) {
        query(
            ("CREATE (g:"
                + GraphModel.Labels.GEOMETRY
                + " {"
                + GraphModel.Fields.SIZE
                + ": $"
                + GraphModel.Fields.SIZE
                + ", "
                + GraphModel.Fields.DEFINITION
                + ": $"
                + GraphModel.Fields.DEFINITION
                + ", "
                + GraphModel.Fields.KEY
                + ": $"
                + GraphModel.Fields.KEY
                + "}) RETURN g"),
            Map.of(
                GraphModel.Fields.SIZE,
                geometry.size(),
                GraphModel.Fields.DEFINITION,
                encoded,
                GraphModel.Fields.KEY,
                geometry.key()),
            userScope);
      } else {
        query(
            transaction,
            ("CREATE (g:"
                + GraphModel.Labels.GEOMETRY
                + " {"
                + GraphModel.Fields.SIZE
                + ": $"
                + GraphModel.Fields.SIZE
                + ", "
                + GraphModel.Fields.DEFINITION
                + ": $"
                + GraphModel.Fields.DEFINITION
                + ", "
                + GraphModel.Fields.KEY
                + ": $"
                + GraphModel.Fields.KEY
                + "}) RETURN g"),
            Map.of(
                GraphModel.Fields.SIZE,
                geometry.size(),
                GraphModel.Fields.DEFINITION,
                encoded,
                GraphModel.Fields.KEY,
                geometry.key()),
            userScope);
      }
    }

    // TODO more properties pertaining to the link (e.g. separate space/time coverages etc)
    var properties = Map.of(GraphModel.Fields.COVERAGE, coverage);

    // link it with the associated coverage
    var rel =
        transaction == null
            ? query(
                (("MATCH (n:{assetLabel}), (g:"
                            + GraphModel.Labels.GEOMETRY
                            + ") WHERE n."
                            + GraphModel.Fields.ID
                            + " = $"
                            + GraphModel.Fields.ASSET_ID
                            + " AND g."
                            + GraphModel.Fields.DEFINITION
                            + " = $"
                            + GraphModel.Fields.GEOMETRY_KEY)
                        + " CREATE (n)" // b
                        + ("-[r:{relationship}]->(g) SET r = $"
                            + GraphModel.Fields.PROPERTIES
                            + " RETURN r"))
                    .replace("{assetLabel}", getLabel(asset))
                    .replace("{relationship}", relationship),
                Map.of(
                    GraphModel.Fields.ASSET_ID,
                    getId(asset),
                    GraphModel.Fields.GEOMETRY_KEY,
                    encoded,
                    GraphModel.Fields.PROPERTIES,
                    properties),
                userScope)
            : query(
                transaction,
                (("MATCH (n:{assetLabel}), (g:"
                            + GraphModel.Labels.GEOMETRY
                            + ") WHERE n."
                            + GraphModel.Fields.ID
                            + " = $"
                            + GraphModel.Fields.ASSET_ID
                            + " AND g."
                            + GraphModel.Fields.DEFINITION
                            + " = $"
                            + GraphModel.Fields.GEOMETRY_KEY)
                        + " CREATE (n)"
                        + ("-[r:{relationship}]->(g) SET r = $"
                            + GraphModel.Fields.PROPERTIES
                            + " RETURN r"))
                    .replace("{assetLabel}", getLabel(asset))
                    .replace("{relationship}", relationship),
                Map.of(
                    GraphModel.Fields.ASSET_ID,
                    getId(asset),
                    GraphModel.Fields.GEOMETRY_KEY,
                    encoded,
                    GraphModel.Fields.PROPERTIES,
                    properties),
                userScope);
  }

  private boolean checkExists(Object outcome) {
    if (outcome == null) {
      return false;
    }
    // one day I'll understand why these are unrelated
    return switch (outcome) {
      case EagerResult eagerResult -> !eagerResult.records().isEmpty();
      case Result result -> result.hasNext();
      default -> throw new KlabInternalErrorException("Unexpected Neo4j result type");
    };
  }

  @Override
  protected void link(
      RuntimeAsset source,
      RuntimeAsset destination,
      GraphModel.Relationship relationship,
      Scope scope,
      Object... additionalProperties) {

    if ((liveParent || relationship == GraphModel.Relationship.HAS_MEMBER) && scope instanceof ContextScope context) {
      try (var tx = createTransaction(context)) {
        tx.link(source, destination, relationship, additionalProperties);
      } catch (IOException failure) {
        throw new KlabStorageException(failure);
      }
      return;
    }
    if (templateParentId != null || !consequenceStructuralEndpoints(source, destination, relationship).isEmpty()) {
      try (var session = driver.session();
          var transaction =
              session.beginTransaction(
                  TransactionConfig.builder().withTimeout(Duration.ZERO).build())) {
        if (rootContextId != null) lockContext(transaction, rootContextId);
        link(transaction, source, destination, relationship, scope, additionalProperties);
        transaction.commit();
      }
      return;
    }

    // find out if the internal ID or what stored ID should be used
    var sourceQuery = matchAsset(source, "n", GraphModel.Fields.SOURCE_ID) + " AND n.templateOrigin IS NULL";
    var targetQuery = matchAsset(destination, "c", GraphModel.Fields.TARGET_ID) + " AND c.templateOrigin IS NULL";
    var props = asParameters(null, additionalProperties);
    var query =
        ("match (n:{fromLabel}), (c:{toLabel}) WHERE {sourceQuery} AND {targetQuery} CREATE (n)"
                + ("-[r:{relationshipLabel}]->(c) SET r = $"
                    + GraphModel.Fields.PROPERTIES
                    + " RETURN r"))
            .replace("{sourceQuery}", sourceQuery)
            .replace("{targetQuery}", targetQuery)
            .replace("{relationshipLabel}", relationship.name())
            .replace("{fromLabel}", getLabel(source))
            .replace("{toLabel}", getLabel(destination));

    query(
        query,
        Map.of(
            GraphModel.Fields.SOURCE_ID,
            getId(source),
            GraphModel.Fields.TARGET_ID,
            getId(destination),
            GraphModel.Fields.PROPERTIES,
            props),
        scope);
  }

  private String referenceGuard(GraphModel.Relationship relationship, Map<String, Object> parameters) {
    // A reference to an inherited input is owned by its consumer. Containment and effects never are.
    if (templateParentId != null && switch (relationship) {
      case HAS_OBSERVER, HAS_CONTEXT, HAS_RELATIONSHIP_SOURCE, HAS_RELATIONSHIP_TARGET,
          HAS_RELATIONSHIP_PARTICIPANT, EMERGED_FROM -> true;
      default -> false;
    }) return readableAssetFilter("c", parameters);
    return " AND c.templateOrigin IS NULL" + ownedAssetFilter("c", parameters);
  }

  private String matchAsset(RuntimeAsset asset, String name, String queryVariable) {

    var ret =
        switch (asset) {
          case Activity ignored3 -> name + ("." + GraphModel.Fields.ID + " = $") + queryVariable;
          case Observation ignored2 -> name + ("." + GraphModel.Fields.ID + " = $") + queryVariable;
          case Cohort ignored2 -> name + ("." + GraphModel.Fields.ID + " = $") + queryVariable;
          case Actuator ignored1 -> name + ("." + GraphModel.Fields.ID + " = $") + queryVariable;
          case Storage.Shard ignored ->
              name + ("." + GraphModel.Fields.ID + " = $") + queryVariable;
          case Agent ignored -> name + ("." + GraphModel.Fields.NAME + " = $") + queryVariable;
          default -> null;
        };

    if (ret == null) {
      ret =
          switch (asset.classify()) {
            case DATAFLOW, PROVENANCE, DATA, CONTEXT ->
                name + ("." + GraphModel.Fields.ID + " = $") + queryVariable;
            default -> throw new KlabIllegalStateException("Unexpected value: " + asset.classify());
          };
    }

    return ret;
  }

  private Object getId(RuntimeAsset asset) {

    Object ret =
        switch (asset) {
          case ActuatorImpl actuator -> actuator.getId();
          case ActivityImpl activity -> activity.getId();
          case ObservationImpl observation -> observation.getId();
          case Agent agent -> agent.getName();
          case ShardImpl buffer -> buffer.getId();
          case Cohort cohort -> cohort.getId();
          default -> null;
        };

    if (ret == null) {
      // it's one of the preset ones
      ret =
          switch (asset.classify()) {
            case CONTEXT -> rootContextId;
            case DATAFLOW -> rootContextId + ".DATAFLOW";
            case PROVENANCE -> rootContextId + ".PROVENANCE";
            default -> throw new KlabIllegalStateException("Unexpected value: " + asset.classify());
          };
    }
    return ret;
  }

  private void setId(RuntimeAsset asset, long id, ContextScope scope) {
    switch (asset) {
      case ObservationImpl observation -> {
        var temporaryId = observation.getId();
        observation.setId(id);
        observation.setUrn(
            observation.getUrn() == null
                ? rootContextId + "." + id
                : ObservationImpl.catalogUrn(rootContextId, observation.getUrn()));
        if (scope != null && observation.getObservable().is(SemanticType.QUALITY)) {
          if (!scope.getDigitalTwin().getStorageManager().finalizeStorage(temporaryId, id)) {
            observation.getNotifications().add(Notification.error("Problem finalizing storage"));
          }
        }
      }
      case ActuatorImpl actuator -> actuator.setId(id);
      case ShardImpl buffer -> buffer.setId(id);
      case CohortImpl cohort -> cohort.setId(id);
      case ActivityImpl activity -> {
        activity.setId(id);
        activity.setUrn(rootContextId + "." + id);
      }
      case AgentImpl agent -> agent.setId(id);
      default -> {}
    }
  }

  @Override
  public RuntimeAsset dataflow() {
    if (userScope == null) {
      throw new KlabIllegalStateException(
          "Access to context node in a non-contextual knowledge graph");
    }
    return dataflowNode;
  }

  @Override
  public RuntimeAsset provenance() {
    if (userScope == null) {
      throw new KlabIllegalStateException(
          "Access to context node in a non-contextual knowledge graph");
    }
    return provenanceNode;
  }

  @Override
  public RuntimeAsset scope() {
    if (userScope == null) {
      throw new KlabIllegalStateException(
          "Access to context node in a non-contextual knowledge graph");
    }
    return contextNode;
  }

  //  private String encodeGeometry(Geometry observationGeometry) {
  //
  //    /*
  //     * Ensure that the shape parameter is in WKB and any prescriptive grid parameters are
  // resolved.
  //     * TODO we should cache the geometries and scales, then reuse them.
  //     */
  //    var ret =
  // GeometryRepository.INSTANCE.scale(observationGeometry).encode(ShapeImpl.wkbEncoder);
  //
  //    return ret;
  //  }

  private String getLabel(Object target) {

    if (target instanceof RuntimeAsset.Type asset) {
      return switch (asset) {
        case OBSERVATION -> GraphModel.Labels.OBSERVATION;
        case ACTUATOR -> GraphModel.Labels.ACTUATOR;
        case CONTEXT -> GraphModel.Labels.CONTEXT;
        case DATAFLOW -> GraphModel.Labels.DATAFLOW;
        case PROVENANCE -> GraphModel.Labels.PROVENANCE;
        case ACTIVITY -> GraphModel.Labels.ACTIVITY;
        case PLAN -> GraphModel.Labels.PLAN;
        case AGENT -> GraphModel.Labels.AGENT;
        case DATA -> GraphModel.Labels.DATA;
        case COHORT -> GraphModel.Labels.COHORT;
        default -> throw new KlabInternalErrorException("Cannot find a KG node label for " + asset);
      };
    }

    if (target instanceof KnowledgeGraphQuery.AssetType assetType) {
      return switch (assetType) {
        case SCOPE -> GraphModel.Labels.CONTEXT;
        case DATAFLOW -> GraphModel.Labels.DATAFLOW;
        case PROVENANCE -> GraphModel.Labels.PROVENANCE;
        case ACTUATOR -> GraphModel.Labels.ACTUATOR;
        case ACTIVITY -> GraphModel.Labels.ACTIVITY;
        case AGENT -> GraphModel.Labels.AGENT;
        case PLAN -> GraphModel.Labels.PLAN;
        case OBSERVATION -> GraphModel.Labels.OBSERVATION;
        case COHORT -> GraphModel.Labels.COHORT;
        case DATA -> GraphModel.Labels.DATA;
        case ANY -> null;
        default ->
            throw new KlabInternalErrorException("Cannot find a KG node label for " + assetType);
      };
    }

    if (target instanceof GraphModel.Relationship relationship) {
      return relationship.name();
    }

    if (target instanceof Class<?> cls) {
      if (Observation.class.isAssignableFrom(cls)) {
        return GraphModel.Labels.OBSERVATION;
      } else if (Activity.class.isAssignableFrom(cls)) {
        return GraphModel.Labels.ACTIVITY;
      } else if (Actuator.class.isAssignableFrom(cls)) {
        return GraphModel.Labels.ACTUATOR;
      } else if (Agent.class.isAssignableFrom(cls)) {
        return GraphModel.Labels.AGENT;
      } else if (Plan.class.isAssignableFrom(cls)) {
        return GraphModel.Labels.PLAN;
      } else if (Storage.Shard.class.isAssignableFrom(cls)) {
        return GraphModel.Labels.DATA;
      } else if (Cohort.class.isAssignableFrom(cls)) {
        return GraphModel.Labels.COHORT;
      }
    }

    var ret =
        switch (target) {
          case Observation x -> GraphModel.Labels.OBSERVATION;
          case Activity x -> GraphModel.Labels.ACTIVITY;
          case Actuator x -> GraphModel.Labels.ACTUATOR;
          case Agent x -> GraphModel.Labels.AGENT;
          case Cohort x -> GraphModel.Labels.COHORT;
          case Storage.Shard x -> GraphModel.Labels.DATA;
          case Plan x -> GraphModel.Labels.PLAN;
          default -> null;
        };

    if (ret == null && target instanceof RuntimeAsset runtimeAsset) {
      ret =
          switch (runtimeAsset.classify()) {
            case CONTEXT -> GraphModel.Labels.CONTEXT;
            case DATAFLOW -> GraphModel.Labels.DATAFLOW;
            case PROVENANCE -> GraphModel.Labels.PROVENANCE;
            default ->
                throw new KlabIllegalStateException("Unexpected value: " + runtimeAsset.classify());
          };
    }

    if (ret == null) {
      throw new KlabIllegalArgumentException(
          "Cannot store " + target.getClass().getCanonicalName() + " in knowledge graph");
    }

    return ret;
  }

  public void update(
      org.neo4j.driver.Transaction transaction,
      RuntimeAsset runtimeAsset,
      Scope scope,
      Object... parameters) {
    var props = asParameters(runtimeAsset, parameters);
    props.remove(SUPPLIED_VALUE);
    props.remove(GraphModel.Fields.ID);
    props.remove("templateOrigin");
    props.remove(Queries.OWNER_CONTEXT);
    props.remove("im:context-id");
    var bindings = new HashMap<String, Object>();
    bindings.put(GraphModel.Fields.ID, runtimeAsset.getId());
    bindings.put(GraphModel.Fields.PROPERTIES, props);
    var ownership = ownedAssetFilter("n", bindings);
    var observationLock = runtimeAsset instanceof Observation
        ? " SET n.id=n.id WITH n WHERE coalesce(n.klabCurrent,true)"
        : "";
    var statement =
        "MATCH(n:" + getLabel(runtimeAsset) + "{id:$id}) WHERE n.templateOrigin IS NULL"
            + ownership + observationLock + " SET n += $properties RETURN n.id";
    requireSingleWrite(
        query(transaction, statement, bindings, scope), "updating " + getLabel(runtimeAsset));
  }

  private static void requireSingleWrite(Result result, String operation) {
    if (!result.hasNext()) {
      throw new KlabStorageException("Missing target while " + operation);
    }
    result.next();
    if (result.hasNext()) {
      throw new KlabStorageException("Ambiguous target while " + operation);
    }
  }

  //  @Override
  public void update(RuntimeAsset runtimeAsset, Scope scope, Object... parameters) {
    if (liveParent && scope instanceof ContextScope context && Objects.equals(rootContextId, context.getId())) {
      try (var tx = createTransaction(context)) {
        tx.update(runtimeAsset, parameters);
      } catch (IOException failure) {
        throw new KlabStorageException(failure);
      }
      return;
    }
    var props = asParameters(runtimeAsset, parameters);
    props.remove(SUPPLIED_VALUE);
    props.remove(GraphModel.Fields.ID);
    props.remove("templateOrigin");
    props.remove(Queries.OWNER_CONTEXT);
    props.remove("im:context-id");
    var bindings = new HashMap<String, Object>();
    bindings.put(GraphModel.Fields.ID, runtimeAsset.getId());
    bindings.put(GraphModel.Fields.PROPERTIES, props);
    var statement = "MATCH(n:" + getLabel(runtimeAsset) + "{id:$id}) WHERE n.templateOrigin IS NULL"
        + ownedAssetFilter("n", bindings)
        + (runtimeAsset instanceof Observation ? " SET n.id=n.id WITH n WHERE coalesce(n.klabCurrent,true)" : "")
        + " SET n += $properties RETURN n.id AS id";
    var result = query(statement, bindings, scope);
    if (result == null || result.records().size() != 1)
      throw new KlabStorageException("Current observation update target is no longer operative");
  }

  @Override
  public long nextKey() {
    if (!isOnline()) throw new KlabStorageException("Knowledge graph is offline");
    // Reserve outside the asset transaction so rollback leaves gaps and never reuses a key.
    return RuntimeAssetSequence.allocate(driver);
  }

  private List<Activity> getActivity(ContextScope scope, Object... queriables) {

    Map<String, Object> queryParameters = new LinkedHashMap<>();

    Activity rootActivity = null;
    if (queriables != null) {
      for (var parameter : queriables) {
        if (parameter instanceof Activity root) {
          rootActivity = root;
        } else if (parameter instanceof Long id) {
          queryParameters.put(GraphModel.Fields.ID, id);
        } else if (parameter instanceof Observation observation) {
          queryParameters.put(GraphModel.Fields.OBSERVATION_URN, observation.getUrn());
        } else if (parameter instanceof Activity.Type activityType) {
          queryParameters.put(GraphModel.Fields.TYPE, activityType.name());
        }
      }
    }

    var query = assetQuery("a", GraphModel.Labels.ACTIVITY, queryParameters.keySet());
    if (rootActivity != null) {
      query.append(
          ("<-[*]-(r:"
              + GraphModel.Labels.ACTIVITY
              + " {"
              + GraphModel.Fields.ID
              + ": $"
              + GraphModel.Fields.ROOT_ACTIVITY_ID
              + "})"));
      queryParameters.put(GraphModel.Fields.ROOT_ACTIVITY_ID, rootActivity.getId());
    } else {
      query.append(
          ("<-[*]-(p:"
              + GraphModel.Labels.PROVENANCE
              + " {"
              + GraphModel.Fields.ID
              + ": $"
              + GraphModel.Fields.PROVENANCE_ID
              + "})"));
      queryParameters.put(GraphModel.Fields.PROVENANCE_ID, scope.getId() + ".PROVENANCE");
    }

    var result = query(query.append(" return a").toString(), queryParameters, scope);
    return adapt(result, Activity.class, scope);
  }

  private StringBuilder assetQuery(
      String variableName, String assetLabel, Collection<String> keys) {

    var ret = new StringBuilder("MATCH (").append(variableName).append(":").append(assetLabel);

    if (keys.isEmpty()) {
      ret.append(")");
    } else {
      int n = 0;
      for (String key : keys) {
        ret.append(n == 0 ? " {" : ", ");
        ret.append(key).append(": $").append(key);
        n++;
      }
      ret.append("})");
    }

    return ret;
  }

  private List<Agent> getAgent(ContextScope scope, Object... queriables) {

    Map<String, Object> queryParameters = new LinkedHashMap<>();
    var query =
        new StringBuilder(
            getScopeQuery(scope, queryParameters)
                + ("-[:" + GraphModel.Relationship.HAS_PROVENANCE.name() + "]->")
                + ("(p:" + GraphModel.Labels.PROVENANCE + ")"));

    if (queriables != null) {
      for (var parameter : queriables) {
        if (parameter instanceof Observable observable) {
          //
        } else if (parameter instanceof Activity rootActivity) {
        } else if (parameter instanceof Long id) {
          queryParameters.put(GraphModel.Fields.ID, id);
          query =
              new StringBuilder(
                  ("MATCH (a:"
                      + GraphModel.Labels.AGENT
                      + " {"
                      + GraphModel.Fields.ID
                      + ": $"
                      + GraphModel.Fields.ID
                      + "}"));
        } else if (parameter instanceof Observation observation) {
          // define start node as the one with the observation URN
        } else if (parameter instanceof String name) {
          queryParameters.put(GraphModel.Fields.NAME, name);
          query =
              new StringBuilder(
                  ("MATCH (a:"
                      + GraphModel.Labels.AGENT
                      + " {"
                      + GraphModel.Fields.NAME
                      + ": $"
                      + GraphModel.Fields.NAME
                      + "}"));
        }
      }
    }

    var result = query(query.append(") return a").toString(), queryParameters, scope);
    return adapt(result, Agent.class, scope);
  }

  private List<Observation> getObservation(ContextScope scope, Object... queriables) {

    Map<String, Object> queryParameters = new LinkedHashMap<>();
    var query = new StringBuilder(getScopeQuery(scope, queryParameters));

    if (queriables != null) {
      for (var parameter : queriables) {
        if (parameter instanceof Observable observable) {
          queryParameters.put(GraphModel.Fields.SEMANTICS, observable.getSemantics().getUrn());
          query.append(
              ("MATCH (o:"
                  + GraphModel.Labels.OBSERVATION
                  + " {"
                  + GraphModel.Fields.SEMANTICS
                  + ": $"
                  + GraphModel.Fields.SEMANTICS
                  + "}"));
        } else if (parameter instanceof Activity rootActivity) {
        } else if (parameter instanceof Long id) {
          queryParameters.put(GraphModel.Fields.ID, id);
          query =
              new StringBuilder(
                  ("MATCH (o:"
                      + GraphModel.Labels.OBSERVATION
                      + " {"
                      + GraphModel.Fields.ID
                      + ": $"
                      + GraphModel.Fields.ID
                      + "}"));
        } else if (parameter instanceof Observation observation) {
          // define start node as the one with the observation URN
        } else if (parameter instanceof String urn) {
          queryParameters.put(GraphModel.Fields.URN, urn);
        }
      }
    }

    var result = query(query.append(") return o").toString(), queryParameters, scope);
    return adapt(result, Observation.class, scope);
  }

  private List<Actuator> getActuator(ContextScope scope, Object... queriables) {
    Map<String, Object> queryParameters = new LinkedHashMap<>();
    var query = new StringBuilder(getScopeQuery(scope, queryParameters));

    if (queriables != null) {
      for (var parameter : queriables) {
        if (parameter instanceof Observable observable) {
          //
        } else if (parameter instanceof Activity rootActivity) {
        } else if (parameter instanceof Long id) {
          queryParameters.put(GraphModel.Fields.ID, id);
          query =
              new StringBuilder(
                  ("MATCH (n:"
                      + GraphModel.Labels.ACTUATOR
                      + " {"
                      + GraphModel.Fields.ID
                      + ": $"
                      + GraphModel.Fields.ID
                      + "})"));
        } else if (parameter instanceof Observation observation) {
          // define start node as the one with the observation URN
        } else if (parameter instanceof String name) {
          queryParameters.put(GraphModel.Fields.NAME, name);
          query.append(
              ("MATCH (n:"
                  + GraphModel.Labels.ACTUATOR
                  + " {"
                  + GraphModel.Fields.NAME
                  + ": $"
                  + GraphModel.Fields.NAME
                  + "})"));
        }
      }
    }

    var result = query(query.append(" return n").toString(), queryParameters, scope);
    return adapt(result, Actuator.class, scope);
  }

  private String getScopeQuery(ContextScope scope, Map<String, Object> parameters) {

    var scopeData = ContextScope.parseScopeId(ContextScope.getScopeId(scope));
    var ret =
        new StringBuilder(
            ("MATCH (c:"
                + GraphModel.Labels.CONTEXT
                + " {"
                + GraphModel.Fields.ID
                + ": $"
                + GraphModel.Fields.CONTEXT_ID
                + "})"));
    parameters.put(GraphModel.Fields.CONTEXT_ID, scopeData.scopeId());

    if (scopeData.observationPath() != null) {
      for (var observationId : scopeData.observationPath()) {
        ret.append(
                ("-[:"
                    + GraphModel.Relationship.HAS_CHILD.name()
                    + "]->("
                    + GraphModel.Labels.OBSERVATION
                    + " {"
                    + GraphModel.Fields.ID
                    + ": "))
            .append(observationId)
            .append("})");
      }
    }
    if (scopeData.observerId() != Observation.UNASSIGNED_ID) {
      // TODO needs a locator for the obs to POSTPONE to the query with reversed direction
      // .....(n..)<-[:HAS_OBSERVER]-(observer:Observation {id: ...})
    }

    return ret.toString();
  }

  @Override
  public Agent requireAgent(String agentName) {
    if ("k.LAB".equals(agentName)) {
      return klab;
    } else if (user != null && user.getName().equals(agentName)) {
      return user;
    } else if (agentName != null) {
      // TODO check if make sense
      return getOrCreateAgent(agentName, "USER");
    }
    return user;
  }

  @Override
  public List<ContextInfo> getContextInfo(Scope scope) {

    var sessionIds = new LinkedHashMap<String, SessionInfo>();

    EagerResult contexts =
        switch (scope) {
          case ContextScope contextScope ->
              query(
                  ("match(c:"
                      + GraphModel.Labels.CONTEXT
                      + " {"
                      + GraphModel.Fields.ID
                      + ": $"
                      + GraphModel.Fields.CONTEXT_ID
                      + "}) return c"),
                  Map.of(GraphModel.Fields.CONTEXT_ID, contextScope.getId()),
                  scope);
          case SessionScope sessionScope ->
              query(
                  ("match (c:"
                      + GraphModel.Labels.CONTEXT
                      + ") WHERE c."
                      + GraphModel.Fields.ID
                      + " STARTS WITH $"
                      + GraphModel.Fields.SESSION_ID
                      + " return c"),
                  Map.of(GraphModel.Fields.SESSION_ID, sessionScope.getId() + "."),
                  scope);
          case UserScope userScope -> {
            var membership = Klab.INSTANCE.getFederationData(userScope.getUser());
            String federation = membership == null ? null : membership.getId();
            Map<String, Object> params = new HashMap<>();
            params.put(GraphModel.Fields.USER, userScope.getUser().getUsername());
            params.put(GraphModel.Fields.FEDERATION, federation);
            yield query(
                ("MATCH (c:"
                    + GraphModel.Labels.CONTEXT
                    + ") WHERE c."
                    + GraphModel.Fields.USER
                    + " = $"
                    + GraphModel.Fields.USER
                    + " OR c."
                    + GraphModel.Fields.FEDERATION
                    + " = $"
                    + GraphModel.Fields.FEDERATION
                    + " RETURN c"),
                params,
                scope);
          }
          case ServiceScope serviceScope ->
              query(("match(c:" + GraphModel.Labels.CONTEXT + ") return c"), Map.of(), scope);

          default -> throw new KlabIllegalStateException("Unexpected value: " + scope);
        };

    List<ContextInfo> contextInfos = new ArrayList<>();
    for (var context : adapt(contexts, Map.class, scope)) {

      if (Boolean.TRUE.equals(context.get("deploymentPending"))) continue;
      if (scope instanceof UserScope requester && !authorizesPersistedContext(context, requester))
        continue;

      ContextInfo contextInfo = new ContextInfo();
      //      contextInfo.setId(context.get(GraphModel.Fields.ID).toString());
      contextInfo.setCreationTime((Long) context.get(GraphModel.Fields.CREATED));
      contextInfo.setIdleTimeMs(
          System.currentTimeMillis() - (Long) context.get(GraphModel.Fields.LAST_UPDATE));

      //      contextInfo.setName(context.get(GraphModel.Fields.NAME).toString());
      //      contextInfo.setUser(context.get(GraphModel.Fields.USER).toString());
      //      contextInfo.setDescription(context.get(GraphModel.Fields.DESCRIPTION).toString());
      //      contextInfo.setServiceId(serviceId);

      var configuration = DigitalTwin.Configuration.builder()
              .url(
                  Utils.URLs.newURL(
                      scope.getService(RuntimeService.class).getUrl()
                          + ServicesAPI.RUNTIME.DIGITAL_TWIN.replace(
                              "{id}", context.get(GraphModel.Fields.ID).toString())))
              .worldviewCommitment(
                  context.get("worldviewCommitment") == null
                      ? null
                      : Utils.Json.parseObject(
                          context.get("worldviewCommitment").toString(),
                          org.integratedmodelling.klab.api.knowledge.WorldviewCommitment.class))
              .gridAlignment(
                  context.get("gridAlignment") == null
                      ? null
                      : Utils.Json.parseObject(
                          context.get("gridAlignment").toString(),
                          org.integratedmodelling.klab.api.digitaltwin.GridAlignment.class))
              .behaviorUrn(Objects.toString(context.get("behaviorUrn"), null))
              .id(context.get(GraphModel.Fields.ID).toString())
              .name(context.get(GraphModel.Fields.NAME).toString())
              .serviceId(serviceId)
              .owner(context.get(GraphModel.Fields.USER).toString())
              .accessRights(persistedContextRights(context))
              .sessionFederationId(Objects.toString(context.get("sessionFederationId"), null))
              .description(context.get(GraphModel.Fields.DESCRIPTION).toString())
              .serverUrl(scope.getService(RuntimeService.class).getUrl())
              .persistence(
                  Persistence.valueOf(context.get(GraphModel.Fields.EXPIRATION).toString()))
              .timeout(
                  scope
                      .getService(RuntimeService.class)
                      .settings()
                      .get(Setting.DIGITAL_TWIN_TIMEOUT_MINUTES, Integer.class),
                  TimeUnit.MINUTES)
              .build()
              .validate(scope);
      restoreDeployment(configuration, context);
      contextInfo.setConfiguration(configuration);

      contextInfos.add(contextInfo);
    }

    contextInfos.sort(
        new Comparator<ContextInfo>() {
          @Override
          public int compare(ContextInfo o1, ContextInfo o2) {
            return Long.compare(o1.getCreationTime(), o2.getCreationTime());
          }
        });

    //    // collect sessions
    //    for (var context : contextInfos) {
    //      var sessionId = Utils.Paths.getFirst(context.getConfiguration().getId(), ".");
    //      var sessionInfo =
    //          sessionIds.computeIfAbsent(
    //              sessionId,
    //              (s) -> {
    //                var ss = new SessionInfo();
    //                ss.setId(s);
    //                ss.setUsername(context.getConfiguration().getOwner());
    //                return ss;
    //              });
    //      sessionInfo.getContexts().add(context);
    //    }

    return contextInfos;
  }

  public record DashboardTwin(
      String id, String name, String description, Persistence persistence, String owner,
      String federationId, Long lastUpdate, String deploymentGeometry, String templateId) {
    public DashboardTwin(String id, String name, String description, Persistence persistence,
                         String owner, String federationId, Long lastUpdate, String deploymentGeometry) {
      this(id, name, description, persistence, owner, federationId, lastUpdate, deploymentGeometry, null);
    }
    public DashboardTwin(String id, String name, String description, Persistence persistence,
                         String owner, String federationId, Long lastUpdate) {
      this(id, name, description, persistence, owner, federationId, lastUpdate, null);
    }
  }

  public record TwinTreeRow(String id, String parentId, String name, String kind) {}

  public record TwinObservationFootprint(String name, String definition, boolean quality) {}

  public record TwinObservationDetails(
      String urn, String observable, String semanticType, boolean resolved, boolean hasValues,
      String geometry, String perceivedGeometry, Map<String, Object> metadata, boolean inherited) {
    public TwinObservationDetails(String urn, String observable, String semanticType, boolean resolved,
        boolean hasValues, String geometry, String perceivedGeometry, Map<String, Object> metadata) {
      this(urn, observable, semanticType, resolved, hasValues, geometry, perceivedGeometry, metadata, false);
    }
  }

  public record TwinObserver(String id, String name, String cohort, boolean requesterDefault) {}

  private static final String TWIN_RECEIPTS = """
      MATCH (:Context {id:$id})-[:INHERITS*0..1]->(ctx)-[:HAS_PROVENANCE]->(:Provenance)
        -[:HAS_CHILD|TRIGGERED*1..]->(a:Activity)
      WHERE a.`klab.transition.commit` IS NOT NULL
        AND coalesce(a.ownerContextId,a.`im:context-id`,ctx.id)=ctx.id
      """;

  /** One projection across local and inherited provenance, without opening a context or storage. */
  public TwinTimeline getTwinTimeline(String twinId, Scope scope) {
    var result = executeStandaloneQuery(TWIN_RECEIPTS + """
        WITH DISTINCT ctx, a
        RETURN ctx.id AS origin, a.id AS activity, a.`klab.transition.commit` AS receipt ORDER BY activity
        """, Map.of("id", twinId), scope);
    if (result == null) throw new KlabStorageException("The twin timeline is unavailable");
    var builder = new TwinTimeline.Builder();
    for (var row : result.records()) {
      var receipt = TwinTimeline.Receipt.read(row.get("origin").asString(), row.get("receipt").asString());
      for (var journal : receipt.journals()) builder.add(row.get("activity").asLong(), journal);
    }
    return builder.build();
  }

  /** Historical geometry can differ from the current observation, including after retirement. */
  public String getTwinEventGeometry(String twinId, long activity, long observation, Scope scope) {
    var result = executeStandaloneQuery(TWIN_RECEIPTS + """
        AND a.id=$activity
        RETURN DISTINCT ctx.id AS origin, a.`klab.transition.commit` AS receipt
        """, Map.of("id", twinId, "activity", activity), scope);
    if (result == null) throw new KlabStorageException("The event footprint is unavailable");
    return result.records().stream()
        .flatMap(row -> TwinTimeline.Receipt.read(row.get("origin").asString(), row.get("receipt").asString()).journals().stream())
        .map(org.integratedmodelling.klab.api.digitaltwin.SchedulerJournal::observedEvent)
        .filter(event -> event != null && event.observationId() == observation)
        .map(ObservedEvent::geometry).findFirst().orElse(null);
  }

  public record TwinPublicationRecord(long revision, String key, String content, String draft) {}

  public TwinPublicationRecord ownedTwinPublication(String id, UserScope owner) {
    var result = executeStandaloneQuery("""
        MATCH (c:Context {id:$id, user:$owner})
        WHERE NOT coalesce(c.deploymentPending, false)
          AND (c.templateDeadline IS NULL OR c.templateDeadline > timestamp())
        RETURN coalesce(c.publicationRevision, 0) AS revision,
          c.publicationKey AS key, c.publicationContent AS content, c.publicationDraft AS draft
        """, Map.of("id", id, "owner", owner.getUser().getUsername()), owner);
    return publicationRecord(result);
  }

  /** One indexed read against the committed context. Deletion or revocation removes the key. */
  public String guestTwinPublication(String key) {
    var result = executeStandaloneQuery("""
        MATCH (c:Context {publicationKey:$key})
        WHERE NOT coalesce(c.deploymentPending, false)
          AND (c.templateDeadline IS NULL OR c.templateDeadline > timestamp())
        RETURN c.publicationContent AS content
        """, Map.of("key", key), null);
    if (result == null) throw new KlabStorageException("Publication storage unavailable");
    return result.records().isEmpty() ? null : result.records().getFirst().get("content").asString(null);
  }

  public TwinPublicationRecord updateTwinPublication(
      String id, UserScope owner, long revision, String content) {
    var result = executeStandaloneQuery("""
        MATCH (c:Context {id:$id, user:$owner})
        WHERE NOT coalesce(c.deploymentPending, false)
          AND (c.templateDeadline IS NULL OR c.templateDeadline > timestamp())
        SET c.publicationRevision = coalesce(c.publicationRevision, 0)
        WITH c WHERE c.publicationRevision = $revision
        SET c.publicationRevision = c.publicationRevision + 1,
          c.publicationKey = CASE WHEN $active THEN coalesce(c.publicationKey, $key) END,
          c.publicationContent = CASE WHEN $active THEN $content END
        CREATE (:TwinPublicationEvent {twinId:$id, actor:$owner, time:timestamp(),
          revision:c.publicationRevision, action:CASE WHEN $active THEN 'PUBLISHED' ELSE 'REVOKED' END})
        RETURN c.publicationRevision AS revision,
          c.publicationKey AS key, c.publicationContent AS content, c.publicationDraft AS draft
        """, Map.of("id", id, "owner", owner.getUser().getUsername(), "revision", revision,
            "active", content != null, "content", content == null ? "" : content,
            "key", "published-" + UUID.randomUUID().toString().replace("-", "")), owner);
    return publicationRecord(result);
  }

  private static TwinPublicationRecord publicationRecord(EagerResult result) {
    if (result == null) throw new KlabStorageException("Publication storage unavailable");
    if (result.records().isEmpty()) return null;
    var row = result.records().getFirst();
    return new TwinPublicationRecord(row.get("revision").asLong(), row.get("key").asString(null),
        row.get("content").asString(null), row.get("draft").asString(null));
  }

  public enum TwinGraphKind {
    DATAFLOW("Dataflow", "HAS_DATAFLOW", "HAS_CHILD",
        "(source:Dataflow OR source:Actuator) AND target:Actuator"),
    PROVENANCE("Provenance", "HAS_PROVENANCE", "HAS_CHILD|TRIGGERED|BY_AGENT|HAS_PLAN", """
        (source:Provenance AND type(link) = 'HAS_CHILD' AND target:Activity)
        OR (source:Activity AND (
          (type(link) IN ['HAS_CHILD','TRIGGERED'] AND target:Activity)
          OR (type(link) = 'BY_AGENT' AND target:Agent)
          OR (type(link) = 'HAS_PLAN' AND target:Actuator)
        ))
        OR (source:Actuator AND type(link) = 'HAS_CHILD' AND target:Actuator)
        """);

    private final String rootLabel;
    private final String rootLink;
    private final String links;
    private final String step;

    TwinGraphKind(String rootLabel, String rootLink, String links, String step) {
      this.rootLabel = rootLabel;
      this.rootLink = rootLink;
      this.links = links;
      this.step = step;
    }
  }

  public record TwinGraphNode(String id, String name, String kind, String detail,
      FlowChart openEO) {
    public TwinGraphNode(String id, String name, String kind, String detail) {
      this(id, name, kind, detail, null);
    }
  }

  static FlowChart openEOChart(String dataJson) {
    if (dataJson == null) return null;
    try {
      return OpenEOProcessGraph.chart(Utils.Json.parseObject(dataJson, Parameters.class));
    } catch (RuntimeException ignored) {
      return null;
    }
  }

  public record TwinGraphLink(String id, String source, String target, String kind) {}

  public record TwinGraph(String root, List<TwinGraphNode> nodes, List<TwinGraphLink> links,
                          boolean truncated) {}

  private static final int TWIN_GRAPH_NODES = 150;
  private static final int TWIN_GRAPH_LINKS = 400;

  /** A bounded projection of the committed graph. It never reopens a Runtime context. */
  public TwinGraph getTwinGraph(String twinId, TwinGraphKind kind, Scope scope) {
    var result = executeStandaloneQuery(
        """
        MATCH (c:Context {id:$id})-[:%s]->(root:%s)
        OPTIONAL MATCH (c)-[:INHERITS]->(parent:TemplateBase)-[:%s]->(base:%s)
        CALL (root, base, parent) {
          UNWIND [root,base] AS origin
          WITH origin, parent WHERE origin IS NOT NULL
          MATCH path = ANY (origin)
            ((source)-[link:%s]->(target)
              WHERE (%s)
                AND (target:Agent OR coalesce(target.ownerContextId,target.`im:context-id`,$id) IN [$id,parent.id]))+
            (node)
          WHERE node <> origin
          WITH node, min(length(path)) AS hops, head(collect(last(relationships(path)))) AS incoming
          ORDER BY hops, elementId(node)
          LIMIT $nodeLimit
          RETURN collect({node:node, incoming:incoming}) AS descendants
        }
        WITH root, base, descendants, descendants[..$nodeLimit - 1] AS visible
        WITH root, base, size(descendants) >= $nodeLimit AS moreNodes,
          [root] + [item IN visible | item.node] AS nodes,
          [item IN visible | item.incoming] AS treeLinks
        CALL (root, base, nodes, treeLinks) {
          UNWIND nodes + [base] AS source
          MATCH (source)-[link:%s]->(target)
          WHERE target IN nodes AND (%s)
          WITH CASE WHEN source=base THEN root ELSE source END AS source,
            target, link, link IN treeLinks AS primary
          ORDER BY primary DESC, elementId(source), elementId(target), elementId(link)
          LIMIT $linkSample
          RETURN collect({id:elementId(link), source:elementId(source), target:elementId(target),
            kind:type(link)}) AS links
        }
        RETURN elementId(root) AS root,
          [node IN nodes | {id:elementId(node),
            name:substring(coalesce(node.name,node.observable,node.type,toString(node.id)),0,100),
            kind:head([label IN labels(node) WHERE label IN ['Dataflow','Provenance','Actuator','Activity','Agent']]),
            detail:substring(coalesce(node.type,node.observable,''),0,160),
            actuatorData: CASE WHEN $dataflow AND node:Actuator
              AND node.dataJson CONTAINS $openEOKey THEN node.dataJson ELSE null END}] AS nodes,
          links[..$linkLimit] AS links, moreNodes OR size(links) > $linkLimit AS truncated
        """.formatted(kind.rootLink, kind.rootLabel, kind.rootLink, kind.rootLabel,
            kind.links, kind.step, kind.links, kind.step),
        Map.of("id", twinId, "nodeLimit", TWIN_GRAPH_NODES,
            "linkLimit", TWIN_GRAPH_LINKS, "linkSample", TWIN_GRAPH_LINKS + 1,
            "dataflow", kind == TwinGraphKind.DATAFLOW, "openEOKey", OpenEOProcessGraph.DATA_KEY), scope);
    if (result == null) throw new KlabStorageException("The twin graph is unavailable");
    if (result.records().isEmpty()) return new TwinGraph(null, List.of(), List.of(), false);
    var row = result.records().getFirst();
    return new TwinGraph(row.get("root").asString(),
        row.get("nodes").asList(node -> new TwinGraphNode(node.get("id").asString(),
            node.get("name").asString(node.get("kind").asString()), node.get("kind").asString(),
            node.get("detail").asString(), openEOChart(node.get("actuatorData").asString(null)))),
        row.get("links").asList(link -> new TwinGraphLink(link.get("id").asString(),
            link.get("source").asString(), link.get("target").asString(), link.get("kind").asString())),
        row.get("truncated").asBoolean());
  }

  /** Lightweight outgoing containment edges, without materializing observations or their data. */
  public List<TwinTreeRow> getTwinTree(String twinId, Long parentId, Scope scope) {
    var params = new HashMap<String, Object>();
    params.put("id", twinId);
    params.put("parent", parentId);
    var result = executeStandaloneQuery(
        (parentId == null
                ? "MATCH (:Context {id:$id})-[:INHERITS*0..1]->(ctx) WITH ctx,ctx AS parent "
                : """
                  MATCH (:Context {id:$id})-[:INHERITS*0..1]->(ctx), (subject {id:$parent})
                  WHERE (subject:Cohort OR subject:Observation)
                    AND coalesce(subject.ownerContextId,subject.`im:context-id`,ctx.id)=ctx.id
                    AND EXISTS { MATCH (ctx)-[:HAS_CHILD|HAS_MEMBER|HAS_FOCUS*1..]->(subject) }
                  OPTIONAL MATCH (own:Context {id:$id})-[:HAS_FOCUS]->(focus:SandboxFocus {focusId:$parent})
                  UNWIND [subject,focus] AS parent
                  WITH parent, CASE WHEN parent=focus THEN own ELSE ctx END AS ctx
                  """)
            + """
              MATCH (parent)-[:HAS_CHILD|HAS_MEMBER]->(child)
              WHERE (child:Cohort OR child:Observation) AND coalesce(child.klabCurrent,true)
                AND coalesce(child.ownerContextId,child.`im:context-id`,ctx.id)=ctx.id
              RETURN DISTINCT toString(child.id) AS id, coalesce(child.name,child.observable,toString(child.id)) AS name,
                CASE WHEN child:Cohort THEN 'cohort' ELSE 'observation' END AS kind
              ORDER BY name,id LIMIT 2001
              """, params, scope);
    if (result == null) throw new KlabStorageException("The observation tree is unavailable");
    return result.records().stream().map(row -> new TwinTreeRow(
        row.get("id").asString(), parentId == null ? null : parentId.toString(),
        row.get("name").asString(), row.get("kind").asString())).toList();
  }

  public List<TwinTreeRow> searchTwinTree(String twinId, String text, Scope scope) {
    var result = executeStandaloneQuery(
        """
        MATCH (:Context {id:$id})-[:INHERITS*0..1]->(ctx)-[:HAS_CHILD|HAS_MEMBER|HAS_FOCUS*1..]->(child)
        WHERE (child:Cohort OR child:Observation) AND coalesce(child.klabCurrent,true)
          AND coalesce(child.ownerContextId,child.`im:context-id`,ctx.id)=ctx.id
          AND (toLower(coalesce(child.name,'')) CONTAINS toLower($text)
            OR toLower(coalesce(child.observable,'')) CONTAINS toLower($text))
        RETURN DISTINCT toString(child.id) AS id, coalesce(child.name,child.observable,toString(child.id)) AS name,
          CASE WHEN child:Cohort THEN 'cohort' ELSE 'observation' END AS kind
        ORDER BY name,id LIMIT 101
        """, Map.of("id", twinId, "text", text), scope);
    if (result == null) throw new KlabStorageException("The observation search is unavailable");
    return result.records().stream().map(row -> new TwinTreeRow(
        row.get("id").asString(), null, row.get("name").asString(), row.get("kind").asString())).toList();
  }

  private static final String TWIN_CURRENT_OBSERVATION = """
        MATCH (:Context {id:$id})-[:INHERITS*0..1]->(ctx), (observation:Observation {id:$observation})
        WHERE coalesce(observation.klabCurrent,true)
          AND coalesce(observation.ownerContextId,observation.`im:context-id`,ctx.id)=ctx.id
          AND EXISTS { MATCH (ctx)-[:HAS_CHILD|HAS_MEMBER|HAS_FOCUS*1..]->(observation) }
        """;

  /** Inspect one committed observation without restoring its semantics or reading its values. */
  @SuppressWarnings("unchecked")
  public TwinObservationDetails getTwinObservationDetails(
      String twinId, long observationId, Scope scope, boolean includeMetadata) {
    var result = executeStandaloneQuery(
        TWIN_CURRENT_OBSERVATION + """
        OPTIONAL MATCH (observation)-[:HAS_GEOMETRY]->(geometry:Geometry)
        OPTIONAL MATCH (observation)-[:PERCEIVES_GEOMETRY]->(perceived:Geometry)
        RETURN DISTINCT observation.urn AS urn, observation.observable AS observable,
          observation.semantictype AS type, coalesce(observation.resolved,false) AS resolved,
          EXISTS { MATCH (observation)-[:HAS_DATA]->() } AS hasValues,
          ctx.id <> $id AS inherited,
          geometry.definition AS geometry, perceived.definition AS perceived,
          CASE WHEN $includeMetadata THEN observation.metadata ELSE null END AS metadata
        """, Map.of("id", twinId, "observation", observationId, "includeMetadata", includeMetadata), scope);
    if (result == null || result.records().size() > 1) {
      throw new KlabStorageException("The observation details are unavailable");
    }
    if (result.records().isEmpty()) return null;
    var row = result.records().getFirst();
    var metadata = row.get("metadata").asString(null);
    return new TwinObservationDetails(row.get("urn").asString(null),
        row.get("observable").asString(null), row.get("type").asString(null),
        row.get("resolved").asBoolean(), row.get("hasValues").asBoolean(),
        row.get("geometry").asString(null), row.get("perceived").asString(null),
        metadata == null ? Map.of() : Utils.Json.parseObject(metadata, Map.class), row.get("inherited").asBoolean());
  }

  /** Read the current observation's own support without loading observation state or values. */
  public TwinObservationFootprint getTwinObservationFootprint(String twinId, long observationId, Scope scope) {
    var result = executeStandaloneQuery(
        TWIN_CURRENT_OBSERVATION + """
        OPTIONAL MATCH (observation)-[:HAS_GEOMETRY]->(geometry:Geometry)
        RETURN DISTINCT coalesce(observation.name,observation.observable,toString(observation.id)) AS name,
          observation.semantictype AS type, geometry.definition AS definition
        """, Map.of("id", twinId, "observation", observationId), scope);
    if (result == null || result.records().size() > 1) {
      throw new KlabStorageException("The observation geometry is unavailable");
    }
    if (result.records().isEmpty()) return null;
    var row = result.records().getFirst();
    var semanticType = row.get("type").asString(null);
    boolean quality = SemanticType.ALL_QUALITY_TYPES.stream().anyMatch(type -> type.name().equals(semanticType));
    return new TwinObservationFootprint(row.get("name").asString(), row.get("definition").asString(null), quality);
  }

  /** Load the storage owner only when the requested quality has durable data in this twin. */
  public Observation getTwinQualityObservation(String twinId, long observationId, Scope scope) {
    var result = executeStandaloneQuery(
        TWIN_CURRENT_OBSERVATION + """
        AND observation.semantictype IN $qualities
        AND EXISTS { MATCH (observation)-[:HAS_DATA]->() }
        MATCH (observation)-[:HAS_GEOMETRY]->(geometry:Geometry)
        RETURN DISTINCT observation, geometry.definition AS definition, ctx.id <> $id AS inherited
        """, Map.of("id", twinId, "observation", observationId,
            "qualities", SemanticType.ALL_QUALITY_TYPES.stream().map(SemanticType::name).toList()), scope);
    if (result == null || result.records().size() > 1) {
      throw new KlabStorageException("The quality data is unavailable");
    }
    if (result.records().isEmpty()) return null;
    var row = result.records().getFirst();
    var observation = restoreObservationProperties(row.get("observation"), scope);
    observation.setInherited(row.get("inherited").asBoolean(false));
    observation.setGeometry(Geometry.create(row.get("definition").asString()));
    return observation;
  }

  /** Read only the descriptors belonging to this observation in the already authorized twin. */
  public List<Storage.Shard> getTwinQualityShards(String twinId, long observationId, Scope scope) {
    var result = executeStandaloneQuery(
        TWIN_CURRENT_OBSERVATION + """
        MATCH (observation)-[:HAS_DATA]->(shard)
        WHERE coalesce(shard.ownerContextId,shard.`im:context-id`,ctx.id)=ctx.id
        RETURN DISTINCT shard, ctx.id AS origin
        """, Map.of("id", twinId, "observation", observationId), scope);
    if (result == null) throw new KlabStorageException("The quality shards are unavailable");
    var shards = adapt(result, Storage.Shard.class, scope);
    if (!shards.isEmpty()) {
      var origin = result.records().getFirst().get("origin").asString();
      if (!twinId.equals(origin))
        for (var shard : shards) ((ShardImpl) shard).templateOrigin(origin);
    }
    return shards;
  }

  private static final String TWIN_OBSERVERS = """
      MATCH (:Context {id:$id})-[:INHERITS*0..1]->(ctx)-[:HAS_CHILD]->(cohort:Cohort)-[:HAS_MEMBER]->(agent:Observation)
      WHERE agent.semantictype='AGENT' AND coalesce(agent.klabCurrent,true)
        AND coalesce(agent.ownerContextId,agent.`im:context-id`,ctx.id)=ctx.id
      """;

  public List<TwinObserver> getTwinObservers(String twinId, String defaultUrn, Scope scope) {
    var result = executeStandaloneQuery(
        TWIN_OBSERVERS + """
        RETURN DISTINCT toString(agent.id) AS id, coalesce(agent.name,agent.observable,toString(agent.id)) AS name,
          coalesce(cohort.name,cohort.observable,'Observers') AS cohort,
          coalesce(agent.urn=$defaultUrn,false) AS requesterDefault
        ORDER BY requesterDefault DESC, name, id
        """, Map.of("id", twinId, "defaultUrn", defaultUrn), scope);
    if (result == null) throw new KlabStorageException("The observer catalog is unavailable");
    return result.records().stream().map(row -> new TwinObserver(row.get("id").asString(),
        row.get("name").asString(), row.get("cohort").asString(),
        row.get("requesterDefault").asBoolean())).toList();
  }

  /** Return the selected agent's perceived geometry only. Null geometry represents an empty view. */
  public String getTwinObservedGeometry(String twinId, long observer, Scope scope) {
    var result = executeStandaloneQuery(
        TWIN_OBSERVERS + """
        AND agent.id=$observer
        OPTIONAL MATCH (agent)-[:PERCEIVES_GEOMETRY]->(geometry:Geometry)
        RETURN DISTINCT geometry.definition AS definition
        """, Map.of("id", twinId, "observer", observer), scope);
    if (result == null) throw new KlabStorageException("The observer geometry is unavailable");
    if (result.records().size() != 1) throw new IllegalArgumentException("Observer is not available in this twin");
    return result.records().getFirst().get("definition").asString(null);
  }

  /** Include private children when deciding whether a user can delete a session. */
  public record SessionTwinOwner(String id, String owner, String federationId) {}

  public List<SessionTwinOwner> getSessionTwinOwners(Collection<String> sessionIds, Scope scope) {
    if (sessionIds.isEmpty()) return List.of();
    var result = executeStandaloneQuery(
        """
        UNWIND $prefixes AS prefix
        MATCH (c:Context) WHERE c.id STARTS WITH prefix
          AND NOT substring(c.id, size(prefix)) CONTAINS '.'
        RETURN c.id AS id, c.user AS owner, c.sessionFederationId AS federationId
        """,
        Map.of("prefixes", sessionIds.stream().map(id -> id + ".").toList()), scope);
    if (result == null) throw new KlabStorageException("Cannot check the session's digital twins");
    return result.records().stream().map(row ->
        new SessionTwinOwner(row.get("id").asString(), row.get("owner").asString(null),
            row.get("federationId").asString(null))).toList();
  }

  /** A small projection for the web catalog, with the same ACL check as reconnect. */
  public List<DashboardTwin> getDashboardTwins(String id, UserScope user) {
    var params = dashboardVisibilityParameters(user);
    params.put("singleTwin", id != null);
    if (id != null) params.put("id", id);
    var result = executeStandaloneQuery(
        (id == null ? "MATCH (c:Context) " : "MATCH (c:Context {id: $id}) ")
            + """
              WHERE coalesce(c.deploymentPending, false) = false
                AND (c.templateDeadline IS NULL OR c.templateDeadline > timestamp()) AND
                (c.user = $user OR any(grant IN $grants WHERE grant IN split(coalesce(c.rights, ''), ',')))
              RETURN c.id AS id, c.name AS name, c.description AS description,
                c.expiration AS persistence, c.user AS user, c.rights AS rights,
                c.sessionFederationId AS federationId, c.lastUpdate AS lastUpdate,
                CASE WHEN $singleTwin THEN c.deploymentGeometry END AS deploymentGeometry,
                CASE WHEN $singleTwin THEN c.templateId END AS templateId
              ORDER BY name, id
              """, params, user);
    if (result == null) throw new KlabStorageException("Digital twin catalog is unavailable");
    var twins = new ArrayList<DashboardTwin>();
    for (var row : result.records()) {
      var properties = row.asMap();
      if (dashboardVisible(properties, user)) {
        var lastUpdate = row.get(GraphModel.Fields.LAST_UPDATE);
        twins.add(new DashboardTwin(row.get("id").asString(), row.get("name").asString(""),
            row.get("description").asString(""), Persistence.valueOf(row.get("persistence").asString()),
            row.get("user").asString(), row.get("federationId").asString(null),
            lastUpdate.isNull() ? null : lastUpdate.asLong(),
            row.get("deploymentGeometry").asString(null), row.get("templateId").asString(null)));
      }
    }
    return twins;
  }

  /** Read only the idle timestamps for the requested twins, and recheck their current ACLs. */
  public Map<String, Long> getDashboardIdleTimes(List<String> ids, UserScope user) {
    if (ids.isEmpty()) return Map.of();
    var params = dashboardVisibilityParameters(user);
    params.put("ids", ids);
    var result = executeStandaloneQuery(
        """
        MATCH (c:Context) WHERE c.id IN $ids
          AND (c.user = $user OR any(grant IN $grants WHERE grant IN split(coalesce(c.rights, ''), ',')))
        RETURN c.id AS id, c.user AS user, c.rights AS rights, c.lastUpdate AS lastUpdate
        """, params, user);
    if (result == null) throw new KlabStorageException("Digital twin idle times are unavailable");
    long now = System.currentTimeMillis();
    var idleTimes = new HashMap<String, Long>();
    for (var row : result.records()) {
      if (dashboardVisible(row.asMap(), user)) {
        var lastUpdate = row.get(GraphModel.Fields.LAST_UPDATE);
        idleTimes.put(row.get("id").asString(), lastUpdate.isNull() ? null : Math.max(0, now - lastUpdate.asLong()));
      }
    }
    return idleTimes;
  }

  private static Map<String, Object> dashboardVisibilityParameters(UserScope user) {
    var grants = new ArrayList<String>();
    grants.add("*");
    var params = new HashMap<String, Object>();
    params.put("user", null);
    if (user != null) {
      params.put("user", user.getUser().getUsername());
      grants.add(user.getUser().getUsername());
      user.getUser().getGroups().forEach(group -> grants.add(group.getName()));
    }
    params.put("grants", grants);
    return params;
  }

  private static boolean dashboardVisible(Map<String, Object> properties, UserScope user) {
    return user == null ? persistedContextRights(properties).isPublic()
        : authorizesPersistedContext(properties, user);
  }

  public record TwinParticipation(long contributors, Set<String> recentUsers) {}

  /** Aggregate committed provenance for the caller's already authorized context IDs. */
  public Map<String, TwinParticipation> getTwinParticipation(List<String> contextIds, UserScope scope) {
    if (contextIds.isEmpty()) return Map.of();
    var result = executeStandaloneQuery(
        """
        MATCH (ctx:Context) WHERE ctx.id IN $ids
        OPTIONAL MATCH (ctx)-[:HAS_PROVENANCE]->(:Provenance)
          -[:HAS_CHILD|TRIGGERED*1..]->(a:Activity)-[:BY_AGENT]->(u:Agent {type: 'USER'})
        RETURN ctx.id AS id,
          count(DISTINCT CASE WHEN a.outcome = 'SUCCESS' OR a.type = 'CONTEXT_INITIALIZATION'
                             THEN u.name END) AS contributors,
          collect(DISTINCT CASE WHEN coalesce(a.end, a.start) >= $since THEN u.name END) AS active
        """,
        Map.of("ids", contextIds, "since", System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(5)),
        scope);
    if (result == null) return Map.of();
    var counts = new HashMap<String, TwinParticipation>();
    for (var row : result.records()) {
      counts.put(row.get("id").asString(),
          new TwinParticipation(row.get("contributors").asLong(),
              Set.copyOf(row.get("active").asList(org.neo4j.driver.Value::asString))));
    }
    return counts;
  }

  static ResourcePrivileges persistedContextRights(Map<?, ?> context) {
    var encoded = context.get(GraphModel.Fields.RIGHTS);
    if (encoded == null) return ResourcePrivileges.empty();
    if (!(encoded instanceof String rights))
      throw new KlabStorageException("Invalid persisted context permissions");
    return ResourcePrivileges.create(rights);
  }

  static boolean authorizesPersistedContext(Map<?, ?> context, UserScope requester) {
    if (requester == null
        || requester.getUser() == null
        || requester.getUser().getUsername() == null) return false;
    return authorizesPersistedContext(context,requester.getUser().getUsername(),requester.getUser().getGroups());
  }

  static boolean authorizesPersistedContext(Map<?,?> context,String subject,
      Collection<org.integratedmodelling.klab.api.identities.Group> groups) {
    var owner = context.get(GraphModel.Fields.USER);
    return owner instanceof String username
        && !username.isBlank()
        && (username.equals(subject) || persistedContextRights(context).checkAuthorization(subject,groups));
  }

  /** Reload authority from storage rather than trusting a client's reconnect descriptor. */
  public DigitalTwin.Configuration getAuthorizedConfiguration(
      String contextId, UserScope requester) {
    if (contextId == null || requester == null) return null;
    var rows =
        adapt(
            query(
                "MATCH (c:"
                    + GraphModel.Labels.CONTEXT
                    + " {"
                    + GraphModel.Fields.ID
                    + ": $contextId}) RETURN c",
                Map.of("contextId", contextId),
                requester),
            Map.class,
            requester);
    for (var row : rows) {
      if (Boolean.TRUE.equals(row.get("deploymentPending"))
          || row.get("templateDeadline") instanceof Number deadline
              && deadline.longValue() <= System.currentTimeMillis()) return null;
      if (!authorizesPersistedContext(row, requester)) {
        throw new org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException(
            "Context is not accessible to the requesting user");
      }
      var configuration = DigitalTwin.Configuration.builder()
          .id(contextId)
          .behaviorUrn(Objects.toString(row.get("behaviorUrn"), null))
          .name(Objects.toString(row.get(GraphModel.Fields.NAME), contextId))
          .owner(row.get(GraphModel.Fields.USER).toString())
          .accessRights(persistedContextRights(row))
          .sessionFederationId(Objects.toString(row.get("sessionFederationId"), null))
          .serviceId(serviceId)
          .description(Objects.toString(row.get(GraphModel.Fields.DESCRIPTION), ""))
          .persistence(Persistence.valueOf(row.get(GraphModel.Fields.EXPIRATION).toString()))
          .worldviewCommitment(
              row.get("worldviewCommitment") == null
                  ? null
                  : Utils.Json.parseObject(
                      row.get("worldviewCommitment").toString(),
                      org.integratedmodelling.klab.api.knowledge.WorldviewCommitment.class))
          .gridAlignment(
              row.get("gridAlignment") == null
                  ? null
                  : Utils.Json.parseObject(
                      row.get("gridAlignment").toString(),
                      org.integratedmodelling.klab.api.digitaltwin.GridAlignment.class))
          .build()
          .validate(requester);
      restoreDeployment(configuration, row);
      return configuration;
    }
    return null;
  }

  private static void restoreDeployment(DigitalTwin.Configuration configuration, Map<?, ?> row) {
    if (row.get("deploymentSource") instanceof String source
          && configuration instanceof org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl impl) {
      impl.deploymentSource(Utils.Json.parseObject(source,
          org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.Source.class));
      if (row.get("deploymentTimeoutMinutes") instanceof Number minutes && minutes.longValue() > 0) {
        impl.setTimeout(minutes.longValue());
        impl.setTimeoutUnit(TimeUnit.MINUTES);
      }
    }
  }

  @Override
  public <T extends RuntimeAsset> Query<T> query(Class<T> resultClass, Scope scope) {
    return new KnowledgeGraphQuery<>(KnowledgeGraphQuery.AssetType.classify(resultClass)) {
      @Override
      public List<T> run(Scope scope) {
        return query(this, resultClass, scope);
      }
    };
  }

  @Override
  public List<String> getConfigurationHistory(Observation configuration, ContextScope scope) {
    if (scope == null
        || !Objects.equals(rootContextId, scope.getId())
        || scope.getCurrentTransaction() != null)
      throw new IllegalArgumentException(
          "Committed configuration history requires its owning context without a transaction");
    if (configuration == null
        || configuration.getId() <= 0
        || configuration.getObservable() == null
        || !configuration.getObservable().is(SemanticType.CONFIGURATION))
      throw new IllegalArgumentException("A committed configuration is required");
    var selected = new KnowledgeGraphQuery<Observation>(KnowledgeGraphQuery.AssetType.OBSERVATION);
    selected.where(
        GraphModel.Fields.ID, KnowledgeGraph.Query.Operator.EQUALS, configuration.getId());
    var statement = Neo4jQueryCompiler.compile(selected, rootContextId);
    if (!isOnline()) throw new KlabStorageException("Knowledge graph is unavailable");
    long observer = scope.getObserverId() == null ? 0 : scope.getObserverId();
    var focus = scope.getContextObservation();
    long focused = focus == null ? 0 : focus.getId();
    if (observer < 0 || focused < 0)
      throw new SecurityException("Configuration perspective is not durable");
    if (observer > 0) {
      var agent = scope.getObserver();
      if (agent == null
          || agent.getId() != observer
          || agent.getObservable() == null
          || !agent.getObservable().is(SemanticType.AGENT)
          || agent.getObservable().getSemantics().isCollective())
        throw new SecurityException("Selected observer is no longer accessible");
    }
    // Same context ownership visibility as normal graph queries, with explicit read routing.
    // No native write transaction, ID lock or receipt issuer is used by this diagnostic API.
    try (var session =
        driver.session(
            org.neo4j.driver.SessionConfig.builder()
                .withDefaultAccessMode(org.neo4j.driver.AccessMode.READ)
                .build())) {
      return session.executeRead(
          tx -> {
            var rows = tx.run(statement.cypher(), statement.parameters()).list();
            if (rows.size() != 1)
              throw new KlabStorageException("Configuration is missing, foreign or ambiguous");
            var node = rows.getFirst().get("n").asNode();
            if (configurationHistoryInteger(node.get(GraphModel.Fields.ID).asObject())
                != configuration.getId())
              throw new KlabStorageException("Configuration native identity is malformed");
            var owner = node.get(Queries.OWNER_CONTEXT).asString(null);
            if (owner != null && !rootContextId.equals(owner))
              throw new SecurityException("Configuration has another native owner");
            if (!Objects.equals(
                node.get(GraphModel.Fields.OBSERVABLE).asString(null),
                configuration.getObservable().getUrn()))
              throw new SecurityException(
                  "Configuration meaning differs from the committed observation");
            var metadata =
                Utils.Json.parseObject(node.get(GraphModel.Fields.METADATA).asString(), Map.class);
            var perspective = metadata.get("klab.configuration.perspective");
            if (!(perspective instanceof String encoded))
              throw new KlabStorageException("Configuration perspective is unavailable");
            var recorded = Utils.Json.parseObject(encoded, Map.class);
            if (observer < 0
                || focused < 0
                || !Objects.equals(recorded.get("contextId"), scope.getId())
                || configurationHistoryInteger(recorded.get("observerId")) != observer
                || configurationHistoryInteger(recorded.get("focusId")) != focused)
              throw new SecurityException(
                  "Configuration belongs to another observation perspective");
            var current = metadata.get("klab.configuration.current");
            if (!(current instanceof String text))
              throw new KlabStorageException("Configuration revision is unavailable");
            var revision = Utils.Json.parseObject(text, Map.class);
            if (configurationHistoryInteger(revision.get("observationId")) != configuration.getId()
                || configurationHistoryInteger(revision.get("number")) < 1)
              throw new KlabStorageException("Configuration revision targets another observation");
            var history = node.get("configurationHistory");
            if (history.isNull()) return List.<String>of();
            var values =
                history.asList(
                    value -> {
                      if (!(value.asObject() instanceof String))
                        throw new KlabStorageException("Malformed configuration history row");
                      return value.asString();
                    });
            return List.copyOf(values);
          });
    }
  }

  private static long configurationHistoryInteger(Object value) {
    if (!(value instanceof Byte
        || value instanceof Short
        || value instanceof Integer
        || value instanceof Long))
      throw new KlabStorageException(
          "Configuration history identity requires an exact integral value");
    return ((Number) value).longValue();
  }

  @Override
  public <T extends RuntimeAsset> List<T> query(
      Query<T> graphQuery, Class<T> resultClass, Scope scope) {
    if (!(graphQuery instanceof KnowledgeGraphQuery<?> query)) {
      throw new QueryException(
          QueryException.Code.UNSUPPORTED_QUERY, "Unsupported query representation");
    }
    if (!(scope instanceof ContextScope context)
        || !Objects.equals(rootContextId, context.getId())) {
      throw new QueryException(
          QueryException.Code.INVALID_QUERY, "Query requires the owning context scope");
    }
    return executeGraphRead(Neo4jQueryCompiler.compile(query, rootContextId, false, templateParentId), resultClass, context);
  }

  /** Discover kinds only. The consequence transaction still captures and validates native inputs. */
  public Map<Long, RuntimeAsset.Type> configurationCandidateTypes(
      Set<Long> ids, ContextScope scope) {
    if (scope == null || !Objects.equals(rootContextId, scope.getId())) {
      throw new QueryException(
          QueryException.Code.INVALID_QUERY, "Query requires the owning context scope");
    }
    if (ids.isEmpty()) return Map.of();
    if (!isOnline()) {
      throw new QueryException(
          QueryException.Code.BACKEND_UNAVAILABLE, "Knowledge graph is unavailable");
    }
    var statement = Neo4jQueryCompiler.configurationCandidates(ids, rootContextId, templateParentId);
    var kinds = new HashMap<Long, RuntimeAsset.Type>();
    try (var session = driver.session();
        var transaction = session.beginTransaction(
            TransactionConfig.builder().withTimeout(Duration.ofSeconds(30)).build())) {
      var rows = transaction.run(statement.cypher(), statement.parameters());
      while (rows.hasNext()) {
        var row = rows.next();
        var id = row.get("id").asLong();
        var labels = row.get("labels").asList(Value::asString);
        RuntimeAsset.Type kind = null;
        for (var type : CONFIGURATION_ASSET_TYPES) {
          if (labels.contains(getLabel(type))) {
            if (kind != null) throw new ConsequenceInputsChangedException();
            kind = type;
          }
        }
        if (kind == null || !ids.contains(id) || kinds.put(id, kind) != null)
          throw new ConsequenceInputsChangedException();
      }
      transaction.commit();
    }
    return kinds;
  }

  // Only persisted node kinds with positive numeric IDs can be commit candidates.
  private static final Set<RuntimeAsset.Type> CONFIGURATION_ASSET_TYPES =
      EnumSet.of(RuntimeAsset.Type.OBSERVATION, RuntimeAsset.Type.COHORT, RuntimeAsset.Type.ACTIVITY,
          RuntimeAsset.Type.ACTUATOR, RuntimeAsset.Type.AGENT, RuntimeAsset.Type.PLAN,
          RuntimeAsset.Type.DATA);

  /** Read committed classification provenance for a cohort with the normal query visibility rules. */
  public List<Activity> classificationActivities(Collection<Long> memberIds, ContextScope scope) {
    if (scope == null || !Objects.equals(rootContextId, scope.getId())) {
      throw new QueryException(
          QueryException.Code.INVALID_QUERY, "Query requires the owning context scope");
    }
    if (memberIds.isEmpty()) return List.of();
    return executeGraphRead(
        Neo4jQueryCompiler.classificationActivities(memberIds, rootContextId, templateParentId), Activity.class, scope);
  }

  private <T extends RuntimeAsset> List<T> executeGraphRead(
      Neo4jQueryCompiler.Statement statement, Class<T> resultClass, ContextScope scope) {
    if (!isOnline()) {
      throw new QueryException(
          QueryException.Code.BACKEND_UNAVAILABLE, "Knowledge graph is unavailable");
    }
    try (var session = driver.session();
        var transaction =
            session.beginTransaction(
                TransactionConfig.builder().withTimeout(Duration.ofSeconds(30)).build())) {
      var result = transaction.run(statement.cypher(), statement.parameters());
      var keys = result.keys();
      var records = result.list();
      var summary = result.consume();
      transaction.commit();
      EagerResult eager =
          new EagerResult() {
            public List<String> keys() {
              return keys;
            }

            public List<org.neo4j.driver.Record> records() {
              return records;
            }

            public org.neo4j.driver.summary.ResultSummary summary() {
              return summary;
            }
          };
      if (Link.class.isAssignableFrom(resultClass)) {
        var links = new ArrayList<T>();
        for (var record : records) {
          var relationship = record.get(0).asRelationship();
          var link = new LinkImpl();
          link.setRelationship(GraphModel.Relationship.valueOf(relationship.type()));
          link.setProperties(Parameters.create(relationship.asMap()));
          link.setSource(queryEndpoint(record.get(1), scope));
          link.setTarget(queryEndpoint(record.get(2), scope));
          link.setSequence(
              link.properties()
                  .get(
                      GraphModel.Fields.SEQUENCE,
                      link.properties().get(GraphModel.Fields.RANK, 0)));
          links.add((T) link);
        }
        return links;
      }
      return adapt(eager, resultClass, scope);
    } catch (QueryException e) {
      throw e;
    } catch (org.neo4j.driver.exceptions.ServiceUnavailableException e) {
      throw new QueryException(
          QueryException.Code.BACKEND_UNAVAILABLE, "Knowledge graph is unavailable", e);
    } catch (RuntimeException e) {
      throw new QueryException(
          QueryException.Code.EXECUTION_FAILED, "Knowledge graph query failed", e);
    }
  }

  private String localRoot(String id) {
    return templateParentId != null && (id.equals(templateParentId) || id.equals(templateParentId + ".DATAFLOW")
        || id.equals(templateParentId + ".PROVENANCE")) ? rootContextId + id.substring(templateParentId.length()) : id;
  }

  private String linkAnchor(String label, Map<String, Object> parameters) {
    if (templateParentId != null) {
      if (GraphModel.Labels.OBSERVATION.equals(label)) {
        parameters.put("child", rootContextId);
        return "MATCH (o:Observation {id:$id}) OPTIONAL MATCH (:Context {id:$child})-[:HAS_FOCUS]->"
            + "(f:SandboxFocus {focusId:$id}) UNWIND [o,f] AS n MATCH ";
      }
      if (GraphModel.Labels.CONTEXT.equals(label))
        return "MATCH (:Context {id:$id})-[:INHERITS*0..1]->(n) MATCH ";
      if (GraphModel.Labels.DATAFLOW.equals(label) || GraphModel.Labels.PROVENANCE.equals(label)) {
        parameters.put("parentRoot", templateParentId + "." + label.toUpperCase(Locale.ROOT));
        return "MATCH (n:{label}) WHERE n.id IN [$id,$parentRoot] MATCH ";
      }
    }
    return "MATCH (n:{label} {id:$id}) MATCH ";
  }

  private RuntimeAsset queryEndpoint(Value value, ContextScope scope) {
    var key = value.get(GraphModel.Fields.ID);
    if (templateParentId != null && key.isNull() && !value.get("focusId").isNull())
      key = value.get("focusId");
    if (key.type().name().equals("STRING")) {
      var id = localRoot(key.asString());
      if (id.equals(rootContextId)) return RuntimeAsset.CONTEXT_ASSET;
      if (id.equals(rootContextId + ".DATAFLOW")) return RuntimeAsset.DATAFLOW_ASSET;
      if (id.equals(rootContextId + ".PROVENANCE")) return RuntimeAsset.PROVENANCE_ASSET;
      throw new QueryException(QueryException.Code.UNSUPPORTED_QUERY, "Unsupported graph root");
    }
    var asset = getAsset(key.asLong(), scope, RuntimeAsset.class);
    if (asset == null)
      throw new QueryException(
          QueryException.Code.EXECUTION_FAILED, "Cannot materialize query endpoint");
    return asset;
  }

  /**
   * Return a much leaner structure optimized for web transfer and used when the assets may be
   * already cached at the requesting side. Linked to the KNOWLEDGE_GRAPH_GET_LINKS API endpoint.
   *
   * @param asset
   * @param direction
   * @param scope
   * @param relationship
   * @return
   */
  public Collection<LinkInfo> getLinkInfo(
      RuntimeAsset asset,
      GraphModel.Relationship.Direction direction,
      ContextScope scope,
      GraphModel.Relationship... relationship) {

    // works only on committed observations
    if (asset.getId() == -1) {
      return List.of();
    }

    // Build the most selective match possible: use the node label and its stored id
    var sourceLabel = getLabel(asset);
    var sourceKey = getId(asset);
    if (sourceKey == null) {
      return List.of();
    }
    var sourceId = asset.getId();

    // Relationship type filter
    String relTypeFilter = null;
    if (relationship != null && relationship.length > 0) {
      StringBuilder sb = new StringBuilder();
      for (int i = 0; i < relationship.length; i++) {
        if (i > 0) sb.append("|");
        sb.append(relationship[i].name());
      }
      relTypeFilter = sb.toString();
    }

    // Directional pattern
    String pattern;
    if (direction == GraphModel.Relationship.Direction.OUTGOING) {
      pattern = relTypeFilter == null ? "(n)-[r]->(m)" : "(n)-[r:" + relTypeFilter + "]->(m)";
    } else {
      pattern = relTypeFilter == null ? "(n)<-[r]-(m)" : "(n)<-[r:" + relTypeFilter + "]-(m)";
    }

    var parameters = new HashMap<String, Object>();
    parameters.put(GraphModel.Fields.ID, sourceKey);
    var ownership = readableAssetFilter("n", parameters) + readableAssetFilter("m", parameters)
        + " AND NOT type(r) IN ['INHERITS','HAS_FOCUS','WATCHES_COMPOSITION']";
    String query =
        (linkAnchor(sourceLabel, parameters)
                + pattern
                + " WHERE true" + ownership
                + (" RETURN type(r) AS "
                    + GraphModel.Fields.RTYPE
                    + ", properties(r) AS "
                    + GraphModel.Fields.RPROPS
                    + (templateParentId == null ? ", m.id" : ", coalesce(m.id,m.focusId)")
                    + " AS "
                    + GraphModel.Fields.MID))
            .replace("{label}", sourceLabel);

    var result = query(query, parameters, scope);
    if (result == null || result.records().isEmpty()) {
      return List.of();
    }

    List<LinkInfo> links = new ArrayList<>();
    for (var rec : result.records()) {
      String rtype = rec.get(GraphModel.Fields.RTYPE).asString();
      Map<String, Object> props = rec.get(GraphModel.Fields.RPROPS).asMap();

      var midValue = rec.get(GraphModel.Fields.MID);
      if (midValue.isNull()) {
        continue;
      }
      var oppositeId = transferId(midValue);
      if (oppositeId == null) {
        continue;
      }

      var link = new org.integratedmodelling.klab.api.data.impl.LinkInfoImpl();
      link.setType(GraphModel.Relationship.valueOf(rtype));
      Parameters<String> p = Parameters.create();
      if (props != null) {
        for (var e : props.entrySet()) {
          p.put(e.getKey(), e.getValue());
        }
      }
      link.setProperties(p);
      if (direction == GraphModel.Relationship.Direction.OUTGOING) {
        link.setSourceId(sourceId);
        link.setTargetId(oppositeId);
      } else {
        // The focal node is the target of an incoming relationship. Preserve the canonical
        // relationship orientation in the transfer object rather than the query's point of view.
        link.setSourceId(oppositeId);
        link.setTargetId(sourceId);
      }
      links.add(link);
    }

    return links;
  }

  /** Translate Neo4j's context-qualified IDs to the stable synthetic IDs used by clients. */
  private Long transferId(Value id) {
    if (id.type().name().equalsIgnoreCase("INTEGER")) {
      return id.asLong();
    }
    if (id.type().name().equalsIgnoreCase("STRING")) {
      var stringId = localRoot(id.asString());
      if (rootContextId.equals(stringId)) {
        return RuntimeAsset.CONTEXT_ASSET_ID;
      }
      if ((rootContextId + ".PROVENANCE").equals(stringId)) {
        return RuntimeAsset.PROVENANCE_ASSET_ID;
      }
      if ((rootContextId + ".DATAFLOW").equals(stringId)) {
        return RuntimeAsset.DATAFLOW_ASSET_ID;
      }
    }
    // LinkInfo carries long IDs, so string-keyed assets such as agents cannot use this endpoint.
    return null;
  }

  @Override
  public List<Observation> getScheduledObservations(ContextScope scope) {
    if (!Objects.equals(rootContextId, scope.getId())) {
      throw new KlabIllegalArgumentException("Scheduler registry requires its owning context");
    }
    var result =
        query(
            ("MATCH (c:"
                    + GraphModel.Labels.CONTEXT
                    + " {"
                    + GraphModel.Fields.ID
                    + ": $"
                    + GraphModel.Fields.CONTEXT_ID
                    + "})-[:"
                    + GraphModel.Relationship.HAS_CHILD.name()
                    + "|"
                    + GraphModel.Relationship.HAS_MEMBER.name()
                    + "*1..]->(o:"
                    + GraphModel.Labels.OBSERVATION
                    + ") ")
                + ("WHERE o.`"
                    + GraphModel.Fields.SCHEDULER_REGISTERED
                    + "` = true AND coalesce(o.klabCurrent,true)=true RETURN DISTINCT o"),
            Map.of(GraphModel.Fields.CONTEXT_ID, rootContextId),
            scope);
    if (result == null) {
      throw new KlabStorageException("Cannot restore scheduler registry for " + rootContextId);
    }
    return adapt(result, Observation.class, scope);
  }

  @Override
  public Collection<Link> getLinks(
      RuntimeAsset asset,
      GraphModel.Relationship.Direction direction,
      ContextScope scope,
      GraphModel.Relationship... relationship) {
    return links(asset, direction, scope, false, relationship);
  }

  /** The projection's issued inventory, not recursively executed AFFECTS sources, supplies
   * its members. Filter in Neo4j to avoid loading every participant on every scheduling pass. */
  public Collection<Link> projectionPrerequisites(Observation asset, ContextScope scope) {
    return links(asset, GraphModel.Relationship.Direction.INCOMING, scope, true,
        GraphModel.Relationship.AFFECTS);
  }

  private Collection<Link> links(
      RuntimeAsset asset,
      GraphModel.Relationship.Direction direction,
      ContextScope scope,
      boolean projection,
      GraphModel.Relationship... relationship) {

    List<Link> ret = new ArrayList<>();
    if (asset instanceof Observation observation && !isObservationCurrent(observation, scope))
      return ret;

    if (scope.getCurrentTransaction() != null
        && scope.getCurrentTransaction().assets().contains(asset)) {
      // this will never match an object coming from the network
      var types = EnumSet.noneOf(GraphModel.Relationship.class);
      if (relationship != null) {
        types.addAll(List.of(relationship));
      }
      ret.addAll(
          (direction == GraphModel.Relationship.Direction.OUTGOING
                  ? scope.getCurrentTransaction().outgoing(asset)
                  : scope.getCurrentTransaction().incoming(asset))
              .stream()
                  .filter(edge -> types.isEmpty() || types.contains(edge.type()))
                  .filter(
                      edge ->
                          !(edge.source() instanceof Observation source)
                              || isObservationCurrent(source, scope))
                  .filter(
                      edge ->
                          !(edge.target() instanceof Observation target)
                              || isObservationCurrent(target, scope))
                  .toList());
    }

    if (asset.getId() == -1) {
      return ret;
    }

    // Build the most selective match possible: use the node label and its stored id
    var sourceLabel = getLabel(asset);
    var idValue = getId(asset);

    // Relationship type filter
    String relTypeFilter = null;
    if (relationship != null && relationship.length > 0) {
      StringBuilder sb = new StringBuilder();
      for (int i = 0; i < relationship.length; i++) {
        if (i > 0) sb.append("|");
        sb.append(relationship[i].name());
      }
      relTypeFilter = sb.toString();
    }

    // Directional pattern
    String pattern =
        direction == GraphModel.Relationship.Direction.OUTGOING
            ? (relTypeFilter == null ? "(n)-[r]->(m)" : "(n)-[r:" + relTypeFilter + "]->(m)")
            : (relTypeFilter == null ? "(n)<-[r]-(m)" : "(n)<-[r:" + relTypeFilter + "]-(m)");

    var replaced =
        scope.getCurrentTransaction() == null
            ? Set.<Long>of()
            : scope.getCurrentTransaction().configurationParticipantReplacements();
    String replacementFilter =
        " WHERE (NOT n:Observation OR coalesce(n.klabCurrent,true)=true) AND (NOT m:Observation OR coalesce(m.klabCurrent,true)=true) "
            + (replaced.isEmpty()
                ? ""
                : " AND NOT((type(r)='EMERGED_FROM' AND "
                    + (direction == GraphModel.Relationship.Direction.OUTGOING ? "n" : "m")
                    + ".id IN $configurationReplacements) OR (type(r)='AFFECTS' AND r.role='configuration-input' AND "
                    + (direction == GraphModel.Relationship.Direction.OUTGOING ? "m" : "n")
                    + ".id IN $configurationReplacements)) ");
    var parameters = new HashMap<String, Object>();
    parameters.put(GraphModel.Fields.ID, idValue);
    if (!replaced.isEmpty()) parameters.put("configurationReplacements", List.copyOf(replaced));
    if (projection) replacementFilter += " AND (r.distributedInput IS NULL OR r.distributedInput = 'cohort') ";
    var ownership = readableAssetFilter("n", parameters) + readableAssetFilter("m", parameters)
        + " AND NOT type(r) IN ['INHERITS','HAS_FOCUS','WATCHES_COMPOSITION']";
    String query =
        (linkAnchor(sourceLabel, parameters)
                + pattern
                + replacementFilter
                + ownership
                + (" RETURN type(r) AS "
                    + GraphModel.Fields.RTYPE
                    + ", properties(r) AS "
                    + GraphModel.Fields.RPROPS
                    + (templateParentId == null ? ", m.id" : ", coalesce(m.id,m.focusId)")
                    + " AS "
                    + GraphModel.Fields.MID))
            .replace("{label}", sourceLabel);

    var result = query(query, parameters, scope);
    if (result == null || result.records().isEmpty()) {
      return ret;
    }

    for (var rec : result.records()) {
      String rtype = rec.get(GraphModel.Fields.RTYPE).asString();
      Map<String, Object> props = rec.get(GraphModel.Fields.RPROPS).asMap();
      // Target id is expected to be numeric in most cases; skip if not
      Object targetKeyObj;
      var value = rec.get(GraphModel.Fields.MID);
      if (value.isNull()) {
        continue;
      }
      if (value.type().name().equalsIgnoreCase("INTEGER")) {
        targetKeyObj = value.asLong();
      } else if (value.type().name().equalsIgnoreCase("STRING")) {
        // If IDs are strings for some node types, we cannot use the public get(long,...) method;
        // skip such links as per the method contract.
        continue;
      } else {
        continue;
      }

      long targetId = (Long) targetKeyObj;

      var link = new LinkImpl();
      link.setRelationship(GraphModel.Relationship.valueOf(rtype));
      Parameters<String> p = Parameters.create();
      if (props != null) {
        for (var e : props.entrySet()) {
          p.put(e.getKey(), e.getValue());
        }
      }
      link.setProperties(p);
      var targetAsset = projection && "cohort".equals(props.get("distributedInput"))
          ? cohortHeader(targetId, scope) : getAsset(targetId, scope, RuntimeAsset.class);
      // Selection direction does not change the orientation of the stored relationship.
      if (direction == GraphModel.Relationship.Direction.INCOMING) {
        link.setSource(targetAsset);
        link.setTarget(asset);
      } else {
        link.setSource(asset);
        link.setTarget(targetAsset);
      }
      ret.add(link);
    }

    return ret;
  }
}
