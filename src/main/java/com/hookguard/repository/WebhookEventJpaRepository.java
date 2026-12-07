package com.hookguard.repository;

import com.hookguard.dto.WebhookEventSummaryResponse;
import com.hookguard.entity.WebhookEvent;
import com.hookguard.entity.WebhookEventStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface WebhookEventJpaRepository extends JpaRepository<WebhookEvent, Long> {

    Optional<WebhookEvent> findByEndpoint_IdAndEventId(Long endpointId, String eventId);

    @Query("""
            SELECT e
              FROM WebhookEvent e
              JOIN FETCH e.endpoint ep
              JOIN FETCH ep.organization
             WHERE e.id = :id
            """)
    Optional<WebhookEvent> findWithEndpointById(@Param("id") Long id);

    @Query("""
            SELECT e
              FROM WebhookEvent e
              JOIN FETCH e.endpoint ep
              JOIN FETCH ep.organization
             WHERE e.id = :id
               AND ep.organization.id = :organizationId
            """)
    Optional<WebhookEvent> findWithEndpointByIdAndOrganizationId(
            @Param("id") Long id,
            @Param("organizationId") Long organizationId
    );

    boolean existsByIdAndEndpoint_Organization_Id(Long id, Long organizationId);

    boolean existsByEndpoint_Organization_Id(Long organizationId);

    boolean existsByEndpoint_Id(Long endpointId);

    @Query("""
            SELECT e.id
              FROM WebhookEvent e
             WHERE e.attemptCount < e.maxAttempts
               AND (
                    (e.status = com.hookguard.entity.WebhookEventStatus.PENDING
                        AND (e.nextRetryAt IS NULL OR e.nextRetryAt <= :now))
                    OR
                    (e.status = com.hookguard.entity.WebhookEventStatus.RETRYING
                        AND e.nextRetryAt IS NOT NULL
                        AND e.nextRetryAt <= :now)
               )
             ORDER BY COALESCE(e.nextRetryAt, e.receivedAt) ASC, e.id ASC
            """)
    List<Long> findEligibleEventIdsForDelivery(@Param("now") Instant now, Pageable pageable);

    @Query("""
            SELECT e.id, ep.organization.id
              FROM WebhookEvent e
              JOIN e.endpoint ep
             WHERE e.attemptCount < e.maxAttempts
               AND (
                    (e.status = com.hookguard.entity.WebhookEventStatus.PENDING
                        AND (e.nextRetryAt IS NULL OR e.nextRetryAt <= :now))
                    OR
                    (e.status = com.hookguard.entity.WebhookEventStatus.RETRYING
                        AND e.nextRetryAt IS NOT NULL
                        AND e.nextRetryAt <= :now)
               )
             ORDER BY COALESCE(e.nextRetryAt, e.receivedAt) ASC, e.id ASC
            """)
    List<Object[]> findEligibleEventIdsWithOrganization(@Param("now") Instant now, Pageable pageable);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE WebhookEvent e
               SET e.status = com.hookguard.entity.WebhookEventStatus.PROCESSING,
                   e.processingStartedAt = :now
             WHERE e.id = :eventId
               AND e.status IN (
                   com.hookguard.entity.WebhookEventStatus.PENDING,
                   com.hookguard.entity.WebhookEventStatus.RETRYING
               )
               AND e.attemptCount < e.maxAttempts
            """)
    int claimForProcessing(@Param("eventId") Long eventId, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE WebhookEvent e
               SET e.status = com.hookguard.entity.WebhookEventStatus.PROCESSING,
                   e.maxAttempts = e.attemptCount + 1,
                   e.manualRetryUsed = true,
                   e.processingStartedAt = :now,
                   e.nextRetryAt = null
             WHERE e.id = :eventId
               AND e.endpoint.id IN (
                   SELECT ep.id
                     FROM WebhookEndpoint ep
                    WHERE ep.organization.id = :organizationId
               )
               AND e.status = com.hookguard.entity.WebhookEventStatus.DEAD_LETTER
               AND e.manualRetryUsed = false
               AND e.attemptCount < :maxTotalAttempts
            """)
    int claimDeadLetterForManualProcessing(
            @Param("eventId") Long eventId,
            @Param("organizationId") Long organizationId,
            @Param("maxTotalAttempts") int maxTotalAttempts,
            @Param("now") Instant now
    );

    @Query("""
            SELECT new com.hookguard.dto.WebhookEventSummaryResponse(
                e.id,
                e.eventId,
                e.eventType,
                e.status,
                e.attemptCount,
                e.maxAttempts,
                e.receivedAt,
                e.nextRetryAt,
                ep.id,
                ep.name
            )
              FROM WebhookEvent e
              JOIN e.endpoint ep
             WHERE ep.organization.id = :organizationId
               AND (:status IS NULL OR e.status = :status)
               AND (:endpointId IS NULL OR ep.id = :endpointId)
            """)
    Page<WebhookEventSummaryResponse> findEventSummariesByOrganization(
            @Param("organizationId") Long organizationId,
            @Param("status") WebhookEventStatus status,
            @Param("endpointId") Long endpointId,
            Pageable pageable
    );

    @Query("""
            SELECT e.status, COUNT(e)
              FROM WebhookEvent e
             WHERE e.endpoint.organization.id = :organizationId
             GROUP BY e.status
            """)
    List<Object[]> countEventsByStatusAndOrganizationId(@Param("organizationId") Long organizationId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE WebhookEvent e
               SET e.status = CASE
                                WHEN e.attemptCount >= e.maxAttempts THEN com.hookguard.entity.WebhookEventStatus.DEAD_LETTER
                                WHEN e.attemptCount = 0 THEN com.hookguard.entity.WebhookEventStatus.PENDING
                                ELSE com.hookguard.entity.WebhookEventStatus.RETRYING
                              END,
                   e.processingStartedAt = null,
                   e.nextRetryAt = CASE
                                     WHEN e.attemptCount >= e.maxAttempts THEN CAST(null AS Instant)
                                     ELSE CAST(:now AS Instant)
                                   END
             WHERE e.status = com.hookguard.entity.WebhookEventStatus.PROCESSING
               AND e.processingStartedAt IS NOT NULL
               AND e.processingStartedAt < :cutoff
            """)
    int recoverStaleProcessingEvents(@Param("cutoff") Instant cutoff, @Param("now") Instant now);
}
