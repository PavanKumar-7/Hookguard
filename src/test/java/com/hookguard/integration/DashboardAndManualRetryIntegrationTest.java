package com.hookguard.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hookguard.entity.AppUser;
import com.hookguard.entity.DeliveryAttempt;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationMember;
import com.hookguard.entity.OrganizationRole;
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
import com.hookguard.security.HookGuardUserPrincipal;
import com.hookguard.security.OrganizationContext;
import com.hookguard.service.ManualRetryService;
import com.hookguard.service.WebhookSignatureService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "hookguard.scheduler.enabled=false",
        "hookguard.delivery.allow-private-targets=true",
        "hookguard.delivery.connect-timeout-ms=500",
        "hookguard.delivery.read-timeout-ms=500",
        "hookguard.retry.base-delay-seconds=10",
        "hookguard.retry.max-delay-seconds=3600",
        "hookguard.retry.max-automatic-attempts=4",
        "hookguard.retry.max-manual-attempts=1"
})
@AutoConfigureMockMvc
class DashboardAndManualRetryIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private WebhookSignatureService signatureService;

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
    private WebhookRetryScheduler retryScheduler;

    @Autowired
    private ManualRetryService manualRetryService;

    private HttpServer server;
    private Organization defaultOrganization;
    private HookGuardUserPrincipal testPrincipal;
    private OrganizationContext ownerContext;

    @BeforeEach
    void cleanDatabase() {
        attemptRepository.deleteAll();
        eventRepository.deleteAll();
        endpointRepository.deleteAll();
        memberRepository.deleteAll();
        organizationRepository.deleteAll();
        userRepository.deleteAll();
        defaultOrganization = organizationRepository.saveAndFlush(new Organization("Default Organization", Instant.now()));
        AppUser testUser = userRepository.saveAndFlush(
                new AppUser("dashboard-admin@example.com", "hashed", "Dashboard Admin", true, Instant.now())
        );
        memberRepository.saveAndFlush(
                new OrganizationMember(testUser, defaultOrganization, OrganizationRole.OWNER, Instant.now())
        );
        testPrincipal = new HookGuardUserPrincipal(testUser);
        ownerContext = new OrganizationContext(testUser.getId(), defaultOrganization.getId(), OrganizationRole.OWNER);
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void listsFiltersSortsPaginatesEventsAndHidesPayloadsAndSecrets() throws Exception {
        WebhookEndpoint ep1 = saveEndpoint("Orders", "http://127.0.0.1:9999/orders", true, "whsec_secret_1");
        WebhookEndpoint ep2 = saveEndpoint("Billing", "http://127.0.0.1:9999/billing", true, "whsec_secret_2");

        Instant baseTime = Instant.parse("2026-12-03T10:00:00Z");
        WebhookEvent e1 = saveEvent(ep1, "evt_oldest", WebhookEventStatus.PENDING, 0, 4, baseTime);
        WebhookEvent e2 = saveEvent(ep1, "evt_middle", WebhookEventStatus.DELIVERED, 1, 4, baseTime.plusSeconds(10));
        WebhookEvent e3 = saveEvent(ep2, "evt_newest", WebhookEventStatus.RETRYING, 2, 4, baseTime.plusSeconds(20));

        // Default listing: newest first, page 0, size 2 -> e3, e2; no payload or signingSecret
        MvcResult page0Result = mockMvc.perform(authedGet("/api/events").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].id").value(e3.getId()))
                .andExpect(jsonPath("$.content[1].id").value(e2.getId()))
                .andExpect(jsonPath("$.content[0].payload").doesNotExist())
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.first").value(true))
                .andExpect(jsonPath("$.last").value(false))
                .andReturn();
        assertThat(page0Result.getResponse().getContentAsString()).doesNotContain("whsec_");

        // Page 1 -> e1
        mockMvc.perform(authedGet("/api/events").param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(e1.getId()))
                .andExpect(jsonPath("$.last").value(true));

        // Filter by status and endpointId, sorted ascending
        mockMvc.perform(authedGet("/api/events")
                        .param("endpointId", ep1.getId().toString())
                        .param("sortDir", "asc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].id").value(e1.getId()))
                .andExpect(jsonPath("$.content[1].id").value(e2.getId()));

        mockMvc.perform(authedGet("/api/events").param("status", "RETRYING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(e3.getId()));

        // Event details exposes payload, never signingSecret
        MvcResult detailResult = mockMvc.perform(authedGet("/api/events/{id}", e1.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(e1.getId()))
                .andExpect(jsonPath("$.payload").value("{\"secretCheck\":true}"))
                .andExpect(jsonPath("$.endpoint.signingSecret").doesNotExist())
                .andReturn();
        assertThat(detailResult.getResponse().getContentAsString()).doesNotContain("whsec_");

        mockMvc.perform(authedGet("/api/events/999999"))
                .andExpect(status().isNotFound());
        mockMvc.perform(authedGet("/api/events/999999/attempts"))
                .andExpect(status().isNotFound());
    }

    @Test
    void enforcesFourAutomaticRetriesThenAllowsExactlyOneManualDeadLetterRetry() throws Exception {
        AtomicInteger responseStatus = new AtomicInteger(500);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            exchange.getRequestBody().readAllBytes();
            int status = responseStatus.get();
            byte[] reply = (status == 200 ? "ok" : "fail").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.start();

        // Register endpoint and ingest event via HTTP API so default maxAttempts=4 is verified end-to-end
        MvcResult endpointRes = mockMvc.perform(authedPost("/api/endpoints")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Lifecycle Listener",
                                  "targetUrl": "http://127.0.0.1:%d/webhook"
                                }
                                """.formatted(server.getAddress().getPort())))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode endpointJson = objectMapper.readTree(endpointRes.getResponse().getContentAsString());
        long endpointId = endpointJson.get("id").asLong();
        String secret = endpointJson.get("signingSecret").asText();

        byte[] payload = "{\"orderId\":500}".getBytes(StandardCharsets.UTF_8);
        String signature = signatureService.computeSignatureHeader(payload, secret);

        MvcResult ingestRes = mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpointId)
                        .with(anonymous())
                        .header("X-Event-Id", "evt_lifecycle_1")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", signature)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isAccepted())
                .andReturn();

        long eventId = objectMapper.readTree(ingestRes.getResponse().getContentAsString()).get("id").asLong();

        WebhookEvent ingested = eventRepository.findById(eventId).orElseThrow();
        assertThat(ingested.getMaxAttempts()).isEqualTo(4);

        // Execute 4 automatic attempts (all 500)
        for (int i = 1; i <= 4; i++) {
            retryScheduler.processDueEvents();
            WebhookEvent current = eventRepository.findById(eventId).orElseThrow();
            assertThat(current.getAttemptCount()).isEqualTo(i);
            if (i < 4) {
                assertThat(current.getStatus()).isEqualTo(WebhookEventStatus.RETRYING);
                current.setNextRetryAt(Instant.now().minusSeconds(1));
                eventRepository.saveAndFlush(current);
            } else {
                assertThat(current.getStatus()).isEqualTo(WebhookEventStatus.DEAD_LETTER);
                assertThat(current.getNextRetryAt()).isNull();
            }
        }

        // Scheduler must NOT pick up DEAD_LETTER
        assertThat(retryScheduler.processDueEvents()).isZero();

        // Attempt 5 (single manual retry) fails -> stays DEAD_LETTER, maxAttempts becomes 5, attemptCount=5
        mockMvc.perform(authedPost("/api/events/{id}/retry", eventId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attemptNumber").value(5))
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.eventStatus").value("DEAD_LETTER"));

        WebhookEvent afterFifthFailure = eventRepository.findById(eventId).orElseThrow();
        assertThat(afterFifthFailure.getAttemptCount()).isEqualTo(5);
        assertThat(afterFifthFailure.getMaxAttempts()).isEqualTo(5);
        assertThat(afterFifthFailure.isManualRetryUsed()).isTrue();
        assertThat(afterFifthFailure.getStatus()).isEqualTo(WebhookEventStatus.DEAD_LETTER);

        // Second manual retry must be rejected with 409 Conflict even if server is now healthy
        responseStatus.set(200);
        mockMvc.perform(authedPost("/api/events/{id}/retry", eventId))
                .andExpect(status().isConflict());

        // Verify all 5 DeliveryAttempt records remain intact in chronological order
        mockMvc.perform(authedGet("/api/events/{id}/attempts", eventId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(5))
                .andExpect(jsonPath("$[0].attemptNumber").value(1))
                .andExpect(jsonPath("$[4].attemptNumber").value(5));
    }

    @Test
    void deadLetterManualRetryMarksDeliveredWhenFifthAttemptSucceedsAndBlocksFurtherRetries() throws Exception {
        AtomicInteger responseStatus = new AtomicInteger(500);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            exchange.getRequestBody().readAllBytes();
            int status = responseStatus.get();
            byte[] reply = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.start();

        WebhookEndpoint endpoint = saveEndpoint(
                "Orders",
                "http://127.0.0.1:" + server.getAddress().getPort() + "/webhook",
                true,
                signatureService.generateSecret()
        );
        WebhookEvent event = saveEvent(endpoint, "evt_dl_success", WebhookEventStatus.DEAD_LETTER, 4, 4, Instant.now());

        responseStatus.set(200);
        mockMvc.perform(authedPost("/api/events/{id}/retry", event.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attemptNumber").value(5))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.eventStatus").value("DELIVERED"));

        // Further manual retry on DELIVERED must fail with 409
        mockMvc.perform(authedPost("/api/events/{id}/retry", event.getId()))
                .andExpect(status().isConflict());

        WebhookEvent reloaded = eventRepository.findById(event.getId()).orElseThrow();
        assertThat(reloaded.isManualRetryUsed()).isTrue();
        assertThat(reloaded.getStatus()).isEqualTo(WebhookEventStatus.DELIVERED);
    }

    @Test
    void rejectsManualRetryForDeliveredAndProcessingEvents() throws Exception {
        WebhookEndpoint endpoint = saveEndpoint("Orders", "http://127.0.0.1:9999/webhook", true, "whsec_secret");
        WebhookEvent delivered = saveEvent(endpoint, "evt_del", WebhookEventStatus.DELIVERED, 1, 4, Instant.now());
        WebhookEvent processing = saveEvent(endpoint, "evt_proc", WebhookEventStatus.PROCESSING, 0, 4, Instant.now());

        mockMvc.perform(authedPost("/api/events/{id}/retry", delivered.getId()))
                .andExpect(status().isConflict());
        mockMvc.perform(authedPost("/api/events/{id}/retry", processing.getId()))
                .andExpect(status().isConflict());
    }

    @Test
    void preventsDuplicateExecutionUnderConcurrentManualRetriesAndSchedulerVsManualRetryRace() throws Exception {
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
        WebhookEndpoint endpoint = saveEndpoint("Race Listener", url, true, signatureService.generateSecret());

        // 1. Two concurrent manual retries on DEAD_LETTER -> only 1 succeeds (attempt 5), other gets DeliveryNotEligibleException
        WebhookEvent deadLetterEvent = saveEvent(endpoint, "evt_concurrent_dl", WebhookEventStatus.DEAD_LETTER, 4, 4, Instant.now().minusSeconds(60));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            AtomicInteger successes = new AtomicInteger(0);
            AtomicInteger conflicts = new AtomicInteger(0);

            Runnable manualTask = () -> {
                ready.countDown();
                try {
                    start.await();
                    manualRetryService.retryEvent(ownerContext, deadLetterEvent.getId());
                    successes.incrementAndGet();
                } catch (DeliveryNotEligibleException ex) {
                    conflicts.incrementAndGet();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            };

            Future<?> f1 = pool.submit(manualTask);
            Future<?> f2 = pool.submit(manualTask);
            ready.await();
            start.countDown();
            f1.get();
            f2.get();

            assertThat(successes.get()).isEqualTo(1);
            assertThat(conflicts.get()).isEqualTo(1);
            assertThat(callCount.get()).isEqualTo(1);
            assertThat(attemptRepository.findByEvent_IdOrderByAttemptedAtAscAttemptNumberAsc(deadLetterEvent.getId())).hasSize(1);

            // 2. Concurrent scheduler vs manual retry on a due RETRYING event:
            // scheduler delivers the RETRYING event once, while manual retry is always rejected as ineligible.
            WebhookEvent retryingEvent = saveEvent(endpoint, "evt_race_sched", WebhookEventStatus.RETRYING, 1, 4, Instant.now().minusSeconds(30));
            retryingEvent.setNextRetryAt(Instant.now().minusSeconds(5));
            eventRepository.saveAndFlush(retryingEvent);

            CountDownLatch ready2 = new CountDownLatch(2);
            CountDownLatch start2 = new CountDownLatch(1);
            AtomicInteger manualOutcomeCount = new AtomicInteger(0);
            AtomicInteger manualRejections = new AtomicInteger(0);

            Future<?> sFuture = pool.submit(() -> {
                ready2.countDown();
                try {
                    start2.await();
                    retryScheduler.processDueEvents();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            });
            Future<?> mFuture = pool.submit(() -> {
                ready2.countDown();
                try {
                    start2.await();
                    manualRetryService.retryEvent(ownerContext, retryingEvent.getId());
                    manualOutcomeCount.incrementAndGet();
                } catch (DeliveryNotEligibleException expected) {
                    manualRejections.incrementAndGet();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            });

            ready2.await();
            start2.countDown();
            sFuture.get();
            mFuture.get();

            assertThat(callCount.get()).isEqualTo(2);
            assertThat(manualOutcomeCount.get()).isZero();
            assertThat(manualRejections.get()).isEqualTo(1);
            assertThat(attemptRepository.findByEvent_IdOrderByAttemptedAtAscAttemptNumberAsc(retryingEvent.getId())).hasSize(1);
            WebhookEvent reloaded = eventRepository.findById(retryingEvent.getId()).orElseThrow();
            assertThat(reloaded.getStatus()).isEqualTo(WebhookEventStatus.DELIVERED);
            assertThat(reloaded.isManualRetryUsed()).isFalse();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void computesAccurateDashboardStatsAcrossAllStatusesAndAttempts() throws Exception {
        WebhookEndpoint endpoint = saveEndpoint("Stats Listener", "http://127.0.0.1:9999/stats", true, "whsec_secret");

        saveEvent(endpoint, "evt_p", WebhookEventStatus.PENDING, 0, 4, Instant.now());
        WebhookEvent proc = saveEvent(endpoint, "evt_pr", WebhookEventStatus.PROCESSING, 0, 4, Instant.now());
        proc.setProcessingStartedAt(Instant.now());
        eventRepository.saveAndFlush(proc);

        WebhookEvent retrying = saveEvent(endpoint, "evt_r", WebhookEventStatus.RETRYING, 1, 4, Instant.now());
        WebhookEvent delivered = saveEvent(endpoint, "evt_d", WebhookEventStatus.DELIVERED, 2, 4, Instant.now());
        WebhookEvent dead = saveEvent(endpoint, "evt_dl", WebhookEventStatus.DEAD_LETTER, 4, 4, Instant.now());

        attemptRepository.saveAndFlush(new DeliveryAttempt(retrying, 1, 500, false, "err", "HTTP 500", 10L, Instant.now()));
        attemptRepository.saveAndFlush(new DeliveryAttempt(delivered, 1, 500, false, "err", "HTTP 500", 12L, Instant.now()));
        attemptRepository.saveAndFlush(new DeliveryAttempt(delivered, 2, 200, true, "ok", null, 8L, Instant.now()));
        attemptRepository.saveAndFlush(new DeliveryAttempt(dead, 1, null, false, null, "Timeout", 500L, Instant.now()));

        mockMvc.perform(authedGet("/api/dashboard/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalEvents").value(5))
                .andExpect(jsonPath("$.pendingEvents").value(1))
                .andExpect(jsonPath("$.processingEvents").value(1))
                .andExpect(jsonPath("$.retryingEvents").value(1))
                .andExpect(jsonPath("$.deliveredEvents").value(1))
                .andExpect(jsonPath("$.deadLetterEvents").value(1))
                .andExpect(jsonPath("$.totalAttempts").value(4))
                .andExpect(jsonPath("$.successfulAttempts").value(1))
                .andExpect(jsonPath("$.failedAttempts").value(3));
    }

    @Test
    void rejectsManualRetryForInactiveEndpointNotFoundAndInvalidIdsWithoutSideEffects() throws Exception {
        WebhookEndpoint inactiveEndpoint = saveEndpoint("Inactive Billing", "http://127.0.0.1:9999/billing", false, "whsec_inactive");

        WebhookEvent inactiveDeadLetter = saveEvent(
                inactiveEndpoint, "evt_inactive_dl", WebhookEventStatus.DEAD_LETTER, 4, 4, Instant.now()
        );

        // DEAD_LETTER on inactive endpoint -> 409 Conflict
        mockMvc.perform(authedPost("/api/events/{id}/retry", inactiveDeadLetter.getId()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Conflict"))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        // Nonexistent ID -> 404 Not Found
        mockMvc.perform(authedPost("/api/events/999999/retry"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("Not Found"))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        // Zero and negative event IDs -> 400 Bad Request
        for (long invalidId : new long[]{0L, -1L}) {
            mockMvc.perform(authedPost("/api/events/{id}/retry", invalidId))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.error").value("Bad Request"))
                    .andExpect(jsonPath("$.message").isNotEmpty())
                    .andExpect(jsonPath("$.timestamp").isNotEmpty());
        }

        // Verify no DeliveryAttempt records created and event state remains unchanged
        assertThat(attemptRepository.count()).isZero();

        WebhookEvent reloadedInactiveDl = eventRepository.findById(inactiveDeadLetter.getId()).orElseThrow();
        assertThat(reloadedInactiveDl.getStatus()).isEqualTo(WebhookEventStatus.DEAD_LETTER);
        assertThat(reloadedInactiveDl.getAttemptCount()).isEqualTo(4);
        assertThat(reloadedInactiveDl.isManualRetryUsed()).isFalse();
    }

    @Test
    void rejectsManualRetryForPendingRetryingAndAlreadyRetriedDeadLetterWithoutSideEffects() throws Exception {
        WebhookEndpoint activeEndpoint = saveEndpoint("Active Orders", "http://127.0.0.1:9999/orders", true, "whsec_active");

        WebhookEvent pending = saveEvent(activeEndpoint, "evt_pending_reject", WebhookEventStatus.PENDING, 0, 4, Instant.now());
        WebhookEvent retrying = saveEvent(activeEndpoint, "evt_retrying_reject", WebhookEventStatus.RETRYING, 1, 4, Instant.now());
        WebhookEvent usedDeadLetter = saveEvent(activeEndpoint, "evt_used_dl_reject", WebhookEventStatus.DEAD_LETTER, 4, 4, Instant.now());
        ReflectionTestUtils.setField(usedDeadLetter, "manualRetryUsed", true);
        usedDeadLetter = eventRepository.saveAndFlush(usedDeadLetter);

        for (WebhookEvent ineligible : List.of(pending, retrying, usedDeadLetter)) {
            mockMvc.perform(authedPost("/api/events/{id}/retry", ineligible.getId()))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.status").value(409))
                    .andExpect(jsonPath("$.error").value("Conflict"))
                    .andExpect(jsonPath("$.message").isNotEmpty())
                    .andExpect(jsonPath("$.timestamp").isNotEmpty());
        }

        assertThat(attemptRepository.count()).isZero();

        WebhookEvent reloadedPending = eventRepository.findById(pending.getId()).orElseThrow();
        assertThat(reloadedPending.getStatus()).isEqualTo(WebhookEventStatus.PENDING);
        assertThat(reloadedPending.getAttemptCount()).isZero();
        assertThat(reloadedPending.isManualRetryUsed()).isFalse();

        WebhookEvent reloadedRetrying = eventRepository.findById(retrying.getId()).orElseThrow();
        assertThat(reloadedRetrying.getStatus()).isEqualTo(WebhookEventStatus.RETRYING);
        assertThat(reloadedRetrying.getAttemptCount()).isEqualTo(1);
        assertThat(reloadedRetrying.isManualRetryUsed()).isFalse();

        WebhookEvent reloadedUsedDl = eventRepository.findById(usedDeadLetter.getId()).orElseThrow();
        assertThat(reloadedUsedDl.getStatus()).isEqualTo(WebhookEventStatus.DEAD_LETTER);
        assertThat(reloadedUsedDl.getAttemptCount()).isEqualTo(4);
        assertThat(reloadedUsedDl.isManualRetryUsed()).isTrue();
    }

    @Test
    void listsEventsWithCombinedFiltersEmptyPagesAndRejectsInvalidQueryParameters() throws Exception {
        WebhookEndpoint ep1 = saveEndpoint("Orders", "http://127.0.0.1:9999/orders", true, "whsec_secret_1");
        WebhookEndpoint ep2 = saveEndpoint("Billing", "http://127.0.0.1:9999/billing", true, "whsec_secret_2");

        Instant baseTime = Instant.parse("2026-12-03T11:00:00Z");
        saveEvent(ep1, "evt_ep1_pending", WebhookEventStatus.PENDING, 0, 4, baseTime);
        WebhookEvent ep1Retrying = saveEvent(ep1, "evt_ep1_retrying", WebhookEventStatus.RETRYING, 1, 4, baseTime.plusSeconds(10));
        saveEvent(ep2, "evt_ep2_retrying", WebhookEventStatus.RETRYING, 1, 4, baseTime.plusSeconds(20));
        saveEvent(ep2, "evt_ep2_delivered", WebhookEventStatus.DELIVERED, 1, 4, baseTime.plusSeconds(30));

        // 1. Combined status + endpointId filters return only the matching intersection
        mockMvc.perform(authedGet("/api/events")
                        .param("status", "RETRYING")
                        .param("endpointId", ep1.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(ep1Retrying.getId()))
                .andExpect(jsonPath("$.content[0].endpointId").value(ep1.getId()))
                .andExpect(jsonPath("$.content[0].status").value("RETRYING"))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.totalPages").value(1))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.first").value(true))
                .andExpect(jsonPath("$.last").value(true));

        // 2. Valid page beyond available results returns empty content with preserved pagination metadata
        mockMvc.perform(authedGet("/api/events")
                        .param("page", "5")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray())
                .andExpect(jsonPath("$.content.length()").value(0))
                .andExpect(jsonPath("$.page").value(5))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.totalElements").value(4))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.first").value(false))
                .andExpect(jsonPath("$.last").value(true));

        // 3. Invalid page, size, sort direction and status query parameters return 400 ApiErrorResponse
        String[][] invalidQueryParams = {
                {"page", "-1"},
                {"size", "0"},
                {"size", "101"},
                {"sortDir", "invalid"},
                {"status", "INVALID_STATUS"}
        };

        for (String[] pair : invalidQueryParams) {
            mockMvc.perform(authedGet("/api/events").param(pair[0], pair[1]))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.error").value("Bad Request"))
                    .andExpect(jsonPath("$.message").isNotEmpty())
                    .andExpect(jsonPath("$.timestamp").isNotEmpty());
        }
    }

    @Test
    void returnsZeroedDashboardStatsWhenDatabaseIsEmpty() throws Exception {
        mockMvc.perform(authedGet("/api/dashboard/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalEvents").value(0))
                .andExpect(jsonPath("$.pendingEvents").value(0))
                .andExpect(jsonPath("$.processingEvents").value(0))
                .andExpect(jsonPath("$.retryingEvents").value(0))
                .andExpect(jsonPath("$.deliveredEvents").value(0))
                .andExpect(jsonPath("$.deadLetterEvents").value(0))
                .andExpect(jsonPath("$.totalAttempts").value(0))
                .andExpect(jsonPath("$.successfulAttempts").value(0))
                .andExpect(jsonPath("$.failedAttempts").value(0));
    }

    @Test
    void successfulManualRetryReturnsAllDeliveryAttemptResultFields() throws Exception {
        String responseBody = "{\"received\":true}";
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] reply = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.start();

        WebhookEndpoint endpoint = saveEndpoint(
                "DTO Check Listener",
                "http://127.0.0.1:" + server.getAddress().getPort() + "/webhook",
                true,
                signatureService.generateSecret()
        );
        WebhookEvent event = saveEvent(endpoint, "evt_dto_fields", WebhookEventStatus.DEAD_LETTER, 4, 4, Instant.now());

        MvcResult mvcResult = mockMvc.perform(authedPost("/api/events/{id}/retry", event.getId()))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode json = objectMapper.readTree(mvcResult.getResponse().getContentAsString());
        List<DeliveryAttempt> attempts = attemptRepository
                .findByEvent_IdOrderByAttemptedAtAscAttemptNumberAsc(event.getId());
        assertThat(attempts).hasSize(1);
        DeliveryAttempt persisted = attempts.get(0);

        assertThat(json.has("attemptId")).isTrue();
        assertThat(json.get("attemptId").asLong()).isEqualTo(persisted.getId());
        assertThat(json.get("webhookEventId").asLong()).isEqualTo(event.getId());
        assertThat(json.get("attemptNumber").asInt()).isEqualTo(5);
        assertThat(json.get("httpStatus").asInt()).isEqualTo(200);
        assertThat(json.get("success").asBoolean()).isTrue();
        assertThat(json.get("eventStatus").asText()).isEqualTo("DELIVERED");
        assertThat(json.has("nextRetryAt")).isTrue();
        assertThat(json.get("nextRetryAt").isNull()).isTrue();
        assertThat(json.get("responseBodySummary").asText()).isEqualTo(responseBody);
        assertThat(json.has("errorMessage")).isTrue();
        assertThat(json.get("errorMessage").isNull()).isTrue();
        assertThat(json.get("durationMs").asLong()).isEqualTo(persisted.getDurationMs());
        assertThat(json.get("durationMs").asLong()).isGreaterThanOrEqualTo(0L);
        assertThat(Instant.parse(json.get("attemptedAt").asText()))
                .isCloseTo(persisted.getAttemptedAt(), within(1, ChronoUnit.MILLIS));
    }

    private WebhookEvent saveEvent(
            WebhookEndpoint endpoint,
            String eventId,
            WebhookEventStatus status,
            int attemptCount,
            int maxAttempts,
            Instant receivedAt
    ) {
        WebhookEvent event = new WebhookEvent(
                eventId,
                "order.created",
                "{\"secretCheck\":true}",
                maxAttempts,
                null,
                receivedAt,
                endpoint
        );
        event.setStatus(status);
        event.setAttemptCount(attemptCount);
        return eventRepository.saveAndFlush(event);
    }

    private MockHttpServletRequestBuilder authedGet(String url, Object... uriVars) {
        return get(url, uriVars)
                .with(user(testPrincipal))
                .header("X-Organization-Id", defaultOrganization.getId());
    }

    private MockHttpServletRequestBuilder authedPost(String url, Object... uriVars) {
        return post(url, uriVars)
                .with(user(testPrincipal))
                .with(csrf())
                .header("X-Organization-Id", defaultOrganization.getId());
    }

    private WebhookEndpoint saveEndpoint(String name, String targetUrl, boolean active, String secret) {
        Organization org = organizationRepository.findFirstByNameOrderByIdAsc("Default Organization")
                .orElseGet(() -> organizationRepository.save(new Organization("Default Organization", Instant.now())));
        return endpointRepository.save(new WebhookEndpoint(name, targetUrl, active, secret, org));
    }
}
