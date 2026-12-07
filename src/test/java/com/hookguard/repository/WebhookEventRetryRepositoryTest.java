package com.hookguard.repository;

import com.hookguard.entity.Organization;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.entity.WebhookEvent;
import com.hookguard.entity.WebhookEventStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
class WebhookEventRetryRepositoryTest {

    @Autowired
    private OrganizationJpaRepository organizationRepository;

    @Autowired
    private WebhookEndpointJpaRepository endpointRepository;

    @Autowired
    private WebhookEventJpaRepository eventRepository;

    @Test
    void findsEligiblePendingAndDueRetryingEventsRespectingBatchSize() {
        Instant now = Instant.parse("2026-12-03T12:00:00Z");
        WebhookEndpoint endpoint = saveDefaultEndpoint();

        WebhookEvent pendingNullRetry = saveEvent(endpoint, "evt_pending_null", WebhookEventStatus.PENDING, 0, 5, null, null, now.minusSeconds(30));
        WebhookEvent pendingPastRetry = saveEvent(endpoint, "evt_pending_past", WebhookEventStatus.PENDING, 0, 5, now.minusSeconds(10), null, now.minusSeconds(20));
        WebhookEvent retryingDue = saveEvent(endpoint, "evt_retrying_due", WebhookEventStatus.RETRYING, 1, 5, now.minusSeconds(5), null, now.minusSeconds(40));

        // Excluded events
        saveEvent(endpoint, "evt_pending_future", WebhookEventStatus.PENDING, 0, 5, now.plusSeconds(30), null, now);
        saveEvent(endpoint, "evt_retrying_future", WebhookEventStatus.RETRYING, 1, 5, now.plusSeconds(30), null, now);
        saveEvent(endpoint, "evt_delivered", WebhookEventStatus.DELIVERED, 1, 5, null, null, now);
        saveEvent(endpoint, "evt_dead_letter", WebhookEventStatus.DEAD_LETTER, 5, 5, null, null, now);
        saveEvent(endpoint, "evt_processing", WebhookEventStatus.PROCESSING, 0, 5, null, now.minusSeconds(2), now);
        saveEvent(endpoint, "evt_maxed", WebhookEventStatus.RETRYING, 5, 5, now.minusSeconds(5), null, now);

        List<Long> allEligible = eventRepository.findEligibleEventIdsForDelivery(now, PageRequest.of(0, 10));
        assertThat(allEligible).containsExactlyInAnyOrder(
                pendingNullRetry.getId(),
                pendingPastRetry.getId(),
                retryingDue.getId()
        );

        List<Long> limitedBatch = eventRepository.findEligibleEventIdsForDelivery(now, PageRequest.of(0, 2));
        assertThat(limitedBatch).hasSize(2);
    }

    @Test
    void atomicClaimSetsProcessingAndPreventsSecondClaimAndClearsContext() {
        Instant now = Instant.parse("2026-12-03T12:00:00Z");
        WebhookEndpoint endpoint = saveDefaultEndpoint();
        WebhookEvent event = saveEvent(endpoint, "evt_claim", WebhookEventStatus.PENDING, 0, 5, null, null, now);

        int firstClaim = eventRepository.claimForProcessing(event.getId(), now);
        int secondClaim = eventRepository.claimForProcessing(event.getId(), now.plusSeconds(1));

        assertThat(firstClaim).isEqualTo(1);
        assertThat(secondClaim).isZero();

        WebhookEvent reloaded = eventRepository.findById(event.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(WebhookEventStatus.PROCESSING);
        assertThat(reloaded.getProcessingStartedAt()).isEqualTo(now);
    }

    @Test
    void recoversOnlyStaleProcessingEventsAndNeverOverwritesCompletedOrFreshEvents() {
        Instant now = Instant.parse("2026-12-03T12:00:00Z");
        Instant cutoff = now.minusSeconds(60);
        WebhookEndpoint endpoint = saveDefaultEndpoint();

        WebhookEvent staleFirstAttempt = saveEvent(endpoint, "evt_stale_0", WebhookEventStatus.PROCESSING, 0, 5, null, cutoff.minusSeconds(10), now.minusSeconds(120));
        WebhookEvent staleRetryAttempt = saveEvent(endpoint, "evt_stale_2", WebhookEventStatus.PROCESSING, 2, 5, null, cutoff.minusSeconds(30), now.minusSeconds(200));
        WebhookEvent freshProcessing = saveEvent(endpoint, "evt_fresh", WebhookEventStatus.PROCESSING, 0, 5, null, now.minusSeconds(10), now.minusSeconds(10));
        WebhookEvent alreadyDelivered = saveEvent(endpoint, "evt_done", WebhookEventStatus.DELIVERED, 1, 5, null, cutoff.minusSeconds(90), now.minusSeconds(200));

        int recoveredCount = eventRepository.recoverStaleProcessingEvents(cutoff, now);
        assertThat(recoveredCount).isEqualTo(2);

        WebhookEvent reloadedStale0 = eventRepository.findById(staleFirstAttempt.getId()).orElseThrow();
        assertThat(reloadedStale0.getStatus()).isEqualTo(WebhookEventStatus.PENDING);
        assertThat(reloadedStale0.getProcessingStartedAt()).isNull();
        assertThat(reloadedStale0.getNextRetryAt()).isEqualTo(now);

        WebhookEvent reloadedStale2 = eventRepository.findById(staleRetryAttempt.getId()).orElseThrow();
        assertThat(reloadedStale2.getStatus()).isEqualTo(WebhookEventStatus.RETRYING);
        assertThat(reloadedStale2.getProcessingStartedAt()).isNull();
        assertThat(reloadedStale2.getNextRetryAt()).isEqualTo(now);

        WebhookEvent reloadedFresh = eventRepository.findById(freshProcessing.getId()).orElseThrow();
        assertThat(reloadedFresh.getStatus()).isEqualTo(WebhookEventStatus.PROCESSING);
        assertThat(reloadedFresh.getProcessingStartedAt()).isEqualTo(now.minusSeconds(10));

        WebhookEvent reloadedDone = eventRepository.findById(alreadyDelivered.getId()).orElseThrow();
        assertThat(reloadedDone.getStatus()).isEqualTo(WebhookEventStatus.DELIVERED);
    }

    @Test
    void recoversExhaustedStaleProcessingEventToDeadLetterWithNullNextRetryAt() {
        Instant now = Instant.parse("2026-12-03T12:00:00Z");
        Instant cutoff = now.minusSeconds(60);
        WebhookEndpoint endpoint = saveDefaultEndpoint();

        WebhookEvent staleExhausted = saveEvent(
                endpoint,
                "evt_stale_maxed",
                WebhookEventStatus.PROCESSING,
                5,
                5,
                now.minusSeconds(30),
                cutoff.minusSeconds(15),
                now.minusSeconds(300)
        );

        int recoveredCount = eventRepository.recoverStaleProcessingEvents(cutoff, now);
        assertThat(recoveredCount).isEqualTo(1);

        WebhookEvent reloaded = eventRepository.findById(staleExhausted.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(WebhookEventStatus.DEAD_LETTER);
        assertThat(reloaded.getProcessingStartedAt()).isNull();
        assertThat(reloaded.getNextRetryAt()).isNull();
    }

    @Test
    void claimDeadLetterForManualProcessingOnlyClaimsUnusedDeadLetterEventsAtomically() {
        Instant now = Instant.parse("2026-12-03T12:00:00Z");
        WebhookEndpoint endpoint = saveDefaultEndpoint();
        Long organizationId = endpoint.getOrganization().getId();
        Organization otherOrg = organizationRepository.save(new Organization("Other Org", now));

        WebhookEvent deadLetter = saveEvent(endpoint, "evt_dl_claim", WebhookEventStatus.DEAD_LETTER, 4, 4, null, null, now.minusSeconds(60));
        WebhookEvent pending = saveEvent(endpoint, "evt_pend_claim", WebhookEventStatus.PENDING, 0, 4, null, null, now);
        WebhookEvent retrying = saveEvent(endpoint, "evt_ret_claim", WebhookEventStatus.RETRYING, 1, 4, now, null, now);
        WebhookEvent delivered = saveEvent(endpoint, "evt_del_claim", WebhookEventStatus.DELIVERED, 1, 4, null, null, now);
        WebhookEvent processing = saveEvent(endpoint, "evt_proc_claim", WebhookEventStatus.PROCESSING, 1, 4, null, now, now);

        int wrongOrgClaim = eventRepository.claimDeadLetterForManualProcessing(deadLetter.getId(), otherOrg.getId(), 5, now);
        assertThat(wrongOrgClaim).isZero();

        int firstClaim = eventRepository.claimDeadLetterForManualProcessing(deadLetter.getId(), organizationId, 5, now);
        int secondClaim = eventRepository.claimDeadLetterForManualProcessing(deadLetter.getId(), organizationId, 5, now.plusSeconds(1));

        assertThat(firstClaim).isEqualTo(1);
        assertThat(secondClaim).isZero();

        WebhookEvent reloadedDeadLetter = eventRepository.findById(deadLetter.getId()).orElseThrow();
        assertThat(reloadedDeadLetter.getStatus()).isEqualTo(WebhookEventStatus.PROCESSING);
        assertThat(reloadedDeadLetter.isManualRetryUsed()).isTrue();
        assertThat(reloadedDeadLetter.getMaxAttempts()).isEqualTo(5);
        assertThat(reloadedDeadLetter.getProcessingStartedAt()).isEqualTo(now);
        assertThat(reloadedDeadLetter.getNextRetryAt()).isNull();

        assertThat(eventRepository.claimDeadLetterForManualProcessing(pending.getId(), organizationId, 5, now)).isZero();
        assertThat(eventRepository.claimDeadLetterForManualProcessing(retrying.getId(), organizationId, 5, now)).isZero();
        assertThat(eventRepository.claimDeadLetterForManualProcessing(delivered.getId(), organizationId, 5, now)).isZero();
        assertThat(eventRepository.claimDeadLetterForManualProcessing(processing.getId(), organizationId, 5, now)).isZero();
    }

    private WebhookEvent saveEvent(
            WebhookEndpoint endpoint,
            String eventId,
            WebhookEventStatus status,
            int attemptCount,
            int maxAttempts,
            Instant nextRetryAt,
            Instant processingStartedAt,
            Instant receivedAt
    ) {
        WebhookEvent event = new WebhookEvent(
                eventId,
                "order.created",
                "{\"id\":1}",
                maxAttempts,
                nextRetryAt,
                receivedAt,
                endpoint
        );
        event.setStatus(status);
        event.setAttemptCount(attemptCount);
        event.setProcessingStartedAt(processingStartedAt);
        return eventRepository.saveAndFlush(event);
    }

    private WebhookEndpoint saveDefaultEndpoint() {
        Organization org = organizationRepository.save(new Organization("Test Org", Instant.now()));
        return endpointRepository.save(new WebhookEndpoint("Orders", "https://example.com/orders", true, "whsec_test", org));
    }
}
