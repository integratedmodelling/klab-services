package org.integratedmodelling.klab.services.resources.library;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LegacyResourceImportTest {
  @TempDir Path directory;

  @Test
  void nullMissingAndEmptyAdapterProduceAnErrorWithoutCallingTheService() throws Exception {
    var service = mock(ResourcesProvider.class);
    var scope = mock(UserScope.class);
    for (var adapter : new String[] {", \"adapterType\": null", "", ", \"adapterType\": \"\""}) {
      var file = directory.resolve("resource.json");
      Files.writeString(file, "{\"urn\":\"legacy:item\",\"type\":\"NUMBER\","
          + "\"geometry\":\"*\",\"version\":\"0.0.1\"" + adapter + "}");
      var result = ResourcesLibrary.importLegacyResource(file.toFile(), service, scope);
      assertNotNull(result);
      assertTrue(result.getNotifications().stream().anyMatch(notification ->
          notification.getLevel() == Notification.Level.Error
              && notification.getMessage().contains("adapterType")));
    }
    verifyNoInteractions(service);
  }

  @Test
  void validManifestUsesIdempotentIngestionAndPreservesActualSourceUrn() throws Exception {
    var service = mock(ResourcesProvider.class);
    var scope = mock(UserScope.class);
    when(service.serviceId()).thenReturn("resources-id");
    var expected = new org.integratedmodelling.klab.api.services.resources.ResourceSet();
    when(service.ingestLegacyResource(any(), eq(scope))).thenReturn(expected);
    var file = directory.resolve("resource.json");
    Files.writeString(file, """
        {"urn":"local:old:namespace:item","type":"NUMBER","geometry":"*",
         "version":"0.0.1","adapterType":"missing-adapter",
         "metadata":{"im:original-urn":"local:unrelated:namespace:item"}}
        """);

    assertSame(expected, ResourcesLibrary.importLegacyResource(file.toFile(), service, scope));
    var resource = org.mockito.ArgumentCaptor.forClass(
        org.integratedmodelling.klab.api.knowledge.Resource.class);
    verify(service).ingestLegacyResource(resource.capture(), eq(scope));
    assertEquals("local:old:namespace:item", resource.getValue().getMetadata().get(
        org.integratedmodelling.klab.api.data.Metadata.IM_ORIGINAL_URN));
    verify(service, never()).ingestResource(any(), any());
  }

  @Test
  void adaptsGeospatialManifestsBeforeAdapterValidation() throws Exception {
    var file = directory.resolve("resource.json");
    var service = mock(ResourcesProvider.class);
    var scope = mock(UserScope.class);
    when(service.serviceId()).thenReturn("resources-id");
    var captured = new java.util.ArrayList<org.integratedmodelling.klab.api.knowledge.Resource>();
    when(service.ingestLegacyResource(any(), eq(scope))).thenAnswer(call -> {
      captured.add(call.getArgument(0));
      return new org.integratedmodelling.klab.api.services.resources.ResourceSet();
    });

    for (String manifest : new String[] {
        """
        {"adapterType":"wfs","type":"OBJECT","parameters":{"wfsIdentifier":"test:sites",
         "serviceUrl":"https://example.test/ows","wfsVersion":"1.0.0","sanitize":true,
         "computeHull":false,"computeUnion":"false","nameAttribute":"LABEL","filter":"GID <> 'ATA'"}}
        """,
        """
        {"adapterType":"stac","type":"NUMBER","parameters":{"cog":"https://example.test/grid.tif",
         "collection":"https://example.test/collections/grid","collectionId":"grid","band":0}}
        """,
        """
        {"adapterType":"stac","type":"NUMBER","parameters":{"cog":"sentinel","asset":"B04",
         "collection":"https://example.test/collections/sentinel","collectionId":"sentinel",
         "s3EndpointUrl":"https://example.test/s3","band":0}}
        """,
        """
        {"adapterType":"wcs","type":"NUMBER","parameters":{"wcsIdentifier":"grid",
         "serviceUrl":"https://example.test/ows","wcsVersion":"2.0.1","noData":255,
         "band":0,"transform":"self/1000"}}
        """}) {
      Files.writeString(file, "{\"urn\":\"local:old:namespace:item\",\"geometry\":\"*\",\"version\":\"0.0.1\","
          + manifest.stripLeading().substring(1));
      assertTrue(ResourcesLibrary.importLegacyResource(file.toFile(), service, scope).getNotifications().isEmpty());
    }

    assertEquals(java.util.Map.of("typeName", "test:sites", "serviceUrl", "https://example.test/ows",
        "wfsVersion", "1.0.0", "nameAttribute", "LABEL", "filter", "GID <> 'ATA'"),
        captured.get(0).getParameters());
    assertEquals("cog", captured.get(1).getAdapterType());
    assertEquals(java.util.Set.of("url", "band"), captured.get(1).getParameters().keySet());
    assertEquals("https://example.test/grid.tif", captured.get(1).getParameters().get("url"));
    assertEquals(0, captured.get(1).getParameters().get("band", Integer.class));
    assertEquals("local:old:namespace:item", captured.get(1).getUrn());
    assertEquals("stac", captured.get(2).getAdapterType());
    var stac = captured.get(2).getParameters();
    assertEquals(java.util.Set.of("asset", "collection", "s3Endpoint", "band"), stac.keySet());
    assertEquals("B04", stac.get("asset"));
    assertEquals("https://example.test/collections/sentinel", stac.get("collection"));
    assertEquals("https://example.test/s3", stac.get("s3Endpoint"));
    assertEquals(0, stac.get("band", Integer.class));
    assertEquals("self/1000", captured.get(3).getParameters().get("transform"));
    assertEquals(255, captured.get(3).getParameters().get("nodata", Integer.class));
    assertFalse(captured.get(3).getParameters().containsKey("noData"));
  }

  @Test
  void malformedJsonProducesAnErrorResultInsteadOfEscapingToTheLanguageService() throws Exception {
    var file = directory.resolve("resource.json");
    Files.writeString(file, "{invalid JSON");
    var result = ResourcesLibrary.importLegacyResource(file.toFile(), null, null);
    assertNotNull(result);
    assertTrue(result.getNotifications().stream().anyMatch(notification ->
        notification.getLevel() == Notification.Level.Error));
  }
}
