package com.frauddetection.domain.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TransactionTest {

    private static final Instant OCCURRED_AT = Instant.parse("2026-01-15T10:15:30Z");

    @Test
    void normalizesCurrencyCountryAndTextFields() {
        Transaction transaction = new Transaction(
                " tx-1 ",
                " acct-1 ",
                new BigDecimal("125.50"),
                "usd",
                " merchant-1 ",
                " retail ",
                "us",
                OCCURRED_AT);

        assertThat(transaction.transactionId()).isEqualTo("tx-1");
        assertThat(transaction.accountId()).isEqualTo("acct-1");
        assertThat(transaction.currency()).isEqualTo("USD");
        assertThat(transaction.countryCode()).isEqualTo("US");
        assertThat(transaction.merchantId()).isEqualTo("merchant-1");
        assertThat(transaction.merchantCategory()).isEqualTo("retail");
    }

    @Test
    void rejectsNonPositiveAmounts() {
        assertThatThrownBy(() -> transactionWithAmount(BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("greater than zero");
        assertThatThrownBy(() -> transactionWithAmount(new BigDecimal("-0.01")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("greater than zero");
    }

    @Test
    void rejectsInvalidCurrencyAndCountryCodes() {
        assertThatThrownBy(() -> new Transaction(
                "tx-1", "acct-1", BigDecimal.ONE, "US", "merchant-1", "retail", "US", OCCURRED_AT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ISO 4217");
        assertThatThrownBy(() -> new Transaction(
                "tx-1", "acct-1", BigDecimal.ONE, "USD", "merchant-1", "retail", "USA", OCCURRED_AT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ISO 3166-1");
    }

    @Test
    void rejectsBlankRequiredText() {
        assertThatThrownBy(() -> new Transaction(
                " ", "acct-1", BigDecimal.ONE, "USD", "merchant-1", "retail", "US", OCCURRED_AT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("transactionId");
        assertThatThrownBy(() -> new Transaction(
                "tx-1", "acct-1", BigDecimal.ONE, "USD", "merchant-1", " ", "US", OCCURRED_AT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("merchantCategory");
    }

    @Test
    void rejectsNullRequiredValues() {
        assertThatThrownBy(() -> new Transaction(
                "tx-1", "acct-1", null, "USD", "merchant-1", "retail", "US", OCCURRED_AT))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("amount");
        assertThatThrownBy(() -> new Transaction(
                "tx-1", "acct-1", BigDecimal.ONE, "USD", "merchant-1", "retail", "US", null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("occurredAt");
    }

    @Test
    void rejectsValuesLongerThanTheAllowedLimit() {
        assertThatThrownBy(() -> new Transaction(
                "x".repeat(101), "acct-1", BigDecimal.ONE, "USD", "merchant-1", "retail", "US", OCCURRED_AT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at most 100");
    }

    private Transaction transactionWithAmount(BigDecimal amount) {
        return new Transaction(
                "tx-1", "acct-1", amount, "USD", "merchant-1", "retail", "US", OCCURRED_AT);
    }
}
