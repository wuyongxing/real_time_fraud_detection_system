package com.frauddetection.domain.rule;

import com.frauddetection.domain.model.Transaction;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AmountThresholdRuleTest {

    private static final Instant OCCURRED_AT = Instant.parse("2026-01-15T10:15:30Z");

    private final AmountThresholdRule rule = new AmountThresholdRule(
            Map.of("EUR", new BigDecimal("9000")),
            new BigDecimal("10000"));

    @Test
    void flagsAmountsStrictlyAboveTheDefaultThreshold() {
        Optional<RuleHit> hit = rule.evaluate(transaction("USD", "10000.01"));

        assertThat(hit).isPresent();
        assertThat(hit.orElseThrow().ruleId()).isEqualTo(AmountThresholdRule.RULE_ID);
        assertThat(hit.orElseThrow().reason()).contains("10000.01 USD", "10000 USD");
    }

    @Test
    void doesNotFlagAnAmountEqualToTheThreshold() {
        assertThat(rule.evaluate(transaction("USD", "10000.00"))).isEmpty();
    }

    @Test
    void usesTheCurrencySpecificThresholdWhenConfigured() {
        assertThat(rule.evaluate(transaction("EUR", "9000.00"))).isEmpty();
        assertThat(rule.evaluate(transaction("EUR", "9000.01"))).isPresent();
        assertThat(rule.evaluate(transaction("USD", "9000.01"))).isEmpty();
    }

    @Test
    void fallsBackToTheDefaultThresholdForUnknownCurrencies() {
        assertThat(rule.evaluate(transaction("JPY", "10000.00"))).isEmpty();
        assertThat(rule.evaluate(transaction("JPY", "10000.01"))).isPresent();
    }

    @Test
    void normalizesThresholdCurrencyKeys() {
        AmountThresholdRule lowercase = new AmountThresholdRule(
                Map.of("eur", new BigDecimal("100")),
                new BigDecimal("1000"));

        assertThat(lowercase.evaluate(transaction("EUR", "101"))).isPresent();
    }

    @Test
    void rejectsInvalidConfiguration() {
        assertThatThrownBy(() -> new AmountThresholdRule(Map.of(), BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("defaultThreshold");
        assertThatThrownBy(() -> new AmountThresholdRule(Map.of("EU", BigDecimal.TEN), BigDecimal.TEN))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("three-letter codes");
        assertThatThrownBy(() -> new AmountThresholdRule(Map.of("USD", BigDecimal.ONE.negate()), BigDecimal.TEN))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("threshold for USD");
    }

    private Transaction transaction(String currency, String amount) {
        return new Transaction(
                "tx-1",
                "acct-1",
                new BigDecimal(amount),
                currency,
                "merchant-1",
                "retail",
                "US",
                OCCURRED_AT);
    }
}
