package org.integratedmodelling.klab.services.statistics;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;
import static org.integratedmodelling.klab.services.statistics.CreditPolicy.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.*;
import java.time.*;
import java.util.*;

/** Read incident evidence separately from usage. Only a confirmed source key links a commit. */
final class IncidentReports {
  private static final ObjectMapper JSON=new ObjectMapper();
  private final UsageInbox.Connections connections;
  IncidentReports(UsageInbox.Connections connections) { this.connections=connections; }

  static void create(Statement s) throws SQLException {
    s.execute("""
        CREATE TABLE IF NOT EXISTS incident_link (
          receipt char(64) PRIMARY KEY REFERENCES usage_inbox(digest) ON DELETE CASCADE,
          incident_build varchar(256) NOT NULL, linked_commit varchar(128))
        """);
    var db=s.getConnection();
    // Existing Stage 1 incidents have only their envelope and fingerprint indexed.
    try (var read=db.createStatement()) {
      while (true) {
        int count=0;
        try (var rows=read.executeQuery("""
            SELECT i.digest,i.payload FROM usage_inbox i WHERE i.kind='INCIDENT' AND NOT EXISTS
              (SELECT 1 FROM incident_link l WHERE l.receipt=i.digest) LIMIT 256
            """)) {
          while (rows.next()) {
            index(db,rows.getString(1),decode(rows.getString(2)).fault());
            count++;
          }
        }
        if (count<256) break;
      }
    }
    s.execute("CREATE INDEX IF NOT EXISTS report_period ON usage_inbox(issuer,kind,occurred_ms)");
    s.execute("""
        CREATE TABLE IF NOT EXISTS incident_decision (
          issuer varchar(128), fingerprint char(64), revision integer, actor varchar(128),
          decided_ms bigint, state varchar(16), owner_id varchar(128), fixed_build varchar(256),
          PRIMARY KEY(issuer,fingerprint,revision))
        """);
    s.execute("""
        CREATE TABLE IF NOT EXISTS investigation_access (
          issuer varchar(128), actor varchar(128), accessed_ms bigint, target varchar(256))
        """);
  }

  static void index(Connection db,String digest,Fault fault) throws SQLException {
    try (var s=db.prepareStatement("INSERT INTO incident_link VALUES (?,?,?) ON CONFLICT DO NOTHING")) {
      s.setString(1,digest);
      s.setString(2,fault.build());
      s.setString(3,fault.commit());
      s.executeUpdate();
    }
  }

  record Decision(int revision,String actor,long at,String state,String owner,String fixedBuild) {}
  record Change(Integer expectedRevision,String state,String owner,String fixedBuild) {}
  record Signature(String fingerprint,String build,String phase,String code,String type) {}
  record Occurrence(String digest,long at,String runtime,String epoch,String twin,String project,String receipt) {}
  record Summary(Signature signature,long first,long last,long occurrences,long linked,long unlinked,
                 int commits,int accounts,Map<String,Long> days,Decision decision,String alert,
                 List<Occurrence> examples) {}
  record ListView(long occurrences,List<Summary> rows) {}
  record Detail(String digest,String producer,String epoch,Event incident,String receipt,String policy,
                String credits,List<Asset> assets,List<Decision> decisions) {}

  private static final class Group {
    long first=Long.MAX_VALUE,last,count,linked;
    final Set<String> commits=new HashSet<>(),accounts=new HashSet<>();
    final Map<String,Long> days=new TreeMap<>();
    final List<Occurrence> examples=new ArrayList<>();

    Summary finish(Signature signature,Decision decision) {
      String alert=decision==null ? "NEW" :
          decision.state.equals("FIXED") && last>decision.at ? "RECURRENCE" : null;
      return new Summary(signature,first,last,count,linked,count-linked,commits.size(),accounts.size(),
          days,decision,alert,examples);
    }
  }

  static void audit(Connection db,String issuer,String actor,String target) throws SQLException {
    try (var s=db.prepareStatement("INSERT INTO investigation_access VALUES (?,?,?,?)")) {
      s.setString(1,issuer);
      s.setString(2,actor);
      s.setLong(3,System.currentTimeMillis());
      s.setString(4,target);
      s.executeUpdate();
    }
  }

  private static final String LINK="""
      FROM usage_inbox i JOIN incident_link l ON l.receipt=i.digest LEFT JOIN usage_inbox c ON c.issuer=i.issuer AND c.producer=i.producer
        AND c.epoch=i.epoch AND c.kind='COMMIT' AND c.source_id=l.linked_commit AND c.twin_url=i.twin_url
      """;

  private static List<Decision> decisions(Connection db,String issuer,String fingerprint) throws SQLException {
    try (var s=db.prepareStatement("""
        SELECT * FROM incident_decision WHERE issuer=? AND fingerprint=? ORDER BY revision DESC
        """)) {
      s.setString(1,issuer);
      s.setString(2,fingerprint);
      var entries=new ArrayList<Decision>();
      try (var r=s.executeQuery()) { while (r.next()) entries.add(decision(r)); }
      return entries;
    }
  }

  private static Decision decision(ResultSet r) throws SQLException {
    return new Decision(r.getInt("revision"),r.getString("actor"),r.getLong("decided_ms"),
        r.getString("state"),r.getString("owner_id"),r.getString("fixed_build"));
  }

  private static Event decode(String text) throws SQLException {
    try { return JSON.readValue(text,Event.class); }
    catch (JsonProcessingException e) { throw new SQLException("Unreadable incident evidence",e); }
  }

  ListView query(String issuer,String actor,Map<String,String> filter) throws SQLException {
    var sql=new StringBuilder("""
        SELECT i.digest,i.payload,i.producer,i.epoch,c.digest AS receipt,c.subject_id,
          d.revision,d.actor,d.decided_ms,d.state,d.owner_id,d.fixed_build
        """+LINK+"""
        LEFT JOIN incident_decision d ON d.issuer=i.issuer AND d.fingerprint=i.fingerprint
        AND d.revision=(SELECT MAX(a.revision) FROM incident_decision a
          WHERE a.issuer=i.issuer AND a.fingerprint=i.fingerprint)
        WHERE i.issuer=? AND i.kind='INCIDENT'
        """);
    var args=new ArrayList<Object>();
    args.add(issuer);
    for (var entry:filter.entrySet()) {
      var clause=switch (entry.getKey()) {
        case "from" -> "i.occurred_ms>=?";
        case "to" -> "i.occurred_ms<?";
        case "fingerprint" -> "i.fingerprint=?";
        case "producer" -> "i.producer=?";
        case "project" -> "i.project_urn=?";
        case "twin" -> "i.twin_url=?";
        case "build" -> "l.incident_build=?";
        case "receipt" -> "c.digest=?";
        default -> throw new IllegalArgumentException("Invalid incident filter");
      };
      sql.append(" AND ").append(clause);
      if (clause.contains("occurred_ms")) args.add(Long.parseLong(entry.getValue()));
      else args.add(entry.getValue());
    }
    if (filter.containsKey("from") && filter.containsKey("to"))
      check(Long.parseLong(filter.get("from"))<Long.parseLong(filter.get("to")),"Invalid period");
    sql.append(" ORDER BY i.occurred_ms DESC,i.digest");
    try (var db=connections.open(); var s=db.prepareStatement(sql.toString())) {
      audit(db,issuer,actor,"incidents");
      db.setAutoCommit(false);
      for (int i=0;i<args.size();i++) s.setObject(i+1,args.get(i));
      s.setFetchSize(128);
      s.setQueryTimeout(45);
      var groups=new LinkedHashMap<Signature,Group>();
      var decisions=new HashMap<String,Decision>();
      long total=0;
      try (var r=s.executeQuery()) {
        while (r.next()) {
          var e=decode(r.getString("payload"));
          var f=e.fault();
          var key=new Signature(f.fingerprint(),f.build(),f.phase(),f.code(),f.type());
          var g=groups.computeIfAbsent(key,k->new Group());
          check(groups.size()<=1000 && ++total<=100000,"Narrow the incident period");
          if (r.getObject("revision")!=null) decisions.put(f.fingerprint(),decision(r));
          g.count++;
          g.first=Math.min(e.at(),g.first);
          g.last=Math.max(e.at(),g.last);
          g.days.merge(Instant.ofEpochMilli(e.at()).atZone(ZoneOffset.UTC).toLocalDate().toString(),1L,Long::sum);
          String receipt=r.getString("receipt");
          if (receipt!=null) {
            g.linked++;
            g.commits.add(receipt);
            if (r.getString("subject_id")!=null) g.accounts.add(r.getString("subject_id"));
          }
          if (g.examples.size()<20) g.examples.add(new Occurrence(r.getString("digest"),e.at(),
              r.getString("producer"),r.getString("epoch"),e.twin().url(),e.twin().project(),receipt));
        }
      }
      db.commit();
      return new ListView(total,groups.entrySet().stream()
          .map(e->e.getValue().finish(e.getKey(),decisions.get(e.getKey().fingerprint))).toList());
    }
  }

  Detail detail(String issuer,String actor,String digest) throws SQLException {
    try (var db=connections.open(); var s=db.prepareStatement("""
        SELECT i.producer,i.epoch,i.payload,c.digest AS receipt,c.payload AS root,e.version,e.amount
        """+LINK+"""
        LEFT JOIN credit_entry e ON e.issuer=i.issuer AND e.receipt=c.digest
          AND e.seq=(SELECT max(h.seq) FROM credit_entry h WHERE h.issuer=i.issuer AND h.receipt=c.digest)
        WHERE i.issuer=? AND i.kind='INCIDENT' AND i.digest=?
        """)) {
      audit(db,issuer,actor,digest);
      s.setString(1,issuer);
      s.setString(2,digest);
      try (var r=s.executeQuery()) {
        if (!r.next()) throw new CreditLedger.Missing();
        var e=decode(r.getString("payload"));
        var m=r.getString("root")==null ? null : decode(r.getString("root")).measurement();
        return new Detail(digest,r.getString("producer"),r.getString("epoch"),e,r.getString("receipt"),
            r.getString("version"),r.getString("amount"),
            m==null ? List.of() : m.work().stream().flatMap(w->w.assets().stream()).distinct().toList(),
            decisions(db,issuer,e.fault().fingerprint()));
      }
    }
  }

  Decision change(String issuer,String actor,String digest,Change update) throws SQLException {
    check(update!=null && update.expectedRevision!=null && update.state!=null &&
        Set.of("OPEN","INVESTIGATING","FIXED").contains(update.state) && key(update.owner)
        && ("FIXED".equals(update.state) ? symbol(update.fixedBuild) : update.fixedBuild==null),
        "Supply owner, state, expected revision and a build only for fixes");
    var detail=detail(issuer,actor,digest);
    int current=detail.decisions.isEmpty() ? 0 : detail.decisions.getFirst().revision;
    if (update.expectedRevision!=current) throw new CreditLedger.Conflict("Reload the current investigation");
    var decision=new Decision(current+1,actor,System.currentTimeMillis(),update.state,update.owner,update.fixedBuild);
    try (var db=connections.open(); var s=db.prepareStatement("INSERT INTO incident_decision VALUES (?,?,?,?,?,?,?,?)")) {
      s.setString(1,issuer);
      s.setString(2,detail.incident.fault().fingerprint());
      s.setInt(3,decision.revision);
      s.setString(4,actor);
      s.setLong(5,decision.at);
      s.setString(6,decision.state);
      s.setString(7,decision.owner);
      s.setString(8,decision.fixedBuild);
      s.executeUpdate();
      return decision;
    } catch (SQLException collision) {
      if ("23505".equals(collision.getSQLState())) throw new CreditLedger.Conflict("Reload the current investigation");
      throw collision;
    }
  }
}
