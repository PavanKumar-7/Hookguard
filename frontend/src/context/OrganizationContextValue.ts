import { createContext } from 'react'
import type { OrganizationRole, UserOrganization } from '../types/Auth'

export type OrganizationContextValue = {
  organizations: UserOrganization[]
  activeOrganization: UserOrganization | null
  activeOrganizationId: number | null
  activeRole: OrganizationRole | null
  loading: boolean
  error: string | null
  selectOrganization: (organizationId: number) => void
  refreshOrganizations: () => Promise<UserOrganization[]>
  createOrganization: (name: string) => Promise<UserOrganization>
  deleteOrganization: (organizationId: number) => Promise<void>
}

export const OrganizationContext =
  createContext<OrganizationContextValue | null>(null)
