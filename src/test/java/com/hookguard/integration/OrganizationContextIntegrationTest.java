package com.hookguard.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hookguard.entity.AppUser;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationMember;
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
import com.hookguard.scheduler.WebhookRetryScheduler;
import com.hookguard.service.WebhookSignatureService;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "hookguard.scheduler.enabled=false",
        "hookguard.delivery.allow-private-targets=true",
        "hookguard.delivery.connect-timeout-ms=500",
        "hookguard.delivery.read-timeout-ms=500"
})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class OrganizationContextIntegrationTest {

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
    private WebhookRetryScheduler retryScheduler;

    private Organization defaultOrg;
    private Organization foreignOrg;
    private AppUser alice;
    private OrganizationMember aliceDefaultMembership;
    private HttpServer server;

    @BeforeEach
    void setUpDatabase() {
        attemptRepository.deleteAll();
        eventRepository.deleteAll();
        endpointRepository.deleteAll();
        memberRepository.deleteAll();
        organizationRepository.deleteAll();
        userRepository.deleteAll();

        defaultOrg = organizationRepository.saveAndFlush(new Organization("Default Organization", Instant.now()));
        foreignOrg = organizationRepository.saveAndFlush(new Organization("Foreign Organization", Instant.now()));

        alice = userRepository.saveAndFlush(new AppUser(
                "alice@example.com",
                passwordEncoder.encode("ValidPassword123!"),
                "Alice",
                true,
                Instant.now()
        ));
        aliceDefaultMembership = memberRepository.saveAndFlush(
                new OrganizationMember(alice, defaultOrg, OrganizationRole.ADMIN, Instant.now())
        );

        AppUser bob = userRepository.saveAndFlush(new AppUser(
                "bob@example.com",
                passwordEncoder.encode("ValidPassword123!"),
                "Bob",
                true,
                Instant.now()
        ));
        memberRepository.saveAndFlush(
                new OrganizationMember(bob, foreignOrg, OrganizationRole.OWNER, Instant.now())
        );
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void tenantManagementRoutesRequireAuthenticationAndRejectMissingOrMalformedOrgHeaderWith400() throws Exception {
        mockMvc.perform(get("/api/endpoints").header("X-Organization-Id", defaultOrg.getId()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
        mockMvc.perform(get("/api/events").header("X-Organization-Id", defaultOrg.getId()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
        mockMvc.perform(get("/api/dashboard/stats").header("X-Organization-Id", defaultOrg.getId()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        AuthenticatedSession session = loginAs("alice@example.com", "ValidPassword123!");

        // Missing header immediately after a valid org-scoped request on the same HTTP session -> 400
        mockMvc.perform(get("/api/endpoints")
                        .session(session.session())
                        .header("X-Organization-Id", defaultOrg.getId()))
                .andExpect(status().isOk());

        String[] getRoutes = {"/api/endpoints", "/api/events", "/api/events/1", "/api/events/1/attempts", "/api/dashboard/stats"};
        for (String route : getRoutes) {
            mockMvc.perform(get(route).session(session.session()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.error").value("Bad Request"))
                    .andExpect(jsonPath("$.message").value("Missing required header: X-Organization-Id"));
        }

        mockMvc.perform(post("/api/endpoints")
                        .session(session.session())
                        .cookie(session.xsrfCookie())
                        .header("X-XSRF-TOKEN", session.xsrfCookie().getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Missing Header",
                                  "targetUrl": "https://example.com/hook"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        mockMvc.perform(post("/api/events/1/retry")
                        .session(session.session())
                        .cookie(session.xsrfCookie())
                        .header("X-XSRF-TOKEN", session.xsrfCookie().getValue()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        String[] invalidHeaders = {
                "",
                "   ",
                "abc",
                "1.5",
                "0",
                "-7",
                "+1",
                "1,2",
                "\u0661",
                "\uFF11",
                "9223372036854775808"
        };
        for (String badHeader : invalidHeaders) {
            mockMvc.perform(get("/api/endpoints")
                            .session(session.session())
                            .header("X-Organization-Id", badHeader))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400));
        }

        mockMvc.perform(get("/api/endpoints")
                        .session(session.session())
                        .header("X-Organization-Id", defaultOrg.getId().toString(), foreignOrg.getId().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Multiple 'X-Organization-Id' headers are not allowed"));
    }

    @Test
    void resolvesValidMembershipAndReturnsJson403ForNonMemberNonexistentRemovedMemberAndDisabledUser() throws Exception {
        AuthenticatedSession session = loginAs("alice@example.com", "ValidPassword123!");

        // Valid membership reaches controller
        mockMvc.perform(get("/api/endpoints")
                        .session(session.session())
                        .header("X-Organization-Id", defaultOrg.getId())
                        .header("X-User-Id", "99999")
                        .header("X-Organization-Role", "OWNER"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/dashboard/stats")
                        .session(session.session())
                        .header("X-Organization-Id", defaultOrg.getId()))
                .andExpect(status().isOk());

        // Non-member existing org -> JSON 403
        mockMvc.perform(get("/api/endpoints")
                        .session(session.session())
                        .header("X-Organization-Id", foreignOrg.getId()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"))
                .andExpect(jsonPath("$.message").value("Access denied"));

        // Nonexistent positive org ID -> identical JSON 403 (does not leak existence)
        mockMvc.perform(get("/api/endpoints")
                        .session(session.session())
                        .header("X-Organization-Id", "999999"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"))
                .andExpect(jsonPath("$.message").value("Access denied"));

        // Filter-level 403 (missing CSRF) -> identical JSON 403
        mockMvc.perform(post("/api/endpoints")
                        .session(session.session())
                        .header("X-Organization-Id", defaultOrg.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "No Csrf",
                                  "targetUrl": "https://example.com/hook"
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"))
                .andExpect(jsonPath("$.message").value("Access denied"));

        // Removing membership immediately revokes access on subsequent requests with the same JSESSIONID
        memberRepository.delete(aliceDefaultMembership);
        memberRepository.flush();

        mockMvc.perform(get("/api/endpoints")
                        .session(session.session())
                        .header("X-Organization-Id", defaultOrg.getId()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.message").value("Access denied"));

        // Re-grant membership, then disable user in DB -> immediately denied on next request with same JSESSIONID
        memberRepository.saveAndFlush(new OrganizationMember(alice, defaultOrg, OrganizationRole.MEMBER, Instant.now()));
        mockMvc.perform(get("/api/endpoints")
                        .session(session.session())
                        .header("X-Organization-Id", defaultOrg.getId()))
                .andExpect(status().isOk());

        alice.setEnabled(false);
        userRepository.saveAndFlush(alice);

        mockMvc.perform(get("/api/endpoints")
                        .session(session.session())
                        .header("X-Organization-Id", defaultOrg.getId()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.message").value("Access denied"));
    }

    @Test
    void healthAuthWebhookIngestionAndSchedulerWorkWithoutOrganizationHeader() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk());

        // Auth routes work without X-Organization-Id
        Cookie regCsrf = fetchCsrfCookie(null);
        mockMvc.perform(post("/api/auth/register")
                        .cookie(regCsrf)
                        .header("X-XSRF-TOKEN", regCsrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "carol@example.com",
                                  "password": "ValidPassword123!",
                                  "name": "Carol"
                                }
                                """))
                .andExpect(status().isCreated());

        AuthenticatedSession carolSession = loginAs("carol@example.com", "ValidPassword123!");
        mockMvc.perform(get("/api/auth/me").session(carolSession.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("carol@example.com"));

        mockMvc.perform(post("/api/auth/logout")
                        .session(carolSession.session())
                        .cookie(carolSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", carolSession.xsrfCookie().getValue()))
                .andExpect(status().isNoContent());

        // Public HMAC webhook ingestion and background scheduler work without X-Organization-Id or session
        AtomicInteger deliveredCalls = new AtomicInteger(0);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            exchange.getRequestBody().readAllBytes();
            deliveredCalls.incrementAndGet();
            byte[] ok = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });
        server.start();

        String secret = signatureService.generateSecret();
        WebhookEndpoint endpoint = endpointRepository.saveAndFlush(new WebhookEndpoint(
                "No Header Ingress",
                "http://127.0.0.1:" + server.getAddress().getPort() + "/hook",
                true,
                secret,
                foreignOrg
        ));

        byte[] payload = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        String validSig = signatureService.computeSignatureHeader(payload, secret);

        mockMvc.perform(post("/api/webhooks/" + endpoint.getId() + "/events")
                        .header("X-Event-Id", "evt_c1_bad_sig")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", "sha256=" + "0".repeat(64))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isUnauthorized());

        MvcResult accepted = mockMvc.perform(post("/api/webhooks/" + endpoint.getId() + "/events")
                        .header("X-Event-Id", "evt_c1_ok")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", validSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isAccepted())
                .andReturn();

        long eventId = objectMapper.readTree(accepted.getResponse().getContentAsString()).get("id").asLong();
        retryScheduler.processDueEvents();

        WebhookEvent delivered = eventRepository.findById(eventId).orElseThrow();
        assertThat(delivered.getStatus()).isEqualTo(WebhookEventStatus.DELIVERED);
        assertThat(deliveredCalls.get()).isEqualTo(1);
    }

    private AuthenticatedSession loginAs(String email, String password) throws Exception {
        MockHttpSession session = new MockHttpSession();
        Cookie loginCsrf = fetchCsrfCookie(session);

        MvcResult loginResult = mockMvc.perform(post("/api/auth/login")
                        .session(session)
                        .cookie(loginCsrf)
                        .header("X-XSRF-TOKEN", loginCsrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "%s"
                                }
                                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn();

        MockHttpSession authenticatedSession = (MockHttpSession) loginResult.getRequest().getSession(false);
        assertThat(authenticatedSession).isNotNull();

        Cookie rotatedXsrf = null;
        for (Cookie cookie : loginResult.getResponse().getCookies()) {
            if ("XSRF-TOKEN".equals(cookie.getName()) && !cookie.getValue().isEmpty()) {
                rotatedXsrf = cookie;
            }
        }
        assertThat(rotatedXsrf).isNotNull();
        return new AuthenticatedSession(authenticatedSession, rotatedXsrf);
    }

    private Cookie fetchCsrfCookie(MockHttpSession session) throws Exception {
        var requestBuilder = get("/api/auth/csrf");
        if (session != null) {
            requestBuilder.session(session);
        }
        MvcResult result = mockMvc.perform(requestBuilder)
                .andExpect(status().isOk())
                .andReturn();
        Cookie cookie = result.getResponse().getCookie("XSRF-TOKEN");
        assertThat(cookie).isNotNull();
        return cookie;
    }

    private record AuthenticatedSession(MockHttpSession session, Cookie xsrfCookie) {
    }
}
