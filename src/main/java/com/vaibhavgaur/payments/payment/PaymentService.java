package com.vaibhavgaur.payments.payment;

import com.vaibhavgaur.payments.common.ApiErrors;
import com.vaibhavgaur.payments.common.Hashing;
import com.vaibhavgaur.payments.common.NotFoundExceptions;
import com.vaibhavgaur.payments.common.Status;
import com.vaibhavgaur.payments.processor.ProcessorClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

@Service
public class PaymentService {

	public record Result(Payment payment, boolean replayed) {
	}

	private final PaymentRepository payments;

	private final ProcessorClient processor;

	private final Settlement settlement;

	private final TransactionTemplate tx;

	public PaymentService(PaymentRepository payments, ProcessorClient processor, Settlement settlement,
			TransactionTemplate tx) {
		this.payments = payments;
		this.processor = processor;
		this.settlement = settlement;
		this.tx = tx;
	}

	/**
	 * 1. Claim the idempotency key by inserting the payment as PROCESSING (own short transaction).
	 * 2. Call the processor outside any transaction, retrying transient errors with backoff; the payment id
	 *    is the processor's idempotency key, so a retry cannot charge twice.
	 * 3. Settle: final status and its event in one transaction. With no definite answer the payment is left
	 *    UNKNOWN for the reconciler, and the client sees that status.
	 *
	 * <p>A crash between 1 and 3 leaves the payment PROCESSING; the reconciler finishes it.
	 */
	public Result create(long merchantId, String idempotencyKey, PaymentRequest req) {
		String hash = Hashing.sha256(req.canonical());
		UUID id = UUID.randomUUID();
		Boolean inserted = tx.execute(s -> payments.insertIfAbsent(id, merchantId, idempotencyKey, hash, req));
		if (!Boolean.TRUE.equals(inserted)) {
			Payment existing = payments.findByKey(merchantId, idempotencyKey).orElseThrow();
			if (!existing.requestHash().equals(hash)) {
				throw ApiErrors.keyReused();
			}
			if (existing.status() == Status.PROCESSING) {
				throw ApiErrors.inProgress();
			}
			return new Result(existing, true);
		}
		settlement.settlePayment(id, processor.charge(id, req.amountMinor(), req.currency()), "request");
		return new Result(payments.find(id).orElseThrow(), false);
	}

	public Payment get(long merchantId, UUID id) {
		return payments.find(id)
			.filter(p -> p.merchantId() == merchantId)
			.orElseThrow(() -> NotFoundExceptions.payment(id));
	}

}
