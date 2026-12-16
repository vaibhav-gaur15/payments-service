package com.vaibhavgaur.payments.aws;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;

import java.net.URI;

@Configuration
@EnableConfigurationProperties(AwsProperties.class)
@ConditionalOnProperty(name = "app.aws.enabled", havingValue = "true", matchIfMissing = true)
public class AwsConfig {

	@Bean(destroyMethod = "close")
	SnsClient snsClient(AwsProperties props) {
		return configure(SnsClient.builder(), props).build();
	}

	@Bean(destroyMethod = "close")
	SqsClient sqsClient(AwsProperties props) {
		return configure(SqsClient.builder(), props).build();
	}

	@Bean
	AwsResources awsResources(SnsClient sns, SqsClient sqs, AwsProperties props) {
		return AwsResources.resolve(sns, sqs, props);
	}

	private static <B extends AwsClientBuilder<B, ?>> B configure(B builder, AwsProperties props) {
		builder.region(Region.of(props.region()));
		if (props.endpoint() != null && !props.endpoint().isBlank()) {
			// LocalStack accepts any credentials.
			builder.endpointOverride(URI.create(props.endpoint()))
				.credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")));
		}
		else {
			builder.credentialsProvider(DefaultCredentialsProvider.builder().build()); // ECS task role in AWS
		}
		return builder;
	}

}
