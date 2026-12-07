package com.hookguard.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hookguard.dto.WebhookEventAcceptedResponse;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.entity.WebhookEvent;
import com.hookguard.exception.DuplicateWebhookEventException;
import com.hookguard.exception.EndpointInactiveException;
import com.hookguard.exception.EndpointNotFoundException;
import com.hookguard.exception.InvalidWebhookRequestException;
import com.hookguard.exception.PayloadTooLargeException;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;

@Service
public class WebhookEventService {

    public static final int DEFAULT_MAX_ATTEMPTS = 4;
    public static final int MAX_PAYLOAD_BYTES = 1024 * 1024;
    public static final int MAX_HEADER_LENGTH = 100;

    private final WebhookEndpointJpaRepository endpointRepository;
    private final WebhookEventJpaRepository eventRepository;
    private final WebhookSignatureService signatureService;
    private final SecretEncryptionService secretEncryptionService;
    private final ObjectMapper objectMapper;
    private final int defaultMaxAttempts;

    public WebhookEventService(
            WebhookEndpointJpaRepository endpointRepository,
            WebhookEventJpaRepository eventRepository,
            WebhookSignatureService signatureService,
            ObjectMapper objectMapper
    ) {
        this(endpointRepository, eventRepository, signatureService, objectMapper, DEFAULT_MAX_ATTEMPTS);
    }

    public WebhookEventService(
            WebhookEndpointJpaRepository endpointRepository,
            WebhookEventJpaRepository eventRepository,
            WebhookSignatureService signatureService,
            ObjectMapper objectMapper,
            int defaultMaxAttempts
    ) {
        this(
                endpointRepository,
                eventRepository,
                signatureService,
                SecretEncryptionService.createLegacyPlaintextFallbackForUnitTests(),
                objectMapper,
                defaultMaxAttempts
        );
    }

    @Autowired
    public WebhookEventService(
            WebhookEndpointJpaRepository endpointRepository,
            WebhookEventJpaRepository eventRepository,
            WebhookSignatureService signatureService,
            SecretEncryptionService secretEncryptionService,
            ObjectMapper objectMapper,
            @Value("${hookguard.retry.max-automatic-attempts:4}") int defaultMaxAttempts
    ) {
        this.endpointRepository = endpointRepository;
        this.eventRepository = eventRepository;
        this.signatureService = signatureService;
        this.secretEncryptionService = secretEncryptionService;
        this.objectMapper = objectMapper;
        this.defaultMaxAttempts = defaultMaxAttempts;
    }

    @Transactional
    public WebhookEventAcceptedResponse receiveEvent(
            Long endpointId,
            String eventId,
            String eventType,
            String signatureHeader,
            byte[] rawPayload
    ) {
        String trimmedEventId = validateHeader(eventId, "X-Event-Id");
        String trimmedEventType = validateHeader(eventType, "X-Event-Type");
        validateRawPayloadPresenceAndSize(rawPayload);

        WebhookEndpoint endpoint = endpointRepository.findById(endpointId)
                .orElseThrow(() -> new EndpointNotFoundException(endpointId));

        if (!endpoint.isActive()) {
            throw new EndpointInactiveException(endpointId);
        }

        Long organizationId = endpoint.getOrganization() != null ? endpoint.getOrganization().getId() : null;
        String plaintextSecret = secretEncryptionService.decrypt(endpoint.getSigningSecret(), organizationId);
        signatureService.verifySignature(rawPayload, plaintextSecret, signatureHeader, trimmedEventId, trimmedEventType);

        String payloadText = validateAndDecodeJsonPayload(rawPayload);

        Optional<WebhookEvent> existing = eventRepository.findByEndpoint_IdAndEventId(endpointId, trimmedEventId);
        if (existing.isPresent()) {
            return handleExistingEvent(existing.get(), endpointId, trimmedEventType, payloadText);
        }

        WebhookEvent newEvent = new WebhookEvent(
                trimmedEventId,
                trimmedEventType,
                payloadText,
                defaultMaxAttempts,
                null,
                Instant.now(),
                endpoint
        );

        try {
            WebhookEvent saved = eventRepository.save(newEvent);
            return toResponse(saved, endpoint.getId(), false);
        } catch (DataIntegrityViolationException ex) {
            return eventRepository.findByEndpoint_IdAndEventId(endpointId, trimmedEventId)
                    .map(concurrentExisting -> handleExistingEvent(
                            concurrentExisting,
                            endpointId,
                            trimmedEventType,
                            payloadText
                    ))
                    .orElseThrow(() -> ex);
        }
    }

    private WebhookEventAcceptedResponse handleExistingEvent(
            WebhookEvent existing,
            Long endpointId,
            String eventType,
            String payloadText
    ) {
        boolean sameEventType = existing.getEventType().equals(eventType);
        boolean samePayload = existing.getPayload().equals(payloadText);

        if (sameEventType && samePayload) {
            return toResponse(existing, endpointId, true);
        }

        throw new DuplicateWebhookEventException(
                "Event ID '" + existing.getEventId()
                        + "' already exists for endpoint " + endpointId
                        + " with a different event type or payload"
        );
    }

    private String validateHeader(String value, String headerName) {
        if (value == null) {
            throw new InvalidWebhookRequestException("Header '" + headerName + "' must not be blank");
        }
        if (containsControlCharacters(value)) {
            throw new InvalidWebhookRequestException("Header '" + headerName + "' must not contain control characters");
        }
        if (value.isBlank()) {
            throw new InvalidWebhookRequestException("Header '" + headerName + "' must not be blank");
        }
        String trimmed = value.trim();
        if (trimmed.length() > MAX_HEADER_LENGTH) {
            throw new InvalidWebhookRequestException(
                    "Header '" + headerName + "' must not exceed " + MAX_HEADER_LENGTH + " characters"
            );
        }
        return trimmed;
    }

    private boolean containsControlCharacters(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private void validateRawPayloadPresenceAndSize(byte[] rawPayload) {
        if (rawPayload == null || rawPayload.length == 0) {
            throw new InvalidWebhookRequestException("Request body must not be empty");
        }
        if (rawPayload.length > MAX_PAYLOAD_BYTES) {
            throw new PayloadTooLargeException(
                    "Webhook payload exceeds maximum allowed size of " + MAX_PAYLOAD_BYTES + " bytes"
            );
        }
    }

    private String validateAndDecodeJsonPayload(byte[] rawPayload) {
        String payloadText = decodeStrictUtf8(rawPayload);
        if (payloadText.isBlank()) {
            throw new InvalidWebhookRequestException("Request body must not be blank");
        }

        try {
            JsonNode jsonNode = objectMapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(payloadText);
            if (jsonNode == null || !jsonNode.isObject()) {
                throw new InvalidWebhookRequestException("Webhook payload must be a valid JSON object");
            }
        } catch (IOException ex) {
            throw new InvalidWebhookRequestException("Webhook payload must be valid JSON");
        }

        return payloadText;
    }

    private String decodeStrictUtf8(byte[] rawPayload) {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(rawPayload)).toString();
        } catch (CharacterCodingException ex) {
            throw new InvalidWebhookRequestException("Webhook payload must be valid UTF-8");
        }
    }

    private WebhookEventAcceptedResponse toResponse(WebhookEvent event, Long endpointId, boolean duplicate) {
        return new WebhookEventAcceptedResponse(
                event.getId(),
                event.getEventId(),
                event.getEventType(),
                endpointId,
                event.getStatus(),
                event.getReceivedAt(),
                duplicate
        );
    }
}
