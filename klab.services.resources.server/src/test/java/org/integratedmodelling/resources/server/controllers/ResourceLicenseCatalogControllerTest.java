package org.integratedmodelling.resources.server.controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;
import org.integratedmodelling.klab.services.resources.library.ResourceLicensePresets;
import org.integratedmodelling.resources.server.ResourcesServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ResourceLicenseCatalogControllerTest {
  @Test
  void addsAndListsServicePresetsThroughTheCatalogEndpoints(@TempDir Path directory) throws Exception {
    var file = directory.resolve("licenses.json");
    var provider = mock(ResourcesProvider.class, CALLS_REAL_METHODS);
    doReturn(new ResourceLicensePresets(file)).when(provider).resourceLicensePresets();
    var server = mock(ResourcesServer.class);
    when(server.klabService()).thenReturn(provider);
    var principal = mock(EngineAuthorization.class);
    var scope = mock(UserScope.class);
    var user = mock(UserIdentity.class);
    when(principal.getScope()).thenReturn(scope);
    when(scope.getUser()).thenReturn(user);
    when(user.getUsername()).thenReturn("editor");
    var mvc = MockMvcBuilders.standaloneSetup(new ResourceCatalogController(server)).build();
    String path = ServicesAPI.RESOURCES.RESOURCE_CATALOG + "/licenses";
    var json = new ObjectMapper();
    var preset = new ResourceLicensePresets.Preset("SURVEY-1.0", "Survey terms",
        "https://example.test/terms", "open");
    String body = json.writeValueAsString(preset);

    doReturn(false).when(provider).canAddResourceLicense(scope);
    mvc.perform(post(path).principal(principal).contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isForbidden());

    doReturn(true).when(provider).canAddResourceLicense(scope);
    var added = mvc.perform(post(path).principal(principal).contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    assertEquals(preset, json.readValue(added, ResourceLicensePresets.Preset.class));

    doReturn(new ResourceLicensePresets(file)).when(provider).resourceLicensePresets();
    var listed = mvc.perform(get(path).principal(principal)).andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    var catalog = json.readValue(listed, ResourceCatalogController.LicenseCatalog.class);
    assertEquals(true, catalog.canAdd());
    assertEquals(preset, catalog.presets().getLast());
  }
}
