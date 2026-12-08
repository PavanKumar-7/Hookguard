package com.hookguard.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hookguard.entity.AppUser;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.entity.WebhookEvent;
import com.hookguard.entity.WebhookEventStatus;
import com.hookguard.repository.AppUserJpaRepository;
import com.hookguard.repository.DeliveryAttemptJpaRepository;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
import com.hookguard.service.AuthService;
import com.hookguard.service.WebhookSignatureService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "hookguard.scheduler.enabled=false"
})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class AuthIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PasswordEncoder passwordEncoder;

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
    private WebhookSignatureService signatureService;

    @Autowired
    private AuthService authService;

    private Organization defaultOrganization;

    @BeforeEach
    void cleanDatabaseAndSeedDefaultOrg() {
        attemptRepository.deleteAll();
        eventRepository.deleteAll();
        endpointRepository.deleteAll();
        memberRepository.deleteAll();
        organizationRepository.deleteAll();
        userRepository.deleteAll();

        defaultOrganization = organizationRepository.save(
                new Organization("Default Organization", Instant.now())
        );
    }

    @Test
    void registerCreatesBcryptUserAndPersonalOwnerOrgWithoutTouchingDefaultOrg() throws Exception {
        Cookie xsrfCookie = fetchCsrfCookie(null);
        String body = """
                {
                  "email": "  Alice@Example.COM ",
                  "password": "ValidPassword123!",
                  "name": "  Alice Johnson  "
                }
                """;

        MvcResult result = mockMvc.perform(post("/api/auth/register")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andExpect(jsonPath("$.email").value("alice@example.com"))
                .andExpect(jsonPath("$.name").value("Alice Johnson"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist())
                .andExpect(jsonPath("$.organizations.length()").value(1))
                .andExpect(jsonPath("$.organizations[0].name").value("Alice Johnson's Organization"))
                .andExpect(jsonPath("$.organizations[0].role").value("OWNER"))
                .andReturn();

        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        long userId = json.get("id").asLong();
        long personalOrgId = json.get("organizations").get(0).get("id").asLong();

        AppUser savedUser = userRepository.findById(userId).orElseThrow();
        assertThat(savedUser.getEmail()).isEqualTo("alice@example.com");
        assertThat(savedUser.getPasswordHash()).isNotEqualTo("ValidPassword123!");
        assertThat(passwordEncoder.matches("ValidPassword123!", savedUser.getPasswordHash())).isTrue();

        assertThat(personalOrgId).isNotEqualTo(defaultOrganization.getId());
        assertThat(memberRepository.findByOrganization_IdAndUser_Id(defaultOrganization.getId(), userId)).isEmpty();
        assertThat(memberRepository.findAllByUser_IdOrderByOrganization_IdAsc(userId))
                .singleElement()
                .satisfies(member -> {
                    assertThat(member.getOrganization().getId()).isEqualTo(personalOrgId);
                    assertThat(member.getRole()).isEqualTo(OrganizationRole.OWNER);
                });
    }

    @Test
    void registerRejectsInvalidRequestsDuplicatesAndMissingCsrf() throws Exception {
        Cookie xsrfCookie = fetchCsrfCookie(null);

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "nocsrf@example.com",
                                  "password": "ValidPassword123!",
                                  "name": "No Csrf"
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));

        mockMvc.perform(post("/api/auth/register")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "not-an-email",
                                  "password": "ValidPassword123!",
                                  "name": "Bad Email"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        mockMvc.perform(post("/api/auth/register")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "short@example.com",
                                  "password": "short",
                                  "name": "Short Pass"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        String seventyThreeUtf8Bytes = "a".repeat(71) + "\u00e9";
        mockMvc.perform(post("/api/auth/register")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "longpass@example.com",
                                  "password": "%s",
                                  "name": "Long Pass"
                                }
                                """.formatted(seventyThreeUtf8Bytes)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        mockMvc.perform(post("/api/auth/register")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "dup@example.com",
                                  "password": "ValidPassword123!",
                                  "name": "First User"
                                }
                                """))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/auth/register")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "DUP@Example.COM",
                                  "password": "ValidPassword123!",
                                  "name": "Second User"
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.message").value("An account with this email already exists"));
    }

    @Test
    void concurrentDuplicateRegistrationsAllowOnlyOneSuccessAndReturnConflictForLoser() throws Exception {
        CountDownLatch readyLatch = new CountDownLatch(2);
        CountDownLatch startLatch = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        try {
            List<Future<MvcResult>> futures = List.of(
                    pool.submit(() -> registerConcurrently(readyLatch, startLatch, "race@example.com", "User A")),
                    pool.submit(() -> registerConcurrently(readyLatch, startLatch, "RACE@example.com", "User B"))
            );
            assertThat(readyLatch.await(5, TimeUnit.SECONDS)).isTrue();
            startLatch.countDown();

            List<MvcResult> results = List.of(futures.get(0).get(10, TimeUnit.SECONDS), futures.get(1).get(10, TimeUnit.SECONDS));
            List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).toList();
            assertThat(statuses).containsExactlyInAnyOrder(201, 409);

            MvcResult conflictResult = results.stream()
                    .filter(r -> r.getResponse().getStatus() == 409)
                    .findFirst()
                    .orElseThrow();
            JsonNode conflictJson = objectMapper.readTree(conflictResult.getResponse().getContentAsString());
            assertThat(conflictJson.get("status").asInt()).isEqualTo(409);
            assertThat(conflictJson.get("message").asText()).isEqualTo("An account with this email already exists");

            assertThat(userRepository.findAll()).hasSize(1);
            assertThat(organizationRepository.findAll()).hasSize(2);
            assertThat(memberRepository.findAll()).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void unrelatedDatabaseIntegrityErrorRollsBackUserOrganizationAndMembershipCreation() {
        assertThatThrownBy(() -> authService.register(new com.hookguard.dto.RegisterRequest(
                "rollback@example.com",
                "ValidPassword123!",
                "Rollback User",
                "x".repeat(300)
        ))).isInstanceOf(DataIntegrityViolationException.class);

        assertThat(userRepository.findByEmail("rollback@example.com")).isEmpty();
        assertThat(organizationRepository.findAll())
                .singleElement()
                .satisfies(org -> assertThat(org.getId()).isEqualTo(defaultOrganization.getId()));
        assertThat(memberRepository.findAll()).isEmpty();
    }

    @Test
    void loginRotatesSessionIdMaintainsMeSessionAndLogoutInvalidatesSession() throws Exception {
        Cookie initialXsrf = fetchCsrfCookie(null);
        mockMvc.perform(post("/api/auth/register")
                        .cookie(initialXsrf)
                        .header("X-XSRF-TOKEN", initialXsrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "session@example.com",
                                  "password": "ValidPassword123!",
                                  "name": "Session User"
                                }
                                """))
                .andExpect(status().isCreated());

        MockHttpSession session = new MockHttpSession();
        String preLoginSessionId = session.getId();
        Cookie loginXsrf = fetchCsrfCookie(session);

        MvcResult loginResult = mockMvc.perform(post("/api/auth/login")
                        .session(session)
                        .cookie(loginXsrf)
                        .header("X-XSRF-TOKEN", loginXsrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "  SESSION@Example.COM ",
                                  "password": "ValidPassword123!"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("session@example.com"))
                .andExpect(jsonPath("$.name").value("Session User"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist())
                .andExpect(jsonPath("$.sessionId").doesNotExist())
                .andExpect(jsonPath("$.organizations.length()").value(1))
                .andExpect(jsonPath("$.organizations[0].role").value("OWNER"))
                .andReturn();

        MockHttpSession authenticatedSession = (MockHttpSession) loginResult.getRequest().getSession(false);
        assertThat(authenticatedSession).isNotNull();
        assertThat(authenticatedSession.getId()).isNotEqualTo(preLoginSessionId);

        mockMvc.perform(get("/api/auth/me").session(authenticatedSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("session@example.com"))
                .andExpect(jsonPath("$.organizations[0].name").value("Session User's Organization"));

        Cookie rotatedXsrf = null;
        for (Cookie cookie : loginResult.getResponse().getCookies()) {
            if ("XSRF-TOKEN".equals(cookie.getName()) && !cookie.getValue().isEmpty()) {
                rotatedXsrf = cookie;
            }
        }
        assertThat(rotatedXsrf).isNotNull();
        assertThat(rotatedXsrf.getValue()).isNotEqualTo(loginXsrf.getValue());
        Cookie logoutXsrf = rotatedXsrf;

        mockMvc.perform(post("/api/auth/logout").session(authenticatedSession))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));

        MvcResult logoutResult = mockMvc.perform(post("/api/auth/logout")
                        .session(authenticatedSession)
                        .cookie(logoutXsrf)
                        .header("X-XSRF-TOKEN", logoutXsrf.getValue()))
                .andExpect(status().isNoContent())
                .andReturn();

        assertThat(logoutResult.getResponse().getHeaders("Set-Cookie"))
                .anySatisfy(cookieHeader -> {
                    assertThat(cookieHeader).contains("JSESSIONID=");
                    assertThat(cookieHeader).contains("Max-Age=0");
                    assertThat(cookieHeader).contains("HttpOnly");
                    assertThat(cookieHeader).contains("SameSite=Lax");
                    assertThat(cookieHeader).contains("Path=/");
                });

        assertThat(authenticatedSession.isInvalid()).isTrue();

        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void loginReturnsUniform401ForInvalidPasswordUnknownEmailAndDisabledAccount() throws Exception {
        AppUser enabledUser = userRepository.save(new AppUser(
                "active@example.com",
                passwordEncoder.encode("ValidPassword123!"),
                "Active User",
                true,
                Instant.now()
        ));
        AppUser disabledUser = userRepository.save(new AppUser(
                "disabled@example.com",
                passwordEncoder.encode("ValidPassword123!"),
                "Disabled User",
                false,
                Instant.now()
        ));
        assertThat(enabledUser.getId()).isNotNull();
        assertThat(disabledUser.getId()).isNotNull();

        Cookie xsrfCookie = fetchCsrfCookie(null);

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "active@example.com",
                                  "password": "ValidPassword123!"
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));

        mockMvc.perform(post("/api/auth/login")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "active@example.com",
                                  "password": "WrongPassword123!"
                                }
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").value("Invalid email or password"));

        mockMvc.perform(post("/api/auth/login")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "nobody@example.com",
                                  "password": "ValidPassword123!"
                                }
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").value("Invalid email or password"));

        mockMvc.perform(post("/api/auth/login")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "disabled@example.com",
                                  "password": "ValidPassword123!"
                                }
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").value("Invalid email or password"));
    }

    @Test
    void loginAllowsUpTo72Utf8BytesAndRejectsPasswordsExceeding72Utf8Bytes() throws Exception {
        String exact72Ascii = "A".repeat(72);
        String seventyThreePrefixMatch = exact72Ascii + "Z";
        String exact72Utf8Multibyte = "b".repeat(70) + "\u00e9";
        String seventyThreeUtf8Multibyte = "b".repeat(71) + "\u00e9";

        String encoded72 = passwordEncoder.encode(exact72Ascii);
        assertThat(passwordEncoder.matches(exact72Ascii, encoded72)).isTrue();
        assertThat(passwordEncoder.matches(seventyThreePrefixMatch, encoded72)).isFalse();

        userRepository.save(new AppUser(
                "max72@example.com",
                encoded72,
                "Max 72 User",
                true,
                Instant.now()
        ));
        userRepository.save(new AppUser(
                "utf72@example.com",
                passwordEncoder.encode(exact72Utf8Multibyte),
                "UTF8 72 User",
                true,
                Instant.now()
        ));

        Cookie xsrfCookie = fetchCsrfCookie(null);

        mockMvc.perform(post("/api/auth/login")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "max72@example.com",
                                  "password": "%s"
                                }
                                """.formatted(seventyThreePrefixMatch)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").value("Invalid email or password"));

        mockMvc.perform(post("/api/auth/login")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "utf72@example.com",
                                  "password": "%s"
                                }
                                """.formatted(seventyThreeUtf8Multibyte)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").value("Invalid email or password"));

        mockMvc.perform(post("/api/auth/login")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "max72@example.com",
                                  "password": "%s"
                                }
                                """.formatted(exact72Ascii)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("max72@example.com"));

        mockMvc.perform(post("/api/auth/login")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "utf72@example.com",
                                  "password": "%s"
                                }
                                """.formatted(exact72Utf8Multibyte)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("utf72@example.com"));
    }

    @Test
    void logoutRequiresAuthenticationAndManagementApisRejectUnauthenticatedAndMissingCsrf() throws Exception {
        Cookie anonXsrf = fetchCsrfCookie(null);

        mockMvc.perform(post("/api/auth/logout")
                        .cookie(anonXsrf)
                        .header("X-XSRF-TOKEN", anonXsrf.getValue()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(get("/api/endpoints"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(post("/api/endpoints")
                        .cookie(anonXsrf)
                        .header("X-XSRF-TOKEN", anonXsrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Test",
                                  "targetUrl": "https://example.com/hook"
                                }
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(get("/api/events"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(get("/api/events/1"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(get("/api/events/1/attempts"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(post("/api/events/1/retry")
                        .cookie(anonXsrf)
                        .header("X-XSRF-TOKEN", anonXsrf.getValue()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(get("/api/dashboard/stats"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        Cookie registerXsrf = fetchCsrfCookie(null);
        mockMvc.perform(post("/api/auth/register")
                        .cookie(registerXsrf)
                        .header("X-XSRF-TOKEN", registerXsrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "mgmt@example.com",
                                  "password": "ValidPassword123!",
                                  "name": "Mgmt User"
                                }
                                """))
                .andExpect(status().isCreated());

        MockHttpSession session = new MockHttpSession();
        Cookie loginXsrf = fetchCsrfCookie(session);
        mockMvc.perform(post("/api/auth/login")
                        .session(session)
                        .cookie(loginXsrf)
                        .header("X-XSRF-TOKEN", loginXsrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "mgmt@example.com",
                                  "password": "ValidPassword123!"
                                }
                                """))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/endpoints")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Missing Csrf",
                                  "targetUrl": "https://example.com/hook"
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));

        WebhookEndpoint endpoint = endpointRepository.save(new WebhookEndpoint(
                "Retry Check",
                "https://example.com/hook",
                true,
                signatureService.generateSecret(),
                defaultOrganization
        ));
        WebhookEvent event = new WebhookEvent(
                "evt-dead-letter",
                "order.failed",
                "{\"id\":1}",
                3,
                null,
                Instant.now(),
                endpoint
        );
        event.setStatus(WebhookEventStatus.DEAD_LETTER);
        event.setAttemptCount(3);
        event = eventRepository.save(event);

        mockMvc.perform(post("/api/events/" + event.getId() + "/retry").session(session))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));
    }

    @Test
    void healthAndWebhookIngestionRemainPublicWithoutSessionOrCsrfButEnforceHmac() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk());

        String secret = signatureService.generateSecret();
        WebhookEndpoint endpoint = endpointRepository.save(new WebhookEndpoint(
                "Public Ingress",
                "https://example.com/hook",
                true,
                secret,
                defaultOrganization
        ));

        byte[] payload = "{\"orderId\":42}".getBytes(StandardCharsets.UTF_8);
        String validSignature = signatureService.computeSignatureHeader(payload, secret);

        mockMvc.perform(post("/api/webhooks/" + endpoint.getId() + "/events")
                        .header("X-Event-Id", "evt-public-1")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", validSignature)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.duplicate").value(false));

        mockMvc.perform(post("/api/webhooks/" + endpoint.getId() + "/events")
                        .header("X-Event-Id", "evt-public-bad-sig")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", "sha256=0000000000000000000000000000000000000000000000000000000000000000")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void corsAllowsConfiguredOriginWithCredentialsAndRejectsUntrustedOrigin() throws Exception {
        mockMvc.perform(options("/api/auth/me")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "GET")
                        .header("Access-Control-Request-Headers", "Content-Type, X-XSRF-TOKEN"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"));

        mockMvc.perform(get("/api/auth/csrf")
                        .header("Origin", "http://localhost:5173"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"));

        mockMvc.perform(options("/api/auth/me")
                        .header("Origin", "https://evil.example.com")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    private Cookie fetchCsrfCookie(MockHttpSession session) throws Exception {
        var requestBuilder = get("/api/auth/csrf");
        if (session != null) {
            requestBuilder.session(session);
        }
        MvcResult result = mockMvc.perform(requestBuilder)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.headerName").value("X-XSRF-TOKEN"))
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andReturn();

        Cookie cookie = result.getResponse().getCookie("XSRF-TOKEN");
        assertThat(cookie).isNotNull();
        assertThat(cookie.isHttpOnly()).isFalse();
        assertThat(cookie.getPath()).isEqualTo("/");
        return cookie;
    }

    private MvcResult registerConcurrently(
            CountDownLatch readyLatch,
            CountDownLatch startLatch,
            String email,
            String name
    ) throws Exception {
        Cookie xsrfCookie = fetchCsrfCookie(null);
        readyLatch.countDown();
        assertThat(startLatch.await(5, TimeUnit.SECONDS)).isTrue();

        return mockMvc.perform(post("/api/auth/register")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "ValidPassword123!",
                                  "name": "%s"
                                }
                                """.formatted(email, name)))
                .andReturn();
    }
}
