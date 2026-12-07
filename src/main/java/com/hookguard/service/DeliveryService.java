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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateException;
import java.time.Instant;
import java.util.concurrent.TimeoutException;

@Service
public class DeliveryService {

    private static final Logger log = LoggerFactory.getLogger(DeliveryService.class);

    public static final int MAX_RESPONSE_READ_BYTES = 4096;
    public static final int MAX_RESPONSE_SUMMARY_CHARS = 1000;
    public static final int MAX_ERROR_MESSAGE_CHARS = 500;
    public static final long DEFAULT_TOTAL_DEADLINE_MS = 8000L;
    static final String ERROR_CONNECTION_FAILED = "Destination connection failed";
    static final String ERROR_CONNECTION_TIMED_OUT = "Destination connection timed out";
    static final String ERROR_UNKNOWN_HOST = "Destination host could not be reached";
    static final String ERROR_BLOCKED_DESTINATION = "Destination URL target address is not allowed";
    static final String ERROR_SSL_FAILED = "Secure connection to destination failed";
    static final String ERROR_NETWORK_GENERIC = "Webhook delivery failed due to a network error";
    static final String ERROR_UNEXPECTED = "Webhook delivery failed due to an unexpected error";

    private final WebhookEventJpaRepository eventRepository;
    private final DeliveryAttemptJpaRepository attemptRepository;
    private final WebhookSignatureService signatureService;
    private final SecretEncryptionService secretEncryptionService;
    private final DestinationUrlValidator destinationUrlValidator;
    private final RetryPolicy retryPolicy;
    private final RestClient restClient;
    private final TransactionTemplate transactionTemplate;
    private final long totalDeadlineMs;

    public DeliveryService(
            WebhookEventJpaRepository eventRepository,
            DeliveryAttemptJpaRepository attemptRepository,
            WebhookSignatureService signatureService,
            DestinationUrlValidator destinationUrlValidator,
            RetryPolicy retryPolicy,
            @Qualifier("deliveryRestClient") RestClient restClient,
            TransactionTemplate transactionTemplate
    ) {
        this(
                eventRepository,
                attemptRepository,
                signatureService,
                SecretEncryptionService.createLegacyPlaintextFallbackForUnitTests(),
                destinationUrlValidator,
                retryPolicy,
                restClient,
                transactionTemplate,
                DEFAULT_TOTAL_DEADLINE_MS
        );
    }

    public DeliveryService(
            WebhookEventJpaRepository eventRepository,
            DeliveryAttemptJpaRepository attemptRepository,
            WebhookSignatureService signatureService,
            DestinationUrlValidator destinationUrlValidator,
            RetryPolicy retryPolicy,
            @Qualifier("deliveryRestClient") RestClient restClient,
            TransactionTemplate transactionTemplate,
            long totalDeadlineMs
    ) {
        this(
                eventRepository,
                attemptRepository,
                signatureService,
                SecretEncryptionService.createLegacyPlaintextFallbackForUnitTests(),
                destinationUrlValidator,
                retryPolicy,
                restClient,
                transactionTemplate,
                totalDeadlineMs
        );
    }

    @Autowired
    public DeliveryService(
            WebhookEventJpaRepository eventRepository,
            DeliveryAttemptJpaRepository attemptRepository,
            WebhookSignatureService signatureService,
            SecretEncryptionService secretEncryptionService,
            DestinationUrlValidator destinationUrlValidator,
            RetryPolicy retryPolicy,
            @Qualifier("deliveryRestClient") RestClient restClient,
            TransactionTemplate transactionTemplate,
            @Value("${hookguard.delivery.total-deadline-ms:8000}") long totalDeadlineMs
    ) {
        this.eventRepository = eventRepository;
        this.attemptRepository = attemptRepository;
        this.signatureService = signatureService;
        this.secretEncryptionService = secretEncryptionService;
        this.destinationUrlValidator = destinationUrlValidator;
        this.retryPolicy = retryPolicy;
        this.restClient = restClient;
        this.transactionTemplate = transactionTemplate;
        this.totalDeadlineMs = Math.max(100L, totalDeadlineMs);
    }

    public DeliveryAttemptResult deliverEvent(Long eventId) {
        return deliverInternal(eventId, null, false);
    }

    public DeliveryAttemptResult deliverManualRetry(Long eventId, Long organizationId) {
        if (organizationId == null) {
            throw new IllegalArgumentException("Organization ID is required for manual retry");
        }
        return deliverInternal(eventId, organizationId, true);
    }

    private DeliveryAttemptResult deliverInternal(Long eventId, Long organizationId, boolean manualRetry) {
        DeliveryContext context = claimEventForDelivery(eventId, organizationId, manualRetry);
        HttpDeliveryOutcome outcome = executeHttpDelivery(context);
        return recordDeliveryOutcome(context, outcome);
    }

    private DeliveryContext claimEventForDelivery(Long eventId, Long organizationId, boolean manualRetry) {
        return transactionTemplate.execute(status -> {
            WebhookEvent event = manualRetry
                    ? eventRepository.findWithEndpointByIdAndOrganizationId(eventId, organizationId)
                            .orElseThrow(() -> new WebhookEventNotFoundException(eventId))
                    : eventRepository.findWithEndpointById(eventId)
                            .orElseThrow(() -> new WebhookEventNotFoundException(eventId));

            WebhookEventStatus currentStatus = event.getStatus();
            if (manualRetry) {
                if (currentStatus != WebhookEventStatus.DEAD_LETTER) {
                    throw new DeliveryNotEligibleException(
                            "Webhook event " + eventId
                                    + " can only be manually retried in DEAD_LETTER status, current status: "
                                    + currentStatus
                    );
                }
                if (event.isManualRetryUsed() || event.getAttemptCount() >= retryPolicy.getMaxTotalAttempts()) {
                    throw new DeliveryNotEligibleException(
                            "Dead-letter webhook event " + eventId + " has already used its manual retry allowance"
                    );
                }
            } else {
                if (currentStatus == WebhookEventStatus.DELIVERED
                        || currentStatus == WebhookEventStatus.PROCESSING
                        || currentStatus == WebhookEventStatus.DEAD_LETTER) {
                    throw new DeliveryNotEligibleException(
                            "Webhook event " + eventId + " cannot be delivered in status: " + currentStatus
                    );
                }
                if (event.getAttemptCount() >= event.getMaxAttempts()) {
                    throw new DeliveryNotEligibleException(
                            "Webhook event " + eventId + " has already reached max attempts: " + event.getMaxAttempts()
                    );
                }
            }

            WebhookEndpoint endpoint = event.getEndpoint();
            if (!endpoint.isActive()) {
                throw new EndpointInactiveException(endpoint.getId());
            }

            URI targetUri = destinationUrlValidator.validate(endpoint.getTargetUrl());
            Long endpointOrgId = endpoint.getOrganization() != null ? endpoint.getOrganization().getId() : null;
            String plaintextSecret = secretEncryptionService.decrypt(endpoint.getSigningSecret(), endpointOrgId);
            DeliveryContext snapshot = new DeliveryContext(
                    event.getId(),
                    event.getEventId(),
                    event.getEventType(),
                    event.getPayload(),
                    targetUri,
                    plaintextSecret,
                    event.getAttemptCount() + 1
            );

            int claimedRows = manualRetry
                    ? eventRepository.claimDeadLetterForManualProcessing(
                            eventId,
                            organizationId,
                            retryPolicy.getMaxTotalAttempts(),
                            Instant.now()
                    )
                    : eventRepository.claimForProcessing(eventId, Instant.now());

            if (claimedRows == 0) {
                throw new DeliveryNotEligibleException(
                        "Webhook event " + eventId + " was already claimed or is no longer eligible"
                );
            }

            return snapshot;
        });
    }

    private HttpDeliveryOutcome executeHttpDelivery(DeliveryContext context) {
        Instant attemptedAt = Instant.now();
        long startNanos = System.nanoTime();
        long deadlineNanos = startNanos + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(totalDeadlineMs);

        try {
            byte[] payloadBytes = context.payload().getBytes(StandardCharsets.UTF_8);
            String legacySignatureHeader = signatureService.computeSignatureHeader(payloadBytes, context.signingSecret());
            String v1SignatureHeader = signatureService.computeV1SignatureHeader(
                    payloadBytes,
                    context.signingSecret(),
                    context.externalEventId(),
                    context.eventType()
            );

            HttpExchangeResult exchangeResult = restClient.post()
                    .uri(context.targetUri())
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("X-Event-Id", context.externalEventId())
                    .header("X-Event-Type", context.eventType())
                    .header("X-HookGuard-Signature", legacySignatureHeader)
                    .header("X-HookGuard-Signature-V1", v1SignatureHeader)
                    .body(payloadBytes)
                    .exchange((request, response) -> {
                        if (System.nanoTime() > deadlineNanos) {
                            throw new HttpTimeoutException("Total webhook delivery deadline exceeded");
                        }
                        int statusCode = response.getStatusCode().value();
                        boolean isSuccess = response.getStatusCode().is2xxSuccessful();
                        String bodySummary = readBoundedSummary(response.getBody(), deadlineNanos);
                        String errorMsg = isSuccess ? null : truncate("Destination returned HTTP " + statusCode, MAX_ERROR_MESSAGE_CHARS);
                        return new HttpExchangeResult(statusCode, isSuccess, bodySummary, errorMsg);
                    });

            long durationMs = elapsedMillis(startNanos);
            return new HttpDeliveryOutcome(
                    exchangeResult.httpStatus(),
                    exchangeResult.success(),
                    exchangeResult.responseBodySummary(),
                    exchangeResult.errorMessage(),
                    durationMs,
                    attemptedAt
            );
        } catch (RestClientException ex) {
            long durationMs = elapsedMillis(startNanos);
            log.warn(
                    "Webhook delivery failed for event {} attempt {} due to transport error",
                    context.eventDbId(),
                    context.attemptNumber(),
                    ex
            );
            return new HttpDeliveryOutcome(
                    null,
                    false,
                    null,
                    classifyAndTruncateTransportError(ex),
                    durationMs,
                    attemptedAt
            );
        } catch (RuntimeException ex) {
            long durationMs = elapsedMillis(startNanos);
            log.error(
                    "Unexpected failure during webhook delivery for event {} attempt {}",
                    context.eventDbId(),
                    context.attemptNumber(),
                    ex
            );
            return new HttpDeliveryOutcome(
                    null,
                    false,
                    null,
                    classifyAndTruncateRuntimeError(ex),
                    durationMs,
                    attemptedAt
            );
        }
    }

    private DeliveryAttemptResult recordDeliveryOutcome(DeliveryContext context, HttpDeliveryOutcome outcome) {
        return transactionTemplate.execute(status -> {
            WebhookEvent event = eventRepository.findById(context.eventDbId())
                    .orElseThrow(() -> new WebhookEventNotFoundException(context.eventDbId()));

            DeliveryAttempt attempt = new DeliveryAttempt(
                    event,
                    context.attemptNumber(),
                    outcome.httpStatus(),
                    outcome.success(),
                    outcome.responseBodySummary(),
                    outcome.errorMessage(),
                    outcome.durationMs(),
                    outcome.attemptedAt()
            );
            DeliveryAttempt savedAttempt = attemptRepository.save(attempt);

            WebhookEventStatus nextStatus = resolveNextStatus(outcome.success(), context.attemptNumber(), event.getMaxAttempts());
            Instant nextRetryAt = nextStatus == WebhookEventStatus.RETRYING
                    ? retryPolicy.calculateNextRetryAt(context.attemptNumber(), outcome.attemptedAt())
                    : null;

            event.setAttemptCount(context.attemptNumber());
            event.setStatus(nextStatus);
            event.setNextRetryAt(nextRetryAt);
            event.setProcessingStartedAt(null);
            eventRepository.save(event);

            return new DeliveryAttemptResult(
                    savedAttempt.getId(),
                    event.getId(),
                    savedAttempt.getAttemptNumber(),
                    savedAttempt.getHttpStatus(),
                    savedAttempt.isSuccess(),
                    nextStatus,
                    nextRetryAt,
                    savedAttempt.getResponseBodySummary(),
                    savedAttempt.getErrorMessage(),
                    savedAttempt.getDurationMs(),
                    savedAttempt.getAttemptedAt()
            );
        });
    }

    private WebhookEventStatus resolveNextStatus(boolean success, int attemptNumber, int maxAttempts) {
        if (success) {
            return WebhookEventStatus.DELIVERED;
        }
        return attemptNumber < maxAttempts
                ? WebhookEventStatus.RETRYING
                : WebhookEventStatus.DEAD_LETTER;
    }

    private String readBoundedSummary(InputStream bodyStream, long deadlineNanos) throws IOException {
        if (bodyStream == null) {
            return null;
        }
        byte[] buffer = new byte[1024];
        byte[] collected = new byte[MAX_RESPONSE_READ_BYTES];
        int totalRead = 0;
        while (totalRead < MAX_RESPONSE_READ_BYTES) {
            if (System.nanoTime() > deadlineNanos) {
                throw new HttpTimeoutException("Total webhook delivery deadline exceeded while reading response body");
            }
            int toRead = Math.min(buffer.length, MAX_RESPONSE_READ_BYTES - totalRead);
            int read = bodyStream.read(buffer, 0, toRead);
            if (read == -1) {
                break;
            }
            if (System.nanoTime() > deadlineNanos) {
                throw new HttpTimeoutException("Total webhook delivery deadline exceeded while reading response body");
            }
            System.arraycopy(buffer, 0, collected, totalRead, read);
            totalRead += read;
        }
        if (totalRead == 0) {
            return null;
        }
        String text = new String(collected, 0, totalRead, StandardCharsets.UTF_8);
        return truncate(text, MAX_RESPONSE_SUMMARY_CHARS);
    }

    private String classifyAndTruncateTransportError(RestClientException ex) {
        String classified = classifyTransportFailure(ex);
        return truncateErrorMessage(classified != null ? classified : ERROR_NETWORK_GENERIC);
    }

    private String classifyAndTruncateRuntimeError(RuntimeException ex) {
        String classified = classifyTransportFailure(ex);
        return truncateErrorMessage(classified != null ? classified : ERROR_UNEXPECTED);
    }

    private String classifyTransportFailure(Throwable root) {
        if (hasCauseOfType(root, InvalidDestinationUrlException.class)) {
            return ERROR_BLOCKED_DESTINATION;
        }
        if (hasCauseOfType(root, SSLException.class) || hasCauseOfType(root, CertificateException.class)) {
            return ERROR_SSL_FAILED;
        }
        if (hasCauseOfType(root, HttpTimeoutException.class)
                || hasCauseOfType(root, SocketTimeoutException.class)
                || hasCauseOfType(root, TimeoutException.class)) {
            return ERROR_CONNECTION_TIMED_OUT;
        }
        if (hasCauseOfType(root, UnknownHostException.class)
                || hasCauseOfType(root, UnresolvedAddressException.class)) {
            return ERROR_UNKNOWN_HOST;
        }
        if (hasCauseOfType(root, ConnectException.class)
                || hasCauseOfType(root, NoRouteToHostException.class)) {
            return ERROR_CONNECTION_FAILED;
        }
        if (hasCauseOfType(root, IOException.class)) {
            return ERROR_NETWORK_GENERIC;
        }
        return null;
    }

    private boolean hasCauseOfType(Throwable root, Class<? extends Throwable> targetType) {
        Throwable current = root;
        int depth = 0;
        while (current != null && depth < 20) {
            if (targetType.isInstance(current)) {
                return true;
            }
            current = current.getCause();
            depth++;
        }
        return false;
    }

    String truncateErrorMessage(String message) {
        return truncate(message, MAX_ERROR_MESSAGE_CHARS);
    }

    private String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private long elapsedMillis(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    private record DeliveryContext(
            Long eventDbId,
            String externalEventId,
            String eventType,
            String payload,
            URI targetUri,
            String signingSecret,
            int attemptNumber
    ) {
    }

    private record HttpExchangeResult(
            int httpStatus,
            boolean success,
            String responseBodySummary,
            String errorMessage
    ) {
    }

    private record HttpDeliveryOutcome(
            Integer httpStatus,
            boolean success,
            String responseBodySummary,
            String errorMessage,
            long durationMs,
            Instant attemptedAt
    ) {
    }
}
