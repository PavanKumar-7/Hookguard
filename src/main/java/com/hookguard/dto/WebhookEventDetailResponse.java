package com.hookguard.dto;

import com.hookguard.entity.WebhookEventStatus;

import java.time.Instant;

public record WebhookEventDetailResponse(
        Long id,
        String eventId,
        String eventType,
        String payload,
        WebhookEventStatus status,
        int attemptCount,
        int maxAttempts,
        boolean manualRetryUsed,
        Instant receivedAt,
        Instant nextRetryAt,
        WebhookEndpointResponse endpoint
) {
}
