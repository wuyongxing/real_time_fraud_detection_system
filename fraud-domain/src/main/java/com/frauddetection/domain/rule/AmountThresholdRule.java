package com.frauddetection.domain.rule;

import com.frauddetection.domain.model.Transaction;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Flags transactions whose amount is strictly greater than a configured
 * threshold. A default threshold applies to currencies without an override.
 */
public final class AmountThresholdRule implements FraudRule {

    public static final String RULE_ID = "AMOUNT_THRESHOLD";

    private final Map<String, BigDecimal> thresholds;
    private final BigDecimal defaultThreshold;

    public AmountThresholdRule(Map<String, BigDecimal> thresholds, BigDecimal defaultThreshold) {
        this.defaultThreshold = requirePositive(defaultThreshold, "defaultThreshold");
        Objects.requireNonNull(thresholds, "thresholds must not be null");

        Map<String, BigDecimal> normalized = new TreeMap<>();
        thresholds.forEach((currency, threshold) -> {
            if (currency == null || !currency.matches("[A-Za-z]{3}")) {
                throw new IllegalArgumentException("currency threshold keys must be three-letter codes");
            }
            normalized.put(currency.toUpperCase(Locale.ROOT), requirePositive(threshold, "threshold for " + currency));
        });
        this.thresholds = Map.copyOf(normalized);
    }

    @Override
    public String id() {
        return RULE_ID;
    }

    @Override
    public Optional<RuleHit> evaluate(Transaction transaction) {
        BigDecimal threshold = thresholds.getOrDefault(transaction.currency(), defaultThreshold);
        if (transaction.amount().compareTo(threshold) > 0) {
            return Optional.of(new RuleHit(
                    RULE_ID,
                    "Amount " + transaction.amount().toPlainString() + " " + transaction.currency()
                            + " exceeds the threshold of " + threshold.toPlainString() + " " + transaction.currency()));
        }
        return Optional.empty();
    }

    private static BigDecimal requirePositive(BigDecimal value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.signum() <= 0) {
            throw new IllegalArgumentException(field + " must be greater than zero");
        }
        return value;
    }
}
