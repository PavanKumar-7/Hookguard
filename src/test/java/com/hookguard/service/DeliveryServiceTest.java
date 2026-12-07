package com.hookguard.service;

import com.hookguard.dto.DeliveryAttemptResult;
import com.hookguard.entity.DeliveryAttempt;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.entity.WebhookEvent;
import com.hookguard.entity.WebhookEventStatus;
import com.hookguard.exception.DeliveryNotEligibleException;
import com.hookguard.exception.EndpointInactiveException;
import com.hookguard.exception.InvalidDestinationUrlException;
import com.hookguard.exception.WebhookEventNotFoundException;
import com.hookguard.repository.DeliveryAttemptJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
import com.hookguard.security.DestinationUrlValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import javax.net.ssl.SSLHandshakeException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@ExtendWith(MockitoExtension.class)
class DeliveryServiceTest {

    private static final String SECRET = "whsec_0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String TARGET_URL = "http://127.0.0.1:18080/webhooks/orders";

    @Mock
    private WebhookEventJpaRepository eventRepository;

    @Mock
    private DeliveryAttemptJpaRepository attemptRepository;

    private WebhookSignatureService signatureService;
    private DestinationUrlValidator urlValidator;
    private RetryPolicy retryPolicy;
    private MockRestServiceServer mockServer;
    private DeliveryService deliveryService;

    @BeforeEach
    void setUp() {
        signatureService = new WebhookSignatureService();
        urlValidator = new DestinationUrlValidator(true);
        retryPolicy = new RetryPolicy(10, 3600);

        RestClient.Builder builder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(builder).build();
        RestClient restClient = builder.build();

        TransactionTemplate txTemplate = new TransactionTemplate(new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
            }

            @Override
            public void rollback(TransactionStatus status) {
            }
        });

        deliveryService = new DeliveryService(
                eventRepository,
                attemptRepository,
                signatureService,
                urlValidator,
                retryPolicy,
                restClient,
                txTemplate
        );
    }

    @Test
    void deliverEventMarksDeliveredOnHttp200AndSendsExactSignedPayload() {
        String rawPayload = "{ \"orderId\": \"ord_1\",  \"amount\": 500 }";
        WebhookEvent event = createEvent(10L, rawPayload, WebhookEventStatus.PENDING, 0, 5, true, TARGET_URL);
        String expectedSignature = signatureService.computeSignatureHeader(
                rawPayload.getBytes(StandardCharsets.UTF_8),
                SECRET
        );

        stubEventLoadAndSave(event);
        stubAttemptSave(100L);

        mockServer.expect(requestTo(TARGET_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Content-Type", MediaType.APPLICATION_JSON_VALUE))
                .andExpect(header("X-Event-Id", "evt_10"))
                .andExpect(header("X-Event-Type", "order.created"))
                .andExpect(header("X-HookGuard-Signature", expectedSignature))
                .andExpect(content().bytes(rawPayload.getBytes(StandardCharsets.UTF_8)))
                .andRespond(withSuccess("{\"received\":true}", MediaType.APPLICATION_JSON));

        DeliveryAttemptResult result = deliveryService.deliverEvent(10L);
        mockServer.verify();

        assertThat(result.attemptId()).isEqualTo(100L);
        assertThat(result.attemptNumber()).isEqualTo(1);
        assertThat(result.httpStatus()).isEqualTo(200);
        assertThat(result.success()).isTrue();
        assertThat(result.eventStatus()).isEqualTo(WebhookEventStatus.DELIVERED);
        assertThat(result.responseBodySummary()).isEqualTo("{\"received\":true}");
        assertThat(result.errorMessage()).isNull();

        assertThat(event.getAttemptCount()).isEqualTo(1);
        assertThat(event.getStatus()).isEqualTo(WebhookEventStatus.DELIVERED);
        assertThat(event.getNextRetryAt()).isNull();
    }

    @Test
    void deliverEventMarksDeliveredOnHttp201AndHttp204() {
        WebhookEvent event201 = createEvent(11L, "{\"ok\":1}", WebhookEventStatus.PENDING, 0, 5, true, TARGET_URL);
        stubEventLoadAndSave(event201);
        stubAttemptSave(101L);
        mockServer.expect(requestTo(TARGET_URL))
                .andRespond(withStatus(HttpStatus.CREATED).body("Created").contentType(MediaType.TEXT_PLAIN));

        DeliveryAttemptResult result201 = deliveryService.deliverEvent(11L);
        assertThat(result201.httpStatus()).isEqualTo(201);
        assertThat(result201.success()).isTrue();
        assertThat(result201.eventStatus()).isEqualTo(WebhookEventStatus.DELIVERED);

        mockServer.reset();

        WebhookEvent event204 = createEvent(12L, "{\"ok\":2}", WebhookEventStatus.PENDING, 0, 5, true, TARGET_URL);
        stubEventLoadAndSave(event204);
        stubAttemptSave(102L);
        mockServer.expect(requestTo(TARGET_URL))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));

        DeliveryAttemptResult result204 = deliveryService.deliverEvent(12L);
        assertThat(result204.httpStatus()).isEqualTo(204);
        assertThat(result204.success()).isTrue();
        assertThat(result204.eventStatus()).isEqualTo(WebhookEventStatus.DELIVERED);
        assertThat(result204.responseBodySummary()).isNull();
    }

    @Test
    void deliverEventMarksRetryingOnHttp500AndTruncatesLongResponseBodyTo1000Chars() {
        WebhookEvent event = createEvent(13L, "{\"ok\":1}", WebhookEventStatus.PENDING, 0, 5, true, TARGET_URL);
        String oversizedResponse = "X".repeat(2500);

        stubEventLoadAndSave(event);
        stubAttemptSave(103L);
        mockServer.expect(requestTo(TARGET_URL))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
                        .body(oversizedResponse)
                        .contentType(MediaType.TEXT_PLAIN));

        DeliveryAttemptResult result = deliveryService.deliverEvent(13L);
        mockServer.verify();

        assertThat(result.attemptNumber()).isEqualTo(1);
        assertThat(result.httpStatus()).isEqualTo(500);
        assertThat(result.success()).isFalse();
        assertThat(result.eventStatus()).isEqualTo(WebhookEventStatus.RETRYING);
        assertThat(result.nextRetryAt()).isEqualTo(result.attemptedAt().plusSeconds(10));
        assertThat(result.responseBodySummary()).hasSize(1000);
        assertThat(result.errorMessage()).isEqualTo("Destination returned HTTP 500");

        assertThat(event.getAttemptCount()).isEqualTo(1);
        assertThat(event.getStatus()).isEqualTo(WebhookEventStatus.RETRYING);
        assertThat(event.getNextRetryAt()).isEqualTo(result.attemptedAt().plusSeconds(10));
        assertThat(event.getProcessingStartedAt()).isNull();
    }

    @Test
    void deliverEventMarksDeadLetterOnFinalAttemptFailure() {
        WebhookEvent event = createEvent(14L, "{\"ok\":1}", WebhookEventStatus.RETRYING, 4, 5, true, TARGET_URL);

        stubEventLoadAndSave(event);
        stubAttemptSave(104L);
        mockServer.expect(requestTo(TARGET_URL))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("Down"));

        DeliveryAttemptResult result = deliveryService.deliverEvent(14L);

        assertThat(result.attemptNumber()).isEqualTo(5);
        assertThat(result.httpStatus()).isEqualTo(500);
        assertThat(result.success()).isFalse();
        assertThat(result.eventStatus()).isEqualTo(WebhookEventStatus.DEAD_LETTER);
        assertThat(event.getAttemptCount()).isEqualTo(5);
        assertThat(event.getStatus()).isEqualTo(WebhookEventStatus.DEAD_LETTER);
        assertThat(event.getNextRetryAt()).isNull();
    }

    @Test
    void deliverEventHandlesNetworkFailureWithNullHttpStatusAndSanitizedError() {
        WebhookEvent event = createEvent(15L, "{\"ok\":1}", WebhookEventStatus.PENDING, 0, 5, true, TARGET_URL);
        String longInternalError = "I/O error on POST to 10.20.30.40:8443: " + "E".repeat(900);

        stubEventLoadAndSave(event);
        stubAttemptSave(105L);
        mockServer.expect(requestTo(TARGET_URL))
                .andRespond(request -> {
                    throw new ResourceAccessException(longInternalError, new IOException(longInternalError));
                });

        DeliveryAttemptResult result = deliveryService.deliverEvent(15L);

        ArgumentCaptor<DeliveryAttempt> attemptCaptor = ArgumentCaptor.forClass(DeliveryAttempt.class);
        verify(attemptRepository).save(attemptCaptor.capture());

        DeliveryAttempt savedAttempt = attemptCaptor.getValue();
        assertThat(savedAttempt.getHttpStatus()).isNull();
        assertThat(savedAttempt.isSuccess()).isFalse();
        assertThat(savedAttempt.getResponseBodySummary()).isNull();
        assertThat(savedAttempt.getErrorMessage()).isEqualTo(DeliveryService.ERROR_NETWORK_GENERIC);
        assertThat(savedAttempt.getErrorMessage()).doesNotContain("10.20.30.40", "EEE", "IOException");
        assertThat(savedAttempt.getErrorMessage()).hasSizeLessThanOrEqualTo(DeliveryService.MAX_ERROR_MESSAGE_CHARS);
        assertThat(savedAttempt.getAttemptNumber()).isEqualTo(1);

        assertThat(result.httpStatus()).isNull();
        assertThat(result.errorMessage()).isEqualTo(DeliveryService.ERROR_NETWORK_GENERIC);
        assertThat(result.eventStatus()).isEqualTo(WebhookEventStatus.RETRYING);
        assertThat(event.getAttemptCount()).isEqualTo(1);
    }

    @Test
    void deliverEventRejectsMissingIneligibleInactiveAndUnsafeTargetEvents() {
        when(eventRepository.findWithEndpointById(999L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> deliveryService.deliverEvent(999L))
                .isInstanceOf(WebhookEventNotFoundException.class);

        WebhookEvent delivered = createEvent(20L, "{}", WebhookEventStatus.DELIVERED, 1, 5, true, TARGET_URL);
        when(eventRepository.findWithEndpointById(20L)).thenReturn(Optional.of(delivered));
        assertThatThrownBy(() -> deliveryService.deliverEvent(20L))
                .isInstanceOf(DeliveryNotEligibleException.class);

        WebhookEvent deadLetter = createEvent(21L, "{}", WebhookEventStatus.DEAD_LETTER, 5, 5, true, TARGET_URL);
        when(eventRepository.findWithEndpointById(21L)).thenReturn(Optional.of(deadLetter));
        assertThatThrownBy(() -> deliveryService.deliverEvent(21L))
                .isInstanceOf(DeliveryNotEligibleException.class);

        WebhookEvent processing = createEvent(22L, "{}", WebhookEventStatus.PROCESSING, 0, 5, true, TARGET_URL);
        when(eventRepository.findWithEndpointById(22L)).thenReturn(Optional.of(processing));
        assertThatThrownBy(() -> deliveryService.deliverEvent(22L))
                .isInstanceOf(DeliveryNotEligibleException.class);

        WebhookEvent inactive = createEvent(23L, "{}", WebhookEventStatus.PENDING, 0, 5, false, TARGET_URL);
        when(eventRepository.findWithEndpointById(23L)).thenReturn(Optional.of(inactive));
        assertThatThrownBy(() -> deliveryService.deliverEvent(23L))
                .isInstanceOf(EndpointInactiveException.class);

        DestinationUrlValidator strictValidator = new DestinationUrlValidator(false);
        DeliveryService strictDeliveryService = new DeliveryService(
                eventRepository,
                attemptRepository,
                signatureService,
                strictValidator,
                retryPolicy,
                RestClient.builder().build(),
                new TransactionTemplate(new PlatformTransactionManager() {
                    @Override
                    public TransactionStatus getTransaction(TransactionDefinition definition) {
                        return new SimpleTransactionStatus();
                    }

                    @Override
                    public void commit(TransactionStatus status) {
                    }

                    @Override
                    public void rollback(TransactionStatus status) {
                    }
                })
        );
        WebhookEvent unsafeTarget = createEvent(24L, "{}", WebhookEventStatus.PENDING, 0, 5, true, "http://127.0.0.1:8080/admin");
        when(eventRepository.findWithEndpointById(24L)).thenReturn(Optional.of(unsafeTarget));
        assertThatThrownBy(() -> strictDeliveryService.deliverEvent(24L))
                .isInstanceOf(InvalidDestinationUrlException.class);

        verify(attemptRepository, never()).save(any());
    }

    @Test
    void deliverEventThrowsWhenAtomicClaimLosesConcurrentRace() {
        WebhookEvent event = createEvent(25L, "{\"ok\":1}", WebhookEventStatus.PENDING, 0, 5, true, TARGET_URL);
        when(eventRepository.findWithEndpointById(25L)).thenReturn(Optional.of(event));
        when(eventRepository.claimForProcessing(eq(25L), any(Instant.class))).thenReturn(0);

        assertThatThrownBy(() -> deliveryService.deliverEvent(25L))
                .isInstanceOf(DeliveryNotEligibleException.class);

        verify(attemptRepository, never()).save(any());
        mockServer.verify();
    }

    @Test
    void deliverEventTransitionsOutOfProcessingIfUnexpectedRuntimeExceptionOccursInHttpPhase() {
        WebhookEvent event = createEvent(26L, "{\"ok\":1}", WebhookEventStatus.PENDING, 0, 5, true, TARGET_URL);
        stubEventLoadAndSave(event);
        stubAttemptSave(106L);

        mockServer.expect(requestTo(TARGET_URL))
                .andRespond(request -> {
                    throw new IllegalStateException("Unexpected HTTP client failure at 10.0.0.1");
                });

        DeliveryAttemptResult result = deliveryService.deliverEvent(26L);

        assertThat(result.success()).isFalse();
        assertThat(result.httpStatus()).isNull();
        assertThat(result.eventStatus()).isEqualTo(WebhookEventStatus.RETRYING);
        assertThat(result.errorMessage()).isEqualTo(DeliveryService.ERROR_UNEXPECTED);
        assertThat(result.errorMessage()).doesNotContain("Unexpected HTTP client failure", "10.0.0.1", "IllegalStateException");
        assertThat(event.getStatus()).isEqualTo(WebhookEventStatus.RETRYING);
        assertThat(event.getProcessingStartedAt()).isNull();
    }

    @Test
    void deliverEventClassifiesTransportExceptionsByTypeWithoutLeakingInternalDetails() {
        record TransportCase(RuntimeException exception, String expectedMessage) {
        }

        TransportCase[] cases = {
                new TransportCase(
                        new ResourceAccessException("Connection refused: /10.0.0.5:8080",
                                new ConnectException("timed out wording inside ConnectException")),
                        DeliveryService.ERROR_CONNECTION_FAILED
                ),
                new TransportCase(
                        new ResourceAccessException("connect timed out: 172.16.0.4",
                                new HttpConnectTimeoutException("HTTP connect timed out")),
                        DeliveryService.ERROR_CONNECTION_TIMED_OUT
                ),
                new TransportCase(
                        new ResourceAccessException("request timed out",
                                new HttpTimeoutException("request timed out to internal.host")),
                        DeliveryService.ERROR_CONNECTION_TIMED_OUT
                ),
                new TransportCase(
                        new ResourceAccessException("read timed out",
                                new SocketTimeoutException("Read timed out")),
                        DeliveryService.ERROR_CONNECTION_TIMED_OUT
                ),
                new TransportCase(
                        new ResourceAccessException("secret.internal.local",
                                new UnknownHostException("Connection refused wording inside UnknownHostException")),
                        DeliveryService.ERROR_UNKNOWN_HOST
                ),
                new TransportCase(
                        new UnresolvedAddressException(),
                        DeliveryService.ERROR_UNKNOWN_HOST
                ),
                new TransportCase(
                        new ResourceAccessException("TLS failed",
                                new SSLHandshakeException("PKIX path building failed for internal.ca")),
                        DeliveryService.ERROR_SSL_FAILED
                ),
                new TransportCase(
                        new ResourceAccessException("I/O failure on 192.168.10.20",
                                new IOException("Broken pipe")),
                        DeliveryService.ERROR_NETWORK_GENERIC
                )
        };

        long nextId = 30L;
        for (TransportCase testCase : cases) {
            mockServer.reset();
            WebhookEvent event = createEvent(nextId, "{\"ok\":1}", WebhookEventStatus.PENDING, 0, 4, true, TARGET_URL);
            stubEventLoadAndSave(event);
            stubAttemptSave(200L + nextId);

            mockServer.expect(requestTo(TARGET_URL))
                    .andRespond(request -> {
                        throw testCase.exception();
                    });

            DeliveryAttemptResult result = deliveryService.deliverEvent(nextId);

            assertThat(result.success()).isFalse();
            assertThat(result.httpStatus()).isNull();
            assertThat(result.eventStatus()).isEqualTo(WebhookEventStatus.RETRYING);
            assertThat(result.errorMessage()).isEqualTo(testCase.expectedMessage());
            assertThat(result.errorMessage()).doesNotContain("10.0.0.5", "172.16.0.4", "192.168.10.20", "secret.internal.local", "internal.ca");
            nextId++;
        }
    }

    @Test
    void truncateErrorMessageEnforces500CharacterMaximum() {
        String longMessage = "A".repeat(750);
        String truncated = deliveryService.truncateErrorMessage(longMessage);
        assertThat(truncated).hasSize(DeliveryService.MAX_ERROR_MESSAGE_CHARS);
    }

    @Test
    void deliverEventTransitionsToDeadLetterOnFourthFailedAttemptWhenDefaultMaxIsFour() {
        WebhookEvent event = createEvent(27L, "{\"ok\":1}", WebhookEventStatus.RETRYING, 3, 4, true, TARGET_URL);
        stubEventLoadAndSave(event);
        stubAttemptSave(107L);

        mockServer.expect(requestTo(TARGET_URL))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("Down"));

        DeliveryAttemptResult result = deliveryService.deliverEvent(27L);

        assertThat(result.attemptNumber()).isEqualTo(4);
        assertThat(result.eventStatus()).isEqualTo(WebhookEventStatus.DEAD_LETTER);
        assertThat(result.nextRetryAt()).isNull();
        assertThat(event.getAttemptCount()).isEqualTo(4);
        assertThat(event.getStatus()).isEqualTo(WebhookEventStatus.DEAD_LETTER);
    }

    @Test
    void deliverManualRetryClaimsDeadLetterAtomicallyAndRejectsSecondAttempt() {
        WebhookEvent deadLetter = createEvent(28L, "{\"ok\":1}", WebhookEventStatus.DEAD_LETTER, 4, 4, true, TARGET_URL);
        when(eventRepository.findWithEndpointByIdAndOrganizationId(28L, 10L)).thenReturn(Optional.of(deadLetter));
        when(eventRepository.claimDeadLetterForManualProcessing(eq(28L), eq(10L), eq(5), any(Instant.class))).thenReturn(1);
        when(eventRepository.findById(28L)).thenReturn(Optional.of(deadLetter));
        when(eventRepository.save(any(WebhookEvent.class))).thenAnswer(inv -> inv.getArgument(0));
        stubAttemptSave(108L);

        mockServer.expect(requestTo(TARGET_URL))
                .andRespond(withSuccess("{\"retried\":true}", MediaType.APPLICATION_JSON));

        DeliveryAttemptResult result = deliveryService.deliverManualRetry(28L, 10L);

        assertThat(result.attemptNumber()).isEqualTo(5);
        assertThat(result.success()).isTrue();
        assertThat(result.eventStatus()).isEqualTo(WebhookEventStatus.DELIVERED);
        verify(eventRepository).claimDeadLetterForManualProcessing(eq(28L), eq(10L), eq(5), any(Instant.class));

        WebhookEvent exhausted = createEvent(29L, "{\"ok\":1}", WebhookEventStatus.DEAD_LETTER, 5, 5, true, TARGET_URL);
        ReflectionTestUtils.setField(exhausted, "manualRetryUsed", true);
        when(eventRepository.findWithEndpointByIdAndOrganizationId(29L, 10L)).thenReturn(Optional.of(exhausted));

        assertThatThrownBy(() -> deliveryService.deliverManualRetry(29L, 10L))
                .isInstanceOf(DeliveryNotEligibleException.class);
    }

    @Test
    void deliverManualRetryRejectsPendingRetryingProcessingDeliveredAndAtomicClaimLoss() {
        WebhookEventStatus[] ineligibleStatuses = {
                WebhookEventStatus.PENDING,
                WebhookEventStatus.RETRYING,
                WebhookEventStatus.PROCESSING,
                WebhookEventStatus.DELIVERED
        };

        long nextId = 200L;
        for (WebhookEventStatus status : ineligibleStatuses) {
            long currentId = nextId++;
            WebhookEvent event = createEvent(currentId, "{\"ok\":1}", status, 1, 4, true, TARGET_URL);
            when(eventRepository.findWithEndpointByIdAndOrganizationId(currentId, 10L)).thenReturn(Optional.of(event));

            assertThatThrownBy(() -> deliveryService.deliverManualRetry(currentId, 10L))
                    .isInstanceOf(DeliveryNotEligibleException.class)
                    .hasMessageContaining("DEAD_LETTER");
        }

        WebhookEvent raceDeadLetter = createEvent(210L, "{\"ok\":1}", WebhookEventStatus.DEAD_LETTER, 4, 4, true, TARGET_URL);
        when(eventRepository.findWithEndpointByIdAndOrganizationId(210L, 10L)).thenReturn(Optional.of(raceDeadLetter));
        when(eventRepository.claimDeadLetterForManualProcessing(eq(210L), eq(10L), eq(5), any(Instant.class))).thenReturn(0);

        assertThatThrownBy(() -> deliveryService.deliverManualRetry(210L, 10L))
                .isInstanceOf(DeliveryNotEligibleException.class);

        when(eventRepository.findWithEndpointByIdAndOrganizationId(211L, 999L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> deliveryService.deliverManualRetry(211L, 999L))
                .isInstanceOf(WebhookEventNotFoundException.class);

        verify(attemptRepository, never()).save(any());
        mockServer.verify();
    }

    private void stubEventLoadAndSave(WebhookEvent event) {
        when(eventRepository.findWithEndpointById(event.getId())).thenReturn(Optional.of(event));
        when(eventRepository.claimForProcessing(eq(event.getId()), any(Instant.class))).thenReturn(1);
        when(eventRepository.findById(event.getId())).thenReturn(Optional.of(event));
        when(eventRepository.save(any(WebhookEvent.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private void stubAttemptSave(Long attemptId) {
        when(attemptRepository.save(any(DeliveryAttempt.class))).thenAnswer(inv -> {
            DeliveryAttempt attempt = inv.getArgument(0);
            ReflectionTestUtils.setField(attempt, "id", attemptId);
            return attempt;
        });
    }

    private WebhookEvent createEvent(
            Long id,
            String payload,
            WebhookEventStatus status,
            int attemptCount,
            int maxAttempts,
            boolean endpointActive,
            String targetUrl
    ) {
        WebhookEndpoint endpoint = new WebhookEndpoint("Orders", targetUrl, endpointActive, SECRET);
        ReflectionTestUtils.setField(endpoint, "id", 1L);

        WebhookEvent event = new WebhookEvent(
                "evt_" + id,
                "order.created",
                payload,
                maxAttempts,
                null,
                Instant.parse("2026-12-03T00:00:00Z"),
                endpoint
        );
        ReflectionTestUtils.setField(event, "id", id);
        event.setStatus(status);
        event.setAttemptCount(attemptCount);
        return event;
    }
}
