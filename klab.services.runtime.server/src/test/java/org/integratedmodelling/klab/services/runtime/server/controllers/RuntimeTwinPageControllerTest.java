package org.integratedmodelling.klab.services.runtime.server.controllers;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import jakarta.servlet.Filter;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.services.application.controllers.KlabWebUiController;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.application.security.ServiceAuthorizationManager;
import org.integratedmodelling.klab.services.application.security.ServiceSecurityConfiguration;
import org.integratedmodelling.klab.services.runtime.RuntimeService;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j.DashboardTwin;
import org.integratedmodelling.klab.services.runtime.server.RuntimeServer;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.filter.ForwardedHeaderFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.ServletRequestPathUtils;

class RuntimeTwinPageControllerTest {
  @Configuration
  @EnableWebMvc
  @EnableMethodSecurity(securedEnabled = true)
  @Import({ServiceSecurityConfiguration.class, RuntimeTwinPageController.class,
      RuntimeTwinViewController.class, RuntimeTwinPublicationController.class,
      RuntimeTwinDeploymentController.class, RuntimeServerController.class, KlabWebUiController.class})
  static class Config {
    @Bean static BeanFactoryPostProcessor serviceFixtures() {
      return factory -> {
        factory.registerSingleton("authorizationManager", mock(ServiceAuthorizationManager.class));
        factory.registerSingleton("runtimeServer", mock(RuntimeServer.class));
      };
    }

    @Bean AuthenticationProvider authenticationProvider() {
      return mock(AuthenticationProvider.class);
    }
  }

  @Test
  void templateShellIsPublicButLaunchingRequiresAuthentication() throws Exception {
    try (var context = new AnnotationConfigWebApplicationContext()) {
      context.setServletContext(new MockServletContext());
      context.register(Config.class);
      context.refresh();
      var mvc = MockMvcBuilders.webAppContextSetup(context)
          .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
      var shell = mvc.perform(get("/dt-templates/example").accept(MediaType.TEXT_HTML))
          .andReturn().getResponse();
      assertEquals(200, shell.getStatus());
      assertEquals("no-store", shell.getHeader(HttpHeaders.CACHE_CONTROL));
      assertEquals(403, mvc.perform(post("/api/v1/twin-templates/example/launch")
          .contentType(MediaType.APPLICATION_JSON).content("{\"key\":\"example\"}"))
          .andReturn().getResponse().getStatus());
      assertEquals(403, mvc.perform(get("/runtime-twin/example.twin/promotion"))
          .andReturn().getResponse().getStatus());
      assertEquals(403, mvc.perform(post("/runtime-twin/example.twin/promotion"))
          .andReturn().getResponse().getStatus());
      assertEquals(403, mvc.perform(put("/api/v1/twin-templates/example/promotion-policy")
          .contentType(MediaType.APPLICATION_JSON).content("{\"users\":[],\"groups\":[]}"))
          .andReturn().getResponse().getStatus());
      verify(context.getBean(RuntimeServer.class), never()).klabService();
    }
  }

  @Test
  void publicationUsesAnOpaqueReadOnlyProjection() throws Exception {
    try (var context = new AnnotationConfigWebApplicationContext()) {
      context.setServletContext(new MockServletContext());
      context.register(Config.class);
      context.refresh();
      var runtime = mock(RuntimeService.class);
      var graph = mock(KnowledgeGraphNeo4j.class);
      when(context.getBean(RuntimeServer.class).klabService()).thenReturn(runtime);
      when(runtime.getMainKnowledgeGraph()).thenReturn(graph);
      when(graph.isOnline()).thenReturn(true);
      var key = "published-0123456789abcdef0123456789abcdef";
      when(graph.guestTwinPublication(key)).thenReturn("{\"title\":\"Public marsh\"}", (String) null);
      var mvc = MockMvcBuilders.webAppContextSetup(context)
          .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();

      var page = mvc.perform(get("/dt/{id}", key)).andReturn().getResponse();
      assertEquals(200, page.getStatus());
      assertEquals("noindex, nofollow", page.getHeader("X-Robots-Tag"));
      var guest = mvc.perform(get("/public/twin-publications/{key}", key)).andReturn().getResponse();
      assertEquals(200, guest.getStatus());
      assertEquals("no-store", guest.getHeader(HttpHeaders.CACHE_CONTROL));
      var payload = new com.fasterxml.jackson.databind.ObjectMapper().readTree(guest.getContentAsString());
      assertEquals("Public marsh", payload.get("title").asText());
      assertEquals(4, payload.size());
      assertEquals(403, mvc.perform(put("/runtime-twin/alice.private/publication")
          .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":0}"))
          .andReturn().getResponse().getStatus());
      assertEquals(403, mvc.perform(put("/public/twin-publications/{key}", key))
          .andReturn().getResponse().getStatus());
      var revoked = mvc.perform(get("/public/twin-publications/{key}", key)).andReturn().getResponse();
      var unknown = mvc.perform(get("/public/twin-publications/{key}", "published-" + "0".repeat(32)))
          .andReturn().getResponse();
      assertEquals(404, revoked.getStatus());
      assertEquals(unknown.getStatus(), revoked.getStatus());
      assertEquals(unknown.getContentAsString(), revoked.getContentAsString());
      assertEquals("no-store", revoked.getHeader(HttpHeaders.CACHE_CONTROL));
      verify(graph, times(2)).guestTwinPublication(key);
      verify(graph).guestTwinPublication("published-" + "0".repeat(32));
      verify(graph, times(3)).isOnline();
      verifyNoMoreInteractions(graph);
      verify(runtime, never()).connectContext(any(), any());
    }
  }

  @Test
  void directHtmlIsPublicAndProjectionsStillEnforceTwinPermissions() throws Exception {
    try (var context = new AnnotationConfigWebApplicationContext()) {
      context.setServletContext(new MockServletContext());
      context.register(Config.class);
      context.refresh();
      var runtime = mock(RuntimeService.class);
      var graph = mock(KnowledgeGraphNeo4j.class);
      when(context.getBean(RuntimeServer.class).klabService()).thenReturn(runtime);
      when(runtime.getMainKnowledgeGraph()).thenReturn(graph);
      when(graph.isOnline()).thenReturn(true);
      var alice = authenticate(context, "alice");
      var bob = authenticate(context, "bob");
      var privateId = "federation/private";
      var privateKey = "~" + Base64.getUrlEncoder().withoutPadding()
          .encodeToString(privateId.getBytes(StandardCharsets.UTF_8));
      when(graph.getDashboardTwins("alice.public", null)).thenReturn(List.of(twin("alice.public", "Public twin")));
      when(graph.getDashboardTwins(privateId, alice)).thenReturn(List.of(twin(privateId, "Private twin")));

      var mvc = MockMvcBuilders.webAppContextSetup(context)
          .addFilters(new ForwardedHeaderFilter(), context.getBean("springSecurityFilterChain", Filter.class))
          .build();
      var publicPage = mvc.perform(get("/dt/alice.public").accept(MediaType.TEXT_HTML)
          .header("X-Forwarded-Prefix", "/gateway/runtime")).andReturn().getResponse();
      var privatePage = mvc.perform(get("/dt/{id}", privateKey).accept(MediaType.TEXT_HTML)
          .header("X-Forwarded-Prefix", "/gateway/runtime")).andReturn().getResponse();
      assertEquals(200, publicPage.getStatus());
      assertEquals(200, privatePage.getStatus());
      assertTrue(privatePage.getContentAsString().contains("<base href=\"/gateway/runtime/\""));
      assertEquals(publicPage.getContentAsString(), privatePage.getContentAsString());
      assertEquals(200, mvc.perform(head("/dt/alice.public")).andReturn().getResponse().getStatus());
      var legacyLink = mvc.perform(get("/dt/federation/private").accept(MediaType.TEXT_HTML)
          .header("X-Forwarded-Prefix", "/gateway/runtime")).andReturn().getResponse();
      assertEquals(302, legacyLink.getStatus());
      assertEquals("/gateway/runtime/dt/" + privateKey, legacyLink.getHeader(HttpHeaders.LOCATION));
      verifyNoInteractions(graph);

      var publicView = mvc.perform(get("/public/runtime-twin/alice.public")).andReturn().getResponse();
      assertEquals(200, publicView.getStatus());
      assertTrue(publicView.getContentAsString().contains("Public twin"));
      assertEquals(404, mvc.perform(get("/public/runtime-twin/{id}", privateKey))
          .andReturn().getResponse().getStatus());
      assertEquals(404, mvc.perform(get("/public/runtime-twin/missing"))
          .andReturn().getResponse().getStatus());
      assertEquals(403, mvc.perform(get("/runtime-twin/{id}", privateKey))
          .andReturn().getResponse().getStatus());
      assertEquals(404, mvc.perform(get("/runtime-twin/{id}", privateKey)
          .header(HttpHeaders.AUTHORIZATION, "Bearer bob-token")).andReturn().getResponse().getStatus());
      var privateView = mvc.perform(get("/runtime-twin/{id}", privateKey)
          .header(HttpHeaders.AUTHORIZATION, "Bearer alice-token")).andReturn().getResponse();
      assertEquals(200, privateView.getStatus());
      assertTrue(privateView.getContentAsString().contains("Private twin"));
      verify(graph).getDashboardTwins(privateId, alice);
      verify(graph).getDashboardTwins(privateId, bob);
      verify(graph, never()).getDashboardTwins(isNull(), any());
      verify(runtime, never()).connectContext(any(), any());

      var apiPath = ServicesAPI.RUNTIME.DIGITAL_TWIN_PREFIX + "alice.public";
      assertEquals("explorer", handler(context, apiPath, MediaType.TEXT_HTML_VALUE));
      assertEquals("getDigitalTwin", handler(context, apiPath, MediaType.APPLICATION_JSON_VALUE));
      assertEquals(403, mvc.perform(get(apiPath).accept(MediaType.APPLICATION_JSON))
          .andReturn().getResponse().getStatus());
    }
  }

  private static String handler(AnnotationConfigWebApplicationContext context, String path, String accept)
      throws Exception {
    var request = new MockHttpServletRequest("GET", path);
    request.addHeader(HttpHeaders.ACCEPT, accept);
    ServletRequestPathUtils.parseAndCache(request);
    var mapping = context.getBean(RequestMappingHandlerMapping.class);
    return ((HandlerMethod) mapping.getHandler(request).getHandler()).getMethod().getName();
  }

  private static ServiceUserScope authenticate(AnnotationConfigWebApplicationContext context, String name) {
    var authorization = new EngineAuthorization("test-hub", name, name + "-token", Map.of(), List.of(),
        List.of(Role.ROLE_USER));
    var scope = mock(ServiceUserScope.class);
    var identity = mock(UserIdentity.class);
    when(identity.getUsername()).thenReturn(name);
    when(scope.getUser()).thenReturn(identity);
    when(scope.getType()).thenReturn(Scope.Type.USER);
    authorization.setScope(scope);
    authorization.setAuthenticated(true);
    when(context.getBean(ServiceAuthorizationManager.class).validateToken(eq(name + "-token"), anyMap()))
        .thenReturn(authorization);
    return scope;
  }

  private static DashboardTwin twin(String id, String name) {
    return new DashboardTwin(id, name, "", Persistence.EXPLICIT_ACTION, "alice", null, null);
  }
}
