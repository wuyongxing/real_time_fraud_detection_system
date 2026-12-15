package com.frauddetection.ingestion;

import com.frauddetection.domain.model.Transaction;
import com.frauddetection.observability.FraudMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class TransactionIngestionServiceTest {

    private final TransactionPublisher publisher = mock(TransactionPublisher.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final FraudMetrics metrics = new FraudMetrics(registry);
    private final TransactionIngestionService service = new TransactionIngestionService(publisher, metrics);
    private final Transaction transaction = new Transaction(
            "tx-1",
            "acct-1",
            new BigDecimal("25.00"),
            "USD",
            "merchant-1",
            "retail",
            "US",
            Instant.parse("2026-01-15T10:15:30Z"));

    @BeforeEach
    void setUp() {
        MDC.clear();
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    void publishesTheTransactionAndRecordsMetrics() {
        service.ingest(transaction, "trace-1");

        verify(publisher).publish(transaction, "trace-1");
        assertThat(registry.counter("fraud.transactions.accepted").count()).isEqualTo(1.0);
        assertThat(registry.timer("fraud.ingestion.latency").count()).isEqualTo(1L);
        assertThat(MDC.get("event")).isNull();
        assertThat(MDC.get("transactionId")).isNull();
    }

    @Test
    void recordsFailureAndRethrowsWhenPublishingFails() {
        doThrow(new TransactionPublishException("queue unavailable", new RuntimeException("root")))
                .when(publisher).publish(transaction, "trace-1");

        assertThatThrownBy(() -> service.ingest(transaction, "trace-1"))
                .isInstanceOf(TransactionPublishException.class);

        assertThat(registry.counter("fraud.transactions.ingestion.failures").count()).isEqualTo(1.0);
        assertThat(registry.counter("fraud.transactions.accepted").count()).isZero();
        assertThat(MDC.get("event")).isNull();
    }
}
