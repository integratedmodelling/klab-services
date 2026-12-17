package org.integratedmodelling.klab.services.statistics;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.GZIPInputStream;

/** Private loopback listener. Terminate external TLS at the Hub's reverse proxy. */
public final class StatisticsServer implements AutoCloseable {
  private static final JsonMapper JSON = JsonMapper.builder()
      .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
      .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
      .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT).build();
  private final HttpServer server;
  private final ScheduledExecutorService rating = Executors.newSingleThreadScheduledExecutor(
      Thread.ofPlatform().daemon().name("credit-assessment").factory());
  private final ExecutorService workers = new ThreadPoolExecutor(4, 8, 30, TimeUnit.SECONDS,
      new ArrayBlockingQueue<>(64), new ThreadPoolExecutor.CallerRunsPolicy());
  private final UsageInbox inbox;
  private final Map<String, String> tokens;
  private final String issuer;

  StatisticsServer(int port, String issuer, Map<String, String> tokens, UsageInbox inbox)
      throws IOException {
    if (!key(issuer) || tokens.isEmpty() || tokens.entrySet().stream().anyMatch(e ->
        !e.getKey().matches("[0-9a-f]{64}") || !(key(e.getValue()) || creditRole(e.getValue()) || reportRole(e.getValue()))))
      throw new IllegalArgumentException("Invalid issuer or token registry");
    this.issuer = issuer;
    this.tokens = Map.copyOf(tokens);
    this.inbox = inbox;
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 64);
    server.setExecutor(workers);
    server.createContext("/", this::handle);
    server.start();
    rating.scheduleWithFixedDelay(this::rate,0,2,TimeUnit.SECONDS);
  }

  private static boolean creditRole(String identity) {
    return identity != null && identity.matches("(editor|publisher)/[A-Za-z0-9._-]{1,100}");
  }

  private void rate() {
    try {
      while (!rating.isShutdown() && inbox.ledger.drain(issuer)==64) { /* catch up */ }
    } catch (SQLException | RuntimeException failure) {
      System.getLogger(getClass().getName()).log(System.Logger.Level.ERROR,
          "Credit processing failed. The queue is retained for retry.",failure);
    }
  }

  private static void page(HttpExchange exchange,String file) throws IOException {
    String resource = file.equals("/credits") || file.equals("/reports") ? file+".html" : file;
    try (var stream = StatisticsServer.class.getResourceAsStream(resource)) {
      if (stream == null) { respond(exchange,404,Map.of()); return; }
      var data = stream.readAllBytes();
      var headers = exchange.getResponseHeaders();
      headers.set("Content-Type",resource.endsWith(".js") ? "text/javascript; charset=utf-8"
          : resource.endsWith(".css") ? "text/css" : "text/html; charset=utf-8");
      headers.set("Content-Security-Policy","default-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
      headers.set("Cache-Control","no-store");
      headers.set("X-Content-Type-Options","nosniff");
      exchange.sendResponseHeaders(200,data.length);
      exchange.getResponseBody().write(data);
    }
  }

  int port() { return server.getAddress().getPort(); }

  private void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      try {
        var path = exchange.getRequestURI().getPath();
        if (Set.of("/credits","/credits.js","/credits.css","/reports","/reports.js","/reports.css").contains(path)
            && "GET".equals(exchange.getRequestMethod())) {
          page(exchange,path);
          return;
        }
        if ("/health".equals(path) && "GET".equals(exchange.getRequestMethod())) {
          respond(exchange, 200, Map.of("version", VERSION));
          return;
        }
        var header = exchange.getRequestHeaders().getFirst("Authorization");
        String identity = header != null && header.startsWith("Bearer ")
            ? tokens.get(tokenHash(header.substring(7))) : null;
        if (identity == null) {
          respond(exchange, 401, Map.of());
          return;
        }
        if (path.startsWith("/v1/hub/")) {
          hub(exchange,path.substring(8),identity);
          return;
        }
        if (path.matches("/v1/geometries/[a-f0-9]{64}") && "GET".equals(exchange.getRequestMethod())) {
          String id=path.split("/")[3];
          respond(exchange,200,Map.of("geometry",id,"encoding",inbox.support(issuer,identity,id)));
          return;
        }
        if (Set.of("/v1/queries","/v1/exports","/v1/reporting","/v1/accounts/me/statement").contains(path)
            || path.equals("/v1/incidents") || path.startsWith("/v1/incidents/")) {
          reports(exchange,path,identity);
          return;
        }
        if (path.equals("/v1/policies") || path.startsWith("/v1/policies/")
            || path.startsWith("/v1/events/") || path.equals("/v1/credits")
            || path.equals("/v1/credits/reconcile")) {
          credits(exchange,path,identity);
          return;
        }
        boolean totals = "/v1/usage/totals".equals(path);
        if ((totals || "/v1/producers/status".equals(path)) && "GET".equals(exchange.getRequestMethod())) {
          if (!"admin".equals(identity)) {
            respond(exchange, 403, Map.of());
            return;
          }
          var q = query(exchange.getRequestURI());
          if (!totals && !Set.of("by","project","twin","descendants").containsAll(q.keySet()))
            throw new IllegalArgumentException();
          List<?> rows = totals ? inbox.totals(issuer,q)
              : inbox.counts(issuer, q.getOrDefault("by", "producer"), q.get("twin"),
                  q.get("project"), "true".equals(q.get("descendants")));
          respond(exchange, 200, Map.of("rows", rows.subList(0, Math.min(1000, rows.size())),
              "truncated", rows.size() > 1000, "headerOnly", !totals));
          return;
        }
        if (!"POST".equals(exchange.getRequestMethod()) || !(BATCHES.equals(path) || RECONCILE.equals(path))) {
          respond(exchange,404,Map.of());
          return;
        }
        byte[] bytes = body(exchange);
        if (bytes == null) return;
        if (BATCHES.equals(path)) {
          var batch = JSON.readValue(bytes, Batch.class);
          if (batch == null || batch.events() == null) throw new IllegalArgumentException();
          authorize(identity, batch.source(), batch.version(), batch.events().size());
          respond(exchange, 200, inbox.receive(batch.source(), batch.events(), null));
        } else {
          var manifest = JSON.readValue(bytes, Manifest.class);
          if (manifest == null || manifest.items() == null) throw new IllegalArgumentException();
          authorize(identity, manifest.source(), manifest.version(), manifest.items().size());
          respond(exchange, 200, inbox.receive(manifest.source(), null, manifest.items()));
        }
      } catch (CreditLedger.Conflict conflict) {
        respond(exchange,409,Map.of("error",conflict.getMessage()));
      } catch (CreditLedger.Missing missing) {
        respond(exchange,404,Map.of("error","Unknown record"));
      } catch (SecurityException denied) {
        respond(exchange, 403, Map.of());
      } catch (SQLException unavailable) {
        respond(exchange, 503, Map.of());
      } catch (IOException | IllegalArgumentException invalid) {
        if (exchange.getResponseCode() == -1) respond(exchange, 400, Map.of());
      }
    }
  }

  private static boolean reportRole(String identity) {
    return identity.matches("(hub|investigator|spatial)/[A-Za-z0-9._-]{1,100}|account/(user|guest|anonymous):[0-9a-f]{64}");
  }

  /** Only the enrolled Hub can assert an account. Missing scope must never widen access. */
  private void hub(HttpExchange exchange,String path,String identity) throws IOException,SQLException {
    if (!identity.startsWith("hub/")) throw new SecurityException();
    String subject=exchange.getRequestHeaders().getFirst("X-Klab-Account");
    boolean admin="admin".equals(subject);
    if (!admin && (subject==null || !subject.matches("user:[0-9a-f]{64}"))) throw new SecurityException();
    if (path.equals("users") && admin && "GET".equals(exchange.getRequestMethod())) {
      var params=query(exchange.getRequestURI(),Set.of("groupBy"));
      respond(exchange,200,inbox.hub.users(issuer,params.getOrDefault("groupBy","month")));
      return;
    }
    if (!"POST".equals(exchange.getRequestMethod()) || exchange.getRequestURI().getRawQuery()!=null)
      throw new IllegalArgumentException();
    if (path.equals("queries") || path.equals("exports")) {
      reports(exchange,"/v1/"+path,admin ? "admin" : "account/"+subject);
      return;
    }
    var data=body(exchange);
    if (data==null) return;
    if (path.equals("registrations") && admin)
      respond(exchange,200,inbox.hub.sync(issuer,identity,JSON.readValue(data,HubReports.Snapshot.class)));
    else if (path.equals("output"))
      respond(exchange,200,inbox.hub.output(issuer,admin ? null : subject,JSON.readValue(data,HubReports.Legacy.class)));
    else respond(exchange,404,Map.of());
  }

  private void reports(HttpExchange exchange,String path,String identity) throws IOException,SQLException {
    if (identity.startsWith("hub/")) throw new SecurityException();
    boolean get="GET".equals(exchange.getRequestMethod());
    boolean post="POST".equals(exchange.getRequestMethod());
    if (!"admin".equals(identity) && !reportRole(identity)) throw new SecurityException();
    boolean investigate=identity.startsWith("investigator/");
    if (path.equals("/v1/reporting") && get) {
      respond(exchange,200,Map.of("role",identity.split("/")[0]));
      return;
    }
    if (path.startsWith("/v1/incidents")) {
      if (!investigate) throw new SecurityException();
      if (get && path.equals("/v1/incidents")) {
        respond(exchange,200,inbox.incidents.query(issuer,identity,
            query(exchange.getRequestURI(),Set.of("from","to","producer","twin","project","build","fingerprint","receipt"))));
        return;
      }
      if (exchange.getRequestURI().getRawQuery()!=null) throw new IllegalArgumentException();
      if (get && path.matches("/v1/incidents/[a-f0-9]{64}")) {
        respond(exchange,200,inbox.incidents.detail(issuer,identity,path.split("/")[3]));
        return;
      }
      if (post && path.matches("/v1/incidents/[a-f0-9]{64}/triage")) {
        var bytes=body(exchange);
        if (bytes!=null) respond(exchange,200,inbox.incidents.change(issuer,identity,path.split("/")[3],
            JSON.readValue(bytes,IncidentReports.Change.class)));
        return;
      }
    } else {
      if (investigate) throw new SecurityException();
      if (get && path.equals("/v1/accounts/me/statement")) {
        if (!identity.startsWith("account/")) throw new SecurityException();
        var params=query(exchange.getRequestURI(),Set.of("from","to","cutoff"));
        var request=JSON.createObjectNode();
        params.forEach((name,value)->request.put(name,Long.parseLong(value)));
        respond(exchange,200,inbox.reports(issuer,JSON.treeToValue(request,UsageReports.Query.class),identity).run());
        return;
      }
      if (post && (path.equals("/v1/queries") || path.equals("/v1/exports"))) {
        if (exchange.getRequestURI().getRawQuery()!=null) throw new IllegalArgumentException();
        var bytes=body(exchange);
        if (bytes==null) return;
        try {
          var report=inbox.reports(issuer,JSON.readValue(bytes,UsageReports.Query.class),identity);
          if (path.equals("/v1/exports")) {
            var csv=ReportCsv.encode(report.run(true));
            exchange.getResponseHeaders().set("Content-Type","text/csv; charset=utf-8");
            exchange.getResponseHeaders().set("Content-Disposition","attachment; filename=usage.csv");
            exchange.getResponseHeaders().set("Cache-Control","no-store");
            exchange.sendResponseHeaders(200,csv.length);
            exchange.getResponseBody().write(csv);
          } else respond(exchange,200,report.run());
        } catch (IllegalArgumentException invalid) {
          respond(exchange,400,Map.of("error",Objects.toString(invalid.getMessage(),"Invalid report")));
        }
        return;
      }
    }
    respond(exchange,404,Map.of());
  }

  private static byte[] body(HttpExchange exchange) throws IOException {
    var encoding = exchange.getRequestHeaders().getFirst("Content-Encoding");
    if (encoding != null && !"gzip".equalsIgnoreCase(encoding)) {
      respond(exchange,415,Map.of());
      return null;
    }
    byte[] bytes = exchange.getRequestBody().readNBytes(MAX_BYTES+1);
    if (encoding != null && bytes.length <= MAX_BYTES) {
      try (var gzip = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
        bytes = gzip.readNBytes(MAX_BYTES+1);
      }
    }
    if (bytes.length > MAX_BYTES) {
      respond(exchange,413,Map.of());
      return null;
    }
    return bytes;
  }

  private void credits(HttpExchange exchange,String path,String identity) throws IOException,SQLException {
    if (!"admin".equals(identity) && !creditRole(identity)) throw new SecurityException();
    var ledger = inbox.ledger;
    var q = query(exchange.getRequestURI(),true);
    if ("GET".equals(exchange.getRequestMethod())) {
      if (path.equals("/v1/credits")) respond(exchange,200,ledger.statement(issuer,q));
      else if (path.equals("/v1/policies") && q.isEmpty())
        respond(exchange,200,Map.of("versions",ledger.policies(issuer),
            "access",identity.split("/")[0]));
      else if (path.matches("/v1/events/[a-f0-9]{64}/credits") && q.isEmpty())
        respond(exchange,200,ledger.history(issuer,path.split("/")[3]));
      else respond(exchange,404,Map.of());
      return;
    }
    if (!"POST".equals(exchange.getRequestMethod())) {
      respond(exchange,405,Map.of());
      return;
    }
    if (!path.endsWith("/simulate") && !q.isEmpty()) throw new IllegalArgumentException();
    if (path.matches("/v1/policies/[A-Za-z0-9._-]+/simulate")) {
      respond(exchange,200,ledger.simulate(issuer,path.split("/")[3],q));
      return;
    }
    boolean validate = path.equals("/v1/policies/validate");
    boolean draft = path.equals("/v1/policies") || validate;
    if (!identity.startsWith(draft ? "editor/" : "publisher/")) throw new SecurityException();
    if (path.equals("/v1/credits/reconcile")) {
      respond(exchange,200,Map.of("processed",ledger.drain(issuer)));
      return;
    }
    var data = body(exchange);
    if (data == null) return;
    try {
      if (draft) {
        var policy = JSON.readValue(data,CreditPolicy.class);
        CreditPolicy.check(policy != null,"Missing draft");
        if (validate) respond(exchange,200,policy);
        else respond(exchange,201,ledger.draft(issuer,identity,policy));
      }
      else if (path.matches("/v1/policies/[A-Za-z0-9._-]+/publish"))
        respond(exchange,200,ledger.publish(issuer,identity,path.split("/")[3],
            JSON.readValue(data,CreditLedger.Decision.class)));
      else if (path.matches("/v1/events/[a-f0-9]{64}/credits/adjust"))
        respond(exchange,200,ledger.adjust(issuer,identity,path.split("/")[3],
            JSON.readValue(data,CreditLedger.Adjustment.class)));
      else respond(exchange,404,Map.of());
    } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
      var cause = invalid.getCause();
      String message = cause instanceof IllegalArgumentException && cause.getMessage()!=null
          ? cause.getMessage() : "Invalid policy or decision format";
      respond(exchange,400,Map.of("error",message));
    } catch (IllegalArgumentException invalid) {
      respond(exchange,400,Map.of("error",invalid.getMessage()));
    }
  }

  private void authorize(String identity, Producer source, int version, int size) {
    if (version != VERSION || source == null || !key(source.epoch()) || size < 1 || size > MAX_EVENTS)
      throw new IllegalArgumentException();
    if (reportRole(identity) || creditRole(identity) || "admin".equals(identity) || !identity.equals(source.runtime()) || !issuer.equals(source.issuer()))
      throw new SecurityException();
  }

  private static Map<String,String> query(URI uri) {
    return query(uri,false);
  }

  private static Map<String,String> query(URI uri,boolean credits) {
    var permitted = credits
        ? Set.of("account","receipt","producer","epoch","commit","project","twin","hierarchy","group","from","to")
        : Set.of("by","project","twin","descendants","user","group","asset","geometry","from","to","crs","bbox");
    return query(uri,permitted);
  }

  private static Map<String,String> query(URI uri,Set<String> permitted) {
    var values = new HashMap<String,String>();
    if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) {
      for (String pair : uri.getRawQuery().split("&")) {
        var parts = pair.split("=", 2);
        if (parts.length != 2 || !permitted.contains(parts[0])
            || values.put(parts[0], URLDecoder.decode(parts[1], java.nio.charset.StandardCharsets.UTF_8)) != null)
          throw new IllegalArgumentException();
      }
    }
    if (!Set.of("true","false").contains(values.getOrDefault("descendants","false")))
      throw new IllegalArgumentException();
    return values;
  }

  private static void respond(HttpExchange e, int status, Object value) throws IOException {
    byte[] data = JSON.writeValueAsBytes(value);
    e.getResponseHeaders().set("Content-Type", "application/json");
    e.getResponseHeaders().set("Cache-Control", "no-store");
    e.sendResponseHeaders(status, data.length);
    e.getResponseBody().write(data);
  }

  static String tokenHash(String token) {
    try {
      return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
          .digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  @Override public void close() {
    server.stop(1);
    workers.shutdownNow();
    rating.shutdownNow();
    try { rating.awaitTermination(5,TimeUnit.SECONDS); }
    catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
  }

  public static void main(String[] args) throws Exception {
    var env = System.getenv();
    var registry = new Properties();
    try (var input = Files.newInputStream(Path.of(env.get("KLAB_STATS_REGISTRY")))) {
      registry.load(input);
    }
    var tokens = new HashMap<String, String>();
    registry.forEach((hash, id) -> tokens.put((String) hash, (String) id));
    String db = env.get("KLAB_STATS_JDBC");
    if (db == null || !db.startsWith("jdbc:postgresql:"))
      throw new IllegalArgumentException("Configure KLAB_STATS_JDBC for PostgreSQL");
    var inbox = new UsageInbox(() -> DriverManager.getConnection(db,
        env.get("KLAB_STATS_DB_USER"), env.get("KLAB_STATS_DB_PASSWORD")));
    var server = new StatisticsServer(Integer.parseInt(env.getOrDefault("KLAB_STATS_PORT", "8290")),
        env.get("KLAB_STATS_ISSUER"), tokens, inbox);
    Runtime.getRuntime().addShutdownHook(new Thread(server::close));
  }
}
