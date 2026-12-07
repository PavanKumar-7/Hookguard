package com.hookguard.service;

import com.hookguard.entity.AppUser;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationMember;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.repository.AppUserJpaRepository;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import com.hookguard.service.DefaultOrganizationBootstrapService.BootstrapOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultOrganizationBootstrapServiceTest {

    @Mock
    private AppUserJpaRepository userRepository;

    @Mock
    private OrganizationJpaRepository organizationRepository;

    @Mock
    private OrganizationMemberJpaRepository memberRepository;

    @Test
    void blankConfigurationPerformsNoOperation() {
        DefaultOrganizationBootstrapService service = new DefaultOrganizationBootstrapService(
                userRepository,
                organizationRepository,
                memberRepository,
                "   "
        );

        assertThat(service.bootstrapConfiguredOwner()).isEqualTo(BootstrapOutcome.SKIPPED);
        assertThat(service.bootstrapOwner(null)).isEqualTo(BootstrapOutcome.SKIPPED);
        assertThat(service.bootstrapOwner("")).isEqualTo(BootstrapOutcome.SKIPPED);

        verifyNoInteractions(userRepository, organizationRepository, memberRepository);
    }

    @Test
    void missingConfiguredUserFailsSafely() {
        DefaultOrganizationBootstrapService service = serviceWithEmail("Operator@Example.com");
        when(userRepository.findByEmail("operator@example.com")).thenReturn(Optional.empty());

        assertThatThrownBy(service::bootstrapConfiguredOwner)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not exist");

        verify(userRepository).findByEmail("operator@example.com");
        verifyNoInteractions(organizationRepository, memberRepository);
    }

    @Test
    void disabledConfiguredUserFailsSafely() {
        DefaultOrganizationBootstrapService service = serviceWithEmail("operator@example.com");
        AppUser disabledUser = user(7L, "operator@example.com", false);
        when(userRepository.findByEmail("operator@example.com")).thenReturn(Optional.of(disabledUser));

        assertThatThrownBy(service::bootstrapConfiguredOwner)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("disabled");

        verifyNoInteractions(organizationRepository, memberRepository);
    }

    @Test
    void missingDefaultOrganizationFailsSafelyAndNeverCreatesOne() {
        DefaultOrganizationBootstrapService service = serviceWithEmail("operator@example.com");
        AppUser enabledUser = user(7L, "operator@example.com", true);
        when(userRepository.findByEmail("operator@example.com")).thenReturn(Optional.of(enabledUser));
        when(organizationRepository.findFirstByNameOrderByIdAsc("Default Organization"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(service::bootstrapConfiguredOwner)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Default Organization does not exist");

        verify(organizationRepository, never()).save(any());
        verifyNoInteractions(memberRepository);
    }

    @Test
    void assignsOwnerMembershipUsingNormalizedEmail() {
        DefaultOrganizationBootstrapService service = serviceWithEmail("  Admin.User@Example.COM ");
        AppUser user = user(10L, "admin.user@example.com", true);
        Organization defaultOrg = defaultOrganization(1L);

        when(userRepository.findByEmail("admin.user@example.com")).thenReturn(Optional.of(user));
        when(organizationRepository.findFirstByNameOrderByIdAsc("Default Organization"))
                .thenReturn(Optional.of(defaultOrg));
        when(organizationRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(defaultOrg));
        when(memberRepository.findByOrganization_IdAndUser_Id(1L, 10L)).thenReturn(Optional.empty());
        when(memberRepository.saveAndFlush(any(OrganizationMember.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        BootstrapOutcome outcome = service.bootstrapConfiguredOwner();

        assertThat(outcome).isEqualTo(BootstrapOutcome.CREATED_OWNER);
        ArgumentCaptor<OrganizationMember> captor = ArgumentCaptor.forClass(OrganizationMember.class);
        verify(memberRepository).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getUser()).isSameAs(user);
        assertThat(captor.getValue().getOrganization()).isSameAs(defaultOrg);
        assertThat(captor.getValue().getRole()).isEqualTo(OrganizationRole.OWNER);
    }

    @Test
    void existingOwnerMembershipIsIdempotent() {
        DefaultOrganizationBootstrapService service = serviceWithEmail("owner@example.com");
        AppUser user = user(10L, "owner@example.com", true);
        Organization defaultOrg = defaultOrganization(1L);
        OrganizationMember existingOwner = new OrganizationMember(user, defaultOrg, OrganizationRole.OWNER, Instant.now());

        when(userRepository.findByEmail("owner@example.com")).thenReturn(Optional.of(user));
        when(organizationRepository.findFirstByNameOrderByIdAsc("Default Organization"))
                .thenReturn(Optional.of(defaultOrg));
        when(organizationRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(defaultOrg));
        when(memberRepository.findByOrganization_IdAndUser_Id(1L, 10L))
                .thenReturn(Optional.of(existingOwner));

        BootstrapOutcome outcome = service.bootstrapConfiguredOwner();

        assertThat(outcome).isEqualTo(BootstrapOutcome.ALREADY_OWNER);
        verify(memberRepository, never()).save(any());
        verify(memberRepository, never()).saveAndFlush(any());
    }

    @Test
    void existingNonOwnerMembershipRefusesToOverwriteRole() {
        DefaultOrganizationBootstrapService service = serviceWithEmail("member@example.com");
        AppUser user = user(10L, "member@example.com", true);
        Organization defaultOrg = defaultOrganization(1L);
        OrganizationMember existingAdmin = new OrganizationMember(user, defaultOrg, OrganizationRole.ADMIN, Instant.now());

        when(userRepository.findByEmail("member@example.com")).thenReturn(Optional.of(user));
        when(organizationRepository.findFirstByNameOrderByIdAsc("Default Organization"))
                .thenReturn(Optional.of(defaultOrg));
        when(organizationRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(defaultOrg));
        when(memberRepository.findByOrganization_IdAndUser_Id(1L, 10L))
                .thenReturn(Optional.of(existingAdmin));

        assertThatThrownBy(service::bootstrapConfiguredOwner)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ADMIN")
                .hasMessageContaining("refusing to overwrite existing non-OWNER membership");

        assertThat(existingAdmin.getRole()).isEqualTo(OrganizationRole.ADMIN);
        verify(memberRepository, never()).save(any());
        verify(memberRepository, never()).saveAndFlush(any());
    }

    @Test
    void duplicateInsertRaceFailsSafelyWithoutMaskingError() {
        DefaultOrganizationBootstrapService service = serviceWithEmail("owner@example.com");
        AppUser user = user(10L, "owner@example.com", true);
        Organization defaultOrg = defaultOrganization(1L);

        when(userRepository.findByEmail("owner@example.com")).thenReturn(Optional.of(user));
        when(organizationRepository.findFirstByNameOrderByIdAsc("Default Organization"))
                .thenReturn(Optional.of(defaultOrg));
        when(organizationRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(defaultOrg));
        when(memberRepository.findByOrganization_IdAndUser_Id(1L, 10L)).thenReturn(Optional.empty());
        when(memberRepository.saveAndFlush(any(OrganizationMember.class)))
                .thenThrow(new DataIntegrityViolationException("unique constraint violated"));

        assertThatThrownBy(service::bootstrapConfiguredOwner)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Concurrent membership conflict");
    }

    private DefaultOrganizationBootstrapService serviceWithEmail(String email) {
        return new DefaultOrganizationBootstrapService(
                userRepository,
                organizationRepository,
                memberRepository,
                email
        );
    }

    private AppUser user(Long id, String email, boolean enabled) {
        AppUser user = new AppUser(email, "$2a$10$hash", "User " + id, enabled, Instant.now());
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }

    private Organization defaultOrganization(Long id) {
        Organization org = new Organization("Default Organization", Instant.now());
        ReflectionTestUtils.setField(org, "id", id);
        return org;
    }
}
