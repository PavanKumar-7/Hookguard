import { createContext } from 'react'
import type {
  AuthUser,
  LoginRequest,
  RegisterRequest,
  UserOrganization,
} from '../types/Auth'

export type AuthStatus = 'loading' | 'authenticated' | 'unauthenticated'

export type AuthContextValue = {
  user: AuthUser | null
  status: AuthStatus
  isAuthenticated: boolean
  login: (payload: LoginRequest) => Promise<AuthUser>
  register: (payload: RegisterRequest) => Promise<AuthUser>
  logout: () => Promise<void>
  refreshUser: () => Promise<AuthUser | null>
  updateUserOrganizations: (organizations: UserOrganization[]) => void
}

export const AuthContext = createContext<AuthContextValue | null>(null)
