package com.vaibhavgaur.payments.history;

import java.time.Instant;
import java.util.UUID;

public record HistoryEntry(UUID eventId, String type, UUID paymentId, UUID refundId, long amountMinor,
		String currency, Instant occurredAt) {
}
