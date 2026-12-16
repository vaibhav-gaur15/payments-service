package com.vaibhavgaur.payments.aws;

import com.vaibhavgaur.payments.events.EventPublisher;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sns.SnsClient;

@Component
@ConditionalOnProperty(name = "app.aws.enabled", havingValue = "true", matchIfMissing = true)
public class SnsEventPublisher implements EventPublisher {

	private final SnsClient sns;

	private final AwsResources resources;

	public SnsEventPublisher(SnsClient sns, AwsResources resources) {
		this.sns = sns;
		this.resources = resources;
	}

	/** The SDK throws on any failure, which is what the outbox relay needs to keep the row. */
	@Override
	public void publish(String groupId, String deduplicationId, String payload) {
		sns.publish(b -> b.topicArn(resources.topicArn())
			.message(payload)
			.messageGroupId(groupId)
			.messageDeduplicationId(deduplicationId));
	}

}
