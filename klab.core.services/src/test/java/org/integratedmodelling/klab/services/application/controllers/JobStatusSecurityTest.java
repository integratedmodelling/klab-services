package org.integratedmodelling.klab.services.application.controllers;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import jakarta.servlet.Filter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.services.JobManager;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.HubWebAuthentication;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.application.security.ServiceAuthorizationManager;
import org.integratedmodelling.klab.services.application.security.ServiceSecurityConfiguration;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

class JobStatusSecurityTest {
  @Configuration
  @EnableWebMvc
  @Import({ServiceSecurityConfiguration.class, KlabJobController.class})
  static class Config {
    @Bean HubWebAuthentication webAuthentication() {
      return mock(HubWebAuthentication.class);
    }

    @Bean ServiceAuthorizationManager manager() {
      return mock(ServiceAuthorizationManager.class);
    }

    @Bean AuthenticationProvider authenticationProvider() {
      var provider = mock(AuthenticationProvider.class);
      when(provider.supports(any())).thenReturn(true);
      return provider;
    }
  }

  @Test void asyncDispatchRetainsAuthenticationOnlyWithinTheRequest() throws Exception {
    try (var context = new AnnotationConfigWebApplicationContext()) {
      context.setServletContext(new MockServletContext());
      context.register(Config.class);
      context.refresh();
      var authorization = new EngineAuthorization("hub", "user", "token", Map.of(), List.of(),
          List.of(Role.ROLE_USER));
      authorization.setAuthenticated(true);
      var scope = mock(ServiceUserScope.class);
      authorization.setScope(scope);
      var jobs = new JobManager();
      when(scope.getJobManager()).thenReturn(jobs);
      var manager = context.getBean(ServiceAuthorizationManager.class);
      when(manager.validateToken(eq("token"), anyMap())).thenReturn(authorization);
      var mvc = MockMvcBuilders.webAppContextSetup(context)
          .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
      var id = jobs.submit(CompletableFuture.completedFuture("ready"), "async status");
      var ordinary = mvc.perform(get(ServicesAPI.JOBS.STATUS, id)
          .header("Authorization", "Bearer token")).andReturn();
      assertFalse(ordinary.getRequest().isAsyncStarted());
      assertEquals(200, ordinary.getResponse().getStatus());
      var waiting = mvc.perform(get(ServicesAPI.JOBS.STATUS, id).param("await", "true")
          .header("Authorization", "Bearer token")).andReturn();
      assertTrue(waiting.getRequest().isAsyncStarted());
      SecurityContextHolder.clearContext();
      var response = mvc.perform(asyncDispatch(waiting)).andReturn().getResponse();
      assertEquals(200, response.getStatus());
      assertTrue(response.getContentAsString().contains("FINISHED"));
      assertNull(waiting.getRequest().getSession(false));
      verify(manager, times(2)).validateToken(eq("token"), anyMap());
      var anonymous = mvc.perform(get(ServicesAPI.JOBS.STATUS, id).param("await", "true"))
          .andReturn();
      assertEquals(403, anonymous.getResponse().getStatus());
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  private static JobManager authenticate(ServiceAuthorizationManager manager, String user) {
    var authorization = new EngineAuthorization("hub", user, user, Map.of(), List.of(),
        List.of(Role.ROLE_USER));
    authorization.setAuthenticated(true);
    var scope = mock(ServiceUserScope.class);
    authorization.setScope(scope);
    var jobs = new JobManager();
    when(scope.getJobManager()).thenReturn(jobs);
    when(manager.validateToken(eq(user), anyMap())).thenReturn(authorization);
    return jobs;
  }

  @Test void publicationWaitKeepsItsOwnPrincipalAndRequiresFreshAccessToDetails() throws Exception {
    try (var context = new AnnotationConfigWebApplicationContext()) {
      context.setServletContext(new MockServletContext());
      context.register(Config.class);
      context.refresh();
      var manager = context.getBean(ServiceAuthorizationManager.class);
      var first = authenticate(manager, "first");
      var second = authenticate(manager, "second");
      var mvc = MockMvcBuilders.webAppContextSetup(context)
          .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
      var task = new CompletableFuture<String>();
      var id = first.submit(task, "delayed failure");
      assertEquals(id, second.submit(CompletableFuture.completedFuture("private result"), "ready"));
      var waiting = mvc.perform(get(ServicesAPI.JOBS.STATUS, id).param("waitFor", "publication")
          .header("Authorization", "Bearer first")).andReturn();
      assertTrue(waiting.getRequest().isAsyncStarted());
      var other = mvc.perform(get(ServicesAPI.JOBS.STATUS, id).param("waitFor", "publication")
          .header("Authorization", "Bearer second")).andReturn();
      SecurityContextHolder.clearContext();
      var ready = mvc.perform(asyncDispatch(other)).andReturn().getResponse();
      assertEquals(200, ready.getStatus());
      assertTrue(ready.getContentAsString().contains("FINISHED"));
      assertFalse(ready.getContentAsString().contains("private result"));

      task.completeExceptionally(new IllegalArgumentException("private details"));
      SecurityContextHolder.clearContext();
      var response = mvc.perform(asyncDispatch(waiting)).andReturn().getResponse();
      assertEquals(200, response.getStatus());
      assertTrue(response.getContentAsString().contains("ABORTED"));
      assertFalse(response.getContentAsString().contains("private details"));
      assertNull(waiting.getRequest().getSession(false));
      assertNull(other.getRequest().getSession(false));
      verify(manager).validateToken(eq("first"), anyMap());
      verify(manager).validateToken(eq("second"), anyMap());

      // The detail-free mode takes precedence if both options are supplied.
      var both = mvc.perform(get(ServicesAPI.JOBS.STATUS, id).param("waitFor", "publication")
          .param("await", "true").header("Authorization", "Bearer first")).andReturn();
      var notification = mvc.perform(asyncDispatch(both)).andReturn().getResponse();
      assertEquals(200, notification.getStatus());
      assertTrue(notification.getContentAsString().contains("ABORTED"));
      assertFalse(notification.getContentAsString().contains("private details"));
      var details = mvc.perform(get(ServicesAPI.JOBS.STATUS, id)
          .header("Authorization", "Bearer first")).andReturn().getResponse();
      assertTrue(details.getContentAsString().contains("private details"));
      verify(manager, times(3)).validateToken(eq("first"), anyMap());
      var anonymous = mvc.perform(get(ServicesAPI.JOBS.STATUS, id).param("waitFor", "publication"))
          .andReturn();
      assertEquals(403, anonymous.getResponse().getStatus());
    } finally {
      SecurityContextHolder.clearContext();
    }
  }
}
