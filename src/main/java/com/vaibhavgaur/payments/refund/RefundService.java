package com.vaibhavgaur.payments.refund;

import com.vaibhavgaur.payments.common.ApiErrors;
import com.vaibhavgaur.payments.common.Hashing;
import com.vaibhavgaur.payments.common.NotFoundExceptions;
import com.vaibhavgaur.payments.common.Status;
import com.vaibhavgaur.payments.payment.Payment;
import com.vaibhavgaur.payments.payment.PaymentRepository;
import com.vaibhavgaur.payments.payment.Settlement;
import com.vaibhavgaur.payments.processor.ProcessorClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

@Service
public class RefundService {

	public record Result(Refund refund, boolean replayed) {
	}

	private final RefundRepository refunds;

	private final PaymentRepository payments;

	private final ProcessorClient processor;

	private final Settlement settlement;

	private final TransactionTemplate tx;

	public RefundService(RefundRepository refunds, PaymentRepository payments, ProcessorClient processor,
			Settlement settlement, TransactionTemplate tx) {
		this.refunds = refunds;
		this.payments = payments;
		this.processor = processor;
		this.settlement = settlement;
		this.tx = tx;
	}

	/**
	 * Reserve, then call, then settle. The amount is reserved on the payment before the processor is called,
	 * so the refundable balance is never overcommitted, even with many concurrent refunds. A failed refund
	 * gives its reservation back when it settles.
	 */
	public Result create(long merchantId, UUID paymentId, String key, RefundRequest req) {
		String hash = Hashing.sha256(paymentId + "|" + req.amountMinor());
		UUID id = UUID.randomUUID();
		Boolean created = tx.execute(s -> {
			Payment p = payments.find(paymentId)
				.filter(x -> x.merchantId() == merchantId)
				.orElseThrow(() -> NotFoundExceptions.payment(paymentId));
			if (!refunds.insertIfAbsent(id, p.id(), merchantId, key, hash, req.amountMinor())) {
				return false; // key seen before: answered below, outside this transaction
			}
			if (!payments.reserveRefund(p.id(), merchantId, req.amountMinor())) {
				// Throwing rolls back the refund row too, so a later retry with this key is judged afresh.
				throw ApiErrors.conflict(p.status() != Status.SUCCEEDED
						? "Only a SUCCEEDED payment can be refunded; this one is " + p.status()
						: "Refund exceeds the refundable amount (" + (p.amountMinor() - p.refundedMinor()) + " left)");
			}
			return true;
		});
		if (!Boolean.TRUE.equals(created)) {
			Refund existing = refunds.findByKey(merchantId, key).orElseThrow();
			if (!existing.requestHash().equals(hash)) {
				throw ApiErrors.keyReused();
			}
			if (existing.status() == Status.PROCESSING) {
				throw ApiErrors.inProgress();
			}
			return new Result(existing, true);
		}
		settlement.settleRefund(id, processor.refund(id, paymentId, req.amountMinor()), "request");
		return new Result(refunds.find(id).orElseThrow(), false);
	}

}
