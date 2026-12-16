package com.vaibhavgaur.payments.events;

import java.time.Instant;
import java.util.UUID;

/**
 * Published to SNS (FIFO) for every final outcome. Consumers must tolerate seeing one twice: SNS/SQS FIFO
 * deduplicate within five minutes, not forever, so every consumer here is idempotent by eventId.
 *
 * @param type payment.succeeded, payment.failed, refund.succeeded or refund.failed
 * @param refundId null for payment events
 */
public record PaymentEvent(UUID eventId, String type, long merchantId, UUID paymentId, UUID refundId,
		long amountMinor, String currency, String reason, Instant occurredAt) {

	/** All events of one merchant share a FIFO message group, so they arrive in the order they happened. */
	public String groupId() {
		return "merchant-" + merchantId;
	}

}
