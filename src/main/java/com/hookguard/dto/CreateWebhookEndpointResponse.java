package com.hookguard.dto;

public record CreateWebhookEndpointResponse(
        Long id,
        String name,
        String targetUrl,
        boolean active,
        String signingSecret
) {
}
