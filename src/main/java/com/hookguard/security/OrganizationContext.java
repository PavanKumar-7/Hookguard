package com.hookguard.security;

import com.hookguard.entity.OrganizationRole;

public record OrganizationContext(
        Long userId,
        Long organizationId,
        OrganizationRole role
) {
}
