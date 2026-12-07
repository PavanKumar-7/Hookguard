package com.hookguard.dto;

import com.hookguard.entity.WebhookEventStatus;

import java.time.Instant;

public record WebhookEventSummaryResponse(
        Long id,
        String eventId,
        String eventType,
        WebhookEventStatus status,
        int attemptCount,
        int maxAttempts,
        Instant receivedAt,
        Instant nextRetryAt,
        Long endpointId,
        String endpointName
) {
}
