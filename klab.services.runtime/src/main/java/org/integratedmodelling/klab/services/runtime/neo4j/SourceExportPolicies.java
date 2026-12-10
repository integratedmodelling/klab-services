package org.integratedmodelling.klab.services.runtime.neo4j;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.*;
import org.integratedmodelling.klab.rest.GroupImpl;
import org.neo4j.driver.Driver;
import org.neo4j.driver.SimpleQueryRunner;

/** Source-owned, operation-specific consent. The policy serial also namespaces delegated export leases. */
final class SourceExportPolicies {
  private SourceExportPolicies() {}
  private static SourceExport.Failure denied() { return new SourceExport.Failure(SourceExport.Reason.FORBIDDEN); }

  static void set(Driver driver,String context,UUID grant,Policy policy,UserScope owner) {
    var args = Map.<String,Object>of("context",context,"grant",grant.toString(),"owner",Neo4jSourceExport.principal(owner),
        "username",owner.getUser().getUsername());
    try (var session = driver.session()) {
      session.executeWrite(tx -> {
        if (!tx.run("""
            MATCH (c:Context {id:$context}) SET c.id=c.id
            WITH c WHERE c.user=$username AND c.ownerAccount=$owner AND coalesce(c.deploymentPending,false)=false
            RETURN c.id
            """,args).hasNext()) throw denied();
        if (policy == null) {
          tx.run("""
              MATCH (:Context {id:$context})-[:HAS_EXPORT_POLICY]->(p:KlabSourcePolicy {grant:$grant}) DETACH DELETE p
              """,args).consume();
        } else {
          var row = tx.run("""
              MATCH (c:Context {id:$context}) MERGE (c)-[:HAS_EXPORT_POLICY]->(p:KlabSourcePolicy {grant:$grant})
              RETURN p.body AS body
              """,args).single();
          if (row.get("body").isNull() || !policy.equals(Utils.Json.parseObject(row.get("body").asString(),Policy.class))) {
            var update = new java.util.HashMap<>(args);
            update.put("body",Utils.Json.asString(policy));
            update.put("serial",UUID.randomUUID().toString());
            tx.run("""
                MATCH (:Context {id:$context})-[:HAS_EXPORT_POLICY]->(p:KlabSourcePolicy {grant:$grant})
                SET p.body=$body,p.serial=$serial,p.owner=$owner,p.username=$username
                """,update).consume();
          }
        }
        return null;
      });
    }
  }

  /** Called in the source-root transaction. Every decision is also restricted by the current ordinary source ACL. */
  record Authorized(String principal,Policy policy) {}
  static Authorized authorize(SimpleQueryRunner tx,String context,Map<String,Object> authority,Decision decision) {
    Neo4jSourceExport.requireAvailable(authority);
    if (decision.expires() <= System.currentTimeMillis() || !context.equals(decision.selection().source().contextId())
        || !decision.selection().permissions().contains(decision.permission()))
      throw denied();
    var groups = decision.groups().stream().map(name -> {
      var group = new GroupImpl(); group.setName(name); return (org.integratedmodelling.klab.api.identities.Group)group;
    }).toList();
    if (!KnowledgeGraphNeo4j.authorizesPersistedContext(authority,decision.subject(),groups)) throw denied();
    var rows = tx.run("""
        MATCH (c:Context {id:$context})-[:HAS_EXPORT_POLICY]->(p:KlabSourcePolicy {grant:$grant})
        WHERE p.owner=c.ownerAccount AND p.username=c.user RETURN p.body AS body,p.serial AS serial
        """,Map.of("context",context,"grant",decision.grant().toString()));
    if (!rows.hasNext()) throw denied();
    var row = rows.single();
    var policy = Utils.Json.parseObject(row.get("body").asString(),Policy.class);
    var selection = policy.selection();
    if (!policy.grant().equals(decision.grant()) || !policy.issuer().equals(decision.issuer()) || !policy.subject().equals(decision.subject())
        || !policy.host().equals(decision.host()) || !policy.context().equals(decision.context())
        || policy.expires() <= System.currentTimeMillis() || !selection.permissions().contains(decision.permission())
        || !selection.source().equals(decision.selection().source()) || !selection.twin().equals(decision.selection().twin())
        || !selection.generation().equals(decision.selection().generation())
        || !Objects.equals(selection.twin().toString(),authority.get("klabExportTwin"))
        || !Objects.equals(selection.generation().toString(),authority.get("klabExportGeneration"))) throw denied();
    return new Authorized("delegated/" + decision.grant() + "/" + row.get("serial").asString(),policy);
  }
}
