package com.hookguard.security;

import com.hookguard.entity.OrganizationRole;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

@Service
public class OrganizationAuthorizationService {

    public void requireEndpointRead(OrganizationContext context) {
        requireMember(context);
    }

    public void requireEndpointCreate(OrganizationContext context) {
        requireAdminOrOwner(context);
    }

    public void requireEndpointManage(OrganizationContext context) {
        requireAdminOrOwner(context);
    }

    public void requireEventRead(OrganizationContext context) {
        requireMember(context);
    }

    public void requireDashboardRead(OrganizationContext context) {
        requireMember(context);
    }

    public void requireManualRetry(OrganizationContext context) {
        requireAdminOrOwner(context);
    }

    public void requireMemberRead(OrganizationContext context) {
        requireMember(context);
    }

    public void requireMemberAdd(OrganizationContext context, OrganizationRole targetRole) {
        requireAdminOrOwner(context);
        if (targetRole == null) {
            throw new AccessDeniedException("Access denied");
        }
        if (targetRole == OrganizationRole.OWNER && context.role() != OrganizationRole.OWNER) {
            throw new AccessDeniedException("Access denied");
        }
    }

    public void requireInvitationCreate(OrganizationContext context, OrganizationRole targetRole) {
        requireMemberAdd(context, targetRole);
    }

    public void requireInvitationRead(OrganizationContext context) {
        requireAdminOrOwner(context);
    }

    public void requireInvitationRevoke(OrganizationContext context, OrganizationRole invitationRole) {
        requireAdminOrOwner(context);
        if (invitationRole == OrganizationRole.OWNER && context.role() != OrganizationRole.OWNER) {
            throw new AccessDeniedException("Access denied");
        }
    }

    public void requireMemberModify(
            OrganizationContext context,
            OrganizationRole existingTargetRole,
            OrganizationRole newRole
    ) {
        requireAdminOrOwner(context);
        if (existingTargetRole == null) {
            throw new AccessDeniedException("Access denied");
        }
        if (context.role() != OrganizationRole.OWNER) {
            if (existingTargetRole == OrganizationRole.OWNER || newRole == OrganizationRole.OWNER) {
                throw new AccessDeniedException("Access denied");
            }
        }
    }

    public void requireOrganizationDelete(OrganizationContext context) {
        requireAuthenticatedContext(context);
        if (context.role() != OrganizationRole.OWNER) {
            throw new AccessDeniedException("Access denied");
        }
    }

    private void requireMember(OrganizationContext context) {
        requireAuthenticatedContext(context);
    }

    private void requireAdminOrOwner(OrganizationContext context) {
        requireAuthenticatedContext(context);
        if (context.role() != OrganizationRole.OWNER && context.role() != OrganizationRole.ADMIN) {
            throw new AccessDeniedException("Access denied");
        }
    }

    private void requireAuthenticatedContext(OrganizationContext context) {
        if (context == null || context.organizationId() == null || context.userId() == null || context.role() == null) {
            throw new AccessDeniedException("Access denied");
        }
    }
}
