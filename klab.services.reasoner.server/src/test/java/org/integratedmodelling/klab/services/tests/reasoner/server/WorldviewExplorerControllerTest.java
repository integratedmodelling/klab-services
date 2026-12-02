package org.integratedmodelling.klab.services.tests.reasoner.server;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.util.List;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.reasoner.objects.WorldviewExplorerCatalog;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.reasoner.*;
import org.integratedmodelling.klab.services.reasoner.controllers.AssistController;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class WorldviewExplorerControllerTest {
  @Test void invalidSemanticArgumentsAreClientErrorsAcrossExplorerRoutes() throws Exception {
    var service = mock(ReasonerService.class);
    var server = mock(ReasonerServer.class);
    when(server.klabService()).thenReturn(service);
    var controller = new org.integratedmodelling.klab.services.reasoner.controllers.ReasonerController();
    ReflectionTestUtils.setField(controller, "reasoner", server);
    var json = org.integratedmodelling.common.data.jackson.JacksonConfiguration.newObjectMapper();
    var mvc = MockMvcBuilders.standaloneSetup(controller).setMessageConverters(
        new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter(json)).build();
    var failure = new org.integratedmodelling.klab.services.reasoner.internal.AcceptedSemanticRuntime.InvalidConceptException(
        new IllegalArgumentException("private provider detail"));
    when(service.describedType(any())).thenThrow(failure);
    when(service.children(any())).thenThrow(failure);
    var input = new org.integratedmodelling.common.knowledge.ConceptImpl();
    input.setUrn("LAND:[retired] odo:Subject");
    for (var route : List.of(ServicesAPI.REASONER.DESCRIBED, ServicesAPI.REASONER.CHILDREN)) {
      mvc.perform(post(route).contentType("application/json").content(json.writeValueAsBytes(input)))
          .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value(failure.getMessage()));
    }
  }
  @Test void catalogRequiresAuthorizationAndCannotBeCached() throws Exception {
    var service = mock(ReasonerService.class);
    var server = mock(ReasonerServer.class);
    when(server.klabService()).thenReturn(service);
    var controller = new AssistController();
    ReflectionTestUtils.setField(controller, "reasoner", server);
    var mvc = MockMvcBuilders.standaloneSetup(controller).build();
    mvc.perform(get(ServicesAPI.REASONER.WORLDVIEW_EXPLORER)).andExpect(status().isForbidden());
    verifyNoInteractions(service);
    when(service.worldviewExplorerCatalog()).thenReturn(new WorldviewExplorerCatalog("earth", List.of(), List.of()));
    var authorization = mock(EngineAuthorization.class);
    when(authorization.getScope()).thenReturn(mock(ContextScope.class));
    mvc.perform(get(ServicesAPI.REASONER.WORLDVIEW_EXPLORER).principal(authorization))
        .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.urn").value("earth")).andExpect(jsonPath("$.ontologies").isEmpty());
  }
}
