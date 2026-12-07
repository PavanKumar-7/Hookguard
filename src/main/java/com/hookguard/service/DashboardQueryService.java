package com.hookguard.service;

import com.hookguard.dto.DashboardStatsResponse;
import com.hookguard.dto.DeliveryAttemptResponse;
import com.hookguard.dto.PagedResponse;
import com.hookguard.dto.WebhookEndpointResponse;
import com.hookguard.dto.WebhookEventDetailResponse;
import com.hookguard.dto.WebhookEventSummaryResponse;
import com.hookguard.entity.DeliveryAttempt;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.entity.WebhookEvent;
import com.hookguard.entity.WebhookEventStatus;
import com.hookguard.exception.EndpointNotFoundException;
import com.hookguard.exception.InvalidQueryParameterException;
import com.hookguard.exception.WebhookEventNotFoundException;
import com.hookguard.repository.DeliveryAttemptJpaRepository;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
import com.hookguard.security.OrganizationAuthorizationService;
import com.hookguard.security.OrganizationContext;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

@Service
@Transactional(readOnly = true)
public class DashboardQueryService {

    public static final int MAX_PAGE_SIZE = 100;

    private final WebhookEndpointJpaRepository endpointRepository;
    private final WebhookEventJpaRepository eventRepository;
    private final DeliveryAttemptJpaRepository attemptRepository;
    private final OrganizationAuthorizationService authorizationService;

    public DashboardQueryService(
            WebhookEndpointJpaRepository endpointRepository,
            WebhookEventJpaRepository eventRepository,
            DeliveryAttemptJpaRepository attemptRepository,
            OrganizationAuthorizationService authorizationService
    ) {
        this.endpointRepository = endpointRepository;
        this.eventRepository = eventRepository;
        this.attemptRepository = attemptRepository;
        this.authorizationService = authorizationService;
    }

    public PagedResponse<WebhookEventSummaryResponse> listEvents(
            OrganizationContext organizationContext,
            WebhookEventStatus status,
            Long endpointId,
            int page,
            int size,
            String sortDir
    ) {
        authorizationService.requireEventRead(organizationContext);

        if (page < 0) {
            throw new InvalidQueryParameterException("Page index must be >= 0");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidQueryParameterException("Page size must be between 1 and " + MAX_PAGE_SIZE);
        }

        Sort.Direction direction = parseSortDirection(sortDir);
        Long organizationId = organizationContext.organizationId();
        if (endpointId != null && !endpointRepository.existsByIdAndOrganization_Id(endpointId, organizationId)) {
            throw new EndpointNotFoundException(endpointId);
        }

        Pageable pageable = PageRequest.of(
                page,
                size,
                Sort.by(direction, "receivedAt").and(Sort.by(direction, "id"))
        );

        Page<WebhookEventSummaryResponse> result = eventRepository.findEventSummariesByOrganization(
                organizationId,
                status,
                endpointId,
                pageable
        );
        return new PagedResponse<>(
                result.getContent(),
                result.getNumber(),
                result.getSize(),
                result.getTotalElements(),
                result.getTotalPages(),
                result.isFirst(),
                result.isLast()
        );
    }

    public WebhookEventDetailResponse getEventDetails(OrganizationContext organizationContext, Long id) {
        authorizationService.requireEventRead(organizationContext);
        WebhookEvent event = eventRepository
                .findWithEndpointByIdAndOrganizationId(id, organizationContext.organizationId())
                .orElseThrow(() -> new WebhookEventNotFoundException(id));

        WebhookEndpoint endpoint = event.getEndpoint();
        WebhookEndpointResponse safeEndpoint = new WebhookEndpointResponse(
                endpoint.getId(),
                endpoint.getName(),
                endpoint.getTargetUrl(),
                endpoint.isActive()
        );

        return new WebhookEventDetailResponse(
                event.getId(),
                event.getEventId(),
                event.getEventType(),
                event.getPayload(),
                event.getStatus(),
                event.getAttemptCount(),
                event.getMaxAttempts(),
                event.isManualRetryUsed(),
                event.getReceivedAt(),
                event.getNextRetryAt(),
                safeEndpoint
        );
    }

    public List<DeliveryAttemptResponse> getEventAttempts(OrganizationContext organizationContext, Long id) {
        authorizationService.requireEventRead(organizationContext);
        Long organizationId = organizationContext.organizationId();
        if (!eventRepository.existsByIdAndEndpoint_Organization_Id(id, organizationId)) {
            throw new WebhookEventNotFoundException(id);
        }
        return attemptRepository
                .findByEvent_IdAndEvent_Endpoint_Organization_IdOrderByAttemptedAtAscAttemptNumberAsc(id, organizationId)
                .stream()
                .map(this::toAttemptResponse)
                .toList();
    }

    public DashboardStatsResponse getDashboardStats(OrganizationContext organizationContext) {
        authorizationService.requireDashboardRead(organizationContext);
        Long organizationId = organizationContext.organizationId();

        Map<WebhookEventStatus, Long> statusCounts = new EnumMap<>(WebhookEventStatus.class);
        for (WebhookEventStatus status : WebhookEventStatus.values()) {
            statusCounts.put(status, 0L);
        }

        for (Object[] row : eventRepository.countEventsByStatusAndOrganizationId(organizationId)) {
            WebhookEventStatus status = (WebhookEventStatus) row[0];
            long count = ((Number) row[1]).longValue();
            statusCounts.put(status, count);
        }

        long pending = statusCounts.get(WebhookEventStatus.PENDING);
        long processing = statusCounts.get(WebhookEventStatus.PROCESSING);
        long retrying = statusCounts.get(WebhookEventStatus.RETRYING);
        long delivered = statusCounts.get(WebhookEventStatus.DELIVERED);
        long deadLetter = statusCounts.get(WebhookEventStatus.DEAD_LETTER);
        long totalEvents = pending + processing + retrying + delivered + deadLetter;

        long successfulAttempts = 0L;
        long failedAttempts = 0L;
        for (Object[] row : attemptRepository.countAttemptsBySuccessAndOrganizationId(organizationId)) {
            boolean success = Boolean.TRUE.equals(row[0]);
            long count = ((Number) row[1]).longValue();
            if (success) {
                successfulAttempts = count;
            } else {
                failedAttempts = count;
            }
        }
        long totalAttempts = successfulAttempts + failedAttempts;

        return new DashboardStatsResponse(
                totalEvents,
                pending,
                processing,
                retrying,
                delivered,
                deadLetter,
                totalAttempts,
                successfulAttempts,
                failedAttempts
        );
    }

    private Sort.Direction parseSortDirection(String sortDir) {
        if (sortDir == null || "desc".equalsIgnoreCase(sortDir.trim())) {
            return Sort.Direction.DESC;
        }
        if ("asc".equalsIgnoreCase(sortDir.trim())) {
            return Sort.Direction.ASC;
        }
        throw new InvalidQueryParameterException("sortDir must be 'asc' or 'desc'");
    }

    private DeliveryAttemptResponse toAttemptResponse(DeliveryAttempt attempt) {
        return new DeliveryAttemptResponse(
                attempt.getId(),
                attempt.getAttemptNumber(),
                attempt.getHttpStatus(),
                attempt.isSuccess(),
                attempt.getResponseBodySummary(),
                attempt.getErrorMessage(),
                attempt.getDurationMs(),
                attempt.getAttemptedAt()
        );
    }
}
