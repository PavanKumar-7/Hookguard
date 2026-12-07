import type { OrganizationRole } from './Auth'

export type CreateOrganizationRequest = {
  name: string
}

export type OrganizationMember = {
  id: number
  userId: number
  email: string
  name: string
  role: OrganizationRole
  createdAt: string
}

export type UpdateOrganizationMemberRoleRequest = {
  role: OrganizationRole
}

export type OrganizationInvitationStatus =
  | 'PENDING'
  | 'ACCEPTED'
  | 'REVOKED'
  | 'DECLINED'

export type CreateOrganizationInvitationRequest = {
  email: string
  role: OrganizationRole
}

export type OrganizationInvitation = {
  id: number
  organizationId: number
  organizationName: string
  invitedEmail: string
  role: OrganizationRole
  status: OrganizationInvitationStatus
  expiresAt: string
  createdAt: string
}

export type CreateOrganizationInvitationResponse = OrganizationInvitation & {
  invitationToken: string
}

export type IncomingOrganizationInvitation = {
  id: number
  organizationId: number
  organizationName: string
  role: OrganizationRole
  invitedByEmail: string
  expiresAt: string
  createdAt: string
}

export type AcceptOrganizationInvitationRequest = {
  token: string
}
