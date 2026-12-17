package org.integratedmodelling.resources.server.controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.resources.PublicationCoordinates;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;
import org.integratedmodelling.resources.server.ResourcesServer;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ResourcePublicationPreparationTest {

  @Test
  void postsTheEditedCoordinatesAndKeepsTheLegacyPreflightAvailable() throws Exception {
    var server = mock(ResourcesServer.class);
    var provider = mock(ResourcesProvider.class);
    var principal = mock(EngineAuthorization.class);
    var scope = mock(UserScope.class);
    when(server.klabService()).thenReturn(provider);
    when(principal.getScope()).thenReturn(scope);

    String source = "local:staging:water:river-flow";
    var defaults = PublicationCoordinates.fromSourceUrn("urn:klab:" + source + "@1.0.0");
    assertEquals(new PublicationCoordinates("", "water", "river-flow"), defaults);
    assertEquals(new PublicationCoordinates("hydrology", "water", "river-flow"),
        PublicationCoordinates.fromSourceUrn("local:hydrology:water:river-flow"));

    var coordinates = new PublicationCoordinates("hydrology", "surface.water", "river-flow_2");
    var prepared = new ResourceImpl();
    prepared.setUrn(coordinates.urn("Shared Resources"));
    when(provider.prepareResourcePublication(source, "Shared Resources", coordinates, scope)).thenReturn(prepared);
    var controller = new ResourceCRUDController();
    ReflectionTestUtils.setField(controller, "resourcesServer", server);
    var mvc = MockMvcBuilders.standaloneSetup(controller).build();
    String path = ServicesAPI.RESOURCES.PREPARE_RESOURCE_PUBLICATION;

    mvc.perform(post(path).principal(principal).param("urn", source).param("targetServiceName", "Shared Resources")
        .contentType(MediaType.APPLICATION_JSON)
        .content("""
            {"catalog":"hydrology","namespace":"surface.water","resourceId":"river-flow_2"}
            """))
        .andExpect(status().isOk());
    verify(provider).prepareResourcePublication(source, "Shared Resources", coordinates, scope);

    mvc.perform(get(path).principal(principal).param("urn", source).param("targetServiceName", "Shared Resources"))
        .andExpect(status().isOk());
    verify(provider).prepareResourcePublication(source, "Shared Resources", scope);
    verifyNoMoreInteractions(provider);
  }
}
