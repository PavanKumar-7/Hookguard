package com.hookguard.controller;

import com.hookguard.dto.DeliveryAttemptResponse;
import com.hookguard.dto.DeliveryAttemptResult;
import com.hookguard.dto.PagedResponse;
import com.hookguard.dto.WebhookEventDetailResponse;
import com.hookguard.dto.WebhookEventSummaryResponse;
import com.hookguard.entity.WebhookEventStatus;
import com.hookguard.security.CurrentOrganization;
import com.hookguard.security.OrganizationContext;
import com.hookguard.service.DashboardQueryService;
import com.hookguard.service.ManualRetryService;
import jakarta.validation.constraints.Positive;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Local-development dashboard APIs for inspecting events and triggering manual retries.
 * Authentication and authorization must be added before any public deployment.
 */
@RestController
@Validated
@RequestMapping("/api/events")
public class WebhookEventQueryController {

    private final DashboardQueryService queryService;
    private final ManualRetryService manualRetryService;

    public WebhookEventQueryController(
            DashboardQueryService queryService,
            ManualRetryService manualRetryService
    ) {
        this.queryService = queryService;
        this.manualRetryService = manualRetryService;
    }

    @GetMapping
    public PagedResponse<WebhookEventSummaryResponse> listEvents(
            @CurrentOrganization OrganizationContext organizationContext,
            @RequestParam(required = false) WebhookEventStatus status,
            @RequestParam(required = false) @Positive(message = "Endpoint ID must be positive") Long endpointId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "desc") String sortDir
    ) {
        return queryService.listEvents(organizationContext, status, endpointId, page, size, sortDir);
    }

    @GetMapping("/{id}")
    public WebhookEventDetailResponse getEventDetails(
            @CurrentOrganization OrganizationContext organizationContext,
            @PathVariable @Positive(message = "Event ID must be positive") Long id
    ) {
        return queryService.getEventDetails(organizationContext, id);
    }

    @GetMapping("/{id}/attempts")
    public List<DeliveryAttemptResponse> getEventAttempts(
            @CurrentOrganization OrganizationContext organizationContext,
            @PathVariable @Positive(message = "Event ID must be positive") Long id
    ) {
        return queryService.getEventAttempts(organizationContext, id);
    }

    @PostMapping("/{id}/retry")
    public DeliveryAttemptResult retryEvent(
            @CurrentOrganization OrganizationContext organizationContext,
            @PathVariable @Positive(message = "Event ID must be positive") Long id
    ) {
        return manualRetryService.retryEvent(organizationContext, id);
    }
}
