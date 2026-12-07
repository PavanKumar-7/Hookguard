package com.hookguard.dto;

public record WebhookEndpointResponse(
        Long id,
        String name,
        String targetUrl,
        boolean active
) {
}
