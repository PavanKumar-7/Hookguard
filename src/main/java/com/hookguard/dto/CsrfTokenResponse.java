package com.hookguard.dto;

public record CsrfTokenResponse(
        String headerName,
        String parameterName,
        String token
) {
}
