package com.vaibhavgaur.payments.refund;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

public record RefundRequest(@Min(1) @Max(1_000_000_000) long amountMinor) {
}
