package com.vaibhavgaur.payments.common;

/** Shared by payments and refunds. See V1__init.sql for what each state means. */
public enum Status {

	PROCESSING, SUCCEEDED, FAILED, UNKNOWN;

	public boolean isFinal() {
		return this == SUCCEEDED || this == FAILED;
	}

}
