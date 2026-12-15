package com.frauddetection.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "fraud.aws")
public record FraudAwsProperties(
        String region,
        String endpointOverride,
        String sqsQueueUrl,
        String snsTopicArn,
        Idempotency idempotency) {

    public FraudAwsProperties {
        idempotency = idempotency == null ? new Idempotency(null, 20, 7) : idempotency;
    }

    public record Idempotency(String tableName, int leaseSeconds, int retentionDays) {
    }
}
