package com.hookguard.integration;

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
import com.hookguard.service.DefaultOrganizationBootstrapService;
import com.hookguard.service.DefaultOrganizationBootstrapService.BootstrapOutcome;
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

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "hookguard.scheduler.enabled=false"
})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class DefaultOrganizationBootstrapIntegrationTest {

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
    private DefaultOrganizationBootstrapService bootstrapService;

    @BeforeEach
    void setUp() {
        attemptRepository.deleteAll();
        eventRepository.deleteAll();
        endpointRepository.deleteAll();
        memberRepository.deleteAll();
        organizationRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void registrationAndLoginNeverClaimDefaultOrganizationAutomatically() throws Exception {
        Organization defaultOrg = organizationRepository.saveAndFlush(
                new Organization("Default Organization", Instant.now())
        );
        endpointRepository.saveAndFlush(
                new WebhookEndpoint("Legacy Endpoint", "https://example.com/legacy", true, "whsec_legacy", defaultOrg)
        );

        MvcResult csrfResult = mockMvc.perform(get("/api/auth/csrf"))
                .andExpect(status().isOk())
                .andReturn();
        Cookie xsrfCookie = csrfResult.getResponse().getCookie("XSRF-TOKEN");
        String csrfToken = objectMapper.readTree(csrfResult.getResponse().getContentAsString()).get("token").asText();

        mockMvc.perform(post("/api/auth/register")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", csrfToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", "first.user@example.com",
                                "password", "Password123!",
                                "name", "First User"
                        ))))
                .andExpect(status().isCreated());

        assertThat(memberRepository.findAllByOrganization_IdOrderByIdAsc(defaultOrg.getId())).isEmpty();
    }

    @Test
    void repeatedBootstrapIsIdempotentAndPreservesExistingDefaultOrgData() {
        Organization defaultOrg = organizationRepository.saveAndFlush(
                new Organization("Default Organization", Instant.now())
        );
        WebhookEndpoint legacyEndpoint = endpointRepository.saveAndFlush(
                new WebhookEndpoint("Legacy Endpoint", "https://example.com/legacy", true, "whsec_legacy", defaultOrg)
        );
        AppUser operator = userRepository.saveAndFlush(
                new AppUser("operator@example.com", passwordEncoder.encode("Password123!"), "Operator", true, Instant.now())
        );

        assertThat(bootstrapService.bootstrapOwner("  OPERATOR@Example.COM ")).isEqualTo(BootstrapOutcome.CREATED_OWNER);
        assertThat(bootstrapService.bootstrapOwner("operator@example.com")).isEqualTo(BootstrapOutcome.ALREADY_OWNER);

        List<OrganizationMember> members = memberRepository.findAllByOrganization_IdOrderByIdAsc(defaultOrg.getId());
        assertThat(members).hasSize(1);
        assertThat(members.get(0).getUser().getId()).isEqualTo(operator.getId());
        assertThat(members.get(0).getRole()).isEqualTo(OrganizationRole.OWNER);
        assertThat(endpointRepository.findByIdAndOrganization_Id(legacyEndpoint.getId(), defaultOrg.getId())).isPresent();
    }

    @Test
    void concurrentBootstrapExecutionsCreateSingleOwnerMembershipSafely() throws Exception {
        Organization defaultOrg = organizationRepository.saveAndFlush(
                new Organization("Default Organization", Instant.now())
        );
        AppUser operator = userRepository.saveAndFlush(
                new AppUser("operator@example.com", passwordEncoder.encode("Password123!"), "Operator", true, Instant.now())
        );

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Callable<BootstrapOutcome> task = () -> {
                ready.countDown();
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                return bootstrapService.bootstrapOwner("operator@example.com");
            };

            Future<BootstrapOutcome> first = pool.submit(task);
            Future<BootstrapOutcome> second = pool.submit(task);
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            BootstrapOutcome firstOutcome = first.get(10, TimeUnit.SECONDS);
            BootstrapOutcome secondOutcome = second.get(10, TimeUnit.SECONDS);

            assertThat(List.of(firstOutcome, secondOutcome))
                    .containsExactlyInAnyOrder(BootstrapOutcome.CREATED_OWNER, BootstrapOutcome.ALREADY_OWNER);

            List<OrganizationMember> members = memberRepository.findAllByOrganization_IdOrderByIdAsc(defaultOrg.getId());
            assertThat(members).hasSize(1);
            assertThat(members.get(0).getUser().getId()).isEqualTo(operator.getId());
            assertThat(members.get(0).getRole()).isEqualTo(OrganizationRole.OWNER);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void nonOwnerMembershipAndDisabledOrMissingUserFailSafelyInDatabase() {
        Organization defaultOrg = organizationRepository.saveAndFlush(
                new Organization("Default Organization", Instant.now())
        );
        AppUser memberUser = userRepository.saveAndFlush(
                new AppUser("member@example.com", passwordEncoder.encode("Password123!"), "Member", true, Instant.now())
        );
        userRepository.saveAndFlush(
                new AppUser("disabled@example.com", passwordEncoder.encode("Password123!"), "Disabled", false, Instant.now())
        );
        memberRepository.saveAndFlush(
                new OrganizationMember(memberUser, defaultOrg, OrganizationRole.MEMBER, Instant.now())
        );

        assertThatThrownBy(() -> bootstrapService.bootstrapOwner("member@example.com"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MEMBER");

        OrganizationMember unchanged = memberRepository
                .findByOrganization_IdAndUser_Id(defaultOrg.getId(), memberUser.getId())
                .orElseThrow();
        assertThat(unchanged.getRole()).isEqualTo(OrganizationRole.MEMBER);

        assertThatThrownBy(() -> bootstrapService.bootstrapOwner("disabled@example.com"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("disabled");

        assertThatThrownBy(() -> bootstrapService.bootstrapOwner("missing@example.com"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not exist");
    }
}
