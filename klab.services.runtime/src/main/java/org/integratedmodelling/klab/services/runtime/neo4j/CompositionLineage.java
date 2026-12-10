package org.integratedmodelling.klab.services.runtime.neo4j;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.neo4j.driver.TransactionContext;
import org.neo4j.driver.Value;

/** Unfold existing local roots into their authorized leaf selections before opening any new lease. */
final class CompositionLineage {
  record Leaf(TwinComposition.Source source, UUID twin, UUID generation) {}
  record Plan(List<Leaf> leaves,List<String> parents) {}
  private record Route(String host,String context) {}

  // All transitive ancestors are retained. The source checks still run once per distinct leaf.
  static final String VISIBLE = """
      all(id IN coalesce(c.parents,[]) WHERE EXISTS {
        MATCH (p:KlabComposition {context:id,state:'ACTIVE'})
        WHERE p.principal=c.principal AND p.delegation IS NULL AND p.fence IS NULL
      })
      """;

  private CompositionLineage() {}

  static List<Leaf> leaves(TwinComposition payload, Value stored) {
    if (stored.isNull()) return List.of(new Leaf(payload.left(),null,null),new Leaf(payload.right(),null,null));
    return List.of(Utils.Json.parseObject(stored.asString(),Leaf[].class));
  }

  static boolean nested(TwinComposition input) {
    return TwinComposition.isProjection(input.left().contextId()) || TwinComposition.isProjection(input.right().contextId());
  }

  static Plan expand(TransactionContext tx,String principal,String context,TwinComposition payload) {
    var leaves = new LinkedHashMap<Route,Leaf>();
    var parents = new LinkedHashSet<String>();
    for (var input : List.of(payload.left(),payload.right())) {
      if (!TwinComposition.isProjection(input.contextId())) {
        add(leaves,new Leaf(input,null,null));
        continue;
      }
      if (!input.runtimeId().equals(payload.left().runtimeId()) || !input.focusPath().isEmpty() || input.observerId() != null)
        throw new UnsupportedOperationException("Nested inputs require a whole composed root on the coordinating host");
      var rows = tx.run("MATCH (c:KlabComposition {context:$parent,principal:$principal,state:'ACTIVE'}) "
          + "WHERE c.delegation IS NULL AND c.fence IS NULL AND " + VISIBLE + """
            RETURN c.payload AS payload,c.leaves AS leaves,c.cut AS cut,coalesce(c.parents,[]) AS parents
            """,java.util.Map.of("parent",input.contextId(),"principal",principal));
      if (!rows.hasNext()) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
      var row = rows.single();
      var ancestors = row.get("parents").asList(Value::asString);
      if (ancestors.contains(input.contextId()) || ancestors.contains(context) || input.contextId().equals(context))
        throw new TwinComposition.Conflict("Cyclic composition ancestry");
      parents.add(input.contextId());
      parents.addAll(ancestors);
      var branches = leaves(Utils.Json.parseObject(row.get("payload").asString(),TwinComposition.class),row.get("leaves"));
      var cut = Utils.Json.parseObject(row.get("cut").asString(),TwinComposition.Cut[].class);
      if (cut.length != branches.size()) throw new TwinComposition.Pending();
      for (int i=0;i<cut.length;i++) add(leaves,new Leaf(branches.get(i).source(),cut[i].twin(),cut[i].generation()));
    }
    if (leaves.size() > 16 || parents.size() > 32) throw new SourceExport.Failure(SourceExport.Reason.TOO_LARGE);
    return new Plan(new ArrayList<>(leaves.values()),List.copyOf(parents));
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
