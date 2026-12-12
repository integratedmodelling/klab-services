package org.integratedmodelling.klab.services.runtime.neo4j;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.SemanticEvidenceBinding;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest;
import org.integratedmodelling.klab.api.services.runtime.objects.*;
import org.integratedmodelling.klab.common.data.impl.ShardImpl;
import org.neo4j.driver.Driver;
import org.neo4j.driver.TransactionContext;

/** Native graph and immutable storage meet at this publication boundary on the fixed host. */
public final class RetainedCalculations {
  public record Stored(SourceValues.ResultVersion version,UUID grant,List<FixedHostCompositions.HistoricalRevision> sources,
                       ObservationImpl header) {
    public ObservationImpl observation() {
      if (header!=null) return detachedHeader(header,version.revision());
      // Receipts written before the native header was stored still have the admitted meaning, unit and support.
      var evidence=version.evidence();
      var meaning=new org.integratedmodelling.common.knowledge.ConceptImpl();
      meaning.setUrn(evidence.admission().observable());
      meaning.setType(java.util.EnumSet.of(org.integratedmodelling.klab.api.knowledge.SemanticType.QUALITY));
      var observable=new org.integratedmodelling.common.knowledge.ObservableImpl();
      observable.setSemantics(meaning); observable.setUrn(meaning.getUrn());
      observable.setArtifactType(org.integratedmodelling.klab.api.knowledge.Artifact.Type.NUMBER);
      observable.setDescriptionType(org.integratedmodelling.klab.api.knowledge.Contextualization.MEASURE);
      observable.setUnit(new org.integratedmodelling.klab.api.data.mediation.impl.UnitImpl(version.unit()));
      var result=new ObservationImpl();
      result.setObservable(observable); result.setId(version.observationId()); result.setUrn(evidence.context()+"."+result.getId());
      result.setParentId(evidence.admission().focus()); result.setResolvedCoverage(1); result.setStorageRevision(version.revision());
      result.setGeometry(Geometry.create(evidence.ports().getFirst().evidence().production().support()));
      return result;
    }
  }

  private static ObservationImpl detachedHeader(ObservationImpl observation,String revision) {
    var copy=(ObservationImpl)org.integratedmodelling.klab.api.knowledge.observation.Observation.forTransport(observation);
    copy.setStorageRevision(revision);
    return copy;
  }
  public record Head(String root,Stored sameOperation,boolean pending) {}
  private static final String INTENT = "MATCH (c:KlabComposition {context:$context,principal:$principal}) ";
  private static final String ACTIVE = "WITH c WHERE c.state='ACTIVE' AND c.homeHost=$host AND c.scientific=true AND c.fence IS NULL AND "
      + CompositionLineage.VISIBLE;
  private final Driver driver;
  private final String host;

  private final FixedHostCompositions.Notifications notifications;

  RetainedCalculations(Driver driver,String host,FixedHostCompositions.Notifications notifications) {
    this.notifications = notifications;
    this.driver = driver;
    this.host = Objects.requireNonNull(host);
  }

  private Map<String,Object> parameters(String context,String principal) {
    var args = new HashMap<String,Object>();
    args.put("context",context); args.put("principal",principal); args.put("host",host);
    return args;
  }

  private static void lock(TransactionContext tx,Map<String,Object> args) {
    if (!tx.run(INTENT+"SET c.state=c.state "+ACTIVE+"AND c.delegation=$grant AND c.revision=$cut RETURN c.context",args).hasNext())
      throw new TwinComposition.Conflict("The scientific host, grant or cut changed before publication");
  }

  /** Materialize the authority-identified study area selected by both owners; its C-local identity survives retries. */
  public ObservationImpl studyArea(String context,String principal,UUID grant,SourceValues.VerifiedInputs inputs,SourceValues.AuthorityIdentity identity) {
    var args = parameters(context,principal);
    args.put("cut",inputs.projectionRevision()); args.put("grant",grant.toString());
    args.put("site",Utils.Json.asString(identity));
    var first = inputs.ports().getFirst().evidence();
    args.put("meaning",first.bearer().observable()); args.put("support",first.production().support());
    var parents = inputs.ports().stream().map(p -> {
      var source = p.evidence(); var bearer = source.bearer();
      if (bearer==null || !Objects.equals(identity,source.bearerIdentity()) || !first.bearer().observable().equals(bearer.observable()))
        throw new TwinComposition.Conflict("The source bearers require a common interpretation");
      return Map.of("origin",source.twin()+"/"+source.generation(),"key","o:"+bearer.id(),"urn",bearer.urn());
    }).distinct().toList();
    if (parents.stream().map(parent -> parent.get("origin")).distinct().count()!=parents.size())
      throw new TwinComposition.Conflict("Choose one authority-identified bearer per contributing source");
    args.put("parents",parents);
    try (var session=driver.session()) {
      long id=session.executeWrite(tx -> {
        lock(tx,args);
        var known=tx.run("""
            MATCH (s:KlabStudyArea {context:$context,site:$site}) RETURN s.id AS id,s.observable AS meaning
            """,args);
        long local;
        if (known.hasNext()) {
          var row=known.single();
          if (!args.get("meaning").equals(row.get("meaning").asString())) throw new TwinComposition.Conflict("The study area meaning changed");
          local=row.get("id").asLong();
        } else {
          local=RuntimeAssetSequence.reserve(tx,1);
          args.put("id",local);
          tx.run("""
              CREATE (s:Observation:KlabStudyArea {context:$context,site:$site,id:$id,ownerContextId:$context,
                urn:$context+'.'+toString($id),observable:$meaning,semantictype:'SUBJECT',geometry:$support})
              """,args).consume();
        }
        args.put("id",local);
        long mapped=tx.run("""
            MATCH (s:KlabStudyArea {context:$context,id:$id})
            UNWIND $parents AS p MATCH (r:KlabProjectedObservation {context:$context,origin:p.origin,key:p.key,
              originUrn:p.urn,observable:$meaning}) MERGE (s)-[:FEDERATION_BEARER]->(r) RETURN count(r) AS n
            """,args).single().get("n").asLong();
        if (mapped!=parents.size()) throw new TwinComposition.Conflict("The selected source bearers are no longer visible");
        return local;
      });
      var focus=new ObservationImpl();
      focus.setId(id); focus.setUrn(context+"."+id); focus.setGeometry(Geometry.create(first.production().support()));
      var meaning=new org.integratedmodelling.common.knowledge.ObservableImpl();
      meaning.setUrn(first.bearer().observable());
      focus.setObservable(meaning);
      return focus;
    }
  }

  public static String definition(SourceValues.Output out) {
    var calc=out.calculation(); var inputs=calc.inputs();
    var ports=inputs.ports().stream().sorted(java.util.Comparator.comparing(SourceValues.Port::name))
        .map(p -> List.of(p.name(),p.observationId())).toList();
    return SemanticValidationRequest.sourceHash(Utils.Json.asString(List.of(inputs.model(),inputs.bearer(),ports,calc.count())));
  }

  public static String operation(SourceValues.Output out,SourceValues.VerifiedInputs verified) {
    var publications=verified.ports().stream().sorted(java.util.Comparator.comparing(p -> p.port().name()))
        .map(p -> List.of(p.port().name(),p.evidence().twin(),p.evidence().generation(),p.evidence().observationId(),p.port().revision())).toList();
    return SemanticValidationRequest.sourceHash(Utils.Json.asString(List.of(verified.context(),out.key(),definition(out),publications,
        verified.admission().executableHash(),verified.semanticFingerprint())));
  }

  private static String submitted(SourceValues.Output output) {
    var inputs=output.calculation().inputs();
    return SemanticValidationRequest.sourceHash(Utils.Json.asString(List.of(definition(output),inputs.projectionRevision(),
        inputs.ports().stream().sorted(java.util.Comparator.comparing(SourceValues.Port::name)).toList())));
  }

  /** Lost reply after a later cut: recover the exact committed operation before trying to prepare a new one. */
  public Stored submitted(String context,String principal,SourceValues.Output request) {
    var args=parameters(context,principal); args.put("key",request.key().toString()); args.put("submitted",submitted(request));
    try (var session=driver.session()) {
      return session.executeRead(tx -> {
        var rows=tx.run(INTENT+ACTIVE+"""
            MATCH (o:KlabOwnedCalculation {context:$context,key:$key})-[:HAS_STORAGE_REVISION]->(r:KlabCalculationRevision {submitted:$submitted})
            WHERE r.grant=c.delegation RETURN r.federationResult AS stored
            """,args);
        return rows.hasNext()?Utils.Json.parseObject(rows.single().get("stored").asString(),Stored.class):null;
      });
    }
  }

  public record Exported(String producer,Stored stored) {}

  /** Resolve the producer of the authorized result without assuming the consumer owns it. */
  public Exported exported(TwinLinkPolicy.Identity reader,SourceValues.Revision selected) {
    String context=selected.source().contextId();
    var args = parameters(context,reader.principal());
    args.put("id",selected.observationId());
    args.put("revision",selected.revision());
    args.put("twin",selected.twin().toString());
    args.put("generation",selected.generation().toString());
    try (var session=driver.session()) {
      return session.executeRead(tx -> {
        var rows=tx.run("MATCH (c:KlabComposition {context:$context}) "+ACTIVE+"""
            AND c.klabExportTwin=$twin AND c.klabExportGeneration=$generation AND c.historyGap IS NULL
            MATCH (o:KlabOwnedCalculation {context:$context,id:$id})-[:HAS_STORAGE_REVISION]->
              (r:KlabCalculationRevision {root:$revision})
            WHERE r.grant=c.delegation AND o.missing IS NULL AND o.pending IS NULL
            RETURN r.federationResult AS stored,c.principal AS producer,c.klabLinkRevision AS revision
            """,args);
        if (!rows.hasNext()) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
        var row=rows.single();
        String producer=row.get("producer").asString();
        var rule=TwinLinks.access(tx,context,reader,producer,!row.get("revision").isNull()).rule();
        if (rule!=null && !rule.observations().isEmpty() && !rule.observations().contains(selected.observationId()))
          throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
        return new Exported(producer,Utils.Json.parseObject(row.get("stored").asString(),Stored.class));
      });
    }
  }

  public Head head(String context,String principal,UUID grant,SourceValues.Output request,String operation) {
    var args=parameters(context,principal);
    args.put("grant",grant.toString()); args.put("key",request.key().toString()); args.put("op",operation);
    try(var session=driver.session()) {
      return session.executeRead(tx -> {
        var rows=tx.run(INTENT+ACTIVE+"""
            AND c.delegation=$grant OPTIONAL MATCH (o:KlabOwnedCalculation {context:$context,key:$key})
            OPTIONAL MATCH (o)-[:HAS_STORAGE_REVISION]->(r:StorageRevision {operation:$op})
            RETURN o.definition AS definition,o.storageRevision AS head,r.federationResult AS stored,o.pending IS NOT NULL AS pending
            """,args);
        if (!rows.hasNext()) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
        var row=rows.single();
        if (!row.get("definition").isNull() && !definition(request).equals(row.get("definition").asString()))
          throw new TwinComposition.Conflict("This output key already identifies another model or port selection");
        return new Head(row.get("head").asString(null),row.get("stored").isNull()?null:
            Utils.Json.parseObject(row.get("stored").asString(),Stored.class),row.get("pending").asBoolean());
      });
    }
  }

  public Stored read(String context,String principal,SourceValues.ResultLookup lookup) {
    var args=parameters(context,principal); args.put("key",lookup.key().toString()); args.put("root",lookup.revision());
    try(var session=driver.session()) {
      return session.executeRead(tx -> {
        var rows=tx.run(INTENT+ACTIVE+"""
            MATCH (o:KlabOwnedCalculation {context:$context,key:$key})-[:HAS_STORAGE_REVISION]->(r:StorageRevision)
            WHERE r.root=coalesce($root,o.storageRevision) AND r.grant=c.delegation
            RETURN r.federationResult AS stored,o.pending IS NOT NULL AS pending,o.missing IS NOT NULL OR c.historyGap IS NOT NULL AS unavailable
            """,args);
        if (!rows.hasNext()) throw new SourceExport.Failure(SourceExport.Reason.NOT_FOUND);
        var row=rows.single();
        if (lookup.revision()==null) {
          if (row.get("unavailable").asBoolean()) throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
          if (row.get("pending").asBoolean()) throw new TwinComposition.Pending();
        }
        return Utils.Json.parseObject(row.get("stored").asString(),Stored.class);
      });
    }
  }

  private record Completed(Stored result, List<String> recipients) {}

  private void notifyCommitted(String context,long revision,List<String> destinations) {
    if (notifications!=null && !destinations.isEmpty()) notifications.committed(context,destinations,revision);
  }

  public Stored publish(String context,String principal,UUID grant,SourceValues.Output request,SourceValues.CalculatedWindow result,
      SemanticEvidenceBinding proof,List<FixedHostCompositions.HistoricalRevision> sources,ObservationImpl output,ShardImpl shard) {
    var args=parameters(context,principal);
    args.put("key",request.key().toString()); args.put("grant",grant.toString()); args.put("cut",result.evidence().projectionRevision());
    args.put("definition",definition(request)); args.put("op",shard.publication().operation()); args.put("root",shard.getStorageRevision());
    args.put("focus",result.evidence().admission().focus()); args.put("meaning",result.evidence().admission().observable());
    args.put("unit",result.unit()); args.put("request",Utils.Json.asString(request)); args.put("support",result.support());
    args.put("submitted",submitted(request));
    args.put("ports",result.evidence().ports().stream().map(p -> Map.of("name",p.port().name(),"id",p.port().observationId(),
        "revision",p.port().revision(),"activity",p.evidence().production().activityId())).toList());
    try (var session=driver.session()) {
      long cut=result.evidence().projectionRevision();
      var completed=session.executeWrite(tx -> {
        lock(tx,args);
        boolean last=false;
        var prior=tx.run("""
            MATCH (o:KlabOwnedCalculation {context:$context,key:$key}) OPTIONAL MATCH (o)-[:HAS_STORAGE_REVISION]->(r:StorageRevision {operation:$op})
            RETURN o.id AS id,o.definition AS definition,o.storageRevision AS head,r.federationResult AS stored,o.pending IS NOT NULL AS pending
            """,args);
        long id;
        long activityId;
        if (prior.hasNext()) {
          var row=prior.single();
          if (!args.get("definition").equals(row.get("definition").asString())) throw new TwinComposition.Conflict("Output definition changed");
          if (!row.get("stored").isNull())
            return new Completed(Utils.Json.parseObject(row.get("stored").asString(),Stored.class),List.of());
          if (!Objects.equals(row.get("head").asString(null),shard.publication().parent())) throw new TwinComposition.Conflict("Output head changed");
          id=row.get("id").asLong(); activityId=RuntimeAssetSequence.reserve(tx,1);
          if (row.get("pending").asBoolean())
            last=tx.run(INTENT+"SET c.pendingCount=c.pendingCount-1 "
                +"RETURN c.pendingCount=0 AND coalesce(c.watched,false) AS notify",args).single().get("notify").asBoolean();
        } else {
          if (!tx.run(INTENT+"WITH c WHERE coalesce(c.calculationCount,0)<64 SET c.calculationCount=coalesce(c.calculationCount,0)+1 RETURN c.context",args).hasNext())
            throw new SourceExport.Failure(SourceExport.Reason.TOO_LARGE);
          id=RuntimeAssetSequence.reserve(tx,2); activityId=id+1; args.put("id",id);
          if (!tx.run("""
              MATCH (s:KlabStudyArea {context:$context,id:$focus})
              CREATE (s)-[:HAS_CHILD]->(o:Observation:KlabOwnedCalculation {context:$context,ownerContextId:$context,
                key:$key,definition:$definition,id:$id,urn:$context+'.'+toString($id),observable:$meaning,
                semantictype:'QUALITY',type:'NUMBER',resolved:true,resolvedCoverage:1.0,unit:$unit,geometry:$support})
              RETURN o.id
              """,args).hasNext()) throw new TwinComposition.Conflict("Missing admitted study area");
        }
        args.put("id",id); args.put("activity",activityId);
        output.setId(id); output.setUrn(context+"."+id); output.setParentId(result.evidence().admission().focus());
        var contextualization=output.getObservable().getContextualization();
        var effect=GraphModel.Relationship.forContextualization(contextualization);
        var activity=Activity.of(Activity.Type.forContextualization(contextualization),Activity.Outcome.SUCCESS);
        activity.setId(activityId); activity.setUrn(context+"."+activityId);
        activity.getMetadata().put(SemanticEvidenceBinding.DATA_KEY,Utils.Json.asString(proof));
        args.put("effect",effect.name()); args.put("activityType",activity.getType().name()); args.put("semanticProof",Utils.Json.asString(proof));
        var mapped=tx.run("""
            MATCH (o:KlabOwnedCalculation {context:$context,id:$id}),(p:KlabProjectionProvenance {context:$context})
            CREATE (p)-[:HAS_ACTIVITY]->(a:Activity:KlabCalculationActivity {context:$context,ownerContextId:$context,id:$activity,
              urn:$context+'.'+toString($activity),type:$activityType,outcome:'SUCCESS',semanticEvidence:$semanticProof,
              federationPrincipal:$principal,delegation:$grant,coordinator:$host})
            CREATE (a)-[:$($effect)]->(o) SET o.calculation=$request REMOVE o.pending,o.invalidated,o.missing,o.klabCurrent
            WITH a,o UNWIND $ports AS port MATCH (input:KlabProjectedObservation {context:$context,id:port.id,storageRevision:port.revision})
            CREATE (a)-[:FEDERATION_INPUT {port:port.name,revision:port.revision,sourceActivity:port.activity}]->(input)
            MERGE (o)-[b:FEDERATION_PORT {name:port.name}]->(input) SET b.revision=port.revision
            RETURN count(input) AS n
            """,args).single().get("n").asInt();
        if (mapped!=result.evidence().ports().size()) throw new TwinComposition.Conflict("The selected publications changed");
        output.setResolvedCoverage(1);
        var publication=new RevisionPublication();
        publication.produced(activity,output,effect); publication.include(context,id,shard); publication.publish(tx,context,()->false);
        var version=new SourceValues.ResultVersion(request.key(),id,activityId,shard.getStorageRevision(),shard.publication().parent(),
            shard.publication().operation(),result.evidence(),result.count(),result.unit(),proof);
        output.setStorageRevision(version.revision());
        var stored=new Stored(version,grant,List.copyOf(sources),detachedHeader(output,version.revision()));
        String encoded=Utils.Json.asString(stored);
        if (encoded.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>524288) throw new SourceExport.Failure(SourceExport.Reason.TOO_LARGE);
        args.put("stored",encoded);
        tx.run("""
            MATCH (o:KlabOwnedCalculation {context:$context,id:$id})-[:HAS_STORAGE_REVISION]->(r:StorageRevision {operation:$op})
            SET r.federationResult=$stored,r.grant=$grant,r.submitted=$submitted,r:KlabCalculationRevision
            """,args).consume();
        return new Completed(stored,last ? FixedHostCompositions.journalCut(tx,context,cut) : List.of());
      });
      notifyCommitted(context,cut,completed.recipients());
      return completed.result();
    }
  }

  /** Reuse a previously accepted vector when a source restores an older head. */
  public void reuse(String context,String principal,UUID grant,SourceValues.Output request,Stored stored) {
    var args=parameters(context,principal); args.put("grant",grant.toString()); args.put("cut",request.calculation().inputs().projectionRevision());
    args.put("key",request.key().toString()); args.put("root",stored.version().revision()); args.put("spec",Utils.Json.asString(request));
    args.put("ports",request.calculation().inputs().ports().stream().map(p -> Map.of("name",p.name(),"id",p.observationId(),"head",p.revision())).toList());
    try (var session=driver.session()) {
      long cut=request.calculation().inputs().projectionRevision();
      var recipients=session.executeWrite(tx -> {
        lock(tx,args);
        var result=tx.run(INTENT+"""
            MATCH (o:KlabOwnedCalculation {context:$context,key:$key})-[:HAS_STORAGE_REVISION]->(:KlabCalculationRevision {root:$root,grant:$grant})
            WITH c,o,o.pending IS NOT NULL AND c.pendingCount=1 AND coalesce(c.watched,false) AS notify
            SET c.pendingCount=coalesce(c.pendingCount,0)-CASE WHEN o.pending IS NULL THEN 0 ELSE 1 END,
                o.storageRevision=$root,o.calculation=$spec REMOVE o.pending,o.invalidated,o.missing,o.klabCurrent
            WITH o,notify UNWIND $ports AS port MATCH (o)-[b:FEDERATION_PORT {name:port.name}]->(p:KlabProjectedObservation {id:port.id,storageRevision:port.head})
            SET b.revision=port.head RETURN count(p) AS n,notify
            """,args).single();
        if (result.get("n").asInt()!=request.calculation().inputs().ports().size())
          throw new TwinComposition.Conflict("The inputs to the retained result changed");
        return result.get("notify").asBoolean() ? FixedHostCompositions.journalCut(tx,context,cut) : List.<String>of();
      });
      notifyCommitted(context,cut,recipients);
    }
  }

  /** One indexed lookup per changed observation in the source page. Membership changes alone leave result heads reusable. */
  static void markChanges(TransactionContext tx,String context,String origin,List<SourceExport.Entry> entries) {
    var keys=entries.stream().map(SourceExport.Entry::key).filter(k -> k.startsWith("o:")).distinct().toList();
    if (keys.isEmpty()) return;
    tx.run("""
        MATCH (c:KlabComposition {context:$context}) WHERE c.calculationCount>0
        UNWIND $keys AS key MATCH (r:KlabProjectionRecord {context:$context,origin:$origin,key:key})<-[b:FEDERATION_PORT]-(o:KlabOwnedCalculation)
        WHERE NOT r:KlabProjectedObservation OR r.storageRevision IS NULL OR b.revision<>r.storageRevision OR o.missing=true
        SET o.invalidated=true
        """,Map.of("context",context,"origin",origin,"keys",keys)).consume();
  }

  static int enqueue(TransactionContext tx,String context,long revision) {
    int pending=0;
    var rows=tx.run("""
        MATCH (o:KlabOwnedCalculation {context:$context,invalidated:true})-[b:FEDERATION_PORT]->(r)
        RETURN o.key AS key,o.calculation AS calculation,collect({name:b.name,id:r.localId,head:CASE WHEN r:KlabProjectedObservation THEN r.storageRevision END}) AS ports
        """,Map.of("context",context)).list();
    for (var row : rows) {
      var previous=Utils.Json.parseObject(row.get("calculation").asString(),SourceValues.Output.class);
      var prior=previous.calculation(); var old=prior.inputs();
      var byName=new HashMap<String,SourceValues.Port>();
      for (var ref : row.get("ports").values()) {
        if (!ref.get("head").isNull())
          byName.put(ref.get("name").asString(),new SourceValues.Port(ref.get("name").asString(),ref.get("id").asLong(),ref.get("head").asString()));
      }
      var args=new HashMap<String,Object>();
      args.put("context",context); args.put("key",previous.key().toString());
      boolean missing=byName.size()!=old.ports().size();
      args.put("missing",missing?true:null);
      String work=null;
      if (!missing) {
        var ports=old.ports().stream().map(p -> byName.get(p.name())).toList();
        if (!ports.equals(old.ports())) {
          var next=new SourceValues.Inputs(revision,ports,old.bearer(),old.model());
          work=Utils.Json.asString(new SourceValues.Output(previous.key(),new SourceValues.Calculation(next,prior.partition(),prior.offset(),prior.count())));
          pending++;
        }
      }
      args.put("work",work);
      // A restored input with a new head must not republish the obsolete output while work is pending.
      tx.run("""
          MATCH (o:KlabOwnedCalculation {context:$context,key:$key})
          SET o.pending=$work,o.missing=$missing,
              o.klabCurrent=CASE WHEN $missing THEN false WHEN $work IS NOT NULL THEN o.klabCurrent END
          REMOVE o.invalidated
          """,args).consume();
    }
    if(pending>0) tx.run("MATCH (c:KlabComposition {context:$context}) SET c.pendingCount=$pending",
        Map.of("context",context,"pending",pending)).consume();
    return pending;
  }

  public List<SourceValues.Output> pending(FixedHostCompositions.Subscription subscription) {
    var args=parameters(subscription.context(),subscription.principal()); args.put("grant",subscription.grant().toString());
    try (var session=driver.session()) {
      return session.executeRead(tx -> tx.run(INTENT+ACTIVE+"""
          AND c.delegation=$grant MATCH (o:KlabOwnedCalculation {context:$context}) WHERE o.pending IS NOT NULL
          RETURN o.pending AS work ORDER BY o.key LIMIT 8
          """,args).list(r -> Utils.Json.parseObject(r.get("work").asString(),SourceValues.Output.class)));
    }
  }

  static void clear(TransactionContext tx,String context) {
    tx.run("""
        MATCH (n:KlabStudyArea|KlabOwnedCalculation|KlabCalculationActivity|KlabCalculationRevision {ownerContextId:$context})
        DETACH DELETE n
        """,Map.of("context",context)).consume();
  }
}
