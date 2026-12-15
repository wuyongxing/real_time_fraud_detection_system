package com.frauddetection.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClientBuilder;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.SnsClientBuilder;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.SqsClientBuilder;

import java.net.URI;

@Configuration
public class AwsClientConfiguration {

    @Bean(destroyMethod = "close")
    public SqsClient sqsClient(FraudAwsProperties properties) {
        SqsClientBuilder builder = SqsClient.builder();
        configure(builder, properties);
        return builder.build();
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "fraud.worker", name = "enabled", havingValue = "true")
    public SnsClient snsClient(FraudAwsProperties properties) {
        SnsClientBuilder builder = SnsClient.builder();
        configure(builder, properties);
        return builder.build();
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "fraud.worker", name = "enabled", havingValue = "true")
    public DynamoDbClient dynamoDbClient(FraudAwsProperties properties) {
        DynamoDbClientBuilder builder = DynamoDbClient.builder();
        configure(builder, properties);
        return builder.build();
    }

    private static void configure(AwsClientBuilder<?, ?> builder, FraudAwsProperties properties) {
        String region = StringUtils.hasText(properties.region()) ? properties.region() : "us-east-1";
        builder.region(Region.of(region));
        if (StringUtils.hasText(properties.endpointOverride())) {
            builder.endpointOverride(URI.create(properties.endpointOverride()));
        }
    }
}
