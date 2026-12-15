package com.frauddetection.domain.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;

/**
 * A financial transaction submitted for fraud evaluation.
 *
 * <p>The compact constructor enforces the invariants that must hold even when a
 * transaction is loaded directly from a queue. API-level validation provides
 * more specific messages for malformed client input.</p>
 */
public record Transaction(
        String transactionId,
        String accountId,
        BigDecimal amount,
        String currency,
        String merchantId,
        String merchantCategory,
        String countryCode,
        Instant occurredAt) {

    private static final int MAX_ID_LENGTH = 100;
    private static final int MAX_TEXT_LENGTH = 100;

    public Transaction {
        transactionId = requireText(transactionId, "transactionId", MAX_ID_LENGTH);
        accountId = requireText(accountId, "accountId", MAX_TEXT_LENGTH);
        amount = Objects.requireNonNull(amount, "amount must not be null");
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("amount must be greater than zero");
        }
        currency = requireText(currency, "currency", MAX_TEXT_LENGTH).toUpperCase(Locale.ROOT);
        if (!currency.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("currency must be a three-letter ISO 4217 code");
        }
        merchantId = requireText(merchantId, "merchantId", MAX_TEXT_LENGTH);
        merchantCategory = requireText(merchantCategory, "merchantCategory", MAX_TEXT_LENGTH);
        countryCode = requireText(countryCode, "countryCode", MAX_TEXT_LENGTH).toUpperCase(Locale.ROOT);
        if (!countryCode.matches("[A-Z]{2}")) {
            throw new IllegalArgumentException("countryCode must be a two-letter ISO 3166-1 alpha-2 code");
        }
        occurredAt = Objects.requireNonNull(occurredAt, "occurredAt must not be null");
    }

    private static String requireText(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw new IllegalArgumentException(field + " must be at most " + maxLength + " characters");
        }
        return trimmed;
    }
}
