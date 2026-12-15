package com.frauddetection.domain.rule;

import com.frauddetection.domain.model.Transaction;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class SuspiciousAccountRuleTest {

    private static final Instant OCCURRED_AT = Instant.parse("2026-01-15T10:15:30Z");

    private final SuspiciousAccountRule rule = new SuspiciousAccountRule(
            new HashSet<>(Arrays.asList(" acct-suspicious-001 ", "ACCT-SUSPICIOUS-002", null, " ")));

    @Test
    void flagsAccountsFromTheDenyListIgnoringCaseAndWhitespace() {
        assertThat(rule.evaluate(transaction("ACCT-SUSPICIOUS-001")))
                .isPresent()
                .get()
                .extracting(RuleHit::ruleId)
                .isEqualTo(SuspiciousAccountRule.RULE_ID);
        assertThat(rule.evaluate(transaction(" acct-suspicious-002 "))).isPresent();
    }

    @Test
    void doesNotFlagOtherAccounts() {
        assertThat(rule.evaluate(transaction("acct-normal-001"))).isEmpty();
    }

    @Test
    void ignoresNullAndBlankEntriesInConfiguration() {
        assertThat(new SuspiciousAccountRule(Set.of()).evaluate(transaction("acct-normal-001"))).isEmpty();
    }

    private Transaction transaction(String accountId) {
        return new Transaction(
                "tx-1",
                accountId,
                new BigDecimal("10.00"),
                "USD",
                "merchant-1",
                "retail",
                "US",
                OCCURRED_AT);
    }
}
