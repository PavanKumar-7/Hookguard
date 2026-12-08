package com.hookguard.controller;

import com.hookguard.dto.AuthUserResponse;
import com.hookguard.dto.CsrfTokenResponse;
import com.hookguard.dto.LoginRequest;
import com.hookguard.dto.RegisterRequest;
import com.hookguard.exception.RateLimitExceededException;
import com.hookguard.security.CustomUserDetailsService;
import com.hookguard.security.HookGuardUserPrincipal;
import com.hookguard.security.InMemoryRateLimiterService;
import com.hookguard.security.InMemoryRateLimiterService.RateLimitDecision;
import com.hookguard.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final AuthenticationManager authenticationManager;
    private final SessionAuthenticationStrategy sessionAuthenticationStrategy;
    private final SecurityContextRepository securityContextRepository;
    private final InMemoryRateLimiterService rateLimiterService;
    private final boolean cookieSecure;

    public AuthController(
            AuthService authService,
            AuthenticationManager authenticationManager,
            SessionAuthenticationStrategy sessionAuthenticationStrategy,
            SecurityContextRepository securityContextRepository,
            @Value("${server.servlet.session.cookie.secure:true}") boolean cookieSecure
    ) {
        this(
                authService,
                authenticationManager,
                sessionAuthenticationStrategy,
                securityContextRepository,
                null,
                cookieSecure
        );
    }

    @Autowired
    public AuthController(
            AuthService authService,
            AuthenticationManager authenticationManager,
            SessionAuthenticationStrategy sessionAuthenticationStrategy,
            SecurityContextRepository securityContextRepository,
            ObjectProvider<InMemoryRateLimiterService> rateLimiterServiceProvider,
            @Value("${server.servlet.session.cookie.secure:true}") boolean cookieSecure
    ) {
        this.authService = authService;
        this.authenticationManager = authenticationManager;
        this.sessionAuthenticationStrategy = sessionAuthenticationStrategy;
        this.securityContextRepository = securityContextRepository;
        this.rateLimiterService = rateLimiterServiceProvider != null
                ? rateLimiterServiceProvider.getIfAvailable()
                : null;
        this.cookieSecure = cookieSecure;
    }

    @GetMapping("/csrf")
    public CsrfTokenResponse getCsrfToken(CsrfToken csrfToken) {
        return new CsrfTokenResponse(
                csrfToken.getHeaderName(),
                csrfToken.getParameterName(),
                csrfToken.getToken()
        );
    }

    @PostMapping("/register")
    public ResponseEntity<AuthUserResponse> register(@Valid @RequestBody RegisterRequest request) {
        AuthUserResponse created = authService.register(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PostMapping("/login")
    public ResponseEntity<AuthUserResponse> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse
    ) {
        String normalizedEmail = CustomUserDetailsService.normalizeEmail(request.email());
        String clientIp = httpRequest.getRemoteAddr();

        if (rateLimiterService != null) {
            RateLimitDecision decision = rateLimiterService.checkLoginAllowed(clientIp, normalizedEmail);
            if (!decision.allowed()) {
                throw new RateLimitExceededException(
                        "Too many failed login attempts. Please try again later.",
                        decision.retryAfterSeconds()
                );
            }
        }

        Authentication authentication;
        try {
            if (request.password().getBytes(StandardCharsets.UTF_8).length > AuthService.MAX_BCRYPT_PASSWORD_BYTES) {
                throw new BadCredentialsException("Invalid email or password");
            }
            authentication = authenticationManager.authenticate(
                    UsernamePasswordAuthenticationToken.unauthenticated(normalizedEmail, request.password())
            );
        } catch (AuthenticationException ex) {
            if (rateLimiterService != null) {
                rateLimiterService.recordLoginFailure(clientIp, normalizedEmail);
            }
            throw ex;
        }

        if (rateLimiterService != null) {
            rateLimiterService.clearLoginFailures(clientIp, normalizedEmail);
        }

        sessionAuthenticationStrategy.onAuthentication(authentication, httpRequest, httpResponse);

        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        securityContextRepository.saveContext(context, httpRequest, httpResponse);

        HookGuardUserPrincipal principal = (HookGuardUserPrincipal) authentication.getPrincipal();
        return ResponseEntity.ok(authService.getCurrentUserProfile(principal.getId()));
    }

    @GetMapping("/me")
    public ResponseEntity<AuthUserResponse> getCurrentUser(
            @AuthenticationPrincipal HookGuardUserPrincipal principal
    ) {
        if (principal == null) {
            throw new InsufficientAuthenticationException("Authentication required");
        }
        return ResponseEntity.ok(authService.getCurrentUserProfile(principal.getId()));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse,
            Authentication authentication
    ) {
        new SecurityContextLogoutHandler().logout(httpRequest, httpResponse, authentication);

        ResponseCookie expiredSessionCookie = ResponseCookie.from("JSESSIONID", "")
                .path("/")
                .httpOnly(true)
                .secure(cookieSecure)
                .sameSite("Lax")
                .maxAge(0)
                .build();
        httpResponse.addHeader(HttpHeaders.SET_COOKIE, expiredSessionCookie.toString());

        return ResponseEntity.noContent().build();
    }
}
