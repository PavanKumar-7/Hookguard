package com.hookguard.security;

import com.hookguard.entity.AppUser;
import com.hookguard.repository.AppUserJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CustomUserDetailsServiceTest {

    @Mock
    private AppUserJpaRepository userRepository;

    private CustomUserDetailsService userDetailsService;

    @BeforeEach
    void setUp() {
        userDetailsService = new CustomUserDetailsService(userRepository);
    }

    @Test
    void loadsPrincipalByTrimmedAndLowercasedEmail() {
        AppUser user = new AppUser(
                "alice@example.com",
                "$2a$10$hashedpasswordvalue",
                "Alice",
                true,
                Instant.now()
        );
        ReflectionTestUtils.setField(user, "id", 42L);
        when(userRepository.findByEmail("alice@example.com")).thenReturn(Optional.of(user));

        UserDetails details = userDetailsService.loadUserByUsername("  ALICE@Example.COM ");

        assertThat(details).isInstanceOf(HookGuardUserPrincipal.class);
        HookGuardUserPrincipal principal = (HookGuardUserPrincipal) details;
        assertThat(principal.getId()).isEqualTo(42L);
        assertThat(principal.getUsername()).isEqualTo("alice@example.com");
        assertThat(principal.getName()).isEqualTo("Alice");
        assertThat(principal.getPassword()).isEqualTo("$2a$10$hashedpasswordvalue");
        assertThat(principal.isEnabled()).isTrue();
        assertThat(principal.getAuthorities()).extracting("authority").containsExactly("ROLE_USER");
        verify(userRepository).findByEmail("alice@example.com");
    }

    @Test
    void preservesDisabledFlagForSpringSecurityToRejectAtAuth() {
        AppUser disabledUser = new AppUser(
                "disabled@example.com",
                "$2a$10$hashedpasswordvalue",
                "Disabled User",
                false,
                Instant.now()
        );
        ReflectionTestUtils.setField(disabledUser, "id", 9L);
        when(userRepository.findByEmail("disabled@example.com")).thenReturn(Optional.of(disabledUser));

        UserDetails details = userDetailsService.loadUserByUsername("disabled@example.com");

        assertThat(details.isEnabled()).isFalse();
    }

    @Test
    void throwsUsernameNotFoundWhenUserMissing() {
        when(userRepository.findByEmail("missing@example.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> userDetailsService.loadUserByUsername("missing@example.com"))
                .isInstanceOf(UsernameNotFoundException.class);
    }

    @Test
    void throwsUsernameNotFoundWhenEmailBlankOrNullWithoutQueryingDb() {
        assertThatThrownBy(() -> userDetailsService.loadUserByUsername("   "))
                .isInstanceOf(UsernameNotFoundException.class);
        assertThatThrownBy(() -> userDetailsService.loadUserByUsername(null))
                .isInstanceOf(UsernameNotFoundException.class);

        verifyNoInteractions(userRepository);
    }
}
