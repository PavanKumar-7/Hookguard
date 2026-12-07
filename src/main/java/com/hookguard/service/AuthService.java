package com.hookguard.service;

import com.hookguard.dto.AuthUserResponse;
import com.hookguard.dto.RegisterRequest;
import com.hookguard.dto.UserOrganizationResponse;
import com.hookguard.entity.AppUser;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationMember;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.exception.DuplicateEmailException;
import com.hookguard.exception.InvalidAuthRequestException;
import com.hookguard.repository.AppUserJpaRepository;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import com.hookguard.security.CustomUserDetailsService;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

@Service
public class AuthService {

    public static final int MIN_PASSWORD_LENGTH = 8;
    public static final int MAX_BCRYPT_PASSWORD_BYTES = 72;
    public static final String DUPLICATE_EMAIL_MESSAGE = "An account with this email already exists";
    private static final String EMAIL_UNIQUE_CONSTRAINT_NAME = "uk_app_users_email";
    private static final String H2_EMAIL_UNIQUE_INDEX_PREFIX = "uk_app_users_email_index_";
    private static final Pattern CONSTRAINT_TOKEN_PATTERN = Pattern.compile("(?i)(?:^|[^a-z0-9_])uk_app_users_email(?:_index_[a-z0-9_]+)?(?:$|[^a-z0-9_])");
    private static final int MAX_ORG_NAME_LENGTH = 255;
    private static final String PERSONAL_ORG_SUFFIX = "'s Organization";

    private final AppUserJpaRepository userRepository;
    private final OrganizationJpaRepository organizationRepository;
    private final OrganizationMemberJpaRepository memberRepository;
    private final PasswordEncoder passwordEncoder;

    public AuthService(
            AppUserJpaRepository userRepository,
            OrganizationJpaRepository organizationRepository,
            OrganizationMemberJpaRepository memberRepository,
            PasswordEncoder passwordEncoder
    ) {
        this.userRepository = userRepository;
        this.organizationRepository = organizationRepository;
        this.memberRepository = memberRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public AuthUserResponse register(RegisterRequest request) {
        String normalizedEmail = CustomUserDetailsService.normalizeEmail(request.email());
        if (normalizedEmail.isEmpty()) {
            throw new InvalidAuthRequestException("Email must not be blank");
        }

        String normalizedName = request.name() == null ? "" : request.name().trim();
        if (normalizedName.isEmpty()) {
            throw new InvalidAuthRequestException("Name must not be blank");
        }

        validatePassword(request.password());

        if (userRepository.findByEmail(normalizedEmail).isPresent()) {
            throw new DuplicateEmailException(DUPLICATE_EMAIL_MESSAGE);
        }

        Instant now = Instant.now();
        String passwordHash = passwordEncoder.encode(request.password());
        AppUser savedUser;
        try {
            savedUser = userRepository.saveAndFlush(
                    new AppUser(normalizedEmail, passwordHash, normalizedName, true, now)
            );
        } catch (DataIntegrityViolationException ex) {
            if (isEmailUniqueConstraintViolation(ex)) {
                throw new DuplicateEmailException(DUPLICATE_EMAIL_MESSAGE, ex);
            }
            throw ex;
        }

        String organizationName = resolvePersonalOrganizationName(normalizedName, request.organizationName());
        Organization savedOrg = organizationRepository.save(new Organization(organizationName, now));
        memberRepository.save(new OrganizationMember(savedUser, savedOrg, OrganizationRole.OWNER, now));

        return new AuthUserResponse(
                savedUser.getId(),
                savedUser.getEmail(),
                savedUser.getName(),
                List.of(new UserOrganizationResponse(savedOrg.getId(), savedOrg.getName(), OrganizationRole.OWNER))
        );
    }

    @Transactional(readOnly = true)
    public AuthUserResponse getCurrentUserProfile(Long userId) {
        AppUser user = userRepository.findById(userId)
                .filter(AppUser::isEnabled)
                .orElseThrow(() -> new BadCredentialsException("Invalid email or password"));

        List<UserOrganizationResponse> organizations = memberRepository
                .findAllByUser_IdOrderByOrganization_IdAsc(user.getId())
                .stream()
                .map(member -> new UserOrganizationResponse(
                        member.getOrganization().getId(),
                        member.getOrganization().getName(),
                        member.getRole()
                ))
                .toList();

        return new AuthUserResponse(
                user.getId(),
                user.getEmail(),
                user.getName(),
                organizations
        );
    }

    private void validatePassword(String password) {
        if (password == null || password.isBlank()) {
            throw new InvalidAuthRequestException("Password must not be blank");
        }
        if (password.length() < MIN_PASSWORD_LENGTH) {
            throw new InvalidAuthRequestException("Password must be at least " + MIN_PASSWORD_LENGTH + " characters");
        }
        int utf8Bytes = password.getBytes(StandardCharsets.UTF_8).length;
        if (utf8Bytes > MAX_BCRYPT_PASSWORD_BYTES) {
            throw new InvalidAuthRequestException(
                    "Password must not exceed " + MAX_BCRYPT_PASSWORD_BYTES + " UTF-8 bytes"
            );
        }
    }

    private String resolvePersonalOrganizationName(String normalizedName, String requestedOrganizationName) {
        if (requestedOrganizationName != null && !requestedOrganizationName.isBlank()) {
            return requestedOrganizationName.trim();
        }
        int maxBaseLength = MAX_ORG_NAME_LENGTH - PERSONAL_ORG_SUFFIX.length();
        String baseName = normalizedName.length() > maxBaseLength
                ? normalizedName.substring(0, maxBaseLength)
                : normalizedName;
        return baseName + PERSONAL_ORG_SUFFIX;
    }

    private boolean isEmailUniqueConstraintViolation(DataIntegrityViolationException ex) {
        Throwable current = ex;
        int depth = 0;
        while (current != null && depth < 20) {
            if (current instanceof ConstraintViolationException hibernateCve) {
                boolean uniqueViolation = hibernateCve.getKind() == ConstraintViolationException.ConstraintKind.UNIQUE
                        || "23505".equals(hibernateCve.getSQLState());
                if (uniqueViolation && matchesEmailConstraintName(hibernateCve.getConstraintName())) {
                    return true;
                }
            }
            if (current instanceof SQLException sqlEx && "23505".equals(sqlEx.getSQLState())) {
                String message = sqlEx.getMessage();
                if (message != null && CONSTRAINT_TOKEN_PATTERN.matcher(message).find()) {
                    return true;
                }
            }
            Throwable next = current.getCause();
            if (next == current) {
                break;
            }
            current = next;
            depth++;
        }
        return false;
    }

    private boolean matchesEmailConstraintName(String constraintName) {
        if (constraintName == null || constraintName.isBlank()) {
            return false;
        }
        String normalized = constraintName.trim().toLowerCase(Locale.ROOT);
        int dotIndex = normalized.lastIndexOf('.');
        String simpleName = dotIndex >= 0 ? normalized.substring(dotIndex + 1) : normalized;
        simpleName = simpleName.replace("\"", "");
        return EMAIL_UNIQUE_CONSTRAINT_NAME.equals(simpleName)
                || simpleName.startsWith(H2_EMAIL_UNIQUE_INDEX_PREFIX);
    }
}
