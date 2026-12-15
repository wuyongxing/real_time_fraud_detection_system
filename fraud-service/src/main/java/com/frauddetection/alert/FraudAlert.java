package com.frauddetection.alert;

import com.frauddetection.domain.rule.RuleHit;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Notification payload delivered to the fraud alert topic.
 */
public record FraudAlert(
        String event,
        String transactionId,
        String accountIdMasked,
        BigDecimal amount,
        String currency,
        String merchantId,
        String merchantCategory,
        String countryCode,
        Instant occurredAt,
        Instant detectedAt,
        List<RuleHit> ruleHits,
        String traceId) {
}
