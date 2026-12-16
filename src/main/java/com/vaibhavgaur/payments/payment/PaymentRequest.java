package com.vaibhavgaur.payments.payment;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/** Amounts are minor units: 12345 with INR means Rs 123.45. The cap keeps sums far from overflow. */
public record PaymentRequest(@Min(1) @Max(1_000_000_000) long amountMinor,
		@NotNull @Pattern(regexp = "[A-Z]{3}") String currency) {

	public String canonical() {
		return amountMinor + "|" + currency;
	}

}
