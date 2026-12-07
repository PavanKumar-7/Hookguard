package com.hookguard.service;

import com.hookguard.dto.CreateWebhookEndpointRequest;
import com.hookguard.dto.CreateWebhookEndpointResponse;
import com.hookguard.dto.WebhookEndpointResponse;
import com.hookguard.entity.Organization;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.exception.EndpointNotFoundException;
import com.hookguard.exception.OrganizationNotEmptyException;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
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
    private final WebhookEventJpaRepository eventRepository;
    private final OrganizationJpaRepository organizationRepository;
    private final WebhookSignatureService signatureService;
    private final SecretEncryptionService secretEncryptionService;
    private final DestinationUrlValidator destinationUrlValidator;
    private final OrganizationAuthorizationService authorizationService;

    public WebhookEndpointService(
            WebhookEndpointJpaRepository endpointRepository,
            WebhookEventJpaRepository eventRepository,
            OrganizationJpaRepository organizationRepository,
            WebhookSignatureService signatureService,
            SecretEncryptionService secretEncryptionService,
            DestinationUrlValidator destinationUrlValidator,
            OrganizationAuthorizationService authorizationService
    ) {
        this.endpointRepository = endpointRepository;
        this.eventRepository = eventRepository;
        this.organizationRepository = organizationRepository;
        this.signatureService = signatureService;
        this.secretEncryptionService = secretEncryptionService;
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
    public List<WebhookEndpointResponse> getAllEndpoints(OrganizationContext organizationContext) {
        authorizationService.requireEndpointRead(organizationContext);
        return endpointRepository.findAllByOrganization_IdOrderByIdAsc(organizationContext.organizationId())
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

        String plaintextSecret = signatureService.generateSecret();
        String encryptedSecret = secretEncryptionService.encrypt(plaintextSecret, organization.getId());

        WebhookEndpoint endpoint = new WebhookEndpoint(
                normalizedName,
                normalizedTargetUrl,
                isActive,
                encryptedSecret,
                organization
        );
        WebhookEndpoint saved = endpointRepository.save(endpoint);
        return new CreateWebhookEndpointResponse(
                saved.getId(),
                saved.getName(),
                saved.getTargetUrl(),
                saved.isActive(),
                plaintextSecret
        );
    }

    @Transactional
    public CreateWebhookEndpointResponse rotateSecret(OrganizationContext organizationContext, Long endpointId) {
        authorizationService.requireEndpointManage(organizationContext);

        WebhookEndpoint endpoint = endpointRepository
                .findByIdAndOrganizationIdForUpdate(endpointId, organizationContext.organizationId())
                .orElseThrow(() -> new EndpointNotFoundException(endpointId));

        String newPlaintextSecret = signatureService.generateSecret();
        String newEncryptedSecret = secretEncryptionService.encrypt(
                newPlaintextSecret,
                organizationContext.organizationId()
        );
        endpoint.setSigningSecret(newEncryptedSecret);
        WebhookEndpoint saved = endpointRepository.saveAndFlush(endpoint);

        return new CreateWebhookEndpointResponse(
                saved.getId(),
                saved.getName(),
                saved.getTargetUrl(),
                saved.isActive(),
                newPlaintextSecret
        );
    }

    @Transactional
    public WebhookEndpointResponse deactivateEndpoint(OrganizationContext organizationContext, Long endpointId) {
        return updateActiveStatus(organizationContext, endpointId, false);
    }

    @Transactional
    public WebhookEndpointResponse reactivateEndpoint(OrganizationContext organizationContext, Long endpointId) {
        return updateActiveStatus(organizationContext, endpointId, true);
    }

    @Transactional
    public void deleteEndpoint(OrganizationContext organizationContext, Long endpointId) {
        authorizationService.requireEndpointManage(organizationContext);

        WebhookEndpoint endpoint = endpointRepository
                .findByIdAndOrganizationIdForUpdate(endpointId, organizationContext.organizationId())
                .orElseThrow(() -> new EndpointNotFoundException(endpointId));

        if (eventRepository.existsByEndpoint_Id(endpoint.getId())) {
            throw new OrganizationNotEmptyException(
                    "Webhook endpoint cannot be deleted while it has recorded events or delivery attempts; deactivate it instead"
            );
        }

        endpointRepository.delete(endpoint);
    }

    private WebhookEndpointResponse updateActiveStatus(
            OrganizationContext organizationContext,
            Long endpointId,
            boolean active
    ) {
        authorizationService.requireEndpointManage(organizationContext);

        WebhookEndpoint endpoint = endpointRepository
                .findByIdAndOrganizationIdForUpdate(endpointId, organizationContext.organizationId())
                .orElseThrow(() -> new EndpointNotFoundException(endpointId));

        endpoint.setActive(active);
        WebhookEndpoint saved = endpointRepository.saveAndFlush(endpoint);
        return toResponse(saved);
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
