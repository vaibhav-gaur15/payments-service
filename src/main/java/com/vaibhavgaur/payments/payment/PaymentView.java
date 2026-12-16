package com.vaibhavgaur.payments.payment;

import com.vaibhavgaur.payments.common.Status;

import java.time.Instant;
import java.util.UUID;

public record PaymentView(UUID id, long amountMinor, String currency, Status status, String failureReason,
		long refundedMinor, Instant createdAt) {

	public static PaymentView of(Payment p) {
		return new PaymentView(p.id(), p.amountMinor(), p.currency(), p.status(), p.failureReason(), p.refundedMinor(),
				p.createdAt());
	}

}
