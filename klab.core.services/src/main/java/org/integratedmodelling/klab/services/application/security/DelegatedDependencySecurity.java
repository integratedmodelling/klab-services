package org.integratedmodelling.klab.services.application.security;

import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@ConditionalOnProperty(name="klab.federation.delegations.dependency-policy")
class DelegatedDependencySecurity {
  @Bean @Order(3)
  SecurityFilterChain dependencyReads(HttpSecurity http) throws Exception {
    return http.securityMatcher(TwinDelegation.DEPENDENCY_PATH).csrf(csrf -> csrf.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(rules -> rules.anyRequest().access((auth,context) ->
            new AuthorizationDecision("POST".equals(context.getRequest().getMethod())
                && FederationCertificates.fingerprint(context.getRequest()) != null))).build();
  }
}
