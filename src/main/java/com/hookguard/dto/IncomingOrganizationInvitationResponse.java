package com.hookguard.dto;

import com.hookguard.entity.OrganizationRole;

import java.time.Instant;

public record IncomingOrganizationInvitationResponse(
        Long id,
        Long organizationId,
        String organizationName,
        OrganizationRole role,
        String invitedByEmail,
        Instant expiresAt,
        Instant createdAt
) {
}
