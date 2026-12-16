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

class RefundTest extends IntegrationTest {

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
	void twentyConcurrentRefundsCannotRefundMoreThanWasCharged() throws Exception {
		String paymentId = merchantA.pay(key(), 10_000).text("id");
		int n = 20; // 20 x 1,000 asked for, 10,000 available: exactly 10 may succeed
		ExecutorService pool = Executors.newFixedThreadPool(n);
		CountDownLatch start = new CountDownLatch(1);
		List<Future<ApiClient.Response>> results = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			results.add(pool.submit(() -> {
				start.await();
				return merchantA.refund(paymentId, key(), 1_000);
			}));
		}
		start.countDown();
		int created = 0;
		int rejected = 0;
		for (Future<ApiClient.Response> f : results) {
			int s = f.get().status();
			if (s == 201) {
				created++;
			}
			else if (s == 409) {
				rejected++;
			}
		}
		pool.shutdown();

		assertThat(created).isEqualTo(10);
		assertThat(rejected).isEqualTo(10);
		assertThat(merchantA.payment(paymentId).body().path("refundedMinor").asLong()).isEqualTo(10_000);
		assertThat(jdbc.sql("select coalesce(sum(amount_minor), 0) from refunds where payment_id = ? and status = 'SUCCEEDED'")
			.param(UUID.fromString(paymentId))
			.query(Long.class)
			.single()).isEqualTo(10_000);
	}

	@Test
	void aRefundIsIdempotentToo() {
		String paymentId = merchantA.pay(key(), 10_000).text("id");
		String key = key();
		var first = merchantA.refund(paymentId, key, 4_000);
		var again = merchantA.refund(paymentId, key, 4_000);
		assertThat(first.status()).isEqualTo(201);
		assertThat(again.status()).isEqualTo(200);
		assertThat(again.text("id")).isEqualTo(first.text("id"));
		assertThat(merchantA.payment(paymentId).body().path("refundedMinor").asLong()).isEqualTo(4_000);
	}

	@Test
	void aFailedRefundGivesItsReservationBack() {
		String paymentId = merchantA.pay(key(), 10_000).text("id");
		faults(Map.of("failNext", 3)); // the processor never receives the refund
		var r = merchantA.refund(paymentId, key(), 6_000);
		assertThat(r.text("status")).isEqualTo("UNKNOWN");
		// While the outcome is unknown, the amount stays reserved: no other refund can spend it.
		assertThat(merchantA.refund(paymentId, key(), 6_000).status()).isEqualTo(409);

		reconciler.runOnce();
		assertThat(merchantA.payment(paymentId).body().path("refundedMinor").asLong()).isZero();
		assertThat(merchantA.refund(paymentId, key(), 6_000).text("status")).isEqualTo("SUCCEEDED");
	}

	@Test
	void onlySucceededPaymentsCanBeRefunded() {
		String declined = merchantA.pay(key(), 2_013).text("id");
		assertThat(merchantA.refund(declined, key(), 1_000).status()).isEqualTo(409);
	}

	@Test
	void aMerchantCannotRefundAnotherMerchantsPayment() {
		String paymentId = merchantA.pay(key(), 10_000).text("id");
		var merchantB = ApiClient.merchant(mvc, json, "merchant-b");
		assertThat(merchantB.refund(paymentId, key(), 1_000).status()).isEqualTo(404);
	}

}
