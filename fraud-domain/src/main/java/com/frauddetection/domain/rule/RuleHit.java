package com.frauddetection.domain.rule;

import java.util.Objects;

/**
 * A rule that matched a transaction and the human-readable reason for the match.
 */
public record RuleHit(String ruleId, String reason) {

    public RuleHit {
        if (ruleId == null || ruleId.isBlank()) {
            throw new IllegalArgumentException("ruleId must not be blank");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason must not be blank");
        }
    }
}
