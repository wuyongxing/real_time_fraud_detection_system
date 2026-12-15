package com.frauddetection.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "fraud.worker")
public record FraudWorkerProperties(
        boolean enabled,
        int pollerThreads,
        int waitTimeSeconds,
        int maxMessages,
        int shutdownTimeoutSeconds) {

    public FraudWorkerProperties {
        if (pollerThreads < 1 || pollerThreads > 16) {
            throw new IllegalArgumentException("fraud.worker.poller-threads must be between 1 and 16");
        }
        if (waitTimeSeconds < 0 || waitTimeSeconds > 20) {
            throw new IllegalArgumentException("fraud.worker.wait-time-seconds must be between 0 and 20");
        }
        if (maxMessages < 1 || maxMessages > 10) {
            throw new IllegalArgumentException("fraud.worker.max-messages must be between 1 and 10");
        }
        if (shutdownTimeoutSeconds < 1) {
            throw new IllegalArgumentException("fraud.worker.shutdown-timeout-seconds must be positive");
        }
    }
}
