package com.vaibhavgaur.payments.ops;

import com.vaibhavgaur.payments.history.HistoryStore;
import com.vaibhavgaur.payments.processor.ProcessorClient;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compares three views of the same money: ours (Postgres), the processor's, and the transaction history
 * (Cassandra, fed through SNS/SQS). Once nothing is unsettled and the queues are drained, they must agree
 * exactly: no charge we don't know about, no charge counted twice, no history row missing or duplicated.
 */
@RestController
public class ReconciliationReportController {

	private final JdbcClient jdbc;

	private final ProcessorClient processor;

	private final HistoryStore history;

	public ReconciliationReportController(JdbcClient jdbc, ProcessorClient processor, HistoryStore history) {
		this.jdbc = jdbc;
		this.processor = processor;
		this.history = history;
	}

	@GetMapping("/internal/reconciliation")
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Map<String, Object> report() {
		Map<String, Object> out = new LinkedHashMap<>();
		long unsettled = count("select count(*) from payments where status in ('PROCESSING', 'UNKNOWN')")
				+ count("select count(*) from refunds where status in ('PROCESSING', 'UNKNOWN')");
		long succeeded = count("select count(*) from payments where status = 'SUCCEEDED'");
		long chargedMinor = count("select coalesce(sum(amount_minor), 0) from payments where status = 'SUCCEEDED'");
		long refundsOk = count("select count(*) from refunds where status = 'SUCCEEDED'");
		long refundedMinor = count("select coalesce(sum(amount_minor), 0) from refunds where status = 'SUCCEEDED'");
		long finalEvents = count("select count(*) from payments where status in ('SUCCEEDED', 'FAILED')")
				+ count("select count(*) from refunds where status in ('SUCCEEDED', 'FAILED')");

		ProcessorClient.Stats psp = processor.stats();
		long historyRows = 0;
		List<Map.Entry<Long, LocalDate>> partitions = jdbc.sql("""
				select distinct merchant_id, (created_at at time zone 'UTC')::date from payments
				union select distinct merchant_id, (updated_at at time zone 'UTC')::date from payments
				union select distinct merchant_id, (updated_at at time zone 'UTC')::date from refunds""")
			.query((rs, i) -> Map.entry(rs.getLong(1), rs.getObject(2, LocalDate.class)))
			.list();
		for (var p : partitions) {
			historyRows += history.count(p.getKey(), p.getValue());
		}

		Map<String, Boolean> checks = new LinkedHashMap<>();
		checks.put("charges_match_processor", succeeded == psp.chargesSucceeded() && chargedMinor == psp.chargedMinor());
		checks.put("refunds_match_processor", refundsOk == psp.refundsSucceeded() && refundedMinor == psp.refundedMinor());
		checks.put("refund_reservations_match", count("""
				select count(*) from payments p
				where p.refunded_minor <> coalesce((select sum(r.amount_minor) from refunds r
				  where r.payment_id = p.id and r.status <> 'FAILED'), 0)""") == 0);
		checks.put("history_has_every_final_event", historyRows == finalEvents);

		out.put("settled", unsettled == 0);
		out.put("ok", unsettled == 0 && count("select count(*) from outbox") == 0 && checks.values().stream().allMatch(b -> b));
		out.put("checks", checks);
		out.put("unsettled", unsettled);
		out.put("outbox_depth", count("select count(*) from outbox"));
		out.put("ours", Map.of("payments_succeeded", succeeded, "charged_minor", chargedMinor, "refunds_succeeded",
				refundsOk, "refunded_minor", refundedMinor, "final_events", finalEvents));
		out.put("processor", psp);
		out.put("history_rows", historyRows);
		out.put("payments_by_status", byStatus("payments"));
		out.put("refunds_by_status", byStatus("refunds"));
		return out;
	}

	private long count(String sql) {
		return jdbc.sql(sql).query(Long.class).single();
	}

	private Map<String, Long> byStatus(String table) {
		Map<String, Long> m = new LinkedHashMap<>();
		jdbc.sql("select status, count(*) from " + table + " group by status order by status")
			.query(rs -> {
				m.put(rs.getString(1), rs.getLong(2));
			});
		return m;
	}

}
