export type OrganizationRole = 'OWNER' | 'ADMIN' | 'MEMBER'

export type UserOrganization = {
  id: number
  name: string
  role: OrganizationRole
}

export type AuthUser = {
  id: number
  email: string
  name: string
  organizations: UserOrganization[]
}

export type CsrfTokenResponse = {
  headerName: string
  parameterName: string
  token: string
}

export type LoginRequest = {
  email: string
  password: string
}

export type RegisterRequest = {
  email: string
  password: string
  name: string
  organizationName?: string
}
