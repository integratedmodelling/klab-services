package org.integratedmodelling.klab.services.statistics;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;
import static org.integratedmodelling.klab.services.statistics.CreditPolicy.check;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Private bridge for the owning Hub. Registration facts are never usage or ledger entries. */
final class HubReports {
  private static final ObjectMapper JSON = new ObjectMapper();
  private final UsageInbox.Connections connections;

  HubReports(UsageInbox.Connections connections) { this.connections=connections; }

  static void create(Statement s) throws SQLException {
    s.execute("CREATE INDEX IF NOT EXISTS usage_activity ON usage_inbox (issuer,kind,subject_id,occurred_ms)");
    s.execute("""
        CREATE TABLE IF NOT EXISTS hub_registrations (
          issuer varchar(128) PRIMARY KEY, source_ms bigint NOT NULL, received_ms bigint NOT NULL,
          actor varchar(128) NOT NULL, months text NOT NULL, undated bigint NOT NULL)
        """);
  }

  record Snapshot(Long capturedAt,Map<String,Long> months,Long undated) {}
  record Status(long capturedAt,long receivedAt,long registered,long undated) {}
  record Period(String dateString,int year,int month,long count,long activeUsers) {}
  record Series(Status snapshot,List<Period> periods) {}

  private static Snapshot validate(Snapshot data) {
    check(data!=null && data.capturedAt!=null && data.capturedAt>0 &&
        data.capturedAt<=System.currentTimeMillis()+300000 && data.months!=null &&
        data.months.size()<=2400 && data.undated!=null && data.undated>=0 &&
        data.undated<=Integer.MAX_VALUE,"Invalid registration snapshot");
    var months=new TreeMap<String,Long>();
    data.months.forEach((key,value)->{
      check(key.matches("(19|20)[0-9]{2}-(0[1-9]|1[0-2])") && value!=null &&
          value>=0 && value<=Integer.MAX_VALUE,"Invalid registration month");
      months.put(key,value);
    });
    return new Snapshot(data.capturedAt,months,data.undated);
  }

  private static Status status(Snapshot data,long received) {
    return new Status(data.capturedAt,received,data.months.values().stream().mapToLong(Long::longValue).sum(),data.undated);
  }

  /** A full monthly histogram also reflects corrections and deletions. Ignore late snapshots. */
  Status sync(String issuer,String actor,Snapshot input) throws SQLException,JsonProcessingException {
    var data=validate(input);
    String months=JSON.writeValueAsString(data.months);
    long now=System.currentTimeMillis();
    try (var db=connections.open()) {
      db.setAutoCommit(false);
      try (var init=db.prepareStatement("INSERT INTO hub_registrations VALUES (?,?,?,?,?,?) ON CONFLICT DO NOTHING");
           var read=db.prepareStatement("SELECT * FROM hub_registrations WHERE issuer=? FOR UPDATE");
           var update=db.prepareStatement("UPDATE hub_registrations SET source_ms=?,received_ms=?,actor=?,months=?,undated=? WHERE issuer=?")) {
        init.setString(1,issuer);
        init.setLong(2,data.capturedAt);
        init.setLong(3,now);
        init.setString(4,actor);
        init.setString(5,months);
        init.setLong(6,data.undated);
        init.executeUpdate();
        read.setString(1,issuer);
        try (var r=read.executeQuery()) {
          if (!r.next()) throw new SQLException("Missing registration row");
          long previous=r.getLong("source_ms");
          if (previous>data.capturedAt || previous==data.capturedAt &&
              (!months.equals(r.getString("months")) || data.undated!=r.getLong("undated")))
            throw new CreditLedger.Conflict("Stale or conflicting Hub snapshot");
          if (previous==data.capturedAt) now=r.getLong("received_ms");
          else {
            update.setLong(1,data.capturedAt);
            update.setLong(2,now);
            update.setString(3,actor);
            update.setString(4,months);
            update.setLong(5,data.undated);
            update.setString(6,issuer);
            update.executeUpdate();
          }
        }
        db.commit();
        return status(data,now);
      } catch (SQLException | RuntimeException e) {
        db.rollback();
        throw e;
      }
    }
  }

  private static YearMonth month(long ms) {
    return YearMonth.from(Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC));
  }

  Series users(String issuer,String groupBy) throws SQLException,JsonProcessingException {
    check(Set.of("month","year","yearMonth","monthAccumulation","yearAccumulation").contains(groupBy),
        "Invalid registration interval");
    boolean yearly=groupBy.equals("year") || groupBy.equals("yearAccumulation");
    boolean cumulative=groupBy.endsWith("Accumulation");
    try (var db=connections.open();
         var read=db.prepareStatement("SELECT * FROM hub_registrations WHERE issuer=?");
         var users=db.prepareStatement("""
             SELECT subject_id,occurred_ms FROM usage_inbox
             WHERE issuer=? AND kind='COMMIT' AND subject_id LIKE 'user:%' AND occurred_ms<=?
             ORDER BY subject_id,occurred_ms
             """)) {
      read.setString(1,issuer);
      var registered=new TreeMap<YearMonth,Long>();
      Status snapshot;
      try (var r=read.executeQuery()) {
        if (!r.next()) throw new CreditLedger.Missing();
        var counts=JSON.readValue(r.getString("months"),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Long>>(){});
        snapshot=status(new Snapshot(r.getLong("source_ms"),counts,r.getLong("undated")),r.getLong("received_ms"));
        counts.forEach((key,value)->{
          var period=YearMonth.parse(key);
          registered.merge(yearly ? period.withMonth(1) : period,value,Long::sum);
        });
      }
      var active=new TreeMap<YearMonth,Long>();
      long now=System.currentTimeMillis();
      db.setAutoCommit(false);
      users.setString(1,issuer);
      users.setLong(2,now+300000);
      users.setFetchSize(512);
      users.setQueryTimeout(30);
      try (var rows=users.executeQuery()) {
        String previous=null;
        YearMonth last=null;
        while (rows.next()) {
          String id=rows.getString(1);
          var period=month(rows.getLong(2));
          if (yearly) period=period.withMonth(1);
          if (!id.equals(previous) || !cumulative && !period.equals(last)) active.merge(period,1L,Long::sum);
          previous=id;
          last=period;
        }
      }
      db.commit();
      var periods=new ArrayList<Period>();
      var keys=new TreeSet<>(registered.keySet());
      keys.addAll(active.keySet());
      if (!keys.isEmpty()) {
        long count=0,usersSeen=0;
        var end=Collections.max(List.of(keys.last(),month(now)));
        for (var p=keys.first().withMonth(1); !p.isAfter(end);p=p.plusMonths(yearly?12:1)) {
          count=(cumulative?count:0)+registered.getOrDefault(p,0L);
          usersSeen=(cumulative?usersSeen:0)+active.getOrDefault(p,0L);
          periods.add(new Period(yearly?Integer.toString(p.getYear()):p.toString(),p.getYear(),
              yearly?0:p.getMonthValue(),count,usersSeen));
        }
      }
      return new Series(snapshot,periods);
    }
  }

  record Legacy(String queryType,Integer top,String outcome,Long from,Long to,
                Integer resolutionTimeMin,Integer resolutionTimeMax,String groupBy) {}
  private record Aggregate(String contextName,String queryId,String observable,String outcome,String assetType) {}
  private static final class Tally {
    long count;
    long elapsedMs;
    void add(long elapsed) { count++; elapsedMs=Math.addExact(elapsedMs,elapsed); }
  }

  private static String outcome(Outcome value) {
    return switch(value) {
      case SUCCESS -> "Success";
      case FAILED -> "Error";
      default -> value.name();
    };
  }

  /** Preserve old response keys. Attempts, committed work and distinct contexts are different populations. */
  List<Object> output(String issuer,String account,Legacy input) throws SQLException,JsonProcessingException {
    check(input!=null && input.queryType!=null,"Missing mode");
    String mode=input.queryType;
    boolean attempts=Set.of("queries_per","time_range","attempts_per_user").contains(mode);
    boolean contexts=Set.of("context_name_count","requests_per_user").contains(mode);
    check(attempts || contexts || Set.of("asset","asset_name_group_count","outcome_group_count",
        "outcome_aggregate").contains(mode),"Invalid mode");
    int top=input.top==null ? 10 : input.top;
    double min=input.resolutionTimeMin==null ? -1 : input.resolutionTimeMin;
    double max=input.resolutionTimeMax==null ? -1 : input.resolutionTimeMax;
    long from=input.from==null ? 0 : input.from;
    long to=input.to==null || input.to==0 ? Long.MAX_VALUE : input.to;
    check(top>=1 && top<=1000 && min>=-1 && max>=-1 && (max<0 || min<max) && from<to,"Invalid limits");
    var period=switch (Objects.requireNonNullElse(input.groupBy,"month")) {
      case "day" -> "dd.MM.yyyy";
      case "year" -> "yyyy";
      default -> "MM.yyyy";
    };
    var dates=DateTimeFormatter.ofPattern(period,Locale.ROOT).withZone(ZoneOffset.UTC);
    var timestamp=DateTimeFormatter.ofPattern("dd.MM.yyyy 'at' HH:mm:ss 'UTC'",Locale.ROOT).withZone(ZoneOffset.UTC);
    var results=new ArrayList<Object>();
    var totals=new LinkedHashMap<String,Tally>();
    var aggregates=new LinkedHashMap<Aggregate,Long>();
    var seen=new HashSet<List<String>>();
    String sql="SELECT payload FROM usage_inbox WHERE issuer=? AND kind=? AND occurred_ms>=? AND occurred_ms<?"
        +(account==null?"":" AND subject_id=?")+" ORDER BY occurred_ms,digest";
    try (var db=connections.open(); var s=db.prepareStatement(sql)) {
      db.setAutoCommit(false);
      s.setString(1,issuer);
      s.setString(2,attempts?"ATTEMPT":"COMMIT");
      s.setLong(3,from);
      s.setLong(4,to);
      if (account!=null) s.setString(5,account);
      s.setFetchSize(64);
      s.setQueryTimeout(30);
      try (var r=s.executeQuery()) {
        while (r.next()) {
          var event=JSON.readValue(r.getString(1),Event.class);
          var m=event.measurement();
          var principal=Objects.requireNonNullElse(event.subject(),"(unknown)");
          var twin=event.twin().url();
          if (contexts) {
            boolean perUser=mode.equals("requests_per_user");
            if (seen.add(List.of(perUser?principal:"",twin)))
              totals.computeIfAbsent(perUser?principal:twin,k->new Tally()).add(0);
          } else if (attempts) {
            var outcome=outcome(event.sample().outcome());
            double seconds=event.sample().elapsedMs()/1000d;
            if (!matches(input.outcome,outcome,seconds,min,max)) continue;
            if (mode.equals("time_range")) {
              results.add(Map.of("contextId",twin,"observable",m.observations().isEmpty() ? "" :
                  Objects.toString(m.observations().get(0).observable(),""),"resolutionTime",seconds,
                  "outcome",outcome,"startDate",timestamp.format(Instant.ofEpochMilli(event.at()))));
            } else {
              String key=mode.equals("queries_per") ? dates.format(Instant.ofEpochMilli(event.at())) : principal;
              totals.computeIfAbsent(key,k->new Tally()).add(event.sample().elapsedMs());
            }
          } else if (m!=null) {
            var observables=new HashMap<String,String>();
            for (var o:m.observations()) observables.put(o.id(),o.observable());
            for (var w:m.work()) {
              double seconds=w.elapsedMs()/1000d;
              if (!matches(input.outcome,"Success",seconds,min,max)) continue;
              for (var asset:w.assets()) {
                switch (mode) {
                  case "asset" -> results.add(Map.of("contextId",twin,"assetName",asset.urn(),
                      "resolutionTime",seconds,"outcome","Success"));
                  case "outcome_aggregate" -> aggregates.merge(new Aggregate(twin,event.id(),
                      w.outputs().isEmpty()?null:observables.get(w.outputs().get(0)),
                      "Success",asset.role().name()),1L,Long::sum);
                  default -> totals.computeIfAbsent(mode.equals("outcome_group_count") ?
                      "Success" : asset.urn(),k->new Tally()).add(w.elapsedMs());
                }
              }
            }
          }
          check(results.size()+aggregates.size()+totals.size()<=20000 && seen.size()<=200000,
              "Narrow the legacy time range");
        }
      }
      db.commit();
    }
    aggregates.forEach((key,count)->{
      var row=JSON.valueToTree(key);
      ((com.fasterxml.jackson.databind.node.ObjectNode)row).put("count",count);
      results.add(row);
    });
    String field=switch(mode) {
      case "requests_per_user","attempts_per_user" -> "principal";
      case "context_name_count" -> "contextName";
      case "outcome_group_count" -> "outcome";
      case "queries_per" -> "startDate";
      default -> "assetName";
    };
    var sorted=totals.entrySet().stream();
    if (!mode.equals("queries_per") && !mode.equals("outcome_group_count"))
      sorted=sorted.sorted(Comparator.<Map.Entry<String,Tally>>comparingLong(e->e.getValue().count)
          .thenComparingLong(e->e.getValue().elapsedMs).reversed().thenComparing(Map.Entry::getKey)).limit(top);
    sorted.forEach(entry->{
      var t=entry.getValue();
      results.add(field.equals("assetName") ?
          Map.of(field,entry.getKey(),"count",t.count,"resolutionTimeTotal",java.math.BigDecimal.valueOf(t.elapsedMs,3)) :
          Map.of(field,entry.getKey(),"count",t.count));
    });
    return results;
  }

  private static boolean matches(String filter,String outcome,double seconds,double min,double max) {
    return (filter==null || filter.isBlank() || "all".equalsIgnoreCase(filter) || outcome.equalsIgnoreCase(filter))
        && seconds>min && (max<0 || seconds<max);
  }
}
