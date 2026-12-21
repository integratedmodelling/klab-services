package org.integratedmodelling.klab.services.resources;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.runtime.libraries.DataflowAdapter;
import org.integratedmodelling.klab.services.base.BaseService;
import org.integratedmodelling.klab.api.services.resources.ResourceInfo;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.resources.adapters.ResourceAdapter;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.indexing.ResourceIndexer;
import org.integratedmodelling.klab.resources.NitriteResourceDatabase;
import org.integratedmodelling.klab.resources.ResourceDatabase;
import org.integratedmodelling.klab.resources.ResourcesKBox;
import org.integratedmodelling.klab.services.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.services.resources.library.ResourceLicensePresets;
import org.integratedmodelling.klab.services.resources.storage.ResourceManager;
import org.integratedmodelling.klab.services.configuration.ResourcesConfiguration;
import org.integratedmodelling.klab.services.resources.storage.WorkspaceManager;
import org.integratedmodelling.klab.services.resources.workflow.WorkflowManager;
import org.integratedmodelling.klab.services.resources.workflow.WorkflowStageLifecycleHandler;
import org.integratedmodelling.klab.api.services.resources.workflow.Flow;
import org.integratedmodelling.klab.api.services.resources.workflow.impl.FlowImpl;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ResourceCatalogTest {
  private static final String URN = "service:data:river:flow";
  private static final ObjectMapper JSON = new ObjectMapper();
  private final ResourcesKBox store = mock(ResourcesKBox.class);
  private final ResourcesProvider provider = mock(ResourcesProvider.class, CALLS_REAL_METHODS);
  private final ResourceInfo status = new ResourceInfo();
  private final ResourceImpl descriptor = new ResourceImpl();

  private void useCatalog(ResourcesKBox catalog, WorkflowManager manager) throws Exception {
    var field = ResourcesProvider.class.getDeclaredField("resourcesKbox");
    field.setAccessible(true);
    field.set(provider, catalog);
    var workflows = ResourcesProvider.class.getDeclaredField("workflowManager");
    workflows.setAccessible(true);
    workflows.set(provider, manager);
  }

  @BeforeEach void setUp() throws Exception {
    useCatalog(store, null);
    var configuration = mock(ServiceConfiguration.class);
    when(configuration.getPermissions()).thenReturn(Map.of());
    doReturn(configuration).when(provider).getServiceConfiguration();
    doReturn("resources").when(provider).serviceId();
    doReturn("service").when(provider).serviceName();
    status.setUrn(URN);
    status.setKnowledgeClass(KnowledgeClass.RESOURCE);
    status.setOwner("owner");
    status.setRights(ResourcePrivileges.create("reader,curator"));
    descriptor.setUrn(URN);
    descriptor.setVersion(Version.create("1.0.0"));
    descriptor.setTimestamp(10);
    when(store.getStatus(URN, null)).thenReturn(status);
    when(store.getResource(URN, Version.ANY_VERSION)).thenReturn(descriptor);
  }

  @Test void addingADataflowKeepsGraphAttributionSeparateFromCatalogRights(@TempDir Path home)
      throws Exception {
    var options = mock(org.integratedmodelling.common.services.ServiceStartupOptions.class);
    when(options.getDataDir()).thenReturn(home.toFile());
    when(options.getServiceType()).thenReturn(KlabService.Type.RESOURCES);
    doReturn(options).when(provider).startupOptions();
    var curator = user("curator", CRUDOperation.CREATE, CRUDOperation.READ);
    doReturn(true).when(provider).isLocal();
    when(provider.getServiceConfiguration().getPermissions())
        .thenReturn(Map.of(CRUDOperation.CREATE, ResourcePrivileges.create("curator"),
            CRUDOperation.READ, ResourcePrivileges.create("curator")));
    var host = mock(BaseService.class);
    var capabilities = mock(KlabService.ServiceCapabilities.class);
    when(host.serviceType()).thenReturn(KlabService.Type.RESOURCES);
    when(host.serviceId()).thenReturn("resources");
    when(capabilities.getType()).thenReturn(KlabService.Type.RESOURCES);
    when(capabilities.getServiceId()).thenReturn("resources");
    when(host.capabilities(null)).thenReturn(capabilities);
    var registry = ComponentRegistry.ownedBootstrap(host, null, home.resolve("registry"));
    try {
      registry.loadExtensions(DataflowAdapter.class.getPackageName());
      doReturn(registry).when(provider).getComponentRegistry();
      var manager = ResourcesProvider.class.getDeclaredField("resourceManager");
      manager.setAccessible(true);
      manager.set(provider, new ResourceManager(store, provider));
      when(store.storeResource(any(), any())).thenReturn(true);
      String urn = "service:curator:demo:basin_dataflow";
      descriptor.setUrn(urn);
      descriptor.setLocalName("basin_dataflow");
      descriptor.setServiceId("resources");
      descriptor.setAdapterType("dataflow");
      var creation = org.integratedmodelling.klab.api.geometry.Geometry.create(
          "S2(3,2){bbox=[0 3 0 2],proj=EPSG:4326}");
      descriptor.setGeometry(creation);
      descriptor.getParameters().put("source", """
          dataflow demo version 1.0 mode replay;
          define observation basin {
            observable {{ geography:Region }};
            identity "demo:basin";
          };
          """);
      descriptor.getMetadata().put("dc:creator", "graph-owner");
      descriptor.getMetadata().put("reconstruction.activities", "6");
      var result = provider.submit(descriptor, ResourcesService.SubmissionMode.ADD, curator).getFirst();
      assertFalse(result.getResources().isEmpty(), result.getNotifications().toString());
      assertEquals(urn, result.getResources().getFirst().getResourceUrn());
      var persisted = org.mockito.ArgumentCaptor.forClass(ResourceInfo.class);
      verify(store).storeResource(eq(descriptor), persisted.capture());
      assertEquals("curator", persisted.getValue().getOwner());
      var metadata = persisted.getValue().getMetadata();
      assertEquals("graph-owner", metadata.get("dc:creator"));
      assertEquals("6", metadata.get("reconstruction.activities"));
      assertEquals("geography:Region", metadata.get("dataflow.output.basin.observable"));
      assertEquals(creation.encode(), descriptor.getGeometry().encode());
      assertEquals(1, descriptor.getLocalFiles().size());
      var file = descriptor.getLocalFiles().getFirst().toPath();
      assertTrue(file.startsWith(home));
      assertTrue(file.toString().endsWith(".obs"));
      assertEquals(descriptor.getParameters().get("source"), Files.readString(file));
      when(store.getResource(urn, Version.ANY_VERSION)).thenReturn(descriptor);
      var invocation = urn + "#output=basin";
      var resolution = provider.resolveResource(invocation, curator);
      assertTrue(resolution.getResults().stream().anyMatch(r -> invocation.equals(r.getResourceUrn())));
      assertEquals(urn, descriptor.getUrn());
      var duplicate = provider.submit(descriptor, ResourcesService.SubmissionMode.ADD, curator);
      assertTrue(duplicate.getFirst().getResources().isEmpty());
      verify(store, times(1)).storeResource(any(), any());

      when(store.getStatus(urn, null)).thenReturn(persisted.getValue());
      when(store.getResource(urn, descriptor.getVersion())).thenReturn(descriptor);
      var replacement = new ResourceImpl();
      replacement.setUrn(urn);
      replacement.setLocalName(descriptor.getLocalName());
      replacement.setServiceId(descriptor.getServiceId());
      replacement.setAdapterType(descriptor.getAdapterType());
      replacement.setVersion(descriptor.getVersion());
      replacement.setGeometry(descriptor.getGeometry());
      replacement.setLocalFiles(descriptor.getLocalFiles());
      replacement.getParameters().put("source", "invalid source");
      var failed = provider.submit(replacement, ResourcesService.SubmissionMode.REPLACE, curator).getFirst();
      assertTrue(failed.getResources().isEmpty());
      verify(store, times(1)).storeResource(any(), any());
      assertEquals(descriptor.getParameters().get("source"), Files.readString(file));

      String edited = descriptor.getParameters().get("source").toString().replace("basin", "watershed");
      replacement.getParameters().put("source", edited);
      var updated = provider.submit(replacement, ResourcesService.SubmissionMode.REPLACE, curator).getFirst();
      assertFalse(updated.getResources().isEmpty(), updated.getNotifications().toString());
      assertEquals(urn, updated.getResources().getFirst().getResourceUrn());
      verify(store).storeResource(same(replacement), any());
      assertEquals(descriptor.getVersion(), replacement.getVersion());
      assertEquals(creation.encode(), replacement.getGeometry().encode());
      assertTrue(replacement.getHistory().isEmpty());
      assertEquals(1, replacement.getLocalFiles().size());
      assertEquals(edited, Files.readString(replacement.getLocalFiles().getFirst().toPath()));
      assertEquals("watershed", replacement.getOutputs().getFirst().getName());
      assertFalse(replacement.getMetadata().containsKey("dataflow.output.basin.observable"));
    } finally {
      registry.closeOwnedBootstrap();
    }
  }

  @Test void catalogReviewUsesOnlyTheAuthorizedHeader() throws Exception {
    var reader = user("reader", CRUDOperation.READ);
    status.setStage(ResourceInfo.Stage.REVIEWING);
    status.setReviewStatus(1);
    var review = provider.catalogReview(URN, reader);
    assertEquals(new ResourceCatalog.Review(ResourceInfo.Stage.REVIEWING, 1), review);
    assertEquals(2, JSON.valueToTree(review).size());
    verify(store).getStatus(URN, null);
    status.setStage(ResourceInfo.Stage.REVIEWED);
    status.setReviewStatus(2);
    assertEquals(new ResourceCatalog.Review(ResourceInfo.Stage.REVIEWED, 2), provider.catalogReview(URN, reader));
    assertNull(provider.catalogReview(URN, user("outsider", CRUDOperation.READ)));
    verify(store, never()).getResource(anyString(), any());
  }

  @Test void catalogSearchUsesOnlyTheSavedValidityFlag() {
    var administrator = user("administrator", CRUDOperation.ADMINISTER);
    var incomplete = new ResourceInfo();
    incomplete.setUrn("service:data:river:incomplete");
    incomplete.setEditorValid(false);
    var unchecked = new ResourceInfo();
    unchecked.setUrn("service:data:river:unchecked");
    status.setEditorValid(true);
    when(store.searchResourceHeaders(eq("river"), eq(25), any()))
        .thenReturn(List.of(status, incomplete, unchecked));

    var hits = provider.searchResourceCatalog("river", 25, administrator);
    assertEquals(List.of(true, false, false), hits.stream().map(ResourceCatalog.Hit::valid).toList());
    verify(store).searchResourceHeaders(eq("river"), eq(25), any());
    verify(store, never()).getResource(anyString(), any());
  }

  @Test void workflowCatalogBatchesOnlyVisibleResourceLabels() throws Exception {
    var reader = user("reader", CRUDOperation.READ);
    var workflowManager = mock(WorkflowManager.class);
    var field = ResourcesProvider.class.getDeclaredField("workflowManager");
    field.setAccessible(true);
    field.set(provider, workflowManager);
    String restrictedUrn = "service:data:river:restricted";
    var restricted = new ResourceInfo();
    restricted.setUrn(restrictedUrn);
    restricted.setKnowledgeClass(KnowledgeClass.RESOURCE);
    restricted.setRights(ResourcePrivileges.create("other"));
    restricted.getMetadata().put("dc:label", "Restricted title");
    status.getMetadata().put("dc:title", "River flow");
    when(workflowManager.catalog(reader)).thenReturn(List.of(
        new WorkflowManager.CatalogEntry("first", "Resource review", URN, KnowledgeClass.RESOURCE,
            "Editing", "editing", true, null, null),
        new WorkflowManager.CatalogEntry("second", "Resource review", restrictedUrn, KnowledgeClass.RESOURCE,
            "Editing", "editing", true, null, null)));
    when(store.getResourceHeaders(Set.of(URN, restrictedUrn))).thenReturn(List.of(status, restricted));

    var entries = provider.workflowCatalog(reader);
    assertEquals("River flow", entries.getFirst().assetLabel());
    assertNull(entries.getLast().assetLabel());
    verify(store).getResourceHeaders(Set.of(URN, restrictedUrn));
    verify(store, never()).getResource(anyString(), any());
  }

  @Test void catalogPermissionsCoverReadersCuratorsInheritedAccessAndAdministrators() {
    var reader = user("reader", CRUDOperation.READ);
    var curator = user("curator", CRUDOperation.READ, CRUDOperation.UPDATE_METADATA);
    var administrator = user("administrator", CRUDOperation.ADMINISTER);
    assertEquals(Set.of(CRUDOperation.READ), provider.catalogResource(URN, reader).permissions());
    assertEquals(Set.of(CRUDOperation.READ, CRUDOperation.UPDATE_METADATA),
        provider.catalogResource(URN, curator).permissions());
    assertNull(provider.catalogResource(URN, user("outsider", CRUDOperation.READ)));
    assertTrue(provider.catalogResource(URN, administrator).permissions().contains(CRUDOperation.DELETE));
    assertTrue(provider.catalogResource(URN, administrator).permissions().contains(CRUDOperation.UPDATE));
    status.setPermissionsOwnerUrn("parent");
    var parent = new ResourceInfo();
    parent.setRights(ResourcePrivileges.create("curator"));
    when(store.getStatus("parent", Version.ANY_VERSION)).thenReturn(parent);
    assertNull(provider.catalogResource(URN, reader));
    assertNotNull(provider.catalogResource(URN, curator));
    assertFalse(provider.catalogResource(URN, administrator).permissions().contains(CRUDOperation.ADMINISTER));
  }

  @Test void publicationAndReviewRequireACertifiedRemoteHostButOwnersCanEditWithReadAccess() {
    var owner = user("owner", CRUDOperation.READ);
    when(owner.getUser().isAuthenticated()).thenReturn(true);
    assertTrue(provider.catalogResource(URN, owner).permissions().contains(CRUDOperation.UPDATE));
    assertFalse(provider.catalogResource(URN, owner).permissions().contains(CRUDOperation.DELETE));
    assertFalse(provider.publicationAllowed(owner));

    var hostingScope = mock(org.integratedmodelling.klab.api.scope.ServiceScope.class);
    doReturn(hostingScope).when(provider).serviceScope();
    doReturn(false).when(provider).isLocal();
    assertFalse(provider.resourceReviewEnabled());
    when(hostingScope.getIdentity()).thenReturn(mock(org.integratedmodelling.klab.api.identities.PartnerIdentity.class));
    assertTrue(provider.resourceReviewEnabled());
    assertFalse(provider.publicationAllowed(owner));
    when(provider.getServiceConfiguration().getPermissions())
        .thenReturn(Map.of(CRUDOperation.CREATE, ResourcePrivileges.create("owner")));
    assertTrue(provider.publicationAllowed(owner));
    var remoteCreate = provider.submit(descriptor,
        org.integratedmodelling.klab.api.services.ResourcesService.SubmissionMode.CREATE_OR_UPDATE, owner);
    assertTrue(remoteCreate.getFirst().getNotifications().getFirst().getMessage().contains("local"));
  }

  @Test void catalogPublicationIsOfferedOnlyByUserAuthenticatedHostsToOwnersAndAdministrators() {
    var owner = user("owner", CRUDOperation.READ);
    var reader = user("reader", CRUDOperation.READ);
    when(owner.getUser().isAuthenticated()).thenReturn(true);
    when(reader.getUser().isAuthenticated()).thenReturn(true);
    var hostingScope = mock(org.integratedmodelling.klab.api.scope.ServiceScope.class);
    doReturn(hostingScope).when(provider).serviceScope();
    var host = mock(UserIdentity.class);
    when(hostingScope.getIdentity()).thenReturn(host);
    assertFalse(provider.catalogResource(URN, owner).canPublish());
    when(host.isAuthenticated()).thenReturn(true);
    assertTrue(provider.catalogResource(URN, owner).canPublish());
    assertFalse(provider.catalogResource(URN, reader).canPublish());
    when(hostingScope.getIdentity()).thenReturn(mock(org.integratedmodelling.klab.api.identities.PartnerIdentity.class));
    assertFalse(provider.catalogResource(URN, owner).canPublish());
  }

  @Test void validationChecksChangesWithoutPersistingThem() throws Exception {
    var curator = user("curator", CRUDOperation.READ, CRUDOperation.UPDATE_METADATA);
    var draft = (ObjectNode) JSON.readTree("""
        {"metadata":{"dc:label":"River flow","dc:originator":"Survey team",
         "dc:license":"custom","im:usage":"open"}}
        """);
    var issues = provider.validateCatalogResource(URN,
        new ResourceCatalog.ValidationEdit(ResourceCatalog.Revision.of(descriptor), null, draft, null), curator);
    assertTrue(issues.stream().anyMatch(issue -> issue.field().equals("description")));
    assertTrue(issues.stream().anyMatch(issue -> issue.field().equals("licenseText")));
    assertFalse(issues.stream().anyMatch(issue -> issue.field().equals("label")));
    assertTrue(descriptor.getMetadata().isEmpty());
    verify(store, never()).storeResource(any(), any());
  }

  @Test void publishedVersionUsesTheRemoteUrnAndRecordsTheIntendedEditor() throws Exception {
    checkResourcePublication(false);
  }

  @Test void customLicenseAcceptsEitherUrlOrTextThroughCatalogValidation() {
    var curator = user("curator", CRUDOperation.READ, CRUDOperation.UPDATE_METADATA);
    var revision = ResourceCatalog.Revision.of(descriptor);
    for (var details : List.of(
        Map.of("im:license-url", "https://example.test/terms", "im:license-text", " "),
        Map.of("im:license-text", "Terms for this dataset"),
        Map.of("im:license-url", " ", "im:license-text", " "))) {
      var metadata = JSON.createObjectNode().put("dc:license", "custom").put("im:usage", "open");
      details.forEach(metadata::put);
      ObjectNode draft = JSON.createObjectNode().set("metadata", metadata);
      var issues = provider.validateCatalogResource(URN,
          new ResourceCatalog.ValidationEdit(revision, null, draft, null), curator);
      var expected = details.values().stream().allMatch(String::isBlank) ? List.of("licenseText") : List.of();
      assertEquals(expected, issues.stream()
          .filter(issue -> issue.section() == ResourceCatalogValidator.Section.LICENSE)
          .map(ResourceCatalogValidator.Issue::field).toList());
    }
    verify(store, never()).storeResource(any(), any());
  }

  @Test void validatesTheSavedRevisionOnceWithoutWritesWhenValidityIsUnchanged() {
    var curator = user("curator", CRUDOperation.READ, CRUDOperation.UPDATE_METADATA);
    descriptor.setAdapterType("table");
    descriptor.getMetadata().put("im:license-url", "https://example.test/legacy-terms");
    descriptor.getMetadata().put("im:usage", "open");
    status.setEditorValid(false);
    var registry = mock(ComponentRegistry.class);
    var adapter = mock(Adapter.class);
    doReturn(registry).when(provider).getComponentRegistry();
    when(registry.getAdapter("table", Version.ANY_VERSION, curator)).thenReturn(adapter);

    var issues = provider.validateCatalogResource(URN, new ResourceCatalog.ValidationEdit(
        ResourceCatalog.Revision.of(descriptor), null, JSON.createObjectNode(), null), curator);

    assertTrue(issues.stream().anyMatch(issue -> issue.field().equals("label")));
    assertFalse(issues.stream().anyMatch(issue -> issue.section() == ResourceCatalogValidator.Section.LICENSE));
    verify(store).getResource(URN, Version.ANY_VERSION);
    verify(registry).getAdapter("table", Version.ANY_VERSION, curator);
    verify(adapter).getParameters();
    verifyNoMoreInteractions(adapter);
    verify(store, never()).recordEditorValidity(anyString(), anyBoolean());
    verify(store, never()).storeResource(any(), any());
  }

  @Test void editorPublicationStartsResourceReviewWithAnExistingDefaultConfiguration() throws Exception {
    checkResourcePublication(true);
  }

  private void checkResourcePublication(boolean editor) throws Exception {
    var owner = editor ? user("owner", CRUDOperation.ADMINISTER) : user("owner", CRUDOperation.READ);
    var workspaces = mock(WorkspaceManager.class);
    var configuration = new ResourcesConfiguration();
    assertEquals("resource-review", configuration.getPublicationReviewWorkflow());
    configuration.setPublicationReviewWorkflow("asset-review");
    when(workspaces.getConfiguration()).thenReturn(configuration);
    var workspaceField = ResourcesProvider.class.getDeclaredField("workspaceManager");
    workspaceField.setAccessible(true);
    workspaceField.set(provider, workspaces);
    var workflowManager = mock(WorkflowManager.class);
    var workflowField = ResourcesProvider.class.getDeclaredField("workflowManager");
    workflowField.setAccessible(true);
    workflowField.set(provider, workflowManager);
    when(owner.getUser().isAuthenticated()).thenReturn(true);
    var hostingScope = mock(org.integratedmodelling.klab.api.scope.ServiceScope.class);
    when(hostingScope.getIdentity()).thenReturn(mock(org.integratedmodelling.klab.api.identities.PartnerIdentity.class));
    doReturn(hostingScope).when(provider).serviceScope();
    doReturn(false).when(provider).isLocal();
    doReturn("public-service").when(provider).serviceName();
    when(provider.getServiceConfiguration().getPermissions())
        .thenReturn(Map.of(CRUDOperation.CREATE, ResourcePrivileges.create("owner")));
    var registry = mock(ComponentRegistry.class);
    var adapter = mock(Adapter.class);
    doReturn(registry).when(provider).getComponentRegistry();
    when(registry.getAdapter("table", Version.ANY_VERSION, owner)).thenReturn(adapter);
    var manager = ResourcesProvider.class.getDeclaredField("resourceManager");
    manager.setAccessible(true);
    manager.set(provider, new ResourceManager(store, provider));
    when(store.storeResource(any(), any())).thenReturn(true);
    descriptor.setAdapterType("table");
    descriptor.getMetadata().put(org.integratedmodelling.klab.api.services.ResourcesService.INTENDED_EDITOR_METADATA, "editor");
    var results = provider.submit(descriptor,
        org.integratedmodelling.klab.api.services.ResourcesService.SubmissionMode.PUBLISH, owner);

    String authoritativeUrn = org.integratedmodelling.klab.api.services.ResourcesService.publicationUrn(URN, "public-service");
    assertEquals(authoritativeUrn, results.getFirst().getResources().getFirst().getResourceUrn());
    var persisted = org.mockito.ArgumentCaptor.forClass(ResourceInfo.class);
    verify(store).storeResource(eq(descriptor), persisted.capture());
    assertEquals(ResourceInfo.Stage.REVIEWING, persisted.getValue().getStage());
    assertEquals(Boolean.FALSE, persisted.getValue().getEditorValid());
    assertEquals(1, persisted.getValue().getReviewStatus());
    assertEquals(Set.of("editor", "owner"), persisted.getValue().getRights().getAllowedUsers());
    verify(adapter).hasValidator(ResourceAdapter.Validator.LifecyclePhase.PostPublication);
    if (editor) {
      var initial = org.mockito.ArgumentCaptor.forClass(Flow.State.class);
      verify(workflowManager).createFlow(eq("resource-review"), initial.capture(), eq(owner));
      assertEquals(authoritativeUrn, initial.getValue().getAssetUrn());
      assertEquals("editing", initial.getValue().getSchemaId());
    } else {
      verify(workflowManager).resourcePublished(authoritativeUrn);
      verifyNoMoreInteractions(workflowManager);
    }
  }

  @Test void metadataOnlyWriteCannotEditTheDescriptorAndAnOldRevisionCannotDelete() throws Exception {
    useCatalog(store, new WorkflowManager(store));
    var reader = user("reader", CRUDOperation.READ);
    var curator = user("curator", CRUDOperation.READ, CRUDOperation.UPDATE_METADATA);
    var administrator = user("administrator", CRUDOperation.ADMINISTER);
    var revision = ResourceCatalog.Revision.of(descriptor);
    var metadata = edit(revision, "{\"metadata\":{\"dc:label\":\"Discharge\",\"confidence\":0.95}}");
    assertThrows(KlabResourceAccessException.class, () -> provider.saveCatalogResource(URN, metadata, List.of(), reader));
    assertThrows(KlabResourceAccessException.class, () -> provider.saveCatalogResource(URN,
        edit(revision, "{\"metadata\":{},\"adapterType\":\"different\"}"), List.of(), curator));
    verify(store, never()).storeResource(any(), any());
    when(store.storeResource(descriptor, status)).thenReturn(true);
    status.setEditorValid(true);
    provider.saveCatalogResource(URN, metadata, List.of(), curator);
    assertEquals(Boolean.FALSE, status.getEditorValid());
    assertEquals(Map.of("dc:label", "Discharge", "confidence", 0.95), Map.copyOf(descriptor.getMetadata()));
    assertEquals(Version.create("1.0.0"), descriptor.getVersion());
    assertThrows(ConcurrentModificationException.class, () -> provider.deleteCatalogResource(URN, revision, administrator));
    assertThrows(KlabResourceAccessException.class,
        () -> provider.deleteCatalogResource(URN, ResourceCatalog.Revision.of(descriptor), reader));
    verify(store, never()).listFlowsForAssets(any());
    when(store.removeCatalogResource(URN)).thenReturn(true);
    provider.deleteCatalogResource(URN, ResourceCatalog.Revision.of(descriptor), administrator);
    verify(store).removeCatalogResource(URN);
    verify(store).listFlowsForAssets(Set.of(URN));
    verify(store, never()).listFlows();
  }

  @Test void startupChecksDistinctTargetsInBatchesBeforeDeletingAnything() throws Exception {
    var db = mock(ResourceDatabase.class);
    ResourceDatabase.Repository<FlowImpl> flows = mock();
    ResourceDatabase.Repository<ResourceImpl> resources = mock();
    when(db.repository(any())).thenAnswer(call -> {
      org.dizitart.no2.repository.EntityDecorator<?> entity = call.getArgument(0);
      return switch (entity.getEntityName()) {
        case "workflowFlows" -> flows;
        case "resources" -> resources;
        default -> mock(ResourceDatabase.Repository.class);
      };
    });
    doAnswer(call -> {
      ResourceDatabase.Visitor<FlowImpl> visitor = call.getArgument(0);
      for (int i = 0; i < 502; i++) {
        var flow = new FlowImpl();
        flow.setId("review-" + i);
        flow.setAssetType(KnowledgeClass.RESOURCE);
        flow.setAssetUrn(URN + (i % 501));
        visitor.accept(flow);
      }
      return null;
    }).when(flows).visit(any());
    when(resources.existingIds(any())).thenReturn(Set.of()).thenThrow(new IllegalStateException("Offline"));
    var box = spy(new ResourcesKBox(db, false, null));
    var manager = new WorkflowManager(box);
    assertThrows(IllegalStateException.class, () -> manager.removeOrphanedFlows(flow -> false));
    verify(flows).visit(any());
    verify(resources).existingIds(argThat(ids -> ids.size() == 500));
    verify(resources).existingIds(argThat(ids -> ids.size() == 1));
    verifyNoMoreInteractions(resources);
    verify(box, never()).deleteFlow(anyString());
  }

  @Test void startupRemovesLegacyOrphansOnceAndPreservesLiveAndClosedReviews(@TempDir Path home) {
    var database = home.resolve("resources.db");
    try (var box = new ResourcesKBox(new NitriteResourceDatabase(database), false, ResourceIndexer::create)) {
      assertTrue(box.storeResource(descriptor, status));
      var flow = new FlowImpl();
      flow.setWorkflowId("resource-review");
      flow.setWorkflowVersion("1.0");
      flow.setAssetType(KnowledgeClass.RESOURCE);
      flow.setAssetUrn(URN);
      flow.setId("orphan");
      var stage = Flow.State.create();
      stage.setId("editing");
      var attachment = new FlowImpl.AttachmentImpl();
      attachment.setId("evidence");
      stage.getAttachments().add(attachment);
      flow.getStates().put(stage.getId(), stage);
      assertTrue(box.putFlow(flow));
      assertTrue(box.putWorkflowAttachment("evidence", "orphan", "editing", new byte[] {1}));
      flow.getStates().clear();
      flow.setId("other-orphan");
      assertTrue(box.putFlow(flow));
      flow.setId("history");
      flow.setStatus(Flow.Status.CLOSED);
      assertTrue(box.putFlow(flow));
      flow.setId("project");
      flow.setAssetType(KnowledgeClass.PROJECT);
      flow.setStatus(Flow.Status.ACTIVE);
      assertTrue(box.putFlow(flow));
      // Reproduce the old catalog deletion path, bypassing the provider.
      assertTrue(box.removeCatalogResource(URN));
      descriptor.setUrn(URN + "-live");
      assertTrue(box.putResource(descriptor)); // no status or search visibility required
      flow.setAssetType(KnowledgeClass.RESOURCE);
      flow.setId("live");
      flow.setAssetUrn(descriptor.getUrn());
      assertTrue(box.putFlow(flow));
      flow.setId("versioned");
      flow.setAssetUrn(descriptor.getUrn() + "@1.0.0");
      assertTrue(box.putFlow(flow));
    }

    for (int startup = 0; startup < 2; startup++) {
      try (var box = spy(new ResourcesKBox(new NitriteResourceDatabase(database), false, ResourceIndexer::create))) {
        var workflows = new WorkflowManager(box);
        assertEquals(startup == 0 ? 2 : 0, workflows.removeOrphanedFlows(flow -> false));
        verify(box).orphanedFlows(any());
        verify(box, never()).listResourcesUrns();
        verify(box, never()).getResource(anyString(), any());
        verify(box, times(startup == 0 ? 2 : 0)).deleteFlow(anyString());
        assertNull(box.getFlow("orphan"));
        assertNull(box.getFlow("other-orphan"));
        assertNull(box.getWorkflowAttachment("evidence"));
        assertNull(box.getStatus(URN, null));
        for (var id : List.of("history", "project", "live", "versioned")) assertNotNull(box.getFlow(id));
      }
    }
  }

  @Test void catalogDeletionRemovesOnlyOpenResourceReviewsAndTheirAttachments(@TempDir Path home)
      throws Exception {
    var admin = user("administrator", CRUDOperation.ADMINISTER);
    when(admin.getUser().isAuthenticated()).thenReturn(true);
    doReturn(true).when(provider).resourceReviewEnabled();
    var database = home.resolve("resources.db");
    String reviewId, attachmentId;
    try (var box = spy(new ResourcesKBox(new NitriteResourceDatabase(database), false, ResourceIndexer::create))) {
      useCatalog(box, new WorkflowManager(box));
      assertTrue(box.storeResource(descriptor, status));
      var initial = Flow.State.create();
      initial.setSchemaId("editing");
      initial.setAssetType(KnowledgeClass.RESOURCE);
      initial.setAssetUrn(URN);
      var review = provider.createFlow("resource-review", initial, admin);
      reviewId = review.getId();
      var upload = Flow.AttachmentUpload.create();
      upload.setType("supporting-material");
      upload.setFileName("notes.txt");
      upload.setMediaType("text/plain");
      upload.setContent(new byte[] {1, 2, 3});
      attachmentId = provider.addFlowAttachment(reviewId, initial.getId(), upload, admin).getId();
      assertEquals(ResourceInfo.Stage.REVIEWING, box.getStatus(URN, null).getStage());

      // Older catalogs can contain multiple open flows, including ones missing from the summary.
      var copy = box.getFlow(reviewId);
      copy.getStates().values().forEach(state -> state.getAttachments().clear());
      copy.setId("legacy");
      assertTrue(box.putFlow(copy));
      copy.setId("history");
      copy.setStatus(Flow.Status.CLOSED);
      assertTrue(box.putFlow(copy));
      copy.setId("different-type");
      copy.setStatus(Flow.Status.ACTIVE);
      copy.setAssetType(KnowledgeClass.PROJECT);
      assertTrue(box.putFlow(copy));
      copy.setId("another-resource");
      copy.setAssetUrn(URN + "-other");
      copy.setAssetType(KnowledgeClass.RESOURCE);
      assertTrue(box.putFlow(copy));

      var revision = ResourceCatalog.Revision.of(descriptor);
      useCatalog(box, new WorkflowManager(box, new WorkflowStageLifecycleHandler() {
        @Override public void beforeStageDeleted(Context context) {
          throw new IllegalStateException("Deletion veto");
        }
      }));
      assertThrows(KlabIllegalStateException.class, () -> provider.deleteCatalogResource(URN, revision, admin));
      verify(box, never()).deleteFlow(anyString());
      verify(box, never()).removeCatalogResource(anyString());

      useCatalog(box, new WorkflowManager(box));
      doReturn(false).doCallRealMethod().when(box).removeCatalogResource(URN);
      assertTrue(org.integratedmodelling.common.utils.Utils.Notifications.hasErrors(
          provider.deleteCatalogResource(URN, revision, admin).getNotifications()));
      assertNotNull(box.getFlow(reviewId));
      assertNotNull(box.getFlow("legacy"));
      assertArrayEquals(upload.getContent(), box.getWorkflowAttachment(attachmentId));
      clearInvocations(box);
      provider.deleteCatalogResource(URN, revision, admin);
      verify(box).listFlowsForAssets(Set.of(URN));
      verify(box, never()).listFlows();
      verify(box, never()).putStatus(any());
      var workspaceField = ResourcesProvider.class.getDeclaredField("workspaceManager");
      workspaceField.setAccessible(true);
      workspaceField.set(provider, mock(WorkspaceManager.class));
      assertThrows(KlabIllegalStateException.class, () -> provider.reopenFlow("history", admin));
    }
    try (var box = new ResourcesKBox(new NitriteResourceDatabase(database), false, ResourceIndexer::create)) {
      assertNull(box.getStatus(URN, null));
      assertNull(box.getResource(URN, Version.ANY_VERSION));
      assertNull(box.getFlow(reviewId));
      assertNull(box.getFlow("legacy"));
      assertNull(box.getWorkflowAttachment(attachmentId));
      assertNotNull(box.getFlow("history"));
      assertNotNull(box.getFlow("different-type"));
      assertNotNull(box.getFlow("another-resource"));
    }
  }

  @Test void malformedDraftFieldsReportEditorLocationsAndDoNotWrite() throws Exception {
    var administrator = user("administrator", CRUDOperation.ADMINISTER);
    var fields = (ObjectNode) JSON.readTree("""
        {"type":"UNKNOWN","geometry":123,
         "attributes":[{"name":"flow","type":"UNKNOWN"}],
         "inputs":[{"name":"","type":"NUMBER"}]}""");
    var issues = provider.validateCatalogResource(URN,
        new ResourceCatalog.ValidationEdit(ResourceCatalog.Revision.of(descriptor), null, fields, null),
        administrator);
    assertEquals(List.of("type", "geometry", "attributes.0.type", "inputs.0.name"),
        issues.stream().map(ResourceCatalogValidator.Issue::field).toList());
    verify(store, never()).storeResource(any(), any());
  }

  @Test void descriptorPatchUsesOrdinaryJsonAndKeepsServerOwnedFields() throws Exception {
    var patch = edit(ResourceCatalog.Revision.of(descriptor), """
        {"geometry":"S2","parameters":{"interpolate":true},
         "outputs":[{"name":"flow","type":"NUMBER","index":0,"key":false,"optional":false}],
         "codelists":["water.status"],"annotations":[{"#name":"test","value":12}]}""");
    ResourceCatalog.apply(descriptor, patch.fields());
    assertEquals(URN, descriptor.getUrn());
    assertEquals("S2", descriptor.getGeometry().encode());
    assertEquals(true, descriptor.getParameters().get("interpolate"));
    assertEquals("flow", descriptor.getOutputs().getFirst().getName());
    assertEquals("test", descriptor.getAnnotations().getFirst().getName());
    assertThrows(KlabIllegalArgumentException.class,
        () -> ResourceCatalog.apply(descriptor, (ObjectNode) JSON.readTree("{\"urn\":\"elsewhere\"}")));
  }

  @Test void invocationTypeUsesConfiguredDescriptorAndLeavesDefaultIntact() {
    var caller = user("reader", CRUDOperation.READ);
    var registry = mock(ComponentRegistry.class);
    var adapter = mock(Adapter.class);
    doReturn(registry).when(provider).getComponentRegistry();
    when(registry.getAdapter("table", Version.ANY_VERSION, caller)).thenReturn(adapter);
    when(adapter.hasInvocationType()).thenReturn(true);
    when(store.getResource(URN, Version.ANY_VERSION)).thenAnswer(call ->
        Resource.builder(URN).withAdapterType("table").withType(Artifact.Type.NUMBER)
            .withParameter("schema", "stations").build());
    when(adapter.resourceType(any(Resource.class), same(caller))).thenAnswer(call -> {
      Resource resource = call.getArgument(0);
      assertEquals("stations", resource.getParameters().get("schema"));
      assertEquals("stations", Urn.of(resource.getUrn()).getParameters().get("profile"));
      return Artifact.Type.OBJECT;
    });
    var invocation = URN + "#profile=stations";
    var selected = provider.retrieve(invocation, Resource.class, caller);
    assertEquals(invocation, selected.getUrn());
    assertEquals(Artifact.Type.OBJECT, selected.getType());
    assertEquals(Artifact.Type.NUMBER, provider.retrieve(URN, Resource.class, caller).getType());
    verify(adapter, times(1)).resourceType(any(Resource.class), same(caller));
    verify(store, times(2)).getResource(URN, Version.ANY_VERSION);
    verify(registry, times(1)).getAdapter("table", Version.ANY_VERSION, caller);
  }

  @Test void parameterMapsUseTheRequestedAdapterVersionAndNeverGuessOnFailure() {
    var caller = user("reader", CRUDOperation.READ);
    var registry = mock(ComponentRegistry.class);
    var adapter = mock(Adapter.class);
    doReturn(registry).when(provider).getComponentRegistry();
    when(registry.getAdapter("table", Version.create("1.2.3"), caller)).thenReturn(adapter);
    when(store.getResource(URN, Version.ANY_VERSION)).thenAnswer(call ->
        Resource.builder(URN).withAdapterType("table@1.2.3").withType(Artifact.Type.NUMBER).build());
    var urn = Urn.of(URN);
    urn.getParameters().put("profile", "station & sample");
    var invocation = urn.toInvocationString();
    assertEquals(Artifact.Type.NUMBER, provider.retrieve(invocation, Resource.class, caller).getType());
    verify(adapter, never()).resourceType(any(Resource.class), any());
    when(adapter.hasInvocationType()).thenReturn(true);
    when(adapter.resourceType(any(Resource.class), same(caller))).thenAnswer(call -> {
      Resource resource = call.getArgument(0);
      assertEquals("station & sample", Urn.of(resource.getUrn()).getParameters().get("profile"));
      throw new IllegalArgumentException("Invalid profile");
    });
    assertThrows(IllegalArgumentException.class, () -> provider.retrieve(invocation, Resource.class, caller));
    verify(store, never()).storeResource(any(), any());
  }

  @Test void administratorSaveRunsTheAdapterAdmissionOnceAndKeepsThePreviousVersion() throws Exception {
    var administrator = user("administrator", CRUDOperation.ADMINISTER);
    descriptor.setAdapterType("table");
    when(store.getResource(URN, Version.ANY_VERSION)).thenAnswer(invocation -> {
      var copy = new ResourceImpl();
      copy.setUrn(URN);
      copy.setVersion(descriptor.getVersion());
      copy.setAdapterType(descriptor.getAdapterType());
      copy.setType(org.integratedmodelling.klab.api.knowledge.Artifact.Type.NUMBER);
      copy.getMetadata().putAll(Map.of(
          "dc:label", "Flow", "dc:description", "Observed river flow", "dc:originator", "Survey team",
          "dc:contact", "survey@example.test", "dc:license", "CC-BY-4.0", "im:usage", "open"));
      copy.setTimestamp(descriptor.getTimestamp());
      return copy;
    });
    var registry = mock(ComponentRegistry.class);
    var adapter = mock(Adapter.class);
    doReturn(registry).when(provider).getComponentRegistry();
    when(registry.getAdapter("table", Version.ANY_VERSION, administrator)).thenReturn(adapter);
    var manager = ResourcesProvider.class.getDeclaredField("resourceManager");
    manager.setAccessible(true);
    manager.set(provider, new ResourceManager(store, provider));
    when(store.storeResource(any(), any())).thenReturn(true);
    var edit = new ResourceCatalog.Edit(ResourceCatalog.Revision.of(descriptor), "1.0.1", false,
        (ObjectNode) JSON.readTree("{\"geometry\":\"S2\"}"), null);

    var result = provider.saveCatalogResource(URN, edit, List.of(), administrator);

    assertEquals(1, result.getResources().size());
    verify(adapter, times(1)).hasValidator(ResourceAdapter.Validator.LifecyclePhase.LocalImport);
    var saved = org.mockito.ArgumentCaptor.forClass(ResourceImpl.class);
    verify(store).storeResource(saved.capture(), eq(status));
    assertEquals(Version.create("1.0.1"), saved.getValue().getVersion());
    assertEquals("S2", saved.getValue().getGeometry().encode());
    assertEquals(Version.create("1.0.0"), saved.getValue().getHistory().getFirst().getVersion());
    assertNull(saved.getValue().getHistory().getFirst().getGeometry());
    assertEquals("owner", status.getOwner());
    assertEquals(Boolean.TRUE, status.getEditorValid());
  }

  @Test void dataflowAttachmentsSurviveEditsAndRollback(@TempDir Path directory) throws Exception {
    var original = new ResourceImpl();
    var source = "// río";
    original.getParameters().put(DataflowAdapter.SOURCE, source);
    try (var staged = new ResourceCatalogFiles()) {
      staged.dataflow(original, null, source, directory);
      staged.commit();
    }
    var file = original.getLocalFiles().getFirst();
    var next = new ResourceImpl();
    var note = directory.resolve("notes.txt").toFile();
    next.setLocalFiles(List.of(file, note));
    try (var staged = new ResourceCatalogFiles()) {
      staged.dataflow(next, original, source, directory);
      assertEquals(List.of(note, file), next.getLocalFiles());
      staged.commit();
    }
    Path replacement;
    try (var staged = new ResourceCatalogFiles()) {
      staged.dataflow(next, original, source + " edited", directory);
      replacement = next.getLocalFiles().getLast().toPath();
      assertEquals(source + " edited", Files.readString(replacement));
    }
    assertFalse(Files.exists(replacement));
    assertEquals(source, Files.readString(file.toPath()));
  }

  @Test void attachmentsStayInTheManagedDirectoryAndRollbackOnFailure(@TempDir Path directory) throws Exception {
    var previous = new File("previous.csv");
    descriptor.getLocalFiles().add(previous);
    var upload = new ResourceCatalog.Upload("discharge.csv", () -> new ByteArrayInputStream(new byte[] {1, 2}));

    Path stagedPath;
    try (var staged = new ResourceCatalogFiles()) {
      staged.apply(descriptor, List.of(), List.of(upload), directory);
      stagedPath = descriptor.getLocalFiles().getFirst().toPath();
      assertTrue(stagedPath.startsWith(directory));
      assertArrayEquals(new byte[] {1, 2}, Files.readAllBytes(stagedPath));
    }
    assertFalse(Files.exists(stagedPath));
    try (var staged = new ResourceCatalogFiles()) {
      assertThrows(KlabIllegalArgumentException.class, () -> staged.apply(descriptor, List.of(),
          List.of(new ResourceCatalog.Upload("../outside.csv", upload.content())), directory));
    }
    assertFalse(Files.exists(directory.getParent().resolve("outside.csv")));
    try (var staged = new ResourceCatalogFiles()) {
      staged.apply(descriptor, List.of(), List.of(upload), directory);
      staged.commit();
    }
    assertArrayEquals(new byte[] {1, 2}, Files.readAllBytes(descriptor.getLocalFiles().getFirst().toPath()));
  }

  private static ResourceCatalog.Edit edit(ResourceCatalog.Revision revision, String fields) throws Exception {
    return new ResourceCatalog.Edit(revision, null, false, (ObjectNode) JSON.readTree(fields), null);
  }

  private static ServiceUserScope user(String name, CRUDOperation... permissions) {
    var scope = mock(ServiceUserScope.class);
    var identity = mock(UserIdentity.class);
    when(scope.getUser()).thenReturn(identity);
    when(identity.getUsername()).thenReturn(name);
    when(identity.getGroups()).thenReturn(List.of());
    for (var permission : permissions) when(scope.isAuthorized(permission)).thenReturn(true);
    return scope;
  }

  @Test void addingLicensesRequiresServiceCreationAccessAndProtectsExistingEntries(@TempDir Path directory) {
    var reader = user("curator", CRUDOperation.READ, CRUDOperation.UPDATE_METADATA);
    var creator = user("creator", CRUDOperation.CREATE);
    var catalog = new ResourceLicensePresets(directory.resolve("licenses.json"));
    doReturn(catalog).when(provider).resourceLicensePresets();
    var preset = new ResourceLicensePresets.Preset("SURVEY-1.0", "Survey license",
        "https://example.test/survey-terms", "open");
    assertFalse(provider.canAddResourceLicense(reader));
    assertThrows(KlabResourceAccessException.class, () -> provider.addResourceLicense(preset, reader));
    assertTrue(provider.canAddResourceLicense(creator));
    assertEquals(preset, provider.addResourceLicense(preset, creator));
    var conflict = new ResourceLicensePresets.Preset("survey-1.0", "Changed terms",
        "https://example.test/other-terms", "restricted");
    assertThrows(ConcurrentModificationException.class, () -> provider.addResourceLicense(conflict, creator));
    var invalid = new ResourceLicensePresets.Preset("OTHER-1.0", "Other terms", "file:///terms", "open");
    assertThrows(KlabIllegalArgumentException.class, () -> provider.addResourceLicense(invalid, creator));
    assertEquals(preset, catalog.entries().getLast());
  }
}
