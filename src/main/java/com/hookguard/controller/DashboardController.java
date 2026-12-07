package com.hookguard.controller;

import com.hookguard.dto.DashboardStatsResponse;
import com.hookguard.security.CurrentOrganization;
import com.hookguard.security.OrganizationContext;
import com.hookguard.service.DashboardQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Local-development dashboard statistics endpoint.
 * Authentication and authorization must be added before any public deployment.
 */
@RestController
@RequestMapping("/api/dashboard")
public class DashboardController {

    private final DashboardQueryService queryService;

    public DashboardController(DashboardQueryService queryService) {
        this.queryService = queryService;
    }

    @GetMapping("/stats")
    public DashboardStatsResponse getStats(
            @CurrentOrganization OrganizationContext organizationContext
    ) {
        return queryService.getDashboardStats(organizationContext);
    }
}
