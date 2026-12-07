package com.hookguard.integration;

import com.hookguard.entity.DeliveryAttempt;
import com.hookguard.entity.Organization;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.entity.WebhookEvent;
import com.hookguard.entity.WebhookEventStatus;
import com.hookguard.repository.AppUserJpaRepository;
import com.hookguard.repository.DeliveryAttemptJpaRepository;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
import com.hookguard.scheduler.WebhookRetryScheduler;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "hookguard.scheduler.enabled=false",
        "hookguard.delivery.allow-private-targets=true",
        "hookguard.delivery.connect-timeout-ms=500",
        "hookguard.delivery.read-timeout-ms=2000",
        "hookguard.delivery.total-deadline-ms=2500",
        "hookguard.retry.batch-size=4",
        "hookguard.scheduler.worker-threads=4"
})
class SchedulerFairnessAndConcurrencyIntegrationTest {

    @Autowired
    private WebhookRetryScheduler retryScheduler;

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
    void deliversFairlyAcrossOrganizationsWhenOneTenantHasBacklogAndSlowTargets() throws Exception {
        AtomicInteger slowHits = new AtomicInteger(0);
        AtomicInteger fastHits = new AtomicInteger(0);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/slow-org-a", exchange -> {
            exchange.getRequestBody().readAllBytes();
            slowHits.incrementAndGet();
            try {
                Thread.sleep(300);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] reply = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.createContext("/fast-org-b", exchange -> {
            exchange.getRequestBody().readAllBytes();
            fastHits.incrementAndGet();
            byte[] reply = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        Instant baseTime = Instant.now().minusSeconds(60);
        Organization orgA = organizationRepository.saveAndFlush(new Organization("Slow Backlog Org A", baseTime));
        Organization orgB = organizationRepository.saveAndFlush(new Organization("Fast Tenant Org B", baseTime));

        WebhookEndpoint slowEndpoint = endpointRepository.saveAndFlush(
                new WebhookEndpoint("Slow A", "http://127.0.0.1:" + port + "/slow-org-a", true, signatureService.generateSecret(), orgA)
        );
        WebhookEndpoint fastEndpoint = endpointRepository.saveAndFlush(
                new WebhookEndpoint("Fast B", "http://127.0.0.1:" + port + "/fast-org-b", true, signatureService.generateSecret(), orgB)
        );

        // Enqueue 8 older events for Org A before Org B's 2 events
        for (int i = 0; i < 8; i++) {
            eventRepository.saveAndFlush(new WebhookEvent(
                    "evt_a_" + i,
                    "order.created",
                    "{\"org\":\"A\"}",
                    4,
                    null,
                    baseTime.plusSeconds(i),
                    slowEndpoint
            ));
        }
        List<WebhookEvent> orgBEvents = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            orgBEvents.add(eventRepository.saveAndFlush(new WebhookEvent(
                    "evt_b_" + i,
                    "order.created",
                    "{\"org\":\"B\"}",
                    4,
                    null,
                    baseTime.plusSeconds(20 + i),
                    fastEndpoint
            )));
        }

        // Single cycle with batchSize=4 must interleave Org A and Org B instead of starving Org B
        int processed = retryScheduler.processDueEvents();
        assertThat(processed).isEqualTo(4);
        assertThat(fastHits.get()).isEqualTo(2);
        assertThat(slowHits.get()).isEqualTo(2);

        for (WebhookEvent bEvent : orgBEvents) {
            WebhookEvent reloaded = eventRepository.findById(bEvent.getId()).orElseThrow();
            assertThat(reloaded.getStatus()).isEqualTo(WebhookEventStatus.DELIVERED);
        }
    }

    @Test
    void concurrentSchedulerInvocationsNeverDoubleDeliverSameEvent() throws Exception {
        AtomicInteger totalDeliveries = new AtomicInteger(0);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/once", exchange -> {
            exchange.getRequestBody().readAllBytes();
            totalDeliveries.incrementAndGet();
            try {
                Thread.sleep(100);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] reply = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.start();

        Instant now = Instant.now().minusSeconds(10);
        Organization org = organizationRepository.saveAndFlush(new Organization("Concurrent Scheduler Org", now));
        WebhookEndpoint endpoint = endpointRepository.saveAndFlush(
                new WebhookEndpoint("Once Hook", "http://127.0.0.1:" + server.getAddress().getPort() + "/once", true, signatureService.generateSecret(), org)
        );
        WebhookEvent event = eventRepository.saveAndFlush(
                new WebhookEvent("evt_once_1", "order.created", "{\"id\":1}", 4, null, now, endpoint)
        );

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                tasks.add(() -> retryScheduler.processDueEvents());
            }
            List<Future<Integer>> results = pool.invokeAll(tasks);
            int sumProcessed = 0;
            for (Future<Integer> future : results) {
                sumProcessed += future.get(10, TimeUnit.SECONDS);
            }
            assertThat(sumProcessed).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        assertThat(totalDeliveries.get()).isEqualTo(1);
        List<DeliveryAttempt> attempts = attemptRepository.findByEvent_IdOrderByAttemptedAtAscAttemptNumberAsc(event.getId());
        assertThat(attempts).hasSize(1);
    }
}
