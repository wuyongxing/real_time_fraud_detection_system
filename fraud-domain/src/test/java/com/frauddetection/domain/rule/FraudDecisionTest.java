package com.frauddetection.domain.rule;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FraudDecisionTest {

    private static final Instant NOW = Instant.parse("2026-01-15T10:15:31Z");

    @Test
    void copiesRuleHitsDefensively() {
        List<RuleHit> hits = new ArrayList<>();
        hits.add(new RuleHit("RULE", "reason"));

        FraudDecision decision = new FraudDecision("tx-1", true, hits, NOW);
        hits.clear();

        assertThat(decision.ruleHits()).hasSize(1);
        assertThatThrownBy(() -> decision.ruleHits().add(new RuleHit("RULE-2", "reason")))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsInconsistentFlagAndHits() {
        assertThatThrownBy(() -> new FraudDecision("tx-1", false, List.of(new RuleHit("RULE", "reason")), NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("flagged");
        assertThatThrownBy(() -> new FraudDecision("tx-1", true, List.of(), NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("flagged");
    }
}
