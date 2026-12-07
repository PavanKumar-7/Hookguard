package com.hookguard.controller;

import com.hookguard.dto.CreateWebhookEndpointRequest;
import com.hookguard.dto.CreateWebhookEndpointResponse;
import com.hookguard.dto.WebhookEndpointResponse;
import com.hookguard.security.CurrentOrganization;
import com.hookguard.security.OrganizationContext;
import com.hookguard.service.WebhookEndpointService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@Validated
public class WebhookEndpointController {

    private final WebhookEndpointService endpointService;

    public WebhookEndpointController(WebhookEndpointService endpointService) {
        this.endpointService = endpointService;
    }

    @GetMapping("/api/endpoints")
    public List<WebhookEndpointResponse> listActiveEndpoints(
            @CurrentOrganization OrganizationContext organizationContext
    ) {
        return endpointService.getActiveEndpoints(organizationContext);
    }

    @GetMapping("/api/endpoints/{id}")
    public WebhookEndpointResponse getEndpoint(
            @CurrentOrganization OrganizationContext organizationContext,
            @PathVariable @Positive(message = "Endpoint ID must be positive") Long id
    ) {
        return endpointService.getEndpoint(organizationContext, id);
    }

    @PostMapping("/api/endpoints")
    public ResponseEntity<CreateWebhookEndpointResponse> createEndpoint(
            @CurrentOrganization OrganizationContext organizationContext,
            @Valid @RequestBody CreateWebhookEndpointRequest request
    ) {
        CreateWebhookEndpointResponse created = endpointService.createEndpoint(organizationContext, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }
}
