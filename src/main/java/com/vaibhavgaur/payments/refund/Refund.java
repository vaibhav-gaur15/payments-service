package com.vaibhavgaur.payments.refund;

import com.vaibhavgaur.payments.common.Status;

import java.time.Instant;
import java.util.UUID;

public record Refund(UUID id, UUID paymentId, long merchantId, long amountMinor, Status status, String failureReason,
		String requestHash, Instant createdAt) {
}
