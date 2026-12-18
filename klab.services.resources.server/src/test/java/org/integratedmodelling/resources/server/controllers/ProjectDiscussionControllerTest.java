package org.integratedmodelling.resources.server.controllers;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.organization.impl.ProjectImpl;
import org.integratedmodelling.klab.api.knowledge.organization.impl.WorkspaceImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimOntologyImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimConceptStatementImpl;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.resources.CommentThread;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;
import org.integratedmodelling.klab.services.resources.storage.WorkspaceManager;
import org.integratedmodelling.resources.server.ResourcesServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ProjectDiscussionControllerTest {
  private static final String COMMENTS = "/api/v1/workspaces/comments";
  private final ResourcesProvider resources = mock(ResourcesProvider.class);
  private final UserScope scope = mock(UserScope.class);
  private final UserIdentity actor = mock(UserIdentity.class);
  private final EngineAuthorization principal = mock(EngineAuthorization.class);
  private final KimOntologyImpl document = new KimOntologyImpl();
  private final List<CommentThread> threads = new ArrayList<>();
  private final ProjectImpl project = new ProjectImpl();
  private MockMvc mvc;

  @BeforeEach
  void setup() {
    var server = mock(ResourcesServer.class);
    when(server.klabService()).thenReturn(resources);
    when(resources.getWorkspaceManager()).thenReturn(mock(WorkspaceManager.class));
    when(principal.getScope()).thenReturn(scope);
    when(scope.getUser()).thenReturn(actor);
    when(actor.isAuthenticated()).thenReturn(true);
    when(actor.getUsername()).thenReturn("alice");
    var workspace = new WorkspaceImpl();
    workspace.setUrn("local");
    project.setUrn("demo");
    document.setUrn("habitat");
    document.setSourceCode("domain ecology;\n");
    project.getOntologies().add(document);
    workspace.setProjects(List.of(project));
    when(resources.retrieveWorkspace("local", scope)).thenReturn(workspace);
    when(resources.commentThreads("demo")).thenAnswer(call -> List.copyOf(threads));
    when(resources.putCommentThread(any(), anyLong())).thenAnswer(call -> {
      var thread = call.<CommentThread>getArgument(0);
      threads.removeIf(existing -> existing.id().equals(thread.id()));
      threads.add(thread);
      return true;
    });
    mvc = MockMvcBuilders.standaloneSetup(new ProjectDiscussionController(server)).build();
  }

  @Test
  void reportsAnActiveWorkflowWithoutExposingPrivateWorkflowIds() throws Exception {
    when(resources.discussionAccess("demo", document, scope))
        .thenReturn(new ResourcesProvider.DiscussionAccess(true, false, true, true, List.of()));
    mvc.perform(request(get(COMMENTS + "/access"))).andExpect(status().isOk())
        .andExpect(jsonPath("$.canStartWorkflow").value(true))
        .andExpect(jsonPath("$.workflowActive").value(true))
        .andExpect(jsonPath("$.workflows.length()").value(0));
  }

  @Test
  void permitsEmptyCommunityDiscussionAndRetainsResolvedReplyHistory() throws Exception {
    var access = new ResourcesProvider.DiscussionAccess(true, false, false, false, List.of());
    when(resources.discussionAccess("demo", document, scope)).thenReturn(access);
    mvc.perform(request(get(COMMENTS + "/access"))).andExpect(status().isOk())
        .andExpect(jsonPath("$.canViewComments").value(true)).andExpect(jsonPath("$.workflows.length()").value(0));
    mvc.perform(request(get(COMMENTS))).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    mvc.perform(request(post(COMMENTS)).contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"Initial comment\"}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.thread.original.author").value("alice"));
    String id = threads.getFirst().id();
    when(actor.getUsername()).thenReturn("bob");
    mvc.perform(request(post(COMMENTS + "/" + id + "/replies")).contentType(MediaType.APPLICATION_JSON)
        .content("{\"text\":\"Reply\"}")).andExpect(status().isOk())
        .andExpect(jsonPath("$.thread.replies[0].author").value("bob"));
    mvc.perform(request(post(COMMENTS + "/" + id + "/resolve"))).andExpect(status().isForbidden());
    when(actor.getUsername()).thenReturn("alice");
    mvc.perform(request(post(COMMENTS + "/" + id + "/resolve"))).andExpect(status().isOk())
        .andExpect(jsonPath("$.thread.resolution.author").value("alice"));
    mvc.perform(request(get(COMMENTS))).andExpect(jsonPath("$.length()").value(0));
    mvc.perform(request(get(COMMENTS)).param("includeResolved", "true")).andExpect(status().isOk())
        .andExpect(jsonPath("$[0].thread.replies[0].text").value("Reply"))
        .andExpect(jsonPath("$[0].thread.resolution.author").value("alice"));
    org.junit.jupiter.api.Assertions.assertEquals(0, ProjectReviewController.commentCounts(threads, project).document("src/habitat.kwv", "habitat"));
  }

  @Test
  void resolvesCursorToStatementAndKeepsIdentityAfterEdits() throws Exception {
    when(resources.discussionAccess("demo", document, scope))
        .thenReturn(new ResourcesProvider.DiscussionAccess(true, false, false, false, List.of()));
    var source = "domain ecology;\n\nconcept Soil {}\n\nconcept Water {}\n";
    document.setSourceCode(source);
    var soil = statement("Soil", source.indexOf("concept Soil"), "concept Soil {}".length());
    var water = statement("Water", source.indexOf("concept Water"), "concept Water {}".length());
    document.setStatements(List.of(soil, water));

    mvc.perform(postAt(3)).andExpect(status().isOk()).andExpect(jsonPath("$.thread.statementUrn").isEmpty());
    mvc.perform(postAt(soil.getOffsetInDocument() + 3)).andExpect(status().isOk())
        .andExpect(jsonPath("$.thread.statementUrn").value("habitat:Soil"));
    mvc.perform(postAt(soil.getOffsetInDocument() + soil.getLength())).andExpect(status().isOk())
        .andExpect(jsonPath("$.thread.statementUrn").value("habitat:Water"));
    mvc.perform(postAt(source.length())).andExpect(status().isOk()).andExpect(jsonPath("$.thread.statementUrn").isEmpty());

    var moved = "domain ecology;\n\n\nconcept Water {}\n";
    document.setSourceCode(moved);
    water.setOffsetInDocument(moved.indexOf("concept Water"));
    document.setStatements(List.of(water));

    mvc.perform(request(get(COMMENTS))).andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(3))
        .andExpect(jsonPath("$[?(@.thread.statementUrn == 'habitat:Water')].statement.start")
            .value(org.hamcrest.Matchers.contains(water.getOffsetInDocument())));
    mvc.perform(request(get(COMMENTS)).param("includeOrphaned", "true")).andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(4))
        .andExpect(jsonPath("$[?(@.thread.statementUrn == 'habitat:Soil')].orphaned")
            .value(org.hamcrest.Matchers.contains(true)));

    var counts = ProjectReviewController.commentCounts(threads, project);
    org.junit.jupiter.api.Assertions.assertEquals(3, counts.document(WorkspacesController.item(document).path(), "habitat"));
    org.junit.jupiter.api.Assertions.assertEquals(1, counts.statement("ONTOLOGY:habitat", "habitat:Water"));
    org.junit.jupiter.api.Assertions.assertEquals(0, counts.statement("ONTOLOGY:habitat", "habitat:Soil"));
  }

  private MockHttpServletRequestBuilder postAt(int offset) {
    return request(post(COMMENTS)).contentType(MediaType.APPLICATION_JSON)
        .content("""
            {"text":"Comment","cursor":{"revision":"%s","offset":%d}}
            """.formatted(WorkspacesController.revision(document), offset));
  }

  private static KimConceptStatementImpl statement(String name, int offset, int length) {
    var statement = new KimConceptStatementImpl();
    statement.setUrn(name);
    statement.setOffsetInDocument(offset);
    statement.setLength(length);
    return statement;
  }

  @Test
  void rejectsPostedCommentsWhenClosedAndNeverOpensUnreadableProjects() throws Exception {
    when(resources.discussionAccess("demo", document, scope))
        .thenReturn(new ResourcesProvider.DiscussionAccess(false, false, false, false, List.of()));
    mvc.perform(request(get(COMMENTS + "/access"))).andExpect(status().isOk())
        .andExpect(jsonPath("$.canViewComments").value(false));
    mvc.perform(request(post(COMMENTS)).contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"Denied\"}"))
        .andExpect(status().isForbidden());
    mvc.perform(get(COMMENTS + "/access").param("workspace", "private").param("project", "demo")
        .principal(principal)).andExpect(status().isNotFound());
    verify(resources, never()).putCommentThread(any(), anyLong());
  }

  private MockHttpServletRequestBuilder request(MockHttpServletRequestBuilder builder) {
    return builder.param("workspace", "local").param("project", "demo").param("document", "ONTOLOGY:habitat")
        .principal(principal);
  }
}
