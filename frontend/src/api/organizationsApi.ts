import type { UserOrganization } from '../types/Auth'
import type {
  AddOrganizationMemberRequest,
  CreateOrganizationRequest,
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

export async function addOrganizationMember(
  organizationId: number,
  payload: AddOrganizationMemberRequest,
): Promise<OrganizationMember> {
  return apiJson<OrganizationMember>(
    '/api/organizations/members',
    'Failed to add organization member',
    {
      method: 'POST',
      organizationId,
      body: payload,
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
