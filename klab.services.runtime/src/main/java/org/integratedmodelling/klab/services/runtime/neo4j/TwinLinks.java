package org.integratedmodelling.klab.services.runtime.neo4j;

import java.util.*;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Permission;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinLinkPolicy;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinLinkPolicy.Rule;
import org.neo4j.driver.Driver;
import org.neo4j.driver.SimpleQueryRunner;

/** Owner-managed export ceilings. A link never grants a session on the provider's context. */
final class TwinLinks {
  private TwinLinks() {}

  record Access(Rule rule,String serial) {
    boolean permits(Permission operation) { return rule==null || rule.permissions().contains(operation); }
    boolean inputs() { return rule==null || rule.exposure()==TwinLinkPolicy.Exposure.WITH_INPUTS; }
    String leaseOwner(String principal) { return serial==null ? principal : principal+"/"+serial; }
  }

  static final Access UNRESTRICTED = new Access(null,null);

  private static SourceExport.Failure denied() { return new SourceExport.Failure(SourceExport.Reason.FORBIDDEN); }

  static String root(boolean composed) {
    return composed ? "MATCH (c:KlabComposition {context:$context}) " : "MATCH (c:Context {id:$context}) ";
  }

  /** Called under the same authoritative root lock as the export. No extra query on an
   * unconfigured native twin or a creator's own stream. Do not fetch other accounts' rules. */
  static Access access(SimpleQueryRunner tx,String context,TwinLinkPolicy.Identity reader,Object owner,boolean configured) {
    return access(tx,context,reader.principal(),reader.groups(),owner,configured);
  }

  static Access access(SimpleQueryRunner tx,String context,String reader,List<String> groups,Object owner,boolean configured) {
    if (reader.equals(owner)) return UNRESTRICTED;
    boolean composed=TwinComposition.isProjection(context);
    if (!configured) {
      if (composed) throw denied();
      return UNRESTRICTED;
    }
    var rows=tx.run(root(composed)+"""
        MATCH (c)-[:HAS_LINK_RULE]->(r:KlabLinkRule)
        WHERE r.reader=$reader OR r.reader IN $groups
        RETURN r.owner AS owner,r.body AS body,r.serial AS serial,r.reader AS key
        """,Map.of("context",context,"reader",reader,"groups",groups));
    // A personal exception always wins, even on expiry. Never union observation IDs,
    // input exposure or operations from different rules.
    Access selected=null;
    boolean ambiguous=false;
    long now=System.currentTimeMillis();
    while (rows.hasNext()) {
      var row=rows.next();
      if (!row.get("owner").asString().equals(owner)) throw denied();
      var rule=Utils.Json.parseObject(row.get("body").asString(),Rule.class);
      var key=row.get("key").asString();
      if (!key.equals(rule.reader().principal())) throw denied();
      var access=new Access(rule,row.get("serial").asString());
      if (reader.equals(key)) {
        if (rule.expires()<=now) throw denied();
        return access;
      }
      if (rule.expires()<=now) continue;
      if (selected!=null) ambiguous=true;
      selected=access;
    }
    if (selected==null || ambiguous) throw denied();
    return selected;
  }

  static TwinLinkPolicy manage(Driver driver,String context,String host,UserScope caller,TwinLinkPolicy replacement) {
    boolean composed=TwinComposition.isProjection(context);
    var owner=Neo4jSourceExport.principal(caller);
    var args=new HashMap<String,Object>();
    args.put("context",context); args.put("host",host); args.put("owner",owner);
    args.put("username",caller.getUser().getUsername());
    String match=root(composed);
    String lock=composed ? """
        SET c.state=c.state WITH c WHERE c.principal=$owner AND c.homeHost=$host
          AND c.fence IS NULL AND c.state<>'DELETED'
        """ : """
        SET c.id=c.id WITH c WHERE c.ownerAccount=$owner AND c.user=$username
          AND coalesce(c.deploymentPending,false)=false AND c.templateParentId IS NULL
        """;
    try (var session=driver.session()) {
      return session.executeWrite(tx -> {
        var rows=tx.run(match+lock+"""
            OPTIONAL MATCH (c)-[:HAS_LINK_RULE]->(r:KlabLinkRule {owner:$owner})
            RETURN coalesce(c.klabLinkRevision,0) AS revision,collect(r.body) AS rules
            """,args);
        if (!rows.hasNext()) throw denied();
        var row=rows.single();
        var current=new TwinLinkPolicy(row.get("revision").asLong(),
            row.get("rules").asList(v -> Utils.Json.parseObject(v.asString(),Rule.class)));
        if (replacement==null) return current;
        if (replacement.revision()!=current.revision())
          throw new TwinComposition.Conflict("The twin link policy changed. Read the current revision first");
        if (current.revision()!=0 && current.equals(replacement)) return current;

        var prior=new HashMap<String,Rule>();
        for (var rule : current.rules()) prior.put(rule.reader().principal(),rule);
        var changes=new ArrayList<Map<String,String>>();
        for (var rule : replacement.rules()) {
          var reader=rule.reader().principal();
          if (reader.equals(owner) || !composed && rule.exposure()==TwinLinkPolicy.Exposure.WITH_INPUTS)
            throw new IllegalArgumentException("Invalid reader or exposure for this source");
          if (rule.equals(prior.remove(reader))) continue;
          if (rule.expires()<=System.currentTimeMillis()) throw new IllegalArgumentException("Expired twin link rule");
          changes.add(Map.of("reader",reader,"serial",UUID.randomUUID().toString(),"body",Utils.Json.asString(rule)));
        }
        args.put("removed",List.copyOf(prior.keySet()));
        args.put("changes",changes);
        args.put("revision",current.revision()+1);
        tx.run(match+"""
            SET c.klabLinkRevision=$revision
            WITH c MATCH (c)-[:HAS_LINK_RULE]->(r:KlabLinkRule)
            WHERE r.reader IN $removed OR r.owner<>$owner DETACH DELETE r
            """,args).consume();
        tx.run(match+"""
            UNWIND $changes AS rule
            MERGE (c)-[:HAS_LINK_RULE]->(r:KlabLinkRule {reader:rule.reader})
            SET r.owner=$owner,r.serial=rule.serial,r.body=rule.body
            """,args).consume();
        return new TwinLinkPolicy(current.revision()+1,replacement.rules());
      });
    }
  }
}
