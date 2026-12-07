package com.hookguard.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AcceptOrganizationInvitationRequest(
        @NotBlank(message = "Invitation token must not be blank")
        @Size(max = 255, message = "Invitation token must not exceed 255 characters")
        String token
) {
    public AcceptOrganizationInvitationRequest {
        token = token == null ? null : token.trim();
    }
}
