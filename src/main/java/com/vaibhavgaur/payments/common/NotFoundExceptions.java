package com.vaibhavgaur.payments.common;

import com.vaibhavgaur.payments.common.error.NotFoundException;

import java.util.UUID;

/** Another merchant's payment is reported as not found, never as forbidden: its existence is not disclosed. */
public final class NotFoundExceptions {

	private NotFoundExceptions() {
	}

	public static NotFoundException payment(UUID id) {
		return new NotFoundException("payment", id);
	}

	public static NotFoundException refund(UUID id) {
		return new NotFoundException("refund", id);
	}

}
