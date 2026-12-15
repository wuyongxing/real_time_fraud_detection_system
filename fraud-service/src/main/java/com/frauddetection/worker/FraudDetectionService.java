package com.frauddetection.worker;

import com.frauddetection.alert.FraudAlert;
import com.frauddetection.alert.FraudAlertPublisher;
import com.frauddetection.domain.model.Transaction;
import com.frauddetection.domain.rule.FraudDecision;
import com.frauddetection.domain.rule.RuleEngine;
import com.frauddetection.observability.FraudMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
@ConditionalOnProperty(prefix = "fraud.worker", name = "enabled", havingValue = "true")
public class FraudDetectionService {

    private static final Logger log = LoggerFactory.getLogger(FraudDetectionService.class);
    private static final List<String> CONTEXT_KEYS = List.of(
            "event", "flagged", "ruleIds", "accountIdMasked", "amount", "currency", "merchantId", "detectedAt",
            "detectionLatencyMs");

    private final RuleEngine ruleEngine;
    private final ProcessedTransactionStore processedTransactionStore;
    private final FraudAlertPublisher alertPublisher;
    private final FraudMetrics metrics;
    private final Clock clock;

    public FraudDetectionService(
            RuleEngine ruleEngine,
            ProcessedTransactionStore processedTransactionStore,
            FraudAlertPublisher alertPublisher,
            FraudMetrics metrics,
            Clock clock) {
        this.ruleEngine = ruleEngine;
        this.processedTransactionStore = processedTransactionStore;
        this.alertPublisher = alertPublisher;
        this.metrics = metrics;
        this.clock = clock;
    }

    public ProcessingOutcome process(Transaction transaction, String traceId, Instant enqueuedAt) {
        Optional<ProcessingClaim> claim = processedTransactionStore.claim(transaction.transactionId(), traceId);
        if (claim.isEmpty()) {
            metrics.transactionDuplicate();
            log.info("Duplicate transaction delivery skipped");
            return ProcessingOutcome.DUPLICATE;
        }

        try {
            FraudDecision decision = ruleEngine.evaluate(transaction);
            Long detectionLatencyMs = enqueuedAt == null
                    ? null
                    : Duration.between(enqueuedAt, decision.evaluatedAt()).toMillis();
            if (decision.flagged()) {
                publishFraudAlert(transaction, decision, traceId, detectionLatencyMs);
                metrics.transactionFlagged();
            } else {
                logClearDecision(detectionLatencyMs);
            }

            if (enqueuedAt != null) {
                metrics.recordDetectionLatency(
                        Duration.between(enqueuedAt, decision.evaluatedAt()),
                        decision.flagged());
            }

            processedTransactionStore.markProcessed(claim.get());
            metrics.transactionProcessed();
            return decision.flagged() ? ProcessingOutcome.FRAUD : ProcessingOutcome.CLEAR;
        } catch (RuntimeException exception) {
            processedTransactionStore.release(claim.get());
            throw exception;
        } finally {
            clearContext();
        }
    }

    private void publishFraudAlert(
            Transaction transaction,
            FraudDecision decision,
            String traceId,
            Long detectionLatencyMs) {
        MDC.put("event", "FRAUD_ALERT");
        MDC.put("flagged", "true");
        MDC.put("ruleIds", ruleIds(decision));
        MDC.put("accountIdMasked", maskAccountId(transaction.accountId()));
        MDC.put("amount", transaction.amount().toPlainString());
        MDC.put("currency", transaction.currency());
        MDC.put("merchantId", transaction.merchantId());
        MDC.put("detectedAt", decision.evaluatedAt().toString());
        putLatency(detectionLatencyMs);
        log.warn("Fraud detected for transaction {}", transaction.transactionId());

        FraudAlert alert = new FraudAlert(
                "FRAUD_ALERT",
                transaction.transactionId(),
                maskAccountId(transaction.accountId()),
                transaction.amount(),
                transaction.currency(),
                transaction.merchantId(),
                transaction.merchantCategory(),
                transaction.countryCode(),
                transaction.occurredAt(),
                decision.evaluatedAt(),
                decision.ruleHits(),
                traceId);
        try {
            alertPublisher.publish(alert);
            metrics.alertPublished();
        } catch (RuntimeException exception) {
            metrics.alertFailed();
            throw exception;
        }
    }

    private void logClearDecision(Long detectionLatencyMs) {
        MDC.put("event", "TRANSACTION_PROCESSED");
        MDC.put("flagged", "false");
        MDC.put("ruleIds", "");
        putLatency(detectionLatencyMs);
        log.info("Transaction processed with no fraud rule matches");
    }

    private static void putLatency(Long detectionLatencyMs) {
        if (detectionLatencyMs != null) {
            MDC.put("detectionLatencyMs", Long.toString(detectionLatencyMs));
        }
    }

    private static String ruleIds(FraudDecision decision) {
        return decision.ruleHits().stream()
                .map(hit -> hit.ruleId())
                .sorted()
                .collect(Collectors.joining(","));
    }

    private static String maskAccountId(String accountId) {
        String trimmed = accountId.trim();
        if (trimmed.length() <= 4) {
            return "****";
        }
        return "****" + trimmed.substring(trimmed.length() - 4);
    }

    private static void clearContext() {
        CONTEXT_KEYS.forEach(MDC::remove);
    }
}
