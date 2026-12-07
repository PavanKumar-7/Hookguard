package com.hookguard.scheduler;

import com.hookguard.exception.DeliveryNotEligibleException;
import com.hookguard.exception.EndpointInactiveException;
import com.hookguard.exception.InvalidDestinationUrlException;
import com.hookguard.exception.WebhookEventNotFoundException;
import com.hookguard.repository.WebhookEventJpaRepository;
import com.hookguard.service.DeliveryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Component
public class WebhookRetryScheduler {

    private static final Logger log = LoggerFactory.getLogger(WebhookRetryScheduler.class);

    private final WebhookEventJpaRepository eventRepository;
    private final DeliveryService deliveryService;
    private final TransactionTemplate transactionTemplate;
    private final int batchSize;
    private final long staleProcessingTimeoutSeconds;

    public WebhookRetryScheduler(
            WebhookEventJpaRepository eventRepository,
            DeliveryService deliveryService,
            TransactionTemplate transactionTemplate,
            @Value("${hookguard.retry.batch-size:20}") int batchSize,
            @Value("${hookguard.retry.stale-processing-timeout-seconds:60}") long staleProcessingTimeoutSeconds
    ) {
        this.eventRepository = eventRepository;
        this.deliveryService = deliveryService;
        this.transactionTemplate = transactionTemplate;
        this.batchSize = batchSize;
        this.staleProcessingTimeoutSeconds = staleProcessingTimeoutSeconds;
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

        List<Long> eligibleIds = eventRepository.findEligibleEventIdsForDelivery(
                now,
                PageRequest.of(0, batchSize)
        );

        int processedCount = 0;
        for (Long eventId : eligibleIds) {
            try {
                deliveryService.deliverEvent(eventId);
                processedCount++;
            } catch (DeliveryNotEligibleException
                     | EndpointInactiveException
                     | InvalidDestinationUrlException
                     | WebhookEventNotFoundException ex) {
                log.debug("Skipped webhook event {} during scheduled delivery: {}", eventId, ex.getMessage());
            } catch (RuntimeException ex) {
                log.warn("Unexpected failure during scheduled delivery for event {}: {}", eventId, ex.getMessage());
            }
        }
        return processedCount;
    }
}
