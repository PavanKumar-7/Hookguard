package com.hookguard.controller;

import com.hookguard.config.SecurityConfig;
import com.hookguard.dto.WebhookEventAcceptedResponse;
import com.hookguard.entity.WebhookEventStatus;
import com.hookguard.exception.DuplicateWebhookEventException;
import com.hookguard.exception.EndpointInactiveException;
import com.hookguard.exception.EndpointNotFoundException;
import com.hookguard.exception.InvalidWebhookRequestException;
import com.hookguard.exception.InvalidWebhookSignatureException;
import com.hookguard.exception.PayloadTooLargeException;
import com.hookguard.security.RestAccessDeniedHandler;
import com.hookguard.security.RestAuthenticationEntryPoint;
import com.hookguard.service.WebhookEventService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(WebhookEventController.class)
@Import({SecurityConfig.class, RestAuthenticationEntryPoint.class, RestAccessDeniedHandler.class})
class WebhookEventControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private WebhookEventService eventService;

    @Test
    void receiveEventReturnsAcceptedForValidSignedNewEvent() throws Exception {
        String rawJson = "{\"amount\":  2500, \"currency\": \"INR\"}";
        byte[] rawBytes = rawJson.getBytes(StandardCharsets.UTF_8);
        String signature = "sha256=abcdef0123456789";
        Instant receivedAt = Instant.parse("2026-12-02T18:00:00Z");

        WebhookEventAcceptedResponse response = new WebhookEventAcceptedResponse(
                1L,
                "evt_1001",
                "payment.succeeded",
                10L,
                WebhookEventStatus.PENDING,
                receivedAt,
                false
        );

        when(eventService.receiveEvent(10L, "evt_1001", "payment.succeeded", signature, rawBytes))
                .thenReturn(response);

        mockMvc.perform(post("/api/webhooks/10/events")
                        .header("X-Event-Id", "evt_1001")
                        .header("X-Event-Type", "payment.succeeded")
                        .header("X-HookGuard-Signature", signature)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBytes))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.eventId").value("evt_1001"))
                .andExpect(jsonPath("$.eventType").value("payment.succeeded"))
                .andExpect(jsonPath("$.endpointId").value(10))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.receivedAt").value("2026-12-02T18:00:00Z"))
                .andExpect(jsonPath("$.duplicate").value(false));

        verify(eventService).receiveEvent(10L, "evt_1001", "payment.succeeded", signature, rawBytes);
    }

    @Test
    void receiveEventReturnsOkForIdenticalDuplicateEvent() throws Exception {
        Instant receivedAt = Instant.parse("2026-12-02T18:00:00Z");
        WebhookEventAcceptedResponse duplicateResponse = new WebhookEventAcceptedResponse(
                1L,
                "evt_1001",
                "payment.succeeded",
                10L,
                WebhookEventStatus.PENDING,
                receivedAt,
                true
        );

        when(eventService.receiveEvent(
                eq(10L),
                eq("evt_1001"),
                eq("payment.succeeded"),
                eq("sha256=valid"),
                any(byte[].class)
        )).thenReturn(duplicateResponse);

        mockMvc.perform(post("/api/webhooks/10/events")
                        .header("X-Event-Id", "evt_1001")
                        .header("X-Event-Type", "payment.succeeded")
                        .header("X-HookGuard-Signature", "sha256=valid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":2500}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.duplicate").value(true));
    }

    @Test
    void receiveEventReturnsUnauthorizedWhenSignatureHeaderMissing() throws Exception {
        when(eventService.receiveEvent(
                eq(10L),
                eq("evt_1001"),
                eq("payment.succeeded"),
                isNull(),
                any(byte[].class)
        )).thenThrow(new InvalidWebhookSignatureException());

        mockMvc.perform(post("/api/webhooks/10/events")
                        .header("X-Event-Id", "evt_1001")
                        .header("X-Event-Type", "payment.succeeded")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":2500}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"))
                .andExpect(jsonPath("$.message").value("Missing or invalid webhook signature"));
    }

    @Test
    void receiveEventReturnsUnauthorizedWhenSignatureInvalidOrMalformed() throws Exception {
        when(eventService.receiveEvent(
                eq(10L),
                eq("evt_1001"),
                eq("payment.succeeded"),
                eq("bad-sig"),
                any(byte[].class)
        )).thenThrow(new InvalidWebhookSignatureException());

        mockMvc.perform(post("/api/webhooks/10/events")
                        .header("X-Event-Id", "evt_1001")
                        .header("X-Event-Type", "payment.succeeded")
                        .header("X-HookGuard-Signature", "bad-sig")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":2500}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").value("Missing or invalid webhook signature"));
    }

    @Test
    void receiveEventReturnsConflictForConflictingDuplicateEvent() throws Exception {
        when(eventService.receiveEvent(
                eq(10L),
                eq("evt_1001"),
                eq("payment.failed"),
                eq("sha256=valid"),
                any(byte[].class)
        )).thenThrow(new DuplicateWebhookEventException("Event ID 'evt_1001' already exists"));

        mockMvc.perform(post("/api/webhooks/10/events")
                        .header("X-Event-Id", "evt_1001")
                        .header("X-Event-Type", "payment.failed")
                        .header("X-HookGuard-Signature", "sha256=valid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":2500}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Conflict"));
    }

    @Test
    void receiveEventReturnsBadRequestWhenEventIdHeaderMissing() throws Exception {
        mockMvc.perform(post("/api/webhooks/10/events")
                        .header("X-Event-Type", "payment.succeeded")
                        .header("X-HookGuard-Signature", "sha256=valid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":2500}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Missing required header: X-Event-Id"));

        verifyNoInteractions(eventService);
    }

    @Test
    void receiveEventReturnsBadRequestWhenEventTypeHeaderMissing() throws Exception {
        mockMvc.perform(post("/api/webhooks/10/events")
                        .header("X-Event-Id", "evt_1001")
                        .header("X-HookGuard-Signature", "sha256=valid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":2500}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Missing required header: X-Event-Type"));

        verifyNoInteractions(eventService);
    }

    @Test
    void receiveEventReturnsBadRequestForInvalidJson() throws Exception {
        when(eventService.receiveEvent(
                eq(10L),
                eq("evt_1001"),
                eq("payment.succeeded"),
                eq("sha256=valid"),
                any(byte[].class)
        )).thenThrow(new InvalidWebhookRequestException("Webhook payload must be valid JSON"));

        mockMvc.perform(post("/api/webhooks/10/events")
                        .header("X-Event-Id", "evt_1001")
                        .header("X-Event-Type", "payment.succeeded")
                        .header("X-HookGuard-Signature", "sha256=valid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{invalid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Webhook payload must be valid JSON"));
    }

    @Test
    void receiveEventReturnsNotFoundWhenEndpointMissing() throws Exception {
        when(eventService.receiveEvent(
                eq(99L),
                eq("evt_1001"),
                eq("payment.succeeded"),
                eq("sha256=valid"),
                any(byte[].class)
        )).thenThrow(new EndpointNotFoundException(99L));

        mockMvc.perform(post("/api/webhooks/99/events")
                        .header("X-Event-Id", "evt_1001")
                        .header("X-Event-Type", "payment.succeeded")
                        .header("X-HookGuard-Signature", "sha256=valid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":2500}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value("Webhook endpoint not found for id: 99"));
    }

    @Test
    void receiveEventReturnsConflictWhenEndpointInactive() throws Exception {
        when(eventService.receiveEvent(
                eq(5L),
                eq("evt_1001"),
                eq("payment.succeeded"),
                eq("sha256=valid"),
                any(byte[].class)
        )).thenThrow(new EndpointInactiveException(5L));

        mockMvc.perform(post("/api/webhooks/5/events")
                        .header("X-Event-Id", "evt_1001")
                        .header("X-Event-Type", "payment.succeeded")
                        .header("X-HookGuard-Signature", "sha256=valid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":2500}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.message").value("Webhook endpoint is inactive for id: 5"));
    }

    @Test
    void receiveEventReturnsPayloadTooLargeWhenPayloadExceedsLimit() throws Exception {
        when(eventService.receiveEvent(
                eq(10L),
                eq("evt_1001"),
                eq("payment.succeeded"),
                eq("sha256=valid"),
                any(byte[].class)
        )).thenThrow(new PayloadTooLargeException("Webhook payload exceeds maximum allowed size"));

        mockMvc.perform(post("/api/webhooks/10/events")
                        .header("X-Event-Id", "evt_1001")
                        .header("X-Event-Type", "payment.succeeded")
                        .header("X-HookGuard-Signature", "sha256=valid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":2500}"))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.status").value(413));
    }

    @Test
    void receiveEventReturnsUnsupportedMediaTypeForNonJsonContentType() throws Exception {
        mockMvc.perform(post("/api/webhooks/10/events")
                        .header("X-Event-Id", "evt_1001")
                        .header("X-Event-Type", "payment.succeeded")
                        .header("X-HookGuard-Signature", "sha256=valid")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("{\"amount\":2500}"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.status").value(415))
                .andExpect(jsonPath("$.error").value("Unsupported Media Type"))
                .andExpect(jsonPath("$.message").isNotEmpty());

        verifyNoInteractions(eventService);
    }

    @Test
    void receiveEventReturnsBadRequestForZeroAndNegativeEndpointId() throws Exception {
        mockMvc.perform(post("/api/webhooks/0/events")
                        .header("X-Event-Id", "evt_1001")
                        .header("X-Event-Type", "payment.succeeded")
                        .header("X-HookGuard-Signature", "sha256=valid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":2500}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("endpointId: Endpoint ID must be positive"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        mockMvc.perform(post("/api/webhooks/-1/events")
                        .header("X-Event-Id", "evt_1001")
                        .header("X-Event-Type", "payment.succeeded")
                        .header("X-HookGuard-Signature", "sha256=valid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":2500}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("endpointId: Endpoint ID must be positive"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        verifyNoInteractions(eventService);
    }
}
