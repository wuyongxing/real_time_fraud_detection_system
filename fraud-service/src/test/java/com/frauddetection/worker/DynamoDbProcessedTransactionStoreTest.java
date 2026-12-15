package com.frauddetection.worker;

import com.frauddetection.config.FraudAwsProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class DynamoDbProcessedTransactionStoreTest {

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-01-15T10:15:31Z"), ZoneOffset.UTC);
    private static final FraudAwsProperties PROPERTIES = new FraudAwsProperties(
            "us-east-1",
            "",
            "",
            "",
            new FraudAwsProperties.Idempotency("processed-transactions", 20, 7));

    private final DynamoDbClient client = mock(DynamoDbClient.class);
    private DynamoDbProcessedTransactionStore store;

    @BeforeEach
    void setUp() {
        store = new DynamoDbProcessedTransactionStore(client, PROPERTIES, CLOCK);
    }

    @Test
    void claimsANewTransactionWithALeaseAndExpiry() {
        Optional<ProcessingClaim> claim = store.claim("tx-1", "trace-1");

        assertThat(claim).isPresent();
        assertThat(claim.orElseThrow().transactionId()).isEqualTo("tx-1");

        ArgumentCaptor<PutItemRequest> captor = ArgumentCaptor.forClass(PutItemRequest.class);
        verify(client).putItem(captor.capture());
        PutItemRequest request = captor.getValue();
        assertThat(request.tableName()).isEqualTo("processed-transactions");
        assertThat(request.item().get("status").s()).isEqualTo("PROCESSING");
        assertThat(request.item().get("lease_expires_at").n()).isEqualTo("1768472151");
        assertThat(request.item().get("expires_at").n()).isEqualTo("1769076931");
        assertThat(request.item().get("trace_id").s()).isEqualTo("trace-1");
        assertThat(request.item().get("claim_token").s()).isNotBlank();
        assertThat(request.conditionExpression()).contains("attribute_not_exists(transaction_id)");
    }

    @Test
    void returnsEmptyWhenAnotherWorkerAlreadyOwnsTheTransaction() {
        doThrow(ConditionalCheckFailedException.builder().message("exists").build())
                .when(client).putItem(any(PutItemRequest.class));

        assertThat(store.claim("tx-1", "trace-1")).isEmpty();
    }

    @Test
    void marksOnlyTheCurrentClaimAsProcessed() {
        store.markProcessed(new ProcessingClaim("tx-1", "claim-token"));

        ArgumentCaptor<UpdateItemRequest> captor = ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(client).updateItem(captor.capture());
        UpdateItemRequest request = captor.getValue();
        assertThat(request.updateExpression()).contains("REMOVE lease_expires_at");
        assertThat(request.conditionExpression()).contains("claim_token = :claimToken");
        assertThat(request.expressionAttributeValues().get(":claimToken").s()).isEqualTo("claim-token");
    }

    @Test
    void throwsWhenTheClaimWasLostBeforeCompletion() {
        doThrow(ConditionalCheckFailedException.builder().message("lost claim").build())
                .when(client).updateItem(any(UpdateItemRequest.class));

        assertThatThrownBy(() -> store.markProcessed(new ProcessingClaim("tx-1", "claim-token")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not claimed");
    }

    @Test
    void releasesOnlyTheCurrentClaim() {
        store.release(new ProcessingClaim("tx-1", "claim-token"));

        ArgumentCaptor<UpdateItemRequest> captor = ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(client).updateItem(captor.capture());
        UpdateItemRequest request = captor.getValue();
        assertThat(request.expressionAttributeValues().get(":failed").s()).isEqualTo("FAILED");
        assertThat(request.conditionExpression()).contains("claim_token = :claimToken");
    }

    @Test
    void failsFastWhenTheTableNameIsMissing() {
        FraudAwsProperties properties = new FraudAwsProperties(
                "us-east-1", "", "", "", new FraudAwsProperties.Idempotency(" ", 60, 7));

        assertThatThrownBy(() -> new DynamoDbProcessedTransactionStore(client, properties, CLOCK))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("table-name");
    }
}
