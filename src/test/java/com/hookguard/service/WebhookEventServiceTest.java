package com.hookguard.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hookguard.dto.WebhookEventAcceptedResponse;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.entity.WebhookEvent;
import com.hookguard.entity.WebhookEventStatus;
import com.hookguard.exception.DuplicateWebhookEventException;
import com.hookguard.exception.EndpointInactiveException;
import com.hookguard.exception.EndpointNotFoundException;
import com.hookguard.exception.InvalidWebhookRequestException;
import com.hookguard.exception.InvalidWebhookSignatureException;
import com.hookguard.exception.PayloadTooLargeException;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WebhookEventServiceTest {

    private static final String ENDPOINT_SECRET = "whsec_0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @Mock
    private WebhookEndpointJpaRepository endpointRepository;

    @Mock
    private WebhookEventJpaRepository eventRepository;

    private WebhookSignatureService signatureService;
    private WebhookEventService eventService;

    @BeforeEach
    void setUp() {
        signatureService = new WebhookSignatureService();
        eventService = new WebhookEventService(
                endpointRepository,
                eventRepository,
                signatureService,
                new ObjectMapper()
        );
    }

    @Test
    void receiveEventVerifiesSignaturePreservesExactRawPayloadAndSetsDefaults() {
        WebhookEndpoint endpoint = activeEndpoint(1L, ENDPOINT_SECRET);
        String rawJson = "{  \"amount\" : 2500,  \"currency\": \"INR\" }";
        byte[] rawBytes = rawJson.getBytes(StandardCharsets.UTF_8);
        String signature = signatureService.computeSignatureHeader(rawBytes, ENDPOINT_SECRET);

        when(endpointRepository.findById(1L)).thenReturn(Optional.of(endpoint));
        when(eventRepository.findByEndpoint_IdAndEventId(1L, "evt_1001")).thenReturn(Optional.empty());
        when(eventRepository.save(any(WebhookEvent.class))).thenAnswer(invocation -> {
            WebhookEvent event = invocation.getArgument(0);
            ReflectionTestUtils.setField(event, "id", 42L);
            return event;
        });

        WebhookEventAcceptedResponse response = eventService.receiveEvent(
                1L,
                "  evt_1001  ",
                "  payment.succeeded  ",
                signature,
                rawBytes
        );

        ArgumentCaptor<WebhookEvent> captor = ArgumentCaptor.forClass(WebhookEvent.class);
        verify(eventRepository).save(captor.capture());

        WebhookEvent savedEntity = captor.getValue();
        assertThat(savedEntity.getEventId()).isEqualTo("evt_1001");
        assertThat(savedEntity.getEventType()).isEqualTo("payment.succeeded");
        assertThat(savedEntity.getPayload()).isEqualTo(rawJson);
        assertThat(savedEntity.getStatus()).isEqualTo(WebhookEventStatus.PENDING);
        assertThat(savedEntity.getAttemptCount()).isZero();
        assertThat(savedEntity.getMaxAttempts()).isEqualTo(WebhookEventService.DEFAULT_MAX_ATTEMPTS);
        assertThat(savedEntity.getNextRetryAt()).isNull();
        assertThat(savedEntity.getReceivedAt()).isNotNull();
        assertThat(savedEntity.getEndpoint()).isSameAs(endpoint);

        assertThat(response.id()).isEqualTo(42L);
        assertThat(response.eventId()).isEqualTo("evt_1001");
        assertThat(response.eventType()).isEqualTo("payment.succeeded");
        assertThat(response.endpointId()).isEqualTo(1L);
        assertThat(response.status()).isEqualTo(WebhookEventStatus.PENDING);
        assertThat(response.receivedAt()).isEqualTo(savedEntity.getReceivedAt());
        assertThat(response.duplicate()).isFalse();
    }

    @Test
    void receiveEventRejectsMissingMalformedAndIncorrectSignaturesBeforeDuplicateOrJsonCheck() {
        WebhookEndpoint endpoint = activeEndpoint(1L, ENDPOINT_SECRET);
        byte[] rawBytes = "{invalid-json".getBytes(StandardCharsets.UTF_8);

        when(endpointRepository.findById(1L)).thenReturn(Optional.of(endpoint));

        assertThatThrownBy(() -> eventService.receiveEvent(1L, "evt_1001", "payment.succeeded", null, rawBytes))
                .isInstanceOf(InvalidWebhookSignatureException.class);
        assertThatThrownBy(() -> eventService.receiveEvent(1L, "evt_1001", "payment.succeeded", "badformat", rawBytes))
                .isInstanceOf(InvalidWebhookSignatureException.class);
        assertThatThrownBy(() -> eventService.receiveEvent(
                1L,
                "evt_1001",
                "payment.succeeded",
                "sha256=" + "0".repeat(64),
                rawBytes
        )).isInstanceOf(InvalidWebhookSignatureException.class);

        verifyNoInteractions(eventRepository);
    }

    @Test
    void receiveEventRejectsModifiedBodyAndDifferentEndpointSecret() {
        WebhookEndpoint endpoint = activeEndpoint(1L, ENDPOINT_SECRET);
        byte[] originalBytes = "{\"amount\":2500}".getBytes(StandardCharsets.UTF_8);
        byte[] modifiedBytes = "{\"amount\": 2500}".getBytes(StandardCharsets.UTF_8);
        String originalSignature = signatureService.computeSignatureHeader(originalBytes, ENDPOINT_SECRET);
        String wrongSecretSignature = signatureService.computeSignatureHeader(originalBytes, "whsec_other_secret");

        when(endpointRepository.findById(1L)).thenReturn(Optional.of(endpoint));

        assertThatThrownBy(() -> eventService.receiveEvent(
                1L,
                "evt_1001",
                "payment.succeeded",
                originalSignature,
                modifiedBytes
        )).isInstanceOf(InvalidWebhookSignatureException.class);

        assertThatThrownBy(() -> eventService.receiveEvent(
                1L,
                "evt_1001",
                "payment.succeeded",
                wrongSecretSignature,
                originalBytes
        )).isInstanceOf(InvalidWebhookSignatureException.class);

        verifyNoInteractions(eventRepository);
    }

    @Test
    void receiveEventReturnsExistingEventForIdenticalDuplicateWithValidSignature() {
        WebhookEndpoint endpoint = activeEndpoint(1L, ENDPOINT_SECRET);
        String rawJson = "{\"amount\":2500}";
        byte[] rawBytes = rawJson.getBytes(StandardCharsets.UTF_8);
        String signature = signatureService.computeSignatureHeader(rawBytes, ENDPOINT_SECRET);
        Instant earlier = Instant.parse("2026-12-02T17:00:00Z");

        WebhookEvent existing = new WebhookEvent(
                "evt_1001",
                "payment.succeeded",
                rawJson,
                5,
                null,
                earlier,
                endpoint
        );
        ReflectionTestUtils.setField(existing, "id", 7L);

        when(endpointRepository.findById(1L)).thenReturn(Optional.of(endpoint));
        when(eventRepository.findByEndpoint_IdAndEventId(1L, "evt_1001")).thenReturn(Optional.of(existing));

        WebhookEventAcceptedResponse response = eventService.receiveEvent(
                1L,
                "evt_1001",
                "payment.succeeded",
                signature,
                rawBytes
        );

        verify(eventRepository, never()).save(any());
        assertThat(response.id()).isEqualTo(7L);
        assertThat(response.receivedAt()).isEqualTo(earlier);
        assertThat(response.duplicate()).isTrue();
    }

    @Test
    void receiveEventRejectsIdenticalDuplicateWhenSignatureIsInvalid() {
        WebhookEndpoint endpoint = activeEndpoint(1L, ENDPOINT_SECRET);
        byte[] rawBytes = "{\"amount\":2500}".getBytes(StandardCharsets.UTF_8);

        when(endpointRepository.findById(1L)).thenReturn(Optional.of(endpoint));

        assertThatThrownBy(() -> eventService.receiveEvent(
                1L,
                "evt_1001",
                "payment.succeeded",
                "sha256=" + "a".repeat(64),
                rawBytes
        )).isInstanceOf(InvalidWebhookSignatureException.class);

        verifyNoInteractions(eventRepository);
    }

    @Test
    void receiveEventThrowsConflictWhenDuplicateHasDifferentPayloadOrType() {
        WebhookEndpoint endpoint = activeEndpoint(1L, ENDPOINT_SECRET);
        WebhookEvent existing = new WebhookEvent(
                "evt_1001",
                "payment.succeeded",
                "{\"amount\":2500}",
                5,
                null,
                Instant.now(),
                endpoint
        );

        byte[] newPayload = "{\"amount\":9999}".getBytes(StandardCharsets.UTF_8);
        String sigForNewPayload = signatureService.computeSignatureHeader(newPayload, ENDPOINT_SECRET);
        byte[] samePayload = "{\"amount\":2500}".getBytes(StandardCharsets.UTF_8);
        String sigForSamePayload = signatureService.computeSignatureHeader(samePayload, ENDPOINT_SECRET);

        when(endpointRepository.findById(1L)).thenReturn(Optional.of(endpoint));
        when(eventRepository.findByEndpoint_IdAndEventId(1L, "evt_1001")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> eventService.receiveEvent(
                1L,
                "evt_1001",
                "payment.succeeded",
                sigForNewPayload,
                newPayload
        )).isInstanceOf(DuplicateWebhookEventException.class);

        assertThatThrownBy(() -> eventService.receiveEvent(
                1L,
                "evt_1001",
                "payment.failed",
                sigForSamePayload,
                samePayload
        )).isInstanceOf(DuplicateWebhookEventException.class);

        verify(eventRepository, never()).save(any());
    }

    @Test
    void receiveEventHandlesConcurrentIdenticalInsertSafely() {
        WebhookEndpoint endpoint = activeEndpoint(1L, ENDPOINT_SECRET);
        String rawJson = "{\"amount\":2500}";
        byte[] rawBytes = rawJson.getBytes(StandardCharsets.UTF_8);
        String signature = signatureService.computeSignatureHeader(rawBytes, ENDPOINT_SECRET);
        Instant earlier = Instant.parse("2026-12-02T17:30:00Z");

        WebhookEvent concurrentExisting = new WebhookEvent(
                "evt_1001",
                "payment.succeeded",
                rawJson,
                5,
                null,
                earlier,
                endpoint
        );
        ReflectionTestUtils.setField(concurrentExisting, "id", 15L);

        when(endpointRepository.findById(1L)).thenReturn(Optional.of(endpoint));
        when(eventRepository.findByEndpoint_IdAndEventId(1L, "evt_1001"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(concurrentExisting));
        when(eventRepository.save(any(WebhookEvent.class)))
                .thenThrow(new DataIntegrityViolationException("unique constraint"));

        WebhookEventAcceptedResponse response = eventService.receiveEvent(
                1L,
                "evt_1001",
                "payment.succeeded",
                signature,
                rawBytes
        );

        assertThat(response.id()).isEqualTo(15L);
        assertThat(response.duplicate()).isTrue();
    }

    @Test
    void receiveEventHandlesConcurrentConflictingInsertSafely() {
        WebhookEndpoint endpoint = activeEndpoint(1L, ENDPOINT_SECRET);
        byte[] incomingBytes = "{\"amount\":5000}".getBytes(StandardCharsets.UTF_8);
        String signature = signatureService.computeSignatureHeader(incomingBytes, ENDPOINT_SECRET);

        WebhookEvent concurrentExisting = new WebhookEvent(
                "evt_1001",
                "payment.succeeded",
                "{\"amount\":2500}",
                5,
                null,
                Instant.now(),
                endpoint
        );

        when(endpointRepository.findById(1L)).thenReturn(Optional.of(endpoint));
        when(eventRepository.findByEndpoint_IdAndEventId(1L, "evt_1001"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(concurrentExisting));
        when(eventRepository.save(any(WebhookEvent.class)))
                .thenThrow(new DataIntegrityViolationException("unique constraint"));

        assertThatThrownBy(() -> eventService.receiveEvent(
                1L,
                "evt_1001",
                "payment.succeeded",
                signature,
                incomingBytes
        )).isInstanceOf(DuplicateWebhookEventException.class);
    }

    @Test
    void receiveEventRethrowsOriginalDataIntegrityViolationWhenNoMatchingDuplicateExists() {
        WebhookEndpoint endpoint = activeEndpoint(1L, ENDPOINT_SECRET);
        byte[] incomingBytes = "{\"amount\":5000}".getBytes(StandardCharsets.UTF_8);
        String signature = signatureService.computeSignatureHeader(incomingBytes, ENDPOINT_SECRET);
        DataIntegrityViolationException dbError = new DataIntegrityViolationException("not-null or fk failure");

        when(endpointRepository.findById(1L)).thenReturn(Optional.of(endpoint));
        when(eventRepository.findByEndpoint_IdAndEventId(1L, "evt_1001"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.empty());
        when(eventRepository.save(any(WebhookEvent.class))).thenThrow(dbError);

        assertThatThrownBy(() -> eventService.receiveEvent(
                1L,
                "evt_1001",
                "payment.succeeded",
                signature,
                incomingBytes
        )).isSameAs(dbError);
    }

    @Test
    void receiveEventThrowsNotFoundWhenEndpointDoesNotExist() {
        when(endpointRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> eventService.receiveEvent(
                99L,
                "evt_1001",
                "payment.succeeded",
                "sha256=" + "a".repeat(64),
                "{\"amount\":2500}".getBytes(StandardCharsets.UTF_8)
        )).isInstanceOf(EndpointNotFoundException.class);

        verifyNoInteractions(eventRepository);
    }

    @Test
    void receiveEventThrowsInactiveWhenEndpointIsDisabled() {
        WebhookEndpoint inactiveEndpoint = new WebhookEndpoint(
                "Legacy",
                "https://example.com/legacy",
                false,
                ENDPOINT_SECRET
        );
        ReflectionTestUtils.setField(inactiveEndpoint, "id", 3L);

        when(endpointRepository.findById(3L)).thenReturn(Optional.of(inactiveEndpoint));

        assertThatThrownBy(() -> eventService.receiveEvent(
                3L,
                "evt_1001",
                "payment.succeeded",
                "sha256=" + "a".repeat(64),
                "{\"amount\":2500}".getBytes(StandardCharsets.UTF_8)
        )).isInstanceOf(EndpointInactiveException.class);

        verifyNoInteractions(eventRepository);
    }

    @Test
    void receiveEventRejectsBlankAndOverlongHeadersBeforeEndpointLookup() {
        byte[] validBytes = "{\"amount\":2500}".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> eventService.receiveEvent(1L, "   ", "payment.succeeded", "sha256=" + "a".repeat(64), validBytes))
                .isInstanceOf(InvalidWebhookRequestException.class);

        assertThatThrownBy(() -> eventService.receiveEvent(1L, "evt_1001", "   ", "sha256=" + "a".repeat(64), validBytes))
                .isInstanceOf(InvalidWebhookRequestException.class);

        assertThatThrownBy(() -> eventService.receiveEvent(
                1L,
                "e".repeat(WebhookEventService.MAX_HEADER_LENGTH + 1),
                "payment.succeeded",
                "sha256=" + "a".repeat(64),
                validBytes
        )).isInstanceOf(InvalidWebhookRequestException.class);

        assertThatThrownBy(() -> eventService.receiveEvent(
                1L,
                "evt_1001",
                "t".repeat(WebhookEventService.MAX_HEADER_LENGTH + 1),
                "sha256=" + "a".repeat(64),
                validBytes
        )).isInstanceOf(InvalidWebhookRequestException.class);

        verifyNoInteractions(endpointRepository, eventRepository);
    }

    @Test
    void receiveEventAllowsTrimmedHeadersAtExactMaxLength() {
        WebhookEndpoint endpoint = activeEndpoint(1L, ENDPOINT_SECRET);
        String maxEventId = "e".repeat(WebhookEventService.MAX_HEADER_LENGTH);
        String maxEventType = "t".repeat(WebhookEventService.MAX_HEADER_LENGTH);
        byte[] validBytes = "{\"amount\":2500}".getBytes(StandardCharsets.UTF_8);
        String signature = signatureService.computeSignatureHeader(validBytes, ENDPOINT_SECRET);

        when(endpointRepository.findById(1L)).thenReturn(Optional.of(endpoint));
        when(eventRepository.findByEndpoint_IdAndEventId(1L, maxEventId)).thenReturn(Optional.empty());
        when(eventRepository.save(any(WebhookEvent.class))).thenAnswer(invocation -> {
            WebhookEvent event = invocation.getArgument(0);
            ReflectionTestUtils.setField(event, "id", 55L);
            return event;
        });

        WebhookEventAcceptedResponse response = eventService.receiveEvent(
                1L,
                "  " + maxEventId + "  ",
                "  " + maxEventType + "  ",
                signature,
                validBytes
        );

        assertThat(response.eventId()).isEqualTo(maxEventId);
        assertThat(response.eventType()).isEqualTo(maxEventType);
    }

    @Test
    void receiveEventRejectsEmptyBodyBeforeEndpointLookupAndMalformedJsonAfterSignature() {
        assertThatThrownBy(() -> eventService.receiveEvent(1L, "evt_1001", "payment.succeeded", null, null))
                .isInstanceOf(InvalidWebhookRequestException.class);
        assertThatThrownBy(() -> eventService.receiveEvent(1L, "evt_1001", "payment.succeeded", null, new byte[0]))
                .isInstanceOf(InvalidWebhookRequestException.class);
        verifyNoInteractions(endpointRepository, eventRepository);

        WebhookEndpoint endpoint = activeEndpoint(1L, ENDPOINT_SECRET);
        when(endpointRepository.findById(1L)).thenReturn(Optional.of(endpoint));

        byte[] whitespaceBytes = "   ".getBytes(StandardCharsets.UTF_8);
        String whitespaceSig = signatureService.computeSignatureHeader(whitespaceBytes, ENDPOINT_SECRET);
        assertThatThrownBy(() -> eventService.receiveEvent(1L, "evt_1001", "payment.succeeded", whitespaceSig, whitespaceBytes))
                .isInstanceOf(InvalidWebhookRequestException.class);

        byte[] badJson = "{invalid".getBytes(StandardCharsets.UTF_8);
        String badJsonSig = signatureService.computeSignatureHeader(badJson, ENDPOINT_SECRET);
        assertThatThrownBy(() -> eventService.receiveEvent(1L, "evt_1001", "payment.succeeded", badJsonSig, badJson))
                .isInstanceOf(InvalidWebhookRequestException.class);

        byte[] trailingJson = "{\"amount\":2500} extra".getBytes(StandardCharsets.UTF_8);
        String trailingSig = signatureService.computeSignatureHeader(trailingJson, ENDPOINT_SECRET);
        assertThatThrownBy(() -> eventService.receiveEvent(1L, "evt_1001", "payment.succeeded", trailingSig, trailingJson))
                .isInstanceOf(InvalidWebhookRequestException.class);

        byte[] stringJson = "\"just-a-string\"".getBytes(StandardCharsets.UTF_8);
        String stringSig = signatureService.computeSignatureHeader(stringJson, ENDPOINT_SECRET);
        assertThatThrownBy(() -> eventService.receiveEvent(1L, "evt_1001", "payment.succeeded", stringSig, stringJson))
                .isInstanceOf(InvalidWebhookRequestException.class);
    }

    @Test
    void receiveEventRejectsOversizedPayloadBeforeEndpointLookupOrHmac() {
        byte[] oversized = new byte[WebhookEventService.MAX_PAYLOAD_BYTES + 1];

        assertThatThrownBy(() -> eventService.receiveEvent(
                1L,
                "evt_1001",
                "payment.succeeded",
                "sha256=" + "a".repeat(64),
                oversized
        )).isInstanceOf(PayloadTooLargeException.class);

        verifyNoInteractions(endpointRepository, eventRepository);
    }

    @Test
    void receiveEventRejectsControlCharactersInEventIdAndEventTypeWithoutSilentlyStrippingThem() {
        byte[] validBytes = "{\"amount\":2500}".getBytes(StandardCharsets.UTF_8);

        String[] badValues = {
                "evt_1\nevil",
                "evt_1\revil",
                "evt_1\tevil",
                "\tevt_1",
                "evt_1\n",
                "evt_\u00001",
                "evt_\u007f1"
        };

        for (String badEventId : badValues) {
            assertThatThrownBy(() -> eventService.receiveEvent(
                    1L,
                    badEventId,
                    "payment.succeeded",
                    "sha256=" + "a".repeat(64),
                    validBytes
            )).isInstanceOf(InvalidWebhookRequestException.class)
                    .hasMessage("Header 'X-Event-Id' must not contain control characters");
        }

        for (String badEventType : badValues) {
            assertThatThrownBy(() -> eventService.receiveEvent(
                    1L,
                    "evt_1001",
                    badEventType,
                    "sha256=" + "a".repeat(64),
                    validBytes
            )).isInstanceOf(InvalidWebhookRequestException.class)
                    .hasMessage("Header 'X-Event-Type' must not contain control characters");
        }

        verifyNoInteractions(endpointRepository, eventRepository);
    }

    @Test
    void receiveEventRejectsMalformedUtf8AfterValidHmacAndFailsHmacFirstWhenSignatureInvalidOrMissing() {
        WebhookEndpoint endpoint = activeEndpoint(1L, ENDPOINT_SECRET);
        when(endpointRepository.findById(1L)).thenReturn(Optional.of(endpoint));

        byte[] malformedUtf8 = new byte[]{'{', '"', 'k', '"', ':', '"', (byte) 0xFF, (byte) 0xFE, '"', '}'};
        String validSig = signatureService.computeSignatureHeader(malformedUtf8, ENDPOINT_SECRET);

        // Missing or invalid HMAC over malformed bytes must fail with 401 before UTF-8 decoding
        assertThatThrownBy(() -> eventService.receiveEvent(1L, "evt_bad_utf8", "order.created", null, malformedUtf8))
                .isInstanceOf(InvalidWebhookSignatureException.class);
        assertThatThrownBy(() -> eventService.receiveEvent(
                1L,
                "evt_bad_utf8",
                "order.created",
                "sha256=" + "0".repeat(64),
                malformedUtf8
        )).isInstanceOf(InvalidWebhookSignatureException.class);

        // Valid HMAC over exact malformed bytes reaches strict UTF-8 decoding and fails with 400
        assertThatThrownBy(() -> eventService.receiveEvent(
                1L,
                "evt_bad_utf8",
                "order.created",
                validSig,
                malformedUtf8
        )).isInstanceOf(InvalidWebhookRequestException.class)
                .hasMessage("Webhook payload must be valid UTF-8");

        verifyNoInteractions(eventRepository);
    }

    @Test
    void receiveEventAcceptsValidMultiByteUtf8JsonPayload() {
        WebhookEndpoint endpoint = activeEndpoint(1L, ENDPOINT_SECRET);
        String utf8Json = "{\"city\":\"München\",\"note\":\"café\"}";
        byte[] utf8Bytes = utf8Json.getBytes(StandardCharsets.UTF_8);
        String signature = signatureService.computeSignatureHeader(utf8Bytes, ENDPOINT_SECRET);

        when(endpointRepository.findById(1L)).thenReturn(Optional.of(endpoint));
        when(eventRepository.findByEndpoint_IdAndEventId(1L, "evt_utf8")).thenReturn(Optional.empty());
        when(eventRepository.save(any(WebhookEvent.class))).thenAnswer(invocation -> {
            WebhookEvent event = invocation.getArgument(0);
            ReflectionTestUtils.setField(event, "id", 88L);
            return event;
        });

        WebhookEventAcceptedResponse response = eventService.receiveEvent(
                1L,
                "evt_utf8",
                "city.updated",
                signature,
                utf8Bytes
        );

        assertThat(response.id()).isEqualTo(88L);
        assertThat(response.duplicate()).isFalse();
    }

    private WebhookEndpoint activeEndpoint(Long id, String secret) {
        WebhookEndpoint endpoint = new WebhookEndpoint(
                "Order Service",
                "https://example.com/webhooks/orders",
                true,
                secret
        );
        ReflectionTestUtils.setField(endpoint, "id", id);
        return endpoint;
    }
}
