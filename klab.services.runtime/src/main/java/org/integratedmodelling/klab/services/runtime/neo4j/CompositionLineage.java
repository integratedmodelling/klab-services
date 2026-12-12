package org.integratedmodelling.klab.services.runtime.neo4j;

import java.util.*;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinLinkPolicy;
import org.neo4j.driver.TransactionContext;
import org.neo4j.driver.Value;

/** Expand immutable selections, never credentials. Each distinct origin gets its own authorization. */
final class CompositionLineage {
  record Leaf(TwinComposition.Source source, UUID twin, UUID generation) {}
  record Plan(List<Leaf> leaves,List<String> parents) {}
  private record Route(String host,String context) {}

  // Local on-demand ancestors need no additional lease. Independent roots have a guarded stream.
  static final String VISIBLE = """
      all(id IN coalesce(c.parents,[]) WHERE EXISTS {
        MATCH (p:KlabComposition {context:id,state:'ACTIVE'})
        WHERE p.principal=c.principal AND p.delegation IS NULL AND p.fence IS NULL
      })
      """;

  private CompositionLineage() {}

  static List<Leaf> leaves(TwinComposition payload, Value stored) {
    if (stored.isNull()) return payload.sources().stream().map(s -> new Leaf(s,null,null)).toList();
    return List.of(Utils.Json.parseObject(stored.asString(),Leaf[].class));
  }

  static boolean nested(TwinComposition input) {
    return input.sources().stream().anyMatch(source -> TwinComposition.isProjection(source.contextId()));
  }

  private static void whole(TwinComposition.Source input) {
    if (!TwinComposition.isProjection(input.contextId()) || !input.focusPath().isEmpty() || input.observerId()!=null)
      throw new UnsupportedOperationException("Select the whole composed root");
  }

  /** Assign an identity under the root lock. A publication-only reader learns no input routes. */
  static SourceExport.Reply describe(TransactionContext tx,TwinLinkPolicy.Identity reader,TwinComposition.Source input) {
    whole(input);
    var rows = tx.run("""
        MATCH (c:KlabComposition {context:$parent})
        SET c.state=c.state
        WITH c WHERE c.state='ACTIVE' AND c.homeHost=$host AND c.fence IS NULL
          AND coalesce(c.pendingCount,0)=0 AND coalesce(c.followStatus,'')<>'DEGRADED' AND c.historyGap IS NULL AND """ + " " + VISIBLE + """
        SET c.klabExportTwin=coalesce(c.klabExportTwin,randomUUID()),
            c.klabExportGeneration=coalesce(c.klabExportGeneration,randomUUID())
        RETURN c.principal AS owner,c.klabLinkRevision AS revision,
               c.payload AS payload,c.leaves AS leaves,c.cut AS cut,c.klabExportTwin AS twin,
               c.klabExportGeneration AS generation
        """,Map.of("parent",input.contextId(),"host",input.runtimeId()));
    if (!rows.hasNext()) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    var row = rows.single();
    var access=TwinLinks.access(tx,input.contextId(),reader,row.get("owner").asString(),!row.get("revision").isNull());
    return new SourceExport.Reply(SourceExport.VERSION,input.runtimeId(),input.contextId(),
        UUID.fromString(row.get("twin").asString()),UUID.fromString(row.get("generation").asString()),
        null,null,null,false,access.inputs() ? origins(row,input) : List.of());
  }

  static List<SourceExport.Origin> origins(org.neo4j.driver.Record row,TwinComposition.Source input) {
    var branches = leaves(Utils.Json.parseObject(row.get("payload").asString(),TwinComposition.class),row.get("leaves"));
    var cut = Utils.Json.parseObject(row.get("cut").asString(),TwinComposition.Cut[].class);
    if (cut.length != branches.size()) throw new TwinComposition.Pending();
    var origins = new ArrayList<SourceExport.Origin>(cut.length);
    for (int i=0;i<cut.length;i++) {
      var source = branches.get(i).source();
      if (source.identifies(input.runtimeId(),input.contextId())) throw new TwinComposition.Conflict("Cyclic ancestry");
      origins.add(new SourceExport.Origin(source,cut[i].twin(),cut[i].generation()));
    }
    return origins;
  }

  static Plan expand(TransactionContext tx,TwinLinkPolicy.Identity reader,String context,TwinComposition payload,
                     Map<TwinComposition.Source,SourceExport.Reply> remote) {
    var leaves = new LinkedHashMap<Route,Leaf>();
    var parents = new LinkedHashSet<String>();
    for (var input : payload.sources()) {
      if (!TwinComposition.isProjection(input.contextId())) {
        add(leaves,new Leaf(input,null,null));
        continue;
      }
      whole(input);
      SourceExport.Reply exported;
      if (!input.runtimeId().equals(payload.hostId())) {
        exported = remote.get(input);
        if (exported==null || exported.lineage()==null)
          throw new SourceExport.Failure(SourceExport.Reason.PROFILE);
      } else {
        var rows = tx.run("MATCH (c:KlabComposition {context:$parent,state:'ACTIVE'}) "
            + "WHERE c.fence IS NULL AND c.homeHost=$host AND " + VISIBLE + """
              RETURN c.payload AS payload,c.leaves AS leaves,c.cut AS cut,coalesce(c.parents,[]) AS parents,
                     c.principal<>$principal OR c.scientific=true OR c.delegation IS NOT NULL AS stream
              """,Map.of("parent",input.contextId(),"principal",reader.principal(),"host",input.runtimeId()));
        if (!rows.hasNext()) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
        var row = rows.single();
        var ancestors = row.get("parents").asList(Value::asString);
        if (ancestors.contains(input.contextId()) || ancestors.contains(context) || input.contextId().equals(context))
          throw new TwinComposition.Conflict("Cyclic composition ancestry");
        if (!row.get("stream").asBoolean(false)) {
          parents.add(input.contextId());
          parents.addAll(ancestors);
          for (var origin : origins(row,input)) add(leaves,new Leaf(origin.source(),origin.twin(),origin.generation()));
          continue;
        }
        exported = describe(tx,reader,input);
      }
      // Never recursively follow a peer's URLs. The caller resolves the flat, host-qualified
      // pins through its own service directory, and each server must confirm its generation.
      for (var ref : exported.lineage()) {
        if (ref.source().identifies(input.runtimeId(),input.contextId()) || ref.twin().equals(exported.twin())
            || ref.source().identifies(payload.hostId(),context))
          throw new TwinComposition.Conflict("Cyclic composition ancestry");
        if (TwinComposition.isProjection(ref.source().contextId())) whole(ref.source());
        add(leaves,new Leaf(ref.source(),ref.twin(),ref.generation()));
      }
      // This branch journals only the parent's own study areas and retained results. Even an
      // empty branch gates access, so deletion or revocation also stops native event replay.
      add(leaves,new Leaf(input,exported.twin(),exported.generation()));
    }
    if (leaves.size() > TwinComposition.MAX_SOURCES || parents.size() > 32)
      throw new SourceExport.Failure(SourceExport.Reason.TOO_LARGE);
    if (payload.scientific() && leaves.values().stream().anyMatch(l ->
        l.source().observerId()!=null || !l.source().focusPath().isEmpty()))
      throw new UnsupportedOperationException("Scientific composition requires whole inputs");
    return new Plan(List.copyOf(leaves.values()),List.copyOf(parents));
  }

  private static void add(LinkedHashMap<Route,Leaf> leaves,Leaf input) {
    var route = new Route(input.source().runtimeId(),input.source().contextId());
    var previous = leaves.putIfAbsent(route,input);
    if (previous == null) return;
    if (!previous.source().equals(input.source()) || previous.twin()!=null && input.twin()!=null
        && (!previous.twin().equals(input.twin()) || !previous.generation().equals(input.generation())))
      throw new TwinComposition.Conflict("Overlapping source routes have different selections or generations");
    if (previous.twin() == null && input.twin() != null) leaves.put(route,input);
  }
}
