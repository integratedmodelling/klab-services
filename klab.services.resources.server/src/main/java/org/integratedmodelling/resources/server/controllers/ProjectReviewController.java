package org.integratedmodelling.resources.server.controllers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.security.Principal;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.exceptions.KlabIOException;
import org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial;
import org.integratedmodelling.klab.api.knowledge.organization.Project;
import org.integratedmodelling.klab.api.lang.kim.KlabDocument;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.resources.CommentThread;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.resources.storage.ReviewSubmission;
import org.integratedmodelling.klab.services.resources.storage.WorkspaceManager;
import org.integratedmodelling.resources.server.ResourcesServer;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Lightweight project review index. File contents remain available through additional material. */
@RestController
@Secured(Role.USER)
@RequestMapping(ServicesAPI.API_BASE + "/project-review")
public class ProjectReviewController {
  private static final ObjectMapper JSON = new ObjectMapper();
  private final ResourcesServer server;

  public ProjectReviewController(ResourcesServer server) { this.server = server; }

  public record Bundle(String path, String sha256, JsonNode manifest) {}
  public record Material(String path, long size) {}
  public record Catalogue(boolean canComment, boolean canPropose, boolean canUpload,
                          List<Bundle> bundles, List<Material> material, List<String> unreadable) {}

  @GetMapping
  public Catalogue catalogue(@RequestParam String workspace, @RequestParam String project, Principal principal) {
    var scope = readable(workspace, project, principal);
    var service = server.klabService();
    var manager = service.getWorkspaceManager();
    var stage = manager.projectReviewStaging(project, scope);
    boolean write = stage.material() && (service.canProjectOperation(project, CRUDOperation.CREATE, scope)
        || service.canProjectOperation(project, CRUDOperation.UPDATE, scope));
    boolean propose = stage.material() && (write || service.canProjectOperation(project, CRUDOperation.UPDATE_METADATA, scope));
    var bundles = new ArrayList<Bundle>();
    var materials = new ArrayList<Material>();
    var unreadable = new ArrayList<String>();
    for (String section : List.of("comments", "proposals", "bootstrap", "evidence")) {
      collect(manager, project, "review/" + section + "/", 0, materials, bundles, unreadable,
          section.equals("comments") || section.equals("proposals"));
    }
    var root = read(manager, project, "review/");
    if (root != null) root.getEntries().stream()
        .filter(entry -> !entry.isDirectory() && entry.getPath().equals("review/decisions.jsonl"))
        .forEach(entry -> materials.add(new Material(entry.getPath(), entry.getSize())));
    bundles.sort(Comparator.comparing((Bundle item) -> item.manifest().path("created_at").asText())
        .thenComparing(Bundle::path).reversed());
    return new Catalogue(service.discussionAccess(project, null, scope).canComment() && stage.comments(),
        propose, write, bundles, materials, unreadable);
  }

  record CommentCounts(int project, Map<String, Integer> paths, Map<String, Integer> urns,
                       Map<String, Map<String, Integer>> statements) {
    int document(String path, String urn) {
      return paths.getOrDefault(path, 0) + urns.getOrDefault(urn, 0);
    }

    int statement(String documentId, String statementUrn) {
      return statements.getOrDefault(documentId, Map.of()).getOrDefault(statementUrn, 0);
    }
  }

  /** Count comments in the review material of a project already authorized for reading. */
  static CommentCounts commentCounts(List<CommentThread> threads, Project project) {
    int projectCount = 0;
    var paths = new HashMap<String, Integer>();
    var urns = new HashMap<String, Integer>();
    var documents = new HashMap<String, KlabDocument<?>>();
    if (threads.stream().anyMatch(thread -> thread.resolution() == null && thread.statementUrn() != null))
      for (var document : project.allDocuments()) documents.put(WorkspacesController.id(document), document);
    var indexes = new HashMap<String, CommentStatements>();
    var counts = new HashMap<String, Map<String, Integer>>();
    for (var thread : threads) {
      if (thread.resolution() != null) continue;
      if (thread.statementUrn() != null) {
        var document = documents.get(thread.document());
        if (document == null) continue;
        var index = indexes.computeIfAbsent(thread.document(), ignored -> new CommentStatements(document));
        if (index.find(thread.statementUrn()) == null) continue;
        counts.computeIfAbsent(thread.document(), ignored -> new HashMap<>())
            .merge(thread.statementUrn(), 1, Integer::sum);
      }
      if (thread.documentUrn() == null) projectCount++;
      else if (thread.path() != null) paths.merge(thread.path(), 1, Integer::sum);
      else urns.merge(thread.documentUrn(), 1, Integer::sum);
    }
    return new CommentCounts(projectCount, paths, urns, counts);
  }

  static List<CommentThread> legacyComments(WorkspaceManager manager, String project) {
    var bundles = new ArrayList<Bundle>();
    try {
      collect(manager, project, "review/comments/", 0, new ArrayList<>(), bundles, new ArrayList<>(), true);
    } catch (IllegalArgumentException | KlabIOException unavailable) {
      // Projects without readable service-owned material can still appear in the tree.
    }
    var result = new ArrayList<CommentThread>();
    for (var bundle : bundles) {
      try {
        var file = read(manager, project, bundle.path().substring(0, bundle.path().lastIndexOf('/') + 1) + "comments.json");
        if (file == null) continue;
        var comments = JSON.readTree(file.getContent());
        if (comments == null || !comments.isArray() || comments.isEmpty()) continue;
        var manifest = bundle.manifest();
        var target = manifest.path("target");
        boolean projectComment = "project".equals(target.path("kind").asText());
        var base = manifest.path("base");
        var anchorNode = manifest.path("anchor");
        var anchor = anchorNode.path("start").isInt() && anchorNode.path("end").isInt()
            && base.path("revision").isTextual() ? new CommentThread.Anchor(base.path("revision").asText(),
                anchorNode.path("start").asInt(), anchorNode.path("end").asInt()) : null;
        var author = manifest.path("contributor").asText();
        var date = manifest.path("created_at").asText();
        for (int i = 0; i < comments.size(); i++) {
          var item = comments.get(i);
          var id = UUID.nameUUIDFromBytes((project + "/" + bundle.path() + "/" + i).getBytes(StandardCharsets.UTF_8)).toString();
          var message = new CommentThread.Message(id, author, date, item.path("comment").asText());
          var resolved = "resolved".equals(item.path("status").asText()) ? new CommentThread.Resolution(author, date) : null;
          result.add(new CommentThread(id, project, null, projectComment ? null : target.path("urn").asText(),
              base.path("path").asText(null), anchor, message, List.of(), resolved, 0));
        }
      } catch (IOException | RuntimeException failure) {
        // An unreadable comment payload does not prevent navigation.
      }
    }
    return result;
  }

  private static void collect(WorkspaceManager manager, String project, String path, int depth, List<Material> materials,
      List<Bundle> bundles, List<String> unreadable, boolean manifests) {
    if (depth > 8 || manifests && depth > 2) return;
    var directory = read(manager, project, path);
    if (directory == null) return;
    for (var entry : directory.getEntries()) {
      if (entry.isDirectory()) {
        collect(manager, project, entry.getPath() + "/", depth + 1, materials, bundles, unreadable, manifests);
      } else if (!manifests) {
        materials.add(new Material(entry.getPath(), entry.getSize()));
      } else if (depth == 2 && entry.getPath().endsWith("/manifest.json")) {
        try {
          if (entry.getSize() > 128 * 1024) throw new IOException("Manifest is too large");
          var file = read(manager, project, entry.getPath());
          if (file == null) continue;
          byte[] bytes = file.getContent();
          var manifest = JSON.readTree(bytes);
          if (manifest == null || !project.equals(manifest.path("target").path("project").asText())
              || !manifest.path("target").path("urn").isTextual() || !manifest.path("target").path("kind").isTextual()
              || !manifest.path("id").isTextual() || !manifest.path("contributor").isTextual()
              || !manifest.path("files").isObject() || !manifest.path("base").isObject()
              || !(entry.getPath().startsWith("review/" + manifest.path("kind").asText() + "s/")))
            throw new IOException("Invalid review manifest");
          bundles.add(new Bundle(entry.getPath(), ReviewSubmission.hash(bytes), manifest));
        } catch (IOException | RuntimeException failure) {
          unreadable.add(entry.getPath());
        }
      }
    }
  }

  private static ProjectMaterial read(WorkspaceManager manager, String project, String path) {
    return manager.readMaterial(ProjectMaterial.coordinates(project + "/" + path));
  }

  @PostMapping("/evidence")
  public ReviewSubmission.Receipt evidence(@RequestParam String workspace,
      @RequestBody ReviewSubmission.Evidence request, Principal principal) {
    if (request.target() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Evidence target required");
    var scope = readable(workspace, request.target().project(), principal);
    try {
      return server.klabService().getWorkspaceManager().submitReviewEvidence(request, scope);
    } catch (org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException forbidden) {
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, forbidden.getMessage(), forbidden);
    } catch (IllegalArgumentException invalid) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.getMessage(), invalid);
    }
  }

  private UserScope readable(String workspace, String project, Principal principal) {
    if (!(principal instanceof EngineAuthorization authorization)
        || !(authorization.getScope() instanceof UserScope scope)
        || scope.getUser() == null || scope.getUser().isAnonymous())
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    if (!server.klabService().canReadWorkspaceProject(workspace, project, scope))
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project not found");
    return scope;
  }
}
