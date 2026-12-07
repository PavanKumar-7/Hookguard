package com.hookguard.dto;

import java.util.List;

public record AuthUserResponse(
        Long id,
        String email,
        String name,
        List<UserOrganizationResponse> organizations
) {
}
