package com.hookguard.scheduler;

import com.hookguard.exception.DeliveryNotEligibleException;
import com.hookguard.exception.EndpointInactiveException;
import com.hookguard.exception.InvalidDestinationUrlException;
import com.hookguard.exception.WebhookEventNotFoundException;
import com.hookguard.repository.WebhookEventJpaRepository;
import com.hookguard.service.DeliveryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

@Component
public class WebhookRetryScheduler implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(WebhookRetryScheduler.class);
    private static final int DEFAULT_WORKER_THREADS = 4;
    private static final int CANDIDATE_SCAN_MULTIPLIER = 5;

    private final WebhookEventJpaRepository eventRepository;
    private final DeliveryService deliveryService;
    private final TransactionTemplate transactionTemplate;
    private final int batchSize;
    private final long staleProcessingTimeoutSeconds;
    private final ExecutorService workerExecutor;

    public WebhookRetryScheduler(
            WebhookEventJpaRepository eventRepository,
            DeliveryService deliveryService,
            TransactionTemplate transactionTemplate,
            int batchSize,
            long staleProcessingTimeoutSeconds
    ) {
        this(eventRepository, deliveryService, transactionTemplate, batchSize, staleProcessingTimeoutSeconds, 1);
    }

    @Autowired
    public WebhookRetryScheduler(
            WebhookEventJpaRepository eventRepository,
            DeliveryService deliveryService,
            TransactionTemplate transactionTemplate,
            @Value("${hookguard.retry.batch-size:20}") int batchSize,
            @Value("${hookguard.retry.stale-processing-timeout-seconds:60}") long staleProcessingTimeoutSeconds,
            @Value("${hookguard.scheduler.worker-threads:" + DEFAULT_WORKER_THREADS + "}") int workerThreads
    ) {
        this.eventRepository = eventRepository;
        this.deliveryService = deliveryService;
        this.transactionTemplate = transactionTemplate;
        this.batchSize = Math.max(1, batchSize);
        this.staleProcessingTimeoutSeconds = staleProcessingTimeoutSeconds;
        int normalizedWorkers = Math.max(1, workerThreads);
        this.workerExecutor = normalizedWorkers > 1
                ? Executors.newFixedThreadPool(normalizedWorkers, runnable -> {
                    Thread thread = new Thread(runnable, "hookguard-delivery-worker");
                    thread.setDaemon(true);
                    return thread;
                })
                : null;
    }

    @Scheduled(fixedDelayString = "${hookguard.retry.poll-interval-ms:5000}")
    public void runScheduledCycle() {
        processDueEvents();
    }

    public int processDueEvents() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Instant staleCutoff = now.minusSeconds(staleProcessingTimeoutSeconds);
        transactionTemplate.executeWithoutResult(
                status -> eventRepository.recoverStaleProcessingEvents(staleCutoff, now)
        );

        List<Long> fairBatch = selectFairDueBatch(now);
        if (fairBatch.isEmpty()) {
            return 0;
        }

        if (workerExecutor == null || fairBatch.size() == 1) {
            int processedCount = 0;
            for (Long eventId : fairBatch) {
                if (deliverSingleEventSafely(eventId)) {
                    processedCount++;
                }
            }
            return processedCount;
        }

        AtomicInteger processedCount = new AtomicInteger(0);
        List<CompletableFuture<Void>> futures = fairBatch.stream()
                .map(eventId -> CompletableFuture.runAsync(() -> {
                    if (deliverSingleEventSafely(eventId)) {
                        processedCount.incrementAndGet();
                    }
                }, workerExecutor))
                .toList();

        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
        return processedCount.get();
    }

    private List<Long> selectFairDueBatch(Instant now) {
        int scanLimit = Math.max(batchSize, batchSize * CANDIDATE_SCAN_MULTIPLIER);
        List<Object[]> orgCandidates = eventRepository.findEligibleEventIdsWithOrganization(
                now,
                PageRequest.of(0, scanLimit)
        );

        if (orgCandidates == null || orgCandidates.isEmpty()) {
            List<Long> fallback = eventRepository.findEligibleEventIdsForDelivery(now, PageRequest.of(0, batchSize));
            return fallback != null ? fallback : List.of();
        }

        return interleaveByOrganization(orgCandidates, batchSize);
    }

    static List<Long> interleaveByOrganization(List<Object[]> candidates, int maxBatchSize) {
        Map<Long, Deque<Long>> perOrgQueues = new LinkedHashMap<>();
        for (Object[] row : candidates) {
            if (row == null || row.length < 2 || row[0] == null || row[1] == null) {
                continue;
            }
            Long eventId = ((Number) row[0]).longValue();
            Long orgId = ((Number) row[1]).longValue();
            perOrgQueues.computeIfAbsent(orgId, ignored -> new ArrayDeque<>()).addLast(eventId);
        }

        List<Long> result = new ArrayList<>(Math.min(maxBatchSize, candidates.size()));
        List<Deque<Long>> activeQueues = new ArrayList<>(perOrgQueues.values());
        while (result.size() < maxBatchSize && !activeQueues.isEmpty()) {
            List<Deque<Long>> nextRound = new ArrayList<>(activeQueues.size());
            for (Deque<Long> queue : activeQueues) {
                if (result.size() >= maxBatchSize) {
                    break;
                }
                Long nextEventId = queue.pollFirst();
                if (nextEventId != null) {
                    result.add(nextEventId);
                }
                if (!queue.isEmpty()) {
                    nextRound.add(queue);
                }
            }
            activeQueues = nextRound;
        }
        return result;
    }

    private boolean deliverSingleEventSafely(Long eventId) {
        try {
            deliveryService.deliverEvent(eventId);
            return true;
        } catch (DeliveryNotEligibleException
                 | EndpointInactiveException
                 | InvalidDestinationUrlException
                 | WebhookEventNotFoundException ex) {
            log.debug("Skipped webhook event {} during scheduled delivery: {}", eventId, ex.getMessage());
            return false;
        } catch (RuntimeException ex) {
            log.warn("Unexpected failure during scheduled delivery for event {}: {}", eventId, ex.getMessage());
            return false;
        }
    }

    @Override
    public void destroy() {
        if (workerExecutor != null) {
            workerExecutor.shutdownNow();
        }
    }
}
