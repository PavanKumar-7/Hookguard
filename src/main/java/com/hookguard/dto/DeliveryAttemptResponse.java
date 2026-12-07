package com.hookguard.dto;

import java.time.Instant;

public record DeliveryAttemptResponse(
        Long id,
        int attemptNumber,
        Integer httpStatus,
        boolean success,
        String responseBodySummary,
        String errorMessage,
        long durationMs,
        Instant attemptedAt
) {
}
