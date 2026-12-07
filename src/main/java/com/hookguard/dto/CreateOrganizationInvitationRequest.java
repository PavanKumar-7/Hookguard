package com.hookguard.dto;

import com.hookguard.entity.OrganizationRole;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateOrganizationInvitationRequest(
        @NotBlank(message = "Email must not be blank")
        @Email(message = "Email must be valid")
        @Size(max = 255, message = "Email must not exceed 255 characters")
        String email,

        @NotNull(message = "Role must not be null")
        OrganizationRole role
) {
    public CreateOrganizationInvitationRequest {
        email = email == null ? null : email.trim();
    }
}
