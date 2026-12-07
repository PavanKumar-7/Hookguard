package com.hookguard.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hookguard.config.RateLimitProperties;
import com.hookguard.dto.ApiErrorResponse;
import com.hookguard.security.InMemoryRateLimiterService.RateLimitDecision;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class RateLimitFilter extends OncePerRequestFilter {

    private static final Pattern WEBHOOK_ENDPOINT_PATTERN = Pattern.compile("^/api/webhooks/([^/]+)(?:/.*)?$");

    private final InMemoryRateLimiterService rateLimiter;
    private final RateLimitProperties properties;
    private final ObjectMapper objectMapper;

    public RateLimitFilter(
            InMemoryRateLimiterService rateLimiter,
            RateLimitProperties properties,
            ObjectMapper objectMapper
    ) {
        this.rateLimiter = rateLimiter;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        if (!properties.isEnabled()) {
            filterChain.doFilter(request, response);
            return;
        }

        String method = request.getMethod();
        String path = resolveApplicationPath(request);
        String clientIp = request.getRemoteAddr();

        RateLimitDecision decision = evaluate(method, path, clientIp);
        if (!decision.allowed()) {
            writeTooManyRequests(response, decision.retryAfterSeconds());
            return;
        }

        filterChain.doFilter(request, response);
    }

    private RateLimitDecision evaluate(String method, String path, String clientIp) {
        if (HttpMethod.POST.matches(method)) {
            if ("/api/auth/login".equals(path)) {
                return rateLimiter.checkRequest("login-ip", clientIp, properties.getLoginIp());
            }
            if ("/api/auth/register".equals(path)) {
                return rateLimiter.checkRequest("register-ip", clientIp, properties.getRegisterIp());
            }
            if ("/api/organizations/invitations/accept".equals(path)) {
                return rateLimiter.checkRequest("invite-accept-ip", clientIp, properties.getInvitationAcceptIp());
            }
            if (path.startsWith("/api/webhooks/")) {
                RateLimitDecision ipDecision = rateLimiter.checkRequest("webhook-ip", clientIp, properties.getWebhookIp());
                if (!ipDecision.allowed()) {
                    return ipDecision;
                }
                Matcher matcher = WEBHOOK_ENDPOINT_PATTERN.matcher(path);
                if (matcher.matches()) {
                    String endpointKey = matcher.group(1);
                    return rateLimiter.checkRequest("webhook-ep", endpointKey, properties.getWebhookEndpoint());
                }
            }
        } else if (HttpMethod.GET.matches(method) && "/api/auth/csrf".equals(path)) {
            return rateLimiter.checkRequest("csrf-ip", clientIp, properties.getCsrfIp());
        }
        return RateLimitDecision.allow();
    }

    private void writeTooManyRequests(HttpServletResponse response, long retryAfterSeconds) throws IOException {
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        ApiErrorResponse error = new ApiErrorResponse(
                HttpStatus.TOO_MANY_REQUESTS.value(),
                HttpStatus.TOO_MANY_REQUESTS.getReasonPhrase(),
                "Too many requests. Please try again later.",
                Instant.now()
        );
        objectMapper.writeValue(response.getOutputStream(), error);
    }

    private String resolveApplicationPath(HttpServletRequest request) {
        String contextPath = request.getContextPath();
        String requestUri = request.getRequestURI();
        if (contextPath != null && !contextPath.isEmpty() && requestUri.startsWith(contextPath)) {
            return requestUri.substring(contextPath.length());
        }
        return requestUri;
    }
}
