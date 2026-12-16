package com.vaibhavgaur.payments.refund;

import com.vaibhavgaur.payments.common.Status;
import com.vaibhavgaur.payments.merchant.MerchantDirectory;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
public class RefundController {

	public record RefundView(UUID id, UUID paymentId, long amountMinor, Status status, String failureReason,
			Instant createdAt) {

		static RefundView of(Refund r) {
			return new RefundView(r.id(), r.paymentId(), r.amountMinor(), r.status(), r.failureReason(), r.createdAt());
		}

	}

	private final RefundService service;

	private final MerchantDirectory merchants;

	public RefundController(RefundService service, MerchantDirectory merchants) {
		this.service = service;
		this.merchants = merchants;
	}

	@PostMapping("/v1/payments/{paymentId}/refunds")
	public ResponseEntity<RefundView> create(@AuthenticationPrincipal Jwt token, @PathVariable UUID paymentId,
			@RequestHeader("Idempotency-Key") @Pattern(regexp = "[A-Za-z0-9._:-]{8,64}") String key,
			@Valid @RequestBody RefundRequest req) {
		RefundService.Result r = service.create(merchants.merchantOf(token), paymentId, key, req);
		return ResponseEntity.status(r.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
			.header("Idempotent-Replayed", Boolean.toString(r.replayed()))
			.body(RefundView.of(r.refund()));
	}

}
