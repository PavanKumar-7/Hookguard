package com.hookguard.integration;

import com.hookguard.dto.DeliveryAttemptResponse;
import com.hookguard.dto.DeliveryAttemptResult;
import com.hookguard.entity.DeliveryAttempt;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.entity.WebhookEvent;
import com.hookguard.entity.WebhookEventStatus;
import com.hookguard.repository.AppUserJpaRepository;
import com.hookguard.repository.DeliveryAttemptJpaRepository;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
import com.hookguard.security.OrganizationContext;
import com.hookguard.service.DashboardQueryService;
import com.hookguard.service.DeliveryService;
import com.hookguard.service.RetryPolicy;
import com.hookguard.service.WebhookSignatureService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

@SpringBootTest(properties = {
        "hookguard.scheduler.enabled=false",
        "hookguard.delivery.allow-private-targets=true",
        "hookguard.delivery.connect-timeout-ms=500",
        "hookguard.delivery.read-timeout-ms=300"
})
class DeliveryIntegrationTest {

    @Autowired
    private DeliveryService deliveryService;

    @Autowired
    private OrganizationJpaRepository organizationRepository;

    @Autowired
    private OrganizationMemberJpaRepository memberRepository;

    @Autowired
    private AppUserJpaRepository userRepository;

    @Autowired
    private WebhookEndpointJpaRepository endpointRepository;

    @Autowired
    private WebhookEventJpaRepository eventRepository;

    @Autowired
    private DeliveryAttemptJpaRepository attemptRepository;

    @Autowired
    private WebhookSignatureService signatureService;

    @Autowired
    private DashboardQueryService dashboardQueryService;

    @Autowired
    private RetryPolicy retryPolicy;

    private HttpServer server;

    @BeforeEach
    void cleanDatabase() {
        attemptRepository.deleteAll();
        eventRepository.deleteAll();
        endpointRepository.deleteAll();
        memberRepository.deleteAll();
        organizationRepository.deleteAll();
        userRepository.deleteAll();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void deliversEventOverRealHttp200WithVerifiedSignatureAndPersistsAttempt() throws Exception {
        AtomicReference<String> receivedBody = new AtomicReference<>();
        AtomicReference<String> receivedSignature = new AtomicReference<>();
        AtomicReference<String> receivedEventId = new AtomicReference<>();
        AtomicReference<String> receivedEventType = new AtomicReference<>();
        AtomicReference<String> receivedContentType = new AtomicReference<>();

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            byte[] bodyBytes = exchange.getRequestBody().readAllBytes();
            receivedBody.set(new String(bodyBytes, StandardCharsets.UTF_8));
            receivedSignature.set(exchange.getRequestHeaders().getFirst("X-HookGuard-Signature"));
            receivedEventId.set(exchange.getRequestHeaders().getFirst("X-Event-Id"));
            receivedEventType.set(exchange.getRequestHeaders().getFirst("X-Event-Type"));
            receivedContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));

            byte[] reply = "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.start();

        String rawPayload = "{ \"orderId\" : \"ord_900\",  \"amount\" : 4200 }";
        WebhookEvent event = persistEvent("http://127.0.0.1:" + server.getAddress().getPort() + "/webhook", rawPayload, 5);

        DeliveryAttemptResult result = deliveryService.deliverEvent(event.getId());

        assertThat(result.success()).isTrue();
        assertThat(result.httpStatus()).isEqualTo(200);
        assertThat(result.eventStatus()).isEqualTo(WebhookEventStatus.DELIVERED);
        assertThat(result.attemptNumber()).isEqualTo(1);
        assertThat(result.responseBodySummary()).isEqualTo("{\"status\":\"ok\"}");

        assertThat(receivedBody.get()).isEqualTo(rawPayload);
        assertThat(receivedEventId.get()).isEqualTo(event.getEventId());
        assertThat(receivedEventType.get()).isEqualTo(event.getEventType());
        assertThat(receivedContentType.get()).contains("application/json");
        signatureService.verifySignature(
                rawPayload.getBytes(StandardCharsets.UTF_8),
                event.getEndpoint().getSigningSecret(),
                receivedSignature.get()
        );

        WebhookEvent reloaded = eventRepository.findById(event.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(WebhookEventStatus.DELIVERED);
        assertThat(reloaded.getAttemptCount()).isEqualTo(1);

        List<DeliveryAttempt> attempts = attemptRepository
                .findByEvent_IdOrderByAttemptedAtAscAttemptNumberAsc(event.getId());
        assertThat(attempts).hasSize(1);
        assertThat(attempts.get(0).isSuccess()).isTrue();
    }

    @Test
    void deliversEventOverRealHttp204AndMarksDelivered() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(204, -1);
        });
        server.start();

        WebhookEvent event = persistEvent("http://127.0.0.1:" + server.getAddress().getPort() + "/webhook", "{\"ok\":true}", 5);

        DeliveryAttemptResult result = deliveryService.deliverEvent(event.getId());

        assertThat(result.success()).isTrue();
        assertThat(result.httpStatus()).isEqualTo(204);
        assertThat(result.eventStatus()).isEqualTo(WebhookEventStatus.DELIVERED);
        assertThat(result.responseBodySummary()).isNull();
    }

    @Test
    void recordsMultipleAttemptsInOrderWhen500IsFollowedBy200() throws Exception {
        AtomicInteger callCounter = new AtomicInteger(0);
        String largeErrorBody = "ERR-".repeat(1500);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            exchange.getRequestBody().readAllBytes();
            int call = callCounter.incrementAndGet();
            if (call == 1) {
                byte[] reply = largeErrorBody.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(500, reply.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(reply);
                }
            } else {
                byte[] reply = "ok".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, reply.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(reply);
                }
            }
        });
        server.start();

        WebhookEvent event = persistEvent("http://127.0.0.1:" + server.getAddress().getPort() + "/webhook", "{\"id\":1}", 5);

        DeliveryAttemptResult first = deliveryService.deliverEvent(event.getId());
        assertThat(first.success()).isFalse();
        assertThat(first.httpStatus()).isEqualTo(500);
        assertThat(first.eventStatus()).isEqualTo(WebhookEventStatus.RETRYING);
        assertThat(first.responseBodySummary()).hasSize(1000);
        assertThat(first.attemptNumber()).isEqualTo(1);

        DeliveryAttemptResult second = deliveryService.deliverEvent(event.getId());
        assertThat(second.success()).isTrue();
        assertThat(second.httpStatus()).isEqualTo(200);
        assertThat(second.eventStatus()).isEqualTo(WebhookEventStatus.DELIVERED);
        assertThat(second.attemptNumber()).isEqualTo(2);

        List<DeliveryAttempt> attempts = attemptRepository
                .findByEvent_IdOrderByAttemptedAtAscAttemptNumberAsc(event.getId());
        assertThat(attempts).hasSize(2);
        assertThat(attempts.get(0).getAttemptNumber()).isEqualTo(1);
        assertThat(attempts.get(0).isSuccess()).isFalse();
        assertThat(attempts.get(1).getAttemptNumber()).isEqualTo(2);
        assertThat(attempts.get(1).isSuccess()).isTrue();
    }

    @Test
    void handlesConnectionRefusedWithNullHttpStatusAndRetryingState() throws IOException {
        int unusedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            unusedPort = socket.getLocalPort();
        }

        WebhookEvent event = persistEvent("http://127.0.0.1:" + unusedPort + "/webhook", "{\"id\":2}", 5);

        DeliveryAttemptResult result = deliveryService.deliverEvent(event.getId());

        assertThat(result.success()).isFalse();
        assertThat(result.httpStatus()).isNull();
        assertThat(result.errorMessage()).isEqualTo("Destination connection failed");
        assertThat(result.errorMessage()).doesNotContain("127.0.0.1", String.valueOf(unusedPort), "ConnectException");
        assertThat(result.eventStatus()).isEqualTo(WebhookEventStatus.RETRYING);
        assertThat(result.attemptNumber()).isEqualTo(1);

        WebhookEvent reloaded = eventRepository.findById(event.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(WebhookEventStatus.RETRYING);
        assertThat(reloaded.getAttemptCount()).isEqualTo(1);

        List<DeliveryAttemptResponse> attempts = dashboardQueryService.getEventAttempts(
                new OrganizationContext(1L, event.getEndpoint().getOrganization().getId(), OrganizationRole.MEMBER),
                event.getId()
        );
        assertThat(attempts).hasSize(1);
        assertThat(attempts.get(0).errorMessage()).isEqualTo("Destination connection failed");
        assertThat(attempts.get(0).errorMessage()).doesNotContain("127.0.0.1", "ConnectException");
    }

    @Test
    void handlesReadTimeoutWithNullHttpStatusAndRetryingState() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/slow", exchange -> {
            exchange.getRequestBody().readAllBytes();
            try {
                Thread.sleep(700);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] reply = "too-late".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.start();

        WebhookEvent event = persistEvent("http://127.0.0.1:" + server.getAddress().getPort() + "/slow", "{\"id\":3}", 5);

        DeliveryAttemptResult result = deliveryService.deliverEvent(event.getId());

        assertThat(result.success()).isFalse();
        assertThat(result.httpStatus()).isNull();
        assertThat(result.errorMessage()).isEqualTo("Destination connection timed out");
        assertThat(result.errorMessage()).doesNotContain("127.0.0.1", "HttpTimeoutException");
        assertThat(result.eventStatus()).isEqualTo(WebhookEventStatus.RETRYING);
        assertThat(result.attemptNumber()).isEqualTo(1);

        List<DeliveryAttemptResponse> attempts = dashboardQueryService.getEventAttempts(
                new OrganizationContext(1L, event.getEndpoint().getOrganization().getId(), OrganizationRole.MEMBER),
                event.getId()
        );
        assertThat(attempts).hasSize(1);
        assertThat(attempts.get(0).errorMessage()).isEqualTo("Destination connection timed out");
        assertThat(attempts.get(0).errorMessage()).doesNotContain("127.0.0.1", "HttpTimeoutException");
    }

    @Test
    void marksEventRetryingAndPersistsAttemptOnHttp400BadRequest() throws Exception {
        String errorBody = "{\"error\":\"invalid payload schema\"}";
        WebhookEvent event = startStaticErrorServerAndPersistEvent(400, errorBody, 4);

        deliverAndAssertRetrying4xxAttempt(event, 400, 1, errorBody);
    }

    @Test
    void marksEventRetryingAndTruncatesLargeBodyOnHttp404NotFound() throws Exception {
        String largeNotFoundBody = "NOT-FOUND-".repeat(150);
        String expectedSummary = largeNotFoundBody.substring(0, DeliveryService.MAX_RESPONSE_SUMMARY_CHARS);
        assertThat(expectedSummary).hasSize(1000);

        WebhookEvent event = startStaticErrorServerAndPersistEvent(404, largeNotFoundBody, 4);

        DeliveryAttemptResult result = deliverAndAssertRetrying4xxAttempt(event, 404, 1, expectedSummary);
        assertThat(result.responseBodySummary()).hasSize(1000);
    }

    @Test
    void marksEventRetryingWithExponentialBackoffOnHttp429TooManyRequests() throws Exception {
        String rateLimitBody = "rate limit exceeded";
        WebhookEvent event = startStaticErrorServerAndPersistEvent(429, rateLimitBody, 4);

        DeliveryAttemptResult first = deliverAndAssertRetrying4xxAttempt(event, 429, 1, rateLimitBody);
        assertThat(Duration.between(first.attemptedAt(), first.nextRetryAt()))
                .isEqualTo(retryPolicy.calculateDelay(1));

        DeliveryAttemptResult second = deliverAndAssertRetrying4xxAttempt(event, 429, 2, rateLimitBody);
        assertThat(Duration.between(second.attemptedAt(), second.nextRetryAt()))
                .isEqualTo(retryPolicy.calculateDelay(2));
    }

    private WebhookEvent startStaticErrorServerAndPersistEvent(
            int statusCode,
            String responseBody,
            int maxAttempts
    ) throws IOException {
        byte[] reply = responseBody.getBytes(StandardCharsets.UTF_8);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(statusCode, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.start();

        return persistEvent("http://127.0.0.1:" + server.getAddress().getPort() + "/webhook", "{\"id\":4}", maxAttempts);
    }

    private DeliveryAttemptResult deliverAndAssertRetrying4xxAttempt(
            WebhookEvent event,
            int expectedHttpStatus,
            int expectedAttemptNumber,
            String expectedResponseBodySummary
    ) {
        DeliveryAttemptResult result = deliveryService.deliverEvent(event.getId());

        String expectedErrorMessage = "Destination returned HTTP " + expectedHttpStatus;
        String signingSecret = event.getEndpoint().getSigningSecret();
        Instant expectedNextRetryAt = retryPolicy.calculateNextRetryAt(expectedAttemptNumber, result.attemptedAt());

        assertThat(result.success()).isFalse();
        assertThat(result.httpStatus()).isEqualTo(expectedHttpStatus);
        assertThat(result.eventStatus()).isEqualTo(WebhookEventStatus.RETRYING);
        assertThat(result.attemptNumber()).isEqualTo(expectedAttemptNumber);
        assertThat(result.responseBodySummary()).isEqualTo(expectedResponseBodySummary);
        assertThat(result.responseBodySummary()).hasSizeLessThanOrEqualTo(DeliveryService.MAX_RESPONSE_SUMMARY_CHARS);
        assertThat(result.errorMessage()).isEqualTo(expectedErrorMessage);
        assertThat(result.nextRetryAt()).isEqualTo(expectedNextRetryAt);
        assertThat(result.responseBodySummary()).doesNotContain(signingSecret, "whsec_", "127.0.0.1");
        assertThat(result.errorMessage()).doesNotContain(signingSecret, "whsec_", "127.0.0.1", "Exception");

        WebhookEvent reloaded = eventRepository.findById(event.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(WebhookEventStatus.RETRYING);
        assertThat(reloaded.getAttemptCount()).isEqualTo(expectedAttemptNumber);
        assertThat(reloaded.getProcessingStartedAt()).isNull();
        assertThat(reloaded.getNextRetryAt()).isCloseTo(expectedNextRetryAt, within(1, ChronoUnit.MILLIS));

        List<DeliveryAttempt> persistedAttempts = attemptRepository
                .findByEvent_IdOrderByAttemptedAtAscAttemptNumberAsc(event.getId());
        assertThat(persistedAttempts).hasSize(expectedAttemptNumber);
        DeliveryAttempt latestAttempt = persistedAttempts.get(expectedAttemptNumber - 1);
        assertThat(latestAttempt.getAttemptNumber()).isEqualTo(expectedAttemptNumber);
        assertThat(latestAttempt.getHttpStatus()).isEqualTo(expectedHttpStatus);
        assertThat(latestAttempt.isSuccess()).isFalse();
        assertThat(latestAttempt.getResponseBodySummary()).isEqualTo(expectedResponseBodySummary);
        assertThat(latestAttempt.getErrorMessage()).isEqualTo(expectedErrorMessage);

        List<DeliveryAttemptResponse> queryAttempts = dashboardQueryService.getEventAttempts(
                new OrganizationContext(1L, event.getEndpoint().getOrganization().getId(), OrganizationRole.MEMBER),
                event.getId()
        );
        assertThat(queryAttempts).hasSize(expectedAttemptNumber);
        DeliveryAttemptResponse latestQueryAttempt = queryAttempts.get(expectedAttemptNumber - 1);
        assertThat(latestQueryAttempt.httpStatus()).isEqualTo(expectedHttpStatus);
        assertThat(latestQueryAttempt.success()).isFalse();
        assertThat(latestQueryAttempt.responseBodySummary()).isEqualTo(expectedResponseBodySummary);
        assertThat(latestQueryAttempt.errorMessage()).isEqualTo(expectedErrorMessage);

        return result;
    }

    private WebhookEvent persistEvent(String targetUrl, String payload, int maxAttempts) {
        String secret = signatureService.generateSecret();
        Organization org = organizationRepository.save(new Organization("Test Org", Instant.now()));
        WebhookEndpoint endpoint = endpointRepository.save(
                new WebhookEndpoint("Test Listener", targetUrl, true, secret, org)
        );
        return eventRepository.save(
                new WebhookEvent(
                        "evt_" + System.nanoTime(),
                        "order.created",
                        payload,
                        maxAttempts,
                        null,
                        Instant.now(),
                        endpoint
                )
        );
    }
}
