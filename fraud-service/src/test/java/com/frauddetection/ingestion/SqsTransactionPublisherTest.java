package com.frauddetection.ingestion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.frauddetection.config.FraudAwsProperties;
import com.frauddetection.domain.model.Transaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;
import software.amazon.awssdk.services.sqs.model.SqsException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class SqsTransactionPublisherTest {

    private final SqsClient sqsClient = mock(SqsClient.class);
    private final ObjectMapper objectMapper = JsonMapper.builder().findAndAddModules().build();
    private final Clock clock = Clock.fixed(Instant.parse("2026-01-15T10:15:30Z"), ZoneOffset.UTC);
    private final Transaction transaction = new Transaction(
            "tx-1",
            "acct-1",
            new BigDecimal("100.25"),
            "USD",
            "merchant-1",
            "retail",
            "US",
            Instant.parse("2026-01-15T10:15:29Z"));

    private SqsTransactionPublisher publisher;

    @BeforeEach
    void setUp() {
        publisher = new SqsTransactionPublisher(
                sqsClient,
                objectMapper,
                new FraudAwsProperties(
                        "us-east-1",
                        "",
                        "http://localhost:5000/000000000000/fraud-transactions",
                        "",
                        null),
                clock);
    }

    @Test
    void publishesTheTransactionBodyAndCorrelationAttributes() throws Exception {
        publisher.publish(transaction, "trace-1");

        ArgumentCaptor<SendMessageRequest> captor = ArgumentCaptor.forClass(SendMessageRequest.class);
        verify(sqsClient).sendMessage(captor.capture());
        SendMessageRequest request = captor.getValue();

        assertThat(request.queueUrl()).endsWith("/fraud-transactions");
        Transaction body = objectMapper.readValue(request.messageBody(), Transaction.class);
        assertThat(body).isEqualTo(transaction);
        assertThat(request.messageAttributes().get("traceId").stringValue()).isEqualTo("trace-1");
        assertThat(request.messageAttributes().get("transactionId").stringValue()).isEqualTo("tx-1");
        assertThat(request.messageAttributes().get("enqueuedAt").stringValue())
                .isEqualTo("2026-01-15T10:15:30Z");
    }

    @Test
    void usesTheUnknownTraceWhenNoCorrelationIdIsAvailable() {
        publisher.publish(transaction, " ");

        ArgumentCaptor<SendMessageRequest> captor = ArgumentCaptor.forClass(SendMessageRequest.class);
        verify(sqsClient).sendMessage(captor.capture());
        assertThat(captor.getValue().messageAttributes().get("traceId").stringValue()).isEqualTo("unknown");
    }

    @Test
    void wrapsSqsFailuresInAPublishException() {
        doThrow(SqsException.builder().message("sqs down").build())
                .when(sqsClient).sendMessage(any(SendMessageRequest.class));

        assertThatThrownBy(() -> publisher.publish(transaction, "trace-1"))
                .isInstanceOf(TransactionPublishException.class)
                .hasMessageContaining("publish")
                .hasCauseInstanceOf(SqsException.class);
    }

    @Test
    void failsFastWhenTheQueueUrlIsMissing() {
        assertThatThrownBy(() -> new SqsTransactionPublisher(
                sqsClient,
                objectMapper,
                new FraudAwsProperties("us-east-1", "", "", "", null),
                clock))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fraud.aws.sqs-queue-url");
    }
}
