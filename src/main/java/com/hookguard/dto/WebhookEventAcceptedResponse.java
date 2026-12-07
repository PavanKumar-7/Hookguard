package com.hookguard.dto;

import com.hookguard.entity.WebhookEventStatus;

import java.time.Instant;

public record WebhookEventAcceptedResponse(
        Long id,
        String eventId,
        String eventType,
        Long endpointId,
        WebhookEventStatus status,
        Instant receivedAt,
        boolean duplicate
) {
}
