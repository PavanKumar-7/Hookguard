package com.hookguard.security;

import com.hookguard.entity.AppUser;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationMember;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.exception.InvalidOrganizationContextException;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrganizationContextResolverTest {

    @Mock
    private OrganizationMemberJpaRepository memberRepository;

    private OrganizationContextResolver resolver;

    @BeforeEach
    void setUp() {
        resolver = new OrganizationContextResolver(memberRepository);
        authenticateUser(10L, "alice@example.com", true);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void rejectsMissingAndMalformedOrganizationIdHeaders() {
        MockHttpServletRequest missingHeaderRequest = new MockHttpServletRequest();
        assertThatThrownBy(() -> resolver.resolve(missingHeaderRequest))
                .isInstanceOf(InvalidOrganizationContextException.class);

        String[] invalidValues = {
                "",
                "   ",
                "abc",
                "1.5",
                "0",
                "-1",
                "+1",
                "9223372036854775808"
        };
        for (String invalidValue : invalidValues) {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.addHeader("X-Organization-Id", invalidValue);
            assertThatThrownBy(() -> resolver.resolve(request))
                    .isInstanceOf(InvalidOrganizationContextException.class);
        }

        MockHttpServletRequest duplicateHeaderRequest = new MockHttpServletRequest();
        duplicateHeaderRequest.addHeader("X-Organization-Id", "1");
        duplicateHeaderRequest.addHeader("X-Organization-Id", "2");
        assertThatThrownBy(() -> resolver.resolve(duplicateHeaderRequest))
                .isInstanceOf(InvalidOrganizationContextException.class);

        verifyNoInteractions(memberRepository);
    }

    @Test
    void rejectsUnauthenticatedOrNonHookGuardPrincipal() {
        SecurityContextHolder.clearContext();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Organization-Id", "10");

        assertThatThrownBy(() -> resolver.resolve(request))
                .isInstanceOf(InsufficientAuthenticationException.class);

        var genericUser = new User("other", "pw", List.of());
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(genericUser, null, genericUser.getAuthorities())
        );
        assertThatThrownBy(() -> resolver.resolve(request))
                .isInstanceOf(InsufficientAuthenticationException.class);

        verifyNoInteractions(memberRepository);
    }

    @Test
    void rejectsNonexistentOrganizationAndExistingOrganizationWithoutMembershipWithSameAccessDenied() {
        when(memberRepository.findByOrganization_IdAndUser_Id(999L, 10L)).thenReturn(Optional.empty());
        when(memberRepository.findByOrganization_IdAndUser_Id(55L, 10L)).thenReturn(Optional.empty());

        MockHttpServletRequest nonexistentRequest = new MockHttpServletRequest();
        nonexistentRequest.addHeader("X-Organization-Id", "999");

        MockHttpServletRequest nonMemberRequest = new MockHttpServletRequest();
        nonMemberRequest.addHeader("X-Organization-Id", "55");

        assertThatThrownBy(() -> resolver.resolve(nonexistentRequest))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("Access denied");
        assertThatThrownBy(() -> resolver.resolve(nonMemberRequest))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("Access denied");
    }

    @Test
    void resolvesOwnerAdminAndMemberRolesFromDatabaseAndIgnoresSpoofedHeaders() {
        for (OrganizationRole expectedRole : OrganizationRole.values()) {
            OrganizationMember member = membership(10L, 25L, expectedRole, true);
            when(memberRepository.findByOrganization_IdAndUser_Id(25L, 10L)).thenReturn(Optional.of(member));

            MockHttpServletRequest request = new MockHttpServletRequest();
            request.addHeader("X-Organization-Id", " 25 ");
            request.addHeader("X-User-Id", "9999");
            request.addHeader("X-Organization-Role", "OWNER");
            request.addHeader("X-Role", "OWNER");

            OrganizationContext context = resolver.resolve(request);

            assertThat(context.userId()).isEqualTo(10L);
            assertThat(context.organizationId()).isEqualTo(25L);
            assertThat(context.role()).isEqualTo(expectedRole);
            verify(memberRepository, org.mockito.Mockito.atLeastOnce()).findByOrganization_IdAndUser_Id(25L, 10L);
        }
    }

    @Test
    void deniesRemovedMembershipOnNextRequestWithoutCaching() {
        OrganizationMember activeMember = membership(10L, 30L, OrganizationRole.ADMIN, true);
        when(memberRepository.findByOrganization_IdAndUser_Id(30L, 10L))
                .thenReturn(Optional.of(activeMember))
                .thenReturn(Optional.empty());

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Organization-Id", "30");

        OrganizationContext first = resolver.resolve(request);
        assertThat(first.role()).isEqualTo(OrganizationRole.ADMIN);

        assertThatThrownBy(() -> resolver.resolve(request))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("Access denied");
    }

    @Test
    void deniesDisabledUserEvenWhenPrincipalWasEnabledAtLoginTime() {
        OrganizationMember disabledUserMembership = membership(10L, 40L, OrganizationRole.OWNER, false);
        when(memberRepository.findByOrganization_IdAndUser_Id(40L, 10L))
                .thenReturn(Optional.of(disabledUserMembership));

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Organization-Id", "40");

        assertThatThrownBy(() -> resolver.resolve(request))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("Access denied");
    }

    private void authenticateUser(Long id, String email, boolean enabled) {
        AppUser appUser = new AppUser(email, "hash", "Alice", enabled, Instant.now());
        ReflectionTestUtils.setField(appUser, "id", id);
        HookGuardUserPrincipal principal = new HookGuardUserPrincipal(appUser);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities())
        );
    }

    private OrganizationMember membership(Long userId, Long orgId, OrganizationRole role, boolean userEnabled) {
        AppUser user = new AppUser("alice@example.com", "hash", "Alice", userEnabled, Instant.now());
        ReflectionTestUtils.setField(user, "id", userId);
        Organization org = new Organization("Test Org", Instant.now());
        ReflectionTestUtils.setField(org, "id", orgId);
        return new OrganizationMember(user, org, role, Instant.now());
    }
}
