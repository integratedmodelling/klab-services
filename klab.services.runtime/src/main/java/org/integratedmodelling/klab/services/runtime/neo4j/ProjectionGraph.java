package org.integratedmodelling.klab.services.runtime.neo4j;

import java.net.URL;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.ToLongFunction;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.common.services.client.runtime.KnowledgeGraphQuery;
import org.integratedmodelling.klab.api.data.*;
import org.integratedmodelling.klab.api.data.impl.LinkImpl;
import org.integratedmodelling.klab.api.digitaltwin.*;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.provenance.Agent;
import org.integratedmodelling.klab.api.scope.*;
import org.integratedmodelling.klab.api.services.runtime.objects.ContextInfo;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Value;

/** Committed read view. Each query validates the viewer once per origin before reading local rows. */
public final class ProjectionGraph implements KnowledgeGraph {
  private final Driver driver;
  private final String context;
  private final ToLongFunction<UserScope> authorize;
  private final BiConsumer<UserScope,RetainedCalculations.Stored> authorizeResult;

  ProjectionGraph(Driver driver, String context, ToLongFunction<UserScope> authorize,
                  BiConsumer<UserScope,RetainedCalculations.Stored> authorizeResult) {
    this.driver = driver;
    this.context = context;
    this.authorize = authorize;
    this.authorizeResult = authorizeResult;
  }

  public static UnsupportedOperationException readOnly() {
    return new UnsupportedOperationException("This operation requires more than the read-only observation header profile");
  }

  @Override public <T extends RuntimeAsset> Query<T> query(Class<T> type, Scope scope) {
    return new KnowledgeGraphQuery<>(KnowledgeGraphQuery.AssetType.classify(type));
  }

  @Override public <T extends RuntimeAsset> List<T> query(Query<T> query, Class<T> type, Scope scope) {
    if (!(scope instanceof ContextScope viewer) || !context.equals(viewer.getId())
        || !(query instanceof KnowledgeGraphQuery<T> typed))
      throw new QueryException(QueryException.Code.INVALID_QUERY,"Expected a query in the composed context");
    var code = Neo4jQueryCompiler.compile(typed,context,true);
    var caller = viewer.getParentScope(Scope.Type.USER, UserScope.class);
    long revision = authorize.applyAsLong(caller);
    if (typed.getProjectionRevision() != null && typed.getProjectionRevision() != revision)
      throw new TwinComposition.Conflict("The requested projection revision is no longer active");
    record Page<R>(List<R> assets,List<RetainedCalculations.Stored> retained) {}
    try (var session = driver.session()) {
      var page = session.executeRead(tx -> {
        var result = tx.run(code.cypher(),code.parameters()).list(row -> {
          if (typed.getResultType() != KnowledgeGraphQuery.AssetType.LINK) return type.cast(asset(row.get(0),revision));
          var edge = row.get(0).asRelationship();
          var link = new LinkImpl(asset(row.get(1),revision),asset(row.get(2),revision),
              GraphModel.Relationship.valueOf(edge.type()));
          link.getProperties().putAll(edge.asMap());
          link.setSequence(edge.get("sequence").asInt(edge.get("rank").asInt(0)));
          return type.cast(link);
        });
        // A resnapshot or deletion racing a page invalidates the whole read, including an empty page.
        var active = tx.run("MATCH (c:KlabComposition {context:$context,state:'ACTIVE',revision:$revision}) WHERE "
            + CompositionLineage.VISIBLE + " RETURN c.calculationCount AS owned,c.leaves IS NOT NULL AND c.delegation IS NOT NULL AS nested",Map.of("context",context,"revision",revision));
        if (!active.hasNext()) throw new TwinComposition.Conflict("The authorized cut changed during the read");
        var state=active.single();
        boolean hasResults=state.get("owned").asInt(0)>0;
        if (result.isEmpty() && hasResults && exactObservation(typed)) {
          var owned=tx.run("""
              MATCH (c:KlabComposition {context:$context,state:'ACTIVE',revision:$cut,scientific:true}),
                    (o:KlabOwnedCalculation {context:$context,id:$id})-[:HAS_STORAGE_REVISION]->(r:KlabCalculationRevision)
              WHERE o.storageRevision=r.root AND r.grant=c.delegation AND o.pending IS NULL AND o.missing IS NULL AND c.historyGap IS NULL
              RETURN r.federationResult AS stored
              """,Map.of("context",context,"cut",revision,"id",typed.getId()));
          if (owned.hasNext()) {
            var stored=Utils.Json.parseObject(owned.single().get("stored").asString(),RetainedCalculations.Stored.class);
            return new Page<>(List.of(type.cast(stored.observation())),List.of(stored));
          }
        }
        if ((hasResults || state.get("nested").asBoolean()) && dependencyWalk(typed)) {
          boolean outgoing=typed.getSource()!=null;
          var endpoint=outgoing ? typed.getSource() : typed.getTarget();
          var selected=new LinkedHashMap<Long,RetainedCalculations.Stored>();
          var links=new ArrayList<>(result);
          // Project the very ports used for invalidation. An output with several named ports
          // needs one release check. Do not mix pending or revoked heads into graph traversal.
          String anchor=outgoing ? "i" : "o";
          var args=Map.<String,Object>of("context",context,"cut",revision,"id",endpoint.getId(),"urn",Objects.toString(endpoint.getUrn(),""));
          if (state.get("nested").asBoolean()) {
            // Different feeds can advance independently. Show an upstream port only when its
            // precise input head is present in this cut. No provider request per graph edge.
            var published=tx.run("""
                MATCH (o:KlabPublishedResult:KlabProjectedObservation {context:$context})
                UNWIND range(0,size(o.inputPorts)-1,4) AS k
                MATCH (i:KlabProjectionRecord:KlabProjectedObservation {context:$context,
                       origin:o.inputPorts[k],key:o.inputPorts[k+1]})
                WHERE i.storageRevision=o.inputPorts[k+2]
                """+" AND "+anchor+".id=$id AND ($urn='' OR "+anchor+".urn=$urn) "
                    +"RETURN i,o,o.inputPorts[k+3] AS port ORDER BY o.id,port",args);
            while (published.hasNext()) {
              var row=published.next();
              var link=new LinkImpl(asset(row.get("i"),revision),asset(row.get("o"),revision),GraphModel.Relationship.AFFECTS);
              link.getProperties().put(ProcessPlan.EDGE_ROLE,ProcessPlan.PREREQUISITE);
              link.getProperties().put("port",row.get("port").asString());
              links.add(type.cast(link));
            }
          }
          if (!hasResults) return new Page<>(links,List.of());
          var rows=tx.run("""
              MATCH (c:KlabComposition {context:$context,state:'ACTIVE',revision:$cut,scientific:true}),
                    (i:KlabProjectedObservation {context:$context})<-[b:FEDERATION_PORT]-(o:KlabOwnedCalculation {context:$context})
                    -[:HAS_STORAGE_REVISION]->(r:KlabCalculationRevision)
              WHERE o.storageRevision=r.root AND r.grant=c.delegation AND o.pending IS NULL AND o.missing IS NULL
                AND c.historyGap IS NULL AND i.storageRevision=b.revision
              """+" AND "+anchor+".id=$id AND ($urn='' OR "+anchor+".urn=$urn) "
                  +"RETURN i,o.id AS target,b.name AS port,r.federationResult AS stored ORDER BY target,port",args);
          while (rows.hasNext()) {
            var row=rows.next();
            var stored=selected.computeIfAbsent(row.get("target").asLong(), id ->
                Utils.Json.parseObject(row.get("stored").asString(),RetainedCalculations.Stored.class));
            var link=new LinkImpl(asset(row.get("i"),revision),stored.observation(),GraphModel.Relationship.AFFECTS);
            link.getProperties().put(ProcessPlan.EDGE_ROLE,ProcessPlan.PREREQUISITE);
            link.getProperties().put("port",row.get("port").asString());
            links.add(type.cast(link));
          }
          return new Page<>(links,List.copyOf(selected.values()));
        }
        return new Page<>(result,List.of());
      });
      for (var retained:page.retained()) authorizeResult.accept(caller,retained);
      return page.assets();
    }
  }

  private static boolean dependencyWalk(KnowledgeGraphQuery<?> query) {
    var endpoint=query.getSource()!=null ? query.getSource() : query.getTarget();
    return query.getResultType()==KnowledgeGraphQuery.AssetType.LINK && query.getId()<0
        && query.getType()==KnowledgeGraphQuery.QueryType.QUERY && endpoint!=null
        && (query.getSource()==null || query.getTarget()==null)
        && endpoint.getType()==KnowledgeGraphQuery.AssetType.OBSERVATION && endpoint.getId()!=null
        && (query.getRelationship()==null || query.getRelationship()==GraphModel.Relationship.AFFECTS)
        && query.getChildren().isEmpty() && query.getCriteria().isEmpty() && query.getAssetQueryCriteria().isEmpty()
        && query.getRelationshipSource()==null && query.getRelationshipTarget()==null
        && query.getRelationshipQueryCriteria().isEmpty() && query.getOrdering().isEmpty()
        && query.getOffset()==0 && query.getLimit()<0;
  }

  private static boolean exactObservation(KnowledgeGraphQuery<?> query) {
    return query.getResultType()==KnowledgeGraphQuery.AssetType.OBSERVATION && query.getId()>0
        && query.getProjectionRevision()==null
        && query.getType()==KnowledgeGraphQuery.QueryType.QUERY && query.getSource()==null && query.getTarget()==null
        && query.getChildren().isEmpty() && query.getCriteria().isEmpty() && query.getAssetQueryCriteria().isEmpty()
        && query.getRelationship()==null && query.getRelationshipSource()==null && query.getRelationshipTarget()==null
        && query.getRelationshipQueryCriteria().isEmpty() && query.getOffset()==0 && query.getLimit()!=0;
  }

  private RuntimeAsset asset(Value node, long revision) {
    if (node.get("originId").isNull()) {
      var id = node.get("id").asString();
      if (id.equals(context + ".PROVENANCE")) return RuntimeAsset.PROVENANCE_ASSET;
      if (id.equals(context + ".DATAFLOW")) return RuntimeAsset.DATAFLOW_ASSET;
      return RuntimeAsset.CONTEXT_ASSET;
    }
    var result = new ObservationImpl();
    result.setId(node.get("id").asLong());
    result.setUrn(node.get("urn").asString());
    result.setName(node.get("name").asString(null));
    result.setParentId(node.get("parentId").asLong());
    result.setChildrenCount(node.get("childrenCount").asInt());
    result.setStorageRevision(node.get("storageRevision").asString(null));
    result.setResolvedCoverage(node.get("resolvedCoverage").asDouble(0));
    if (!node.get("observable").isNull()) {
      var observable = new ObservableImpl();
      observable.setUrn(node.get("observable").asString());
      var semantics = new ConceptImpl();
      if (!node.get("semantictype").isNull())
        semantics.setType(EnumSet.of(SemanticType.valueOf(node.get("semantictype").asString())));
      observable.setSemantics(semantics);
      if (!node.get("type").isNull()) observable.setArtifactType(
          org.integratedmodelling.klab.api.knowledge.Artifact.Type.valueOf(node.get("type").asString()));
      result.setObservable(observable);
    }
    result.getMetadata().put("federation.origin",node.get("origin").asString());
    result.getMetadata().put("federation.originId",node.get("originId").asLong());
    result.getMetadata().put("federation.projectionRevision",revision);
    if (!node.get("originUrn").isNull()) result.getMetadata().put("federation.originUrn",node.get("originUrn").asString());
    return result;
  }

  @Override public <T extends RuntimeAsset> T getAsset(long id, Scope scope, Class<T> type) {
    return query(query(type,scope).id(id),type,scope).stream().findFirst().orElse(null);
  }
  @Override public <T extends RuntimeAsset> T getAsset(String urn, Scope scope, Class<T> type) {
    return query(query(type,scope).where("urn",Query.Operator.EQUALS,urn),type,scope).stream().findFirst().orElse(null);
  }
  @Override public boolean isObservationCurrent(Observation observation, ContextScope scope) {
    return observation != null && getAsset(observation.getId(),scope,Observation.class) != null;
  }
  @Override public Collection<Link> getLinks(RuntimeAsset asset, GraphModel.Relationship.Direction direction,
                                          ContextScope scope, GraphModel.Relationship... types) {
    var q = query(Link.class,scope);
    if (direction == GraphModel.Relationship.Direction.OUTGOING) q.source(asset); else q.target(asset);
    if (types.length == 1) q.along(types[0]);
    var links = query(q,Link.class,scope);
    return types.length <= 1 ? links : links.stream().filter(link -> Arrays.asList(types).contains(link.type())).toList();
  }
  @Override public RuntimeAsset scope() { return RuntimeAsset.CONTEXT_ASSET; }
  @Override public boolean isOnline() { return true; }
  @Override public Transaction createTransaction(ContextScope scope) { throw readOnly(); }
  @Override public void deleteContext() { throw readOnly(); }
  @Override public void clear() { throw readOnly(); }
  @Override public Agent user() { throw readOnly(); }
  @Override public Agent klab() { throw readOnly(); }
  @Override public RuntimeAsset provenance() { return RuntimeAsset.PROVENANCE_ASSET; }
  @Override public RuntimeAsset dataflow() { return RuntimeAsset.DATAFLOW_ASSET; }
  @Override public List<ContextInfo> getExistingContexts(UserScope scope) { throw readOnly(); }
  @Override public void deleteContext(ContextInfo info, ServiceScope scope) { throw readOnly(); }
  @Override public Agent requireAgent(String name) { throw readOnly(); }
  @Override public KnowledgeGraph contextualize(DigitalTwin.Configuration configuration, UserScope scope) { throw readOnly(); }
  @Override public KnowledgeGraph merge(URL other) { throw readOnly(); }
  @Override public List<ContextInfo> getContextInfo(Scope scope) { throw readOnly(); }
  @Override public void shutdown() {}
}
