package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.zip.GZIPOutputStream;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment;
import org.neo4j.driver.Driver;

/** One sender per driver owner. No service discovery or network I/O on the commit path. */
final class RuntimeStatistics implements AutoCloseable {
  private static final System.Logger LOG = System.getLogger(RuntimeStatistics.class.getName());
  final UsageOutbox outbox;
  final IncidentJournal incidents;
  private final URI endpoint;
  private final String token;
  private final String base;
  private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
  private final ScheduledExecutorService worker =
      Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("statistics-delivery").factory());
  private int failures;
  private long nextReview;
  private long nextReceiptReview;

  RuntimeStatistics(Driver driver, String runtime, String runtimeUrl, Path directory,
                    Map<String,String> env) throws IOException {
    endpoint = URI.create(env.get("KLAB_STATS_URL"));
    token = env.get("KLAB_STATS_TOKEN");
    base = runtimeUrl.replaceFirst("/+$", "");
    if (endpoint.getHost() == null || endpoint.getUserInfo() != null || endpoint.getQuery() != null
        || endpoint.getFragment() != null || !List.of("", "/").contains(endpoint.getPath())
        || !("https".equals(endpoint.getScheme()) || ("http".equals(endpoint.getScheme())
            && "127.0.0.1".equals(endpoint.getHost())))
        || token == null || token.isBlank() || !url(base + "/dt/check"))
      throw new IllegalArgumentException("Invalid Statistics configuration");
    outbox = new UsageOutbox(driver, env.get("KLAB_STATS_ISSUER"), runtime);
    incidents = new IncidentJournal(directory.resolve(outbox.producer.epoch()),
        env.getOrDefault("KLAB_STATS_BUILD", RuntimeStatistics.class.getPackage().getImplementationVersion()));
  }

  Twin twin(String id, TwinDeployment.Source source) {
    return new Twin(base + "/dt/" + id, source == null ? null : source.project(),
        source == null ? null : source.revision(), source == null ? null : source.templateId(),
        source == null || source.parentId() == null ? null : base + "/dt/" + source.parentId());
  }

  Authority authority(ContextScope scope, Twin twin) {
    var user = scope.getUser();
    if (user == null) return new Authority(Principal.UNKNOWN,null,null,null,false);
    // getId() can hold the bearer token. Use the verified request issuer and effective memberships.
    var service = scope instanceof org.integratedmodelling.klab.services.scopes.ServiceContextScope local
        ? local : null;
    String issuer = service == null ? user.getServerURL() : service.authenticatedIssuer();
    String username = user.getUsername();
    Principal principal = user.isAnonymous() ? Principal.ANONYMOUS
        : username == null || username.isBlank() ? Principal.UNKNOWN
        : "guest".equalsIgnoreCase(username) ? Principal.GUEST : Principal.USER;
    String account = switch (principal) {
      case ANONYMOUS -> "anonymous:" + digest(outbox.producer.epoch(),twin.url());
      case GUEST -> "guest:" + digest(outbox.producer.epoch(),twin.url(),username);
      case USER -> "user:" + digest(outbox.producer.issuer(),issuer,username);
      case UNKNOWN -> null;
    };
    List<String> groups = null;
    try {
      var membership = service == null ? user.getGroups() : service.authenticatedGroups();
      if (membership != null) {
        var effective = new java.util.TreeSet<String>();
        for (var group : membership) {
          String id = group.getId();
          if (id == null || id.isBlank()) id = group.getName();
          if (id == null || id.isBlank() || id.length() > 256 || id.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid group identifier");
          effective.add(id);
        }
        groups = List.copyOf(effective);
      }
    } catch (RuntimeException unavailable) { /* absent and empty are distinct */ }
    return new Authority(principal,account,groups,account,false);
  }

  void start() { worker.execute(this::tick); }

  private void tick() {
    boolean ok = true;
    try {
      sendIncidents();
    } catch (Exception failure) {
      ok = false;
    }
    try {
      sendReceipts("pending");
      if (System.currentTimeMillis() >= nextReceiptReview) {
        if (sendReceipts("retained") < MAX_EVENTS)
          nextReceiptReview = System.currentTimeMillis() + 60000;
      }
    } catch (Exception failure) {
      ok = false;
    }
    failures = ok ? 0 : Math.min(failures + 1, 6);
    if (failures == 1)
      LOG.log(System.Logger.Level.WARNING, "Statistics delivery unavailable. Retrying locally retained records.");
    if (!worker.isShutdown())
      worker.schedule(this::tick, failures == 0 ? 1000
          : ThreadLocalRandom.current().nextLong(1000, 1000L << failures), TimeUnit.MILLISECONDS);
  }

  int sendReceipts(String state) throws Exception {
    var lease = outbox.claim(state, System.currentTimeMillis());
    if (lease.events().isEmpty()) return 0;
    try {
      var answers = exchange(lease.events(), state.equals("retained"));
      outbox.finish(lease, answers, System.currentTimeMillis());
      return answers.size();
    } catch (Exception unavailable) {
      outbox.finish(lease, java.util.Collections.nCopies(lease.events().size(), Status.RETRY),
          System.currentTimeMillis());
      throw unavailable;
    }
  }

  void sendIncidents() throws Exception {
    var events = incidents.read("pending");
    if (!events.isEmpty()) incidents.finish("pending", events, exchange(events, false));
    if (System.currentTimeMillis() >= nextReview) {
      incidents.review(batch -> incidents.finish("retained", batch, exchange(batch, true)));
      nextReview = System.currentTimeMillis() + Duration.ofHours(1).toMillis();
    }
  }

  List<Status> exchange(List<Event> events, boolean reconcile) throws Exception {
    var source = outbox.producer;
    var items = events.stream().map(e -> e.item(source)).toList();
    byte[] body = UsageOutbox.JSON.writeValueAsBytes(reconcile
        ? new Manifest(VERSION,source,items) : new Batch(VERSION,source,events));
    if (body.length > MAX_BYTES) {
      if (events.size() == 1) return List.of(Status.INVALID);
      int mid = events.size() / 2;
      var split = new ArrayList<>(exchange(events.subList(0,mid), reconcile));
      split.addAll(exchange(events.subList(mid,events.size()), reconcile));
      return split;
    }
    var compressed = new ByteArrayOutputStream();
    try (var gzip = new GZIPOutputStream(compressed)) { gzip.write(body); }
    var request = HttpRequest.newBuilder(endpoint.resolve(reconcile ? RECONCILE : BATCHES))
        .timeout(Duration.ofSeconds(10)).header("Authorization","Bearer " + token)
        .header("Content-Type","application/json").header("Content-Encoding","gzip")
        .POST(HttpRequest.BodyPublishers.ofByteArray(compressed.toByteArray())).build();
    var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
    if (response.statusCode() != 200) throw new IOException("Statistics batch unavailable");
    var reply = UsageOutbox.JSON.readValue(response.body(), Reply.class);
    if (reply.version() != VERSION || !source.equals(reply.source()) || reply.results().size() != items.size())
      throw new IOException("Invalid Statistics acknowledgement");
    var answers = new ArrayList<Status>();
    for (int i = 0; i < items.size(); i++) {
      var ack = reply.results().get(i);
      if (ack.status() == Status.INVALID && ack.item() == null) {
        answers.add(Status.INVALID);
        LOG.log(System.Logger.Level.ERROR, "Invalid Statistics record. Inspect local quarantine.");
        continue;
      }
      if (!items.get(i).equals(ack.item()) || ack.status() == null
          || (reconcile && ack.status() == Status.ACCEPTED))
        throw new IOException("Mismatched Statistics acknowledgement");
      if (ack.status() == Status.CONFLICT || ack.status() == Status.INVALID)
        LOG.log(System.Logger.Level.ERROR, "Statistics delivery conflict. Inspect local quarantine.");
      if (ack.status() == Status.RETRY)
        LOG.log(System.Logger.Level.WARNING, "Statistics storage unavailable. Record retained locally.");
      answers.add(ack.status());
    }
    return answers;
  }

  @Override public void close() {
    worker.shutdownNow();
    try { worker.awaitTermination(5, TimeUnit.SECONDS); }
    catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
    client.shutdownNow();
  }
}
