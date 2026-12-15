package com.frauddetection.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.frauddetection.worker.ProcessedTransactionStore;
import com.frauddetection.worker.ProcessingClaim;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.cloudwatchlogs.CloudWatchLogsClient;
import software.amazon.awssdk.services.cloudwatchlogs.model.FilterLogEventsRequest;
import software.amazon.awssdk.services.cloudwatchlogs.model.FilterLogEventsResponse;
import software.amazon.awssdk.services.cloudwatchlogs.model.FilteredLogEvent;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.SubscribeRequest;
import software.amazon.awssdk.services.sns.model.SubscribeResponse;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.CreateQueueRequest;
import software.amazon.awssdk.services.sqs.model.CreateQueueResponse;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.SetQueueAttributesRequest;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "fraud.api.enabled=true",
                "fraud.worker.enabled=true"
        })
class TransactionFlowIT {

    private static final Duration PROCESSING_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration ALERT_TIMEOUT = Duration.ofSeconds(30);

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ProcessedTransactionStore processedTransactionStore;

    private SqsClient sqsClient;
    private SnsClient snsClient;
    private DynamoDbClient dynamoDbClient;
    private CloudWatchLogsClient logsClient;
    private String topicArn;
    private String tableName;
    private String logGroupName;
    private String alertQueueUrl;
    private String subscriptionArn;

    @BeforeEach
    void setUp() {
        String region = requiredEnv("AWS_REGION");
        URI endpoint = URI.create(requiredEnv("AWS_ENDPOINT_URL"));
        AwsBasicCredentials credentials = AwsBasicCredentials.create(
                requiredEnv("AWS_ACCESS_KEY_ID"), requiredEnv("AWS_SECRET_ACCESS_KEY"));
        StaticCredentialsProvider credentialsProvider = StaticCredentialsProvider.create(credentials);

        sqsClient = SqsClient.builder()
                .region(Region.of(region))
                .endpointOverride(endpoint)
                .credentialsProvider(credentialsProvider)
                .build();
        snsClient = SnsClient.builder()
                .region(Region.of(region))
                .endpointOverride(endpoint)
                .credentialsProvider(credentialsProvider)
                .build();
        dynamoDbClient = DynamoDbClient.builder()
                .region(Region.of(region))
                .endpointOverride(endpoint)
                .credentialsProvider(credentialsProvider)
                .build();
        logsClient = CloudWatchLogsClient.builder()
                .region(Region.of(region))
                .endpointOverride(endpoint)
                .credentialsProvider(credentialsProvider)
                .build();

        topicArn = requiredEnv("SNS_TOPIC_ARN");
        tableName = requiredEnv("IDEMPOTENCY_TABLE_NAME");
        logGroupName = requiredEnv("CLOUDWATCH_LOG_GROUP");
        subscribeAlertQueue();
    }

    @AfterEach
    void tearDown() {
        if (subscriptionArn != null) {
            snsClient.unsubscribe(request -> request.subscriptionArn(subscriptionArn));
        }
        if (alertQueueUrl != null) {
            sqsClient.deleteQueue(request -> request.queueUrl(alertQueueUrl));
        }
        logsClient.close();
        dynamoDbClient.close();
        snsClient.close();
        sqsClient.close();
    }

    @Test
    void fraudTransactionIsDetectedAlertedAndCorrelatedAcrossServices() throws Exception {
        String transactionId = "it-fraud-" + UUID.randomUUID();
        String traceId = "trace-" + UUID.randomUUID();

        ResponseEntity<String> response = submit(transactionId, "acct-it-fraud", "15000.00", traceId);

        assertThat(response.getStatusCode().value()).isEqualTo(202);
        assertThat(response.getHeaders().getFirst("X-Correlation-ID")).isEqualTo(traceId);

        awaitProcessed(transactionId);
        JsonNode alert = awaitAlert(transactionId, ALERT_TIMEOUT).orElseThrow(
                () -> new AssertionError("No SNS alert received for " + transactionId));

        assertThat(alert.path("event").asText()).isEqualTo("FRAUD_ALERT");
        assertThat(alert.path("transactionId").asText()).isEqualTo(transactionId);
        assertThat(alert.path("accountIdMasked").asText()).isEqualTo("****raud");
        assertThat(alert.path("amount").decimalValue()).isEqualByComparingTo(new BigDecimal("15000.00"));
        assertThat(alert.path("ruleHits").toString()).contains("AMOUNT_THRESHOLD");
        assertThat(alert.path("traceId").asText()).isEqualTo(traceId);

        awaitCorrelatedLogs(traceId);
    }

    @Test
    void cleanTransactionIsProcessedWithoutAnAlertOrFraudLog() throws Exception {
        String transactionId = "it-clean-" + UUID.randomUUID();
        String traceId = "trace-" + UUID.randomUUID();

        ResponseEntity<String> response = submit(transactionId, "acct-it-clean", "25.00", traceId);

        assertThat(response.getStatusCode().value()).isEqualTo(202);
        awaitProcessed(transactionId);
        assertThat(awaitAlert(transactionId, Duration.ofSeconds(5))).isEmpty();

        awaitCorrelatedLogs(traceId);
        List<JsonNode> events = logsForTrace(traceId);
        assertThat(events).anyMatch(event -> "TRANSACTION_ACCEPTED".equals(event.path("event").asText()));
        assertThat(events).anyMatch(event -> "TRANSACTION_PROCESSED".equals(event.path("event").asText()));
        assertThat(events).noneMatch(event -> "FRAUD_ALERT".equals(event.path("event").asText()));
    }

    @Test
    void idempotencyStorePreventsConcurrentAndCompletedDuplicateClaims() {
        String firstId = "it-idem-" + UUID.randomUUID();
        Optional<ProcessingClaim> firstClaim = processedTransactionStore.claim(firstId, "trace-1");
        assertThat(firstClaim).isPresent();
        assertThat(processedTransactionStore.claim(firstId, "trace-2")).isEmpty();

        processedTransactionStore.markProcessed(firstClaim.orElseThrow());
        assertThat(processedTransactionStore.claim(firstId, "trace-3")).isEmpty();

        String secondId = "it-release-" + UUID.randomUUID();
        ProcessingClaim secondClaim = processedTransactionStore.claim(secondId, "trace-4").orElseThrow();
        processedTransactionStore.release(secondClaim);
        assertThat(processedTransactionStore.claim(secondId, "trace-5")).isPresent();
    }

    private ResponseEntity<String> submit(
            String transactionId,
            String accountId,
            String amount,
            String traceId) {
        String body = """
                {
                  "transactionId": "%s",
                  "accountId": "%s",
                  "amount": %s,
                  "currency": "USD",
                  "merchantId": "merchant-it",
                  "merchantCategory": "retail",
                  "countryCode": "US",
                  "occurredAt": "%s"
                }
                """.formatted(transactionId, accountId, amount, Instant.now());
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Correlation-ID", traceId);
        return restTemplate.exchange(
                "/api/v1/transactions",
                HttpMethod.POST,
                new HttpEntity<>(body, headers),
                String.class);
    }

    private void awaitProcessed(String transactionId) {
        Awaitility.await()
                .atMost(PROCESSING_TIMEOUT)
                .pollInterval(Duration.ofMillis(500))
                .until(() -> "PROCESSED".equals(transactionStatus(transactionId)));
    }

    private String transactionStatus(String transactionId) {
        Map<String, AttributeValue> item = dynamoDbClient.getItem(GetItemRequest.builder()
                        .tableName(tableName)
                        .key(Map.of("transaction_id", AttributeValue.builder().s(transactionId).build()))
                        .build())
                .item();
        return item == null ? null : value(item.get("status"));
    }

    private Optional<JsonNode> awaitAlert(String transactionId, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            for (Message message : sqsClient.receiveMessage(ReceiveMessageRequest.builder()
                            .queueUrl(alertQueueUrl)
                            .maxNumberOfMessages(10)
                            .waitTimeSeconds(1)
                            .build())
                    .messages()) {
                sqsClient.deleteMessage(DeleteMessageRequest.builder()
                        .queueUrl(alertQueueUrl)
                        .receiptHandle(message.receiptHandle())
                        .build());
                JsonNode alert = extractAlert(message.body());
                if (alert != null && transactionId.equals(alert.path("transactionId").asText())) {
                    return Optional.of(alert);
                }
            }
        }
        return Optional.empty();
    }

    private void awaitCorrelatedLogs(String traceId) {
        Awaitility.await()
                .atMost(PROCESSING_TIMEOUT)
                .pollInterval(Duration.ofSeconds(1))
                .until(() -> {
                    List<JsonNode> events = logsForTrace(traceId);
                    return events.stream().anyMatch(event ->
                            "TRANSACTION_ACCEPTED".equals(event.path("event").asText()))
                            && events.stream().anyMatch(event ->
                            "TRANSACTION_PROCESSED".equals(event.path("event").asText())
                                    || "FRAUD_ALERT".equals(event.path("event").asText()));
                });
    }

    private List<JsonNode> logsForTrace(String traceId) {
        long startTime = Instant.now().minus(Duration.ofMinutes(10)).toEpochMilli();
        FilterLogEventsResponse response = logsClient.filterLogEvents(FilterLogEventsRequest.builder()
                .logGroupName(logGroupName)
                .startTime(startTime)
                .limit(10_000)
                .build());
        List<JsonNode> matching = new ArrayList<>();
        for (FilteredLogEvent event : response.events()) {
            try {
                JsonNode json = objectMapper.readTree(event.message());
                if (traceId.equals(json.path("traceId").asText())) {
                    matching.add(json);
                }
            } catch (Exception ignored) {
                // Non-JSON framework log lines are not application events.
            }
        }
        return matching;
    }

    private void subscribeAlertQueue() {
        String queueName = "fraud-it-alerts-" + UUID.randomUUID().toString().substring(0, 8);
        CreateQueueResponse queue = sqsClient.createQueue(CreateQueueRequest.builder()
                .queueName(queueName)
                .attributes(Map.of(QueueAttributeName.VISIBILITY_TIMEOUT, "1"))
                .build());
        alertQueueUrl = queue.queueUrl();
        String queueArn = queueArn(queueName);
        String policy = """
                {
                  "Version": "2012-10-17",
                  "Statement": [
                    {
                      "Effect": "Allow",
                      "Principal": {"Service": "sns.amazonaws.com"},
                      "Action": "sqs:SendMessage",
                      "Resource": "%s",
                      "Condition": {"ArnEquals": {"aws:SourceArn": "%s"}}
                    }
                  ]
                }
                """.formatted(queueArn, topicArn);
        sqsClient.setQueueAttributes(SetQueueAttributesRequest.builder()
                .queueUrl(alertQueueUrl)
                .attributes(Map.of(QueueAttributeName.POLICY, policy))
                .build());
        SubscribeResponse subscription = snsClient.subscribe(SubscribeRequest.builder()
                .topicArn(topicArn)
                .protocol("sqs")
                .endpoint(queueArn)
                .returnSubscriptionArn(true)
                .build());
        subscriptionArn = subscription.subscriptionArn();
    }

    private String queueArn(String queueName) {
        URI queueUri = URI.create(alertQueueUrl);
        String[] segments = queueUri.getPath().split("/");
        String accountId = segments[1];
        return "arn:aws:sqs:" + requiredEnv("AWS_REGION") + ":" + accountId + ":" + queueName;
    }

    private JsonNode extractAlert(String body) {
        try {
            JsonNode envelope = objectMapper.readTree(body);
            if ("SubscriptionConfirmation".equals(envelope.path("Type").asText())) {
                return null;
            }
            if ("Notification".equals(envelope.path("Type").asText())) {
                return objectMapper.readTree(envelope.path("Message").asText());
            }
            return envelope;
        } catch (Exception exception) {
            return null;
        }
    }

    private static String value(AttributeValue attributeValue) {
        if (attributeValue == null) {
            return null;
        }
        return attributeValue.s() != null ? attributeValue.s() : attributeValue.n();
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "Missing environment variable " + name
                            + ". Run scripts/local-aws-up.sh and source .local/env.sh first.");
        }
        return value;
    }
}
