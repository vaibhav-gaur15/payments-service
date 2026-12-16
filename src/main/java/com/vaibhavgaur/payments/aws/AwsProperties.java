package com.vaibhavgaur.payments.aws;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param endpoint set only for LocalStack; in AWS the SDK finds the regional endpoint and the ECS task role
 * @param createResources create the topic and queues at startup (LocalStack); in AWS, Terraform owns them
 * @param visibilityTimeoutSeconds how long a received message stays hidden before SQS redelivers it
 * @param maxReceiveCount deliveries before SQS moves a message to its dead-letter queue
 */
@ConfigurationProperties("app.aws")
public record AwsProperties(boolean enabled, String region, String endpoint, boolean createResources,
		String topicName, String historyQueueName, String notificationsQueueName, int visibilityTimeoutSeconds,
		int maxReceiveCount) {
}
