package com.vaibhavgaur.payments.processor;

import com.vaibhavgaur.payments.processor.ProcessorResult.Outcome;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Talks to the card processor. Every call carries our own id (payment or refund id), and the processor
 * treats it as an idempotency key, which is what makes retrying a timed-out charge safe: the second attempt
 * cannot charge the card again.
 *
 * <p>Retries: timeouts, connection errors and 5xx. Not retried: a decline or any other 4xx, which is an answer.
 */
@Component
public class ProcessorClient {

	private static final Logger log = LoggerFactory.getLogger(ProcessorClient.class);

	public record Stats(long chargesSucceeded, long chargedMinor, long refundsSucceeded, long refundedMinor,
			long duplicateRequests, long injected503s, long injectedSlowResponses) {
	}

	record Body(String id, String status, String reason, long amountMinor) {
	}

	private static final class Transient extends RuntimeException {

		Transient(String message, Throwable cause) {
			super(message, cause);
		}

	}

	private final RestClient http;

	private final RetryPolicy retry;

	private final MeterRegistry metrics;

	public ProcessorClient(RestClient.Builder builder, RetryPolicy retry, MeterRegistry metrics,
			@Value("${app.processor.base-url}") String baseUrl,
			@Value("${app.processor.connect-timeout-ms:500}") long connectTimeoutMs,
			@Value("${app.processor.read-timeout-ms:1000}") long readTimeoutMs) {
		var jdk = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(connectTimeoutMs)).build();
		var factory = new JdkClientHttpRequestFactory(jdk);
		factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
		this.http = builder.baseUrl(baseUrl).requestFactory(factory).build();
		this.retry = retry;
		this.metrics = metrics;
	}

	public ProcessorResult charge(UUID paymentId, long amountMinor, String currency) {
		return withRetries("charge", () -> post("/charges",
				Map.of("id", paymentId.toString(), "amountMinor", amountMinor, "currency", currency)));
	}

	public ProcessorResult refund(UUID refundId, UUID paymentId, long amountMinor) {
		return withRetries("refund", () -> post("/refunds",
				Map.of("id", refundId.toString(), "chargeId", paymentId.toString(), "amountMinor", amountMinor)));
	}

	public ProcessorResult getCharge(UUID paymentId) {
		return withRetries("get_charge", () -> get("/charges/" + paymentId));
	}

	public ProcessorResult getRefund(UUID refundId) {
		return withRetries("get_refund", () -> get("/refunds/" + refundId));
	}

	public Stats stats() {
		return http.get().uri("/stats").retrieve().body(Stats.class);
	}

	private ProcessorResult withRetries(String op, Supplier<ProcessorResult> call) {
		for (int attempt = 1;; attempt++) {
			try {
				ProcessorResult r = call.get();
				metrics.counter("payments.processor.calls", "op", op, "outcome", r.outcome().name()).increment();
				return r;
			}
			catch (Transient ex) {
				metrics.counter("payments.processor.calls", "op", op, "outcome", "TRANSIENT_ERROR").increment();
				if (attempt >= retry.maxAttempts()) {
					log.warn("processor {} gave no answer after {} attempts: {}", op, attempt, ex.getMessage());
					return ProcessorResult.of(Outcome.UNKNOWN);
				}
				metrics.counter("payments.processor.retries", "op", op).increment();
				sleep(retry.backoffMillis(attempt));
			}
		}
	}

	private ProcessorResult post(String path, Object body) {
		return exchange(() -> http.post().uri(path).body(body).exchange((req, res) -> toResult(res.getStatusCode(),
				res.getStatusCode().is2xxSuccessful() ? res.bodyTo(Body.class) : null)));
	}

	private ProcessorResult get(String path) {
		return exchange(() -> http.get().uri(path).exchange((req, res) -> toResult(res.getStatusCode(),
				res.getStatusCode().is2xxSuccessful() ? res.bodyTo(Body.class) : null)));
	}

	private static ProcessorResult exchange(Supplier<ProcessorResult> s) {
		try {
			return s.get();
		}
		catch (ResourceAccessException ex) { // timeouts and connection failures
			throw new Transient(ex.getMessage(), ex);
		}
	}

	private static ProcessorResult toResult(HttpStatusCode status, Body body) {
		if (status.is5xxServerError()) {
			throw new Transient("processor returned " + status.value(), null);
		}
		if (status.value() == 404) {
			return ProcessorResult.of(Outcome.NOT_FOUND);
		}
		if (status.is4xxClientError() || body == null) {
			return new ProcessorResult(Outcome.DECLINED, "processor_rejected_" + status.value());
		}
		return "SUCCEEDED".equals(body.status()) ? ProcessorResult.of(Outcome.SUCCEEDED)
				: new ProcessorResult(Outcome.DECLINED, body.reason());
	}

	private static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("interrupted while backing off", ex);
		}
	}

}
