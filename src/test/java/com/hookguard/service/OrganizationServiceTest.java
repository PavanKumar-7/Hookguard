package com.hookguard.service;

import com.hookguard.dto.AddOrganizationMemberRequest;
import com.hookguard.dto.CreateOrganizationRequest;
import com.hookguard.dto.OrganizationMemberResponse;
import com.hookguard.dto.UpdateOrganizationMemberRoleRequest;
import com.hookguard.dto.UserOrganizationResponse;
import com.hookguard.entity.AppUser;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationMember;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.exception.DuplicateOrganizationMemberException;
import com.hookguard.exception.LastOrganizationOwnerException;
import com.hookguard.exception.OrganizationNotEmptyException;
import com.hookguard.exception.UserNotFoundException;
import com.hookguard.repository.AppUserJpaRepository;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
import com.hookguard.security.OrganizationAuthorizationService;
import com.hookguard.security.OrganizationContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrganizationServiceTest {

    @Mock
    private AppUserJpaRepository userRepository;

    @Mock
    private OrganizationJpaRepository organizationRepository;

    @Mock
    private OrganizationMemberJpaRepository memberRepository;

    @Mock
    private WebhookEndpointJpaRepository endpointRepository;

    @Mock
    private WebhookEventJpaRepository eventRepository;

    private OrganizationService organizationService;

    @BeforeEach
    void setUp() {
        organizationService = new OrganizationService(
                userRepository,
                organizationRepository,
                memberRepository,
                endpointRepository,
                eventRepository,
                new OrganizationAuthorizationService()
        );
    }

    @Test
    void createOrganizationCreatesOwnerMembershipForEnabledUser() {
        AppUser owner = user(1L, "owner@example.com", true);
        when(userRepository.findById(1L)).thenReturn(Optional.of(owner));
        when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> {
            Organization org = inv.getArgument(0);
            ReflectionTestUtils.setField(org, "id", 50L);
            return org;
        });

        UserOrganizationResponse created = organizationService.createOrganization(
                1L, new CreateOrganizationRequest("  Acme Corp  ")
        );

        assertThat(created).isEqualTo(new UserOrganizationResponse(50L, "Acme Corp", OrganizationRole.OWNER));
        verify(memberRepository).save(any(OrganizationMember.class));
    }

    @Test
    void enforcesRbacRulesForAddingUpdatingAndRemovingMembers() {
        OrganizationContext memberContext = new OrganizationContext(3L, 10L, OrganizationRole.MEMBER);
        OrganizationContext adminContext = new OrganizationContext(2L, 10L, OrganizationRole.ADMIN);

        assertThatThrownBy(() -> organizationService.addMember(
                memberContext, new AddOrganizationMemberRequest("bob@example.com", OrganizationRole.MEMBER)
        )).isInstanceOf(AccessDeniedException.class);

        assertThatThrownBy(() -> organizationService.addMember(
                adminContext, new AddOrganizationMemberRequest("bob@example.com", OrganizationRole.OWNER)
        )).isInstanceOf(AccessDeniedException.class);

        Organization org = organization(10L, "Acme");
        AppUser ownerUser = user(1L, "owner@example.com", true);
        OrganizationMember ownerMember = new OrganizationMember(ownerUser, org, OrganizationRole.OWNER, Instant.now());
        ReflectionTestUtils.setField(ownerMember, "id", 100L);

        when(organizationRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(org));
        when(memberRepository.findByIdAndOrganization_Id(100L, 10L)).thenReturn(Optional.of(ownerMember));

        assertThatThrownBy(() -> organizationService.updateMemberRole(
                adminContext, 100L, new UpdateOrganizationMemberRoleRequest(OrganizationRole.MEMBER)
        )).isInstanceOf(AccessDeniedException.class);

        assertThatThrownBy(() -> organizationService.removeMember(adminContext, 100L))
                .isInstanceOf(AccessDeniedException.class);

        verifyNoInteractions(endpointRepository, eventRepository);
    }

    @Test
    void preventsDuplicateMemberAndMissingOrDisabledUserWhenAddingMember() {
        OrganizationContext ownerContext = new OrganizationContext(1L, 10L, OrganizationRole.OWNER);

        when(userRepository.findByEmail("missing@example.com")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> organizationService.addMember(
                ownerContext, new AddOrganizationMemberRequest("missing@example.com", OrganizationRole.MEMBER)
        )).isInstanceOf(UserNotFoundException.class);

        AppUser disabled = user(5L, "disabled@example.com", false);
        when(userRepository.findByEmail("disabled@example.com")).thenReturn(Optional.of(disabled));
        assertThatThrownBy(() -> organizationService.addMember(
                ownerContext, new AddOrganizationMemberRequest("disabled@example.com", OrganizationRole.MEMBER)
        )).isInstanceOf(UserNotFoundException.class);

        AppUser activeBob = user(6L, "bob@example.com", true);
        Organization org = organization(10L, "Acme");
        when(userRepository.findByEmail("bob@example.com")).thenReturn(Optional.of(activeBob));
        when(organizationRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(org));
        when(memberRepository.findByOrganization_IdAndUser_Id(10L, 6L))
                .thenReturn(Optional.of(new OrganizationMember(activeBob, org, OrganizationRole.MEMBER, Instant.now())));

        assertThatThrownBy(() -> organizationService.addMember(
                ownerContext, new AddOrganizationMemberRequest("BOB@Example.com", OrganizationRole.ADMIN)
        )).isInstanceOf(DuplicateOrganizationMemberException.class);
    }

    @Test
    void protectsLastOwnerOnDemotionAndRemoval() {
        OrganizationContext ownerContext = new OrganizationContext(1L, 10L, OrganizationRole.OWNER);
        Organization org = organization(10L, "Acme");
        AppUser ownerUser = user(1L, "owner@example.com", true);
        OrganizationMember soleOwner = new OrganizationMember(ownerUser, org, OrganizationRole.OWNER, Instant.now());
        ReflectionTestUtils.setField(soleOwner, "id", 100L);

        when(organizationRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(org));
        when(memberRepository.findByIdAndOrganization_Id(100L, 10L)).thenReturn(Optional.of(soleOwner));
        when(memberRepository.countByOrganization_IdAndRole(10L, OrganizationRole.OWNER)).thenReturn(1L);

        assertThatThrownBy(() -> organizationService.updateMemberRole(
                ownerContext, 100L, new UpdateOrganizationMemberRoleRequest(OrganizationRole.ADMIN)
        )).isInstanceOf(LastOrganizationOwnerException.class);

        assertThatThrownBy(() -> organizationService.removeMember(ownerContext, 100L))
                .isInstanceOf(LastOrganizationOwnerException.class);
    }

    @Test
    void enforcesOwnerOnlyAndSafeDeletionChecksWhenDeletingOrganization() {
        OrganizationContext adminContext = new OrganizationContext(2L, 10L, OrganizationRole.ADMIN);
        OrganizationContext ownerContext = new OrganizationContext(1L, 10L, OrganizationRole.OWNER);

        assertThatThrownBy(() -> organizationService.deleteOrganization(adminContext, 10L))
                .isInstanceOf(AccessDeniedException.class);

        assertThatThrownBy(() -> organizationService.deleteOrganization(ownerContext, 999L))
                .isInstanceOf(AccessDeniedException.class);

        Organization defaultOrg = organization(10L, "Default Organization");
        when(organizationRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(defaultOrg));
        assertThatThrownBy(() -> organizationService.deleteOrganization(ownerContext, 10L))
                .isInstanceOf(OrganizationNotEmptyException.class);

        Organization nonEmptyOrg = organization(10L, "Acme");
        when(organizationRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(nonEmptyOrg));
        when(endpointRepository.existsByOrganization_Id(10L)).thenReturn(true);
        assertThatThrownBy(() -> organizationService.deleteOrganization(ownerContext, 10L))
                .isInstanceOf(OrganizationNotEmptyException.class);

        when(endpointRepository.existsByOrganization_Id(10L)).thenReturn(false);
        when(eventRepository.existsByEndpoint_Organization_Id(10L)).thenReturn(false);
        organizationService.deleteOrganization(ownerContext, 10L);

        verify(memberRepository).deleteAllByOrganization_Id(10L);
        verify(organizationRepository).delete(nonEmptyOrg);
    }

    @Test
    void listsMembersWithoutExposingPasswordHash() {
        OrganizationContext memberContext = new OrganizationContext(3L, 10L, OrganizationRole.MEMBER);
        Organization org = organization(10L, "Acme");
        AppUser user = user(3L, "member@example.com", true);
        OrganizationMember member = new OrganizationMember(user, org, OrganizationRole.MEMBER, Instant.parse("2026-12-07T10:00:00Z"));
        ReflectionTestUtils.setField(member, "id", 77L);

        when(memberRepository.findAllByOrganization_IdOrderByIdAsc(10L)).thenReturn(List.of(member));

        List<OrganizationMemberResponse> responses = organizationService.listMembers(memberContext);
        assertThat(responses).containsExactly(new OrganizationMemberResponse(
                77L, 3L, "member@example.com", "User", OrganizationRole.MEMBER, Instant.parse("2026-12-07T10:00:00Z")
        ));
    }

    private AppUser user(Long id, String email, boolean enabled) {
        AppUser user = new AppUser(email, "$2a$10$secretHash", "User", enabled, Instant.now());
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }

    private Organization organization(Long id, String name) {
        Organization org = new Organization(name, Instant.now());
        ReflectionTestUtils.setField(org, "id", id);
        return org;
    }
}
