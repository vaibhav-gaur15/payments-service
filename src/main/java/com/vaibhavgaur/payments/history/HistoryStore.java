package com.vaibhavgaur.payments.history;

import com.vaibhavgaur.payments.events.PaymentEvent;

import java.time.LocalDate;
import java.util.List;

/**
 * A merchant's transaction history, one partition per merchant per day (UTC). Written from the event stream,
 * so it trails Postgres by however long the queue takes: it is eventually consistent by design, and the
 * reconciliation report measures the gap.
 */
public interface HistoryStore {

	/** Idempotent: writing the same event twice leaves one row. */
	void record(PaymentEvent event);

	/** Newest first. */
	List<HistoryEntry> events(long merchantId, LocalDate day, int limit);

	long count(long merchantId, LocalDate day);

}
