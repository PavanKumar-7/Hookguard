package com.hookguard.dto;

import com.hookguard.entity.OrganizationInvitationStatus;
import com.hookguard.entity.OrganizationRole;

import java.time.Instant;

public record CreateOrganizationInvitationResponse(
        Long id,
        Long organizationId,
        String organizationName,
        String invitedEmail,
        OrganizationRole role,
        OrganizationInvitationStatus status,
        Instant expiresAt,
        Instant createdAt,
        String invitationToken
) {
}
