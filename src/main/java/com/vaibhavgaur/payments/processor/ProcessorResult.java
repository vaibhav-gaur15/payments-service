package com.vaibhavgaur.payments.processor;

/**
 * What the processor told us. UNKNOWN means it never gave a definite answer (timeouts, 5xx after every
 * retry): the money may or may not have moved, and only asking again later can tell.
 */
public record ProcessorResult(Outcome outcome, String reason) {

	public enum Outcome {

		SUCCEEDED, DECLINED, NOT_FOUND, UNKNOWN

	}

	static ProcessorResult of(Outcome outcome) {
		return new ProcessorResult(outcome, null);
	}

}
