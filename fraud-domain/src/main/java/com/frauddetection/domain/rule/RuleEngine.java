package com.frauddetection.domain.rule;

import com.frauddetection.domain.model.Transaction;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Evaluates every configured rule and returns an explainable decision.
 */
public final class RuleEngine {

    private final List<FraudRule> rules;
    private final Clock clock;

    public RuleEngine(List<FraudRule> rules, Clock clock) {
        this.rules = List.copyOf(Objects.requireNonNull(rules, "rules must not be null"));
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public FraudDecision evaluate(Transaction transaction) {
        Objects.requireNonNull(transaction, "transaction must not be null");

        List<RuleHit> hits = new ArrayList<>();
        for (FraudRule rule : rules) {
            rule.evaluate(transaction).ifPresent(hits::add);
        }
        hits.sort(Comparator.comparing(RuleHit::ruleId));

        return new FraudDecision(
                transaction.transactionId(),
                !hits.isEmpty(),
                hits,
                clock.instant());
    }
}
