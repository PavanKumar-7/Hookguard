import type { UserOrganization } from '../types/Auth'
import type {
  AcceptOrganizationInvitationRequest,
  CreateOrganizationInvitationRequest,
  CreateOrganizationInvitationResponse,
  CreateOrganizationRequest,
  IncomingOrganizationInvitation,
  OrganizationInvitation,
  OrganizationMember,
  UpdateOrganizationMemberRoleRequest,
} from '../types/Organization'
import { apiJson, apiVoid } from './apiClient'

export async function fetchUserOrganizations(
  signal?: AbortSignal,
): Promise<UserOrganization[]> {
  return apiJson<UserOrganization[]>(
    '/api/organizations',
    'Failed to load organizations',
    {
      method: 'GET',
      signal,
    },
  )
}

export async function createOrganization(
  payload: CreateOrganizationRequest,
): Promise<UserOrganization> {
  return apiJson<UserOrganization>(
    '/api/organizations',
    'Failed to create organization',
    {
      method: 'POST',
      body: payload,
    },
  )
}

export async function fetchOrganizationMembers(
  organizationId: number,
  signal?: AbortSignal,
): Promise<OrganizationMember[]> {
  return apiJson<OrganizationMember[]>(
    '/api/organizations/members',
    'Failed to load organization members',
    {
      method: 'GET',
      organizationId,
      signal,
    },
  )
}

export async function updateOrganizationMemberRole(
  organizationId: number,
  memberId: number,
  payload: UpdateOrganizationMemberRoleRequest,
): Promise<OrganizationMember> {
  return apiJson<OrganizationMember>(
    `/api/organizations/members/${memberId}`,
    'Failed to update member role',
    {
      method: 'PATCH',
      organizationId,
      body: payload,
    },
  )
}

export async function removeOrganizationMember(
  organizationId: number,
  memberId: number,
): Promise<void> {
  return apiVoid(
    `/api/organizations/members/${memberId}`,
    'Failed to remove organization member',
    {
      method: 'DELETE',
      organizationId,
    },
  )
}

export async function fetchOrganizationInvitations(
  organizationId: number,
  signal?: AbortSignal,
): Promise<OrganizationInvitation[]> {
  return apiJson<OrganizationInvitation[]>(
    '/api/organizations/invitations',
    'Failed to load organization invitations',
    {
      method: 'GET',
      organizationId,
      signal,
    },
  )
}

export async function createOrganizationInvitation(
  organizationId: number,
  payload: CreateOrganizationInvitationRequest,
): Promise<CreateOrganizationInvitationResponse> {
  return apiJson<CreateOrganizationInvitationResponse>(
    '/api/organizations/invitations',
    'Failed to send organization invitation',
    {
      method: 'POST',
      organizationId,
      body: payload,
    },
  )
}

export async function revokeOrganizationInvitation(
  organizationId: number,
  invitationId: number,
): Promise<void> {
  return apiVoid(
    `/api/organizations/invitations/${invitationId}`,
    'Failed to revoke organization invitation',
    {
      method: 'DELETE',
      organizationId,
    },
  )
}

export async function fetchIncomingInvitations(
  signal?: AbortSignal,
): Promise<IncomingOrganizationInvitation[]> {
  return apiJson<IncomingOrganizationInvitation[]>(
    '/api/organizations/invitations/incoming',
    'Failed to load incoming invitations',
    {
      method: 'GET',
      signal,
    },
  )
}

export async function acceptOrganizationInvitation(
  payload: AcceptOrganizationInvitationRequest,
): Promise<UserOrganization> {
  return apiJson<UserOrganization>(
    '/api/organizations/invitations/accept',
    'Failed to accept organization invitation',
    {
      method: 'POST',
      body: payload,
    },
  )
}

export async function declineIncomingInvitation(
  invitationId: number,
): Promise<void> {
  return apiVoid(
    `/api/organizations/invitations/incoming/${invitationId}/decline`,
    'Failed to decline organization invitation',
    {
      method: 'POST',
    },
  )
}

export async function deleteOrganization(
  organizationId: number,
): Promise<void> {
  return apiVoid(
    `/api/organizations/${organizationId}`,
    'Failed to delete organization',
    {
      method: 'DELETE',
      organizationId,
    },
  )
}
