package com.vaibhavgaur.payments.recon;

import com.vaibhavgaur.payments.payment.PaymentRepository;
import com.vaibhavgaur.payments.payment.Settlement;
import com.vaibhavgaur.payments.processor.ProcessorClient;
import com.vaibhavgaur.payments.processor.ProcessorResult;
import com.vaibhavgaur.payments.refund.RefundRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Settles what the request path could not: payments and refunds left UNKNOWN (no definite answer from the
 * processor), or stuck in PROCESSING because the instance died mid-request. It asks the processor what
 * actually happened and settles accordingly:
 * <ul>
 * <li>processor has it: settle to its status (the charge that "timed out" but went through becomes SUCCEEDED);
 * <li>processor never received it: FAILED, no money moved;
 * <li>processor still unreachable: try again next round.
 * </ul>
 * Safe on every instance at once: settling is guarded by status, so each item is settled exactly once.
 */
@Component
@ConditionalOnProperty(name = "app.reconciler.enabled", havingValue = "true", matchIfMissing = true)
public class Reconciler {

	private static final Logger log = LoggerFactory.getLogger(Reconciler.class);

	private final PaymentRepository payments;

	private final RefundRepository refunds;

	private final ProcessorClient processor;

	private final Settlement settlement;

	private final int staleSeconds;

	public Reconciler(PaymentRepository payments, RefundRepository refunds, ProcessorClient processor,
			Settlement settlement, @Value("${app.reconciler.stale-processing-seconds:30}") int staleSeconds) {
		this.payments = payments;
		this.refunds = refunds;
		this.processor = processor;
		this.settlement = settlement;
		this.staleSeconds = staleSeconds;
	}

	@Scheduled(fixedDelayString = "${app.reconciler.interval-ms:2000}")
	public void run() {
		try {
			runOnce();
		}
		catch (RuntimeException ex) {
			log.warn("reconciliation round failed: {}", ex.toString());
		}
	}

	/** Returns how many items it settled. */
	public int runOnce() {
		int settled = 0;
		for (UUID id : payments.unsettled(staleSeconds, 200)) {
			ProcessorResult r = processor.getCharge(id);
			if (r.outcome() != ProcessorResult.Outcome.UNKNOWN && settlement.settlePayment(id, r, "reconciler")) {
				settled++;
			}
		}
		for (UUID id : refunds.unsettled(staleSeconds, 200)) {
			ProcessorResult r = processor.getRefund(id);
			if (r.outcome() != ProcessorResult.Outcome.UNKNOWN && settlement.settleRefund(id, r, "reconciler")) {
				settled++;
			}
		}
		if (settled > 0) {
			log.info("reconciler settled {} payments/refunds", settled);
		}
		return settled;
	}

}
