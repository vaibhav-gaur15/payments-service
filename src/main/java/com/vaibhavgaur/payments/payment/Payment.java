package com.vaibhavgaur.payments.payment;

import com.vaibhavgaur.payments.common.Status;

import java.time.Instant;
import java.util.UUID;

public record Payment(UUID id, long merchantId, long amountMinor, String currency, Status status,
		String failureReason, long refundedMinor, String requestHash, Instant createdAt, Instant updatedAt) {
}
