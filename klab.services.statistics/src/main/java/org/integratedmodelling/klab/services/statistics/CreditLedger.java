package org.integratedmodelling.klab.services.statistics;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;
import static org.integratedmodelling.klab.services.statistics.CreditCalculator.*;
import static org.integratedmodelling.klab.services.statistics.CreditPolicy.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.*;
import java.util.*;

/** Only Statistics writes credits. Policy and ledger history are insert-only. */
final class CreditLedger {
  private static final ObjectMapper JSON = new ObjectMapper();
  private final UsageInbox.Connections connections;

  CreditLedger(UsageInbox.Connections connections) { this.connections = connections; }

  static void create(Statement s) throws SQLException {
    s.execute("CREATE TABLE IF NOT EXISTS credit_lock (issuer varchar(128) PRIMARY KEY)");
    s.execute("""
        CREATE TABLE IF NOT EXISTS credit_policy (
          issuer varchar(128), version varchar(128), definition text NOT NULL,
          author varchar(160) NOT NULL, created_ms bigint NOT NULL, PRIMARY KEY(issuer,version))
        """);
    s.execute("""
        CREATE TABLE IF NOT EXISTS credit_publication (
          issuer varchar(128), version varchar(128), start_ms bigint NOT NULL, end_ms bigint,
          publisher varchar(160) NOT NULL, published_ms bigint NOT NULL, reason text NOT NULL,
          supersedes varchar(128), PRIMARY KEY(issuer,version), UNIQUE(issuer,start_ms),
          FOREIGN KEY(issuer,version) REFERENCES credit_policy)
        """);
    s.execute("""
        CREATE TABLE IF NOT EXISTS credit_entry (
          issuer varchar(128), receipt char(64), seq integer, entry_kind varchar(16) NOT NULL,
          producer varchar(128) NOT NULL, epoch varchar(128) NOT NULL, source_id varchar(128) NOT NULL,
          occurred_ms bigint NOT NULL, account varchar(256), authority text, twin text NOT NULL,
          version varchar(128), amount numeric(120,6), explanation text,
          actor varchar(160) NOT NULL, posted_ms bigint NOT NULL, reason text, linked_seq integer,
          PRIMARY KEY(issuer,receipt,seq), UNIQUE(issuer,producer,epoch,source_id,seq),
          FOREIGN KEY(issuer,version) REFERENCES credit_policy,
          FOREIGN KEY(issuer,receipt,linked_seq) REFERENCES credit_entry)
        """);
    s.execute("CREATE INDEX IF NOT EXISTS credit_account ON credit_entry(issuer,account,occurred_ms)");
    s.execute("""
        CREATE TABLE IF NOT EXISTS credit_queue (
          issuer varchar(128), receipt char(64) PRIMARY KEY REFERENCES usage_inbox(digest) ON DELETE CASCADE,
          received_ms bigint NOT NULL)
        """);
    s.execute("CREATE INDEX IF NOT EXISTS credit_wait ON credit_queue(issuer,received_ms,receipt)");
    // Pick up pre-upgrade measurements and explicitly classify old header-only receipts.
    s.execute("""
        INSERT INTO credit_queue(issuer,receipt,received_ms)
        SELECT i.issuer,i.digest,i.received_ms FROM usage_inbox i WHERE i.kind='COMMIT'
        AND NOT EXISTS (SELECT 1 FROM credit_entry e WHERE e.issuer=i.issuer AND e.receipt=i.digest)
        ON CONFLICT DO NOTHING
        """);
  }

  static void enqueue(Connection db,String issuer,String digest) throws SQLException {
    update(db,"INSERT INTO credit_queue(issuer,receipt,received_ms) VALUES (?,?,?)",
        issuer,digest,System.currentTimeMillis());
  }

  static final class Conflict extends RuntimeException {
    Conflict(String message) { super(message); }
  }
  static final class Missing extends RuntimeException {}

  record Decision(String reason,String supersedes) {}
  record Adjustment(String version,Integer expectedSequence,String reason) {}
  record PolicyInfo(CreditPolicy policy,String author,long createdAt,String publisher,Long publishedAt,
                    String reason,String supersedes) {}
  record Entry(String receipt,int sequence,String kind,String producer,String epoch,String sourceId,
               long at,String account,Authority authority,Twin twin,String version,String amount,
               Assessment assessment,String actor,long postedAt,String reason,Integer linkedSequence) {}
  record StatementView(String netCredits,long receipts,long pending,long queued,List<Entry> entries,
                       boolean truncated) {}
  record Simulation(String receipt,String before,Assessment after) {}
  record Preview(List<Simulation> rows,boolean truncated) {}

  private static String encode(Object value) throws SQLException {
    try { return value == null ? null : JSON.writeValueAsString(value); }
    catch (JsonProcessingException e) { throw new SQLException("Cannot encode credit record",e); }
  }

  private static <T> T decode(String value,Class<T> type) throws SQLException {
    try { return value == null ? null : JSON.readValue(value,type); }
    catch (JsonProcessingException e) { throw new SQLException("Invalid stored credit record",e); }
  }

  private static void bind(PreparedStatement sql,Object... args) throws SQLException {
    for (int i=0;i<args.length;i++) sql.setObject(i+1,args[i]);
  }

  private static void update(Connection db,String sql,Object... args) throws SQLException {
    try (var s = db.prepareStatement(sql)) {
      bind(s,args);
      s.executeUpdate();
    }
  }

  @FunctionalInterface private interface Read<T> { T read(ResultSet rows) throws SQLException; }

  private static <T> T query(Connection db,String sql,Read<T> read,Object... args) throws SQLException {
    try (var s = db.prepareStatement(sql)) {
      bind(s,args);
      try (var rows = s.executeQuery()) { return read.read(rows); }
    }
  }

  @FunctionalInterface private interface Action<T> { T run(Connection db) throws SQLException; }

  /** Serialize decisions and assessment batches across service replicas without locking ingestion. */
  private <T> T transaction(String issuer,Action<T> action) throws SQLException {
    try (var db = connections.open()) {
      db.setAutoCommit(false);
      try {
        if (issuer != null) {
          update(db,"INSERT INTO credit_lock VALUES (?) ON CONFLICT DO NOTHING",issuer);
          if (!query(db,"SELECT issuer FROM credit_lock WHERE issuer=? FOR UPDATE",ResultSet::next,issuer))
            throw new SQLException("Missing credit lock");
        } else db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        var result = action.run(db);
        db.commit();
        return result;
      } catch (SQLException | RuntimeException error) {
        db.rollback();
        throw error;
      }
    }
  }

  PolicyInfo draft(String issuer,String actor,CreditPolicy policy) throws SQLException {
    check(policy != null,"Missing draft");
    return transaction(issuer,db -> {
      var existing = policy(db,issuer,policy.version());
      if (existing != null) {
        if (existing.policy.equals(policy) && existing.author.equals(actor)) return existing;
        throw new Conflict("Version already exists. Choose a new version.");
      }
      update(db,"INSERT INTO credit_policy VALUES (?,?,?,?,?)",
          issuer,policy.version(),encode(policy),actor,System.currentTimeMillis());
      return policy(db,issuer,policy.version());
    });
  }

  private static final String POLICIES = """
      SELECT p.definition,p.author,p.created_ms,d.publisher,d.published_ms,d.reason,d.supersedes
      FROM credit_policy p LEFT JOIN credit_publication d ON d.issuer=p.issuer AND d.version=p.version
      WHERE p.issuer=?
      """;

  private static PolicyInfo info(ResultSet r) throws SQLException {
    return new PolicyInfo(decode(r.getString(1),CreditPolicy.class),r.getString(2),r.getLong(3),
        r.getString(4),r.getObject(5,Long.class),r.getString(6),r.getString(7));
  }

  private static PolicyInfo policy(Connection db,String issuer,String version) throws SQLException {
    return query(db,POLICIES+" AND p.version=?",r -> r.next() ? info(r) : null,issuer,version);
  }

  List<PolicyInfo> policies(String issuer) throws SQLException {
    try (var db = connections.open()) {
      return query(db,POLICIES+" ORDER BY p.created_ms DESC,p.version",r -> {
        var list = new ArrayList<PolicyInfo>();
        while (r.next()) list.add(info(r));
        return list;
      },issuer);
    }
  }

  PolicyInfo publish(String issuer,String actor,String version,Decision decision) throws SQLException {
    check(decision!=null && label(decision.reason,512),"Record a publication reason");
    return transaction(issuer,db -> {
      var draft = policy(db,issuer,version);
      if (draft == null) throw new Missing();
      if (draft.publishedAt != null) {
        if (actor.equals(draft.publisher) && decision.reason.equals(draft.reason)
            && Objects.equals(decision.supersedes,draft.supersedes)) return draft;
        throw new Conflict("Already published");
      }
      if (actor.substring(actor.indexOf('/')+1).equals(draft.author.substring(draft.author.indexOf('/')+1)))
        throw new SecurityException();
      long start = millis(draft.policy.validFrom());
      Long end = draft.policy.validUntil()==null ? null : millis(draft.policy.validUntil());
      long now = System.currentTimeMillis();
      check(start >= now,"Set a future effective time. Use an adjustment for historical work.");
      query(db,"SELECT version,start_ms,end_ms FROM credit_publication WHERE issuer=? ORDER BY start_ms DESC LIMIT 1",
          r -> {
            String required = null;
            if (r.next()) {
              Long previousEnd = r.getObject(3,Long.class);
              if (start<=r.getLong(2) || (previousEnd!=null && start<previousEnd))
                throw new Conflict("New versions must follow existing validity windows");
              if (previousEnd == null) required = r.getString(1);
            }
            if (!Objects.equals(required,decision.supersedes))
              throw new Conflict("Name the open version being superseded, or omit it after a closed window");
            return null;
          },issuer);
      update(db,"INSERT INTO credit_publication VALUES (?,?,?,?,?,?,?,?)",
          issuer,version,start,end,actor,now,decision.reason,decision.supersedes);
      return policy(db,issuer,version);
    });
  }

  private static CreditPolicy effective(Connection db,String issuer,long at) throws SQLException {
    // A successor permanently closes the preceding open version. Never revive it across a gap.
    return query(db,"""
        SELECT p.definition,d.end_ms FROM credit_publication d JOIN credit_policy p
        ON p.issuer=d.issuer AND p.version=d.version
        WHERE d.issuer=? AND d.start_ms<=? ORDER BY d.start_ms DESC LIMIT 1
        """,r -> {
          if (!r.next()) return null;
          Long end = r.getObject(2,Long.class);
          return end == null || at < end ? decode(r.getString(1),CreditPolicy.class) : null;
        },issuer,at);
  }

  private record Source(String digest,String producer,String epoch,Event event,long received) {}

  private static Source source(ResultSet r) throws SQLException {
    return new Source(r.getString("digest"),r.getString("producer"),r.getString("epoch"),
        decode(r.getString("payload"),Event.class),r.getLong("received_ms"));
  }

  private static void append(Connection db,String issuer,Source source,int seq,String kind,
                             String version,String amount,Assessment assessment,String actor,
                             String reason,Integer linked) throws SQLException {
    var event = source.event;
    update(db,"""
        INSERT INTO credit_entry(issuer,receipt,seq,entry_kind,producer,epoch,source_id,occurred_ms,
          account,authority,twin,version,amount,explanation,actor,posted_ms,reason,linked_seq)
        VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
        """,issuer,source.digest,seq,kind,source.producer,source.epoch,event.id(),event.at(),event.subject(),
        encode(event.measurement()==null ? null : event.measurement().authority()),encode(event.twin()),
        version,amount == null ? null : new BigDecimal(amount),encode(assessment),actor,
        System.currentTimeMillis(),reason,linked);
  }

  /** At most 64 roots per transaction. An interruption leaves the original queue intact. */
  int drain(String issuer) throws SQLException {
    return transaction(issuer,db -> {
      var sources = query(db,"""
          SELECT i.digest,i.producer,i.epoch,i.payload,i.received_ms
          FROM credit_queue q JOIN usage_inbox i ON i.digest=q.receipt AND i.issuer=q.issuer
          WHERE q.issuer=? ORDER BY q.received_ms,q.receipt LIMIT 64
          """,r -> {
            var list = new ArrayList<Source>();
            while (r.next()) list.add(source(r));
            return list;
          },issuer);
      for (var source : sources) {
        if (latest(db,issuer,source.digest)==null) {
          var event = source.event;
          var result = event.at()>source.received+300_000
              ? new Assessment(null,null,List.of("clock"),List.of())
              : assess(event,effective(db,issuer,event.at()));
          append(db,issuer,source,0,result.complete() ? "ORIGINAL" : "PENDING",result.version(),
              result.credits(),result,"statistics",null,null);
        }
        update(db,"DELETE FROM credit_queue WHERE issuer=? AND receipt=?",issuer,source.digest);
      }
      return sources.size();
    });
  }

  private static Entry entry(ResultSet r) throws SQLException {
    var amount = r.getBigDecimal("amount");
    return new Entry(r.getString("receipt"),r.getInt("seq"),r.getString("entry_kind"),
        r.getString("producer"),r.getString("epoch"),r.getString("source_id"),r.getLong("occurred_ms"),
        r.getString("account"),decode(r.getString("authority"),Authority.class),
        decode(r.getString("twin"),Twin.class),r.getString("version"),
        amount==null ? null : amount.toPlainString(),decode(r.getString("explanation"),Assessment.class),
        r.getString("actor"),r.getLong("posted_ms"),r.getString("reason"),r.getObject("linked_seq",Integer.class));
  }

  private static Entry latest(Connection db,String issuer,String digest) throws SQLException {
    return query(db,"SELECT * FROM credit_entry WHERE issuer=? AND receipt=? ORDER BY seq DESC LIMIT 1",
        r -> r.next() ? entry(r) : null,issuer,digest);
  }

  List<Entry> history(String issuer,String digest) throws SQLException {
    try (var db = connections.open()) {
      return query(db,"SELECT * FROM credit_entry WHERE issuer=? AND receipt=? ORDER BY seq",r -> {
        var entries = new ArrayList<Entry>();
        while (r.next()) entries.add(entry(r));
        if (entries.isEmpty()) throw new Missing();
        return entries;
      },issuer,digest);
    }
  }

  /** A reviewer must name the exact head seen in the preview. Neither source nor amounts are editable. */
  Entry adjust(String issuer,String actor,String digest,Adjustment command) throws SQLException {
    check(command != null && label(command.reason,512) && command.expectedSequence!=null
        && command.expectedSequence>=0 && key(command.version),"Specify version, expected sequence and reason");
    return transaction(issuer,db -> {
      var last = latest(db,issuer,digest);
      if (last == null) throw new Missing();
      if (last.sequence != command.expectedSequence) {
        if ("REPLACEMENT".equals(last.kind) && last.linkedSequence.equals(command.expectedSequence)
            && last.actor.equals(actor) && last.reason.equals(command.reason)
            && last.version.equals(command.version)) return last;
        throw new Conflict("The ledger changed. Review the current entry.");
      }
      var policy = policy(db,issuer,command.version);
      if (policy==null || policy.publishedAt==null) throw new Conflict("Publish the replacement policy first");
      if (command.version.equals(last.version) && last.amount!=null)
        throw new Conflict("This version already applies");
      var source = query(db,"SELECT * FROM usage_inbox WHERE issuer=? AND digest=? AND kind='COMMIT'",
          r -> r.next() ? source(r) : null,issuer,digest);
      if (source == null) throw new Missing();
      var assessment = assess(source.event,policy.policy);
      if (!assessment.complete()) throw new Conflict("Evidence incomplete: "+assessment.pending());
      int index = last.sequence;
      if (last.amount!=null)
        append(db,issuer,source,++index,"REVERSAL",last.version,
            new BigDecimal(last.amount).negate().toPlainString(),null,actor,command.reason,last.sequence);
      append(db,issuer,source,++index,"REPLACEMENT",command.version,assessment.credits(),assessment,
          actor,command.reason,last.sequence);
      return latest(db,issuer,digest);
    });
  }

  private record Filter(String sql,Object[] args) {}

  private static Filter filter(String issuer,Map<String,String> q) {
    var sql = new StringBuilder(" WHERE i.issuer=? AND i.kind='COMMIT'");
    var args = new ArrayList<Object>();
    args.add(issuer);
    for (var pair : q.entrySet()) {
      String value = pair.getValue();
      switch (pair.getKey()) {
        case "account" -> sql.append(" AND i.subject_id=?");
        case "receipt" -> sql.append(" AND i.digest=?");
        case "producer" -> sql.append(" AND i.producer=?");
        case "epoch" -> sql.append(" AND i.epoch=?");
        case "commit" -> sql.append(" AND i.source_id=?");
        case "project" -> sql.append(" AND i.project_urn=?");
        case "twin" -> sql.append(" AND i.twin_url=?");
        case "hierarchy" -> sql.append(" AND COALESCE(i.parent_url,i.twin_url)=?");
        case "group" -> sql.append(" AND EXISTS (SELECT 1 FROM usage_membership g WHERE g.receipt=i.digest AND g.group_id=?)");
        case "from" -> { sql.append(" AND i.occurred_ms>=?"); args.add(Long.parseLong(value)); continue; }
        case "to" -> { sql.append(" AND i.occurred_ms<?"); args.add(Long.parseLong(value)); continue; }
        default -> throw new IllegalArgumentException("Invalid credit filter");
      }
      args.add(value);
    }
    if (q.containsKey("from") && q.containsKey("to"))
      check(Long.parseLong(q.get("from")) < Long.parseLong(q.get("to")),"Invalid time window");
    return new Filter(sql.toString(),args.toArray());
  }

  private static final String HEADS = """
       FROM usage_inbox i LEFT JOIN credit_entry e ON e.issuer=i.issuer AND e.receipt=i.digest
       AND e.seq=(SELECT max(h.seq) FROM credit_entry h WHERE h.issuer=i.issuer AND h.receipt=i.digest)
      """;

  StatementView statement(String issuer,Map<String,String> q) throws SQLException {
    var filter = filter(issuer,q);
    return transaction(null,db -> {
      var totals = query(db,"""
          SELECT COUNT(*),
            COUNT(CASE WHEN e.entry_kind='PENDING' THEN 1 END),COUNT(*)-COUNT(e.seq)
          """ + HEADS + filter.sql,r -> {
            r.next();
            return new long[]{r.getLong(1),r.getLong(2),r.getLong(3)};
          },filter.args);
      var entries = query(db,"SELECT e.*" + HEADS + filter.sql
          + " AND e.seq IS NOT NULL ORDER BY i.occurred_ms DESC,i.digest LIMIT 100",r -> {
            var list = new ArrayList<Entry>();
            while (r.next()) list.add(entry(r));
            return list;
          },filter.args);
      var net = query(db,"SELECT COALESCE(SUM(e.amount),0) FROM usage_inbox i JOIN credit_entry e"
          + " ON e.issuer=i.issuer AND e.receipt=i.digest" + filter.sql,
          r -> { r.next(); return r.getBigDecimal(1).setScale(6).toPlainString(); },filter.args);
      return new StatementView(net,totals[0],totals[1],totals[2],entries,totals[0]-totals[2]>entries.size());
    });
  }

  Preview simulate(String issuer,String version,Map<String,String> q) throws SQLException {
    var filter = filter(issuer,q);
    return transaction(null,db -> {
      var candidate = policy(db,issuer,version);
      if (candidate == null) throw new Missing();
      return query(db,"SELECT i.digest,i.payload,e.amount" + HEADS + filter.sql
          + " ORDER BY i.occurred_ms DESC,i.digest LIMIT 101",r -> {
            var rows = new ArrayList<Simulation>();
            while (r.next()) {
              if (rows.size()==100) return new Preview(rows,true);
              var before = r.getBigDecimal(3);
              rows.add(new Simulation(r.getString(1),before==null ? null : before.toPlainString(),
                  assess(decode(r.getString(2),Event.class),candidate.policy)));
            }
            return new Preview(rows,false);
          },filter.args);
    });
  }
}
