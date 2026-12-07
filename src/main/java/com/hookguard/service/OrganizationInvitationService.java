package com.hookguard.service;

import com.hookguard.dto.AcceptOrganizationInvitationRequest;
import com.hookguard.dto.CreateOrganizationInvitationRequest;
import com.hookguard.dto.CreateOrganizationInvitationResponse;
import com.hookguard.dto.IncomingOrganizationInvitationResponse;
import com.hookguard.dto.OrganizationInvitationResponse;
import com.hookguard.dto.UserOrganizationResponse;
import com.hookguard.entity.AppUser;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationInvitation;
import com.hookguard.entity.OrganizationInvitationStatus;
import com.hookguard.entity.OrganizationMember;
import com.hookguard.exception.DuplicateOrganizationMemberException;
import com.hookguard.exception.InvalidOrganizationInvitationException;
import com.hookguard.exception.InvitationCreationDisabledException;
import com.hookguard.repository.AppUserJpaRepository;
import com.hookguard.repository.OrganizationInvitationJpaRepository;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import com.hookguard.security.CustomUserDetailsService;
import com.hookguard.security.OrganizationAuthorizationService;
import com.hookguard.security.OrganizationContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/**
 * Consent-based organization invitation workflow.
 * Stores only SHA-256 token hashes and never discloses whether arbitrary emails are registered.
 */
@Service
public class OrganizationInvitationService {

    public static final long DEFAULT_EXPIRATION_HOURS = 168L;
    private static final String TOKEN_PREFIX = "hginv_";
    private static final int TOKEN_BYTE_LENGTH = 32;
    private static final String INVALID_INVITATION_MESSAGE =
            "Invalid, expired, or already used organization invitation";
    private static final Logger log = LoggerFactory.getLogger(OrganizationInvitationService.class);

    private final SecureRandom secureRandom = new SecureRandom();
    private final HexFormat hexFormat = HexFormat.of();
    private final AppUserJpaRepository userRepository;
    private final OrganizationJpaRepository organizationRepository;
    private final OrganizationMemberJpaRepository memberRepository;
    private final OrganizationInvitationJpaRepository invitationRepository;
    private final OrganizationAuthorizationService authorizationService;
    private final long expirationHours;
    private final boolean creationEnabled;
    private final Clock clock;

    @Autowired
    public OrganizationInvitationService(
            AppUserJpaRepository userRepository,
            OrganizationJpaRepository organizationRepository,
            OrganizationMemberJpaRepository memberRepository,
            OrganizationInvitationJpaRepository invitationRepository,
            OrganizationAuthorizationService authorizationService,
            @Value("${hookguard.invitations.expiration-hours:" + DEFAULT_EXPIRATION_HOURS + "}")
            long expirationHours,
            @Value("${hookguard.invitations.creation-enabled:true}")
            boolean creationEnabled
    ) {
        this(
                userRepository,
                organizationRepository,
                memberRepository,
                invitationRepository,
                authorizationService,
                expirationHours,
                creationEnabled,
                Clock.systemUTC()
        );
    }

    public OrganizationInvitationService(
            AppUserJpaRepository userRepository,
            OrganizationJpaRepository organizationRepository,
            OrganizationMemberJpaRepository memberRepository,
            OrganizationInvitationJpaRepository invitationRepository,
            OrganizationAuthorizationService authorizationService,
            long expirationHours,
            Clock clock
    ) {
        this(
                userRepository,
                organizationRepository,
                memberRepository,
                invitationRepository,
                authorizationService,
                expirationHours,
                true,
                clock
        );
    }

    public OrganizationInvitationService(
            AppUserJpaRepository userRepository,
            OrganizationJpaRepository organizationRepository,
            OrganizationMemberJpaRepository memberRepository,
            OrganizationInvitationJpaRepository invitationRepository,
            OrganizationAuthorizationService authorizationService,
            long expirationHours,
            boolean creationEnabled,
            Clock clock
    ) {
        if (expirationHours <= 0) {
            throw new IllegalArgumentException("Invitation expiration hours must be positive");
        }
        this.userRepository = userRepository;
        this.organizationRepository = organizationRepository;
        this.memberRepository = memberRepository;
        this.invitationRepository = invitationRepository;
        this.authorizationService = authorizationService;
        this.expirationHours = expirationHours;
        this.creationEnabled = creationEnabled;
        this.clock = clock;
    }

    @Transactional
    public CreateOrganizationInvitationResponse createInvitation(
            OrganizationContext context,
            CreateOrganizationInvitationRequest request
    ) {
        authorizationService.requireInvitationCreate(context, request.role());
        if (!creationEnabled) {
            throw new InvitationCreationDisabledException(
                    "Organization invitation creation is currently disabled"
            );
        }

        String normalizedEmail = CustomUserDetailsService.normalizeEmail(request.email());
        AppUser inviter = loadEnabledUser(context.userId());

        Organization organization = organizationRepository.findByIdForUpdate(context.organizationId())
                .orElseThrow(() -> new AccessDeniedException("Access denied"));

        if (memberRepository.existsByOrganization_IdAndUser_Email(organization.getId(), normalizedEmail)) {
            throw new DuplicateOrganizationMemberException("User is already a member of this organization");
        }

        Instant now = Instant.now(clock);
        if (invitationRepository.existsByOrganization_IdAndInvitedEmailAndStatusAndExpiresAtAfter(
                organization.getId(),
                normalizedEmail,
                OrganizationInvitationStatus.PENDING,
                now
        )) {
            throw new DuplicateOrganizationMemberException("A pending invitation already exists for this email");
        }

        String rawToken = generateRawToken();
        String tokenHash = hashToken(rawToken);
        Instant expiresAt = now.plus(expirationHours, ChronoUnit.HOURS);

        OrganizationInvitation saved = invitationRepository.saveAndFlush(
                new OrganizationInvitation(
                        organization,
                        normalizedEmail,
                        request.role(),
                        tokenHash,
                        inviter,
                        expiresAt,
                        now
                )
        );

        log.info(
                "Created organization invitation id={} organizationId={} role={} invitedByUserId={}",
                saved.getId(),
                organization.getId(),
                saved.getRole(),
                inviter.getId()
        );

        return new CreateOrganizationInvitationResponse(
                saved.getId(),
                organization.getId(),
                organization.getName(),
                saved.getInvitedEmail(),
                saved.getRole(),
                saved.getStatus(),
                saved.getExpiresAt(),
                saved.getCreatedAt(),
                rawToken
        );
    }

    @Transactional(readOnly = true)
    public List<OrganizationInvitationResponse> listOrganizationInvitations(OrganizationContext context) {
        authorizationService.requireInvitationRead(context);
        return invitationRepository.findAllByOrganization_IdOrderByCreatedAtDescIdDesc(context.organizationId())
                .stream()
                .map(inv -> new OrganizationInvitationResponse(
                        inv.getId(),
                        inv.getOrganization().getId(),
                        inv.getOrganization().getName(),
                        inv.getInvitedEmail(),
                        inv.getRole(),
                        inv.getStatus(),
                        inv.getExpiresAt(),
                        inv.getCreatedAt()
                ))
                .toList();
    }

    @Transactional
    public void revokeInvitation(OrganizationContext context, Long invitationId) {
        authorizationService.requireInvitationRead(context);

        organizationRepository.findByIdForUpdate(context.organizationId())
                .orElseThrow(() -> new AccessDeniedException("Access denied"));

        OrganizationInvitation invitation = invitationRepository
                .findByIdAndOrganization_Id(invitationId, context.organizationId())
                .orElseThrow(() -> new InvalidOrganizationInvitationException(INVALID_INVITATION_MESSAGE));

        authorizationService.requireInvitationRevoke(context, invitation.getRole());

        if (invitation.getStatus() != OrganizationInvitationStatus.PENDING) {
            throw new InvalidOrganizationInvitationException(INVALID_INVITATION_MESSAGE);
        }

        invitation.setStatus(OrganizationInvitationStatus.REVOKED);
        invitationRepository.saveAndFlush(invitation);
        log.info(
                "Revoked organization invitation id={} organizationId={} byUserId={}",
                invitation.getId(),
                context.organizationId(),
                context.userId()
        );
    }

    @Transactional(readOnly = true)
    public List<IncomingOrganizationInvitationResponse> listIncomingInvitations(Long userId) {
        AppUser user = loadEnabledUser(userId);
        Instant now = Instant.now(clock);
        return invitationRepository
                .findAllByInvitedEmailAndStatusAndExpiresAtAfterOrderByCreatedAtDesc(
                        user.getEmail(),
                        OrganizationInvitationStatus.PENDING,
                        now
                )
                .stream()
                .map(inv -> new IncomingOrganizationInvitationResponse(
                        inv.getId(),
                        inv.getOrganization().getId(),
                        inv.getOrganization().getName(),
                        inv.getRole(),
                        inv.getInvitedByUser().getEmail(),
                        inv.getExpiresAt(),
                        inv.getCreatedAt()
                ))
                .toList();
    }

    @Transactional
    public void declineIncomingInvitation(Long userId, Long invitationId) {
        AppUser user = loadEnabledUser(userId);
        OrganizationInvitation invitation = invitationRepository
                .findByIdAndInvitedEmail(invitationId, user.getEmail())
                .orElseThrow(() -> new InvalidOrganizationInvitationException(INVALID_INVITATION_MESSAGE));

        if (invitation.getStatus() != OrganizationInvitationStatus.PENDING) {
            throw new InvalidOrganizationInvitationException(INVALID_INVITATION_MESSAGE);
        }

        invitation.setStatus(OrganizationInvitationStatus.DECLINED);
        invitationRepository.saveAndFlush(invitation);
    }

    @Transactional
    public UserOrganizationResponse acceptInvitation(Long userId, AcceptOrganizationInvitationRequest request) {
        AppUser user = loadEnabledUser(userId);
        String tokenHash = hashToken(request.token());

        OrganizationInvitation invitation = invitationRepository.findByTokenHashForUpdate(tokenHash)
                .orElseThrow(() -> new InvalidOrganizationInvitationException(INVALID_INVITATION_MESSAGE));

        Organization organization = organizationRepository.findByIdForUpdate(invitation.getOrganization().getId())
                .orElseThrow(() -> new InvalidOrganizationInvitationException(INVALID_INVITATION_MESSAGE));

        Instant now = Instant.now(clock);
        if (invitation.getStatus() != OrganizationInvitationStatus.PENDING
                || !invitation.getExpiresAt().isAfter(now)
                || !user.getEmail().equals(invitation.getInvitedEmail())) {
            throw new InvalidOrganizationInvitationException(INVALID_INVITATION_MESSAGE);
        }

        if (memberRepository.findByOrganization_IdAndUser_Id(organization.getId(), user.getId()).isPresent()) {
            throw new DuplicateOrganizationMemberException("User is already a member of this organization");
        }

        invitation.setStatus(OrganizationInvitationStatus.ACCEPTED);
        invitation.setAcceptedAt(now);
        invitation.setAcceptedByUser(user);
        invitationRepository.saveAndFlush(invitation);

        try {
            memberRepository.saveAndFlush(new OrganizationMember(user, organization, invitation.getRole(), now));
        } catch (DataIntegrityViolationException ex) {
            throw new DuplicateOrganizationMemberException("User is already a member of this organization", ex);
        }

        log.info(
                "Accepted organization invitation id={} organizationId={} userId={} role={}",
                invitation.getId(),
                organization.getId(),
                user.getId(),
                invitation.getRole()
        );

        return new UserOrganizationResponse(organization.getId(), organization.getName(), invitation.getRole());
    }

    private AppUser loadEnabledUser(Long userId) {
        return userRepository.findById(userId)
                .filter(AppUser::isEnabled)
                .orElseThrow(() -> new AccessDeniedException("Access denied"));
    }

    private String generateRawToken() {
        byte[] randomBytes = new byte[TOKEN_BYTE_LENGTH];
        secureRandom.nextBytes(randomBytes);
        return TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
    }

    String hashToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new InvalidOrganizationInvitationException(INVALID_INVITATION_MESSAGE);
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(rawToken.trim().getBytes(StandardCharsets.UTF_8));
            return hexFormat.formatHex(hashed);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }
}
