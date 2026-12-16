package com.vaibhavgaur.payments;

import com.vaibhavgaur.payments.recon.Reconciler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class PaymentTest extends IntegrationTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JsonMapper json;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	Reconciler reconciler;

	ApiClient merchantA;

	@BeforeEach
	void setUp() {
		merchantA = ApiClient.merchant(mvc, json, "merchant-a");
		faults(Map.of("failNext", 0, "slowNext", 0));
	}

	static String key() {
		return "k-" + UUID.randomUUID();
	}

	@Test
	void chargesOnceAndReplaysTheSameAnswerForARepeatedKey() {
		String key = key();
		var first = merchantA.pay(key, 50_000);
		assertThat(first.status()).isEqualTo(201);
		assertThat(first.text("status")).isEqualTo("SUCCEEDED");
		assertThat(first.replayed()).isEqualTo("false");

		var again = merchantA.pay(key, 50_000);
		assertThat(again.status()).isEqualTo(200);
		assertThat(again.replayed()).isEqualTo("true");
		assertThat(again.text("id")).isEqualTo(first.text("id"));
		assertThat(rowsWithKey(key)).isEqualTo(1);
	}

	@Test
	void sameKeyWithADifferentBodyIsRejected() {
		String key = key();
		merchantA.pay(key, 50_000);
		assertThat(merchantA.pay(key, 60_000).status()).isEqualTo(422);
	}

	@Test
	void aDeclineIsAFinalAnswerAndIsNotRetried() {
		var r = merchantA.pay(key(), 1_013); // the simulator declines amounts ending in 13
		assertThat(r.status()).isEqualTo(201);
		assertThat(r.text("status")).isEqualTo("FAILED");
		assertThat(r.text("failureReason")).isEqualTo("insufficient_funds");
	}

	@Test
	void transientProcessorErrorsAreRetried() {
		faults(Map.of("failNext", 2)); // 503, 503, then a real answer
		var r = merchantA.pay(key(), 20_000);
		assertThat(r.text("status")).isEqualTo("SUCCEEDED");
	}

	@Test
	void whenTheProcessorNeverReceivedTheChargeReconciliationFailsThePayment() {
		faults(Map.of("failNext", 3)); // every attempt gets a 503 before the processor does anything
		var r = merchantA.pay(key(), 20_000);
		assertThat(r.text("status")).isEqualTo("UNKNOWN");

		reconciler.runOnce();
		var after = merchantA.payment(r.text("id"));
		assertThat(after.text("status")).isEqualTo("FAILED");
		assertThat(after.text("failureReason")).isEqualTo("not_received_by_processor");
	}

	@Test
	void whenTheChargeWentThroughButEveryAnswerWasLostReconciliationSucceedsThePayment() {
		// The processor charges the card, then answers after our read timeout, three times running.
		faults(Map.of("slowNext", 3));
		var r = merchantA.pay(key(), 30_000);
		assertThat(r.text("status")).isEqualTo("UNKNOWN");

		reconciler.runOnce();
		assertThat(merchantA.payment(r.text("id")).text("status")).isEqualTo("SUCCEEDED");
	}

	@Test
	void aRetryAfterATimeoutDoesNotChargeTwice() {
		faults(Map.of("slowNext", 1)); // first attempt times out after the charge happened; the retry is answered
		long duplicatesBefore = processorDuplicates();
		var r = merchantA.pay(key(), 40_000);
		assertThat(r.text("status")).isEqualTo("SUCCEEDED");
		assertThat(processorDuplicates()).isEqualTo(duplicatesBefore + 1); // seen twice, charged once
	}

	@Test
	void concurrentRequestsWithOneKeyCreateOnePayment() throws Exception {
		String key = key();
		int n = 16;
		ExecutorService pool = Executors.newFixedThreadPool(n);
		CountDownLatch start = new CountDownLatch(1);
		List<Future<ApiClient.Response>> results = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			results.add(pool.submit(() -> {
				start.await();
				return merchantA.pay(key, 70_000);
			}));
		}
		start.countDown();
		List<Integer> statuses = new ArrayList<>();
		for (Future<ApiClient.Response> f : results) {
			statuses.add(f.get().status());
		}
		pool.shutdown();

		assertThat(statuses).isSubsetOf(201, 200, 409); // 409: first request still in flight; 200: replayed after it
		assertThat(statuses).filteredOn(s -> s == 201).hasSize(1);
		assertThat(rowsWithKey(key)).isEqualTo(1);
	}

	@Test
	void aMerchantCannotSeeAnotherMerchantsPayment() {
		var r = merchantA.pay(key(), 10_000);
		var merchantB = ApiClient.merchant(mvc, json, "merchant-b");
		assertThat(merchantB.payment(r.text("id")).status()).isEqualTo(404);
	}

	@Test
	void scopesAreEnforced() throws Exception {
		var readOnly = new ApiClient(mvc, json, "merchant-a", "SCOPE_payments/read");
		assertThat(readOnly.pay(key(), 10_000).status()).isEqualTo(403);
		assertThat(mvc.perform(post("/v1/payments")).andReturn().getResponse().getStatus()).isEqualTo(401);
		assertThat(mvc.perform(get("/actuator/health")).andReturn().getResponse().getStatus()).isEqualTo(200);
	}

	@Test
	void invalidRequestsAreRejected() {
		assertThat(merchantA.pay("short", 10_000).status()).isEqualTo(400); // key under 8 characters
		assertThat(merchantA.pay(key(), 0).status()).isEqualTo(400);
	}

	private long rowsWithKey(String key) {
		return jdbc.sql("select count(*) from payments where idempotency_key = ?").param(key).query(Long.class).single();
	}

	private static long processorDuplicates() {
		return org.springframework.web.client.RestClient.create(PROCESSOR_URL)
			.get()
			.uri("/stats")
			.retrieve()
			.body(com.vaibhavgaur.payments.processor.ProcessorClient.Stats.class)
			.duplicateRequests();
	}

}
