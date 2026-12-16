package com.vaibhavgaur.psp;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

/**
 * A stand-in for a card processor (the company that actually moves the money). It is idempotent on the
 * charge id, like real processors, and it misbehaves on purpose: it returns 503s, and sometimes it charges
 * the card and then answers too slowly, so the caller times out without knowing the money moved.
 *
 * <p>No database, no auth (see OpenSecurity): state lives in memory. Started with APP_ROLE=psp.
 */
@SpringBootApplication
public class ProcessorSimulatorApplication {

	public static SpringApplicationBuilder builder() {
		return new SpringApplicationBuilder(ProcessorSimulatorApplication.class).properties("spring.config.name=psp",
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
