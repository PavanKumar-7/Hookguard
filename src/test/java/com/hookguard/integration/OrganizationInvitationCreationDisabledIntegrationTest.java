package com.hookguard.integration;

import com.hookguard.entity.AppUser;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationInvitation;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "hookguard.scheduler.enabled=false",
        "hookguard.rate-limit.enabled=false",
        "hookguard.invitations.creation-enabled=false"
})
@AutoConfigureMockMvc
class OrganizationInvitationCreationDisabledIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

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

    private Organization org;
    private AppUser owner;
    private AppUser invitee;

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
        org = organizationRepository.saveAndFlush(new Organization("Controlled Org", now));
        owner = userRepository.saveAndFlush(
                new AppUser("owner@example.com", passwordEncoder.encode("ValidPassword123!"), "Owner", true, now)
        );
        invitee = userRepository.saveAndFlush(
                new AppUser("invitee@example.com", passwordEncoder.encode("ValidPassword123!"), "Invitee", true, now)
        );
        memberRepository.saveAndFlush(new OrganizationMember(owner, org, OrganizationRole.OWNER, now));
    }

    @Test
    void blocksNewInvitationCreationWhenDisabledWhileAllowingExistingAcceptance() throws Exception {
        AuthSession ownerSession = loginAs("owner@example.com");

        // Creating new invitations is explicitly blocked when creation-enabled=false
        mockMvc.perform(post("/api/organizations/invitations")
                        .session(ownerSession.session())
                        .cookie(ownerSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", org.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"invitee@example.com\",\"role\":\"MEMBER\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Organization invitation creation is currently disabled"));

        assertThat(invitationRepository.findAll()).isEmpty();

        // Pre-existing invitation can still be viewed and accepted safely
        String rawToken = "hginv_preexisting_controlled_token";
        String tokenHash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(rawToken.getBytes(StandardCharsets.UTF_8))
        );
        invitationRepository.saveAndFlush(new OrganizationInvitation(
                org,
                "invitee@example.com",
                OrganizationRole.MEMBER,
                tokenHash,
                owner,
                Instant.now().plus(24, ChronoUnit.HOURS),
                Instant.now()
        ));

        AuthSession inviteeSession = loginAs("invitee@example.com");
        mockMvc.perform(get("/api/organizations/invitations/incoming").session(inviteeSession.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));

        mockMvc.perform(post("/api/organizations/invitations/accept")
                        .session(inviteeSession.session())
                        .cookie(inviteeSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", inviteeSession.xsrfCookie().getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + rawToken + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(org.getId()));
    }

    private AuthSession loginAs(String email) throws Exception {
        MockHttpSession session = new MockHttpSession();
        MvcResult csrfRes = mockMvc.perform(get("/api/auth/csrf").session(session))
                .andExpect(status().isOk())
                .andReturn();
        Cookie xsrfCookie = csrfRes.getResponse().getCookie("XSRF-TOKEN");
        assertThat(xsrfCookie).isNotNull();

        MvcResult loginResult = mockMvc.perform(post("/api/auth/login")
                        .session(session)
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"ValidPassword123!\"}"))
                .andExpect(status().isOk())
                .andReturn();

        MockHttpSession authedSession = (MockHttpSession) loginResult.getRequest().getSession(false);
        Cookie rotated = null;
        for (Cookie cookie : loginResult.getResponse().getCookies()) {
            if ("XSRF-TOKEN".equals(cookie.getName()) && !cookie.getValue().isEmpty()) {
                rotated = cookie;
            }
        }
        return new AuthSession(authedSession, rotated != null ? rotated : xsrfCookie);
    }

    private record AuthSession(MockHttpSession session, Cookie xsrfCookie) {
    }
}
