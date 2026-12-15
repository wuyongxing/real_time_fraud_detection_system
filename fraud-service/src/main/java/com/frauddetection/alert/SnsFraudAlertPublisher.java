package com.frauddetection.alert;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.frauddetection.config.FraudAwsProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;
import software.amazon.awssdk.services.sns.model.PublishRequest;

import java.util.Map;

@Component
@ConditionalOnProperty(prefix = "fraud.worker", name = "enabled", havingValue = "true")
public class SnsFraudAlertPublisher implements FraudAlertPublisher {

    private static final String SUBJECT = "Fraud alert detected";

    private final SnsClient snsClient;
    private final ObjectMapper objectMapper;
    private final String topicArn;

    public SnsFraudAlertPublisher(
            SnsClient snsClient,
            ObjectMapper objectMapper,
            FraudAwsProperties properties) {
        if (!StringUtils.hasText(properties.snsTopicArn())) {
            throw new IllegalStateException(
                    "fraud.aws.sns-topic-arn must be configured when fraud.worker.enabled is true");
        }
        this.snsClient = snsClient;
        this.objectMapper = objectMapper;
        this.topicArn = properties.snsTopicArn();
    }

    @Override
    public void publish(FraudAlert alert) {
        try {
            String message = objectMapper.writeValueAsString(alert);
            snsClient.publish(PublishRequest.builder()
                    .topicArn(topicArn)
                    .subject(SUBJECT)
                    .message(message)
                    .messageAttributes(Map.of(
                            "event", stringAttribute(alert.event()),
                            "transactionId", stringAttribute(alert.transactionId())))
                    .build());
        } catch (JsonProcessingException exception) {
            throw new AlertPublishException("Unable to serialize the fraud alert", exception);
        } catch (SdkException exception) {
            throw new AlertPublishException("Unable to publish the fraud alert to SNS", exception);
        }
    }

    private static MessageAttributeValue stringAttribute(String value) {
        return MessageAttributeValue.builder()
                .dataType("String")
                .stringValue(value)
                .build();
    }
}
