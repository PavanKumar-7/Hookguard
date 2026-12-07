package com.hookguard.service;

import com.hookguard.entity.AppUser;
import com.hookguard.entity.Organization;
import com.hookguard.entity.OrganizationMember;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.repository.AppUserJpaRepository;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import com.hookguard.security.CustomUserDetailsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

/**
 * Bootstraps OWNER membership for an explicitly configured account on the legacy
 * Default Organization without automatically claiming ownership on registration or login.
 */
@Service
public class DefaultOrganizationBootstrapService {

    public static final String DEFAULT_ORGANIZATION_NAME = "Default Organization";
    private static final Logger log = LoggerFactory.getLogger(DefaultOrganizationBootstrapService.class);

    public enum BootstrapOutcome {
        SKIPPED,
        CREATED_OWNER,
        ALREADY_OWNER
    }

    private final AppUserJpaRepository userRepository;
    private final OrganizationJpaRepository organizationRepository;
    private final OrganizationMemberJpaRepository memberRepository;
    private final String configuredOwnerEmail;

    public DefaultOrganizationBootstrapService(
            AppUserJpaRepository userRepository,
            OrganizationJpaRepository organizationRepository,
            OrganizationMemberJpaRepository memberRepository,
            @Value("${hookguard.bootstrap.default-org-owner-email:}") String configuredOwnerEmail
    ) {
        this.userRepository = userRepository;
        this.organizationRepository = organizationRepository;
        this.memberRepository = memberRepository;
        this.configuredOwnerEmail = configuredOwnerEmail;
    }

    @Transactional
    public BootstrapOutcome bootstrapConfiguredOwner() {
        return bootstrapOwner(configuredOwnerEmail);
    }

    /**
     * Explicit non-OWNER bootstrap policy: if the configured user already has a non-OWNER
     * membership (ADMIN or MEMBER) in Default Organization, refuse rather than silently
     * overwriting or elevating that existing role.
     */
    @Transactional
    public BootstrapOutcome bootstrapOwner(String rawOwnerEmail) {
        String normalizedEmail = CustomUserDetailsService.normalizeEmail(rawOwnerEmail);
        if (normalizedEmail.isEmpty()) {
            return BootstrapOutcome.SKIPPED;
        }

        AppUser user = userRepository.findByEmail(normalizedEmail)
                .orElseThrow(() -> new IllegalStateException(
                        "Configured Default Organization bootstrap user does not exist"
                ));

        if (!user.isEnabled()) {
            throw new IllegalStateException(
                    "Configured Default Organization bootstrap user is disabled"
            );
        }

        Organization defaultOrg = organizationRepository.findFirstByNameOrderByIdAsc(DEFAULT_ORGANIZATION_NAME)
                .orElseThrow(() -> new IllegalStateException(
                        "Default Organization does not exist"
                ));

        Organization lockedOrg = organizationRepository.findByIdForUpdate(defaultOrg.getId())
                .orElseThrow(() -> new IllegalStateException(
                        "Default Organization does not exist"
                ));

        Optional<OrganizationMember> existingMembership = memberRepository
                .findByOrganization_IdAndUser_Id(lockedOrg.getId(), user.getId());

        if (existingMembership.isPresent()) {
            OrganizationMember member = existingMembership.get();
            if (member.getRole() == OrganizationRole.OWNER) {
                log.info(
                        "Default Organization bootstrap skipped; userId={} is already OWNER of organizationId={}",
                        user.getId(),
                        lockedOrg.getId()
                );
                return BootstrapOutcome.ALREADY_OWNER;
            }
            throw new IllegalStateException(
                    "Configured bootstrap user already belongs to Default Organization with role "
                            + member.getRole()
                            + "; refusing to overwrite existing non-OWNER membership"
            );
        }

        try {
            memberRepository.saveAndFlush(
                    new OrganizationMember(user, lockedOrg, OrganizationRole.OWNER, Instant.now())
            );
        } catch (DataIntegrityViolationException ex) {
            throw new IllegalStateException(
                    "Concurrent membership conflict while bootstrapping Default Organization owner",
                    ex
            );
        }

        log.info(
                "Bootstrapped OWNER membership on Default Organization for userId={} in organizationId={}",
                user.getId(),
                lockedOrg.getId()
        );
        return BootstrapOutcome.CREATED_OWNER;
    }
}
