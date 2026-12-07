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
import com.hookguard.exception.OrganizationMemberNotFoundException;
import com.hookguard.exception.OrganizationNotEmptyException;
import com.hookguard.exception.UserNotFoundException;
import com.hookguard.repository.AppUserJpaRepository;
import com.hookguard.repository.OrganizationJpaRepository;
import com.hookguard.repository.OrganizationMemberJpaRepository;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import com.hookguard.repository.WebhookEventJpaRepository;
import com.hookguard.security.CustomUserDetailsService;
import com.hookguard.security.OrganizationAuthorizationService;
import com.hookguard.security.OrganizationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Service
public class OrganizationService {

    private static final String DEFAULT_ORGANIZATION_NAME = "Default Organization";

    private final AppUserJpaRepository userRepository;
    private final OrganizationJpaRepository organizationRepository;
    private final OrganizationMemberJpaRepository memberRepository;
    private final WebhookEndpointJpaRepository endpointRepository;
    private final WebhookEventJpaRepository eventRepository;
    private final OrganizationAuthorizationService authorizationService;

    public OrganizationService(
            AppUserJpaRepository userRepository,
            OrganizationJpaRepository organizationRepository,
            OrganizationMemberJpaRepository memberRepository,
            WebhookEndpointJpaRepository endpointRepository,
            WebhookEventJpaRepository eventRepository,
            OrganizationAuthorizationService authorizationService
    ) {
        this.userRepository = userRepository;
        this.organizationRepository = organizationRepository;
        this.memberRepository = memberRepository;
        this.endpointRepository = endpointRepository;
        this.eventRepository = eventRepository;
        this.authorizationService = authorizationService;
    }

    @Transactional(readOnly = true)
    public List<UserOrganizationResponse> listUserOrganizations(Long userId) {
        loadEnabledUser(userId);
        return memberRepository.findAllByUser_IdOrderByOrganization_IdAsc(userId)
                .stream()
                .map(member -> new UserOrganizationResponse(
                        member.getOrganization().getId(),
                        member.getOrganization().getName(),
                        member.getRole()
                ))
                .toList();
    }

    @Transactional
    public UserOrganizationResponse createOrganization(Long userId, CreateOrganizationRequest request) {
        AppUser owner = loadEnabledUser(userId);
        Instant now = Instant.now();
        Organization savedOrg = organizationRepository.save(new Organization(request.name().trim(), now));
        memberRepository.save(new OrganizationMember(owner, savedOrg, OrganizationRole.OWNER, now));
        return new UserOrganizationResponse(savedOrg.getId(), savedOrg.getName(), OrganizationRole.OWNER);
    }

    @Transactional(readOnly = true)
    public List<OrganizationMemberResponse> listMembers(OrganizationContext context) {
        authorizationService.requireMemberRead(context);
        return memberRepository.findAllByOrganization_IdOrderByIdAsc(context.organizationId())
                .stream()
                .map(this::toMemberResponse)
                .toList();
    }

    @Transactional
    public OrganizationMemberResponse addMember(OrganizationContext context, AddOrganizationMemberRequest request) {
        authorizationService.requireMemberAdd(context, request.role());

        String normalizedEmail = CustomUserDetailsService.normalizeEmail(request.email());
        AppUser targetUser = userRepository.findByEmail(normalizedEmail)
                .filter(AppUser::isEnabled)
                .orElseThrow(() -> new UserNotFoundException("User not found"));

        Organization organization = organizationRepository.findByIdForUpdate(context.organizationId())
                .orElseThrow(() -> new AccessDeniedException("Access denied"));

        if (memberRepository.findByOrganization_IdAndUser_Id(organization.getId(), targetUser.getId()).isPresent()) {
            throw new DuplicateOrganizationMemberException("User is already a member of this organization");
        }

        try {
            OrganizationMember saved = memberRepository.saveAndFlush(
                    new OrganizationMember(targetUser, organization, request.role(), Instant.now())
            );
            return toMemberResponse(saved);
        } catch (DataIntegrityViolationException ex) {
            throw new DuplicateOrganizationMemberException("User is already a member of this organization", ex);
        }
    }

    @Transactional
    public OrganizationMemberResponse updateMemberRole(
            OrganizationContext context,
            Long memberId,
            UpdateOrganizationMemberRoleRequest request
    ) {
        authorizationService.requireMemberModify(context, OrganizationRole.MEMBER, request.role());

        organizationRepository.findByIdForUpdate(context.organizationId())
                .orElseThrow(() -> new AccessDeniedException("Access denied"));

        OrganizationMember target = memberRepository.findByIdAndOrganization_Id(memberId, context.organizationId())
                .orElseThrow(() -> new OrganizationMemberNotFoundException(memberId));

        authorizationService.requireMemberModify(context, target.getRole(), request.role());

        if (target.getRole() == OrganizationRole.OWNER && request.role() != OrganizationRole.OWNER) {
            long ownerCount = memberRepository.countByOrganization_IdAndRole(
                    context.organizationId(),
                    OrganizationRole.OWNER
            );
            if (ownerCount <= 1) {
                throw new LastOrganizationOwnerException("Organization must have at least one owner");
            }
        }

        target.setRole(request.role());
        OrganizationMember saved = memberRepository.saveAndFlush(target);
        return toMemberResponse(saved);
    }

    @Transactional
    public void removeMember(OrganizationContext context, Long memberId) {
        authorizationService.requireMemberModify(context, OrganizationRole.MEMBER, null);

        organizationRepository.findByIdForUpdate(context.organizationId())
                .orElseThrow(() -> new AccessDeniedException("Access denied"));

        OrganizationMember target = memberRepository.findByIdAndOrganization_Id(memberId, context.organizationId())
                .orElseThrow(() -> new OrganizationMemberNotFoundException(memberId));

        authorizationService.requireMemberModify(context, target.getRole(), null);

        if (target.getRole() == OrganizationRole.OWNER) {
            long ownerCount = memberRepository.countByOrganization_IdAndRole(
                    context.organizationId(),
                    OrganizationRole.OWNER
            );
            if (ownerCount <= 1) {
                throw new LastOrganizationOwnerException("Organization must have at least one owner");
            }
        }

        memberRepository.delete(target);
    }

    @Transactional
    public void deleteOrganization(OrganizationContext context, Long organizationId) {
        authorizationService.requireOrganizationDelete(context);

        if (!context.organizationId().equals(organizationId)) {
            throw new AccessDeniedException("Access denied");
        }

        Organization organization = organizationRepository.findByIdForUpdate(context.organizationId())
                .orElseThrow(() -> new AccessDeniedException("Access denied"));

        if (DEFAULT_ORGANIZATION_NAME.equals(organization.getName())) {
            throw new OrganizationNotEmptyException("Default Organization cannot be deleted");
        }

        if (endpointRepository.existsByOrganization_Id(organization.getId())
                || eventRepository.existsByEndpoint_Organization_Id(organization.getId())) {
            throw new OrganizationNotEmptyException(
                    "Organization cannot be deleted while it still has webhook endpoints or events"
            );
        }

        memberRepository.deleteAllByOrganization_Id(organization.getId());
        memberRepository.flush();
        organizationRepository.delete(organization);
    }

    private AppUser loadEnabledUser(Long userId) {
        return userRepository.findById(userId)
                .filter(AppUser::isEnabled)
                .orElseThrow(() -> new AccessDeniedException("Access denied"));
    }

    private OrganizationMemberResponse toMemberResponse(OrganizationMember member) {
        AppUser user = member.getUser();
        return new OrganizationMemberResponse(
                member.getId(),
                user.getId(),
                user.getEmail(),
                user.getName(),
                member.getRole(),
                member.getCreatedAt()
        );
    }
}
