package org.integratedmodelling.resources.server.controllers;

import java.security.Principal;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.lang.kim.KlabDocument;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.resources.CommentThread;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;
import org.integratedmodelling.resources.server.ResourcesServer;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Secured(Role.USER)
@RequestMapping(ServicesAPI.API_BASE + "/workspaces/comments")
public class ProjectDiscussionController {
  private final ResourcesServer server;

  public ProjectDiscussionController(ResourcesServer server) {
    this.server = server;
  }

  public record Access(boolean canComment, boolean canViewComments, boolean canStartWorkflow,
                       List<String> workflows) {}
  public record Entry(CommentThread thread, boolean canResolve) {}
  public record Post(String text, CommentThread.Anchor anchor) {}
  public record Reply(String text) {}

  private record Target(ResourcesProvider service, UserScope scope, String project, KlabDocument<?> source,
                        WorkspacesController.DocumentItem document, ResourcesProvider.DiscussionAccess rights) {
    boolean contains(CommentThread thread) {
      if (document == null) return thread.documentUrn() == null;
      if (thread.document() != null) return document.id().equals(thread.document());
      return document.urn().equals(thread.documentUrn()) || Objects.equals(document.path(), thread.path())
          || thread.documentUrn() != null && thread.documentUrn().startsWith(document.urn() + ":");
    }

    boolean canResolve(CommentThread thread) {
      return rights.canModerate() || actor().equals(thread.original().author());
    }

    String actor() { return scope.getUser().getUsername(); }

    List<CommentThread> threads() {
      return ProjectDiscussionController.threads(service, project).stream().filter(this::contains).toList();
    }
  }

  static List<CommentThread> threads(ResourcesProvider service, String project) {
    var byId = new LinkedHashMap<String, CommentThread>();
    for (var legacy : ProjectReviewController.legacyComments(service.getWorkspaceManager(), project))
      byId.put(legacy.id(), legacy);
    for (var thread : service.commentThreads(project)) byId.put(thread.id(), thread);
    return List.copyOf(byId.values());
  }

  @GetMapping("/access")
  public Access access(@RequestParam String workspace, @RequestParam String project,
      @RequestParam(required = false) String document, Principal principal) {
    var target = target(workspace, project, document, principal);
    var rights = target.rights();
    boolean view = rights.canComment() || rights.canModerate() || target.threads().stream().anyMatch(target::canResolve);
    return new Access(rights.canComment(), view, rights.canStartWorkflow(), rights.workflows());
  }

  @GetMapping
  public List<Entry> list(@RequestParam String workspace, @RequestParam String project,
      @RequestParam(required = false) String document, @RequestParam(defaultValue = "false") boolean includeResolved,
      Principal principal) {
    var target = target(workspace, project, document, principal);
    var threads = target.threads();
    if (!target.rights().canComment() && !target.rights().canModerate()
        && threads.stream().noneMatch(target::canResolve)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    return threads.stream().filter(thread -> includeResolved || thread.resolution() == null)
        .sorted(Comparator.comparing((CommentThread thread) -> thread.original().timestamp()).thenComparing(CommentThread::id))
        .map(thread -> new Entry(thread, target.canResolve(thread))).toList();
  }

  @PostMapping
  public Entry post(@RequestParam String workspace, @RequestParam String project,
      @RequestParam(required = false) String document, @RequestBody Post post, Principal principal) {
    var target = target(workspace, project, document, principal);
    if (!target.rights().canComment()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    var item = target.document();
    var anchor = post.anchor();
    if (anchor != null) {
      if (target.source() == null || !WorkspacesController.revision(target.source()).equals(anchor.revision()))
        throw new ResponseStatusException(HttpStatus.CONFLICT, "Reload the source before attaching a comment.");
      var length = Objects.requireNonNullElse(target.source().getSourceCode(), "").length();
      if (anchor.start() < 0 || anchor.end() < anchor.start() || anchor.end() > length)
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The comment selection is outside the source.");
    }
    var message = message(target, post.text());
    var thread = new CommentThread(message.id(), project, document, item == null ? null : item.urn(),
        item == null ? null : item.path(), anchor, message, List.of(), null, 0);
    save(target, thread, -1);
    return new Entry(thread, true);
  }

  @PostMapping("/{id}/replies")
  public Entry reply(@RequestParam String workspace, @RequestParam String project,
      @RequestParam(required = false) String document, @PathVariable String id, @RequestBody Reply reply, Principal principal) {
    var target = target(workspace, project, document, principal);
    if (!target.rights().canComment()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    var thread = find(target, id);
    if (thread.resolution() != null) throw new ResponseStatusException(HttpStatus.CONFLICT, "The thread has been resolved.");
    var updated = thread.reply(message(target, reply.text()));
    save(target, updated, thread.version());
    return new Entry(updated, target.canResolve(updated));
  }

  @PostMapping("/{id}/resolve")
  public Entry resolve(@RequestParam String workspace, @RequestParam String project,
      @RequestParam(required = false) String document, @PathVariable String id, Principal principal) {
    var target = target(workspace, project, document, principal);
    var thread = find(target, id);
    if (!target.canResolve(thread)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    if (thread.resolution() == null) {
      var updated = thread.resolve(new CommentThread.Resolution(target.actor(), Instant.now().toString()));
      save(target, updated, thread.version());
      thread = updated;
    }
    return new Entry(thread, true);
  }

  private static CommentThread find(Target target, String id) {
    return target.threads().stream().filter(thread -> id.equals(thread.id())).findFirst()
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
  }

  private static void save(Target target, CommentThread thread, long expectedVersion) {
    if (!target.service().putCommentThread(thread, expectedVersion))
      throw new ResponseStatusException(HttpStatus.CONFLICT, "The thread changed. Reload and retry.");
  }

  private static CommentThread.Message message(Target target, String text) {
    if (text == null || text.isBlank() || text.length() > 16000)
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a comment of up to 16,000 characters.");
    return new CommentThread.Message(UUID.randomUUID().toString(), target.actor(), Instant.now().toString(), text.strip());
  }

  private Target target(String workspace, String project, String document, Principal principal) {
    if (!(principal instanceof EngineAuthorization authorization) || !(authorization.getScope() instanceof UserScope scope)
        || scope.getUser() == null || !scope.getUser().isAuthenticated() || scope.getUser().isAnonymous()
        || scope.getUser().getUsername() == null || scope.getUser().getUsername().isBlank())
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    var service = server.klabService();
    var visible = service.retrieveWorkspace(workspace, scope);
    var host = visible == null ? null : visible.getProjects().stream()
        .filter(candidate -> project.equals(candidate.getUrn())).findFirst().orElse(null);
    if (host == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    var source = document == null ? null : WorkspacesController.document(host, document);
    return new Target(service, scope, project, source, source == null ? null : WorkspacesController.item(source),
        service.discussionAccess(project, source, scope));
  }
}
