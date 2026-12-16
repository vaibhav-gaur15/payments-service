package com.vaibhavgaur.payments.payment;

import com.vaibhavgaur.payments.common.Status;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class PaymentRepository {

	private static final String COLUMNS = """
			id, merchant_id, amount_minor, currency, status, failure_reason, refunded_minor, request_hash,
			created_at, updated_at""";

	static final RowMapper<Payment> MAPPER = (rs, i) -> new Payment(rs.getObject("id", UUID.class),
			rs.getLong("merchant_id"), rs.getLong("amount_minor"), rs.getString("currency"),
			Status.valueOf(rs.getString("status")), rs.getString("failure_reason"), rs.getLong("refunded_minor"),
			rs.getString("request_hash"), rs.getTimestamp("created_at").toInstant(),
			rs.getTimestamp("updated_at").toInstant());

	private final JdbcClient jdbc;

	public PaymentRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * Creates the payment unless this merchant already used the key. A concurrent insert of the same key
	 * waits on the unique index until the first commits, then does nothing: only one request ever owns a key.
	 */
	boolean insertIfAbsent(UUID id, long merchantId, String key, String hash, PaymentRequest req) {
		return jdbc.sql("""
				insert into payments (id, merchant_id, idempotency_key, request_hash, amount_minor, currency, status)
				values (?, ?, ?, ?, ?, ?, 'PROCESSING')
				on conflict (merchant_id, idempotency_key) do nothing""")
			.params(id, merchantId, key, hash, req.amountMinor(), req.currency())
			.update() == 1;
	}

	Optional<Payment> findByKey(long merchantId, String key) {
		return jdbc.sql("select " + COLUMNS + " from payments where merchant_id = ? and idempotency_key = ?")
			.params(merchantId, key)
			.query(MAPPER)
			.optional();
	}

	public Optional<Payment> find(UUID id) {
		return jdbc.sql("select " + COLUMNS + " from payments where id = ?").param(id).query(MAPPER).optional();
	}

	public List<Payment> findAll(Collection<UUID> ids) {
		if (ids.isEmpty()) {
			return List.of();
		}
		return jdbc.sql("select " + COLUMNS + " from payments where id = any(?)")
			.param(ids.toArray(UUID[]::new))
			.query(MAPPER)
			.list();
	}

	/**
	 * Moves an unsettled payment to its outcome. The status guard makes this safe to race: the request
	 * thread and the reconciler may both try, and exactly one of them wins (returns true).
	 */
	public boolean settle(UUID id, Status to, String reason) {
		return jdbc.sql("""
				update payments set status = ?, failure_reason = ?, updated_at = now()
				where id = ? and status in ('PROCESSING', 'UNKNOWN')""")
			.params(to.name(), reason, id)
			.update() == 1;
	}

	/**
	 * Reserves refund capacity in one statement. Check and change are atomic, so twenty concurrent refunds
	 * of a payment cannot together exceed what was charged; a read-then-write version could.
	 */
	public boolean reserveRefund(UUID paymentId, long merchantId, long amountMinor) {
		return jdbc.sql("""
				update payments set refunded_minor = refunded_minor + :amt, updated_at = now()
				where id = :id and merchant_id = :m and status = 'SUCCEEDED' and refunded_minor + :amt <= amount_minor""")
			.param("amt", amountMinor)
			.param("id", paymentId)
			.param("m", merchantId)
			.update() == 1;
	}

	public void releaseRefund(UUID paymentId, long amountMinor) {
		jdbc.sql("update payments set refunded_minor = refunded_minor - ?, updated_at = now() where id = ?")
			.params(amountMinor, paymentId)
			.update();
	}

	/** Payments the reconciler must look at: unknown outcome, or stuck in PROCESSING longer than any request lives. */
	public List<UUID> unsettled(int staleSeconds, int limit) {
		return jdbc.sql("""
				select id from payments
				where status = 'UNKNOWN' or (status = 'PROCESSING' and updated_at < now() - make_interval(secs => ?))
				order by updated_at limit ?""")
			.params(staleSeconds, limit)
			.query(UUID.class)
			.list();
	}

}
