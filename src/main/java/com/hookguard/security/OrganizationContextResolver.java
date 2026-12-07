package com.hookguard.security;

import com.hookguard.entity.OrganizationMember;
import com.hookguard.exception.InvalidOrganizationContextException;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Enumeration;

@Service
public class OrganizationContextResolver {

    public static final String ORGANIZATION_ID_HEADER = "X-Organization-Id";

    private final OrganizationMemberJpaRepository memberRepository;

    public OrganizationContextResolver(OrganizationMemberJpaRepository memberRepository) {
        this.memberRepository = memberRepository;
    }

    @Transactional(readOnly = true)
    public OrganizationContext resolve(HttpServletRequest request) {
        HookGuardUserPrincipal principal = extractAuthenticatedPrincipal();
        Long organizationId = parseOrganizationId(request);

        OrganizationMember member = memberRepository.findByOrganization_IdAndUser_Id(organizationId, principal.getId())
                .orElseThrow(() -> new AccessDeniedException("Access denied"));

        if (!member.getUser().isEnabled()) {
            throw new AccessDeniedException("Access denied");
        }

        return new OrganizationContext(
                member.getUser().getId(),
                member.getOrganization().getId(),
                member.getRole()
        );
    }

    private HookGuardUserPrincipal extractAuthenticatedPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof HookGuardUserPrincipal principal)
                || principal.getId() == null) {
            throw new InsufficientAuthenticationException("Authentication required");
        }
        return principal;
    }

    private Long parseOrganizationId(HttpServletRequest request) {
        if (request == null) {
            throw new InvalidOrganizationContextException("Missing required header: " + ORGANIZATION_ID_HEADER);
        }

        Enumeration<String> headerValues = request.getHeaders(ORGANIZATION_ID_HEADER);
        if (headerValues == null || !headerValues.hasMoreElements()) {
            throw new InvalidOrganizationContextException("Missing required header: " + ORGANIZATION_ID_HEADER);
        }

        String rawHeader = headerValues.nextElement();
        if (headerValues.hasMoreElements()) {
            throw new InvalidOrganizationContextException(
                    "Multiple '" + ORGANIZATION_ID_HEADER + "' headers are not allowed"
            );
        }

        if (rawHeader == null || rawHeader.isBlank()) {
            throw new InvalidOrganizationContextException("Missing required header: " + ORGANIZATION_ID_HEADER);
        }

        String trimmed = rawHeader.trim();
        if (!isAsciiDigits(trimmed)) {
            throw new InvalidOrganizationContextException(
                    "Header '" + ORGANIZATION_ID_HEADER + "' must be a valid positive integer"
            );
        }

        long parsedId;
        try {
            parsedId = Long.parseLong(trimmed);
        } catch (NumberFormatException ex) {
            throw new InvalidOrganizationContextException(
                    "Header '" + ORGANIZATION_ID_HEADER + "' must be a valid positive integer"
            );
        }

        if (parsedId <= 0) {
            throw new InvalidOrganizationContextException(
                    "Header '" + ORGANIZATION_ID_HEADER + "' must be a valid positive integer"
            );
        }

        return parsedId;
    }

    private boolean isAsciiDigits(String value) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch < '0' || ch > '9') {
                return false;
            }
        }
        return !value.isEmpty();
    }
}
