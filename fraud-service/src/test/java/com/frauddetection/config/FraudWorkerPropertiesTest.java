package com.frauddetection.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FraudWorkerPropertiesTest {

    @Test
    void rejectsOutOfRangePollingSettings() {
        assertThatThrownBy(() -> new FraudWorkerProperties(true, 4, 21, 10, 30))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("wait-time-seconds");
        assertThatThrownBy(() -> new FraudWorkerProperties(true, 4, 20, 11, 30))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("max-messages");
        assertThatThrownBy(() -> new FraudWorkerProperties(true, 4, 20, 10, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("shutdown-timeout-seconds");
        assertThatThrownBy(() -> new FraudWorkerProperties(true, 0, 20, 10, 30))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("poller-threads");
    }

    @Test
    void acceptsBoundaryValues() {
        FraudWorkerProperties properties = new FraudWorkerProperties(true, 1, 0, 1, 1);

        org.assertj.core.api.Assertions.assertThat(properties.enabled()).isTrue();
        org.assertj.core.api.Assertions.assertThat(properties.waitTimeSeconds()).isZero();
    }
}
