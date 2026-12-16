package com.vaibhavgaur.payments;

import com.vaibhavgaur.payments.events.EventHandler;
import com.vaibhavgaur.payments.events.EventPublisher;
import com.vaibhavgaur.payments.events.PaymentEvent;
import com.vaibhavgaur.payments.history.HistoryEntry;
import com.vaibhavgaur.payments.history.HistoryStore;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Stand-ins for the two AWS-side pieces, for machines without Docker. Everything else (Postgres, the
 * processor over HTTP, the outbox relay, the handlers) is the real thing. The AWS and Cassandra versions are
 * tested in AwsFlowIT, which needs Docker and runs in CI.
 */
@TestConfiguration(proxyBeanMethods = false)
public class LocalTestSupport {

	/** Plays SNS + SQS fan-out: every published event goes to every handler, synchronously. */
	public static class LoopbackPublisher implements EventPublisher {

		public final List<PaymentEvent> published = new CopyOnWriteArrayList<>();

		private final JsonMapper json;

		private final List<EventHandler> handlers;

		LoopbackPublisher(JsonMapper json, List<EventHandler> handlers) {
			this.json = json;
			this.handlers = handlers;
		}

		@Override
		public void publish(String groupId, String deduplicationId, String payload) {
			PaymentEvent e = json.readValue(payload, PaymentEvent.class);
			published.add(e);
			handlers.forEach(h -> h.handle(e));
		}

	}

	public static class InMemoryHistory implements HistoryStore {

		private final Map<String, HistoryEntry> rows = new ConcurrentHashMap<>();

		private final Map<String, Long> merchantOf = new ConcurrentHashMap<>();

		@Override
		public void record(PaymentEvent e) {
			String key = e.eventId().toString();
			rows.put(key, new HistoryEntry(e.eventId(), e.type(), e.paymentId(), e.refundId(), e.amountMinor(),
					e.currency(), e.occurredAt()));
			merchantOf.put(key, e.merchantId());
		}

		@Override
		public List<HistoryEntry> events(long merchantId, LocalDate day, int limit) {
			return rows.entrySet().stream()
				.filter(r -> merchantOf.get(r.getKey()) == merchantId
						&& LocalDate.ofInstant(r.getValue().occurredAt(), ZoneOffset.UTC).equals(day))
				.map(Map.Entry::getValue)
				.sorted(Comparator.comparing(HistoryEntry::occurredAt).reversed())
				.limit(limit)
				.toList();
		}

		@Override
		public long count(long merchantId, LocalDate day) {
			return events(merchantId, day, Integer.MAX_VALUE).size();
		}

	}

	/** One for the whole JVM, like the processor and Postgres, so the reconciliation report sees all of it. */
	public static final InMemoryHistory HISTORY = new InMemoryHistory();

	@Bean
	InMemoryHistory historyStore() {
		return HISTORY;
	}

	@Bean
	LoopbackPublisher loopbackPublisher(JsonMapper json, @Lazy List<EventHandler> handlers) {
		return new LoopbackPublisher(json, handlers);
	}

}
