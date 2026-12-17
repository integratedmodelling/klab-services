package org.integratedmodelling.klab.services.statistics;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.*;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StatisticsServerTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Producer SOURCE = new Producer("hub", "rt", "db");
  private static final String BASE = "https://runtime.example/dt/";
  private static final Map<String,String> REGISTRY = Map.of(
      StatisticsServer.tokenHash("editor"), "editor/alex",
      StatisticsServer.tokenHash("publisher"), "publisher/martin",
      StatisticsServer.tokenHash("writer"), "rt", StatisticsServer.tokenHash("reader"), "admin");
  private final HttpClient client = HttpClient.newHttpClient();
  @TempDir Path home;

  private StatisticsServer start() throws Exception {
    var url = "jdbc:h2:file:" + home.resolve("inbox") + ";MODE=PostgreSQL";
    return new StatisticsServer(0, "hub", REGISTRY, new UsageInbox(() -> DriverManager.getConnection(url)));
  }

  private HttpResponse<byte[]> request(StatisticsServer server, String path, String token, Object body)
      throws Exception {
    var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path));
    if (token != null) request.header("Authorization", "Bearer " + token);
    if (body != null) {
      var bytes = new ByteArrayOutputStream();
      try (var gzip = new GZIPOutputStream(bytes)) { gzip.write(JSON.writeValueAsBytes(body)); }
      request.header("Content-Encoding","gzip").POST(HttpRequest.BodyPublishers.ofByteArray(bytes.toByteArray()));
    }
    return client.send(request.build(),HttpResponse.BodyHandlers.ofByteArray());
  }

  private List<Status> send(StatisticsServer server, Object data) throws Exception {
    var response = request(server, data instanceof Batch ? BATCHES : RECONCILE, "writer", data);
    assertEquals(200, response.statusCode());
    var result = JSON.readValue(response.body(),Reply.class);
    assertEquals(SOURCE, result.source());
    return result.results().stream().map(Ack::status).toList();
  }

  private Event event(String id, String twin, String parent, String project) {
    return new Event(Kind.COMMIT,id,123,new Twin(BASE+twin,project,"v1",
        parent == null ? null : "template", parent == null ? null : BASE+parent), "user", "SUBMISSION",null);
  }

  @Test void operatorPermissionsAndCreditApi() throws Exception {
    try (var server = start()) {
      var draft = new CreditPolicy("preview",java.time.Instant.ofEpochMilli(System.currentTimeMillis()+120000).toString(),
          null,Map.of(Meter.cellStep,new CreditPolicy.Rate(1,"1")),List.of());
      assertEquals(403,request(server,"/v1/policies","writer",null).statusCode());
      assertEquals(403,request(server,"/v1/policies","reader",draft).statusCode());
      assertEquals(200,request(server,"/v1/policies/validate","editor",draft).statusCode());
      var invalid = JSON.valueToTree(draft);
      ((com.fasterxml.jackson.databind.node.ObjectNode) invalid).put("unknown",1);
      assertEquals(400,request(server,"/v1/policies/validate","editor",invalid).statusCode());
      assertEquals(0,JSON.readTree(request(server,"/v1/policies","reader",null).body()).get("versions").size());
      assertEquals(201,request(server,"/v1/policies","editor",draft).statusCode());
      String path = "/v1/policies/preview/";
      assertEquals(200,request(server,"/v1/credits?","reader",null).statusCode());
      assertEquals(200,request(server,"/v1/policies","editor",null).statusCode());
      assertEquals(200,request(server,"/credits","reader",null).statusCode());
      var decision = Map.of("reason","reviewed");
      assertEquals(403,request(server,path+"publish","editor",decision).statusCode());
      assertEquals(200,request(server,path+"publish","publisher",decision).statusCode());
      var event = CreditCalculatorTest.receipt("7",1,CreditCalculatorTest.line(Meter.cellStep,"2",CreditCalculatorTest.MODEL));
      assertEquals(List.of(Status.ACCEPTED),send(server,new Batch(VERSION,SOURCE,List.of(event))));
      assertEquals(200,request(server,"/v1/credits/reconcile","publisher",Map.of()).statusCode());
      String receipt = event.item(SOURCE).digest();
      var before = JSON.readTree(request(server,"/v1/credits?commit=7","reader",null).body());
      assertEquals(1,before.get("pending").asInt());
      var preview = request(server,path+"simulate?receipt="+receipt,"editor",Map.of());
      assertEquals("2.000000",JSON.readTree(preview.body()).at("/rows/0/after/credits").asText());
      String eventPath = "/v1/events/"+receipt+"/credits";
      var adjust = Map.of("expectedSequence",0,"version","preview","reason","apply first version to pilot");
      assertEquals(403,request(server,eventPath+"/adjust","editor",adjust).statusCode());
      assertEquals(200,request(server,eventPath+"/adjust","publisher",adjust).statusCode());
      assertEquals("2.000000",JSON.readTree(request(server,eventPath,"reader",null).body()).at("/1/amount").asText());
      assertEquals(403,request(server,eventPath,"writer",null).statusCode());
      assertEquals(403,request(server,BATCHES,"editor",new Batch(VERSION,
          new Producer("hub","editor/alex","db"),List.of(event))).statusCode());
    }
  }

  @Test void persistsPartialBatchesReconcilesAndCountsOneExecutingTwin() throws Exception {
    var root = event("1","base",null,"water");
    var child = event("2","visit","base","water");
    var other = event("3","other",null,"earth");
    var conflict = event("2","other",null,"water");
    var invalid = event("4","bad?token=hidden",null,"water");
    var fault = new Fault("1","commit","FAILED","Failure",List.of(),
        Fault.signature("commit","FAILED","Failure",List.of()),null);
    var incident = new Event(Kind.INCIDENT,"1",321,child.twin(),null,"commit",fault);
    try (var server = start()) {
      assertEquals(List.of(Status.ACCEPTED, Status.INVALID, Status.ACCEPTED, Status.CONFLICT,
              Status.ACCEPTED, Status.ACCEPTED),
          send(server, new Batch(1,SOURCE,List.of(root,invalid,child,conflict,other,incident))));
    }
    try (var server = start()) {
      assertEquals(List.of(Status.DUPLICATE,Status.DUPLICATE),
          send(server,new Batch(1,SOURCE,List.of(incident,child))));
      var missing = event("5","another",null,"water");
      assertEquals(List.of(Status.DUPLICATE,Status.CONFLICT,Status.MISSING),
          send(server,new Manifest(1,SOURCE,List.of(root.item(SOURCE),conflict.item(SOURCE),
              missing.item(SOURCE)))));
      for (var by : List.of("project","hierarchy","twin")) {
        var reply = request(server,"/v1/producers/status?project=water&by="+by
            +"&twin="+BASE+"base&descendants=true","reader",null);
        assertEquals(200,reply.statusCode());
        var rows = JSON.readTree(reply.body()).get("rows");
        assertEquals(by.equals("twin") ? 2 : 1, rows.size());
        assertEquals(by.equals("project") ? "water" : BASE+"base",rows.get(0).get("dimension").asText());
        assertEquals(by.equals("twin") ? 1 : 2,rows.get(0).get("commits").asInt());
        assertEquals(1,rows.get(rows.size()-1).get("incidents").asInt());
      }
      var direct = request(server,"/v1/producers/status?twin="+BASE+"base","reader",null);
      assertEquals(1, JSON.readTree(direct.body()).at("/rows/0/commits").asInt());
    }
  }

  @Test void measuresOnceAcrossOutputsGroupsAndHierarchy() throws Exception {
    var account = "user:" + "5".repeat(64);
    var authority = new Authority(Principal.USER,account,List.of("a","b"),account,false);
    String geometry = "S2(3,1){bbox=[0 3 0 1],proj=EPSG:4326}";
    var outputs = List.of(new Observed("1","water",0),new Observed("2","land",0));
    var twin = event("1","visit","base","water").twin();
    java.util.function.Function<String,Event> measured = quantity -> new Event(Kind.COMMIT,"1",321,
        twin,account,"SUBMISSION",null,new Measurement(1,authority,List.of(geometry),outputs,
            List.of(new Work("initialization",Meter.cellStep,quantity,
                List.of(new Asset(Role.MODEL,"water.run","r1",null)),List.of("1","2"),0,10L,20L,4)),
            List.of(),null));
    var first = measured.apply("3");
    try (var server = start()) {
      assertEquals(List.of(Status.ACCEPTED, Status.DUPLICATE, Status.CONFLICT, Status.INVALID),
          send(server,new Batch(VERSION,SOURCE,List.of(first,first,measured.apply("4"),measured.apply("-1")))));
      var info = new Measurement(1,authority,List.of(),List.of(),List.of(),List.of(),"diagnostic");
      var attempt = new Event(Kind.ATTEMPT,"1",321,twin,account,"ATTEMPT",null,info,
          new Sample(Outcome.EMPTY,4,null));
      var download = new Event(Kind.DOWNLOAD,"2",322,twin,account,"DOWNLOAD",null,info,
          new Sample(Outcome.SUCCESS,3,1024L));
      assertEquals(List.of(Status.ACCEPTED, Status.ACCEPTED, Status.DUPLICATE),
          send(server,new Batch(VERSION,SOURCE,List.of(attempt,download,download))));
      assertEquals(403,request(server,"/v1/usage/totals","writer",null).statusCode());
    }
    try (var server = start()) {
      for (var by : List.of("twin","hierarchy","project","user","group","asset","geometry")) {
        var response = request(server,"/v1/usage/totals?by="+by
            +"&twin="+BASE+"base&descendants=true&project=water&group=a&asset=water.run&from=10&to=20"
            +"&bbox=0,0,1,1&crs=EPSG:4326","reader",null);
        assertEquals(200,response.statusCode(),by);
        var rows = JSON.readTree(response.body()).get("rows");
        assertEquals(by.equals("group")?2:1,rows.size());
        assertEquals("3",rows.get(0).get("quantity").asText());
        assertEquals(1,rows.get(0).get("contributions").asInt());
        if (by.equals("user")) assertEquals(account,rows.get(0).get("dimension").asText());
        if (by.equals("hierarchy")) assertEquals(BASE+"base",rows.get(0).get("dimension").asText());
      }
      for (var exclusion : List.of("from=20","to=10","group=c","user=absent","asset=miss",
          "bbox=5,5,6,6&crs=EPSG:4326","bbox=0,0,1,1&crs=EPSG:3857")) {
        var response = request(server,"/v1/usage/totals?"+exclusion,"reader",null);
        assertTrue(JSON.readTree(response.body()).get("rows").isEmpty());
      }
    }
    try (var db = DriverManager.getConnection("jdbc:h2:file:" + home.resolve("inbox") + ";MODE=PostgreSQL");
         var query = db.createStatement();
         var rows = query.executeQuery("SELECT native_encoding FROM usage_geometry")) {
      assertTrue(rows.next());
      assertEquals(geometry,rows.getString(1));
      assertFalse(rows.next());
    }
  }

  @Test void rejectsBadCredentialsSpoofingUnknownFieldsAndOversizedInput() throws Exception {
    try (var server = start()) {
      var events = List.of(event("1","base",null,"water"));
      var ok = new Batch(1,SOURCE,events);
      assertEquals(401,request(server,BATCHES,null,ok).statusCode());
      assertEquals(403,request(server,BATCHES,"reader",ok).statusCode());
      assertEquals(403,request(server,"/v1/producers/status","writer",null).statusCode());
      assertEquals(403,request(server,BATCHES,"writer",
          new Batch(1,new Producer("hub","other","db"),events)).statusCode());
      assertEquals(400,request(server,BATCHES,"writer",new Batch(2,SOURCE,events)).statusCode());
      assertEquals(400,request(server,BATCHES,"writer",Map.of("secret","no")).statusCode());
      assertEquals(413,request(server,BATCHES,"writer","x".repeat(MAX_BYTES)).statusCode());
    }
  }
}
