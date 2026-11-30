package org.integratedmodelling.klab.services.runtime.server.controllers;

import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.identities.Federation;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.DashboardTwin;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.TwinParticipation;
import org.integratedmodelling.klab.services.runtime.server.RuntimeServer;
import org.integratedmodelling.klab.services.scopes.ScopeManager;
import org.integratedmodelling.klab.services.scopes.ServiceSessionScope;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class RuntimeDashboardController {

  private static final long PRESENCE_MILLIS = TimeUnit.SECONDS.toMillis(75);

  private final RuntimeServer server;
  private final Map<Viewer, Long> viewers = new ConcurrentHashMap<>();

  private record Viewer(String twin, String username) {}

  public RuntimeDashboardController(RuntimeServer server) {
    this.server = server;
  }

  public record Twin(
      String id, String name, Persistence persistence, Long contributors, Long active, Long idleTimeMs) {}

  public record Session(String id, String name, boolean canCreateTwin, List<Twin> twins) {
    Session(String id, String name, boolean canCreateTwin) {
      this(id, name, canCreateTwin, new ArrayList<>());
    }
  }

  public record Workspace(boolean canCreateSession, List<Session> sessions) {}

  public record NewSession(String name) {}

  public record NewTwin(
      String name, String description, Persistence persistence, String access,
      String gridUrn, Map<String, Object> gridDefinition) {}

  public record TwinPage(String id, String name, String description, Persistence persistence) {}

  public record TwinMetrics(Long idleTimeMs, Long contributors, Long active) {}

  @PostMapping("/runtime-dashboard/twin-metrics")
  @Secured(Role.USER)
  public Map<String, TwinMetrics> twinMetrics(@RequestBody List<String> ids, Principal principal) {
    return twinMetricsFor(ids, requester(principal));
  }

  @PostMapping("/public/runtime-dashboard/twin-metrics")
  public Map<String, TwinMetrics> publicTwinMetrics(@RequestBody List<String> ids) {
    return twinMetricsFor(ids, null);
  }

  private Map<String, TwinMetrics> twinMetricsFor(List<String> ids, ServiceUserScope user) {
    var graph = server.klabService().getMainKnowledgeGraph();
    if (graph == null || !graph.isOnline()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
    var idleTimes = graph.getDashboardIdleTimes(ids, user);
    if (idleTimes.isEmpty()) return Map.of();
    var counts = graph.getTwinParticipation(List.copyOf(idleTimes.keySet()), user);
    var viewersByTwin = activeViewers();
    var metrics = new LinkedHashMap<String, TwinMetrics>();
    idleTimes.forEach((id, idleTime) ->
        metrics.put(id, twinMetrics(idleTime, counts.get(id), viewersByTwin.getOrDefault(id, Set.of()))));
    return metrics;
  }

  @GetMapping("/runtime-dashboard")
  @Secured(Role.USER)
  public Workspace workspace(Principal principal) {
    return workspaceFor(requester(principal));
  }

  @GetMapping("/public/runtime-dashboard")
  public Workspace publicWorkspace() {
    return workspaceFor(null);
  }

  @PostMapping("/runtime-dashboard/idle-times")
  @Secured(Role.USER)
  public Map<String, Long> idleTimes(@RequestBody List<String> ids, Principal principal) {
    return idleTimesFor(ids, requester(principal));
  }

  @PostMapping("/public/runtime-dashboard/idle-times")
  public Map<String, Long> publicIdleTimes(@RequestBody List<String> ids) {
    return idleTimesFor(ids, null);
  }

  private Map<String, Long> idleTimesFor(List<String> ids, ServiceUserScope user) {
    var graph = server.klabService().getMainKnowledgeGraph();
    if (graph == null || !graph.isOnline()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
    return graph.getDashboardIdleTimes(ids, user);
  }

  private Workspace workspaceFor(ServiceUserScope user) {
    var runtime = server.klabService();
    var graph = runtime.getMainKnowledgeGraph();
    boolean canCreate = user != null && runtime.status().isOperational();
    var known = new LinkedHashMap<String, ServiceSessionScope>();
    var sessions = new LinkedHashMap<String, Session>();
    if (user != null) {
      for (var session : runtime.getScopeManager().getScopes(Scope.Type.SESSION, ServiceSessionScope.class)) {
        known.put(session.getId(), session);
      }
      sessions.putAll(defaults(user, known, canCreate));
      known.values().stream()
          .filter(session -> ScopeManager.allowsManagedScope(session, user))
          .sorted(Comparator.comparing(RuntimeDashboardController::sessionName).thenComparing(ServiceSessionScope::getId))
          .forEach(session -> sessions.putIfAbsent(session.getId(),
              new Session(session.getId(), sessionName(session), canCreate)));
    }

    if (graph != null && graph.isOnline()) {
      var contexts = graph.getDashboardTwins(null, user).stream()
          .filter(twin -> parentId(twin.id()) != null)
          .toList();
      var counts = graph.getTwinParticipation(
          contexts.stream().map(DashboardTwin::id).toList(), user);
      var activeViewers = activeViewers();
      var checkedParents = new HashSet<String>();
      long now = System.currentTimeMillis();
      for (var twin : contexts) {
        var id = parentId(twin.id());
        var session = sessions.computeIfAbsent(id, key -> new Session(key, "Shared twins", false));
        if (canCreate && !session.canCreateTwin() && !known.containsKey(id)
            && ownsParent(twin, user) && checkedParents.add(id)
            && runtime.getScopeManager().getScope(id, ServiceUserScope.class) == null) {
          session = new Session(id, id, true, session.twins());
          sessions.put(id, session);
        }
        var metrics = twinMetrics(
            twin.lastUpdate() == null ? null : Math.max(0, now - twin.lastUpdate()),
            counts.get(twin.id()), activeViewers.getOrDefault(twin.id(), Set.of()));
        session.twins().add(new Twin(twin.id(), twin.name(), twin.persistence(),
            metrics.contributors(), metrics.active(), metrics.idleTimeMs()));
      }
    }
    return new Workspace(canCreate, List.copyOf(sessions.values()));
  }

  private static TwinMetrics twinMetrics(
      Long idleTime, TwinParticipation participation, Set<String> viewers) {
    if (participation == null) return new TwinMetrics(idleTime, null, null);
    var users = new HashSet<>(participation.recentUsers());
    users.addAll(viewers);
    return new TwinMetrics(idleTime, participation.contributors(), (long) users.size());
  }

  @PostMapping("/runtime-dashboard/sessions")
  @Secured(Role.USER)
  public Session createSession(@RequestBody NewSession request, Principal principal) {
    var user = requester(principal);
    requireOperational();
    var name = requiredName(request.name());
    var id = "session-" + java.util.UUID.randomUUID();
    var session = newSession(user, id, name);
    server.klabService().declareSessionScope(session, user, null);
    return new Session(id, name, true);
  }

  @PostMapping("/runtime-dashboard/sessions/{id}/twins")
  @Secured(Role.USER)
  public TwinPage createTwin(
      @PathVariable("id") String id, @RequestBody NewTwin request, Principal principal) {
    var user = requester(principal);
    requireOperational();
    var name = requiredName(request.name());
    if (request.persistence() == null) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a persistence policy.");
    }
    if (request.gridDefinition() != null && optional(request.gridUrn()) != null) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose one grid definition.");
    }
    var builder = DigitalTwin.Configuration.builder()
        .name(name)
        .description(Objects.toString(request.description(), "").strip())
        .persistence(request.persistence())
        .accessRights(ResourcePrivileges.create(request.access()));
    try {
      if (request.gridDefinition() != null) builder.grid(request.gridDefinition());
      if (optional(request.gridUrn()) != null) builder.grid(request.gridUrn().strip());
    } catch (IllegalArgumentException e) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
    }
    var session = sessionForCreation(id, user);
    var context = session.forRequest(user).createContext(builder.build());
    return page(context.getConfiguration());
  }

  @GetMapping("/runtime-dashboard/twins/{id}")
  @Secured(Role.USER)
  public TwinPage twin(@PathVariable("id") String id, Principal principal) {
    return twinFor(id, requester(principal));
  }

  @PostMapping("/runtime-dashboard/twins/{id}/presence")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Secured(Role.USER)
  public void presence(@PathVariable("id") String id, Principal principal) {
    var user = requester(principal);
    twinFor(id, user);
    var now = System.currentTimeMillis();
    viewers.entrySet().removeIf(entry -> entry.getValue() <= now);
    viewers.put(new Viewer(id, user.getUser().getUsername()), now + PRESENCE_MILLIS);
  }

  private Map<String, Set<String>> activeViewers() {
    var now = System.currentTimeMillis();
    viewers.entrySet().removeIf(entry -> entry.getValue() <= now);
    var active = new LinkedHashMap<String, Set<String>>();
    viewers.keySet().forEach(viewer ->
        active.computeIfAbsent(viewer.twin(), key -> new HashSet<>()).add(viewer.username()));
    return active;
  }

  @GetMapping("/public/runtime-dashboard/twins/{id}")
  public TwinPage publicTwin(@PathVariable("id") String id) {
    return twinFor(id, null);
  }

  private TwinPage twinFor(String id, ServiceUserScope user) {
    var graph = server.klabService().getMainKnowledgeGraph();
    if (graph == null || !graph.isOnline()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
    return graph.getDashboardTwins(id, user).stream()
        .findFirst()
        .map(twin -> new TwinPage(twin.id(), twin.name(), twin.description(), twin.persistence()))
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
  }

  private ServiceSessionScope sessionForCreation(String id, ServiceUserScope user) {
    var runtime = server.klabService();
    var manager = runtime.getScopeManager();
    var managed = manager.getScope(id, ServiceUserScope.class);
    if (managed == null) {
      var defaultSession = defaults(user, Map.of(), true).get(id);
      var graph = runtime.getMainKnowledgeGraph();
      if (defaultSession != null || (graph != null && graph.isOnline()
          && graph.getDashboardTwins(null, user).stream()
              .anyMatch(twin -> id.equals(parentId(twin.id())) && ownsParent(twin, user)))) {
        managed = manager.registerScopeIfAbsent(newSession(user, id, defaultSession == null ? id : defaultSession.name()));
      }
    }
    if (managed instanceof ServiceSessionScope session && session.getType() == Scope.Type.SESSION
        && ScopeManager.allowsManagedScope(session, user)) {
      return session;
    }
    throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You cannot create twins in this session.");
  }

  private ServiceSessionScope newSession(ServiceUserScope user, String id, String name) {
    var runtime = server.klabService();
    var session = new ServiceSessionScope(user);
    session.setId(id);
    session.setName(name);
    session.setHostServiceId(runtime.serviceId());
    return session;
  }

  private static LinkedHashMap<String, Session> defaults(
      ServiceUserScope user, Map<String, ServiceSessionScope> known, boolean canCreate) {
    var ret = new LinkedHashMap<String, Session>();
    var federation = Klab.INSTANCE.getFederationData(user.getUser());
    if (federation != null
        && !Federation.LOCAL_FEDERATION_ID.equals(federation.getId())) {
      addDefault(ret, known, federation.getId().replace('.', '_'), federation.getId(), user, canCreate);
    }
    var username = user.getUser().getUsername();
    var legacy = known.get(username.replace('.', '_'));
    var personal = legacy != null && !ret.containsKey(legacy.getId())
        && ScopeManager.allowsManagedScope(legacy, user)
        ? legacy.getId()
        : "personal-" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(username.getBytes(StandardCharsets.UTF_8));
    addDefault(ret, known, personal, "Personal session", user, canCreate);
    return ret;
  }

  private static void addDefault(Map<String, Session> defaults, Map<String, ServiceSessionScope> known,
      String id, String name, ServiceUserScope user, boolean canCreate) {
    if (!known.containsKey(id) || ScopeManager.allowsManagedScope(known.get(id), user)) {
      defaults.putIfAbsent(id, new Session(id, name, canCreate));
    }
  }

  private static ServiceUserScope requester(Principal principal) {
    if (principal instanceof EngineAuthorization authorization
        && authorization.isAuthenticated()
        && authorization.getRoles().contains(Role.ROLE_USER)
        && authorization.getScope() instanceof ServiceUserScope user
        && user.getType() == Scope.Type.USER && user.getUser() != null
        && !user.getUser().isAnonymous()) {
      return user;
    }
    throw new ResponseStatusException(HttpStatus.FORBIDDEN);
  }

  private void requireOperational() {
    if (!server.klabService().status().isOperational()) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The runtime is not ready.");
    }
  }

  private static String parentId(String id) {
    int separator = id == null ? -1 : id.lastIndexOf('.');
    return separator > 0 ? id.substring(0, separator) : null;
  }

  private static String sessionName(ServiceSessionScope session) {
    return Objects.requireNonNullElse(optional(session.getName()), session.getId());
  }

  private static boolean ownsParent(DashboardTwin twin, ServiceUserScope user) {
    return twin.federationId() == null && twin.owner().equals(user.getUser().getUsername());
  }

  private static TwinPage page(DigitalTwin.Configuration config) {
    return new TwinPage(config.getId(), config.getName(), config.getDescription(), config.getPersistence());
  }

  private static String optional(String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }

  private static String requiredName(String value) {
    var name = optional(value);
    if (name == null || name.length() > 120) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a name of 1–120 characters.");
    }
    return name;
  }
}
