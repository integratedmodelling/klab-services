package org.integratedmodelling.klab.services.statistics;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.Meter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** One total plus all cohorts. CSV is intended for spreadsheets as well as interchange. */
final class ReportCsv {
  private ReportCsv() {}

  static byte[] encode(UsageReports.Result report) throws JsonProcessingException {
    var csv=new StringBuilder();
    var headers=new ArrayList<>(List.of("row","cutoffMs","latestReceivedMs","latestPostedMs","zone","query"));
    headers.addAll(report.query().by());
    headers.addAll(List.of("commits","observations","lines","credits","pending","queued","unlocated",
        "untimed","missingQuantity","attempts","failed","unknown","downloads","bytes","elapsedMs"));
    for (var meter:Meter.values()) headers.add(meter.name());
    line(csv,headers);
    var query=new ObjectMapper().writeValueAsString(report.query());
    row(csv,report,query,Collections.nCopies(report.query().by().size(),""),report.total());
    for (var entry:report.rows()) row(csv,report,"",entry.keys(),entry.values());
    return csv.toString().getBytes(StandardCharsets.UTF_8);
  }

  private static void row(StringBuilder csv,UsageReports.Result report,String query,List<String> keys,
                          UsageReports.Counts c) {
    var fields=new ArrayList<Object>(List.of(query.isEmpty() ? "cohort" : "total",report.cutoff(),
        report.latestReceived(),report.latestPosted(),"UTC",query));
    fields.addAll(keys);
    fields.addAll(List.of(c.commits(),c.observations(),c.lines(),c.credits(),c.pending(),c.queued(),
        c.unlocated(),c.untimed(),c.missingQuantity(),c.attempts(),c.failed(),c.unknown(),c.downloads(),
        c.bytes(),c.elapsedMs()));
    for (var meter:Meter.values()) fields.add(c.quantities().getOrDefault(meter,""));
    line(csv,fields);
  }

  private static void line(StringBuilder csv,List<?> fields) {
    boolean first=true;
    for (var value:fields) {
      if (!first) csv.append(',');
      first=false;
      String text=value.toString();
      String stripped=text.stripLeading();
      if (!stripped.isEmpty() && "=+-@".indexOf(stripped.charAt(0))>=0) text="'"+text;
      csv.append('"').append(text.replace("\"","\"\"")).append('"');
    }
    csv.append("\r\n");
  }
}
