package com.hookguard.dto;

import com.hookguard.entity.OrganizationRole;
import jakarta.validation.constraints.NotNull;

public record UpdateOrganizationMemberRoleRequest(
        @NotNull(message = "Role must not be null")
        OrganizationRole role
) {
}
