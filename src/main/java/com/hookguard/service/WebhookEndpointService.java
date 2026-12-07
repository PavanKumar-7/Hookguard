package com.hookguard.service;

import com.hookguard.dto.CreateWebhookEndpointRequest;
import com.hookguard.dto.CreateWebhookEndpointResponse;
import com.hookguard.dto.WebhookEndpointResponse;
import com.hookguard.entity.Organization;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.exception.EndpointNotFoundException;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.security.DestinationUrlValidator;
import com.hookguard.security.OrganizationAuthorizationService;
import com.hookguard.security.OrganizationContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class WebhookEndpointService {

    private final WebhookEndpointJpaRepository endpointRepository;
    private final OrganizationJpaRepository organizationRepository;
    private final WebhookSignatureService signatureService;
    private final DestinationUrlValidator destinationUrlValidator;
    private final OrganizationAuthorizationService authorizationService;

    public WebhookEndpointService(
            WebhookEndpointJpaRepository endpointRepository,
            OrganizationJpaRepository organizationRepository,
            WebhookSignatureService signatureService,
            DestinationUrlValidator destinationUrlValidator,
            OrganizationAuthorizationService authorizationService
    ) {
        this.endpointRepository = endpointRepository;
        this.organizationRepository = organizationRepository;
        this.signatureService = signatureService;
        this.destinationUrlValidator = destinationUrlValidator;
        this.authorizationService = authorizationService;
    }

    @Transactional(readOnly = true)
    public List<WebhookEndpointResponse> getActiveEndpoints(OrganizationContext organizationContext) {
        authorizationService.requireEndpointRead(organizationContext);
        return endpointRepository.findAllByOrganization_IdAndActiveTrueOrderByIdAsc(organizationContext.organizationId())
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public WebhookEndpointResponse getEndpoint(OrganizationContext organizationContext, Long endpointId) {
        authorizationService.requireEndpointRead(organizationContext);
        WebhookEndpoint endpoint = endpointRepository
                .findByIdAndOrganization_Id(endpointId, organizationContext.organizationId())
                .orElseThrow(() -> new EndpointNotFoundException(endpointId));
        return toResponse(endpoint);
    }

    @Transactional
    public CreateWebhookEndpointResponse createEndpoint(
            OrganizationContext organizationContext,
            CreateWebhookEndpointRequest request
    ) {
        authorizationService.requireEndpointCreate(organizationContext);

        String normalizedName = request.name().trim();
        String normalizedTargetUrl = request.targetUrl().trim();
        destinationUrlValidator.validateForRegistration(normalizedTargetUrl);

        boolean isActive = request.active() == null || request.active();
        Organization organization = organizationRepository.findById(organizationContext.organizationId())
                .orElseThrow(() -> new AccessDeniedException("Access denied"));
        String signingSecret = signatureService.generateSecret();

        WebhookEndpoint endpoint = new WebhookEndpoint(
                normalizedName,
                normalizedTargetUrl,
                isActive,
                signingSecret,
                organization
        );
        WebhookEndpoint saved = endpointRepository.save(endpoint);
        return new CreateWebhookEndpointResponse(
                saved.getId(),
                saved.getName(),
                saved.getTargetUrl(),
                saved.isActive(),
                saved.getSigningSecret()
        );
    }

    private WebhookEndpointResponse toResponse(WebhookEndpoint endpoint) {
        return new WebhookEndpointResponse(
                endpoint.getId(),
                endpoint.getName(),
                endpoint.getTargetUrl(),
                endpoint.isActive()
        );
    }
}
