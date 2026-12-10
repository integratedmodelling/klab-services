package org.integratedmodelling.common.runtime;

import java.util.*;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel.Relationship;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;

/** Reconstruct participant order from exported edges. The header carries only the fundamental semantic type. */
public final class ProjectionNavigation {
  private ProjectionNavigation() {}
  public static List<Observation> participants(ContextScope scope,Observation relationship) {
    var edges = scope.getDigitalTwin().getKnowledgeGraph().getLinks(relationship,Relationship.Direction.OUTGOING,scope,
        Relationship.HAS_RELATIONSHIP_SOURCE,Relationship.HAS_RELATIONSHIP_TARGET,Relationship.HAS_RELATIONSHIP_PARTICIPANT);
    return edges.stream().sorted(Comparator.comparingInt(edge -> edge.type() == Relationship.HAS_RELATIONSHIP_TARGET ? 1 : 0))
        .map(KnowledgeGraph.Link::target).map(Observation.class::cast).toList();
  }
  public static Collection<RuntimeAsset> relationships(ContextScope scope,RuntimeAsset participant,Relationship endpoint) {
    var edges = scope.getDigitalTwin().getKnowledgeGraph().getLinks(participant,Relationship.Direction.INCOMING,scope,
        endpoint,Relationship.HAS_RELATIONSHIP_PARTICIPANT);
    var result = new LinkedHashMap<Long,RuntimeAsset>();
    for (var edge : edges) result.putIfAbsent(edge.source().getId(),edge.source());
    return result.values();
  }
}
