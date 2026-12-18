package org.integratedmodelling.klab.services.resources.storage;

import static org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass.*;
import static org.integratedmodelling.klab.services.resources.storage.WorkspaceDomainIngestionTest.set;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.google.common.cache.LoadingCache;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.integratedmodelling.common.services.ServiceStartupOptions;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.collections.Triple;
import org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass;
import org.integratedmodelling.klab.api.knowledge.organization.ProjectStorage;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.resources.workflow.Flow;
import org.integratedmodelling.klab.api.services.resources.workflow.impl.FlowImpl;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.indexing.ResourceIndexer;
import org.integratedmodelling.klab.resources.NitriteResourceDatabase;
import org.integratedmodelling.klab.resources.ResourcesKBox;
import org.integratedmodelling.klab.services.configuration.ResourcesConfiguration;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;
import org.integratedmodelling.klab.services.resources.workflow.WorkflowManager;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceReviewCleanupTest {
  @TempDir Path home;
  private RejectedOntologyAuthoringTest.Fixture fixture;
  private ResourcesKBox box;
  private WorkflowManager workflows;
  private ResourcesProvider provider;
  private WorkspaceManager workspace;

  @BeforeAll static void initialize() { ServiceConfiguration.injectInstantiators(); }

  @BeforeEach void setUp() throws Exception {
    fixture = new RejectedOntologyAuthoringTest.Fixture(home, false, false, RejectedOntologyAuthoringTest.SOURCE);
    workspace = fixture.manager;
    fixture.project();
    Files.createDirectories(home.resolve("demo/META-INF"));
    Files.writeString(home.resolve("demo/META-INF/manifest.json"), "{}");
    set(workspace, "reviewInventoryReady", true);
    set(workspace, "unresolvedProjects", new ArrayList<>());
    box = spy(new ResourcesKBox(new NitriteResourceDatabase(home.resolve("catalog.db")), false, ResourceIndexer::create));
    workflows = new WorkflowManager(box);
    provider = mock(ResourcesProvider.class, CALLS_REAL_METHODS);
    field("workspaceManager", workspace);
    field("workflowManager", workflows);
    field("resourcesKbox", box);
    doReturn("fixture").when(provider).serviceId();
    doNothing().when(provider).requireProjectOperation("demo", CRUDOperation.DELETE, fixture.user);
  }

  private void field(String name, Object value) throws Exception {
    var field = ResourcesProvider.class.getDeclaredField(name);
    field.setAccessible(true);
    field.set(provider, value);
  }

  @AfterEach void close() { if (box != null) box.close(); }

  private void review(String id, KnowledgeClass type, String urn, String project) {
    var flow = new FlowImpl();
    flow.setId(id);
    flow.setAssetType(type);
    flow.setAssetUrn(urn);
    flow.setPermissionsOwnerUrn(project);
    flow.setStatus(id.equals("closed") ? Flow.Status.CLOSED : Flow.Status.ACTIVE);
    var state = Flow.State.create();
    state.setId("editing");
    var attachment = new FlowImpl.AttachmentImpl();
    attachment.setId(id);
    state.getAttachments().add(attachment);
    flow.getStates().put(state.getId(), state);
    assertTrue(box.putFlow(flow));
    assertTrue(box.putWorkflowAttachment(id, id, state.getId(), new byte[] {1}));
  }

  private void present(String id, boolean expected) {
    assertEquals(expected, box.getFlow(id) != null, id);
    assertEquals(expected, box.getWorkflowAttachment(id) != null, id);
  }

  @Test void documentDeletionRequiresAConfirmedChangeAndMatchesProjectTypeAndUrn() {
    review("review", ONTOLOGY, "imod", "demo");
    review("qualified", ONTOLOGY, "workspace/demo/imod", "demo");
    review("closed", ONTOLOGY, "imod", "demo");
    review("canonical", ONTOLOGY, "imod", "imod");
    review("other-type", NAMESPACE, "imod", "demo");
    provider.delete("demo/missing", ONTOLOGY, fixture.user);
    verify(box, never()).listFlowsForAssets(any());
    present("review", true);
    provider.delete("demo/imod", ONTOLOGY, fixture.user);
    assertFalse(Files.exists(fixture.source));
    verify(box).listFlowsForAssets(any());
    verify(box, never()).listFlows();
    present("review", false);
    present("qualified", false);
    present("closed", true);
    present("canonical", true);
    present("other-type", true);
    fixture.unchangedCanonical();
  }

  @Test void repositoryDeletionChecksThatTheFileIsStillGone() throws Exception {
    review("review", ONTOLOGY, "imod", "demo");
    review("canonical", ONTOLOGY, "imod", "imod");
    workspace.setDocumentDeletionListener((project, changes) ->
        workflows.removeDeletedDocumentFlows(project, workspace.getWorkspaceForProject(project),
            changes, null, workspace.missingWorkspaceTargets()));
    var file = fixture.source.toUri().toURL();
    var deletion = Triple.of(ProjectStorage.ResourceType.ONTOLOGY, CRUDOperation.DELETE, file);
    // A replacement may already be on disk by the time the delete event arrives.
    workspace.handleFileChange("demo", List.of(deletion));
    present("review", true);
    workspace.handleFileChange("demo", List.of(Triple.of(
        ProjectStorage.ResourceType.ONTOLOGY, CRUDOperation.CREATE, file)));
    Files.delete(fixture.source);
    workspace.handleFileChange("demo", List.of(deletion));
    present("review", false);
    present("canonical", true);
    verify(box, times(2)).listFlowsForAssets(any());
  }

  @Test void deletingProjectRemovesItsReviewsIncludingUnloadedChildrenAndPreservesHistory() throws Exception {
    field("concepts", mock(LoadingCache.class));
    field("observables", mock(LoadingCache.class));
    set(workspace, "startupOptions", ServiceStartupOptions.create(KlabService.Type.RESOURCES,
        new String[] {"-dataDir", home.toString()}));
    doReturn(true).when(workspace).loadWorkspace();
    var configuration = new ResourcesConfiguration.ProjectConfiguration();
    configuration.setLocalPath(home.resolve("demo").toFile());
    configuration.setStorageType(ProjectStorage.Type.FILE);
    workspace.getConfiguration().getWorkspaces().put("workspace", new HashSet<>(Set.of("demo")));
    workspace.getConfiguration().getProjectConfiguration().put("demo", configuration);
    review("project", PROJECT, "demo", "demo");
    review("ontology", ONTOLOGY, "imod", "demo");
    review("missing", SCRIPT, "unknown", "demo");
    review("closed", ONTOLOGY, "imod", "demo");
    review("other", ONTOLOGY, "imod", "imod");
    review("resource", RESOURCE, "demo", "demo");
    assertFalse(workflows.deleteProject("demo", fixture.user, () -> false));
    present("project", true);
    present("ontology", true);
    clearInvocations(box);
    provider.deleteProject("demo", fixture.user);
    verify(box).visitActiveFlows(any());
    verify(box, never()).listFlows();
    assertNull(workspace.getProject("demo"));
    assertFalse(Files.exists(fixture.source));
    for (var id : List.of("project", "ontology", "missing")) present(id, false);
    for (var id : List.of("closed", "other", "resource")) present(id, true);
  }

  @Test void startupUsesLoadedProjectAndPhysicalSourcesAndLeavesUnknownTargetsAlone() throws Exception {
    review("project", PROJECT, "demo", "demo");
    review("ontology", ONTOLOGY, "imod", "demo");
    review("missing-project", PROJECT, "gone", "gone");
    review("missing-child", BEHAVIOR, "demo.behavior", "gone");
    review("missing-document", NAMESPACE, "old", "demo");
    review("unparsed", NAMESPACE, "broken", "demo");
    Files.writeString(home.resolve("demo/src/broken.kim"), "invalid");
    review("closed", ONTOLOGY, "old", "gone");
    review("component", COMPONENT, "installed", "installed");
    review("unavailable", ONTOLOGY, "unknown", "imod");
    set(workspace, "reviewInventoryReady", false);
    assertEquals(0, workflows.removeOrphanedFlows(workspace.missingReviewTargets()));
    set(workspace, "reviewInventoryReady", true);
    clearInvocations(box);
    assertEquals(3, workflows.removeOrphanedFlows(workspace.missingReviewTargets()));
    verify(box).orphanedFlows(any());
    verify(box).visitActiveFlows(any());
    verify(box, never()).listFlowsForAssets(any());
    assertEquals(0, workflows.removeOrphanedFlows(workspace.missingReviewTargets()));
    for (var id : List.of("missing-project", "missing-child", "missing-document")) present(id, false);
    for (var id : List.of("project", "ontology", "unparsed", "closed", "component", "unavailable")) present(id, true);
  }
}
