package org.integratedmodelling.klab.services.runtime.server.controllers;

import java.security.Principal;
import java.util.regex.Pattern;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinPublication.Content;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.TwinPublicationRecord;
import org.integratedmodelling.klab.services.runtime.server.RuntimeServer;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Publishes a bounded snapshot independently of the live twin's read and execution APIs. */
@RestController
public class RuntimeTwinPublicationController {
  private static final String MANAGE = "/runtime-twin/{id}/publication";
  private static final Pattern PUBLIC_KEY = Pattern.compile("published-[a-f0-9]{32}");

  private final RuntimeServer server;

  public RuntimeTwinPublicationController(RuntimeServer server) {
    this.server = server;
  }

  public record Settings(long revision, String key, Content content, Content draft) {}

  public record Publish(Long revision, Content content) {}

  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ResponseEntity<ProblemDetail> invalidContent() {
    return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(
        ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
            "Check the public title, text limits, map bounds, and facts."));
  }

  @GetMapping("/public/twin-publications/{key}")
  public ResponseEntity<Content> guest(@PathVariable("key") String key) {
    try {
      String content = isPublicationKey(key) ? graph().guestTwinPublication(key) : null;
      return content == null
          ? ResponseEntity.status(HttpStatus.NOT_FOUND).cacheControl(CacheControl.noStore()).build()
          : noStore(decode(content));
    } catch (RuntimeException failure) {
      Logging.INSTANCE.warn("The guest publication could not be served", Logging.safeFailure(failure));
      return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
          .cacheControl(CacheControl.noStore()).build();
    }
  }

  static boolean isPublicationKey(String key) {
    return key != null && PUBLIC_KEY.matcher(key).matches();
  }

  @GetMapping(MANAGE)
  @Secured(Role.USER)
  public ResponseEntity<Settings> settings(@PathVariable("id") String id, Principal principal) {
    return noStore(settings(owned(TwinWebId.decode(id), RuntimeDashboardController.requester(principal))));
  }

  @PostMapping(MANAGE + "/preview")
  @Secured(Role.USER)
  public ResponseEntity<Content> preview(
      @PathVariable("id") String id, @RequestBody Content content, Principal principal) {
    owned(TwinWebId.decode(id), RuntimeDashboardController.requester(principal));
    return noStore(content);
  }

  @PutMapping(MANAGE)
  @Secured(Role.USER)
  public ResponseEntity<Settings> publish(
      @PathVariable("id") String id, @RequestBody Publish publication, Principal principal) {
    if (publication.content() == null) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Public content is required.");
    }
    if (publication.revision() == null || publication.revision() < 0) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The publication revision is required.");
    }
    return change(id, publication.revision(), Utils.Json.asString(publication.content()), principal);
  }

  @DeleteMapping(MANAGE)
  @Secured(Role.USER)
  public ResponseEntity<Settings> revoke(
      @PathVariable("id") String id, @RequestParam("revision") long revision, Principal principal) {
    return change(id, revision, null, principal);
  }

  private ResponseEntity<Settings> change(String id, long revision, String content, Principal principal) {
    var owner = RuntimeDashboardController.requester(principal);
    String twin = TwinWebId.decode(id);
    owned(twin, owner);
    var updated = graph().updateTwinPublication(twin, owner, revision, content);
    if (updated == null) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "The publication changed. Reload its settings.");
    }
    return noStore(settings(updated));
  }

  private TwinPublicationRecord owned(String id, ServiceUserScope owner) {
    var record = graph().ownedTwinPublication(id, owner);
    if (record == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    return record;
  }

  private KnowledgeGraphNeo4j graph() {
    var graph = server.klabService().getMainKnowledgeGraph();
    if (graph == null || !graph.isOnline()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
    return graph;
  }

  private static Settings settings(TwinPublicationRecord record) {
    return new Settings(record.revision(), record.key(), decode(record.content()), decode(record.draft()));
  }

  private static Content decode(String content) {
    return content == null ? null : Utils.Json.parseObject(content, Content.class);
  }

  private static <T> ResponseEntity<T> noStore(T payload) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(payload);
  }
}
