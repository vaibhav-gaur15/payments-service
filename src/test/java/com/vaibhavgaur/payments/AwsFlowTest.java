package com.vaibhavgaur.payments;

import com.vaibhavgaur.payments.aws.AwsResources;
import com.vaibhavgaur.payments.recon.Reconciler;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.cassandra.CassandraContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.localstack.LocalStackContainer;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * The event path with the real pieces: SNS FIFO fanning out to two SQS FIFO queues (LocalStack), the
 * history written to Cassandra, and a dead-letter queue catching what a consumer keeps failing on. Needs
 * Docker, so it is skipped on machines without it and runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = { "app.aws.create-resources=true", "app.aws.visibility-timeout-seconds=1",
		"app.aws.max-receive-count=2", "app.cassandra.create-schema=true", "app.notifications.fail-rate=1",
		"app.reconciler.interval-ms=3600000", "app.processor.read-timeout-ms=300", "app.processor.backoff-base-ms=10" })
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AwsFlowTest {

	@Container
	static final LocalStackContainer LOCALSTACK = new LocalStackContainer(
			DockerImageName.parse("localstack/localstack:4.4"));

	@Container
	static final CassandraContainer CASSANDRA = new CassandraContainer("cassandra:5.0");

	// Its own database and processor: its history goes to Cassandra, the other classes' to memory, and the
	// reconciliation report compares all of a database's payments with one history store.
	static final String DB_URL = IntegrationTest.createDatabase("aws_flow");

	static final String PROCESSOR_URL = IntegrationTest.startProcessor();

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", () -> DB_URL);
		registry.add("spring.datasource.username", () -> "postgres");
		registry.add("spring.datasource.password", () -> "");
		registry.add("app.processor.base-url", () -> PROCESSOR_URL);
		registry.add("app.aws.endpoint", () -> LOCALSTACK.getEndpoint().toString());
		registry.add("app.aws.region", LOCALSTACK::getRegion);
		registry.add("spring.cassandra.contact-points",
				() -> CASSANDRA.getHost() + ":" + CASSANDRA.getMappedPort(9042));
		registry.add("spring.cassandra.local-datacenter", CASSANDRA::getLocalDatacenter);
	}

	@Autowired
	MockMvc mvc;

	@Autowired
	JsonMapper json;

	@Autowired
	Reconciler reconciler;

	@Autowired
	SqsClient sqs;

	@Autowired
	AwsResources resources;

	static String key() {
		return "k-" + UUID.randomUUID();
	}

	@Test
	void eventsReachCassandraThroughSnsAndSqsAndFailingDeliveriesEndInTheDeadLetterQueue() throws Exception {
		IntegrationTest.faults(PROCESSOR_URL, Map.of("failNext", 0, "slowNext", 0));
		var merchant = ApiClient.merchant(mvc, json, "merchant-h");
		String p = merchant.pay(key(), 50_000).text("id");
		merchant.refund(p, key(), 10_000);
		merchant.pay(key(), 7_013);

		// History: the three final events arrive in Cassandra, and the three views of the money agree.
		reconciler.runOnce();
		Awaitility.await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
			String body = mvc.perform(get("/internal/reconciliation")).andReturn().getResponse().getContentAsString();
			JsonNode report = json.readTree(body);
			assertThat(report.path("ok").asBoolean()).as(body).isTrue();
		});

		// Notifications: the consumer fails every delivery here, so after max-receive-count tries SQS moves
		// each message to the dead-letter queue instead of retrying forever.
		String dlq = sqs.getQueueUrl(b -> b.queueName("merchant-notifications-dlq.fifo")).queueUrl();
		Awaitility.await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofSeconds(1)).untilAsserted(() -> {
			String n = sqs.getQueueAttributes(b -> b.queueUrl(dlq)
				.attributeNames(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES))
				.attributes()
				.get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES);
			assertThat(Integer.parseInt(n)).isGreaterThanOrEqualTo(3);
		});
		assertThat(resources.topicArn()).endsWith(":payment-events.fifo");
	}

}
