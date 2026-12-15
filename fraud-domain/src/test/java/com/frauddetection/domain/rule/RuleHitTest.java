package com.frauddetection.domain.rule;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RuleHitTest {

    @Test
    void rejectsBlankRuleIdsAndReasons() {
        assertThatThrownBy(() -> new RuleHit(" ", "reason"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ruleId");
        assertThatThrownBy(() -> new RuleHit("RULE", " "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reason");
    }
}
