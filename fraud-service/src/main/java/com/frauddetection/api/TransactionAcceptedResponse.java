package com.frauddetection.api;

public record TransactionAcceptedResponse(String transactionId, String status, String traceId) {
}
