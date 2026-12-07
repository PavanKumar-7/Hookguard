package com.hookguard.dto;

import com.hookguard.entity.OrganizationRole;

import java.time.Instant;

public record OrganizationMemberResponse(
        Long id,
        Long userId,
        String email,
        String name,
        OrganizationRole role,
        Instant createdAt
) {
}
