package com.vaibhavgaur.payments.events;

/** Where outbox events go: SNS in every real deployment; tests may plug in something local. */
public interface EventPublisher {

	/** Must throw if the message was not accepted; the outbox relay then retries it later, in order. */
	void publish(String groupId, String deduplicationId, String payload);

}
