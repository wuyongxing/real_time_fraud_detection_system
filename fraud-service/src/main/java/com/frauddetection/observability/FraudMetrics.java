package com.frauddetection.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Central application metrics. Keeping meter names in one place makes the
 * Prometheus endpoint and the CloudWatch dashboard conventions easy to audit.
 */
@Component
public class FraudMetrics {

    private final Counter acceptedTransactions;
    private final Counter processedTransactions;
    private final Counter flaggedTransactions;
    private final Counter duplicateTransactions;
    private final Counter processingFailures;
    private final Counter ingestionFailures;
    private final Counter alertsPublished;
    private final Counter alertFailures;
    private final Timer ingestionLatency;
    private final Timer clearDetectionLatency;
    private final Timer fraudDetectionLatency;

    public FraudMetrics(MeterRegistry registry) {
        acceptedTransactions = Counter.builder("fraud.transactions.accepted")
                .description("Transactions accepted by the ingestion API")
                .register(registry);
        processedTransactions = Counter.builder("fraud.transactions.processed")
                .description("Transactions processed by the detection worker")
                .register(registry);
        flaggedTransactions = Counter.builder("fraud.transactions.flagged")
                .description("Transactions that matched at least one fraud rule")
                .register(registry);
        duplicateTransactions = Counter.builder("fraud.transactions.duplicates")
                .description("Queue deliveries skipped by the idempotency guard")
                .register(registry);
        processingFailures = Counter.builder("fraud.transactions.processing.failures")
                .description("Worker processing attempts that failed and will be retried")
                .register(registry);
        ingestionFailures = Counter.builder("fraud.transactions.ingestion.failures")
                .description("Queued submissions that could not be accepted")
                .register(registry);
        alertsPublished = Counter.builder("fraud.alerts.published")
                .description("Fraud alerts published to SNS")
                .register(registry);
        alertFailures = Counter.builder("fraud.alerts.failures")
                .description("Fraud alerts that failed to publish to SNS")
                .register(registry);
        ingestionLatency = Timer.builder("fraud.ingestion.latency")
                .description("Time spent enqueueing a transaction")
                .register(registry);
        clearDetectionLatency = Timer.builder("fraud.detection.latency")
                .description("Time from enqueueing to a clear decision")
                .tag("flagged", "false")
                .register(registry);
        fraudDetectionLatency = Timer.builder("fraud.detection.latency")
                .description("Time from enqueueing to a fraud decision")
                .tag("flagged", "true")
                .register(registry);
    }

    public void transactionAccepted() {
        acceptedTransactions.increment();
    }

    public void transactionProcessed() {
        processedTransactions.increment();
    }

    public void transactionFlagged() {
        flaggedTransactions.increment();
    }

    public void transactionDuplicate() {
        duplicateTransactions.increment();
    }

    public void processingFailed() {
        processingFailures.increment();
    }

    public void ingestionFailed() {
        ingestionFailures.increment();
    }

    public void alertPublished() {
        alertsPublished.increment();
    }

    public void alertFailed() {
        alertFailures.increment();
    }

    public void recordIngestionLatency(Duration duration) {
        ingestionLatency.record(duration);
    }

    public void recordDetectionLatency(Duration duration, boolean flagged) {
        (flagged ? fraudDetectionLatency : clearDetectionLatency).record(duration);
    }
}
