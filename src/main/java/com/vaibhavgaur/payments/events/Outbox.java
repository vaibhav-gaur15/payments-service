package com.vaibhavgaur.payments.events;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Records an event in the caller's transaction: it exists if and only if the status change commits. */
@Component
public class Outbox {

	private final JdbcClient jdbc;

	private final JsonMapper json;

	public Outbox(JdbcClient jdbc, JsonMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public void add(PaymentEvent e) {
		jdbc.sql("insert into outbox (event_id, group_id, payload) values (?, ?, ?)")
			.params(e.eventId(), e.groupId(), json.writeValueAsString(e))
			.update();
	}

}
