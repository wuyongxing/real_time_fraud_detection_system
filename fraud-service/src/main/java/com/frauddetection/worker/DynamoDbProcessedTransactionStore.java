package com.frauddetection.worker;

import com.frauddetection.config.FraudAwsProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * DynamoDB-backed processing claim with a lease and a TTL.
 *
 * <p>The store protects against the common SQS at-least-once duplicate case.
 * It does not claim exactly-once side effects; see the reliability notes in the
 * README for the failure window between a published alert and the final state
 * update.</p>
 */
@Component
@ConditionalOnProperty(prefix = "fraud.worker", name = "enabled", havingValue = "true")
public class DynamoDbProcessedTransactionStore implements ProcessedTransactionStore {

    private static final Logger log = LoggerFactory.getLogger(DynamoDbProcessedTransactionStore.class);
    private static final String STATUS_ATTRIBUTE = "status";
    private static final String PROCESSING = "PROCESSING";
    private static final String PROCESSED = "PROCESSED";
    private static final String FAILED = "FAILED";

    private final DynamoDbClient dynamoDbClient;
    private final String tableName;
    private final long leaseSeconds;
    private final long retentionSeconds;
    private final Clock clock;

    public DynamoDbProcessedTransactionStore(
            DynamoDbClient dynamoDbClient,
            FraudAwsProperties properties,
            Clock clock) {
        FraudAwsProperties.Idempotency idempotency = properties.idempotency();
        if (!StringUtils.hasText(idempotency.tableName())) {
            throw new IllegalStateException(
                    "fraud.aws.idempotency.table-name must be configured when fraud.worker.enabled is true");
        }
        if (idempotency.leaseSeconds() <= 0 || idempotency.retentionDays() <= 0) {
            throw new IllegalStateException(
                    "Idempotency lease and retention values must be positive");
        }
        this.dynamoDbClient = dynamoDbClient;
        this.tableName = idempotency.tableName();
        this.leaseSeconds = idempotency.leaseSeconds();
        this.retentionSeconds = idempotency.retentionDays() * 86_400L;
        this.clock = clock;
    }

    @Override
    public Optional<ProcessingClaim> claim(String transactionId, String traceId) {
        long now = clock.instant().getEpochSecond();
        String claimToken = UUID.randomUUID().toString();
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("transaction_id", string(transactionId));
        item.put("status", string(PROCESSING));
        item.put("lease_expires_at", number(now + leaseSeconds));
        item.put("expires_at", number(now + retentionSeconds));
        item.put("updated_at", string(clock.instant().toString()));
        item.put("trace_id", string(StringUtils.hasText(traceId) ? traceId : "unknown"));
        item.put("claim_token", string(claimToken));

        try {
            dynamoDbClient.putItem(PutItemRequest.builder()
                    .tableName(tableName)
                    .item(item)
                    .conditionExpression(
                            "attribute_not_exists(transaction_id) OR (#status = :failed) OR "
                                    + "(#status = :processing AND lease_expires_at < :now)")
                    .expressionAttributeNames(Map.of("#status", STATUS_ATTRIBUTE))
                    .expressionAttributeValues(Map.of(
                            ":failed", string(FAILED),
                            ":processing", string(PROCESSING),
                            ":now", number(now)))
                    .build());
            return Optional.of(new ProcessingClaim(transactionId, claimToken));
        } catch (ConditionalCheckFailedException exception) {
            return Optional.empty();
        }
    }

    @Override
    public void markProcessed(ProcessingClaim claim) {
        long now = clock.instant().getEpochSecond();
        String transactionId = claim.transactionId();
        try {
            dynamoDbClient.updateItem(UpdateItemRequest.builder()
                    .tableName(tableName)
                    .key(Map.of("transaction_id", string(transactionId)))
                    .updateExpression(
                            "SET #status = :processed, updated_at = :updatedAt, expires_at = :expiresAt "
                                    + "REMOVE lease_expires_at, claim_token")
                    .conditionExpression("#status = :processing AND claim_token = :claimToken")
                    .expressionAttributeNames(Map.of("#status", STATUS_ATTRIBUTE))
                    .expressionAttributeValues(Map.of(
                            ":processed", string(PROCESSED),
                            ":processing", string(PROCESSING),
                            ":claimToken", string(claim.claimToken()),
                            ":updatedAt", string(clock.instant().toString()),
                            ":expiresAt", number(now + retentionSeconds)))
                    .build());
        } catch (ConditionalCheckFailedException exception) {
            throw new IllegalStateException(
                    "Cannot mark transaction " + transactionId + " as processed because it is not claimed", exception);
        }
    }

    @Override
    public void release(ProcessingClaim claim) {
        String transactionId = claim.transactionId();
        try {
            dynamoDbClient.updateItem(UpdateItemRequest.builder()
                    .tableName(tableName)
                    .key(Map.of("transaction_id", string(transactionId)))
                    .updateExpression(
                            "SET #status = :failed, updated_at = :updatedAt REMOVE lease_expires_at, claim_token")
                    .conditionExpression("#status = :processing AND claim_token = :claimToken")
                    .expressionAttributeNames(Map.of("#status", STATUS_ATTRIBUTE))
                    .expressionAttributeValues(Map.of(
                            ":failed", string(FAILED),
                            ":processing", string(PROCESSING),
                            ":claimToken", string(claim.claimToken()),
                            ":updatedAt", string(clock.instant().toString())))
                    .build());
        } catch (ConditionalCheckFailedException ignored) {
            // Another worker already advanced the item or it no longer exists under the expected state.
        } catch (RuntimeException exception) {
            log.warn("Unable to release the idempotency claim for transaction {}", transactionId, exception);
        }
    }

    private static AttributeValue string(String value) {
        return AttributeValue.builder().s(value).build();
    }

    private static AttributeValue number(long value) {
        return AttributeValue.builder().n(Long.toString(value)).build();
    }
}
