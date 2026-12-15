package com.frauddetection.api;

import com.frauddetection.domain.model.Transaction;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;

public record TransactionRequest(
        @NotBlank @Size(max = 100) String transactionId,
        @NotBlank @Size(max = 100) String accountId,
        @NotNull @DecimalMin(value = "0.01")
        @Digits(integer = 15, fraction = 4)
        BigDecimal amount,
        @NotBlank @Pattern(regexp = "[A-Za-z]{3}") String currency,
        @NotBlank @Size(max = 100) String merchantId,
        @NotBlank @Size(max = 100) String merchantCategory,
        @NotBlank @Pattern(regexp = "[A-Za-z]{2}") String countryCode,
        @NotNull Instant occurredAt) {

    public Transaction toTransaction() {
        return new Transaction(
                transactionId,
                accountId,
                amount,
                currency,
                merchantId,
                merchantCategory,
                countryCode,
                occurredAt);
    }
}
