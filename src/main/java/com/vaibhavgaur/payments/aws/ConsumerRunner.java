package com.vaibhavgaur.payments.aws;

import com.vaibhavgaur.payments.events.EventHandler;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Starts one poller thread per queue after the app is up, and stops them before shutdown. */
@Component
@ConditionalOnProperty(name = "app.aws.enabled", havingValue = "true", matchIfMissing = true)
class ConsumerRunner implements SmartLifecycle {

	private final List<SqsPoller> pollers = new ArrayList<>();

	private final List<Thread> threads = new ArrayList<>();

	private final SqsClient sqs;

	private final AwsResources resources;

	private final Map<String, EventHandler> handlers;

	private final JsonMapper json;

	private final MeterRegistry metrics;

	private volatile boolean running;

	ConsumerRunner(SqsClient sqs, AwsResources resources, List<EventHandler> handlers, JsonMapper json,
			MeterRegistry metrics) {
		this.sqs = sqs;
		this.resources = resources;
		this.handlers = handlers.stream().collect(java.util.stream.Collectors.toMap(EventHandler::name, h -> h));
		this.json = json;
		this.metrics = metrics;
	}

	@Override
	public void start() {
		add("history", resources.historyQueueUrl());
		add("notifications", resources.notificationsQueueUrl());
		running = true;
	}

	private void add(String handlerName, String queueUrl) {
		EventHandler h = handlers.get(handlerName);
		if (h == null) {
			return;
		}
		SqsPoller p = new SqsPoller(sqs, queueUrl, h, json, metrics);
		Thread t = new Thread(p, "sqs-" + handlerName);
		t.setDaemon(true);
		t.start();
		pollers.add(p);
		threads.add(t);
	}

	@Override
	public void stop() {
		pollers.forEach(SqsPoller::stop);
		for (Thread t : threads) {
			try {
				t.join(6_000); // a long poll lasts at most 5 s
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
		}
		running = false;
	}

	@Override
	public boolean isRunning() {
		return running;
	}

}
