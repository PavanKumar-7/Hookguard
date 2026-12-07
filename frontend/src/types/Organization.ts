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

export type AddOrganizationMemberRequest = {
  email: string
  role: OrganizationRole
}

export type UpdateOrganizationMemberRoleRequest = {
  role: OrganizationRole
}
