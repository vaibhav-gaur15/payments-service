package com.vaibhavgaur.payments.processor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Exponential backoff with full jitter: wait a random time between 0 and min(cap, base * 2^attempt).
 * Jitter spreads out retries from many requests that failed together, so they don't hit the recovering
 * processor in one synchronized wave.
 */
@Component
public class RetryPolicy {

	private final int maxAttempts;

	private final long baseMillis;

	private final long capMillis;

	public RetryPolicy(@Value("${app.processor.max-attempts:3}") int maxAttempts,
			@Value("${app.processor.backoff-base-ms:100}") long baseMillis,
			@Value("${app.processor.backoff-cap-ms:1000}") long capMillis) {
		this.maxAttempts = maxAttempts;
		this.baseMillis = baseMillis;
		this.capMillis = capMillis;
	}

	public int maxAttempts() {
		return maxAttempts;
	}

	/** Delay before retry number {@code attempt} (1 = the first retry). */
	public long backoffMillis(int attempt) {
		long ceiling = Math.min(capMillis, baseMillis << Math.min(attempt, 20));
		return ThreadLocalRandom.current().nextLong(ceiling + 1);
	}

}
