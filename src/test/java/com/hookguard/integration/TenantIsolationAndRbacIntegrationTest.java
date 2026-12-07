package com.hookguard.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hookguard.entity.AppUser;
import com.hookguard.entity.DeliveryAttempt;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationMember;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.entity.WebhookEvent;
import com.hookguard.entity.WebhookEventStatus;
import com.hookguard.repository.AppUserJpaRepository;
import com.hookguard.repository.DeliveryAttemptJpaRepository;
import com.hookguard.repository.OrganizationInvitationJpaRepository;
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
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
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
class TenantIsolationAndRbacIntegrationTest {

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
    private OrganizationInvitationJpaRepository invitationRepository;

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
    private Organization orgA;
    private Organization orgB;
    private AppUser userA;
    private AppUser userB;
    private AppUser adminUser;
    private AppUser memberUser;
    private AppUser extraUser;
    private HttpServer server;

    @BeforeEach
    void cleanAndSeedTenants() {
        attemptRepository.deleteAll();
        eventRepository.deleteAll();
        endpointRepository.deleteAll();
        invitationRepository.deleteAll();
        memberRepository.deleteAll();
        organizationRepository.deleteAll();
        userRepository.deleteAll();

        Instant now = Instant.now();
        defaultOrg = organizationRepository.saveAndFlush(new Organization("Default Organization", now));
        orgA = organizationRepository.saveAndFlush(new Organization("Organization A", now));
        orgB = organizationRepository.saveAndFlush(new Organization("Organization B", now));

        userA = saveUser("owner-a@example.com", "Owner A");
        userB = saveUser("owner-b@example.com", "Owner B");
        adminUser = saveUser("admin-a@example.com", "Admin A");
        memberUser = saveUser("member-a@example.com", "Member A");
        extraUser = saveUser("invitee@example.com", "Invitee");

        memberRepository.saveAndFlush(new OrganizationMember(userA, orgA, OrganizationRole.OWNER, now));
        memberRepository.saveAndFlush(new OrganizationMember(adminUser, orgA, OrganizationRole.ADMIN, now));
        memberRepository.saveAndFlush(new OrganizationMember(memberUser, orgA, OrganizationRole.MEMBER, now));
        memberRepository.saveAndFlush(new OrganizationMember(userB, orgB, OrganizationRole.OWNER, now));
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void enforcesStrictTenantIsolationAcrossEndpointsEventsAttemptsRetryAndDashboard() throws Exception {
        AtomicInteger deliveriesReceived = new AtomicInteger(0);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            exchange.getRequestBody().readAllBytes();
            deliveriesReceived.incrementAndGet();
            byte[] reply = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.start();
        String targetUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/webhook";

        AuthSession sessionA = loginAs("owner-a@example.com");
        AuthSession sessionB = loginAs("owner-b@example.com");

        // Creating endpoint assigns it to the active organization (not Default Organization)
        MvcResult createAResult = mockMvc.perform(post("/api/endpoints")
                        .session(sessionA.session())
                        .cookie(sessionA.xsrfCookie())
                        .header("X-XSRF-TOKEN", sessionA.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Org A Orders",
                                  "targetUrl": "%s"
                                }
                                """.formatted(targetUrl)))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode createdA = objectMapper.readTree(createAResult.getResponse().getContentAsString());
        long endpointAId = createdA.get("id").asLong();
        String secretA = createdA.get("signingSecret").asText();
        WebhookEndpoint endpointA = endpointRepository.findByIdAndOrganization_Id(endpointAId, orgA.getId()).orElseThrow();

        WebhookEndpoint endpointB = endpointRepository.saveAndFlush(
                new WebhookEndpoint("Org B Billing", targetUrl, true, signatureService.generateSecret(), orgB)
        );

        WebhookEvent eventA = saveEvent(endpointA, "evt_a_1", WebhookEventStatus.DELIVERED, 1, 4);
        attemptRepository.saveAndFlush(new DeliveryAttempt(eventA, 1, 200, true, "ok", null, 10L, Instant.now()));

        WebhookEvent eventBDead = saveEvent(endpointB, "evt_b_dl", WebhookEventStatus.DEAD_LETTER, 4, 4);
        attemptRepository.saveAndFlush(new DeliveryAttempt(eventBDead, 1, 500, false, "err", "HTTP 500", 15L, Instant.now()));
        attemptRepository.saveAndFlush(new DeliveryAttempt(eventBDead, 2, 500, false, "err", "HTTP 500", 15L, Instant.now()));

        // 1. Org A cannot list Org B's endpoints
        mockMvc.perform(get("/api/endpoints")
                        .session(sessionA.session())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(endpointA.getId()));

        // 2. Org A cannot retrieve Org B's endpoint by ID -> 404
        mockMvc.perform(get("/api/endpoints/{id}", endpointB.getId())
                        .session(sessionA.session())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));

        // 3. Org A cannot list Org B's events (unfiltered or filtered by Org B's endpointId)
        mockMvc.perform(get("/api/events")
                        .session(sessionA.session())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(eventA.getId()));

        mockMvc.perform(get("/api/events")
                        .session(sessionA.session())
                        .header("X-Organization-Id", orgA.getId())
                        .param("endpointId", endpointB.getId().toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));

        // 4. Org A cannot retrieve Org B's event by ID -> 404
        mockMvc.perform(get("/api/events/{id}", eventBDead.getId())
                        .session(sessionA.session())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));

        // 5. Org A cannot retrieve Org B's delivery attempts -> 404
        mockMvc.perform(get("/api/events/{id}/attempts", eventBDead.getId())
                        .session(sessionA.session())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));

        // 6. Org A cannot manually retry Org B's event -> 404 and Org B event state unchanged
        mockMvc.perform(post("/api/events/{id}/retry", eventBDead.getId())
                        .session(sessionA.session())
                        .cookie(sessionA.xsrfCookie())
                        .header("X-XSRF-TOKEN", sessionA.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));

        WebhookEvent untouchedB = eventRepository.findById(eventBDead.getId()).orElseThrow();
        assertThat(untouchedB.getStatus()).isEqualTo(WebhookEventStatus.DEAD_LETTER);
        assertThat(untouchedB.isManualRetryUsed()).isFalse();
        assertThat(deliveriesReceived.get()).isZero();

        // 7. Org A dashboard excludes Org B counts
        mockMvc.perform(get("/api/dashboard/stats")
                        .session(sessionA.session())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalEvents").value(1))
                .andExpect(jsonPath("$.deliveredEvents").value(1))
                .andExpect(jsonPath("$.deadLetterEvents").value(0))
                .andExpect(jsonPath("$.totalAttempts").value(1))
                .andExpect(jsonPath("$.successfulAttempts").value(1))
                .andExpect(jsonPath("$.failedAttempts").value(0));

        // Org B sees its own resources properly and cannot read Org A's endpoints, events, or attempts
        mockMvc.perform(get("/api/endpoints")
                        .session(sessionB.session())
                        .header("X-Organization-Id", orgB.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(endpointB.getId()));

        mockMvc.perform(get("/api/endpoints/{id}", endpointA.getId())
                        .session(sessionB.session())
                        .header("X-Organization-Id", orgB.getId()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));

        mockMvc.perform(get("/api/events")
                        .session(sessionB.session())
                        .header("X-Organization-Id", orgB.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(eventBDead.getId()));

        mockMvc.perform(get("/api/events")
                        .session(sessionB.session())
                        .header("X-Organization-Id", orgB.getId())
                        .param("endpointId", endpointA.getId().toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));

        mockMvc.perform(get("/api/events/{id}", eventA.getId())
                        .session(sessionB.session())
                        .header("X-Organization-Id", orgB.getId()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));

        mockMvc.perform(get("/api/events/{id}/attempts", eventA.getId())
                        .session(sessionB.session())
                        .header("X-Organization-Id", orgB.getId()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));

        // Same user belonging to BOTH Org A and Org B stays strictly isolated per X-Organization-Id
        memberRepository.saveAndFlush(new OrganizationMember(userA, orgB, OrganizationRole.ADMIN, Instant.now()));
        mockMvc.perform(get("/api/endpoints/{id}", endpointA.getId())
                        .session(sessionA.session())
                        .header("X-Organization-Id", orgB.getId()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/events/{id}", eventA.getId())
                        .session(sessionA.session())
                        .header("X-Organization-Id", orgB.getId()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/events/{id}/attempts", eventA.getId())
                        .session(sessionA.session())
                        .header("X-Organization-Id", orgB.getId()))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/dashboard/stats")
                        .session(sessionB.session())
                        .header("X-Organization-Id", orgB.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalEvents").value(1))
                .andExpect(jsonPath("$.deadLetterEvents").value(1))
                .andExpect(jsonPath("$.totalAttempts").value(2))
                .andExpect(jsonPath("$.failedAttempts").value(2));

        // 8. Newly created empty org receives zeroed dashboard statistics
        AuthSession emptyUserSession = registerAndLogin("empty-org@example.com", "Empty User");
        MvcResult meRes = mockMvc.perform(get("/api/auth/me").session(emptyUserSession.session()))
                .andExpect(status().isOk())
                .andReturn();
        long emptyOrgId = objectMapper.readTree(meRes.getResponse().getContentAsString())
                .get("organizations").get(0).get("id").asLong();

        mockMvc.perform(get("/api/dashboard/stats")
                        .session(emptyUserSession.session())
                        .header("X-Organization-Id", emptyOrgId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalEvents").value(0))
                .andExpect(jsonPath("$.totalAttempts").value(0));

        // 9. Public HMAC webhook ingestion and global scheduler work across Org A & Org B without session/header
        byte[] payloadA = "{\"org\":\"A\"}".getBytes(StandardCharsets.UTF_8);
        String sigA = signatureService.computeSignatureHeader(payloadA, secretA);
        MvcResult ingestA = mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpointA.getId())
                        .header("X-Event-Id", "evt_pub_a")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", sigA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payloadA))
                .andExpect(status().isAccepted())
                .andReturn();

        byte[] payloadB = "{\"org\":\"B\"}".getBytes(StandardCharsets.UTF_8);
        String sigB = signatureService.computeSignatureHeader(payloadB, endpointB.getSigningSecret());
        MvcResult ingestB = mockMvc.perform(post("/api/webhooks/{endpointId}/events", endpointB.getId())
                        .header("X-Event-Id", "evt_pub_b")
                        .header("X-Event-Type", "invoice.paid")
                        .header("X-HookGuard-Signature", sigB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payloadB))
                .andExpect(status().isAccepted())
                .andReturn();

        long pubEventAId = objectMapper.readTree(ingestA.getResponse().getContentAsString()).get("id").asLong();
        long pubEventBId = objectMapper.readTree(ingestB.getResponse().getContentAsString()).get("id").asLong();

        retryScheduler.processDueEvents();

        assertThat(eventRepository.findById(pubEventAId).orElseThrow().getStatus()).isEqualTo(WebhookEventStatus.DELIVERED);
        assertThat(eventRepository.findById(pubEventBId).orElseThrow().getStatus()).isEqualTo(WebhookEventStatus.DELIVERED);
        assertThat(deliveriesReceived.get()).isEqualTo(2);
    }

    @Test
    void enforcesRoleMatrixAcrossMemberAdminAndOwnerIncludingPrivilegeEscalationAndOrgDeletion() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] reply = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reply);
            }
        });
        server.start();
        String targetUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/webhook";

        WebhookEndpoint endpointA = endpointRepository.saveAndFlush(
                new WebhookEndpoint("Org A Listener", targetUrl, true, signatureService.generateSecret(), orgA)
        );
        WebhookEvent dlMember = saveEvent(endpointA, "evt_dl_member", WebhookEventStatus.DEAD_LETTER, 4, 4);
        WebhookEvent dlAdmin = saveEvent(endpointA, "evt_dl_admin", WebhookEventStatus.DEAD_LETTER, 4, 4);

        OrganizationMember ownerAMembership = memberRepository
                .findByOrganization_IdAndUser_Id(orgA.getId(), userA.getId())
                .orElseThrow();

        AuthSession memberSession = loginAs("member-a@example.com");
        AuthSession adminSession = loginAs("admin-a@example.com");
        AuthSession ownerSession = loginAs("owner-a@example.com");

        // MEMBER: can read endpoints, events, attempts, dashboard, and members
        mockMvc.perform(get("/api/endpoints").session(memberSession.session()).header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/endpoints/{id}", endpointA.getId()).session(memberSession.session()).header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/events").session(memberSession.session()).header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/events/{id}", dlMember.getId()).session(memberSession.session()).header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/events/{id}/attempts", dlMember.getId()).session(memberSession.session()).header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/dashboard/stats").session(memberSession.session()).header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isOk());
        MvcResult membersRes = mockMvc.perform(get("/api/organizations/members")
                        .session(memberSession.session())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(membersRes.getResponse().getContentAsString()).doesNotContain("password");

        // MEMBER: denied on create endpoint, manual retry, member mutations, delete organization
        mockMvc.perform(post("/api/endpoints")
                        .session(memberSession.session())
                        .cookie(memberSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", memberSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Member Blocked",
                                  "targetUrl": "%s"
                                }
                                """.formatted(targetUrl)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));

        mockMvc.perform(post("/api/events/{id}/retry", dlMember.getId())
                        .session(memberSession.session())
                        .cookie(memberSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", memberSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/organizations/invitations")
                        .session(memberSession.session())
                        .cookie(memberSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", memberSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "invitee@example.com",
                                  "role": "MEMBER"
                                }
                                """))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/api/organizations/{id}", orgA.getId())
                        .session(memberSession.session())
                        .cookie(memberSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", memberSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isForbidden());

        // ADMIN: can create endpoints, manual retry, add/update/remove MEMBER/ADMIN
        mockMvc.perform(post("/api/endpoints")
                        .session(adminSession.session())
                        .cookie(adminSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", adminSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Admin Created",
                                  "targetUrl": "%s"
                                }
                                """.formatted(targetUrl)))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/events/{id}/retry", dlAdmin.getId())
                        .session(adminSession.session())
                        .cookie(adminSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", adminSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eventStatus").value("DELIVERED"));

        MvcResult invitedInvitee = mockMvc.perform(post("/api/organizations/invitations")
                        .session(adminSession.session())
                        .cookie(adminSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", adminSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "INVITEE@Example.com",
                                  "role": "MEMBER"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("MEMBER"))
                .andReturn();
        String inviteeToken = objectMapper.readTree(invitedInvitee.getResponse().getContentAsString())
                .get("invitationToken").asText();

        AuthSession inviteeSession = loginAs("invitee@example.com");
        mockMvc.perform(post("/api/organizations/invitations/accept")
                        .session(inviteeSession.session())
                        .cookie(inviteeSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", inviteeSession.xsrfCookie().getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "token": "%s"
                                }
                                """.formatted(inviteeToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("MEMBER"));

        long inviteeMemberId = memberRepository
                .findByOrganization_IdAndUser_Id(orgA.getId(), extraUser.getId())
                .orElseThrow()
                .getId();

        mockMvc.perform(patch("/api/organizations/members/{memberId}", inviteeMemberId)
                        .session(adminSession.session())
                        .cookie(adminSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", adminSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "role": "ADMIN"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ADMIN"));

        // ADMIN restrictions: cannot grant OWNER, demote OWNER, remove OWNER, or delete org
        mockMvc.perform(patch("/api/organizations/members/{memberId}", inviteeMemberId)
                        .session(adminSession.session())
                        .cookie(adminSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", adminSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "role": "OWNER"
                                }
                                """))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/organizations/invitations")
                        .session(adminSession.session())
                        .cookie(adminSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", adminSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "owner-b@example.com",
                                  "role": "OWNER"
                                }
                                """))
                .andExpect(status().isForbidden());

        mockMvc.perform(patch("/api/organizations/members/{memberId}", ownerAMembership.getId())
                        .session(adminSession.session())
                        .cookie(adminSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", adminSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "role": "ADMIN"
                                }
                                """))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/api/organizations/members/{memberId}", ownerAMembership.getId())
                        .session(adminSession.session())
                        .cookie(adminSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", adminSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/api/organizations/{id}", orgA.getId())
                        .session(adminSession.session())
                        .cookie(adminSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", adminSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isForbidden());

        // ADMIN can remove non-owner member
        mockMvc.perform(delete("/api/organizations/members/{memberId}", inviteeMemberId)
                        .session(adminSession.session())
                        .cookie(adminSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", adminSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isNoContent());

        // OWNER cannot delete non-empty org -> 409; cannot delete Default Organization -> 409; can delete new empty org -> 204
        mockMvc.perform(delete("/api/organizations/{id}", orgA.getId())
                        .session(ownerSession.session())
                        .cookie(ownerSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isConflict());

        MvcResult createdOrgRes = mockMvc.perform(post("/api/organizations")
                        .session(ownerSession.session())
                        .cookie(ownerSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerSession.xsrfCookie().getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Disposable Org"
                                }
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        long disposableOrgId = objectMapper.readTree(createdOrgRes.getResponse().getContentAsString()).get("id").asLong();

        mockMvc.perform(delete("/api/organizations/{id}", disposableOrgId)
                        .session(ownerSession.session())
                        .cookie(ownerSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", disposableOrgId))
                .andExpect(status().isNoContent());
        assertThat(organizationRepository.findById(disposableOrgId)).isEmpty();
        assertThat(organizationRepository.findById(defaultOrg.getId())).isPresent();
    }

    @Test
    void protectsLastOwnerUnderSequentialAndConcurrentDemotionOrRemoval() throws Exception {
        AuthSession ownerASession = loginAs("owner-a@example.com");
        OrganizationMember soleOwnerMember = memberRepository
                .findByOrganization_IdAndUser_Id(orgA.getId(), userA.getId())
                .orElseThrow();

        // Single last OWNER cannot be demoted or removed
        mockMvc.perform(patch("/api/organizations/members/{memberId}", soleOwnerMember.getId())
                        .session(ownerASession.session())
                        .cookie(ownerASession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerASession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "role": "ADMIN"
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));

        mockMvc.perform(delete("/api/organizations/members/{memberId}", soleOwnerMember.getId())
                        .session(ownerASession.session())
                        .cookie(ownerASession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerASession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));

        // Invite and accept a second user as OWNER, then race demoting both OWNERS concurrently
        MvcResult secondOwnerInvite = mockMvc.perform(post("/api/organizations/invitations")
                        .session(ownerASession.session())
                        .cookie(ownerASession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerASession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "invitee@example.com",
                                  "role": "OWNER"
                                }
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String secondOwnerToken = objectMapper.readTree(secondOwnerInvite.getResponse().getContentAsString())
                .get("invitationToken").asText();

        AuthSession secondOwnerSession = loginAs("invitee@example.com");
        mockMvc.perform(post("/api/organizations/invitations/accept")
                        .session(secondOwnerSession.session())
                        .cookie(secondOwnerSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", secondOwnerSession.xsrfCookie().getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "token": "%s"
                                }
                                """.formatted(secondOwnerToken)))
                .andExpect(status().isOk());

        long secondOwnerMemberId = memberRepository
                .findByOrganization_IdAndUser_Id(orgA.getId(), extraUser.getId())
                .orElseThrow()
                .getId();

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        try {
            Future<Integer> f1 = pool.submit(() -> demoteMemberConcurrently(
                    ready, start, ownerASession, orgA.getId(), soleOwnerMember.getId()
            ));
            Future<Integer> f2 = pool.submit(() -> demoteMemberConcurrently(
                    ready, start, secondOwnerSession, orgA.getId(), secondOwnerMemberId
            ));

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<Integer> statuses = List.of(f1.get(10, TimeUnit.SECONDS), f2.get(10, TimeUnit.SECONDS));
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
            assertThat(memberRepository.countByOrganization_IdAndRole(orgA.getId(), OrganizationRole.OWNER)).isEqualTo(1L);
        } finally {
            pool.shutdownNow();
        }
    }

    private int demoteMemberConcurrently(
            CountDownLatch ready,
            CountDownLatch start,
            AuthSession auth,
            long orgId,
            long memberId
    ) throws Exception {
        ready.countDown();
        assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
        MvcResult result = mockMvc.perform(patch("/api/organizations/members/{memberId}", memberId)
                        .session(auth.session())
                        .cookie(auth.xsrfCookie())
                        .header("X-XSRF-TOKEN", auth.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "role": "ADMIN"
                                }
                                """))
                .andReturn();
        return result.getResponse().getStatus();
    }

    private AppUser saveUser(String email, String name) {
        return userRepository.saveAndFlush(new AppUser(
                email,
                passwordEncoder.encode("ValidPassword123!"),
                name,
                true,
                Instant.now()
        ));
    }

    private WebhookEvent saveEvent(
            WebhookEndpoint endpoint,
            String eventId,
            WebhookEventStatus status,
            int attemptCount,
            int maxAttempts
    ) {
        WebhookEvent event = new WebhookEvent(
                eventId,
                "order.created",
                "{\"ok\":true}",
                maxAttempts,
                null,
                Instant.now(),
                endpoint
        );
        event.setStatus(status);
        event.setAttemptCount(attemptCount);
        return eventRepository.saveAndFlush(event);
    }

    private AuthSession registerAndLogin(String email, String name) throws Exception {
        Cookie csrf = fetchCsrfCookie(null);
        mockMvc.perform(post("/api/auth/register")
                        .cookie(csrf)
                        .header("X-XSRF-TOKEN", csrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "ValidPassword123!",
                                  "name": "%s"
                                }
                                """.formatted(email, name)))
                .andExpect(status().isCreated());
        return loginAs(email);
    }

    private AuthSession loginAs(String email) throws Exception {
        MockHttpSession session = new MockHttpSession();
        Cookie csrf = fetchCsrfCookie(session);
        MvcResult loginResult = mockMvc.perform(post("/api/auth/login")
                        .session(session)
                        .cookie(csrf)
                        .header("X-XSRF-TOKEN", csrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "ValidPassword123!"
                                }
                                """.formatted(email)))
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
        return new AuthSession(authenticatedSession, rotatedXsrf);
    }

    private Cookie fetchCsrfCookie(MockHttpSession session) throws Exception {
        var builder = get("/api/auth/csrf");
        if (session != null) {
            builder.session(session);
        }
        MvcResult result = mockMvc.perform(builder)
                .andExpect(status().isOk())
                .andReturn();
        Cookie cookie = result.getResponse().getCookie("XSRF-TOKEN");
        assertThat(cookie).isNotNull();
        return cookie;
    }

    private record AuthSession(MockHttpSession session, Cookie xsrfCookie) {
    }
}
