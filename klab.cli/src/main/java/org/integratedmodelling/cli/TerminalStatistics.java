package org.integratedmodelling.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.integratedmodelling.common.commandline.KlabCommandLine;
import org.integratedmodelling.klab.api.cli.CommandLine;

/** Standalone Statistics client. No Engine initialization or token in command history. */
final class TerminalStatistics {
  private TerminalStatistics() {}

  static void register(KlabCommandLine cli) {
    cli.command("stats","Statistics","Query the Statistics service using KLAB_STATS_URL and KLAB_STATS_TOKEN")
        .subCommand("report","Usage and credits","Run a report or replay a saved query")
        .option("by",null,"Ordered, comma-separated dimensions","Dimensions",String.class,null)
        .option("from",null,"First UTC execution date","YYYY-MM-DD",String.class,null)
        .option("to",null,"Exclusive UTC execution end","YYYY-MM-DD",String.class,null)
        .option("query",null,"Use a saved report query","JSON file",String.class,null)
        .option("csv",null,"Export all matching rows","CSV")
        .handler(line->report(line,System.getenv())).parent()
        .subCommand("statement","Personal credits","Retrieve the statement for this token")
        .handler(line->get(line,"statement","accounts/me/statement")).parent()
        .subCommand("status","Producer status","List reporting Runtimes")
        .handler(line->get(line,"status","producers/status")).parent()
        .subCommand("incidents","Incidents","List errors grouped by fingerprint and build")
        .option("build",null,"Filter a Runtime build","Build",String.class,null)
        .option("fingerprint",null,"Compare a signature across releases","Fingerprint",String.class,null)
        .handler(line->{
          TerminalSession.arguments(line,0,"stats incidents [--build BUILD] [--fingerprint ID]");
          var filters=new StringJoiner("&");
          for (var key:List.of("build","fingerprint")) {
            String value=line.getOptions().get(key,String.class);
            if (value!=null) filters.add(key+"="+URLEncoder.encode(value,StandardCharsets.UTF_8));
          }
          return request(System.getenv(),"incidents"+(filters.length()==0 ? "" : "?"+filters),null);
        }).parent()
        .subCommand("incident","Incident detail","Inspect an incident by occurrence digest")
        .handler(line->{
          TerminalSession.arguments(line,1,"stats incident DIGEST");
          String digest=line.getParameters().getFirst();
          if (!digest.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Invalid digest");
          return request(System.getenv(),"incidents/"+digest,null);
        }).parent().build();
  }

  private static String get(CommandLine line,String name,String path) {
    TerminalSession.arguments(line,0,"stats "+name);
    return request(System.getenv(),path,null);
  }

  static String report(CommandLine line,Map<String,String> env) {
    TerminalSession.arguments(line,0,"stats report [--by DIMENSIONS] [--from DATE] [--to DATE] [--query FILE] [--csv]");
    var options=line.getOptions();
    try {
      var json=new ObjectMapper();
      var query=json.createObjectNode();
      String file=options.get("query",String.class);
      if (file!=null) {
        var saved=json.readTree(Files.readString(Path.of(file)));
        if (!saved.isObject()) throw new IllegalArgumentException("Expected a query object");
        query.setAll((com.fasterxml.jackson.databind.node.ObjectNode)saved);
      }
      String by=options.get("by",String.class);
      if (by!=null) query.set("by",json.valueToTree(Arrays.stream(by.split(",")).map(String::strip).toList()));
      for (String date:List.of("from","to")) {
        String value=options.get(date,String.class);
        if (value!=null) query.put(date,LocalDate.parse(value).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli());
      }
      return request(env,options.containsKey("csv") ? "exports" : "queries",query.toString());
    } catch (IOException e) { throw new IllegalArgumentException("Cannot read saved Statistics query",e); }
  }

  static String request(Map<String,String> env,String path,String body) {
    String token=env.get("KLAB_STATS_TOKEN");
    if (token==null || token.isBlank()) throw new IllegalStateException("Set KLAB_STATS_TOKEN for Statistics");
    var base=URI.create(env.getOrDefault("KLAB_STATS_URL","http://127.0.0.1:8290"));
    if (base.getHost()==null || base.getUserInfo()!=null || base.getQuery()!=null || base.getFragment()!=null ||
        !("https".equals(base.getScheme()) || "http".equals(base.getScheme()) &&
            Set.of("localhost","127.0.0.1","[::1]").contains(base.getHost())))
      throw new IllegalArgumentException("Use HTTPS or a loopback Statistics address");
    var request=HttpRequest.newBuilder(URI.create(base.toString().replaceAll("/+$","")+"/v1/"+path))
        .timeout(Duration.ofSeconds(60)).header("Authorization","Bearer "+token);
    if (body!=null) request.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body));
    try (var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build()) {
      var response=client.send(request.build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
      if (response.statusCode()!=200) throw new IllegalStateException("Statistics returned HTTP "+response.statusCode());
      return response.body();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Statistics interrupted",e);
    } catch (IOException e) { throw new IllegalStateException("Cannot reach Statistics",e); }
  }
}
