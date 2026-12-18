package org.integratedmodelling.klab.services.resources.library;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.integratedmodelling.klab.api.data.Metadata;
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
    when(service.resourceLicensePresets()).thenReturn(new ResourceLicensePresets(directory.resolve("licenses.json")));
    var scope = mock(UserScope.class);
    when(service.serviceId()).thenReturn("resources-id");
    var expected = new org.integratedmodelling.klab.api.services.resources.ResourceSet();
    when(service.ingestLegacyResource(any(), eq(scope))).thenReturn(expected);
    var file = directory.resolve("resource.json");
    Files.writeString(file, """
        {"urn":"local:old:namespace:item","type":"NUMBER","geometry":"*",
         "version":"0.0.1","adapterType":"missing-adapter",
         "metadata":{"im:original-urn":"local:unrelated:namespace:item",
           "dc:title":"Coastal habitats","dc:comment":"Survey of coastal habitats",
           "dc:abstract":"Short abstract","dc:originator":"Survey agency","dc:creator":"Data curator",
           "dc:publisher":"Open data portal","dc:subject":"coasts, habitats",
           "dc:url":"https://example.test/landing","dc:rights":"Attribution required"}}
        """);

    assertSame(expected, ResourcesLibrary.importLegacyResource(file.toFile(), service, scope));
    var resource = org.mockito.ArgumentCaptor.forClass(
        org.integratedmodelling.klab.api.knowledge.Resource.class);
    verify(service).ingestLegacyResource(resource.capture(), eq(scope));
    var metadata = resource.getValue().getMetadata();
    assertEquals("local:old:namespace:item", metadata.get(Metadata.IM_ORIGINAL_URN));
    assertEquals("Coastal habitats", metadata.get(Metadata.DC_LABEL));
    assertEquals("Survey of coastal habitats", metadata.get(Metadata.DC_DESCRIPTION));
    assertEquals("Coastal habitats", metadata.get(Metadata.DC_TITLE));
    assertEquals("Survey of coastal habitats", metadata.get(Metadata.DC_COMMENT));
    assertEquals("Survey agency", metadata.get(Metadata.DC_ORIGINATOR));
    assertEquals("Data curator", metadata.get(Metadata.DC_CREATOR));
    assertEquals("Open data portal", metadata.get(Metadata.DC_PUBLISHER));
    assertEquals("Open data portal", metadata.get("dc:contact"));
    assertEquals("coasts, habitats", metadata.get(Metadata.IM_KEYWORDS));
    assertEquals("https://example.test/landing", metadata.get(Metadata.DC_SOURCE));
    assertEquals("Attribution required", metadata.get(Metadata.DC_RIGHTS));
    assertEquals("Attribution required", metadata.get("im:license-url"));
    assertEquals("custom", metadata.get("dc:license"));
    verify(service, never()).ingestResource(any(), any());
  }

  @Test
  void preservesExplicitMetadataAndFillsBlankFieldsFromFallbacks() throws Exception {
    var file = directory.resolve("resource.json");
    Files.writeString(file, """
        {"urn":"local:old:namespace:item","type":"NUMBER","geometry":"*",
         "version":"0.0.1","adapterType":"missing-adapter",
         "metadata":{"dc:label":"  ","dc:title":"","dc:name":"Legacy name",
           "dc:comment":"Old description","dc:description":"Edited description",
           "dc:url":"https://example.test/landing","dc:source":"Original citation",
           "dc:subject":"legacy keyword","im:keywords":"Edited keyword",
           "dc:creator":"Descriptor author"}}
        """);
    var service = mock(ResourcesProvider.class);
    var scope = mock(UserScope.class);
    when(service.serviceId()).thenReturn("resources-id");
    when(service.ingestLegacyResource(any(), eq(scope)))
        .thenReturn(new org.integratedmodelling.klab.api.services.resources.ResourceSet());

    ResourcesLibrary.importLegacyResource(file.toFile(), service, scope);

    var resource = org.mockito.ArgumentCaptor.forClass(
        org.integratedmodelling.klab.api.knowledge.Resource.class);
    verify(service).ingestLegacyResource(resource.capture(), eq(scope));
    var metadata = resource.getValue().getMetadata();
    assertEquals("Legacy name", metadata.get(Metadata.DC_LABEL));
    assertEquals("Edited description", metadata.get(Metadata.DC_DESCRIPTION));
    assertEquals("Original citation", metadata.get(Metadata.DC_SOURCE));
    assertEquals("Edited keyword", metadata.get(Metadata.IM_KEYWORDS));
    assertEquals("Descriptor author", metadata.get(Metadata.DC_CREATOR));
    assertEquals("Descriptor author", metadata.get(Metadata.DC_ORIGINATOR));
    assertNull(metadata.get("dc:license"));
  }

  @Test
  void importsLicenseDetailsAndKeepsExplicitLicenses() throws Exception {
    var file = directory.resolve("resource.json");
    var service = mock(ResourcesProvider.class);
    when(service.resourceLicensePresets()).thenReturn(new ResourceLicensePresets(directory.resolve("licenses.json")));
    var scope = mock(UserScope.class);
    var imported = new java.util.ArrayList<Metadata>();
    when(service.ingestLegacyResource(any(), eq(scope))).thenAnswer(call -> {
      imported.add(call.<org.integratedmodelling.klab.api.knowledge.Resource>getArgument(0).getMetadata());
      return new org.integratedmodelling.klab.api.services.resources.ResourceSet();
    });

    for (var metadata : new String[] {
        """
        {"dc:originator":"Survey team","dc:contact":"survey@example.test",
         "dc:rights":"  ","im:license-url":"https://example.test/terms","dc:license":" "}
        """,
        """
        {"im:license-text":"Terms for this dataset"}
        """,
        """
        {"dc:license":"CC-BY-4.0","dc:rights":"Attribution required",
         "dc:publisher":"Portal","dc:contact":"survey@example.test"}
        """,
        """
        {"dc:rights":"Usage conditions","im:license-url":"https://example.test/terms"}
        """,
        """
        {"dc:license":"  CC by NC 4.0  ","im:license-url":"https://example.test/terms","im:usage":" "}
        """,
        """
        {"dc:license":"COPERNICUS-12","im:license-url":" ","im:usage":"restricted"}
        """,
        """
        {"dc:license":"CC0-1.0","im:license-url":"https://example.test/dedication","im:usage":"restricted"}
        """,
        """
        {"dc:license":"Dataset-specific terms","dc:rights":"Use by permission"}
        """,
        """
        {"dc:license":"  ","im:license-url":"https://creativecommons.org/licenses/by-nc/4.0/","im:usage":" "}
        """,
        """
        {"im:license-url":"  https://creativecommons.org/licenses/by/4.0  ","im:usage":"restricted"}
        """,
        """
        {"dc:rights":"https://creativecommons.org/publicdomain/zero/1.0/"}
        """,
        """
        {"dc:license":"custom","im:license-url":"https://creativecommons.org/licenses/by/4.0/"}
        """
    }) {
      Files.writeString(file, """
          {"urn":"local:old:namespace:item","type":"NUMBER","geometry":"*",
           "adapterType":"missing-adapter","version":"0.0.1","metadata":%s}
          """.formatted(metadata));
      var result = ResourcesLibrary.importLegacyResource(file.toFile(), service, scope);
      assertTrue(result.getNotifications().isEmpty(), () -> result.getNotifications().toString());
    }

    assertEquals("Survey team", imported.get(0).get(Metadata.DC_CREATOR));
    assertEquals("survey@example.test", imported.get(0).get(Metadata.DC_PUBLISHER));
    assertEquals("https://example.test/terms", imported.get(0).get(Metadata.DC_RIGHTS));
    assertEquals("custom", imported.get(0).get("dc:license"));
    assertNull(imported.get(0).get("im:usage"));
    assertEquals("custom", imported.get(1).get("dc:license"));
    assertNull(imported.get(1).get("im:usage"));
    assertEquals("CC-BY-4.0", imported.get(2).get("dc:license"));
    assertEquals("https://creativecommons.org/licenses/by/4.0/", imported.get(2).get("im:license-url"));
    assertEquals("open", imported.get(2).get("im:usage"));
    assertEquals("Attribution required", imported.get(2).get(Metadata.DC_RIGHTS));
    assertEquals("Portal", imported.get(2).get(Metadata.DC_PUBLISHER));
    assertEquals("Usage conditions", imported.get(3).get(Metadata.DC_RIGHTS));
    assertEquals("https://example.test/terms", imported.get(3).get("im:license-url"));
    assertEquals("  CC by NC 4.0  ", imported.get(4).get("dc:license"));
    assertEquals("https://example.test/terms", imported.get(4).get("im:license-url"));
    assertEquals("restricted", imported.get(4).get("im:usage"));
    assertEquals("https://cds.climate.copernicus.eu/licences/licence-to-use-copernicus-products",
        imported.get(5).get("im:license-url"));
    assertEquals("restricted", imported.get(5).get("im:usage"));
    assertEquals("https://example.test/dedication", imported.get(6).get("im:license-url"));
    assertEquals("restricted", imported.get(6).get("im:usage"));
    assertEquals("Dataset-specific terms", imported.get(7).get("dc:license"));
    assertNull(imported.get(7).get("im:license-url"));
    assertNull(imported.get(7).get("im:usage"));
    assertEquals("CC-BY-NC-4.0", imported.get(8).get("dc:license"));
    assertEquals("https://creativecommons.org/licenses/by-nc/4.0/", imported.get(8).get("im:license-url"));
    assertEquals("restricted", imported.get(8).get("im:usage"));
    assertEquals("CC-BY-4.0", imported.get(9).get("dc:license"));
    assertEquals("  https://creativecommons.org/licenses/by/4.0  ", imported.get(9).get("im:license-url"));
    assertEquals("restricted", imported.get(9).get("im:usage"));
    assertEquals("CC0-1.0", imported.get(10).get("dc:license"));
    assertEquals("https://creativecommons.org/publicdomain/zero/1.0/", imported.get(10).get("im:license-url"));
    assertEquals("open", imported.get(10).get("im:usage"));
    assertEquals("custom", imported.get(11).get("dc:license"));
    assertNull(imported.get(11).get("im:usage"));
    verify(service, times(12)).ingestLegacyResource(any(), eq(scope));
    verify(service, never()).ingestResource(any(), any());
  }

  @Test
  void importsAnAddedLicenseByUrlAfterTheServiceReloadsItsCatalog() throws Exception {
    var path = directory.resolve("licenses.json");
    var service = mock(ResourcesProvider.class);
    var scope = mock(UserScope.class);
    var preset = new ResourceLicensePresets.Preset("LOCAL-1.0", "Local data terms",
        "https://example.test/local-terms", "restricted");
    var catalog = new ResourceLicensePresets(path);
    int before = catalog.entries().size();
    assertEquals(preset, catalog.add(preset));
    assertEquals(preset, catalog.add(preset));
    var restored = new ResourceLicensePresets(path);
    assertEquals(before + 1, restored.entries().size());
    assertEquals(preset, restored.findByName("Local data terms"));
    when(service.resourceLicensePresets()).thenReturn(restored);
    when(service.ingestLegacyResource(any(), eq(scope)))
        .thenReturn(new org.integratedmodelling.klab.api.services.resources.ResourceSet());
    var file = directory.resolve("resource.json");
    Files.writeString(file, """
        {"urn":"local:old:namespace:item","type":"NUMBER","geometry":"*","version":"0.0.1",
         "adapterType":"missing-adapter","metadata":{"im:license-url":"https://example.test/local-terms"}}
        """);

    var result = ResourcesLibrary.importLegacyResource(file.toFile(), service, scope);

    assertTrue(result.getNotifications().isEmpty(), () -> result.getNotifications().toString());
    var resource = org.mockito.ArgumentCaptor.forClass(
        org.integratedmodelling.klab.api.knowledge.Resource.class);
    verify(service).ingestLegacyResource(resource.capture(), eq(scope));
    assertEquals("LOCAL-1.0", resource.getValue().getMetadata().get("dc:license"));
    assertEquals("restricted", resource.getValue().getMetadata().get("im:usage"));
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
