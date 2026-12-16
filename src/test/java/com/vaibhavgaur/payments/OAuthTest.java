package com.vaibhavgaur.payments;

import com.vaibhavgaur.authserver.AuthServerApplication;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The real OAuth flow, over real HTTP: a merchant's server gets an access token from the authorization server
 * with the client-credentials grant, and the API validates its signature, issuer, expiry and scopes. The other
 * tests fake a validated token with MockMvc; this one proves the validation itself.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = { "app.aws.enabled=false", "app.cassandra.enabled=false",
				"spring.autoconfigure.exclude=org.springframework.boot.cassandra.autoconfigure.CassandraAutoConfiguration",
				"app.reconciler.interval-ms=3600000" })
@Import(LocalTestSupport.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OAuthTest {

	static final int AUTH_PORT = freePort();

	static final String ISSUER = "http://localhost:" + AUTH_PORT;

	static final ConfigurableApplicationContext AUTH = AuthServerApplication.builder()
		.run("--server.port=" + AUTH_PORT, "--spring.security.oauth2.authorizationserver.issuer=" + ISSUER);

	@LocalServerPort
	int port;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", () -> IntegrationTest.POSTGRES.getJdbcUrl("postgres", "postgres"));
		registry.add("spring.datasource.username", () -> "postgres");
		registry.add("spring.datasource.password", () -> "");
		registry.add("app.processor.base-url", () -> IntegrationTest.PROCESSOR_URL);
		registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> ISSUER);
		registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> ISSUER + "/oauth2/jwks");
	}

	@AfterAll
	static void stopAuthServer() {
		AUTH.close();
	}

	static String token(String clientId, String scope) {
		var form = new LinkedMultiValueMap<String, String>();
		form.add("grant_type", "client_credentials");
		form.add("scope", scope);
		Map<?, ?> body = RestClient.create(ISSUER)
			.post()
			.uri("/oauth2/token")
			.headers(h -> h.setBasicAuth(clientId, "local-dev-secret-" + clientId.substring("merchant-".length())))
			.contentType(MediaType.APPLICATION_FORM_URLENCODED)
			.body(form)
			.retrieve()
			.body(Map.class);
		return (String) body.get("access_token");
	}

	int status(String bearer, String scope) {
		return RestClient.create("http://localhost:" + port)
			.post()
			.uri("/v1/payments")
			.headers(h -> {
				if (bearer != null) {
					h.set(HttpHeaders.AUTHORIZATION, "Bearer " + bearer);
				}
			})
			.header("Idempotency-Key", "k-" + UUID.randomUUID())
			.contentType(MediaType.APPLICATION_JSON)
			.body("{\"amountMinor\":12000,\"currency\":\"INR\"}")
			.exchange((req, res) -> res.getStatusCode().value());
	}

	@Test
	void aClientCredentialsTokenWithTheWriteScopeCanCreateAPayment() {
		assertThat(status(token("merchant-g", "payments/write payments/read"), null)).isEqualTo(201);
	}

	@Test
	void aReadOnlyTokenCannotCreateAPayment() {
		assertThat(status(token("merchant-g", "payments/read"), null)).isEqualTo(403);
	}

	@Test
	void aMissingOrTamperedTokenIsRejected() {
		assertThat(status(null, null)).isEqualTo(401);
		String t = token("merchant-g", "payments/write");
		String tampered = t.substring(0, t.length() - 4) + (t.endsWith("AAAA") ? "BBBB" : "AAAA");
		assertThat(status(tampered, null)).isEqualTo(401);
	}

	private static int freePort() {
		try (ServerSocket s = new ServerSocket(0)) {
			return s.getLocalPort();
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

}
