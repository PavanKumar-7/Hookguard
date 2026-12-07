package com.hookguard.controller;

import com.hookguard.dto.WebhookEventAcceptedResponse;
import com.hookguard.exception.PayloadTooLargeException;
import com.hookguard.service.WebhookEventService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

@RestController
@Validated
public class WebhookEventController {

    private static final int READ_BUFFER_BYTES = 8192;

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
            HttpServletRequest httpRequest
    ) throws IOException {
        byte[] rawPayload = readBoundedBody(httpRequest, WebhookEventService.MAX_PAYLOAD_BYTES);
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

    private byte[] readBoundedBody(HttpServletRequest request, int maxBytes) throws IOException {
        long contentLength = request.getContentLengthLong();
        if (contentLength > maxBytes) {
            throw new PayloadTooLargeException(
                    "Webhook payload exceeds maximum allowed size of " + maxBytes + " bytes"
            );
        }

        int initialCapacity = contentLength > 0 && contentLength <= maxBytes
                ? (int) contentLength
                : 1024;
        ByteArrayOutputStream output = new ByteArrayOutputStream(initialCapacity);
        byte[] buffer = new byte[READ_BUFFER_BYTES];
        int totalRead = 0;

        try (InputStream inputStream = request.getInputStream()) {
            while (true) {
                int remainingAllowed = (maxBytes + 1) - totalRead;
                if (remainingAllowed <= 0) {
                    throw new PayloadTooLargeException(
                            "Webhook payload exceeds maximum allowed size of " + maxBytes + " bytes"
                    );
                }
                int bytesToRead = Math.min(buffer.length, remainingAllowed);
                int read = inputStream.read(buffer, 0, bytesToRead);
                if (read == -1) {
                    break;
                }
                totalRead += read;
                if (totalRead > maxBytes) {
                    throw new PayloadTooLargeException(
                            "Webhook payload exceeds maximum allowed size of " + maxBytes + " bytes"
                    );
                }
                output.write(buffer, 0, read);
            }
        }
        return output.toByteArray();
    }
}
