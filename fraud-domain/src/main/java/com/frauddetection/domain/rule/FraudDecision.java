package com.frauddetection.domain.rule;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * The result of evaluating all configured rules against one transaction.
 */
public record FraudDecision(
        String transactionId,
        boolean flagged,
        List<RuleHit> ruleHits,
        Instant evaluatedAt) {

    public FraudDecision {
        if (transactionId == null || transactionId.isBlank()) {
            throw new IllegalArgumentException("transactionId must not be blank");
        }
        ruleHits = List.copyOf(Objects.requireNonNull(ruleHits, "ruleHits must not be null"));
        if (flagged != !ruleHits.isEmpty()) {
            throw new IllegalArgumentException("flagged must be true exactly when at least one rule matched");
        }
        evaluatedAt = Objects.requireNonNull(evaluatedAt, "evaluatedAt must not be null");
    }
}
