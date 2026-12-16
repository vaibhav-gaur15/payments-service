package com.vaibhavgaur.payments;

import com.vaibhavgaur.payments.recon.Reconciler;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** Outbox to events to history, the GraphQL read API, and the three-way reconciliation report. */
class EventsAndReportTest extends IntegrationTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JsonMapper json;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	Reconciler reconciler;

	@Autowired
	LocalTestSupport.LoopbackPublisher events;

	static String key() {
		return "k-" + UUID.randomUUID();
	}

	@Test
	void eachMerchantsEventsArePublishedInTheOrderTheyHappened() {
		faults(Map.of("failNext", 0, "slowNext", 0));
		var merchantC = ApiClient.merchant(mvc, json, "merchant-c");
		String p = merchantC.pay(key(), 9_000).text("id");
		merchantC.refund(p, key(), 1_000);
		merchantC.refund(p, key(), 2_000);
		merchantC.pay(key(), 3_013);

		Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> outboxDepth() == 0);
		List<String> types = events.published.stream()
			.filter(e -> e.groupId().equals("merchant-3"))
			.map(e -> e.type() + ":" + e.amountMinor())
			.toList();
		assertThat(types).containsSubsequence("payment.succeeded:9000", "refund.succeeded:1000",
				"refund.succeeded:2000", "payment.failed:3013");
	}

	@Test
	void graphqlReturnsAPaymentWithItsRefundsAndTheDaysSummary() {
		faults(Map.of("failNext", 0, "slowNext", 0));
		var merchantD = ApiClient.merchant(mvc, json, "merchant-d");
		String p = merchantD.pay(key(), 25_000).text("id");
		merchantD.refund(p, key(), 5_000);
		merchantD.pay(key(), 4_013);
		Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> outboxDepth() == 0);

		String today = LocalDate.now(ZoneOffset.UTC).toString();
		JsonNode data = merchantD.graphql("""
				{ payment(id: "%s") { status amountMinor refundedMinor refunds { amountMinor status } }
				  dailySummary(day: "%s") { paymentsSucceeded paymentsFailed grossMinor refundedMinor netMinor }
				  activity(day: "%s", first: 10) { type amountMinor } }""".formatted(p, today, today))
			.body()
			.path("data");

		assertThat(data.path("payment").path("refundedMinor").asLong()).isEqualTo(5_000);
		assertThat(data.path("payment").path("refunds").get(0).path("status").asString()).isEqualTo("SUCCEEDED");
		JsonNode s = data.path("dailySummary");
		assertThat(s.path("paymentsSucceeded").asInt()).isEqualTo(1);
		assertThat(s.path("paymentsFailed").asInt()).isEqualTo(1);
		assertThat(s.path("netMinor").asLong()).isEqualTo(20_000);
		assertThat(data.path("activity")).hasSize(3);

		// Another merchant asking for this payment gets null, not the payment.
		var merchantE = ApiClient.merchant(mvc, json, "merchant-e");
		assertThat(merchantE.graphql("{ payment(id: \"%s\") { id } }".formatted(p)).body().path("data").path("payment")
			.isNull()).isTrue();
	}

	@Test
	void ourBooksTheProcessorsAndTheHistoryAllAgree() throws Exception {
		faults(Map.of("failNext", 0, "slowNext", 0));
		var merchantF = ApiClient.merchant(mvc, json, "merchant-f");
		String p = merchantF.pay(key(), 15_000).text("id");
		merchantF.refund(p, key(), 5_000);
		faults(Map.of("slowNext", 3)); // leave one UNKNOWN for the reconciler
		merchantF.pay(key(), 8_000);

		reconciler.runOnce();
		Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> outboxDepth() == 0);
		String body = mvc.perform(get("/internal/reconciliation")).andReturn().getResponse().getContentAsString();
		JsonNode report = json.readTree(body);
		assertThat(report.path("ok").asBoolean()).as(body).isTrue();
	}

	private long outboxDepth() {
		return jdbc.sql("select count(*) from outbox").query(Long.class).single();
	}

}
