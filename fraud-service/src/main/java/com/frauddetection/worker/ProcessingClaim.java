package com.frauddetection.worker;

/**
 * A lease token proving which worker may finalize a claimed transaction.
 */
public record ProcessingClaim(String transactionId, String claimToken) {
}
