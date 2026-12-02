package org.integratedmodelling.klab.services.tests.reasoner.server;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.Authority;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.reasoner.*;
import org.integratedmodelling.klab.services.reasoner.controllers.AuthorityPreviewController;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AuthorityPreviewControllerTest {
  @Test void readScopeAndExactJsonArePassedToTheSelectedBinding() throws Exception {
    var server = mock(ReasonerServer.class);
    var service = mock(ReasonerService.class);
    when(server.klabService()).thenReturn(service);
    var mvc = MockMvcBuilders.standaloneSetup(new AuthorityPreviewController(server)).build();
    var principal = mock(EngineAuthorization.class);
    var scope = mock(UserScope.class);
    when(principal.getScope()).thenReturn(scope);
    String body = "{\"spread\":0.123456789012345678901}";
    var call = post(ServicesAPI.REASONER.AUTHORITY_PREVIEW, "LAND", "crosswalking").contentType("application/json").content(body);
    mvc.perform(call).andExpect(status().isForbidden());
    verifyNoInteractions(service);
    when(service.previewAuthority("LAND", "crosswalking", body, false, scope)).thenReturn(body)
        .thenThrow(new Authority.PreviewInputException("Invalid half-width"))
        .thenThrow(new java.util.ConcurrentModificationException())
        .thenThrow(new SecurityException("private detail"));
    mvc.perform(call.principal(principal)).andExpect(status().isOk()).andExpect(content().string(body))
        .andExpect(header().string("Cache-Control", "no-store"));
    mvc.perform(call).andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("Invalid half-width"));
    mvc.perform(call).andExpect(status().isConflict());
    mvc.perform(call).andExpect(status().isForbidden());
  }
}
