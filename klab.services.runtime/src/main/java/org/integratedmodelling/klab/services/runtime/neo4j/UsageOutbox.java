package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Transaction;

/** Database-owned rows, deliberately unattached to any context or exported asset. */
final class UsageOutbox {
  static final ObjectMapper JSON = new ObjectMapper();
  final Producer producer;
  private final Driver driver;
  private final String owner;

  UsageOutbox(Driver driver, String issuer, String runtime) {
    this.driver = driver;
    if (!key(issuer) || !key(runtime) || "admin".equals(runtime))
      throw new IllegalArgumentException("Invalid Statistics issuer or Runtime ID");
    owner = digest(issuer, runtime);
    driver.executableQuery("""
        CREATE CONSTRAINT usage_owner IF NOT EXISTS
        FOR (n:UsageProducer) REQUIRE n.owner IS UNIQUE
        """).execute();
    driver.executableQuery("""
        CREATE CONSTRAINT usage_key IF NOT EXISTS
        FOR (n:UsageReceipt) REQUIRE (n.owner,n.sourceKey) IS UNIQUE
        """).execute();
    driver.executableQuery("""
        CREATE INDEX usage_due IF NOT EXISTS FOR (n:UsageReceipt) ON (n.owner,n.state,n.due)
        """).execute();
    String epoch = driver.executableQuery("""
        MERGE (p:UsageProducer {owner:$owner}) ON CREATE SET p.epoch=randomUUID()
        RETURN p.epoch AS epoch
        """).withParameters(Map.of("owner", owner)).execute().records().getFirst().get("epoch").asString();
    producer = new Producer(issuer, runtime, epoch);
  }

  void append(Transaction tx, Event event) {
    if (event.kind() != Kind.COMMIT || !event.valid())
      throw new IllegalArgumentException("Invalid usage receipt");
    try {
      tx.run("""
          CREATE (:UsageReceipt {owner:$owner,sourceKey:$key,body:$body,state:'pending',due:0})
          """, Map.of("owner", owner, "key", event.id(), "body", JSON.writeValueAsString(event))).consume();
    } catch (java.io.IOException invalid) {
      throw new IllegalStateException("Cannot persist usage receipt", invalid);
    }
  }

  record Lease(String state, String token, List<Event> events) {}

  Lease claim(String state, long now) throws java.io.IOException {
    var token = UUID.randomUUID().toString();
    var rows = driver.executableQuery("""
        MATCH (n:UsageReceipt {owner:$owner,state:$state}) WHERE n.due <= $now
        WITH n ORDER BY n.due,n.sourceKey LIMIT $limit
        SET n.lockVersion=coalesce(n.lockVersion,0)+1
        WITH n WHERE n.due <= $now AND n.state=$state
        SET n.lease=$token,n.due=$now+60000
        RETURN n.body AS body
        """).withParameters(Map.of("owner",owner,"state",state,"now",now,"limit",MAX_EVENTS,
            "token",token)).execute().records();
    List<Event> events = new ArrayList<>();
    for (var row : rows) events.add(JSON.readValue(row.get("body").asString(), Event.class));
    return new Lease(state, token, events);
  }

  void finish(Lease lease, List<Status> results, long now) {
    var rows = new ArrayList<Map<String,Object>>();
    for (int i = 0; i < results.size(); i++) {
      var status = results.get(i);
      String next = switch (status) {
        case ACCEPTED, DUPLICATE -> "retained";
        case MISSING -> "pending";
        case INVALID, CONFLICT -> "quarantine";
        case RETRY -> lease.state;
      };
      rows.add(Map.of("id",lease.events.get(i).id(),"state",next,"result",status.name(),
          "due",now + (status == Status.RETRY ? 10000 : next.equals("retained") ? 3600000 : 0)));
    }
    driver.executableQuery("""
        UNWIND $rows AS row
        MATCH (n:UsageReceipt {owner:$owner,sourceKey:row.id}) WHERE n.lease=$token
        SET n.state=row.state,n.due=row.due,n.result=row.result,
            n.accepted=CASE WHEN row.state='retained' AND row.result<>'RETRY'
                       THEN coalesce(n.accepted,$now) ELSE n.accepted END
        REMOVE n.lease
        WITH n WHERE n.state='retained' AND n.result='DUPLICATE' AND n.accepted < $cutoff
        DELETE n
        """).withParameters(Map.of("owner",owner,"token",lease.token,"rows",rows,"now",now,
            "cutoff",now - java.time.Duration.ofDays(30).toMillis())).execute();
  }
}
