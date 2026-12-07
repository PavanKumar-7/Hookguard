package com.hookguard.integration;

import com.hookguard.config.RateLimitProperties;
import com.hookguard.entity.AppUser;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationMember;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.repository.AppUserJpaRepository;
import com.hookguard.repository.DeliveryAttemptJpaRepository;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
import com.hookguard.security.InMemoryRateLimiterService;
import com.hookguard.service.WebhookSignatureService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "hookguard.scheduler.enabled=false",
        "hookguard.rate-limit.enabled=true",
        "hookguard.rate-limit.login-ip.max-requests=20",
        "hookguard.rate-limit.login-ip.window-seconds=60",
        "hookguard.rate-limit.register-ip.max-requests=2",
        "hookguard.rate-limit.register-ip.window-seconds=60",
        "hookguard.rate-limit.csrf-ip.max-requests=20",
        "hookguard.rate-limit.csrf-ip.window-seconds=60",
        "hookguard.rate-limit.webhook-ip.max-requests=50",
        "hookguard.rate-limit.webhook-ip.window-seconds=60",
        "hookguard.rate-limit.webhook-endpoint.max-requests=2",
        "hookguard.rate-limit.webhook-endpoint.window-seconds=60",
        "hookguard.rate-limit.login-failure.free-attempts=3",
        "hookguard.rate-limit.login-failure.window-seconds=600",
        "hookguard.rate-limit.login-failure.base-cooldown-seconds=5",
        "hookguard.rate-limit.login-failure.max-cooldown-seconds=60"
})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class RateLimitingIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AppUserJpaRepository userRepository;

    @Autowired
    private OrganizationJpaRepository organizationRepository;

    @Autowired
    private OrganizationMemberJpaRepository memberRepository;

    @Autowired
    private WebhookEndpointJpaRepository endpointRepository;

    @Autowired
    private WebhookEventJpaRepository eventRepository;

    @Autowired
    private DeliveryAttemptJpaRepository attemptRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private WebhookSignatureService signatureService;

    private WebhookEndpoint endpoint;
    private String secret;

    @BeforeEach
    void setUp() {
        attemptRepository.deleteAll();
        eventRepository.deleteAll();
        endpointRepository.deleteAll();
        memberRepository.deleteAll();
        organizationRepository.deleteAll();
        userRepository.deleteAll();

        Instant now = Instant.now();
        Organization org = organizationRepository.saveAndFlush(new Organization("RateLimit Org", now));
        AppUser user = userRepository.saveAndFlush(
                new AppUser("alice@example.com", passwordEncoder.encode("CorrectPassword123!"), "Alice", true, now)
        );
        memberRepository.saveAndFlush(new OrganizationMember(user, org, OrganizationRole.OWNER, now));

        secret = signatureService.generateSecret();
        endpoint = endpointRepository.saveAndFlush(
                new WebhookEndpoint("Throttled Hook", "https://example.com/hook", true, secret, org)
        );
    }

    @Test
    void failedLoginsTriggerTemporaryCooldownIndependentlyOfAccountExistence() throws Exception {
        Cookie xsrfCookie = fetchCsrfCookie();

        for (String email : new String[]{"alice@example.com", "nonexistent@example.com"}) {
            for (int i = 0; i < 3; i++) {
                mockMvc.perform(post("/api/auth/login")
                                .cookie(xsrfCookie)
                                .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"email\":\"" + email + "\",\"password\":\"WrongPassword!\"}"))
                        .andExpect(status().isUnauthorized());
            }

            // Attempt 4 is throttled before authentication runs, returning identical 429 + Retry-After
            mockMvc.perform(post("/api/auth/login")
                            .cookie(xsrfCookie)
                            .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"" + email + "\",\"password\":\"WrongPassword!\"}"))
                    .andExpect(status().isTooManyRequests())
                    .andExpect(header().exists("Retry-After"))
                    .andExpect(jsonPath("$.status").value(429));
        }
    }

    @Test
    void registrationIsRateLimitedPerIpWithRetryAfter() throws Exception {
        Cookie xsrfCookie = fetchCsrfCookie();

        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/auth/register")
                            .cookie(xsrfCookie)
                            .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "email": "reg%d@example.com",
                                      "password": "ValidPassword123!",
                                      "name": "User %d"
                                    }
                                    """.formatted(i, i)))
                    .andExpect(status().isCreated());
        }

        mockMvc.perform(post("/api/auth/register")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "reg99@example.com",
                                  "password": "ValidPassword123!",
                                  "name": "User 99"
                                }
                                """))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.status").value(429));
    }

    @Test
    void webhookIngestionEnforcesPerEndpointThrottle() throws Exception {
        byte[] payload = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        String signature = signatureService.computeSignatureHeader(payload, secret);

        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpoint.getId())
                            .header("X-Event-Id", "evt_rl_" + i)
                            .header("X-Event-Type", "order.created")
                            .header("X-HookGuard-Signature", signature)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload))
                    .andExpect(status().isAccepted());
        }

        mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpoint.getId())
                        .header("X-Event-Id", "evt_rl_overflow")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", signature)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.status").value(429));
    }

    @Test
    void loginCooldownExpiresAutomaticallyAndKeyStoreRemainsBounded() {
        RateLimitProperties props = new RateLimitProperties();
        props.setMaxTrackedKeys(100);
        props.setLoginFailure(new RateLimitProperties.LoginFailureRule(3, 600, 5, 30));

        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-07T10:00:00Z"));
        Clock mutableClock = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };

        InMemoryRateLimiterService limiter = new InMemoryRateLimiterService(props, mutableClock);

        // Verify temporary cooldown and automatic expiration (no permanent lockout)
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.checkLoginAllowed("198.51.100.10", "alice@example.com").allowed()).isTrue();
            limiter.recordLoginFailure("198.51.100.10", "alice@example.com");
        }
        InMemoryRateLimiterService.RateLimitDecision throttled =
                limiter.checkLoginAllowed("198.51.100.10", "alice@example.com");
        assertThat(throttled.allowed()).isFalse();
        assertThat(throttled.retryAfterSeconds()).isEqualTo(5L);

        now.set(now.get().plusSeconds(6));
        assertThat(limiter.checkLoginAllowed("198.51.100.10", "alice@example.com").allowed()).isTrue();

        // Active cooldown lock is NOT evicted by flooding distinct fake accounts
        for (int i = 0; i < 6; i++) {
            limiter.recordLoginFailure("198.51.100.2" + i, "victim@example.com");
        }
        assertThat(limiter.checkLoginAllowed("198.51.100.99", "victim@example.com").allowed()).isFalse();

        for (int i = 0; i < 150; i++) {
            limiter.recordLoginFailure("203.0.113." + (i % 250), "attacker-" + i + "@example.com");
        }
        assertThat(limiter.checkLoginAllowed("198.51.100.99", "victim@example.com").allowed())
                .as("Active cooldown lock must survive arbitrary key flood")
                .isFalse();

        // Verify bounded memory & expired counter purging under distinct key flood
        for (int i = 0; i < 500; i++) {
            limiter.checkRequest("webhook-ip", "203.0.113." + i, new RateLimitProperties.WindowRule(5, 60));
        }
        assertThat(limiter.checkRequest("webhook-ip", "203.0.113.499", new RateLimitProperties.WindowRule(5, 60)).allowed())
                .isTrue();

        now.set(now.get().plusSeconds(120));
        for (int i = 0; i < 150; i++) {
            limiter.checkRequest("webhook-ip", "198.51.100." + i, new RateLimitProperties.WindowRule(2, 60));
        }
        assertThat(limiter.checkRequest("webhook-ip", "198.51.100.149", new RateLimitProperties.WindowRule(2, 60)).allowed())
                .isTrue();
        assertThat(limiter.checkRequest("webhook-ip", "198.51.100.149", new RateLimitProperties.WindowRule(2, 60)).allowed())
                .isFalse();
    }

    private Cookie fetchCsrfCookie() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/auth/csrf"))
                .andExpect(status().isOk())
                .andReturn();
        Cookie xsrfCookie = result.getResponse().getCookie("XSRF-TOKEN");
        assertThat(xsrfCookie).isNotNull();
        return xsrfCookie;
    }
}
