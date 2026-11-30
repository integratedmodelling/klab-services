package org.integratedmodelling.klab.services.runtime.server.controllers;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
class TwinEmbedSecurity {
  /** Only the public, read-only twin shell can be framed by another application. */
  @Bean
  @Order(1)
  SecurityFilterChain twinEmbed(HttpSecurity http) throws Exception {
    return http
        .securityMatcher(request -> {
          var path = request.getRequestURI().substring(request.getContextPath().length());
          return "GET".equals(request.getMethod())
              && (path.equals("/ui/session-monitor") || path.equals("/ui/session-monitor/"))
              && "1".equals(request.getParameter("embed"))
              && request.getParameter("twin") != null;
        })
        .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
        .headers(headers -> headers.frameOptions(frame -> frame.disable()))
        .build();
  }
}
