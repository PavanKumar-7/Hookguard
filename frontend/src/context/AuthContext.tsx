import {
  useCallback,
  useEffect,
  useMemo,
  useState,
  type ReactNode,
} from 'react'
import { setUnauthorizedHandler } from '../api/apiClient'
import * as authApi from '../api/authApi'
import type {
  AuthUser,
  LoginRequest,
  RegisterRequest,
  UserOrganization,
} from '../types/Auth'
import { AuthContext, type AuthStatus } from './AuthContextValue'

const ACTIVE_ORG_STORAGE_KEY = 'hookguard_active_org_id'

function clearStoredActiveOrganization(): void {
  try {
    window.localStorage.removeItem(ACTIVE_ORG_STORAGE_KEY)
  } catch {
    // Ignore storage unavailability
  }
}

export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<AuthUser | null>(null)
  const [status, setStatus] = useState<AuthStatus>('loading')

  useEffect(() => {
    setUnauthorizedHandler(() => {
      setUser(null)
      setStatus('unauthenticated')
    })

    return () => {
      setUnauthorizedHandler(null)
    }
  }, [])

  useEffect(() => {
    const controller = new AbortController()

    async function restoreSession() {
      try {
        await authApi.initializeCsrf().catch(() => undefined)
        const currentUser = await authApi.fetchCurrentUser(controller.signal)
        if (controller.signal.aborted) {
          return
        }
        if (currentUser) {
          setUser(currentUser)
          setStatus('authenticated')
        } else {
          setUser(null)
          setStatus('unauthenticated')
        }
      } catch (err) {
        if (err instanceof DOMException && err.name === 'AbortError') {
          return
        }
        setUser(null)
        setStatus('unauthenticated')
      }
    }

    void restoreSession()

    return () => {
      controller.abort()
    }
  }, [])

  const login = useCallback(async (payload: LoginRequest): Promise<AuthUser> => {
    const authenticatedUser = await authApi.login(payload)
    setUser(authenticatedUser)
    setStatus('authenticated')
    return authenticatedUser
  }, [])

  const register = useCallback(
    async (payload: RegisterRequest): Promise<AuthUser> => {
      await authApi.register(payload)
      const authenticatedUser = await authApi.login({
        email: payload.email,
        password: payload.password,
      })
      setUser(authenticatedUser)
      setStatus('authenticated')
      return authenticatedUser
    },
    [],
  )

  const logout = useCallback(async (): Promise<void> => {
    try {
      await authApi.logout()
    } finally {
      clearStoredActiveOrganization()
      setUser(null)
      setStatus('unauthenticated')
    }
  }, [])

  const refreshUser = useCallback(async (): Promise<AuthUser | null> => {
    const currentUser = await authApi.fetchCurrentUser()
    if (currentUser) {
      setUser(currentUser)
      setStatus('authenticated')
      return currentUser
    }
    setUser(null)
    setStatus('unauthenticated')
    return null
  }, [])

  const updateUserOrganizations = useCallback(
    (organizations: UserOrganization[]) => {
      setUser((previous) =>
        previous
          ? {
              ...previous,
              organizations,
            }
          : previous,
      )
    },
    [],
  )

  const value = useMemo(
    () => ({
      user,
      status,
      isAuthenticated: status === 'authenticated' && user !== null,
      login,
      register,
      logout,
      refreshUser,
      updateUserOrganizations,
    }),
    [user, status, login, register, logout, refreshUser, updateUserOrganizations],
  )

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>
}
