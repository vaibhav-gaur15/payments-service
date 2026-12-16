package com.vaibhavgaur.payments.payment;

import com.vaibhavgaur.payments.common.Status;
import com.vaibhavgaur.payments.events.Outbox;
import com.vaibhavgaur.payments.events.PaymentEvent;
import com.vaibhavgaur.payments.processor.ProcessorResult;
import com.vaibhavgaur.payments.refund.Refund;
import com.vaibhavgaur.payments.refund.RefundRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * Turns a processor answer into a final status plus its event, in one transaction. Used by the request
 * path and by the reconciler; whichever settles first wins, and the event is written exactly once.
 */
@Component
public class Settlement {

	private final PaymentRepository payments;

	private final RefundRepository refunds;

	private final Outbox outbox;

	private final MeterRegistry metrics;

	public Settlement(PaymentRepository payments, RefundRepository refunds, Outbox outbox, MeterRegistry metrics) {
		this.payments = payments;
		this.refunds = refunds;
		this.outbox = outbox;
		this.metrics = metrics;
	}

	/** Returns true if this call settled the payment (false: someone else did, or the outcome is still unknown). */
	@Transactional
	public boolean settlePayment(UUID paymentId, ProcessorResult r, String settledBy) {
		Status to = statusFor(r);
		String reason = r.outcome() == ProcessorResult.Outcome.NOT_FOUND ? "not_received_by_processor" : r.reason();
		if (!payments.settle(paymentId, to, to == Status.FAILED ? reason : null)) {
			return false;
		}
		if (to.isFinal()) {
			Payment p = payments.find(paymentId).orElseThrow();
			outbox.add(new PaymentEvent(UUID.randomUUID(), to == Status.SUCCEEDED ? "payment.succeeded" : "payment.failed",
					p.merchantId(), p.id(), null, p.amountMinor(), p.currency(), p.failureReason(), Instant.now()));
			metrics.counter("payments.settled", "kind", "payment", "status", to.name(), "by", settledBy).increment();
		}
		return to.isFinal();
	}

	@Transactional
	public boolean settleRefund(UUID refundId, ProcessorResult r, String settledBy) {
		Status to = statusFor(r);
		String reason = r.outcome() == ProcessorResult.Outcome.NOT_FOUND ? "not_received_by_processor" : r.reason();
		if (!refunds.settle(refundId, to, to == Status.FAILED ? reason : null)) {
			return false;
		}
		if (to.isFinal()) {
			Refund rf = refunds.find(refundId).orElseThrow();
			Payment p = payments.find(rf.paymentId()).orElseThrow();
			if (to == Status.FAILED) {
				payments.releaseRefund(rf.paymentId(), rf.amountMinor()); // give the reserved amount back
			}
			outbox.add(new PaymentEvent(UUID.randomUUID(), to == Status.SUCCEEDED ? "refund.succeeded" : "refund.failed",
					p.merchantId(), p.id(), rf.id(), rf.amountMinor(), p.currency(), rf.failureReason(), Instant.now()));
			metrics.counter("payments.settled", "kind", "refund", "status", to.name(), "by", settledBy).increment();
		}
		return to.isFinal();
	}

	private static Status statusFor(ProcessorResult r) {
		return switch (r.outcome()) {
			case SUCCEEDED -> Status.SUCCEEDED;
			case DECLINED, NOT_FOUND -> Status.FAILED;
			case UNKNOWN -> Status.UNKNOWN;
		};
	}

}
