package com.vaibhavgaur.payments.refund;

import com.vaibhavgaur.payments.common.Status;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class RefundRepository {

	private static final String COLUMNS = """
			id, payment_id, merchant_id, amount_minor, status, failure_reason, request_hash, created_at""";

	private static final RowMapper<Refund> MAPPER = (rs, i) -> new Refund(rs.getObject("id", UUID.class),
			rs.getObject("payment_id", UUID.class), rs.getLong("merchant_id"), rs.getLong("amount_minor"),
			Status.valueOf(rs.getString("status")), rs.getString("failure_reason"), rs.getString("request_hash"),
			rs.getTimestamp("created_at").toInstant());

	private final JdbcClient jdbc;

	public RefundRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	boolean insertIfAbsent(UUID id, UUID paymentId, long merchantId, String key, String hash, long amountMinor) {
		return jdbc.sql("""
				insert into refunds (id, payment_id, merchant_id, idempotency_key, request_hash, amount_minor, status)
				values (?, ?, ?, ?, ?, ?, 'PROCESSING')
				on conflict (merchant_id, idempotency_key) do nothing""")
			.params(id, paymentId, merchantId, key, hash, amountMinor)
			.update() == 1;
	}

	Optional<Refund> findByKey(long merchantId, String key) {
		return jdbc.sql("select " + COLUMNS + " from refunds where merchant_id = ? and idempotency_key = ?")
			.params(merchantId, key)
			.query(MAPPER)
			.optional();
	}

	public Optional<Refund> find(UUID id) {
		return jdbc.sql("select " + COLUMNS + " from refunds where id = ?").param(id).query(MAPPER).optional();
	}

	/** One query for many payments: what GraphQL's @BatchMapping uses to avoid one query per payment. */
	public List<Refund> forPayments(Collection<UUID> paymentIds) {
		if (paymentIds.isEmpty()) {
			return List.of();
		}
		return jdbc.sql("select " + COLUMNS + " from refunds where payment_id = any(?) order by created_at")
			.param(paymentIds.toArray(UUID[]::new))
			.query(MAPPER)
			.list();
	}

	public boolean settle(UUID id, Status to, String reason) {
		return jdbc.sql("""
				update refunds set status = ?, failure_reason = ?, updated_at = now()
				where id = ? and status in ('PROCESSING', 'UNKNOWN')""")
			.params(to.name(), reason, id)
			.update() == 1;
	}

	public List<UUID> unsettled(int staleSeconds, int limit) {
		return jdbc.sql("""
				select id from refunds
				where status = 'UNKNOWN' or (status = 'PROCESSING' and updated_at < now() - make_interval(secs => ?))
				order by updated_at limit ?""")
			.params(staleSeconds, limit)
			.query(UUID.class)
			.list();
	}

}
