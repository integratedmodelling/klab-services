package org.integratedmodelling.klab.services.statistics;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;
import static org.integratedmodelling.klab.services.statistics.CreditPolicy.check;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.*;
import java.sql.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** One pass over matching receipts. Never join sibling output, membership and asset rows. */
final class UsageReports {
  private static final ObjectMapper JSON=new ObjectMapper();
  private static final Set<String> DIMENSIONS=Set.of("hour","day","month","year","modeledMonth",
      "producer","epoch","project","revision","twin","hierarchy","account","group","operation",
      "meter","asset","model","function","resource","application","report","reportTemplate",
      "provider","observable","policy","status","receipt","kind","outcome","cell","geometry");
  private static final Map<String,String> COLUMNS=Map.of("producer","producer","epoch","epoch",
      "project","project_urn","account","subject_id","twin","twin_url","receipt","digest","kind","kind");
  record Query(List<String> by, Map<String,List<String>> include, Map<String,List<String>> exclude,
               Long from,Long to,Long analyzedFrom,Long analyzedTo,Long cutoff,String crs,
               List<String> areas,List<Double> extent,String support,String sort,Integer limit,Integer offset) {}
  record Counts(long commits,long observations,long lines,Map<Meter,String> quantities,String credits,
                long pending,long queued,long unlocated,long untimed,long missingQuantity,
                long attempts,long failed,long unknown,long downloads,String bytes,String elapsedMs) {}
  record Row(List<String> keys,Counts values) {}
  record Result(long cutoff,long latestReceived,long latestPosted,Query query,Counts total,
                int rowCount,List<Row> rows,Map<String,Counts> timeline,
                ReportSpace.Grid grid,Map<String,Counts> cells) {}
  private final Query q;
  private final ReportSpace space;
  private final Set<String> required = new HashSet<>();
  private final Map<List<String>,Bucket> groups=new HashMap<>();
  private final Map<String,Bucket> timeline=new TreeMap<>(),cells=new TreeMap<>();
  private final Bucket total=new Bucket();
  private int contributions;
  private long received,posted;
  private final String issuer;
  private final UsageInbox.Connections connections;

  UsageReports(UsageInbox.Connections connections,String issuer,Query input,String identity) {
    this.connections=connections;
    this.issuer=issuer;
    check(input!=null,"Missing query");
    boolean spatial=identity.startsWith("spatial/");
    if (!spatial && !identity.equals("admin") && !identity.startsWith("account/")) throw new SecurityException();
    check(input.by==null || input.by.stream().noneMatch(Objects::isNull),"Missing dimension");
    var by=input.by==null ? List.of("month") : List.copyOf(input.by);
    check(by.size()<=6 && new HashSet<>(by).size()==by.size(),"Choose up to six different dimensions");
    var include=filters(input.include);
    var exclude=filters(input.exclude);
    if (identity.startsWith("account/")) {
      var own=List.of(identity.substring(8));
      if (!include.getOrDefault("account",own).equals(own) || exclude.containsKey("account"))
        throw new SecurityException();
      include.put("account",own);
    }
    required.addAll(by);
    required.addAll(include.keySet());
    required.addAll(exclude.keySet());
    check(DIMENSIONS.containsAll(required),"Unknown dimension");
    if (!spatial && (input.areas!=null && !input.areas.isEmpty() || input.extent!=null ||
        required.contains("geometry") || input.crs!=null && !"EPSG:4326".equals(input.crs)))
      throw new SecurityException();
    check(range(input.from,input.to) && range(input.analyzedFrom,input.analyzedTo),"Invalid time range");
    long now=System.currentTimeMillis();
    long cutoff=input.cutoff==null ? now : input.cutoff;
    check(cutoff>0 && cutoff<=now,"Invalid cutoff");
    int limit=input.limit==null ? 100 : input.limit, offset=input.offset==null ? 0 : input.offset;
    check(limit>=1 && limit<=1000 && offset>=0 && offset<=20000,"Invalid page");
    String sort=input.sort==null ? "keys" : input.sort;
    check(Set.of("keys","commits","credits","lines","attempts","downloads").contains(sort),"Invalid sort");
    String support=input.support==null ? "work" : input.support;
    check(Set.of("work","observation").contains(support),"Invalid support");
    space=new ReportSpace(input.crs,input.areas,input.extent);
    q=new Query(by,include,exclude,input.from,input.to,input.analyzedFrom,input.analyzedTo,cutoff,
        space.grid.crs(),input.areas,input.extent,support,sort,limit,offset);
  }

  private static boolean range(Long start,Long end) { return start==null || end==null || start<end; }

  private static Map<String,List<String>> filters(Map<String,List<String>> data) {
    var values=new TreeMap<String,List<String>>();
    if (data!=null) data.forEach((key,list)->{
      check(list!=null && !list.isEmpty() && list.size()<=100 &&
          list.stream().allMatch(v->CreditPolicy.label(v,4096)),"Invalid filter");
      values.put(key,List.copyOf(list));
    });
    return values;
  }

  Result run() throws SQLException { return run(false); }

  Result run(boolean export) throws SQLException {
    var sql=new StringBuilder("""
        SELECT i.digest,i.producer,i.epoch,i.payload,i.received_ms,e.entry_kind,e.version,
               e.explanation,e.posted_ms
        FROM usage_inbox i LEFT JOIN credit_entry e ON e.issuer=i.issuer AND e.receipt=i.digest
          AND e.seq=(SELECT max(h.seq) FROM credit_entry h WHERE h.issuer=i.issuer
            AND h.receipt=i.digest AND h.posted_ms<=? AND h.entry_kind<>'REVERSAL')
        WHERE i.issuer=? AND i.received_ms<=? AND i.kind<>'INCIDENT'
        """);
    var args=new ArrayList<Object>(List.of(q.cutoff,issuer,q.cutoff));
    if (q.from!=null) { sql.append(" AND i.occurred_ms>=?"); args.add(q.from); }
    if (q.to!=null) { sql.append(" AND i.occurred_ms<?"); args.add(q.to); }
    q.include.forEach((name,values)->{
      if (COLUMNS.containsKey(name) && !values.contains("(none)")) {
        sql.append(" AND i.").append(COLUMNS.get(name)).append(" IN (")
            .append(String.join(",",Collections.nCopies(values.size(),"?"))).append(")");
        args.addAll(values);
      }
    });
    try (var db=connections.open(); var s=db.prepareStatement(sql.toString())) {
      db.setAutoCommit(false);
      for (int i=0;i<args.size();i++) s.setObject(i+1,args.get(i));
      s.setFetchSize(32);
      s.setQueryTimeout(45);
      try (var rs=s.executeQuery()) {
        while (rs.next()) {
          var event=JSON.readValue(rs.getString("payload"),Event.class);
          var explanation=rs.getString("explanation");
          var assessment=explanation==null ? null : JSON.readValue(explanation,CreditCalculator.Assessment.class);
          collect(rs,event,assessment);
        }
      } catch (JsonProcessingException e) { throw new SQLException("Unreadable report evidence",e); }
      db.commit();
    }
    var rows=groups.entrySet().stream().map(e->new Row(e.getKey(),e.getValue().counts()))
        .sorted(Comparator.comparing(this::ranking).reversed().thenComparing(Row::keys,UsageReports::compareKeys))
        .skip(export ? 0 : q.offset).limit(export ? 20000 : q.limit).toList();
    return new Result(q.cutoff,received,posted,q,total.counts(),groups.size(),rows,finish(timeline),space.grid,finish(cells));
  }

  private BigDecimal ranking(Row r) {
    return switch(q.sort) {
      case "credits" -> new BigDecimal(r.values.credits);
      case "lines" -> BigDecimal.valueOf(r.values.lines);
      case "commits" -> BigDecimal.valueOf(r.values.commits);
      case "attempts" -> BigDecimal.valueOf(r.values.attempts);
      case "downloads" -> BigDecimal.valueOf(r.values.downloads);
      default -> BigDecimal.ZERO;
    };
  }

  private static Map<String,Counts> finish(Map<String,Bucket> buckets) {
    var result=new TreeMap<String,Counts>();
    buckets.forEach((k,v)->result.put(k,v.counts()));
    return result;
  }

  private static String key(String value) { return value==null ? "(none)" : value; }
  private static List<String> values(Collection<String> list) {
    return list==null || list.isEmpty() ? List.of("(none)") : list.stream().distinct().toList();
  }

  private static List<String> months(Work w,Long start,Long end) {
    if (w==null || w.start()==null) return List.of("(none)");
    var first=YearMonth.from(Instant.ofEpochMilli(start==null ? w.start() : Math.max(w.start(),start)).atZone(ZoneOffset.UTC));
    long lastMs=w.start().equals(w.end()) ? w.start() : w.end()-1;
    var last=YearMonth.from(Instant.ofEpochMilli(end==null ? lastMs : Math.min(lastMs,end-1)).atZone(ZoneOffset.UTC));
    check(first.until(last,ChronoUnit.MONTHS)<1200,"Narrow the modeled time interval");
    var months=new ArrayList<String>();
    for (var month=first;!month.isAfter(last);month=month.plusMonths(1)) months.add(month.toString());
    return months;
  }

  private boolean matchesTime(Work work) {
    if (q.analyzedFrom==null && q.analyzedTo==null) return true;
    if (work==null || work.start()==null) return false;
    return (q.analyzedTo==null || work.start()<q.analyzedTo)
        && (q.analyzedFrom==null || (work.start().equals(work.end()) ?
            work.start()>=q.analyzedFrom : work.end()>q.analyzedFrom));
  }

  private record Fact(String digest,Event event,String status,Work line,String amount,
                      List<Observed> outputs,boolean located) {}

  private void collect(ResultSet rs,Event e,CreditCalculator.Assessment assessment) throws SQLException {
    var m=e.measurement();
    String digest=rs.getString("digest");
    var date=Instant.ofEpochMilli(e.at()).atZone(ZoneOffset.UTC);
    String status=e.kind()!=Kind.COMMIT ? e.kind().name() :
        assessment==null ? "QUEUED" : assessment.complete() ? "POSTED" : "PENDING";
    var base=new HashMap<String,List<String>>();
    base.put("kind",List.of(e.kind().name()));
    base.put("status",List.of(status));
    base.put("policy",List.of(key(rs.getString("version"))));
    base.put("account",List.of(key(e.subject())));
    base.put("receipt",List.of(digest));
    base.put("producer",List.of(rs.getString("producer")));
    base.put("epoch",List.of(rs.getString("epoch")));
    base.put("group",values(m==null ? null : m.authority().groups()));
    base.put("twin",List.of(e.twin().url()));
    base.put("hierarchy",List.of(Objects.requireNonNullElse(e.twin().parentUrl(),e.twin().url())));
    base.put("project",List.of(key(e.twin().project())));
    base.put("revision",List.of(key(e.twin().revision())));
    base.put("year",List.of(Integer.toString(date.getYear())));
    base.put("month",List.of(YearMonth.from(date).toString()));
    base.put("day",List.of(date.toLocalDate().toString()));
    base.put("hour",List.of(date.truncatedTo(ChronoUnit.HOURS).toString()));
    base.put("outcome",List.of(e.sample()==null ? "(none)" : e.sample().outcome().name()));
    var observed=new LinkedHashMap<String,Observed>();
    var orphan=new LinkedHashMap<String,Observed>();
    if (m!=null) for (var o:m.observations()) observed.put(o.id(),o);
    orphan.putAll(observed);
    var lines=m==null ? List.<Work>of() : m.work();
    for (int ordinal=0;ordinal<lines.size();ordinal++) {
      var w=lines.get(ordinal);
      w.outputs().forEach(orphan::remove);
      String amount=assessment!=null && assessment.complete() ? assessment.lines().get(ordinal).credits() : null;
      var outputs=w.outputs().stream().map(observed::get).toList();
      add(rs,base,new Fact(digest,e,status,w,amount,outputs,false));
    }
    if (lines.isEmpty() || !orphan.isEmpty())
      add(rs,base,new Fact(digest,e,status,null,null,List.copyOf(orphan.values()),false));
  }

  private static int compareKeys(List<String> a,List<String> b) {
    for (int i=0;i<a.size();i++) {
      int compare=a.get(i).compareTo(b.get(i));
      if (compare!=0) return compare;
    }
    return 0;
  }

  private String nativeSupport(Measurement m,int index) {
    return m!=null && index>=0 && index<m.geometries().size() ? m.geometries().get(index) : null;
  }

  private void add(ResultSet rs,Map<String,List<String>> base,Fact input) throws SQLException {
    var w=input.line;
    if (!matchesTime(w)) return;
    var m=input.event.measurement();
    boolean observations=q.support.equals("observation") || w==null;
    // Resolve each observation independently. Combining supports first would create false
    // observable × geometry pairs and count outputs in cells they never touched.
    if (observations && input.outputs.size()>1) {
      for (var output:input.outputs)
        add(rs,base,new Fact(input.digest,input.event,input.status,w,input.amount,List.of(output),false));
      return;
    }
    var outputs=new ArrayList<Observed>();
    var locations=new LinkedHashSet<String>();
    var geometries=new LinkedHashSet<String>();
    boolean located=false;
    if (!observations) {
      String encoding=nativeSupport(m,w.support());
      var match=space.match(encoding);
      if (!match.selected()) return;
      locations.addAll(match.cells());
      located=match.known();
      if (required.contains("geometry") && encoding!=null) geometries.add(digest(issuer,"klab-geometry-1",encoding));
    }
    for (var o:input.outputs) {
      if (!eligible("observable",key(o.observable()))) continue;
      if (observations) {
        String encoding=nativeSupport(m,o.support());
        var match=space.match(encoding);
        if (!match.selected()) continue;
        locations.addAll(match.cells());
        located|=match.known();
        if (required.contains("geometry") && encoding!=null) geometries.add(digest(issuer,"klab-geometry-1",encoding));
      }
      outputs.add(o);
    }
    if (!input.outputs.isEmpty() && outputs.isEmpty() ||
        observations && outputs.isEmpty() && q.areas!=null && !q.areas.isEmpty()) return;
    var dims=new HashMap<>(base);
    dims.put("cell",values(locations));
    dims.put("geometry",values(geometries));
    dims.put("observable",values(outputs.stream().map(o->key(o.observable())).toList()));
    dims.put("operation",List.of(w==null ? input.event.operation() : w.operation()));
    dims.put("meter",List.of(w==null ? "(none)" : w.meter().name()));
    if (required.contains("modeledMonth")) dims.put("modeledMonth",months(w,q.analyzedFrom,q.analyzedTo));
    if (w!=null) {
      for (var asset:w.assets()) {
        String role=asset.role()==Role.TEMPLATE ? "reportTemplate" : asset.role().name().toLowerCase(Locale.ROOT);
        for (String name:List.of("asset",role,"provider")) {
          if (!required.contains(name)) continue;
          String value=name.equals("provider") ? key(asset.provider()) : asset.urn();
          dims.computeIfAbsent(name,k->new ArrayList<>()).add(value);
        }
      }
    }
    for (String name:required) {
      var available=values(dims.get(name));
      if (q.exclude.containsKey(name) && !Collections.disjoint(available,q.exclude.get(name))) return;
      if (q.include.containsKey(name)) available=available.stream().filter(q.include.get(name)::contains).toList();
      if (available.isEmpty()) return;
      dims.put(name,available);
    }
    received=Math.max(received,rs.getLong("received_ms"));
    posted=Math.max(posted,rs.getLong("posted_ms"));
    var fact=new Fact(input.digest,input.event,input.status,w,input.amount,outputs,located);
    total.add(fact);
    String month=base.get("month").getFirst();
    timeline.computeIfAbsent(month,k->new Bucket()).add(fact);
    check(timeline.size()<=5000,"Narrow the execution window");
    for (String cell:dims.get("cell")) if (!cell.equals("(none)")) {
      count();
      cells.computeIfAbsent(cell,k->new Bucket()).add(fact);
    }
    expand(fact,dims,new ArrayList<>());
  }

  private boolean eligible(String dimension,String value) {
    return (!q.include.containsKey(dimension) || q.include.get(dimension).contains(value)) &&
        !q.exclude.getOrDefault(dimension,List.of()).contains(value);
  }

  private void count() {
    check(++contributions<=2_000_000,"Narrow the report to reduce intersections");
  }

  private void expand(Fact fact,Map<String,List<String>> dims,List<String> keys) {
    if (keys.size()==q.by.size()) {
      count();
      var bucket=groups.computeIfAbsent(List.copyOf(keys),k->new Bucket());
      check(groups.size()<=20000,"Narrow the report or remove a dimension");
      bucket.add(fact);
      return;
    }
    var name=q.by.get(keys.size());
    for (var value:dims.get(name)) {
      keys.add(value);
      if (name.equals("observable")) {
        var outputs=fact.outputs.stream().filter(o->key(o.observable()).equals(value)).toList();
        expand(new Fact(fact.digest,fact.event,fact.status,fact.line,fact.amount,outputs,fact.located),dims,keys);
      } else expand(fact,dims,keys);
      keys.removeLast();
    }
  }

  /** All contributions of a single receipt are consecutive, including multiple outputs. */
  private static final class Bucket {
    String previous;
    Work previousLine;
    boolean previousLocated;
    final Set<String> seen=new HashSet<>();
    long commits,observations,lines,pending,queued,unlocated,untimed,missing,attempts,failed,unknown,downloads;
    BigInteger bytes=BigInteger.ZERO,elapsed=BigInteger.ZERO;
    BigDecimal amount=BigDecimal.ZERO;
    final Map<Meter,BigInteger> quantities=new EnumMap<>(Meter.class);

    void add(Fact fact) {
      if (!fact.digest.equals(previous)) {
        previous=fact.digest;
        previousLine=null;
        seen.clear();
        var sample=fact.event.sample();
        switch (fact.event.kind()) {
          case COMMIT -> {
            commits++;
            if ("PENDING".equals(fact.status)) pending++;
            if ("QUEUED".equals(fact.status)) queued++;
          }
          case DOWNLOAD -> {
            downloads++;
            if (sample.bytes()!=null) bytes=bytes.add(BigInteger.valueOf(sample.bytes()));
          }
          case ATTEMPT -> {
            attempts++;
            if (sample.outcome()==Outcome.FAILED) failed++;
            if (sample.outcome()==Outcome.UNKNOWN) unknown++;
          }
          default -> throw new IllegalStateException();
        }
      }
      for (var o:fact.outputs) if (seen.add(o.id())) observations++;
      var w=fact.line;
      if (w==null) return;
      // All output contributions for one decoded work ordinal are consecutive in this bucket.
      if (previousLine==w) {
        if (fact.located && !previousLocated) { unlocated--; previousLocated=true; }
        return;
      }
      previousLine=w;
      previousLocated=fact.located;
      lines++;
      if (!fact.located) unlocated++;
      if (w.start()==null) untimed++;
      if (w.quantity()==null) missing++;
      else quantities.merge(w.meter(),new BigInteger(w.quantity()),BigInteger::add);
      elapsed=elapsed.add(BigInteger.valueOf(w.elapsedMs()));
      if (fact.amount!=null) amount=amount.add(new BigDecimal(fact.amount));
    }

    Counts counts() {
      var units=new EnumMap<Meter,String>(Meter.class);
      quantities.forEach((meter,value)->units.put(meter,value.toString()));
      return new Counts(commits,observations,lines,units,amount.setScale(6).toPlainString(),pending,queued,
          unlocated,untimed,missing,attempts,failed,unknown,downloads,bytes.toString(),elapsed.toString());
    }
  }
}
