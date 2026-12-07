package com.hookguard.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hookguard.entity.AppUser;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationInvitation;
import com.hookguard.entity.OrganizationInvitationStatus;
import com.hookguard.entity.OrganizationMember;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.repository.AppUserJpaRepository;
import com.hookguard.repository.DeliveryAttemptJpaRepository;
import com.hookguard.repository.OrganizationInvitationJpaRepository;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "hookguard.scheduler.enabled=false",
        "hookguard.rate-limit.enabled=false"
})
@AutoConfigureMockMvc
class OrganizationInvitationIntegrationTest {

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

    private Organization orgA;
    private AppUser ownerA;
    private AppUser adminA;
    private AppUser invitee;
    private AppUser wrongUser;

    @BeforeEach
    void setUp() {
        attemptRepository.deleteAll();
        eventRepository.deleteAll();
        endpointRepository.deleteAll();
        invitationRepository.deleteAll();
        memberRepository.deleteAll();
        organizationRepository.deleteAll();
        userRepository.deleteAll();

        Instant now = Instant.now();
        orgA = organizationRepository.saveAndFlush(new Organization("Org Alpha", now));
        ownerA = saveUser("owner-a@example.com", "Owner A");
        adminA = saveUser("admin-a@example.com", "Admin A");
        invitee = saveUser("invitee@example.com", "Invitee");
        wrongUser = saveUser("wrong@example.com", "Wrong User");

        memberRepository.saveAndFlush(new OrganizationMember(ownerA, orgA, OrganizationRole.OWNER, now));
        memberRepository.saveAndFlush(new OrganizationMember(adminA, orgA, OrganizationRole.ADMIN, now));
    }

    @Test
    void doesNotEnumerateEmailsStoresHashOnlyEnforcesConsentAndPreventsReplay() throws Exception {
        AuthSession ownerSession = loginAs("owner-a@example.com");
        AuthSession inviteeSession = loginAs("invitee@example.com");
        AuthSession wrongSession = loginAs("wrong@example.com");

        // Unregistered arbitrary email returns identical 201 without revealing account non-existence
        mockMvc.perform(post("/api/organizations/invitations")
                        .session(ownerSession.session())
                        .cookie(ownerSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"nobody-registered@example.com\",\"role\":\"MEMBER\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.invitationToken").isNotEmpty());

        // Direct unconsented POST /api/organizations/members endpoint is disabled
        mockMvc.perform(post("/api/organizations/members")
                        .session(ownerSession.session())
                        .cookie(ownerSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"invitee@example.com\",\"role\":\"MEMBER\"}"))
                .andExpect(status().is4xxClientError());

        // Invite existing user -> victim is NOT a member until explicit acceptance
        MvcResult inviteRes = mockMvc.perform(post("/api/organizations/invitations")
                        .session(ownerSession.session())
                        .cookie(ownerSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"invitee@example.com\",\"role\":\"ADMIN\"}"))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode inviteJson = objectMapper.readTree(inviteRes.getResponse().getContentAsString());
        long invitationId = inviteJson.get("id").asLong();
        String rawToken = inviteJson.get("invitationToken").asText();
        assertThat(rawToken).startsWith("hginv_");

        // Only SHA-256 hash is persisted; raw token never stored in DB
        OrganizationInvitation stored = invitationRepository.findById(invitationId).orElseThrow();
        assertThat(stored.getTokenHash()).hasSize(64).isNotEqualTo(rawToken);
        assertThat(memberRepository.findByOrganization_IdAndUser_Id(orgA.getId(), invitee.getId())).isEmpty();

        // Wrong authenticated user cannot accept another user's token
        mockMvc.perform(post("/api/organizations/invitations/accept")
                        .session(wrongSession.session())
                        .cookie(wrongSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", wrongSession.xsrfCookie().getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + rawToken + "\"}"))
                .andExpect(status().isBadRequest());
        assertThat(memberRepository.findByOrganization_IdAndUser_Id(orgA.getId(), wrongUser.getId())).isEmpty();

        // Correct recipient sees incoming invitation (without token hash) and accepts it
        mockMvc.perform(get("/api/organizations/invitations/incoming")
                        .session(inviteeSession.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].organizationId").value(orgA.getId()))
                .andExpect(jsonPath("$[0].tokenHash").doesNotExist());

        mockMvc.perform(post("/api/organizations/invitations/accept")
                        .session(inviteeSession.session())
                        .cookie(inviteeSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", inviteeSession.xsrfCookie().getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + rawToken + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(orgA.getId()))
                .andExpect(jsonPath("$.role").value("ADMIN"));

        assertThat(memberRepository.findByOrganization_IdAndUser_Id(orgA.getId(), invitee.getId())).isPresent();

        // Single-use replay rejected
        mockMvc.perform(post("/api/organizations/invitations/accept")
                        .session(inviteeSession.session())
                        .cookie(inviteeSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", inviteeSession.xsrfCookie().getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + rawToken + "\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsExpiredInvitationAndSerializesConcurrentAcceptance() throws Exception {
        AuthSession ownerSession = loginAs("owner-a@example.com");
        AuthSession inviteeSession = loginAs("invitee@example.com");

        // 1. Expired invitation rejected
        MvcResult expInviteRes = mockMvc.perform(post("/api/organizations/invitations")
                        .session(ownerSession.session())
                        .cookie(ownerSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"wrong@example.com\",\"role\":\"MEMBER\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode expJson = objectMapper.readTree(expInviteRes.getResponse().getContentAsString());
        OrganizationInvitation expEntity = invitationRepository.findById(expJson.get("id").asLong()).orElseThrow();
        ReflectionTestUtils.setField(expEntity, "expiresAt", Instant.now().minusSeconds(60));
        invitationRepository.saveAndFlush(expEntity);

        AuthSession wrongSession = loginAs("wrong@example.com");
        mockMvc.perform(post("/api/organizations/invitations/accept")
                        .session(wrongSession.session())
                        .cookie(wrongSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", wrongSession.xsrfCookie().getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + expJson.get("invitationToken").asText() + "\"}"))
                .andExpect(status().isBadRequest());

        // 2. Concurrent acceptance race on valid invitation -> exactly one 200 and one 400
        MvcResult raceInviteRes = mockMvc.perform(post("/api/organizations/invitations")
                        .session(ownerSession.session())
                        .cookie(ownerSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"invitee@example.com\",\"role\":\"MEMBER\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String raceToken = objectMapper.readTree(raceInviteRes.getResponse().getContentAsString())
                .get("invitationToken").asText();

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> f1 = pool.submit(() -> acceptConcurrently(ready, start, inviteeSession, raceToken));
            Future<Integer> f2 = pool.submit(() -> acceptConcurrently(ready, start, inviteeSession, raceToken));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<Integer> statuses = List.of(f1.get(10, TimeUnit.SECONDS), f2.get(10, TimeUnit.SECONDS));
            assertThat(statuses).containsExactlyInAnyOrder(200, 400);
        } finally {
            pool.shutdownNow();
        }
        assertThat(memberRepository.findByOrganization_IdAndUser_Id(orgA.getId(), invitee.getId())).isPresent();
    }

    @Test
    void enforcesAdminRestrictionsOnInvitationsAndSupportsRevokeAndDecline() throws Exception {
        AuthSession ownerSession = loginAs("owner-a@example.com");
        AuthSession adminSession = loginAs("admin-a@example.com");
        AuthSession inviteeSession = loginAs("invitee@example.com");

        // ADMIN cannot invite OWNER
        mockMvc.perform(post("/api/organizations/invitations")
                        .session(adminSession.session())
                        .cookie(adminSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", adminSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"invitee@example.com\",\"role\":\"OWNER\"}"))
                .andExpect(status().isForbidden());

        // OWNER invites OWNER -> ADMIN cannot revoke OWNER invitation
        MvcResult ownerInviteRes = mockMvc.perform(post("/api/organizations/invitations")
                        .session(ownerSession.session())
                        .cookie(ownerSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"invitee@example.com\",\"role\":\"OWNER\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        long ownerInviteId = objectMapper.readTree(ownerInviteRes.getResponse().getContentAsString()).get("id").asLong();

        mockMvc.perform(delete("/api/organizations/invitations/{id}", ownerInviteId)
                        .session(adminSession.session())
                        .cookie(adminSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", adminSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isForbidden());

        // Recipient can decline incoming invitation
        mockMvc.perform(post("/api/organizations/invitations/incoming/{id}/decline", ownerInviteId)
                        .session(inviteeSession.session())
                        .cookie(inviteeSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", inviteeSession.xsrfCookie().getValue()))
                .andExpect(status().isNoContent());

        assertThat(invitationRepository.findById(ownerInviteId).orElseThrow().getStatus())
                .isEqualTo(OrganizationInvitationStatus.DECLINED);
    }

    private int acceptConcurrently(
            CountDownLatch ready,
            CountDownLatch start,
            AuthSession session,
            String token
    ) throws Exception {
        ready.countDown();
        assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
        MvcResult res = mockMvc.perform(post("/api/organizations/invitations/accept")
                        .session(session.session())
                        .cookie(session.xsrfCookie())
                        .header("X-XSRF-TOKEN", session.xsrfCookie().getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + token + "\"}"))
                .andReturn();
        return res.getResponse().getStatus();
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

    private AuthSession loginAs(String email) throws Exception {
        MockHttpSession session = new MockHttpSession();
        MvcResult csrfRes = mockMvc.perform(get("/api/auth/csrf").session(session))
                .andExpect(status().isOk())
                .andReturn();
        Cookie csrfCookie = csrfRes.getResponse().getCookie("XSRF-TOKEN");
        assertThat(csrfCookie).isNotNull();

        MvcResult loginResult = mockMvc.perform(post("/api/auth/login")
                        .session(session)
                        .cookie(csrfCookie)
                        .header("X-XSRF-TOKEN", csrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"ValidPassword123!\"}"))
                .andExpect(status().isOk())
                .andReturn();

        MockHttpSession authedSession = (MockHttpSession) loginResult.getRequest().getSession(false);
        Cookie rotated = null;
        for (Cookie c : loginResult.getResponse().getCookies()) {
            if ("XSRF-TOKEN".equals(c.getName()) && !c.getValue().isEmpty()) {
                rotated = c;
            }
        }
        return new AuthSession(authedSession, rotated != null ? rotated : csrfCookie);
    }

    private record AuthSession(MockHttpSession session, Cookie xsrfCookie) {
    }
}
