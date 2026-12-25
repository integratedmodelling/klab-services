package org.integratedmodelling.klab.services.runtime.neo4j;

import java.util.*;
import org.integratedmodelling.klab.api.digitaltwin.ProcessPlan;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.DefaultObserver;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.neo4j.driver.Transaction;

/**
 * Child-owned prerequisites. The source of the visible AFFECTS is a SandboxFocus, never a
 * publisher node. A durable input watermark survives a lost notification or an offline child.
 */
public final class InheritedInputs {
  private InheritedInputs() {}

  public record Change(long input, long target, long bearer, long seen, long version,
                       Long instant, String plan, long parentRevision, long childRevision) {}

  private static String owner(ServiceContextScope scope) {
    var issuer = scope.authenticatedIssuer();
    if (issuer == null || issuer.isBlank() || scope.getUser() == null || scope.getUser().isAnonymous())
      throw new SecurityException("An authenticated sandbox owner is required");
    return DefaultObserver.identity(scope.getUser(), issuer);
  }

  public static String planHash(Observation target) {
    var snapshot = target.getMetadata().get(Scheduler.PLAN_METADATA_KEY);
    if (!(snapshot instanceof String encoded) || encoded.isBlank())
      throw new IllegalStateException("Missing portable child computation");
    return SemanticValidationRequest.sourceHash(encoded);
  }

  static Map<String,Object> binding(ObservationImpl input, Observation target, Actuator plan,
                                    Map<String,Object> properties) {
    if (!input.isInherited() || input.inheritedInputRevision() < 0 || target.isInherited()
        || !input.getObservable().is(SemanticType.QUALITY)
        || !target.getObservable().is(SemanticType.QUALITY)
        || !ProcessPlan.PREREQUISITE.equals(properties.get(ProcessPlan.EDGE_ROLE))
        || plan == null || plan.getActuatorType() == Actuator.Type.REFERENCE
        || plan.getExecutionRole() != Actuator.ExecutionRole.INITIALIZATION
        || plan.getObservation() == null || plan.getObservation().getId() != target.getId()
        || (plan.getComputation().isEmpty() && !plan.getData().containsKey(ValueOperatorPlan.DATA_KEY))
        || plan.getChildren().stream().noneMatch(a -> a.getObservation() != null
            && a.getObservation().getId() == input.getId()))
      throw new IllegalArgumentException("Expected a compiled quality prerequisite from this parent");
    return Map.of("input",input.getId(),"target",target.getId(),"seen",input.inheritedInputRevision(),
        "hash",planHash(target),"properties",properties);
  }

  // Called after parent ids have been finalized, under the child lock. Validate the entire batch.
  static void bind(Transaction tx, ServiceContextScope scope, Collection<Map<String,Object>> links) {
    var row = tx.run("""
        MATCH (c:Context {id:$child,ownerAccount:$owner})-[:INHERITS]->(p:Context:TemplateBase {templateLive:true})
        WITH c,p WHERE c.templateParentId=p.id AND (c.templateDeadline IS NULL OR c.templateDeadline>timestamp())
        UNWIND $links AS link
        MATCH (i:Observation {ownerContextId:p.id,id:link.input}),
              (t:Observation {ownerContextId:c.id,id:link.target})
        WHERE coalesce(i.klabCurrent,true) AND coalesce(t.klabCurrent,true)
          AND coalesce(i.inputRevision,0)=link.seen
          AND i.parentId>0 AND t.parentId=i.parentId
          AND EXISTS { MATCH (:Observation {ownerContextId:p.id,id:i.parentId}) }
        MERGE (c)-[:HAS_FOCUS]->(f:SandboxFocus {ownerContextId:c.id,focusId:i.id})
        MERGE (f)-[r:AFFECTS]->(t)
        SET r=link.properties, r.inputSeen=link.seen, r.inputPlan=link.hash, c.inheritedInputs=true
        RETURN count(r) AS bound
        """,Map.of("child",scope.getId(),"owner",owner(scope),"links",List.copyOf(links))).single();
    if (row.get("bound").asLong()!=links.size())
      throw new IllegalStateException("Parent input, child authority or common bearer changed during computation");
  }

  static List<Change> pending(Transaction tx, ServiceContextScope scope) {
    return tx.run("""
        MATCH (c:Context {id:$child,ownerAccount:$owner})-[:INHERITS]->(p:Context:TemplateBase {templateLive:true})
        WHERE c.templateParentId=p.id AND NOT coalesce(c.deploymentPending,false)
          AND (c.templateDeadline IS NULL OR c.templateDeadline>timestamp())
        MATCH (c)-[:HAS_FOCUS]->(f:SandboxFocus)-[r:AFFECTS]->(t:Observation {ownerContextId:c.id}),
              (i:Observation {id:f.focusId,ownerContextId:p.id})
        WHERE i.inputRevision>r.inputSeen AND coalesce(i.klabCurrent,true) AND coalesce(t.klabCurrent,true)
          AND i.parentId=t.parentId AND EXISTS {
            MATCH (b:Observation {id:i.parentId,ownerContextId:p.id}) WHERE coalesce(b.klabCurrent,true) }
        RETURN i.id AS input,t.id AS target,i.parentId AS bearer,r.inputSeen AS seen,
               i.inputRevision AS version,i.inputInstant AS instant,r.inputPlan AS plan,
               p.inheritanceRevision AS parentRevision,coalesce(c.inputEpoch,0) AS childRevision
        ORDER BY bearer,input,target
        """,Map.of("child",scope.getId(),"owner",owner(scope))).list(r -> new Change(
        r.get("input").asLong(),r.get("target").asLong(),r.get("bearer").asLong(),
        r.get("seen").asLong(),r.get("version").asLong(),r.get("instant").isNull()?null:r.get("instant").asLong(),
        r.get("plan").asString(),r.get("parentRevision").asLong(),r.get("childRevision").asLong()));
  }

  /** Compare and advance the read set inside the very transaction that publishes child values. */
  static void acknowledge(Transaction tx, ServiceContextScope scope, List<Change> changes) {
    var cut = changes.getFirst();
    var args = Map.<String,Object>of("child",scope.getId(),"owner",owner(scope),
        "revision",cut.parentRevision(),"epoch",cut.childRevision(),
        "changes",changes.stream().map(c -> Map.of("input",c.input(),"target",c.target(),
            "version",c.version(),"seen",c.seen(),"plan",c.plan())).toList());
    var result = tx.run("""
        MATCH (c:Context {id:$child,ownerAccount:$owner})-[:INHERITS]->(p:Context:TemplateBase {templateLive:true})
        WITH c,p WHERE c.templateParentId=p.id AND p.inheritanceRevision=$revision
          AND coalesce(c.inputEpoch,0)=$epoch AND (c.templateDeadline IS NULL OR c.templateDeadline>timestamp())
        UNWIND $changes AS item
        MATCH (c)-[:HAS_FOCUS]->(:SandboxFocus {focusId:item.input})-[r:AFFECTS]->(t:Observation {id:item.target,ownerContextId:c.id}),
              (i:Observation {id:item.input,ownerContextId:p.id})
        WHERE i.inputRevision=item.version AND r.inputSeen=item.seen AND r.inputPlan=item.plan
          AND i.parentId=t.parentId AND coalesce(i.klabCurrent,true) AND coalesce(t.klabCurrent,true)
        SET r.inputSeen=item.version
        RETURN count(r) AS acknowledged
        """,args).single();
    if (result.get("acknowledged").asLong()!=changes.size())
      throw new IllegalStateException("The child calculation lost its source revision or authority");
  }
}
