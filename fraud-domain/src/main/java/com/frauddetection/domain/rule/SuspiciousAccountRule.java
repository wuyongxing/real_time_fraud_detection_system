package com.frauddetection.domain.rule;

import com.frauddetection.domain.model.Transaction;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Flags transactions whose account appears in a configurable deny list.
 */
public final class SuspiciousAccountRule implements FraudRule {

    public static final String RULE_ID = "SUSPICIOUS_ACCOUNT";

    private final Set<String> suspiciousAccounts;

    public SuspiciousAccountRule(Set<String> suspiciousAccounts) {
        Objects.requireNonNull(suspiciousAccounts, "suspiciousAccounts must not be null");
        this.suspiciousAccounts = suspiciousAccounts.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .map(value -> value.toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public String id() {
        return RULE_ID;
    }

    @Override
    public Optional<RuleHit> evaluate(Transaction transaction) {
        String normalized = transaction.accountId().trim().toLowerCase(Locale.ROOT);
        if (suspiciousAccounts.contains(normalized)) {
            return Optional.of(new RuleHit(
                    RULE_ID,
                    "Account is present in the suspicious-account list"));
        }
        return Optional.empty();
    }
}
