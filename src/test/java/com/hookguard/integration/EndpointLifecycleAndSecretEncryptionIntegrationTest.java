package com.hookguard.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import com.hookguard.service.SecretEncryptionService;
import com.hookguard.service.SigningSecretMigrationService;
import com.hookguard.service.WebhookSignatureService;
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
import java.time.Instant;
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
class EndpointLifecycleAndSecretEncryptionIntegrationTest {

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
    private SecretEncryptionService secretEncryptionService;

    @Autowired
    private SigningSecretMigrationService migrationService;

    private Organization orgA;
    private Organization orgB;

    @BeforeEach
    void setUp() {
        attemptRepository.deleteAll();
        eventRepository.deleteAll();
        endpointRepository.deleteAll();
        memberRepository.deleteAll();
        organizationRepository.deleteAll();
        userRepository.deleteAll();

        Instant now = Instant.now();
        orgA = organizationRepository.saveAndFlush(new Organization("Org A", now));
        orgB = organizationRepository.saveAndFlush(new Organization("Org B", now));

        AppUser ownerA = userRepository.saveAndFlush(
                new AppUser("owner-a@example.com", passwordEncoder.encode("Password123!"), "Owner A", true, now)
        );
        AppUser memberA = userRepository.saveAndFlush(
                new AppUser("member-a@example.com", passwordEncoder.encode("Password123!"), "Member A", true, now)
        );
        AppUser ownerB = userRepository.saveAndFlush(
                new AppUser("owner-b@example.com", passwordEncoder.encode("Password123!"), "Owner B", true, now)
        );

        memberRepository.saveAndFlush(new OrganizationMember(ownerA, orgA, OrganizationRole.OWNER, now));
        memberRepository.saveAndFlush(new OrganizationMember(memberA, orgA, OrganizationRole.MEMBER, now));
        memberRepository.saveAndFlush(new OrganizationMember(ownerB, orgB, OrganizationRole.OWNER, now));
    }

    @Test
    void encryptsSecretsSupportsV1ReplayProtectionRotatesDeactivatesReactivatesAndProtectsDelete() throws Exception {
        AuthSession ownerASession = login("owner-a@example.com", "Password123!");
        AuthSession memberASession = login("member-a@example.com", "Password123!");
        AuthSession ownerBSession = login("owner-b@example.com", "Password123!");

        // 1. Create endpoint -> returns plaintext once, persists ciphertext
        MvcResult createResult = mockMvc.perform(post("/api/endpoints")
                        .session(ownerASession.session())
                        .cookie(ownerASession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerASession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Lifecycle Hook\",\"targetUrl\":\"https://example.com/hook\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.signingSecret").isNotEmpty())
                .andReturn();

        JsonNode createdJson = objectMapper.readTree(createResult.getResponse().getContentAsString());
        long endpointId = createdJson.get("id").asLong();
        String initialSecret = createdJson.get("signingSecret").asText();
        assertThat(initialSecret).startsWith("whsec_");

        WebhookEndpoint persisted = endpointRepository.findById(endpointId).orElseThrow();
        assertThat(persisted.getSigningSecret()).startsWith("enc:v1:");
        assertThat(persisted.getSigningSecret()).doesNotContain(initialSecret);
        assertThat(secretEncryptionService.decrypt(persisted.getSigningSecret(), orgA.getId())).isEqualTo(initialSecret);

        // 2. V1 signature succeeds and rejects tampered eventId / expired timestamp
        byte[] payload = "{\"orderId\":\"ord_55\"}".getBytes(StandardCharsets.UTF_8);
        String v1Sig = signatureService.computeV1SignatureHeader(payload, initialSecret, "evt_v1_1", "order.created");

        mockMvc.perform(post("/api/webhooks/{id}/events", endpointId)
                        .header("X-Event-Id", "evt_v1_1")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", v1Sig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isAccepted());

        mockMvc.perform(post("/api/webhooks/{id}/events", endpointId)
                        .header("X-Event-Id", "evt_v1_replayed_id")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", v1Sig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isUnauthorized());

        long expiredTs = Instant.now().minusSeconds(600).getEpochSecond();
        String expiredSig = signatureService.computeV1SignatureHeader(
                payload, initialSecret, "evt_v1_exp", "order.created", expiredTs
        );
        mockMvc.perform(post("/api/webhooks/{id}/events", endpointId)
                        .header("X-Event-Id", "evt_v1_exp")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", expiredSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isUnauthorized());

        // 3. MEMBER and foreign-org OWNER cannot rotate, deactivate, reactivate, or delete
        mockMvc.perform(post("/api/endpoints/{id}/rotate-secret", endpointId)
                        .session(memberASession.session())
                        .cookie(memberASession.xsrfCookie())
                        .header("X-XSRF-TOKEN", memberASession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/endpoints/{id}/deactivate", endpointId)
                        .session(memberASession.session())
                        .cookie(memberASession.xsrfCookie())
                        .header("X-XSRF-TOKEN", memberASession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/api/endpoints/{id}", endpointId)
                        .session(memberASession.session())
                        .cookie(memberASession.xsrfCookie())
                        .header("X-XSRF-TOKEN", memberASession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/endpoints/{id}/rotate-secret", endpointId)
                        .session(ownerBSession.session())
                        .cookie(ownerBSession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerBSession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgB.getId()))
                .andExpect(status().isNotFound());

        // 4. OWNER rotates secret -> old secret rejected immediately, new secret accepted
        MvcResult rotateResult = mockMvc.perform(post("/api/endpoints/{id}/rotate-secret", endpointId)
                        .session(ownerASession.session())
                        .cookie(ownerASession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerASession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.signingSecret").isNotEmpty())
                .andReturn();

        String rotatedSecret = objectMapper.readTree(rotateResult.getResponse().getContentAsString())
                .get("signingSecret").asText();
        assertThat(rotatedSecret).startsWith("whsec_").isNotEqualTo(initialSecret);

        String oldSigForNewEvent = signatureService.computeV1SignatureHeader(payload, initialSecret, "evt_v1_2", "order.created");
        mockMvc.perform(post("/api/webhooks/{id}/events", endpointId)
                        .header("X-Event-Id", "evt_v1_2")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", oldSigForNewEvent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isUnauthorized());

        String newSigForNewEvent = signatureService.computeV1SignatureHeader(payload, rotatedSecret, "evt_v1_2", "order.created");
        mockMvc.perform(post("/api/webhooks/{id}/events", endpointId)
                        .header("X-Event-Id", "evt_v1_2")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", newSigForNewEvent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isAccepted());

        // 5. Deactivate & Reactivate lifecycle + includeInactive listing
        mockMvc.perform(post("/api/endpoints/{id}/deactivate", endpointId)
                        .session(ownerASession.session())
                        .cookie(ownerASession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerASession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));

        mockMvc.perform(get("/api/endpoints")
                        .session(ownerASession.session())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        mockMvc.perform(get("/api/endpoints?includeInactive=true")
                        .session(ownerASession.session())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].active").value(false))
                .andExpect(jsonPath("$[0].signingSecret").doesNotExist());

        mockMvc.perform(post("/api/webhooks/{id}/events", endpointId)
                        .header("X-Event-Id", "evt_v1_inactive")
                        .header("X-Event-Type", "order.created")
                        .header("X-HookGuard-Signature", signatureService.computeV1SignatureHeader(payload, rotatedSecret, "evt_v1_inactive", "order.created"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isConflict());

        mockMvc.perform(post("/api/endpoints/{id}/reactivate", endpointId)
                        .session(ownerASession.session())
                        .cookie(ownerASession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerASession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true));

        // 6. Delete blocked when events exist -> allowed when endpoint has no events
        mockMvc.perform(delete("/api/endpoints/{id}", endpointId)
                        .session(ownerASession.session())
                        .cookie(ownerASession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerASession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isConflict());

        MvcResult emptyEndpointRes = mockMvc.perform(post("/api/endpoints")
                        .session(ownerASession.session())
                        .cookie(ownerASession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerASession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Unused Hook\",\"targetUrl\":\"https://example.com/unused\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        long emptyEndpointId = objectMapper.readTree(emptyEndpointRes.getResponse().getContentAsString()).get("id").asLong();

        mockMvc.perform(delete("/api/endpoints/{id}", emptyEndpointId)
                        .session(ownerASession.session())
                        .cookie(ownerASession.xsrfCookie())
                        .header("X-XSRF-TOKEN", ownerASession.xsrfCookie().getValue())
                        .header("X-Organization-Id", orgA.getId()))
                .andExpect(status().isNoContent());

        assertThat(endpointRepository.findById(emptyEndpointId)).isEmpty();
    }

    @Test
    void migrationServiceEncryptsLegacyPlaintextRecordsWithoutBreakingVerification() throws Exception {
        String legacyPlaintext = signatureService.generateSecret();
        WebhookEndpoint legacyEndpoint = endpointRepository.saveAndFlush(
                new WebhookEndpoint("Legacy Plaintext", "https://example.com/legacy", true, legacyPlaintext, orgA)
        );

        int migrated = migrationService.migratePlaintextSecrets();
        assertThat(migrated).isEqualTo(1);
        assertThat(migrationService.migratePlaintextSecrets()).isZero();

        WebhookEndpoint reloaded = endpointRepository.findById(legacyEndpoint.getId()).orElseThrow();
        assertThat(reloaded.getSigningSecret()).startsWith("enc:v1:");
        assertThat(secretEncryptionService.decrypt(reloaded.getSigningSecret(), orgA.getId()))
                .isEqualTo(legacyPlaintext);

        byte[] payload = "{\"migrated\":true}".getBytes(StandardCharsets.UTF_8);
        String v1Sig = signatureService.computeV1SignatureHeader(payload, legacyPlaintext, "evt_mig_1", "legacy.ok");
        mockMvc.perform(post("/api/webhooks/{id}/events", legacyEndpoint.getId())
                        .header("X-Event-Id", "evt_mig_1")
                        .header("X-Event-Type", "legacy.ok")
                        .header("X-HookGuard-Signature", v1Sig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isAccepted());

        // Concurrent migration passes remain race-free and idempotent
        String legacySecretA = signatureService.generateSecret();
        String legacySecretB = signatureService.generateSecret();
        WebhookEndpoint concurrentA = endpointRepository.saveAndFlush(
                new WebhookEndpoint("Concurrent A", "https://example.com/ca", true, legacySecretA, orgA)
        );
        WebhookEndpoint concurrentB = endpointRepository.saveAndFlush(
                new WebhookEndpoint("Concurrent B", "https://example.com/cb", true, legacySecretB, orgB)
        );

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Integer> f1 = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return migrationService.migratePlaintextSecrets();
            });
            Future<Integer> f2 = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return migrationService.migratePlaintextSecrets();
            });
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(f1.get(10, TimeUnit.SECONDS) + f2.get(10, TimeUnit.SECONDS)).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }

        WebhookEndpoint reloadedA = endpointRepository.findById(concurrentA.getId()).orElseThrow();
        WebhookEndpoint reloadedB = endpointRepository.findById(concurrentB.getId()).orElseThrow();
        assertThat(reloadedA.getSigningSecret()).startsWith("enc:v1:");
        assertThat(reloadedB.getSigningSecret()).startsWith("enc:v1:");
        assertThat(secretEncryptionService.decrypt(reloadedA.getSigningSecret(), orgA.getId())).isEqualTo(legacySecretA);
        assertThat(secretEncryptionService.decrypt(reloadedB.getSigningSecret(), orgB.getId())).isEqualTo(legacySecretB);
    }

    private AuthSession login(String email, String password) throws Exception {
        MockHttpSession session = new MockHttpSession();
        MvcResult csrfResult = mockMvc.perform(get("/api/auth/csrf").session(session))
                .andExpect(status().isOk())
                .andReturn();
        Cookie xsrfCookie = csrfResult.getResponse().getCookie("XSRF-TOKEN");
        assertThat(xsrfCookie).isNotNull();

        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .session(session)
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();

        MockHttpSession authedSession = (MockHttpSession) result.getRequest().getSession(false);
        Cookie rotated = null;
        for (Cookie cookie : result.getResponse().getCookies()) {
            if ("XSRF-TOKEN".equals(cookie.getName()) && !cookie.getValue().isEmpty()) {
                rotated = cookie;
            }
        }
        return new AuthSession(authedSession, rotated != null ? rotated : xsrfCookie);
    }

    private record AuthSession(MockHttpSession session, Cookie xsrfCookie) {
    }
}
