package org.integratedmodelling.klab.services.statistics;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;
import static org.integratedmodelling.klab.services.statistics.CreditCalculatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import java.net.URI;
import java.net.http.*;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

class HubReportsTest {
  private static final Producer RT=new Producer("hub","rt","epoch");
  private final String url="jdbc:h2:mem:"+UUID.randomUUID()+";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
  private final UsageInbox.Connections connections=()->DriverManager.getConnection(url);
  private static final long JAN=Instant.parse("2025-01-11T00:00:00Z").toEpochMilli();
  private static final long MAR=Instant.parse("2025-03-01T00:00:00Z").toEpochMilli();

  @Test void registrationSnapshotsSurviveRestartAndNeverCountActivityAsRegistrations() throws Exception {
    var inbox=new UsageInbox(connections);
    var snapshot=new HubReports.Snapshot(100L,Map.of("2025-01",3L,"2025-03",1L),2L);
    var sync=inbox.hub.sync("hub","hub/test",snapshot);
    assertEquals(sync,new UsageInbox(connections).hub.sync("hub","hub/test",snapshot));
    assertThrows(CreditLedger.Conflict.class,()->inbox.hub.sync("hub","hub/test",
        new HubReports.Snapshot(99L,Map.of(),0L)));
    assertThrows(CreditLedger.Missing.class,()->inbox.hub.users("other","month"));
    var roots=List.of(receipt("1",JAN),receipt("2",JAN+1),receipt("3",MAR));
    inbox.receive(RT,roots,null);
    var series=inbox.hub.users("hub","month");
    assertEquals(2,series.snapshot().undated());
    assertEquals(List.of(3L,0L,1L),series.periods().stream().limit(3).map(HubReports.Period::count).toList());
    assertEquals(List.of(1L,0L,1L),series.periods().stream().limit(3).map(HubReports.Period::activeUsers).toList());
    assertEquals(1,inbox.hub.users("hub","year").periods().getFirst().activeUsers());
    var accumulated=inbox.hub.users("hub","monthAccumulation").periods();
    assertEquals(3,accumulated.get(1).count());
    assertEquals(1,accumulated.get(2).activeUsers());
    assertEquals(4,inbox.hub.users("hub","yearAccumulation").periods().getFirst().count());
    inbox.hub.sync("hub","hub/test",new HubReports.Snapshot(101L,Map.of("2025-02",1L),0L));
    assertEquals(1,inbox.hub.users("hub","year").periods().getFirst().count());
    assertEquals(3,inbox.ledger.statement("hub",Map.of()).receipts());
  }

  @Test void sumAssetTimesInRecordedMillisecondsBeforeConvertingToSeconds() throws Exception {
    var inbox=new UsageInbox(connections);
    var events=new ArrayList<Event>();
    for (int i=1;i<=12;i++) {
      var line=new Work("test",Meter.cellStep,"1",List.of(MODEL),List.of(),0,null,null,i==12?152:135);
      events.add(receipt(String.valueOf(i),JAN+i,line));
    }
    inbox.receive(RT,events,null);
    var query=new HubReports.Legacy("asset_name_group_count",10,null,null,null,null,null,"month");
    var rows=new ObjectMapper().valueToTree(inbox.hub.output("hub",USER,query));
    assertEquals("1.637",rows.at("/0/resolutionTimeTotal").asText());
  }

  @Test void legacyModesAndScopedBridge() throws Exception {
    var inbox=new UsageInbox(connections);
    var root=receipt("1",JAN,line(Meter.cellStep,"5",MODEL));
    var attempt=receipt("2",JAN);
    var requests=new ArrayList<>(List.of(root,receipt("3",MAR,line(Meter.cellStep,"3",MODEL))));
    for (String id:List.of("4","5","6")) requests.add(new Event(Kind.ATTEMPT,id,JAN,attempt.twin(),USER,
        "SUBMISSION",null,attempt.measurement(),new Sample(Outcome.SUCCESS,200,null)));
    inbox.receive(RT,requests,null);
    var json=new ObjectMapper();
    for (String mode:List.of("asset","asset_name_group_count","outcome_group_count","outcome_aggregate",
        "context_name_count","requests_per_user","time_range","queries_per","attempts_per_user")) {
      var query=new HubReports.Legacy(mode,10,null,null,null,null,null,"month");
      var rows=json.valueToTree(inbox.hub.output("hub",USER,query));
      assertFalse(rows.isEmpty(),mode);
      if (mode.equals("requests_per_user")) assertEquals(1,rows.at("/0/count").asInt());
      if (mode.equals("queries_per") || mode.equals("attempts_per_user")) assertEquals(3,rows.at("/0/count").asInt());
      if (mode.equals("asset_name_group_count")) assertEquals(2,rows.at("/0/count").asInt());
      assertTrue(inbox.hub.output("hub","user:"+"0".repeat(64),query).isEmpty());
    }
    try (var server=new StatisticsServer(0,"hub",Map.of(StatisticsServer.tokenHash("bridge"),"hub/test",
        StatisticsServer.tokenHash("admin"),"admin"),inbox); var client=HttpClient.newHttpClient()) {
      var uri="http://127.0.0.1:"+server.port()+"/v1/hub/queries";
      var builder=HttpRequest.newBuilder(URI.create(uri)).POST(HttpRequest.BodyPublishers.ofString("{}"))
          .header("Authorization","Bearer bridge");
      var handler=HttpResponse.BodyHandlers.ofString();
      assertEquals(403,client.send(builder.build(),handler).statusCode());
      builder.setHeader("X-Klab-Account","user:"+"0".repeat(64));
      var result=client.send(builder.build(),handler);
      assertEquals(200,result.statusCode());
      assertEquals(0,json.readTree(result.body()).at("/total/commits").asInt());
      builder.setHeader("X-Klab-Account","admin");
      assertEquals(2,json.readTree(client.send(builder.build(),handler).body()).at("/total/commits").asInt());
      builder.setHeader("Authorization","Bearer admin");
      assertEquals(403,client.send(builder.build(),handler).statusCode());
    }
  }
}
