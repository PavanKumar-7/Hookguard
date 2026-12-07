package com.hookguard.integration;

import com.hookguard.entity.DeliveryAttempt;
import com.hookguard.entity.Organization;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.entity.WebhookEvent;
import com.hookguard.entity.WebhookEventStatus;
import com.hookguard.exception.DeliveryNotEligibleException;
import com.hookguard.repository.AppUserJpaRepository;
import com.hookguard.repository.DeliveryAttemptJpaRepository;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
import com.hookguard.scheduler.WebhookRetryScheduler;
import com.hookguard.service.DeliveryService;
import com.hookguard.service.RetryPolicy;
import com.hookguard.service.WebhookSignatureService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

@SpringBootTest(properties = {
        "hookguard.scheduler.enabled=false",
        "hookguard.delivery.allow-private-targets=true",
        "hookguard.delivery.connect-timeout-ms=500",
        "hookguard.delivery.read-timeout-ms=500",
        "hookguard.retry.batch-size=20",
        "hookguard.retry.base-delay-seconds=10",
        "hookguard.retry.max-delay-seconds=3600",
        "hookguard.retry.stale-processing-timeout-seconds=60"
})
class RetrySchedulerIntegrationTest {

    @Autowired
    private WebhookRetryScheduler retryScheduler;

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
    void scheduledCycleRespectsExponentialBackoffAndDeliversOnceDue() throws Exception {
        AtomicInteger callCount = new AtomicInteger(0);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            exchange.getRequestBody().readAllBytes();
            int call = callCount.incrementAndGet();
            int status = (call == 1) ? 500 : 200;
            byte[] reply = (status == 200 ? "ok" : "error").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.start();

        WebhookEvent event = persistEvent("http://127.0.0.1:" + server.getAddress().getPort() + "/webhook", 5);

        // Pass 1: PENDING event fails with 500 -> RETRYING with nextRetryAt ~ +10s
        int firstPass = retryScheduler.processDueEvents();
        assertThat(firstPass).isEqualTo(1);
        assertThat(callCount.get()).isEqualTo(1);

        WebhookEvent afterFailure = eventRepository.findById(event.getId()).orElseThrow();
        assertThat(afterFailure.getStatus()).isEqualTo(WebhookEventStatus.RETRYING);
        assertThat(afterFailure.getAttemptCount()).isEqualTo(1);
        assertThat(afterFailure.getNextRetryAt()).isAfter(Instant.now().plusSeconds(5));
        assertThat(afterFailure.getProcessingStartedAt()).isNull();

        // Pass 2 (immediately): nextRetryAt is in the future, so scheduler skips it
        int secondPass = retryScheduler.processDueEvents();
        assertThat(secondPass).isZero();
        assertThat(callCount.get()).isEqualTo(1);

        // Simulate time advancing past nextRetryAt
        afterFailure.setNextRetryAt(Instant.now().minusSeconds(1));
        eventRepository.saveAndFlush(afterFailure);

        // Pass 3: due RETRYING event succeeds with 200 -> DELIVERED
        int thirdPass = retryScheduler.processDueEvents();
        assertThat(thirdPass).isEqualTo(1);
        assertThat(callCount.get()).isEqualTo(2);

        WebhookEvent afterSuccess = eventRepository.findById(event.getId()).orElseThrow();
        assertThat(afterSuccess.getStatus()).isEqualTo(WebhookEventStatus.DELIVERED);
        assertThat(afterSuccess.getAttemptCount()).isEqualTo(2);
        assertThat(afterSuccess.getNextRetryAt()).isNull();
        assertThat(afterSuccess.getProcessingStartedAt()).isNull();

        List<DeliveryAttempt> attempts = attemptRepository
                .findByEvent_IdOrderByAttemptedAtAscAttemptNumberAsc(event.getId());
        assertThat(attempts).hasSize(2);
        assertThat(attempts.get(0).isSuccess()).isFalse();
        assertThat(attempts.get(1).isSuccess()).isTrue();
    }

    @Test
    void movesExhaustedEventToDeadLetterAndNeverRetriesAgain() throws Exception {
        AtomicInteger callCount = new AtomicInteger(0);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            exchange.getRequestBody().readAllBytes();
            callCount.incrementAndGet();
            byte[] reply = "down".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.start();

        WebhookEvent event = persistEvent("http://127.0.0.1:" + server.getAddress().getPort() + "/webhook", 2);

        // Attempt 1 fails -> RETRYING
        retryScheduler.processDueEvents();
        WebhookEvent afterFirst = eventRepository.findById(event.getId()).orElseThrow();
        assertThat(afterFirst.getStatus()).isEqualTo(WebhookEventStatus.RETRYING);

        // Make retry due immediately
        afterFirst.setNextRetryAt(Instant.now().minusSeconds(1));
        eventRepository.saveAndFlush(afterFirst);

        // Attempt 2 fails -> DEAD_LETTER
        retryScheduler.processDueEvents();
        WebhookEvent afterSecond = eventRepository.findById(event.getId()).orElseThrow();
        assertThat(afterSecond.getStatus()).isEqualTo(WebhookEventStatus.DEAD_LETTER);
        assertThat(afterSecond.getAttemptCount()).isEqualTo(2);
        assertThat(afterSecond.getNextRetryAt()).isNull();

        // Subsequent scheduler run must not retry DEAD_LETTER
        int afterDeadLetter = retryScheduler.processDueEvents();
        assertThat(afterDeadLetter).isZero();
        assertThat(callCount.get()).isEqualTo(2);
    }

    @Test
    void recoversStaleProcessingEventsWhileLeavingFreshProcessingEventsUntouched() throws Exception {
        AtomicInteger callCount = new AtomicInteger(0);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            exchange.getRequestBody().readAllBytes();
            callCount.incrementAndGet();
            byte[] reply = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.start();

        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/webhook";
        WebhookEvent staleEvent = persistEvent(url, 5);
        staleEvent.setStatus(WebhookEventStatus.PROCESSING);
        staleEvent.setProcessingStartedAt(Instant.now().minusSeconds(120));
        eventRepository.saveAndFlush(staleEvent);

        WebhookEvent freshEvent = persistEvent(url, 5);
        freshEvent.setStatus(WebhookEventStatus.PROCESSING);
        freshEvent.setProcessingStartedAt(Instant.now().minusSeconds(5));
        eventRepository.saveAndFlush(freshEvent);

        int processed = retryScheduler.processDueEvents();

        assertThat(processed).isEqualTo(1);
        assertThat(callCount.get()).isEqualTo(1);

        WebhookEvent reloadedStale = eventRepository.findById(staleEvent.getId()).orElseThrow();
        assertThat(reloadedStale.getStatus()).isEqualTo(WebhookEventStatus.DELIVERED);
        assertThat(reloadedStale.getProcessingStartedAt()).isNull();

        WebhookEvent reloadedFresh = eventRepository.findById(freshEvent.getId()).orElseThrow();
        assertThat(reloadedFresh.getStatus()).isEqualTo(WebhookEventStatus.PROCESSING);
        assertThat(reloadedFresh.getAttemptCount()).isZero();
    }

    @Test
    void preventsDuplicateDeliveryWhenTwoThreadsRaceToClaimSameEvent() throws Exception {
        AtomicInteger callCount = new AtomicInteger(0);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            exchange.getRequestBody().readAllBytes();
            callCount.incrementAndGet();
            byte[] reply = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.start();

        WebhookEvent event = persistEvent("http://127.0.0.1:" + server.getAddress().getPort() + "/webhook", 5);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger(0);
        AtomicInteger rejectedClaims = new AtomicInteger(0);

        Runnable task = () -> {
            ready.countDown();
            try {
                start.await();
                deliveryService.deliverEvent(event.getId());
                successes.incrementAndGet();
            } catch (DeliveryNotEligibleException ex) {
                rejectedClaims.incrementAndGet();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        };

        try {
            Future<?> f1 = pool.submit(task);
            Future<?> f2 = pool.submit(task);
            ready.await();
            start.countDown();
            f1.get();
            f2.get();
        } finally {
            pool.shutdownNow();
        }

        assertThat(successes.get()).isEqualTo(1);
        assertThat(rejectedClaims.get()).isEqualTo(1);
        assertThat(callCount.get()).isEqualTo(1);
        assertThat(attemptRepository.findByEvent_IdOrderByAttemptedAtAscAttemptNumberAsc(event.getId())).hasSize(1);
    }

    @Test
    void scheduledRetriesFollowExponentialBackoffProgressionAcrossThreeFailedAttempts() throws Exception {
        AtomicInteger callCount = startFixedStatusServer(500, "upstream error");
        WebhookEvent event = persistEvent("http://127.0.0.1:" + server.getAddress().getPort() + "/webhook", 4);

        for (int expectedAttempt = 1; expectedAttempt <= 3; expectedAttempt++) {
            int processed = retryScheduler.processDueEvents();
            assertThat(processed).isEqualTo(1);
            assertThat(callCount.get()).isEqualTo(expectedAttempt);

            WebhookEvent reloaded = eventRepository.findById(event.getId()).orElseThrow();
            assertThat(reloaded.getStatus()).isEqualTo(WebhookEventStatus.RETRYING);
            assertThat(reloaded.getAttemptCount()).isEqualTo(expectedAttempt);
            assertThat(reloaded.getProcessingStartedAt()).isNull();

            List<DeliveryAttempt> attempts = attemptRepository
                    .findByEvent_IdOrderByAttemptedAtAscAttemptNumberAsc(event.getId());
            assertThat(attempts).hasSize(expectedAttempt);

            DeliveryAttempt latestAttempt = attempts.get(expectedAttempt - 1);
            assertThat(latestAttempt.getAttemptNumber()).isEqualTo(expectedAttempt);
            assertThat(latestAttempt.isSuccess()).isFalse();
            assertThat(latestAttempt.getHttpStatus()).isEqualTo(500);

            Duration expectedDelay = Duration.ofSeconds(10L << (expectedAttempt - 1));
            assertThat(retryPolicy.calculateDelay(expectedAttempt)).isEqualTo(expectedDelay);
            Instant expectedNextRetryAt = retryPolicy.calculateNextRetryAt(expectedAttempt, latestAttempt.getAttemptedAt());
            assertThat(reloaded.getNextRetryAt()).isCloseTo(expectedNextRetryAt, within(1, ChronoUnit.MILLIS));
            assertThat(Duration.between(latestAttempt.getAttemptedAt(), reloaded.getNextRetryAt()))
                    .isCloseTo(expectedDelay, Duration.ofMillis(1));

            if (expectedAttempt < 3) {
                reloaded.setNextRetryAt(Instant.now().minusSeconds(1));
                eventRepository.saveAndFlush(reloaded);
            }
        }
    }

    @Test
    void recoversStaleProcessingEventWithRemainingAttemptsToRetryingAndDeliversInSameCycle() throws Exception {
        AtomicInteger callCount = startFixedStatusServer(500, "still failing");
        WebhookEvent staleEvent = persistEvent("http://127.0.0.1:" + server.getAddress().getPort() + "/webhook", 4);
        seedPriorAttempts(staleEvent, 1, 500);
        staleEvent.setAttemptCount(1);
        staleEvent.setStatus(WebhookEventStatus.PROCESSING);
        staleEvent.setProcessingStartedAt(Instant.now().minusSeconds(120));
        staleEvent.setNextRetryAt(null);
        eventRepository.saveAndFlush(staleEvent);

        // processDueEvents first recovers stale PROCESSING (0 < attemptCount < maxAttempts) -> RETRYING with nextRetryAt = now,
        // then immediately picks up and delivers attempt #2 in the same scheduler cycle.
        int processed = retryScheduler.processDueEvents();
        assertThat(processed).isEqualTo(1);
        assertThat(callCount.get()).isEqualTo(1);

        WebhookEvent reloaded = eventRepository.findById(staleEvent.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(WebhookEventStatus.RETRYING);
        assertThat(reloaded.getAttemptCount()).isEqualTo(2);
        assertThat(reloaded.getProcessingStartedAt()).isNull();
        assertThat(reloaded.getNextRetryAt()).isNotNull();

        List<DeliveryAttempt> attempts = attemptRepository
                .findByEvent_IdOrderByAttemptedAtAscAttemptNumberAsc(staleEvent.getId());
        assertThat(attempts).hasSize(2);
        DeliveryAttempt secondAttempt = attempts.get(1);
        assertThat(secondAttempt.getAttemptNumber()).isEqualTo(2);
        assertThat(secondAttempt.isSuccess()).isFalse();
        assertThat(reloaded.getNextRetryAt()).isCloseTo(
                retryPolicy.calculateNextRetryAt(2, secondAttempt.getAttemptedAt()),
                within(1, ChronoUnit.MILLIS)
        );
    }

    @Test
    void recoversStaleProcessingEventAtMaxAttemptsToDeadLetterWithoutDeliveringAgain() throws Exception {
        AtomicInteger callCount = startFixedStatusServer(200, "ok");
        WebhookEvent exhaustedStaleEvent = persistEvent("http://127.0.0.1:" + server.getAddress().getPort() + "/webhook", 4);
        seedPriorAttempts(exhaustedStaleEvent, 4, 500);
        exhaustedStaleEvent.setAttemptCount(4);
        exhaustedStaleEvent.setStatus(WebhookEventStatus.PROCESSING);
        exhaustedStaleEvent.setProcessingStartedAt(Instant.now().minusSeconds(120));
        exhaustedStaleEvent.setNextRetryAt(null);
        eventRepository.saveAndFlush(exhaustedStaleEvent);

        int processed = retryScheduler.processDueEvents();
        assertThat(processed).isZero();
        assertThat(callCount.get()).isZero();

        WebhookEvent reloaded = eventRepository.findById(exhaustedStaleEvent.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(WebhookEventStatus.DEAD_LETTER);
        assertThat(reloaded.getAttemptCount()).isEqualTo(4);
        assertThat(reloaded.getProcessingStartedAt()).isNull();
        assertThat(reloaded.getNextRetryAt()).isNull();
        assertThat(attemptRepository.findByEvent_IdOrderByAttemptedAtAscAttemptNumberAsc(exhaustedStaleEvent.getId()))
                .hasSize(4);

        // Subsequent scheduler cycles must continue ignoring the recovered DEAD_LETTER event
        int secondPass = retryScheduler.processDueEvents();
        assertThat(secondPass).isZero();
        assertThat(callCount.get()).isZero();
        assertThat(attemptRepository.findByEvent_IdOrderByAttemptedAtAscAttemptNumberAsc(exhaustedStaleEvent.getId()))
                .hasSize(4);
    }

    private AtomicInteger startFixedStatusServer(int statusCode, String body) throws Exception {
        AtomicInteger callCount = new AtomicInteger(0);
        byte[] reply = body.getBytes(StandardCharsets.UTF_8);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            exchange.getRequestBody().readAllBytes();
            callCount.incrementAndGet();
            exchange.sendResponseHeaders(statusCode, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.start();
        return callCount;
    }

    private void seedPriorAttempts(WebhookEvent event, int count, int httpStatus) {
        Instant baseTime = Instant.now().minusSeconds(300);
        for (int attemptNumber = 1; attemptNumber <= count; attemptNumber++) {
            attemptRepository.save(new DeliveryAttempt(
                    event,
                    attemptNumber,
                    httpStatus,
                    false,
                    "prior failure",
                    "Destination returned HTTP " + httpStatus,
                    15L,
                    baseTime.plusSeconds(attemptNumber * 10L)
            ));
        }
        attemptRepository.flush();
    }

    private WebhookEvent persistEvent(String targetUrl, int maxAttempts) {
        String secret = signatureService.generateSecret();
        Organization org = organizationRepository.save(new Organization("Scheduler Org", Instant.now()));
        WebhookEndpoint endpoint = endpointRepository.save(
                new WebhookEndpoint("Scheduler Listener", targetUrl, true, secret, org)
        );
        return eventRepository.saveAndFlush(
                new WebhookEvent(
                        "evt_" + System.nanoTime(),
                        "order.created",
                        "{\"id\":1}",
                        maxAttempts,
                        null,
                        Instant.now().minusSeconds(5),
                        endpoint
                )
        );
    }
}
