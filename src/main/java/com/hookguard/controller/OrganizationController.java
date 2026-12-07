package com.hookguard.controller;

import com.hookguard.dto.AddOrganizationMemberRequest;
import com.hookguard.dto.CreateOrganizationRequest;
import com.hookguard.dto.OrganizationMemberResponse;
import com.hookguard.dto.UpdateOrganizationMemberRoleRequest;
import com.hookguard.dto.UserOrganizationResponse;
import com.hookguard.security.CurrentOrganization;
import com.hookguard.security.HookGuardUserPrincipal;
import com.hookguard.security.OrganizationContext;
import com.hookguard.service.OrganizationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@Validated
@RequestMapping("/api/organizations")
public class OrganizationController {

    private final OrganizationService organizationService;

    public OrganizationController(OrganizationService organizationService) {
        this.organizationService = organizationService;
    }

    @GetMapping
    public List<UserOrganizationResponse> listOrganizations(
            @AuthenticationPrincipal HookGuardUserPrincipal principal
    ) {
        if (principal == null || principal.getId() == null) {
            throw new InsufficientAuthenticationException("Authentication required");
        }
        return organizationService.listUserOrganizations(principal.getId());
    }

    @PostMapping
    public ResponseEntity<UserOrganizationResponse> createOrganization(
            @AuthenticationPrincipal HookGuardUserPrincipal principal,
            @Valid @RequestBody CreateOrganizationRequest request
    ) {
        if (principal == null || principal.getId() == null) {
            throw new InsufficientAuthenticationException("Authentication required");
        }
        UserOrganizationResponse created = organizationService.createOrganization(principal.getId(), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/members")
    public List<OrganizationMemberResponse> listMembers(
            @CurrentOrganization OrganizationContext organizationContext
    ) {
        return organizationService.listMembers(organizationContext);
    }

    @PostMapping("/members")
    public ResponseEntity<OrganizationMemberResponse> addMember(
            @CurrentOrganization OrganizationContext organizationContext,
            @Valid @RequestBody AddOrganizationMemberRequest request
    ) {
        OrganizationMemberResponse added = organizationService.addMember(organizationContext, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(added);
    }

    @PatchMapping("/members/{memberId}")
    public OrganizationMemberResponse updateMemberRole(
            @CurrentOrganization OrganizationContext organizationContext,
            @PathVariable @Positive(message = "Member ID must be positive") Long memberId,
            @Valid @RequestBody UpdateOrganizationMemberRoleRequest request
    ) {
        return organizationService.updateMemberRole(organizationContext, memberId, request);
    }

    @DeleteMapping("/members/{memberId}")
    public ResponseEntity<Void> removeMember(
            @CurrentOrganization OrganizationContext organizationContext,
            @PathVariable @Positive(message = "Member ID must be positive") Long memberId
    ) {
        organizationService.removeMember(organizationContext, memberId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteOrganization(
            @CurrentOrganization OrganizationContext organizationContext,
            @PathVariable @Positive(message = "Organization ID must be positive") Long id
    ) {
        organizationService.deleteOrganization(organizationContext, id);
        return ResponseEntity.noContent().build();
    }
}
