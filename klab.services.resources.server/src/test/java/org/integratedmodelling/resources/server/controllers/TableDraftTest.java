package org.integratedmodelling.resources.server.controllers;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.resources.TableDraft;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;
import org.integratedmodelling.resources.server.ResourcesServer;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class TableDraftTest {
  private final TableDraft draft = new TableDraft("table.csv@1.0.0", null,
      Map.of("mode", "quality", "source", "{}"), null);

  @Test void onlySupportedSourcesAndAuthorizedUsersReachTheReader() {
    var provider = mock(ResourcesProvider.class, CALLS_REAL_METHODS);
    var scope = mock(UserScope.class);
    doReturn(false).when(provider).isLocal();
    assertThrows(KlabResourceAccessException.class, () -> provider.previewTable(draft, null, scope));
    for (var invalid : List.of(
        new TableDraft("table", null, Map.of(), null),
        new TableDraft("table.sql", null, Map.of("password", "invalid"), null),
        new TableDraft("table.csv", null, Map.of("source", "a".repeat(262145)), null))) {
      assertThrows(KlabIllegalArgumentException.class, () -> provider.previewTable(invalid, null, scope));
    }
    verify(provider, never()).getComponentRegistry();
    assertTrue(TableDraft.accepts(draft.adapter(), "water.CSV"));
    assertFalse(TableDraft.accepts(draft.adapter(), "water.xlsx"));
    assertTrue(TableDraft.accepts("table.excel", "water.xls"));
    assertTrue(TableDraft.accepts("table.excel", "water.XLSX"));
    for (var live : List.of("table.sql", "table.sdmx", "table.sparql")) {
      assertTrue(TableDraft.accepts(live, null));
      assertFalse(TableDraft.accepts(live, "water.csv"));
    }
  }

  @Test void multipartPreviewAndSaveUseTheSignedInOwnerAndSeparateTrialParameters() throws Exception {
    var server = mock(ResourcesServer.class);
    var provider = mock(ResourcesProvider.class);
    when(server.klabService()).thenReturn(provider);
    var user = mock(UserScope.class, RETURNS_DEEP_STUBS);
    when(user.getUser().getUsername()).thenReturn("owner");
    var principal = mock(EngineAuthorization.class);
    when(principal.getScope()).thenReturn(user);
    var mvc = MockMvcBuilders.standaloneSetup(new ResourceCatalogController(server)).build();
    var root = ServicesAPI.RESOURCES.RESOURCE_CATALOG + "/tables";
    var source = new MockMultipartFile("file", "water.csv", "text/csv", "score\n17".getBytes());
    var part = new MockMultipartFile("draft", "draft", "text/plain", Utils.Json.asString(draft).getBytes());
    var summary = new TableDraft.Preview(List.of(new TableDraft.Column(1,"score","integer",0)),
        1, false, null, null, null, null);
    when(provider.previewTableUpload(eq(draft), anyList(), same(user))).thenReturn(summary);
    mvc.perform(multipart(root + "/preview").file(part).file(source))
        .andExpect(status().isForbidden());
    verifyNoInteractions(provider);
    var response = mvc.perform(multipart(root + "/preview").file(part).file(source).principal(principal))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    assertEquals(summary, Utils.Json.parseObject(response, TableDraft.Preview.class));
    verify(provider).previewTableUpload(eq(draft), argThat(files -> files.size() == 1), same(user));

    var save = new TableDraft.Save(draft, "local:owner:tables:water", "1.0.0", "water",
        Map.of("dc:label", "Water"), null, 0, false);
    mvc.perform(multipart(root).file("draft", Utils.Json.asString(save).getBytes())
        .file(source).principal(principal)).andExpect(status().isOk());
    verify(provider).saveTableUpload(eq(save), argThat(files -> files.size() == 1), same(user));
  }
}
