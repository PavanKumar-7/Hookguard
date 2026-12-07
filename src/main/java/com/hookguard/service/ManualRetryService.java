package com.hookguard.service;

import com.hookguard.dto.DeliveryAttemptResult;
import com.hookguard.security.OrganizationAuthorizationService;
import com.hookguard.security.OrganizationContext;
import org.springframework.stereotype.Service;

@Service
public class ManualRetryService {

    private final DeliveryService deliveryService;
    private final OrganizationAuthorizationService authorizationService;

    public ManualRetryService(
            DeliveryService deliveryService,
            OrganizationAuthorizationService authorizationService
    ) {
        this.deliveryService = deliveryService;
        this.authorizationService = authorizationService;
    }

    public DeliveryAttemptResult retryEvent(OrganizationContext organizationContext, Long eventId) {
        authorizationService.requireManualRetry(organizationContext);
        return deliveryService.deliverManualRetry(eventId, organizationContext.organizationId());
    }
}
