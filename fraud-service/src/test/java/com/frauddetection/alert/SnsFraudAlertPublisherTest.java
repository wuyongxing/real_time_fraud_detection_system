package com.frauddetection.alert;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.frauddetection.config.FraudAwsProperties;
import com.frauddetection.domain.rule.RuleHit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.PublishRequest;
import software.amazon.awssdk.services.sns.model.SnsException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class SnsFraudAlertPublisherTest {

    private final SnsClient snsClient = mock(SnsClient.class);
    private final ObjectMapper objectMapper = JsonMapper.builder().findAndAddModules().build();
    private final FraudAlert alert = new FraudAlert(
            "FRAUD_ALERT",
            "tx-1",
            "****6789",
            new BigDecimal("12500.00"),
            "USD",
            "merchant-1",
            "retail",
            "US",
            Instant.parse("2026-01-15T10:15:29Z"),
            Instant.parse("2026-01-15T10:15:31Z"),
            List.of(new RuleHit("AMOUNT_THRESHOLD", "Amount exceeds threshold")),
            "trace-1");

    private SnsFraudAlertPublisher publisher;

    @BeforeEach
    void setUp() {
        publisher = new SnsFraudAlertPublisher(
                snsClient,
                objectMapper,
                new FraudAwsProperties("us-east-1", "", "", "arn:aws:sns:us-east-1:123456789012:alerts", null));
    }

    @Test
    void publishesAJsonAlertWithRoutingAttributes() throws Exception {
        publisher.publish(alert);

        ArgumentCaptor<PublishRequest> captor = ArgumentCaptor.forClass(PublishRequest.class);
        verify(snsClient).publish(captor.capture());
        PublishRequest request = captor.getValue();

        assertThat(request.topicArn()).endsWith(":alerts");
        assertThat(request.subject()).isEqualTo("Fraud alert detected");
        assertThat(objectMapper.readTree(request.message()).get("event").asText()).isEqualTo("FRAUD_ALERT");
        assertThat(objectMapper.readTree(request.message()).get("transactionId").asText()).isEqualTo("tx-1");
        assertThat(request.messageAttributes().get("event").stringValue()).isEqualTo("FRAUD_ALERT");
        assertThat(request.messageAttributes().get("transactionId").stringValue()).isEqualTo("tx-1");
    }

    @Test
    void wrapsSnsFailures() {
        doThrow(SnsException.builder().message("sns down").build())
                .when(snsClient).publish(any(PublishRequest.class));

        assertThatThrownBy(() -> publisher.publish(alert))
                .isInstanceOf(AlertPublishException.class)
                .hasCauseInstanceOf(SnsException.class);
    }

    @Test
    void failsFastWhenTheTopicArnIsMissing() {
        assertThatThrownBy(() -> new SnsFraudAlertPublisher(
                snsClient,
                objectMapper,
                new FraudAwsProperties("us-east-1", "", "", "", null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fraud.aws.sns-topic-arn");
    }
}
