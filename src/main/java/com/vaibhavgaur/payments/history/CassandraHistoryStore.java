package com.vaibhavgaur.payments.history;

import com.datastax.oss.driver.api.core.ConsistencyLevel;
import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.PreparedStatement;
import com.datastax.oss.driver.api.core.cql.Row;
import com.vaibhavgaur.payments.events.PaymentEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Cassandra / Amazon Keyspaces. The table is shaped by its one query, "a merchant's events for a day, newest
 * first": partition key (merchant_id, day) keeps a partition bounded (one merchant, one day) and spreads
 * merchants across nodes; clustering by occurred_at desc serves the query in storage order.
 *
 * <p>Writes are plain upserts keyed by event id, so a redelivered event rewrites the same row. No lightweight
 * transactions, no counters: both are costly in Keyspaces. LOCAL_QUORUM is what Keyspaces requires for writes.
 */
@Component
@ConditionalOnProperty(name = "app.cassandra.enabled", havingValue = "true", matchIfMissing = true)
public class CassandraHistoryStore implements HistoryStore {

	private final CqlSession session;

	private final PreparedStatement insert;

	private final PreparedStatement select;

	private final PreparedStatement count;

	public CassandraHistoryStore(CqlSession session, @Value("${app.cassandra.keyspace:payments_history}") String ks,
			@Value("${app.cassandra.create-schema:false}") boolean createSchema) {
		this.session = session;
		if (createSchema) { // local and CI; in AWS, infra/keyspaces.tf creates both
			session.execute("create keyspace if not exists " + ks
					+ " with replication = {'class': 'SimpleStrategy', 'replication_factor': 1}");
			session.execute("""
					create table if not exists %s.events_by_merchant_day (
					  merchant_id bigint, day date, occurred_at timestamp, event_id uuid,
					  type text, payment_id uuid, refund_id uuid, amount_minor bigint, currency text,
					  primary key ((merchant_id, day), occurred_at, event_id)
					) with clustering order by (occurred_at desc, event_id asc)""".formatted(ks));
		}
		String table = ks + ".events_by_merchant_day";
		this.insert = session.prepare("insert into " + table
				+ " (merchant_id, day, occurred_at, event_id, type, payment_id, refund_id, amount_minor, currency)"
				+ " values (?, ?, ?, ?, ?, ?, ?, ?, ?)");
		this.select = session.prepare("select event_id, type, payment_id, refund_id, amount_minor, currency, occurred_at"
				+ " from " + table + " where merchant_id = ? and day = ? limit ?");
		// Counted client-side: Amazon Keyspaces does not support every aggregate, and a partition is one day.
		this.count = session.prepare("select event_id from " + table + " where merchant_id = ? and day = ?");
	}

	@Override
	public void record(PaymentEvent e) {
		session.execute(insert.bind(e.merchantId(), LocalDate.ofInstant(e.occurredAt(), ZoneOffset.UTC), e.occurredAt(),
				e.eventId(), e.type(), e.paymentId(), e.refundId(), e.amountMinor(), e.currency())
			.setConsistencyLevel(ConsistencyLevel.LOCAL_QUORUM));
	}

	@Override
	public List<HistoryEntry> events(long merchantId, LocalDate day, int limit) {
		return session.execute(select.bind(merchantId, day, limit).setConsistencyLevel(ConsistencyLevel.LOCAL_QUORUM))
			.all()
			.stream()
			.map(CassandraHistoryStore::entry)
			.toList();
	}

	@Override
	public long count(long merchantId, LocalDate day) {
		long n = 0;
		for (Row ignored : session.execute(count.bind(merchantId, day).setConsistencyLevel(ConsistencyLevel.LOCAL_QUORUM))) {
			n++; // iterating fetches every page
		}
		return n;
	}

	private static HistoryEntry entry(Row r) {
		return new HistoryEntry(r.getUuid("event_id"), r.getString("type"), r.getUuid("payment_id"),
				r.getUuid("refund_id"), r.getLong("amount_minor"), r.getString("currency"), r.getInstant("occurred_at"));
	}

}
