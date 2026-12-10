package org.integratedmodelling.klab.services.runtime.neo4j;

import java.util.*;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.knowledge.WorldviewCommitment;
import org.integratedmodelling.klab.api.knowledge.DefaultObserver;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceValues;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Decision;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Permission;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.neo4j.driver.Driver;
import org.neo4j.driver.exceptions.Neo4jException;

/** Source authority and lease access share the same Neo4j transaction and context lock. */
final class Neo4jSourceExport {
  static SourceExport.Reply exchange(Driver driver, SourceExport.Request request, UserScope caller) {
    return exchange(driver,request,caller,null);
  }

  static SourceExport.Reply exchange(Driver driver, SourceExport.Request request, UserScope caller,Decision delegated) {
    String source = request.source().contextId();
    var op = request.operation();
    var options = new HashMap<String,Object>();
    if (op == SourceExport.Operation.OPEN) {
      options.put("profile", request.profile());
      options.put("focus", request.source().focusPath());
      if (request.source().observerId() != null) options.put("observer", request.source().observerId());
    }
    if (request.lease() != null) {
      options.put("lease", request.lease().toString());
      options.put("generation", request.generation().toString());
    }
    if (request.cursor() != null) {
      options.put("cursor", request.cursor().toString());
      options.put("limit", (long) request.limit());
    }
    try (var session = driver.session(); var tx = session.beginTransaction()) {
      boolean watch = op == SourceExport.Operation.OPEN || op == SourceExport.Operation.RENEW;
      if (watch) {
        // Only authorized principals may enroll a source in commit capture. Check again under
        // the lock because the durable policy can change while draining earlier commits.
        var rows = tx.run("""
            MATCH (c:Context {id:$source})
            RETURN c{.user,.rights,.deploymentPending,.templateDeadline,.klabExportTwin,.klabExportGeneration} AS policy
            """, Map.of("source", source));
        if (!rows.hasNext()) throw new SourceExport.Failure(SourceExport.Reason.NOT_FOUND);
        var policy = rows.single().get("policy").asMap();
        if (delegated == null) authorize(policy,caller);
        else SourceExportPolicies.authorize(tx,source,policy,delegated);
      }
      var guard = tx.run("CALL klab.federation.guard($source,$watch) YIELD value RETURN value",
          Map.of("source", source, "watch",watch))
          .single().get("value").asMap();
      check(guard);
      String account;
      if (delegated == null) {
        authorize(guard,caller);
        account = principal(caller);
      } else {
        if (delegated.permission() != Permission.HEADERS
            || op == SourceExport.Operation.OPEN && !request.source().equals(delegated.selection().source()))
          throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
        var consent=SourceExportPolicies.authorize(tx,source,guard,delegated);
        account = consent.principal();
        if (watch) {
          long until=Math.min(consent.policy().expires(),delegated.expires());
          options.put("until",Math.min(until,(long)guard.get("until")));
          if (consent.policy().selection().permissions().contains(Permission.HISTORY)
              && delegated.selection().permissions().contains(Permission.HISTORY)) options.put("historyUntil",until);
        }
      }
      if (watch) options.putIfAbsent("until", guard.get("until"));
      var result = tx.run("CALL klab.federation.exchange($source,$caller,$op,$options) YIELD value RETURN value",
          Map.of("source",source, "caller",account, "op",op.name().toLowerCase(Locale.ROOT),
              "options",options)).single().get("value").asMap();
      tx.commit();
      check(result);
      UUID twin = uuid(result.getOrDefault("twin", guard.get("klabExportTwin")));
      UUID generation = uuid(result.getOrDefault("generation", guard.get("klabExportGeneration")));
      SourceExport.Profile profile = null;
      SourceExport.Grant grant = null;
      SourceExport.Page page = null;
      String fingerprint = null;
      if (result.containsKey("name")) {
        var description = new HashMap<>(result);
        if (description.remove("commitment") instanceof String commitment) {
          fingerprint = Utils.Json.parseObject(commitment, WorldviewCommitment.class).fingerprint();
          description.put("worldviewCommitmentFingerprint", fingerprint);
        }
        profile = Utils.Json.convertMap(description, SourceExport.Profile.class);
      }
      if (result.containsKey("lease")) {
        grant = new SourceExport.Grant(uuid(result.get("lease")), (long) result.get("expires"),
            (long) result.get("cut"),uuid(result.get("snapshot")),uuid(result.get("changesStart")),
            fingerprint);
      }
      if (result.containsKey("records")) page = Utils.Json.convertMap(result, SourceExport.Page.class);
      return new SourceExport.Reply(request.version(), request.source().runtimeId(), source, twin, generation,
          profile, grant, page, Boolean.TRUE.equals(result.get("released")));
    } catch (Neo4jException failure) {
      if ("Neo.ClientError.Procedure.ProcedureNotFound".equals(failure.code()))
        throw new UnsupportedOperationException("The graph host does not provide the source journal", failure);
      throw failure;
    }
  }

  static String principal(UserScope caller) {
    String issuer = caller instanceof ServiceUserScope service ? service.authenticatedIssuer() : caller.getUser().getServerURL();
    return DefaultObserver.identity(caller.getUser(),Objects.toString(issuer,""));
  }

  /** One source-root lock covers the verified owner, current selection, live lease and publication receipt. */
  static String authorizeWindow(Driver driver, SourceValues.Request request, UserScope caller) {
    return authorizeWindow(driver,request,caller,null);
  }

  static String authorizeWindow(Driver driver, SourceValues.Request request, UserScope caller,Decision delegated) {
    return authorizeWindow(driver,request,caller,delegated,null);
  }
  static String authorizeWindow(Driver driver, SourceValues.Request request, UserScope caller,Decision delegated,Long sequence) {
    return receipt(driver,request.publication(),caller,delegated,Permission.VALUES,sequence).value();
  }

  static SourceValues.Evidence evidence(Driver driver, SourceValues.Revision revision,Decision delegated) {
    return evidence(driver,revision,delegated,null);
  }

  static SourceValues.Evidence evidence(Driver driver, SourceValues.Revision revision,Decision delegated,SourceValues.AuthorityIdentity expected) {
    return evidence(driver,revision,delegated,expected,null);
  }
  static SourceValues.Evidence evidence(Driver driver, SourceValues.Revision revision,Decision delegated,SourceValues.AuthorityIdentity expected,Long sequence) {
    var publication = receipt(driver,revision,null,delegated,Permission.PROVENANCE,sequence);
    if (publication.value() == null) throw new SourceExport.Failure(SourceExport.Reason.PROFILE);
    var recorded = Utils.Json.parseObject(publication.value(),SourceValues.Production.class);
    var bearer = publication.bearer();
    var observer = publication.observer();
    if (expected!=null && (bearer==null || publication.policy()==null || publication.policy().bearers().stream()
        .noneMatch(b -> b.participant().equals(bearer) && b.identity().equals(expected))))
      throw new org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition.Conflict("The source has no matching bearer declaration");
    var visible = new SourceValues.Production(recorded.activityId(),recorded.activityUrn(),recorded.effect(),
        recorded.observable(),recorded.unit(),recorded.support(),recorded.coverage(),
        bearer == null ? null : bearer.id(),observer == null ? null : observer.id(),recorded.semantics());
    return new SourceValues.Evidence(revision.twin(),revision.generation(),revision.observationId(),revision.revision(),
        visible,bearer,observer,expected);
  }

  private record Publication(String value,SourceValues.Participant bearer,SourceValues.Participant observer,
                             org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Policy policy) {}

  private static SourceValues.Participant participant(org.neo4j.driver.Value fields) {
    if (fields.isNull()) return null;
    long id = fields.get(0).asLong(0);
    String urn = fields.get(1).asString("");
    String observable = fields.get(2).asString("");
    return id > 0 && !urn.isBlank() && !observable.isBlank() ? new SourceValues.Participant(id,urn,observable) : null;
  }

  /** Latest visible change for this asset at a retained source sequence, including removals. */
  private static String headerAt(org.neo4j.driver.Transaction tx,Map<String,Object> args,String key) {
    var parameters = new HashMap<>(args);
    parameters.put("key",key);
    var found = tx.run("""
        MATCH (r:KlabExportRow {lease:$lease,key:$key}) WHERE r.sequence<=$sequence
        RETURN r.body AS body ORDER BY r.sequence DESC LIMIT 1
        """,parameters);
    return found.hasNext() ? found.single().get("body").asString(null) : null;
  }

  private static SourceValues.Participant visibleAt(org.neo4j.driver.Transaction tx,Map<String,Object> args,SourceValues.Participant participant) {
    if (participant==null || !args.containsKey("sequence")) return participant;
    return headerAt(tx,args,"o:"+participant.id())==null ? null : participant;
  }

  private static Publication receipt(Driver driver, SourceValues.Revision request, UserScope caller,Decision delegated,Permission operation,Long sequence) {
    String context = request.source().contextId();
    var args = new HashMap<>(Map.<String,Object>of("source",context,"twin",request.twin().toString(),
        "generation",request.generation().toString(),"lease",request.lease().toString(),
        "key","o:"+request.observationId(),"id",request.observationId(),"revision",request.revision()));
    try (var session = driver.session();var tx = session.beginTransaction()) {
      var guard = tx.run("CALL klab.federation.guard($source,false) YIELD value RETURN value",args).single().get("value").asMap();
      check(guard);
      SourceExportPolicies.Authorized consent = null;
      if (delegated == null) {
        authorize(guard,caller);
        String owner = principal(caller);
        if (!caller.getUser().getUsername().equals(guard.get("user")) || !owner.equals(guard.get("ownerAccount")))
          throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
        args.put("principal",owner);
      } else {
        if (delegated.permission() != operation)
          throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
        consent = SourceExportPolicies.authorize(tx,context,guard,delegated);
        args.put("principal",consent.principal());
      }
      if (!args.get("twin").equals(guard.get("klabExportTwin")) || !args.get("generation").equals(guard.get("klabExportGeneration")))
        throw new SourceExport.Failure(SourceExport.Reason.GENERATION);
      var lease = tx.run("""
          MATCH (l:KlabExportLease {source:$source,lease:$lease,generation:$generation,caller:$principal})
          WHERE l.expires>timestamp() RETURN l.expires AS expires
          """,args);
      if (!lease.hasNext()) throw new SourceExport.Failure(SourceExport.Reason.EXPIRED);
      var selection = tx.run("MATCH (r:KlabExportCurrent {lease:$lease,key:$key}) RETURN r.body AS body",args);
      if (!selection.hasNext()) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
      String body = selection.single().get("body").asString();
      if (sequence!=null) {
        if (consent==null || !consent.policy().selection().permissions().contains(Permission.HISTORY)
            || !delegated.selection().permissions().contains(Permission.HISTORY)) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
        args.put("sequence",sequence);
        if (!tx.run("""
            MATCH (l:KlabExportLease {lease:$lease}), (c:Context {id:$source})
            WHERE l.cut<=$sequence AND $sequence<=coalesce(c.klabExportSequence,0) RETURN l.lease
            """,args).hasNext()) throw new SourceExport.Failure(SourceExport.Reason.SELECTION);
        body = headerAt(tx,args,"o:"+request.observationId());
        if (body==null) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
      }
      var header = Utils.Json.parseObject(body,SourceExport.Header.class);
      if (!request.revision().equals(header.properties().get("storageRevision")))
        throw new org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition.Conflict("The selected storage revision changed");
      var publication = tx.run("""
          MATCH (o:Observation {id:$id})-[:HAS_STORAGE_REVISION]->(r:StorageRevision {ownerContextId:$source,root:$revision})
          WHERE coalesce(o.ownerContextId,o.`im:context-id`)=$source
          """ + (sequence==null ? " AND o.storageRevision=$revision " : "") + (operation == Permission.PROVENANCE ? """
              RETURN r.production AS value,
                CASE WHEN r.bearerId IS NOT NULL AND EXISTS {
                  MATCH (:KlabExportCurrent {lease:$lease,key:'o:'+toString(r.bearerId)})
                } THEN [r.bearerId,r.bearerUrn,r.bearerObservable] END AS bearer,
                CASE WHEN r.observerId IS NOT NULL AND EXISTS {
                  MATCH (:KlabExportCurrent {lease:$lease,key:'o:'+toString(r.observerId)})
                } THEN [r.observerId,r.observerUrn,r.observerObservable] END AS observer
              """ : " RETURN r.operation AS value"),args);
      if (!publication.hasNext()) throw new UnsupportedOperationException("The selected observation has no immutable publication receipt");
      var row = publication.single();
      var value = new Publication(row.get("value").asString(null),visibleAt(tx,args,participant(row.get("bearer"))),
          visibleAt(tx,args,participant(row.get("observer"))),
          consent==null ? null : consent.policy());
      tx.commit();
      return value;
    } catch (Neo4jException failure) {
      if ("Neo.ClientError.Procedure.ProcedureNotFound".equals(failure.code()))
        throw new UnsupportedOperationException("The graph host does not provide authorized value windows", failure);
      throw failure;
    }
  }

  private static void authorize(Map<String,Object> fields, UserScope caller) {
    requireAvailable(fields);
    if (!KnowledgeGraphNeo4j.authorizesPersistedContext(fields, caller))
      throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
  }

  static void requireAvailable(Map<String,Object> fields) {
    check(fields);
    if (Boolean.TRUE.equals(fields.get("deploymentPending")) || fields.get("templateDeadline") instanceof Number deadline
        && deadline.longValue() <= System.currentTimeMillis())
      throw new SourceExport.Failure(SourceExport.Reason.NOT_FOUND);
  }

  private static void check(Map<String,Object> fields) {
    if (fields.get("error") instanceof String reason)
      throw new SourceExport.Failure(SourceExport.Reason.valueOf(reason));
  }

  private static UUID uuid(Object value) { return value == null ? null : UUID.fromString((String) value); }
}
