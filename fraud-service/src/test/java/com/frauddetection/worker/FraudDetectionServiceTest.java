package com.frauddetection.worker;

import com.frauddetection.alert.AlertPublishException;
import com.frauddetection.alert.FraudAlert;
import com.frauddetection.alert.FraudAlertPublisher;
import com.frauddetection.domain.model.Transaction;
import com.frauddetection.domain.rule.AmountThresholdRule;
import com.frauddetection.domain.rule.RuleEngine;
import com.frauddetection.domain.rule.SuspiciousAccountRule;
import com.frauddetection.observability.FraudMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FraudDetectionServiceTest {

    private static final Instant OCCURRED_AT = Instant.parse("2026-01-15T10:15:29Z");
    private static final Instant NOW = Instant.parse("2026-01-15T10:15:31Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final ProcessingClaim CLAIM = new ProcessingClaim("tx-1", "claim-token");

    private final ProcessedTransactionStore store = mock(ProcessedTransactionStore.class);
    private final FraudAlertPublisher alertPublisher = mock(FraudAlertPublisher.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final FraudMetrics metrics = new FraudMetrics(registry);
    private FraudDetectionService service;

    @BeforeEach
    void setUp() {
        RuleEngine engine = new RuleEngine(
                java.util.List.of(
                        new AmountThresholdRule(Map.of(), new BigDecimal("10000")),
                        new SuspiciousAccountRule(Set.of("acct-suspicious"))),
                CLOCK);
        service = new FraudDetectionService(engine, store, alertPublisher, metrics, CLOCK);
    }

    @Test
    void flagsPublishesAndMarksAFraudulentTransaction() {
        when(store.claim("tx-1", "trace-1")).thenReturn(Optional.of(CLAIM));
        Transaction transaction = transaction("acct-normal-123456789", "12500.00");

        ProcessingOutcome outcome = service.process(transaction, "trace-1", OCCURRED_AT);

        assertThat(outcome).isEqualTo(ProcessingOutcome.FRAUD);
        verify(store).markProcessed(CLAIM);
        verify(store, never()).release(any());
        ArgumentCaptor<FraudAlert> alertCaptor = ArgumentCaptor.forClass(FraudAlert.class);
        verify(alertPublisher).publish(alertCaptor.capture());
        FraudAlert alert = alertCaptor.getValue();
        assertThat(alert.event()).isEqualTo("FRAUD_ALERT");
        assertThat(alert.accountIdMasked()).isEqualTo("****6789");
        assertThat(alert.ruleHits()).extracting("ruleId").containsExactly(AmountThresholdRule.RULE_ID);
        assertThat(alert.traceId()).isEqualTo("trace-1");
        assertThat(registry.counter("fraud.transactions.flagged").count()).isEqualTo(1.0);
        assertThat(registry.counter("fraud.transactions.processed").count()).isEqualTo(1.0);
        assertThat(registry.counter("fraud.alerts.published").count()).isEqualTo(1.0);
        assertThat(registry.timer("fraud.detection.latency", "flagged", "true").count()).isEqualTo(1L);
    }

    @Test
    void clearsAndMarksACleanTransactionWithoutAlerting() {
        when(store.claim("tx-1", "trace-1")).thenReturn(Optional.of(CLAIM));

        ProcessingOutcome outcome = service.process(transaction("acct-normal", "25.00"), "trace-1", OCCURRED_AT);

        assertThat(outcome).isEqualTo(ProcessingOutcome.CLEAR);
        verify(store).markProcessed(CLAIM);
        verifyNoInteractions(alertPublisher);
        assertThat(registry.counter("fraud.transactions.processed").count()).isEqualTo(1.0);
        assertThat(registry.timer("fraud.detection.latency", "flagged", "false").count()).isEqualTo(1L);
    }

    @Test
    void skipsAMessageWhenTheClaimCannotBeAcquired() {
        when(store.claim("tx-1", "trace-1")).thenReturn(Optional.empty());

        ProcessingOutcome outcome = service.process(transaction("acct-normal", "25.00"), "trace-1", OCCURRED_AT);

        assertThat(outcome).isEqualTo(ProcessingOutcome.DUPLICATE);
        verify(store, never()).markProcessed(any());
        verify(store, never()).release(any());
        verifyNoInteractions(alertPublisher);
        assertThat(registry.counter("fraud.transactions.duplicates").count()).isEqualTo(1.0);
    }

    @Test
    void releasesTheClaimWhenAlertingFails() {
        when(store.claim("tx-1", "trace-1")).thenReturn(Optional.of(CLAIM));
        doThrow(new AlertPublishException("sns down", new RuntimeException("root")))
                .when(alertPublisher).publish(any(FraudAlert.class));

        assertThatThrownBy(() -> service.process(transaction("acct-normal", "12500.00"), "trace-1", OCCURRED_AT))
                .isInstanceOf(AlertPublishException.class);

        verify(store).release(CLAIM);
        verify(store, never()).markProcessed(any());
        assertThat(registry.counter("fraud.transactions.processed").count()).isZero();
        assertThat(registry.counter("fraud.transactions.flagged").count()).isZero();
    }

    @Test
    void masksShortAccountIdsCompletely() {
        when(store.claim("tx-1", "trace-1")).thenReturn(Optional.of(CLAIM));

        service.process(transaction("acct", "12500.00"), "trace-1", OCCURRED_AT);

        ArgumentCaptor<FraudAlert> alertCaptor = ArgumentCaptor.forClass(FraudAlert.class);
        verify(alertPublisher).publish(alertCaptor.capture());
        assertThat(alertCaptor.getValue().accountIdMasked()).isEqualTo("****");
    }

    private Transaction transaction(String accountId, String amount) {
        return new Transaction(
                "tx-1",
                accountId,
                new BigDecimal(amount),
                "USD",
                "merchant-1",
                "retail",
                "US",
                OCCURRED_AT);
    }
}
