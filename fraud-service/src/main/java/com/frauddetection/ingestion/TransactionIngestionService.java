package com.frauddetection.ingestion;

import com.frauddetection.domain.model.Transaction;
import com.frauddetection.observability.FraudMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Duration;

@Service
@ConditionalOnProperty(prefix = "fraud.api", name = "enabled", havingValue = "true", matchIfMissing = true)
public class TransactionIngestionService {

    private static final Logger log = LoggerFactory.getLogger(TransactionIngestionService.class);

    private final TransactionPublisher publisher;
    private final FraudMetrics metrics;

    public TransactionIngestionService(TransactionPublisher publisher, FraudMetrics metrics) {
        this.publisher = publisher;
        this.metrics = metrics;
    }

    public void ingest(Transaction transaction, String traceId) {
        long start = System.nanoTime();
        MDC.put("event", "TRANSACTION_ACCEPTED");
        MDC.put("transactionId", transaction.transactionId());
        try {
            publisher.publish(transaction, traceId);
            metrics.transactionAccepted();
            metrics.recordIngestionLatency(Duration.ofNanos(System.nanoTime() - start));
            log.info("Transaction accepted and queued");
        } catch (RuntimeException exception) {
            metrics.ingestionFailed();
            metrics.recordIngestionLatency(Duration.ofNanos(System.nanoTime() - start));
            log.error("Transaction could not be queued", exception);
            throw exception;
        } finally {
            MDC.remove("event");
            MDC.remove("transactionId");
        }
    }
}
