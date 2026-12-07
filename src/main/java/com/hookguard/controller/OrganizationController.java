package com.hookguard.controller;

import com.hookguard.dto.AcceptOrganizationInvitationRequest;
import com.hookguard.dto.CreateOrganizationInvitationRequest;
import com.hookguard.dto.CreateOrganizationInvitationResponse;
import com.hookguard.dto.CreateOrganizationRequest;
import com.hookguard.dto.IncomingOrganizationInvitationResponse;
import com.hookguard.dto.OrganizationInvitationResponse;
import com.hookguard.dto.OrganizationMemberResponse;
import com.hookguard.dto.UpdateOrganizationMemberRoleRequest;
import com.hookguard.dto.UserOrganizationResponse;
import com.hookguard.security.CurrentOrganization;
import com.hookguard.security.HookGuardUserPrincipal;
import com.hookguard.security.OrganizationContext;
import com.hookguard.service.OrganizationInvitationService;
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
    private final OrganizationInvitationService invitationService;

    public OrganizationController(
            OrganizationService organizationService,
            OrganizationInvitationService invitationService
    ) {
        this.organizationService = organizationService;
        this.invitationService = invitationService;
    }

    @GetMapping
    public List<UserOrganizationResponse> listOrganizations(
            @AuthenticationPrincipal HookGuardUserPrincipal principal
    ) {
        Long userId = requirePrincipalId(principal);
        return organizationService.listUserOrganizations(userId);
    }

    @PostMapping
    public ResponseEntity<UserOrganizationResponse> createOrganization(
            @AuthenticationPrincipal HookGuardUserPrincipal principal,
            @Valid @RequestBody CreateOrganizationRequest request
    ) {
        Long userId = requirePrincipalId(principal);
        UserOrganizationResponse created = organizationService.createOrganization(userId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/members")
    public List<OrganizationMemberResponse> listMembers(
            @CurrentOrganization OrganizationContext organizationContext
    ) {
        return organizationService.listMembers(organizationContext);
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

    @GetMapping("/invitations")
    public List<OrganizationInvitationResponse> listOrganizationInvitations(
            @CurrentOrganization OrganizationContext organizationContext
    ) {
        return invitationService.listOrganizationInvitations(organizationContext);
    }

    @PostMapping("/invitations")
    public ResponseEntity<CreateOrganizationInvitationResponse> createInvitation(
            @CurrentOrganization OrganizationContext organizationContext,
            @Valid @RequestBody CreateOrganizationInvitationRequest request
    ) {
        CreateOrganizationInvitationResponse created =
                invitationService.createInvitation(organizationContext, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @DeleteMapping("/invitations/{invitationId}")
    public ResponseEntity<Void> revokeInvitation(
            @CurrentOrganization OrganizationContext organizationContext,
            @PathVariable @Positive(message = "Invitation ID must be positive") Long invitationId
    ) {
        invitationService.revokeInvitation(organizationContext, invitationId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/invitations/incoming")
    public List<IncomingOrganizationInvitationResponse> listIncomingInvitations(
            @AuthenticationPrincipal HookGuardUserPrincipal principal
    ) {
        Long userId = requirePrincipalId(principal);
        return invitationService.listIncomingInvitations(userId);
    }

    @PostMapping("/invitations/accept")
    public ResponseEntity<UserOrganizationResponse> acceptInvitation(
            @AuthenticationPrincipal HookGuardUserPrincipal principal,
            @Valid @RequestBody AcceptOrganizationInvitationRequest request
    ) {
        Long userId = requirePrincipalId(principal);
        UserOrganizationResponse membership = invitationService.acceptInvitation(userId, request);
        return ResponseEntity.ok(membership);
    }

    @PostMapping("/invitations/incoming/{invitationId}/decline")
    public ResponseEntity<Void> declineIncomingInvitation(
            @AuthenticationPrincipal HookGuardUserPrincipal principal,
            @PathVariable @Positive(message = "Invitation ID must be positive") Long invitationId
    ) {
        Long userId = requirePrincipalId(principal);
        invitationService.declineIncomingInvitation(userId, invitationId);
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

    private Long requirePrincipalId(HookGuardUserPrincipal principal) {
        if (principal == null || principal.getId() == null) {
            throw new InsufficientAuthenticationException("Authentication required");
        }
        return principal.getId();
    }
}
