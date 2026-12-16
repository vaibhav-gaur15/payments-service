package com.vaibhavgaur.payments.aws;

import com.vaibhavgaur.payments.events.EventHandler;
import com.vaibhavgaur.payments.events.PaymentEvent;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import tools.jackson.databind.json.JsonMapper;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Long-polls one SQS FIFO queue and hands each message to its handler, deleting it only after the handler
 * succeeded.
 *
 * <p>When a message fails, the rest of the batch from the same message group is left alone (not deleted),
 * so SQS redelivers them after the visibility timeout in their original order. FIFO keeps a group's later
 * messages hidden while an earlier one is in flight, so per-merchant order holds through retries. After
 * maxReceiveCount failures, SQS moves the message to the dead-letter queue and the group moves on.
 */
class SqsPoller implements Runnable {

	private static final Logger log = LoggerFactory.getLogger(SqsPoller.class);

	private final SqsClient sqs;

	private final String queueUrl;

	private final EventHandler handler;

	private final JsonMapper json;

	private final MeterRegistry metrics;

	private volatile boolean running = true;

	SqsPoller(SqsClient sqs, String queueUrl, EventHandler handler, JsonMapper json, MeterRegistry metrics) {
		this.sqs = sqs;
		this.queueUrl = queueUrl;
		this.handler = handler;
		this.json = json;
		this.metrics = metrics;
	}

	void stop() {
		running = false;
	}

	@Override
	public void run() {
		while (running) {
			try {
				pollOnce();
			}
			catch (RuntimeException ex) {
				if (running) {
					log.warn("{}: polling failed, retrying in 1s: {}", handler.name(), ex.toString());
					sleepQuietly(1_000);
				}
			}
		}
	}

	void pollOnce() {
		List<Message> batch = sqs.receiveMessage(b -> b.queueUrl(queueUrl)
			.maxNumberOfMessages(10)
			.waitTimeSeconds(5)
			.messageSystemAttributeNames(MessageSystemAttributeName.MESSAGE_GROUP_ID,
					MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT))
			.messages();
		Set<String> failedGroups = new HashSet<>();
		for (Message m : batch) {
			String group = m.attributes().get(MessageSystemAttributeName.MESSAGE_GROUP_ID);
			if (failedGroups.contains(group)) {
				continue; // keep this group's order: retry together after the visibility timeout
			}
			try {
				handler.handle(json.readValue(m.body(), PaymentEvent.class));
				sqs.deleteMessage(b -> b.queueUrl(queueUrl).receiptHandle(m.receiptHandle()));
				metrics.counter("payments.consumer.messages", "consumer", handler.name(), "result", "ok").increment();
			}
			catch (RuntimeException ex) {
				failedGroups.add(group);
				metrics.counter("payments.consumer.messages", "consumer", handler.name(), "result", "failed").increment();
				log.warn("{}: message {} failed (receive #{}), SQS will redeliver: {}", handler.name(), m.messageId(),
						m.attributes().get(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT), ex.toString());
			}
		}
	}

	private static void sleepQuietly(long millis) {
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

}
