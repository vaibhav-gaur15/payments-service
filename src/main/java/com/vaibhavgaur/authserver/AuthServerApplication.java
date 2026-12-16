package com.vaibhavgaur.authserver;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

/**
 * A local OAuth 2.0 authorization server issuing client-credentials tokens, standing in for Amazon Cognito
 * (see infra/cognito.tf). Each merchant integration is a client; its scopes say what it may do. Clients come
 * from auth.yml. Started with APP_ROLE=auth.
 */
@SpringBootApplication
public class AuthServerApplication {

	public static SpringApplicationBuilder builder() {
		return new SpringApplicationBuilder(AuthServerApplication.class).properties("spring.config.name=auth",
				"spring.autoconfigure.exclude="
						+ "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
						+ "org.springframework.boot.graphql.autoconfigure.GraphQlAutoConfiguration,"
						+ "org.springframework.boot.cassandra.autoconfigure.CassandraAutoConfiguration,"
						+ "org.springframework.boot.security.oauth2.server.resource.autoconfigure.servlet.OAuth2ResourceServerAutoConfiguration");
	}

	public static void main(String[] args) {
		builder().run(args);
	}

}
