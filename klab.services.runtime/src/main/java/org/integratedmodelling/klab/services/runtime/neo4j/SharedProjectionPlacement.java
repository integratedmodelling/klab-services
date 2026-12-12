package org.integratedmodelling.klab.services.runtime.neo4j;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.services.runtime.objects.Coordination.Handoff;
import org.integratedmodelling.klab.api.services.runtime.objects.Coordination.Twin;
import org.integratedmodelling.klab.api.services.runtime.objects.Coordination.Writer;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.neo4j.driver.Driver;

/** Storage-side CAS for on-demand projections. Every writer locks the same KlabComposition record. */
public final class SharedProjectionPlacement {
  public record Enrollment(Twin twin,String witness) {}
  private final Driver driver;
  SharedProjectionPlacement(Driver driver) { this.driver = driver; }

  static String key(Writer writer) {
    if (writer == null) return null;
    return writer.placement().generation()+"/"+writer.placement().epoch()+"/"+writer.incarnation()+"/"+writer.placement().host();
  }

  public static UUID twinId(String context) {
    if (!TwinComposition.isProjection(context)) throw new IllegalArgumentException("Expected a composed twin");
    return UUID.fromString(context.substring(context.length()-36));
  }

  /** Null for an unmanaged intent or an unknown request. The caller still goes through ordinary source authorization. */
  public UUID managed(String principal,UUID request,String context) {
    if ((request == null)==(context == null)) throw new IllegalArgumentException("Expected one composition key");
    boolean byContext = context != null;
    try (var session = driver.session()) {
      return session.executeRead(tx -> {
        var matches = tx.run("MATCH (c:KlabComposition {principal:$principal,"+(byContext?"context":"request")
            + ":$key}) WHERE c.fence IS NOT NULL RETURN c.context AS id",
            Map.of("principal",principal,"key",byContext?context:request.toString()));
        return matches.hasNext() ? twinId(matches.single().get("id").asString()) : null;
      });
    }
  }

  public String witness(String principal,UUID request) {
    try (var session = driver.session()) {
      return session.executeRead(tx -> {
        var result = tx.run("MATCH (c:KlabComposition {principal:$principal,request:$request}) RETURN c.storageWitness AS witness",
            Map.of("principal",principal,"request",request.toString()));
        if (!result.hasNext()) throw new SourceExport.Failure(SourceExport.Reason.NOT_FOUND);
        return result.single().get("witness").asString(null);
      });
    }
  }

  /** Freeze the fixed writer first. A crash or loss of quorum here leaves a recoverable pending enrollment. */
  public Enrollment begin(String principal,UUID request,String host,String context,String witness) {
    if (witness == null || !witness.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Missing storage witness");
    try (var session = driver.session()) {
      return session.executeWrite(tx -> {
        var rows = tx.run("""
            MATCH (c:KlabComposition {principal:$principal,request:$request,context:$context}) SET c.state=c.state
            WITH c WHERE c.state='ACTIVE' AND c.delegation IS NULL AND c.scientific IS NULL AND c.leaves IS NULL
              AND size(coalesce(c.parents,[]))=0
              AND NOT EXISTS {
                MATCH (l:KlabExportLease {source:c.context})
                WHERE l.generation=c.klabExportGeneration AND l.expires>timestamp()
              }
            RETURN c.payload AS payload,c.fence AS fence,c.placementGeneration AS generation,c.storageWitness AS witness
            """,Map.of("principal",principal,"request",request.toString(),"context",context));
        if (!rows.hasNext()) throw new TwinComposition.Conflict("Only an active on-demand leaf composition can enroll");
        var row = rows.single();
        var original = Utils.Json.parseObject(row.get("payload").asString(),TwinComposition.class);
        if (!original.hostId().equals(host)) throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
        String generation = row.get("generation").asString(null);
        String proof = row.get("witness").asString(null);
        if (generation == null) {
          generation = UUID.randomUUID().toString();
          proof = witness;
          tx.run("""
              MATCH (c:KlabComposition {context:$context})
              SET c.fence='enrolling',c.placementGeneration=$generation,c.storageWitness=$witness
              """,Map.of("context",context,"generation",generation,"witness",proof)).consume();
        }
        return new Enrollment(new Twin(twinId(context),UUID.fromString(generation),context,host,0,1),proof);
      });
    }
  }

  public void activate(Writer writer) {
    if (writer.placement().epoch()!=1) throw new IllegalArgumentException("Initial writer requires epoch one");
    install(null,writer);
  }

  public void install(Handoff transfer) {
    var before = transfer.predecessor();
    var after = transfer.successor();
    var prior = before.placement();
    var next = after.placement();
    if (!prior.twin().equals(next.twin()) || !prior.generation().equals(next.generation()) || !prior.context().equals(next.context())
        || !before.storageWitness().equals(after.storageWitness()) || next.epoch()!=Math.addExact(prior.epoch(),1))
      throw new IllegalArgumentException("Inconsistent shared-store handoff");
    install(before,after);
  }

  private void install(Writer before,Writer after) {
    var target = after.placement();
    if (!twinId(target.context()).equals(target.twin())) throw new IllegalArgumentException("Mismatched composition identity");
    try (var session = driver.session()) {
      session.executeWrite(tx -> {
        var args = Map.<String,Object>of("context",target.context(),"generation",target.generation().toString(),
            "witness",after.storageWitness(),"next",key(after));
        var rows = tx.run("""
            MATCH (c:KlabComposition {context:$context,placementGeneration:$generation,storageWitness:$witness})
            SET c.state=c.state WITH c WHERE c.delegation IS NULL
            RETURN c.fence AS fence
            """,args);
        if (!rows.hasNext()) throw new TwinComposition.Conflict("The authoritative shared projection could not be reopened");
        String installed = rows.single().get("fence").asString();
        if (installed.equals(key(after))) return null;
        if (!Objects.equals(installed,before==null?"enrolling":key(before))
            && !(installed.equals("enrolling") && before!=null && before.placement().epoch()==1))
          throw new TwinComposition.Conflict("The shared graph has a different writer epoch");
        tx.run("MATCH (c:KlabComposition {context:$context}) SET c.fence=$next",args).consume();
        return null;
      });
    }
  }
}
