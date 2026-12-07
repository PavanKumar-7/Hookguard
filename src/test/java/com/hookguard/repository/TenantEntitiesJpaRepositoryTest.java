package com.hookguard.repository;

import com.hookguard.entity.AppUser;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationMember;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.entity.WebhookEndpoint;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
class TenantEntitiesJpaRepositoryTest {

    @Autowired
    private AppUserJpaRepository userRepository;

    @Autowired
    private OrganizationJpaRepository organizationRepository;

    @Autowired
    private OrganizationMemberJpaRepository memberRepository;

    @Autowired
    private WebhookEndpointJpaRepository endpointRepository;

    @Test
    void persistsUserOrganizationMembershipAndEndpointOrganizationLink() {
        Instant now = Instant.parse("2026-12-07T05:00:00Z");
        AppUser owner = userRepository.saveAndFlush(
                new AppUser("owner@example.com", "$2a$10$hashvalue", "Owner User", true, now)
        );
        Organization org = organizationRepository.saveAndFlush(new Organization("Acme Org", now));
        OrganizationMember membership = memberRepository.saveAndFlush(
                new OrganizationMember(owner, org, OrganizationRole.OWNER, now)
        );
        WebhookEndpoint endpoint = endpointRepository.saveAndFlush(
                new WebhookEndpoint("Orders", "https://example.com/webhooks", true, "whsec_abc123", org)
        );

        assertThat(owner.getId()).isPositive();
        assertThat(org.getId()).isPositive();
        assertThat(membership.getId()).isPositive();
        assertThat(membership.getRole()).isEqualTo(OrganizationRole.OWNER);
        assertThat(endpoint.getOrganization().getId()).isEqualTo(org.getId());
        assertThat(userRepository.findByEmail("owner@example.com")).isPresent();
        assertThat(memberRepository.findByOrganization_IdAndUser_Id(org.getId(), owner.getId())).isPresent();
    }

    @Test
    void enforcesUniqueUserEmailAndUniqueMembershipPerOrganization() {
        Instant now = Instant.parse("2026-12-07T05:00:00Z");
        AppUser user = userRepository.saveAndFlush(
                new AppUser("alice@example.com", "$2a$10$hashvalue", "Alice", true, now)
        );
        Organization org = organizationRepository.saveAndFlush(new Organization("Acme Org", now));
        memberRepository.saveAndFlush(new OrganizationMember(user, org, OrganizationRole.ADMIN, now));

        assertThatThrownBy(() -> userRepository.saveAndFlush(
                new AppUser("alice@example.com", "$2a$10$otherhash", "Alice Duplicate", true, now)
        )).isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> memberRepository.saveAndFlush(
                new OrganizationMember(user, org, OrganizationRole.MEMBER, now)
        )).isInstanceOf(DataIntegrityViolationException.class);
    }
}
