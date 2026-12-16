package com.vaibhavgaur.payments.history;

import com.vaibhavgaur.payments.events.EventHandler;
import com.vaibhavgaur.payments.events.PaymentEvent;
import org.springframework.stereotype.Component;

/** Consumes the history queue: every final payment and refund outcome becomes a row in the history store. */
@Component
public class HistoryProjector implements EventHandler {

	private final HistoryStore store;

	public HistoryProjector(HistoryStore store) {
		this.store = store;
	}

	@Override
	public String name() {
		return "history";
	}

	@Override
	public void handle(PaymentEvent event) {
		store.record(event);
	}

}
