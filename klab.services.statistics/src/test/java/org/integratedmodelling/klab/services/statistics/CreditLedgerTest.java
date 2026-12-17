package org.integratedmodelling.klab.services.statistics;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;
import static org.integratedmodelling.klab.services.statistics.CreditCalculatorTest.*;
import static org.integratedmodelling.klab.services.statistics.CreditLedger.*;
import static org.integratedmodelling.klab.services.statistics.CreditPolicy.*;
import static org.junit.jupiter.api.Assertions.*;

import java.sql.DriverManager;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;

class CreditLedgerTest {
  private static final Producer SOURCE = new Producer("hub","rt","epoch");
  private final String url = "jdbc:h2:mem:"+UUID.randomUUID()+";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
  private final UsageInbox.Connections connections = () -> DriverManager.getConnection(url);
  private final long start = System.currentTimeMillis()+60_000;

  private CreditPolicy version(String id,long from, Long to,String rate) {
    return new CreditPolicy(id,Instant.ofEpochMilli(from).toString(),
        to==null ? null : Instant.ofEpochMilli(to).toString(),Map.of(Meter.cellStep,new Rate(1,rate)),List.of());
  }

  private static void publish(CreditLedger ledger,CreditPolicy draft,String replaces) throws Exception {
    ledger.draft("hub","editor/ann",draft);
    ledger.publish("hub","publisher/bob",draft.version(),new Decision("approved",replaces));
  }

  @Test void windowsReplayZeroPendingNonUsageAndCorrectionsReconcileAfterRestart() throws Exception {
    var inbox = new UsageInbox(connections);
    var ledger = inbox.ledger;
    publish(ledger,version("v1",start,null,"1"),null);
    var next = version("v2",start+1000,start+2000,"2");
    ledger.draft("hub","editor/ann",next);
    assertThrows(SecurityException.class,() -> ledger.publish("hub","publisher/ann","v2",new Decision("approve","v1")));
    assertThrows(Conflict.class,() -> ledger.publish("hub","publisher/bob","v2",new Decision("approve",null)));
    assertThrows(Conflict.class,() -> ledger.draft("hub","editor/ann",version("v2",start+1000,null,"9")));
    var work = line(Meter.cellStep,"3",MODEL);
    var first = receipt("1",start,work);
    var digest = first.item(SOURCE).digest();
    var reuse = receipt("2",start+1);
    var download = new Event(Kind.DOWNLOAD,"2",start,reuse.twin(),USER,"DOWNLOAD",null,
        reuse.measurement(),new Sample(Outcome.SUCCESS,10,20L));
    inbox.receive(SOURCE,List.of(first,reuse,download),null);
    assertEquals(2,ledger.statement("hub",Map.of()).queued());
    assertEquals(2,ledger.drain("hub"));
    var preview = ledger.simulate("hub","v2",Map.of("receipt",digest)).rows().getFirst();
    assertEquals("3.000000",preview.before());
    assertEquals("6.000000",preview.after().credits());
    var original = ledger.history("hub",digest);
    assertEquals("3.000000",original.getFirst().amount());
    assertEquals("0.000000",ledger.history("hub",reuse.item(SOURCE).digest()).getFirst().amount());
    publish(ledger,next,"v1");
    assertThrows(Conflict.class,() -> publish(ledger,version("v3",start+1500,null,"4"),null));
    assertThrows(IllegalArgumentException.class,() -> publish(ledger,version("past",100,null,"4"),null));
    var second = receipt("3",start+1000,work);
    var late = receipt("4",start+999,work);
    var expired = receipt("5",start+2000,work);
    assertEquals(Status.DUPLICATE,inbox.receive(SOURCE,List.of(first,second,late,expired),null).results().getFirst().status());
    var reopened = new UsageInbox(connections).ledger;
    assertEquals(3,reopened.drain("hub"));
    assertEquals(0,ledger.drain("hub"));
    assertEquals(original,reopened.history("hub",digest));
    assertEquals("v1",ledger.history("hub",late.item(SOURCE).digest()).getFirst().version());
    assertEquals("v2",ledger.history("hub",second.item(SOURCE).digest()).getFirst().version());
    assertEquals(1,ledger.statement("hub",Map.of()).pending());
    var change = new Adjustment("v2",0,"reviewed exception");
    ledger.adjust("hub","publisher/bob",digest,change);
    reopened.adjust("hub","publisher/bob",digest,change);
    var history = ledger.history("hub",digest);
    assertEquals(List.of("3.000000","-3.000000","6.000000"),history.stream().map(Entry::amount).toList());
    assertEquals(original.getFirst(),history.getFirst());
    assertThrows(Conflict.class,() -> ledger.adjust("hub","publisher/bob",digest,new Adjustment("v1",0,"stale")));
    assertEquals("15.000000",ledger.statement("hub",Map.of("account",USER,"hierarchy",BASE,"group","staff")).netCredits());
    assertEquals("0.000000",ledger.statement("hub",Map.of("twin",BASE)).netCredits());
    assertEquals("0.000000",ledger.statement("other",Map.of()).netCredits());
    assertThrows(Missing.class,() -> ledger.history("other",digest));
    ledger.adjust("hub","publisher/bob",expired.item(SOURCE).digest(),change);
    assertEquals(0,ledger.statement("hub",Map.of()).pending());
    assertEquals("21.000000",ledger.statement("hub",Map.of("project","water")).netCredits());
  }

  @Test void backfillRecoversOriginalsAcrossBatchesAndSurfacesClockAndEvidenceGaps() throws Exception {
    var inbox = new UsageInbox(connections);
    publish(inbox.ledger,version("v1",start,null,"1"),null);
    var work = line(Meter.cellStep,"1",MODEL);
    var events = new ArrayList<Event>();
    for (int i=1;i<=101;i++) events.add(receipt(String.valueOf(i),start,work));
    var ahead = receipt("102",start+600_000,work);
    var header = new Event(Kind.COMMIT,"103",start,ahead.twin(),USER,"SUBMISSION",null);
    events.add(ahead);
    events.add(header);
    var received = inbox.receive(SOURCE,events,null);
    assertTrue(received.results().stream().allMatch(a -> a.status()==Status.ACCEPTED));
    // Simulate a pre-upgrade inbox that only has the usage facts.
    try (var db = connections.open(); var s = db.createStatement()) {
      assertEquals(103,s.executeUpdate("DELETE FROM credit_queue"));
    }
    var ledger = new UsageInbox(connections).ledger;
    assertEquals(64,ledger.drain("hub"));
    assertEquals(39,ledger.statement("hub",Map.of()).queued());
    assertEquals(39,new UsageInbox(connections).ledger.drain("hub"));
    var totals = ledger.statement("hub",Map.of());
    assertEquals(2,totals.pending());
    assertEquals(100,totals.entries().size());
    assertTrue(totals.truncated());
    assertEquals("101.000000",totals.netCredits());
    assertEquals(List.of("clock"),ledger.history("hub",ahead.item(SOURCE).digest())
        .getFirst().assessment().pending());
    var digest = header.item(SOURCE).digest();
    assertEquals(List.of("headerOnly"),ledger.history("hub",digest).getFirst().assessment().pending());
    assertThrows(Conflict.class,() -> ledger.adjust("hub","publisher/bob",digest,
        new Adjustment("v1",0,"cannot recover missing evidence")));
    assertEquals(1,ledger.history("hub",digest).size());
  }

  @Test void competingPublishersAndWorkersCannotDuplicatePolicyOrPosting() throws Exception {
    var inbox = new UsageInbox(connections);
    var ledger = inbox.ledger;
    for (String id : List.of("a","b")) ledger.draft("hub","editor/draft",version(id,start,null,"1"));
    try (var pool = Executors.newFixedThreadPool(2)) {
      var jobs = new ArrayList<Callable<Integer>>();
      for (String id : List.of("a","b")) jobs.add(() -> {
        try {
          ledger.publish("hub","publisher/"+id,id,new Decision("approval",null));
          return 1;
        } catch (Conflict expected) { return 0; }
      });
      var results = pool.invokeAll(jobs);
      assertEquals(1,results.get(0).get()+results.get(1).get());
      inbox.receive(SOURCE,List.of(receipt("1",start,line(Meter.cellStep,"7",MODEL))),null);
      Callable<Integer> drain = () -> new CreditLedger(connections).drain("hub");
      var workers = pool.invokeAll(List.of(drain,drain));
      assertEquals(1,workers.get(0).get()+workers.get(1).get());
      assertEquals("7.000000",ledger.statement("hub",Map.of()).netCredits());
    }
  }
}
