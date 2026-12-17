package com.vaibhavgaur.payments;

import com.vaibhavgaur.psp.ProcessorSimulatorApplication;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;

/**
 * The payments API against real Postgres 17 (in-process binaries) and the real processor simulator over HTTP
 * on a random port. Runs without Docker. The reconciler is triggered by hand so tests control the timing.
 */
@SpringBootTest(properties = { "app.aws.enabled=false", "app.cassandra.enabled=false",
		"spring.autoconfigure.exclude=org.springframework.boot.cassandra.autoconfigure.CassandraAutoConfiguration",
		"app.reconciler.interval-ms=3600000", "app.reconciler.stale-processing-seconds=0",
		"app.processor.read-timeout-ms=300", "app.processor.backoff-base-ms=10" })
@AutoConfigureMockMvc
@Import(LocalTestSupport.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public abstract class IntegrationTest {

	static final EmbeddedPostgres POSTGRES;

	static final ConfigurableApplicationContext PROCESSOR;

	static final String PROCESSOR_URL;

	static {
		try {
			POSTGRES = EmbeddedPostgres.builder().start();
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		// Faults off by default; tests switch on exactly the ones they need.
		// Command-line args, because builder().properties() are defaults that psp.yml would override.
		PROCESSOR = ProcessorSimulatorApplication.builder()
			.run("--server.port=0", "--psp.unavailable-rate=0", "--psp.slow-rate=0", "--psp.slow-millis=600",
					"--psp.latency-millis=0");
		PROCESSOR_URL = "http://localhost:" + PROCESSOR.getEnvironment().getProperty("local.server.port");
	}

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl("postgres", "postgres"));
		registry.add("spring.datasource.username", () -> "postgres");
		registry.add("spring.datasource.password", () -> "");
		registry.add("app.processor.base-url", () -> PROCESSOR_URL);
	}

	/** e.g. faults(Map.of("failNext", 2)) makes the processor's next two calls answer 503. */
	protected static void faults(Map<String, Object> faults) {
		faults(PROCESSOR_URL, faults);
	}

	static void faults(String processorUrl, Map<String, Object> faults) {
		RestClient.create(processorUrl).post().uri("/admin/faults").body(faults).retrieve().toBodilessEntity();
	}

	/** A processor of its own, for a test class whose books must not mix with the others'. */
	static String startProcessor() {
		var ctx = ProcessorSimulatorApplication.builder()
			.run("--server.port=0", "--psp.unavailable-rate=0", "--psp.slow-rate=0", "--psp.slow-millis=600",
					"--psp.latency-millis=0");
		return "http://localhost:" + ctx.getEnvironment().getProperty("local.server.port");
	}

	/** A database of its own in the shared Postgres, for the same reason. Flyway migrates it on startup. */
	static String createDatabase(String name) {
		try (var c = POSTGRES.getPostgresDatabase().getConnection(); var st = c.createStatement()) {
			st.execute("create database " + name);
		}
		catch (java.sql.SQLException ex) {
			throw new IllegalStateException(ex);
		}
		return POSTGRES.getJdbcUrl("postgres", name);
	}

}
