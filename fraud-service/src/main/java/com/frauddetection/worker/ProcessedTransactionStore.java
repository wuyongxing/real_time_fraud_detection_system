package com.frauddetection.worker;

import java.util.Optional;

public interface ProcessedTransactionStore {

    Optional<ProcessingClaim> claim(String transactionId, String traceId);

    void markProcessed(ProcessingClaim claim);

    void release(ProcessingClaim claim);
}
