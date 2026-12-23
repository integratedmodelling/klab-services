package org.integratedmodelling.resources.server.controllers;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.util.List;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.knowledge.Worldview;
import org.integratedmodelling.klab.api.knowledge.impl.WorldviewImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimOntologyImpl;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;
import org.integratedmodelling.resources.server.ResourcesServer;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class WorldviewPollTest {
  @Test void rechecksCallerAndTheEntireRepresentationOnEveryPoll() throws Exception {
    var service = mock(ResourcesProvider.class);
    var server = mock(ResourcesServer.class);
    when(server.klabService()).thenReturn(service);
    var controller = new ResourceCRUDController();
    ReflectionTestUtils.setField(controller, "resourcesServer", server);
    var mvc = MockMvcBuilders.standaloneSetup(controller).build();
    var scope = mock(UserScope.class);
    var authorization = mock(EngineAuthorization.class);
    when(authorization.getScope()).thenReturn(scope);
    var view = new WorldviewImpl();
    view.setUrn("imod");
    var ontology = new KimOntologyImpl();
    ontology.setProjectName("imod");
    ontology.setUrn("chemistry");
    ontology.setSourceCode("one");
    view.getOntologies().add(ontology);
    when(service.list(Worldview.class, scope)).thenReturn(List.of(view));
    var url = ServicesAPI.RESOURCES.LIST.replace("{knowledgeClass}", "WORLDVIEW");
    var request = get(url).principal(authorization).param("worldviewPoll", "true");
    var first = mvc.perform(request).andReturn().getResponse();
    assertEquals(200, first.getStatus());
    assertTrue(first.getContentAsString().contains("chemistry"));
    var tag = first.getHeader("ETag");
    assertNotNull(tag);
    var same = mvc.perform(request.header("If-None-Match", tag)).andReturn().getResponse();
    assertEquals(304, same.getStatus());
    assertEquals(0, same.getContentAsByteArray().length);
    assertEquals(tag, same.getHeader("ETag"));

    ontology.setSourceCode("two");
    var updated = mvc.perform(request).andReturn().getResponse();
    assertEquals(200, updated.getStatus());
    assertNotEquals(tag, updated.getHeader("ETag"));
    ontology.setSourceCode("one");
    view.getMetadata().put("authority.revision", "changed");
    assertEquals(200, mvc.perform(request).andReturn().getResponse().getStatus());
    view.getMetadata().remove("authority.revision");
    view.getNotifications().add(Notification.error("invalid binding"));
    assertEquals(200, mvc.perform(request).andReturn().getResponse().getStatus());
    verify(service, times(5)).list(Worldview.class, scope);

    var other = mock(UserScope.class);
    when(authorization.getScope()).thenReturn(other);
    when(service.list(Worldview.class, other)).thenReturn(List.of());
    var restricted = mvc.perform(request).andReturn().getResponse();
    assertEquals(200, restricted.getStatus());
    assertEquals("[]", restricted.getContentAsString());
    verify(service).list(Worldview.class, other);
  }
}
