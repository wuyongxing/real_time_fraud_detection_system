package com.frauddetection.ingestion;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.frauddetection.config.FraudAwsProperties;
import com.frauddetection.domain.model.Transaction;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
@ConditionalOnProperty(prefix = "fraud.api", name = "enabled", havingValue = "true", matchIfMissing = true)
public class SqsTransactionPublisher implements TransactionPublisher {

    private final SqsClient sqsClient;
    private final ObjectMapper objectMapper;
    private final String queueUrl;
    private final Clock clock;

    public SqsTransactionPublisher(
            SqsClient sqsClient,
            ObjectMapper objectMapper,
            FraudAwsProperties properties,
            Clock clock) {
        if (!StringUtils.hasText(properties.sqsQueueUrl())) {
            throw new IllegalStateException(
                    "fraud.aws.sqs-queue-url must be configured when fraud.api.enabled is true");
        }
        this.sqsClient = sqsClient;
        this.objectMapper = objectMapper;
        this.queueUrl = properties.sqsQueueUrl();
        this.clock = clock;
    }

    @Override
    public void publish(Transaction transaction, String traceId) {
        try {
            String body = objectMapper.writeValueAsString(transaction);
            Map<String, MessageAttributeValue> attributes = new LinkedHashMap<>();
            attributes.put("traceId", stringAttribute(
                    StringUtils.hasText(traceId) ? traceId : "unknown"));
            attributes.put("transactionId", stringAttribute(transaction.transactionId()));
            attributes.put("enqueuedAt", stringAttribute(Instant.now(clock).toString()));

            sqsClient.sendMessage(SendMessageRequest.builder()
                    .queueUrl(queueUrl)
                    .messageBody(body)
                    .messageAttributes(attributes)
                    .build());
        } catch (JsonProcessingException exception) {
            throw new TransactionPublishException("Unable to serialize the transaction", exception);
        } catch (SdkException exception) {
            throw new TransactionPublishException("Unable to publish the transaction to SQS", exception);
        }
    }

    private static MessageAttributeValue stringAttribute(String value) {
        return MessageAttributeValue.builder()
                .dataType("String")
                .stringValue(value)
                .build();
    }
}
