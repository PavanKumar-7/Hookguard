package com.hookguard.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateWebhookEndpointRequest(
        @NotBlank(message = "Endpoint name must not be blank")
        @Size(max = 255, message = "Endpoint name must not exceed 255 characters")
        String name,
        @NotBlank(message = "Target URL must not be blank")
        @Size(max = 255, message = "Target URL must not exceed 255 characters")
        String targetUrl,
        Boolean active
) {
}
