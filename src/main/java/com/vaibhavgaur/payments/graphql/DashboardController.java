package com.vaibhavgaur.payments.graphql;

import com.vaibhavgaur.payments.history.HistoryEntry;
import com.vaibhavgaur.payments.history.HistoryStore;
import com.vaibhavgaur.payments.merchant.MerchantDirectory;
import com.vaibhavgaur.payments.payment.Payment;
import com.vaibhavgaur.payments.payment.PaymentRepository;
import com.vaibhavgaur.payments.refund.Refund;
import com.vaibhavgaur.payments.refund.RefundRepository;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.BatchMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Controller;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Controller
public class DashboardController {

	/** A day's summary reads at most this many events; a busier merchant would need pre-aggregated totals. */
	static final int SUMMARY_LIMIT = 10_000;

	public record DailySummary(String day, int paymentsSucceeded, int paymentsFailed, long grossMinor,
			long refundedMinor, long netMinor) {
	}

	private final MerchantDirectory merchants;

	private final PaymentRepository payments;

	private final RefundRepository refunds;

	private final HistoryStore history;

	public DashboardController(MerchantDirectory merchants, PaymentRepository payments, RefundRepository refunds,
			HistoryStore history) {
		this.merchants = merchants;
		this.payments = payments;
		this.refunds = refunds;
		this.history = history;
	}

	@QueryMapping
	public Payment payment(@AuthenticationPrincipal Jwt token, @Argument UUID id) {
		long merchant = merchants.merchantOf(token);
		return payments.find(id).filter(p -> p.merchantId() == merchant).orElse(null);
	}

	/** One SQL query for the refunds of every payment in the response, however many there are. */
	@BatchMapping(typeName = "Payment", field = "refunds")
	public Map<Payment, List<Refund>> refunds(List<Payment> list) {
		Map<UUID, List<Refund>> byPayment = refunds.forPayments(list.stream().map(Payment::id).toList())
			.stream()
			.collect(Collectors.groupingBy(Refund::paymentId));
		return list.stream().collect(Collectors.toMap(p -> p, p -> byPayment.getOrDefault(p.id(), List.of())));
	}

	@QueryMapping
	public List<HistoryEntry> activity(@AuthenticationPrincipal Jwt token, @Argument String day, @Argument int first) {
		return history.events(merchants.merchantOf(token), LocalDate.parse(day), Math.min(Math.max(first, 1), 500));
	}

	@QueryMapping
	public DailySummary dailySummary(@AuthenticationPrincipal Jwt token, @Argument String day) {
		List<HistoryEntry> events = history.events(merchants.merchantOf(token), LocalDate.parse(day), SUMMARY_LIMIT);
		int ok = 0;
		int failed = 0;
		long gross = 0;
		long refunded = 0;
		for (HistoryEntry e : events) {
			switch (e.type()) {
				case "payment.succeeded" -> {
					ok++;
					gross += e.amountMinor();
				}
				case "payment.failed" -> failed++;
				case "refund.succeeded" -> refunded += e.amountMinor();
				default -> {
				}
			}
		}
		return new DailySummary(day, ok, failed, gross, refunded, gross - refunded);
	}


}
