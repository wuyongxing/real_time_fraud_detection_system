package com.frauddetection.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.frauddetection.config.FraudAwsProperties;
import com.frauddetection.config.FraudWorkerProperties;
import com.frauddetection.domain.model.Transaction;
import com.frauddetection.observability.FraudMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Long-polls the transaction queue and processes messages one at a time.
 *
 * <p>A message is deleted only after the rule decision and, for fraudulent
 * transactions, the SNS publication have completed. Any failure leaves the
 * message for SQS redelivery; after the queue's configured receive count it is
 * redriven to the dead-letter queue.</p>
 */
@Component
@ConditionalOnProperty(prefix = "fraud.worker", name = "enabled", havingValue = "true")
public class SqsTransactionPoller implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(SqsTransactionPoller.class);
    private static final long RECEIVE_BACKOFF_MILLIS = 5_000;

    private final SqsClient sqsClient;
    private final ObjectMapper objectMapper;
    private final FraudDetectionService detectionService;
    private final FraudWorkerProperties workerProperties;
    private final FraudMetrics metrics;
    private final String queueUrl;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile List<Thread> pollerThreads = List.of();

    public SqsTransactionPoller(
            SqsClient sqsClient,
            ObjectMapper objectMapper,
            FraudDetectionService detectionService,
            FraudWorkerProperties workerProperties,
            FraudAwsProperties awsProperties,
            FraudMetrics metrics) {
        if (!StringUtils.hasText(awsProperties.sqsQueueUrl())) {
            throw new IllegalStateException(
                    "fraud.aws.sqs-queue-url must be configured when fraud.worker.enabled is true");
        }
        this.sqsClient = sqsClient;
        this.objectMapper = objectMapper;
        this.detectionService = detectionService;
        this.workerProperties = workerProperties;
        this.queueUrl = awsProperties.sqsQueueUrl();
        this.metrics = metrics;
    }

    @Override
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        List<Thread> threads = new ArrayList<>();
        for (int index = 1; index <= workerProperties.pollerThreads(); index++) {
            Thread thread = new Thread(this::pollLoop, "sqs-transaction-poller-" + index);
            thread.setDaemon(true);
            threads.add(thread);
        }
        pollerThreads = List.copyOf(threads);
        pollerThreads.forEach(Thread::start);
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        List<Thread> threads = pollerThreads;
        if (threads.isEmpty()) {
            return;
        }
        long deadline = System.nanoTime() + workerProperties.shutdownTimeoutSeconds() * 1_000_000_000L;
        for (Thread thread : threads) {
            long remainingMillis = (deadline - System.nanoTime()) / 1_000_000L;
            if (remainingMillis <= 0) {
                break;
            }
            try {
                thread.join(remainingMillis);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        for (Thread thread : threads) {
            if (thread.isAlive()) {
                log.warn("SQS poller thread {} did not stop within {} seconds; interrupting",
                        thread.getName(), workerProperties.shutdownTimeoutSeconds());
                thread.interrupt();
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        return SmartLifecycle.DEFAULT_PHASE;
    }

    private void pollLoop() {
        while (running.get()) {
            try {
                List<Message> messages = sqsClient.receiveMessage(ReceiveMessageRequest.builder()
                                .queueUrl(queueUrl)
                                .maxNumberOfMessages(workerProperties.maxMessages())
                                .waitTimeSeconds(workerProperties.waitTimeSeconds())
                                .messageAttributeNames("traceId", "transactionId", "enqueuedAt")
                                .build())
                        .messages();
                for (Message message : messages) {
                    processMessage(message);
                }
            } catch (RuntimeException exception) {
                if (running.get()) {
                    log.error("Unable to receive messages from SQS; retrying after backoff", exception);
                    sleepBeforeRetry();
                }
            }
        }
    }

    private void processMessage(Message message) {
        String traceId = attribute(message, "traceId");
        if (!StringUtils.hasText(traceId)) {
            traceId = UUID.randomUUID().toString();
        }
        String transactionId = null;
        MDC.put("traceId", traceId);
        MDC.put("component", "worker");
        try {
            Transaction transaction = objectMapper.readValue(message.body(), Transaction.class);
            transactionId = transaction.transactionId();
            MDC.put("transactionId", transactionId);

            detectionService.process(transaction, traceId, enqueuedAt(message));
            deleteMessage(message);
        } catch (Exception exception) {
            metrics.processingFailed();
            if (transactionId != null) {
                MDC.put("transactionId", transactionId);
            }
            MDC.put("event", "MESSAGE_PROCESSING_FAILED");
            log.error("Unable to process an SQS message; the message will be retried or moved to the DLQ",
                    exception);
        } finally {
            clearMdc();
        }
    }

    private void deleteMessage(Message message) {
        sqsClient.deleteMessage(DeleteMessageRequest.builder()
                .queueUrl(queueUrl)
                .receiptHandle(message.receiptHandle())
                .build());
    }

    private Instant enqueuedAt(Message message) {
        String value = attribute(message, "enqueuedAt");
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException exception) {
            log.warn("Ignoring an invalid enqueuedAt message attribute");
            return null;
        }
    }

    private static String attribute(Message message, String name) {
        MessageAttributeValue value = message.messageAttributes().get(name);
        return value == null ? null : value.stringValue();
    }

    private void sleepBeforeRetry() {
        try {
            Thread.sleep(RECEIVE_BACKOFF_MILLIS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private static void clearMdc() {
        MDC.remove("traceId");
        MDC.remove("component");
        MDC.remove("transactionId");
        MDC.remove("event");
        MDC.remove("flagged");
        MDC.remove("ruleIds");
        MDC.remove("accountIdMasked");
        MDC.remove("amount");
        MDC.remove("currency");
        MDC.remove("merchantId");
        MDC.remove("detectedAt");
        MDC.remove("detectionLatencyMs");
    }
}
