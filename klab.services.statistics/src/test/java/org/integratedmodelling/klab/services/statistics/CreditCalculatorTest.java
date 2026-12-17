package org.integratedmodelling.klab.services.statistics;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;
import static org.integratedmodelling.klab.services.statistics.CreditCalculator.*;
import static org.integratedmodelling.klab.services.statistics.CreditPolicy.*;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;

class CreditCalculatorTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  static final String USER = "user:"+"1".repeat(64);
  static final String BASE = "https://rt.example/dt/base";
  static final String CHILD = "https://rt.example/dt/visitor";
  static final Asset MODEL = new Asset(Role.MODEL,"demo.runoff","7",null);

  static Work line(Meter meter,String quantity,Asset... assets) {
    return new Work("test",meter,quantity,List.of(assets),List.of(),0,null,null,2);
  }

  static Event receipt(String id,long at,Work... lines) {
    var auth = new Authority(Principal.USER,USER,List.of("research","staff"),USER,false);
    return new Event(Kind.COMMIT,id,at,new Twin(CHILD,"water","v1","template",BASE),
        USER,"SUBMISSION",null,new Measurement(1,auth,List.of("1"),List.of(),List.of(lines),
            List.of(),lines.length==0 ? "reuse":null));
  }

  static CreditPolicy policy(String credits,long per,Rule... rules) {
    return new CreditPolicy("sample","2026-01-01T00:00:00Z",null,
        Map.of(Meter.cellStep,new Rate(per,credits)),List.of(rules));
  }

  @Test void matchesPublishedReferenceValuesIncludingReportAndTemplate() throws Exception {
    var fixture = JSON.readTree(Path.of("../docs/examples/statistics-credits.json").toFile());
    var policy = JSON.readValue(fixture.get("illustrativePolicy").toString().replace("u17",USER),
        CreditPolicy.class);
    var app = new Asset(Role.APPLICATION,"demo.atlas","3",null);
    var usage = assess(receipt("701",1,line(Meter.cellStep,"40000",MODEL,app),
        line(Meter.deliveredByte,"2097152",new Asset(Role.RESOURCE,"urn:demo:water:rain","4","rt"),app)),policy);
    var reuse = assess(receipt("718",1),policy);
    var report = assess(receipt("render-1",1,line(Meter.page,"4",
        new Asset(Role.REPORT,"demo.basin-report","1",null),
        new Asset(Role.TEMPLATE,"demo.summary","2",null))),policy);
    var expected = fixture.get("expectedCredits");
    assertEquals("54.000000",usage.lines().getFirst().credits());
    assertEquals("0.900000",usage.lines().getLast().credits());
    assertEquals(expected.get("701").asText(),usage.credits());
    assertEquals(expected.get("718").asText(),reuse.credits());
    assertEquals(expected.get("render-1").asText(),report.credits());
    assertEquals(expected.get("total").asText(),new BigDecimal(usage.credits())
        .add(new BigDecimal(report.credits())).toPlainString());
  }

  @Test void examplePolicyAppliesUserDeploymentModelAndApplicationOnce() throws Exception {
    var policy = JSON.readValue(Path.of("../docs/examples/statistics-policy-v1.json").toFile(),CreditPolicy.class);
    var app = new Asset(Role.APPLICATION,"demo.water","1",null);
    var event = receipt("1",1,line(Meter.cellStep,"1000",MODEL,app));
    var result = assess(event,policy);
    assertEquals("1.650000",result.credits());
    assertEquals(List.of("pilot","visitor","runoff","app"),
        result.lines().getFirst().factors().stream().map(Selection::winner).toList());
  }

  @Test void userOverridesGroupsAndEachDeploymentSelectsOnlyOneRule() {
    var root = receipt("1",1,line(Meter.cellStep,"1",MODEL));
    var group = new Rule("group",null,"research",3,"0.5",null,null,false,null);
    var subject = new Rule("subject",USER,null,null,"2",null,null,false,null);
    var origin = new Rule("origin",null,"staff",1,"3",null,null,false,"water");
    var parent = new Rule("parent",null,null,null,"4",null,BASE,true,null);
    var self = new Rule("child",null,"staff",1,"5",null,CHILD,false,null);
    var exact = new Rule("exact",null,null,null,"6",List.of("model","demo.runoff","7"),null,false,null);
    var generic = new Rule("generic",USER,null,null,"7",List.of("model","demo.runoff"),null,false,null);
    assertEquals("1.000000",assess(root,policy("1",1)).credits());
    assertEquals("3.000000",assess(root,policy("1",1,origin,
        new Rule("private",null,null,null,"9",null,BASE,false,null))).credits());
    assertEquals("4.000000",assess(root,policy("1",1,parent,origin)).credits());
    var result = assess(root,policy("1",1,subject,group,exact,generic,self,parent,origin));
    assertEquals("60.000000",result.credits());
    var selection = result.lines().getFirst().factors().get(1);
    assertEquals(List.of("child","parent","origin"),selection.matches());
    assertEquals("child",selection.winner());
    assertEquals("7.000000",assess(root,policy("1",1,generic,
        new Rule(null,"absent",null,null,"4",exact.asset(),null,false,null))).credits());
    assertEquals("0.000000",assess(root,policy("1",1,
        new Rule(null,USER,null,null,"0",null,CHILD,false,null))).credits());
    assertThrows(IllegalArgumentException.class,() -> policy("1",1,group,
        new Rule(null,null,"staff",3,"1",null,null,false,null)));
    assertThrows(IllegalArgumentException.class,() -> policy("-1",1));
    assertThrows(IllegalArgumentException.class,() -> policy("1",1,
        new Rule(null,USER,null,null,"-2",null,null,false,null)));
  }

  @Test void roundsOnlyOnceAndAllocatesTiesByOrdinal() {
    var third = policy("1",3);
    var single = line(Meter.cellStep,"1",MODEL);
    var thirds = assess(receipt("1",1,single,single,single),third);
    assertEquals("1.000000",thirds.credits());
    assertEquals("0.333334",thirds.lines().getFirst().credits());
    assertTrue(thirds.lines().getFirst().residual());
    assertEquals("0.333333",thirds.lines().getLast().credits());
    var half = policy("0.000001",2);
    assertEquals("0.000000",assess(receipt("2",1,single),half).credits());
    assertEquals("0.000002",assess(receipt("3",1,single,single,single),half).credits());
    assertEquals("9223372036854775807.000000",assess(receipt("4",1,
        line(Meter.cellStep,Long.toString(Long.MAX_VALUE),MODEL)),policy("1",1)).credits());
  }

  @Test void incompleteEvidenceAndUnpricedMetersNeverProducePartialPostings() {
    var result = assess(receipt("1",1,line(Meter.cellStep,"1",MODEL),
        line(Meter.resourceUse,"1",new Asset(Role.RESOURCE,"rain",null,null))),policy("1",1));
    assertNull(result.credits());
    assertTrue(result.lines().isEmpty());
    assertTrue(result.pending().containsAll(List.of("rate:resourceUse","revision")));
    assertEquals(List.of("policy"),assess(receipt("1",1),null).pending());
    var unknown = new Event(Kind.COMMIT,"2",1,receipt("2",1).twin(),null,"SUBMISSION",null,
        new Measurement(1,new Authority(Principal.UNKNOWN,null,null,null,false),List.of(),
            List.of(),List.of(),List.of("identity","groups"),"reuse"));
    assertTrue(assess(unknown,policy("1",1)).pending().containsAll(List.of("identity","groups")));
  }
}
