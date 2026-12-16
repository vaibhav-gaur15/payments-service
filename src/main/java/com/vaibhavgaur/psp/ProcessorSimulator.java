package com.vaibhavgaur.psp;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

@RestController
class ProcessorSimulator {

	record ChargeRequest(String id, long amountMinor, String currency) {
	}

	record RefundRequest(String id, String chargeId, long amountMinor) {
	}

	/** status is SUCCEEDED or DECLINED. */
	record Result(String id, String status, String reason, long amountMinor) {
	}

	record Stats(long chargesSucceeded, long chargedMinor, long refundsSucceeded, long refundedMinor,
			long duplicateRequests, long injected503s, long injectedSlowResponses) {
	}

	private final Map<String, Result> charges = new ConcurrentHashMap<>();

	private final Map<String, Result> refunds = new ConcurrentHashMap<>();

	private final AtomicLong duplicates = new AtomicLong();

	private final AtomicLong injected503 = new AtomicLong();

	private final AtomicLong injectedSlow = new AtomicLong();

	/**
	 * Fault injection, adjustable at runtime: random rates for load tests, and "the next N calls" counters
	 * for tests that need a fault to happen exactly once.
	 */
	record Faults(Double unavailableRate, Double slowRate, Integer failNext, Integer slowNext) {
	}

	private volatile double unavailableRate;

	private volatile double slowRate;

	private final java.util.concurrent.atomic.AtomicInteger failNext = new java.util.concurrent.atomic.AtomicInteger();

	private final java.util.concurrent.atomic.AtomicInteger slowNext = new java.util.concurrent.atomic.AtomicInteger();

	private final long slowMillis;

	private final long latencyMillis;

	ProcessorSimulator(@Value("${psp.unavailable-rate:0.05}") double unavailableRate,
			@Value("${psp.slow-rate:0.02}") double slowRate, @Value("${psp.slow-millis:3000}") long slowMillis,
			@Value("${psp.latency-millis:20}") long latencyMillis) {
		this.unavailableRate = unavailableRate;
		this.slowRate = slowRate;
		this.slowMillis = slowMillis;
		this.latencyMillis = latencyMillis;
	}

	/**
	 * Charges at most once per id. Amounts ending in 13 (minor units) are declined, so tests can ask for a
	 * decline deterministically.
	 */
	@PostMapping("/charges")
	ResponseEntity<Result> charge(@RequestBody ChargeRequest req) throws InterruptedException {
		if (failBeforeProcessing()) {
			return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
		}
		boolean[] created = { false };
		Result r = charges.computeIfAbsent(req.id(), id -> {
			created[0] = true;
			return req.amountMinor() % 100 == 13 ? new Result(id, "DECLINED", "insufficient_funds", req.amountMinor())
					: new Result(id, "SUCCEEDED", null, req.amountMinor());
		});
		if (!created[0]) {
			duplicates.incrementAndGet();
		}
		respondSlowlySometimes();
		return ResponseEntity.ok(r);
	}

	@GetMapping("/charges/{id}")
	ResponseEntity<Result> getCharge(@PathVariable String id) {
		Result r = charges.get(id);
		return r == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(r);
	}

	@PostMapping("/refunds")
	ResponseEntity<Result> refund(@RequestBody RefundRequest req) throws InterruptedException {
		if (failBeforeProcessing()) {
			return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
		}
		Result charge = charges.get(req.chargeId());
		if (charge == null || !"SUCCEEDED".equals(charge.status())) {
			return ResponseEntity.unprocessableContent().build();
		}
		boolean[] created = { false };
		Result r = refunds.computeIfAbsent(req.id(), id -> {
			created[0] = true;
			return new Result(id, "SUCCEEDED", null, req.amountMinor());
		});
		if (!created[0]) {
			duplicates.incrementAndGet();
		}
		respondSlowlySometimes();
		return ResponseEntity.ok(r);
	}

	@GetMapping("/refunds/{id}")
	ResponseEntity<Result> getRefund(@PathVariable String id) {
		Result r = refunds.get(id);
		return r == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(r);
	}

	@PostMapping("/admin/faults")
	Faults faults(@RequestBody Faults f) {
		if (f.unavailableRate() != null) {
			unavailableRate = f.unavailableRate();
		}
		if (f.slowRate() != null) {
			slowRate = f.slowRate();
		}
		if (f.failNext() != null) {
			failNext.set(f.failNext());
		}
		if (f.slowNext() != null) {
			slowNext.set(f.slowNext());
		}
		return new Faults(unavailableRate, slowRate, failNext.get(), slowNext.get());
	}

	/** What the processor believes happened; the payments service reconciles against this. */
	@GetMapping("/stats")
	Stats stats() {
		var ok = charges.values().stream().filter(r -> "SUCCEEDED".equals(r.status())).toList();
		return new Stats(ok.size(), ok.stream().mapToLong(Result::amountMinor).sum(), refunds.size(),
				refunds.values().stream().mapToLong(Result::amountMinor).sum(), duplicates.get(), injected503.get(),
				injectedSlow.get());
	}

	private boolean failBeforeProcessing() throws InterruptedException {
		Thread.sleep(latencyMillis);
		if (takeOne(failNext) || ThreadLocalRandom.current().nextDouble() < unavailableRate) {
			injected503.incrementAndGet();
			return true;
		}
		return false;
	}

	private static boolean takeOne(java.util.concurrent.atomic.AtomicInteger counter) {
		return counter.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0;
	}

	/** The work is done and recorded; the answer is late. The caller times out and cannot tell what happened. */
	private void respondSlowlySometimes() throws InterruptedException {
		if (takeOne(slowNext) || ThreadLocalRandom.current().nextDouble() < slowRate) {
			injectedSlow.incrementAndGet();
			Thread.sleep(slowMillis);
		}
	}

}
