package com.vaibhavgaur.payments.payment;

import com.vaibhavgaur.payments.merchant.MerchantDirectory;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
public class PaymentController {

	private final PaymentService service;

	private final MerchantDirectory merchants;

	public PaymentController(PaymentService service, MerchantDirectory merchants) {
		this.service = service;
		this.merchants = merchants;
	}

	/**
	 * 201 with the outcome (SUCCEEDED, FAILED, or UNKNOWN when the processor gave no answer yet); 200 with
	 * Idempotent-Replayed: true for a repeated key; 409 while the first request with the key is still running.
	 */
	@PostMapping("/v1/payments")
	public ResponseEntity<PaymentView> create(@AuthenticationPrincipal Jwt token,
			@RequestHeader("Idempotency-Key") @Pattern(regexp = "[A-Za-z0-9._:-]{8,64}") String key,
			@Valid @RequestBody PaymentRequest req) {
		PaymentService.Result r = service.create(merchants.merchantOf(token), key, req);
		return ResponseEntity.status(r.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
			.header("Idempotent-Replayed", Boolean.toString(r.replayed()))
			.body(PaymentView.of(r.payment()));
	}

	@GetMapping("/v1/payments/{id}")
	public PaymentView get(@AuthenticationPrincipal Jwt token, @PathVariable UUID id) {
		return PaymentView.of(service.get(merchants.merchantOf(token), id));
	}

}
