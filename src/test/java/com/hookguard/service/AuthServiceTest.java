package com.hookguard.service;

import com.hookguard.dto.AuthUserResponse;
import com.hookguard.dto.RegisterRequest;
import com.hookguard.entity.AppUser;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationMember;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.exception.DuplicateEmailException;
import com.hookguard.exception.InvalidAuthRequestException;
import com.hookguard.repository.AppUserJpaRepository;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.SQLException;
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
class AuthServiceTest {

    @Mock
    private AppUserJpaRepository userRepository;

    @Mock
    private OrganizationJpaRepository organizationRepository;

    @Mock
    private OrganizationMemberJpaRepository memberRepository;

    private PasswordEncoder passwordEncoder;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        passwordEncoder = new BCryptPasswordEncoder();
        authService = new AuthService(userRepository, organizationRepository, memberRepository, passwordEncoder);
    }

    @Test
    void registersUserWithNormalizedEmailBcryptHashAndPersonalOwnerOrganization() {
        when(userRepository.findByEmail("alice@example.com")).thenReturn(Optional.empty());
        when(userRepository.saveAndFlush(any(AppUser.class))).thenAnswer(invocation -> {
            AppUser user = invocation.getArgument(0);
            ReflectionTestUtils.setField(user, "id", 10L);
            return user;
        });
        when(organizationRepository.save(any(Organization.class))).thenAnswer(invocation -> {
            Organization org = invocation.getArgument(0);
            ReflectionTestUtils.setField(org, "id", 200L);
            return org;
        });
        when(memberRepository.save(any(OrganizationMember.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AuthUserResponse response = authService.register(new RegisterRequest(
                "  ALICE@Example.COM ",
                "CorrectHorseBatteryStaple!",
                "  Alice Smith  ",
                null
        ));

        ArgumentCaptor<AppUser> userCaptor = ArgumentCaptor.forClass(AppUser.class);
        verify(userRepository).saveAndFlush(userCaptor.capture());
        AppUser savedUser = userCaptor.getValue();
        assertThat(savedUser.getEmail()).isEqualTo("alice@example.com");
        assertThat(savedUser.getName()).isEqualTo("Alice Smith");
        assertThat(savedUser.isEnabled()).isTrue();
        assertThat(savedUser.getPasswordHash()).isNotEqualTo("CorrectHorseBatteryStaple!");
        assertThat(passwordEncoder.matches("CorrectHorseBatteryStaple!", savedUser.getPasswordHash())).isTrue();

        ArgumentCaptor<Organization> orgCaptor = ArgumentCaptor.forClass(Organization.class);
        verify(organizationRepository).save(orgCaptor.capture());
        assertThat(orgCaptor.getValue().getName()).isEqualTo("Alice Smith's Organization");

        ArgumentCaptor<OrganizationMember> memberCaptor = ArgumentCaptor.forClass(OrganizationMember.class);
        verify(memberRepository).save(memberCaptor.capture());
        assertThat(memberCaptor.getValue().getRole()).isEqualTo(OrganizationRole.OWNER);
        assertThat(memberCaptor.getValue().getOrganization().getId()).isEqualTo(200L);
        assertThat(memberCaptor.getValue().getUser().getId()).isEqualTo(10L);

        assertThat(response.id()).isEqualTo(10L);
        assertThat(response.email()).isEqualTo("alice@example.com");
        assertThat(response.name()).isEqualTo("Alice Smith");
        assertThat(response.organizations())
                .hasSize(1)
                .first()
                .satisfies(org -> {
                    assertThat(org.id()).isEqualTo(200L);
                    assertThat(org.name()).isEqualTo("Alice Smith's Organization");
                    assertThat(org.role()).isEqualTo(OrganizationRole.OWNER);
                });
    }

    @Test
    void usesProvidedOrganizationNameWhenSpecified() {
        when(userRepository.findByEmail("bob@example.com")).thenReturn(Optional.empty());
        when(userRepository.saveAndFlush(any(AppUser.class))).thenAnswer(invocation -> {
            AppUser user = invocation.getArgument(0);
            ReflectionTestUtils.setField(user, "id", 11L);
            return user;
        });
        when(organizationRepository.save(any(Organization.class))).thenAnswer(invocation -> {
            Organization org = invocation.getArgument(0);
            ReflectionTestUtils.setField(org, "id", 201L);
            return org;
        });
        when(memberRepository.save(any(OrganizationMember.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AuthUserResponse response = authService.register(new RegisterRequest(
                "bob@example.com",
                "StrongPass123",
                "Bob",
                "  Acme Payments  "
        ));

        assertThat(response.organizations()).singleElement().satisfies(org ->
                assertThat(org.name()).isEqualTo("Acme Payments")
        );
    }

    @Test
    void rejectsDuplicateNormalizedEmail() {
        AppUser existing = new AppUser("alice@example.com", "hash", "Alice", true, Instant.now());
        when(userRepository.findByEmail("alice@example.com")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> authService.register(new RegisterRequest(
                "ALICE@example.com",
                "StrongPass123",
                "Alice",
                null
        )))
                .isInstanceOf(DuplicateEmailException.class)
                .hasMessage("An account with this email already exists");

        verifyNoInteractions(organizationRepository, memberRepository);
    }

    @Test
    void rejectsPasswordsExceeding72Utf8BytesIncludingMultiByteCharacters() {
        String seventyThreeAsciiBytes = "a".repeat(73);
        String seventyThreeUtf8BytesWithMultiByteChar = "a".repeat(71) + "\u00e9";

        assertThatThrownBy(() -> authService.register(new RegisterRequest(
                "user1@example.com",
                seventyThreeAsciiBytes,
                "User One",
                null
        )))
                .isInstanceOf(InvalidAuthRequestException.class)
                .hasMessage("Password must not exceed 72 UTF-8 bytes");

        assertThatThrownBy(() -> authService.register(new RegisterRequest(
                "user2@example.com",
                seventyThreeUtf8BytesWithMultiByteChar,
                "User Two",
                null
        )))
                .isInstanceOf(InvalidAuthRequestException.class)
                .hasMessage("Password must not exceed 72 UTF-8 bytes");

        verifyNoInteractions(userRepository, organizationRepository, memberRepository);
    }

    @Test
    void acceptsPasswordOfExact72Utf8Bytes() {
        String exactly72Bytes = "a".repeat(70) + "\u00e9";
        when(userRepository.findByEmail("exact72@example.com")).thenReturn(Optional.empty());
        when(userRepository.saveAndFlush(any(AppUser.class))).thenAnswer(invocation -> {
            AppUser user = invocation.getArgument(0);
            ReflectionTestUtils.setField(user, "id", 15L);
            return user;
        });
        when(organizationRepository.save(any(Organization.class))).thenAnswer(invocation -> {
            Organization org = invocation.getArgument(0);
            ReflectionTestUtils.setField(org, "id", 215L);
            return org;
        });
        when(memberRepository.save(any(OrganizationMember.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AuthUserResponse response = authService.register(new RegisterRequest(
                "exact72@example.com",
                exactly72Bytes,
                "Exact User",
                null
        ));

        assertThat(response.id()).isEqualTo(15L);
    }

    @Test
    void rejectsShortOrBlankPassword() {
        assertThatThrownBy(() -> authService.register(new RegisterRequest(
                "short@example.com",
                "short12",
                "Short",
                null
        )))
                .isInstanceOf(InvalidAuthRequestException.class)
                .hasMessage("Password must be at least 8 characters");

        assertThatThrownBy(() -> authService.register(new RegisterRequest(
                "blank@example.com",
                "        ",
                "Blank",
                null
        )))
                .isInstanceOf(InvalidAuthRequestException.class)
                .hasMessage("Password must not be blank");
    }

    @Test
    void loadsCurrentUserProfileWithMembershipsAndRejectsDisabledUser() {
        AppUser enabledUser = new AppUser("carol@example.com", "hash", "Carol", true, Instant.now());
        ReflectionTestUtils.setField(enabledUser, "id", 5L);
        Organization org = new Organization("Carol Org", Instant.now());
        ReflectionTestUtils.setField(org, "id", 50L);
        OrganizationMember member = new OrganizationMember(enabledUser, org, OrganizationRole.ADMIN, Instant.now());

        when(userRepository.findById(5L)).thenReturn(Optional.of(enabledUser));
        when(memberRepository.findAllByUser_IdOrderByOrganization_IdAsc(5L)).thenReturn(List.of(member));

        AuthUserResponse profile = authService.getCurrentUserProfile(5L);
        assertThat(profile.id()).isEqualTo(5L);
        assertThat(profile.email()).isEqualTo("carol@example.com");
        assertThat(profile.organizations()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(50L);
            assertThat(item.name()).isEqualTo("Carol Org");
            assertThat(item.role()).isEqualTo(OrganizationRole.ADMIN);
        });

        AppUser disabledUser = new AppUser("disabled@example.com", "hash", "Disabled", false, Instant.now());
        ReflectionTestUtils.setField(disabledUser, "id", 6L);
        when(userRepository.findById(6L)).thenReturn(Optional.of(disabledUser));

        assertThatThrownBy(() -> authService.getCurrentUserProfile(6L))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void mapsConcurrentEmailUniqueConstraintToDuplicateEmailExceptionForPostgresAndH2() {
        when(userRepository.findByEmail("race@example.com")).thenReturn(Optional.empty());

        DataIntegrityViolationException postgresDup = new DataIntegrityViolationException(
                "could not execute statement",
                new ConstraintViolationException(
                        "duplicate key value violates unique constraint \"uk_app_users_email\"",
                        new SQLException("duplicate key value violates unique constraint", "23505"),
                        "uk_app_users_email"
                )
        );
        when(userRepository.saveAndFlush(any(AppUser.class))).thenThrow(postgresDup);

        assertThatThrownBy(() -> authService.register(new RegisterRequest(
                "race@example.com",
                "StrongPass123",
                "Race User",
                null
        )))
                .isInstanceOf(DuplicateEmailException.class)
                .hasMessage("An account with this email already exists");

        DataIntegrityViolationException h2Dup = new DataIntegrityViolationException(
                "could not execute statement",
                new ConstraintViolationException(
                        "Unique index or primary key violation",
                        new SQLException("Unique index or primary key violation", "23505"),
                        "PUBLIC.UK_APP_USERS_EMAIL_INDEX_1"
                )
        );
        when(userRepository.saveAndFlush(any(AppUser.class))).thenThrow(h2Dup);

        assertThatThrownBy(() -> authService.register(new RegisterRequest(
                "race@example.com",
                "StrongPass123",
                "Race User",
                null
        )))
                .isInstanceOf(DuplicateEmailException.class)
                .hasMessage("An account with this email already exists");

        verifyNoInteractions(organizationRepository, memberRepository);
    }

    @Test
    void doesNotMapUnrelatedDataIntegrityViolationsToDuplicateEmailException() {
        when(userRepository.findByEmail("err@example.com")).thenReturn(Optional.empty());

        DataIntegrityViolationException otherUniqueConstraint = new DataIntegrityViolationException(
                "could not execute statement",
                new ConstraintViolationException(
                        "other unique constraint",
                        new SQLException("duplicate key", "23505"),
                        "uk_other_table_col"
                )
        );
        DataIntegrityViolationException fkViolation = new DataIntegrityViolationException(
                "could not execute statement",
                new ConstraintViolationException(
                        "fk violation mentioning uk_app_users_email",
                        new SQLException("foreign key violation", "23503"),
                        "uk_app_users_email"
                )
        );
        DataIntegrityViolationException notNullViolation = new DataIntegrityViolationException(
                "could not execute statement",
                new SQLException("NULL not allowed for column", "23502")
        );

        when(userRepository.saveAndFlush(any(AppUser.class)))
                .thenThrow(otherUniqueConstraint)
                .thenThrow(fkViolation)
                .thenThrow(notNullViolation);

        assertThatThrownBy(() -> authService.register(new RegisterRequest("err@example.com", "StrongPass123", "Err", null)))
                .isSameAs(otherUniqueConstraint);
        assertThatThrownBy(() -> authService.register(new RegisterRequest("err@example.com", "StrongPass123", "Err", null)))
                .isSameAs(fkViolation);
        assertThatThrownBy(() -> authService.register(new RegisterRequest("err@example.com", "StrongPass123", "Err", null)))
                .isSameAs(notNullViolation);

        verifyNoInteractions(organizationRepository, memberRepository);
    }
}
