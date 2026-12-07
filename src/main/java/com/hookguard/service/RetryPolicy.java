package com.hookguard.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

@Component
public class RetryPolicy {

    public static final int DEFAULT_MAX_AUTOMATIC_ATTEMPTS = 4;
    public static final int DEFAULT_MAX_MANUAL_ATTEMPTS = 1;

    private final long baseDelaySeconds;
    private final long maxDelaySeconds;
    private final int maxAutomaticAttempts;
    private final int maxManualAttempts;

    public RetryPolicy(long baseDelaySeconds, long maxDelaySeconds) {
        this(baseDelaySeconds, maxDelaySeconds, DEFAULT_MAX_AUTOMATIC_ATTEMPTS, DEFAULT_MAX_MANUAL_ATTEMPTS);
    }

    @Autowired
    public RetryPolicy(
            @Value("${hookguard.retry.base-delay-seconds:10}") long baseDelaySeconds,
            @Value("${hookguard.retry.max-delay-seconds:3600}") long maxDelaySeconds,
            @Value("${hookguard.retry.max-automatic-attempts:4}") int maxAutomaticAttempts,
            @Value("${hookguard.retry.max-manual-attempts:1}") int maxManualAttempts
    ) {
        if (baseDelaySeconds <= 0) {
            throw new IllegalArgumentException("Base retry delay must be positive");
        }
        if (maxDelaySeconds < baseDelaySeconds) {
            throw new IllegalArgumentException("Max retry delay must be >= base retry delay");
        }
        if (maxAutomaticAttempts <= 0) {
            throw new IllegalArgumentException("Max automatic attempts must be positive");
        }
        if (maxManualAttempts < 0) {
            throw new IllegalArgumentException("Max manual attempts must be non-negative");
        }
        this.baseDelaySeconds = baseDelaySeconds;
        this.maxDelaySeconds = maxDelaySeconds;
        this.maxAutomaticAttempts = maxAutomaticAttempts;
        this.maxManualAttempts = maxManualAttempts;
    }

    public Duration calculateDelay(int completedAttemptCount) {
        if (completedAttemptCount < 1) {
            throw new IllegalArgumentException("Completed attempt count must be at least 1");
        }

        int exponent = completedAttemptCount - 1;
        if (exponent >= 31) {
            return Duration.ofSeconds(maxDelaySeconds);
        }

        long multiplier = 1L << exponent;
        if (baseDelaySeconds > maxDelaySeconds / multiplier) {
            return Duration.ofSeconds(maxDelaySeconds);
        }
        return Duration.ofSeconds(baseDelaySeconds * multiplier);
    }

    public Instant calculateNextRetryAt(int completedAttemptCount, Instant referenceTime) {
        return referenceTime.plus(calculateDelay(completedAttemptCount));
    }

    public int getMaxAutomaticAttempts() {
        return maxAutomaticAttempts;
    }

    public int getMaxManualAttempts() {
        return maxManualAttempts;
    }

    public int getMaxTotalAttempts() {
        return maxAutomaticAttempts + maxManualAttempts;
    }
}
