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
import org.junit.jupiter.api.*;

class ReportTest {
  private static final ObjectMapper JSON=new ObjectMapper();
  private static final Producer SOURCE=new Producer("hub","rt","epoch");
  private static final long FEB=Instant.parse("2025-02-01T00:00:00Z").toEpochMilli();
  private static final long MAR=Instant.parse("2025-03-01T00:00:00Z").toEpochMilli();
  private static final String REGION="POLYGON ((1 1,2 1,2 2,1 2,1 1))";
  private final String url="jdbc:h2:mem:"+UUID.randomUUID()+";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
  private final UsageInbox.Connections connections=()->DriverManager.getConnection(url);
  private UsageInbox inbox;
  private StatisticsServer server;
  private final HttpClient client=HttpClient.newHttpClient();
  private final long at=System.currentTimeMillis()+60000;
  private Event root;

  @BeforeEach void setup() throws Exception {
    inbox=new UsageInbox(connections);
    var template=receipt("1",at);
    var authority=template.measurement().authority();
    var geometry="S2(10,10){proj=EPSG:4326,shape=EPSG:4326 "
        +"POLYGON ((0 0,10 0,10 10,0 10,0 0),(4 4,4 6,6 6,6 4,4 4))}".replace(",","&comma;");
    var outputs=List.of(new Observed("1","water",0),new Observed("2","land",0));
    var work=List.of(new Work("model",Meter.cellStep,"3",List.of(MODEL),List.of("1","2"),0,FEB,MAR,10),
        new Work("model",Meter.cellStep,"1",List.of(MODEL),List.of("2"),1,MAR,MAR,5));
    var m=new Measurement(1,authority,List.of(geometry,"S2(1,1){proj=EPSG:4326,bbox=[20 21 20 21]}"),
        outputs,work,List.of(),null);
    root=new Event(Kind.COMMIT,"1",at,template.twin(),USER,"SIMULATION",null,m);
    publish("a",at,"1",null);
    publish("b",at+60000,"2","a");
    ingest(root);
    inbox.ledger.drain("hub");
  }

  private void ingest(Event event) throws Exception {
    assertEquals(Status.ACCEPTED,inbox.receive(SOURCE,List.of(event),null).results().getFirst().status());
  }

  private void publish(String id,long start,String rate,String old) throws Exception {
    inbox.ledger.draft("hub","editor/ann",new CreditPolicy(id,Instant.ofEpochMilli(start).toString(),null,
        Map.of(Meter.cellStep,new CreditPolicy.Rate(1,rate)),List.of()));
    inbox.ledger.publish("hub","publisher/bob",id,new CreditLedger.Decision("test",old));
  }

  private UsageReports.Result run(Object query) throws Exception {
    return inbox.reports("hub",JSON.convertValue(query,UsageReports.Query.class),"spatial/s").run();
  }

  @AfterEach void close() { if (server!=null) server.close(); }

  @Test void overlapHolesOutputsInstantsAndNativeSupports() throws Exception {
    var report=run(Map.of("by",List.of("group","modeledMonth"),"analyzedFrom",FEB,"analyzedTo",MAR,
        "areas",List.of(REGION,"POLYGON ((0 0,3 0,3 3,0 3,0 0))")));
    assertEquals(2,report.rowCount());
    assertEquals("3.000000",report.total().credits());
    assertEquals(2,report.total().observations());
    assertEquals(1,report.cells().size());
    assertEquals(List.of("research","2025-02"),report.rows().getFirst().keys());
    assertEquals(0,run(Map.of("areas",List.of("POLYGON ((4.1 4.1,5 4.1,5 5,4.1 5,4.1 4.1))"))).total().commits());
    assertEquals("1.000000",run(Map.of("analyzedFrom",MAR,"analyzedTo",MAR+1)).total().credits());
    assertEquals("4.000000",run(Map.of("areas",List.of(REGION),"support","observation")).total().credits());
    assertEquals(0,run(Map.of("to",at)).total().commits());
    assertEquals(0,run(Map.of("areas",List.of(REGION),"crs","EPSG:3857","extent",List.of(0,0,10,10))).total().commits());
    assertEquals(1,run(Map.of("include",Map.of("group",List.of("research")),"by",List.of("group"))).rowCount());
    assertEquals(0,run(Map.of("exclude",Map.of("model",List.of("demo.runoff")))).total().commits());
  }

  @Test void observationCellsKeepTheirOwnOutputsWithoutDuplicatingTheLine() throws Exception {
    var m=root.measurement();
    var outputs=List.of(new Observed("1","water",0),new Observed("2","land",1));
    var work=m.work().getFirst();
    var second=new Event(Kind.COMMIT,"multi",at,root.twin(),USER,"SIMULATION",null,
        new Measurement(1,m.authority(),m.geometries(),outputs,List.of(work),List.of(),null));
    ingest(second);
    inbox.ledger.drain("hub");
    var report=run(Map.of("support","observation","by",List.of("cell","observable"),
        "include",Map.of("receipt",List.of(second.item(SOURCE).digest()))));
    assertEquals(2,report.rowCount());
    assertEquals(1,report.total().lines());
    assertEquals(2,report.total().observations());
    assertEquals("3.000000",report.total().credits());
    assertTrue(report.cells().values().stream().allMatch(c->c.observations()==1));
    String geometry=digest("hub","klab-geometry-1",m.geometries().getFirst());
    assertEquals(403,send("geometries/"+geometry,"admin",null).statusCode());
    assertEquals(m.geometries().getFirst(),get("geometries/"+geometry,"spatial").get("encoding").asText());
  }

  @Test void correctedLinesCutoffLateDeliveryAndPagesReconcile() throws Exception {
    var a=run(Map.of("by",List.of("observable"),"limit",1));
    assertEquals(2,a.rowCount());
    assertEquals(1,a.rows().size());
    assertEquals(2,a.total().observations());
    assertEquals("4.000000",a.total().credits());
    while (System.currentTimeMillis()<=a.cutoff()) Thread.sleep(2);
    inbox.ledger.adjust("hub","publisher/bob",root.item(SOURCE).digest(),new CreditLedger.Adjustment("b",0,"review"));
    ingest(receipt("late",at,line(Meter.cellStep,"2",MODEL)));
    assertEquals(1,run(Map.of()).total().queued());
    inbox.ledger.drain("hub");
    assertEquals("4.000000",run(a.query()).total().credits());
    assertEquals("6.000000",run(Map.of("analyzedTo",MAR)).total().credits());
    assertEquals("10.000000",run(Map.of()).total().credits());
    assertEquals(inbox.ledger.statement("hub",Map.of()).netCredits(),run(Map.of()).total().credits());
    assertEquals(0,inbox.reports("other",a.query(),"admin").run().total().commits());
  }

  private HttpResponse<String> send(String path,String token,Object body) throws Exception {
    if (server==null) {
      var registry=new HashMap<String,String>();
      Map.of("user","account/"+USER,"admin","admin","spatial","spatial/s","investigator","investigator/al",
          "producer","rt","other","account/user:"+"2".repeat(64)).forEach((k,v)->registry.put(StatisticsServer.tokenHash(k),v));
      server=new StatisticsServer(0,"hub",registry,inbox);
    }
    var r=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+server.port()+"/v1/"+path))
        .header("Authorization","Bearer "+token);
    if (body!=null) r.POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
    return client.send(r.build(),HttpResponse.BodyHandlers.ofString());
  }

  private JsonNode get(String path,String token) throws Exception {
    var response=send(path,token,null);
    assertEquals(200,response.statusCode());
    return JSON.readTree(response.body());
  }

  @Test void rolesAndExport() throws Exception {
    var q=Map.of("areas",List.of(REGION));
    assertEquals(403,send("queries","producer",Map.of()).statusCode());
    assertEquals(403,send("queries","admin",q).statusCode());
    assertEquals(403,send("exports","user",q).statusCode());
    assertEquals(403,send("queries","other",Map.of("include",Map.of("account",List.of(USER)))).statusCode());
    assertEquals("4.000000",get("accounts/me/statement","user").at("/total/credits").asText());
    assertEquals(0,get("accounts/me/statement","other").at("/total/commits").asInt());
    assertEquals(400,send("queries","spatial",Map.of("areas",List.of("1"))).statusCode());
    var report=send("queries","spatial",q);
    assertEquals(200,report.statusCode());
    var export=send("exports","spatial",JSON.readTree(report.body()).get("query"));
    assertEquals(200,export.statusCode());
    assertTrue(export.body().contains("3.000000"));
    assertEquals(3,export.body().lines().count());
  }

  private Event incident(String id,String build,String commit,long time) {
    var frames=List.of("org.integratedmodelling.Work.run");
    var f=new Fault(build,"EXECUTION","FAULT","RuntimeException",frames,
        Fault.signature("EXECUTION","FAULT","RuntimeException",frames),commit);
    return new Event(Kind.INCIDENT,id,time,root.twin(),null,"EXECUTION",f);
  }

  @Test void incidentAccessSurvivingReceiptBuildComparisonAndRecurrence() throws Exception {
    var first=incident("i","release1","1",1);
    ingest(first);
    ingest(incident("j","release1",null,2));
    assertEquals(403,send("incidents","admin",null).statusCode());
    String path="incidents/"+first.item(SOURCE).digest();
    assertEquals(403,send(path,"producer",null).statusCode());
    var group=get("incidents","investigator").at("/rows/0");
    assertEquals(2,group.get("occurrences").asInt());
    assertEquals(1,group.get("accounts").asInt());
    assertEquals(1,group.get("unlinked").asInt());
    var detail=get(path,"investigator");
    assertEquals(root.item(SOURCE).digest(),detail.get("receipt").asText());
    assertEquals("demo.runoff",detail.at("/assets/0/urn").asText());
    var fix=Map.of("expectedRevision",0,"owner","ops","state","FIXED","fixedBuild","release2");
    assertEquals(200,send(path+"/triage","investigator",fix).statusCode());
    assertEquals(409,send(path+"/triage","investigator",fix).statusCode());
    ingest(incident("k","release2",null,at));
    assertEquals("RECURRENCE",get("incidents?build=release2","investigator").at("/rows/0/alert").asText());
    assertEquals(2,get("incidents","investigator").get("rows").size());
    assertEquals(1,run(Map.of()).total().commits());
    try (var db=connections.open();var s=db.createStatement();var r=s.executeQuery("SELECT count(*) FROM investigation_access")) {
      assertTrue(r.next() && r.getInt(1)>=5);
    }
  }
}
