package com.vaibhavgaur.payments.events;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;

/**
 * Publishes outbox rows to SNS in id order, then deletes them.
 *
 * <p><b>Ordering.</b> FIFO ordering is only as good as the order we publish in. Two API instances relaying at
 * once could publish one merchant's events out of order, so only the holder of a Postgres advisory lock
 * relays; the others skip the round. A failed publish rolls back the whole batch, and the rows are sent again
 * next round in the same order; SNS FIFO drops the ones it already has (same deduplication id within 5
 * minutes).
 */
@Component
public class OutboxRelay {

	private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

	static final long ADVISORY_LOCK_KEY = 7_340_002L;

	static final int BATCH = 200;

	private record Row(long id, String eventId, String groupId, String payload) {
	}

	private final JdbcClient jdbc;

	private final TransactionTemplate tx;

	private final EventPublisher publisher;

	private final Counter published;

	public OutboxRelay(JdbcClient jdbc, TransactionTemplate tx, EventPublisher publisher, MeterRegistry metrics) {
		this.jdbc = jdbc;
		this.tx = tx;
		this.publisher = publisher;
		this.published = Counter.builder("payments.outbox.published").register(metrics);
		Gauge.builder("payments.outbox.depth", this, OutboxRelay::depth).register(metrics);
	}

	@Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:50}")
	public void drain() {
		try {
			while (relayBatch() == BATCH) {
				// full batch: there may be more
			}
		}
		catch (RuntimeException ex) {
			log.warn("outbox relay failed, will retry: {}", ex.toString());
		}
	}

	int relayBatch() {
		Integer n = tx.execute(status -> {
			boolean leader = jdbc.sql("select pg_try_advisory_xact_lock(?)").param(ADVISORY_LOCK_KEY)
				.query(Boolean.class).single();
			if (!leader) {
				return 0;
			}
			List<Row> rows = jdbc.sql("select id, event_id, group_id, payload from outbox order by id limit ?")
				.param(BATCH)
				.query((rs, i) -> new Row(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)))
				.list();
			List<Long> done = new ArrayList<>(rows.size());
			for (Row r : rows) {
				publisher.publish(r.groupId(), r.eventId(), r.payload()); // throws -> whole batch rolls back
				done.add(r.id());
			}
			if (!done.isEmpty()) {
				jdbc.sql("delete from outbox where id = any(?)").param(done.toArray(Long[]::new)).update();
			}
			return done.size();
		});
		int count = n == null ? 0 : n;
		published.increment(count);
		return count;
	}

	private double depth() {
		try {
			return jdbc.sql("select count(*) from outbox").query(Long.class).single();
		}
		catch (RuntimeException ex) {
			return Double.NaN;
		}
	}

}
