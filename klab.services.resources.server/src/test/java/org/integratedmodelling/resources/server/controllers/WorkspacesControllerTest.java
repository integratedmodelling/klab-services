package org.integratedmodelling.resources.server.controllers;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.data.RepositoryState;
import org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass;
import org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial;
import org.integratedmodelling.klab.api.knowledge.organization.impl.ProjectImpl;
import org.integratedmodelling.klab.api.knowledge.organization.Workspace;
import org.integratedmodelling.klab.api.knowledge.organization.impl.WorkspaceImpl;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.lang.kactors.impl.KActorsActionImpl;
import org.integratedmodelling.klab.api.lang.kactors.impl.KActorsBehaviorImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimConceptStatementImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimModelImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimOntologyImpl;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.impl.NotificationImpl;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;
import org.integratedmodelling.klab.services.resources.storage.WorkspaceManager;
import org.integratedmodelling.klab.services.resources.workflow.WorkflowManager.FlowReference;
import org.integratedmodelling.resources.server.ResourcesServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class WorkspacesControllerTest {
  private static final String SOURCE = "/api/v1/workspaces/source";
  private final ResourcesProvider service = mock(ResourcesProvider.class);
  private final UserScope scope = mock(UserScope.class);
  private final EngineAuthorization principal = mock(EngineAuthorization.class);
  private final WorkspaceLanguageServers languageServers = mock(WorkspaceLanguageServers.class);
  private MockMvc mvc;

  @BeforeEach
  void setup() {
    var server = mock(ResourcesServer.class);
    when(server.klabService()).thenReturn(service);
    when(principal.getScope()).thenReturn(scope);
    when(scope.getUser()).thenReturn(mock(UserIdentity.class));
    mvc = MockMvcBuilders.standaloneSetup(new WorkspacesController(server, languageServers, 900)).build();
  }

  @Test
  void publishDistinguishesGitDenialFromMissingLock(@org.junit.jupiter.api.io.TempDir java.io.File root) throws Exception {
    String origin = "https://example.org/team/project.git";
    try (var git = org.eclipse.jgit.api.Git.init().setDirectory(root).call()) {
      var config = git.getRepository().getConfig();
      config.setString("remote", "origin", "url", origin);
      config.save();
    }
    var workspace = workspace();
    var repository = new RepositoryState();
    repository.setCurrentBranch("main");
    ((ProjectImpl) workspace.getProjects().iterator().next()).setRepositoryState(repository);
    when(service.retrieveWorkspace("work", scope)).thenReturn(workspace);
    when(service.canAdministerProjectSettings(scope)).thenReturn(true);
    doReturn(List.of(org.integratedmodelling.klab.services.application.security.Role.ROLE_ADMINISTRATOR))
        .when(principal).getAuthorities();
    var manager = mock(WorkspaceManager.class);
    when(service.getWorkspaceManager()).thenReturn(manager);
    when(manager.withOwnedProjectLock(eq("project"), same(scope), any()))
        .thenThrow(new KlabResourceAccessException("Lock required"))
        .thenAnswer(call -> call.getArgument(2, Supplier.class).get());
    var storage = mock(org.integratedmodelling.klab.resources.FileProjectStorage.class);
    when(manager.repositoryStorage("project")).thenReturn(storage);
    when(storage.getRootFolder()).thenReturn(root);
    var vault = mock(org.integratedmodelling.common.authentication.CredentialVault.class);
    when(service.credentialVault()).thenReturn(vault);
    var choice = new org.integratedmodelling.common.authentication.CredentialVault.GitChoice("chosen", "Team");
    var other = new org.integratedmodelling.common.authentication.CredentialVault.GitChoice("other", "Other");
    when(vault.gitChoices(origin, scope)).thenReturn(List.of()).thenReturn(List.of(choice, other))
        .thenReturn(List.of(choice)).thenReturn(List.of(choice, other));
    when(service.manageRepository("project", RepositoryState.Operation.PUBLISH_CHANGES, scope, "chosen"))
        .thenThrow(new SecurityException("private"));
    var request = post("/api/v1/workspaces/repository").principal(principal)
        .param("workspace", "work").param("project", "project").contentType(MediaType.APPLICATION_JSON)
        .content("{\"operation\":\"PUBLISH_CHANGES\"}");
    mvc.perform(request).andExpect(status().isForbidden());
    verifyNoInteractions(vault);
    mvc.perform(request).andExpect(jsonPath("$.credentialChoices").isEmpty())
        .andExpect(jsonPath("$.credentialEndpoint").value(origin));
    mvc.perform(request).andExpect(jsonPath("$.credentialChoices[1].id").value("other"));
    mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$[0].level").value("Error"))
        .andExpect(jsonPath("$[0].message").value(org.hamcrest.Matchers.startsWith("Git access denied")));
    verify(service).manageRepository("project", RepositoryState.Operation.PUBLISH_CHANGES, scope, "chosen");
    mvc.perform(request.content("{\"operation\":\"PUBLISH_CHANGES\",\"credentialId\":\"other\"}"))
        .andExpect(status().isOk());
    verify(service).manageRepository("project", RepositoryState.Operation.PUBLISH_CHANGES, scope, "other");
  }

  @Test
  void catalogAndProjectExposeGitStateForTreeDecoration() throws Exception {
    var workspace = workspace();
    var repository = new RepositoryState();
    repository.setOverallStatus(RepositoryState.Status.CONFLICTED);
    repository.getUncommittedPaths().addAll(List.of("src/demo.kwv", "scripts/staged.kactors"));
    repository.getAddedPaths().add("scripts/staged.kactors");
    repository.getConflictingPaths().add("src/demo.kwv");
    repository.getUntrackedFolders().add("behaviors/new");
    ((ProjectImpl) workspace.getProjects().iterator().next()).setRepositoryState(repository);
    var manager = mock(WorkspaceManager.class);
    when(service.getWorkspaceManager()).thenReturn(manager);
    when(manager.projectLockStatus("project", scope))
        .thenReturn(new WorkspaceManager.ProjectLockStatus(true, false, false, null, null));
    when(service.list(Workspace.class, scope)).thenReturn(List.of(workspace));
    when(service.retrieveWorkspace("work", scope)).thenReturn(workspace);

    mvc.perform(get("/api/v1/workspaces").principal(principal)).andExpect(status().isOk())
        .andExpect(jsonPath("$[0].repositoryStatuses.project").value("CONFLICTED"));
    mvc.perform(get("/api/v1/workspaces/project").param("workspace", "work")
        .param("project", "project").principal(principal)).andExpect(status().isOk())
        .andExpect(jsonPath("$.repository.files['src/demo.kwv']").value("CONFLICTED"))
        .andExpect(jsonPath("$.repository.files['scripts/staged.kactors']").value("ADDED"))
        .andExpect(jsonPath("$.repository.untrackedFolders[0]").value("behaviors/new"));
  }

  @Test
  void previewsTheSavedTwinPlanOnlyForAVisibleProject() throws Exception {
    var visible = workspace();
    var project = (ProjectImpl) visible.getProjects().iterator().next();
    project.setUrn("example.water.basin");
    var namespace = new KimNamespaceImpl();
    namespace.setUrn("water.basin");
    namespace.setProjectName(project.getUrn());
    var definition = new org.integratedmodelling.klab.api.lang.kim.impl.KimSymbolDefinitionImpl();
    definition.setUrn("water.basin.lattice");
    definition.setDefineClass("grid");
    definition.getAnnotations().add(org.integratedmodelling.klab.api.lang.Annotation.of("init", "order", 8));
    namespace.getStatements().add(definition);
    project.getNamespaces().add(namespace);
    when(service.retrieveWorkspace("work", scope)).thenReturn(visible);
    var endpoint = "/api/v1/workspaces/project/twin-initialization";

    mvc.perform(get(endpoint).param("workspace", "work").param("project", project.getUrn()).principal(principal))
        .andExpect(status().isOk()).andExpect(jsonPath("$.rootNamespace").value("water.basin"))
        .andExpect(jsonPath("$.steps[0].urn").value("water.basin.lattice"))
        .andExpect(jsonPath("$.steps[0].kind").value("GRID"))
        .andExpect(jsonPath("$.steps[0].order").value(8));
    verify(service).retrieveWorkspace("work", scope);
    verify(service, never()).getWorkspaceManager();
    mvc.perform(get(endpoint).param("workspace", "work").param("project", "other.private").principal(principal))
        .andExpect(status().isNotFound());
  }

  @Test
  void streamsOnlyRefreshSignalsForTheAuthorizedDocument() throws Exception {
    var visible = workspace();
    var document = visible.getProjects().iterator().next().getOntologies().getFirst();
    when(service.retrieveWorkspace("work", scope)).thenReturn(visible);
    var request = get("/api/v1/workspaces/workflow-events").param("workspace", "work")
        .param("project", "project").param("document", WorkspacesController.id(document))
        .principal(principal).accept(MediaType.TEXT_EVENT_STREAM);
    mvc.perform(request).andExpect(status().isForbidden());
    verify(service, never()).subscribeWorkflowChanges(any(), any());
    when(service.canEditProject("project", scope)).thenReturn(true);
    var events = mock(org.integratedmodelling.klab.services.resources.workflow.WorkflowChanges.Subscription.class);
    when(service.subscribeWorkflowChanges(document.getUrn(), KnowledgeClass.ONTOLOGY)).thenReturn(events);
    when(events.awaitChange(anyLong(), any())).thenReturn(true).thenThrow(new InterruptedException());
    var result = mvc.perform(request).andExpect(status().isOk()).andReturn();
    verify(events, timeout(2000)).close();
    org.junit.jupiter.api.Assertions.assertEquals("data:refresh\n\ndata:refresh\n\n",
        result.getResponse().getContentAsString());
    result.getRequest().getAsyncContext().complete();
  }

  @Test
  void startsAWorkflowOnlyForTheAuthorizedWorkspaceDocument() throws Exception {
    var visible = workspace();
    var ontology = visible.getProjects().iterator().next().getOntologies().getFirst();
    var endpoint = "/api/v1/workspaces/workflows";
    var request = """
        {"workflow":"workflow:ontology-review-pilot","stage":"bootstrap","title":"Habitat review"}
        """;
    when(service.retrieveWorkspace("work", scope)).thenReturn(visible);
    mvc.perform(post(endpoint).param("workspace", "work").param("project", "project")
        .param("document", WorkspacesController.id(ontology)).principal(principal)
        .contentType(MediaType.APPLICATION_JSON).content(request)).andExpect(status().isForbidden());
    verify(service, never()).createFlow(anyString(), any(), same(scope));

    when(service.canEditProject("project", scope)).thenReturn(true);
    mvc.perform(post(endpoint).param("workspace", "work").param("project", "project")
        .param("document", "missing").principal(principal)
        .contentType(MediaType.APPLICATION_JSON).content(request)).andExpect(status().isNotFound());
    mvc.perform(post(endpoint).param("workspace", "work").param("project", "project")
        .param("document", WorkspacesController.id(ontology)).principal(principal)
        .contentType(MediaType.APPLICATION_JSON).content(request)).andExpect(status().isOk());
    verify(service).createFlow(eq("workflow:ontology-review-pilot"),
        argThat(state -> ontology.getUrn().equals(state.getAssetUrn()) && state.getAssetType() == KnowledgeClass.ONTOLOGY
            && "bootstrap".equals(state.getSchemaId()) && "Habitat review".equals(state.getTitle())), same(scope));
  }

  @Test
  void navigationRetainsNestedAssetsAndIncludesTheirReviewActivity() throws Exception {
    var visible = workspace();
    var project = (ProjectImpl) visible.getProjects().iterator().next();
    var ontology = (KimOntologyImpl) project.getOntologies().getFirst();
    ontology.setLastUpdateTimestamp(1200);
    var parent = new KimConceptStatementImpl();
    parent.setUrn("Habitat");
    var child = new KimConceptStatementImpl();
    child.setUrn("Wetland");
    child.setOffsetInDocument(36);
    child.setLength(7);
    parent.setChildren(List.of(child));
    ontology.setStatements(List.of(parent));
    var namespace = new KimNamespaceImpl();
    namespace.setUrn("landscape");
    var model = new KimModelImpl();
    model.setUrn("landscape.cover");
    namespace.setStatements(List.of(model));
    project.getNamespaces().add(namespace);
    var behavior = new KActorsBehaviorImpl();
    behavior.setUrn("monitor");
    behavior.setBehaviorType(KActorsBehavior.Type.BEHAVIOR);
    var action = new KActorsActionImpl();
    action.setUrn("sample");
    behavior.setStatements(List.of(action));
    project.getBehaviors().add(behavior);
    when(service.retrieveWorkspace("work", scope)).thenReturn(visible);
    when(service.getFlowReferences(scope)).thenReturn(List.of(
        new FlowReference("project-flow", "project", KnowledgeClass.PROJECT),
        new FlowReference("model-flow", "landscape.cover", KnowledgeClass.MODEL),
        new FlowReference("review-z", "demo", KnowledgeClass.ONTOLOGY),
        new FlowReference("review-a", "demo", KnowledgeClass.ONTOLOGY),
        new FlowReference("unrelated", "demo", KnowledgeClass.NAMESPACE)));
    var manager = mock(WorkspaceManager.class);
    when(service.getWorkspaceManager()).thenReturn(manager);
    var root = ProjectMaterial.coordinates("project/review/comments/");
    var target = ProjectMaterial.coordinates("project/review/comments/ontology-demo/");
    var bundle = ProjectMaterial.coordinates("project/review/comments/ontology-demo/submission/");
    var manifest = new ProjectMaterial("project", bundle.getPath() + "/manifest.json", """
        {"id":"submission","contributor":"alice","kind":"comment",
         "target":{"urn":"demo","kind":"ontology","project":"project"},
         "files":{"comments.json":{}},"base":{"path":"src/demo.kwv"}}
        """.getBytes(StandardCharsets.UTF_8));
    var payload = new ProjectMaterial("project", bundle.getPath() + "/comments.json", """
        [{"commentId":"one","target":"demo","comment":"First"},
         {"commentId":"two","target":"demo","comment":"Second"}]
        """.getBytes(StandardCharsets.UTF_8));
    root.setEntries(List.of(target));
    target.setEntries(List.of(bundle));
    bundle.setEntries(List.of(manifest, payload));
    var material = Map.of(root.getUrn(), root, target.getUrn(), target, bundle.getUrn(), bundle,
        manifest.getUrn(), manifest, payload.getUrn(), payload);
    when(manager.readMaterial(any())).thenAnswer(call -> material.get(call.<ProjectMaterial>getArgument(0).getUrn()));

    var endpoint = "/api/v1/workspaces/navigation";
    mvc.perform(get(endpoint).param("workspace", "work").principal(principal))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].activity.workflowIds[0]").value("project-flow"))
        .andExpect(jsonPath("$[0].activity.commentCount").doesNotExist())
        .andExpect(jsonPath("$[0].children[0].activity.commentCount").value(2))
        .andExpect(jsonPath("$[0].children[0].activity.workflowIds.length()").value(2))
        .andExpect(jsonPath("$[0].children[0].activity.workflowIds[0]").value("review-a"))
        .andExpect(jsonPath("$[0].children[0].activity.workflowIds[1]").value("review-z"))
        .andExpect(jsonPath("$[0].children[0].children[0].activity").doesNotExist())
        .andExpect(jsonPath("$[0].children[1].children[0].activity.workflowIds[0]").value("model-flow"))
        .andExpect(jsonPath("$[0].children[0].document.id").value("ONTOLOGY:demo"))
        .andExpect(jsonPath("$[0].children[0].document.sourceVersion").value("1200"))
        .andExpect(jsonPath("$[0].children[0].children[0].children[0].label").value("Wetland"))
        .andExpect(jsonPath("$[0].children[0].children[0].children[0].offset").value(36))
        .andExpect(jsonPath("$[0].children[0].children[0].children[0].length").value(7))
        .andExpect(jsonPath("$[0].children[0].document.text").doesNotExist())
        .andExpect(jsonPath("$[0].children[1].children[0].kind").value("model"))
        .andExpect(jsonPath("$[0].children[2].label").value("Behaviors"))
        .andExpect(jsonPath("$[0].children[2].children[0].children[0].kind").value("action"));
    verify(service, times(1)).retrieveWorkspace("work", scope);
    verify(service, times(1)).getFlowReferences(scope);
    verify(service, times(1)).getWorkspaceManager();
    verify(service, times(1)).commentThreads("project");
    verifyNoMoreInteractions(service);
    mvc.perform(get(endpoint).param("workspace", "unavailable").principal(principal))
        .andExpect(status().isNotFound());
  }

  @Test
  void sourceRequiresIdentityAndMembershipInTheRequestedWorkspace() throws Exception {
    mvc.perform(get(SOURCE).param("workspace", "work").param("project", "another")
        .param("document", "ONTOLOGY:demo")).andExpect(status().isUnauthorized());
    verifyNoInteractions(service);

    when(service.retrieveWorkspace("work", scope)).thenReturn(workspace());
    mvc.perform(get(SOURCE).param("workspace", "work").param("project", "another")
        .param("document", "ONTOLOGY:demo").principal(principal)).andExpect(status().isNotFound());
  }

  @Test
  void explicitSemanticChecksUseTheUsersReasonerAndReturnSourceLocations() throws Exception {
    var visible = workspace();
    var project = (ProjectImpl) visible.getProjects().iterator().next();
    var namespace = new KimNamespaceImpl();
    namespace.setUrn("landscape");
    namespace.setSourceCode("namespace landscape;");
    project.getNamespaces().add(namespace);
    when(service.retrieveWorkspace("work", scope)).thenReturn(visible);
    var reasoner = mock(Reasoner.class);
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    when(reasoner.validateDocument(any(), same(scope))).thenAnswer(call -> {
      var request = call.<SemanticValidationRequest>getArgument(0);
      var result = SemanticValidationResponse.forRequest(request);
      result.setStatus(SemanticValidationResponse.Status.COMPLETE);
      var location = new NotificationImpl.LexicalContextImpl();
      location.setOffsetInDocument(4);
      location.setLength(5);
      result.getNotifications().add(Notification.create(Notification.Level.Warning, "Semantic finding", location));
      return result;
    });
    for (var item : project.allDocuments()) {
      var id = org.integratedmodelling.klab.api.knowledge.organization.ProjectStorage.ResourceType.classify(item)
          + ":" + item.getUrn();
      var revision = SemanticValidationRequest.sourceHash(item.getUrn() + "\u0000" + item.getSourceCode());
      mvc.perform(get(SOURCE + "/semantics").param("workspace", "work").param("project", "project")
              .param("document", id).param("revision", revision).principal(principal))
          .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETE"))
          .andExpect(jsonPath("$.diagnostics[0].message").value("Semantic finding"))
          .andExpect(jsonPath("$.diagnostics[0].offset").value(4))
          .andExpect(jsonPath("$.diagnostics[0].length").value(5));
      verify(reasoner).validateDocument(argThat(request -> request.document() == item), same(scope));
    }
    mvc.perform(get(SOURCE + "/semantics").param("workspace", "work").param("project", "project")
            .param("document", "ONTOLOGY:demo").param("revision", "older").principal(principal))
        .andExpect(status().isConflict());
    verifyNoMoreInteractions(reasoner);
  }

  @Test
  void staleSourceCannotOverwriteCurrentSource() throws Exception {
    when(service.retrieveWorkspace("work", scope)).thenReturn(workspace());
    var manager = mock(WorkspaceManager.class);
    when(service.getWorkspaceManager()).thenReturn(manager);
    when(manager.withOwnedProjectLock(eq("project"), same(scope), any()))
        .thenAnswer(call -> call.<Supplier<?>>getArgument(2).get());
    mvc.perform(put(SOURCE).param("workspace", "work").param("project", "project")
        .param("document", "ONTOLOGY:demo").principal(principal)
        .contentType(MediaType.APPLICATION_JSON).content("""
            {"revision":"stale","text":"ontology demo","reviewInputs":[]}
            """))
        .andExpect(status().isConflict());
    verify(service, never()).updateDocument(any(), any(), any(), any(), anyBoolean(), any());
    verify(manager, never()).prepareReviewApplication(any(), any(), any(), any(), any(), any());
  }

  @Test
  void savingRequiresOwnedLockBeforeInvokingSourceUpdate() throws Exception {
    when(service.retrieveWorkspace("work", scope)).thenReturn(workspace());
    var manager = mock(WorkspaceManager.class);
    when(service.getWorkspaceManager()).thenReturn(manager);
    when(manager.withOwnedProjectLock(eq("project"), same(scope), any()))
        .thenThrow(new KlabResourceAccessException("An owned project lock is required"));
    mvc.perform(put(SOURCE).param("workspace", "work").param("project", "project")
            .param("document", "ONTOLOGY:demo").principal(principal)
            .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":\"one\",\"text\":\"ontology demo\"}"))
        .andExpect(status().isForbidden());
    verify(service, never()).updateDocument(any(), any(), any(), any(), anyBoolean(), any());
  }

  @Test
  void anOwnedSourceSaveDispatchesExactlyOneUpdate() throws Exception {
    verifySourceSave(false);
  }

  @Test
  void anOwnedCandidateApplyUpdatesOnceAndRecordsTheResultingRevision() throws Exception {
    verifySourceSave(true);
  }

  private void verifySourceSave(boolean applyCandidate) throws Exception {
    var workspace = workspace();
    var ontology = (KimOntologyImpl) workspace.getProjects().iterator().next().getOntologies().getFirst();
    var version = org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest
        .sourceHash("demo\u0000" + ontology.getSourceCode());
    var original = ontology.getSourceCode();
    var changed = original + "\n";
    when(service.retrieveWorkspace("work", scope)).thenReturn(workspace);
    var manager = mock(WorkspaceManager.class);
    var application = mock(WorkspaceManager.ReviewApplication.class);
    var expected = SemanticValidationRequest.sourceHash("demo\u0000" + changed);
    when(service.getWorkspaceManager()).thenReturn(manager);
    when(manager.withOwnedProjectLock(eq("project"), same(scope), any()))
        .thenAnswer(call -> call.<Supplier<?>>getArgument(2).get());
    when(manager.prepareReviewApplication("project", "demo", version, original, List.of(), scope)).thenReturn(application);
    when(service.updateDocument(eq("project"), eq("demo"), any(), eq(changed), eq(false), same(scope)))
        .thenAnswer(call -> {
          ontology.setSourceCode(changed);
          return List.of();
        });
    mvc.perform(put(SOURCE).param("workspace", "work").param("project", "project")
            .param("document", "ONTOLOGY:demo").principal(principal)
            .contentType(MediaType.APPLICATION_JSON)
            .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(
                new WorkspacesController.SourceEdit(version, changed, applyCandidate ? List.of() : null))))
        .andExpect(status().isOk()).andExpect(jsonPath("$.source.text").value(changed))
        .andExpect(jsonPath("$.source.revision").value(expected));
    if (applyCandidate) {
      var order = inOrder(manager, service, application);
      order.verify(manager).prepareReviewApplication("project", "demo", version, original, List.of(), scope);
      order.verify(service).updateDocument(eq("project"), eq("demo"), any(), eq(changed), eq(false), same(scope));
      order.verify(application).record(expected, changed);
    } else {
      verify(manager, never()).prepareReviewApplication(any(), any(), any(), any(), any(), any());
      verifyNoInteractions(application);
    }
    verify(service, times(1)).updateDocument(any(), any(), any(), any(), anyBoolean(), any());
    verify(service, times(3)).retrieveWorkspace("work", scope);
  }

  @Test
  void doesNotRecordAnApplicationWhenTheSaveDidNotPersistTheCandidate() throws Exception {
    var workspace = workspace();
    var ontology = workspace.getProjects().iterator().next().getOntologies().getFirst();
    var base = SemanticValidationRequest.sourceHash("demo\u0000" + ontology.getSourceCode());
    when(service.retrieveWorkspace("work", scope)).thenReturn(workspace);
    var manager = mock(WorkspaceManager.class);
    var application = mock(WorkspaceManager.ReviewApplication.class);
    when(service.getWorkspaceManager()).thenReturn(manager);
    when(manager.withOwnedProjectLock(eq("project"), same(scope), any()))
        .thenAnswer(call -> call.<Supplier<?>>getArgument(2).get());
    when(manager.prepareReviewApplication("project", "demo", base, ontology.getSourceCode(), List.of(), scope)).thenReturn(application);
    var edit = new WorkspacesController.SourceEdit(base, ontology.getSourceCode() + "\n", List.of());
    mvc.perform(put(SOURCE).param("workspace", "work").param("project", "project")
            .param("document", "ONTOLOGY:demo").principal(principal)
            .contentType(MediaType.APPLICATION_JSON)
            .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(edit)))
        .andExpect(status().isOk()).andExpect(jsonPath("$.source").doesNotExist());
    verify(manager).prepareReviewApplication("project", "demo", base, ontology.getSourceCode(), List.of(), scope);
    verifyNoInteractions(application);
  }

  @Test
  void acquiringAndReadingALockDoesNotLoadTheWorkspaceTree() throws Exception {
    var manager = mock(WorkspaceManager.class);
    when(service.getWorkspaceManager()).thenReturn(manager);
    when(service.canReadWorkspaceProject("work", "project", scope)).thenReturn(true);
    when(service.canProjectOperation("project", CRUDOperation.UPDATE, scope)).thenReturn(true);
    when(manager.projectLockStatus("project", scope))
        .thenReturn(new WorkspaceManager.ProjectLockStatus(true, false, false, null, null),
            new WorkspaceManager.ProjectLockStatus(true, true, true, 900000L, 900000L));
    when(manager.acquireProjectEditLease("project", scope, 900000L)).thenReturn(true);
    String path = "/api/v1/workspaces/project/lock";
    mvc.perform(get(path).param("workspace", "work").param("project", "project").principal(principal))
        .andExpect(status().isOk()).andExpect(jsonPath("$.editable").value(false))
        .andExpect(jsonPath("$.canLock").value(true));
    mvc.perform(post(path).param("workspace", "work").param("project", "project").principal(principal))
        .andExpect(status().isOk()).andExpect(jsonPath("$.editable").value(true))
        .andExpect(jsonPath("$.idleTimeoutMillis").value(900000));
    mvc.perform(post(org.integratedmodelling.klab.api.ServicesAPI.RESOURCES.PROJECT_EDIT_LOCK)
            .principal(principal).contentType(MediaType.APPLICATION_JSON)
            .content("{\"workspace\":\"work\",\"project\":\"project\",\"action\":\"STATUS\"}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.owned").value(true));
    verify(service, never()).retrieveWorkspace(any(), any());
  }

  @Test
  void readOnlyUserCannotSubmitDraftForParsing() throws Exception {
    when(service.retrieveWorkspace("work", scope)).thenReturn(workspace());
    doThrow(new KlabResourceAccessException("Read only")).when(service)
        .requireProjectOperation("project", CRUDOperation.UPDATE, scope);
    mvc.perform(post(SOURCE + "/diagnostics").param("workspace", "work").param("project", "project")
        .param("document", "ONTOLOGY:demo").principal(principal)
        .contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"ontology demo\"}"))
        .andExpect(status().isForbidden());
    verify(service, never()).getWorkspaceManager();
  }

  @Test
  void readOnlyUserCannotStartALanguageServer() throws Exception {
    when(service.retrieveWorkspace("work", scope)).thenReturn(workspace());
    doThrow(new KlabResourceAccessException("Read only")).when(service)
        .requireProjectOperation("project", CRUDOperation.UPDATE, scope);
    mvc.perform(post(SOURCE + "/lsp").param("workspace", "work").param("project", "project")
        .param("document", "ONTOLOGY:demo").principal(principal)
        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":1,\"text\":\"ontology demo\"}"))
        .andExpect(status().isForbidden());
    verifyNoInteractions(languageServers);
  }

  private WorkspaceImpl workspace() {
    var ontology = new KimOntologyImpl();
    ontology.setUrn("demo");
    ontology.setSourceCode("ontology demo in domain root version 1.0;");
    var project = new ProjectImpl();
    project.setUrn("project");
    project.getOntologies().add(ontology);
    var workspace = new WorkspaceImpl();
    workspace.setUrn("work");
    workspace.setProjects(List.of(project));
    return workspace;
  }
}
