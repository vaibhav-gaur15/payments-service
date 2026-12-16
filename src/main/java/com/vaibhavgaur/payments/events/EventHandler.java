package com.vaibhavgaur.payments.events;

/** A downstream consumer of payment events. Must be idempotent: the same event can arrive more than once. */
public interface EventHandler {

	String name();

	void handle(PaymentEvent event);

}
