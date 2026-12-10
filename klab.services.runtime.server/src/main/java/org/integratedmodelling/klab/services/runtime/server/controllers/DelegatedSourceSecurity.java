package org.integratedmodelling.klab.services.runtime.server.controllers;

import jakarta.servlet.http.HttpServletRequest;
import org.integratedmodelling.klab.services.application.security.FederationCertificates;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@ConditionalOnProperty(name="klab.federation.delegations.hub")
class DelegatedSourceSecurity {
  /** Only certificate-authenticated requests enter these methods. The Hub binds the leaf certificate to C's host. */
  @Bean @Order(2)
  SecurityFilterChain delegatedSources(HttpSecurity http) throws Exception {
    return http.securityMatcher(ServicesAPI.RUNTIME.DELEGATED_EXPORT,ServicesAPI.RUNTIME.DELEGATED_VALUES,
        ServicesAPI.RUNTIME.DELEGATED_PROVENANCE,ServicesAPI.RUNTIME.DELEGATED_AUTHORIZATION)
        .csrf(csrf -> csrf.disable()).sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(rules -> rules.anyRequest().access((auth,context) ->
            new AuthorizationDecision("POST".equals(context.getRequest().getMethod()) && certificate(context.getRequest()) != null)))
        .build();
  }
  static String certificate(HttpServletRequest request) {
    return FederationCertificates.fingerprint(request);
  }
}
