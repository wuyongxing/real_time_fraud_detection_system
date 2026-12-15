package com.frauddetection.ingestion;

import com.frauddetection.domain.model.Transaction;

public interface TransactionPublisher {

    void publish(Transaction transaction, String traceId);
}
