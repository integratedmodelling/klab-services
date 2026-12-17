package org.integratedmodelling.resources.server.controllers;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.net.URI;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.integratedmodelling.common.services.client.ResourcesClient;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.authentication.CustomProperty;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resources.PublicationCoordinates;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.resources.ResourcesKBox;
import org.integratedmodelling.klab.rest.GroupImpl;
import org.integratedmodelling.klab.rest.ServiceReference;
import org.integratedmodelling.klab.services.resources.ResourceCatalog;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;
import org.integratedmodelling.resources.server.ResourcesServer;
import org.junit.jupiter.api.Test;

class CatalogPublicationTest {
  private static final String URN = "local:staging:water:flow";
  private static final String REMOTE_URN = "shared:hydrology:surface.water:river-flow_2";
  private static final ResourceCatalog.Revision REVISION = new ResourceCatalog.Revision("1.0.0", 10);

  private static final PublicationCoordinates COORDINATES =
      new PublicationCoordinates("hydrology", "surface.water", "river-flow_2");

  private final ResourcesServer server = mock(ResourcesServer.class);
  private final ResourcesProvider local = mock(ResourcesProvider.class);
  private final UserScope scope = mock(UserScope.class);
  private final CatalogPublication publication = new CatalogPublication(server);

  @Test void refusesPublicationFromAServiceWithoutUserCertificateAuthentication() {
    when(server.klabService()).thenReturn(local);
    assertThrows(KlabResourceAccessException.class, () -> publication.targets(URN, scope));
    assertThrows(KlabResourceAccessException.class, () -> publication.publish(
        URN, new CatalogPublication.Request(REVISION, "advertised", "editor", COORDINATES), scope));
    verify(server, never()).publicationServiceReferences();
  }

  @Test void usesTheCallersScopeAndRecordsAuthorityOnlyAfterRemoteAcceptance() throws Exception {
    when(server.klabService()).thenReturn(local);
    var user = mock(UserIdentity.class);
    when(scope.getUser()).thenReturn(user);
    when(user.isAuthenticated()).thenReturn(true);
    when(user.getUsername()).thenReturn("owner");
    when(local.isUserCertificateAuthenticated()).thenReturn(true);
    when(local.getResourcesKbox()).thenReturn(mock(ResourcesKBox.class));

    var detail = mock(ResourceCatalog.Detail.class);
    when(local.catalogResource(URN, scope)).thenReturn(detail);
    when(detail.canPublish()).thenReturn(true);
    when(detail.revision()).thenReturn(REVISION);

    var url = URI.create("https://198.51.100.27/resources").toURL();
    var advertised = new ServiceReference();
    advertised.setId("advertised");
    advertised.setIdentityType(KlabService.Type.RESOURCES);
    advertised.setUrls(List.of(url));
    when(server.publicationServiceReferences()).thenReturn(List.of(advertised));
    assertThrows(KlabIllegalArgumentException.class, () -> publication.publish(
        URN, new CatalogPublication.Request(REVISION, "https://other.example.test", "editor", COORDINATES), scope));

    var remote = mock(ResourcesClient.class);
    var caps = mock(ResourcesService.Capabilities.class);
    when(remote.capabilities(scope)).thenReturn(caps);
    when(caps.getServiceId()).thenReturn("shared-id");
    when(caps.getServiceName()).thenReturn("shared");
    when(caps.isResourcePublicationAllowed()).thenReturn(true);
    when(caps.getPermissions()).thenReturn(Set.of(CRUDOperation.CREATE));

    var saved = new ResourceImpl();
    saved.setUrn(REMOTE_URN);
    when(local.prepareCatalogPublication(URN, REVISION, REMOTE_URN, scope)).thenReturn(saved);
    when(local.markPublished(URN, "shared-id", REMOTE_URN, scope)).thenReturn(true);
    var accepted = new ResourceSet.Resource();
    accepted.setResourceUrn(REMOTE_URN);
    accepted.setKnowledgeClass(KnowledgeClass.RESOURCE);
    var acknowledged = new ResourceSet();
    acknowledged.getResources().add(accepted);
    when(remote.submit(saved, ResourcesService.SubmissionMode.PUBLISH, scope))
        .thenReturn(List.of(ResourceSet.empty(Notification.error("Rejected"))))
        .thenReturn(List.of(acknowledged));

    try (var transport = mockStatic(ResourcesClient.class)) {
      transport.when(() -> ResourcesClient.withPublicationClient(eq(url), eq(scope), any()))
          .thenAnswer(call -> call.<Function<ResourcesClient, ?>>getArgument(2).apply(remote));
      assertEquals(List.of(new CatalogPublication.Target("advertised", "shared", "shared", null)), publication.targets(URN, scope));
      var group = new GroupImpl();
      group.setName("editors");
      group.setCustomProperties(List.of(
          property("workflow.roles", "EDITOR"),
          property("workflow.permitted", "another-workflow")));
      when(user.getGroups()).thenReturn(Set.of(group));
      assertNull(publication.targets(URN, scope).getFirst().defaultEditor());
      group.setCustomProperties(List.of(
          property("workflow.roles", "EDITOR"),
          property("workflow.permitted", "urn:klab:workflow:resource-review@1.0")));
      assertEquals("owner", publication.targets(URN, scope).getFirst().defaultEditor());
      assertThrows(KlabIllegalArgumentException.class, () -> publication.publish(
          URN, new CatalogPublication.Request(REVISION, "advertised", "", COORDINATES), scope));
      for (var invalid : List.of(
          new PublicationCoordinates("staging", "water", "flow"),
          new PublicationCoordinates("", "water", "flow"),
          new PublicationCoordinates("hydrology", "water:levels", "flow"),
          new PublicationCoordinates("hydrology", "water", "flow#other"),
          new PublicationCoordinates("hydrology", "water", "flow "))) {
        assertThrows(KlabIllegalArgumentException.class, () -> publication.publish(
            URN, new CatalogPublication.Request(REVISION, "advertised", "editor", invalid), scope));
      }
      verify(remote, never()).submit(any(), any(), any());
      var request = new CatalogPublication.Request(REVISION, "advertised", "editor", COORDINATES);
      assertThrows(KlabIllegalArgumentException.class, () -> publication.publish(URN, request, scope));
      verify(local, never()).markPublished(anyString(), anyString(), anyString(), any());
      assertEquals(new CatalogPublication.Accepted("shared", REMOTE_URN), publication.publish(URN, request, scope));
      assertEquals("editor", saved.getMetadata().get(ResourcesService.INTENDED_EDITOR_METADATA));
      verify(local).markPublished(URN, "shared-id", REMOTE_URN, scope);
    }
  }

  private static CustomProperty property(String key, String value) {
    var property = new CustomProperty();
    property.setKey(key);
    property.setValue(value);
    return property;
  }
}
