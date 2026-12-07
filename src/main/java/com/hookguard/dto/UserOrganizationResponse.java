package com.hookguard.dto;

import com.hookguard.entity.OrganizationRole;

public record UserOrganizationResponse(
        Long id,
        String name,
        OrganizationRole role
) {
}
