package com.vaibhavgaur.payments.aws;

import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.Topic;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

import java.util.Map;

/**
 * The topic and queue addresses. With createResources (LocalStack) it also creates the same layout that
 * infra/messaging.tf creates in AWS: one SNS FIFO topic fanned out to two SQS FIFO queues, each with its own
 * dead-letter queue. Create calls are idempotent, so every instance may run this at startup.
 */
public record AwsResources(String topicArn, String historyQueueUrl, String notificationsQueueUrl) {

	static AwsResources resolve(SnsClient sns, SqsClient sqs, AwsProperties p) {
		if (p.createResources()) {
			String topicArn = sns.createTopic(b -> b.name(p.topicName())
				.attributes(Map.of("FifoTopic", "true", "ContentBasedDeduplication", "false"))).topicArn();
			String history = createQueueWithDlq(sqs, sns, topicArn, p.historyQueueName(), p);
			String notifications = createQueueWithDlq(sqs, sns, topicArn, p.notificationsQueueName(), p);
			return new AwsResources(topicArn, history, notifications);
		}
		String topicArn = sns.listTopics().topics().stream()
			.map(Topic::topicArn)
			.filter(arn -> arn.endsWith(":" + p.topicName()))
			.findFirst()
			.orElseThrow(() -> new IllegalStateException("SNS topic " + p.topicName() + " not found"));
		return new AwsResources(topicArn, sqs.getQueueUrl(b -> b.queueName(p.historyQueueName())).queueUrl(),
				sqs.getQueueUrl(b -> b.queueName(p.notificationsQueueName())).queueUrl());
	}

	private static String createQueueWithDlq(SqsClient sqs, SnsClient sns, String topicArn, String name,
			AwsProperties p) {
		String dlqName = name.replace(".fifo", "-dlq.fifo");
		String dlqUrl = sqs.createQueue(b -> b.queueName(dlqName)
			.attributes(Map.of(QueueAttributeName.FIFO_QUEUE, "true"))).queueUrl();
		String dlqArn = sqs.getQueueAttributes(b -> b.queueUrl(dlqUrl).attributeNames(QueueAttributeName.QUEUE_ARN))
			.attributes().get(QueueAttributeName.QUEUE_ARN);
		String url = sqs.createQueue(b -> b.queueName(name).attributes(Map.of(
				QueueAttributeName.FIFO_QUEUE, "true",
				QueueAttributeName.VISIBILITY_TIMEOUT, Integer.toString(p.visibilityTimeoutSeconds()),
				QueueAttributeName.REDRIVE_POLICY,
				"{\"deadLetterTargetArn\":\"" + dlqArn + "\",\"maxReceiveCount\":\"" + p.maxReceiveCount() + "\"}")))
			.queueUrl();
		String arn = sqs.getQueueAttributes(b -> b.queueUrl(url).attributeNames(QueueAttributeName.QUEUE_ARN))
			.attributes().get(QueueAttributeName.QUEUE_ARN);
		// Raw delivery: the queue receives our JSON as-is, not wrapped in an SNS envelope.
		sns.subscribe(b -> b.topicArn(topicArn).protocol("sqs").endpoint(arn)
			.attributes(Map.of("RawMessageDelivery", "true")));
		return url;
	}

}
