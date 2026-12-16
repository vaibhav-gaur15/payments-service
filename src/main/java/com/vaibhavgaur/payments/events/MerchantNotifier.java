package com.vaibhavgaur.payments.events;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Consumes the notifications queue: where a real system would POST a signed webhook to the merchant. Here
 * it records the delivery, and can be told to fail a share of deliveries so the SQS redelivery and
 * dead-letter path gets exercised.
 */
@Component
public class MerchantNotifier implements EventHandler {

	private static final Logger log = LoggerFactory.getLogger(MerchantNotifier.class);

	private final MeterRegistry metrics;

	private final double failRate;

	public MerchantNotifier(MeterRegistry metrics, @Value("${app.notifications.fail-rate:0}") double failRate) {
		this.metrics = metrics;
		this.failRate = failRate;
	}

	@Override
	public String name() {
		return "notifications";
	}

	@Override
	public void handle(PaymentEvent event) {
		if (ThreadLocalRandom.current().nextDouble() < failRate) {
			throw new IllegalStateException("merchant endpoint unavailable (simulated)");
		}
		log.debug("notified merchant {} of {} {}", event.merchantId(), event.type(), event.paymentId());
		metrics.counter("payments.notifications.delivered", "type", event.type()).increment();
	}

}
