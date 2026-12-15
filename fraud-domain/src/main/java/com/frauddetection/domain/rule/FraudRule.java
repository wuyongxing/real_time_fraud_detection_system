package com.frauddetection.domain.rule;

import com.frauddetection.domain.model.Transaction;

import java.util.Optional;

/**
 * One deterministic fraud rule.
 */
public interface FraudRule {

    String id();

    Optional<RuleHit> evaluate(Transaction transaction);
}
