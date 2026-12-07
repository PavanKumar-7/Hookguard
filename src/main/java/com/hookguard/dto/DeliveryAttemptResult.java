package com.hookguard.dto;

import com.hookguard.entity.WebhookEventStatus;

import java.time.Instant;

public record DeliveryAttemptResult(
        Long attemptId,
        Long webhookEventId,
        int attemptNumber,
        Integer httpStatus,
        boolean success,
        WebhookEventStatus eventStatus,
        Instant nextRetryAt,
        String responseBodySummary,
        String errorMessage,
        long durationMs,
        Instant attemptedAt
) {
}
