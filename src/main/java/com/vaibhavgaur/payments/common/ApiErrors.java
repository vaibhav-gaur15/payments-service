package com.vaibhavgaur.payments.common;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public final class ApiErrors {

	private ApiErrors() {
	}

	public static ResponseStatusException keyReused() {
		return new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,
				"This Idempotency-Key was already used with a different request body");
	}

	/** The first request with this key is still talking to the processor; the client should retry shortly. */
	public static ResponseStatusException inProgress() {
		return new ResponseStatusException(HttpStatus.CONFLICT,
				"A request with this Idempotency-Key is still in progress; retry in a second");
	}

	public static ResponseStatusException conflict(String message) {
		return new ResponseStatusException(HttpStatus.CONFLICT, message);
	}

}
