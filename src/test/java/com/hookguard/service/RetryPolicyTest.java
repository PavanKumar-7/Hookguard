package com.hookguard.service;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RetryPolicyTest {

    @Test
    void calculatesExponentialBackoffStartingAtBaseDelayAndDoublingEachAttempt() {
        RetryPolicy policy = new RetryPolicy(10, 3600);

        assertThat(policy.calculateDelay(1)).isEqualTo(Duration.ofSeconds(10));
        assertThat(policy.calculateDelay(2)).isEqualTo(Duration.ofSeconds(20));
        assertThat(policy.calculateDelay(3)).isEqualTo(Duration.ofSeconds(40));
        assertThat(policy.calculateDelay(4)).isEqualTo(Duration.ofSeconds(80));
        assertThat(policy.calculateDelay(5)).isEqualTo(Duration.ofSeconds(160));
    }

    @Test
    void capsDelayAtConfiguredMaxDelayAndPreventsOverflow() {
        RetryPolicy cappedPolicy = new RetryPolicy(10, 60);

        assertThat(cappedPolicy.calculateDelay(3)).isEqualTo(Duration.ofSeconds(40));
        assertThat(cappedPolicy.calculateDelay(4)).isEqualTo(Duration.ofSeconds(60));
        assertThat(cappedPolicy.calculateDelay(10)).isEqualTo(Duration.ofSeconds(60));
        assertThat(cappedPolicy.calculateDelay(100)).isEqualTo(Duration.ofSeconds(60));

        RetryPolicy defaultCapPolicy = new RetryPolicy(10, 3600);
        assertThat(defaultCapPolicy.calculateDelay(9)).isEqualTo(Duration.ofSeconds(2560));
        assertThat(defaultCapPolicy.calculateDelay(10)).isEqualTo(Duration.ofSeconds(3600));
        assertThat(defaultCapPolicy.calculateDelay(50)).isEqualTo(Duration.ofSeconds(3600));
    }

    @Test
    void calculatesNextRetryTimestampFromReferenceTime() {
        RetryPolicy policy = new RetryPolicy(10, 3600);
        Instant failureTime = Instant.parse("2026-12-03T10:00:00Z");

        assertThat(policy.calculateNextRetryAt(1, failureTime))
                .isEqualTo(Instant.parse("2026-12-03T10:00:10Z"));
        assertThat(policy.calculateNextRetryAt(2, failureTime))
                .isEqualTo(Instant.parse("2026-12-03T10:00:20Z"));
    }

    @Test
    void exposesConfiguredAttemptLimitsWithDefaultFourAutomaticAndOneManual() {
        RetryPolicy policy = new RetryPolicy(10, 3600);

        assertThat(policy.getMaxAutomaticAttempts()).isEqualTo(4);
        assertThat(policy.getMaxManualAttempts()).isEqualTo(1);
        assertThat(policy.getMaxTotalAttempts()).isEqualTo(5);
    }

    @Test
    void rejectsInvalidDelaysOrAttemptCount() {
        assertThatThrownBy(() -> new RetryPolicy(0, 3600))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetryPolicy(20, 10))
                .isInstanceOf(IllegalArgumentException.class);

        RetryPolicy policy = new RetryPolicy(10, 3600);
        assertThatThrownBy(() -> policy.calculateDelay(0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
