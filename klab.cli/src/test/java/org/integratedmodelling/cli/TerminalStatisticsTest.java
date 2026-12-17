package org.integratedmodelling.cli;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TerminalStatisticsTest {
  @Test void helpDoesNotBootServices() {
    var output=new StringWriter();
    assertEquals(0,KlabCLI.run(new String[]{"stats","--help"},new PrintWriter(output,true),new PrintWriter(System.err)));
    assertTrue(output.toString().contains("Run a report or replay a saved query"));
    assertTrue(output.toString().contains("List errors grouped by fingerprint and build"));
  }

  @Test void sendsAuthenticatedQueryAndRefusesPlaintextOffHost() throws Exception {
    var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
    server.createContext("/v1/queries",exchange->{
      try (exchange) {
        var bytes=exchange.getRequestBody().readAllBytes();
        boolean valid="Bearer secret".equals(exchange.getRequestHeaders().getFirst("Authorization")) &&
            "POST".equals(exchange.getRequestMethod());
        exchange.sendResponseHeaders(valid?200:403,bytes.length);
        exchange.getResponseBody().write(bytes);
      }
    });
    server.start();
    try {
      String url="http://127.0.0.1:"+server.getAddress().getPort();
      String query="{\"by\":[\"month\",\"project\"]}";
      assertEquals(query,TerminalStatistics.request(Map.of("KLAB_STATS_URL",url,"KLAB_STATS_TOKEN","secret"),"queries",query));
      assertThrows(IllegalArgumentException.class,()->TerminalStatistics.request(
          Map.of("KLAB_STATS_URL","http://stats.example","KLAB_STATS_TOKEN","secret"),"queries",query));
    } finally { server.stop(0); }
  }
}
