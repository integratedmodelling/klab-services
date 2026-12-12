package org.integratedmodelling.klab.services.runtime.server.controllers;

import java.security.Principal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.DefaultObserver;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.Resolver;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticSearchRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticSearchResponse;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment;
import org.integratedmodelling.klab.runtime.storage.StoragePreview;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.runtime.RuntimeService;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.DashboardTwin;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.TwinGraph;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.TwinGraphKind;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.TwinObserver;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.TwinTreeRow;
import org.integratedmodelling.klab.services.runtime.neo4j.TwinTimeline;
import org.integratedmodelling.klab.services.runtime.server.RuntimeServer;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.springframework.http.HttpStatus;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Web-only projections and submission for a single twin. Reads never open a runtime context. */
@RestController
public class RuntimeTwinViewController {
  private final RuntimeServer server;

  public RuntimeTwinViewController(RuntimeServer server) {
    this.server = server;
  }

  public record MapView(
      String name, List<TwinObserver> observers, String observerId, String observedGeoJson,
      boolean canObserve,
      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
      Boolean temporaryTemplate) {}

  public record ObservationRequest(String expression, Long observer, Long focus, double[] bounds) {}

  public record ObservationLayer(String name, String geoJson, boolean quality, StoragePreview.Image image,
      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
      boolean timeless) {
    public ObservationLayer(String name, String geoJson, boolean quality, StoragePreview.Image image) {
      this(name, geoJson, quality, image, false);
    }
  }

  public record ObservationDetails(String urn, String observable, String semanticType, boolean resolved,
      boolean hasValues, List<String> dimensions, List<String> perceivedDimensions, Map<String, Object> metadata,
      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
      boolean inherited) {}

  public record TwinInterface(String twinId, String urn,
      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
      Boolean templateInstance) {}

  @GetMapping(TwinDeployment.PROMOTION)
  @Secured(Role.USER)
  public ResponseEntity<TwinDeployment.Promotion> promotion(@PathVariable("id") String id, Principal principal) {
    return promotion(id, principal, false);
  }

  @PostMapping(TwinDeployment.PROMOTION)
  @Secured(Role.USER)
  public ResponseEntity<TwinDeployment.Promotion> keepTwin(@PathVariable("id") String id, Principal principal) {
    return promotion(id, principal, true);
  }

  private ResponseEntity<TwinDeployment.Promotion> promotion(String id, Principal principal, boolean apply) {
    var user = RuntimeDashboardController.requester(principal);
    var groups = ((EngineAuthorization) principal).authenticatedGroupNames();
    var result = server.klabService().projectTwinDeployments().promotion(TwinWebId.decode(id), user, groups, apply);
    if (result == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    if (apply && !result.permanent()) throw new ResponseStatusException(HttpStatus.FORBIDDEN,
        "The current template policy does not allow this owner to keep the twin.");
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
  }

  @GetMapping("/runtime-twin/{id}/interface")
  @Secured(Role.USER)
  public org.springframework.http.ResponseEntity<TwinInterface> twinInterface(
      @PathVariable("id") String key, Principal principal) {
    var user = RuntimeDashboardController.requester(principal);
    String id = TwinWebId.decode(key);
    try {
      var source = server.klabService().twinWebSource(id, user);
      var app = source == null ? null : source.webApplication();
      return org.springframework.http.ResponseEntity.ok()
          .cacheControl(org.springframework.http.CacheControl.noStore())
          .body(new TwinInterface(id, app == null ? null : app.urn(),
              source != null && source.templateId() != null ? Boolean.TRUE : null));
    } catch (org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException denied) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
  }

  @GetMapping("/public/runtime-twin/{id}")
  public MapView publicMap(@PathVariable("id") String id, @RequestParam(name = "observer", required = false) Long observer) {
    return map(TwinWebId.decode(id), observer, null);
  }

  @GetMapping("/runtime-twin/{id}")
  @Secured(Role.USER)
  public MapView userMap(@PathVariable("id") String id, @RequestParam(name = "observer", required = false) Long observer,
      Principal principal) {
    return map(TwinWebId.decode(id), observer, RuntimeDashboardController.requester(principal));
  }

  private MapView map(String id, Long observer, ServiceUserScope user) {
    var graph = graph();
    var twin = visible(graph, id, user);
    var observers = graph.getTwinObservers(id, user == null ? "" : DefaultObserver.identity(user.getUser()), user);
    var selected = observer == null
        ? observers.stream().filter(TwinObserver::requesterDefault).findFirst().orElse(
            observers.size() == 1 ? observers.getFirst() : null)
        : observers.stream().filter(candidate -> candidate.id().equals(observer.toString())).findFirst()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Observer unavailable."));
    String definition = selected == null ? null : graph.getTwinObservedGeometry(id, Long.parseLong(selected.id()), user);
    if (definition == null && (selected == null || observer == null)) definition = twin.deploymentGeometry();
    var geometry = definition == null ? null : RuntimeService.observerGeoJson(Geometry.create(definition));
    boolean owner = owns(twin, user);
    return new MapView(twin.name(), observers, selected == null ? null : selected.id(), geometry, owner,
        owner && twin.templateId() != null
            && twin.persistence() == org.integratedmodelling.klab.api.scope.Persistence.IDLE_TIMEOUT ? Boolean.TRUE : null);
  }

  @GetMapping("/runtime-twin/{id}/can-observe")
  @Secured(Role.USER)
  public boolean canObserve(@PathVariable("id") String key, Principal principal) {
    var user = RuntimeDashboardController.requester(principal);
    return owns(visible(graph(), TwinWebId.decode(key), user), user);
  }

  @GetMapping("/public/runtime-twin/{id}/observations")
  public List<TwinTreeRow> publicTree(@PathVariable("id") String id,
      @RequestParam(name = "parent", required = false) Long parent,
      @RequestParam(name = "q", required = false) String query) {
    return tree(TwinWebId.decode(id), parent, query, null);
  }

  @GetMapping("/runtime-twin/{id}/observations")
  @Secured(Role.USER)
  public List<TwinTreeRow> userTree(@PathVariable("id") String id,
      @RequestParam(name = "parent", required = false) Long parent,
      @RequestParam(name = "q", required = false) String query, Principal principal) {
    return tree(TwinWebId.decode(id), parent, query, RuntimeDashboardController.requester(principal));
  }

  private List<TwinTreeRow> tree(String id, Long parent, String query, ServiceUserScope user) {
    var graph = graph();
    visible(graph, id, user);
    return query == null || query.isBlank()
        ? graph.getTwinTree(id, parent, user)
        : graph.searchTwinTree(id, query.strip(), user);
  }

  @GetMapping("/public/runtime-twin/{id}/graphs/{kind:dataflow|provenance}")
  public TwinGraph publicGraph(@PathVariable("id") String id, @PathVariable("kind") String kind) {
    return twinGraph(TwinWebId.decode(id), kind, null);
  }

  @GetMapping("/runtime-twin/{id}/graphs/{kind:dataflow|provenance}")
  @Secured(Role.USER)
  public TwinGraph userGraph(@PathVariable("id") String id, @PathVariable("kind") String kind,
      Principal principal) {
    return twinGraph(TwinWebId.decode(id), kind, RuntimeDashboardController.requester(principal));
  }

  private TwinGraph twinGraph(String id, String kind, ServiceUserScope user) {
    var graph = graph();
    visible(graph, id, user);
    return graph.getTwinGraph(id, TwinGraphKind.valueOf(kind.toUpperCase(Locale.ROOT)), user);
  }

  @GetMapping("/public/runtime-twin/{id}/timeline")
  public TwinTimeline publicTimeline(@PathVariable("id") String id) {
    return timeline(TwinWebId.decode(id), null);
  }

  @GetMapping("/runtime-twin/{id}/timeline")
  @Secured(Role.USER)
  public TwinTimeline userTimeline(@PathVariable("id") String id, Principal principal) {
    return timeline(TwinWebId.decode(id), RuntimeDashboardController.requester(principal));
  }

  private TwinTimeline timeline(String id, ServiceUserScope user) {
    var graph = graph();
    visible(graph, id, user);
    return graph.getTwinTimeline(id, user);
  }

  @GetMapping("/public/runtime-twin/{id}/timeline/{activity}/{observation}/geometry")
  public ObservationLayer publicEventGeometry(@PathVariable("id") String id,
      @PathVariable("activity") long activity, @PathVariable("observation") long observation) {
    return eventGeometry(TwinWebId.decode(id), activity, observation, null);
  }

  @GetMapping("/runtime-twin/{id}/timeline/{activity}/{observation}/geometry")
  @Secured(Role.USER)
  public ObservationLayer userEventGeometry(@PathVariable("id") String id, @PathVariable("activity") long activity,
      @PathVariable("observation") long observation, Principal principal) {
    return eventGeometry(TwinWebId.decode(id), activity, observation, RuntimeDashboardController.requester(principal));
  }

  private ObservationLayer eventGeometry(String id, long activity, long observation, ServiceUserScope user) {
    var graph = graph();
    visible(graph, id, user);
    var definition = graph.getTwinEventGeometry(id, activity, observation, user);
    if (definition == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    return new ObservationLayer("Event", RuntimeService.observerGeoJson(Geometry.create(definition)), false, null);
  }

  @GetMapping("/public/runtime-twin/{id}/observations/{observation}/geometry")
  public ObservationLayer publicObservationGeometry(@PathVariable("id") String id,
      @PathVariable("observation") long observation, @RequestParam(name="from", required=false) Long from,
      @RequestParam(name="to", required=false) Long to, @RequestParam(name="revision", required=false) String revision) {
    return observationGeometry(TwinWebId.decode(id), observation, null, from, to, revision);
  }

  @GetMapping("/public/runtime-twin/{id}/observations/{observation}/details")
  public ObservationDetails publicObservationDetails(@PathVariable("id") String id,
      @PathVariable("observation") long observation) {
    return observationDetails(TwinWebId.decode(id), observation, null);
  }

  @GetMapping("/runtime-twin/{id}/observations/{observation}/details")
  @Secured(Role.USER)
  public ObservationDetails userObservationDetails(@PathVariable("id") String id,
      @PathVariable("observation") long observation, Principal principal) {
    return observationDetails(TwinWebId.decode(id), observation, RuntimeDashboardController.requester(principal));
  }

  private ObservationDetails observationDetails(String id, long observation, ServiceUserScope user) {
    var graph = graph();
    var twin = visible(graph, id, user);
    var details = graph.getTwinObservationDetails(id, observation, user, owns(twin, user));
    if (details == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Observation unavailable.");
    return new ObservationDetails(details.urn(), details.observable(), details.semanticType(), details.resolved(),
        details.hasValues(), dimensionNames(details.geometry()), dimensionNames(details.perceivedGeometry()),
        details.metadata(), details.inherited());
  }

  private static List<String> dimensionNames(String definition) {
    return definition == null ? List.of() : Geometry.create(definition).getDimensions().stream()
        .map(dimension -> dimension.getType().name()).toList();
  }

  @GetMapping("/runtime-twin/{id}/observations/{observation}/geometry")
  @Secured(Role.USER)
  public ObservationLayer userObservationGeometry(@PathVariable("id") String id,
      @PathVariable("observation") long observation, Principal principal, @RequestParam(name="from", required=false) Long from,
      @RequestParam(name="to", required=false) Long to, @RequestParam(name="revision", required=false) String revision) {
    return observationGeometry(TwinWebId.decode(id), observation, RuntimeDashboardController.requester(principal), from, to, revision);
  }

  private ObservationLayer observationGeometry(String id, long observation, ServiceUserScope user,
      Long from, Long to, String revision) {
    if ((from == null) != (to == null) || (from != null && from > to)
        || (revision != null && (to == null || revision.length() > 2048)))
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid map period.");
    var graph = graph();
    visible(graph, id, user);
    var footprint = graph.getTwinObservationFootprint(id, observation, user);
    if (footprint == null) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Observation unavailable.");
    }
    var geometry = footprint.definition() == null ? null : Geometry.create(footprint.definition());
    if (from != null && geometry != null && geometry.dimension(Geometry.Dimension.Type.TIME) != null) {
      var time = org.integratedmodelling.common.knowledge.GeometryRepository.INSTANCE.scale(geometry).getTime();
      if (time != null && ((time.getStart() != null && time.getStart().getMilliseconds() > to)
          || (time.getEnd() != null && time.getEnd().getMilliseconds() < from)))
        return new ObservationLayer(footprint.name(), null, footprint.quality(), null);
    }
    if (!footprint.quality()) {
      return new ObservationLayer(footprint.name(), RuntimeService.observerGeoJson(geometry), false, null,
          geometry != null && geometry.dimension(Geometry.Dimension.Type.TIME) == null);
    }
    var space = geometry == null ? null : geometry.dimension(Geometry.Dimension.Type.SPACE);
    if (space == null || !space.isRegular() || space.getDimensionality() != 2)
      return new ObservationLayer(footprint.name(), null, true, null);
    var image = to == null ? server.klabService().getTwinQualityImage(id, observation, user)
        : server.klabService().getTwinQualityImage(id, observation, user, to, revision);
    return new ObservationLayer(footprint.name(), null, true, image);
  }

  @PostMapping("/runtime-twin/{id}/semanticSearch")
  @Secured(Role.USER)
  public SemanticSearchResponse semanticSearch(@PathVariable("id") String id,
      @RequestBody SemanticSearchRequest request, Principal principal) {
    var user = RuntimeDashboardController.requester(principal);
    requireOwner(visible(graph(), TwinWebId.decode(id), user), user);
    return reasoner().semanticSearch(request, user);
  }

  @PostMapping("/runtime-twin/{id}/observe")
  @Secured(Role.USER)
  public long observe(@PathVariable("id") String segment, @RequestBody ObservationRequest request, Principal principal) {
    var id = TwinWebId.decode(segment);
    var user = RuntimeDashboardController.requester(principal);
    var graph = graph();
    var twin = visible(graph, id, user);
    requireOwner(twin, user);
    if (request.expression() == null || request.expression().isBlank()) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose an observable.");
    }
    var reasoner = reasoner();
    var observable = reasoner.resolveObservable(request.expression());
    if (observable == null || observable.getUrn() == null) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The observable could not be resolved.");
    }
    var runtime = server.klabService();
    var connection = runtime.connectContext(DigitalTwin.Configuration.builder().id(id).build(), user);
    if (!(connection instanceof ServiceContextScope scope)) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Digital twin unavailable.");
    }
    scope.addService(reasoner);
    runtime.serviceScope().getServices(Resolver.class).forEach(scope::addService);
    runtime.serviceScope().getServices(ResourcesService.class).forEach(scope::addService);
    var focus = selectedObservation(scope, request.focus());
    var observer = request.observer() == null ? scope.getObserver() : selectedObservation(scope, request.observer());
    if (observer != null && (!observer.getObservable().is(SemanticType.AGENT)
        || observer.getObservable().getSemantics().isCollective())) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose an individual observer.");
    }
    var geometry = observer == null ? null : observer.geometry(Observation.GeometryRelationship.PERCEIVES);
    if (geometry == null || geometry.isEmpty() || geometry.isUniversal()) {
      geometry = focus == null ? null : focus.getGeometry();
    }
    if ((geometry == null || geometry.isEmpty() || geometry.isUniversal())
        && twin.deploymentGeometry() != null) geometry = Geometry.create(twin.deploymentGeometry());
    if (geometry == null || geometry.isEmpty() || geometry.isUniversal()) geometry = viewport(request.bounds());
    var observation = new ObservationImpl();
    observation.setObservable(observable);
    observation.setGeometry(geometry);
    var submission = runtime.submit(observation, scope.within(focus).withObserver(observer));
    return user.getJobManager().submit(
        submission.thenApply(Observation::forTransport), "Observe " + observable.getUrn(), () -> submission.cancel(true));
  }

  private static Observation selectedObservation(ServiceContextScope scope, Long id) {
    if (id == null) return null;
    var observation = scope.getObservation(id);
    if (observation == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Selection unavailable.");
    return observation;
  }

  static Geometry viewport(double[] bounds) {
    if (bounds == null || bounds.length != 4
        || !java.util.Arrays.stream(bounds).allMatch(Double::isFinite)
        || bounds[0] < -180 || bounds[2] > 180 || bounds[1] < -90 || bounds[3] > 90
        || bounds[0] >= bounds[2] || bounds[1] >= bounds[3]) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Zoom to a valid area on the map.");
    }
    return Geometry.builder().space().projection("EPSG:4326")
        .boundingBox(bounds[0], bounds[2], bounds[1], bounds[3]).size(1).build().build();
  }

  private Reasoner reasoner() {
    return server.klabService().serviceScope().getServices(Reasoner.class).stream().findFirst()
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "No Reasoner is available."));
  }

  private KnowledgeGraphNeo4j graph() {
    var graph = server.klabService().getMainKnowledgeGraph();
    if (graph == null || !graph.isOnline()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
    return graph;
  }

  private static DashboardTwin visible(KnowledgeGraphNeo4j graph, String id, ServiceUserScope user) {
    return graph.getDashboardTwins(id, user).stream().findFirst()
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
  }

  private static boolean owns(DashboardTwin twin, ServiceUserScope user) {
    return user != null && twin.owner().equals(user.getUser().getUsername());
  }

  private static void requireOwner(DashboardTwin twin, ServiceUserScope user) {
    if (!owns(twin, user)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
  }
}
