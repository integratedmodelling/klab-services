package org.integratedmodelling.klab.services.runtime.neo4j;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.scope.UserScope;
import java.util.List;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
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
    boolean composed = TwinComposition.isProjection(context);
    String match = TwinLinks.root(composed);
    var args = Map.<String,Object>of("context",context,"grant",grant.toString(),"owner",Neo4jSourceExport.principal(owner),
        "username",owner.getUser().getUsername());
    try (var session = driver.session()) {
      session.executeWrite(tx -> {
        String check = composed
            ? "SET c.state=c.state WITH c WHERE c.principal=$owner AND c.state='ACTIVE' AND c.fence IS NULL RETURN c.context"
            : "SET c.id=c.id WITH c WHERE c.user=$username AND c.ownerAccount=$owner AND coalesce(c.deploymentPending,false)=false RETURN c.id";
        var locked=tx.run(match+check+",c.klabLinkRevision AS revision",args);
        if (!locked.hasNext()) throw denied();
        boolean configured=!locked.single().get("revision").isNull();
        if (policy == null) {
          tx.run(match+"""
              MATCH (c)-[:HAS_EXPORT_POLICY]->(p:KlabSourcePolicy {grant:$grant}) DETACH DELETE p
              """,args).consume();
        } else {
          // Installation binds the exact rule. Membership is established only by the Hub at use time.
          var access=TwinLinks.access(tx,context,policy.reader().principal(),List.of(),args.get("owner"),configured);
          if (!policy.selection().permissions().stream().allMatch(access::permits)
              || access.rule()!=null && policy.expires()>access.rule().expires()) throw denied();
          var row = tx.run(match+"""
              MERGE (c)-[:HAS_EXPORT_POLICY]->(p:KlabSourcePolicy {grant:$grant})
              RETURN p.body AS body,p.linkSerial AS linkSerial
              """,args).single();
          var previous=row.get("body").isNull() ? null : Utils.Json.parseObject(row.get("body").asString(),Policy.class);
          boolean sameLink=Objects.equals(access.serial(),row.get("linkSerial").asString(null));
          if (!sameLink || !policy.equals(previous)) {
            var update = new java.util.HashMap<>(args);
            // An onward approval is checked at each release. Revoking a reader must not
            // also strand the producer's own cursors, history and scheduled work.
            if (sameLink && previous!=null && policy.equals(previous.withPublishTo(policy.publishTo()))) {
              update.put("body",Utils.Json.asString(policy));
              tx.run(match+"MATCH (c)-[:HAS_EXPORT_POLICY]->(p:KlabSourcePolicy {grant:$grant}) SET p.body=$body",
                  update).consume();
              return null;
            }
            update.put("body",Utils.Json.asString(policy));
            update.put("linkSerial",access.serial());
            update.put("serial",UUID.randomUUID().toString());
            tx.run(match+"""
                MATCH (c)-[:HAS_EXPORT_POLICY]->(p:KlabSourcePolicy {grant:$grant})
                SET p.body=$body,p.serial=$serial,p.owner=$owner,p.username=$username,p.linkSerial=$linkSerial
                """,update).consume();
          }
        }
        return null;
      });
    }
  }

  /** Called in the source-root transaction. Every decision is also restricted by the current ordinary source ACL. */
  record Authorized(String principal,Policy policy,TwinLinks.Access access) {}
  static Authorized authorize(SimpleQueryRunner tx,String context,Map<String,Object> authority,Decision decision) {
    Neo4jSourceExport.requireAvailable(authority);
    if (decision.expires() <= System.currentTimeMillis() || !context.equals(decision.selection().source().contextId())
        || !decision.selection().permissions().contains(decision.permission()))
      throw denied();
    boolean composed = TwinComposition.isProjection(context);
    if (composed) {
      if (!decision.selection().source().runtimeId().equals(authority.get("homeHost"))) throw denied();
    } else {
      var groups = decision.groups().stream().map(name -> {
        var group = new GroupImpl(); group.setName(name); return (org.integratedmodelling.klab.api.identities.Group)group;
      }).toList();
      if (!KnowledgeGraphNeo4j.authorizesPersistedContext(authority,decision.subject(),groups)) throw denied();
    }
    String ownership = composed ? "p.owner=c.principal AND " + CompositionLineage.VISIBLE
        : "p.owner=c.ownerAccount AND p.username=c.user";
    var rows = tx.run(TwinLinks.root(composed)+"MATCH (c)-[:HAS_EXPORT_POLICY]->(p:KlabSourcePolicy {grant:$grant}) WHERE "
        +ownership+" RETURN p.body AS body,p.serial AS serial,p.owner AS owner,p.linkSerial AS linkSerial,c.klabLinkRevision AS revision",
        Map.of("context",context,"grant",decision.grant().toString()));
    if (!rows.hasNext()) throw denied();
    var row = rows.single();
    var policy = Utils.Json.parseObject(row.get("body").asString(),Policy.class);
    var selection = policy.selection();
    if (!policy.grant().equals(decision.grant()) || !policy.issuer().equals(decision.issuer())
        || (policy.group()==null ? !policy.subject().equals(decision.subject()) : !decision.groups().contains(policy.group()))
        || !policy.host().equals(decision.host()) || !policy.context().equals(decision.context())
        || policy.expires() <= System.currentTimeMillis() || !selection.permissions().contains(decision.permission())
        || !selection.source().equals(decision.selection().source()) || !selection.twin().equals(decision.selection().twin())
        || !selection.generation().equals(decision.selection().generation())
        || !Objects.equals(selection.twin().toString(),authority.get("klabExportTwin"))
        || !Objects.equals(selection.generation().toString(),authority.get("klabExportGeneration"))) throw denied();
    boolean configured=!row.get("revision").isNull();
    var access=!composed && !configured ? TwinLinks.UNRESTRICTED
        : TwinLinks.access(tx,context,decision.reader(),row.get("owner").asString(),configured);
    if (!Objects.equals(access.serial(),row.get("linkSerial").asString(null)) || !access.permits(decision.permission()))
      throw denied();
    return new Authorized("delegated/" + decision.grant() + "/" + row.get("serial").asString(),policy,access);
  }
}
