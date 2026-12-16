package com.vaibhavgaur.payments.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Machine-to-machine API: merchants' servers get a token with the OAuth 2.0 client-credentials grant (from
 * Cognito in AWS, from the local auth role otherwise) and send it as a Bearer token. Scopes decide what a
 * client may do. No sessions and no cookies, so no CSRF.
 */
@Configuration
public class SecurityConfig {

	public static final String WRITE = "SCOPE_payments/write";

	public static final String READ = "SCOPE_payments/read";

	@Bean
	SecurityFilterChain api(HttpSecurity http) throws Exception {
		http.authorizeHttpRequests(auth -> auth
			.requestMatchers("/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
			// Operator endpoints. In AWS the load balancer does not route /internal/*; see infra/alb.tf.
			.requestMatchers("/internal/**").permitAll()
			.requestMatchers(HttpMethod.POST, "/v1/**").hasAuthority(WRITE)
			.requestMatchers(HttpMethod.GET, "/v1/**").hasAuthority(READ)
			.requestMatchers("/graphql").hasAuthority(READ)
			.anyRequest().denyAll())
			.oauth2ResourceServer(o -> o.jwt(Customizer.withDefaults()))
			.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.csrf(AbstractHttpConfigurer::disable);
		return http.build();
	}

}
