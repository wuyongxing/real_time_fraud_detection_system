package com.frauddetection.domain.rule;

import com.frauddetection.domain.model.Transaction;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class RuleEngineTest {

    private static final Instant OCCURRED_AT = Instant.parse("2026-01-15T10:15:30Z");
    private static final Instant EVALUATED_AT = Instant.parse("2026-01-15T10:15:31Z");
    private static final Clock CLOCK = Clock.fixed(EVALUATED_AT, ZoneOffset.UTC);

    private final RuleEngine engine = new RuleEngine(
            List.of(
                    new SuspiciousAccountRule(Set.of("acct-suspicious")),
                    new AmountThresholdRule(Map.of(), new BigDecimal("10000"))),
            CLOCK);

    @Test
    void returnsNoHitsForACleanTransaction() {
        FraudDecision decision = engine.evaluate(transaction("acct-normal", "100.00"));

        assertThat(decision.flagged()).isFalse();
        assertThat(decision.ruleHits()).isEmpty();
        assertThat(decision.transactionId()).isEqualTo("tx-1");
        assertThat(decision.evaluatedAt()).isEqualTo(EVALUATED_AT);
    }

    @Test
    void reportsAllMatchingRulesInDeterministicOrder() {
        FraudDecision decision = engine.evaluate(transaction("acct-suspicious", "10000.01"));

        assertThat(decision.flagged()).isTrue();
        assertThat(decision.ruleHits())
                .extracting(RuleHit::ruleId)
                .containsExactly(AmountThresholdRule.RULE_ID, SuspiciousAccountRule.RULE_ID);
    }

    @Test
    void returnsOnlyTheRuleThatMatched() {
        FraudDecision decision = engine.evaluate(transaction("acct-normal", "10000.01"));

        assertThat(decision.flagged()).isTrue();
        assertThat(decision.ruleHits())
                .extracting(RuleHit::ruleId)
                .containsExactly(AmountThresholdRule.RULE_ID);
    }

    private Transaction transaction(String accountId, String amount) {
        return new Transaction(
                "tx-1",
                accountId,
                new BigDecimal(amount),
                "USD",
                "merchant-1",
                "retail",
                "US",
                OCCURRED_AT);
    }
}
