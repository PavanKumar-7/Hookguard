package com.hookguard.controller;

import com.hookguard.dto.WebhookEventAcceptedResponse;
import com.hookguard.service.WebhookEventService;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
public class WebhookEventController {

    private final WebhookEventService eventService;

    public WebhookEventController(WebhookEventService eventService) {
        this.eventService = eventService;
    }

    @PostMapping(
            value = "/api/webhooks/{endpointId}/events",
            consumes = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<WebhookEventAcceptedResponse> receiveEvent(
            @PathVariable @Positive(message = "Endpoint ID must be positive") Long endpointId,
            @RequestHeader("X-Event-Id") String eventId,
            @RequestHeader("X-Event-Type") String eventType,
            @RequestHeader(value = "X-HookGuard-Signature", required = false) String signatureHeader,
            @RequestBody(required = false) byte[] rawPayload
    ) {
        WebhookEventAcceptedResponse response = eventService.receiveEvent(
                endpointId,
                eventId,
                eventType,
                signatureHeader,
                rawPayload
        );
        HttpStatus status = response.duplicate() ? HttpStatus.OK : HttpStatus.ACCEPTED;
        return ResponseEntity.status(status).body(response);
    }
}
